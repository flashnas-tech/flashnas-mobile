"""Verify the release identity and all payload files before embedding selected packages."""
import json
import os
import sys
from pathlib import Path

from miniapp_validation import validate_release

if __name__ == '__main__':
    repository = Path(sys.argv[1])
    delivery = dict(brandId='flashnas', productId='flashnas',
                    target='any', buildMode=os.environ.get('MINI_BUILD_MODE', 'debug'))
    for identity in sys.argv[2:]:
        manifest = json.loads((repository / identity / 'latest.json').read_text())
        version = json.loads(manifest['payload'])['app']['version']
        validate_release(repository, identity=identity, version=version, shared_id='shared-ui', delivery=delivery)
