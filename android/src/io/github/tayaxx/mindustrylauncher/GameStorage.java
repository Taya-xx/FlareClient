package io.github.tayaxx.mindustrylauncher;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.zip.*;
import org.json.JSONObject;

final class GameStorage {
    private static final String EXISTING_GAME_LOCK = "게임이 실행 중입니다. 게임을 닫은 뒤 저장을 동기화해 주세요.";
    static final String PLAY = "io.github.tayaxx.mindustrylauncher.PLAY";
    static final int LAUNCHER_MODS = 1 << 18;
    // Classic does not support campaign, research, mods, or schematics.
    private static final int LATER_SHARES = 7 | (15 << 7);
    final Context context;
    final Cloud cloud;
    final SharedPreferences prefs;

    GameStorage(Context context, Cloud cloud) {
        this.context = context;
        this.cloud = cloud;
        this.prefs = cloud.prefs;
    }

    static String id(JSONObject profile) throws Exception {
        return UUID.fromString(profile.getString("Id")).toString().replace("-", "");
    }

    static boolean supportsOptimization(String tag) { return "v160.8".equals(tag); }

    static int supportedShares(String family) {
        if ("Classic".equals(family)) return ~(LAUNCHER_MODS | LATER_SHARES);
        return "v8".equals(family) ? -1 : ~LAUNCHER_MODS;
    }

    static String packageName(JSONObject profile) throws Exception {
        return packageName(id(profile), profile.getString("Tag"), profile.optBoolean("Optimized"));
    }

    private static String packageName(String id, String tag, boolean optimized) throws Exception {
        if (!id.matches("[0-9a-f]{32}") || !Cloud.validTag(tag)) throw new LauncherMessage(R.string.invalid_profile_version);
        if (optimized && !supportsOptimization(tag)) throw new LauncherMessage(R.string.performance_unavailable);
        String build = optimized ? tag + "\nperformance:10" : tag;
        return "io.github.tayaxx.mindustrylauncher.game.p" + id + ".b" + Cloud.hash(Cloud.utf(build)).substring(0, 12);
    }

    static String family(String tag, String name) {
        java.util.regex.Matcher major = java.util.regex.Pattern.compile("(?i)^v?([1-9][0-9]*)(?:\\.[0-9]+)?\\s+(?:Build|Release|Alpha|Beta)\\b").matcher(name);
        int value = 8;
        if (major.find()) {
            try { value = Integer.parseInt(major.group(1)); } catch (NumberFormatException ignored) { }
        } else {
            java.util.regex.Matcher build = java.util.regex.Pattern.compile("(?i)^v?(\\d+)").matcher(tag);
            if (build.find()) try {
                int number = Integer.parseInt(build.group(1));
                value = number < 33 ? number : number <= 40 ? 3 : number <= 104 ? 4 : number <= 126 ? 6 : number <= 146 ? 7 : 8;
            } catch (NumberFormatException ignored) { }
        }
        return value <= 3 ? "Classic" : value <= 5 ? "v4–v5" : "v" + value;
    }

    void prepare(JSONObject profile) throws Exception {
        collect();
        String id = id(profile), tag = profile.getString("Tag");
        String user = profile.isNull("UserId") ? "" : UUID.fromString(profile.getString("UserId")).toString().replace("-", "");
        int flags = 0;
        if (!user.isEmpty()) {
            File record = new File(cloud.workspace, "users/" + user + "/user.json");
            if (!record.isFile()) throw new LauncherMessage(R.string.unknown_user);
            JSONObject item = new JSONObject(Cloud.text(Files.readAllBytes(record.toPath())));
            if (!item.getString("Family").equals(family(tag, ""))) throw new LauncherMessage(R.string.version_group_diff);
            flags = item.getInt("Shares");
        }
        Map<String, byte[]> game = readLocal(profilePath(id, tag));
        if (flags != 0) {
            int overlay = flags & initialized(user);
            filterInto(readLocal(userPath(user)), game, overlay);
        }
        String app = packageName(profile);
        exchange(app, "import", game);
        prefs.edit().putString("session-id", id).putString("session-version", tag).putString("session-package", app)
            .putString("session-user", user).putInt("session-shares", flags).commit();
    }

    void collect() throws Exception {
        String id = prefs.getString("session-id", "");
        if (id.isEmpty()) return;
        String tag = prefs.getString("session-version", "");
        String user = prefs.getString("session-user", "");
        int flags = prefs.getInt("session-shares", 0);
        String app = prefs.getString("session-package", "");
        if (app.isEmpty()) app = packageName(id, tag, false);
        Map<String, byte[]> game = exchange(app, "export", null);
        File privateFiles = profilePath(id, tag);
        if (flags != 0) {
            var shared = readLocal(userPath(user));
            filterInto(game, shared, flags);
            filterInto(readLocal(privateFiles), game, flags);
            writeTree(userPath(user), shared);
            Cloud.write(marker(user), Cloud.utf(new JSONObject().put("Parts", flags | initialized(user)).toString()));
        }
        writeTree(privateFiles, game);
        cancelSession();
    }

    void cancelSession() {
        prefs.edit().remove("session-id").remove("session-version").remove("session-package").remove("session-user").remove("session-shares").commit();
    }

    void saveUser(JSONObject user, boolean editing, Map<String, String> families) throws Exception {
        String id = id(user);
        File record = new File(userRoot(id), "user.json");
        if (editing) {
            JSONObject prior = userRecord(record);
            int removed = prior.getInt("Shares") & ~user.getInt("Shares");
            if (removed != 0) preserveShares(prior, linkedProfiles(id), removed, families);
        }
        Cloud.write(record, Cloud.utf(user.toString()));
    }

    void deleteUser(JSONObject user, Map<String, String> families) throws Exception {
        String id = id(user);
        File root = userRoot(id);
        JSONObject prior = userRecord(new File(root, "user.json"));
        var linked = linkedProfiles(id);
        preserveShares(prior, linked, prior.getInt("Shares"), families);

        for (var entry : linked.entrySet()) {
            entry.getValue().put("UserId", JSONObject.NULL);
            Cloud.write(entry.getKey(), Cloud.utf(entry.getValue().toString()));
        }
        // Remove the record and its files from the sync workspace in one move.
        File retired = new File(root.getParentFile(), ".removed-" + UUID.randomUUID());
        Files.move(root.toPath(), retired.toPath(), StandardCopyOption.ATOMIC_MOVE);
        RuntimeTools.clear(retired.toPath());
    }

    private static JSONObject userRecord(File record) throws Exception {
        if (!record.isFile()) throw new LauncherMessage(R.string.unknown_user);
        return new JSONObject(Cloud.text(Files.readAllBytes(record.toPath())));
    }

    private Map<File, JSONObject> linkedProfiles(String user) throws Exception {
        var linked = new LinkedHashMap<File, JSONObject>();
        File profiles = new File(cloud.workspace, "profiles");
        if (!profiles.exists()) return linked;
        try (var folders = Files.newDirectoryStream(profiles.toPath())) {
            for (var folder : folders) {
                if (!folder.getFileName().toString().matches("[0-9a-f]{32}")) continue;
                File record = folder.resolve("profile.json").toFile();
                if (!record.isFile()) continue;
                JSONObject profile = new JSONObject(Cloud.text(Files.readAllBytes(record.toPath())));
                if (!profile.isNull("UserId") && UUID.fromString(profile.getString("UserId")).toString()
                    .replace("-", "").equals(user)) linked.put(record, profile);
            }
        }
        return linked;
    }

    private void preserveShares(JSONObject user, Map<File, JSONObject> linked, int removed,
        Map<String, String> families) throws Exception {
        String id = id(user);
        String activeProfile = prefs.getString("session-id", "");
        if (id.equals(prefs.getString("session-user", ""))) collect();
        else if (!activeProfile.isEmpty()) {
            for (JSONObject profile : linked.values()) {
                if (activeProfile.equals(id(profile))) { collect(); break; }
            }
        }
        if (removed == 0 || linked.isEmpty()) return;
        int parts = initialized(id) & removed;
        if (parts == 0) return;

        var shared = readLocal(userPath(id));
        var settings = includesSettings(parts) ? readSettings(shared) : Collections.<String, byte[]>emptyMap();
        File sharedPrefs = new File(userRoot(id), "prefs/io.anuke.moment");
        for (var entry : linked.entrySet()) {
            JSONObject profile = entry.getValue();
            Set<String> tags = new LinkedHashSet<>();
            tags.add(profile.getString("Tag"));
            File versions = new File(entry.getKey().getParentFile(), "versions");
            if (versions.exists()) try (var folders = Files.newDirectoryStream(versions.toPath())) {
                for (var version : folders)
                    if (Files.isDirectory(version) && !Files.isSymbolicLink(version)) tags.add(version.getFileName().toString());
            }
            for (String tag : tags) {
                if (!Cloud.validTag(tag) || !user.getString("Family").equals(families.getOrDefault(tag, family(tag, "")))) continue;
                File root = profilePath(id(profile), tag);
                var before = readLocal(root);
                var next = new TreeMap<>(before);
                copyFiles(shared, next, parts);
                if (includesSettings(parts)) {
                    int legacy = legacySettingsBuild(tag);
                    if (legacy != 0)
                        mergeArc(settings, arc(next.get("io.anuke.mindustry")), next, "io.anuke.mindustry", parts, legacy >= 57);
                    if (legacy == 0 || next.containsKey("settings.bin") || next.containsKey("settings_backup.bin")) {
                        if (mergeArc(settings, readSettings(next), next, "settings.bin", parts, true))
                            next.keySet().removeIf(key -> key.equals("settings_backup.bin") || key.startsWith("settings_backups/"));
                    }
                    File prefs = new File(root.getParentFile(), "prefs/io.anuke.moment");
                    mergePreferences(sharedPrefs, prefs, parts);
                }
                writeTree(root, before, next);
            }
        }
    }

    private static int legacySettingsBuild(String tag) {
        var match = java.util.regex.Pattern.compile("(?i)^v?(4[1-9]|5[0-9]|6[0-3])(?![0-9])").matcher(tag);
        return match.find() ? Integer.parseInt(match.group(1)) : 0;
    }

    private static void mergePreferences(File source, File target, int parts) throws Exception {
        if (!source.isFile() && !target.isFile()) return;
        Properties incoming = readPreferences(source), local = readPreferences(target);
        boolean changed = false;
        for (String key : local.stringPropertyNames()) {
            if ((setting(key) & parts) == 0) continue;
            local.remove(key);
            changed = true;
        }
        for (String key : incoming.stringPropertyNames()) {
            if ((setting(key) & parts) == 0) continue;
            local.setProperty(key, incoming.getProperty(key));
            changed = true;
        }
        if (!changed) return;
        if (local.isEmpty()) { Files.deleteIfExists(target.toPath()); return; }
        var output = new ByteArrayOutputStream();
        local.storeToXML(output, null);
        Cloud.write(target, output.toByteArray());
    }

    private static Properties readPreferences(File file) throws Exception {
        var values = new Properties();
        if (file.isFile()) try (var input = Files.newInputStream(file.toPath())) { values.loadFromXML(input); }
        return values;
    }

    private File userRoot(String id) { return new File(cloud.workspace, "users/" + id); }
    private File profilePath(String id, String tag) { return new File(cloud.workspace, "profiles/" + id + "/versions/" + tag + "/game"); }
    private File userPath(String id) { return new File(userRoot(id), "game"); }
    private File marker(String id) { return new File(userRoot(id), "initialized.json"); }
    private int initialized(String id) throws Exception {
        File file = marker(id);
        return file.isFile() ? new JSONObject(Cloud.text(Files.readAllBytes(file.toPath()))).optInt("Parts") : 0;
    }

    private Map<String, byte[]> exchange(String game, String operation, Map<String, byte[]> input) throws Exception {
        Uri address = Uri.parse("content://" + game + ".launcherdata");
        ContentResolver resolver = context.getContentResolver();
        if (input == null) {
            for (int attempt = 0; ; attempt++) {
                Bundle result = resolver.call(address, operation, null, null);
                if (result == null) throw new LauncherMessage(R.string.save_no_response);
                if (!result.containsKey("error")) {
                    ParcelFileDescriptor file = result.getParcelable("data");
                    try (InputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(file)) {
                        return unpackGame(Cloud.read(stream, Cloud.LIMIT));
                    }
                }
                // The Launcher can resume before the game releases its save lock in onStop.
                String message = result.getString("error");
                if (attempt == 5 || !EXISTING_GAME_LOCK.equals(message))
                    throw saveFailure(message);
                Thread.sleep(300);
            }
        }
        File archive = File.createTempFile("game-", ".zip", context.getCacheDir());
        try {
            Files.write(archive.toPath(), packGame(input));
            try (ParcelFileDescriptor file = ParcelFileDescriptor.open(archive, ParcelFileDescriptor.MODE_READ_ONLY)) {
                Bundle arguments = new Bundle();
                arguments.putParcelable("data", file);
                Bundle result = resolver.call(address, operation, null, arguments);
                if (result == null) throw new LauncherMessage(R.string.save_no_response);
                if (result.containsKey("error")) throw saveFailure(result.getString("error"));
            }
        } finally { Files.deleteIfExists(archive.toPath()); }
        return Collections.emptyMap();
    }

    private static IOException saveFailure(String message) {
        if (message == null) return new LauncherMessage(R.string.save_no_response);
        switch (message) {
            case EXISTING_GAME_LOCK: return new LauncherMessage(R.string.save_game_lock);
            case "게임 저장이 48MiB를 넘습니다.": return new LauncherMessage(R.string.game_save_limit);
            case "지원하지 않는 저장 동작입니다.": return new LauncherMessage(R.string.save_operation_invalid);
            case "게임 저장 파일 경로가 올바르지 않습니다.": return new LauncherMessage(R.string.save_path_invalid);
            case "게임 저장 폴더를 벗어난 경로입니다.": return new LauncherMessage(R.string.save_path_outside);
            case "게임 저장 폴더를 열 수 없습니다.": return new LauncherMessage(R.string.game_save_folder);
            default: return new IOException(message);
        }
    }

    private static void filterInto(Map<String, byte[]> source, Map<String, byte[]> target, int flags) throws Exception {
        if (flags == 0) return;
        copyFiles(source, target, flags);
        if (includesSettings(flags))
            mergeArc(arc(source.get("settings.bin")), arc(target.get("settings.bin")), target, "settings.bin", flags, true);
    }

    private static void copyFiles(Map<String, byte[]> source, Map<String, byte[]> target, int flags) {
        target.keySet().removeIf(name -> (part(name) & flags) != 0);
        for (Map.Entry<String, byte[]> file : source.entrySet())
            if ((part(file.getKey()) & flags) != 0) target.put(file.getKey(), file.getValue());
    }

    private static boolean includesSettings(int parts) {
        return (parts & ~((1 << 7) | (1 << 9) | (1 << 11) | (1 << 15))) != 0;
    }

    private static boolean mergeArc(Map<String, byte[]> from, Map<String, byte[]> to, Map<String, byte[]> target,
        String file, int flags, boolean supportsBinary) throws Exception {
        boolean changed = to.entrySet().removeIf(entry -> (setting(entry.getKey()) & flags) != 0 &&
            (supportsBinary || entry.getValue()[0] != 5));
        for (var entry : from.entrySet()) {
            String key = entry.getKey();
            if ((setting(key) & flags) == 0 || !supportsBinary &&
                (entry.getValue()[0] == 5 || to.containsKey(key))) continue;
            to.put(key, entry.getValue());
            changed = true;
        }
        if (changed) target.put(file, arcBytes(to));
        return changed;
    }

    private static Map<String, byte[]> readSettings(Map<String, byte[]> game) throws Exception {
        var candidates = new ArrayList<String>();
        candidates.add("settings.bin");
        candidates.add("settings_backup.bin");
        game.keySet().stream().filter(key -> key.startsWith("settings_backups/"))
            .sorted(Comparator.reverseOrder()).forEach(candidates::add);
        Exception error = null;
        for (String file : candidates) {
            byte[] data = game.get(file);
            if (data == null) continue;
            try { return arc(data); }
            catch (IOException invalid) { error = invalid; }
        }
        if (error != null) throw error;
        return new TreeMap<>();
    }

    private static int part(String name) {
        if (name.equals("servers.dat")) return 1 << 14;
        if (!name.contains("/")) return 0;
        switch (name.substring(0, name.indexOf('/'))) {
            case "mods": return 1 << 7;
            case "schematics": return 1 << 9;
            case "maps": case "mindustry-maps": return 1 << 11;
            case "screenshots": return 1 << 15;
            case "saves": case "mindustry-saves":
                String file = name.substring(name.lastIndexOf('/') + 1);
                return prefix(file, "sector-", "zone-", "-1.", "-1-") || file.equals("-1") ? 1 : 1 << 13;
            default: return 0;
        }
    }

    private static int setting(String value) {
        String name = value.toLowerCase(Locale.ROOT);
        if (name.startsWith("launcher-mod-")) return LAUNCHER_MODS;
        if (one(name, "uuid usid name color playername ip lastdirectory lastbuild lastbuildstring lastversion playerinfo player-info steamid modcrashdisable lastmod has-mods launchid")
            || prefix(name, "uuid-", "usid-", "banned", "ip-bans", "subnet-bans")) return 0;
        if (name.equals("unlocks") || name.endsWith("-unlocked") || prefix(name, "unlock-", "unlocked-")) return 1 << 1;
        if (prefix(name, "req-", "research-")) return 1 << 2;
        if (one(name, "lastplanet last-sector-save turn turns seconds utime uturn universeseconds campaignselect sectorlist launchloadout sectorinv campaign zone lastzone launches")
            || prefix(name, "item-", "lastloadout-", "loadout-", "save--1-", "sector-", "zone-", "campaign-")
            || name.endsWith("-last-sector") || name.matches(".*-s-\\d+-info$")) return 1;
        if (one(name, "musicvol sfxvol ambientvol music sound soundvol mastervol soundenabled muted") || prefix(name, "audio-", "sound-", "music-")) return 1 << 3;
        if (one(name, "fpscap vsync fullscreen borderless uiscale pixelate zoom bloom fog smoothcamera screenshake backgroundpause textantialias minimap macnotch lighting animatedwater displayborderless resizable renderer vsyncenabled maximized effects shadows particles") || prefix(name, "window", "display-", "graphics-")) return 1 << 4;
        if (one(name, "blockselectkeys distinctcontrolgroups commandmodehold keyboard keyboard+mouse") || prefix(name, "keybind", "key-", "bind-", "controlgroup", "controller")) return 1 << 5;
        if (prefix(name, "mod-", "mod.", "mods-", "workshop-")) return 1 << 8;
        if (prefix(name, "schematic-tags", "schematic-tag-")) return 1 << 10;
        if (name.equals("servers") || prefix(name, "server-list", "favorite-server")) return 1 << 14;
        if (one(name, "rules customrules lastmode customgamemode lastmap customgame replacerules customspawns") || prefix(name, "rules-", "custom-game-")) return 1 << 12;
        if (name.startsWith("save-")) return 1 << 13;
        if (prefix(name, "editor", "mapeditor")) return 1 << 16;
        if (prefix(name, "hiscore", "highscore", "stat-", "achievement-", "record-")) return 1 << 17;
        return 1 << 6;
    }

    private static boolean one(String key, String values) { return (" " + values + " ").contains(" " + key + " "); }
    private static boolean prefix(String value, String... prefixes) {
        for (String prefix : prefixes) if (value.startsWith(prefix)) return true;
        return false;
    }

    private static Map<String, byte[]> arc(byte[] data) throws Exception {
        Map<String, byte[]> values = new TreeMap<>();
        if (data == null) return values;
        InputStream source = new ByteArrayInputStream(data);
        if (data.length > 2 && data[0] == 0x78 && ((data[0] & 255) * 256 + (data[1] & 255)) % 31 == 0)
            source = new InflaterInputStream(source);
        try (DataInputStream input = new DataInputStream(source)) {
            int count = input.readInt(), remaining = Cloud.LIMIT;
            if (count < 0 || count > 200000) throw new LauncherMessage(R.string.game_settings_invalid);
            for (int i = 0; i < count; i++) {
                String key = input.readUTF();
                int type = input.readUnsignedByte();
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                DataOutputStream output = new DataOutputStream(bytes);
                output.writeByte(type);
                int size;
                switch (type) {
                    case 0: size = 1; break;
                    case 1: case 3: size = 4; break;
                    case 2: size = 8; break;
                    case 4: size = input.readUnsignedShort(); output.writeShort(size); break;
                    case 5: size = input.readInt(); output.writeInt(size); break;
                    default: throw new LauncherMessage(R.string.game_settings_unknown);
                }
                if (size < 0 || remaining < size) throw new LauncherMessage(R.string.game_settings_large);
                remaining -= size;
                byte[] value = new byte[size];
                input.readFully(value);
                output.write(value);
                values.put(key, bytes.toByteArray());
            }
        }
        return values;
    }

    private static byte[] arcBytes(Map<String, byte[]> values) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(values.size());
            for (Map.Entry<String, byte[]> value : values.entrySet()) {
                output.writeUTF(value.getKey());
                output.write(value.getValue());
            }
        }
        return bytes.toByteArray();
    }

    private static Map<String, byte[]> readLocal(File root) throws Exception {
        Map<String, byte[]> values = new TreeMap<>();
        scan(root, "", values);
        return values;
    }

    private static void scan(File root, String prefix, Map<String, byte[]> values) throws Exception {
        File[] files = root.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (Files.isSymbolicLink(file.toPath())) continue;
            String key = prefix + file.getName();
            if (file.isDirectory()) scan(file, key + "/", values);
            else if (Cloud.safe(key) && Cloud.portable(key)) {
                try (InputStream input = Files.newInputStream(file.toPath())) { values.put(key, Cloud.read(input, Cloud.LIMIT)); }
            }
        }
    }

    private static void writeTree(File root, Map<String, byte[]> next) throws Exception {
        writeTree(root, readLocal(root), next);
    }

    private static void writeTree(File root, Map<String, byte[]> before, Map<String, byte[]> next) throws Exception {
        for (var entry : next.entrySet())
            if (!Arrays.equals(before.get(entry.getKey()), entry.getValue()))
                Cloud.write(new File(root, entry.getKey()), entry.getValue());
        for (String old : before.keySet())
            if (!next.containsKey(old)) Files.deleteIfExists(new File(root, old).toPath());
    }

    private static byte[] packGame(Map<String, byte[]> values) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int remaining = Cloud.LIMIT;
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> file : values.entrySet()) {
                remaining -= file.getValue().length;
                if (remaining < 0) throw new LauncherMessage(R.string.game_save_limit);
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static Map<String, byte[]> unpackGame(byte[] archive) throws Exception {
        Map<String, byte[]> values = new TreeMap<>();
        int remaining = Cloud.LIMIT;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                String name = entry.getName();
                if (!Cloud.safe(name) || !Cloud.portable(name) || values.containsKey(name)) throw new LauncherMessage(R.string.game_save_invalid);
                byte[] data = Cloud.read(zip, remaining);
                remaining -= data.length;
                values.put(name, data);
            }
        }
        return values;
    }
}
