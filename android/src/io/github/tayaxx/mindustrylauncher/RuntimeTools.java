package io.github.tayaxx.mindustrylauncher;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;

final class RuntimeTools {
    static File cache(Context context) { return new File(context.getCacheDir(), "source-builder"); }

    static ProcessBuilder command(Context context, String tag, String name, String certificate, File result, boolean optimized) throws Exception {
        File base = cache(context);
        Files.createDirectories(base.toPath());
        File tools = prepare(context, base);
        File scripts = new File(base, "scripts");
        Files.createDirectories(scripts.toPath());
        for (String asset : new String[]{"on-device-build.py", "LauncherSaveProvider.java", "performance.json", "LauncherMenu.java",
            "LauncherMods.java", "LauncherSquads.java"}) {
            try (InputStream stream = context.getAssets().open(asset)) {
                Files.copy(stream, new File(scripts, asset).toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        File home = new File(base, "home");
        File temp = new File(base, "tmp");
        File signing = new File(context.getFilesDir(), "game-signing");
        for (File directory : new File[]{home, temp, signing, result.getParentFile()}) Files.createDirectories(directory.toPath());
        String jdk = new File(tools, "lib/jvm/java-17-openjdk").getPath();
        String lib = new File(tools, "lib").getPath();
        String bin = new File(tools, "bin").getPath();
        String certs = new File(tools, "etc/tls/cert.pem").getPath();
        ProcessBuilder build = new ProcessBuilder(new File(tools, "bin/python3.14").getPath(),
            new File(scripts, "on-device-build.py").getPath(), tag, name, certificate, result.getPath(), Boolean.toString(optimized));
        build.directory(home).redirectErrorStream(true);
        Map<String, String> env = build.environment();
        env.put("HOME", home.getPath());
        env.put("TMPDIR", temp.getPath());
        env.put("PYTHONHOME", tools.getPath());
        env.put("PYTHONDONTWRITEBYTECODE", "1");
        env.put("PATH", jdk + "/bin:" + bin + ":/system/bin");
        env.put("LD_LIBRARY_PATH", jdk + "/lib:" + jdk + "/lib/server:" + lib);
        env.put("JAVA_HOME", jdk);
        env.put("JAVA_TOOL_OPTIONS", "-Djava.home=" + jdk + " -Duser.home=" + home + " -Djava.io.tmpdir=" + temp
            + " -XX:-UsePerfData");
        env.put("MINDUSTRY_JAVA_SHIM", new File(context.getApplicationInfo().nativeLibraryDir, "libml_java_home.so").getPath());
        env.put("MINDUSTRY_JLI_LIBRARY", new File(jdk + "/lib/libjli.so").getCanonicalFile().getName());
        env.put("SSL_CERT_FILE", certs);
        env.put("MINDUSTRY_SIGNING_DIR", signing.getPath());
        return build;
    }

    private static File prepare(Context context, File base) throws Exception {
        JSONObject catalog;
        try (InputStream list = context.getAssets().open("toolchain/catalog.json")) {
            catalog = new JSONObject(Cloud.text(Cloud.read(list, 16384)));
        }
        long revision = catalog.optLong("revision",
            context.getPackageManager().getPackageInfo(context.getPackageName(), 0).getLongVersionCode());
        File tools = new File(base, "toolchain-" + revision);
        if (new File(tools, "bin/python3.14").canExecute()) return tools;
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        String selected = "";
        for (String abi : Build.SUPPORTED_ABIS) {
            if (catalog.has(abi)) { selected = abi; break; }
        }
        if (selected.isEmpty()) throw new LauncherMessage(R.string.cpu_unsupported);
        Path stage = Files.createTempDirectory(base.toPath(), "toolchain-install-");
        try {
            JSONObject tree = null;
            try (ZipInputStream zip = new ZipInputStream(archive(context, selected, catalog.getJSONObject(selected), stage))) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                    String name = entry.getName();
                    if (name.equals("tree.json")) tree = new JSONObject(Cloud.text(Cloud.read(zip, 2 * 1024 * 1024)));
                    else if (name.startsWith("files/") && !entry.isDirectory()) {
                        Path output = inside(stage, name.substring(6));
                        Files.createDirectories(output.getParent());
                        Files.copy(zip, output);
                    }
                }
            }
            if (tree == null) throw new LauncherMessage(R.string.tools_catalog_invalid);
            Files.deleteIfExists(stage.resolve("bundle.zip"));
            for (var paths = tree.keys(); paths.hasNext();) {
                String path = paths.next();
                JSONObject item = tree.getJSONObject(path);
                if (item.optBoolean("asset")) continue;
                Path link = inside(stage, path);
                Files.createDirectories(link.getParent());
                if (item.has("native")) {
                    String library = item.getString("native");
                    if (!library.matches("libml_[0-9a-f]{14}\\.so")) throw new IOException("Invalid native library name");
                    File file = new File(nativeDir, library);
                    if (!file.isFile()) throw new LauncherMessage(R.string.native_missing, library);
                    if (path.startsWith("lib/jvm/java-17-openjdk/lib/") && path.endsWith(".so")) {
                        // OpenJDK locates modules and sibling libraries relative to these shared libraries.
                        Files.copy(file.toPath(), link);
                        if (!link.toFile().setReadOnly()) throw new LauncherMessage(R.string.jdk_readonly);
                    } else Os.symlink(file.getPath(), link.toString());
                } else {
                    Path target = inside(stage, item.getString("link"));
                    Os.symlink(link.getParent().relativize(target).toString(), link.toString());
                }
            }
            if (tools.exists()) clear(tools.toPath());
            Files.move(stage, tools.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return tools;
        } finally { clear(stage); }
    }

    private static InputStream archive(Context context, String abi, JSONObject asset, Path stage) throws Exception {
        try { return context.getAssets().open("toolchain/" + abi + ".zip"); }
        catch (FileNotFoundException usePublishedArchive) { }
        String tag = asset.getString("tag"), name = asset.getString("name"), digest = asset.getString("sha256");
        long size = asset.getLong("size");
        if (!tag.matches("v[1-9][0-9]*") || !name.matches("[A-Za-z0-9._-]+\\.zip") ||
            size <= 0 || size > 256L * 1024 * 1024 || !digest.matches("[0-9a-f]{64}"))
            throw new LauncherMessage(R.string.tools_url_invalid);
        File archive = stage.resolve("bundle.zip").toFile();
        LauncherUpdate.download("https://github.com/" + Cloud.RELEASE + "/releases/download/" + tag + "/" + name,
            size, digest, archive);
        return Files.newInputStream(archive.toPath());
    }

    private static Path inside(Path directory, String name) throws IOException {
        Path file = directory.resolve(name).normalize();
        if (!file.startsWith(directory) || file.equals(directory)) throw new IOException("Invalid toolchain path");
        return file;
    }

    static long measure(File directory) throws IOException {
        if (!directory.exists()) return 0;
        try (var stream = Files.walk(directory.toPath())) {
            long bytes = 0;
            for (var paths = stream.iterator(); paths.hasNext();) {
                Path file = paths.next();
                if (Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) bytes += Files.size(file);
            }
            return bytes;
        }
    }

    static void clear(Path directory) throws IOException {
        if (!Files.exists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(directory, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override public java.nio.file.FileVisitResult postVisitDirectory(Path file, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }
}
