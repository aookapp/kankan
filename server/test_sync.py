"""Synthetic SQLite, anonymous temporary files and simulated age/SSH only."""
import argparse
import hashlib
import io
import json
import os
import sqlite3
import stat
import subprocess
import tarfile
import tempfile
import unittest
from contextlib import closing, redirect_stderr, redirect_stdout
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import mock_open, patch

if __package__:
    from . import quality
    from .deploy import receive, replicate, state
else:
    import quality
    from deploy import receive, replicate, state


class StopWatching(Exception):
    pass


def sample(label):
    # Deliberately synthetic bytes, not an implementation of encryption.
    return b"age-encryption.org/v1\n" + hashlib.sha256(label).digest() * 5


def packet(data, *, magic=receive.MAGIC, size=None, digest=None):
    return receive.FRAME.pack(magic, len(data) if size is None else size,
                              digest or hashlib.sha256(data).digest()) + data


class SyncTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.work = self.base / "memory"
        self.vault = self.base / "vault"
        self.work.mkdir()
        self.vault.mkdir()
        self.args = argparse.Namespace(
            mode="once", host="backup-test", age=None, work=self.work, db=self.base / "data.sqlite",
            recipients=self.base / "public.txt", ssh_config=self.base / "isolated.conf",
            max_bytes=receive.DEFAULT_MAX, delay=60)
        self.args.recipients.write_text("# fixture\nage1" + "q" * 58 + "\n", encoding="ascii")
        self.args.ssh_config.write_text("# no real SSH settings", encoding="ascii")
        quality.Store(self.args.db, "a" * 32, "b" * 32)
        self.archives, self.sent, self.calls = [], [], []
        self.after_receive = None
        self.secret = "private_fixture"
        self.stdout, self.stderr = io.StringIO(), io.StringIO()

    def fake_tool(self, command, *, stdin, stdout, stderr, env, timeout, check):
        self.calls.append(command[0])
        self.assertTrue(check)
        self.assertGreater(timeout, 0)
        self.assertEqual(stderr, subprocess.DEVNULL)
        self.assertEqual(set(env), {"PATH", "LC_ALL"})
        self.assertNotIn(self.secret, str(command) + str(env))
        if command[0] == "age":
            self.assertEqual(command, ["age", "-R", str(self.args.recipients.resolve())])
            archive = stdin.read()
            self.archives.append(archive)
            os.write(stdout.fileno(), sample(archive))
        else:
            self.assertEqual(command[0], "ssh")
            self.assertEqual(command[-1], self.args.host)
            self.assertEqual(command[command.index("-F") + 1], str(self.args.ssh_config.resolve()))
            for option in ("-T", "BatchMode=yes", "StrictHostKeyChecking=yes", "ClearAllForwardings=yes"):
                self.assertIn(option, command)
            wire = stdin.read()
            self.sent.append(wire)
            ack = receive.receive(io.BytesIO(wire), self.vault)
            if self.after_receive:
                ack = self.after_receive(ack)
            os.write(stdout.fileno(), ack)
        return subprocess.CompletedProcess(command, 0)

    def invoke(self, *, sleep=None, tool=None):
        with patch.object(replicate, "_tmpfs", return_value=True), \
                patch.object(replicate.subprocess, "run", side_effect=tool or self.fake_tool), \
                redirect_stdout(self.stdout), redirect_stderr(self.stderr):
            replicate.sync(self.args, sleep or (lambda _: self.fail("unexpected delay")))

    def check_private(self):
        self.assertEqual([], list(self.work.iterdir()))
        logs = self.stdout.getvalue() + self.stderr.getvalue()
        for item in (self.secret, str(self.base), "age1qq", "quality.sqlite", "Traceback"):
            self.assertNotIn(item, logs)

    def recovered(self, index):
        target = self.base / str(index)
        target.mkdir()
        with tarfile.open(fileobj=io.BytesIO(self.archives[index])) as archive:
            self.assertEqual(archive.getnames(), ["quality.sqlite", "quality.sqlite.json"])
            for member in archive:
                self.assertTrue(member.isfile())
                self.assertEqual(member.mode, 0o600)
                self.assertFalse(member.uname or member.gname)
                with archive.extractfile(member) as body:
                    (target / member.name).write_bytes(body.read())
        snapshot = target / "quality.sqlite"
        new = target / "restore.sqlite"
        self.assertEqual(state.verify(snapshot), state.restore(snapshot, new))
        with closing(sqlite3.connect(new)) as db:
            return db.execute("SELECT time FROM samples ORDER BY time").fetchall()

    def test_once_uses_only_committed_wal_pages_and_a_two_file_tar(self):
        original = state.backup

        def extra(db, out):
            (out.parent / "not-for-transfer.env").write_text(self.secret, encoding="utf-8")
            return original(db, out)

        with closing(sqlite3.connect(self.args.db)) as writer, \
                patch.object(state, "backup", side_effect=extra):
            writer.execute("INSERT INTO samples VALUES(?,1,1,5,720,480)", (self.secret,))
            writer.commit()
            writer.execute("INSERT INTO samples VALUES('pending',2,1,5,720,480)")
            self.invoke()
        self.assertEqual(self.calls, ["age", "ssh"])
        self.assertEqual(self.recovered(0), [(1,)])
        files = list(self.vault.iterdir())
        self.assertEqual(len(files), 1)
        self.assertRegex(files[0].name, receive.NAME)
        cipher = files[0].read_bytes()
        self.assertEqual(cipher, sample(self.archives[0]))
        self.assertNotIn(self.secret.encode(), cipher)
        self.assertNotIn(b"SQLite format", cipher)
        self.assertEqual(json.loads(self.stdout.getvalue()), {
            "ok": True, "bytes": len(cipher), "sha256": hashlib.sha256(cipher).hexdigest()})
        if os.name == "posix":
            self.assertEqual(stat.S_IMODE(files[0].stat().st_mode), 0o600)
        self.check_private()

    def test_watch_waits_when_idle_merges_writes_and_notices_commits_in_flight(self):
        self.args.mode = "watch"
        delays = []
        with closing(sqlite3.connect(self.args.db)) as writer:
            writer.execute("PRAGMA wal_autocheckpoint=0")

            def add(n):
                writer.execute("INSERT INTO samples VALUES('record',?,1,5,720,480)", (n,))
                writer.commit()

            def after(ack):
                if len(self.sent) == 2:
                    add(4)
                return ack

            def sleep(seconds):
                delays.append(seconds)
                if len(delays) == 2:
                    add(2)
                if len(delays) == 3:
                    add(3)
                if len(delays) == 5:
                    raise StopWatching

            add(1)
            self.after_receive = after
            with self.assertRaises(StopWatching):
                self.invoke(sleep=sleep)
        self.assertEqual(delays, [5, 5, 60, 60, 5])
        self.assertEqual(len(self.archives), 3)
        self.assertEqual(self.recovered(0), [(1,)])
        self.assertEqual(self.recovered(1), [(1,), (2,), (3,)])
        self.assertEqual(self.recovered(2), [(1,), (2,), (3,), (4,)])
        self.check_private()

    def test_lost_ack_and_transport_failure_retry_same_ciphertext_without_new_generation(self):
        self.args.mode = "watch"
        delays = []

        def lost(ack):
            if len(self.sent) == 1:
                raise subprocess.TimeoutExpired(self.secret, 1)
            if len(self.sent) == 2:
                return b"OK 1 wrong\n"
            return ack

        def sleep(seconds):
            delays.append(seconds)
            if len(delays) == 3:
                raise StopWatching

        self.after_receive = lost
        with self.assertRaises(StopWatching):
            self.invoke(sleep=sleep)
        self.assertEqual(delays, [15, 30, 5])
        self.assertEqual(self.calls, ["age", "ssh", "ssh", "ssh"])
        self.assertEqual(len(set(self.sent)), 1)
        self.assertEqual(len(list(self.vault.iterdir())), 1)
        self.assertEqual(len(self.stdout.getvalue().splitlines()), 1)
        self.check_private()

    def test_watch_retries_snapshot_failure_once_never_submits_a_partial_file(self):
        self.args.mode = "watch"
        original = state.backup
        delays = []

        def flaky(db, out):
            if not delays:
                raise sqlite3.OperationalError(self.secret)
            return original(db, out)

        def sleep(seconds):
            delays.append(seconds)
            if len(delays) > 1:
                raise StopWatching

        with patch.object(state, "backup", side_effect=flaky), self.assertRaises(StopWatching):
            self.invoke(sleep=sleep)
        self.assertEqual(delays, [15, 5])
        self.assertEqual(self.calls, ["age", "ssh"])
        self.check_private()

    def test_sender_refuses_unsafe_options_and_failed_encryption(self):
        with patch.object(replicate, "_tmpfs", return_value=False), self.assertRaises(ValueError):
            replicate.sync(self.args)
        for attr, value in (("host", "-invalid"), ("host", "alias command"), ("delay", 29),
                            ("delay", 91), ("max_bytes", 0), ("max_bytes", 1024)):
            with self.subTest(attr=attr, value=value), patch.object(self.args, attr, value), \
                    self.assertRaises(ValueError):
                self.invoke()
        with self.assertRaises(ValueError):
            self.invoke(tool=lambda cmd, **kwargs: kwargs["stdout"].write(b"not ciphertext"))
        self.args.recipients.write_text("unsupported recipient", encoding="ascii")
        with self.assertRaises(ValueError):
            self.invoke()
        self.assertFalse(self.sent)
        self.assertEqual([], list(self.vault.iterdir()))
        self.check_private()

    def test_mount_type_uses_the_deepest_mount_not_just_the_parent(self):
        def escaped(path):
            return str(path.resolve()).replace("\\", "\\134").replace(" ", "\\040")

        child = self.work / "nested storage"
        child.mkdir()
        mounts = ("1 0 0:1 / " + escaped(self.work) + " rw - tmpfs tmpfs rw\n"
                  "2 1 0:2 / " + escaped(child) + " rw - ext4 disk rw\n")
        with patch.object(Path, "open", mock_open(read_data=mounts)):
            self.assertTrue(replicate._tmpfs(self.work))
            self.assertFalse(replicate._tmpfs(child))

    def test_native_hybrid_recipient_requires_modern_age_and_transfers_only_ciphertext(self):
        recipient = "age1pq1" + "q" * 1952
        self.args.recipients.write_text(recipient + "\n", encoding="ascii")
        versions = []

        def modern(command, **kwargs):
            if command == ["age", "--version"]:
                versions.append(command)
                return subprocess.CompletedProcess(command, 0, b"v1.4.0\n")
            return self.fake_tool(command, **kwargs)

        self.invoke(tool=modern)
        self.assertEqual(versions, [["age", "--version"]])
        self.assertEqual(self.calls, ["age", "ssh"])
        self.assertEqual(self.recovered(0), [])
        for bad in (recipient[:-1], recipient + "q", recipient[:62], "age1plugin1" + "q" * 58):
            self.args.recipients.write_text(bad, encoding="ascii")
            with self.assertRaises(ValueError):
                replicate._public_recipients(self.args.recipients)
        self.check_private()

    def test_explicit_age_is_absolute_owned_nonwritable_and_version_checked(self):
        path = self.base / "age"
        info = argparse.Namespace(st_mode=stat.S_IFREG | 0o755, st_uid=0)
        version = subprocess.CompletedProcess([], 0, b"v1.4.0\n")
        with patch.object(os, "geteuid", return_value=10001, create=True), \
                patch.object(Path, "lstat", return_value=info), patch.object(os, "access", return_value=True), \
                patch.object(replicate.subprocess, "run", return_value=version) as call:
            for owner in (0, 10001):
                info.st_uid = owner
                self.assertEqual(replicate._age_binary(path, True), str(path))
                self.assertEqual(call.call_args.args[0], [str(path), "--version"])
            call.reset_mock()
            with self.assertRaises(ValueError):
                replicate._age_binary(Path("relative"), False)
            for bad, uid in ((stat.S_IFREG | 0o775, 0), (stat.S_IFREG | 0o757, 10001),
                             (stat.S_IFREG | 0o755, 10002), (stat.S_IFLNK | 0o755, 0)):
                info.st_mode, info.st_uid = bad, uid
                with self.assertRaises(ValueError):
                    replicate._age_binary(path, True)
            info.st_mode, info.st_uid = stat.S_IFREG | 0o755, 0
            with patch.object(os, "access", return_value=False), self.assertRaises(ValueError):
                replicate._age_binary(path, True)
            call.assert_not_called()
            for text in (b"1.3.9\n", b"not a version", b"v1.4.0-beta"):
                version.stdout = text
                with self.assertRaises(ValueError):
                    replicate._age_binary(path, True)
            version.stdout = b"1.4.1"
            self.assertEqual(replicate._age_binary(path, False), str(path))

    def test_receiver_rejects_invalid_frames_and_preserves_previous_files(self):
        cipher = sample(b"ok")
        receive.receive(io.BytesIO(packet(cipher)), self.vault)
        original = list(self.vault.iterdir())
        for data in (b"", packet(cipher)[:20], packet(cipher)[:-1], packet(cipher) + b"extra",
                     packet(cipher, digest=bytes(32)), packet(cipher, magic=b"badmagic"),
                     packet(cipher, size=0), packet(cipher, size=receive.DEFAULT_MAX + 1),
                     packet(b"-----BEGIN AGE ENCRYPTED FILE-----" + bytes(128)), packet(b"SQLite" * 100)):
            with self.subTest(length=len(data)), self.assertRaises(ValueError):
                receive.receive(io.BytesIO(data), self.vault)
        for options in ({"keep": 0}, {"keep": 513}, {"max_bytes": len(cipher) - 1},
                        {"max_bytes": receive.MAX_BYTES + 1}):
            with self.assertRaises(ValueError):
                receive.receive(io.BytesIO(packet(cipher)), self.vault, **options)
        self.assertEqual(original, list(self.vault.iterdir()))
        self.assertEqual(original[0].read_bytes(), cipher)

    def test_retention_only_prunes_own_generations_after_complete_transfers(self):
        sentinel = self.vault / "quality-other.tar.age"
        sentinel.write_bytes(b"unrelated")
        directory = self.vault / ("quality-20000101T000000000000Z-" + "0" * 64 + ".tar.age")
        directory.mkdir()
        clock = datetime(2026, 1, 1, tzinfo=timezone.utc)
        with patch.object(receive, "datetime") as dt:
            dt.now.side_effect = (clock + timedelta(seconds=i) for i in range(4))
            for n in range(4):
                data = sample(bytes([n]))
                ack = receive.receive(io.BytesIO(packet(data)), self.vault, keep=2)
                self.assertEqual(ack, f"OK {len(data)} {hashlib.sha256(data).hexdigest()}\n".encode())
            receive.receive(io.BytesIO(packet(data)), self.vault, keep=2)
        self.assertTrue(directory.is_dir())
        self.assertEqual(sentinel.read_bytes(), b"unrelated")
        copies = [p.read_bytes() for p in sorted(self.vault.iterdir()) if p.is_file() and p != sentinel]
        self.assertEqual(copies, [sample(b"\x02"), sample(b"\x03")])

    def test_forced_command_never_accepts_remote_commands_or_pty(self):
        for env in ({"SSH_ORIGINAL_COMMAND": self.secret}, {"SSH_TTY": self.secret}):
            with patch.dict(os.environ, env, clear=True), redirect_stderr(self.stderr):
                self.assertEqual(receive.main(["--dir", str(self.vault)]), 1)
        self.assertEqual([], list(self.vault.iterdir()))
        self.check_private()


if __name__ == "__main__":
    unittest.main()
