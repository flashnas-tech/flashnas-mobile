"""Verify prepared iOS native material and stage its notices, without building it."""
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import tempfile

from prepare_tailcat import digest


def checked_file(root, name):
    path = PurePosixPath(name)
    if not name or path.is_absolute() or '..' in path.parts or str(path) != name:
        raise ValueError('Invalid native material path')
    target = root / name
    if any(p.is_symlink() for p in (target, *target.parents)) or not target.is_file():
        raise ValueError('Missing or linked native material')
    return target


def verify(repo):
    root = repo / 'native/prepared/ios-arm64/mobile-native'
    lock = json.loads((repo / 'native/locks/ios-mobile-native-lock.json').read_text())
    # A local rebuild may change the archive digest. Verify every other input,
    # header and notice against the published lock. CI always uses the original lock.
    if os.environ.get('FLASH_IOS_LOCAL_NATIVE_LOCK') == '1':
        if os.environ.get('CI_MOBILE_DELIVERY_FILE') or os.environ.get('FLASH_CLOUD_BUILD_MATERIAL_FILE'):
            raise ValueError('Delivery builds require the pinned native archive')
        local = json.loads(checked_file(repo, 'native/prepared/ios-lock.json').read_text())
        name = 'libflashnas_mobile.a'
        lock['files'][name] = local['files'][name]
        if local != lock:
            raise ValueError('Local native inputs or notices differ from the published lock')
    tc = json.loads((repo / 'native/locks/tailcat-lock.json').read_text())
    st = json.loads((repo / 'native/locks/syncthing-lock.json').read_text())
    expected = dict(schemaVersion=1, target='ios-arm64', minimumOsVersion='16.0', syncAbi=1,
                    tailcatAbi=tc['abi'], archive='libflashnas_mobile.a', goVersion=tc['goVersion'],
                    tailcatCommit=tc['commit'], tailcatVersion=tc['version'],
                    syncthingVersion=st['version'], syncthingSourceSha256=st['assets']['source']['sha256'])
    if any(lock.get(k) != v for k, v in expected.items()):
        raise ValueError('iOS native lock differs from upstream pins')
    adapter = repo / 'platform-sdk/ios-sync'
    # Keep the existing SOURCE.json logical names while reading the new checkout.
    prefix = 'apps/mobile-client/'
    actual_inputs = {prefix + p.relative_to(repo).as_posix() for p in adapter.iterdir()
                     if p.suffix in ('.go', '.h', '.mod', '.sum', '.patch')}
    patch_name = prefix + (adapter / 'syncthing-relay-url.patch').relative_to(repo).as_posix()
    if patch_name not in actual_inputs or actual_inputs != set(lock['adapterInputs']):
        raise ValueError('Native adapter file set differs from lock')
    for name, checksum in lock['adapterInputs'].items():
        if digest(checked_file(repo, name.removeprefix(prefix))) != checksum:
            raise ValueError('Native adapter differs from lock')
    entries = list(root.rglob('*'))
    if any(p.is_symlink() for p in (root, *entries)):
        raise ValueError('Linked native material')
    if {p.relative_to(root).as_posix() for p in entries if p.is_file()} != set(lock['files']):
        raise ValueError('Native material file set differs from lock')
    required = {'libflashnas_mobile.a', 'include/tailcat.h', 'include/flashnas_sync.h',
                'SOURCE.json', 'THIRD_PARTY/tailcat/LICENSE', 'THIRD_PARTY/go/LICENSE',
                'THIRD_PARTY/github.com/syncthing/syncthing/LICENSE',
                'THIRD_PARTY/github.com/syncthing/syncthing/lib/relay/client/dynamic.go'}
    if not required <= set(lock['files']):
        raise ValueError('Missing required native material')
    for name, checksum in lock['files'].items():
        if digest(checked_file(root, name)) != checksum:
            raise ValueError('Native material differs from lock: ' + name)
    source = json.loads((root / 'SOURCE.json').read_text())
    if (any(source.get(k) != v for k, v in expected.items())
            or source.get('modules') != lock['modules']
            or source.get('adapterInputs') != lock['adapterInputs']):
        raise ValueError('Native provenance differs from lock')
    return root, lock


def stage_notices(repo, build_dir, resources):
    root, lock = verify(repo)
    build_dir = build_dir.resolve()
    relative = PurePosixPath(resources)
    if relative.is_absolute() or '..' in relative.parts or not relative.parts:
        raise ValueError('Invalid App resource directory')
    destination = build_dir / resources / 'NativeNotices'
    if any(p.is_symlink() for p in (destination, *destination.parents)):
        raise ValueError('Linked App resource directory')
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.native-notices-', dir=destination.parent) as temp:
        incoming, previous = Path(temp) / 'incoming', Path(temp) / 'previous'
        incoming.mkdir()
        for name, checksum in lock['files'].items():
            if name != 'SOURCE.json' and not name.startswith('THIRD_PARTY/'):
                continue
            target = incoming / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(checked_file(root, name), target)
            if digest(target) != checksum:
                raise ValueError('Native notice changed during staging')
        if destination.exists():
            destination.rename(previous)
        try:
            incoming.rename(destination)
        except BaseException:
            if previous.exists():
                previous.rename(destination)
            raise
    return destination


if __name__ == '__main__':
    verify(Path(__file__).resolve().parents[2])
    print('Verified pinned iOS native material.')
