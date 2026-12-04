package io.github.tayaxx.mindustrylauncher;

import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
    private static final int BG = 0xff11141a, RAIL = 0xff161a21, PANEL = 0xff1c212a, RAISED = 0xff262c37, LINE = 0xff343c49,
        TEXT = 0xfff2f4f7, MUTED = 0xffa9b3c1, GOLD = 0xfff1c676, GREEN = 0xffcbee9c, GREEN_INK = 0xff222d18;
    private static final String GAME_ACTIVITY = "mindustry.android.AndroidLauncher";
    private static final int IMAGE_REQUEST = 9, INSTALL_GAME = 10, GAME_INSTALL_PERMISSION = 11, EXPORT_DATA = 12;
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();
    private Cloud cloud;
    private GitHubLogin github;
    private GameStorage games;
    private LinearLayout body;
    private String screen = "메인";
    private byte[] pickedImage;
    private String health = "";
    private boolean busy, editing;
    private boolean resumed, updatePending, updateNeedsPermission;
    private List<String> tags = new ArrayList<>();
    private final Map<String, String> families = new HashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener buildChanged = (prefs, key) -> {
        if ("build-ended".equals(key)) {
            if ((screen.equals("프로필") || screen.equals("설정")) && !editing) render();
            resumeBuiltGame();
            offerLauncherUpdate();
        }
    };

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(LauncherLanguage.context(base));
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        cloud = new Cloud(this);
        if (saved != null) screen = saved.getString("screen", "메인");
        games = new GameStorage(this, cloud);
        github = new GitHubLogin(this, cloud, () -> { render(); synchronize(true); }, this::toast);
        String activeBuild = cloud.prefs.getString("build-job", "");
        if (!activeBuild.isEmpty() && !cloud.prefs.getBoolean("build-ended", false) && !AndroidBuild.listening(activeBuild))
            cloud.prefs.edit().putBoolean("build-ended", true).putString("build-error", getString(R.string.build_interrupted)).apply();
        cloud.prefs.registerOnSharedPreferenceChangeListener(buildChanged);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        render();
        if (saved == null) checkForLauncherUpdate();
    }

    @Override public void onResume() {
        super.onResume();
        if (cloud == null) return;
        resumed = true;
        if (!editing) render();
        synchronize(false);
        github.resume();
        resumeBuiltGame();
        offerLauncherUpdate();
    }

    @Override protected void onPause() {
        resumed = false;
        if (github != null) github.pause();
        super.onPause();
    }

    private void checkForLauncherUpdate() {
        try {
            if (!LauncherUpdate.enabled(this)) return;
        } catch (PackageManager.NameNotFoundException ignored) { return; }
        new Thread(() -> {
            try {
                if (!LauncherUpdate.prepare(getApplicationContext())) return;
                runOnUiThread(() -> {
                    updatePending = true;
                    offerLauncherUpdate();
                });
            } catch (Exception ignored) { }
        }, "launcher-update").start();
    }

    private void offerLauncherUpdate() {
        if (!updatePending || !resumed || isFinishing() || isDestroyed() || busy || editing) return;
        if (AndroidBuild.running()) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            if (updateNeedsPermission) return;
            updateNeedsPermission = true;
            new AlertDialog.Builder(this).setTitle(getString(R.string.update_title))
                .setMessage(getString(R.string.update_permission))
                .setNegativeButton(getString(R.string.later), (d, w) -> updatePending = false)
                .setPositiveButton(getString(R.string.open_settings), (d, w) -> startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())))).show();
            return;
        }
        updatePending = false;
        Intent update = new Intent(Intent.ACTION_VIEW)
            .setDataAndType(BuildFiles.updateUri(), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(update); }
        catch (ActivityNotFoundException error) { toast(getString(R.string.update_installer_failed)); }
    }

    @Override public void onDestroy() {
        github.close();
        cloud.prefs.unregisterOnSharedPreferenceChangeListener(buildChanged);
        jobs.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("screen", screen);
        super.onSaveInstanceState(state);
    }

    private void render() {
        if (isDestroyed()) return;
        LinearLayout shell = column();
        shell.setBackgroundColor(BG);
        configureInsets(shell);
        LinearLayout.LayoutParams area = new LinearLayout.LayoutParams(-1, 0, 1);
        if (screen.equals("메인")) {
            FrameLayout frame = new FrameLayout(this);
            shell.addView(frame, area);
            home(frame);
        } else {
            ScrollView scroller = new ScrollView(this);
            scroller.setFillViewport(true);
            shell.addView(scroller, area);
            body = column();
            body.setPadding(dp(18), dp(17), dp(18), dp(18));
            scroller.addView(body);
            switch (screen) {
                case "설정": settings(); break;
                case "사용자": users(); break;
                default: profiles(); break;
            }
        }
        LinearLayout nav = row();
        nav.setBackgroundColor(RAIL);
        nav.setPadding(dp(8), dp(6), dp(8), dp(7));
        String[] labels = {getString(R.string.nav_home), getString(R.string.nav_profiles),
            getString(R.string.nav_users), getString(R.string.nav_settings)};
        String[] pages = {"메인", "프로필", "사용자", "설정"};
        String[] icons = {"home", "profiles", "user", "settings"};
        for (int i = 0; i < labels.length; i++) {
            String tab = pages[i];
            boolean selected = screen.equals(tab);
            Button action = makeButton(labels[i], false, () -> nav.postDelayed(() -> {
                if (!nav.isAttachedToWindow()) return;
                editing = false; screen = tab; render();
            }, 85));
            action.setSelected(selected);
            action.setTextSize(11);
            action.setGravity(Gravity.CENTER);
            action.setPadding(dp(2), dp(6), dp(2), dp(5));
            action.setCompoundDrawablePadding(dp(2));
            action.setCompoundDrawables(null, new LauncherIcon(icons[i], TEXT, dp(20)), null, null);
            styleButton(action, selected ? RAISED : RAIL, TEXT, selected ? GOLD : Color.TRANSPARENT, 9);
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0, dp(55), 1);
            place.setMargins(dp(3), 0, dp(3), 0);
            nav.addView(action, place);
        }
        shell.addView(nav);
        setContentView(shell);
    }

    private void configureInsets(View view) {
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets area = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(area.left, area.top, area.right, area.bottom);
            }
            return insets;
        });
        view.setFitsSystemWindows(true);
    }

    private void home(FrameLayout frame) {
        frame.addView(new HomeScene(this, cloud.prefs.getBoolean("animated-menu", true) && ValueAnimator.areAnimatorsEnabled()),
            new FrameLayout.LayoutParams(-1, -1));
        LinearLayout account = column();
        FrameLayout.LayoutParams accountHeight = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        accountHeight.setMargins(dp(17), dp(13), dp(17), 0);
        frame.addView(account, accountHeight);
        String user = cloud.prefs.getString("user", "");
        if (user.isEmpty()) addButton(account, getString(R.string.login), false, this::login);
        else {
            LinearLayout who = row();
            who.setGravity(Gravity.CENTER_VERTICAL);
            ImageView avatar = new ImageView(this);
            avatar.setImageResource(io.github.tayaxx.mindustrylauncher.R.drawable.launcher_icon);
            avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatar.setBackground(background(PANEL, dp(17)));
            avatar.setClipToOutline(true);
            who.addView(avatar, new LinearLayout.LayoutParams(dp(34), dp(34)));
            TextView name = label(user, 15, TEXT, true);
            name.setPadding(dp(9), 0, dp(8), 0);
            who.addView(name);
            TextView repo = label(cloud.prefs.getString("repo", ""), 11, MUTED, false);
            repo.setEllipsize(android.text.TextUtils.TruncateAt.END);
            repo.setSingleLine();
            who.addView(repo, new LinearLayout.LayoutParams(0, -2, 1));
            who.setPadding(dp(9), dp(5), dp(9), dp(5));
            who.setBackground(background(PANEL, dp(9), LINE));
            account.addView(who, new LinearLayout.LayoutParams(-2, -2));
            avatar(avatar, cloud.prefs.getString("avatar", ""));
        }
        LinearLayout center = column();
        FrameLayout.LayoutParams centerPlace = new FrameLayout.LayoutParams(
            Math.min(dp(448), getResources().getDisplayMetrics().widthPixels - dp(42)), -2, Gravity.CENTER);
        frame.addView(center, centerPlace);
        ImageView logo = new ImageView(this);
        logo.setImageResource(io.github.tayaxx.mindustrylauncher.R.drawable.launcher_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("Mindustry");
        center.addView(logo, new LinearLayout.LayoutParams(-1, dp(87)));
        String id = cloud.prefs.getString("last-played", "");
        JSONObject last = find("profiles", id, "profile.json");
        Button play = makeButton(last == null ? getString(R.string.continue_game) : getString(R.string.continue_game) + "\n" + last.optString("Name") + "  ·  " + last.optString("Tag"),
            false, () -> { if (last != null) play(last); });
        styleButton(play, 0x80000000, TEXT, 0x66e8e4d8, 13);
        play.setContentDescription(getString(R.string.continue_game));
        play.setTextSize(16);
        LinearLayout.LayoutParams playPlace = new LinearLayout.LayoutParams(-1, dp(last == null ? 54 : 68));
        playPlace.topMargin = dp(6);
        center.addView(play, playPlace);
        play.setEnabled(last != null);
        if (!health.isEmpty()) addText(account, health, 12, TEXT);
    }

    private void profiles() {
        heading(getString(R.string.nav_profiles));
        String buildId = cloud.prefs.getString("build-job", "");
        if (!buildId.isEmpty()) {
            boolean ended = cloud.prefs.getBoolean("build-ended", false);
            String error = cloud.prefs.getString("build-error", "");
            if (!ended) addText(body, getString(R.string.build_progress), 13, MUTED);
            else if (!error.isEmpty()) addButton(body, getString(R.string.build_error_view), false, () -> showBuildError(error));
        }
        List<JSONObject> profiles = entries("profiles", "profile.json");
        int columns = Math.max(2, Math.min(5, (getResources().getConfiguration().screenWidthDp - 36) / 175));
        for (int first = 0; first <= profiles.size(); first += columns) {
            LinearLayout row = row();
            body.addView(row);
            for (int slot = 0; slot < columns; slot++) {
                int index = first + slot;
                View tile;
                if (index < profiles.size()) tile = profileTile(profiles.get(index));
                else if (index == profiles.size()) tile = newProfileTile();
                else tile = new View(this);
                LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0, -2, 1);
                place.setMargins(dp(4), dp(5), dp(4), dp(8));
                row.addView(tile, place);
            }
        }
    }

    private FrameLayout squareTile() {
        return new FrameLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(width), MeasureSpec.EXACTLY));
            }
        };
    }

    private View newProfileTile() {
        FrameLayout square = squareTile();
        Button create = makeButton(getString(R.string.profile_create), false, () -> versions(true, () -> editProfile(null)));
        create.setCompoundDrawables(null, new LauncherIcon("plus", TEXT, dp(28)), null, null);
        create.setCompoundDrawablePadding(dp(8));
        styleButton(create, PANEL, TEXT, LINE, 12);
        square.addView(create, new FrameLayout.LayoutParams(-1, -1));
        return square;
    }

    private View profileTile(JSONObject profile) {
        LinearLayout tile = column();
        tile.setBackground(background(PANEL, dp(12), LINE));
        tile.setClipToOutline(true);
        FrameLayout square = squareTile();
        square.setBackgroundColor(RAISED);
        tile.addView(square, new LinearLayout.LayoutParams(-1, -2));
        String id = profile.optString("Id").replace("-", "");
        File image = new File(cloud.workspace, "profiles/" + id + "/image");
        ImageView picture = new ImageView(this);
        if (image.isFile()) picture.setImageBitmap(android.graphics.BitmapFactory.decodeFile(image.getAbsolutePath()));
        boolean standard = picture.getDrawable() == null;
        if (standard) picture.setImageResource(R.drawable.launcher_icon);
        picture.setScaleType(standard ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        FrameLayout.LayoutParams photo = new FrameLayout.LayoutParams(-1, -1);
        if (standard) photo.setMargins(dp(26), dp(12), dp(26), dp(39));
        square.addView(picture, photo);
        LinearLayout caption = column();
        caption.setBackgroundColor(0x88000000);
        caption.setPadding(dp(8), dp(4), dp(8), dp(5));
        TextView name = label(profile.optString("Name"), 14, TEXT, true);
        name.setSingleLine(); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        caption.addView(name);
        caption.addView(label(profile.optString("Tag"), 11, MUTED, false));
        square.addView(caption, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        LinearLayout actions = row();
        tile.addView(actions);
        Button play = makeButton(getString(R.string.run), true, () -> play(profile));
        play.setCompoundDrawables(new LauncherIcon("play", GREEN_INK, dp(17)), null, null, null);
        play.setGravity(Gravity.CENTER);
        Button settings = makeButton("", false, () -> versions(false, () -> editProfile(profile)));
        settings.setContentDescription(getString(R.string.profile_settings));
        settings.setCompoundDrawables(null, new LauncherIcon("settings", TEXT, dp(19)), null, null);
        settings.setPadding(0, dp(11), 0, 0);
        styleButton(play, GREEN, GREEN_INK, Color.TRANSPARENT, 0);
        styleButton(settings, RAISED, TEXT, Color.TRANSPARENT, 0);
        actions.addView(play, new LinearLayout.LayoutParams(0, dp(42), 3));
        actions.addView(settings, new LinearLayout.LayoutParams(0, dp(42), 1));
        return tile;
    }

    private void users() {
        heading(getString(R.string.nav_users));
        Button create = addButton(body, getString(R.string.user_create), false, () -> editUser(null));
        create.setCompoundDrawables(new LauncherIcon("plus", TEXT, dp(16)), null, null, null);
        for (JSONObject user : entries("users", "user.json")) {
            LinearLayout card = card();
            addText(card, user.optString("Name"), 19, TEXT);
            addText(card, familyLabel(user.optString("Family")), 13, MUTED);
            addButton(card, getString(R.string.share_settings), false, () -> editUser(user));
        }
    }

    private void settings() {
        heading(getString(R.string.nav_settings));
        LinearLayout account = card();
        addText(account, getString(R.string.account), 18, TEXT);
        if (cloud.prefs.getString("user", "").isEmpty()) addButton(account, getString(R.string.login), false, this::login);
        else {
            addText(account, cloud.prefs.getString("user", "") + "  ·  " + cloud.prefs.getString("repo", ""), 13, MUTED);
            addButton(account, getString(R.string.logout), false, () -> { cloud.logout(); health = ""; render(); });
            addButton(account, getString(R.string.sync_now), true, () -> synchronize(true));
        }
        if (!health.isEmpty()) addText(body, health, 13, MUTED);
        LinearLayout language = card();
        addText(language, getString(R.string.language_title), 17, TEXT);
        addButton(language, LauncherLanguage.LABELS[LauncherLanguage.selection(this)], false, this::chooseLanguage);
        boolean animated = cloud.prefs.getBoolean("animated-menu", true);
        settingsCard(getString(R.string.background_title), getString(R.string.background_detail), animated ? getString(R.string.enabled) : getString(R.string.disabled), () -> {
            cloud.prefs.edit().putBoolean("animated-menu", !animated).apply();
            render();
        });
        int known = tags.isEmpty() ? cloud.prefs.getInt("release-count", 0) : tags.size();
        settingsCard(getString(R.string.releases_title), known == 0 ? getString(R.string.releases_detail) : getString(R.string.releases_count, known), getString(R.string.refresh),
            () -> versions(true, () -> { render(); toast(getString(R.string.releases_loaded, tags.size())); }));
        settingsCard(getString(R.string.data_title), getString(R.string.export_detail), getString(R.string.export), () -> {
            Intent destination = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "Mindustry-Launcher-Data.zip");
            startActivityForResult(destination, EXPORT_DATA);
        });
        LinearLayout cache = card();
        addText(cache, getString(R.string.clear_cache), 17, TEXT);
        TextView capacity = label(getString(R.string.cache_check), 13, MUTED, false);
        cache.addView(capacity);
        Button remove = addButton(cache, getString(R.string.delete), false, () -> clearBuildCache());
        remove.setEnabled(false);
        work(() -> {
            long size = RuntimeTools.measure(RuntimeTools.cache(this));
            runOnUiThread(() -> {
                capacity.setText(getString(R.string.cache_space, cacheSize(size)));
                remove.setEnabled(size > 0 && !AndroidBuild.cacheInUse());
            });
        });
        LinearLayout build = card();
        addText(build, getString(R.string.android_build), 18, TEXT);
        addText(build, getString(R.string.build_detail), 13, MUTED);
        String error = cloud.prefs.getString("build-error", "");
        if (!error.isEmpty()) addButton(build, getString(R.string.build_error_view), false, () -> showBuildError(error));
        if (cloud.prefs.getBoolean("build-ended", false))
            addButton(build, getString(R.string.build_reset), false, () -> {
                cloud.prefs.edit().remove("build-job").remove("build-package").remove("build-ended").remove("build-error").apply();
                render();
            });
    }

    private void chooseLanguage() {
        int current = LauncherLanguage.selection(this);
        new AlertDialog.Builder(this).setTitle(R.string.language_title)
            .setSingleChoiceItems(LauncherLanguage.LABELS, current, (dialog, selected) -> {
                dialog.dismiss();
                if (selected != current) { LauncherLanguage.set(this, selected); recreate(); }
            }).setNegativeButton(R.string.cancel, null).show();
    }

    private String familyLabel(String id) {
        return id.equals("Classic") ? getString(R.string.classic) : id;
    }

    private List<String> familyLabels(List<String> ids) {
        List<String> labels = new ArrayList<>(ids.size());
        for (String id : ids) labels.add(familyLabel(id));
        return labels;
    }

    private void settingsCard(String title, String detail, String action, Runnable click) {
        LinearLayout box = card();
        addText(box, title, 17, TEXT);
        addText(box, detail, 13, MUTED);
        addButton(box, action, false, click);
    }

    private void clearBuildCache() {
        if (!AndroidBuild.reserveCache()) return;
        new Thread(() -> {
            String result;
            try {
                File cache = RuntimeTools.cache(this);
                long bytes = RuntimeTools.measure(cache);
                RuntimeTools.clear(cache.toPath());
                result = getString(R.string.cache_removed, cacheSize(bytes));
            } catch (Exception error) { result = getString(R.string.cache_failed, LauncherMessage.display(this, error)); }
            finally { AndroidBuild.releaseCache(); }
            String message = result;
            runOnUiThread(() -> { if (!isDestroyed() && screen.equals("설정")) render(); toast(message); });
        }, "launcher-cache-cleanup").start();
    }

    private String cacheSize(long size) {
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        if (size >= 1073741824L) return String.format(locale, "%.1f GB", size / 1073741824.0);
        if (size >= 1048576L) return String.format(locale, "%.1f MB", size / 1048576.0);
        return String.format(locale, "%.1f KB", size / 1024.0);
    }

    private void showBuildError(String error) {
        new AlertDialog.Builder(this).setTitle(getString(R.string.build_error_title)).setMessage(error).setPositiveButton(getString(R.string.close), null).show();
    }

    private void versions(boolean refresh, Runnable show) {
        if (!refresh && !tags.isEmpty()) { show.run(); return; }
        String requestScreen = screen;
        work(() -> {
            Map<String, String> recent = new LinkedHashMap<>();
            for (int page = 1; ; page++) {
                Cloud.Reply result = Cloud.api("repos/Anuken/Mindustry/releases?per_page=100&page=" + page, null, null, null);
                result.check();
                JSONArray list = new JSONArray(Cloud.text(result.bytes));
                for (int i = 0; i < list.length(); i++) {
                    JSONObject release = list.getJSONObject(i);
                    String tag = release.getString("tag_name");
                    if (Cloud.validTag(tag)) recent.putIfAbsent(tag, GameStorage.family(tag, release.optString("name")));
                }
                if (list.length() < 100) break;
            }
            runOnUiThread(() -> {
                tags = new ArrayList<>(recent.keySet());
                families.clear();
                families.putAll(recent);
                cloud.prefs.edit().putInt("release-count", tags.size()).apply();
                if (screen.equals(requestScreen) && !editing) show.run();
            });
        });
    }

    private void editProfile(JSONObject prior) {
        editing = true;
        pickedImage = null;
        body.removeAllViews();
        heading(prior == null ? getString(R.string.profile_create) : getString(R.string.profile_settings));
        EditText name = field(getString(R.string.name), prior == null ? "" : prior.optString("Name"));
        EditText note = field(getString(R.string.description), prior == null ? "" : prior.optString("Description"));
        addButton(body, getString(R.string.pick_image), false, () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), IMAGE_REQUEST));
        List<String> list = new ArrayList<>(tags);
        if (prior != null && !list.contains(prior.optString("Tag"))) list.add(0, prior.optString("Tag"));
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (String tag : list) grouped.computeIfAbsent(families.getOrDefault(tag, GameStorage.family(tag, "")),
            key -> new ArrayList<>()).add(tag);
        List<String> groupNames = new ArrayList<>(grouped.keySet());
        Spinner group = spinner(familyLabels(groupNames));
        Spinner release = spinner(Collections.emptyList());
        String priorTag = prior == null ? "" : prior.optString("Tag");
        group.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> parent) { }
            public void onItemSelected(AdapterView<?> parent, View row, int position, long key) {
                List<String> editions = grouped.get(groupNames.get(position));
                release.setAdapter(adapter(editions));
                release.setSelection(Math.max(0, editions.indexOf(priorTag)));
            }
        });
        if (prior != null) group.setSelection(groupNames.indexOf(families.getOrDefault(priorTag, GameStorage.family(priorTag, ""))));
        Spinner owner = new Spinner(this);
        body.addView(owner);
        List<JSONObject> choices = new ArrayList<>();
        release.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> parent) { }
            public void onItemSelected(AdapterView<?> parent, View row, int position, long key) {
                String version = (String)parent.getItemAtPosition(position);
                String family = families.getOrDefault(version, GameStorage.family(version, ""));
                List<String> names = new ArrayList<>();
                choices.clear();
                choices.add(null);
                names.add(getString(R.string.no_user));
                int selected = 0;
                for (JSONObject user : entries("users", "user.json")) {
                    if (!family.equals(user.optString("Family"))) continue;
                    names.add(user.optString("Name"));
                    choices.add(user);
                    if (prior != null && user.optString("Id").equals(prior.optString("UserId"))) selected = choices.size() - 1;
                }
                owner.setAdapter(adapter(names));
                owner.setSelection(selected);
            }
        });
        addButton(body, getString(R.string.save), true, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty() || release.getSelectedItem() == null) { toast(getString(R.string.profile_required)); return; }
            try {
                String id = prior == null ? UUID.randomUUID().toString() : prior.getString("Id");
                JSONObject user = owner.getSelectedItemPosition() < 0 || choices.isEmpty() ? null : choices.get(owner.getSelectedItemPosition());
                JSONObject item = new JSONObject().put("Id", id).put("Name", title)
                    .put("Description", note.getText().toString().trim()).put("Tag", release.getSelectedItem().toString())
                    .put("ImageFile", JSONObject.NULL).put("UserId", user == null ? JSONObject.NULL : user.getString("Id"));
                File folder = new File(cloud.workspace, "profiles/" + id.replace("-", ""));
                if (pickedImage != null) Cloud.write(new File(folder, "image"), pickedImage);
                Cloud.write(new File(folder, "profile.json"), Cloud.utf(item.toString()));
                finishEdit();
            } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
        });
        if (prior != null) addButton(body, getString(R.string.delete), false, () -> confirmDelete(R.string.delete_profile, () -> remove("profiles", prior, "profile.json")));
        addButton(body, getString(R.string.cancel), false, () -> { editing = false; render(); });
    }

    private void editUser(JSONObject prior) {
        editing = true;
        body.removeAllViews();
        heading(prior == null ? getString(R.string.user_create) : getString(R.string.share_settings));
        EditText name = field(getString(R.string.name), prior == null ? "" : prior.optString("Name"));
        List<String> versions = Arrays.asList("Classic", "v4–v5", "v6", "v7", "v8", "v9");
        if (prior != null && !versions.contains(prior.optString("Family"))) versions = Collections.singletonList(prior.optString("Family"));
        Spinner family = spinner(familyLabels(versions));
        List<String> familyIds = versions;
        if (prior != null) { family.setSelection(versions.indexOf(prior.optString("Family"))); family.setEnabled(false); }
        else family.setSelection(4);
        List<CheckBox> options = new ArrayList<>();
        String[] shareLabels = getResources().getStringArray(R.array.share_options);
        for (int i = 0; i < shareLabels.length; i++) {
            CheckBox option = new CheckBox(this);
            option.setText(shareLabels[i]);
            option.setTextColor(TEXT);
            option.setChecked(prior != null && (prior.optInt("Shares") & (1 << i)) != 0);
            options.add(option);
            body.addView(option);
        }
        addButton(body, getString(R.string.save), true, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { toast(getString(R.string.user_required)); return; }
            try {
                int mask = 0;
                for (int i = 0; i < options.size(); i++) if (options.get(i).isChecked()) mask |= 1 << i;
                String id = prior == null ? UUID.randomUUID().toString() : prior.getString("Id");
                JSONObject user = new JSONObject().put("Id", id).put("Name", title)
                    .put("Family", familyIds.get(family.getSelectedItemPosition())).put("Shares", mask);
                Cloud.write(new File(cloud.workspace, "users/" + id.replace("-", "") + "/user.json"), Cloud.utf(user.toString()));
                finishEdit();
            } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
        });
        if (prior != null) addButton(body, getString(R.string.delete), false, () -> confirmDelete(R.string.delete_user, () -> remove("users", prior, "user.json")));
        addButton(body, getString(R.string.cancel), false, () -> { editing = false; render(); });
    }

    private void confirmDelete(int title, Runnable action) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(getString(R.string.delete_sync))
            .setNegativeButton(getString(R.string.cancel), null).setPositiveButton(getString(R.string.delete), (d, w) -> action.run()).show();
    }

    private void remove(String group, JSONObject item, String record) {
        try {
            String id = GameStorage.id(item);
            Files.deleteIfExists(new File(cloud.workspace, group + "/" + id + "/" + record).toPath());
            if (group.equals("users")) for (JSONObject profile : entries("profiles", "profile.json")) {
                if (!item.optString("Id").equals(profile.optString("UserId"))) continue;
                profile.put("UserId", JSONObject.NULL);
                Cloud.write(new File(cloud.workspace, "profiles/" + GameStorage.id(profile) + "/profile.json"), Cloud.utf(profile.toString()));
            }
            finishEdit();
        } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
    }

    private void finishEdit() { editing = false; render(); synchronize(false); offerLauncherUpdate(); }

    private void login() {
        String client = cloud.clientId();
        if (!client.isEmpty()) { github.begin(client); return; }
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint(R.string.oauth_client_hint);
        new AlertDialog.Builder(this).setTitle(R.string.oauth_client_title)
            .setMessage(getString(R.string.client_required)).setView(input)
            .setNegativeButton(getString(R.string.cancel), null).setPositiveButton(getString(R.string.cont), (d, w) -> {
                String value = input.getText().toString().trim();
                if (!value.matches("[A-Za-z0-9]{8,100}")) { toast(getString(R.string.client_invalid)); return; }
                cloud.prefs.edit().putString("github-client", value).apply();
                github.begin(value);
            }).show();
    }

    private void synchronize(boolean manual) {
        if (busy || editing) return;
        if (cloud.prefs.getString("repo", "").isEmpty() && cloud.prefs.getString("session-id", "").isEmpty()) return;
        busy = true;
        jobs.execute(() -> {
            String status;
            try {
                games.collect();
                int conflicts = cloud.sync();
                if (cloud.prefs.getString("repo", "").isEmpty()) status = "";
                else status = conflicts == 0 ? getString(R.string.sync_done) : getString(R.string.sync_conflicts, conflicts);
            } catch (Exception ex) { status = getString(R.string.sync_pending, LauncherMessage.display(this, ex)); }
            String result = status;
            runOnUiThread(() -> {
                busy = false;
                health = result;
                if (!editing) render();
                if (manual) toast(result);
                resumeBuiltGame();
                offerLauncherUpdate();
            });
        });
    }

    private void play(JSONObject profile) {
        if (busy) { toast(getString(R.string.sync_busy)); return; }
        try {
            String id = GameStorage.id(profile), tag = profile.getString("Tag");
            String app = GameStorage.packageName(id, tag);
            ComponentName activity = new ComponentName(app, GAME_ACTIVITY);
            try { getPackageManager().getActivityInfo(activity, 0); }
            catch (PackageManager.NameNotFoundException missing) { buildOrInstall(profile, app); return; }
            work(() -> {
                games.prepare(profile);
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(GameStorage.PLAY).setComponent(activity));
                        cloud.prefs.edit().putString("last-played", id).apply();
                    } catch (Exception ex) { games.cancelSession(); toast(LauncherMessage.display(this, ex)); }
                });
            });
        } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
    }

    private void buildOrInstall(JSONObject profile, String app) {
        String job = cloud.prefs.getString("built:" + app, "");
        if (AndroidBuild.running()) { toast(getString(R.string.build_busy)); return; }
        String id = profile.optString("Id").replace("-", "");
        cloud.prefs.edit().putString("auto-play-profile", id).apply();
        if (!job.isEmpty() && BuildFiles.apk(this, job).isFile()) {
            PackageInfo candidate = getPackageManager().getPackageArchiveInfo(BuildFiles.apk(this, job).getAbsolutePath(), PackageManager.GET_ACTIVITIES);
            if (candidate == null || !app.equals(candidate.packageName)) {
                cloud.prefs.edit().remove("built:" + app).apply();
                startBuild(profile);
                return;
            }
            if (!getPackageManager().canRequestPackageInstalls()) {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())), GAME_INSTALL_PERMISSION);
                return;
            }
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE, BuildFiles.uri("apk", job))
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(install, INSTALL_GAME);
            return;
        }
        startBuild(profile);
    }

    private void startBuild(JSONObject profile) {
        String nonce = UUID.randomUUID().toString().replace("-", "");
        try {
            String id = GameStorage.id(profile), tag = profile.getString("Tag");
            String app = GameStorage.packageName(id, tag);
            Signature cert = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo.getApkContentsSigners()[0];
            cloud.prefs.edit().putString("build-job", nonce).putString("build-package", app)
                .putBoolean("build-ended", false).remove("build-error").commit();
            AndroidBuild.start(this, nonce, tag, app, Cloud.hash(cert.toByteArray()));
            screen = "프로필";
            render();
        } catch (Exception ex) {
            cloud.prefs.edit().putBoolean("build-ended", true).putString("build-error", LauncherMessage.display(this, ex)).apply();
            toast(LauncherMessage.display(this, ex));
        }
    }

    private void resumeBuiltGame() {
        if (!resumed || editing || busy || AndroidBuild.running() || !cloud.prefs.getBoolean("build-ended", false)) return;
        JSONObject profile = find("profiles", cloud.prefs.getString("auto-play-profile", ""), "profile.json");
        if (profile == null) return;
        if (!cloud.prefs.getString("build-error", "").isEmpty()) {
            cloud.prefs.edit().remove("auto-play-profile").apply();
            return;
        }
        cloud.prefs.edit().remove("auto-play-profile").apply();
        play(profile);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EXPORT_DATA && result == RESULT_OK && data != null) {
            Uri target = data.getData();
            work(() -> {
                games.collect();
                var saved = new TreeMap<String, byte[]>();
                Cloud.scan(cloud.workspace, "", saved);
                byte[] archive = Cloud.pack(saved);
                try (OutputStream output = getContentResolver().openOutputStream(target)) { output.write(archive); }
                runOnUiThread(() -> toast(getString(R.string.export_done)));
            });
            return;
        }
        if (request == INSTALL_GAME || request == GAME_INSTALL_PERMISSION) {
            String id = cloud.prefs.getString("auto-play-profile", "");
            cloud.prefs.edit().remove("auto-play-profile").apply();
            JSONObject profile = find("profiles", id, "profile.json");
            if (profile != null && (request == INSTALL_GAME && result == RESULT_OK ||
                request == GAME_INSTALL_PERMISSION && getPackageManager().canRequestPackageInstalls())) play(profile);
            return;
        }
        if (request != IMAGE_REQUEST || result != RESULT_OK || data == null) return;
        try (InputStream stream = getContentResolver().openInputStream(data.getData())) {
            pickedImage = Cloud.read(stream, 5 * 1024 * 1024);
            toast(getString(R.string.image_done));
        } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
    }

    private void avatar(ImageView view, String address) {
        if (!address.startsWith("https://avatars.githubusercontent.com/")) return;
        new Thread(() -> {
            try {
                Cloud.Reply image = Cloud.request(address, "GET", null, "image/*", null, null);
                image.check();
                android.graphics.Bitmap icon = android.graphics.BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.length);
                if (icon != null) runOnUiThread(() -> view.setImageBitmap(icon));
            } catch (Exception ignored) { }
        }).start();
    }

    private List<JSONObject> entries(String collection, String record) {
        List<JSONObject> values = new ArrayList<>();
        File[] folders = new File(cloud.workspace, collection).listFiles();
        if (folders != null) for (File folder : folders) {
            JSONObject entry = find(collection, folder.getName(), record);
            if (entry != null) values.add(entry);
        }
        values.sort(Comparator.comparing(item -> item.optString("Name"), String.CASE_INSENSITIVE_ORDER));
        return values;
    }

    private JSONObject find(String collection, String id, String record) {
        if (!id.matches("[0-9a-f]{32}")) return null;
        File file = new File(cloud.workspace, collection + "/" + id + "/" + record);
        try { return new JSONObject(Cloud.text(Files.readAllBytes(file.toPath()))); }
        catch (Exception ignored) { return null; }
    }

    private interface Task { void run() throws Exception; }
    private void work(Task action) {
        jobs.execute(() -> {
            try { action.run(); }
            catch (Exception ex) { runOnUiThread(() -> toast(LauncherMessage.display(this, ex))); }
        });
    }
    private void browser(String url) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
    private void toast(String message) { Toast.makeText(this, String.valueOf(message), Toast.LENGTH_LONG).show(); }
    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL); return panel; }
    private LinearLayout row() { return new LinearLayout(this); }
    private GradientDrawable background(int color, float radius) {
        return background(color, radius, Color.TRANSPARENT);
    }
    private GradientDrawable background(int color, float radius, int outline) {
        GradientDrawable draw = new GradientDrawable(); draw.setColor(color); draw.setCornerRadius(radius);
        if (outline != Color.TRANSPARENT) draw.setStroke(dp(1), outline);
        return draw;
    }
    private TextView label(String value, int size, int color, boolean bold) {
        TextView label = new TextView(this); label.setText(value); label.setTextSize(size); label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }
    private void addText(LinearLayout container, String value, int size, int color) {
        TextView text = label(value, size, color, false);
        text.setPadding(0, dp(4), 0, dp(6));
        container.addView(text);
    }
    private void heading(String value) {
        TextView title = label(value, 27, TEXT, true);
        title.setPadding(0, dp(4), 0, dp(14));
        body.addView(title);
    }
    private LinearLayout card() {
        LinearLayout card = column(); card.setBackground(background(PANEL, dp(12), LINE));
        card.setPadding(dp(13), dp(9), dp(13), dp(9));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2); place.topMargin = dp(10);
        body.addView(card, place); return card;
    }
    private Button makeButton(String value, boolean accent, Runnable click) {
        Button button = new Button(this) {
            @Override public void setPressed(boolean pressed) {
                boolean changed = pressed != isPressed();
                super.setPressed(pressed);
                if (changed && isEnabled() && ValueAnimator.areAnimatorsEnabled()) {
                    float scale = pressed ? .93f : 1f;
                    animate().scaleX(scale).scaleY(scale).setDuration(pressed ? 75 : 110).start();
                }
            }
        };
        button.setText(value); button.setAllCaps(false); button.setTextSize(14);
        button.setMinHeight(0); button.setMinimumHeight(0); button.setMinWidth(0); button.setMinimumWidth(0);
        button.setStateListAnimator(null);
        styleButton(button, accent ? GREEN : RAISED, accent ? GREEN_INK : TEXT, accent ? Color.TRANSPARENT : LINE, 8);
        button.setPadding(dp(13), dp(5), dp(13), dp(5)); button.setOnClickListener(v -> click.run()); return button;
    }
    private void styleButton(Button button, int fill, int text, int border, int radius) {
        int disabled = (text & 0x00ffffff) | 0x88000000;
        button.setTextColor(new ColorStateList(new int[][]{new int[]{android.R.attr.state_enabled}, new int[0]}, new int[]{text, disabled}));
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x36f1c676), background(fill, dp(radius), border),
            background(Color.WHITE, dp(radius))));
    }
    private Button addButton(LinearLayout panel, String value, boolean accent, Runnable click) {
        Button button = makeButton(value, accent, click);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-2, dp(42)); place.topMargin = dp(7);
        panel.addView(button, place); return button;
    }
    private EditText field(String hint, String value) {
        EditText input = new EditText(this); input.setHint(hint); input.setText(value); input.setTextColor(TEXT); input.setHintTextColor(MUTED);
        input.setPadding(dp(10), dp(9), dp(10), dp(9));
        input.setBackground(background(PANEL, dp(8), LINE));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2); place.bottomMargin = dp(7);
        body.addView(input, place); return input;
    }
    private ArrayAdapter<String> adapter(List<String> values) {
        ArrayAdapter<String> rows = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
        rows.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); return rows;
    }
    private Spinner spinner(List<String> values) { Spinner spinner = new Spinner(this); spinner.setAdapter(adapter(values)); body.addView(spinner); return spinner; }
}
