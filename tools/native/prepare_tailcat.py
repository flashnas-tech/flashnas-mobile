#!/usr/bin/env python3
"""Explicit native Tailcat build from a pinned checkout. Never a packaging fallback."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tarfile
import tempfile


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def run(args, cwd, env=None):
    return subprocess.run(args, cwd=cwd, env=env, check=True, capture_output=True, text=True).stdout.strip()


def json_stream(text):
    decoder = json.JSONDecoder()
    while text.strip():
        text = text.lstrip()
        value, end = decoder.raw_decode(text)
        yield value
        text = text[end:]


def notices(source, stage, env, tags, entry, allowed_replacements=None):
    modules = {}
    for package in json_stream(run(['go', 'list', '-deps', '-json', '-tags', tags, entry], source, env)):
        module = package.get('Module')
        if module and not module.get('Main'):
            replacement = module.get('Replace')
            if replacement:
                expected = (allowed_replacements or {}).get(module['Path'])
                if expected is None or Path(replacement['Dir']).resolve() != Path(expected).resolve():
                    raise ValueError('Unexpected dependency replacement')
                module = {**module, 'Dir': replacement['Dir']}
            modules[module['Path']] = module
    records = []
    for name, module in sorted(modules.items()):
        directory = Path(module['Dir'])
        candidates = [p for p in directory.iterdir() if p.is_file() and
                      p.name.upper().startswith(('LICENSE', 'COPYING', 'NOTICE'))]
        if not candidates:
            raise ValueError('Missing dependency license: ' + name)
        relative = Path('THIRD_PARTY') / name
        if '..' in relative.parts or relative.is_absolute():
            raise ValueError('Invalid module name')
        for path in sorted(candidates):
            destination = stage / relative / path.name
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, destination)
        records.append({'module': name, 'version': module['Version'], 'licenses': [p.name for p in sorted(candidates)]})
    goroot = Path(run(['go', 'env', 'GOROOT'], source, env))
    (stage / 'THIRD_PARTY/go').mkdir(parents=True)
    shutil.copyfile(goroot / 'LICENSE', stage / 'THIRD_PARTY/go/LICENSE')
    return records


def prepare(repo, source, output, android_ndk):
    target = 'android-arm64'
    lock = json.loads((repo / 'native/locks/tailcat-lock.json').read_text())
    source = source.resolve()
    output = output.absolute()
    if output.exists() or output.is_symlink():
        raise ValueError('Existing output is never overwritten')
    for parent in output.parents:
        if parent.is_symlink():
            raise ValueError('Linked output path is not allowed')
    if run(['git', 'rev-parse', 'HEAD'], source) != lock['commit']:
        raise ValueError('Tailcat source commit differs from lock')
    if run(['git', 'status', '--porcelain', '--untracked-files=no'], source):
        raise ValueError('Tracked Tailcat sources were modified')
    host = (platform.system(), platform.machine().lower())
    if host != ('Darwin', 'arm64'):
        raise ValueError('The pinned Android toolchain requires an Apple Silicon Mac')
    grounds = repo / 'native/work'
    grounds.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='tailcat-build-', dir=grounds) as temp:
        temp = Path(temp)
        archive = temp / 'source.tar'
        with archive.open('wb') as stream:
            subprocess.run(['git', 'archive', lock['commit']], cwd=source, stdout=stream, check=True)
        clean = temp / 'source'; clean.mkdir()
        with tarfile.open(archive) as tar:
            tar.extractall(clean, filter='data')
        stage = temp / 'payload'; stage.mkdir()
        env = {**os.environ, 'CGO_ENABLED': '1', 'GOWORK': 'off', 'GOFLAGS': ''}
        version = run(['go', 'env', 'GOVERSION'], clean, env)
        if version != lock['goVersion']:
            raise ValueError('Go toolchain differs from lock')
        tags = (clean / 'build-tags.txt').read_text().strip()
        entry = './cmd/libtailcat'
        filename = 'libtailcat.so'
        env.update(GOARCH='arm64', GOOS='android')
        policy = lock['androidToolchain']
        if android_ndk is None or not android_ndk.is_absolute():
            raise ValueError('Android requires an explicit absolute NDK directory')
        properties = dict(line.strip().split(' = ', 1) for line in
                          (android_ndk / 'source.properties').read_text().splitlines() if ' = ' in line)
        if properties.get('Pkg.Revision') != policy['ndkVersion'] or policy['minimumApi'] != 26:
            raise ValueError('Android NDK or minimum API differs from lock')
        compiler = android_ndk / 'toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android26-clang'
        if not compiler.is_file():
            raise ValueError('Android compiler is missing')
        env['CC'] = str(compiler)
        env['CGO_CFLAGS'] = '-O2'
        env['CGO_LDFLAGS'] = '-Wl,-z,max-page-size=16384 -Wl,-soname,libtailcat.so'
        flags, mode = '-s -w', 'c-shared'
        run(['go', 'build', '-buildmode=' + mode,
             '-buildvcs=false', '-trimpath', '-tags', tags, '-ldflags', flags,
             '-o', str(stage / filename), entry], clean, env)
        generated = stage / (Path(filename).stem + '.h')
        if generated.exists():
            generated.unlink() # use the upstream supported ABI header, not cgo internals
        shutil.copyfile(clean / 'LICENSE', stage / 'LICENSE')
        (stage / 'include').mkdir()
        shutil.copyfile(clean / 'cmd/libtailcat/tailcat.h', stage / 'include/tailcat.h')
        dependencies = notices(clean, stage, env, tags, entry)
        metadata = {k: lock[k] for k in ('version', 'repository', 'commit', 'abi', 'license')}
        metadata.update(target=target, goVersion=version, buildTags=tags,
                        buildMode=mode, dependencies=dependencies)
        metadata['androidToolchain'] = policy
        (stage / 'SOURCE.json').write_text(json.dumps(metadata, indent=2, ensure_ascii=False) + '\n')
        files = {p.relative_to(stage).as_posix(): digest(p) for p in sorted(stage.rglob('*')) if p.is_file()}
        pinned = lock['targets'][target]
        if pinned['library'] != filename or pinned['sha256'] != files[filename]:
            raise ValueError('Built library differs from pinned artifact: ' + files[filename])
        if any(files.get(name) != checksum for name, checksum in pinned['sourceFiles'].items()):
            raise ValueError('Tailcat source inputs differ from lock')
        output.parent.mkdir(parents=True, exist_ok=True)
        # Claim output exclusively; package inputs are registered only after this
        # operation completes. Never replace another preparer's existing files.
        output.mkdir()
        try:
            for path in stage.iterdir():
                shutil.move(str(path), output / path.name)
        except Exception:
            shutil.rmtree(output) # only the directory exclusively created above
            raise
    return {'target': target, 'version': lock['version'], 'library': filename, 'files': files,
            'directory': str(output), 'sourceCommit': lock['commit']}


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--android-ndk', type=Path, required=True)
    repo = Path(__file__).resolve().parents[2]
    parser.add_argument('--output', type=Path, default=repo / 'native/prepared/android-arm64/tailcat')
    args = parser.parse_args()
    print(json.dumps(prepare(repo, args.source, args.output, args.android_ndk), indent=2))
