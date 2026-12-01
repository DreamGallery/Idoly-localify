"""Build the optional phone subtitle attachment from a frozen translation tree."""
from __future__ import annotations

import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

NAME = 'phone-subtitles.zip'
MANIFEST_KEY = 'phone_subtitles'
MAX_PACK = 16 * 1024 * 1024
MAX_TEXT = 64 * 1024 * 1024
MAX_FILES = 8192
MAX_TRACK = 256 * 1024
TRACK = re.compile(r'(orig|zh-Hans)/((?!char-)[a-z0-9][a-z0-9_-]*)/' r'(tel-[A-Za-z0-9_-]+)\.json')


def timeline(data, name):
    rows = json.loads(data.decode('utf-8'))
    if not isinstance(rows, list) or not 0 < len(rows) <= 1024:
        raise ValueError(f'{name}: invalid subtitle count')
    times = []
    previous = 0
    for row in rows:
        if not isinstance(row, dict) or row.keys() != {'startMs', 'endMs', 'text'}:
            raise ValueError(f'{name}: invalid subtitle record')
        start, end, text = row['startMs'], row['endMs'], row['text']
        if (type(start) is not int or type(end) is not int or not previous <= start < end <= 2147483647
                or not isinstance(text, str) or not text.strip() or '\0' in text):
            raise ValueError(f'{name}: invalid subtitle text or timestamp')
        times.append((start, end))
        previous = end
    return times


def pack(root: Path) -> bytes:
    if root.is_symlink() or not root.is_dir():
        raise ValueError(f'Missing phone subtitle directory: {root}')
    tracks = {}
    size = 0
    stream = BytesIO()
    with ZipFile(stream, 'w') as archive:
        for path in sorted(root.rglob('*')):
            name = path.relative_to(root).as_posix()
            if path.is_symlink():
                raise ValueError(f'Symlink in phone subtitles: {name}')
            if path.is_dir():
                continue
            match = TRACK.fullmatch(name)
            if not match or not path.is_file() or not 0 < path.stat().st_size <= MAX_TRACK:
                raise ValueError(f'Invalid phone subtitle file: {name}')
            language, character, asset = match.groups()
            key = language, asset
            if key in tracks or len(tracks) >= MAX_FILES:
                raise ValueError(f'Duplicate or excessive phone subtitle tracks: {name}')
            data = path.read_bytes()
            size += len(data)
            if len(data) > MAX_TRACK or size > MAX_TEXT:
                raise ValueError('Phone subtitle data is too large')
            tracks[key] = character, timeline(data, name)
            member = ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            member.create_system = 3
            member.external_attr = 0o100644 << 16
            archive.writestr(member, data, compress_type=ZIP_DEFLATED, compresslevel=9)
    if not tracks or stream.tell() > MAX_PACK:
        raise ValueError('Empty or oversized phone subtitle archive')
    for (language, asset), track in tracks.items():
        if language != 'orig' and tracks.get(('orig', asset)) != track:
            raise ValueError(f'{asset}: translation lacks matching original character and timeline')
    return stream.getvalue()


def release_asset(output: Path, manifest, repository=None, tag=None):
    if MANIFEST_KEY not in manifest:
        return []
    entry = manifest[MANIFEST_KEY]
    path = output / NAME
    if (not isinstance(entry, dict) or path.is_symlink() or not path.is_file()
            or not 0 < path.stat().st_size <= MAX_PACK
            or entry.get('sha256') != hashlib.sha256(path.read_bytes()).hexdigest()):
        raise ValueError('Invalid phone subtitle release attachment')
    if repository and entry.get('url') != f'https://github.com/{repository}/releases/download/{tag}/{NAME}':
        raise ValueError('Phone subtitles must reference the same immutable text release')
    return [path]
