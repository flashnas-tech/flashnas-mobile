"""Shared delivery locale map; platform resource IDs are explicit, never guessed."""
import json
from pathlib import Path


def load_locales(root):
    data = json.loads((Path(root) / 'resources/locales.json').read_text(encoding='utf-8'))
    rows = data['languages']
    if data.get('schemaVersion') != 1 or data.get('default') != 'en' or not rows:
        raise ValueError('Invalid delivery language manifest')
    for field in ('id', 'name', 'android', 'apple', 'desktop', 'miniApp'):
        values = [row.get(field) for row in rows]
        if not all(isinstance(v, str) and v.strip() and '/' not in v and '..' not in v for v in values) or len(set(values)) != len(values):
            raise ValueError('Invalid or duplicate locale mapping: ' + field)
    if 'en' not in {r['id'] for r in rows}:
        raise ValueError('English default locale is missing')
    return rows


def content_locales(root, section):
    """Select approved document originals independently of the product UI language set."""
    rows = load_locales(root)
    if 'approvedLocales' not in section:
        return rows
    approved = section['approvedLocales']
    if (not isinstance(approved, list) or 'en' not in approved or
            not all(isinstance(code, str) for code in approved) or
            len(set(approved)) != len(approved) or not set(approved) <= {row['id'] for row in rows}):
        raise ValueError('Invalid approved document languages')
    return [row for row in rows if row['id'] in approved]

