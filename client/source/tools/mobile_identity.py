"""Native package identity checks shared by packaging and pre-upload gates."""
import json
from product_version import native_build_number


def delivery_identity(manifest, identity, target, mode):
    platform = 'android' if identity == 'android-client' else 'ios'
    return {'schemaVersion': 1, 'productId': manifest['productId'], 'brandId': manifest['brandId'],
            'applicationId': identity, 'nativeApplicationId': manifest[platform][
                'applicationId' if platform == 'android' else 'bundleId'],
            'version': manifest['version'], 'buildNumber': native_build_number(manifest['version'], platform),
            'target': target, 'buildMode': mode}


def strict_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ValueError('Duplicate embedded mobile identity key')
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs)


def check_identity(actual, expected):
    # JSON comparison also distinguishes a boolean from an integer build number.
    if json.dumps(actual, sort_keys=True) != json.dumps(expected, sort_keys=True):
        raise ValueError('Embedded mobile delivery identity differs from requested package')
