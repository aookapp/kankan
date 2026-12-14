"""Only generated, local SQLite fixtures. No deployment, network or user data."""
import hashlib
import json
import os
import sqlite3
import stat
import subprocess
import sys
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

if __package__:
    from . import quality
    from .deploy import state
else:
    import quality
    from deploy import state


class StateTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.live = self.root / "live#1.sqlite"
        self.snap = self.root / "snapshot.sqlite"
        self.meta = self.root / "snapshot.sqlite.json"
        self.new = self.root / "recovered.sqlite"
        self.store(self.live)

    @staticmethod
    def store(path):
        quality.Store(path, "a" * 32, "b" * 32)

    def cli(self, *args, ok=True):
        run = subprocess.run([sys.executable, "-B", state.__file__, *map(str, args)],
                             capture_output=True, text=True, timeout=20)
        self.assertEqual(run.returncode, 0 if ok else 1, run.stderr)
        self.assertNotIn("private_fixture", run.stderr + run.stdout)
        self.assertNotIn(str(self.root), run.stderr + run.stdout)
        if ok:
            self.assertEqual("", run.stderr)
            result = json.loads(run.stdout)
            self.assertTrue(result["ok"])
            self.assertEqual(args[0], result["action"])
            return result
        self.assertEqual("", run.stdout)
        self.assertNotIn("Traceback", run.stderr)

    def clean(self):
        self.assertEqual([], list(self.root.glob(".kankan-*")))

    def test_online_wal_committed_only_and_service_can_start_after_transfer(self):
        with closing(sqlite3.connect(self.live)) as writer:
            writer.execute("PRAGMA wal_autocheckpoint=0")
            writer.execute("INSERT INTO samples VALUES('private_fixture',1,1,5,720,480)")
            writer.execute("INSERT INTO regional_salts VALUES(5,?)", (b"private_fixture",))
            writer.execute("INSERT INTO regional_votes VALUES('test','fixture',5,?,1,1,1,3)",
                           (b"private_fixture",))
            writer.commit()
            self.assertGreater(Path(str(self.live) + "-wal").stat().st_size, 0)
            # A naïve copy of just the live main file would miss the commit.
            with closing(sqlite3.connect(self.live.as_uri() + "?immutable=1", uri=True)) as bare:
                self.assertEqual(0, bare.execute("SELECT count(*) FROM samples").fetchone()[0])
            writer.execute("INSERT INTO samples VALUES('uncommitted',2,1,5,720,480)")
            info = self.cli("backup", "--db", self.live, "--out", self.snap)
            self.assertEqual(("wal",), writer.execute("PRAGMA journal_mode").fetchone())
            writer.rollback()
        self.assertEqual("regional", info["schema"])
        self.assertEqual(hashlib.sha256(self.snap.read_bytes()).hexdigest(), info["sha256"])
        self.assertEqual(self.snap.stat().st_size, info["bytes"])
        self.assertNotIn("private_fixture", self.meta.read_text(encoding="utf-8"))
        self.assertEqual({"format", "schema", "bytes", "sha256", "created_utc"},
                         set(json.loads(self.meta.read_bytes())))
        # Only the two portable files travel to the second host.
        target = self.root / "host 2"
        target.mkdir()
        moved = target / "moved.sqlite"
        moved.write_bytes(self.snap.read_bytes())
        (target / "moved.sqlite.json").write_bytes(self.meta.read_bytes())
        self.assertEqual(info["sha256"], self.cli("verify", "--backup", moved)["sha256"])
        self.cli("restore", "--backup", moved, "--out", self.new)
        self.assertEqual(self.snap.read_bytes(), self.new.read_bytes())
        self.assertEqual(2, len(list(target.iterdir())))
        if os.name == "posix":
            for path in (self.snap, self.meta, self.new):
                self.assertEqual(0o600, stat.S_IMODE(path.stat().st_mode))
        with closing(sqlite3.connect(self.new)) as db:
            self.assertEqual(("delete",), db.execute("PRAGMA journal_mode").fetchone())
            self.assertEqual([("private_fixture",)], db.execute("SELECT id FROM samples").fetchall())
            self.assertEqual([(b"private_fixture",)], db.execute("SELECT salt FROM regional_salts").fetchall())
            self.assertEqual([(b"private_fixture",)], db.execute("SELECT voter FROM regional_votes").fetchall())
        self.store(self.new)
        with closing(sqlite3.connect(self.new)) as db:
            self.assertEqual(("wal",), db.execute("PRAGMA journal_mode").fetchone())
        self.clean()

    def test_concurrent_wal_commit_does_not_split_a_snapshot(self):
        connect = sqlite3.connect
        with closing(connect(self.live)) as writer:
            writer.execute("INSERT INTO samples VALUES('before',1,1,5,720,480)")
            writer.commit()

            class InterleavedReader(sqlite3.Connection):
                def backup(self, *args, **kwargs):
                    writer.execute("INSERT INTO samples VALUES('later',2,1,5,720,480)")
                    writer.execute("INSERT INTO http_samples VALUES('later',2,1,200,5)")
                    writer.commit()
                    return super().backup(*args, **kwargs)

            def open_db(path, **kwargs):
                if kwargs.get("uri") and "immutable=1" not in str(path):
                    kwargs["factory"] = InterleavedReader
                return connect(path, **kwargs)

            with patch.object(state.sqlite3, "connect", side_effect=open_db):
                state.backup(self.live, self.snap)
            self.assertEqual(2, writer.execute("SELECT count(*) FROM samples").fetchone()[0])
        with closing(connect(self.snap)) as db:
            self.assertEqual([("before",)], db.execute("SELECT id FROM samples").fetchall())
            self.assertEqual(0, db.execute("SELECT count(*) FROM http_samples").fetchone()[0])

    def test_each_historical_schema_restores_without_a_destructive_upgrade(self):
        tables = ["samples", "community", "http_samples", "http_community",
                  "regional_salts", "regional_votes"]
        for count, version in ((6, "regional"), (4, "http"), (2, "playback"), (1, "samples")):
            with self.subTest(version=version):
                with closing(sqlite3.connect(self.live)) as db:
                    for name in tables[count:]:
                        db.execute(f"DROP TABLE IF EXISTS {name}")
                snap = self.root / (version + ".sqlite")
                new = self.root / (version + "-restored.sqlite")
                expected = state.backup(self.live, snap)
                self.assertEqual(version, expected["schema"])
                self.assertEqual(expected, state.verify(snap))
                self.assertEqual(expected, state.restore(snap, new))
                self.assertEqual(snap.read_bytes(), new.read_bytes())
                self.store(new)
        self.clean()

    def test_rejects_unrecognized_and_partially_migrated_schemas(self):
        for i, sql in enumerate((
                "DROP TABLE regional_votes",
                "ALTER TABLE samples RENAME COLUMN firstMs TO delay",
                "DROP TABLE regional_salts; CREATE TABLE regional_salts(slot INTEGER, salt BLOB NOT NULL)",
                "CREATE TABLE unrelated(id TEXT)",
                "CREATE VIEW unrelated AS SELECT 1",
                "CREATE TRIGGER unexpected AFTER DELETE ON samples BEGIN SELECT 1; END",
                "DROP TABLE regional_votes; CREATE TABLE regional_votes("
                "area TEXT NOT NULL,id TEXT NOT NULL,slot INTEGER NOT NULL,voter BLOB NOT NULL,"
                "received INTEGER NOT NULL,observed INTEGER NOT NULL,ok INTEGER NOT NULL,ms INTEGER NOT NULL,"
                "PRIMARY KEY(slot,id,voter)) WITHOUT ROWID")):
            with self.subTest(index=i):
                db_path = self.root / f"bad{i}.sqlite"
                self.store(db_path)
                with closing(sqlite3.connect(db_path)) as db:
                    db.executescript(sql)
                with self.assertRaises(state.StateError):
                    state.backup(db_path, self.snap)
                self.assertFalse(self.snap.exists())
                self.assertFalse(self.meta.exists())
                self.clean()

    def test_missing_or_invalid_source_cannot_create_a_snapshot(self):
        bad = self.root / "private_fixture.db"
        self.cli("backup", "--db", bad, "--out", self.snap, ok=False)
        self.assertFalse(bad.exists())
        bad.write_bytes(b"private_fixture")
        self.cli("backup", "--db", bad, "--out", self.snap, ok=False)
        self.assertFalse(self.meta.exists())
        self.assertFalse(self.snap.exists())
        self.clean()

    def test_existing_files_and_orphan_sidecars_are_not_overwritten(self):
        state.backup(self.live, self.snap)
        for path in (self.snap, self.meta, self.live):
            before = path.read_bytes()
            with self.assertRaises(state.StateError):
                state.restore(self.snap, path)
            self.assertEqual(before, path.read_bytes())
        with self.assertRaises(state.StateError):
            state.backup(self.live, self.live)
        for suffix in ("", ".json", "-wal", "-shm", "-journal"):
            with self.subTest(suffix=suffix):
                name = Path(str(self.new) + suffix)
                name.write_bytes(b"existing")
                with self.assertRaises(state.StateError):
                    state.backup(self.live, self.new)
                if suffix != ".json":
                    with self.assertRaises(state.StateError):
                        state.restore(self.snap, self.new)
                self.assertEqual(b"existing", name.read_bytes())
                name.unlink()
        self.clean()

    def test_racing_creator_wins_and_incomplete_pair_is_removed(self):
        link = os.link

        def compete(src, dst):
            if dst in (self.snap, self.new):
                dst.write_bytes(b"another process")
            return link(src, dst)

        with patch.object(state.os, "link", side_effect=compete):
            with self.assertRaises(FileExistsError):
                state.backup(self.live, self.snap)
        self.assertFalse(self.meta.exists())
        self.assertEqual(b"another process", self.snap.read_bytes())
        self.snap.unlink()
        state.backup(self.live, self.snap)
        with patch.object(state.os, "link", side_effect=compete):
            with self.assertRaises(FileExistsError):
                state.restore(self.snap, self.new)
        self.assertEqual(b"another process", self.new.read_bytes())
        self.clean()

    def test_damage_and_bad_manifest_never_publish_restored_files(self):
        info = state.backup(self.live, self.snap)
        raw = self.snap.read_bytes()
        self.snap.write_bytes(raw[:-1] + bytes([raw[-1] ^ 1]))
        for action in (state.verify, lambda path: state.restore(path, self.new)):
            with self.assertRaisesRegex(state.StateError, "checksum"):
                action(self.snap)
        self.snap.write_bytes(raw)
        for change in ({"bytes": True}, {"schema": "http"}, {"created_utc": "impossible"},
                       {"unknown": 1}, {"format": "future"}, {"sha256": "C" * 64}):
            with self.subTest(field=next(iter(change))):
                self.meta.write_text(json.dumps({**info, **change}), encoding="utf-8")
                with self.assertRaises((state.StateError, ValueError)):
                    state.restore(self.snap, self.new)
        for raw_meta in (b"{}", b"x" * 4097, b'{"a":1,"a":2}', b"\xff"):
            self.meta.write_bytes(raw_meta)
            with self.assertRaises((state.StateError, ValueError)):
                state.verify(self.snap)
        self.meta.unlink()
        self.cli("restore", "--backup", self.snap, "--out", self.new, ok=False)
        self.assertFalse(self.new.exists())
        self.clean()

    def test_integrity_check_catches_missing_index_entries_even_with_recomputed_hash(self):
        with closing(sqlite3.connect(self.live)) as db, db:
            db.execute("INSERT INTO samples VALUES('private_fixture',1,1,5,720,480)")
        info = state.backup(self.live, self.snap)
        with closing(sqlite3.connect(self.snap)) as db:
            page = db.execute("SELECT rootpage FROM sqlite_master WHERE name='by_time'").fetchone()[0]
            size = db.execute("PRAGMA page_size").fetchone()[0]
        # Simulate damaged index contents without changing the schema itself.
        with self.snap.open("r+b") as stream:
            stream.seek((page - 1) * size + 3)
            stream.write(b"\x00\x00")
        info["sha256"] = hashlib.sha256(self.snap.read_bytes()).hexdigest()
        self.meta.write_text(json.dumps(info), encoding="utf-8")
        with self.assertRaisesRegex(state.StateError, "integrity"):
            state.verify(self.snap)
        self.cli("restore", "--backup", self.snap, "--out", self.new, ok=False)
        self.assertFalse(self.new.exists())
        self.clean()

    def test_offline_checks_reject_extra_journals_and_symbolic_links(self):
        state.backup(self.live, self.snap)
        for suffix in ("-wal", "-shm", "-journal"):
            extra = Path(str(self.snap) + suffix)
            extra.write_bytes(b"unexpected")
            with self.assertRaises(state.StateError):
                state.verify(self.snap)
            with self.assertRaises(state.StateError):
                state.restore(self.snap, self.new)
            extra.unlink()
        try:
            self.new.symlink_to(self.root / "nonexistent")
        except OSError:
            if os.name == "nt":
                return  # Windows may not grant symlink creation.
            raise
        with self.assertRaises(state.StateError):
            state.restore(self.snap, self.new)
        self.assertTrue(self.new.is_symlink())

    def test_a_wal_main_file_without_its_wal_is_not_a_portable_snapshot(self):
        info = state.backup(self.live, self.snap)
        with closing(sqlite3.connect(self.live)) as writer:
            writer.execute("INSERT INTO samples VALUES('private_fixture',1,1,5,720,480)")
            writer.commit()
            main_only = self.live.read_bytes()
            self.assertEqual(b"\x02\x02", main_only[18:20])
            self.snap.write_bytes(main_only)
        info.update(bytes=len(main_only), sha256=hashlib.sha256(main_only).hexdigest())
        self.meta.write_text(json.dumps(info), encoding="utf-8")
        with self.assertRaisesRegex(state.StateError, "standalone"):
            state.verify(self.snap)
        with self.assertRaisesRegex(state.StateError, "standalone"):
            state.restore(self.snap, self.new)
        self.assertFalse(self.new.exists())
        self.clean()


if __name__ == "__main__":
    unittest.main()
