import hashlib
import io
import json
import os
import secrets
import shutil
import sqlite3
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.request
from unittest.mock import patch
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

    def community(self, payload=None, token=None, ip="203.0.113.5", route="/v1/community",
                  method=None, **headers):
        raw = json.dumps(payload).encode() if payload is not None else b""
        env = dict(PATH_INFO=route, REQUEST_METHOD=method or ("POST" if raw else "GET"),
                   CONTENT_TYPE="application/json", CONTENT_LENGTH=str(len(raw)), **headers)
        if ip:
            env["HTTP_CF_CONNECTING_IP"] = ip
        if token:
            env["HTTP_AUTHORIZATION"] = "Bearer " + token
        env["wsgi.input"] = io.BytesIO(raw)
        results = []
        response = self.service(env, lambda s, h: results.append(int(s.split()[0])))
        return results[0], json.loads(response[0])

    def batch(self, **overrides):
        return {"profile": "hn", "region": "41", "carrier": "mobile",
                "samples": [self.item], **overrides}

    def test_region_only_uses_valid_cloudflare_address_for_offline_lookup(self):
        with patch("quality.lookup", return_value=("41", "mobile")) as local:
            self.assertEqual(self.community(route="/v1/region", HTTP_CF_IPCOUNTRY="CN",
                                            HTTP_CF_REGION_CODE="HN"),
                             (200, {"region": "41", "carrier": "mobile"}))
            local.assert_called_once_with("203.0.113.5")
        with patch("quality.lookup", return_value=("00", "telecom")):
            self.assertEqual(self.community(route="/v1/region", HTTP_CF_IPCOUNTRY="CN",
                                            HTTP_CF_REGION_CODE="GD"),
                             (200, {"region": "44", "carrier": "telecom"}))
        with patch("quality.lookup", return_value=("bad", "unexpected")) as local:
            self.assertEqual(self.community(route="/v1/region")[1], {"region": "00", "carrier": "unknown"})
            local.reset_mock()
            for ip in [None, "malformed", "203.0.113.1, 203.0.113.2"]:
                self.assertEqual(self.community(route="/v1/region", ip=ip,
                                                HTTP_X_FORWARDED_FOR="203.0.113.2")[1],
                                 {"region": "00", "carrier": "unknown"})
            local.assert_not_called()
        with patch("quality.lookup", side_effect=OSError):
            self.assertEqual(self.community(route="/v1/region", HTTP_CF_IPCOUNTRY="HK")[1],
                             {"region": "81", "carrier": "unknown"})

    @patch("quality.lookup", None)
    def test_region_returns_only_coarse_code(self):
        cases = [("CN", "HA", "41"), ("cn", "cn-hn", "43"), ("CN", "CN-41", "41"),
                 ("CN", "65", "65"), ("CN", "HI", "46"), ("CN", "TW", "71"),
                 ("TW", "TPE", "71"), ("HK", "", "81"), ("MO", "", "82"),
                 ("CN", "99", "00"), ("CN", "", "00"), ("", "HA", "00"),
                 ("US", "41", "00"), ("XX", "HN", "00"), ("T1", "", "00")]
        for country, region, expected in cases:
            self.assertEqual(self.community(route="/v1/region", HTTP_CF_IPCOUNTRY=country,
                                            HTTP_CF_REGION_CODE=region),
                             (200, {"region": expected, "carrier": "unknown"}))
        self.assertEqual(self.community(route="/v1/region"), (200, {"region": "00", "carrier": "unknown"}))
        self.assertEqual(self.community(route="/v1/region", method="POST")[0], 405)

    def test_public_reports_do_not_change_household_quality(self):
        self.assertEqual(self.community(self.batch()), (200, {"accepted": 1}))
        self.assertEqual(self.community(self.batch()), (200, {"accepted": 0}))
        self.assertEqual(self.request(), (200, {"samples": []}))
        self.assertEqual(self.community()[0], 401)
        self.assertEqual(self.community(token=self.write)[0], 401)
        self.assertEqual(self.community(method="DELETE")[0], 405)
        self.assertEqual(self.community(self.batch(), route="/v1/report")[0], 401)
        self.assertEqual(self.request([self.item]), (200, {"accepted": 1}))
        self.assertEqual(self.community(token=self.read), (200, {"groups": [
            dict(profile="hn", region="41", carrier="mobile", addresses=1, latestOk=1,
                 samples=1, passes=1, time=self.now)]}))

    def test_group_dimensions_and_latest_sample(self):
        failed = dict(self.item, time=self.now + 1, ok=False, firstMs=-1, width=0, height=0)
        other = dict(self.item, id="b"*64)
        self.assertEqual(self.community(self.batch(samples=[failed, self.item, other, other])),
                         (200, {"accepted": 3}))
        for change in (dict(profile="cn"), dict(profile="custom"), dict(profile="all"),
                       dict(region="00"), dict(carrier="unicom"), dict(carrier="unknown")):
            self.assertEqual(self.community(self.batch(**change)), (200, {"accepted": 1}))
        groups = self.community(token=self.read)[1]["groups"]
        self.assertEqual(len(groups), 7)
        self.assertEqual(groups[0], dict(profile="hn", region="41", carrier="mobile",
                                       addresses=2, latestOk=1, samples=3, passes=2, time=self.now+1))

    def test_public_batch_strict_whitelist(self):
        for i, bad in enumerate([dict(profile="local"), dict(region="99"), dict(region=41),
                                 dict(region=["41"]), dict(carrier="foo"), dict(ssid="private"),
                                 dict(samples=[]), dict(samples=[self.item]*2001),
                                 dict(samples=[self.item, dict(self.item, url="private")]),
                                 dict(samples=[dict(self.item, width=-1)])]):
            self.assertEqual(self.community(self.batch(**bad), ip=f"203.0.113.{i+1}")[0], 400)
        self.assertEqual(self.community(self.batch(samples=[self.item]*4000))[0], 413)
        self.assertEqual(self.community(token=self.read)[1], {"groups": []})

    def test_rate_limits_rotate_without_affecting_private_endpoints(self):
        with patch("quality.time.monotonic", return_value=60) as clock:
            for _ in range(8):
                self.assertEqual(self.community(self.batch())[0], 200)
            self.assertEqual(self.community(self.batch())[0], 429)
            self.assertEqual(self.community(self.batch(), ip="203.0.113.6")[0], 200)
            limit = self.service.community_limit
            keys = list(limit.counts)
            self.assertTrue(all(isinstance(key, bytes) and len(key) == 32 for key in keys))
            for i in range(111):
                self.assertTrue(limit.allow({"HTTP_CF_CONNECTING_IP": f"2001:db8::{i:x}"}))
            self.assertEqual(self.community(self.batch(), ip=None)[0], 429)
            self.assertEqual(self.community(token=self.read)[0], 200)
            self.assertEqual(self.request([self.item])[0], 200)
            clock.return_value = 120
            self.assertEqual(self.community(self.batch())[0], 200)
            self.assertNotIn(keys[0], limit.counts)
            self.assertEqual(len(limit.counts), 1)

    def test_capacity_rollback_and_seven_day_cleanup(self):
        with patch("quality.MAX_COMMUNITY_ROWS", 2):
            self.assertEqual(self.community(self.batch())[0], 200)
            self.assertEqual(self.community(self.batch(samples=[dict(self.item, id=x*64)
                                                for x in "ef"]))[0], 429)
            self.assertEqual(self.community(token=self.read)[1]["groups"][0]["samples"], 1)
            self.assertEqual(self.community(self.batch(region="11"))[0], 200)
            self.assertEqual(self.community(self.batch()), (200, {"accepted": 0}))
            self.assertEqual(self.request([self.item])[0], 200)
            self.assertEqual(self.service.community_summary(self.now + WINDOW + 1), {"groups": []})
            with sqlite3.connect(self.db) as db:
                self.assertEqual(db.execute("SELECT COUNT(*) FROM community").fetchone()[0], 0)
                self.assertEqual(db.execute("SELECT COUNT(*) FROM samples").fetchone()[0], 1)
            db.close()

    def link(self, **changes):
        return {"id": self.item["id"], "time": self.now, "status": 200,
                "ok": True, "responseMs": 120, **changes}

    def post_http(self, items):
        return self.community({"metric": "http", "samples": items}, self.write, route="/v1/report")

    def get_http(self, route="/v1/quality"):
        return self.community(token=self.read, route=route, QUERY_STRING="metric=http")

    def test_http_isolation_retries_and_aggregation(self):
        good = self.link(status=206)
        failed = self.link(status=0, ok=False, time=self.now-1, responseMs=60000)
        self.assertEqual(self.request([self.item]), (200, {"accepted": 1}))
        self.assertEqual(self.community(self.batch()), (200, {"accepted": 1}))
        self.assertEqual(self.get_http(), (200, {"samples": []}))
        self.assertEqual(self.get_http("/v1/community"), (200, {"groups": []}))
        self.assertEqual(self.post_http([good, failed, good]), (200, {"accepted": 2}))
        self.assertEqual(self.post_http([failed]), (200, {"accepted": 0}))
        self.assertEqual(self.get_http("/v1/community"), (200, {"groups": []}))
        public = self.batch(metric="http", samples=[failed, good])
        self.assertEqual(self.community(public), (200, {"accepted": 2}))
        self.assertEqual(self.community(public), (200, {"accepted": 0}))
        self.assertEqual(self.community(dict(public, region="11")), (200, {"accepted": 2}))
        self.service = Store(self.db, self.write, self.read)
        self.assertEqual(self.get_http(), (200, {"samples": [dict(good, samples=2, passes=1)]}))
        self.assertEqual(self.request(), (200, {"samples": [dict(self.item, samples=1, passes=1)]}))
        self.assertEqual(self.get_http("/v1/community")[1]["groups"], [
            dict(profile="hn", region=r, carrier="mobile", addresses=1, latestOk=1,
                 samples=2, passes=1, time=self.now) for r in ("11", "41")])
        self.assertEqual(len(self.community(token=self.read)[1]["groups"]), 1)

    def test_http_schema_status_and_authentication(self):
        for row in [self.item, self.link(status=206, ok=False), self.link(ok=False),
                    self.link(status=201), self.link(status=302), self.link(status=0),
                    self.link(status=99, ok=False), self.link(status=600, ok=False),
                    self.link(status=False, ok=False), self.link(status=200.0), self.link(ok=1),
                    self.link(responseMs=-1), self.link(responseMs=60001), self.link(responseMs=True),
                    self.link(firstMs=220), self.link(url="private"), self.link(time=self.now-WINDOW-1000)]:
            self.assertEqual(self.post_http([self.link(), row])[0], 400)
        self.assertEqual(self.get_http()[1]["samples"], [])
        self.assertEqual(self.request([self.link()])[0], 400)
        self.assertEqual(self.community(self.batch(metric="http"))[0], 400)
        self.assertEqual(self.community(self.batch(metric="bad", samples=[self.link()]))[0], 400)
        self.assertEqual(self.community(self.batch(metric="http", samples=[self.link()], ssid="a"))[0], 400)
        self.assertEqual(self.community({"metric": "http", "samples": [self.link()]},
                                        self.read, route="/v1/report")[0], 401)
        for path in ("/v1/quality", "/v1/community"):
            self.assertEqual(self.community(token=self.write, route=path, QUERY_STRING="metric=http")[0], 401)
            for query in ("metric=", "metric=other", "metric=http&metric=http"):
                self.assertEqual(self.community(token=self.read, route=path, QUERY_STRING=query)[0], 400)
        for status in (0, 100, 199, 200, 201, 204, 206, 302, 403, 404, 599):
            row = self.link(status=status, ok=status in (200, 206), responseMs=0, id=f"{status:064x}")
            self.assertEqual(self.post_http([row]), (200, {"accepted": 1}))

    def test_http_quotas_and_retention_are_separate(self):
        public = self.batch(metric="http", samples=[self.link()])
        with patch("quality.MAX_HTTP_ROWS", 1), patch("quality.MAX_COMMUNITY_ROWS", 1):
            self.assertEqual(self.post_http(public["samples"])[0], 200)
            self.assertEqual(self.community(public)[0], 200)
            extra = self.link(id="f"*64)
            self.assertEqual(self.post_http([extra])[0], 429)
            self.assertEqual(self.community(dict(public, samples=[extra]))[0], 429)
            self.assertEqual(self.request([self.item])[0], 200)
            self.assertEqual(self.community(self.batch())[0], 200)
            self.assertEqual(len(self.get_http()[1]["samples"]), 1)
            self.assertEqual(self.get_http("/v1/community")[1]["groups"][0]["samples"], 1)
        future = self.now + WINDOW + 1
        self.assertEqual(self.service.summary(future, http=True), {"samples": []})
        self.assertEqual(self.service.community_summary(future, http=True), {"groups": []})
        self.assertEqual(len(self.request()[1]["samples"]), 1)
        self.assertEqual(len(self.community(token=self.read)[1]["groups"]), 1)
        self.assertEqual(self.post_http([self.link()]*2001)[0], 400)
        with patch("quality.time.monotonic", return_value=600):
            for _ in range(8):
                self.assertEqual(self.community(public, ip="203.0.113.97")[0], 200)
            self.assertEqual(self.community(public, ip="203.0.113.97")[0], 429)
            self.assertEqual(self.community(self.batch(), ip="203.0.113.97")[0], 200)
            self.assertEqual(self.post_http(public["samples"])[0], 200)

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
                    public = urllib.request.Request(base + "/v1/community",
                        data=json.dumps(self.batch()).encode(), headers={"Content-Type": "application/json"})
                    with client.open(public, timeout=5) as res:
                        self.assertEqual(json.load(res), {"accepted": 1})
                    private = urllib.request.Request(base + "/v1/community",
                        headers={"Authorization": "Bearer " + self.read})
                    with client.open(private, timeout=5) as res:
                        self.assertEqual(json.load(res)["groups"][0]["latestOk"], 1)
                    with client.open(base + "/v1/region", timeout=5) as res:
                        self.assertEqual(json.load(res), {"region": "00", "carrier": "unknown"})
                        self.assertEqual(res.getheader("Cache-Control"), "no-store")
                    for path, report in [
                            ("/v1/report", {"metric": "http", "samples": [self.link()]}),
                            ("/v1/community", self.batch(metric="http", samples=[self.link()]))]:
                        headers = {"Content-Type": "application/json"}
                        if path == "/v1/report":
                            headers["Authorization"] = "Bearer " + self.write
                        req = urllib.request.Request(base + path, data=json.dumps(report).encode(),
                                                     headers=headers)
                        with client.open(req, timeout=5) as res:
                            self.assertEqual(json.load(res), {"accepted": 1})
                        route = "/v1/quality" if path == "/v1/report" else path
                        req = urllib.request.Request(base + route + "?metric=http",
                                                     headers={"Authorization": "Bearer " + self.read})
                        with client.open(req, timeout=5) as res:
                            data = json.load(res)
                            if path == "/v1/report":
                                self.assertEqual(data["samples"], [dict(self.link(), passes=1, samples=1)])
                            else:
                                self.assertEqual(data["groups"][0]["latestOk"], 1)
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
