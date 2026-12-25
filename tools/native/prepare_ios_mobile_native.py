#!/usr/bin/env python3
"""Explicit preparation of one iOS Go runtime for Tailcat and Syncthing.

Source archives must be supplied explicitly; Go may fetch pinned dependencies.
No replacement of existing artifacts. --candidate-lock creates a
new reviewable lock instead of consuming the production lock; it does not edit
the production lock or register the output for packaging.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile

from prepare_tailcat import digest, json_stream, notices, run


def adapter_inputs(repo):
    source = repo / 'platform-sdk/ios-sync'
    # SOURCE.json contains the logical names from the original locked input set.
    return {'apps/mobile-client/' + path.relative_to(repo).as_posix(): digest(path)
            for path in sorted(source.iterdir()) if path.suffix in ('.go', '.h', '.mod', '.sum', '.patch')}


def module_graph(source, env):
    return [{'path': item['Path'], 'version': item.get('Version', ''),
             'sum': item.get('Sum', ''), 'goModSum': item.get('GoModSum', '')}
            for item in json_stream(run(['go', 'list', '-mod=readonly', '-m', '-json', 'all'], source, env))]


def prepare(repo, tailcat, syncthing_archive, output, candidate=None):
    repo, tailcat, output = repo.resolve(), tailcat.resolve(), output.absolute()
    tc = json.loads((repo / 'native/locks/tailcat-lock.json').read_text())
    st = json.loads((repo / 'native/locks/syncthing-lock.json').read_text())
    if output.exists() or output.is_symlink():
        raise ValueError('Output already exists; never replace prepared material')
    if any(path.is_symlink() for path in output.parents):
        raise ValueError('Linked output path is not allowed')
    if candidate is not None and (candidate.exists() or candidate.is_symlink()):
        raise ValueError('Candidate lock already exists')
    if candidate is not None and any(path.is_symlink() for path in candidate.absolute().parents):
        raise ValueError('Linked candidate path is not allowed')
    if run(['git', 'rev-parse', 'HEAD'], tailcat) != tc['commit']:
        raise ValueError('Tailcat commit differs from lock')
    if run(['git', 'status', '--porcelain', '--untracked-files=no'], tailcat):
        raise ValueError('Tracked Tailcat sources were modified')
    if digest(syncthing_archive) != st['assets']['source']['sha256']:
        raise ValueError('Syncthing source differs from lock')
    lock_path = repo / 'native/locks/ios-mobile-native-lock.json'
    expected = None if candidate else json.loads(lock_path.read_text())
    inputs = adapter_inputs(repo)
    identity = {'schemaVersion': 1, 'target': 'ios-arm64', 'minimumOsVersion': '16.0',
                'goVersion': tc['goVersion'], 'tailcatCommit': tc['commit'],
                'tailcatVersion': tc['version'], 'syncthingVersion': st['version'],
                'syncthingSourceSha256': st['assets']['source']['sha256'],
                'adapterInputs': inputs, 'archive': 'libflashnas_mobile.a', 'syncAbi': 1, 'tailcatAbi': tc['abi']}
    if expected and any(expected.get(key) != value for key, value in identity.items()):
        raise ValueError('Native source inputs differ from lock')
    grounds = repo / 'native/work'
    grounds.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='ios-native-build-', dir=grounds) as directory:
        temp = Path(directory)
        clean = temp / 'tailcat'; clean.mkdir()
        with (temp / 'tailcat.tar').open('wb') as stream:
            subprocess.run(['git', 'archive', tc['commit']], cwd=tailcat, stdout=stream, check=True)
        with tarfile.open(temp / 'tailcat.tar') as archive:
            archive.extractall(clean, filter='data')
        extracted = temp / 'source'; extracted.mkdir()
        with tarfile.open(syncthing_archive) as archive:
            archive.extractall(extracted, filter='data')
        roots = list(extracted.iterdir())
        if len(roots) != 1 or not (roots[0] / 'go.mod').is_file():
            raise ValueError('Unexpected Syncthing archive layout')
        syncthing = temp / 'syncthing'; roots[0].rename(syncthing)
        adapter = repo / 'platform-sdk/ios-sync'
        relay_patch = adapter / 'syncthing-relay-url.patch'
        run(['git', 'apply', '--no-index', str(relay_patch)], syncthing)
        for name in ('go.mod', 'go.sum'):
            shutil.copyfile(adapter / name, clean / name)
        for path in adapter.glob('*.go'):
            if path.name.endswith('_test.go'):
                raise ValueError('Test source in product adapter')
            shutil.copyfile(path, clean / 'cmd/libtailcat' / path.name)
        env = {**os.environ, 'GOWORK': 'off', 'GOFLAGS': '', 'CGO_ENABLED': '1',
               'GOOS': 'ios', 'GOARCH': 'arm64', 'ZERO_AR_DATE': '1',
               'CC': str(clean / 'swift/script/clangwrap-ios.sh'),
               'CGO_CFLAGS': '-mios-version-min=16.0', 'CGO_LDFLAGS': '-mios-version-min=16.0'}
        if run(['go', 'env', 'GOVERSION'], clean, env) != tc['goVersion']:
            raise ValueError('Go toolchain differs from lock')
        graph = module_graph(clean, env)
        if expected and expected['modules'] != graph:
            raise ValueError('Merged Go graph differs from lock')
        stage = temp / 'payload'; stage.mkdir()
        tags = 'ios,' + (clean / 'build-tags.txt').read_text().strip()
        run(['go', 'build', '-mod=readonly', '-buildmode=c-archive', '-buildvcs=false',
             '-trimpath', '-tags', tags, '-ldflags', '-s -w -buildid=',
             '-o', str(stage / identity['archive']), './cmd/libtailcat'], clean, env)
        (stage / 'libflashnas_mobile.h').unlink()
        include = stage / 'include'; include.mkdir()
        shutil.copyfile(clean / 'cmd/libtailcat/tailcat.h', include / 'tailcat.h')
        shutil.copyfile(adapter / 'flashnas_sync.h', include / 'flashnas_sync.h')
        dependencies = notices(clean, stage, env, tags, './cmd/libtailcat',
                               {'github.com/syncthing/syncthing': syncthing})
        changed_source = stage / 'THIRD_PARTY/github.com/syncthing/syncthing/lib/relay/client/dynamic.go'
        changed_source.parent.mkdir(parents=True)
        shutil.copyfile(syncthing / 'lib/relay/client/dynamic.go', changed_source)
        (stage / 'THIRD_PARTY/tailcat').mkdir()
        shutil.copyfile(clean / 'LICENSE', stage / 'THIRD_PARTY/tailcat/LICENSE')
        (stage / 'SOURCE.json').write_text(json.dumps({**identity, 'buildMode': 'c-archive',
            'buildTags': tags, 'modules': graph, 'dependencies': dependencies}, indent=2) + '\n')
        files = {p.relative_to(stage).as_posix(): digest(p) for p in sorted(stage.rglob('*')) if p.is_file()}
        result = {**identity, 'modules': graph, 'files': files}
        if expected and result != expected:
            raise ValueError('Prepared archive or notices differ from lock')
        output.parent.mkdir(parents=True, exist_ok=True)
        output.mkdir()
        try:
            for path in stage.iterdir():
                shutil.move(str(path), output / path.name)
            if candidate:
                with candidate.open('x') as stream:
                    json.dump(result, stream, indent=2); stream.write('\n')
        except Exception:
            shutil.rmtree(output)  # Only the exclusively created directory above.
            raise
        return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tailcat-source', type=Path, required=True)
    parser.add_argument('--syncthing-source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--candidate-lock', type=Path)
    args = parser.parse_args()
    prepare(Path(__file__).resolve().parents[2], args.tailcat_source, args.syncthing_source,
            args.output, args.candidate_lock)
    print('Prepared iOS mobile-native material; no publication or installation.')
