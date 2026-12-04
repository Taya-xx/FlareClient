package io.github.tayaxx.mindustrylauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class LauncherLanguage {
    static final String[] LABELS = {"한국어", "English", "简体中文"};
    private static final List<String> TAGS = Arrays.asList("ko", "en", "zh-CN");

    static Context context(Context base) {
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        configuration.setLocale(Locale.forLanguageTag(TAGS.get(selection(base))));
        return base.createConfigurationContext(configuration);
    }

    static int selection(Context context) {
        SharedPreferences preferences = context.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        String saved = preferences.getString("language", "");
        int selected = TAGS.indexOf(saved);
        if (selected >= 0) return selected;
        String system = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
        selected = system.equals("ko") ? 0 : system.equals("zh") ? 2 : 1;
        set(context, selected);
        return selected;
    }

    static void set(Context context, int selected) {
        context.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
            .putString("language", TAGS.get(selected)).apply();
    }
}
