#!/usr/bin/env python3
"""Package verified embedded mini-app resources for iOS; never include signing keys."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

root = Path(__file__).resolve().parents[2]


def stage(source, version_file):
    if not __debug__:
        raise ValueError('Mini-app verification requires Python assertions')
    build_dir = Path(os.environ['TARGET_BUILD_DIR']).resolve()
    installed = build_dir / os.environ['UNLOCALIZED_RESOURCES_FOLDER_PATH'] / 'MiniApps'
    if installed.is_symlink() or not installed.resolve().is_relative_to(build_dir) or installed.resolve() == build_dir:
        raise ValueError('MiniApps output must be inside the target build directory')
    if source.is_relative_to(installed.resolve()) or installed.resolve().is_relative_to(source):
        raise ValueError('Frozen mini-app source must be outside the generated MiniApps output')
    versions = json.loads(version_file.read_text(encoding='utf-8'))
    delivery = json.loads((root / 'miniapps/delivery.json').read_text(encoding='utf-8'))['miniApps']
    active_ids = delivery['ids']
    if (set(delivery) != {'ids', 'sharedId'} or delivery['sharedId'] != 'shared-ui'
            or not isinstance(active_ids, list) or not active_ids or delivery['sharedId'] in active_ids
            or len(active_ids) != len(set(active_ids)) or set(active_ids) != set(versions['apps'])):
        raise ValueError('Invalid default mini-app delivery manifest')
    if {p.parent.name for p in source.glob('*/latest.json')} != set(active_ids):
        raise ValueError('Embedded mini-app set differs from active delivery manifest')

    icon_mapping = json.loads((root / 'resources/icons/mapping.json').read_text())
    platform_symbols = {}
    with tempfile.TemporaryDirectory(prefix='ios-mini-verify-') as temp:
        temp = Path(temp)
        destination = temp / 'verified'
        destination.mkdir()
        copied = set()
        for app_id in active_ids:
            envelope = json.loads((source/app_id/'latest.json').read_text())
            payload = envelope['payload'].encode()
            release=json.loads(payload)
            assert release['bridge']==1 and not release.get('preview',False)
            if release.get('delivery') != {
                    'brandId': 'flashnas', 'productId': 'flashnas', 'target': 'any',
                    'buildMode': os.environ.get('MINI_BUILD_MODE', 'debug')}:
                raise ValueError('Unexpected mini-app delivery identity')
            assert release['app']['id']==app_id and release['ui']['id']=='shared-ui'
            assert release['app']['version']==versions['apps'][app_id]['version'], 'Stale mini bundle: run yarn build:embedded in miniapps'
            expected_ui_version = versions['apps'][app_id].get('uiVersion', versions['version'])
            assert release['ui']['version'] == expected_ui_version, 'Stale shared UI bundle: ' + app_id
            for bundle in [release['ui'],release['app']]:
                bundle_id,version=bundle['id'],bundle['version']
                if (bundle_id,version) in copied: continue
                copied.add((bundle_id,version))
                assert len(bundle['files'])<=128 and sum(f['size'] for f in bundle['files'])<=12_582_912
                with zipfile.ZipFile(source/bundle_id/version/'bundle.zip') as archive:
                    expected={f['path'] for f in bundle['files']}
                    assert len(expected)==len(bundle['files'])
                    assert {n for n in archive.namelist() if not n.endswith('/')}==expected
                    for entry in bundle['files']:
                        path=Path(entry['path'])
                        assert not path.is_absolute() and all(p not in ('.','..') for p in path.parts)
                        if bundle_id == 'shared-ui' and path.parts[0] == 'icons':
                            assert len(path.parts) == 2 and path.suffix == '.svg'
                            symbol = icon_mapping[path.stem][0]
                            assert isinstance(symbol,str) and 0 < len(symbol) <= 128
                            platform_symbols['/shared/' + entry['path']] = symbol
                        info=archive.getinfo(entry['path'])
                        assert info.file_size==entry['size'] and 0<info.file_size<=4_194_304
                        data=archive.read(info)
                        assert hashlib.sha256(data).hexdigest()==entry['sha256']
                        output=destination/bundle_id/version/path
                        output.parent.mkdir(parents=True,exist_ok=True)
                        output.write_bytes(data)
            (destination/app_id).mkdir(exist_ok=True)
            shutil.copyfile(source/app_id/'latest.json',destination/app_id/'latest.json')
        assert platform_symbols, 'Missing iOS semantic icon mappings'
        (destination/'platform-symbols.json').write_text(json.dumps(platform_symbols,sort_keys=True))
        # Only publish a fully verified closure. The old generated tree is untouched on
        # verification failure; successful incremental builds cannot retain old versions.
        installed.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='.mini-apps-', dir=installed.parent) as staging:
            incoming = Path(staging) / 'incoming'
            previous = Path(staging) / 'previous'
            shutil.copytree(destination, incoming)
            if installed.exists():
                installed.rename(previous)
            try:
                incoming.rename(installed)
            except BaseException:
                if previous.exists():
                    previous.rename(installed)
                raise
    print(f'Verified and embedded {len(active_ids)} mini-apps and shared UI.')


def main():
    source = os.environ.get('MINI_IOS_SOURCE')
    versions = os.environ.get('MINI_IOS_VERSION_FILE')
    if bool(source) != bool(versions):
        raise ValueError('Provide both the frozen mini-app directory and version file')
    if source:
        stage(Path(source).resolve(), Path(versions).resolve())
        return
    if os.environ.get('CI_MOBILE_DELIVERY_FILE'):
        raise ValueError('CI requires a frozen mini-app directory and version file')
    pages = root / 'miniapps'
    # Build the current checkout into an isolated directory. Never pick up old dist files.
    with tempfile.TemporaryDirectory(prefix='flashnas-ios-pages-') as tmp:
        work = Path(tmp).resolve()
        frozen = work / 'embedded-version.json'
        shutil.copyfile(pages / frozen.name, frozen)
        subprocess.run(['yarn', 'build:embedded', '--output', str(work)], cwd=pages, check=True)
        stage(work / 'mini-apps', frozen)


if __name__ == '__main__':
    main()
