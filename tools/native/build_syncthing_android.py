#!/usr/bin/env python3
"""Build the pinned upstream engine as an APK-installed Android PIE library.

Run with .venv/bin/python. Does not edit product delivery or publish a release.
The source archive includes vendored Go modules and MPL/third-party notices.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request


def stage_source(source, archive, cached=None):
    """Check the exact upstream bytes before extracting either an archived or a downloaded input."""
    digest = hashlib.sha256()
    size = 0
    stream = Path(cached).open("rb") if cached else urllib.request.urlopen(source["url"], timeout=120)
    with stream as incoming, archive.open("xb") as output:
        while chunk := incoming.read(1024 * 1024):
            size += len(chunk)
            if size > source["bytes"]:
                raise RuntimeError("Pinned Syncthing source size mismatch")
            digest.update(chunk)
            output.write(chunk)
    if size != source["bytes"] or digest.hexdigest() != source["sha256"]:
        raise RuntimeError("Pinned Syncthing source digest mismatch")


def main():
    repo = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser()
    parser.add_argument("--ndk", type=Path, required=True)
    parser.add_argument("--go", default="go")
    parser.add_argument("--arch", choices=["arm64", "x64"], default="arm64")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    lock = json.loads((repo / "native/locks/syncthing-lock.json").read_text())
    source = lock["assets"]["source"]
    prebuilt = {"darwin": "darwin-x86_64", "linux": "linux-x86_64", "win32": "windows-x86_64"}[__import__("sys").platform]
    triple = "aarch64-linux-android" if args.arch == "arm64" else "x86_64-linux-android"
    cc = args.ndk / "toolchains/llvm/prebuilt" / prebuilt / "bin" / f"{triple}26-clang"
    if os.name == "nt":
        cc = cc.with_suffix(".cmd")
    if not cc.is_file():
        raise RuntimeError(f"NDK compiler missing: {cc}")
    grounds = repo / "native/work"
    grounds.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="syncthing-build-", dir=grounds) as work:
        work = Path(work)
        archive = work / "source.tar.gz"
        stage_source(source, archive, os.environ.get("FLASH_SYNC_SOURCE_ARCHIVE"))
        with tarfile.open(archive) as incoming:
            incoming.extractall(work / "source", filter="data")
        tree = work / "source/syncthing"
        env = os.environ | {"CGO_ENABLED": "1", "GOFLAGS": "-mod=vendor", "SOURCE_DATE_EPOCH": "0", "BUILD_USER": "flashnas", "BUILD_HOST": "ci",
            "EXTRA_LDFLAGS": "-checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384"}
        subprocess.run([args.go, "run", "build.go", "-goos", "android", "-goarch",
            "arm64" if args.arch == "arm64" else "amd64", "-cc", str(cc),
            "-version", "v" + lock["version"], "-no-upgrade", "build"], cwd=tree, env=env, check=True)
        binary = tree / "syncthing"
        # Keep the source+license association beside the executable for CI packaging.
        args.output.mkdir(parents=True, exist_ok=True)
        destination = args.output / "libflashnas_syncthing.so"
        shutil.copy2(binary, destination)
        shutil.copy2(tree / "LICENSE", args.output / "LICENSE")
        shutil.copy2(archive, args.output / "syncthing-source.tar.gz")
        (args.output / "build.json").write_text(json.dumps({
            "componentId": "syncthing", "version": lock["version"], "target": "android-" + args.arch,
            "sourceSha256": source["sha256"], "sourceUrl": source["url"],
            "binarySha256": hashlib.sha256(destination.read_bytes()).hexdigest(),
            "ndk": (args.ndk / "source.properties").read_text(),
            "go": subprocess.check_output([args.go, "version"], text=True).strip(),
            "license": lock["license"], "pageSize": 16384,
        }, indent=2) + "\n")
        print(destination)


if __name__ == "__main__":
    main()
