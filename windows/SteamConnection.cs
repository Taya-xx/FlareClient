using System.Diagnostics;
using System.IO;
using Microsoft.Win32;

namespace Hub;

using static Hub.HubText;

internal static class SteamConnection
{
    private const string MindustryAppId = "1127400";

    private static string Preference(HubPaths paths) => Path.Combine(paths.Data, "steam.json");

    internal static bool IsLinked(HubPaths paths) => AtomicJson.Read<bool>(Preference(paths));

    internal static void SetLinked(HubPaths paths, bool linked) => AtomicJson.Write(Preference(paths), linked);

    internal static bool UseFor(HubPaths paths, Profile profile) => profile.Optimized && IsLinked(paths);

    internal static void RequireSignIn()
    {
        if (!SignedIn()) throw new IOException(Tr("SteamSignInRequired"));
    }

    internal static async Task EnsureSignInAsync(CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (SignedIn()) return;

        using var steam = Registry.CurrentUser.OpenSubKey(@"Software\Valve\Steam");
        string? executable = steam?.GetValue("SteamExe") as string;
        if (executable is null && steam?.GetValue("SteamPath") is string root)
            executable = Path.Combine(root, "steam.exe");
        if (!File.Exists(executable)) throw new IOException(Tr("SteamMissing"));
        using var started = Process.Start(new ProcessStartInfo(executable!) { UseShellExecute = true });

        using var wait = CancellationTokenSource.CreateLinkedTokenSource(token);
        wait.CancelAfter(TimeSpan.FromMinutes(2));
        try
        {
            while (!SignedIn()) await Task.Delay(500, wait.Token);
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested)
        {
            throw new IOException(Tr("SteamSignInRequired"));
        }
    }

    internal static bool SignedIn()
    {
        using var active = Registry.CurrentUser.OpenSubKey(@"Software\Valve\Steam\ActiveProcess");
        if (active?.GetValue("ActiveUser") is not int user || user == 0 ||
            active.GetValue("pid") is not int pid || pid <= 0) return false;

        try
        {
            using var steam = Process.GetProcessById(pid);
            using var launcher = Process.GetCurrentProcess();
            return !steam.HasExited && steam.SessionId == launcher.SessionId &&
                steam.ProcessName.Equals("steam", StringComparison.OrdinalIgnoreCase);
        }
        catch (ArgumentException) { return false; }
        catch (InvalidOperationException) { return false; }
        catch (System.ComponentModel.Win32Exception) { return false; }
    }

    internal static string PrepareLaunchDirectory(string runtime)
    {
        RequireSignIn();
        string directory = Directory.CreateDirectory(Path.Combine(runtime, "Steam")).FullName;
        File.WriteAllText(Path.Combine(directory, "steam_appid.txt"), MindustryAppId + "\n");
        return directory;
    }
}
