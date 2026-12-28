#!/usr/bin/env python3
"""Local community builds only. Never uploads, publishes or signs release artifacts."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import urllib.request

from setup import setup

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / "native/work"
READY = ROOT / "native/prepared"
PY = ROOT / ".venv/bin/python"
LOCKS = ROOT / "native/locks"
TC = json.loads((LOCKS / "tailcat-lock.json").read_text())
ST = json.loads((LOCKS / "syncthing-lock.json").read_text())


def run(*args, cwd=ROOT):
    subprocess.run([str(arg) for arg in args], cwd=cwd, check=True)


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def inputs(offline):
    tailcat = WORK / "tailcat-upstream"
    source = WORK / "syncthing-source.tar.gz"
    if not (tailcat / ".git").is_dir():
        if offline:
            raise SystemExit("Fetch Tailcat once before using --offline")
        with tempfile.TemporaryDirectory(dir=WORK) as tmp:
            run("git", "-C", tmp, "init", "--quiet")
            run("git", "-C", tmp, "-c", "credential.helper=", "fetch", "--no-tags",
                "--depth=1", TC["repository"] + ".git", TC["commit"])
            run("git", "-C", tmp, "checkout", "--quiet", "--detach", TC["commit"])
            Path(tmp).rename(tailcat)
    spec = ST["assets"]["source"]
    if not source.exists():
        if offline:
            raise SystemExit("Fetch Syncthing once before using --offline")
        with tempfile.TemporaryDirectory(dir=WORK) as tmp:
            archive = Path(tmp) / "source"
            with urllib.request.urlopen(spec["url"], timeout=120) as response, archive.open("xb") as out:
                shutil.copyfileobj(response, out)
            if sha(archive) != spec["sha256"]:
                raise SystemExit("Unexpected Syncthing archive")
            archive.rename(source)
    if source.stat().st_size != spec["bytes"] or sha(source) != spec["sha256"]:
        raise SystemExit("Syncthing source verification failed")
    return tailcat, source


def android(tailcat, archive, *, syncthing_go="go"):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        raise SystemExit("Set ANDROID_HOME first")
    ndk = Path(sdk).resolve() / "ndk" / TC["androidToolchain"]["ndkVersion"]
    dest = READY / "android-arm64"
    if not (dest / "tailcat").exists():
        run(PY, "tools/native/prepare_tailcat.py", "--source", tailcat, "--android-ndk", ndk)
    sync = dest / "syncthing"
    if not sync.exists():
        os.environ["FLASH_SYNC_SOURCE_ARCHIVE"] = str(archive)
        run(PY, "tools/native/build_syncthing_android.py", "--ndk", ndk,
            "--go", syncthing_go, "--output", sync)
    report = json.loads((sync / "build.json").read_text())
    binary = sync / "libflashnas_syncthing.so"
    if (report["target"] != "android-arm64" or report["version"] != ST["version"]
            or sha(binary) != report["binarySha256"] or sha(archive) != report["sourceSha256"]):
        raise SystemExit("Syncthing input changed. Rebuild in a clean checkout.")
    jni = dest / "jni/arm64-v8a"
    assets = dest / "assets/third-party/syncthing"
    jni.mkdir(parents=True, exist_ok=True)
    assets.mkdir(parents=True, exist_ok=True)
    shutil.copy2(binary, jni / binary.name)
    for file in ("LICENSE", "build.json"):
        shutil.copy2(sync / file, assets / file)
    (assets / "SOURCE.txt").write_text(
        f"Syncthing {ST['version']}\nMPL-2.0\nCorresponding source: {ST['assets']['source']['url']}\n"
        f"SHA-256: {report['sourceSha256']}\n")
    os.environ.update(FLASH_SYNC_JNI_DIR=str(jni.parent), FLASH_SYNC_ASSETS_DIR=str(assets.parents[1]))


def ios(tailcat, archive):
    target = READY / "ios-arm64/mobile-native"
    if not target.exists():
        run(PY, "tools/native/prepare_ios_mobile_native.py", "--tailcat-source", tailcat,
            "--syncthing-source", archive, "--output", target,
            "--candidate-lock", READY / "ios-lock.json")
    run(PY, "tools/native/ios_mobile_native.py")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("target", choices=["android", "ios", "both"])
    parser.add_argument("--offline", action="store_true", help="require preloaded source and dependency caches")
    args = parser.parse_args()
    if (platform.system(), platform.machine()) != ("Darwin", "arm64") or sys.version_info < (3, 12):
        parser.error("Use Python 3.12+ on Apple Silicon macOS")
    setup()
    for key in list(os.environ):
        if key.startswith(("MINI_", "FLASH_SYNC_")) or key in ("GOROOT", "GOWORK"):
            os.environ.pop(key)
    os.environ.update(GOTOOLCHAIN=TC["goVersion"], GIT_TERMINAL_PROMPT="0", GOWORK="off",
                      MINI_PYTHON=str(PY), MINI_BUILD_MODE="debug", PYTHONDONTWRITEBYTECODE="1",
                      YARN_DISABLE_SELF_UPDATE_CHECK="1")
    if not PY.exists():
        run(sys.executable, "-m", "venv", ".venv")
    WORK.mkdir(parents=True, exist_ok=True)
    READY.mkdir(parents=True, exist_ok=True)
    gradle = ["--no-daemon", "--no-configuration-cache", "--console=plain", "--max-workers=4"]
    yarn = ["install", "--frozen-lockfile", "--non-interactive", "--ignore-scripts"]
    if args.offline:
        os.environ.update(GOPROXY="off", YARN_OFFLINE="true", NPM_CONFIG_OFFLINE="true")
        yarn.append("--offline")
        gradle.append("--offline")
    run("yarn", *yarn, cwd=ROOT / "miniapps")
    native = inputs(args.offline)
    tasks = []
    if args.target in ("android", "both"):
        android(*native)
        tasks.append(":androidApp:assembleDebug")
    if args.target in ("ios", "both"):
        ios(*native)
        tasks.append(":shared:linkDebugFrameworkIosArm64")
    run(ROOT / "gradlew", *tasks, *gradle)
    if args.target in ("ios", "both"):
        run("xcodebuild", "-project", "iosApp/MobileClientTestHost.xcodeproj",
            "-scheme", "MobileClientTestHost", "-configuration", "Debug", "-sdk", "iphoneos",
            "-destination", "generic/platform=iOS", "-derivedDataPath", ROOT / "build/apple",
            "ARCHS=arm64", "CODE_SIGNING_ALLOWED=NO", "-jobs", 4, "-disableAutomaticPackageResolution",
            "-skipPackageUpdates", "-disablePackageRepositoryCache", "IPHONEOS_DEPLOYMENT_TARGET=16.0",
            "SWIFT_COMPILATION_MODE=singlefile", "SWIFT_COMPILATION_THREADS=3",
            "COMPILER_INDEX_STORE_ENABLE=NO",
            "FRAMEWORK_SEARCH_PATHS=" + str(ROOT / "shared/build/bin/iosArm64/debugFramework"),
            "build")
    print("Community", args.target, "OK")


if __name__ == "__main__":
    main()
