package io.github.tayaxx.mindustrylauncher;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;

public final class BuildTransfer extends Service {
    private static final long LIMIT = 512L * 1024 * 1024;
    private static final String CHANNEL = "game-build";
    private static Listener active;
    private Listener started;

    static synchronized int start(Context context, String id) throws IOException {
        if (active != null) throw new IOException("다른 빌드가 진행 중입니다.");
        ServerSocket socket = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        active = new Listener(socket, id, BuildFiles.apk(context, id));
        try {
            context.startForegroundService(new Intent(context, BuildTransfer.class));
            new Thread(active, "game-build-transfer").start();
            return socket.getLocalPort();
        } catch (RuntimeException error) {
            close();
            throw error;
        }
    }

    static synchronized boolean listening(String id) { return active != null && active.id.equals(id); }

    static synchronized void stop(Context context, String id) {
        if (listening(id)) {
            close();
            context.stopService(new Intent(context, BuildTransfer.class));
        }
    }

    private static void close() {
        if (active == null) return;
        try { active.socket.close(); } catch (IOException ignored) { }
        active = null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int request) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Mindustry 게임 빌드", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.launcher_icon).setContentTitle("Mindustry 소스 빌드 중").setOngoing(true).build());
        synchronized (BuildTransfer.class) { started = active; }
        if (started == null) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        synchronized (BuildTransfer.class) { if (active == started) close(); }
        super.onDestroy();
    }

    private static final class Listener implements Runnable {
        private final ServerSocket socket;
        private final String id;
        private final File target;

        private Listener(ServerSocket socket, String id, File target) {
            this.socket = socket;
            this.id = id;
            this.target = target;
        }

        @Override public void run() {
            while (!socket.isClosed()) {
                try (Socket peer = socket.accept()) {
                    peer.setSoTimeout(15000);
                    DataInputStream data = new DataInputStream(new BufferedInputStream(peer.getInputStream()));
                    byte[] supplied = new byte[32];
                    data.readFully(supplied);
                    if (!MessageDigest.isEqual(id.getBytes(StandardCharsets.US_ASCII), supplied)) continue;
                    long size = data.readLong();
                    if (size <= 0 || size > LIMIT) continue;
                    receive(data, size);
                    peer.getOutputStream().write(1);
                    return;
                } catch (IOException ignored) { }
            }
        }

        private void receive(DataInputStream data, long size) throws IOException {
            Files.createDirectories(target.getParentFile().toPath());
            var temporary = Files.createTempFile(target.getParentFile().toPath(), "incoming-", ".apk");
            try {
                try (OutputStream output = Files.newOutputStream(temporary)) {
                    byte[] block = new byte[65536];
                    long remaining = size;
                    while (remaining > 0) {
                        int count = (int)Math.min(remaining, block.length);
                        data.readFully(block, 0, count);
                        output.write(block, 0, count);
                        remaining -= count;
                    }
                }
                if (!listening(id)) throw new IOException("Build transfer was cancelled");
                Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(temporary); }
        }
    }
}
