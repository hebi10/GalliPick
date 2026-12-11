#!/usr/bin/env python3
"""Validate and replace GalliPick's Korean Play screenshots in a single edit."""
import argparse
import hashlib
import json
import os
import re
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

PACKAGE = 'com.hebi.gallipick'
LANGUAGE = 'ko-KR'
SCREENSHOTS = [
    '01-home.png', '02-files.png', '03-duplicates.png', '04-comparison.png',
    '05-cleanup.png', '06-date-filter.png', '07-large-files.png', '08-trash.png',
]
SOURCE_SCREENS = [
    '01-home', '02-files', '09-duplicates-scanned', '10-duplicate-comparison',
    '04-cleanup', '08-files-filter-dialog', '06-files-size-descending', '07-trash-review',
]
REFRESH_SCREENS = [
    'home', 'gallery-video', 'duplicates', 'comparison',
    'date-results', 'large-files', 'cloud-library', 'trash-review',
]
REFRESH_SCREENSHOTS = [f'{index:02d}-{scene}.png' for index, scene in enumerate(REFRESH_SCREENS, 1)]
FEATURE = 'feature-graphic.png'
LEGACY_DIRECTORY = Path('assets/play-store/ko-KR')
REFRESH_DIRECTORY = LEGACY_DIRECTORY / 'screenshots-refresh'
BASE = f'https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{PACKAGE}'


def png_size(path: Path):
    with path.open('rb') as file:
        header = file.read(26)
    if len(header) != 26 or header[:8] != b'\x89PNG\r\n\x1a\n' or header[12:16] != b'IHDR':
        raise ValueError(f'Not a PNG: {path.name}')
    width, height = struct.unpack('>II', header[16:24])
    if header[25] not in (2, 6):
        raise ValueError(f'Unsupported PNG color mode: {path.name}')
    if header[25] == 6:
        raise ValueError(f'Play screenshots cannot contain alpha: {path.name}')
    return width, height


def validate(directory: Path, *, screenshots_only=False):
    manifest = json.loads((directory / 'manifest.json').read_text(encoding='utf-8'))
    names = REFRESH_SCREENSHOTS if screenshots_only else SCREENSHOTS
    scenes = REFRESH_SCREENS if screenshots_only else SOURCE_SCREENS
    files = [(x['file'],x['sha256']) for x in manifest.get('screenshots',[])]
    if [x[0] for x in files] != names:
        raise ValueError('Unexpected number or order of screenshot assets')
    if manifest.get('source_screens') != scenes:
        raise ValueError('Unexpected source screen order')
    if screenshots_only:
        if not re.fullmatch(r'[0-9a-f]{40}', str(manifest.get('screenshot_source_commit', ''))):
            raise ValueError('Missing verified screenshot source commit')
        if not str(manifest.get('screenshot_source_workflow_run', '')).isdigit():
            raise ValueError('Missing screenshot capture run')
    for screenshot, expected_scene in zip(manifest.get('screenshots', []), scenes):
        source = screenshot.get('source', '')
        if not isinstance(source, str) or not (
            source == expected_scene + '.png' or source.endswith('-' + expected_scene + '.png')
        ):
            raise ValueError('Screenshot provenance does not match the approved scene: ' + expected_scene)
        if screenshots_only:
            alt = screenshot.get('alt')
            if not isinstance(alt, str) or not 1 <= len(alt.strip()) <= 140:
                raise ValueError('Missing or invalid alternative text for ' + expected_scene)
    unexpected = sorted(
        file.name for file in directory.glob('[0-9][0-9]-*.png')
        if file.name not in names
    )
    if unexpected:
        raise ValueError(f'Unlisted legacy Play screenshots are present: {unexpected}')
    if not screenshots_only:
        feature = manifest.get('feature_graphic', {})
        if feature.get('file') != FEATURE:
            raise ValueError('Missing feature graphic manifest')
        files.append((FEATURE,feature['sha256']))
    for name, expected_hash in files:
        path = directory / name
        if not path.is_file():
            raise FileNotFoundError(path)
        actual = hashlib.sha256(path.read_bytes()).hexdigest()
        if actual != expected_hash:
            raise ValueError(f'SHA-256 mismatch: {name}')
        size = png_size(path)
        if size != ((1024,500) if name == FEATURE else (1350,2400)):
            raise ValueError(f'Unexpected Play dimensions {size}: {name}')
        if path.stat().st_size > (8_000_000 if screenshots_only else 15_000_000):
            raise ValueError(f'Image too large: {name}')
    print(f'Validated {len(names)} Android screenshot composites with no alpha'
          + ('' if screenshots_only else ' and one feature graphic'))
    return files


def api(token, method, url, data=None, content_type='application/json'):
    body = None if data is None else (json.dumps(data).encode('utf-8') if isinstance(data,dict) else data)
    req = urllib.request.Request(url, method=method, data=body,
        headers={'Authorization': 'Bearer ' + token, 'Accept': 'application/json',
                 'Content-Type':content_type})
    try:
        with urllib.request.urlopen(req, timeout=90) as response:
            raw = response.read()
            return json.loads(raw) if raw else {}
    except urllib.error.HTTPError as error:
        message = error.read(2048).decode('utf-8', errors='replace')
        raise RuntimeError(f'Google Play API {method} request failed (HTTP {error.code}): {message}') from None


def upload(token, edit_id, kind, path):
    endpoint = f'{BASE}/edits/{edit_id}/listings/{LANGUAGE}/{kind}'
    response = api(token, 'POST', endpoint.replace('androidpublisher.googleapis.com/androidpublisher/v3',
        'androidpublisher.googleapis.com/upload/androidpublisher/v3') + '?uploadType=media',
        path.read_bytes(), content_type='image/png')
    image_id = response.get('image', {}).get('id')
    if not image_id:
        raise RuntimeError(f'No uploaded image ID from Google Play: {path.name}')
    return image_id


def apply(directory, token, *, screenshots_only=False):
    destinations = [('phoneScreenshots', REFRESH_SCREENSHOTS if screenshots_only else SCREENSHOTS)]
    if not screenshots_only:
        destinations.append(('featureGraphic', [FEATURE]))
    edit = api(token, 'POST', f'{BASE}/edits', {})
    edit_id = edit.get('id')
    if not edit_id:
        raise RuntimeError('Play did not issue an edit ID')
    image_ids = {}
    for image_type, names in destinations:
        endpoint = f'{BASE}/edits/{edit_id}/listings/{LANGUAGE}/{image_type}'
        api(token, 'DELETE', endpoint)
        image_ids[image_type] = [upload(token, edit_id, image_type, directory / filename) for filename in names]
        result = api(token, 'GET', endpoint)
        if len(result.get('images',[])) != len(names):
            raise RuntimeError(f'Google Play did not report the complete {image_type} image set')
        if screenshots_only and [image.get('id') for image in result['images']] != image_ids[image_type]:
            raise RuntimeError('Play screenshot order differs from the upload order')
    review_behavior = '?changesInReviewBehavior=ERROR_IF_IN_REVIEW' if screenshots_only else ''
    commit = api(token, 'POST', f'{BASE}/edits/{edit_id}:commit{review_behavior}', {})
    if not commit.get('id'):
        raise RuntimeError('Play edit commit returned no ID')
    readback = api(token, 'POST', f'{BASE}/edits', {})
    readback_id = readback.get('id')
    if not readback_id:
        raise RuntimeError('Committed edit but could not create a fresh readback edit; check Play Console')
    try:
        for image_type, names in destinations:
            endpoint = f'{BASE}/edits/{readback_id}/listings/{LANGUAGE}/{image_type}'
            result = api(token, 'GET', endpoint)
            if len(result.get('images', [])) != len(names):
                raise RuntimeError(f'Google Play commit accepted but fresh {image_type} readback differs; check Play Console')
            if screenshots_only and [image.get('id') for image in result['images']] != image_ids[image_type]:
                raise RuntimeError('Play accepted the edit but fresh screenshot order differs; check Play Console')
    finally:
        api(token, 'DELETE', f'{BASE}/edits/{readback_id}')
    scope = '8 ko-KR phone screenshots' + ('' if screenshots_only else ' and 1 feature graphic')
    print(f'Google Play accepted and independently read back {scope}. Review/publishing state not confirmed.')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--directory', type=Path)
    parser.add_argument('--apply', action='store_true', help='Update Korean GalliPick Play images')
    parser.add_argument('--screenshots-only', action='store_true', help='Use the new eight-phone-screenshot set')
    args = parser.parse_args()
    directory = args.directory or (REFRESH_DIRECTORY if args.screenshots_only else LEGACY_DIRECTORY)
    validate(directory, screenshots_only=args.screenshots_only)
    if args.apply:
        token = os.getenv('PLAY_ACCESS_TOKEN','')
        if not token:
            raise RuntimeError('Missing PLAY_ACCESS_TOKEN')
        apply(directory, token, screenshots_only=args.screenshots_only)

if __name__ == '__main__':
    try:
        main()
    except (RuntimeError,ValueError,FileNotFoundError,KeyError) as err:
        print(str(err),file=sys.stderr)
        sys.exit(1)
