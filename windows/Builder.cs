using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Hub;

public sealed record BuiltGame(string Tag, string JarHash, int Java, int Revision);
public sealed record BuildProgress(string Message, int Percent);

public sealed class SourceBuilder(HubPaths paths)
{
    private const int Revision = 1;
    private const string GradleMain = "org.gradle.launcher.GradleMain";
    private static readonly SemaphoreSlim BuildGate = new(1);

    public async Task<BuiltGame> BuildAsync(Profile profile, Release release, IProgress<BuildProgress> progress, CancellationToken token)
    {
        if (profile.Tag != release.Tag) throw new ArgumentException("릴리스와 프로필의 버전이 다릅니다.");
        await BuildGate.WaitAsync(token).ConfigureAwait(false);
        try
        {
            if (FindBuild(profile) is { } cached) return cached;
            return await CompileAsync(profile, release, progress, token).ConfigureAwait(false);
        }
        finally { BuildGate.Release(); }
    }

    private async Task<BuiltGame> CompileAsync(Profile profile, Release release, IProgress<BuildProgress> progress, CancellationToken token)
    {
        string tag = release.Tag;
        string key = HubPaths.TagKey(tag);
        string stage = Path.Combine(paths.BuildWork, $"{key}-{profile.Id.ToString("N")[..8]}");
        string build = paths.BuildDirectory(profile);
        Clean(stage);
        Directory.CreateDirectory(stage);
        Directory.CreateDirectory(paths.Logs);
        StreamWriter? log = null;
        try
        {
            log = new(paths.BuildLog(tag), false) { AutoFlush = true };
            await log.WriteLineAsync($"{tag} | {DateTimeOffset.Now:O} | GitHub source tag");
            progress.Report(new("GitHub에서 소스 가져오는 중", 8));
            string sourceZip = Path.Combine(stage, "source.zip");
            await DownloadAsync($"https://codeload.github.com/Anuken/Mindustry/zip/refs/tags/{Uri.EscapeDataString(tag)}",
                sourceZip, token).ConfigureAwait(false);
            string source = Extract(sourceZip, Path.Combine(stage, "src"), token);
            File.Delete(sourceZip);
            string wrapper = Path.Combine(source, "gradle", "wrapper", "gradle-wrapper.properties");
            if (!File.Exists(wrapper)) throw new IOException("이 태그에 Gradle 빌드 설정이 없습니다.");
            var gradle = GradleVersion(File.ReadAllText(wrapper));
            int java = BuildJava(source, gradle);
            await log.WriteLineAsync($"Gradle {gradle} | JDK {java}");

            progress.Report(new($"빌드 도구 준비 중 · Java {java}", 24));
            string jdk = await GetJdkAsync(java, token).ConfigureAwait(false);
            string gradleHome = await GetGradleAsync(gradle, token).ConfigureAwait(false);
            await AdaptBuildAsync(source, release, gradle, log, token).ConfigureAwait(false);
            if (gradle.Major <= 8)
            {
                string? arcRevision = ReadArcRevision(source);
                if (arcRevision is not null)
                {
                    progress.Report(new("해당 버전의 Arc 소스 빌드 중", 35));
                    await PrepareArcAsync(source, jdk, gradleHome, gradle, arcRevision,
                        Path.Combine(stage, "runtime"), progress, log, token).ConfigureAwait(false);
                }
            }
            token.ThrowIfCancellationRequested();

            var start = GradleStart(source, jdk, gradleHome, gradle, Path.Combine(stage, "runtime"));
            string task = Directory.Exists(Path.Combine(source, "desktop")) ? ":desktop:dist" : "dist";
            foreach (var arg in new[] { task, $"-Pbuildversion={tag.TrimStart('v', 'V')}", "-Prelease" }) start.ArgumentList.Add(arg);
            progress.Report(new("Mindustry 데스크톱 소스 빌드 중", 45));
            int exit = await RunGradleAsync(start, log, progress, token).ConfigureAwait(false);
            if (exit != 0) throw new IOException($"Gradle 빌드 실패 (종료 코드 {exit}). 빌드 로그를 열어 확인할 수 있습니다.");

            string output = Path.Combine(source, "desktop", "build", "libs");
            string jar = Directory.Exists(output)
                ? Directory.EnumerateFiles(output, "*.jar").Where(HasMainClass).MaxBy(path => new FileInfo(path).Length)
                    ?? throw new IOException("실행 가능한 데스크톱 JAR를 찾지 못했습니다.")
                : throw new IOException("데스크톱 빌드 결과물이 없습니다.");
            progress.Report(new("빌드 결과 확인 중", 93));
            token.ThrowIfCancellationRequested();
            Directory.CreateDirectory(Path.GetDirectoryName(build)!);
            string completed = Directory.CreateDirectory(Path.Combine(stage, "Completed")).FullName;
            string result = Path.Combine(completed, "Mindustry.jar");
            File.Move(jar, result);
            var receipt = new BuiltGame(tag, HashFile(result), java, Revision);
            AtomicJson.Write(Path.Combine(completed, "build.json"), receipt);
            Clean(build);
            Directory.Move(completed, build);
            progress.Report(new("소스 빌드 완료", 100));
            return receipt;
        }
        catch (Exception ex)
        {
            if (log is not null) await log.WriteLineAsync(ex.ToString());
            throw;
        }
        finally
        {
            if (log is not null) await log.DisposeAsync();
            try { Clean(stage); }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    public Task<(Process Process, string Directory)> LaunchAsync(Profile profile, BuiltGame built, CancellationToken token)
    {
        if (FindRunning(profile) is { } existing) return Task.FromResult((existing, GameDirectory(profile)));
        if (SharedSessions.ProfilePending(paths, profile.Id))
            throw new IOException("이 프로필에 정리할 공유 저장이 있습니다. 연결된 사용자로 다시 실행해 주세요.");
        return Task.FromResult(LaunchGame(profile, built, GameDirectory(profile), GameRuntime(profile), token));
    }

    internal (Process Process, string Directory) LaunchGame(Profile profile, BuiltGame built, string game, string runtime, CancellationToken token)
    {
        if (built.Tag != profile.Tag) throw new ArgumentException("빌드와 프로필의 버전이 다릅니다.");
        string version = paths.ProfileVersion(profile.Id, profile.Tag);
        Directory.CreateDirectory(game);
        string tool = JdkDirectory(built.Java);
        if (!File.Exists(Path.Combine(tool, "bin", "javaw.exe")))
            throw new IOException("프로필 실행에 필요한 Java가 없습니다.");
        string jar = Path.Combine(paths.BuildDirectory(profile), "Mindustry.jar");
        if (!HashFile(jar).Equals(built.JarHash, StringComparison.OrdinalIgnoreCase))
            throw new IOException("프로필의 게임 파일이 변경되었습니다. 프로필 설정에서 다시 빌드해 주세요.");
        var start = CreateJavaStart(tool, game, runtime, true);
        start.Environment["MINDUSTRY_DATA_DIR"] = game;
        start.ArgumentList.Add("-Dorg.lwjgl.system.SharedLibraryExtractPath=" +
            Path.Combine(runtime, "temp", "lwjgl"));
        if (built.Java >= 17) start.ArgumentList.Add("--enable-native-access=ALL-UNNAMED");
        start.ArgumentList.Add("-jar");
        start.ArgumentList.Add(jar);
        token.ThrowIfCancellationRequested();
        var process = Process.Start(start) ?? throw new IOException("Mindustry 실행 프로세스를 만들 수 없습니다.");
        if (process.HasExited)
        {
            int code = process.ExitCode;
            process.Dispose();
            throw new IOException($"Mindustry가 바로 종료되었습니다 (종료 코드 {code}).");
        }
        try
        {
            AtomicJson.Write(Path.Combine(version, "game-process.json"), new GameIdentity(process.Id, process.StartTime.ToUniversalTime().Ticks));
        }
        catch
        {
            using (process)
            {
                if (!process.HasExited && (!process.CloseMainWindow() || !process.WaitForExit(3000)))
                    process.Kill();
                process.WaitForExit();
            }
            throw;
        }
        return (process, game);
    }

    public string GameDirectory(Profile profile) => Path.Combine(paths.ProfileVersion(profile.Id, profile.Tag), "Game");
    internal string GameRuntime(Profile profile) => Path.Combine(paths.ProfileVersion(profile.Id, profile.Tag), "Runtime");
    internal bool StartedAfter(Profile profile, long ticks) =>
        AtomicJson.Read<GameIdentity>(Path.Combine(paths.ProfileVersion(profile.Id, profile.Tag), "game-process.json"))?.StartedUtc >= ticks;

    private sealed record GameIdentity(int Pid, long StartedUtc);

    public Process? FindRunning(Profile profile)
    {
        string path = Path.Combine(paths.ProfileVersion(profile.Id, profile.Tag), "game-process.json");
        var id = AtomicJson.Read<GameIdentity>(path);
        if (id is null) return null;
        Process? process = null;
        try
        {
            process = Process.GetProcessById(id.Pid);
            if (!process.HasExited && process.StartTime.ToUniversalTime().Ticks == id.StartedUtc)
                return process;
        }
        catch (ArgumentException) { }
        catch (InvalidOperationException) { }
        catch (System.ComponentModel.Win32Exception) { }
        process?.Dispose();
        return null;
    }

    public bool ProfileRunning(Profile profile)
    {
        if (SharedSessions.ProfilePending(paths, profile.Id)) return true;
        string root = Path.Combine(paths.ProfileDirectory(profile.Id), "Versions");
        if (!Directory.Exists(root)) return false;
        foreach (string version in Directory.EnumerateDirectories(root))
        {
            var id = AtomicJson.Read<GameIdentity>(Path.Combine(version, "game-process.json"));
            if (id is null) continue;
            try
            {
                using var process = Process.GetProcessById(id.Pid);
                if (!process.HasExited && process.StartTime.ToUniversalTime().Ticks == id.StartedUtc) return true;
            }
            catch (ArgumentException) { }
            catch (InvalidOperationException) { }
            catch (System.ComponentModel.Win32Exception) { }
        }
        return false;
    }

    public BuiltGame? FindBuild(Profile profile)
    {
        string root = paths.BuildDirectory(profile);
        var result = AtomicJson.Read<BuiltGame>(Path.Combine(root, "build.json"));
        return result is { Revision: Revision } && result.Tag == profile.Tag && File.Exists(Path.Combine(root, "Mindustry.jar"))
            ? result : null;
    }

    public void RemoveBuild(Profile profile) => Clean(paths.BuildDirectory(profile));

    private async Task<string> GetJdkAsync(int java, CancellationToken token)
    {
        string destination = JdkDirectory(java);
        if (File.Exists(Path.Combine(destination, "bin", "javac.exe"))) return destination;
        string metadata = $"https://api.azul.com/metadata/v1/zulu/packages/?java_version={java}&os=windows&arch=x86&hw_bitness=64&archive_type=zip&java_package_type=jdk&javafx_bundled=false&release_status=ga&availability_types=CA&page_size=50";
        using var response = await ReleaseCatalog.Web.GetAsync(metadata, token).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        using var json = JsonDocument.Parse(await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false));
        foreach (var package in json.RootElement.EnumerateArray())
        {
            string name = package.GetProperty("name").GetString()!;
            if (!name.EndsWith("-win_x64.zip", StringComparison.Ordinal) ||
                new[] { "-crac-", "-fx-", "-headfull-", "-lite-" }.Any(name.Contains)) continue;
            var url = new Uri(package.GetProperty("download_url").GetString()!);
            if (url.Scheme != Uri.UriSchemeHttps || url.Host != "cdn.azul.com") continue;
            await InstallToolAsync(url.ToString(), destination, Path.Combine("bin", "javac.exe"), null, token).ConfigureAwait(false);
            return destination;
        }
        throw new IOException($"Azul에서 Windows x64 JDK {java}를 찾지 못했습니다.");
    }

    private string JdkDirectory(int java) => Path.Combine(paths.Toolchains, $"Java-{java}");

    private async Task<string> GetGradleAsync(Version gradle, CancellationToken token)
    {
        string destination = Path.Combine(paths.Toolchains, $"Gradle-{gradle}");
        string probe = Path.Combine("bin", "gradle.bat");
        if (File.Exists(Path.Combine(destination, probe))) return destination;
        string url = $"https://downloads.gradle.org/distributions/gradle-{gradle}-bin.zip";
        string checksum = (await ReleaseCatalog.Web.GetStringAsync(url + ".sha256", token).ConfigureAwait(false)).Trim();
        if (!Regex.IsMatch(checksum, @"\A[a-f0-9]{64}\z", RegexOptions.IgnoreCase))
            throw new IOException("Gradle의 공식 SHA-256을 읽을 수 없습니다.");
        await InstallToolAsync(url, destination, probe, checksum, token).ConfigureAwait(false);
        return destination;
    }

    private static async Task InstallToolAsync(string url, string destination, string probe, string? checksum, CancellationToken token)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
        string stage = destination + ".download";
        Clean(stage);
        Directory.CreateDirectory(stage);
        try
        {
            string zip = Path.Combine(stage, "tool.zip");
            await DownloadAsync(url, zip, token).ConfigureAwait(false);
            if (checksum is not null && !HashFile(zip).Equals(checksum, StringComparison.OrdinalIgnoreCase))
                throw new IOException("도구 다운로드의 SHA-256이 일치하지 않습니다.");
            string extracted = Extract(zip, Path.Combine(stage, "extract"), token);
            if (!File.Exists(Path.Combine(extracted, probe))) throw new IOException("다운로드한 도구가 올바르지 않습니다.");
            Clean(destination);
            Directory.Move(extracted, destination);
        }
        finally { Clean(stage); }
    }

    private static async Task DownloadAsync(string url, string path, CancellationToken token)
    {
        for (int attempt = 1; ; attempt++)
        {
            try
            {
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
                deadline.CancelAfter(TimeSpan.FromMinutes(10));
                using var response = await ReleaseCatalog.Web.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, deadline.Token)
                    .ConfigureAwait(false);
                response.EnsureSuccessStatusCode();
                await using var input = await response.Content.ReadAsStreamAsync(deadline.Token).ConfigureAwait(false);
                await using var file = File.Create(path);
                await input.CopyToAsync(file, deadline.Token).ConfigureAwait(false);
                if (response.Content.Headers.ContentLength is long expected && expected != file.Length)
                    throw new IOException("다운로드가 중간에 끊겼습니다.");
                return;
            }
            catch (Exception ex) when (attempt < 3 && !token.IsCancellationRequested
                && ex is IOException or HttpRequestException or OperationCanceledException)
            {
                await Task.Delay(TimeSpan.FromSeconds(attempt), token).ConfigureAwait(false);
            }
        }
    }

    private static string Extract(string zip, string directory, CancellationToken token)
    {
        string root = Directory.CreateDirectory(directory).FullName + Path.DirectorySeparatorChar;
        using var archive = ZipFile.OpenRead(zip);
        foreach (var entry in archive.Entries)
        {
            token.ThrowIfCancellationRequested();
            string path = Path.GetFullPath(Path.Combine(root, entry.FullName));
            if (!path.StartsWith(root, StringComparison.OrdinalIgnoreCase) || entry.FullName.Contains(':'))
                throw new IOException("압축 파일에 잘못된 경로가 포함되어 있습니다.");
            if (entry.Name.Length == 0) Directory.CreateDirectory(path);
            else
            {
                Directory.CreateDirectory(Path.GetDirectoryName(path)!);
                entry.ExtractToFile(path);
            }
        }
        string[] children = Directory.GetFileSystemEntries(directory);
        if (children.Length != 1 || !Directory.Exists(children[0]))
            throw new IOException("압축 파일에서 최상위 폴더를 찾지 못했습니다.");
        return children[0];
    }

    private static Version GradleVersion(string properties)
    {
        var match = Regex.Match(properties, @"gradle-(\d+\.\d+(?:\.\d+)?)-(?:bin|all)\.zip");
        return match.Success ? Version.Parse(match.Groups[1].Value)
            : throw new IOException("해당 태그의 Gradle 배포 버전을 확인할 수 없습니다.");
    }

    private static int BuildJava(string source, Version gradle)
    {
        string settings = File.ReadAllText(Path.Combine(source, "settings.gradle"));
        int minimum = Regex.Matches(settings, @"<\s*JavaVersion\.VERSION_(\d+)\.ordinal")
            .Select(match => int.Parse(match.Groups[1].Value)).DefaultIfEmpty(8).Max();
        if (gradle.Major >= 8 || gradle >= new Version(7, 3)) return Math.Max(minimum, 17);
        if (gradle.Major == 7) return Math.Max(minimum, 16);
        return minimum;
    }

    private static async Task AdaptBuildAsync(string source, Release release, Version gradle, StreamWriter log, CancellationToken token)
    {
        foreach (string file in Directory.EnumerateFiles(source, "Vars.java", SearchOption.AllDirectories))
        {
            string text = File.ReadAllText(file);
            string patched = Regex.Replace(text, @"(?m)^([ \t]*)((?:Core\.)?settings)\.setAppName\(appName\);",
                "$0\n$1if(System.getenv(\"MINDUSTRY_DATA_DIR\") != null){\n" +
                "$1    $2.setDataDirectory(Core.files.absolute(System.getenv(\"MINDUSTRY_DATA_DIR\")));\n$1}");
            if (patched == text && text.Contains("import com.badlogic.gdx.files.FileHandle;"))
                patched = Regex.Replace(text, @"OS\.getAppDataDirectory\(""Mindustry""\)",
                    @"(System.getenv(""MINDUSTRY_DATA_DIR"") == null ? $0 : new FileHandle(System.getenv(""MINDUSTRY_DATA_DIR"")))");
            if (text != patched) File.WriteAllText(file, patched);
        }

        foreach (string file in Directory.EnumerateFiles(source, "DesktopLauncher.java", SearchOption.AllDirectories))
        {
            string text = File.ReadAllText(file);
            string patched = Regex.Replace(text, @"OS\.getAppDataDirectoryString\((appName|""Mindustry"")\)",
                @"(System.getenv(""MINDUSTRY_DATA_DIR"") == null ? $0 : System.getenv(""MINDUSTRY_DATA_DIR""))");
            if (text.Contains("import com.badlogic.gdx.files.FileHandle;"))
                patched = Regex.Replace(patched, @"OS\.getAppDataDirectory\(""Mindustry""\)",
                    @"(System.getenv(""MINDUSTRY_DATA_DIR"") == null ? $0 : new FileHandle(System.getenv(""MINDUSTRY_DATA_DIR"")))");
            if (text != patched) File.WriteAllText(file, patched);
        }

        if (gradle.Major <= 7) await AdaptLegacyAsync(source, release, log, token).ConfigureAwait(false);
    }

    private static async Task AdaptLegacyAsync(string source, Release release, StreamWriter log, CancellationToken token)
    {
        string build = Path.Combine(source, "build.gradle");
        string settings = Path.Combine(source, "settings.gradle");
        string desktop = Path.Combine(source, "desktop", "build.gradle");
        string root = File.ReadAllText(build);
        string conf = File.ReadAllText(settings);
        string script = File.ReadAllText(desktop);
        root = Regex.Replace(root, @"(?ms)^project\(\s*['""]:(?:android|ios|html)['""]\s*\)\s*\{.*?^\}[^\S\r\n]*$", "");
        root = Regex.Replace(root, @"(?m)^[ \t]*classpath[^\r\n]*(?:robovm-gradle-plugin|gwt-gradle-plugin|com\.android\.tools\.build:gradle|:packr:-SNAPSHOT|com\.badlogicgames\.packr:packr:)[^\r\n]*\r?\n", "");
        root = Regex.Replace(root, @"(?m)^[ \t]*jcenter\(\)[^\S\r\n]*$", "        mavenCentral()");
        root = Regex.Replace(root, @"(?m)^[ \t]*maven\s*\{[^\r\n]*https://oss\.sonatype\.org[^\r\n]*\}[^\S\r\n]*$", "");
        conf = Regex.Replace(conf, @"(?m)^([ \t]*include\s+)([^\r\n]+)", match =>
        {
            var modules = match.Groups[2].Value.Split(',').Select(module => module.Trim())
                .Where(module => !Regex.IsMatch(module, @"^['""]:?(?:android|html)['""]"));
            string kept = string.Join(", ", modules);
            return kept.Length == 0 ? "" : match.Groups[1].Value + kept;
        });
        var packr = Regex.Match(script, @"(?m)^(?:PackrConfig\.Platform\.values\(\)\.each|task\s+packr\w*\s*[(\{])");
        if (packr.Success && script.Contains("import com.badlogicgames.packr.", StringComparison.Ordinal))
        {
            script = Regex.Replace(script[..packr.Index], @"(?m)^import com\.badlogicgames\.packr\.[^\r\n]+\r?\n", "");
            script = Regex.Replace(script, @"(?ms)^ext\.getPlatform\s*=\s*\{.*?^\}[^\S\r\n]*$", "");
        }
        if (root.Contains("git ls-remote https://github.com/Anuken/Arc.git", StringComparison.Ordinal))
        {
            string before = release.Published.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'");
            using var response = await ReleaseCatalog.Web.GetAsync(
                $"https://api.github.com/repos/Anuken/Arc/commits?until={before}&per_page=1", token).ConfigureAwait(false);
            response.EnsureSuccessStatusCode();
            using var commit = JsonDocument.Parse(await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false));
            string revision = commit.RootElement[0].GetProperty("sha").GetString()!;
            if (!Regex.IsMatch(revision, @"\A[a-f0-9]{40}\z")) throw new IOException("당시 Arc 커밋을 확인할 수 없습니다.");
            root = Regex.Replace(root, @"'git ls-remote https://github\.com/Anuken/Arc\.git'\.execute\(\)\.text\.split\([^\r\n]+?\)\[0\]", $"'{revision[..10]}'");
            File.AppendAllText(Path.Combine(source, "gradle.properties"), $"\narchash={revision}\n");
            await log.WriteLineAsync($"Historical Arc revision: {revision}");
        }
        if (root.Contains("com.github.MinnDevelopment:java-discord-rpc", StringComparison.Ordinal))
        {
            root += "\nallprojects { configurations.all { exclude module: 'discord-rpc-release' } }\n";
            foreach (string file in Directory.EnumerateFiles(Path.Combine(source, "desktop", "src"), "*.java", SearchOption.AllDirectories))
            {
                string java = File.ReadAllText(file);
                string patched = Regex.Replace(java, @"(?m)(\bboolean\s+useDiscord\s*=\s*)[^,;\r\n]+(?=[,;])", "$1false");
                if (java != patched) File.WriteAllText(file, patched);
            }
        }
        File.WriteAllText(build, root);
        File.WriteAllText(settings, conf);
        File.WriteAllText(desktop, script);
        string ios = Path.Combine(source, "ios", "build.gradle");
        if (File.Exists(ios)) File.WriteAllText(ios, "");
    }

    private static string? ReadArcRevision(string source)
    {
        string properties = Path.Combine(source, "gradle.properties");
        if (!File.Exists(properties)) return null;
        var match = Regex.Match(File.ReadAllText(properties), @"(?im)^[ \t]*archash[ \t]*=[ \t]*([a-f0-9]{7,40})[ \t]*\r?$");
        return match.Success ? match.Groups[1].Value : null;
    }

    private async Task PrepareArcAsync(string source, string jdk, string gradleHome, Version gradle, string revision,
        string runtime, IProgress<BuildProgress> progress, StreamWriter log, CancellationToken token)
    {
        string dependency = Path.Combine(source, "HubArc.jar");
        string cache = Path.Combine(paths.Toolchains, "Arc", $"Arc-{revision}-{Math.Min(gradle.Major, 8)}-2.jar");
        if (!File.Exists(cache))
        {
            await CompileArcAsync(source, jdk, gradleHome, gradle, revision,
                runtime, progress, log, token).ConfigureAwait(false);
            Directory.CreateDirectory(Path.GetDirectoryName(cache)!);
            string temp = cache + ".tmp";
            File.Copy(dependency, temp, true);
            File.Move(temp, cache, true);
        }
        else
        {
            File.Copy(cache, dependency);
            await log.WriteLineAsync($"Using cached Arc dependency built from source: {revision}");
        }
        string build = Path.Combine(source, "build.gradle");
        string root = File.ReadAllText(build);
        root = Regex.Replace(root, @"(?m)^([ \t]*)classpath\s+(?:[""']com\.github\.Anuken\.Arc:|arcModule\()[^\r\n]+",
            "$1classpath files(\"$rootDir/HubArc.jar\")", RegexOptions.IgnoreCase);
        root = Regex.Replace(root, @"(?m)(\breturn\s+)[""']com\.github\.Anuken[^\r\n]*Arc[^\r\n]*",
            "$1rootProject.files('HubArc.jar')", RegexOptions.IgnoreCase);
        root = Regex.Replace(root, @"(?m)(\b(?:compile|implementation|api)\s+)[""']com\.github\.Anuken\.Arc:[^\r\n]+",
            "$1rootProject.files('HubArc.jar')", RegexOptions.IgnoreCase);
        File.WriteAllText(build, root);
    }

    private async Task CompileArcAsync(string source, string jdk, string gradleHome, Version gradle, string revision,
        string runtime, IProgress<BuildProgress> progress, StreamWriter log, CancellationToken token)
    {
        string folder = Path.Combine(Directory.GetParent(source)!.FullName, "ArcSource");
        Directory.CreateDirectory(folder);
        string zip = Path.Combine(folder, "arc.zip");
        await DownloadAsync($"https://codeload.github.com/Anuken/Arc/zip/{revision}", zip, token).ConfigureAwait(false);
        string arc = Extract(zip, Path.Combine(folder, "source"), token);
        File.Delete(zip);
        await log.WriteLineAsync($"Building Arc from source: {revision}");

        var declaredModules = Regex.Matches(File.ReadAllText(Path.Combine(source, "build.gradle")),
            @"arcModule\(\s*[""']:?(extensions:[\w-]+|natives:natives-[\w-]+)[""']\s*\)")
            .Select(match => match.Groups[1].Value)
            .Where(name => !Regex.IsMatch(name, @"recorder|android|ios"))
            .Select(name => name.Replace(':', '/'));
        var modules = new[]
        {
            "arc-core", "backends/backend-sdl", "backends/backend-headless", "backends/backend-lwjgl3",
            "extensions/arcnet", "extensions/discord", "extensions/freetype", "extensions/g3d",
            "extensions/fx", "extensions/flabel", "extensions/typelabel", "extensions/packer",
            "extensions/profiling", "extensions/box2d", "extensions/tiled"
        }.Concat(declaredModules).Distinct().Where(module => Directory.Exists(Path.Combine(arc, module))).ToArray();
        string[] java = modules.Select(module => Directory.Exists(Path.Combine(arc, module, "src/main/java"))
            ? module + "/src/main/java" : module + "/src").ToArray();
        string[] resources = modules.SelectMany(module => new[]
        {
            module + "/assets", module + "/res", module + "/src/main/resources", module + "/libs/windows64", module + "/libs/openal"
        }).Concat(modules.Where(module => module.StartsWith("natives/", StringComparison.Ordinal)).Select(module => module + "/libs"))
            .Where(directory => Directory.Exists(Path.Combine(arc, directory))).Distinct().ToArray();
        string upstream = File.ReadAllText(Path.Combine(arc, "build.gradle"));
        bool lwjgl = modules.Contains("backends/backend-lwjgl3");
        string libraries = upstream.Contains("libraries.sdl =", StringComparison.Ordinal) || lwjgl ? """
            dependencies {
                implementation 'com.badlogicgames.gdx:gdx:1.9.10'
                implementation 'com.badlogicgames.gdx:gdx-freetype:1.9.10'
                implementation 'com.badlogicgames.jlayer:jlayer:1.0.1-gdx'
                implementation 'org.jcraft:jorbis:0.0.17'
            }
            jar { from { configurations.runtimeClasspath.collect { zipTree(it) } } }
            """ : "";
        if (lwjgl)
        {
            string config = Path.Combine(arc, "gradle/dependencies.gradle");
            string definitions = File.Exists(config) ? File.ReadAllText(config) : upstream;
            var lwjglVersion = Regex.Match(definitions, @"versions\.lwjgl3\s*=\s*[""']([\d.]+)[""']");
            string version = lwjglVersion.Success ? lwjglVersion.Groups[1].Value : "3.2.2";
            libraries += "\n" + $$"""
                dependencies {
                    ['lwjgl', 'lwjgl-glfw', 'lwjgl-tinyfd', 'lwjgl-jemalloc', 'lwjgl-openal',
                     'lwjgl-opengl', 'lwjgl-stb'].each { module ->
                        implementation ('org.lwjgl:' + module + ':{{version}}')
                        runtimeOnly ('org.lwjgl:' + module + ':{{version}}:natives-windows')
                    }
                }
                """;
        }
        string level = gradle.Major >= 8 ? "17" : "1.8";
        static string GroovyList(IEnumerable<string> dirs) => "[" + string.Join(", ", dirs.Select(dir => $"'{dir}'")) + "]";
        File.WriteAllText(Path.Combine(arc, "hub-build.gradle"), $$"""
            apply plugin: 'java'
            repositories { mavenCentral() }
            sourceCompatibility = '{{level}}'
            targetCompatibility = '{{level}}'
            tasks.withType(JavaCompile) { options.encoding = 'UTF-8' }
            sourceSets.main.java.srcDirs = {{GroovyList(java)}}
            sourceSets.main.resources.srcDirs = {{GroovyList(resources)}}
            jar { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
            {{libraries}}
            """);
        File.WriteAllText(Path.Combine(arc, "settings.gradle"), "rootProject.name = 'HubArc'\n");
        string arcBuild = Path.Combine(arc, "build.gradle");
        File.Move(Path.Combine(arc, "hub-build.gradle"), arcBuild, true);
        var start = GradleStart(arc, jdk, gradleHome, gradle, runtime);
        start.ArgumentList.Add("jar");
        int exit = await RunGradleAsync(start, log, progress, token).ConfigureAwait(false);
        if (exit != 0) throw new IOException($"Arc 소스 빌드 실패 (종료 코드 {exit}).");
        File.Move(Path.Combine(arc, "build", "libs", "HubArc.jar"), Path.Combine(source, "HubArc.jar"));

    }

    private ProcessStartInfo GradleStart(string source, string jdk, string gradleHome, Version gradle, string runtime)
    {
        var start = CreateJavaStart(jdk, source, runtime, false);
        start.Environment["GRADLE_USER_HOME"] = Directory.CreateDirectory(paths.Gradle).FullName;
        start.Environment["JAVA_HOME"] = jdk;
        start.Environment.Remove("ANDROID_HOME");
        start.Environment.Remove("ANDROID_SDK_ROOT");
        start.Environment.Remove("JITPACK");
        start.ArgumentList.Add("-Dorg.gradle.appname=gradle");
        start.ArgumentList.Add($"-Dmaven.repo.local={Path.Combine(runtime, "maven")}");
        string lib = Path.Combine(gradleHome, "lib");
        string? cli = Directory.EnumerateFiles(lib, "gradle-gradle-cli-main-*.jar").FirstOrDefault();
        if (cli is not null)
        {
            start.ArgumentList.Add("-jar");
            start.ArgumentList.Add(cli);
        }
        else
        {
            start.ArgumentList.Add("-classpath");
            start.ArgumentList.Add(Path.Combine(lib, $"gradle-launcher-{gradle}.jar"));
            start.ArgumentList.Add(GradleMain);
        }
        foreach (var arg in new[] { "--no-daemon", "--console=plain", "--max-workers=4" }) start.ArgumentList.Add(arg);
        return start;
    }

    private static async Task<int> RunGradleAsync(ProcessStartInfo start, StreamWriter log,
        IProgress<BuildProgress> progress, CancellationToken token)
    {
        start.RedirectStandardOutput = true;
        start.RedirectStandardError = true;
        var logLock = new object();
        using var process = new Process { StartInfo = start };
        void Collect(object sender, DataReceivedEventArgs e)
        {
            if (e.Data is not { } line) return;
            lock (logLock) log.WriteLine(line);
            if (line.StartsWith("> Task ", StringComparison.Ordinal))
                progress.Report(new(line[7..], line.Contains(":dist") ? 86 : 62));
        }
        process.OutputDataReceived += Collect;
        process.ErrorDataReceived += Collect;
        process.Start();
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
        try { await process.WaitForExitAsync(token).ConfigureAwait(false); }
        catch (OperationCanceledException)
        {
            try { process.Kill(entireProcessTree: true); }
            catch (InvalidOperationException) { }
            await process.WaitForExitAsync().ConfigureAwait(false);
            throw;
        }
        return process.ExitCode;
    }

    private static ProcessStartInfo CreateJavaStart(string jdk, string working, string runtime, bool game)
    {
        string temp = Directory.CreateDirectory(Path.Combine(runtime, "temp")).FullName;
        string home = Directory.CreateDirectory(Path.Combine(runtime, "home")).FullName;
        string roaming = Directory.CreateDirectory(Path.Combine(home, "AppData", "Roaming")).FullName;
        string local = Directory.CreateDirectory(Path.Combine(home, "AppData", "Local")).FullName;
        var start = new ProcessStartInfo(Path.Combine(jdk, "bin", game ? "javaw.exe" : "java.exe"))
        {
            UseShellExecute = false, CreateNoWindow = true, WorkingDirectory = working
        };
        start.Environment["APPDATA"] = roaming;
        start.Environment["LOCALAPPDATA"] = local;
        start.Environment["USERPROFILE"] = home;
        start.Environment["TEMP"] = temp;
        start.Environment["TMP"] = temp;
        foreach (string variable in new[] { "_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "GRADLE_OPTS" })
            start.Environment.Remove(variable);
        start.ArgumentList.Add($"-Duser.home={home}");
        start.ArgumentList.Add($"-Djava.io.tmpdir={temp}");
        start.ArgumentList.Add("-Dfile.encoding=UTF-8");
        return start;
    }

    internal static bool HasMainClass(string jar)
    {
        using var zip = ZipFile.OpenRead(jar);
        using var manifest = zip.GetEntry("META-INF/MANIFEST.MF")?.Open();
        return manifest is not null && new StreamReader(manifest).ReadToEnd().Contains("Main-Class:", StringComparison.OrdinalIgnoreCase);
    }

    internal static string HashFile(string filename)
    {
        using var stream = File.OpenRead(filename);
        return Convert.ToHexString(SHA256.HashData(stream));
    }

    private static void Clean(string directory)
    {
        if (Directory.Exists(directory)) Directory.Delete(directory, true);
    }
}
