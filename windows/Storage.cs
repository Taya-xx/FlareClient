using System.IO;
using System.Net.Http;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Hub;

using static Hub.HubText;

public sealed record Release(
    [property: JsonPropertyName("tag_name")] string Tag,
    [property: JsonPropertyName("name")] string? Title,
    [property: JsonPropertyName("published_at")] DateTimeOffset Published,
    [property: JsonPropertyName("prerelease")] bool Prerelease)
{
    [JsonIgnore] public string Name => string.IsNullOrWhiteSpace(Title) ? Tag : Title.Trim();
    [JsonIgnore] public string Group
    {
        get
        {
            var major = Regex.Match(Name, @"^v?([1-9][0-9]*)(?:\.[0-9]+)?\s+(?:Build|Release|Alpha|Beta)\b",
                RegexOptions.IgnoreCase);
            int number = major.Success ? int.Parse(major.Groups[1].Value) : TagMajor(Tag);
            return number switch { <= 3 => "Classic", 4 or 5 => "v4–v5", _ => $"v{number}" };
        }
    }

    private static int TagMajor(string tag)
    {
        var match = Regex.Match(tag, @"^v?(\d+)", RegexOptions.IgnoreCase);
        return match.Success && int.TryParse(match.Groups[1].Value, out int v) ? v switch
        {
            < 33 => v, <= 40 => 3, <= 104 => 4, <= 126 => 6, <= 146 => 7, _ => 8
        } : 8;
    }

    public override string ToString() => Name;
}

public sealed class ReleaseCatalog
{
    public static readonly HttpClient Web = CreateClient();
    private readonly string cache;
    public IReadOnlyList<Release> All { get; private set; }

    public ReleaseCatalog(string cache)
    {
        this.cache = cache;
        using var seed = Assembly.GetExecutingAssembly().GetManifestResourceStream("Hub.Releases")
            ?? throw new InvalidOperationException(Tr("ReleaseSeedMissing"));
        var baseline = JsonSerializer.Deserialize<Release[]>(seed)!;
        var cached = AtomicJson.Read<Release[]>(cache) ?? [];
        All = Normalize(cached.Concat(baseline));
    }

    public async Task RefreshAsync(CancellationToken token)
    {
        List<Release> releases = [];
        for (int page = 1; ; page++)
        {
            var url = $"https://api.github.com/repos/Anuken/Mindustry/releases?per_page=100&page={page}";
            using var response = await Web.GetAsync(url, token);
            response.EnsureSuccessStatusCode();
            using var stream = await response.Content.ReadAsStreamAsync(token);
            var batch = await JsonSerializer.DeserializeAsync<Release[]>(stream, cancellationToken: token)
                ?? throw new IOException(Tr("EmptyReleaseResponse"));
            releases.AddRange(batch);
            if (batch.Length < 100) break;
        }
        if (releases.Count == 0) throw new IOException(Tr("EmptyReleaseList"));
        var next = Normalize(releases);
        AtomicJson.Write(cache, next);
        All = next;
    }

    private static Release[] Normalize(IEnumerable<Release> releases) => releases
        .Where(release => ValidTag(release.Tag))
        .DistinctBy(release => release.Tag, StringComparer.Ordinal)
        .OrderByDescending(release => release.Published)
        .ThenByDescending(release => release.Tag, StringComparer.Ordinal)
        .ToArray();

    public static bool ValidTag(string? tag) => tag is not null
        && Regex.IsMatch(tag, @"\A[A-Za-z0-9][A-Za-z0-9_.-]{0,89}\z") && !tag.EndsWith('.');

    private static HttpClient CreateClient()
    {
        var client = new HttpClient { Timeout = TimeSpan.FromMinutes(3) };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("Mindustry-Hub/1.0");
        return client;
    }
}

public sealed record Profile(Guid Id, string Name, string Description, string Tag, string? ImageFile, Guid? UserId = null,
    bool Optimized = false);

public sealed record HubState(List<Profile> Profiles, Guid? LastPlayed, bool AnimatedMenu, List<SharedUser>? Users = null)
{
    public static HubState Empty() => new([], null, true, []);
}

public sealed class HubPaths(string root)
{
    internal const string SteamBuildFolder = "Build-Optimized-Steam";
    public string Root { get; } = Path.GetFullPath(root);
    public string Data => Path.Combine(Root, "Data");
    public string State => Path.Combine(Data, "profiles.json");
    public string Catalog => Path.Combine(Data, "releases.json");
    public string Toolchains => Path.Combine(Data, "Toolchains");
    public string BuildWork => Path.Combine(Data, "BuildWork");
    public string Logs => Path.Combine(Data, "Logs");
    public string Gradle => Path.Combine(Data, "Gradle");
    public string ProfileDirectory(Guid id) => Path.Combine(Data, "Profiles", id.ToString("N"));
    public string ProfileVersion(Guid id, string tag) => Path.Combine(ProfileDirectory(id), "Versions", TagKey(tag));
    internal IEnumerable<string> SavedTags(Guid id)
    {
        string versions = Path.Combine(ProfileDirectory(id), "Versions");
        if (!Directory.Exists(versions)) yield break;
        foreach (string folder in Directory.EnumerateDirectories(versions))
        {
            if ((File.GetAttributes(folder) & FileAttributes.ReparsePoint) != 0) continue;
            string key = Path.GetFileName(folder);
            if (key.Length < 12) continue;
            string tag = key[..^11];
            if (ReleaseCatalog.ValidTag(tag) && TagKey(tag) == key) yield return tag;
        }
    }
    public string UserDirectory(Guid id) => Path.Combine(Data, "Users", id.ToString("N"));
    public string ShareRequest(Guid id) => Path.Combine(Data, "Sharing", id.ToString("N"));
    public string BuildDirectory(Profile profile, bool steam = false) =>
        Path.Combine(ProfileVersion(profile.Id, profile.Tag), !profile.Optimized ? "Build" : steam ? SteamBuildFolder : "Build-Optimized");
    public string BuildLog(string tag) => Path.Combine(Logs, $"{TagKey(tag)}.log");
    public string Image(Profile profile) => Path.Combine(ProfileDirectory(profile.Id), profile.ImageFile!);
    public Mutex CreateMutex() => new(false, $@"Local\MindustryHub-{Hash(Root.ToUpperInvariant())}");
    public static string TagKey(string tag)
    {
        if (!ReleaseCatalog.ValidTag(tag)) throw new ArgumentException(Tr("InvalidTag"), nameof(tag));
        return $"{tag}-{Hash(tag)[..10]}";
    }
    private static string Hash(string value) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(value)));
}

public sealed class HubStorage(HubPaths paths)
{
    public HubState State { get; private set; } = File.Exists(paths.State)
        ? AtomicJson.Read<HubState>(paths.State) ?? throw new IOException(Tr("ProfilesUnreadable"))
        : HubState.Empty();
    public IReadOnlyList<SharedUser> Users => State.Users ?? [];
    internal event Action? Changed;

    internal void ApplySync(List<Profile> profiles, List<SharedUser> users) => Save(State with
    {
        Profiles = profiles,
        Users = users,
        LastPlayed = profiles.Any(profile => profile.Id == State.LastPlayed) ? State.LastPlayed : null
    });

    public void SaveProfile(Profile profile, string? family = null)
    {
        if (profile.UserId is Guid id &&
            (Users.SingleOrDefault(user => user.Id == id) is not { } user || user.Family != family))
            throw new IOException(Tr("ChooseSameFamilyUser"));
        var profiles = State.Profiles.ToList();
        int index = profiles.FindIndex(item => item.Id == profile.Id);
        if (index < 0) profiles.Add(profile);
        else profiles[index] = profile;
        Save(State with { Profiles = profiles });
    }

    public void SaveUser(SharedUser user)
    {
        if (string.IsNullOrWhiteSpace(user.Name) || string.IsNullOrWhiteSpace(user.Family))
            throw new ArgumentException(Tr("EnterUserNameAndFamily"));
        if (Users.Any(item => item.Id != user.Id && item.Family == user.Family &&
            string.Equals(item.Name, user.Name, StringComparison.OrdinalIgnoreCase)))
            throw new IOException(Tr("DuplicateUserName"));
        var users = Users.ToList();
        int index = users.FindIndex(item => item.Id == user.Id);
        if (index < 0)
        {
            users.Add(user);
            Save(State with { Users = users });
            return;
        }
        var prior = users[index];
        if (prior.Family != user.Family) throw new IOException(Tr("UserFamilyFixed"));
        users[index] = user;
        var next = State with { Users = users };
        SharePart removed = prior.Shares & ~user.Shares;
        if (removed == SharePart.None) Save(next);
        else SharedSessions.DetachShares(paths, prior, removed, State.Profiles, () => Save(next));
    }

    internal SharedUser CopyUser(Guid id)
    {
        var source = Users.SingleOrDefault(user => user.Id == id) ?? throw new IOException(Tr("CopyUserMissing"));
        string name = CopyName(1);
        int number = 2;
        while (Users.Any(user => user.Family == source.Family && string.Equals(user.Name, name, StringComparison.OrdinalIgnoreCase)))
            name = CopyName(number++);
        var copy = source with { Id = Guid.NewGuid(), Name = name };
        string folder = paths.UserDirectory(copy.Id);
        try
        {
            SharedSessions.CopyData(paths, source.Id, copy.Id);
            SaveUser(copy);
            return copy;
        }
        catch
        {
            if (Directory.Exists(folder)) Directory.Delete(folder, true);
            throw;
        }

        string CopyName(int index)
        {
            string suffix = index == 1 ? Tr("CopySuffix") : Tr("NumberedCopy", index);
            int length = Math.Min(source.Name.Length, 60 - suffix.Length);
            if (length < source.Name.Length && length > 0 && char.IsHighSurrogate(source.Name[length - 1])) length--;
            return source.Name[..length].TrimEnd() + suffix;
        }
    }

    public void DeleteUser(Guid id)
    {
        var user = Users.SingleOrDefault(item => item.Id == id);
        if (user is null) return;
        var next = State with
        {
            Users = Users.Where(item => item.Id != id).ToList(),
            Profiles = State.Profiles.Select(profile => profile.UserId == id ? profile with { UserId = null } : profile).ToList()
        };
        SharedSessions.DetachShares(paths, user, user.Shares, State.Profiles, () => Save(next));
        string directory = paths.UserDirectory(id);
        if (Directory.Exists(directory)) Directory.Delete(directory, true);
    }

    public void SetLast(Guid id) => Save(State with { LastPlayed = id });
    public void SetAnimation(bool enabled) => Save(State with { AnimatedMenu = enabled });

    public void DeleteProfile(Guid id)
    {
        Save(State with
        {
            Profiles = State.Profiles.Where(profile => profile.Id != id).ToList(),
            LastPlayed = State.LastPlayed == id ? null : State.LastPlayed
        });
        string directory = paths.ProfileDirectory(id);
        if (Directory.Exists(directory)) Directory.Delete(directory, true);
    }

    private void Save(HubState value)
    {
        AtomicJson.Write(paths.State, value);
        State = value;
        Changed?.Invoke();
    }
}

internal static class AtomicJson
{
    private static readonly JsonSerializerOptions Options = new() { WriteIndented = true };

    public static T? Read<T>(string path)
    {
        try
        {
            return File.Exists(path) ? JsonSerializer.Deserialize<T>(File.ReadAllBytes(path), Options) : default;
        }
        catch (JsonException) { return default; }
    }

    public static void Write<T>(string path, T value)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        string temp = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            using (var stream = new FileStream(temp, FileMode.CreateNew))
            {
                JsonSerializer.Serialize(stream, value, Options);
                stream.Flush(true);
            }
            File.Move(temp, path, true);
        }
        finally { File.Delete(temp); }
    }
}
