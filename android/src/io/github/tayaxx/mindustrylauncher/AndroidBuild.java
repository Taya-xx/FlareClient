package io.github.tayaxx.mindustrylauncher;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.IBinder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class AndroidBuild extends Service {
    private static final String CHANNEL = "game-build";
    private static final String STAGE_MARKER = "[launcher-stage] ";
    private static String active = "";
    private static boolean clearingCache;
    private volatile Process process;

    enum Stage {
        TOOLS(R.string.stage_tools), SDK(R.string.stage_sdk), SOURCE(R.string.stage_source),
        COMPILE(R.string.stage_compile), SIGN(R.string.stage_sign);

        final int title;
        Stage(int title) { this.title = title; }

        static Stage from(String value) {
            for (Stage stage : values()) if (stage.name().equals(value)) return stage;
            return TOOLS;
        }
    }

    static synchronized boolean listening(String id) { return !id.isEmpty() && active.equals(id); }
    static synchronized boolean running() { return !active.isEmpty(); }
    static synchronized boolean cacheInUse() { return running() || clearingCache; }

    static synchronized boolean reserveCache() {
        if (cacheInUse()) return false;
        clearingCache = true;
        return true;
    }

    static synchronized void releaseCache() { clearingCache = false; }

    static synchronized void start(Context context, String id, String tag, String name, String certificate, boolean optimized) throws IOException {
        if (running()) throw new LauncherMessage(R.string.build_busy);
        if (clearingCache) throw new LauncherMessage(R.string.cache_busy);
        active = id;
        try {
            context.startForegroundService(new Intent(context, AndroidBuild.class).putExtra("job", id)
                .putExtra("tag", tag).putExtra("package", name).putExtra("cert", certificate)
                .putExtra("optimized", optimized));
        } catch (RuntimeException error) {
            active = "";
            throw error;
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int request) {
        Context localized = LauncherLanguage.context(this);
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, localized.getString(R.string.build_channel), NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.launcher_icon)
            .setContentTitle(localized.getString(R.string.build_notification)).setOngoing(true).build());
        String id = intent == null ? "" : intent.getStringExtra("job");
        if (id == null || !listening(id)) stopSelf(request);
        else new Thread(() -> build(intent, id, request), "mindustry-source-build").start();
        return START_NOT_STICKY;
    }

    private void build(Intent intent, String id, int startId) {
        SharedPreferences prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        String name = intent.getStringExtra("package");
        String error = "";
        try {
            File apk = BuildFiles.apk(this, id);
            File log = new File(RuntimeTools.cache(this), "build.log");
            ProcessBuilder command = RuntimeTools.command(this, intent.getStringExtra("tag"), name, intent.getStringExtra("cert"), apk, intent.getBooleanExtra("optimized", false));
            process = command.start();
            StringBuilder recent = new StringBuilder();
            Stage current = Stage.TOOLS;
            try (BufferedReader input = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter output = Files.newBufferedWriter(log.toPath(), StandardCharsets.UTF_8)) {
                for (String line; (line = input.readLine()) != null;) {
                    output.write(line);
                    output.newLine();
                    if (line.startsWith(STAGE_MARKER)) {
                        Stage next = Stage.from(line.substring(STAGE_MARKER.length()));
                        if (next.ordinal() > current.ordinal() && id.equals(prefs.getString("build-job", ""))) {
                            current = next;
                            prefs.edit().putString("build-phase", current.name()).apply();
                        }
                    } else {
                        recent.append(line).append('\n');
                        if (recent.length() > 2800) recent.delete(0, recent.length() - 2800);
                    }
                }
            }
            int exit = process.waitFor();
            if (exit != 0 || !apk.isFile()) {
                String details = recent.toString().trim();
                throw (details.isEmpty() ? new LauncherMessage(R.string.build_failed, exit) : new IOException(details));
            }
        } catch (Exception failure) {
            error = LauncherMessage.display(LauncherLanguage.context(this), failure);
        } finally {
            process = null;
            synchronized (AndroidBuild.class) { if (listening(id)) active = ""; }
            if (id.equals(prefs.getString("build-job", ""))) {
                var state = prefs.edit().putBoolean("build-ended", true).putString("build-error", error);
                if (error.isEmpty()) state.putString("built:" + name, id);
                state.apply();
            }
            stopSelf(startId);
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        Process current = process;
        if (current != null) current.destroy();
        super.onDestroy();
    }
}
