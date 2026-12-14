"""Synthetic WSGI and SQLite only. No media requests, DNS or external service."""
import hashlib
import io
import ipaddress
import json
import os
import secrets
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

if __package__:
    from . import quality, regional_quality as ranking
else:
    import quality
    import regional_quality as ranking


def digest(label):
    return hashlib.sha256(label.encode()).hexdigest()


A, B, C, MOBILE, LOCAL, UNICOM, OTHER = map(digest, ("a", "b", "c", "mobile", "local", "unicom", "other"))
SLOT = ranking.SLOT
AREA = ("41", "mobile")
EMPTY = {"schema": 1, "ttl": 1800, "region": "00", "carrier": "unknown", "items": []}


def ipv4(network, host=1):
    return str(ipaddress.IPv4Address((23 << 24) + (network << 8) + host))


def ipv6(network, host=1):
    return str(ipaddress.IPv6Address((0x2601 << 112) + (network << 72) + host))


class RegionalQualityTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.dir = Path(temp.name)
        self.db = self.dir / "reports.sqlite"
        self.path = self.dir / "catalog.json"
        self.routes = {"schema": 1, "national": [A, B, C], "mobile": [MOBILE],
                       "regions": {"41.mobile": [LOCAL], "41.unicom": [UNICOM]}}
        self.install(self.routes)
        self.clock = SLOT * 1_000_000 + 120000
        self.seq = 0
        self.addresses = {}
        self.write, self.read = secrets.token_hex(24), secrets.token_hex(24)
        for mock in (patch.dict(os.environ, {"KANKAN_RANK_CATALOG": str(self.path),
                                             "KANKAN_TRUST_CF_PROXY": "1"}),
                     patch.object(quality, "lookup", self.lookup),
                     patch.object(quality.time, "time", lambda: self.clock / 1000),
                     patch.object(quality.time, "monotonic", lambda: self.clock / 1000)):
            mock.start()
            self.addCleanup(mock.stop)
        self.store = quality.Store(self.db, self.write, self.read)

    def install(self, data):
        temp = self.dir / "file.tmp"
        temp.write_text(json.dumps(data), encoding="utf-8")
        temp.replace(self.path)

    def lookup(self, address):
        return self.addresses.get(address, ("00", "unknown"))

    def request(self, path, body=None, ip=None, peer="127.0.0.1", query="", auth=None, **headers):
        payload = json.dumps(body).encode() if body is not None else b""
        env = {"PATH_INFO": path, "REQUEST_METHOD": "POST" if body is not None else "GET",
               "QUERY_STRING": query, "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(payload)),
               "wsgi.input": io.BytesIO(payload), **headers}
        if ip is not None:
            env["HTTP_CF_CONNECTING_IP"] = ip
        if peer is not None:
            env["REMOTE_ADDR"] = peer
        if auth:
            env["HTTP_AUTHORIZATION"] = "Bearer " + auth
        response = []
        raw, = self.store(env, lambda status, hdr: response.append((int(status[:3]), dict(hdr))))
        self.assertEqual(response[0][1]["Cache-Control"], "no-store")
        return response[0][0], json.loads(raw)

    def sample(self, key=A, ok=True, ms=100, stamp=None):
        self.seq += 1
        return {"id": key, "time": self.clock-self.seq if stamp is None else stamp,
                "status": 206 if ok else 0, "ok": ok, "responseMs": ms}

    def send(self, ip, samples, area=AREA, claim=None, profile="all", peer="127.0.0.1"):
        address = ipaddress.ip_address(ip)
        self.addresses[str(getattr(address, "ipv4_mapped", None) or address)] = area
        region, carrier = claim or area
        body = {"metric": "http", "profile": profile, "region": region, "carrier": carrier, "samples": samples}
        return self.request("/v1/community", body, ip=ip, peer=peer, HTTP_CF_IPCOUNTRY="CN", HTTP_CF_REGION_CODE="HA")

    def nearby(self, area=AREA):
        ip = ipv4(500)
        self.addresses[ip] = area
        code, result = self.request("/v1/nearby", ip=ip, peer="::1")
        self.assertEqual(code, 200)
        self.assertEqual(set(result), set(EMPTY))
        return result

    def count(self, table="regional_votes"):
        with closing(sqlite3.connect(self.db)) as db:
            return db.execute("SELECT COUNT(*) FROM " + table).fetchone()[0]

    def quorum(self, ok, key=A, area=AREA, n=3):
        for i in range(n):
            self.assertEqual(self.send(ipv4(10+i), [self.sample(key, ok)], area), (200, {"accepted": 1}))

    def test_nearby_requires_loopback_explicit_trust_and_offline_identity(self):
        self.assertEqual(self.request("/v1/nearby", {})[0], 405)
        self.assertEqual(self.request("/v1/nearby", query="region=41")[0], 400)
        valid = ipv4(3)
        self.addresses[valid] = AREA
        self.assertEqual(self.nearby(), {**EMPTY, "region": "41", "carrier": "mobile"})
        hints = {"HTTP_CF_IPCOUNTRY": "CN", "HTTP_CF_REGION_CODE": "HA", "HTTP_X_FORWARDED_FOR": valid}
        for peer, ip in [(None, valid), (ipv4(1), valid), ("127.0.0.1", None), ("::1", "127.0.0.1"),
                         ("::1", valid + "," + valid), ("::1", ipv4(7)), ("::1", ipv6(5) + "%1")]:
            self.assertEqual(self.request("/v1/nearby", peer=peer, ip=ip, **hints), (200, EMPTY))
        for mode in ("0", "true", ""):
            with patch.dict(os.environ, KANKAN_TRUST_CF_PROXY=mode):
                self.assertEqual(self.nearby(), EMPTY)
                self.assertEqual(self.send(valid, [self.sample()]), (200, {"accepted": 1}))
        self.send(valid, [self.sample()], peer=ipv4(100))
        for invalid in (("00", "mobile"), ("41", "unknown"), ("41", "other"), ("99", "mobile")):
            self.assertEqual(self.nearby(invalid), EMPTY)
        with patch.object(quality, "lookup", None):
            self.assertEqual(self.nearby(), EMPTY)
        with patch.object(quality, "lookup", side_effect=OSError):
            self.assertEqual(self.nearby(), EMPTY)
        self.assertEqual(self.count(), 0)

    def test_manual_area_invented_ids_custom_and_unrelated_carriers_remain_legacy_only(self):
        cases = [
            (A, AREA, ("44", "mobile"), "all"), (A, AREA, ("41", "telecom"), "all"),
            (A, AREA, AREA, "custom"), (OTHER, AREA, AREA, "all"), (UNICOM, AREA, AREA, "all"),
            (MOBILE, ("41", "unicom"), ("41", "unicom"), "all"), (LOCAL, AREA, AREA, "cn"),
            (A, ("44", "mobile"), ("44", "mobile"), "hn"),
            (LOCAL, ("44", "mobile"), ("44", "mobile"), "all"),
        ]
        for i, (key, area, claim, profile) in enumerate(cases):
            result = self.send(ipv4(i), [self.sample(key)], area, claim, profile)
            self.assertEqual(result, (200, {"accepted": 1}))
        self.assertEqual(self.count(), 0)
        self.assertEqual(self.count("http_community"), len(cases))
        self.assertTrue(self.request("/v1/community", auth=self.read, query="metric=http")[1]["groups"])
        self.assertEqual(self.request("/v1/community", query="metric=http")[0], 401)
        self.assertEqual(self.request("/v1/quality", auth=self.read, query="metric=http")[1]["samples"], [])

    def test_only_newly_accepted_rows_in_a_committed_http_batch_count(self):
        row = self.sample()
        self.assertEqual(self.request("/v1/report", {"metric": "http", "samples": [row]}, auth=self.write)[0], 200)
        self.assertEqual(self.send(ipv4(1), [row], peer=None), (200, {"accepted": 1}))
        self.assertEqual(self.send(ipv4(2), [row, self.sample(B)]), (200, {"accepted": 1}))
        self.assertEqual(self.count(), 1)
        self.assertEqual(self.send(ipv4(3), [row]), (200, {"accepted": 0}))
        video = {"id": C, "time": self.clock, "ok": True, "firstMs": 12, "width": 1280, "height": 720}
        self.assertEqual(self.request("/v1/community", {"profile": "all", "region": "41", "carrier": "mobile",
                                                       "samples": [video]}, ip=ipv4(1))[0], 200)
        self.assertEqual(self.send(ipv4(1), [self.sample(C), {**row, "extra": True}])[0], 400)
        with patch.object(quality, "MAX_COMMUNITY_ROWS", 2):
            self.assertEqual(self.send(ipv4(1), [self.sample(C)])[0], 429)
        self.assertEqual(self.count("http_community"), 2)
        self.assertEqual(self.count(), 1)
        with patch.object(ranking, "record", side_effect=sqlite3.OperationalError()):
            self.assertEqual(self.send(ipv4(1), [self.sample(C)]), (200, {"accepted": 1}))
        self.assertEqual(self.count(), 1)

    def test_receipt_time_freshness_mixed_retries_and_cross_profile_replays(self):
        self.clock = (self.clock // SLOT) * SLOT + 1
        fresh = self.sample(stamp=self.clock - 100)
        rows = [self.sample(B, stamp=self.clock-16*60000), self.sample(C, stamp=self.clock+2*60000), fresh]
        self.assertEqual(self.send(ipv4(3), rows), (200, {"accepted": 3}))
        self.assertEqual(self.send(ipv4(4), [fresh], profile="cn"), (200, {"accepted": 1}))
        self.assertEqual(self.send(ipv4(5), [fresh], profile="hn"), (200, {"accepted": 1}))
        self.assertEqual(self.count(), 1)
        with closing(sqlite3.connect(self.db)) as db:
            self.assertEqual(db.execute("SELECT slot,received FROM regional_votes").fetchone(),
                             (self.clock // SLOT, self.clock))
        self.assertEqual(self.nearby()["items"], [])

    def test_ipv4_and_ipv6_prefix_limits_roll_across_boundaries_profiles_and_restart(self):
        self.clock = (self.clock // SLOT + 1) * SLOT - 100
        self.send(ipv4(1), [self.sample(), self.sample(A, False), self.sample(B)])
        self.send(ipv6(2), [self.sample()])
        self.assertEqual(self.count(), 3)
        self.clock += 200
        self.store = quality.Store(self.db, self.write, self.read)
        self.send("::ffff:" + ipv4(1, 220), [self.sample()], profile="cn")
        self.send(ipv6(2, (1 << 64) + 4), [self.sample()], profile="hn")
        self.assertEqual(self.count(), 3)
        self.send(ipv6(3), [self.sample()])
        self.assertEqual(self.count(), 4)
        self.clock += SLOT - 200
        self.send(ipv4(1, 2), [self.sample()])
        self.send(ipv6(2, 100), [self.sample()])
        self.assertEqual(self.count(), 6)
        with closing(sqlite3.connect(self.db)) as db:
            tags = [r[0] for r in db.execute("SELECT voter FROM regional_votes")]
            self.assertEqual(len(set(tags)), len(tags))
            self.assertTrue(all(type(tag) is bytes and len(tag) == 16 for tag in tags))
            text = "\n".join(db.iterdump())
            self.assertNotIn(ipv4(1), text)
            self.assertNotIn(ipv6(2), text)
            self.assertNotIn("://", text)

    def test_only_consecutive_diverse_windows_can_issue_a_grade(self):
        self.quorum(True)
        self.assertEqual(self.nearby()["items"], [])
        self.clock += SLOT * 2
        self.quorum(True)
        self.assertEqual(self.nearby()["items"], [])
        self.clock += SLOT
        self.quorum(True)
        self.assertEqual(self.nearby()["items"][0]["state"], "normal")

    def test_one_negative_subnet_cannot_overpower_two_good_subnets(self):
        for window in range(3):
            if window:
                self.clock += SLOT
            self.send(ipv4(1), [self.sample()])
            self.send(ipv4(2), [self.sample()])
            self.send(ipv4(3), [self.sample(ok=False)])
            before = self.nearby()
            for host in range(2, 42):
                self.send(ipv4(3, host), [self.sample(ok=False)], profile="cn" if host % 2 else "all")
            self.assertEqual(self.nearby(), before)
        self.assertEqual(self.count(), 9)
        self.assertEqual(self.count("http_community"), 129)
        self.assertEqual(self.nearby()["items"][0]["state"], "normal")

    def test_cooldown_recovery_and_no_global_demotion(self):
        for turn, success in enumerate((False, False, True, True)):
            if turn:
                self.clock += SLOT
            self.quorum(success)
            for i in range(3):
                self.send(ipv4(20+i), [self.sample(), self.sample(UNICOM)], ("41", "unicom"))
                self.send(ipv4(30+i), [self.sample()], ("44", "mobile"))
            rows = self.nearby()["items"]
            if not turn:
                self.assertEqual(rows, [])
                continue
            self.assertEqual(rows[0]["state"], ["", "cooldown", "recovering", "normal"][turn])
            for area in (("41", "unicom"), ("44", "mobile")):
                self.assertTrue(all(item["state"] == "normal" for item in self.nearby(area)["items"]))
            self.assertEqual(self.nearby(("41", "telecom"))["items"], [])
        self.assertEqual({row["id"] for row in self.nearby(("41", "unicom"))["items"]}, {A, UNICOM})
        self.assertEqual([r["id"] for r in rows], [A])
        self.assertGreater(rows[0]["score"], 0)

    def test_solo_spam_cannot_extend_state_and_expired_data_is_pruned(self):
        self.quorum(False)
        self.clock += SLOT
        self.quorum(False)
        self.assertEqual(self.nearby()["items"][0]["state"], "cooldown")
        for i in range(12):
            self.clock += SLOT
            self.send(ipv4(66), [self.sample(ok=False)])
            self.send(ipv4(66, 2), [self.sample(ok=False)])
        self.assertEqual(self.nearby()["items"], [])
        self.assertLessEqual(self.count("regional_salts"), 2)
        self.clock += quality.WINDOW + 1
        self.store.community_summary(self.clock, http=True)
        self.assertEqual(self.count(), 0)
        self.assertEqual(self.count("regional_salts"), 0)
        self.assertEqual(self.count("http_community"), 0)

    def test_last_minute_extra_vote_does_not_extend_a_cooldown(self):
        self.quorum(False)
        self.clock += SLOT
        self.quorum(False)
        end = self.clock + ranking.EVIDENCE
        self.clock += 20 * 60000
        self.send(ipv4(84), [self.sample(ok=False)])
        self.assertEqual(self.nearby()["items"][0]["state"], "cooldown")
        self.clock = end
        self.assertEqual(self.nearby()["items"], [])

    def test_one_repeated_dissenting_network_cannot_veto_recovery(self):
        self.quorum(False)
        self.clock += SLOT
        self.quorum(False)
        for expected in ("recovering", "normal"):
            self.clock += SLOT
            self.send(ipv4(10), [self.sample()])
            self.send(ipv4(11), [self.sample()])
            for host in range(1, 26):
                self.send(ipv4(12, host), [self.sample(ok=False)])
            self.assertEqual(self.nearby()["items"][0]["state"], expected)

    def test_repeated_negative_votes_from_only_two_prefixes_never_grade_any_station(self):
        for _ in range(4):
            self.clock += SLOT
            for prefix in (10, 11):
                for host in range(1, 11):
                    self.send(ipv4(prefix, host), [self.sample(ok=False), self.sample(B, ok=False)])
            self.assertEqual(self.nearby()["items"], [])
        self.assertEqual(self.count(), 16)
        self.assertEqual(self.count("http_community"), 160)

    def test_outlier_latency_median_and_more_evidence_improve_sort_order(self):
        for turn in range(2):
            self.clock += SLOT
            for i in range(4):
                rows = [self.sample(C, ms=100)]
                if i < 3:
                    rows.extend([self.sample(A, ms=60000 if i == 0 else 100),
                                 self.sample(B), self.sample(MOBILE, ms=5000), self.sample(LOCAL)])
                self.send(ipv4(70+i), rows)
        items = self.nearby()["items"]
        self.assertEqual(set(items[0]), {"id", "score", "state"})
        score = {i["id"]: i["score"] for i in items}
        self.assertTrue(all(type(x) is int and 0 <= x <= 100 for x in score.values()))
        self.assertEqual(set(score), {A, B, C, MOBILE, LOCAL})
        self.assertEqual(score[A], score[B])
        self.assertGreater(score[C], score[A])
        self.assertGreater(score[A], score[MOBILE])
        self.assertEqual(items[0]["id"], C)

    def test_missing_bad_or_replaced_catalog_immediately_stops_serving_stale_grades(self):
        self.quorum(True)
        self.clock += SLOT
        self.quorum(True)
        self.assertTrue(self.nearby()["items"])
        for bad in (None, {"schema": 1}, {**self.routes, "schema": True},
                    {**self.routes, "mobile": ["bad"]}, {**self.routes, "regions": {"00.unknown": [A]}}):
            self.install(bad)
            self.assertEqual(self.nearby(), EMPTY)
            self.send(ipv4(30), [self.sample(ok=False)])
        self.assertEqual(self.count(), 6)
        self.install({**self.routes, "national": [B]})
        self.assertEqual(self.nearby()["items"], [])
        self.path.unlink()
        self.assertEqual(self.nearby(), EMPTY)
        with patch.dict(os.environ, KANKAN_RANK_CATALOG=""):
            self.assertEqual(self.nearby(), EMPTY)

    def test_read_only_operator_export_agrees_with_public_projection_and_exposes_no_votes(self):
        self.quorum(True)
        self.clock += SLOT
        self.quorum(True)
        expected = self.nearby()["items"]
        output = self.dir / "report.json"
        command = [sys.executable, "-B", str(Path(ranking.__file__)), "--db", str(self.db),
                   "--catalog", str(self.path), "--now-ms", str(self.clock), "--out", str(output)]
        subprocess.run(command, check=True, capture_output=True)
        result = json.loads(output.read_text(encoding="utf-8"))
        self.assertEqual(result, {"schema": 1, "generatedAt": self.clock, "regions": {"41.mobile": expected}})
        self.assertEqual(self.count(), 6)

    def test_maximum_two_thousand_known_results(self):
        keys = [digest(str(i)) for i in range(2001)]
        self.install({"schema": 1, "national": keys, "mobile": [], "regions": {}})
        slot = self.clock // SLOT
        with closing(sqlite3.connect(self.db)) as db, db:
            db.executemany("INSERT INTO regional_votes VALUES (?,?,?,?,?,?,?,?)",
                (("41.mobile", key, bucket, bytes([n]) * 16, bucket * SLOT, bucket * SLOT+n, 1, 120)
                 for key in keys for bucket in (slot-1, slot) for n in range(3)))
        result = self.nearby()
        self.assertEqual(len(result["items"]), 2000)
        self.assertEqual([row["id"] for row in result["items"]], sorted(keys)[:2000])


if __name__ == "__main__":
    unittest.main()
