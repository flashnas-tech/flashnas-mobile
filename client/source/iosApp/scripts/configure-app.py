#!/usr/bin/env python3
"""Generate the FlashNAS iOS application metadata and resources."""
import json
import argparse
import os
from pathlib import Path
import plistlib
import re
import sys
from urllib.parse import urlsplit

root = Path(__file__).resolve().parents[2]
resources = root / 'resources'
sys.path.insert(0, str(root / 'tools'))
from product_version import native_build_number
from product_locales import content_locales, load_locales

parser = argparse.ArgumentParser()
parser.add_argument('--cloud-rpc-url')
parser.add_argument('--localize-resources', action='store_true')
parser.add_argument('--prepare-assets', action='store_true')
args = parser.parse_args()

service = '_flashnas._tcp'
data = {key: json.loads((resources / (key + '.json')).read_text(encoding='utf-8'))
        for key in ('guide', 'legal')}
sdk = os.environ.get('SDK_NAME', '')
target = 'ios-arm64' if sdk.startswith('iphoneos') else 'ios-simulator-arm64'
versions = json.loads((resources / 'versions.json').read_text(encoding='utf-8'))
mobile = {
    'productId': 'flashnas', 'brandId': 'flashnas', 'displayName': 'FlashNAS',
    'version': versions[target], 'cloudRpcUrl': 'https://cloud.flashnas.tech/flash/api/rpc',
    'connectionArtwork': 'assets/mobile/connect.webp',
    'ios': {'bundleId': 'tech.flashnas.client', 'icon': 'assets/mobile/icon-ios.png'},
}
cloud_rpc = args.cloud_rpc_url if args.cloud_rpc_url is not None else os.environ.get('FLASH_CLOUD_RPC_URL', mobile['cloudRpcUrl'])
try:
    endpoint = urlsplit(cloud_rpc)
    valid_endpoint = (endpoint.scheme in {'http', 'https'} and endpoint.hostname
                      and endpoint.username is None and endpoint.password is None
                      and not endpoint.query and not endpoint.fragment
                      and not any(c.isspace() or ord(c) < 32 for c in cloud_rpc))
    endpoint.port  # Reject malformed ports without echoing the supplied URL.
except ValueError:
    valid_endpoint = False
if cloud_rpc != '' and not valid_endpoint:
    raise SystemExit('error: Invalid cloud RPC URL override: expected a full HTTP or HTTPS endpoint')
if args.localize_resources:
    target_root = Path(os.environ['TARGET_BUILD_DIR'])
    app_resources = (target_root / os.environ['UNLOCALIZED_RESOURCES_FOLDER_PATH']).resolve()
    if not app_resources.is_relative_to(target_root.resolve()) or app_resources.suffix != '.app':
        raise SystemExit('error: Invalid localized app resources destination')
    for item in load_locales(root):
        locale = item['apple']
        source = root / 'iosApp/MobileClientTestHost' / (locale + '.lproj') / 'InfoPlist.strings'
        text = source.read_text(encoding='utf-8')
        name = mobile['displayName']
        output = app_resources / (locale + '.lproj') / 'InfoPlist.strings'
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(text + '\n"CFBundleDisplayName" = ' + json.dumps(name, ensure_ascii=False) + ';\n', encoding='utf-8')
    from brand_assets import prepare_connection_artwork
    prepare_connection_artwork(resources, mobile.get('connectionArtwork'), app_resources)
    import shutil
    destination = app_resources / 'motion'
    if destination.exists():
        shutil.rmtree(destination)
    shutil.copytree(resources / 'assets/runtime/motion', destination)
    raise SystemExit(0)

with (root / 'iosApp/MobileClientTestHost/Info.plist').open('rb') as source:
    info = plistlib.load(source)

if args.prepare_assets:
    from brand_assets import prepare_icon
    prepare_icon(resources, mobile['ios'].get('icon'),
                 Path(os.environ['DERIVED_FILE_DIR']) / 'BrandAssets.xcassets')
info['CFBundleURLTypes'] = [{'CFBundleURLName': mobile['ios']['bundleId'] + '.connect',
                            'CFBundleURLSchemes': ['flashnas']}]
info['CFBundleDisplayName'] = mobile['displayName']
info['CFBundleName'] = mobile['displayName']
info['BGTaskSchedulerPermittedIdentifiers'] = [mobile['ios']['bundleId'] + '.photo-backup']
version = mobile['version']
build_number = native_build_number(version, 'ios')
info['CFBundleShortVersionString'] = version
info['CFBundleVersion'] = build_number
info['CFBundleIdentifier'] = mobile['ios']['bundleId']
info.pop('MobileClientDelivery', None)
if identity_path := os.environ.get('CI_MOBILE_DELIVERY_FILE'):
    from mobile_identity import delivery_identity, strict_json, check_identity
    identity_file = Path(identity_path)
    if not identity_file.is_absolute() or not identity_file.is_file() or identity_file.stat().st_size > 1024 * 1024:
        raise SystemExit('error: Invalid CI mobile delivery identity file')
    identity = strict_json(identity_file.read_bytes())
    sdk = os.environ.get('SDK_NAME', '')
    target = 'ios-arm64' if sdk.startswith('iphoneos') else 'ios-simulator-arm64' if sdk.startswith('iphonesimulator') else None
    configuration = os.environ.get('CONFIGURATION')
    if target is None or configuration not in {'Debug', 'Release'}:
        raise SystemExit('error: CI mobile identity requires a known Xcode SDK/configuration')
    check_identity(identity, delivery_identity(mobile, 'ios-client', target, configuration.lower()))
    info['MobileClientDelivery'] = identity

legal = dict(data['legal'])
legal['productId'] = mobile['productId']
legal['manifestUrl'] = legal.get('clientManifestUrl', '')
if legal['manifestUrl'] and (not legal['manifestUrl'].startswith(('http://', 'https://')) or legal.get('mode') != 'bundled' or not isinstance(legal.get('checkTimeoutMs'), int) or not 1 <= legal['checkTimeoutMs'] <= 30000):
    raise SystemExit('error: Invalid client legal publication configuration')
legal_directory = 'assets/legal/mobile-client' if legal.get('separateAudiences') else 'assets/legal'
legal_texts = {}
if legal.get('mode') == 'bundled':
    version = legal.get('version', '')
    operator = legal.get('operatorName', '')
    email = legal.get('contactEmail', '')
    if not re.fullmatch(r'[A-Za-z0-9._-]+', version) or not operator.strip() or not email.strip():
        raise SystemExit('error: Bundled legal documents require version, operator name and contact')
    for key, document in [('privacyUrl', 'privacy'), ('termsUrl', 'terms')]:
        if legal.get(key) != f"bundled://{mobile['productId']}/{version}/{document}":
            raise SystemExit('error: Bundled legal document identity mismatch')
    for item in content_locales(root, legal):
        language = item['miniApp']
        legal_texts[language] = {}
        for document in ('privacy', 'terms'):
            text = (resources / legal_directory / language / (document + '.txt')).read_text(encoding='utf-8')
            text = text.replace('{{operatorName}}', operator).replace('{{contactEmail}}', email)
            if not text.strip() or '{{' in text:
                raise SystemExit('error: Incomplete bundled legal document')
            legal_texts[language][document] = text
else:
    for key in ('privacyUrl', 'termsUrl'):
        value = urlsplit(legal[key])
        if value.scheme != 'https' or not value.hostname or value.username is not None or value.password is not None or value.fragment:
            raise SystemExit('error: Invalid legal HTTPS URL: ' + key)
guide_base = data.get('guide', {}).get('baseUrl', '')
if guide_base:
    guide_url = urlsplit(guide_base)
    if guide_url.scheme != 'https' or not guide_url.hostname or guide_url.username or guide_url.password or guide_url.query or guide_url.fragment:
        raise SystemExit('error: Invalid user guide URL')
user_guide_url = guide_base.rstrip('/') + '/mobile-client/' if guide_base else ''
info['MobileClientBrand'] = {'id': 'flashnas', 'serviceType': service, 'cloudRPC': cloud_rpc,
                           'legal': {key: legal[key] for key in ('privacyUrl', 'termsUrl', 'productId', 'manifestUrl', 'version', 'checkTimeoutMs') if key in legal},
                           'legalTexts': legal_texts, 'userGuideUrl': user_guide_url}
if user_guide_url:
    info['MobileClientBrand']['userGuideLanguages'] = [
        row['miniApp'] for row in content_locales(root, data['guide'])
    ]
info['NSBonjourServices'] = [service]
output = Path(os.environ['DERIVED_FILE_DIR']) / 'MobileClientTestHost-Info.plist'
output.parent.mkdir(parents=True, exist_ok=True)
encoded = plistlib.dumps(info, sort_keys=False)
if not output.exists() or output.read_bytes() != encoded:
    output.write_bytes(encoded)
