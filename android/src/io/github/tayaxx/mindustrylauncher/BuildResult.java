package io.github.tayaxx.mindustrylauncher;

import android.content.*;
import android.os.Bundle;

public final class BuildResult extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        SharedPreferences prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        String job = prefs.getString("build-job", "");
        if (intent.getData() == null || !job.equals(intent.getData().getLastPathSegment())) return;
        Bundle result = intent.getBundleExtra("result");
        String error = result == null ? "Termux 빌드 결과를 읽지 못했습니다." : result.getString("errmsg", "");
        if (result != null && error.isEmpty() && result.getInt("exitCode", -1) != 0) {
            error = result.getString("stderr", "Termux에서 빌드 로그를 확인해 주세요.");
            if (error.isEmpty()) error = "Termux에서 빌드 로그를 확인해 주세요.";
        }
        if (error.isEmpty() && !BuildFiles.apk(context, job).isFile()) error = "Termux에서 빌드한 APK를 받지 못했습니다.";
        if (error.length() > 7000) error = error.substring(error.length() - 7000);
        SharedPreferences.Editor update = prefs.edit().putBoolean("build-ended", true).putString("build-error", error);
        if (error.isEmpty()) update.putString("built:" + prefs.getString("build-package", ""), job);
        update.apply();
        BuildTransfer.stop(context, job);
    }
}
