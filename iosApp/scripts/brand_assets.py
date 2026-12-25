"""Prepare the app icon and local illustrations for the selected product."""
import json
from pathlib import Path
import struct


def _brand_image(brand_root: Path, relative: str) -> Path:
    if not isinstance(relative, str) or not relative.startswith('assets/'):
        raise ValueError('iOS image must be declared under brand assets')
    assets = (brand_root / 'assets').resolve(strict=True)
    source = (brand_root / relative).resolve(strict=True)
    if not source.is_relative_to(assets) or not source.is_file():
        raise ValueError('iOS image is outside selected brand assets')
    return source


def prepare_connection_artwork(brand_root: Path, relative: str | None, resources: Path):
    output = resources / 'BrandWelcome.webp'
    if relative is None:
        # Incremental Xcode builds can reuse the generated app across products.
        output.unlink(missing_ok=True)
        return
    source = _brand_image(brand_root, relative)
    content = source.read_bytes()
    if (source.suffix != '.webp' or len(content) < 20 or content[:4] != b'RIFF'
            or content[8:12] != b'WEBP' or content[12:16] not in (b'VP8 ', b'VP8L', b'VP8X')):
        raise ValueError('Expected WebP connection artwork')
    if not output.exists() or output.read_bytes() != content:
        output.write_bytes(content)


def prepare_icon(brand_root: Path, relative: str, output: Path):
    content = _brand_image(brand_root, relative).read_bytes()
    if (len(content) < 33 or content[:8] != b'\x89PNG\r\n\x1a\n'
            or content[12:16] != b'IHDR' or struct.unpack('>II', content[16:24]) != (1024, 1024)):
        raise ValueError('iOS brand icon must be a 1024x1024 PNG')
    folder = output / 'AppIcon.appiconset'
    folder.mkdir(parents=True, exist_ok=True)
    files = {
        output / 'Contents.json': json.dumps({'info': {'author': 'xcode', 'version': 1}}).encode(),
        folder / 'Contents.json': json.dumps({'images': [{'filename': 'AppIcon.png', 'idiom': 'universal',
            'platform': 'ios', 'size': '1024x1024'}], 'info': {'author': 'xcode', 'version': 1}}).encode(),
        folder / 'AppIcon.png': content,
    }
    for path, data in files.items():
        if not path.exists() or path.read_bytes() != data:
            path.write_bytes(data)
