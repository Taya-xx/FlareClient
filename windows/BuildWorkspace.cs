using System.IO;

namespace Hub;

internal sealed class BuildWorkspace(string buildWork, string cache)
{
    internal string Source { get; } = Path.Combine(cache, "source");
    internal string Runtime { get; } = Path.Combine(cache, "runtime");
    private string Inputs => Path.Combine(cache, "inputs.json");

    internal bool Warm => File.Exists(Inputs) && Directory.Exists(Source);

    internal (int Updated, int Removed) Refresh(string prepared, CancellationToken token)
    {
        ValidateProjectPath();
        string[]? before = AtomicJson.Read<string[]>(Inputs);
        if (before is null && Directory.Exists(Source)) Reset();
        before ??= [];

        var previous = before.ToHashSet(StringComparer.OrdinalIgnoreCase);
        var files = Directory.EnumerateFiles(prepared, "*", SearchOption.AllDirectories)
            .ToDictionary(path => Path.GetRelativePath(prepared, path), StringComparer.OrdinalIgnoreCase);
        var removed = previous.Where(path => !files.ContainsKey(path)).ToArray();
        var changed = new List<(string Name, string Input, string Output)>();
        foreach (var (name, input) in files)
        {
            token.ThrowIfCancellationRequested();
            string output = Resolve(name);
            if (!File.Exists(output) || new FileInfo(input).Length != new FileInfo(output).Length ||
                SourceBuilder.HashFile(input) != SourceBuilder.HashFile(output))
                changed.Add((name, input, output));
        }

        // If a sync is interrupted, the next one still knows which files it owns.
        AtomicJson.Write(Inputs, previous.Union(files.Keys, StringComparer.OrdinalIgnoreCase).ToArray());
        string packMarker = Resolve("core/build/last_pack_version");
        if (File.Exists(packMarker) && (removed.Any(AffectsSpritePacking) || changed.Any(file => AffectsSpritePacking(file.Name))))
            File.Delete(packMarker);
        foreach (string name in removed)
        {
            token.ThrowIfCancellationRequested();
            string path = Resolve(name);
            if (File.Exists(path)) File.Delete(path);
        }
        foreach (var (_, input, output) in changed)
        {
            token.ThrowIfCancellationRequested();
            Directory.CreateDirectory(Path.GetDirectoryName(output)!);
            File.Copy(input, output, overwrite: true);
            File.SetLastWriteTimeUtc(output, DateTime.UtcNow);
        }
        AtomicJson.Write(Inputs, files.Keys.ToArray());
        return (changed.Count, removed.Length);
    }

    internal void Reset()
    {
        ValidateProjectPath();
        if (Directory.Exists(Source)) Directory.Delete(Source, recursive: true);
        File.Delete(Inputs);
    }

    private void ValidateProjectPath()
    {
        string root = Path.GetFullPath(buildWork).TrimEnd(Path.DirectorySeparatorChar);
        string prefix = root + Path.DirectorySeparatorChar;
        string target = Path.GetFullPath(Source);
        if (!target.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            throw new IOException("Invalid build workspace.");
        for (DirectoryInfo? directory = new(target); directory is not null; directory = directory.Parent)
        {
            if (directory.Exists && (directory.Attributes & FileAttributes.ReparsePoint) != 0)
                throw new IOException("The build workspace is a redirected directory.");
            if (directory.FullName.Equals(root, StringComparison.OrdinalIgnoreCase)) break;
        }
    }

    private string Resolve(string name)
    {
        string root = Path.GetFullPath(Source) + Path.DirectorySeparatorChar;
        string path = Path.GetFullPath(Path.Combine(root, name));
        if (!path.StartsWith(root, StringComparison.OrdinalIgnoreCase))
            throw new IOException("Invalid build input path.");
        return path;
    }

    private static bool AffectsSpritePacking(string relative)
    {
        string path = relative.Replace('\\', '/');
        return path is "build.gradle" or "settings.gradle" or "gradle.properties" ||
            path.StartsWith("tools/", StringComparison.Ordinal) ||
            path.StartsWith("core/assets-raw/", StringComparison.Ordinal) ||
            path.StartsWith("core/assets/sprites/", StringComparison.Ordinal) ||
            path.StartsWith("core/src/mindustry/content/", StringComparison.Ordinal) ||
            path.StartsWith("core/src/mindustry/ctype/", StringComparison.Ordinal) ||
            path.StartsWith("core/src/mindustry/type/", StringComparison.Ordinal) ||
            path.StartsWith("core/src/mindustry/world/", StringComparison.Ordinal);
    }
}
