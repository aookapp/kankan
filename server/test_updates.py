"""Exercise the same HTTP contract as the Android update reader, using synthetic files."""

from http.client import HTTPConnection
from pathlib import Path
import tempfile
import threading
import unittest

from updates import UpdateServer


PLAYER = "KankanLive/2.1.1"


class UpdateTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.server = UpdateServer(self.root, "org.example.player", 0)
        self.addCleanup(self.server.server_close)
        worker = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.02})
        worker.start()
        self.addCleanup(worker.join, 5)
        self.addCleanup(self.server.shutdown)

    def request(self, route, agent=PLAYER, method="GET", headers=None):
        conn = HTTPConnection(*self.server.server_address, timeout=5)
        try:
            extra = headers or {}
            conn.putrequest(method, route, skip_host="Host" in extra)
            if agent is not None:
                conn.putheader("User-Agent", agent)
            for name, value in extra.items():
                conn.putheader(name, value)
            conn.endheaders()
            response = conn.getresponse()
            return response.status, response.headers, response.read()
        finally:
            conn.close()

    def test_only_one_application_on_loopback(self):
        self.assertEqual(self.server.server_address[0], "127.0.0.1")
        for invalid in ("", "player", "org..player", "demo/path", "org.example-1"):
            with self.assertRaises(ValueError):
                UpdateServer(self.root, invalid, 0)
        other = "org.example.other.json"
        (self.root / other).write_bytes(b"{}")
        self.assertEqual(self.request("/updates/" + other)[::2], (404, b""))
        with UpdateServer(self.root, "org.example.other", 0) as second:
            self.assertIsNotNone(second.resource("/updates/" + other))
            self.assertIsNone(second.resource("/updates/org.example.player.json"))

    def test_manifest_and_installer_are_full_responses(self):
        for name, body, media in (
            ("org.example.player.json", b'{"versionCode":29}', "application/json"),
            ("org.example.player-29.apk", b"PK\x03\x04" + b"x" * 70000,
             "application/vnd.android.package-archive"),
        ):
            (self.root / name).write_bytes(body)
            url = "/updates/" + name
            for ua in ("KankanLive/2.1.1", "KankanLive/2.1.2", "KankanLive/Android"):
                for method in ("GET", "HEAD"):
                    status, headers, data = self.request(url, ua, method, {"Range": "bytes=0-3"})
                    self.assertEqual(status, 200)
                    self.assertEqual(headers.get_content_type(), media)
                    self.assertEqual(headers["Cache-Control"], "private, no-store")
                    self.assertEqual(int(headers["Content-Length"]), len(body))
                    self.assertNotIn("Content-Range", headers)
                    self.assertNotIn("Content-Encoding", headers)
                    self.assertEqual(data, body if method == "GET" else b"")
            for ua in (None, "", "Example/1.0",
                       "KankanLive/2.1", "KankanLive/2.1.1beta", "kankanlive/2.1.1"):
                self.assertEqual(self.request(url, ua)[::2], (403, b""))
            self.assertEqual(self.request(url, headers={"User-Agent": PLAYER})[::2], (403, b""))
            for suffix in ("?", "?v=29", "/", ".bak"):
                self.assertEqual(self.request(url + suffix)[::2], (404, b""))
            for method in ("PUT", "POST", "DELETE"):
                self.assertEqual(self.request(url, method=method)[::2], (405, b""))

    def test_unknown_files_and_version_numbers(self):
        name = "org.example.player.json"
        self.assertEqual(self.request("/updates/" + name)[::2], (404, b""))
        for invalid in ("org.example.player.community.json", "org.example.player-0.apk",
                        "org.example.player-029.apk", "org.example.player-2147483648.apk",
                        "org.example.player-2.1.3.apk", "org.example.player.community-29.apk"):
            (self.root / invalid).write_bytes(b"private")
            self.assertEqual(self.request("/updates/" + invalid)[::2], (404, b""))
        for code in ("1", "2147483647"):
            filename = "org.example.player-" + code + ".apk"
            (self.root / filename).write_bytes(b"fixture")
            self.assertEqual(self.request("/updates/" + filename)[::2], (200, b"fixture"))

    def test_file_size_limits(self):
        for name, limit in (("org.example.player.json", 32 * 1024),
                            ("org.example.player-29.apk", 128 * 1024 * 1024)):
            path = self.root / name
            url = "/updates/" + name
            path.touch()
            self.assertEqual(self.request(url)[::2], (404, b""))
            with path.open("wb") as stream:
                stream.truncate(limit)
            status, headers, data = self.request(url, method="HEAD")
            self.assertEqual((status, int(headers["Content-Length"]), data), (200, limit, b""))
            with path.open("wb") as stream:
                stream.truncate(limit + 1)
            self.assertEqual(self.request(url, method="HEAD")[::2], (404, b""))
            path.unlink()

    def test_links_cannot_be_published(self):
        target = self.root / "draft"
        target.write_bytes(b"draft")
        name = "org.example.player.json"
        try:
            (self.root / name).symlink_to(target)
        except (NotImplementedError, PermissionError):
            self.skipTest("Symbolic links unavailable")
        self.assertEqual(self.request("/updates/" + name)[::2], (404, b""))


if __name__ == "__main__":
    unittest.main()
