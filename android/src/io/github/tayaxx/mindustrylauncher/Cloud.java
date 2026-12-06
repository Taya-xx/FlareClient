package io.github.tayaxx.mindustrylauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

final class Cloud {
    static final int LIMIT = 48 * 1024 * 1024;
    static final String RELEASE = "Taya-xx/FlareClient";
    private static final String PREVIOUS_RELEASE = "Taya-xx/MindustryLauncher";
    static final String FILE = ".mindustry-launcher/data-v1.zip";
    final Context context;
    final File workspace;
    final SharedPreferences prefs;

    Cloud(Context context) {
        this.context = context;
        this.prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        this.workspace = new File(context.getFilesDir(), "workspace");
    }

    static final class Reply {
        final int status;
        final byte[] bytes;
        Reply(int status, byte[] bytes) { this.status = status; this.bytes = bytes; }
        JSONObject json() throws Exception { return new JSONObject(text(bytes)); }
        void check() throws IOException {
            if (status >= 200 && status < 300) return;
            if (status == 401) throw new LauncherMessage(R.string.github_reauth);
            throw new LauncherMessage(R.string.github_request, status);
        }
    }

    String clientId() {
        String local = prefs.getString("github-client", "");
        if (!local.isEmpty()) return local;
        try (InputStream input = context.getAssets().open("github-client-id.txt")) {
            return text(read(input, 256)).trim();
        } catch (IOException ignored) { return ""; }
    }

    JSONObject device(String client) throws Exception {
        Reply response = request("https://github.com/login/device/code", "POST", null, "application/json",
            "application/x-www-form-urlencoded", utf("client_id=" + encode(client) + "&scope=read%3Auser%20repo"));
        JSONObject data = response.json();
        if (!data.has("device_code")) throw new LauncherMessage(R.string.device_id_invalid);
        return data;
    }

    String waitCredential(String client, JSONObject device) throws Exception {
        int interval = Math.max(5, device.optInt("interval", 5));
        long until = device.getLong("expires_at");
        while (System.currentTimeMillis() < until) {
            Thread.sleep(1000L * interval);
            if (System.currentTimeMillis() >= until) break;
            JSONObject data;
            try {
                data = request("https://github.com/login/oauth/access_token", "POST", null, "application/json",
                    "application/x-www-form-urlencoded", utf("client_id=" + encode(client) + "&device_code=" +
                        encode(device.getString("device_code")) + "&grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code")).json();
            } catch (IOException temporary) { continue; }
            if (data.has("access_token")) return encodeCredential(data, client);
            String error = data.optString("error");
            if (error.equals("slow_down")) interval += 5;
            else if (error.equals("access_denied")) throw new LauncherMessage(R.string.oauth_denied);
            else if (error.equals("expired_token")) break;
            else if (!error.equals("authorization_pending")) throw new LauncherMessage(R.string.oauth_failed, error);
        }
        throw new LauncherMessage(R.string.oauth_expired);
    }

    JSONObject user(String token) throws Exception {
        Reply result = api("user", token, null, null);
        result.check();
        return result.json();
    }

    List<String> repositories(String token) throws Exception {
        List<String> names = new ArrayList<>();
        for (int page = 1; ; page++) {
            Reply response = api("user/repos?visibility=private&affiliation=owner,collaborator,organization_member&per_page=100&page=" + page, token, null, null);
            response.check();
            JSONArray list = new JSONArray(text(response.bytes));
            for (int i = 0; i < list.length(); i++) {
                JSONObject repo = list.getJSONObject(i);
                JSONObject access = repo.optJSONObject("permissions");
                String name = repo.getString("full_name");
                if (repo.optBoolean("private") && !repo.optBoolean("archived") && access != null &&
                    access.optBoolean("push") && !isDistributionRepository(name)) names.add(name);
            }
            if (list.length() < 100) return names;
        }
    }

    void connect(String credential, JSONObject user, String repo) throws Exception {
        verifyRepository(repo, accessToken(credential));
        synchronized (prefs) {
            boolean saved = putSecret(prefs.edit(), "token", credential)
                .putString("user", user.getString("login")).putString("avatar", user.getString("avatar_url"))
                .putString("repo", repo).commit();
            if (!saved) throw new LauncherMessage(R.string.github_credential_save_failed);
        }
    }

    private static String encodeCredential(JSONObject response, String client) throws Exception {
        JSONObject stored = new JSONObject().put("access_token", response.getString("access_token")).put("client_id", client);
        long lifetime = response.optLong("expires_in");
        if (lifetime > 0 && lifetime <= Integer.MAX_VALUE)
            stored.put("expires_at", System.currentTimeMillis() + lifetime * 1000L);
        String refresh = response.optString("refresh_token");
        if (!refresh.isEmpty()) stored.put("refresh_token", refresh);
        return stored.toString();
    }

    static String accessToken(String credential) throws Exception {
        return credential.startsWith("{") ? new JSONObject(credential).getString("access_token") : credential;
    }

    private static final Object TOKEN_REFRESH = new Object();

    private String token() throws Exception {
        synchronized (TOKEN_REFRESH) {
            String snapshot, stored;
            synchronized (prefs) {
                snapshot = prefs.getString("token", "");
                stored = secret("token");
            }
            if (!stored.startsWith("{")) return stored;
            JSONObject entry = new JSONObject(stored);
            String access = entry.getString("access_token");
            String refresh = entry.optString("refresh_token");
            long expiry = entry.optLong("expires_at");
            long now = System.currentTimeMillis();
            if (expiry == 0 || expiry > now + 60000L) return access;
            if (refresh.isEmpty()) {
                if (expiry > now) return access;
                throw new LauncherMessage(R.string.github_reauth);
            }

            String client = entry.getString("client_id");
            Reply reply = request("https://github.com/login/oauth/access_token", "POST", null, "application/json",
                "application/x-www-form-urlencoded", utf("client_id=" + encode(client) +
                    "&grant_type=refresh_token&refresh_token=" + encode(refresh)));
            if (reply.status == 401) reply.check();
            JSONObject result = reply.json();
            String error = result.optString("error");
            if (error.equals("bad_refresh_token") || error.equals("expired_token") || error.equals("invalid_grant"))
                throw new LauncherMessage(R.string.github_reauth);
            reply.check();
            if (!result.has("access_token")) throw new LauncherMessage(R.string.oauth_failed, error);
            String next = encodeCredential(result, client);
            synchronized (prefs) {
                if (!snapshot.equals(prefs.getString("token", ""))) throw new LauncherMessage(R.string.github_reauth);
                if (!putSecret(prefs.edit(), "token", next).commit())
                    throw new LauncherMessage(R.string.github_credential_save_failed);
            }
            return accessToken(next);
        }
    }

    SharedPreferences.Editor putSecret(SharedPreferences.Editor editor, String name, String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, tokenKey());
        return editor.putString(name, b64(cipher.doFinal(utf(value)))).putString(name + "-iv", b64(cipher.getIV()));
    }

    String secret(String name) throws Exception {
        String sealed = prefs.getString(name, "");
        if (sealed.isEmpty()) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, tokenKey(), new GCMParameterSpec(128, unb64(prefs.getString(name + "-iv", ""))));
        return text(cipher.doFinal(unb64(sealed)));
    }

    void logout() {
        synchronized (prefs) {
            prefs.edit().remove("token").remove("token-iv").remove("user").remove("avatar").remove("repo").apply();
        }
    }

    private static synchronized SecretKey tokenKey() throws Exception {
        KeyStore vault = KeyStore.getInstance("AndroidKeyStore");
        vault.load(null);
        String alias = "github-token";
        if (vault.containsAlias(alias)) return (SecretKey) vault.getKey(alias, null);
        KeyGenerator key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        key.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return key.generateKey();
    }

    int sync() throws Exception {
        String repo = prefs.getString("repo", "");
        if (repo.isEmpty()) return 0;
        String token = token();
        if (token.isEmpty() || !repo.equals(prefs.getString("repo", ""))) throw new LauncherMessage(R.string.github_reauth);
        verifyRepository(repo, token);
        File index = new File(context.getFilesDir(), "cloud-" + hash(utf(repo.toLowerCase(Locale.ROOT))) + ".json");
        JSONObject prior = index.isFile() ? new JSONObject(text(Files.readAllBytes(index.toPath()))) : new JSONObject();
        Map<String, byte[]> local = new TreeMap<>();
        scan(workspace, "", local);
        String path = "repos/" + repo + "/contents/" + FILE;
        for (int attempt = 0; attempt < 3; attempt++) {
            Reply metadata = api(path, token, "application/vnd.github.object+json", null);
            String sha = null;
            Map<String, byte[]> remote = new TreeMap<>();
            if (metadata.status != 404) {
                metadata.check();
                JSONObject json = metadata.json();
                sha = json.getString("sha");
                if (json.getLong("size") > LIMIT || !sha.matches("[0-9a-f]{40}")) throw new LauncherMessage(R.string.invalid_sync_size);
                if ("base64".equals(json.optString("encoding"))) remote = unpack(unb64(json.getString("content")));
                else {
                    Reply raw = api("repos/" + repo + "/git/blobs/" + sha, token, "application/vnd.github.raw+json", null);
                    raw.check(); remote = unpack(raw.bytes);
                }
            }
            Set<String> keys = new TreeSet<>(local.keySet());
            keys.addAll(remote.keySet());
            Map<String, byte[]> merged = new TreeMap<>();
            int conflicts = 0;
            for (String key : keys) {
                byte[] l = local.get(key), r = remote.get(key);
                String old = prior.isNull(key) ? null : prior.getString(key);
                boolean edited = !Objects.equals(old, hash(l));
                if (edited && !Objects.equals(old, hash(r)) && !Arrays.equals(l, r)) conflicts++;
                byte[] selected = edited ? l : r;
                if (selected != null) merged.put(key, selected);
            }
            if (!same(merged, remote)) {
                JSONObject body = new JSONObject().put("message", "Sync Flare Client data").put("content", b64(pack(merged)));
                if (sha != null) body.put("sha", sha);
                Reply update = api(path, token, null, body);
                if (update.status == 409 || update.status == 422) continue;
                update.check();
            }
            for (String key : keys) {
                byte[] data = merged.get(key);
                if (Arrays.equals(local.get(key), data)) continue;
                File destination = new File(workspace, key);
                if (data == null) Files.deleteIfExists(destination.toPath());
                else write(destination, data);
            }
            JSONObject baseline = new JSONObject();
            for (Map.Entry<String, byte[]> entry : merged.entrySet()) baseline.put(entry.getKey(), hash(entry.getValue()));
            write(index, utf(baseline.toString()));
            return conflicts;
        }
        throw new LauncherMessage(R.string.sync_remote_changed);
    }

    private static boolean isDistributionRepository(String name) {
        return name.equalsIgnoreCase(RELEASE) || name.equalsIgnoreCase(PREVIOUS_RELEASE);
    }

    private void verifyRepository(String repo, String token) throws Exception {
        if (isDistributionRepository(repo) || !repo.matches("[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+") || repo.endsWith("/..") || repo.endsWith("/."))
            throw new LauncherMessage(R.string.sync_distinct);
        Reply result = api("repos/" + repo, token, null, null);
        result.check();
        if (!result.json().optBoolean("private")) throw new LauncherMessage(R.string.sync_private);
    }

    static Reply api(String path, String token, String accept, JSONObject body) throws Exception {
        return request("https://api.github.com/" + path, body == null ? "GET" : "PUT", token,
            accept == null ? "application/vnd.github+json" : accept, "application/json", body == null ? null : utf(body.toString()));
    }

    static Reply request(String address, String method, String token, String accept, String type, byte[] body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(90000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        connection.setRequestProperty("User-Agent", "Mindustry-Launcher/1");
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("Cache-Control", "no-cache");
        if (token != null && !token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", type);
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(body); }
            }
            int status = connection.getResponseCode();
            try (InputStream input = status < 400 ? connection.getInputStream() : connection.getErrorStream()) {
                return new Reply(status, input == null ? new byte[0] : read(input, LIMIT + 65536));
            }
        } finally { connection.disconnect(); }
    }

    static void scan(File directory, String prefix, Map<String, byte[]> result) throws Exception {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (Files.isSymbolicLink(file.toPath())) continue;
            String key = prefix + file.getName();
            if (file.isDirectory()) scan(file, key + "/", result);
            else if (valid(key)) {
                if (file.length() > LIMIT) throw new LauncherMessage(R.string.save_limit);
                result.put(key, Files.readAllBytes(file.toPath()));
            }
        }
    }

    static Map<String, byte[]> unpack(byte[] bytes) throws Exception {
        Map<String, byte[]> result = new TreeMap<>();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        int remaining = LIMIT;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (!valid(name) || !names.add(name) || result.size() >= 10000) throw new LauncherMessage(R.string.sync_invalid_path);
                byte[] data = read(zip, remaining);
                remaining -= data.length;
                result.put(name, data);
            }
        }
        return result;
    }

    static byte[] pack(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int remaining = LIMIT;
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                remaining -= entry.getValue().length;
                if (remaining < 0 || !valid(entry.getKey()) || entries.size() > 10000) throw new LauncherMessage(R.string.data_limit);
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        if (output.size() > LIMIT) throw new LauncherMessage(R.string.compressed_limit);
        return output.toByteArray();
    }

    static boolean portable(String path) {
        String[] p = path.split("/", -1);
        if (p.length == 1) return Arrays.asList("settings.bin", "settings_backup.bin", "io.anuke.mindustry", "servers.dat").contains(p[0]);
        return Arrays.asList("saves", "mindustry-saves", "maps", "mindustry-maps", "schematics", "mods", "screenshots", "settings_backups").contains(p[0]);
    }

    private static boolean valid(String key) {
        if (!safe(key)) return false;
        String[] p = key.split("/");
        if (p.length < 3 || !p[1].matches("[0-9a-f]{32}") || p[1].equals("00000000000000000000000000000000")) return false;
        if (p[0].equals("users")) return p.length == 3 ? Arrays.asList("user.json", "initialized.json").contains(p[2]) :
            p[2].equals("prefs") || p[2].equals("game") && portable(key.split("/", 4)[3]);
        if (!p[0].equals("profiles")) return false;
        if (p.length == 3) return p[2].equals("profile.json") || p[2].equals("image");
        return p.length >= 6 && p[2].equals("versions") && validTag(p[3]) &&
            (p[4].equals("prefs") || p[4].equals("game") && portable(key.split("/", 6)[5]));
    }

    static boolean validTag(String tag) { return tag.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,89}") && !tag.endsWith("."); }
    static boolean safe(String key) {
        if (key.isEmpty() || key.length() > 512) return false;
        for (String p : key.split("/", -1)) {
            if (p.isEmpty() || p.endsWith(".") || p.endsWith(" ") || p.matches("(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?$")) return false;
            for (int i = 0; i < p.length(); i++) if (Character.isISOControl(p.charAt(i)) || "<>:\"\\|?*".indexOf(p.charAt(i)) >= 0) return false;
        }
        return true;
    }

    static boolean same(Map<String, byte[]> left, Map<String, byte[]> right) {
        if (!left.keySet().equals(right.keySet())) return false;
        for (String key : left.keySet()) if (!Arrays.equals(left.get(key), right.get(key))) return false;
        return true;
    }
    static void write(File file, byte[] bytes) throws Exception {
        File parent = file.getParentFile();
        if (!parent.exists() && !parent.mkdirs()) throw new LauncherMessage(R.string.save_folder);
        File staged = File.createTempFile("sync-", ".tmp", parent);
        try {
            Files.write(staged.toPath(), bytes);
            Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(staged.toPath()); }
    }
    static byte[] read(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[32768];
        int n;
        while ((n = input.read(buffer)) != -1) {
            if (output.size() + n > limit) throw new LauncherMessage(R.string.sync_size_limit);
            output.write(buffer, 0, n);
        }
        return output.toByteArray();
    }
    static String hash(byte[] value) throws Exception {
        if (value == null) return null;
        return hex(MessageDigest.getInstance("SHA-256").digest(value));
    }
    static String hex(byte[] digest) {
        char[] text = new char[digest.length * 2];
        String symbols = "0123456789abcdef";
        for (int i = 0; i < digest.length; i++) {
            text[i * 2] = symbols.charAt((digest[i] >> 4) & 15);
            text[i * 2 + 1] = symbols.charAt(digest[i] & 15);
        }
        return new String(text);
    }
    static byte[] utf(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    static String text(byte[] value) { return new String(value, StandardCharsets.UTF_8); }
    static String b64(byte[] value) { return Base64.encodeToString(value, Base64.NO_WRAP); }
    static byte[] unb64(String value) { return Base64.decode(value, Base64.DEFAULT); }
    static String encode(String value) throws Exception { return URLEncoder.encode(value, "UTF-8"); }
}
