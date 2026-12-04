using System.IO;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Hub;

internal static partial class SyncArchive
{
    internal const int Limit = 48 * 1024 * 1024;
    internal const string RemotePath = ".mindustry-launcher/data-v1.zip";
    private static readonly EnumerationOptions Files = new()
    {
        RecurseSubdirectories = true, AttributesToSkip = FileAttributes.ReparsePoint
    };

    internal static Dictionary<string, byte[]> Capture(HubPaths paths, HubStorage storage)
    {
        Dictionary<string, byte[]> data = new(StringComparer.Ordinal);
        var builder = new SourceBuilder(paths);
        foreach (var profile in storage.State.Profiles)
        {
            string prefix = $"profiles/{profile.Id:N}/";
            data[prefix + "profile.json"] = JsonSerializer.SerializeToUtf8Bytes(profile with { ImageFile = null });
            if (profile.ImageFile is not null && File.Exists(paths.Image(profile)))
                data[prefix + "image"] = ReadLocal(paths.Image(profile));
            string versions = Path.Combine(paths.ProfileDirectory(profile.Id), "Versions");
            if (!Directory.Exists(versions)) continue;
            foreach (string folder in Directory.EnumerateDirectories(versions))
            {
                string key = Path.GetFileName(folder);
                if (key.Length < 12) continue;
                string tag = key[..^11];
                if (!ReleaseCatalog.ValidTag(tag) || HubPaths.TagKey(tag) != key) continue;
                var record = profile with { Tag = tag };
                var game = GameDataPaths.ForProfile(record, builder.GameDirectory(record), Path.Combine(builder.GameRuntime(record), "home"));
                AddTree(data, $"{prefix}versions/{tag}/game/", game.Files, PortableFile);
                AddTree(data, $"{prefix}versions/{tag}/prefs/", Path.Combine(game.Home, ".prefs"), SafeRelative);
            }
        }

        foreach (var user in storage.Users)
        {
            string prefix = $"users/{user.Id:N}/";
            data[prefix + "user.json"] = JsonSerializer.SerializeToUtf8Bytes(user);
            string root = Path.Combine(paths.UserDirectory(user.Id), "Data");
            AddTree(data, prefix + "game/", Path.Combine(root, "Game"), PortableFile);
            AddTree(data, prefix + "prefs/", Path.Combine(root, "Runtime", "home", ".prefs"), SafeRelative);
            if (File.Exists(Path.Combine(root, "initialized.json")))
                data[prefix + "initialized.json"] = ReadLocal(Path.Combine(root, "initialized.json"));
        }
        CheckSize(data);
        return data;
    }

    internal static void Adopt(HubPaths paths, HubStorage storage, Dictionary<string, byte[]> current, Dictionary<string, byte[]> next)
    {
        var (profiles, users) = Parse(next);
        var profileIds = profiles.Select(p => p.Id).ToHashSet();
        var userIds = users.Select(u => u.Id).ToHashSet();
        foreach (string key in current.Keys.Concat(next.Keys).Distinct(StringComparer.Ordinal))
        {
            byte[]? before = current.GetValueOrDefault(key), after = next.GetValueOrDefault(key);
            if (Equal(before, after)) continue;
            string[] parts = key.Split('/');
            var id = Guid.ParseExact(parts[1], "N");
            // Preserve local game data and binaries for a profile removed by another device.
            if (parts[0] == "profiles" && !profileIds.Contains(id) || parts[0] == "users" && !userIds.Contains(id)) continue;
            string? destination = Destination(paths, parts, id);
            if (destination is null) continue;
            if (after is null)
            {
                if (key.EndsWith("/image", StringComparison.Ordinal)) continue;
                File.Delete(destination);
            }
            else WriteFile(destination, after);
        }

        var existing = storage.State.Profiles.ToDictionary(p => p.Id);
        for (int index = 0; index < profiles.Count; index++)
        {
            var profile = profiles[index];
            string imageKey = $"profiles/{profile.Id:N}/image";
            byte[]? avatar = next.GetValueOrDefault(imageKey);
            string? imageFile = avatar is null ? null :
                Equal(avatar, current.GetValueOrDefault(imageKey)) && existing.TryGetValue(profile.Id, out var prior)
                    ? prior.ImageFile : "cloud-image";
            profiles[index] = profile with { ImageFile = imageFile, UserId = userIds.Contains(profile.UserId ?? Guid.Empty) ? profile.UserId : null };
        }
        storage.ApplySync(profiles, users);
    }

    internal static (List<Profile> Profiles, List<SharedUser> Users) Parse(Dictionary<string, byte[]> data)
    {
        List<Profile> profiles = [];
        List<SharedUser> users = [];
        foreach (var (key, bytes) in data)
        {
            if (!ValidKey(key)) throw new IOException("동기화 파일의 경로 형식이 맞지 않습니다.");
            if (key.EndsWith("/profile.json", StringComparison.Ordinal))
            {
                var profile = JsonSerializer.Deserialize<Profile>(bytes);
                if (profile is null || key != $"profiles/{profile.Id:N}/profile.json" ||
                    string.IsNullOrWhiteSpace(profile.Name) || !ReleaseCatalog.ValidTag(profile.Tag))
                    throw new IOException("동기화 프로필의 형식이 맞지 않습니다.");
                profiles.Add(profile with { ImageFile = null });
            }
            else if (key.EndsWith("/user.json", StringComparison.Ordinal))
            {
                var user = JsonSerializer.Deserialize<SharedUser>(bytes);
                if (user is null || key != $"users/{user.Id:N}/user.json" ||
                    string.IsNullOrWhiteSpace(user.Name) || string.IsNullOrWhiteSpace(user.Family))
                    throw new IOException("동기화 사용자의 형식이 맞지 않습니다.");
                users.Add(user);
            }
        }
        return (profiles, users);
    }

    internal static Dictionary<string, byte[]> Merge(Dictionary<string, byte[]> local, Dictionary<string, byte[]> remote,
        IReadOnlyDictionary<string, string> baseline, out int conflicts)
    {
        conflicts = 0;
        Dictionary<string, byte[]> next = new(StringComparer.Ordinal);
        foreach (string key in local.Keys.Concat(remote.Keys).Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal))
        {
            byte[]? l = local.GetValueOrDefault(key), r = remote.GetValueOrDefault(key);
            baseline.TryGetValue(key, out string? old);
            bool localChanged = Hash(l) != old, remoteChanged = Hash(r) != old;
            if (localChanged && remoteChanged && !Equal(l, r)) conflicts++;
            byte[]? choice = localChanged ? l : r;
            if (choice is not null) next.Add(key, choice);
        }
        CheckSize(next);
        return next;
    }

    internal static Dictionary<string, string> Index(Dictionary<string, byte[]> data) =>
        data.ToDictionary(entry => entry.Key, entry => Hash(entry.Value)!, StringComparer.Ordinal);
    internal static bool Matches(Dictionary<string, byte[]> left, Dictionary<string, byte[]> right) =>
        left.Count == right.Count && left.All(entry => Equal(entry.Value, right.GetValueOrDefault(entry.Key)));

    internal static byte[] Pack(Dictionary<string, byte[]> data)
    {
        CheckSize(data);
        using var stream = new MemoryStream();
        using (var zip = new ZipArchive(stream, ZipArchiveMode.Create, leaveOpen: true))
            foreach (var (key, bytes) in data)
            {
                if (!ValidKey(key)) throw new IOException("동기화 파일 이름을 확인해 주세요.");
                using var output = zip.CreateEntry(key).Open();
                output.Write(bytes);
            }
        return stream.ToArray();
    }

    internal static Dictionary<string, byte[]> Unpack(byte[] archive)
    {
        if (archive.Length > Limit) throw new IOException("GitHub 동기화 파일이 48MiB를 넘습니다.");
        Dictionary<string, byte[]> data = new(StringComparer.Ordinal);
        HashSet<string> paths = new(StringComparer.OrdinalIgnoreCase);
        using var zip = new ZipArchive(new MemoryStream(archive, writable: false));
        long size = 0;
        foreach (var entry in zip.Entries)
        {
            size += entry.Length;
            if (size > Limit || data.Count >= 10000 || !ValidKey(entry.FullName) || !paths.Add(entry.FullName))
                throw new IOException("GitHub 동기화 파일의 크기 또는 경로를 확인해 주세요.");
            using var stream = entry.Open();
            var bytes = new byte[(int)entry.Length];
            stream.ReadExactly(bytes);
            data.Add(entry.FullName, bytes);
        }
        Parse(data);
        return data;
    }

    private static string? Destination(HubPaths paths, string[] parts, Guid id)
    {
        if (parts[0] == "users")
        {
            string root = Path.Combine(paths.UserDirectory(id), "Data");
            return parts[2] switch
            {
                "game" => Path.Combine(root, "Game", Path.Combine(parts[3..])),
                "prefs" => Path.Combine(root, "Runtime", "home", ".prefs", Path.Combine(parts[3..])),
                "initialized.json" => Path.Combine(root, "initialized.json"),
                _ => null
            };
        }
        if (parts[2] == "image") return Path.Combine(paths.ProfileDirectory(id), "cloud-image");
        if (parts[2] != "versions") return null;
        string version = paths.ProfileVersion(id, parts[3]);
        var game = GameDataPaths.ForProfile(new Profile(id, "", "", parts[3], null), Path.Combine(version, "Game"),
            Path.Combine(version, "Runtime", "home"));
        string relative = Path.Combine(parts[5..]);
        return parts[4] == "game" ? Path.Combine(game.Files, relative) : Path.Combine(game.Home, ".prefs", relative);
    }

    private static bool ValidKey(string key)
    {
        if (!SafeRelative(key)) return false;
        string[] p = key.Split('/');
        if (p.Length < 3 || !Guid.TryParseExact(p[1], "N", out var id) || id == Guid.Empty) return false;
        if (p[0] == "users")
            return p.Length == 3 ? p[2] is "user.json" or "initialized.json" :
                p[2] == "prefs" || p[2] == "game" && PortableFile(string.Join('/', p[3..]));
        if (p[0] != "profiles") return false;
        if (p.Length == 3) return p[2] is "profile.json" or "image";
        return p.Length >= 6 && p[2] == "versions" && ReleaseCatalog.ValidTag(p[3]) &&
            (p[4] == "prefs" || p[4] == "game" && PortableFile(string.Join('/', p[5..])));
    }

    private static bool PortableFile(string path)
    {
        string[] p = path.Split('/');
        return p.Length == 1 ? p[0] is "settings.bin" or "settings_backup.bin" or "io.anuke.mindustry" or "servers.dat"
            : p[0] is "saves" or "mindustry-saves" or "maps" or "mindustry-maps" or "schematics" or "mods" or "screenshots" or "settings_backups";
    }

    private static bool SafeRelative(string key) => key.Length is > 0 and <= 512 &&
        key.Split('/').All(p => p.Length > 0 && p is not ("." or "..") && !p.EndsWith('.') && !p.EndsWith(' ') &&
            !p.Any(char.IsControl) && !p.Any(c => "<>:\"\\|?*".Contains(c)) && !ReservedName().IsMatch(p));

    private static void AddTree(Dictionary<string, byte[]> data, string prefix, string root, Func<string, bool> accept)
    {
        if (!Directory.Exists(root)) return;
        foreach (string file in Directory.EnumerateFiles(root, "*", Files))
        {
            string relative = Path.GetRelativePath(root, file).Replace('\\', '/');
            if (SafeRelative(relative) && accept(relative)) data[prefix + relative] = ReadLocal(file);
        }
    }

    private static byte[] ReadLocal(string file)
    {
        if (new FileInfo(file).Length > Limit) throw new IOException("동기화 파일 한 개가 48MiB를 넘습니다.");
        return File.ReadAllBytes(file);
    }

    private static void WriteFile(string destination, byte[] data)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
        var stage = destination + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            File.WriteAllBytes(stage, data);
            File.Move(stage, destination, overwrite: true);
        }
        finally { File.Delete(stage); }
    }

    private static void CheckSize(Dictionary<string, byte[]> data)
    {
        if (data.Count > 10000 || data.Values.Sum(v => (long)v.Length) > Limit)
            throw new IOException("저장 데이터가 GitHub 동기화 한도인 48MiB를 넘습니다.");
    }

    private static bool Equal(byte[]? left, byte[]? right) => left is null ? right is null :
        right is not null && left.AsSpan().SequenceEqual(right);
    private static string? Hash(byte[]? bytes) => bytes is null ? null : Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant();

    [GeneratedRegex(@"^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)", RegexOptions.IgnoreCase)]
    private static partial Regex ReservedName();
}
