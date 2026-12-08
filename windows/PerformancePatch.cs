using System.IO;
using System.Text.Json;

namespace Hub;

using static Hub.HubText;

internal static class PerformancePatch
{
    private sealed record Edit(string[] Find, string[] Replace);
    private sealed record SourceFile(string Path, Edit[] Edits);
    private sealed record SourceAsset(string Path, string Asset);
    private sealed record Manifest(string Tag, int Revision, SourceFile[] Files, SourceAsset[]? Sources,
        SourceFile[]? WindowsFiles, SourceAsset[]? WindowsSources);

    private static readonly Lazy<Manifest> Bundle = new(() =>
    {
        using var stream = typeof(PerformancePatch).Assembly.GetManifestResourceStream("Launcher.PerformancePatch")
            ?? throw new InvalidDataException("Missing performance manifest.");
        return JsonSerializer.Deserialize<Manifest>(stream)
            ?? throw new InvalidDataException("Invalid performance manifest.");
    });

    internal static bool Supports(string? tag) => tag == Bundle.Value.Tag;
    internal static int Revision(Profile profile) => profile.Optimized ? Bundle.Value.Revision : 0;

    internal static void Apply(string source, string tag)
    {
        var bundle = Bundle.Value;
        if (tag != bundle.Tag) throw new InvalidOperationException(Tr("PerformanceUnavailable"));
        var updated = new Dictionary<string, string>();
        foreach (var file in bundle.Files.Concat(bundle.WindowsFiles ?? []))
        {
            string path = Path.Combine(source, file.Path);
            if (!File.Exists(path)) throw new InvalidDataException(Tr("PerformanceSourceMismatch", file.Path));
            if (!updated.TryGetValue(path, out string? text)) text = File.ReadAllText(path).ReplaceLineEndings("\n");
            foreach (var edit in file.Edits)
            {
                string find = string.Join("\n", edit.Find);
                int first = text.IndexOf(find, StringComparison.Ordinal);
                if (first < 0 || text.IndexOf(find, first + find.Length, StringComparison.Ordinal) >= 0)
                    throw new InvalidDataException(Tr("PerformanceSourceMismatch", file.Path));
                text = text.Replace(find, string.Join("\n", edit.Replace), StringComparison.Ordinal);
            }
            updated[path] = text;
        }
        foreach (var file in (bundle.Sources ?? []).Concat(bundle.WindowsSources ?? []))
        {
            string path = Path.Combine(source, file.Path);
            if (File.Exists(path) || !Directory.Exists(Path.GetDirectoryName(path)))
                throw new InvalidDataException(Tr("PerformanceSourceMismatch", file.Path));
            using var stream = typeof(PerformancePatch).Assembly.GetManifestResourceStream("Launcher.PerformanceSource." + file.Asset)
                ?? throw new InvalidDataException("Missing patch source: " + file.Asset);
            using var reader = new StreamReader(stream);
            updated.Add(path, reader.ReadToEnd().ReplaceLineEndings("\n"));
        }
        foreach (var (path, text) in updated) File.WriteAllText(path, text);
    }
}
