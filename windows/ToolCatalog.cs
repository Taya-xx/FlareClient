using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Net.Http.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Hub;

internal enum ToolKind { Schematic, Map, Mod }

internal static class ToolKinds
{
    internal static string Folder(this ToolKind kind) => kind switch
    {
        ToolKind.Schematic => "schematics",
        ToolKind.Map => "maps",
        _ => "mods"
    };

    internal static string Label(this ToolKind kind) => kind switch
    {
        ToolKind.Schematic => "설계도",
        ToolKind.Map => "맵",
        _ => "모드"
    };

    internal static int CardColumns(this ToolKind kind) => kind == ToolKind.Mod ? 3 : 4;

    // Keep ordinary result pages filled to the end of the last row.
    internal static int PageSize(this ToolKind kind) => kind.CardColumns() * (kind == ToolKind.Mod ? 6 : 5);
}

internal sealed record ToolItem(ToolKind Kind, string Id, string Name, int Likes, int Downloads,
    string? Repository = null, string? Description = null, bool Mature = false)
{
    internal Uri Source => Repository is null
        ? new($"https://mindustry-tool.com/en/{Kind.Folder()}/{Id}")
        : new($"https://github.com/{Repository}");

    internal Uri Preview => Repository is null
        ? ToolCatalog.Api($"{Kind.Folder()}/{Id}/image.png?variant=preview&format=png")
        : new($"https://raw.githubusercontent.com/{Repository}/HEAD/icon.png");
}

internal sealed record ToolPage(ToolItem[] Items, int Total, int BrowseLimit = int.MaxValue);
internal sealed record ToolFile(string Extension, byte[] Bytes);

internal static partial class ToolCatalog
{
    private const int DownloadLimit = 96 * 1024 * 1024;
    internal static Uri Api(string path) => new("https://api.mindustry-tool.com/api/v4/" + path);
    private static Uri GitHub(string path) => new("https://api.github.com/" + path);

    internal static async Task<ToolPage> FindAsync(ToolKind kind, string search, string sort, int page, CancellationToken token)
    {
        string directory = kind.Folder();
        int pageSize = kind.PageSize();
        if (kind == ToolKind.Mod && search.Length == 0 && sort == "like_desc")
        {
            const string query = "tag=mindustry-mod";
            var entries = Json<RepositoryEntry[]>(Api($"{directory}?{query}&size={pageSize}&page={page}"), token);
            var count = Json<int>(Api($"{directory}/count?{query}"), token);
            await Task.WhenAll(entries, count);
            return new(ToMods(await entries), await count, 1000);
        }

        if (kind == ToolKind.Mod)
        {
            // Mindustry Tool lists GitHub repositories with this topic. Its listing endpoint has no text filter.
            string terms = Uri.EscapeDataString("topic:mindustry-mod in:name,description " +
                Regex.Replace(search, @"[^\p{L}\p{N}\s._-]", " "));
            string order = sort == "time_asc" ? "asc" : "desc";
            string field = sort == "like_desc" ? "stars" : "updated";
            var results = await Json<RepositorySearch>(GitHub($"search/repositories?q={terms}&sort={field}&order={order}&per_page={pageSize}&page={page + 1}"), token);
            return new(ToMods(results.Items), results.Total, 1000);
        }

        string filter = $"verification=VERIFIED&name={Uri.EscapeDataString(search)}";
        var listing = Json<WorkshopEntry[]>(Api($"{directory}?{filter}&sort={sort}&size={pageSize}&page={page}"), token);
        var total = Json<int>(Api($"{directory}/count?{filter}"), token);
        await Task.WhenAll(listing, total);
        return new((await listing).Where(entry => Guid.TryParse(entry.ItemId, out _))
            .Select(entry => new ToolItem(kind, entry.ItemId, PlainName(entry.Name), entry.Likes, entry.Downloads)).ToArray(),
            await total);
    }

    internal static async Task<ToolFile> DownloadAsync(ToolItem item, Profile profile, CancellationToken token)
    {
        if (item.Kind != ToolKind.Mod)
        {
            byte[] bytes = await ReadBytesAsync(Api($"{item.Kind.Folder()}/{item.Id}/data"), DownloadLimit, token);
            return new(item.Kind == ToolKind.Map ? ".msav" : ".msch", bytes);
        }

        string repo = item.Repository ?? throw new IOException("모드의 GitHub 저장소를 찾을 수 없습니다.");
        var releases = await Json<RepositoryRelease[]>(GitHub($"repos/{repo}/releases?per_page=12"), token);
        foreach (var release in releases.Where(entry => !entry.Draft).OrderBy(entry => entry.Prerelease))
        {
            var candidates = release.Assets.Where(asset => asset.Size is > 0 and <= DownloadLimit &&
                PackageName().IsMatch(asset.Name) &&
                Uri.TryCreate(asset.Download, UriKind.Absolute, out var uri) &&
                uri.Scheme == "https" && uri.Host == "github.com" &&
                uri.AbsolutePath.StartsWith($"/{repo}/releases/download/", StringComparison.OrdinalIgnoreCase));
            foreach (var asset in candidates.OrderBy(asset => !asset.Name.EndsWith(".jar", StringComparison.OrdinalIgnoreCase)))
            {
                byte[] bytes = await ReadBytesAsync(new(asset.Download), DownloadLimit, token);
                if (ReadMod(bytes) is { } mod && ToolInstall.SupportsBuild(profile, mod.Minimum))
                    return new(".zip", bytes); // Mindustry loads both JAR and ZIP through the same archive loader.
            }
        }

        byte[] source = await ReadBytesAsync(new($"https://codeload.github.com/{repo}/zip/HEAD"), DownloadLimit, token);
        if (ReadMod(source) is { Compiled: false } sourceMod && ToolInstall.SupportsBuild(profile, sourceMod.Minimum))
            return new(".zip", source);
        throw new IOException("선택한 버전에 적용할 수 있는 모드 ZIP 또는 JAR을 찾지 못했습니다.");
    }

    internal static async Task<byte[]> ReadBytesAsync(Uri address, int limit, CancellationToken token)
    {
        using var response = await ReleaseCatalog.Web.GetAsync(address, HttpCompletionOption.ResponseHeadersRead, token);
        response.EnsureSuccessStatusCode();
        if (response.Content.Headers.ContentLength > limit) throw new IOException("다운로드 파일이 너무 큽니다.");
        await using var input = await response.Content.ReadAsStreamAsync(token);
        using var output = new MemoryStream();
        var buffer = new byte[65536];
        for (int size; (size = await input.ReadAsync(buffer, token)) != 0;)
        {
            if (output.Length + size > limit) throw new IOException("다운로드 파일이 너무 큽니다.");
            output.Write(buffer, 0, size);
        }
        return output.ToArray();
    }

    private static ModInfo? ReadMod(byte[] bytes)
    {
        using var stream = new MemoryStream(bytes, false);
        return ReadMod(stream);
    }

    internal static ModInfo? ReadMod(Stream stream)
    {
        try
        {
            using var archive = new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: true);
            var entries = archive.Entries.Where(entry => !entry.FullName.StartsWith("__MACOSX/", StringComparison.Ordinal)).ToArray();
            var metadata = entries.FirstOrDefault(entry => IsModMetadata(entry.FullName));
            if (metadata is null)
            {
                string[] roots = entries.Select(entry => entry.FullName.Split('/')[0]).Distinct().ToArray();
                if (roots is [var root])
                    metadata = entries.FirstOrDefault(entry => entry.FullName.StartsWith(root + "/", StringComparison.Ordinal) &&
                        IsModMetadata(entry.FullName[(root.Length + 1)..]));
            }
            if (metadata is null || metadata.Length > 64 * 1024) return null;
            using var reader = new StreamReader(metadata.Open());
            string info = reader.ReadToEnd();
            string minimum = MinimumBuild().Match(info).Groups[1].Value;
            bool java = JavaMod().IsMatch(info);
            bool hasClasses = entries.Any(entry => entry.FullName.EndsWith(".class", StringComparison.OrdinalIgnoreCase));
            if (java && !hasClasses) return null;
            return new(minimum, java || hasClasses);
        }
        catch (InvalidDataException) { return null; }
    }

    private static bool IsModMetadata(string name) => name is "mod.json" or "mod.hjson";
    private static async Task<T> Json<T>(Uri address, CancellationToken token) =>
        await ReleaseCatalog.Web.GetFromJsonAsync<T>(address, token)
        ?? throw new IOException("목록 응답이 비어 있습니다.");

    private static ToolItem[] ToMods(RepositoryEntry[] entries) => entries
        .Where(entry => !entry.Private && RepositoryName().IsMatch(entry.Repository))
        .Select(entry => new ToolItem(ToolKind.Mod, entry.Id.ToString(System.Globalization.CultureInfo.InvariantCulture),
            PlainName(entry.Name), entry.Stars, 0, entry.Repository, entry.Description,
            entry.Topics?.Contains("nsfw", StringComparer.OrdinalIgnoreCase) ?? false)).ToArray();

    private static string PlainName(string name)
    {
        string clean = string.Join(" ", ColorCode().Replace(name, "").Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));
        return clean.Length == 0 ? "이름 없음" : clean;
    }

    internal sealed record ModInfo(string Minimum, bool Compiled);
    private sealed record WorkshopEntry(string ItemId, string Name, int Likes, int Downloads);
    private sealed record RepositoryEntry(long Id, string Name, bool Private, string? Description,
        [property: JsonPropertyName("full_name")] string Repository,
        [property: JsonPropertyName("stargazers_count")] int Stars,
        string[]? Topics);
    private sealed record RepositorySearch(RepositoryEntry[] Items, [property: JsonPropertyName("total_count")] int Total);
    private sealed record RepositoryRelease(bool Draft, bool Prerelease, RepositoryAsset[] Assets);
    private sealed record RepositoryAsset(string Name, long Size, [property: JsonPropertyName("browser_download_url")] string Download);

    [GeneratedRegex(@"\A[A-Za-z0-9_][A-Za-z0-9_.-]*/[A-Za-z0-9_][A-Za-z0-9_.-]*\z")]
    private static partial Regex RepositoryName();
    [GeneratedRegex(@"\.(?:jar|zip)\z", RegexOptions.IgnoreCase)]
    private static partial Regex PackageName();
    [GeneratedRegex(@"[""']?minGameVersion[""']?\s*:\s*[""']?v?(\d+(?:\.\d+)?)", RegexOptions.IgnoreCase)]
    private static partial Regex MinimumBuild();
    [GeneratedRegex(@"[""']?(?:java[""']?\s*:\s*true|main[""']?\s*:\s*[""']?[\w.]+)", RegexOptions.IgnoreCase)]
    private static partial Regex JavaMod();
    [GeneratedRegex(@"\[(?:[a-z][a-z0-9-]*|#[0-9a-f]{3,8})?\]", RegexOptions.IgnoreCase)]
    private static partial Regex ColorCode();
}
