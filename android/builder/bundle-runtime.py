"""Package a Bionic JDK, Python, and Android build tools for the Launcher APK."""

import argparse
import concurrent.futures
import gzip
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import posixpath
import re
import subprocess
import tarfile
import urllib.request
import zipfile


REPOSITORY = "https://packages.termux.dev/apt/termux-main/"
ABIS = {"arm64-v8a": "aarch64", "x86_64": "x86_64"}
PACKAGES = ("openjdk-17", "python", "aapt2", "aapt", "ca-certificates", "libandroid-execinfo")
PREFIX = "data/data/com.termux/files/usr/"
JDK = "lib/jvm/java-17-openjdk/"
NATIVE_BIN = {"bin/python3.14", "bin/aapt2", "bin/aapt", "bin/zipalign"}
JDK_PROGRAMS = {"bin/java", "bin/javac", "bin/jlink", "bin/jmod", "bin/jar", "bin/keytool", "lib/jspawnhelper"}
SPAWN_SOURCE = "https://raw.githubusercontent.com/termux/termux-packages/18e1ade601f424b7b2690607c50f5ca1fc6de0de/packages/libandroid-spawn/"


def fetch(address):
    request = urllib.request.Request(address, headers={"User-Agent": "Mindustry-Launcher-Toolchain/1"})
    with urllib.request.urlopen(request, timeout=100) as download:
        return download.read()


def index(arch):
    text = gzip.decompress(fetch(REPOSITORY + f"dists/stable/main/binary-{arch}/Packages.gz")).decode()
    packages = {}
    for stanza in text.split("\n\n"):
        fields = dict(line.split(": ", 1) for line in stanza.splitlines() if re.match(r"^[\w-]+: ", line))
        if "Package" in fields and fields.get("Architecture") in (arch, "all"):
            packages[fields["Package"]] = fields
    return packages


def resolve(packages):
    selected = {}
    pending = list(PACKAGES)
    while pending:
        name = pending.pop(0)
        if name in selected:
            continue
        package = packages[name]
        selected[name] = package
        for dependency in package.get("Depends", "").split(","):
            candidates = re.findall(r"(?:^|\|)\s*([a-z0-9+.-]+)", dependency)
            for candidate in candidates:
                if candidate in packages:
                    pending.append(candidate)
                    break
    return selected


def cached_deb(package, cache):
    address = REPOSITORY + package["Filename"]
    target = cache / package["SHA256"] / Path(package["Filename"]).name
    if target.exists() and hashlib.file_digest(target.open("rb"), "sha256").hexdigest() == package["SHA256"]:
        return target
    data = fetch(address)
    if hashlib.sha256(data).hexdigest() != package["SHA256"]:
        raise RuntimeError(f"Package checksum mismatch for {address}")
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(data)
    return target


def data_tar(package):
    with package.open("rb") as archive:
        if archive.read(8) != b"!<arch>\n":
            raise ValueError(f"Invalid archive {package.name}")
        while header := archive.read(60):
            name = header[:16].decode().strip().rstrip("/")
            size = int(header[48:58])
            if name.startswith("data.tar"):
                return tarfile.open(fileobj=io.BytesIO(archive.read(size)), mode="r:*")
            archive.seek(size + (size % 2), 1)
    raise ValueError(f"Missing data archive in {package.name}")


def selected_path(path):
    if path.startswith(JDK):
        part = path.removeprefix(JDK)
        return part in JDK_PROGRAMS or part == "release" or part.startswith(("lib/", "conf/", "legal/")) and not part.endswith(".a")
    if path.startswith("lib/python3.14/"):
        part = path.removeprefix("lib/python3.14/")
        return not any(s in part.split("/") for s in ("__pycache__", "test", "tests", "idlelib", "tkinter", "site-packages"))
    if path.startswith("lib/") and "/" not in path[4:]:
        return re.search(r"\.so(?:\.[\w.-]+)?$", path) is not None
    return path in NATIVE_BIN or path in {"etc/tls/cert.pem", "etc/tls/cacert.pem", "etc/tls/certs/java/cacerts"} \
        or (path.startswith("etc/") and path.endswith((".ttf", "cacerts")))


def native_name(path):
    return "libml_" + hashlib.sha256(path.encode()).hexdigest()[:14] + ".so"


def build_support(abi, out, cache, llvm):
    arch = ABIS[abi]
    target = out / "lib" / abi
    triple = f"{arch}-linux-android"
    headers = cache / "headers" / arch
    if not (headers / "dlfcn.h").is_file():
        sdk = cached_deb(index(arch)["ndk-sysroot"], cache)
        with data_tar(sdk) as payload:
            for item in payload:
                path = item.name.removeprefix("./")
                if not path.startswith(PREFIX + "include/") or not item.isfile():
                    continue
                relative = path.removeprefix(PREFIX + "include/")
                if ".." in PurePosixPath(relative).parts:
                    raise ValueError("Unsafe NDK header path")
                destination = headers / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes(payload.extractfile(item).read())
    sources = cache / "libandroid-spawn"
    sources.mkdir(parents=True, exist_ok=True)
    for name in ("posix_spawn.cpp", "posix_spawn.h", "LICENSE"):
        file = sources / name
        if not file.is_file():
            file.write_bytes(fetch(SPAWN_SOURCE + name))
    output = cache / "support" / abi
    output.mkdir(parents=True, exist_ok=True)
    programs = (
        (Path(__file__).with_name("java-home.c"), "libml_java_home.so", "libml_java_home.so"),
        (sources / "posix_spawn.cpp", native_name("lib/libandroid-spawn.so"), "libandroid-spawn.so"),
    )
    for source, library, soname in programs:
        compiled = output / (source.stem + ".o")
        compiler = "clang++" if source.suffix == ".cpp" else "clang"
        if source.suffix == ".cpp":
            extra = ["-fno-exceptions", "-fno-rtti"]
        else:
            extra = []
        binary = llvm / (compiler + (".exe" if (llvm / "clang.exe").exists() else ""))
        subprocess.run([binary, f"--target={triple}28", "-fPIC", "-O2", *extra,
            "-isystem", headers / triple, "-isystem", headers, "-c", source, "-o", compiled], check=True)
        linker = llvm / ("lld.exe" if (llvm / "lld.exe").exists() else "lld")
        subprocess.run([linker, "-flavor", "gnu", "-shared", "-z", "max-page-size=16384", "-soname", soname,
            "--hash-style=gnu", "-o", target / library, compiled], check=True)


def bundle(abi, out, cache):
    arch = ABIS[abi]
    packages = resolve(index(arch))
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        files = list(pool.map(lambda p: cached_deb(p, cache), packages.values()))
    target = out / "lib" / abi
    target.mkdir(parents=True, exist_ok=True)
    assets = out / "assets" / "toolchain"
    assets.mkdir(parents=True, exist_ok=True)
    records = {}
    with zipfile.ZipFile(assets / f"{abi}.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=4) as archive:
        for (package, metadata), deb in zip(packages.items(), files, strict=True):
            with data_tar(deb) as payload:
                for item in payload:
                    path = item.name.removeprefix("./")
                    if not path.startswith(PREFIX):
                        continue
                    path = path.removeprefix(PREFIX)
                    if path.startswith(("share/doc/", "share/licenses/")) and item.isfile() and \
                            PurePosixPath(path).name.lower().startswith(("license", "copyright", "copying")):
                        archive.writestr("notices/" + path, payload.extractfile(item).read())
                    if not selected_path(path) or path in records:
                        continue
                    if item.issym() or item.islnk():
                        link = item.linkname
                        if link.startswith("/" + PREFIX):
                            link = link.removeprefix("/" + PREFIX)
                        elif item.issym():
                            link = posixpath.normpath(posixpath.join(posixpath.dirname(path), link))
                        else:
                            link = link.removeprefix("./").removeprefix(PREFIX)
                        if link and not link.startswith(("/", "../")):
                            records[path] = {"link": link}
                    if not item.isfile():
                        continue
                    data = payload.extractfile(item).read()
                    if data.startswith(b"\x7fELF"):
                        # Android extracts lib*.so into its read-only native library directory at installation.
                        name = native_name(path)
                        (target / name).write_bytes(data)
                        records[path] = {"native": name}
                    else:
                        archive.writestr("files/" + path, data)
                        records[path] = {"asset": True}
        if "lib/libandroid-execinfo.so" in records:
            records.setdefault("lib/libexecinfo.so", {"link": "lib/libandroid-execinfo.so"})
        archive.writestr("tree.json", json.dumps(records, sort_keys=True, separators=(",", ":")))
        archive.writestr("notices/libandroid-spawn-source.txt", SPAWN_SOURCE + "posix_spawn.cpp\n" + SPAWN_SOURCE + "LICENSE\n")
        archive.writestr("notices/packages.json", json.dumps({name: {"version": package["Version"],
            "archive": REPOSITORY + package["Filename"], "sha256": package["SHA256"],
            "source_recipe": f"https://github.com/termux/termux-packages/tree/master/packages/{name}"}
            for name, package in packages.items()}, sort_keys=True, indent=2))
    for required in (*(JDK + tool for tool in JDK_PROGRAMS), JDK + "lib/modules", JDK + "lib/server/libjvm.so", *NATIVE_BIN):
        if required not in records:
            raise RuntimeError(f"The Android toolchain is missing {required} for {abi}")
    print(f"{abi}: {len(records)} files, {len(packages)} packages", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--llvm", type=Path, required=True, help="directory containing clang, clang++ and lld")
    parser.add_argument("--abi", choices=ABIS, action="append")
    parser.add_argument("--support-only", action="store_true", help="rebuild support libraries for an existing bundle")
    options = parser.parse_args()
    for abi in options.abi or ABIS:
        if not options.support_only:
            bundle(abi, options.out, options.cache)
        build_support(abi, options.out, options.cache, options.llvm)
