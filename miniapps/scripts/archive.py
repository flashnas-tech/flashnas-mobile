#!/usr/bin/env python3
"""Write a deterministic mini-app ZIP and report the exact packaged inventory."""
import hashlib
import json
import stat
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
from miniapp_validation import safe_path


def is_link(path):
    return path.is_symlink() or (hasattr(path, 'is_junction') and path.is_junction())


def archive_directory(source, destination):
    if is_link(source) or not source.is_dir():
        raise ValueError('Expected a real mini-app directory')
    files = []
    for path in sorted(source.rglob('*')):
        if is_link(path):
            raise ValueError('Symlink in mini-app input')
        if path.is_dir():
            continue
        if not path.is_file():
            raise ValueError('Nonregular mini-app input')
        files.append((safe_path(path.relative_to(source).as_posix()), path))
    if not files:
        raise ValueError('Empty mini-app input')
    inventory = []
    with zipfile.ZipFile(destination, 'x') as archive:
        for name, path in files:
            data = path.read_bytes()
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (stat.S_IFREG | (0o755 if path.stat().st_mode & 0o111 else 0o644)) << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)
            inventory.append(dict(path=name, size=len(data), sha256=hashlib.sha256(data).hexdigest()))
    with zipfile.ZipFile(destination) as archive:
        for entry in inventory:
            data = archive.read(entry['path'])  # also verifies the stored CRC
            if len(data) != entry['size'] or hashlib.sha256(data).hexdigest() != entry['sha256']:
                raise ValueError('Mini-app ZIP differs from inventory')
    return inventory


if __name__ == '__main__':
    if len(sys.argv) != 3:
        raise SystemExit('usage: archive.py SOURCE DESTINATION')
    print(json.dumps(archive_directory(Path(sys.argv[1]), Path(sys.argv[2]))))
