"""Prepare an explicit set of inputs without replacing another build's files."""
from hashlib import sha256
import json
from pathlib import Path
import shutil

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
STATE = ROOT / ".local-build-profile.json"


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def materialize(profile, source, paths, suffix=""):
    if STATE.is_symlink():
        raise SystemExit("Unexpected build state link")
    old = json.loads(STATE.read_text()) if STATE.exists() else {"profile": profile}
    if old.get("profile", "community") != profile:
        raise SystemExit("This checkout uses a different profile. Use a fresh checkout.")
    jobs = []
    hashes = {}
    for rel in paths:
        src, dst = source / (rel + suffix), ROOT / rel
        if (Path(rel).is_absolute() or ".." in Path(rel).parts or src.resolve(strict=True) != src
                or not dst.is_relative_to(ROOT) or dst.resolve() != dst or dst.is_symlink()):
            raise SystemExit("Unsafe build input path")
        hashes[rel] = digest(src)
        if dst.exists():
            actual = digest(dst)
            if actual == hashes[rel]:
                continue
            if actual != old.get("files", {}).get(rel):
                raise SystemExit(f"Local input differs. Preserve your changes before setup: {rel}")
        jobs.append((src, dst))
    if set(old.get("files", {})) - hashes.keys():
        raise SystemExit("The input set changed. Use a clean checkout.")
    for src, dst in jobs:
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, dst)
    STATE.write_text(json.dumps({"profile": profile, "files": hashes}, indent=2) + "\n")


def setup():
    materialize("community", HERE / "source", json.loads((HERE / "paths.json").read_text()), ".in")
    print("Community inputs OK")


if __name__ == "__main__":
    setup()
