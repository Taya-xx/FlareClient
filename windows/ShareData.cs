using System.Buffers.Binary;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Text.RegularExpressions;
using System.Xml;
using System.Xml.Linq;

namespace Hub;

using static Hub.HubText;

[Flags]
public enum SharePart
{
    None = 0,
    Campaign = 1 << 0,
    ResearchUnlocks = 1 << 1,
    ResearchResources = 1 << 2,
    Audio = 1 << 3,
    Display = 1 << 4,
    Controls = 1 << 5,
    GameOptions = 1 << 6,
    ModFiles = 1 << 7,
    ModOptions = 1 << 8,
    Schematics = 1 << 9,
    SchematicTags = 1 << 10,
    CustomMaps = 1 << 11,
    CustomRules = 1 << 12,
    CustomSaves = 1 << 13,
    Servers = 1 << 14,
    Screenshots = 1 << 15,
    EditorOptions = 1 << 16,
    Records = 1 << 17,
    LauncherMods = 1 << 18
}

public sealed record SharedUser(Guid Id, string Name, string Family, SharePart Shares);

internal sealed record ShareOption(string NameKey, SharePart Part);
internal sealed record ShareGroup(string NameKey, ShareOption[] Options)
{
    public SharePart Parts => Options.Aggregate(SharePart.None, (parts, option) => parts | option.Part);
}

internal sealed record GameDataPaths(string Files, string Home, string SettingsFile = "settings.bin", bool SupportsBinary = true)
{
    internal static GameDataPaths ForProfile(Profile profile, string game, string home)
    {
        var match = Regex.Match(profile.Tag, @"^v?(\d+)", RegexOptions.IgnoreCase);
        if (!match.Success || !int.TryParse(match.Groups[1].Value, out int build) || build is < 41 or > 63)
            return new(game, home);
        // Early v4 uses uCore preferences. Build 57 moved them and the game's saves to its roaming directory.
        if (build <= 56) return new(game, home, "io.anuke.mindustry", false);
        return new(Path.Combine(home, "AppData", "Roaming", "Mindustry"), home, "io.anuke.mindustry");
    }
}

internal static class ShareData
{
    internal static readonly ShareGroup[] Groups =
    [
        new("Campaign", [new("Campaign", SharePart.Campaign)]),
        new("Research", [new("ResearchUnlocks", SharePart.ResearchUnlocks), new("ResearchResources", SharePart.ResearchResources)]),
        new("GameSettings", [new("Audio", SharePart.Audio), new("Display", SharePart.Display),
            new("Controls", SharePart.Controls), new("OtherGameSettings", SharePart.GameOptions)]),
        new("Mods", [new("ModFiles", SharePart.ModFiles), new("ModOptions", SharePart.ModOptions)]),
        new("Schematics", [new("SchematicFiles", SharePart.Schematics), new("SchematicTags", SharePart.SchematicTags)]),
        new("CustomGame", [new("CustomMaps", SharePart.CustomMaps), new("CustomRules", SharePart.CustomRules),
            new("CustomSaves", SharePart.CustomSaves)]),
        new("OtherData", [new("FavoriteServers", SharePart.Servers), new("Screenshots", SharePart.Screenshots),
            new("EditorSettings", SharePart.EditorOptions), new("Records", SharePart.Records)]),
        new("LauncherMods", [new("LauncherMods", SharePart.LauncherMods)])
    ];

    private static readonly HashSet<string> AudioKeys = new(StringComparer.OrdinalIgnoreCase)
        { "musicvol", "sfxvol", "ambientvol", "sound", "music", "soundvol", "mastervol", "soundenabled", "muted" };
    private static readonly HashSet<string> DisplayKeys = new(StringComparer.OrdinalIgnoreCase)
        { "fpscap", "vsync", "fullscreen", "borderless", "uiscale", "pixelate", "zoom", "bloom", "fog", "smoothcamera",
          "screenshake", "backgroundpause", "textantialias", "minimap", "macnotch", "lighting", "animatedwater",
          "displayborderless", "resizable", "renderer", "vsyncenabled", "maximized", "effects", "shadows", "particles" };
    private static readonly HashSet<string> CampaignKeys = new(StringComparer.OrdinalIgnoreCase)
        { "lastplanet", "last-sector-save", "turn", "turns", "seconds", "utime", "uturn", "universeseconds", "campaignselect", "sectorlist",
          "launchloadout", "sectorinv", "campaign", "zone", "lastzone", "launches" };
    private static readonly HashSet<string> PrivateKeys = new(StringComparer.OrdinalIgnoreCase)
        { "uuid", "usid", "name", "color", "playername", "ip", "lastdirectory", "lastbuild", "lastbuildstring", "lastversion",
          "playerinfo", "player-info", "steamid", "modcrashdisable", "lastmod", "has-mods", "launchid" };
    private static readonly HashSet<string> RuleKeys = new(StringComparer.OrdinalIgnoreCase)
        { "rules", "customrules", "lastmode", "customgamemode", "lastmap", "customgame", "replacerules", "customspawns" };
    private const SharePart FileOnly = SharePart.ModFiles | SharePart.Schematics | SharePart.CustomMaps | SharePart.Screenshots;
    private const SharePart LaterFeatures = SharePart.Campaign | SharePart.ResearchUnlocks | SharePart.ResearchResources |
        SharePart.ModFiles | SharePart.ModOptions | SharePart.Schematics | SharePart.SchematicTags;

    internal static bool IncludesSettings(SharePart parts) => (parts & ~FileOnly) != 0;
    internal static IEnumerable<ShareGroup> GroupsFor(string family) =>
        Groups.Where(group => (family != "Classic" || (group.Parts & LaterFeatures) == 0) &&
            (group.Parts != SharePart.LauncherMods || family == "v8"));

    internal static SharePart FilePart(string relative)
    {
        string[] segments = relative.Split(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        if (segments.Length > 1)
        {
            return segments[0].ToLowerInvariant() switch
            {
                "schematics" => SharePart.Schematics,
                "mods" => SharePart.ModFiles,
                "maps" or "mindustry-maps" => SharePart.CustomMaps,
                "screenshots" => SharePart.Screenshots,
                "saves" or "mindustry-saves" => IsCampaignSave(segments[^1]) ? SharePart.Campaign : SharePart.CustomSaves,
                _ => SharePart.None
            };
        }
        return relative.Equals("servers.dat", StringComparison.OrdinalIgnoreCase) ? SharePart.Servers : SharePart.None;
    }

    private static bool IsCampaignSave(string name) =>
        name.StartsWith("sector-", StringComparison.OrdinalIgnoreCase) ||
        name.StartsWith("zone-", StringComparison.OrdinalIgnoreCase) ||
        name.StartsWith("-1.", StringComparison.Ordinal) ||
        name.StartsWith("-1-", StringComparison.Ordinal) ||
        name.Equals("-1", StringComparison.Ordinal);

    internal static SharePart SettingPart(string key)
    {
        string name = key.ToLowerInvariant();
        if (name.StartsWith("launcher-mod-", StringComparison.Ordinal)) return SharePart.LauncherMods;
        if (PrivateKeys.Contains(name) || Matches(name, "uuid-", "usid-", "banned", "ip-bans", "subnet-bans"))
            return SharePart.None;
        if (name == "unlocks" || name.EndsWith("-unlocked") || Matches(name, "unlock-", "unlocked-"))
            return SharePart.ResearchUnlocks;
        if (Matches(name, "req-", "research-")) return SharePart.ResearchResources;
        if (CampaignKeys.Contains(name) || Matches(name, "item-", "lastloadout-", "loadout-", "save--1-", "sector-", "zone-", "campaign-")
            || name.EndsWith("-last-sector") || name.EndsWith("-info") && Regex.IsMatch(name, @"-s-\d+-info$"))
            return SharePart.Campaign;
        if (AudioKeys.Contains(name) || Matches(name, "audio-", "sound-", "music-")) return SharePart.Audio;
        if (DisplayKeys.Contains(name) || Matches(name, "window", "display-", "graphics-")) return SharePart.Display;
        if (name is "blockselectkeys" or "distinctcontrolgroups" or "commandmodehold" or "keyboard" or "keyboard+mouse"
            || Matches(name, "keybind", "key-", "bind-", "controlgroup", "controller", "keybind-"))
            return SharePart.Controls;
        if (Matches(name, "mod-", "mod.", "mods-", "workshop-")) return SharePart.ModOptions;
        if (name == "schematic-tags" || Matches(name, "schematic-tags-", "schematic-tag-")) return SharePart.SchematicTags;
        if (name == "servers" || Matches(name, "server-list", "favorite-server")) return SharePart.Servers;
        if (RuleKeys.Contains(name) || Matches(name, "rules-", "custom-game-")) return SharePart.CustomRules;
        if (Matches(name, "save-")) return SharePart.CustomSaves;
        if (Matches(name, "editor", "mapeditor")) return SharePart.EditorOptions;
        if (Matches(name, "hiscore", "highscore", "stat-", "achievement-", "record-")) return SharePart.Records;
        return SharePart.GameOptions;
    }

    private static bool Matches(string value, params string[] prefixes) =>
        prefixes.Any(prefix => value.StartsWith(prefix, StringComparison.Ordinal));

    internal static void CopyTree(string source, string destination) => CopyTree(source, destination, null);

    internal static void CopyRuntimeHome(string source, string destination)
    {
        string home = Path.GetFullPath(source);
        // WinINet can create compatibility junctions in the game's isolated Windows home.
        string cache = Path.Combine(home, "AppData", "Local", "Microsoft", "Windows", "INetCache");
        CopyTree(home, destination, cache);
    }

    private static void CopyTree(string source, string destination, string? excludedCache)
    {
        Directory.CreateDirectory(destination);
        if (!Directory.Exists(source)) return;
        foreach (string entry in Directory.EnumerateFileSystemEntries(source))
        {
            if (entry.Equals(excludedCache, StringComparison.OrdinalIgnoreCase)) continue;
            var attributes = File.GetAttributes(entry);
            if ((attributes & FileAttributes.ReparsePoint) != 0)
                throw new IOException(Tr("SaveHasLink", Path.GetFileName(entry)));
            string target = Path.Combine(destination, Path.GetFileName(entry));
            if ((attributes & FileAttributes.Directory) != 0) CopyTree(entry, target, excludedCache);
            else File.Copy(entry, target, true);
        }
    }

    private static IEnumerable<string> Files(string root) => Directory.Exists(root)
        ? Directory.EnumerateFiles(root, "*", new EnumerationOptions
        {
            RecurseSubdirectories = true, AttributesToSkip = FileAttributes.ReparsePoint, IgnoreInaccessible = false
        }) : [];

    internal static void Transfer(GameDataPaths source, GameDataPaths target, SharePart parts)
    {
        if (parts == SharePart.None) return;
        var selected = Files(source.Files).Select(file => (File: file, Relative: Path.GetRelativePath(source.Files, file)))
            .Where(entry => (FilePart(entry.Relative) & parts) != 0).ToArray();
        var retained = selected.Select(entry => entry.Relative).ToHashSet(StringComparer.OrdinalIgnoreCase);
        foreach (var entry in selected)
        {
            string path = Path.Combine(target.Files, entry.Relative);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            ReplaceFile(path, temp => File.Copy(entry.File, temp));
        }
        foreach (string file in Files(target.Files))
        {
            string relative = Path.GetRelativePath(target.Files, file);
            if ((FilePart(relative) & parts) != 0 && !retained.Contains(relative)) File.Delete(file);
        }

        if (!IncludesSettings(parts)) return;
        var sourceSettings = ReadArcSettings(source);
        var targetSettings = ReadArcSettings(target);
        if (Merge(sourceSettings, targetSettings, parts, item => source.SupportsBinary || item[0] != 5,
            item => target.SupportsBinary || item[0] != 5))
            WriteArcSettings(target, targetSettings);
        MergePreferences(Path.Combine(source.Home, ".prefs"), Path.Combine(target.Home, ".prefs"), parts);
    }

    internal static void PreserveSettingsBackups(string original, string target)
    {
        string backup = Path.Combine(target, "settings_backup.bin");
        File.Delete(backup);
        string oldBackup = Path.Combine(original, "settings_backup.bin");
        if (File.Exists(oldBackup)) File.Copy(oldBackup, backup);
        string history = Path.Combine(target, "settings_backups");
        if (Directory.Exists(history)) Directory.Delete(history, true);
        string oldHistory = Path.Combine(original, "settings_backups");
        if (Directory.Exists(oldHistory)) CopyTree(oldHistory, history);
    }

    private static bool Merge<T>(Dictionary<string, T> source, Dictionary<string, T> target, SharePart parts,
        Func<T, bool>? canRemove = null, Func<T, bool>? canCopy = null)
    {
        bool changed = false;
        foreach (string key in target.Where(pair => (SettingPart(pair.Key) & parts) != 0 &&
            (canRemove?.Invoke(pair.Value) ?? true)).Select(pair => pair.Key).ToArray())
        {
            target.Remove(key);
            changed = true;
        }
        foreach (var (key, value) in source)
        {
            if ((SettingPart(key) & parts) == 0 || canCopy?.Invoke(value) == false) continue;
            if (target.TryGetValue(key, out var existing) && canRemove?.Invoke(existing) == false) continue;
            target[key] = value;
            changed = true;
        }
        return changed;
    }

    private static Dictionary<string, byte[]> ReadArcSettings(GameDataPaths location)
    {
        string primary = Path.Combine(location.Files, location.SettingsFile);
        if (location.SettingsFile != "settings.bin") return ArcDocument.Read(primary);
        var candidates = new[] { primary, Path.Combine(location.Files, "settings_backup.bin") }
            .Concat(Files(Path.Combine(location.Files, "settings_backups")).OrderByDescending(File.GetLastWriteTimeUtc));
        Exception? error = null;
        foreach (string file in candidates.Where(File.Exists))
        {
            try { return ArcDocument.Read(file); }
            catch (Exception ex) when (ex is IOException or InvalidDataException or ArgumentException) { error = ex; }
        }
        return error is null ? new(StringComparer.Ordinal) : throw new IOException(Tr("ReadGameSettingsFailed"), error);
    }

    private static void WriteArcSettings(GameDataPaths location, Dictionary<string, byte[]> settings)
    {
        Directory.CreateDirectory(location.Files);
        string file = Path.Combine(location.Files, location.SettingsFile);
        ReplaceFile(file, temp => ArcDocument.Write(temp, settings));
        if (location.SettingsFile == "settings.bin")
        {
            File.Delete(Path.Combine(location.Files, "settings_backup.bin"));
            string history = Path.Combine(location.Files, "settings_backups");
            if (Directory.Exists(history)) Directory.Delete(history, true);
        }
    }

    private static void MergePreferences(string source, string target, SharePart parts)
    {
        const string name = "io.anuke.moment";
        string from = Path.Combine(source, name), to = Path.Combine(target, name);
        if (!File.Exists(from) && !File.Exists(to)) return;
        var destination = ReadXml(to);
        if (Merge(ReadXml(from), destination, parts))
        {
            Directory.CreateDirectory(target);
            WriteXml(to, destination);
        }
    }

    private static Dictionary<string, string> ReadXml(string path)
    {
        if (!File.Exists(path)) return new(StringComparer.Ordinal);
        using var reader = XmlReader.Create(path, new XmlReaderSettings { DtdProcessing = DtdProcessing.Ignore, XmlResolver = null });
        var root = XDocument.Load(reader).Root;
        if (root?.Name.LocalName != "properties") throw new InvalidDataException(Tr("InvalidClassicSettings"));
        return root.Elements("entry").ToDictionary(item => (string)item.Attribute("key")!, item => item.Value, StringComparer.Ordinal);
    }

    private static void WriteXml(string path, Dictionary<string, string> settings)
    {
        if (settings.Count == 0) { File.Delete(path); return; }
        var doc = new XDocument(new XDeclaration("1.0", "UTF-8", null),
            new XDocumentType("properties", null, "http://java.sun.com/dtd/properties.dtd", null),
            new XElement("properties", settings.Select(pair => new XElement("entry", new XAttribute("key", pair.Key), pair.Value))));
        ReplaceFile(path, temp => doc.Save(temp));
    }

    private static void ReplaceFile(string path, Action<string> write)
    {
        string temp = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            write(temp);
            File.Move(temp, path, true);
        }
        finally { File.Delete(temp); }
    }
}

internal static class ArcDocument
{
    internal static Dictionary<string, byte[]> Read(string path)
    {
        var result = new Dictionary<string, byte[]>(StringComparer.Ordinal);
        if (!File.Exists(path)) return result;
        using var file = File.OpenRead(path);
        bool compressed = file.ReadByte() == 0x78 && file.ReadByte() is 0x01 or 0x5e or 0x9c or 0xda;
        file.Position = 0;
        using Stream input = compressed ? new ZLibStream(file, CompressionMode.Decompress) : file;
        int count = ReadInt(input);
        if (count is < 0 or > 200000) throw new InvalidDataException(Tr("InvalidSettingsCount"));
        for (int i = 0; i < count; i++)
        {
            string key = ReadUtf(input);
            int type = input.ReadByte();
            byte[] payload = type switch
            {
                0 => ReadBytes(input, 1),
                1 or 3 => ReadBytes(input, 4),
                2 => ReadBytes(input, 8),
                4 => ReadPrefixed(input, 2),
                5 => ReadPrefixed(input, 4),
                _ => throw new InvalidDataException(Tr("UnknownSettingType"))
            };
            byte[] raw = new byte[payload.Length + 1];
            raw[0] = (byte)type;
            payload.CopyTo(raw, 1);
            result[key] = raw;
        }
        return result;
    }

    internal static void Write(string path, Dictionary<string, byte[]> values)
    {
        using var stream = File.Create(path);
        Span<byte> count = stackalloc byte[4];
        BinaryPrimitives.WriteInt32BigEndian(count, values.Count);
        stream.Write(count);
        foreach (var (name, value) in values)
        {
            WriteUtf(stream, name);
            stream.Write(value);
        }
    }

    private static int ReadInt(Stream input)
    {
        Span<byte> number = stackalloc byte[4];
        input.ReadExactly(number);
        return BinaryPrimitives.ReadInt32BigEndian(number);
    }

    private static byte[] ReadBytes(Stream input, int length)
    {
        if (length is < 0 or > 64 * 1024 * 1024) throw new InvalidDataException(Tr("InvalidSettingSize"));
        byte[] bytes = new byte[length];
        input.ReadExactly(bytes);
        return bytes;
    }

    private static byte[] ReadPrefixed(Stream input, int prefix)
    {
        byte[] header = ReadBytes(input, prefix);
        int length = prefix == 2 ? BinaryPrimitives.ReadUInt16BigEndian(header) : BinaryPrimitives.ReadInt32BigEndian(header);
        byte[] value = ReadBytes(input, length);
        return [.. header, .. value];
    }

    private static string ReadUtf(Stream input)
    {
        byte[] value = ReadPrefixed(input, 2);
        var result = new StringBuilder(value.Length - 2);
        for (int i = 2; i < value.Length;)
        {
            int first = value[i++];
            if (first < 128) result.Append((char)first);
            else if ((first & 0xe0) == 0xc0 && i < value.Length)
                result.Append((char)(((first & 31) << 6) | value[i++] & 63));
            else if ((first & 0xf0) == 0xe0 && i + 1 < value.Length)
                result.Append((char)(((first & 15) << 12) | ((value[i++] & 63) << 6) | value[i++] & 63));
            else throw new InvalidDataException(Tr("InvalidSettingCharacter"));
        }
        return result.ToString();
    }

    private static void WriteUtf(Stream stream, string value)
    {
        using var encoded = new MemoryStream();
        foreach (char ch in value)
        {
            if (ch is >= (char)1 and <= (char)127) encoded.WriteByte((byte)ch);
            else if (ch < 2048)
            {
                encoded.WriteByte((byte)(0xc0 | ch >> 6));
                encoded.WriteByte((byte)(0x80 | ch & 63));
            }
            else
            {
                encoded.WriteByte((byte)(0xe0 | ch >> 12));
                encoded.WriteByte((byte)(0x80 | ch >> 6 & 63));
                encoded.WriteByte((byte)(0x80 | ch & 63));
            }
        }
        Span<byte> size = stackalloc byte[2];
        BinaryPrimitives.WriteUInt16BigEndian(size, checked((ushort)encoded.Length));
        stream.Write(size);
        encoded.WriteTo(stream);
    }
}
