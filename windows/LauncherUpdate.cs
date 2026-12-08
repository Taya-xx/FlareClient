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

using static Hub.HubText;

internal sealed partial class HubWindow
{
    private bool checkingLauncherUpdate;

    private async Task CheckReleaseAsync(bool manual = false, StartupScreen? startup = null, Func<Task>? reveal = null)
    {
        if (checkingLauncherUpdate)
        {
            if (manual) Notice(Tr("CheckingLauncherUpdate"));
            return;
        }
        checkingLauncherUpdate = true;
        string? stage = null;
        try
        {
            Status(Tr("CheckingLauncherUpdate"));
            var token = lifetime.Token;
            stage = await LauncherUpdate.PrepareAsync(paths.Root, version => Status(Tr("DownloadingUpdate", version)), token,
                reportLookupFailure: manual, extracting: () => Status(Tr("PreparingLauncherUpdate")));
            if (stage is null)
            {
                if (manual) Notice(Tr("LauncherUpToDate", LauncherUpdate.Version));
                return;
            }
            if (!CanInstallUpdate() && reveal is not null)
            {
                await reveal();
                startup = null;
            }
            while (!CanInstallUpdate()) await Task.Delay(600, token);
            token.ThrowIfCancellationRequested();
            Status(Tr("InstallingLauncherUpdate"));
            LauncherUpdate.Install(stage);
            stage = null;
            Close();
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (Exception ex) when (ex is IOException or HttpRequestException or Win32Exception or UnauthorizedAccessException or OperationCanceledException)
        {
            Notice(Tr("UpdateFailed", ex.Message));
        }
        finally
        {
            checkingLauncherUpdate = false;
            if (stage is not null) LauncherUpdate.RemoveStage(stage);
        }

        void Status(string message)
        {
            if (startup is not null) startup.Report(message);
            else if (manual) Notice(message);
        }
    }

    private bool CanInstallUpdate() => currentPage is Page.Home or Page.Settings && !localOperation &&
        currentBuild is null && !loginInProgress && !storage.State.Profiles.Any(builder.ProfileRunning) &&
        !storage.Users.Any(user => SharedSessions.UserPending(paths, user.Id));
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

    internal static async Task<string?> PrepareAsync(string root, Action<int> downloading, CancellationToken token,
        bool reportLookupFailure = false, Action? extracting = null)
    {
        Update? update = await FindAsync(token, reportLookupFailure);
        if (update is null) return null;
        downloading(update.Version);
        string stage = Path.Combine(root, $".launcher-update-{Guid.NewGuid():N}");
        Directory.CreateDirectory(stage);
        try
        {
            string archive = Path.Combine(stage, "release.zip");
            await DownloadAsync(update, archive, token);
            extracting?.Invoke();
            await Task.Run(() => Extract(archive, stage, token), token);
            File.Delete(archive);
            using var installer = Assembly.GetExecutingAssembly().GetManifestResourceStream("Launcher.InstallUpdate")
                ?? throw new IOException(Tr("UpdateScriptMissing"));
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

    private static async Task<Update?> FindAsync(CancellationToken token, bool reportLookupFailure)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(8));
        try
        {
            using var response = await ReleaseCatalog.Web.GetAsync(Latest, timeout.Token);
            response.EnsureSuccessStatusCode();
            using var data = JsonDocument.Parse(await response.Content.ReadAsStreamAsync(timeout.Token));
            var release = data.RootElement;
            string? tag = release.GetProperty("tag_name").GetString();
            if (tag is null || !Regex.IsMatch(tag, @"\Av[1-9][0-9]*\z") ||
                !int.TryParse(tag.AsSpan(1), out int version)) throw new IOException(Tr("UpdateReleaseUnreadable"));
            if (version <= Version) return null;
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
            throw new IOException(Tr("UpdateReleaseUnreadable"));
        }
        catch (Exception ex) when (!token.IsCancellationRequested &&
            ex is IOException or HttpRequestException or OperationCanceledException or JsonException or KeyNotFoundException or InvalidOperationException or FormatException)
        {
            if (!reportLookupFailure) return null;
            if (ex is IOException or HttpRequestException) throw;
            throw new IOException(Tr("UpdateReleaseUnreadable"), ex);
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
            if (total > update.Size) throw new IOException(Tr("UpdateSizeMismatch"));
            digest.AppendData(buffer, 0, count);
            await output.WriteAsync(buffer.AsMemory(0, count), stop);
        }
        if (total != update.Size || !digest.GetHashAndReset().AsSpan().SequenceEqual(update.Digest))
            throw new IOException(Tr("UpdateHashMismatch"));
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
                throw new IOException(Tr("InvalidUpdatePackage"));
            entry.ExtractToFile(Path.Combine(stage, name));
        }
        if (!names.Contains(Executable)) throw new IOException(Tr("UpdateExecutableMissing"));
    }

    internal static void Install(string stage)
    {
        string powershell = Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe");
        var start = new ProcessStartInfo(powershell) { CreateNoWindow = true, UseShellExecute = false };
        foreach (string arg in new[] { "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File",
            Path.Combine(stage, "install.ps1"), "-SourcePid", Environment.ProcessId.ToString() })
            start.ArgumentList.Add(arg);
        using var process = Process.Start(start) ?? throw new IOException(Tr("UpdateInstallerFailed"));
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
