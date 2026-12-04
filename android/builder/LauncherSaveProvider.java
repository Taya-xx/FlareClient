package mindustry.android;

import android.content.*;
import android.content.pm.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

public final class LauncherSaveProvider extends ContentProvider {
    private static final String LAUNCHER = "io.github.tayaxx.mindustrylauncher";
    private static final String LAUNCHER_CERT = "__LAUNCHER_CERTIFICATE__";
    private static final int LIMIT = 48 * 1024 * 1024;
    private static RandomAccessFile active;
    private static FileLock activeLock;

    static File gameDir(Context context) {
        File dir = new File(context.getFilesDir(), "launcher-data");
        dir.mkdirs();
        return dir;
    }

    static synchronized void enter(Context context) {
        if (activeLock != null) return;
        try {
            active = new RandomAccessFile(new File(context.getFilesDir(), "launcher-save.lock"), "rw");
            activeLock = active.getChannel().lock();
        } catch (IOException ex) { throw new IllegalStateException("Could not lock game save", ex); }
    }

    static synchronized void leave() {
        try {
            if (activeLock != null) activeLock.release();
            if (active != null) active.close();
        } catch (IOException ignored) { }
        finally { activeLock = null; active = null; }
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String unused, Bundle input) {
        enforceLauncher();
        Bundle result = new Bundle();
        try (RandomAccessFile session = new RandomAccessFile(new File(getContext().getFilesDir(), "launcher-save.lock"), "rw");
             FileLock lock = session.getChannel().tryLock()) {
            if (lock == null) throw new IOException("게임이 실행 중입니다. 게임을 닫은 뒤 저장을 동기화해 주세요.");
            File data = gameDir(getContext());
            if (method.equals("export")) {
                File archive = File.createTempFile("launcher-save-", ".zip", getContext().getCacheDir());
                try {
                    exportData(data, archive);
                    result.putParcelable("data", ParcelFileDescriptor.open(archive, ParcelFileDescriptor.MODE_READ_ONLY));
                } finally { Files.deleteIfExists(archive.toPath()); }
            } else if (method.equals("import") && input != null && input.containsKey("data")) {
                ParcelFileDescriptor archive = input.getParcelable("data");
                try (InputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(archive)) { importData(data, stream); }
            } else throw new IOException("지원하지 않는 저장 동작입니다.");
        } catch (Exception ex) { result.putString("error", ex.getMessage()); }
        return result;
    }

    private void enforceLauncher() {
        if (!LAUNCHER.equals(getCallingPackage())) throw new SecurityException("Launcher application required");
        try {
            PackageInfo sender = getContext().getPackageManager().getPackageInfo(LAUNCHER, PackageManager.GET_SIGNING_CERTIFICATES);
            if (sender.applicationInfo.uid != Binder.getCallingUid()) throw new SecurityException("Invalid launcher UID");
            for (Signature cert : sender.signingInfo.getApkContentsSigners()) {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(cert.toByteArray());
                StringBuilder hex = new StringBuilder();
                for (byte value : hash) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
                if (LAUNCHER_CERT.contentEquals(hex)) return;
            }
        } catch (GeneralSecurityException | PackageManager.NameNotFoundException ex) { throw new SecurityException(ex); }
        throw new SecurityException("Invalid launcher certificate");
    }

    private static void exportData(File data, File archive) throws IOException {
        Map<String, File> files = new TreeMap<>();
        scan(data, "", files);
        long total = 0;
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
            for (Map.Entry<String, File> entry : files.entrySet()) {
                total += entry.getValue().length();
                if (total > LIMIT || files.size() > 10000) throw new IOException("게임 저장이 48MiB를 넘습니다.");
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                Files.copy(entry.getValue().toPath(), zip);
                zip.closeEntry();
            }
        }
    }

    private static void importData(File data, InputStream source) throws IOException {
        Map<String, byte[]> contents = new TreeMap<>();
        int remaining = LIMIT;
        try (ZipInputStream zip = new ZipInputStream(source)) {
            for (ZipEntry item; (item = zip.getNextEntry()) != null;) {
                String path = item.getName();
                if (!safe(path) || !portable(path) || contents.containsKey(path) || contents.size() >= 10000)
                    throw new IOException("게임 저장 파일 경로가 올바르지 않습니다.");
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[32768];
                for (int read; (read = zip.read(buffer)) != -1;) {
                    remaining -= read;
                    if (remaining < 0) throw new IOException("게임 저장이 48MiB를 넘습니다.");
                    output.write(buffer, 0, read);
                }
                contents.put(path, output.toByteArray());
            }
        }
        Map<String, File> current = new TreeMap<>();
        scan(data, "", current);
        for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
            File target = new File(data, entry.getKey());
            if (!target.getCanonicalPath().startsWith(data.getCanonicalPath() + File.separator))
                throw new IOException("게임 저장 폴더를 벗어난 경로입니다.");
            File folder = target.getParentFile();
            if (!folder.exists() && !folder.mkdirs()) throw new IOException("게임 저장 폴더를 열 수 없습니다.");
            File temp = File.createTempFile("launcher-save-", ".tmp", folder);
            try {
                Files.write(temp.toPath(), entry.getValue());
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temp.toPath()); }
        }
        for (Map.Entry<String, File> old : current.entrySet())
            if (!contents.containsKey(old.getKey())) Files.deleteIfExists(old.getValue().toPath());
    }

    private static void scan(File directory, String prefix, Map<String, File> files) {
        File[] entries = directory.listFiles();
        if (entries == null) return;
        for (File entry : entries) {
            String relative = prefix + entry.getName();
            if (!safe(relative) || Files.isSymbolicLink(entry.toPath())) continue;
            if (entry.isDirectory()) scan(entry, relative + "/", files);
            else if (portable(relative)) files.put(relative, entry);
        }
    }

    private static boolean portable(String path) {
        String[] p = path.split("/", -1);
        if (p.length == 1) return Arrays.asList("settings.bin", "settings_backup.bin", "io.anuke.mindustry", "servers.dat").contains(p[0]);
        return Arrays.asList("saves", "mindustry-saves", "maps", "mindustry-maps", "schematics", "mods", "screenshots", "settings_backups").contains(p[0]);
    }

    private static boolean safe(String path) {
        if (path.isEmpty() || path.length() > 512) return false;
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ")) return false;
            for (int i = 0; i < part.length(); i++) if (Character.isISOControl(part.charAt(i)) || "<>:\"\\|?*".indexOf(part.charAt(i)) >= 0) return false;
        }
        return true;
    }

    @Override public Cursor query(Uri uri, String[] columns, String selection, String[] arguments, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
