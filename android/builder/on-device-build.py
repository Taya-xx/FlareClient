"""Build one isolated Mindustry Android package with the Launcher toolchain."""

import json
import os
from pathlib import Path
import platform
import re
import secrets
import shutil
import stat
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path.home() / ".mindustry-launcher"
SDK = ROOT / "sdk"
ANDROID = "{http://schemas.android.com/apk/res/android}"
LAUNCHER = "io.github.tayaxx.mindustrylauncher"
SDK_REPOSITORY = "https://dl.google.com/android/repository/"


def run(args, *, cwd=None, env=None, stdin=None):
    subprocess.run([str(arg) for arg in args], cwd=cwd, env=env, stdin=stdin, check=True)


def compile_gradle(args, cwd, env):
    command = [str(arg) for arg in args]
    with (ROOT / "last-build.log").open("wb") as log:
        with subprocess.Popen(command, cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as task:
            for line in task.stdout:
                log.write(line)
                log.flush()
                sys.stdout.buffer.write(line)
                sys.stdout.buffer.flush()
            if task.wait() != 0:
                raise RuntimeError("Gradle failed. Log: ~/.mindustry-launcher/last-build.log")


def executable(name):
    found = shutil.which(name)
    if not found:
        raise RuntimeError(f"Launcher build tool not found: {name}.")
    return Path(found)


def fetch(url, target):
    if target.is_file():
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    temp = target.with_name(target.name + ".download")
    try:
        request = urllib.request.Request(url, headers={"User-Agent": "Mindustry-Launcher/1"})
        with urllib.request.urlopen(request, timeout=60) as source, temp.open("wb") as output:
            shutil.copyfileobj(source, output)
        temp.replace(target)
    finally:
        temp.unlink(missing_ok=True)


def unpack(archive, target):
    base = target.resolve()
    with zipfile.ZipFile(archive) as files:
        for entry in files.infolist():
            destination = (base / entry.filename).resolve()
            if not destination.is_relative_to(base) or stat.S_ISLNK(entry.external_attr >> 16):
                raise RuntimeError("Unsafe source archive path")
            if entry.is_dir():
                destination.mkdir(parents=True, exist_ok=True)
                continue
            destination.parent.mkdir(parents=True, exist_ok=True)
            with files.open(entry) as source, destination.open("wb") as output:
                shutil.copyfileobj(source, output)
            if entry.external_attr >> 16 & 0o100:
                destination.chmod(0o700)


def install_sdk_piece(url_name, destination, expected):
    if (destination / expected).is_file():
        return
    cache = ROOT / "downloads" / url_name
    fetch(SDK_REPOSITORY + url_name, cache)
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=ROOT) as stage:
        unpack(cache, Path(stage))
        roots = [folder for folder in Path(stage).iterdir() if folder.is_dir() and (folder / expected).is_file()]
        if len(roots) != 1:
            raise RuntimeError(f"Unexpected Android SDK archive: {url_name}")
        roots[0].replace(destination)


def sdk_tools():
    aapt2 = executable("aapt2")
    align = executable("zipalign")
    platform = SDK / "platforms" / "android-36"
    tools = SDK / "build-tools" / "36.0.0"
    install_sdk_piece("platform-36_r02.zip", platform, "android.jar")
    install_sdk_piece("build-tools_r36_linux.zip", tools, "lib/apksigner.jar")
    for name, source in (("aapt2", aapt2), ("aapt", executable("aapt")), ("zipalign", align)):
        path = tools / name
        path.unlink(missing_ok=True)
        path.symlink_to(source)
    return tools, aapt2


def apply_performance(source, tag):
    manifest = json.loads(Path(__file__).with_name("performance.json").read_text(encoding="utf-8"))
    if tag != manifest["Tag"]:
        raise ValueError("Launcher optimization is unavailable for this Mindustry version.")
    updates = {}
    for entry in manifest["Files"]:
        path = source / entry["Path"]
        text = path.read_text(encoding="utf-8")
        for edit in entry["Edits"]:
            find = "\n".join(edit["Find"])
            if text.count(find) != 1:
                raise ValueError("Unexpected Mindustry source for optimization: " + entry["Path"])
            text = text.replace(find, "\n".join(edit["Replace"]))
        updates[path] = text
    for entry in manifest.get("Sources", []):
        path = source / entry["Path"]
        if path.exists() or not path.parent.is_dir():
            raise ValueError("Unexpected Mindustry source for optimization: " + entry["Path"])
        updates[path] = Path(__file__).with_name(entry["Asset"]).read_text(encoding="utf-8")
    for path, text in updates.items():
        path.write_text(text, encoding="utf-8", newline="\n")


def build_sources(tag, package, launcher_cert, scratch, optimized):
    archive = ROOT / "downloads" / f"source-{tag}.zip"
    fetch("https://codeload.github.com/Anuken/Mindustry/zip/refs/tags/" + urllib.parse.quote(tag, safe=""), archive)
    unpack(archive, scratch)
    source, = scratch.iterdir()
    android = source / "android"
    build_file = android / "build.gradle"
    if not build_file.is_file():
        raise RuntimeError(f"{tag} does not provide Android build sources.")
    android_script = build_file.read_text(encoding="utf-8")
    sdk = re.search(r"\bcompileSdk(?:Version)?\s*=?\s*(\d+)", android_script)
    if not sdk or int(sdk[1]) < 33:
        raise RuntimeError(f"{tag}: this Android source uses an older Android build layout. Windows builds remain available.")
    if "com.android.tools.build:gradle:" not in android_script:
        raise RuntimeError(f"{tag}: Android Gradle plugin declaration was not found.")
    changed, count = re.subn(r'\bapplicationId\s*(?:=\s*)?["\']io\.anuke\.mindustry["\']',
        f'applicationId "{package}"', android_script, count=1)
    if count != 1:
        raise RuntimeError(f"{tag}: Android application ID could not be isolated.")
    changed = re.sub(r"com\.android\.tools\.build:gradle:[\d.]+", "com.android.tools.build:gradle:8.13.2", changed)
    changed = re.sub(r"\bcompileSdk(?:Version)?\s*=?\s*\d+", "compileSdk = 36", changed)
    changed = re.sub(r'''\bbuildToolsVersion\s*=?\s*["'][^"']+["']''', "buildToolsVersion = '36.0.0'", changed)
    changed = re.sub(r"\bminSdk(?:Version)?\s*=?\s*\d+", "minSdkVersion 28", changed)
    if not re.search(r"\bnamespace\b", changed):
        changed = changed.replace("android{", 'android{\n    namespace = "io.anuke.mindustry"', 1)
    if "org.jetbrains.kotlin.jvm" in (source / "build.gradle").read_text(encoding="utf-8"):
        changed += """
// Mindustry's core and its Kotlin dependencies publish JVM variants.
afterEvaluate {
    configurations.configureEach { configuration ->
        def platform = configuration.attributes.keySet().find { it.name == "org.jetbrains.kotlin.platform.type" }
        if (platform != null) {
            def jvm = platform.type == String ? "jvm" : Enum.valueOf(platform.type, "jvm")
            configuration.attributes.attribute(platform, jvm)
        }
    }
}
"""
    changed += """
tasks.matching { it.name == "mergeReleaseJniLibFolders" }.configureEach {
    dependsOn tasks.named("copyAndroidNatives")
}
tasks.matching { it.name == "mergeReleaseAssets" }.configureEach {
    if (!project.ext.hasSprites()) dependsOn ":tools:pack"
}
"""
    build_file.write_text(changed, encoding="utf-8")
    wrapper = source / "gradle" / "wrapper" / "gradle-wrapper.properties"
    properties = wrapper.read_text(encoding="utf-8")
    if "distributionSha256Sum" in properties:
        properties = re.sub(r"(?m)^distributionSha256Sum=.*\n?", "", properties)
    properties, count = re.subn(r"gradle-[\d.]+-(?:all|bin)\.zip", "gradle-8.13-bin.zip", properties, count=1)
    if count != 1:
        raise RuntimeError("Gradle wrapper distribution could not be configured.")
    wrapper.write_text(properties, encoding="utf-8")
    gradle_properties = source / "gradle.properties"
    properties = gradle_properties.read_text(encoding="utf-8")
    properties = re.sub(r"-Xmx\d+[kKmMgG]", "-Xmx2200m", properties)
    properties = properties.replace(" --illegal-access=permit", "")
    gradle_properties.write_text(properties, encoding="utf-8")
    if optimized:
        apply_performance(source, tag)
    patch_manifest(android, package, tag)
    patch_activity(android, launcher_cert, optimized)
    patch_packer(source)
    return source


def patch_packer(source):
    abi = {"aarch64": "arm64-v8a", "armv7l": "armeabi-v7a", "x86_64": "x86_64", "i686": "x86"}.get(platform.machine())
    if abi is None:
        raise RuntimeError("This phone's CPU is not supported by the Arc sprite packer.")
    project = source / "tools" / "build.gradle"
    text = project.read_text(encoding="utf-8")
    registration = re.search(r"(?m)^(?:tasks.register\(['\"]pack['\"]\)|task pack)\s*\{", text)
    if not registration:
        raise RuntimeError("The source uses an unsupported sprite packing task.")
    position = text.index("doLast{", registration.end()) + len("doLast{")
    native_block = """
        def launcherNative = new File(rootDir, 'android/libs/ABI/libarc.so')
        def launcherPackNatives = new File(rootDir, 'launcher-pack-natives.jar')
        new java.util.zip.ZipOutputStream(new FileOutputStream(launcherPackNatives)).withCloseable { zip ->
            zip.putNextEntry(new java.util.zip.ZipEntry(new SharedLibraryLoader().mapLibraryName('arc')))
            zip.write(launcherNative.bytes)
            zip.closeEntry()
        }
        new SharedLibraryLoader(launcherPackNatives.absolutePath).load('arc')
""".replace("ABI", abi)
    text = text[:position] + native_block + text[position:]
    text, count = re.subn(r'(mainClass\s*=\s*[\'"]mindustry\.tools\.ImagePacker[\'"])',
        r'\1\n            systemProperty "mindustry.launcher.packNatives", launcherPackNatives.absolutePath', text, count=1)
    if count != 1:
        raise RuntimeError("The source uses an unsupported sprite packer entry point.")
    project.write_text(text, encoding="utf-8")
    packer = source / "tools" / "src" / "mindustry" / "tools" / "ImagePacker.java"
    content = packer.read_text(encoding="utf-8")
    line = "ArcNativesLoader.load();"
    if line not in content:
        raise RuntimeError("The source uses an unsupported Arc sprite packer.")
    content = content.replace(line, 'new SharedLibraryLoader(System.getProperty("mindustry.launcher.packNatives")).load("arc");\n        ' + line, 1)
    packer.write_text(content, encoding="utf-8")


def patch_manifest(android, package, tag):
    path = android / "AndroidManifest.xml"
    ET.register_namespace("android", ANDROID[1:-1])
    document = ET.parse(path)
    manifest = document.getroot()
    manifest.attrib.pop("package", None)
    queries = manifest.find("queries")
    if queries is None:
        queries = ET.SubElement(manifest, "queries")
    ET.SubElement(queries, "package", {ANDROID + "name": LAUNCHER})
    application = manifest.find("application")
    application.set(ANDROID + "allowBackup", "false")
    application.set(ANDROID + "label", f"Mindustry {tag}")
    application.attrib.pop(ANDROID + "fullBackupContent", None)
    activity = next((node for node in application.findall("activity")
        if node.get(ANDROID + "name") == "mindustry.android.AndroidLauncher"), None)
    if activity is None:
        raise RuntimeError(f"{tag}: Android game activity not found.")
    activity.set(ANDROID + "exported", "true")
    activity.set(ANDROID + "label", f"Mindustry {tag}")
    for intent in activity.findall("intent-filter"):
        if any(category.get(ANDROID + "name") == "android.intent.category.LAUNCHER" for category in intent.findall("category")):
            activity.remove(intent)
    launcher_filter = ET.SubElement(activity, "intent-filter")
    ET.SubElement(launcher_filter, "action", {ANDROID + "name": LAUNCHER + ".PLAY"})
    ET.SubElement(launcher_filter, "category", {ANDROID + "name": "android.intent.category.DEFAULT"})
    ET.SubElement(application, "provider", {
        ANDROID + "name": "mindustry.android.LauncherSaveProvider",
        ANDROID + "authorities": package + ".launcherdata", ANDROID + "exported": "true",
        ANDROID + "process": ":launcherdata"
    })
    document.write(path, encoding="utf-8", xml_declaration=True)


def patch_activity(android, launcher_cert, optimized):
    destination = android / "src" / "mindustry" / "android"
    launcher = destination / "AndroidLauncher.java"
    content = launcher.read_text(encoding="utf-8")
    content, count = re.subn(r"\(\(Context\)this\)\.getExternalFilesDir\(null\)\.getAbsolutePath\(\)",
        "LauncherSaveProvider.gameDir(this).getAbsolutePath()", content, count=1)
    if count != 1:
        raise RuntimeError("This tag uses an unsupported Android save-directory layout.")
    if optimized:
        anchor = "        super.onCreate(savedInstanceState);"
        if content.count(anchor) != 1:
            raise RuntimeError("This tag uses a different Android initialization path.")
        content = content.replace(anchor, f"""{anchor}
        try {{
            String version = getPackageManager().getPackageInfo("{LAUNCHER}", 0).versionName;
            if(version != null) System.setProperty("mindustry.launcher.version", version);
        }} catch(android.content.pm.PackageManager.NameNotFoundException ignored) {{
        }}""")
    # This isolated package receives its data from the Launcher. The upstream migration copies
    # Android's entire files directory and would copy the new save directory into itself.
    content = re.sub(r'(?ms)^            if\(!Core\.files\.local\("files_moved"\)\.exists\(\)\)\{.*?^            \}\s*$',
        "", content, count=1)
    if re.search(r"void\s+on(Start|Stop)\s*\(", content):
        raise RuntimeError("This tag uses a different Android lifecycle.")
    final_brace = content.rfind("}")
    content = content[:final_brace] + """
    @Override protected void onStart(){
        LauncherSaveProvider.enter(this);
        super.onStart();
    }

    @Override protected void onStop(){
        try {
            super.onStop();
            if(arc.Core.settings != null) arc.Core.settings.manualSave();
        } finally {
            LauncherSaveProvider.leave();
        }
    }
""" + content[final_brace:]
    launcher.write_text(content, encoding="utf-8")
    provider = Path(__file__).with_name("LauncherSaveProvider.java").read_text(encoding="utf-8")
    (destination / "LauncherSaveProvider.java").write_text(provider.replace("__LAUNCHER_CERTIFICATE__", launcher_cert), encoding="utf-8")


def sign(unsigned, signed, tools, build_env):
    signing = Path(os.environ["MINDUSTRY_SIGNING_DIR"])
    key = signing / "game-signing.p12"
    password_file = signing / "game-signing.password"
    if not password_file.exists():
        writer = os.open(password_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(writer, "w", encoding="utf-8") as file:
            file.write(secrets.token_hex(24))
    env = dict(build_env, LAUNCHER_game_key=password_file.read_text(encoding="utf-8"))
    if not key.exists():
        run([executable("java"), "-m", "java.base/sun.security.tools.keytool.Main",
            "-genkeypair", "-storetype", "PKCS12", "-keystore", key,
            "-storepass:env", "LAUNCHER_game_key", "-keypass:env", "LAUNCHER_game_key", "-alias", "game",
            "-keyalg", "RSA", "-keysize", "3072", "-validity", "10000", "-dname", "CN=Mindustry Launcher Games"], env=env)
    aligned = signed.with_name("aligned.apk")
    run([executable("zipalign"), "-P", "16", "-f", "4", unsigned, aligned])
    signer = [executable("java"), "-jar", tools / "lib" / "apksigner.jar"]
    run(signer + ["sign", "--ks", key, "--ks-key-alias", "game", "--ks-pass", "env:LAUNCHER_game_key",
        "--key-pass", "env:LAUNCHER_game_key", "--out", signed, aligned], env=env)
    run(signer + ["verify", signed], env=build_env)


def main(tag, package, cert, output, optimized="false"):
    if optimized not in ("true", "false"):
        raise ValueError("Invalid optimization selection")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,89}", tag) or tag.endswith("."):
        raise ValueError("Invalid Mindustry release tag")
    if not re.fullmatch(re.escape(LAUNCHER) + r"\.game\.p[0-9a-f]{32}\.b[0-9a-f]{12}", package):
        raise ValueError("Invalid game package")
    if not re.fullmatch(r"[0-9a-f]{64}", cert):
        raise ValueError("Invalid Launcher signing certificate")
    output = Path(output)
    if not output.is_absolute() or not re.fullmatch(r"[0-9a-f]{32}\.apk", output.name):
        raise ValueError("Invalid APK output path")
    ROOT.mkdir(parents=True, exist_ok=True)
    print("[launcher-stage] SDK", flush=True)
    tools, aapt2 = sdk_tools()
    with tempfile.TemporaryDirectory(prefix="build-", dir=ROOT) as stage:
        scratch = Path(stage)
        print("[launcher-stage] SOURCE", flush=True)
        source = build_sources(tag, package, cert, scratch, optimized == "true")
        env = dict(os.environ, ANDROID_HOME=str(SDK), ANDROID_SDK_ROOT=str(SDK),
            GRADLE_USER_HOME=str(ROOT / "gradle"),
            LD_PRELOAD=os.environ["MINDUSTRY_JAVA_SHIM"],
            TERM="dumb")
        env.pop("CI", None)
        print("[launcher-stage] COMPILE", flush=True)
        compile_gradle([executable("java"), "-Dorg.gradle.appname=gradlew", "-cp",
            source / "gradle" / "wrapper" / "gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
            "--no-daemon", "--console=plain", "--max-workers=2",
            "-Dorg.gradle.native=false", "-Dorg.gradle.vfs.watch=false", "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8", "-Pkotlin.compiler.execution.strategy=in-process",
            "-Pandroid.aapt2FromMavenOverride=" + str(aapt2), "-PnoLocalArc",
            "-Pbuildversion=" + tag.lstrip("vV"), ":android:assembleRelease"], source, env)
        candidates = list((source / "android" / "build" / "outputs" / "apk" / "release").glob("*-unsigned.apk"))
        if len(candidates) != 1:
            raise RuntimeError("Could not find the unsigned Android game APK.")
        with zipfile.ZipFile(candidates[0]) as apk:
            names = set(apk.namelist())
            if not ({"assets/sprites/sprites.aatls", "assets/sprites/fallback/sprites.aatls"} <= names):
                raise RuntimeError("The built APK is missing generated Mindustry sprite atlases.")
        signed = scratch / "signed.apk"
        print("[launcher-stage] SIGN", flush=True)
        sign(candidates[0], signed, tools, env)
        signed.replace(output)
        print("APK built on this device.", flush=True)


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    except (ValueError, OSError, RuntimeError, subprocess.CalledProcessError) as error:
        ROOT.mkdir(parents=True, exist_ok=True)
        with (ROOT / "last-build.log").open("a", encoding="utf-8") as log:
            print(error, file=log)
        print(error, file=sys.stderr, flush=True)
        sys.exit(1)
