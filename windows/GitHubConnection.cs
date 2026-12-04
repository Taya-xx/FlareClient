using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Hub;

internal sealed record GitHubDeviceCode(string Code, string UserCode, string VerificationUrl, int Expires, int Interval);
internal sealed record GitHubAccount(string Login, string AvatarUrl);
internal sealed record GitHubSession(string Token, GitHubAccount Account, string Repository);
internal sealed record GitHubFile(byte[]? Bytes, string? Sha);

internal sealed class GitHubConnection(HubPaths paths)
{
    internal const string DistributionRepository = "Taya-xx/MindustryLauncher";
    private const string DeviceScope = "read:user repo";
    private static readonly HttpClient Web = new() { Timeout = TimeSpan.FromSeconds(90) };
    private string SessionPath => Path.Combine(paths.Data, "GitHub", "connection.bin");
    private string ClientPath => Path.Combine(paths.Data, "GitHub", "client-id.txt");

    internal string ClientId => (Environment.GetEnvironmentVariable("MINDUSTRY_LAUNCHER_GITHUB_CLIENT_ID")
        ?? (File.Exists(ClientPath) ? File.ReadAllText(ClientPath) : null)
        ?? ReadBundledClient() ?? "").Trim();

    internal void SaveClientId(string value)
    {
        if (value.Length < 8 || value.Length > 100 || value.Any(c => !char.IsAsciiLetterOrDigit(c)))
            throw new IOException("GitHub OAuth Client ID를 확인해 주세요.");
        Directory.CreateDirectory(Path.GetDirectoryName(ClientPath)!);
        File.WriteAllText(ClientPath, value);
    }

    internal GitHubSession? ReadSession()
    {
        if (!File.Exists(SessionPath)) return null;
        try
        {
            byte[] bytes = ProtectedData.Unprotect(File.ReadAllBytes(SessionPath), null, DataProtectionScope.CurrentUser);
            try { return JsonSerializer.Deserialize<GitHubSession>(bytes); }
            finally { CryptographicOperations.ZeroMemory(bytes); }
        }
        catch (CryptographicException) { return null; }
        catch (JsonException) { return null; }
    }

    internal void SaveSession(GitHubSession session)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(SessionPath)!);
        byte[] bytes = JsonSerializer.SerializeToUtf8Bytes(session);
        try
        {
            byte[] encrypted = ProtectedData.Protect(bytes, null, DataProtectionScope.CurrentUser);
            string stage = SessionPath + ".tmp";
            try
            {
                File.WriteAllBytes(stage, encrypted);
                File.Move(stage, SessionPath, overwrite: true);
            }
            finally { File.Delete(stage); }
        }
        finally { CryptographicOperations.ZeroMemory(bytes); }
    }

    internal void LogOut() => File.Delete(SessionPath);

    internal static async Task<GitHubDeviceCode> StartAsync(string clientId, CancellationToken token)
    {
        using var result = await PostDeviceAsync("login/device/code",
            [new("client_id", clientId), new("scope", DeviceScope)], token);
        var json = result.RootElement;
        if (json.TryGetProperty("error", out var error))
            throw new IOException(error.GetString() == "device_flow_disabled"
                ? "GitHub OAuth 앱 설정에서 Device Flow를 켜 주세요." : "GitHub OAuth Client ID를 확인해 주세요.");
        string code = json.GetProperty("device_code").GetString()!;
        string userCode = json.GetProperty("user_code").GetString()!;
        return new(code, userCode, "https://github.com/login/device", json.GetProperty("expires_in").GetInt32(),
            json.GetProperty("interval").GetInt32());
    }

    internal static async Task<string> WaitForTokenAsync(string clientId, GitHubDeviceCode device, CancellationToken token)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(device.Expires));
        int interval = Math.Max(5, device.Interval);
        try
        {
            while (true)
            {
                await Task.Delay(TimeSpan.FromSeconds(interval), deadline.Token);
                using var result = await PostDeviceAsync("login/oauth/access_token",
                    [new("client_id", clientId), new("device_code", device.Code),
                     new("grant_type", "urn:ietf:params:oauth:grant-type:device_code")], deadline.Token);
                var json = result.RootElement;
                if (json.TryGetProperty("access_token", out var access)) return access.GetString()!;
                string? error = json.GetProperty("error").GetString();
                if (error == "authorization_pending") continue;
                if (error == "slow_down") { interval += 5; continue; }
                throw new IOException(error == "access_denied" ? "GitHub 로그인이 거부되었습니다." : "GitHub 인증이 만료되었습니다.");
            }
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested)
        {
            throw new IOException("GitHub 인증 시간이 초과되었습니다.");
        }
    }

    internal static async Task<GitHubAccount> GetAccountAsync(string access, CancellationToken token)
    {
        using var response = await SendAsync("user", access, cancellation: token);
        Verify(response);
        using var json = await JsonDocument.ParseAsync(await response.Content.ReadAsStreamAsync(token), cancellationToken: token);
        return new(json.RootElement.GetProperty("login").GetString()!, json.RootElement.GetProperty("avatar_url").GetString()!);
    }

    internal static async Task<List<string>> ListRepositoriesAsync(string access, CancellationToken token)
    {
        List<string> repositories = [];
        for (int page = 1; ; page++)
        {
            using var response = await SendAsync($"user/repos?visibility=private&affiliation=owner,collaborator,organization_member&per_page=100&page={page}",
                access, cancellation: token);
            Verify(response);
            using var json = await JsonDocument.ParseAsync(await response.Content.ReadAsStreamAsync(token), cancellationToken: token);
            foreach (var repo in json.RootElement.EnumerateArray())
            {
                string name = repo.GetProperty("full_name").GetString()!;
                if (repo.GetProperty("private").GetBoolean() && !repo.GetProperty("archived").GetBoolean() &&
                    repo.TryGetProperty("permissions", out var permissions) && permissions.GetProperty("push").GetBoolean() &&
                    !name.Equals(DistributionRepository, StringComparison.OrdinalIgnoreCase))
                    repositories.Add(name);
            }
            if (json.RootElement.GetArrayLength() < 100) return repositories;
        }
    }

    internal static async Task CheckRepositoryAsync(GitHubSession session, CancellationToken token)
    {
        using var response = await SendAsync("repos/" + RepositoryPath(session.Repository), session.Token, cancellation: token);
        Verify(response);
        using var json = await JsonDocument.ParseAsync(await response.Content.ReadAsStreamAsync(token), cancellationToken: token);
        if (!json.RootElement.GetProperty("private").GetBoolean())
            throw new IOException("저장 데이터의 동기화에는 비공개 GitHub 저장소를 연결해 주세요.");
    }

    internal static async Task<GitHubFile> ReadFileAsync(GitHubSession session, string path, CancellationToken token)
    {
        string prefix = "repos/" + RepositoryPath(session.Repository);
        using var response = await SendAsync($"{prefix}/contents/{path}", session.Token,
            "application/vnd.github.object+json", cancellation: token);
        if (response.StatusCode == HttpStatusCode.NotFound) return new(null, null);
        Verify(response);
        using var json = await JsonDocument.ParseAsync(await response.Content.ReadAsStreamAsync(token), cancellationToken: token);
        var file = json.RootElement;
        string sha = file.GetProperty("sha").GetString()!;
        if (sha.Length != 40 || sha.Any(c => !char.IsAsciiHexDigit(c)) || file.GetProperty("size").GetInt64() > SyncArchive.Limit)
            throw new IOException("GitHub 동기화 파일의 크기 또는 형식이 올바르지 않습니다.");
        if (file.GetProperty("encoding").GetString() == "base64")
            return new(Convert.FromBase64String(file.GetProperty("content").GetString()!), sha);
        using var raw = await SendAsync($"{prefix}/git/blobs/{sha}", session.Token, "application/vnd.github.raw+json", cancellation: token);
        Verify(raw);
        return new(await ReadBoundedAsync(raw, token), sha);
    }

    internal static async Task<bool> WriteFileAsync(GitHubSession session, string path, byte[] archive, string? sha, CancellationToken token)
    {
        if (archive.Length > SyncArchive.Limit) throw new IOException("압축된 GitHub 동기화 파일이 48MiB를 넘습니다.");
        object body = sha is null
            ? new { message = "Sync Mindustry Launcher data", content = Convert.ToBase64String(archive) }
            : new { message = "Sync Mindustry Launcher data", content = Convert.ToBase64String(archive), sha };
        using var response = await SendAsync($"repos/{RepositoryPath(session.Repository)}/contents/{path}", session.Token,
            verb: HttpMethod.Put, body: body, cancellation: token);
        if (response.StatusCode is HttpStatusCode.Conflict or HttpStatusCode.UnprocessableEntity) return false;
        Verify(response);
        return true;
    }

    private static async Task<JsonDocument> PostDeviceAsync(string path, KeyValuePair<string, string>[] arguments, CancellationToken token)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, "https://github.com/" + path);
        request.Headers.Accept.Add(new("application/json"));
        request.Headers.UserAgent.ParseAdd("Mindustry-Launcher/1");
        request.Content = new FormUrlEncodedContent(arguments);
        using var response = await Web.SendAsync(request, token);
        return JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync(token));
    }

    private static async Task<HttpResponseMessage> SendAsync(string path, string access,
        string accept = "application/vnd.github+json", HttpMethod? verb = null, object? body = null, CancellationToken cancellation = default)
    {
        using var request = new HttpRequestMessage(verb ?? HttpMethod.Get, "https://api.github.com/" + path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", access);
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue(accept));
        request.Headers.UserAgent.ParseAdd("Mindustry-Launcher/1");
        request.Headers.Add("X-GitHub-Api-Version", "2022-11-28");
        request.Headers.CacheControl = new CacheControlHeaderValue { NoCache = true };
        if (body is not null) request.Content = JsonContent.Create(body);
        return await Web.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cancellation);
    }

    private static void Verify(HttpResponseMessage response)
    {
        if (response.IsSuccessStatusCode) return;
        throw new IOException(response.StatusCode switch
        {
            HttpStatusCode.Unauthorized => "GitHub 인증이 만료되었습니다. 설정에서 다시 로그인해 주세요.",
            HttpStatusCode.Forbidden => "GitHub 저장소에 대한 접근 권한 또는 API 한도를 확인해 주세요.",
            _ => $"GitHub 요청 실패 ({(int)response.StatusCode})"
        });
    }

    private static string RepositoryPath(string value)
    {
        var parts = value.Split('/');
        if (parts.Length != 2 || parts.Any(part => part.Length == 0 || part is "." or ".." ||
            part.Any(c => !char.IsAsciiLetterOrDigit(c) && c is not ('-' or '_' or '.'))) ||
            value.Equals(DistributionRepository, StringComparison.OrdinalIgnoreCase))
            throw new IOException("별도의 동기화 저장소를 선택해 주세요.");
        return string.Join('/', parts.Select(Uri.EscapeDataString));
    }

    private static async Task<byte[]> ReadBoundedAsync(HttpResponseMessage response, CancellationToken token)
    {
        using var input = await response.Content.ReadAsStreamAsync(token);
        using var output = new MemoryStream();
        byte[] buffer = new byte[65536];
        int read;
        while ((read = await input.ReadAsync(buffer, token)) > 0)
        {
            if (output.Length + read > SyncArchive.Limit) throw new IOException("GitHub 동기화 파일이 48MiB를 넘습니다.");
            output.Write(buffer, 0, read);
        }
        return output.ToArray();
    }

    private static string? ReadBundledClient()
    {
        using var resource = typeof(GitHubConnection).Assembly.GetManifestResourceStream("Launcher.GitHubClient");
        if (resource is null) return null;
        using var text = new StreamReader(resource, Encoding.UTF8);
        return text.ReadToEnd();
    }
}
