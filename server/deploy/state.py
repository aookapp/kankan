"""Online SQLite snapshot and offline verification for the Kankan quality service.

Transfer the snapshot and its .json manifest together in an authenticated,
encrypted archive. A SHA-256 digest detects damage, not a forged archive.
All destinations must be new files in an existing private directory.
"""
import argparse
import hashlib
import json
import os
import re
import sqlite3
import stat
import sys
import tempfile
import time
from contextlib import closing, contextmanager
from datetime import datetime, timezone
from pathlib import Path


FORMAT = "kankan-quality-v1"
SIDECARS = ("-journal", "-wal", "-shm")
VIDEO = "id time ok firstMs width height"
HTTP = "id time ok status responseMs"
AREA = "profile region carrier "
# Column order matters: the service inserts complete positional rows.
TABLES = {
    "samples": (VIDEO, "id time"),
    "community": (AREA + VIDEO, AREA + "id time"),
    "http_samples": (HTTP, "id time"),
    "http_community": (AREA + HTTP, AREA + "id time"),
    "regional_salts": ("slot salt", "slot"),
    "regional_votes": ("area id slot voter received observed ok ms", "slot id voter"),
}
VERSIONS = {1: "samples", 2: "playback", 4: "http", 6: "regional"}
# Python 3.10 lacks some named SQLite result codes.
BUSY = (getattr(sqlite3, "SQLITE_BUSY", 5), getattr(sqlite3, "SQLITE_LOCKED", 6))


class StateError(Exception):
    """Only fixed, non-sensitive messages are printed by the CLI."""


def _regular(path):
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode):
        raise StateError("expected a regular file")
    return info.st_size


def _manifest(path):
    return path.with_name(path.name + ".json")


def _standalone(path):
    if any(os.path.lexists(str(path) + suffix) for suffix in SIDECARS):
        raise StateError("unexpected SQLite sidecar")


def _new(path):
    if os.path.lexists(path) or path.name.lower().endswith(SIDECARS):
        raise StateError("destination exists or is reserved")
    _standalone(path)


@contextmanager
def _stage(directory):
    fd, name = tempfile.mkstemp(dir=directory, prefix=".kankan-", suffix=".tmp")
    path = Path(name)
    try:
        try:
            if os.name == "posix":
                os.fchmod(fd, 0o600)
        finally:
            os.close(fd)
        yield path
    finally:
        for suffix in (*SIDECARS, ""):
            Path(name + suffix).unlink(missing_ok=True)


def _publish(stage, target):
    # Atomic create-if-absent on the same filesystem, even if another process
    # won the race after _new(). Never fall back to replacing a live database.
    _new(target)
    os.link(stage, target)


def _sync_directory(directory):
    if os.name == "posix":
        fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


@contextmanager
def _reader(path, *, frozen=False):
    # immutable=1 would miss committed WAL pages on the live server.
    options = "?mode=ro&immutable=1" if frozen else "?mode=ro"
    with closing(sqlite3.connect(path.absolute().as_uri() + options, uri=True)) as db:
        db.execute("PRAGMA trusted_schema=OFF")
        db.execute("PRAGMA query_only=ON")
        yield db


def _snapshot(source, stage):
    _regular(source)
    with _reader(source) as live, closing(sqlite3.connect(stage)) as dest:
        # Hold one consistent snapshot while writers continue committing to WAL.
        live.execute("BEGIN")
        live.execute("SELECT 1 FROM sqlite_master LIMIT 1").fetchone()
        last_progress = time.monotonic()

        def progress(status, remaining, total):
            nonlocal last_progress
            if (status & 0xff) in BUSY:
                if time.monotonic() - last_progress > 30:
                    raise StateError("database busy")
            else:
                last_progress = time.monotonic()

        live.backup(dest, pages=256, progress=progress, sleep=0.05)
        live.rollback()
        # Only the private copy changes journal mode. No WAL/SHM files need
        # to be transported. The service enables WAL on its next startup.
        if dest.execute("PRAGMA journal_mode=DELETE").fetchone() != ("delete",):
            raise StateError("snapshot cannot be made standalone")
    with stage.open("r+b") as stream:
        os.fsync(stream.fileno())


def _schema(db):
    objects = db.execute("SELECT type,name FROM sqlite_master "
                         "WHERE type!='index' AND name NOT GLOB 'sqlite_*'").fetchall()
    version = VERSIONS.get(len(objects))
    names = list(TABLES)[:len(objects)]
    if not version or set(objects) != {("table", name) for name in names}:
        raise StateError("unsupported quality schema")
    for name in names:
        columns, key = (part.split() for part in TABLES[name])
        expected = []
        for column in columns:
            kind = "INTEGER"
            if column in ("profile", "region", "carrier", "area", "id"):
                kind = "TEXT"
            elif column in ("salt", "voter"):
                kind = "BLOB"
            required = int((name, column) != ("regional_salts", "slot"))
            expected.append((column, kind, required, key.index(column) + 1 if column in key else 0))
        actual = [(row[1], row[2].upper(), row[3], row[5])
                  for row in db.execute(f"PRAGMA table_info({name})")]
        if actual != expected:
            raise StateError("unsupported quality columns or primary key")
    if version == "regional":
        unique = [row[1] for row in db.execute("PRAGMA index_list(regional_votes)")
                  if row[2] and not row[4]]
        if not any([row[0] for row in db.execute(
                "SELECT name FROM pragma_index_info(?) ORDER BY seqno", (index,))]
                == ["area", "id", "observed"] for index in unique):
            raise StateError("missing regional vote uniqueness")
    return version


def _inspect(path):
    _standalone(path)
    # A copied WAL-mode main file can pass integrity_check even when its
    # latest commits were left behind in the WAL. Our snapshots use format 1
    # in both SQLite header journal-version fields before leaving the host.
    with path.open("rb") as stream:
        if stream.read(20)[18:20] != b"\x01\x01":
            raise StateError("not a standalone snapshot")
    with _reader(path, frozen=True) as db:
        version = _schema(db)
        if db.execute("PRAGMA integrity_check(1)").fetchone() != ("ok",):
            raise StateError("SQLite integrity check failed")
    return version


def _digest(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while block := stream.read(1024 * 1024):
            digest.update(block)
    return digest.hexdigest()


def _unique_fields(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise StateError("duplicate manifest field")
    return result


def _metadata(path):
    _standalone(path)
    size = _regular(path)
    manifest = _manifest(path)
    if _regular(manifest) > 4096:
        raise StateError("invalid manifest")
    with manifest.open("rb") as stream:
        data = json.loads(stream.read(4097).decode("utf-8"), object_pairs_hook=_unique_fields)
    if (not isinstance(data, dict) or set(data) != {"format", "created_utc", "schema", "bytes", "sha256"}
            or data["format"] != FORMAT or data["schema"] not in VERSIONS.values()
            or type(data["bytes"]) is not int or data["bytes"] != size or size <= 0
            or not isinstance(data["sha256"], str) or not re.fullmatch("[0-9a-f]{64}", data["sha256"])
            or not isinstance(data["created_utc"], str)):
        raise StateError("invalid manifest or snapshot size")
    datetime.strptime(data["created_utc"], "%Y-%m-%dT%H:%M:%SZ")
    return data


def _check(path, data):
    if _regular(path) != data["bytes"] or _digest(path) != data["sha256"]:
        raise StateError("checksum mismatch")
    if _inspect(path) != data["schema"]:
        raise StateError("snapshot schema mismatch")


def backup(db, out):
    manifest = _manifest(out)
    _new(out)
    _new(manifest)
    with _stage(out.parent) as stage, _stage(out.parent) as meta:
        _snapshot(db, stage)
        data = {"format": FORMAT, "schema": _inspect(stage), "bytes": _regular(stage),
                "created_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "sha256": _digest(stage)}
        with meta.open("w", encoding="utf-8", newline="\n") as stream:
            json.dump(data, stream, sort_keys=True)
            stream.write("\n")
            stream.flush()
            os.fsync(stream.fileno())
        # Publish the snapshot last, so its appearance signals a complete pair.
        _publish(meta, manifest)
        try:
            _publish(stage, out)
        except BaseException:
            if os.path.samestat(meta.stat(), manifest.lstat()):
                manifest.unlink()
            raise
    _sync_directory(out.parent)
    return data


def verify(backup_file):
    data = _metadata(backup_file)
    _check(backup_file, data)
    return data


def restore(backup_file, out):
    _new(out)
    data = _metadata(backup_file)
    with _stage(out.parent) as stage:
        with backup_file.open("rb") as src, stage.open("wb") as dst:
            while block := src.read(1024 * 1024):
                dst.write(block)
            dst.flush()
            os.fsync(dst.fileno())
        # Verify the bytes actually staged, not a previous read of the source.
        _check(stage, data)
        _standalone(backup_file)
        _publish(stage, out)
    _sync_directory(out.parent)
    return data


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("backup", "verify", "restore"):
        cmd = commands.add_parser(name, allow_abbrev=False)
        cmd.add_argument("--db" if name == "backup" else "--backup", type=Path, required=True)
        if name != "verify":
            cmd.add_argument("--out", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        if args.command == "backup":
            data = backup(args.db, args.out)
        elif args.command == "restore":
            data = restore(args.backup, args.out)
        else:
            data = verify(args.backup)
    except StateError as exc:
        print("state:", exc, file=sys.stderr)
        return 1
    except (OSError, sqlite3.Error, ValueError, RecursionError, OverflowError):
        print("state: file, SQLite or manifest validation failed", file=sys.stderr)
        return 1
    print(json.dumps({"ok": True, "action": args.command, **data}, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
