"""Send a one-way encrypted snapshot once or whenever the SQLite files change."""
import argparse
import hashlib
import json
import os
import re
import signal
import sqlite3
import stat
import struct
import subprocess
import sys
import tarfile
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path

if __package__:
    from . import state
else:
    import state


FRAME = struct.Struct("!8sQ32s")
MAGIC = b"KKAGEv1\n"
AGE = b"age-encryption.org/v1\n"
MAX_BYTES = 512 * 1024 * 1024
TOOLS_ENV = {"PATH": "/usr/bin:/bin", "LC_ALL": "C"}
ERRORS = (OSError, ValueError, sqlite3.Error, state.StateError, tarfile.TarError, subprocess.SubprocessError)


def _tmpfs(path):
    # Prefer the deepest mount, including a nested non-tmpfs bind mount.
    current = path.resolve(strict=True)
    with Path("/proc/self/mountinfo").open(encoding="utf-8", errors="surrogateescape") as mounts:
        types = {}
        for row in mounts:
            head, sep, tail = row.partition(" - ")
            if sep:
                mount = re.sub(r"\\([0-7]{3})", lambda m: chr(int(m[1], 8)), head.split()[4])
                types[Path(mount)] = tail.split()[0]
    for parent in (current, *current.parents):
        if parent in types:
            return types[parent] == "tmpfs"
    return False


def _validate(args):
    if (not 30 <= args.delay <= 90 or not len(AGE) + 32 <= args.max_bytes <= MAX_BYTES
            or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}", args.host)
            or not args.work.is_dir() or not _tmpfs(args.work)
            or not args.ssh_config.is_file() or not args.recipients.is_file()):
        raise ValueError


def _public_recipients(file):
    # Native X25519 or age 1.4 hybrid public recipients only. Let age perform
    # checksum and key validation. Never invoke a plugin or use an identity.
    with file.open("rb") as stream:
        contents = stream.read(16385)
    lines = [s.strip() for s in contents.splitlines() if s.strip() and not s.lstrip().startswith(b"#")]
    if (len(contents) > 16384 or not lines
            or not all(re.fullmatch(rb"age1(?:[02-9a-z]{58}|pq1[02-9a-z]{1952})", line) for line in lines)):
        raise ValueError
    return any(line.startswith(b"age1pq1") for line in lines)


def _age_binary(custom, pq):
    command = "age"
    if custom is not None:
        if not custom.is_absolute() or not hasattr(os, "geteuid"):
            raise ValueError
        info = custom.lstat()
        if (not stat.S_ISREG(info.st_mode) or info.st_uid not in (0, os.geteuid())
                or info.st_mode & 0o022 or not os.access(custom, os.X_OK)):
            raise ValueError
        command = str(custom)
    if custom is not None or pq:
        version = subprocess.run([command, "--version"], stdin=subprocess.DEVNULL,
                                 stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True,
                                 env=TOOLS_ENV, timeout=10).stdout.strip()
        match = re.fullmatch(rb"(?:age\s+)?v?(\d+)\.(\d+)\.(\d+)", version)
        if not match or tuple(map(int, match.groups())) < (1, 4, 0):
            raise ValueError
    return command


def fingerprint(path):
    def signature(file, wal=False):
        try:
            info = file.lstat()
        except FileNotFoundError:
            if wal:
                return None
            raise
        if not stat.S_ISREG(info.st_mode):
            raise ValueError
        if wal and not info.st_size:
            return None
        return info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns

    return signature(path), signature(Path(str(path) + "-wal"), True)


def _archive(args, stream):
    with tempfile.TemporaryDirectory(prefix=".quality-", dir=args.work) as directory:
        db = Path(directory) / "quality.sqlite"
        info = state.backup(args.db, db)
        if info["bytes"] >= args.max_bytes:
            raise ValueError
        with tarfile.open(fileobj=stream, mode="w", format=tarfile.USTAR_FORMAT) as tar:
            # Never walk a directory or include service configuration.
            for name in ("quality.sqlite", "quality.sqlite.json"):
                source = Path(directory) / name
                entry = tarfile.TarInfo(name)
                entry.size = source.stat().st_size
                entry.mode = 0o600
                with source.open("rb") as data:
                    tar.addfile(entry, data)
        if stream.tell() >= args.max_bytes:
            raise ValueError
    stream.seek(0)


@contextmanager
def _encrypted(args):
    age = _age_binary(args.age, _public_recipients(args.recipients))
    with tempfile.TemporaryFile(dir=args.work) as wire:
        wire.write(bytes(FRAME.size))
        wire.flush()
        with tempfile.TemporaryFile(dir=args.work) as plain:
            _archive(args, plain)
            subprocess.run([age, "-R", str(args.recipients.resolve(strict=True))],
                           stdin=plain, stdout=wire, stderr=subprocess.DEVNULL, check=True,
                           env=TOOLS_ENV, timeout=180)
        size = wire.seek(0, os.SEEK_END) - FRAME.size
        wire.seek(FRAME.size)
        if not len(AGE) + 32 <= size <= args.max_bytes or wire.read(len(AGE)) != AGE:
            raise ValueError
        digest = hashlib.sha256(AGE)
        while block := wire.read(1024 * 1024):
            digest.update(block)
        wire.seek(0)
        wire.write(FRAME.pack(MAGIC, size, digest.digest()))
        wire.flush()
        yield wire, size, digest.hexdigest()


def _send(args, wire, size, digest):
    wire.seek(0)
    command = ["ssh", "-T", "-F", str(args.ssh_config.resolve(strict=True)), "-S", "none",
               "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes",
               "-o", "ClearAllForwardings=yes", "-o", "ForwardAgent=no", "-o", "ForwardX11=no",
               "-o", "PermitLocalCommand=no", "-o", "ConnectTimeout=15",
               "-o", "ServerAliveInterval=15", "-o", "ServerAliveCountMax=3", args.host]
    with tempfile.TemporaryFile(dir=args.work) as reply:
        subprocess.run(command, stdin=wire, stdout=reply, stderr=subprocess.DEVNULL,
                       check=True, env=TOOLS_ENV, timeout=210)
        reply.seek(0)
        if reply.read(128) != f"OK {size} {digest}\n".encode("ascii"):
            raise ValueError
    print(json.dumps({"ok": True, "bytes": size, "sha256": digest}), flush=True)


def _retry(seconds, sleep):
    print(f"replicate: retry in {seconds}s", file=sys.stderr, flush=True)
    sleep(seconds)
    return min(seconds * 2, 300)


def sync(args, sleep=time.sleep):
    _validate(args)
    watch = args.mode == "watch"
    previous = None
    retry = 15
    while True:
        try:
            current = fingerprint(args.db)
            if previous == current:
                retry = 15
                sleep(5)
                continue
            if previous is not None and retry == 15:
                # One window from the first change. Continuous writes cannot
                # postpone a snapshot indefinitely.
                sleep(args.delay)
                current = fingerprint(args.db)
                if previous == current:
                    continue
            with _encrypted(args) as (wire, size, digest):
                while True:
                    try:
                        _send(args, wire, size, digest)
                        break
                    except ERRORS:
                        if not watch:
                            raise
                        # Keep the exact ciphertext until acknowledged.
                        retry = _retry(retry, sleep)
            if not watch:
                return
            # A change committed during backup or transfer is still pending.
            previous = current
            retry = 15
        except ERRORS:
            if not watch:
                raise
            retry = _retry(retry, sleep)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("mode", choices=("once", "watch"))
    parser.add_argument("--db", type=Path, required=True)
    parser.add_argument("--recipients", type=Path, required=True)
    parser.add_argument("--ssh-config", type=Path, required=True)
    parser.add_argument("--host", required=True)
    parser.add_argument("--age", type=Path, help="absolute path to a trusted age 1.4.0+ executable")
    parser.add_argument("--work", type=Path, default=Path("/dev/shm"))
    parser.add_argument("--delay", type=int, default=60)
    parser.add_argument("--max-bytes", type=int, default=128 * 1024 * 1024)
    args = parser.parse_args(argv)
    try:
        sync(args)
    except ERRORS:
        print("replicate: invalid settings or snapshot transfer failed", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    sys.exit(main())
