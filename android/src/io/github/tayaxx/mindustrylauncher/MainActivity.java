package io.github.tayaxx.mindustrylauncher;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
    private static final int BG = 0xff101319, PANEL = 0xff1c222c, LINE = 0xff354052,
        TEXT = 0xffeef2f9, MUTED = 0xffa6b1c2, GOLD = 0xfff1c676, GREEN = 0xffcbee9c;
    private static final String TERMUX = "com.termux", PREFIX = "/data/data/com.termux/files/usr", HOME = "/data/data/com.termux/files/home";
    private static final String TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND", GAME_ACTIVITY = "mindustry.android.AndroidLauncher";
    private static final int IMAGE_REQUEST = 9, TERMUX_REQUEST = 10;
    private static final String[] SHARES = {"캠페인", "콘텐츠 해금", "연구 자원", "오디오", "화면·그래픽", "키 설정", "기타 설정",
        "설치된 모드", "모드 설정", "설계도", "설계도 태그", "사용자 지정 맵", "사용자 지정 규칙",
        "사용자 지정 저장", "즐겨찾는 서버", "스크린샷", "편집기 설정", "기록·통계"};
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();
    private Cloud cloud;
    private GameStorage games;
    private LinearLayout body;
    private String screen = "메인";
    private JSONObject pendingBuild;
    private byte[] pickedImage;
    private String health = "";
    private boolean busy, editing;
    private boolean resumed, updatePending, updateNeedsPermission;
    private List<String> tags = new ArrayList<>();
    private final Map<String, String> families = new HashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener buildChanged = (prefs, key) -> {
        if ("build-ended".equals(key)) {
            if (screen.equals("프로필") && !editing) render();
            offerLauncherUpdate();
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        cloud = new Cloud(this);
        games = new GameStorage(this, cloud);
        String activeBuild = cloud.prefs.getString("build-job", "");
        if (!activeBuild.isEmpty() && !cloud.prefs.getBoolean("build-ended", false) && !BuildTransfer.listening(activeBuild))
            cloud.prefs.edit().putBoolean("build-ended", true).putString("build-error", "중단된 빌드를 다시 시작해 주세요.").apply();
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
        offerLauncherUpdate();
    }

    @Override protected void onPause() {
        resumed = false;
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
        if (BuildTransfer.listening(cloud.prefs.getString("build-job", ""))) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            if (updateNeedsPermission) return;
            updateNeedsPermission = true;
            new AlertDialog.Builder(this).setTitle("Mindustry Launcher 업데이트")
                .setMessage("새 버전을 설치하려면 이 앱의 설치 권한을 허용해 주세요.")
                .setNegativeButton("나중에", (d, w) -> updatePending = false)
                .setPositiveButton("설정 열기", (d, w) -> startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())))).show();
            return;
        }
        updatePending = false;
        Intent update = new Intent(Intent.ACTION_VIEW)
            .setDataAndType(BuildFiles.updateUri(), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(update); }
        catch (ActivityNotFoundException error) { toast("Launcher 업데이트 설치 화면을 열 수 없습니다."); }
    }

    @Override public void onDestroy() {
        cloud.prefs.unregisterOnSharedPreferenceChangeListener(buildChanged);
        jobs.shutdownNow();
        super.onDestroy();
    }

    private void render() {
        if (isDestroyed()) return;
        LinearLayout shell = column();
        shell.setBackgroundColor(BG);
        configureInsets(shell);
        ScrollView scroller = new ScrollView(this);
        shell.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));
        body = column();
        body.setPadding(dp(18), dp(14), dp(18), dp(16));
        scroller.addView(body);
        LinearLayout nav = row();
        nav.setPadding(dp(8), dp(6), dp(8), dp(8));
        for (String tab : new String[]{"메인", "프로필", "사용자", "설정"}) {
            Button action = makeButton(tab, screen.equals(tab), () -> { editing = false; screen = tab; render(); });
            nav.addView(action, new LinearLayout.LayoutParams(0, dp(44), 1));
        }
        shell.addView(nav);
        setContentView(shell);
        switch (screen) {
            case "프로필": profiles(); break;
            case "사용자": users(); break;
            case "설정": settings(); break;
            default: home();
        }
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

    private void home() {
        String user = cloud.prefs.getString("user", "");
        if (user.isEmpty()) addButton(body, "GitHub 로그인", false, this::login);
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
            body.addView(who);
            avatar(avatar, cloud.prefs.getString("avatar", ""));
        }
        ImageView logo = new ImageView(this);
        logo.setImageResource(io.github.tayaxx.mindustrylauncher.R.drawable.launcher_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams logoSize = new LinearLayout.LayoutParams(-1, dp(96));
        logoSize.topMargin = dp(36);
        body.addView(logo, logoSize);
        String id = cloud.prefs.getString("last-played", "");
        JSONObject last = find("profiles", id, "profile.json");
        Button play = addButton(body, last == null ? "계속하기" : "계속하기  ·  " + last.optString("Name"), true,
            () -> { if (last != null) play(last); });
        play.setEnabled(last != null);
        if (!health.isEmpty()) addText(body, health, 13, MUTED);
    }

    private void profiles() {
        heading("프로필");
        addButton(body, "프로필 생성", true, () -> versions(true, () -> editProfile(null)));
        String buildId = cloud.prefs.getString("build-job", "");
        if (!buildId.isEmpty()) {
            String message = cloud.prefs.getBoolean("build-ended", false)
                ? cloud.prefs.getString("build-error", "") : "Termux에서 빌드 중입니다.";
            if (!message.isEmpty()) addText(body, message, 13, MUTED);
        }
        for (JSONObject profile : entries("profiles", "profile.json")) {
            LinearLayout card = card();
            String id = profile.optString("Id").replace("-", "");
            File image = new File(cloud.workspace, "profiles/" + id + "/image");
            if (image.isFile()) {
                ImageView picture = new ImageView(this);
                picture.setImageBitmap(android.graphics.BitmapFactory.decodeFile(image.getAbsolutePath()));
                picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
                card.addView(picture, new LinearLayout.LayoutParams(-1, dp(95)));
            }
            addText(card, profile.optString("Name"), 19, TEXT);
            addText(card, profile.optString("Tag"), 13, MUTED);
            if (!profile.optString("Description").isEmpty()) addText(card, profile.optString("Description"), 13, MUTED);
            addButton(card, "실행", true, () -> play(profile));
            addButton(card, "프로필 설정", false, () -> versions(false, () -> editProfile(profile)));
        }
    }

    private void users() {
        heading("사용자");
        addButton(body, "사용자 생성", true, () -> editUser(null));
        for (JSONObject user : entries("users", "user.json")) {
            LinearLayout card = card();
            addText(card, user.optString("Name"), 19, TEXT);
            addText(card, user.optString("Family"), 13, MUTED);
            addButton(card, "공유 설정", false, () -> editUser(user));
        }
    }

    private void settings() {
        heading("설정");
        LinearLayout account = card();
        addText(account, "GitHub 계정", 18, TEXT);
        if (cloud.prefs.getString("user", "").isEmpty()) addButton(account, "GitHub 로그인", true, this::login);
        else {
            addText(account, cloud.prefs.getString("user", "") + "  ·  " + cloud.prefs.getString("repo", ""), 13, MUTED);
            addButton(account, "로그아웃", false, () -> { cloud.logout(); health = ""; render(); });
            addButton(account, "지금 동기화", true, () -> synchronize(true));
        }
        if (!health.isEmpty()) addText(body, health, 13, MUTED);
        LinearLayout build = card();
        addText(build, "Android 빌드", 18, TEXT);
        addText(build, "휴대폰의 Termux에서 Mindustry 소스를 빌드합니다.", 13, MUTED);
        addButton(build, "빌드 환경 준비 방법", false,
            () -> browser("https://github.com/Taya-xx/MindustryLauncher#android"));
        if (cloud.prefs.getBoolean("build-ended", false))
            addButton(build, "빌드 기록 초기화", false, () -> {
                cloud.prefs.edit().remove("build-job").remove("build-package").remove("build-ended").remove("build-error").apply();
                render();
            });
    }

    private void versions(boolean refresh, Runnable show) {
        if (!refresh && !tags.isEmpty()) { show.run(); return; }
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
                if (screen.equals("프로필") && !editing) show.run();
            });
        });
    }

    private void editProfile(JSONObject prior) {
        editing = true;
        pickedImage = null;
        body.removeAllViews();
        heading(prior == null ? "프로필 생성" : "프로필 설정");
        EditText name = field("이름", prior == null ? "" : prior.optString("Name"));
        EditText note = field("설명", prior == null ? "" : prior.optString("Description"));
        addButton(body, "이미지 선택", false, () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), IMAGE_REQUEST));
        List<String> list = new ArrayList<>(tags);
        if (prior != null && !list.contains(prior.optString("Tag"))) list.add(0, prior.optString("Tag"));
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (String tag : list) grouped.computeIfAbsent(families.getOrDefault(tag, GameStorage.family(tag, "")),
            key -> new ArrayList<>()).add(tag);
        List<String> groupNames = new ArrayList<>(grouped.keySet());
        Spinner group = spinner(groupNames);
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
                names.add("<선택 없음>");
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
        addButton(body, "저장", true, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty() || release.getSelectedItem() == null) { toast("이름과 버전을 선택해 주세요."); return; }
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
            } catch (Exception ex) { toast(ex.getMessage()); }
        });
        if (prior != null) addButton(body, "삭제", false, () -> confirmDelete("프로필", () -> remove("profiles", prior, "profile.json")));
        addButton(body, "취소", false, () -> { editing = false; render(); });
    }

    private void editUser(JSONObject prior) {
        editing = true;
        body.removeAllViews();
        heading(prior == null ? "사용자 생성" : "공유 설정");
        EditText name = field("이름", prior == null ? "" : prior.optString("Name"));
        List<String> versions = Arrays.asList("Classic", "v4–v5", "v6", "v7", "v8", "v9");
        if (prior != null && !versions.contains(prior.optString("Family"))) versions = Collections.singletonList(prior.optString("Family"));
        Spinner family = spinner(versions);
        if (prior != null) { family.setSelection(versions.indexOf(prior.optString("Family"))); family.setEnabled(false); }
        else family.setSelection(4);
        List<CheckBox> options = new ArrayList<>();
        for (int i = 0; i < SHARES.length; i++) {
            CheckBox option = new CheckBox(this);
            option.setText(SHARES[i]);
            option.setTextColor(TEXT);
            option.setChecked(prior != null && (prior.optInt("Shares") & (1 << i)) != 0);
            options.add(option);
            body.addView(option);
        }
        addButton(body, "저장", true, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { toast("사용자 이름을 입력해 주세요."); return; }
            try {
                int mask = 0;
                for (int i = 0; i < options.size(); i++) if (options.get(i).isChecked()) mask |= 1 << i;
                String id = prior == null ? UUID.randomUUID().toString() : prior.getString("Id");
                JSONObject user = new JSONObject().put("Id", id).put("Name", title)
                    .put("Family", family.getSelectedItem().toString()).put("Shares", mask);
                Cloud.write(new File(cloud.workspace, "users/" + id.replace("-", "") + "/user.json"), Cloud.utf(user.toString()));
                finishEdit();
            } catch (Exception ex) { toast(ex.getMessage()); }
        });
        if (prior != null) addButton(body, "삭제", false, () -> confirmDelete("사용자", () -> remove("users", prior, "user.json")));
        addButton(body, "취소", false, () -> { editing = false; render(); });
    }

    private void confirmDelete(String kind, Runnable action) {
        new AlertDialog.Builder(this).setTitle(kind + " 삭제").setMessage("동기화된 목록에서도 삭제합니다.")
            .setNegativeButton("취소", null).setPositiveButton("삭제", (d, w) -> action.run()).show();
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
        } catch (Exception ex) { toast(ex.getMessage()); }
    }

    private void finishEdit() { editing = false; render(); synchronize(false); offerLauncherUpdate(); }

    private void login() {
        String client = cloud.clientId();
        if (!client.isEmpty()) { pair(client); return; }
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("Client ID");
        new AlertDialog.Builder(this).setTitle("GitHub OAuth Client ID")
            .setMessage("Device Flow를 켠 OAuth App의 Client ID를 입력해 주세요.").setView(input)
            .setNegativeButton("취소", null).setPositiveButton("계속", (d, w) -> {
                String value = input.getText().toString().trim();
                if (!value.matches("[A-Za-z0-9]{8,100}")) { toast("OAuth Client ID를 확인해 주세요."); return; }
                cloud.prefs.edit().putString("github-client", value).apply();
                pair(value);
            }).show();
    }

    private void pair(String client) {
        work(() -> {
            JSONObject request = cloud.device(client);
            runOnUiThread(() -> {
                String code = request.optString("user_code");
                final Future<?>[] polling = new Future<?>[1];
                AlertDialog wait = new AlertDialog.Builder(this).setTitle("GitHub에서 인증").setMessage(code)
                    .setNegativeButton("취소", (dialog, which) -> { if (polling[0] != null) polling[0].cancel(true); })
                    .setPositiveButton("GitHub 열기", null).create();
                wait.setOnCancelListener(dialog -> { if (polling[0] != null) polling[0].cancel(true); });
                wait.show();
                wait.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("GitHub Device Code", code));
                    browser("https://github.com/login/device");
                });
                polling[0] = jobs.submit(() -> {
                    try {
                        String token = cloud.waitToken(client, request);
                        JSONObject user = cloud.user(token);
                        List<String> repositories = cloud.repositories(token);
                        runOnUiThread(() -> { wait.dismiss(); chooseRepo(token, user, repositories); });
                    } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                    catch (Exception ex) { runOnUiThread(() -> { wait.dismiss(); toast(ex.getMessage()); }); }
                });
            });
        });
    }

    private void chooseRepo(String token, JSONObject user, List<String> names) {
        if (names.isEmpty()) { toast("쓰기 가능한 비공개 저장소가 없습니다."); return; }
        new AlertDialog.Builder(this).setTitle("동기화 저장소 선택")
            .setItems(names.toArray(new String[0]), (d, index) -> work(() -> {
                cloud.connect(token, user, names.get(index));
                runOnUiThread(() -> { render(); synchronize(true); });
            })).setNegativeButton("취소", null).show();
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
                status = conflicts == 0 ? "동기화 완료" : "동기화 충돌 " + conflicts + "개에 이 기기의 변경을 적용했습니다.";
            } catch (Exception ex) { status = "동기화 대기 · " + ex.getMessage(); }
            String result = status;
            runOnUiThread(() -> {
                busy = false;
                health = result;
                if (!editing) render();
                if (manual) toast(result);
                offerLauncherUpdate();
            });
        });
    }

    private void play(JSONObject profile) {
        if (busy) { toast("동기화가 끝난 뒤 실행해 주세요."); return; }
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
                    } catch (Exception ex) { games.cancelSession(); toast(ex.getMessage()); }
                });
            });
        } catch (Exception ex) { toast(ex.getMessage()); }
    }

    private void buildOrInstall(JSONObject profile, String app) {
        String job = cloud.prefs.getString("built:" + app, "");
        if (!job.isEmpty() && BuildFiles.apk(this, job).isFile()) {
            PackageInfo candidate = getPackageManager().getPackageArchiveInfo(BuildFiles.apk(this, job).getAbsolutePath(), PackageManager.GET_ACTIVITIES);
            if (candidate == null || !app.equals(candidate.packageName)) { toast("빌드된 APK를 확인할 수 없습니다."); return; }
            if (!getPackageManager().canRequestPackageInstalls()) {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                return;
            }
            Intent install = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(BuildFiles.uri("apk", job), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(install);
            return;
        }
        if (!cloud.prefs.getString("build-job", "").isEmpty() && !cloud.prefs.getBoolean("build-ended", false)) {
            toast("다른 빌드가 진행 중입니다."); return;
        }
        new AlertDialog.Builder(this).setTitle("휴대폰에서 Mindustry 빌드")
            .setMessage(profile.optString("Tag") + " 소스를 Termux에서 빌드합니다.")
            .setNegativeButton("취소", null).setPositiveButton("빌드", (d, w) -> startBuild(profile)).show();
    }

    private void startBuild(JSONObject profile) {
        String nonce = UUID.randomUUID().toString().replace("-", "");
        try {
            getPackageManager().getPackageInfo(TERMUX, 0);
            if (checkSelfPermission(TERMUX_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                pendingBuild = profile;
                requestPermissions(new String[]{TERMUX_PERMISSION}, TERMUX_REQUEST);
                return;
            }
            String id = GameStorage.id(profile), tag = profile.getString("Tag");
            String app = GameStorage.packageName(id, tag);
            Signature cert = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo.getApkContentsSigners()[0];
            cloud.prefs.edit().putString("build-job", nonce).putString("build-package", app)
                .putBoolean("build-ended", false).remove("build-error").commit();
            int port = BuildTransfer.start(this, nonce);
            Intent callback = new Intent(this, BuildResult.class).setData(Uri.parse("mindustry-build://done/" + nonce));
            int pendingFlags = PendingIntent.FLAG_ONE_SHOT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            Intent termux = new Intent("com.termux.RUN_COMMAND").setClassName(TERMUX, "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", PREFIX + "/bin/python")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{HOME + "/.mindustry-launcher/on-device-build.py",
                    tag, app, Cloud.hash(cert.toByteArray()), String.valueOf(port), nonce})
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", PendingIntent.getBroadcast(this, 1, callback, pendingFlags));
            if (startService(termux) == null) throw new IOException("Termux 빌드 환경을 시작할 수 없습니다.");
            screen = "프로필";
            render();
        } catch (PackageManager.NameNotFoundException ex) { toast("Termux를 설치하고 빌드 환경을 먼저 준비해 주세요."); }
        catch (Exception ex) {
            BuildTransfer.stop(this, nonce);
            cloud.prefs.edit().putBoolean("build-ended", true).putString("build-error", ex.getMessage()).apply();
            toast(ex.getMessage());
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(request, permissions, result);
        if (request == TERMUX_REQUEST && pendingBuild != null) {
            JSONObject profile = pendingBuild;
            pendingBuild = null;
            if (result.length > 0 && result[0] == PackageManager.PERMISSION_GRANTED) startBuild(profile);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != IMAGE_REQUEST || result != RESULT_OK || data == null) return;
        try (InputStream stream = getContentResolver().openInputStream(data.getData())) {
            pickedImage = Cloud.read(stream, 5 * 1024 * 1024);
            toast("이미지를 선택했습니다.");
        } catch (Exception ex) { toast(ex.getMessage()); }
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
            catch (Exception ex) { runOnUiThread(() -> toast(ex.getMessage())); }
        });
    }
    private void browser(String url) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
    private void toast(String message) { Toast.makeText(this, String.valueOf(message), Toast.LENGTH_LONG).show(); }
    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL); return panel; }
    private LinearLayout row() { return new LinearLayout(this); }
    private GradientDrawable background(int color, float radius) {
        GradientDrawable draw = new GradientDrawable(); draw.setColor(color); draw.setCornerRadius(radius); return draw;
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
        LinearLayout card = column(); card.setBackground(background(PANEL, dp(12)));
        card.setPadding(dp(13), dp(9), dp(13), dp(9));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2); place.topMargin = dp(10);
        body.addView(card, place); return card;
    }
    private Button makeButton(String value, boolean accent, Runnable click) {
        Button button = new Button(this); button.setText(value); button.setAllCaps(false);
        button.setTextColor(accent ? BG : TEXT); button.setBackground(background(accent ? GREEN : LINE, dp(8)));
        button.setPadding(dp(9), dp(5), dp(9), dp(5)); button.setOnClickListener(v -> click.run()); return button;
    }
    private Button addButton(LinearLayout panel, String value, boolean accent, Runnable click) {
        Button button = makeButton(value, accent, click);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-2, dp(42)); place.topMargin = dp(7);
        panel.addView(button, place); return button;
    }
    private EditText field(String hint, String value) {
        EditText input = new EditText(this); input.setHint(hint); input.setText(value); input.setTextColor(TEXT); input.setHintTextColor(MUTED);
        body.addView(input); return input;
    }
    private ArrayAdapter<String> adapter(List<String> values) {
        ArrayAdapter<String> rows = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
        rows.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); return rows;
    }
    private Spinner spinner(List<String> values) { Spinner spinner = new Spinner(this); spinner.setAdapter(adapter(values)); body.addView(spinner); return spinner; }
}
