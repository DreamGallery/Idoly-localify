"""Package script-scoped originals and timed translations for baked-in movie text."""
from __future__ import annotations

import csv
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

NAME = "dialogue-subtitles.zip"
MANIFEST_KEY = "dialogue_subtitles"
MAX_PACK = 32 * 1024 * 1024
MAX_MEMBER = 8 * 1024 * 1024
MAX_TOTAL = 96 * 1024 * 1024
SCRIPT = re.compile(r"adv_[A-Za-z0-9_-]+")
MOVIE = re.compile(r"(?:mov_adv_|mov_campaign_|adv_campaign_)[A-Za-z0-9_-]+")
TRACK = re.compile(rf"(?:wide|tall-in)/{MOVIE.pattern}\.json")


def pairs(rows):
    # A short reply may be translated identically from different originals.
    # Never substitute one of those lines for another.
    index = {}
    for source, translated in rows:
        if not source or not translated:
            continue
        # Only the lookup key is flattened. Original breaks pair the two
        # languages on portrait screens, including rows with a player name.
        original = source.replace(r"\n", "\n").replace(r"\r", "").replace(r"\=", "=")
        original = original.replace("\r", "").strip()
        key = re.sub(r"\s+", "", translated.replace(r"\n", "").replace(r"\r", "").replace(r"\=", "="))
        if not key or not original or original.count("{user}") != key.count("{user}"):
            continue
        if key in index and index[key] != original:
            index[key] = None
        else:
            index[key] = original
    # Store ambiguous or unchanged literals as self-maps when the scope has
    # player-name patterns. Otherwise a question could match "{user}？".
    guarded = any("{user}" in k for k in index)
    result = {}
    for key, value in index.items():
        if value and re.sub(r"\s+", "", value) != key:
            result[key] = value
        elif guarded:
            result[key] = key
    return result


def story_rows(source):
    for row in csv.DictReader(source):
        if row["id"] in ("info", "译者"):
            continue
        original, translated = row["text"], row["trans"]
        yield original, translated
        # ADV folds pairs of horizontal bars into U+2E3A before populating TMP.
        # Keep the unmodified spelling too, and let pairs() reject collisions.
        if translated:
            rendered = translated.replace("――", "⸺").replace("——", "⸺")
            if rendered != translated:
                yield (rendered if original == translated else original), rendered


def master_rows(master, table, *, replies=None):
    def read(language):
        path = master / language / (table + ".json")
        if path.is_symlink():
            raise ValueError(f"Symlinked dialogue table: {path}")
        return json.loads(path.read_text(encoding="utf-8"))

    originals = read("orig")
    for record, fields in read("zh-Hans").items():
        source = originals.get(record, {})
        for key, translated in fields.items():
            if replies is not None:
                # The player's detail has both text and choiceText, the character's
                # has text only. Keep the two namespaces separate even in one chat.
                is_reply = key.endswith(".choiceText") or (key.endswith(".text") and
                    key[:-5] + ".choiceText" in source)
                if is_reply != replies:
                    continue
            if key.endswith((".text", ".choiceText", ".managerText")) or key in {
                "text", "choiceText", "managerText", "characterArrivalText", "managerCallText"
            }:
                yield source.get(key), translated


def movie_rows(path):
    if path.is_symlink() or not MOVIE.fullmatch(path.stem) or path.stat().st_size > MAX_MEMBER:
        raise ValueError(f"Invalid movie track: {path}")
    rows = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(rows, list) or not 0 < len(rows) <= 4096:
        raise ValueError(f"Invalid movie cue count: {path}")
    end = 0
    for row in rows:
        if not isinstance(row, dict) or set(row) != {"startMs", "endMs", "text", "original"}:
            raise ValueError(f"Invalid movie cue: {path}")
        if (type(row["startMs"]) is not int or type(row["endMs"]) is not int
                or not end <= row["startMs"] < row["endMs"] <= 2147483647
                or not all(isinstance(row[k], str) and row[k].strip() and "\0" not in row[k]
                           for k in ("text", "original"))):
            raise ValueError(f"Invalid movie timing or text: {path}")
        end = row["endMs"]
    # The Japanese text is already in the picture.
    return [{k: row[k] for k in ("startMs", "endMs", "text")} for row in rows]


def movie_tracks(root: Path):
    if root.is_symlink() or not root.is_dir():
        raise ValueError(f"Missing or unsafe movie directory: {root}")
    seen = set()
    for folder in sorted(root.iterdir()):
        if folder.is_symlink() or not folder.is_dir() or folder.name not in ("wide", "tall-in"):
            raise ValueError(f"Invalid movie folder: {folder}")
        for path in sorted(folder.iterdir()):
            if (not TRACK.fullmatch(path.relative_to(root).as_posix()) or path.stem in seen
                    or path.is_symlink() or not path.is_file()):
                raise ValueError(f"Invalid or duplicate movie track: {path}")
            seen.add(path.stem)
            yield path
    if not seen:
        raise ValueError("Empty movie subtitle directory")


def pack(csv_dir: Path, names, master: Path, movies: Path | None = None) -> bytes:
    stream = BytesIO()
    total = 0
    with ZipFile(stream, "w") as archive:
        def add(name, data):
            nonlocal total
            if not data:
                return
            raw = json.dumps(data, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
            total += len(raw)
            if len(raw) > MAX_MEMBER or total > MAX_TOTAL or len(archive.filelist) >= 8192:
                raise ValueError("Dialogue subtitle data is too large")
            member = ZipInfo(name + ".json")
            member.create_system = 3
            member.external_attr = 0o100644 << 16
            archive.writestr(member, raw, compress_type=ZIP_DEFLATED, compresslevel=6)

        for name in sorted(names):
            path = csv_dir / (name + ".csv")
            if not SCRIPT.fullmatch(name) or path.is_symlink():
                raise ValueError(f"Invalid script path: {name}")
            with path.open(encoding="utf-8-sig", newline="") as source:
                add(name, pairs(story_rows(source)))
        home = ("HomeTalk", "HomeTalkCallPattern", "HomeAction", "LoveHomeAction", "CompanyEnjoyHomeAction")
        add("HomeTalk", pairs(row for table in home if (master / "orig" / (table + ".json")).is_file()
                              for row in master_rows(master, table)))
        if (master / "orig/Message.json").is_file():
            for group, replies in (("Message", False), ("Reply", True)):
                add(group, pairs(master_rows(master, "Message", replies=replies)))
        if movies is not None:
            for path in movie_tracks(movies):
                add("movie/" + path.stem, {"layout": path.parent.name, "cues": movie_rows(path)})
    if stream.tell() > MAX_PACK:
        raise ValueError("Oversized dialogue subtitle archive")
    return stream.getvalue() if total else b""


def release_asset(output, manifest, repository=None, tag=None):
    if MANIFEST_KEY not in manifest:
        return []
    entry = manifest[MANIFEST_KEY]
    path = output / NAME
    if (not isinstance(entry, dict) or path.is_symlink() or not path.is_file()
            or not 0 < path.stat().st_size <= MAX_PACK
            or entry.get("sha256") != hashlib.sha256(path.read_bytes()).hexdigest()):
        raise ValueError("Invalid dialogue subtitle attachment")
    if repository and entry.get("url") != f"https://github.com/{repository}/releases/download/{tag}/{NAME}":
        raise ValueError("Dialogue subtitles must reference the same immutable text release")
    return [path]
