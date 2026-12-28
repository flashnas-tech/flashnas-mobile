#!/usr/bin/env python3
"""Build an unsigned Android ARM64 APK using the release client sources."""
import argparse
import json
import os
from pathlib import Path
import platform
import sys
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path[:0] = [str(ROOT / "community"), str(ROOT / "tools")]
from build import PY, READY, TC, WORK, android, inputs, run
from setup import STATE, materialize
from product_version import native_build_number


def prepare_sources():
    # Only Android and shared inputs vary here. Leave iOS and test templates alone.
    paths = json.loads((ROOT / "community/paths.json").read_text())
    android_paths = [p for p in paths if p.startswith((
        "androidApp/", "resources/", "shared/src/androidMain/", "shared/src/commonMain/",
    )) or p == "shared/build.gradle.kts"]
    if not STATE.exists() and any((ROOT / p).exists() for p in paths):
        raise SystemExit("Local inputs already exist. Use a fresh checkout.")
    materialize("android-release", HERE / "source", android_paths)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="use previously populated dependency caches")
    parser.add_argument("--prepare-only", action="store_true", help="prepare just the local source files")
    args = parser.parse_args()
    if args.prepare_only:
        prepare_sources()
        return
    if (platform.system(), platform.machine()) != ("Darwin", "arm64") or sys.version_info < (3, 12):
        parser.error("Use Python 3.12+ on Apple Silicon macOS")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        parser.error("Set ANDROID_HOME to your Android SDK directory")
    prepare_sources()
    version = json.loads((ROOT / "resources/versions.json").read_text())["android-arm64"]
    code = native_build_number(version, "android")
    for key in list(os.environ):
        if key.startswith(("MINI_", "FLASH_SYNC_", "FLASH_CLOUD_", "CI_ANDROID_", "ORG_GRADLE_PROJECT_")) or key in (
                "GOROOT", "GOWORK", "CI_MOBILE_DELIVERY_FILE"):
            os.environ.pop(key)
    os.environ.update(GOTOOLCHAIN=TC["goVersion"], GOWORK="off", GIT_TERMINAL_PROMPT="0",
                      MINI_PYTHON=str(PY), MINI_BUILD_MODE="release", PYTHONDONTWRITEBYTECODE="1",
                      YARN_DISABLE_SELF_UPDATE_CHECK="1")
    if not PY.exists():
        run(sys.executable, "-m", "venv", "--without-pip", ".venv")
    yarn = ["install", "--frozen-lockfile", "--ignore-scripts", "--non-interactive"]
    gradle = ["--no-daemon", "--no-configuration-cache", "--console=plain", "--max-workers=4",
              "-PciSignedRelease=false", "-PminiAppEmbed=true", "--init-script", str(HERE / "arm64-source.gradle"),
              f"-PappVersionName={version}", f"-PappVersionCode={code}"]
    if args.offline:
        os.environ.update(GOPROXY="off", YARN_OFFLINE="true", NPM_CONFIG_OFFLINE="true")
        yarn.append("--offline")
        gradle.append("--offline")
    run("yarn", *yarn, cwd=ROOT / "miniapps")
    WORK.mkdir(parents=True, exist_ok=True)
    android(*inputs(args.offline), syncthing_go=HERE / "go_syncthing.sh")
    arm64 = READY / "android-arm64"
    notice = arm64 / "assets/third-party/syncthing/SOURCE.txt"
    with notice.open("a", encoding="utf-8") as output:
        output.write("Unmodified upstream source; built for Android.\n")

    identity = dict(applicationId="android-client", brandId="flashnas", buildMode="release",
                    buildNumber=code, nativeApplicationId="tech.flashnas.client", productId="flashnas",
                    schemaVersion=1, target="android-arm64", version=version)
    descriptor = arm64 / "identity/ci-delivery-identity.json"
    descriptor.parent.mkdir(parents=True, exist_ok=True)
    descriptor.write_text(json.dumps(identity, sort_keys=True, separators=(",", ":")) + "\n")
    os.environ["CI_MOBILE_DELIVERY_FILE"] = str(descriptor)
    run(ROOT / "gradlew", ":androidApp:assembleRelease", *gradle)
    apk = ROOT / "androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk"
    with zipfile.ZipFile(apk) as app:
        abis = {path.split("/")[1] for path in app.namelist() if path.startswith("lib/")}
        if abis != {"arm64-v8a"} or json.loads(app.read("assets/ci-delivery-identity.json")) != identity:
            raise ValueError("Unexpected output ABI or application identity")
        for library in ("libflashnas_syncthing.so", "libflashnas_tailcat_jni.so", "libtailcat.so"):
            app.getinfo("lib/arm64-v8a/" + library)
    print("Unsigned local build", version, code, apk)


if __name__ == "__main__":
    main()
