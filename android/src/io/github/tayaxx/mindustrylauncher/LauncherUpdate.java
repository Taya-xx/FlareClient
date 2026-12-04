package io.github.tayaxx.mindustrylauncher;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.*;
import java.util.Arrays;
import org.json.*;

final class LauncherUpdate {
    private static final String LATEST = "https://api.github.com/repos/" + Cloud.RELEASE + "/releases/latest";
    private static final String DOWNLOAD = "https://github.com/" + Cloud.RELEASE + "/releases/download/";
    private static final long LIMIT = 512L * 1024 * 1024;

    static boolean enabled(Context context) throws PackageManager.NameNotFoundException {
        android.os.Bundle metadata = context.getPackageManager().getApplicationInfo(context.getPackageName(),
            PackageManager.GET_META_DATA).metaData;
        return metadata != null && metadata.getBoolean("io.github.tayaxx.mindustrylauncher.PUBLIC_RELEASE");
    }

    static boolean prepare(Context context) throws Exception {
        PackageManager packages = context.getPackageManager();
        PackageInfo current = packages.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        Cloud.Reply response = Cloud.request(LATEST, "GET", null, "application/vnd.github+json", null, null);
        if (response.status != 200) return false;
        JSONObject release = response.json();
        String tag = release.optString("tag_name");
        if (!tag.matches("v[1-9][0-9]{0,9}")) return false;
        long releaseNumber = Long.parseLong(tag.substring(1));
        String installedName = current.versionName == null ? "" : current.versionName;
        if (installedName.matches("v[1-9][0-9]{0,9}") && releaseNumber < Long.parseLong(installedName.substring(1))) return false;
        String name = "Mindustry-Launcher-" + tag + ".apk";
        String url = DOWNLOAD + tag + "/" + name;
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!name.equals(asset.optString("name")) || !url.equals(asset.optString("browser_download_url"))) continue;
            String label = asset.optString("label");
            long version = label.matches("android-version-code:[1-9][0-9]{0,9}") ? Long.parseLong(label.substring(21)) : releaseNumber;
            if (version <= current.getLongVersionCode()) return false;
            long size = asset.optLong("size");
            String digest = asset.optString("digest");
            if (size <= 0 || size > LIMIT || !digest.matches("sha256:[0-9a-fA-F]{64}")) return false;
            File temporary = File.createTempFile("launcher-update-", ".apk", context.getCacheDir());
            try {
                download(url, size, digest.substring(7), temporary);
                PackageInfo update = packages.getPackageArchiveInfo(temporary.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
                if (update == null || !current.packageName.equals(update.packageName) ||
                    update.getLongVersionCode() != version || !tag.equals(update.versionName) || update.signingInfo == null ||
                    !Arrays.equals(current.signingInfo.getApkContentsSigners(), update.signingInfo.getApkContentsSigners()))
                    throw new LauncherMessage(R.string.update_mismatch);
                Files.move(temporary.toPath(), BuildFiles.updateApk(context).toPath(), StandardCopyOption.REPLACE_EXISTING);
                return true;
            } finally { Files.deleteIfExists(temporary.toPath()); }
        }
        return false;
    }

    static void download(String address, long size, String expected, File target) throws Exception {
        URL url = new URL(address);
        for (int redirects = 0; redirects < 4; redirects++) {
            if (!url.getProtocol().equals("https")) throw new IOException("Invalid update download URL");
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "Mindustry-Launcher/1");
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400 && connection.getHeaderField("Location") != null) {
                    url = new URL(url, connection.getHeaderField("Location"));
                    continue;
                }
                if (status != 200) throw new LauncherMessage(R.string.github_download_failed, status);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long total = 0;
                try (InputStream input = connection.getInputStream(); OutputStream output = new FileOutputStream(target)) {
                    byte[] buffer = new byte[65536];
                    for (int count; (count = input.read(buffer)) != -1;) {
                        total += count;
                        if (total > size) throw new LauncherMessage(R.string.download_size);
                        digest.update(buffer, 0, count);
                        output.write(buffer, 0, count);
                    }
                }
                if (total != size || !Cloud.hex(digest.digest()).equalsIgnoreCase(expected))
                    throw new LauncherMessage(R.string.download_hash);
                return;
            } finally { connection.disconnect(); }
        }
        throw new IOException("Too many update download redirects");
    }
}
