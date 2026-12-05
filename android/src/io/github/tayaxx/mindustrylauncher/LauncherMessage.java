package io.github.tayaxx.mindustrylauncher;

import android.content.Context;
import java.io.IOException;

final class LauncherMessage extends IOException {
    private final int resource;
    private final Object[] arguments;

    LauncherMessage(int resource, Object... arguments) {
        this.resource = resource;
        this.arguments = arguments;
    }

    static boolean is(Throwable error, int resource) {
        return error instanceof LauncherMessage && ((LauncherMessage)error).resource == resource;
    }

    static String display(Context context, Throwable error) {
        if (error instanceof LauncherMessage) {
            LauncherMessage message = (LauncherMessage)error;
            return context.getString(message.resource, message.arguments);
        }
        String detail = error.getMessage();
        return detail == null || detail.trim().isEmpty() ? context.getString(R.string.unknown_error) : detail;
    }
}
