"""Forced-command endpoint. Accept exactly one length-delimited binary age file."""
import argparse
import hashlib
import os
import re
import signal
import struct
import sys
import tempfile
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path

if os.name == "posix":
    import fcntl


FRAME = struct.Struct("!8sQ32s")
MAGIC = b"KKAGEv1\n"
AGE = b"age-encryption.org/v1\n"
DEFAULT_MAX = 128 * 1024 * 1024
MAX_BYTES = 512 * 1024 * 1024
NAME = re.compile(r"quality-[0-9]{8}T[0-9]{12}Z-([a-f0-9]{64})\.tar\.age")


@contextmanager
def _exclusive(directory):
    # Concurrent forced commands must not race retention or multiply work space.
    if directory.is_symlink() or not directory.is_dir():
        raise ValueError
    if os.name != "posix":  # Local fixture tests. The deployment target is Linux.
        yield None
        return
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield fd
    finally:
        os.close(fd)


def _exact(stream, count):
    data = bytearray()
    while len(data) < count:
        chunk = stream.read(count - len(data))
        if not chunk:
            raise ValueError
        data.extend(chunk)
    return bytes(data)


def _write(stream, target, size, expected):
    prefix = _exact(stream, len(AGE))
    if prefix != AGE:
        raise ValueError
    target.write(prefix)
    digest = hashlib.sha256(prefix)
    remaining = size - len(prefix)
    while remaining:
        block = stream.read(min(remaining, 1024 * 1024))
        if not block:
            raise ValueError
        target.write(block)
        digest.update(block)
        remaining -= len(block)
    if stream.read(1) or digest.digest() != expected:
        raise ValueError
    target.flush()
    os.fsync(target.fileno())


def _matches(file, size, digest):
    if file.stat().st_size != size:
        return False
    check = hashlib.sha256()
    with file.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            check.update(chunk)
    return check.digest() == digest


def receive(stream, directory, keep=48, max_bytes=DEFAULT_MAX):
    if not 1 <= keep <= 512 or not len(AGE) + 32 <= max_bytes <= MAX_BYTES:
        raise ValueError
    with _exclusive(directory) as lock:
        magic, size, digest = FRAME.unpack(_exact(stream, FRAME.size))
        if magic != MAGIC or not len(AGE) + 32 <= size <= max_bytes:
            raise ValueError
        fd, tmp = tempfile.mkstemp(prefix=".incoming-", dir=directory)
        try:
            with os.fdopen(fd, "wb") as staged:
                _write(stream, staged, size, digest)
            # No path, command or retention setting is accepted over the wire.
            with os.scandir(directory) as entries:
                previous = sorted((Path(e.path) for e in entries if NAME.fullmatch(e.name)
                                   and e.is_file(follow_symlinks=False)), reverse=True)
            suffix = "-" + digest.hex() + ".tar.age"
            # An interrupted acknowledgement must not displace another generation.
            duplicate = next((p for p in previous if p.name.endswith(suffix) and _matches(p, size, digest)), None)
            if duplicate is not None:
                previous.remove(duplicate)
            else:
                stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
                os.link(tmp, directory / ("quality-" + stamp + suffix))
            if lock is not None:
                os.fsync(lock)
            for old in previous[keep - 1:]:
                old.unlink()
        finally:
            Path(tmp).unlink(missing_ok=True)
        if lock is not None:
            os.fsync(lock)
    return f"OK {size} {digest.hex()}\n".encode("ascii")


def _timeout(signum, frame):
    raise TimeoutError


def main(argv=None):
    if os.environ.get("SSH_ORIGINAL_COMMAND") or os.environ.get("SSH_TTY") or sys.stdin.isatty():
        print("receive: command or terminal refused", file=sys.stderr)
        return 1
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--dir", type=Path, required=True)
    parser.add_argument("--keep", type=int, default=48)
    parser.add_argument("--max-bytes", type=int, default=DEFAULT_MAX)
    args = parser.parse_args(argv)
    if os.name == "posix":
        signal.signal(signal.SIGALRM, _timeout)
        signal.alarm(180)
    try:
        ack = receive(sys.stdin.buffer, args.dir, args.keep, args.max_bytes)
        sys.stdout.buffer.write(ack)
        sys.stdout.buffer.flush()
    except (ValueError, OSError):
        print("receive: transfer rejected", file=sys.stderr)
        return 1
    finally:
        if os.name == "posix":
            signal.alarm(0)
    return 0


if __name__ == "__main__":
    sys.exit(main())
