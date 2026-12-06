using System.IO;
using System.Text.RegularExpressions;

namespace Hub;

internal sealed class BuildCache(HubPaths paths)
{
    internal sealed record CleanResult(long Removed, long Remaining, int FailedDirectories);

    public long Measure() => Measure(Candidates());

    public CleanResult Delete()
    {
        var targets = Candidates();
        long before = Measure(targets);
        int failed = 0;
        foreach (string directory in targets)
        {
            try
            {
                if (RealDirectory(directory)) Directory.Delete(directory, true);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { failed++; }
        }
        long remaining = Measure(Candidates());
        return new(Math.Max(0, before - remaining), remaining, failed);
    }

    internal static string FormatSize(long bytes)
    {
        const long kb = 1024, mb = kb * 1024, gb = mb * 1024;
        var (divisor, label) = bytes switch { >= gb => (gb, "GB"), >= mb => (mb, "MB"), _ => (kb, "KB") };
        double value = bytes == 0 ? 0 : Math.Max(0.01, (double)bytes / divisor);
        return $"{value:#,0.##} {label}";
    }

    private string[] Candidates()
    {
        if (!RealDirectory(paths.Data)) return [];
        var items = new List<string>();
        Add(paths.BuildWork);
        Add(paths.Gradle);
        if (RealDirectory(paths.Toolchains))
        {
            var requiredJava = RequiredJava();
            foreach (string folder in Directory.EnumerateDirectories(paths.Toolchains))
            {
                string name = Path.GetFileName(folder);
                if (name == "Arc" || Regex.IsMatch(name, @"\AGradle-\d+(?:\.\d+){1,2}(?:\.download)?\z") ||
                    Regex.IsMatch(name, @"\AJava-\d+\.download\z"))
                    Add(folder);
                else if (requiredJava is not null && name.StartsWith("Java-", StringComparison.Ordinal) &&
                    int.TryParse(name.AsSpan(5), out int version) && !requiredJava.Contains(version))
                    Add(folder);
            }
        }
        return items.ToArray();

        void Add(string candidate)
        {
            string absolute = Path.GetFullPath(candidate);
            string prefix = Path.GetFullPath(paths.Data) + Path.DirectorySeparatorChar;
            if (absolute.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) && RealDirectory(absolute))
                items.Add(absolute);
        }
    }

    // A built game still uses its Java installation to run, even when its build cache is empty.
    private HashSet<int>? RequiredJava()
    {
        try
        {
            var result = new HashSet<int>();
            string profiles = Path.Combine(paths.Data, "Profiles");
            if (!Directory.Exists(profiles)) return result;
            if (!RealDirectory(profiles)) return null;
            var state = AtomicJson.Read<HubState>(paths.State);
            var builder = new SourceBuilder(paths);
            if (state?.Profiles.Any(builder.ProfileRunning) == true) return null;
            foreach (string profile in Directory.EnumerateDirectories(profiles))
            {
                if (!RealDirectory(profile)) return null;
                string versions = Path.Combine(profile, "Versions");
                if (!Directory.Exists(versions)) continue;
                if (!RealDirectory(versions)) return null;
                foreach (string version in Directory.EnumerateDirectories(versions))
                {
                    if (!RealDirectory(version)) return null;
                    foreach (string folder in new[] { "Build", "Build-Optimized", HubPaths.SteamBuildFolder })
                    {
                        string build = Path.Combine(version, folder);
                        if (Directory.Exists(build) && !RealDirectory(build)) return null;
                        if (!File.Exists(Path.Combine(build, "Mindustry.jar"))) continue;
                        var receipt = AtomicJson.Read<BuiltGame>(Path.Combine(build, "build.json"));
                        if (receipt is null || receipt.Java <= 0) return null;
                        result.Add(receipt.Java);
                    }
                }
            }
            return result;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return null; }
    }

    private static long Measure(IEnumerable<string> directories)
    {
        long total = 0;
        var options = new EnumerationOptions { RecurseSubdirectories = true, IgnoreInaccessible = true, AttributesToSkip = FileAttributes.ReparsePoint };
        foreach (string directory in directories)
        {
            try
            {
                foreach (string file in Directory.EnumerateFiles(directory, "*", options))
                {
                    try { total += new FileInfo(file).Length; }
                    catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
                }
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        }
        return total;
    }

    private static bool RealDirectory(string path) =>
        Directory.Exists(path) && (File.GetAttributes(path) & FileAttributes.ReparsePoint) == 0;
}
