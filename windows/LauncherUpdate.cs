using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Reflection;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Hub;

internal sealed partial class HubWindow
{
    internal void CheckReleaseOnStartup()
    {
        if (LauncherUpdate.Version > 0) Loaded += async (_, _) => await CheckReleaseAsync();
    }

    private async Task CheckReleaseAsync()
    {
        string? stage = null;
        try
        {
            var token = lifetime.Token;
            stage = await LauncherUpdate.PrepareAsync(paths.Root, version =>
                Notice($"Mindustry Launcher v{version} 다운로드 중…"), token);
            if (stage is null) return;
            while (currentPage != Page.Home || localOperation || currentBuild is not null || loginInProgress ||
                storage.State.Profiles.Any(builder.ProfileRunning) ||
                storage.Users.Any(user => SharedSessions.UserPending(paths, user.Id)))
                await Task.Delay(600, token);
            token.ThrowIfCancellationRequested();
            LauncherUpdate.Install(stage);
            stage = null;
            Close();
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (Exception ex) when (ex is IOException or HttpRequestException or Win32Exception or UnauthorizedAccessException or OperationCanceledException)
        {
            Notice($"Launcher 업데이트를 적용할 수 없습니다 · {ex.Message}");
        }
        finally { if (stage is not null) LauncherUpdate.RemoveStage(stage); }
    }
}

internal static class LauncherUpdate
{
    private const string Executable = "Mindustry Launcher.exe";
    private const long Limit = 512L * 1024 * 1024;
    private const string Releases = "https://github.com/" + GitHubConnection.DistributionRepository + "/releases/download/";
    private const string Latest = "https://api.github.com/repos/" + GitHubConnection.DistributionRepository + "/releases/latest";

    internal static int Version { get; } = int.TryParse(Assembly.GetExecutingAssembly().GetCustomAttributes<AssemblyMetadataAttribute>()
        .FirstOrDefault(attribute => attribute.Key == "LauncherReleaseVersion")?.Value, out int number) ? number : 0;

    private sealed record Update(int Version, string Url, long Size, byte[] Digest);

    internal static async Task<string?> PrepareAsync(string root, Action<int> downloading, CancellationToken token)
    {
        Update? update = await FindAsync(token);
        if (update is null) return null;
        downloading(update.Version);
        string stage = Path.Combine(root, $".launcher-update-{Guid.NewGuid():N}");
        Directory.CreateDirectory(stage);
        try
        {
            string archive = Path.Combine(stage, "release.zip");
            await DownloadAsync(update, archive, token);
            await Task.Run(() => Extract(archive, stage, token), token);
            File.Delete(archive);
            using var installer = Assembly.GetExecutingAssembly().GetManifestResourceStream("Launcher.InstallUpdate")
                ?? throw new IOException("업데이트 설치 스크립트가 없습니다.");
            using var output = File.Create(Path.Combine(stage, "install.ps1"));
            installer.CopyTo(output);
            return stage;
        }
        catch
        {
            RemoveStage(stage);
            throw;
        }
    }

    private static async Task<Update?> FindAsync(CancellationToken token)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(8));
        try
        {
            using var response = await ReleaseCatalog.Web.GetAsync(Latest, timeout.Token);
            if (!response.IsSuccessStatusCode) return null;
            using var data = JsonDocument.Parse(await response.Content.ReadAsStreamAsync(timeout.Token));
            var release = data.RootElement;
            string? tag = release.GetProperty("tag_name").GetString();
            if (tag is null || !Regex.IsMatch(tag, @"\Av[1-9][0-9]*\z") ||
                !int.TryParse(tag.AsSpan(1), out int version) || version <= Version) return null;
            string name = $"Mindustry-Launcher-{tag}-Windows-x64.zip";
            string url = Releases + tag + "/" + name;
            foreach (var asset in release.GetProperty("assets").EnumerateArray())
            {
                if (asset.GetProperty("name").GetString() != name || asset.GetProperty("browser_download_url").GetString() != url)
                    continue;
                string? digest = asset.GetProperty("digest").GetString();
                long size = asset.GetProperty("size").GetInt64();
                if (size > 0 && size <= Limit && digest is not null && Regex.IsMatch(digest, @"\Asha256:[0-9a-fA-F]{64}\z"))
                    return new(version, url, size, Convert.FromHexString(digest[7..]));
            }
            return null;
        }
        catch (Exception ex) when (!token.IsCancellationRequested &&
            ex is HttpRequestException or OperationCanceledException or JsonException or KeyNotFoundException or InvalidOperationException or FormatException)
        {
            return null;
        }
    }

    private static async Task DownloadAsync(Update update, string target, CancellationToken token)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromMinutes(5));
        var stop = timeout.Token;
        using var response = await ReleaseCatalog.Web.GetAsync(update.Url, HttpCompletionOption.ResponseHeadersRead, stop);
        response.EnsureSuccessStatusCode();
        await using var input = await response.Content.ReadAsStreamAsync(stop);
        await using var output = File.Create(target);
        using var digest = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        byte[] buffer = new byte[128 * 1024];
        long total = 0;
        for (int count; (count = await input.ReadAsync(buffer, stop)) > 0;)
        {
            total += count;
            if (total > update.Size) throw new IOException("GitHub의 업데이트 파일 크기가 일치하지 않습니다.");
            digest.AppendData(buffer, 0, count);
            await output.WriteAsync(buffer.AsMemory(0, count), stop);
        }
        if (total != update.Size || !digest.GetHashAndReset().AsSpan().SequenceEqual(update.Digest))
            throw new IOException("GitHub의 업데이트 파일 해시가 일치하지 않습니다.");
    }

    private static void Extract(string archive, string stage, CancellationToken token)
    {
        using var files = ZipFile.OpenRead(archive);
        HashSet<string> names = new(StringComparer.OrdinalIgnoreCase);
        long total = 0;
        foreach (var entry in files.Entries)
        {
            token.ThrowIfCancellationRequested();
            string name = entry.FullName;
            total += entry.Length;
            if (total > Limit || !names.Add(name) ||
                (name != Executable && !Regex.IsMatch(name, @"\A[A-Za-z0-9][A-Za-z0-9._-]*\.dll\z")))
                throw new IOException("Windows 업데이트 묶음의 파일 구성이 올바르지 않습니다.");
            entry.ExtractToFile(Path.Combine(stage, name));
        }
        if (!names.Contains(Executable)) throw new IOException("Windows 업데이트 묶음에 실행 파일이 없습니다.");
    }

    internal static void Install(string stage)
    {
        string powershell = Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe");
        var start = new ProcessStartInfo(powershell) { CreateNoWindow = true, UseShellExecute = false };
        foreach (string arg in new[] { "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File",
            Path.Combine(stage, "install.ps1"), "-SourcePid", Environment.ProcessId.ToString() })
            start.ArgumentList.Add(arg);
        using var process = Process.Start(start) ?? throw new IOException("Windows 업데이트 설치를 시작할 수 없습니다.");
    }

    internal static void RemoveStage(string stage)
    {
        try
        {
            foreach (string file in Directory.EnumerateFiles(stage)) File.Delete(file);
            Directory.Delete(stage);
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }
}
