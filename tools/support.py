"""Validate the FlashNAS public support address and generate shared Kotlin data."""
import argparse
import json
from pathlib import Path
import re


def translations(value, fields):
    if not isinstance(value, dict) or not isinstance(value.get('en'), dict) or set(value['en']) != fields:
        raise ValueError('Support requires complete English text')
    for language, text in value.items():
        if not re.fullmatch(r'[a-z]{2,3}(?:-[A-Za-z0-9]{2,8})*', language):
            raise ValueError('Invalid support language')
        if not isinstance(text, dict) or set(text) - fields or any(not isinstance(s, str) or not s.strip() for s in text.values()):
            raise ValueError('Invalid support text')
    if any(not isinstance(s, str) or not s.strip() for s in value['en'].values()):
        raise ValueError('Support English text must not be empty')


def load_support():
    file = Path(__file__).resolve().parents[1] / 'resources/support.json'
    if file.is_symlink() or not file.is_file():
        raise ValueError('Missing local support data')
    value = json.loads(file.read_text(encoding='utf-8'))
    if (not isinstance(value, dict) or set(value) != {'schemaVersion', 'defaultLanguage', 'labels', 'channels'}
            or value['schemaVersion'] != 1 or value['defaultLanguage'] != 'en'
            or not isinstance(value['channels'], list)):
        raise ValueError('Invalid support configuration')
    labels = value['labels']
    translations(labels, {'title', 'copyEmail', 'copied', 'copyFailed'})
    seen = set()
    for channel in value['channels']:
        if not isinstance(channel, dict):
            raise ValueError('Invalid support contact')
        identity = channel.get('id')
        if not isinstance(identity, str) or not re.fullmatch(r'[a-z][a-z0-9-]*', identity) or identity in seen:
            raise ValueError('Invalid or duplicate support id')
        seen.add(identity)
        kind = channel.get('type')
        if kind != 'email' or channel.get('purpose') not in {'support', 'community'}:
            raise ValueError('Invalid support type or purpose')
        fields = {'title', 'instructions'}
        expected = {'id', 'type', 'purpose', 'text'}
        if kind == 'email':
            expected.add('address')
            if not isinstance(channel.get('address'), str) or not re.fullmatch(r'[^\s<>@]+@[^\s<>@]+\.[^\s<>@]+', channel['address']):
                raise ValueError('Invalid support email')
        if set(channel) != expected:
            raise ValueError('Unknown or missing support fields')
        translations(channel['text'], fields)
    return value


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--kotlin-output', type=Path)
    args = parser.parse_args()
    raw = json.dumps(load_support(), ensure_ascii=False, separators=(',', ':'))
    if args.kotlin_output:
        # Avoid the JVM constant size limit when embedding multilingual copy.
        chunks = [json.dumps(raw[i:i+4000], ensure_ascii=False).replace('$', '\\$') for i in range(0, len(raw), 4000)]
        args.kotlin_output.parent.mkdir(parents=True, exist_ok=True)
        args.kotlin_output.write_text('package com.hea.cli.mobile.client\ninternal val embeddedSupportJson: String = listOf(\n' + ',\n'.join(chunks) + '\n).joinToString("")\n', encoding='utf-8')
    else:
        print(raw)


if __name__ == '__main__':
    main()
