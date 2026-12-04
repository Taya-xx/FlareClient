using System.Buffers.Binary;
using System.IO;
using System.IO.Compression;
using System.Text.RegularExpressions;

namespace Hub;

internal static partial class ToolInstall
{
    private const string Library = "ToolContent";
    private const string MountRecord = "tool-content.json";

    internal static string? Unavailable(ToolKind kind, string family) => family == "Classic"
        ? $"{family} 버전은 사이트의 {kind.Label()} 형식을 지원하지 않습니다." : null;

    internal static void Apply(HubPaths paths, Profile profile, SharedUser? user, ToolItem item, ToolFile file)
    {
        var builder = new SourceBuilder(paths);
        if (builder.ProfileRunning(profile)) throw new IOException("대상 게임을 종료한 뒤 적용해 주세요.");
        string family = new ReleaseCatalog(paths.Catalog).All.FirstOrDefault(release => release.Tag == profile.Tag)?.Group
            ?? new Release(profile.Tag, null, default, false).Group;
        if (Unavailable(item.Kind, family) is { } error) throw new IOException(error);
        if (profile.UserId != user?.Id || (user is not null && user.Family != family))
            throw new IOException("프로필의 사용자와 대분류 버전이 일치하지 않습니다.");

        string key = item.Kind == ToolKind.Mod ? item.Id : Guid.Parse(item.Id).ToString("N");
        string filename = "mindustry-tool-" + key + file.Extension;
        if (!IsContentFile(item.Kind, filename)) throw new IOException("콘텐츠 파일 형식이 올바르지 않습니다.");
        var compatibility = new Compatibility(paths, profile);
        using var bytes = new MemoryStream(file.Bytes, false);
        if (!compatibility.CanRead(item.Kind, bytes))
            throw new IOException($"이 {item.Kind.Label()} 파일은 선택한 게임 버전에서 열 수 없습니다.");

        if (user is not null)
        {
            SharedSessions.UpdateToolContent(paths, user.Id,
                root => WriteFile(Path.Combine(root, Library, item.Kind.Folder()), filename, file.Bytes));
            return;
        }

        var data = GameDataPaths.ForProfile(profile, builder.GameDirectory(profile), Path.Combine(builder.GameRuntime(profile), "home"));
        WriteFile(Path.Combine(data.Files, item.Kind.Folder()), filename, file.Bytes);
    }

    private static void WriteFile(string directory, string filename, byte[] bytes)
    {
        Directory.CreateDirectory(directory);
        string stage = Path.Combine(directory, Guid.NewGuid().ToString("N") + ".download");
        try
        {
            File.WriteAllBytes(stage, bytes);
            File.Move(stage, Path.Combine(directory, filename), true);
        }
        finally { File.Delete(stage); }
    }

    internal static bool HasUserContent(string userRoot) => UserFiles(userRoot).Any();

    internal static void CopyUserContent(string source, string destination)
    {
        if (Directory.Exists(Path.Combine(source, Library)))
            ShareData.CopyTree(Path.Combine(source, Library), Path.Combine(destination, Library));
    }

    internal static void Mount(HubPaths paths, Profile profile, string userRoot, string active, GameDataPaths game)
    {
        var files = UserFiles(userRoot).ToArray();
        if (files.Length == 0) return;
        var compatibility = new Compatibility(paths, profile);
        var mounted = new List<string>();
        foreach (var (kind, file) in files)
        {
            using var input = File.OpenRead(file);
            if (!compatibility.CanRead(kind, input)) continue;
            string relative = Path.Combine(kind.Folder(), Path.GetFileName(file));
            string target = Path.Combine(game.Files, relative);
            if (File.Exists(target)) continue;
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(file, target);
            mounted.Add(relative);
        }
        AtomicJson.Write(Path.Combine(active, MountRecord), mounted);
    }

    internal static void Unmount(string active, GameDataPaths game)
    {
        string record = Path.Combine(active, MountRecord);
        foreach (string relative in AtomicJson.Read<string[]>(record) ?? [])
        {
            string[] parts = relative.Split(Path.DirectorySeparatorChar);
            if (parts is [var folder, var name] && Enum.GetValues<ToolKind>().Any(kind => folder == kind.Folder() && IsContentFile(kind, name)))
                File.Delete(Path.Combine(game.Files, folder, name));
        }
    }

    private static IEnumerable<(ToolKind Kind, string File)> UserFiles(string root)
    {
        foreach (ToolKind kind in Enum.GetValues<ToolKind>())
        {
            string directory = Path.Combine(root, Library, kind.Folder());
            if (!Directory.Exists(directory)) continue;
            foreach (string file in Directory.EnumerateFiles(directory, "mindustry-tool-*", new EnumerationOptions()))
                if (IsContentFile(kind, Path.GetFileName(file))) yield return (kind, file);
        }
    }

    private static bool IsContentFile(ToolKind kind, string name)
    {
        if (!name.StartsWith("mindustry-tool-", StringComparison.Ordinal)) return false;
        string extension = Path.GetExtension(name);
        ReadOnlySpan<char> key = name.AsSpan("mindustry-tool-".Length, name.Length - "mindustry-tool-".Length - extension.Length);
        return kind switch
        {
            ToolKind.Schematic => extension == ".msch" && Guid.TryParseExact(key, "N", out _),
            ToolKind.Map => extension == ".msav" && Guid.TryParseExact(key, "N", out _),
            _ => extension == ".zip" && long.TryParse(key, System.Globalization.NumberStyles.None, null, out _)
        };
    }

    internal static bool SupportsBuild(Profile profile, string minimum)
    {
        var target = VersionNumber().Match(profile.Tag);
        return !target.Success || !TryBuild(minimum, out var required) ||
            !TryBuild(target.Groups[1].Value, out var build) || build >= required;

        static bool TryBuild(string value, out Version version)
        {
            bool valid = Version.TryParse(value.Contains('.') ? value : value + ".0", out var number);
            version = number ?? new Version(0, 0);
            return valid;
        }
    }

    private sealed class Compatibility
    {
        private readonly Profile profile;
        private readonly bool schematics;
        private readonly bool mods;
        private readonly int maxSave;

        internal Compatibility(HubPaths paths, Profile profile)
        {
            this.profile = profile;
            string jar = Path.Combine(paths.BuildDirectory(profile), "Mindustry.jar");
            if (!File.Exists(jar))
            {
                schematics = mods = true;
                maxSave = int.MaxValue;
                return;
            }
            using var archive = ZipFile.OpenRead(jar);
            schematics = archive.GetEntry("mindustry/game/Schematics.class") is not null;
            mods = archive.GetEntry("mindustry/mod/Mods.class") is not null;
            maxSave = archive.Entries.Select(entry => SaveClass().Match(entry.FullName))
                .Where(match => match.Success).Select(match => int.Parse(match.Groups[1].Value)).DefaultIfEmpty(0).Max();
        }

        internal bool CanRead(ToolKind kind, Stream input)
        {
            try
            {
                if (kind == ToolKind.Mod)
                    return mods && ToolCatalog.ReadMod(input) is { } mod && SupportsBuild(profile, mod.Minimum);
                if (kind == ToolKind.Schematic)
                {
                    Span<byte> head = stackalloc byte[5];
                    input.ReadExactly(head);
                    return schematics && head[..4].SequenceEqual("msch"u8) && head[4] <= 1;
                }
                using var inflated = new ZLibStream(input, CompressionMode.Decompress, leaveOpen: true);
                Span<byte> header = stackalloc byte[8];
                inflated.ReadExactly(header);
                int save = BinaryPrimitives.ReadInt32BigEndian(header[4..]);
                return header[..4].SequenceEqual("MSAV"u8) && save > 0 && save <= maxSave;
            }
            catch (InvalidDataException) { return false; }
            catch (EndOfStreamException) { return false; }
        }
    }

    [GeneratedRegex(@"^v?(\d+(?:\.\d+)?)", RegexOptions.IgnoreCase)]
    private static partial Regex VersionNumber();
    [GeneratedRegex(@"(?:^|/)versions/Save([0-9]{1,3})\.class\z")]
    private static partial Regex SaveClass();
}
