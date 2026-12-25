"""Consumer-compatible Mini-app envelope and complete app/shared-ui payload checks."""
from __future__ import annotations

import hashlib
import json
import re
import stat
import zipfile
from pathlib import Path


def strict_json(raw):
    def pairs(items):
        value = {}
        for key, item in items:
            if key in value:
                raise ValueError('Duplicate Mini-app JSON key')
            value[key] = item
        return value
    return json.loads(raw, object_pairs_hook=pairs)


def safe_path(name):
    if (not isinstance(name, str) or not 1 <= len(name) <= 180
            or not all(re.fullmatch(r'[A-Za-z0-9_-][A-Za-z0-9_.-]*', part)
                       for part in name.split('/'))):
        raise ValueError('Invalid Mini-app consumer path')
    return name


def bounded(path, limit):
    if not path.is_file() or any(p.is_symlink() for p in [path, *path.parents]):
        raise ValueError('Mini-app artifacts must be regular local files')
    with path.open('rb') as stream:
        value = stream.read(limit + 1)
    if not value or len(value) > limit:
        raise ValueError('Missing or oversized Mini-app artifact')
    return value


def validate_catalog(identity, value):
    fields = {'name', 'names', 'icon', 'description', 'keywords', 'discoverable', 'serverApiVersion', 'modules'}
    if not isinstance(value, dict) or (set(value) - {'descriptions'}) != fields or (not isinstance(identity, str) or not re.fullmatch(r'[a-z][a-z0-9-]{0,31}', identity) or identity == 'shared-ui'):
        raise ValueError('Invalid Mini-app catalog')
    if (not isinstance(value['name'], str) or not value['name'].strip() or len(value['name']) > 120
            or not isinstance(value['description'], str) or len(value['description']) > 2000
            or not isinstance(value['icon'], str) or not re.fullmatch('[A-Za-z0-9_-]+', value['icon'])
            or type(value['discoverable']) is not bool
            or type(value['serverApiVersion']) is not int or not 1 <= value['serverApiVersion'] <= 4294967295):
        raise ValueError('Invalid Mini-app catalog fields')
    names, keywords = value['names'], value['keywords']
    if (not isinstance(names, dict) or len(names) > 32
            or any(not re.fullmatch('[A-Za-z0-9_-]+', k) or not isinstance(v, str) or len(v) > 120 for k, v in names.items())
            or not isinstance(keywords, list) or len(keywords) > 32
            or any(not isinstance(v, str) or len(v) > 120 for v in keywords)):
        raise ValueError('Invalid Mini-app searchable metadata')
    modules = value['modules']
    seen = set()
    if not isinstance(modules, list):
        raise ValueError('Invalid Mini-app backend requirements')
    for module in modules:
        if (not isinstance(module, dict) or set(module) != {'moduleId', 'minVersion', 'apiVersion'}
                or not isinstance(module['moduleId'], str) or len(module['moduleId']) > 128 or not re.fullmatch('[A-Za-z0-9_-]+', module['moduleId'])
                or module['moduleId'] in seen or not isinstance(module['minVersion'], str)
                or not re.fullmatch(r'(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)', module['minVersion'])
                or type(module['apiVersion']) is not int or not 1 <= module['apiVersion'] <= 4294967295):
            raise ValueError('Invalid Mini-app backend requirements')
        seen.add(module['moduleId'])
    validate_descriptions(value.get('descriptions', {}))
    return value


def validate_descriptions(value):
    if (not isinstance(value, dict) or len(value) > 32
            or any(not re.fullmatch('[A-Za-z0-9_-]+', key) or not isinstance(text, str) or len(text) > 2000 for key, text in value.items())):
        raise ValueError('Invalid Mini-app localized descriptions')
    return value


def validate_release(repository, *, identity, version, shared_id, delivery):
    """Validate package identity, ZIP inventories and resource integrity."""
    # Publication labels are routing metadata, never build identity.
    if (not isinstance(delivery, dict)
            or set(delivery) != {'productId', 'brandId', 'target', 'buildMode'}
            or any(not isinstance(v, str) or not v for v in delivery.values())
            or delivery['buildMode'] not in {'debug', 'release'}):
        raise ValueError('Invalid label-free Mini-app delivery identity')
    repository = Path(repository)
    if not re.fullmatch(r'[a-z][a-z0-9-]{0,31}', identity) or shared_id != 'shared-ui':
        raise ValueError('Invalid Mini-app delivery identity')
    if not re.fullmatch(r'(0|[1-9]\d*)\.[0-9]\.[0-9]', version):
        raise ValueError('Invalid Mini-app delivery version')
    descriptor = repository / identity / 'latest.json'
    raw = bounded(descriptor, 128 * 1024)
    envelope = strict_json(raw)
    if (not isinstance(envelope, dict) or set(envelope) != {'payload'}
            or not isinstance(envelope['payload'], str)):
        raise ValueError('Invalid Mini-app envelope')
    payload = strict_json(envelope['payload'])
    if (not isinstance(payload, dict) or type(payload.get('bridge')) is not int or payload['bridge'] != 1
            or payload.get('preview') is not False or payload.get('delivery') != delivery):
        raise ValueError('Mini-app bridge/preview/delivery identity mismatch')
    catalog = validate_catalog(identity, payload.get('catalog'))
    artifacts = [descriptor]
    bundle_reports = []
    javascript = set()
    for field, bundle_id in [('app', identity), ('ui', shared_id)]:
        bundle = payload[field]
        bundle_version = bundle['version']
        if (bundle['id'] != bundle_id or not isinstance(bundle_version, str)
                or not re.fullmatch(r'(0|[1-9]\d*)\.[0-9]\.[0-9]', bundle_version)
                or (field == 'app' and bundle_version != version)):
            raise ValueError('Mini-app app/shared-ui identity or version mismatch')
        entries = bundle['files']
        if not isinstance(entries, list) or not 1 <= len(entries) <= 128:
            raise ValueError('Mini-app bundle violates consumer file-count limit')
        expected, total = {}, 0
        for item in entries:
            name = safe_path(item['path'])
            if name.casefold() in {n.casefold() for n in expected}:
                raise ValueError('Duplicate or case-colliding Mini-app file')
            if type(item['size']) is not int or not 1 <= item['size'] <= 4_194_304:
                raise ValueError('Mini-app file violates consumer size limit')
            if not isinstance(item['sha256'], str) or not re.fullmatch('[0-9a-f]{64}', item['sha256']):
                raise ValueError('Invalid Mini-app file digest')
            total += item['size']
            expected[name] = item
        if total > 12_582_912:
            raise ValueError('Mini-app bundle violates consumer total-size limit')
        required = {'index.html', 'main.js'} if field == 'app' else {'theme.css', 'Material-LICENSE.txt'}
        if not required <= expected.keys():
            raise ValueError('Mini-app entrypoint/shared resources missing')
        javascript.update(bundle_id + '/' + name for name in expected if name.endswith('.js'))
        archive_path = repository / bundle_id / bundle_version / 'bundle.zip'
        # Native downloader caps ZIP bytes independently of expanded bundle limits.
        archive_bytes = bounded(archive_path, 16 * 1024 * 1024)
        import io
        with zipfile.ZipFile(io.BytesIO(archive_bytes)) as archive:
            infos = archive.infolist()
            if len(infos) != len(expected) or set(i.filename for i in infos) != set(expected):
                raise ValueError('Mini-app archive differs from file inventory')
            for info in infos:
                mode = info.external_attr >> 16
                if info.is_dir() or stat.S_IFMT(mode) not in {0, stat.S_IFREG} or info.flag_bits & 1:
                    raise ValueError('Mini-app archive contains a nonregular or encrypted member')
                item = expected[info.filename]
                if info.file_size != item['size']:
                    raise ValueError('Mini-app archive member size differs from inventory')
                with archive.open(info) as stream:
                    actual = hashlib.file_digest(stream, 'sha256').hexdigest()
                if actual != item['sha256']:
                    raise ValueError('Mini-app archive member digest differs from inventory')
        artifacts.append(archive_path)
        bundle_reports.append({'id': bundle_id, 'version': bundle_version, 'fileCount': len(expected),
                               'expandedBytes': total, 'sha256': hashlib.sha256(archive_bytes).hexdigest()})
    graph = payload.get('assetGraph')
    if not isinstance(graph, dict) or set(graph) != javascript:
        raise ValueError('Mini-app chunk graph differs from delivered JavaScript files')
    for source, dependencies in graph.items():
        if (not isinstance(dependencies, list) or not all(isinstance(n, str) for n in dependencies)
                or len(set(dependencies)) != len(dependencies)
                or any(name not in javascript for name in dependencies)):
            raise ValueError('Mini-app chunk dependency is absent from app/shared-ui: ' + source)
    return {'catalog': catalog, 'scope': 'sha256-descriptor-and-consumer-bundles', 'descriptorSha256': hashlib.sha256(raw).hexdigest(),
            'delivery': delivery, 'bundles': bundle_reports, 'chunkCount': len(graph), 'artifacts': artifacts}
