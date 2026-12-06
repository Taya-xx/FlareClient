package io.github.tayaxx.mindustrylauncher;

import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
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
import java.util.function.Consumer;
import org.json.*;

public final class MainActivity extends Activity {
    private static final int BG = 0xff11141a, RAIL = 0xff161a21, PANEL = 0xff1c212a, RAISED = 0xff262c37, LINE = 0xff343c49,
        TEXT = 0xfff2f4f7, MUTED = 0xffa9b3c1, GOLD = 0xfff1c676, GREEN = 0xffcbee9c, GREEN_INK = 0xff222d18;
    private static final int PROFILE_ACTION_HEIGHT = 48;
    private static final String GAME_ACTIVITY = "mindustry.android.AndroidLauncher";
    private static final int IMAGE_REQUEST = 9, INSTALL_GAME = 10, GAME_INSTALL_PERMISSION = 11, EXPORT_DATA = 12;
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();
    private Cloud cloud;
    private GitHubLogin github;
    private GameStorage games;
    private LinearLayout body;
    private LinearLayout buildStatus;
    private View syncStatus;
    private TextView noticeLabel;
    private String noticeMessage = "";
    private final Runnable hideNotice = () -> {
        noticeMessage = "";
        if (noticeLabel != null) noticeLabel.setVisibility(View.GONE);
    };
    private Button profileSave;
    private boolean profileVersionReady;
    private TextView buildTitle, buildDetail;
    private ProgressBar buildProgress;
    private Button buildIssue, dismissBuild;
    private ImageView profilePreview;
    private String shownBuildError = "", dismissedBuildJob;
    private String screen = "메인";
    private byte[] pickedImage;
    private String health = "";
    private boolean busy, editing, needsGithubLogin;
    private boolean resumed, updatePending, updateNeedsPermission;
    private List<String> tags = new ArrayList<>();
    private final Map<String, String> families = new HashMap<>();
    private final List<Consumer<String>> releaseCallbacks = new ArrayList<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener buildChanged = (prefs, key) -> {
        if ("build-phase".equals(key) || "build-ended".equals(key) || "build-error".equals(key)) {
            refreshBuildStatus();
            refreshProfileSave();
        }
        if ("build-ended".equals(key)) {
            if (screen.equals("설정") && !editing && buildStatus != null) render();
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
        github = new GitHubLogin(this, cloud, () -> { needsGithubLogin = false; render(); synchronize(true); }, this::toast);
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
        profileSave = null;
        LinearLayout shell = column();
        shell.setBackgroundColor(BG);
        configureInsets(shell);
        FrameLayout frame = new FrameLayout(this);
        LinearLayout.LayoutParams area = new LinearLayout.LayoutParams(-1, 0, 1);
        shell.addView(frame, area);
        ScrollView scroller = null;
        if (screen.equals("메인")) {
            home(frame);
        } else {
            scroller = new ScrollView(this);
            scroller.setFillViewport(true);
            frame.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
            body = column();
            body.setPadding(dp(18), dp(17), dp(18), dp(18));
            scroller.addView(body);
            switch (screen) {
                case "설정": settings(); break;
                case "사용자": users(); break;
                default: profiles(); break;
            }
        }
        addStatusPanels(frame, scroller);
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

    private void addStatusPanels(FrameLayout frame, ScrollView scroller) {
        LinearLayout stack = column();
        int width = Math.min(360, getResources().getConfiguration().screenWidthDp - 24);
        var stackPlace = new FrameLayout.LayoutParams(dp(width), -2, Gravity.BOTTOM | Gravity.RIGHT);
        stackPlace.setMargins(dp(12), 0, dp(12), dp(8));
        frame.addView(stack, stackPlace);
        if (scroller != null) {
            scroller.setClipToPadding(false);
            stack.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                int bottom = b - t;
                bottom = bottom == 0 ? 0 : bottom + stackPlace.bottomMargin;
                if (scroller.getPaddingBottom() != bottom) scroller.setPadding(0, 0, 0, bottom);
            });
        }
        noticeLabel = label(noticeMessage, 13, TEXT, false);
        noticeLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        noticeLabel.setPadding(dp(13), dp(10), dp(13), dp(10));
        noticeLabel.setBackground(background(PANEL, dp(11), LINE));
        noticeLabel.setMaxLines(5);
        noticeLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        var noticePlace = new LinearLayout.LayoutParams(-1, -2);
        noticePlace.bottomMargin = dp(6);
        stack.addView(noticeLabel, noticePlace);
        noticeLabel.setVisibility(noticeMessage.isEmpty() ? View.GONE : View.VISIBLE);

        syncStatus = loading(getString(R.string.sync_loading), 1);
        LinearLayout.LayoutParams syncPlace = new LinearLayout.LayoutParams(-1, -2);
        syncPlace.bottomMargin = dp(6);
        stack.addView(syncStatus, syncPlace);
        syncStatus.setVisibility(busy ? View.VISIBLE : View.GONE);

        buildStatus = column();
        buildStatus.setPadding(dp(13), dp(9), dp(8), dp(9));
        buildStatus.setBackground(background(PANEL, dp(11), LINE));
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout copy = column();
        header.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        buildTitle = label("", 14, TEXT, true);
        buildTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        buildDetail = label("", 12, MUTED, false);
        buildDetail.setPadding(0, dp(2), 0, 0);
        copy.addView(buildTitle);
        copy.addView(buildDetail);
        buildIssue = makeButton(getString(R.string.build_error_view), false, () -> showBuildError(shownBuildError));
        buildIssue.setTextSize(12);
        header.addView(buildIssue, new LinearLayout.LayoutParams(-2, dp(44)));
        dismissBuild = makeButton("", false, () -> {
            dismissedBuildJob = cloud.prefs.getString("build-job", "");
            refreshBuildStatus();
        });
        dismissBuild.setContentDescription(getString(R.string.close));
        dismissBuild.setPadding(0, 0, 0, 0);
        styleButton(dismissBuild, PANEL, TEXT, Color.TRANSPARENT, 8);
        centerIcon(dismissBuild, "close", TEXT, 18);
        header.addView(dismissBuild, new LinearLayout.LayoutParams(dp(40), dp(44)));
        buildStatus.addView(header);
        buildProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        buildProgress.setProgressTintList(ColorStateList.valueOf(GREEN));
        buildProgress.setIndeterminateTintList(ColorStateList.valueOf(GREEN));
        buildProgress.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
        buildProgress.setMax(AndroidBuild.Stage.values().length);
        LinearLayout.LayoutParams track = new LinearLayout.LayoutParams(-1, dp(5));
        track.topMargin = dp(7);
        track.rightMargin = dp(5);
        buildStatus.addView(buildProgress, track);
        stack.addView(buildStatus, new LinearLayout.LayoutParams(-1, -2));
        refreshBuildStatus();
    }

    private void refreshBuildStatus() {
        if (buildStatus == null || isDestroyed()) return;
        SharedPreferences prefs = cloud.prefs;
        String id = prefs.getString("build-job", "");
        boolean active = !id.isEmpty() && !prefs.getBoolean("build-ended", false);
        shownBuildError = prefs.getString("build-error", "");
        boolean failed = !shownBuildError.isEmpty() && !id.equals(dismissedBuildJob);
        buildStatus.setVisibility(active || failed ? View.VISIBLE : View.GONE);
        if (!active && !failed) return;
        String tag = prefs.getString("build-tag", "");
        buildTitle.setText(active ? getString(R.string.build_running, tag) : getString(R.string.build_failed_short));
        AndroidBuild.Stage stage = AndroidBuild.Stage.from(prefs.getString("build-phase", ""));
        if (active) {
            buildDetail.setText(getString(R.string.build_stage, stage.ordinal() + 1, AndroidBuild.Stage.values().length, getString(stage.title)));
            buildProgress.setIndeterminate(stage == AndroidBuild.Stage.TOOLS);
            if (!buildProgress.isIndeterminate()) buildProgress.setProgress(stage.ordinal(), ValueAnimator.areAnimatorsEnabled());
        }
        buildDetail.setVisibility(active ? View.VISIBLE : View.GONE);
        buildProgress.setVisibility(active ? View.VISIBLE : View.GONE);
        buildIssue.setVisibility(active ? View.GONE : View.VISIBLE);
        dismissBuild.setVisibility(active ? View.GONE : View.VISIBLE);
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
    }

    private void profiles() {
        heading(getString(R.string.nav_profiles));
        List<JSONObject> profiles = entries("profiles", "profile.json");
        int width = getResources().getConfiguration().screenWidthDp;
        int columns = width < 310 ? 1 : Math.max(2, Math.min(5, (width - 36) / 175));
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
        LinearLayout tile = profileFrame();
        FrameLayout square = squareTile();
        Button image = makeButton("", false, () -> editProfile(null));
        image.setPadding(0, 0, 0, 0);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        styleButton(image, PANEL, TEXT, Color.TRANSPARENT, 0);
        centerIcon(image, "plus", GOLD, 34);
        square.addView(image, new FrameLayout.LayoutParams(-1, -1));
        tile.addView(square, new LinearLayout.LayoutParams(-1, -2));
        Button create = makeButton(getString(R.string.profile_create), false, () -> editProfile(null));
        create.setPadding(dp(6), 0, dp(6), 0);
        styleButton(create, RAISED, TEXT, Color.TRANSPARENT, 0);
        tile.addView(create, new LinearLayout.LayoutParams(-1, dp(PROFILE_ACTION_HEIGHT)));
        return tile;
    }

    private LinearLayout profileFrame() {
        LinearLayout tile = column();
        tile.setBackground(background(PANEL, dp(12), LINE));
        tile.setClipToOutline(true);
        return tile;
    }

    private View profileTile(JSONObject profile) {
        LinearLayout tile = profileFrame();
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
        tile.addView(actions, new LinearLayout.LayoutParams(-1, dp(PROFILE_ACTION_HEIGHT)));
        Button play = makeButton(getString(R.string.run), true, () -> play(profile));
        play.setCompoundDrawables(new LauncherIcon("play", GREEN_INK, dp(17)), null, null, null);
        play.setCompoundDrawablePadding(dp(5));
        play.setPadding(dp(8), 0, dp(8), 0);
        play.setGravity(Gravity.CENTER);
        Button settings = makeButton("", false, () -> editProfile(profile));
        settings.setContentDescription(getString(R.string.profile_settings));
        settings.setGravity(Gravity.CENTER);
        settings.setPadding(0, 0, 0, 0);
        styleButton(play, GREEN, GREEN_INK, Color.TRANSPARENT, 0);
        styleButton(settings, RAISED, TEXT, Color.TRANSPARENT, 0);
        centerIcon(settings, "settings", TEXT, 19);
        actions.addView(play, new LinearLayout.LayoutParams(0, -1, 3));
        actions.addView(settings, new LinearLayout.LayoutParams(0, -1, 1));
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
        LinearLayout settings = card();
        if (cloud.prefs.getString("user", "").isEmpty()) {
            setting(settings, getString(R.string.account), null, makeButton(getString(R.string.login), false, this::login));
        }
        else {
            String identity = cloud.prefs.getString("user", "") + "  ·  " + cloud.prefs.getString("repo", "");
            setting(settings, getString(R.string.account), identity,
                makeButton(getString(R.string.logout), false, () -> {
                    cloud.logout();
                    needsGithubLogin = false;
                    health = "";
                    render();
                }));
            Button sync = needsGithubLogin ? makeButton(getString(R.string.login), false, this::login)
                : makeButton(getString(R.string.sync_now), false, () -> synchronize(true));
            sync.setEnabled(!busy);
            setting(settings, getString(R.string.sync_title), health, sync);
        }
        setting(settings, getString(R.string.language_title), null,
            makeButton(LauncherLanguage.LABELS[LauncherLanguage.selection(this)], false, this::chooseLanguage));
        boolean animated = cloud.prefs.getBoolean("animated-menu", true);
        Button animation = makeButton(animated ? getString(R.string.enabled) : getString(R.string.disabled), false, () -> {
            cloud.prefs.edit().putBoolean("animated-menu", !animated).apply();
            render();
        });
        setting(settings, getString(R.string.background_title), getString(R.string.background_detail), animation);
        int known = tags.isEmpty() ? cloud.prefs.getInt("release-count", 0) : tags.size();
        Button refresh = makeButton(getString(R.string.refresh), false, () -> {});
        LinearLayout releaseDetails = setting(settings, getString(R.string.releases_title), null, refresh);
        addSettingDetail(releaseDetails, known == 0 ? getString(R.string.releases_detail) : getString(R.string.releases_count, known));
        refresh.setOnClickListener(v -> {
            refresh.setEnabled(false);
            releaseDetails.removeAllViews();
            releaseDetails.addView(loading(getString(R.string.releases_loading), 1));
            fetchVersions(error -> {
                if (!releaseDetails.isAttachedToWindow()) return;
                releaseDetails.removeAllViews();
                addSettingDetail(releaseDetails, error == null ? getString(R.string.releases_count, tags.size()) : error);
                refresh.setEnabled(true);
            });
        });
        Button export = makeButton(getString(R.string.export), false, () -> {
            Intent destination = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "Mindustry-Launcher-Data.zip");
            startActivityForResult(destination, EXPORT_DATA);
        });
        setting(settings, getString(R.string.data_title), getString(R.string.export_detail), export);
        Button remove = makeButton(getString(R.string.delete), false, this::clearBuildCache);
        LinearLayout cache = setting(settings, getString(R.string.clear_cache), null, remove);
        cache.addView(loading(getString(R.string.cache_check), 1));
        remove.setEnabled(false);
        work(() -> {
            long bytes = RuntimeTools.measure(RuntimeTools.cache(this));
            runOnUiThread(() -> {
                if (!cache.isAttachedToWindow()) return;
                cache.removeAllViews();
                addSettingDetail(cache, getString(R.string.cache_space, cacheSize(bytes)));
                remove.setEnabled(bytes > 0 && !AndroidBuild.cacheInUse());
            });
        });
        String buildError = cloud.prefs.getString("build-error", "");
        if (!buildError.isEmpty()) setting(settings, getString(R.string.build_failed_short), null,
            makeButton(getString(R.string.build_error_view), false, () -> showBuildError(buildError)));
        if (cloud.prefs.getBoolean("build-ended", false)) {
            Button reset = makeButton(getString(R.string.build_reset), false, () -> {
                if (AndroidBuild.running()) return;
                cloud.prefs.edit().remove("build-job").remove("build-package").remove("build-tag")
                    .remove("build-phase").remove("build-ended").remove("build-error").apply();
                render();
            });
            setting(settings, getString(R.string.android_build), getString(R.string.build_detail), reset);
        }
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

    private LinearLayout setting(LinearLayout settings, String title, String detail, Button action) {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(8), 0, dp(8));
        settings.addView(line, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout text = column();
        LinearLayout.LayoutParams name = new LinearLayout.LayoutParams(0, -2, 1);
        name.rightMargin = dp(10);
        line.addView(text, name);
        text.addView(label(title, 15, TEXT, true));
        LinearLayout secondary = column();
        text.addView(secondary, new LinearLayout.LayoutParams(-1, -2));
        if (detail != null && !detail.isEmpty()) addSettingDetail(secondary, detail);
        action.setMaxWidth(dp(Math.min(160, getResources().getConfiguration().screenWidthDp / 3)));
        action.setMinimumHeight(dp(44));
        action.setTextSize(13);
        line.addView(action, new LinearLayout.LayoutParams(-2, -2));
        return secondary;
    }

    private void addSettingDetail(LinearLayout panel, String detail) {
        TextView text = label(detail, 12, MUTED, false);
        text.setPadding(0, dp(3), 0, 0);
        panel.addView(text);
    }

    private LinearLayout loading(String message, int rows) {
        LinearLayout panel = column();
        panel.setPadding(0, dp(4), 0, dp(4));
        TextView text = label(message, 12, MUTED, false);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(text);
        panel.addView(new LoadingSkeleton(this, rows), new LinearLayout.LayoutParams(-1, -2));
        return panel;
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

    private void fetchVersions(Consumer<String> finished) {
        releaseCallbacks.add(finished);
        if (releaseCallbacks.size() > 1) return;
        jobs.execute(() -> {
            Map<String, String> recent = new LinkedHashMap<>();
            String failure = null;
            try {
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
                if (recent.isEmpty()) failure = getString(R.string.releases_failed);
            } catch (Exception error) {
                failure = getString(R.string.releases_failed);
            }
            String status = failure;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (status == null) {
                    tags = new ArrayList<>(recent.keySet());
                    families.clear();
                    families.putAll(recent);
                    cloud.prefs.edit().putInt("release-count", tags.size()).apply();
                }
                List<Consumer<String>> callbacks = new ArrayList<>(releaseCallbacks);
                releaseCallbacks.clear();
                for (Consumer<String> callback : callbacks) callback.accept(status);
            });
        });
    }

    private void editProfile(JSONObject prior) {
        beginEditor(prior == null ? R.string.profile_create : R.string.profile_settings);
        pickedImage = null;
        LinearLayout editor = body;
        LinearLayout imageRow = row();
        imageRow.setGravity(Gravity.CENTER_VERTICAL);
        profilePreview = new ImageView(this);
        profilePreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        profilePreview.setBackground(background(RAISED, dp(12), LINE));
        profilePreview.setClipToOutline(true);
        profilePreview.setImageResource(R.drawable.launcher_icon);
        if (prior != null) {
            File image = new File(cloud.workspace, "profiles/" + prior.optString("Id").replace("-", "") + "/image");
            var bitmap = android.graphics.BitmapFactory.decodeFile(image.getAbsolutePath());
            if (bitmap != null) profilePreview.setImageBitmap(bitmap);
        }
        imageRow.addView(profilePreview, new LinearLayout.LayoutParams(dp(72), dp(72)));
        Button pick = makeButton(getString(R.string.pick_image), false, () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), IMAGE_REQUEST));
        LinearLayout.LayoutParams pickPlace = new LinearLayout.LayoutParams(-2, dp(44));
        pickPlace.leftMargin = dp(10);
        imageRow.addView(pick, pickPlace);
        editor.addView(imageRow);

        LinearLayout identity = getResources().getConfiguration().screenWidthDp >= 360 ? row() : column();
        editor.addView(identity);
        LinearLayout nameBox = editorField(identity, R.string.name);
        EditText name = field(nameBox, getString(R.string.name), prior == null ? "" : prior.optString("Name"));
        name.setSingleLine();
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(60)});
        LinearLayout userBox = editorField(identity, R.string.user_optional);
        Spinner owner = spinner(userBox, R.string.user_optional, List.of(getString(R.string.no_user)));
        EditText note = field(editorField(editor, R.string.description), getString(R.string.description),
            prior == null ? "" : prior.optString("Description"));
        note.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(500)});
        LinearLayout versionsBox = column();
        editorField(editor, R.string.version_title).addView(versionsBox);
        String priorTag = prior == null ? "" : prior.optString("Tag");
        List<JSONObject> choices = new ArrayList<>();
        String[] version = {priorTag};
        boolean[] optimizeProfile = {prior == null || prior.optBoolean("Optimized")};
        addText(editor, getString(R.string.game_edition), 14, TEXT);
        LinearLayout editions = row();
        editor.addView(editions);
        Button vanilla = makeButton(getString(R.string.vanilla_edition), false, () -> {});
        Button modified = makeButton(getString(R.string.launcher_edition), false, () -> {});
        LinearLayout.LayoutParams firstEdition = new LinearLayout.LayoutParams(0, dp(42), 1);
        firstEdition.setMarginEnd(dp(8));
        editions.addView(vanilla, firstEdition);
        editions.addView(modified, new LinearLayout.LayoutParams(0, dp(42), 1));
        TextView optimizationDetail = label("", 12, MUTED, false);
        optimizationDetail.setPadding(0, dp(5), 0, 0);
        editor.addView(optimizationDetail);
        Runnable refreshOptimization = () -> {
            boolean supported = GameStorage.supportsOptimization(version[0]);
            modified.setEnabled(supported);
            boolean useModified = supported && optimizeProfile[0];
            vanilla.setSelected(!useModified);
            modified.setSelected(useModified);
            styleButton(vanilla, useModified ? PANEL : RAISED, useModified ? TEXT : GOLD, useModified ? LINE : GOLD, 8);
            styleButton(modified, useModified ? RAISED : PANEL, useModified ? GOLD : TEXT, useModified ? GOLD : LINE, 8);
            optimizationDetail.setText(supported ? R.string.performance_detail : R.string.performance_unavailable);
        };
        vanilla.setOnClickListener(view -> { optimizeProfile[0] = false; refreshOptimization.run(); });
        modified.setOnClickListener(view -> { optimizeProfile[0] = true; refreshOptimization.run(); });
        refreshOptimization.run();
        Button save = makeButton(getString(prior == null ? R.string.create : R.string.save), true, () -> {
            if (busy) { toast(getString(R.string.sync_busy)); return; }
            if (AndroidBuild.running()) { toast(getString(R.string.build_busy)); return; }
            String title = name.getText().toString().trim();
            if (title.isEmpty() || version[0].isEmpty()) { toast(getString(R.string.profile_required)); return; }
            try {
                String id = prior == null ? UUID.randomUUID().toString() : prior.getString("Id");
                int selected = owner.getSelectedItemPosition();
                JSONObject user = selected >= 0 && selected < choices.size() ? choices.get(selected) : null;
                JSONObject item = new JSONObject().put("Id", id).put("Name", title)
                    .put("Description", note.getText().toString().trim()).put("Tag", version[0])
                    .put("Optimized", GameStorage.supportsOptimization(version[0]) && optimizeProfile[0])
                    .put("ImageFile", JSONObject.NULL).put("UserId", user == null ? JSONObject.NULL : user.getString("Id"));
                File folder = new File(cloud.workspace, "profiles/" + id.replace("-", ""));
                if (pickedImage != null) Cloud.write(new File(folder, "image"), pickedImage);
                Cloud.write(new File(folder, "profile.json"), Cloud.utf(item.toString()));
                finishEdit();
            } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
        });
        profileSave = save;
        profileVersionReady = false;
        refreshProfileSave();
        formActions(editor, save, prior == null ? null :
            () -> confirmDelete(R.string.delete_profile, R.string.delete_sync, () -> removeProfile(prior)));

        class VersionForm {
            void load() {
                versionsBox.removeAllViews();
                versionsBox.addView(loading(getString(R.string.releases_loading), 3));
                profileVersionReady = false;
                refreshProfileSave();
                owner.setEnabled(false);
                fetchVersions(error -> {
                    if (!editor.isAttachedToWindow() || !editing || !versionsBox.isAttachedToWindow()) return;
                    if (error == null) { show(); return; }
                    if (prior != null) show();
                    else versionsBox.removeAllViews();
                    addSettingDetail(versionsBox, error);
                    addButton(versionsBox, getString(R.string.retry), false, this::load);
                });
            }

            void show() {
                versionsBox.removeAllViews();
                List<String> list = new ArrayList<>(tags);
                if (!priorTag.isEmpty() && !list.contains(priorTag)) list.add(0, priorTag);
                Map<String, List<String>> grouped = new TreeMap<>(Comparator.comparingInt(MainActivity::familyOrder)
                    .thenComparing(Comparator.naturalOrder()));
                for (String tag : list) grouped.computeIfAbsent(familyOf(tag), key -> new ArrayList<>()).add(tag);
                if (grouped.isEmpty()) return;
                String current = !version[0].isEmpty() && grouped.containsKey(familyOf(version[0])) ? familyOf(version[0])
                    : familyOf(list.get(0));
                LinearLayout familyRow = row();
                HorizontalScrollView familiesView = new HorizontalScrollView(MainActivity.this);
                familiesView.setHorizontalScrollBarEnabled(false);
                familiesView.addView(familyRow);
                versionsBox.addView(familiesView);
                Spinner release = spinner(versionsBox, R.string.version_title, Collections.emptyList());
                Map<String, Button> buttons = new LinkedHashMap<>();
                Consumer<String> choose = family -> {
                    for (Map.Entry<String, Button> tab : buttons.entrySet()) {
                        boolean selected = tab.getKey().equals(family);
                        tab.getValue().setSelected(selected);
                        styleButton(tab.getValue(), selected ? RAISED : PANEL, selected ? GOLD : TEXT, selected ? GOLD : LINE, 8);
                    }
                    List<String> editions = grouped.get(family);
                    release.setAdapter(adapter(editions));
                    int selected = Math.max(0, editions.indexOf(version[0]));
                    version[0] = editions.get(selected);
                    refreshOptimization.run();
                    release.setSelection(selected);
                    selectUsers(owner, choices, family, prior == null ? "" : prior.optString("UserId"));
                    owner.setEnabled(true);
                };
                for (String family : grouped.keySet()) {
                    Button tab = makeButton(familyLabel(family), false, () -> {
                        if (!family.equals(familyOf(version[0]))) choose.accept(family);
                        release.performClick();
                    });
                    buttons.put(family, tab);
                    LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-2, dp(38));
                    place.setMargins(0, 0, dp(6), dp(7));
                    familyRow.addView(tab, place);
                }
                release.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                    public void onNothingSelected(AdapterView<?> parent) {}
                    public void onItemSelected(AdapterView<?> parent, View child, int position, long key) {
                        version[0] = (String)parent.getItemAtPosition(position);
                        refreshOptimization.run();
                    }
                });
                choose.accept(current);
                familiesView.post(() -> familiesView.scrollTo(buttons.get(current).getLeft(), 0));
                profileVersionReady = true;
                refreshProfileSave();
            }
        }
        VersionForm versions = new VersionForm();
        if (prior == null || tags.isEmpty()) versions.load();
        else versions.show();
    }

    private static int familyOrder(String family) {
        if (family.equals("Classic")) return 0;
        if (family.equals("v4–v5")) return 4;
        try { return Integer.parseInt(family.substring(1)); }
        catch (RuntimeException ignored) { return Integer.MAX_VALUE; }
    }

    private String familyOf(String tag) {
        return families.getOrDefault(tag, GameStorage.family(tag, ""));
    }

    private void selectUsers(Spinner owner, List<JSONObject> choices, String family, String priorId) {
        choices.clear();
        choices.add(null);
        List<String> names = new ArrayList<>();
        names.add(getString(R.string.no_user));
        int selected = 0;
        for (JSONObject user : entries("users", "user.json")) {
            if (!family.equals(user.optString("Family"))) continue;
            names.add(user.optString("Name"));
            choices.add(user);
            if (user.optString("Id").equals(priorId)) selected = choices.size() - 1;
        }
        owner.setAdapter(adapter(names));
        owner.setSelection(selected);
    }

    private void editUser(JSONObject prior) {
        beginEditor(prior == null ? R.string.user_create : R.string.share_settings);
        EditText name = field(editorField(body, R.string.name), getString(R.string.name), prior == null ? "" : prior.optString("Name"));
        name.setSingleLine();
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(60)});
        Set<String> knownFamilies = new TreeSet<>(Comparator.comparingInt(MainActivity::familyOrder)
            .thenComparing(Comparator.naturalOrder()));
        knownFamilies.addAll(Arrays.asList("Classic", "v4–v5", "v6", "v7", "v8", "v9"));
        knownFamilies.addAll(families.values());
        List<String> familyIds = new ArrayList<>(knownFamilies);
        LinearLayout familyBox = editorField(body, R.string.version_family);
        Spinner family = prior == null ? spinner(familyBox, R.string.version_family, familyLabels(familyIds)) : null;
        if (family == null) addSettingDetail(familyBox, familyLabel(prior.optString("Family")));
        else family.setSelection(familyIds.indexOf("v8"));

        int[] shares = {prior == null ? 0 : prior.optInt("Shares")};
        String[] groups = getResources().getStringArray(R.array.share_groups);
        String[] options = getResources().getStringArray(R.array.share_options);
        int[] starts = {0, 1, 3, 7, 9, 11, 14, 18};
        Map<View, Integer> shareCards = new LinkedHashMap<>();
        for (int i = 0; i < groups.length; i++) {
            int first = starts[i], end = starts[i + 1];
            int groupMask = ((1 << end) - 1) ^ ((1 << first) - 1);
            LinearLayout box = card();
            shareCards.put(box, groupMask);
            LinearLayout title = row();
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.addView(label(groups[i], 15, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout children = column();
            children.setVisibility(View.GONE);
            if (end - first > 1) {
                String group = groups[i];
                Button expand = makeButton("", false, () -> {});
                expand.setPadding(0, 0, 0, 0);
                styleButton(expand, Color.TRANSPARENT, TEXT, Color.TRANSPARENT, 8);
                LayerDrawable arrow = centerIcon(expand, "chevron", MUTED, 18);
                expand.setContentDescription(getString(R.string.expand_group, group));
                expand.setOnClickListener(view -> {
                    boolean show = children.getVisibility() != View.VISIBLE;
                    children.setVisibility(show ? View.VISIBLE : View.GONE);
                    arrow.setDrawable(1, new LauncherIcon(show ? "chevron-up" : "chevron", show ? GOLD : MUTED, dp(18)));
                    expand.setSelected(show);
                    expand.setContentDescription(getString(show ? R.string.collapse_group : R.string.expand_group, group));
                });
                title.addView(expand, new LinearLayout.LayoutParams(dp(44), dp(44)));
            }
            Switch group = shareSwitch(groups[i]);
            title.addView(group);
            box.addView(title);
            box.addView(children);
            List<Switch> switches = new ArrayList<>();
            Runnable update = () -> {
                int enabled = shares[0] & groupMask;
                group.setChecked(enabled == groupMask);
                group.setTrackTintList(ColorStateList.valueOf(enabled == groupMask ? GOLD : enabled == 0 ? LINE : 0xffac8d50));
                if (Build.VERSION.SDK_INT >= 30) group.setStateDescription(enabled != 0 && enabled != groupMask
                    ? getString(R.string.partly_enabled) : null);
                for (int index = 0; index < switches.size(); index++)
                    switches.get(index).setChecked((shares[0] & (1 << (first + index))) != 0);
            };
            group.setOnClickListener(view -> {
                shares[0] = group.isChecked() ? shares[0] | groupMask : shares[0] & ~groupMask;
                update.run();
            });
            if (end - first > 1) {
                for (int index = first; index < end; index++) {
                    int bit = 1 << index;
                    Switch option = shareSwitch(options[index]);
                    option.setText(options[index]);
                    option.setTextColor(TEXT);
                    option.setPadding(dp(8), 0, 0, 0);
                    option.setOnClickListener(view -> {
                        shares[0] = option.isChecked() ? shares[0] | bit : shares[0] & ~bit;
                        update.run();
                    });
                    switches.add(option);
                    children.addView(option, new LinearLayout.LayoutParams(-1, -2));
                }
            }
            update.run();
        }
        LinearLayout launcherMods = card();
        String launcherModsLabel = getString(R.string.launcher_mod_sharing);
        Switch launcherModsSwitch = shareSwitch(launcherModsLabel);
        launcherModsSwitch.setText(launcherModsLabel);
        launcherModsSwitch.setTextColor(TEXT);
        launcherModsSwitch.setChecked((shares[0] & GameStorage.LAUNCHER_MODS) != 0);
        launcherModsSwitch.setOnCheckedChangeListener((view, checked) ->
            shares[0] = checked ? shares[0] | GameStorage.LAUNCHER_MODS : shares[0] & ~GameStorage.LAUNCHER_MODS);
        launcherMods.addView(launcherModsSwitch);
        shareCards.put(launcherMods, GameStorage.LAUNCHER_MODS);
        Consumer<String> updateAvailability = selected -> {
            int supported = GameStorage.supportedShares(selected);
            shareCards.forEach((card, mask) -> card.setVisibility((supported & mask) == mask ? View.VISIBLE : View.GONE));
        };
        updateAvailability.accept(family == null ? prior.optString("Family") : "v8");
        if (family != null) {
            family.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    updateAvailability.accept(familyIds.get(position));
                }
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        }
        Button save = makeButton(getString(prior == null ? R.string.create : R.string.save), true, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { toast(getString(R.string.user_required)); return; }
            try {
                String id = prior == null ? UUID.randomUUID().toString() : prior.getString("Id");
                String selected = family == null ? prior.getString("Family") : familyIds.get(family.getSelectedItemPosition());
                int mask = prior == null ? shares[0] & GameStorage.supportedShares(selected) : shares[0];
                JSONObject user = new JSONObject().put("Id", id).put("Name", title).put("Family", selected).put("Shares", mask);
                Map<String, String> versions = new HashMap<>(families);
                changeUser(name, () -> games.saveUser(user, prior != null, versions));
            } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
        });
        formActions(body, save, prior == null ? null :
            () -> confirmDelete(R.string.delete_user, R.string.delete_user_copy, () -> {
                Map<String, String> versions = new HashMap<>(families);
                changeUser(name, () -> games.deleteUser(prior, versions));
            }));
    }

    private Switch shareSwitch(String name) {
        Switch button = new Switch(this);
        button.setContentDescription(name);
        button.setSwitchPadding(dp(10));
        button.setMinHeight(dp(46));
        button.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[0]}, new int[]{GOLD, LINE}));
        return button;
    }

    private void beginEditor(int title) {
        editing = true;
        profileSave = null;
        body.removeAllViews();
        heading(getString(title));
        if (body.getParent() instanceof ScrollView) ((ScrollView)body.getParent()).scrollTo(0, 0);
    }

    private LinearLayout editorField(LinearLayout parent, int title) {
        LinearLayout field = column();
        TextView label = label(getString(title), 13, MUTED, true);
        label.setPadding(0, dp(10), 0, dp(5));
        field.addView(label);
        boolean sideBySide = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(sideBySide ? 0 : -1, -2, sideBySide ? 1 : 0);
        if (sideBySide && parent.getChildCount() != 0) place.leftMargin = dp(8);
        parent.addView(field, place);
        return field;
    }

    private void formActions(LinearLayout editor, Button save, Runnable delete) {
        LinearLayout actions = row();
        actions.setPadding(0, dp(16), 0, dp(4));
        editor.addView(actions);
        if (delete != null) {
            Button remove = makeButton(getString(R.string.delete), false, delete);
            styleButton(remove, PANEL, 0xffffaaa7, LINE, 8);
            actions.addView(remove, new LinearLayout.LayoutParams(0, dp(46), 1));
        }
        Button cancel = makeButton(getString(R.string.cancel), false, () -> { editing = false; render(); });
        actions.addView(cancel, formActionPlace(delete == null ? 0 : 7));
        actions.addView(save, formActionPlace(7));
    }

    private LinearLayout.LayoutParams formActionPlace(int gap) {
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0, dp(46), 1);
        place.leftMargin = dp(gap);
        return place;
    }

    private void confirmDelete(int title, int message, Runnable action) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton(getString(R.string.cancel), null).setPositiveButton(getString(R.string.delete), (d, w) -> action.run()).show();
    }

    private void removeProfile(JSONObject profile) {
        if (busy) { toast(getString(R.string.sync_busy)); return; }
        try {
            String id = GameStorage.id(profile);
            Files.deleteIfExists(new File(cloud.workspace, "profiles/" + id + "/profile.json").toPath());
            finishEdit();
        } catch (Exception ex) { toast(LauncherMessage.display(this, ex)); }
    }

    private void changeUser(View editor, Task change) {
        if (busy) { toast(getString(R.string.sync_busy)); return; }
        busy = true;
        refreshProfileSave();
        jobs.execute(() -> {
            Exception failure = null;
            try { change.run(); }
            catch (Exception ex) { failure = ex; }
            Exception error = failure;
            runOnUiThread(() -> {
                busy = false;
                if (isDestroyed()) return;
                refreshProfileSave();
                if (error != null) toast(LauncherMessage.display(this, error));
                else if (!editing || editor.isAttachedToWindow()) finishEdit();
            });
        });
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
        refreshProfileSave();
        if (syncStatus != null) syncStatus.setVisibility(View.VISIBLE);
        jobs.execute(() -> {
            String status;
            boolean rejected = false, synchronizedCloud = false;
            try {
                games.collect();
                int conflicts = cloud.sync();
                synchronizedCloud = true;
                if (cloud.prefs.getString("repo", "").isEmpty()) status = "";
                else status = conflicts == 0 ? getString(R.string.sync_done) : getString(R.string.sync_conflicts, conflicts);
            } catch (Exception ex) {
                rejected = LauncherMessage.is(ex, R.string.github_reauth);
                status = getString(R.string.sync_pending, LauncherMessage.display(this, ex));
            }
            String result = status;
            boolean reconnect = rejected, completed = synchronizedCloud;
            runOnUiThread(() -> {
                busy = false;
                refreshProfileSave();
                health = result;
                if (reconnect || completed) needsGithubLogin = reconnect && !cloud.prefs.getString("repo", "").isEmpty();
                if (!editing) render();
                else if (syncStatus != null) syncStatus.setVisibility(View.GONE);
                if (manual || !completed) toast(result);
                resumeBuiltGame();
                offerLauncherUpdate();
            });
        });
    }

    private void play(JSONObject profile) {
        if (busy) { toast(getString(R.string.sync_busy)); return; }
        if (AndroidBuild.running()) { toast(getString(R.string.build_busy)); return; }
        try {
            String id = GameStorage.id(profile);
            String app = GameStorage.packageName(profile);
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
            String tag = profile.getString("Tag");
            String app = GameStorage.packageName(profile);
            Signature cert = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo.getApkContentsSigners()[0];
            cloud.prefs.edit().putString("build-job", nonce).putString("build-package", app)
                .putString("build-tag", tag).putString("build-phase", AndroidBuild.Stage.TOOLS.name())
                .putBoolean("build-ended", false).remove("build-error").commit();
            AndroidBuild.start(this, nonce, tag, app, Cloud.hash(cert.toByteArray()), profile.optBoolean("Optimized"));
            refreshBuildStatus();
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
        if (request != IMAGE_REQUEST || result != RESULT_OK || data == null || !editing ||
            profilePreview == null || !profilePreview.isAttachedToWindow()) return;
        try (InputStream stream = getContentResolver().openInputStream(data.getData())) {
            byte[] image = Cloud.read(stream, 5 * 1024 * 1024);
            var preview = android.graphics.BitmapFactory.decodeByteArray(image, 0, image.length);
            if (preview == null) throw new LauncherMessage(R.string.image_invalid);
            pickedImage = image;
            profilePreview.setImageBitmap(preview);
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
    private void refreshProfileSave() {
        if (profileSave != null) profileSave.setEnabled(profileVersionReady && !busy && !AndroidBuild.running());
    }

    private void toast(String message) {
        if (message == null || message.trim().isEmpty() || isDestroyed()) return;
        noticeMessage = message;
        if (noticeLabel != null) {
            noticeLabel.setText(message);
            noticeLabel.setVisibility(View.VISIBLE);
        }
        View root = getWindow().getDecorView();
        root.removeCallbacks(hideNotice);
        root.postDelayed(hideNotice, 6000);
    }
    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL); return panel; }
    private LinearLayout row() {
        LinearLayout panel = new LinearLayout(this);
        panel.setBaselineAligned(false);
        return panel;
    }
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
    private LayerDrawable centerIcon(Button button, String glyph, int color, int size) {
        LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{
            button.getBackground(), new LauncherIcon(glyph, color, dp(size))
        });
        layers.setLayerGravity(1, Gravity.CENTER);
        layers.setLayerSize(1, dp(size), dp(size));
        button.setBackground(layers);
        return layers;
    }
    private Button addButton(LinearLayout panel, String value, boolean accent, Runnable click) {
        Button button = makeButton(value, accent, click);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-2, dp(42)); place.topMargin = dp(7);
        panel.addView(button, place); return button;
    }
    private EditText field(LinearLayout parent, String hint, String value) {
        EditText input = new EditText(this); input.setHint(hint); input.setText(value); input.setTextColor(TEXT); input.setHintTextColor(MUTED);
        input.setPadding(dp(10), dp(9), dp(10), dp(9));
        input.setMinHeight(dp(46));
        input.setBackground(background(PANEL, dp(8), LINE));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2); place.bottomMargin = dp(7);
        parent.addView(input, place); return input;
    }
    private ArrayAdapter<String> adapter(List<String> values) {
        ArrayAdapter<String> rows = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, values) {
            @Override public View getView(int position, View reusable, android.view.ViewGroup parent) {
                TextView choice = (TextView)super.getView(position, reusable, parent);
                choice.setGravity(Gravity.CENTER_VERTICAL);
                choice.setTextColor(TEXT);
                choice.setTextSize(14);
                choice.setSingleLine();
                choice.setEllipsize(android.text.TextUtils.TruncateAt.END);
                choice.setMinHeight(dp(46));
                choice.setCompoundDrawablesRelative(null, null, new LauncherIcon("chevron", MUTED, dp(18)), null);
                choice.setCompoundDrawablePadding(dp(4));
                return choice;
            }
        };
        rows.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); return rows;
    }
    private Spinner spinner(LinearLayout parent, int label, List<String> values) {
        Spinner spinner = new Spinner(this, Spinner.MODE_DROPDOWN);
        spinner.setBackground(background(PANEL, dp(8), LINE));
        spinner.setPopupBackgroundDrawable(background(PANEL, dp(8), LINE));
        spinner.setPadding(dp(10), 0, dp(10), 0);
        spinner.setContentDescription(getString(label));
        spinner.setAdapter(adapter(values));
        parent.addView(spinner, new LinearLayout.LayoutParams(-1, dp(46)));
        return spinner;
    }
}
