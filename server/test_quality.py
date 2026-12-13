import hashlib
import io
import json
import os
import secrets
import shutil
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.request
from pathlib import Path
from wsgiref.simple_server import make_server, WSGIRequestHandler
from quality import Store, WINDOW


class Quiet(WSGIRequestHandler):
    def log_message(self, *args):
        pass


class QualityTests(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.db = Path(d.name, "test.sqlite")
        self.write = secrets.token_urlsafe(32)
        self.read = secrets.token_urlsafe(32)
        self.service = Store(self.db, self.write, self.read)
        self.now = int(time.time() * 1000)
        self.item = dict(id=hashlib.sha256(b"https://example.org/live").hexdigest(),
                         time=self.now, ok=True, firstMs=740, width=1280, height=720)

    def request(self, samples=None, token=None, mime="application/json"):
        body = json.dumps({"samples": samples}).encode()
        post = samples is not None
        env = dict(PATH_INFO="/v1/report" if post else "/v1/quality",
                   REQUEST_METHOD="POST" if post else "GET",
                   HTTP_AUTHORIZATION="Bearer " + (token or (self.write if post else self.read)),
                   CONTENT_TYPE=mime, CONTENT_LENGTH=str(len(body)))
        env["wsgi.input"] = io.BytesIO(body)
        results = []
        response = self.service(env, lambda s, h: results.append(int(s.split()[0])))
        return results[0], json.loads(response[0])

    def test_read_and_write_are_distinct(self):
        self.assertEqual(self.request([self.item], self.read)[0], 401)
        self.assertEqual(self.request(None, self.write)[0], 401)
        self.assertEqual(self.request([self.item], mime="text/plain")[0], 415)
        self.assertRaises(ValueError, Store, self.db, self.write, self.write)

    def test_reject_whole_invalid_batch(self):
        for bad in [dict(url="private"), dict(ssid="private"), dict(channel="private"),
                    dict(ok=1), dict(time=self.now-WINDOW-1000), dict(time=self.now+600000),
                    dict(firstMs=-10), dict(id="x"), dict(width=0)]:
            self.assertEqual(self.request([self.item, dict(self.item, **bad)])[0], 400)
        self.assertEqual(self.request()[1]["samples"], [])

    def test_max_batch(self):
        self.assertEqual(self.request([self.item]*2001)[0], 400)
        self.assertEqual(self.request([dict(self.item,id=f"{i:064x}") for i in range(2000)])[1],
                         {"accepted": 2000})
        self.assertEqual(len(self.request()[1]["samples"]), 2000)

    def test_order_retries_and_expiry(self):
        failure = dict(self.item, time=self.now-1000, ok=False, width=0, height=0, firstMs=-1)
        self.assertEqual(self.request([self.item, failure]), (200, {"accepted": 2}))
        self.assertEqual(self.request([failure]), (200, {"accepted": 0}))
        self.service = Store(self.db, self.write, self.read)
        self.assertEqual(self.request()[1]["samples"], [dict(self.item, samples=2, passes=1)])
        self.assertEqual(self.service.summary(self.now+WINDOW+1)["samples"], [])

    def test_https_roundtrip(self):
        # Disposable loopback certificate and synthetic data. No external service required.
        with tempfile.TemporaryDirectory(dir=os.environ.get("KANKAN_TEST_KEYS")) as td:
            key, cert = Path(td, "test.key"), Path(td, "test.crt")
            subprocess.run([os.environ.get("OPENSSL", "openssl"), "req", "-x509", "-newkey", "rsa:2048",
                            "-nodes", "-keyout", key, "-out", cert, "-days", "1", "-subj", "/CN=localhost",
                            "-addext", "subjectAltName=IP:127.0.0.1"], check=True, stderr=subprocess.PIPE)
            ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            ctx.load_cert_chain(cert, key)
            with make_server("127.0.0.1", 0, self.service, handler_class=Quiet) as server:
                server.socket = ctx.wrap_socket(server.socket, server_side=True)
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                try:
                    base = f"https://127.0.0.1:{server.server_port}"
                    client = urllib.request.build_opener(urllib.request.ProxyHandler({}),
                        urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=str(cert))))
                    for route in ["/", "/report.js"]:
                        with client.open(base+route, timeout=5) as page:
                            self.assertEqual(page.status, 200)
                            self.assertNotIn(self.read.encode(), page.read())
                    req = urllib.request.Request(base + "/v1/report",
                        data=json.dumps({"samples":[self.item]}).encode(),
                        headers={"Content-Type":"application/json", "Authorization":"Bearer "+self.write})
                    with client.open(req, timeout=5) as res:
                        self.assertEqual(json.load(res), {"accepted": 1})
                    script = """
                      const { loadHomeQuality, homeCandidates } = require('./scripts/home-quality');
                      (async () => {
                        const scores = await loadHomeQuality();
                        const ranked = homeCandidates(['https://example.org/other','https://example.org/live'], scores);
                        if (scores.size !== 1 || ranked[0].url !== 'https://example.org/live') process.exit(1);
                      })();
                    """
                    subprocess.run([shutil.which("node"), "-e", script], check=True, timeout=18,
                        env=dict(os.environ, NODE_EXTRA_CA_CERTS=str(cert), KANKAN_HOME_URL=base,
                                 KANKAN_HOME_READ_TOKEN=self.read),
                        cwd=Path(__file__).resolve().parent.parent)
                finally:
                    server.shutdown()
                    thread.join()


if __name__ == "__main__":
    unittest.main()
