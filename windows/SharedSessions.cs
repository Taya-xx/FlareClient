using System.Diagnostics;
using System.IO;

namespace Hub;

using static Hub.HubText;

internal static class SharedSessions
{
    private sealed record LaunchRequest(Guid ProfileId, string Tag, Guid UserId, bool Optimized = false, bool Steam = false);
    private sealed record LaunchResult(int Pid, string? Error);
    private sealed record Journal(Profile Profile, SharedUser User, long PreparedUtc);
    private sealed record Initialized(SharePart Parts);
    private sealed record Pending(Guid UserId, long PreparedUtc, string? Session = null);

    private static string ProfileMarker(HubPaths paths, Guid id) => Path.Combine(paths.ProfileDirectory(id), "sharing.json");
    internal static bool ProfilePending(HubPaths paths, Guid id)
    {
        string marker = ProfileMarker(paths, id);
        if (!File.Exists(marker)) return false;
        var pending = AtomicJson.Read<Pending>(marker);
        if (pending is null) return true;
        string? session = pending.Session ?? "Active";
        if (session != "Active" && !IsRunName(session)) return true;
        return !Completed(Path.Combine(paths.UserDirectory(pending.UserId), session));
    }
    internal static bool UserPending(HubPaths paths, Guid id) =>
        SessionDirectories(paths.UserDirectory(id)).Any(directory => !Completed(directory));
    internal static string ErrorLog(HubPaths paths, Guid id) => Path.Combine(paths.UserDirectory(id), "last-error.txt");

    internal static void CopyData(HubPaths paths, Guid source, Guid copy)
    {
        string root = paths.UserDirectory(source);
        if (!Directory.Exists(root)) return;
        using var lease = GetLease(root);
        if (UserPending(paths, source))
            throw new IOException(Tr("FinishBeforeCopy"));
        string data = Path.Combine(root, "Data");
        string destination = paths.UserDirectory(copy);
        if (Directory.Exists(data))
        {
            if ((File.GetAttributes(data) & FileAttributes.ReparsePoint) != 0)
                throw new IOException(Tr("ShareFolderLink"));
            ShareData.CopyTree(data, Path.Combine(destination, "Data"));
        }
        ToolInstall.CopyUserContent(root, destination);
    }

    internal static void UpdateToolContent(HubPaths paths, Guid user, Action<string> update)
    {
        string root = Directory.CreateDirectory(paths.UserDirectory(user)).FullName;
        using var lease = GetLease(root);
        if (UserPending(paths, user))
            throw new IOException(Tr("FinishBeforeApplying"));
        update(root);
    }

    internal static void DetachShares(HubPaths paths, SharedUser user, SharePart removed,
        IReadOnlyList<Profile> profiles, Action commit)
    {
        string root = Directory.CreateDirectory(paths.UserDirectory(user.Id)).FullName;
        using var lease = GetLease(root);
        var builder = new SourceBuilder(paths);
        if (RecoverAll(paths, builder, root)) ClearErrorLog(ErrorLog(paths, user.Id));

        var linked = profiles.Where(profile => profile.UserId == user.Id).ToArray();
        if (linked.Any(builder.ProfileRunning)) throw new IOException(Tr("StopBeforeChangingShares"));
        string shared = Path.Combine(root, "Data");
        SharePart parts = removed != SharePart.None && linked.Length > 0 ? removed & ReadInitialized(shared) : SharePart.None;
        if (parts != SharePart.None)
        {
            var groups = new ReleaseCatalog(paths.Catalog).All.ToDictionary(release => release.Tag, release => release.Group);
            var source = new GameDataPaths(Game(shared), Home(shared));
            foreach (var profile in linked)
            {
                foreach (string tag in paths.SavedTags(profile.Id).Append(profile.Tag).Distinct(StringComparer.Ordinal))
                {
                    if (!ReleaseCatalog.ValidTag(tag) || GroupFor(tag, groups) != user.Family) continue;
                    var version = profile with { Tag = tag };
                    var target = GameDataPaths.ForProfile(version, builder.GameDirectory(version),
                        Path.Combine(builder.GameRuntime(version), "home"));
                    ShareData.Transfer(source, target, parts);
                }
            }
        }
        commit();
    }

    private static string GroupFor(string tag, IReadOnlyDictionary<string, string> groups) =>
        groups.GetValueOrDefault(tag) ?? new Release(tag, null, default, false).Group;

    private static SharePart ReadInitialized(string shared)
    {
        string path = Path.Combine(shared, "initialized.json");
        return File.Exists(path)
            ? (AtomicJson.Read<Initialized>(path) ?? throw new IOException(Tr("ShareJournalUnreadable"))).Parts
            : SharePart.None;
    }

    internal static bool RecoverUser(HubPaths paths, Guid id)
    {
        if (!new HubStorage(paths).Users.Any(user => user.Id == id))
            throw new IOException(Tr("RecoveryUserMissing"));
        string root = paths.UserDirectory(id);
        if (!Directory.Exists(root)) return false;
        using var lease = GetLease(root);
        bool pending = RecoverAll(paths, new SourceBuilder(paths), root);
        if (pending) ClearErrorLog(ErrorLog(paths, id));
        return pending;
    }

    internal sealed class RecoveryException(Guid userId, Exception error) : IOException(error.Message, error)
    {
        internal Guid UserId { get; } = userId;
    }

    internal static bool PrepareForSync(HubPaths paths, SourceBuilder builder, IReadOnlyList<Profile> profiles,
        IReadOnlyList<SharedUser> users, CancellationToken token)
    {
        if (profiles.Any(builder.GameRunning)) return false;
        foreach (var user in users)
        {
            token.ThrowIfCancellationRequested();
            if (!UserPending(paths, user.Id)) continue;
            string root = paths.UserDirectory(user.Id);
            try
            {
                using var lease = TryOpenLease(root);
                if (lease is null) return false;
                if (RecoverAll(paths, builder, root)) ClearErrorLog(ErrorLog(paths, user.Id));
            }
            catch (Exception ex)
            {
                WriteErrorLog(ErrorLog(paths, user.Id), ex);
                throw new RecoveryException(user.Id, ex);
            }
        }
        if (profiles.Any(profile => ProfilePending(paths, profile.Id)))
            throw new IOException(Tr("ShareJournalUnreadable"));
        return true;
    }

    internal static async Task<Process> LaunchAsync(HubPaths paths, Profile profile, SharedUser user, CancellationToken token,
        bool steam = false)
    {
        token.ThrowIfCancellationRequested();
        Guid id = Guid.NewGuid();
        string request = paths.ShareRequest(id);
        AtomicJson.Write(Path.Combine(request, "request.json"), new LaunchRequest(profile.Id, profile.Tag, user.Id, profile.Optimized, steam));
        var start = new ProcessStartInfo(Environment.ProcessPath ?? throw new IOException(Tr("LauncherPathMissing")))
        {
            UseShellExecute = false, CreateNoWindow = true, WorkingDirectory = paths.Root
        };
        start.ArgumentList.Add("--shared-session");
        start.ArgumentList.Add(id.ToString("N"));
        bool received = false;
        using var worker = Process.Start(start) ?? throw new IOException(Tr("SharedLaunchFailed"));
        try
        {
            while (true)
            {
                bool exited = worker.HasExited;
                var result = AtomicJson.Read<LaunchResult>(Path.Combine(request, "result.json"));
                if (result is not null)
                {
                    received = true;
                    if (result.Error is not null) throw new IOException(result.Error);
                    var process = new SourceBuilder(paths).FindRunning(profile);
                    if (process?.Id == result.Pid) return process;
                    process?.Dispose();
                    throw new IOException(Tr("GameExitedEarly"));
                }
                if (exited)
                {
                    received = true;
                    throw new IOException(Tr("SharedLaunchExitedEarly"));
                }
                await Task.Delay(170, token).ConfigureAwait(false);
            }
        }
        finally
        {
            if (received) TryDelete(request);
        }
    }

    internal static void Work(HubPaths paths, Guid requestId)
    {
        string requestDirectory = paths.ShareRequest(requestId);
        string response = Path.Combine(requestDirectory, "result.json");
        string? userRoot = null;
        bool started = false;
        try
        {
            var request = AtomicJson.Read<LaunchRequest>(Path.Combine(requestDirectory, "request.json"))
                ?? throw new IOException(Tr("ShareRequestUnreadable"));
            // Hold the same lease as edits while reading the launch settings and writing saves.
            userRoot = Directory.CreateDirectory(paths.UserDirectory(request.UserId)).FullName;
            using var lease = GetLease(userRoot);
            var storage = new HubStorage(paths);
            var profile = storage.State.Profiles.SingleOrDefault(item => item.Id == request.ProfileId && item.Tag == request.Tag &&
                item.UserId == request.UserId && item.Optimized == request.Optimized) ?? throw new IOException(Tr("ShareSettingsChanged"));
            var user = storage.Users.SingleOrDefault(item => item.Id == request.UserId)
                ?? throw new IOException(Tr("NoLinkedUser"));
            var catalog = new ReleaseCatalog(paths.Catalog);
            string family = catalog.All.FirstOrDefault(item => item.Tag == profile.Tag)?.Group
                ?? new Release(profile.Tag, null, default, false).Group;
            if (family != user.Family) throw new IOException(Tr("SameFamilyRequired"));
            if (user.Shares == SharePart.None && !ToolInstall.HasUserContent(paths.UserDirectory(user.Id)))
                throw new IOException(Tr("NoSharedContent"));

            var builder = new SourceBuilder(paths);
            var build = builder.FindBuild(profile, request.Steam) ?? throw new IOException(Tr("ProfileGameMissing"));
            RecoverAll(paths, builder, userRoot);
            string session = "Run-" + requestId.ToString("N");
            string active = Path.Combine(userRoot, session);

            var journal = new Journal(profile, user, DateTime.UtcNow.Ticks);
            Directory.CreateDirectory(active);
            AtomicJson.Write(Path.Combine(active, "session.json"), journal);
            AtomicJson.Write(ProfileMarker(paths, profile.Id), new Pending(user.Id, journal.PreparedUtc, session));
            try
            {
                Prepare(paths, builder, userRoot, active, journal);
                var result = builder.LaunchGame(profile, build, Game(active), Runtime(active), CancellationToken.None);
                using var process = result.Process;
                started = true;
                TryRespond(response, new LaunchResult(process.Id, null));
                process.WaitForExit();
                if (process.ExitCode != 0)
                    throw new IOException(Tr("GameCrashed", process.ExitCode));
                SaveChanges(paths, builder, userRoot, active, journal);
                ClearErrorLog(ErrorLog(paths, user.Id));
            }
            catch
            {
                if (!started && !builder.StartedAfter(profile, journal.PreparedUtc))
                    Finish(paths, userRoot, active, journal);
                throw;
            }
        }
        catch (Exception ex)
        {
            if (!started) TryRespond(response, new LaunchResult(0, ex.Message));
            else if (userRoot is not null) WriteErrorLog(Path.Combine(userRoot, "last-error.txt"), ex);
        }
    }

    private static FileStream GetLease(string directory)
    {
        try { return OpenLease(directory); }
        catch (IOException ex)
        {
            throw new IOException(Tr("OtherSharedGameRunning"), ex);
        }
    }

    private static FileStream OpenLease(string directory) =>
        new(Path.Combine(directory, "session.lock"), FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);

    private static FileStream? TryOpenLease(string directory)
    {
        try { return OpenLease(directory); }
        catch (IOException ex) when ((ex.HResult & 0xffff) is 32 or 33) { return null; }
    }

    private static void TryRespond(string response, LaunchResult result)
    {
        try { AtomicJson.Write(response, result); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    private static void Recover(HubPaths paths, SourceBuilder builder, string userRoot, string active)
    {
        if (!Directory.Exists(active)) return;
        var journal = AtomicJson.Read<Journal>(Path.Combine(active, "session.json"));
        if (journal is null)
        {
            if (Directory.EnumerateFileSystemEntries(active).Any())
                throw new IOException(Tr("ShareJournalUnreadable"));
            Directory.Delete(active);
            return;
        }
        if (Completed(active))
        {
            Retire(paths, userRoot, active, journal);
            return;
        }
        using var running = builder.FindRunning(journal.Profile);
        if (running is not null) throw new IOException(Tr("ClosePreviousSharedGame"));
        if (File.Exists(Path.Combine(active, "commit.json")) || builder.StartedAfter(journal.Profile, journal.PreparedUtc))
            SaveChanges(paths, builder, userRoot, active, journal);
        else
            Finish(paths, userRoot, active, journal);
    }

    private static bool RecoverAll(HubPaths paths, SourceBuilder builder, string userRoot)
    {
        CleanFinished(paths, userRoot);
        bool recovered = false;
        foreach (string active in SessionDirectories(userRoot).ToArray())
        {
            recovered |= !Completed(active);
            Recover(paths, builder, userRoot, active);
        }
        return recovered;
    }

    private static IEnumerable<string> SessionDirectories(string root)
    {
        if (!Directory.Exists(root)) yield break;
        string legacy = Path.Combine(root, "Active");
        if (Directory.Exists(legacy)) yield return legacy;
        foreach (string directory in Directory.EnumerateDirectories(root, "Run-*"))
            if (IsRunName(Path.GetFileName(directory))) yield return directory;
    }

    private static bool IsRunName(string name) => name.StartsWith("Run-", StringComparison.Ordinal) &&
        Guid.TryParseExact(name.AsSpan(4), "N", out _);

    private static bool Completed(string active) => File.Exists(Path.Combine(active, "completed.json"));

    private static void Prepare(HubPaths paths, SourceBuilder builder, string userRoot, string active, Journal journal)
    {
        string originalGame = builder.GameDirectory(journal.Profile);
        string originalHome = Path.Combine(builder.GameRuntime(journal.Profile), "home");
        ShareData.CopyTree(originalGame, Game(active));
        ShareData.CopyRuntimeHome(originalHome, Home(active));
        string shared = Path.Combine(userRoot, "Data");
        SharePart initialized = ReadInitialized(shared);
        SharePart overlay = initialized & journal.User.Shares;
        var working = GameDataPaths.ForProfile(journal.Profile, Game(active), Home(active));
        ShareData.Transfer(new(Game(shared), Home(shared)), working, overlay);
        ToolInstall.Mount(paths, journal.Profile, userRoot, active, working);
    }

    private static void SaveChanges(HubPaths paths, SourceBuilder builder, string userRoot, string active, Journal journal)
    {
        string shared = Path.Combine(userRoot, "Data");
        string nextShared = Path.Combine(active, "NextShared");
        string nextPrivate = Path.Combine(active, "NextPrivate");
        string originalGame = builder.GameDirectory(journal.Profile);
        string originalHome = Path.Combine(builder.GameRuntime(journal.Profile), "home");
        string commit = Path.Combine(active, "commit.json");
        if (!File.Exists(commit))
        {
            Delete(nextShared);
            Delete(nextPrivate);
            ShareData.CopyTree(shared, nextShared);
            ShareData.CopyTree(Game(active), Game(nextPrivate));
            ShareData.CopyRuntimeHome(Home(active), Home(nextPrivate));
            SharePart parts = journal.User.Shares;
            var origin = GameDataPaths.ForProfile(journal.Profile, originalGame, originalHome);
            var next = GameDataPaths.ForProfile(journal.Profile, Game(nextPrivate), Home(nextPrivate));
            ToolInstall.Unmount(active, next);
            ShareData.Transfer(next, new(Game(nextShared), Home(nextShared)), parts);
            ShareData.Transfer(origin, next, parts);
            if (ShareData.IncludesSettings(parts) && origin.SettingsFile == "settings.bin")
                ShareData.PreserveSettingsBackups(origin.Files, next.Files);
            SharePart initialized = ReadInitialized(shared);
            AtomicJson.Write(Path.Combine(nextShared, "initialized.json"), new Initialized(initialized | parts));
            AtomicJson.Write(commit, true);
        }
        Publish(nextShared, shared, Path.Combine(active, "PriorShared"));
        Publish(Game(nextPrivate), originalGame, Path.Combine(active, "PriorGame"));
        Publish(Home(nextPrivate), originalHome, Path.Combine(active, "PriorHome"));
        Finish(paths, userRoot, active, journal);
    }

    private static void Publish(string next, string target, string backup)
    {
        if (!Directory.Exists(next))
        {
            if (!Directory.Exists(target)) throw new IOException(Tr("SharedSaveFailed"));
            return;
        }
        Directory.CreateDirectory(Path.GetDirectoryName(target)!);
        if (Directory.Exists(target)) MoveDirectory(target, backup);
        MoveDirectory(next, target);
    }

    private static void Finish(HubPaths paths, string userRoot, string active, Journal journal)
    {
        AtomicJson.Write(Path.Combine(active, "completed.json"), true);
        Retire(paths, userRoot, active, journal);
    }

    private static void Retire(HubPaths paths, string userRoot, string active, Journal journal)
    {
        if (!ClearProfileMarker(paths, journal)) return;
        string finished = Path.Combine(userRoot, "Retired-" + Guid.NewGuid().ToString("N"));
        // The published data is complete even if Windows still has a handle open in the working directory.
        try { Directory.Move(active, finished); }
        catch (IOException) { return; }
        catch (UnauthorizedAccessException) { return; }
        TryDelete(finished);
    }

    private static void CleanFinished(HubPaths paths, string userRoot)
    {
        string finished = Path.Combine(userRoot, "Finished");
        var legacy = AtomicJson.Read<Journal>(Path.Combine(finished, "session.json"));
        if (legacy is null || ClearProfileMarker(paths, legacy)) TryDelete(finished);
        foreach (string directory in Directory.EnumerateDirectories(userRoot, "Retired-*"))
        {
            string name = Path.GetFileName(directory);
            if (name.StartsWith("Retired-", StringComparison.Ordinal) && Guid.TryParseExact(name.AsSpan(8), "N", out _))
                TryDelete(directory);
        }
    }

    private static void MoveDirectory(string source, string target)
    {
        for (int attempt = 0; ; attempt++)
        {
            try
            {
                Directory.Move(source, target);
                return;
            }
            catch (Exception ex) when (attempt < 5 && ex is IOException or UnauthorizedAccessException)
            {
                Thread.Sleep(125 << attempt);
            }
        }
    }

    private static void ClearErrorLog(string path)
    {
        try { File.Delete(path); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    private static void WriteErrorLog(string path, Exception error)
    {
        try { File.WriteAllText(path, error.ToString()); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    private static bool ClearProfileMarker(HubPaths paths, Journal journal)
    {
        string marker = ProfileMarker(paths, journal.Profile.Id);
        try
        {
            if (AtomicJson.Read<Pending>(marker) is { } pending &&
                pending.UserId == journal.User.Id && pending.PreparedUtc == journal.PreparedUtc)
                File.Delete(marker);
            return true;
        }
        catch (IOException) { return false; }
        catch (UnauthorizedAccessException) { return false; }
    }

    private static void TryDelete(string directory)
    {
        try { Delete(directory); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    private static void Delete(string directory)
    {
        if (Directory.Exists(directory)) Directory.Delete(directory, true);
    }

    private static string Game(string root) => Path.Combine(root, "Game");
    private static string Home(string root) => Path.Combine(Runtime(root), "home");
    private static string Runtime(string root) => Path.Combine(root, "Runtime");
}
