package io.github.tayaxx.mindustrylauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.json.JSONObject;

final class GitHubLogin {
    private static final String SESSION = "oauth-session", CODE = "oauth-user-code", DEVICE = "oauth-device", TOKEN = "oauth-token";
    private final Activity activity;
    private final Cloud cloud;
    private final Runnable connected;
    private final Consumer<String> message;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private Future<?> task;
    private boolean resumed;

    GitHubLogin(Activity activity, Cloud cloud, Runnable connected, Consumer<String> message) {
        this.activity = activity;
        this.cloud = cloud;
        this.connected = connected;
        this.message = message;
    }

    void resume() {
        resumed = true;
        if (task == null && dialog == null && !session().isEmpty()) continueLogin();
        else showCode();
    }

    void pause() { resumed = false; }

    void close() {
        pause();
        worker.shutdownNow();
        dismiss();
    }

    void begin(String client) {
        if (!session().isEmpty()) { if (task == null) continueLogin(); else showCode(); return; }
        if (task != null) return;
        String id = UUID.randomUUID().toString();
        task = worker.submit(() -> {
            try {
                JSONObject device = cloud.device(client);
                device.put("expires_at", System.currentTimeMillis() + device.getLong("expires_in") * 1000L);
                device.put("client", client);
                if (Thread.currentThread().isInterrupted()) return;
                synchronized (cloud.prefs) {
                    cloud.putSecret(cloud.prefs.edit(), DEVICE, device.toString()).putString(SESSION, id)
                        .putString(CODE, device.getString("user_code")).commit();
                }
                activity.runOnUiThread(() -> { if (alive()) { task = null; continueLogin(); } });
            } catch (Exception error) { failure("", error); }
        });
    }

    private void continueLogin() {
        if (task != null) return;
        String id = session();
        if (id.isEmpty()) return;
        showCode();
        task = worker.submit(() -> {
            try {
                String credential = cloud.secret(TOKEN);
                if (credential.isEmpty()) {
                    JSONObject device = new JSONObject(cloud.secret(DEVICE));
                    try { credential = cloud.waitCredential(device.getString("client"), device); }
                    catch (InterruptedException cancelled) { throw cancelled; }
                    catch (Exception error) { clear(id); throw error; }
                    synchronized (cloud.prefs) {
                        if (Thread.currentThread().isInterrupted() || !id.equals(session())) return;
                        cloud.putSecret(cloud.prefs.edit(), TOKEN, credential).remove(DEVICE).remove(DEVICE + "-iv").remove(CODE).commit();
                    }
                }
                String token = Cloud.accessToken(credential);
                JSONObject account = cloud.user(token);
                List<String> repositories = cloud.repositories(token);
                String pendingCredential = credential;
                activity.runOnUiThread(() -> {
                    if (!alive() || !id.equals(session())) return;
                    task = null;
                    dismiss();
                    if (resumed) showRepositories(id, pendingCredential, account, repositories);
                });
            } catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
            catch (Exception error) {
                if (LauncherMessage.is(error, R.string.github_reauth)) clear(id);
                failure(id, error);
            }
        });
    }

    private void showCode() {
        String code = cloud.prefs.getString(CODE, "");
        if (code.isEmpty() || !resumed || !alive() || dialog != null) return;
        String id = session();
        dialog = new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.authorize_github))
            .setMessage(code + "\n\n" + activity.getString(R.string.authorize_steps))
            .setNegativeButton(activity.getString(R.string.cancel), (d, w) -> cancel(id)).setPositiveButton(activity.getString(R.string.copy_and_open), null).create();
        dialog.setOnCancelListener(d -> cancel(id));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("GitHub Device Code", code));
            try { activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/login/device"))
                .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (android.content.ActivityNotFoundException missing) { message.accept(activity.getString(R.string.browser_required)); }
        });
    }

    private void showRepositories(String id, String credential, JSONObject account, List<String> names) {
        if (names.isEmpty()) {
            new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.choose_repository))
                .setMessage(activity.getString(R.string.no_repository))
                .setPositiveButton(activity.getString(R.string.close), null).setNegativeButton(activity.getString(R.string.disconnect), (d, w) -> cancel(id)).show();
            return;
        }
        dialog = new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.choose_repository))
            .setItems(names.toArray(new String[0]), (d, index) -> {
                dismiss();
                task = worker.submit(() -> {
                    try {
                        cloud.connect(credential, account, names.get(index));
                        clear(id);
                        activity.runOnUiThread(() -> { if (alive()) { task = null; connected.run(); } });
                    } catch (Exception error) {
                        if (LauncherMessage.is(error, R.string.github_reauth)) clear(id);
                        failure(id, error);
                    }
                });
            }).setNegativeButton(activity.getString(R.string.later), (d, w) -> dismiss()).create();
        dialog.setOnCancelListener(d -> dismiss());
        dialog.show();
    }

    private void failure(String id, Exception error) {
        activity.runOnUiThread(() -> {
            if (!alive() || (!session().isEmpty() && !session().equals(id))) return;
            task = null;
            dismiss();
            message.accept(LauncherMessage.display(activity, error));
        });
    }

    private void cancel(String id) {
        if (task != null) task.cancel(true);
        task = null;
        clear(id);
        dismiss();
    }

    private void clear(String id) {
        synchronized (cloud.prefs) {
            if (id.equals(session())) cloud.prefs.edit().remove(SESSION).remove(CODE).remove(DEVICE).remove(DEVICE + "-iv")
                .remove(TOKEN).remove(TOKEN + "-iv").commit();
        }
    }

    private String session() { return cloud.prefs.getString(SESSION, ""); }
    private boolean alive() { return !activity.isDestroyed() && !activity.isFinishing(); }
    private void dismiss() { if (dialog != null) { dialog.dismiss(); dialog = null; } }
}
