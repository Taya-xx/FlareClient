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
    private static String active = "";
    private static boolean clearingCache;
    private volatile Process process;

    static synchronized boolean listening(String id) { return !id.isEmpty() && active.equals(id); }
    static synchronized boolean running() { return !active.isEmpty(); }
    static synchronized boolean cacheInUse() { return running() || clearingCache; }

    static synchronized boolean reserveCache() {
        if (cacheInUse()) return false;
        clearingCache = true;
        return true;
    }

    static synchronized void releaseCache() { clearingCache = false; }

    static synchronized void start(Context context, String id, String tag, String name, String certificate) throws IOException {
        if (running()) throw new LauncherMessage(R.string.build_busy);
        if (clearingCache) throw new LauncherMessage(R.string.cache_busy);
        active = id;
        try {
            context.startForegroundService(new Intent(context, AndroidBuild.class).putExtra("job", id)
                .putExtra("tag", tag).putExtra("package", name).putExtra("cert", certificate));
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
            ProcessBuilder command = RuntimeTools.command(this, intent.getStringExtra("tag"), name, intent.getStringExtra("cert"), apk);
            process = command.start();
            String recent = "";
            try (InputStream input = process.getInputStream(); OutputStream output = Files.newOutputStream(log.toPath())) {
                byte[] block = new byte[16384];
                for (int count; (count = input.read(block)) >= 0;) {
                    output.write(block, 0, count);
                    recent += new String(block, 0, count, StandardCharsets.UTF_8);
                    if (recent.length() > 2800) recent = recent.substring(recent.length() - 2800);
                }
            }
            int exit = process.waitFor();
            if (exit != 0 || !apk.isFile()) throw (recent.trim().isEmpty() ? new LauncherMessage(R.string.build_failed, exit) : new IOException(recent.trim()));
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
