#!/usr/bin/env python3
"""Materialize missing project files from the one FlashNAS source tree."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def prepare(root=ROOT):
    root = root.resolve()
    client = root / "client"
    manifest = client / "paths.json"
    if manifest.resolve() != manifest or not manifest.is_file():
        raise SystemExit("Missing or linked client manifest")
    paths = json.loads(manifest.read_text(encoding="utf-8"))
    if not isinstance(paths, list) or not paths or not all(isinstance(p, str) for p in paths):
        raise SystemExit("Expected a nonempty list of client input paths")
    if len(set(paths)) != len(paths):
        raise SystemExit("Duplicate client input")

    # Validate the entire set before creating anything, including the parent directories.
    missing = []
    conflicts = []
    for name in paths:
        path = Path(name)
        if (not path.parts or path.is_absolute() or ".." in path.parts or path.as_posix() != name
                or path.parts[0] not in {"androidApp", "iosApp", "resources", "shared", "tools"}):
            raise SystemExit(f"Invalid client input path: {name}")
        source = client / "source" / path
        target = root / path
        if source.resolve() != source or not source.is_file():
            raise SystemExit(f"Missing or linked client source: {name}")
        if target.resolve() != target or any(p.exists() and not p.is_dir() for p in target.parents):
            raise SystemExit(f"Invalid or linked project path: {name}")
        data = source.read_bytes()
        if not target.exists():
            missing.append((target, data))
        elif not target.is_file() or target.read_bytes() != data:
            conflicts.append(name)
    if conflicts:
        raise SystemExit("Preserve local edits and use a clean checkout. Different project files:\n"
                         + "\n".join(conflicts))
    for target, data in missing:
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open("xb") as output:
            output.write(data)
    print(f"FlashNAS client inputs verified: {len(paths)}, created: {len(missing)}")


if __name__ == "__main__":
    prepare()
