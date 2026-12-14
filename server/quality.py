"""Separate household and community reports. Run behind an HTTPS reverse proxy."""
import hmac
import ipaddress
import json
import os
import re
import secrets
import sqlite3
import threading
import time
from contextlib import closing
from http import HTTPStatus
from pathlib import Path
from urllib.parse import parse_qs

if __package__:
    from . import regional_quality
else:
    import regional_quality

try:
    if __package__:
        from .region_db import lookup
    else:
        from region_db import lookup
except ImportError:
    # Keep household reporting usable when the optional location database is absent.
    lookup = None

WINDOW = 7 * 86400000
MAX_BYTES = 512 * 1024
VIDEO_COLUMNS = ("id", "time", "ok", "firstMs", "width", "height")
HTTP_COLUMNS = ("id", "time", "ok", "status", "responseMs")
STATIC = {"/": ("index.html", "text/html"), "/report.js": ("report.js", "text/javascript")}
COMMUNITY = "/v1/community"
PROFILES = {"hn", "cn", "custom", "all"}
# ISO 3166-2:CN subdivision codes (HA is Henan; HN is Hunan).
REGION_CODES = {
    "BJ": "11", "TJ": "12", "HE": "13", "SX": "14", "NM": "15",
    "LN": "21", "JL": "22", "HL": "23", "SH": "31", "JS": "32", "ZJ": "33",
    "AH": "34", "FJ": "35", "JX": "36", "SD": "37", "HA": "41", "HB": "42",
    "HN": "43", "GD": "44", "GX": "45", "HI": "46", "CQ": "50", "SC": "51",
    "GZ": "52", "YN": "53", "XZ": "54", "SN": "61", "GS": "62", "QH": "63",
    "NX": "64", "XJ": "65", "TW": "71", "HK": "81", "MO": "82",
}
REGIONS = set(REGION_CODES.values()) | {"00"}
CARRIERS = {"mobile", "unicom", "telecom", "other", "unknown"}
MAX_COMMUNITY_ROWS = 200_000
MAX_HTTP_ROWS = 200_000


def header_region(env):
    country = env.get("HTTP_CF_IPCOUNTRY", "").strip().upper()
    if country in ("HK", "MO", "TW"):
        return REGION_CODES[country]
    if country != "CN":
        return "00"
    code = env.get("HTTP_CF_REGION_CODE", "").strip().upper().removeprefix("CN-")
    return code if code in REGIONS else REGION_CODES.get(code, "00")


def visitor_region(env):
    region, carrier = "00", "unknown"
    address = env.get("HTTP_CF_CONNECTING_IP")
    if address and lookup is not None:
        try:
            region, carrier = lookup(str(ipaddress.ip_address(address)))
        except (OSError, ValueError, sqlite3.Error):
            region, carrier = "00", "unknown"
    if region not in REGIONS or region == "00":
        region = header_region(env)
    return {"region": region, "carrier": carrier if carrier in CARRIERS else "unknown"}


class CommunityLimit:
    """Single-worker WSGI quota. The proxy must enforce Cloudflare origin access."""

    def __init__(self, per_origin=8, global_limit=120):
        self.per_origin = per_origin
        self.global_limit = global_limit
        self.lock = threading.Lock()
        self.minute = None
        self.counts = {}
        self.total = 0

    def allow(self, env):
        try:
            client = ipaddress.ip_address(env.get("HTTP_CF_CONNECTING_IP", "")).packed
        except ValueError:
            client = b""  # Missing or malformed forwarding information shares one bucket.
        with self.lock:
            minute = int(time.monotonic() // 60)
            if minute != self.minute:
                self.minute = minute
                self.salt = secrets.token_bytes(32)
                self.counts.clear()
                self.total = 0
            if self.total >= self.global_limit:
                return False
            key = hmac.digest(self.salt, client, "sha256")
            count = self.counts.get(key, 0)
            if count >= self.per_origin:
                return False
            self.counts[key] = count + 1
            self.total += 1
            return True


def parse_community(body, now, http):
    if type(body) is not dict or set(body) != {"profile", "region", "carrier", "samples"}:
        raise ValueError
    group = []
    for key, allowed in (("profile", PROFILES), ("region", REGIONS), ("carrier", CARRIERS)):
        value = body.pop(key)
        if type(value) is not str or value not in allowed:
            raise ValueError
        group.append(value)
    return [tuple(group) + row for row in parse_samples(body, now, http)]


def parse_samples(body, now, http):
    if type(body) is not dict or set(body) != {"samples"}:
        raise ValueError
    rows = body["samples"]
    if type(rows) is not list or not 1 <= len(rows) <= 2000:
        raise ValueError
    columns = HTTP_COLUMNS if http else VIDEO_COLUMNS
    fields = set(columns)
    numeric = fields - {"id", "ok"}
    values = []
    for row in rows:
        if type(row) is not dict or set(row) != fields:
            raise ValueError
        if type(row["id"]) is not str or not re.fullmatch("[0-9a-f]{64}", row["id"]):
            raise ValueError
        if type(row["ok"]) is not bool or any(type(row[k]) is not int for k in numeric):
            raise ValueError
        if not now - WINDOW <= row["time"] <= now + 300000:
            raise ValueError
        if http:
            status = row["status"]
            if not (status == 0 or 100 <= status <= 599) or not 0 <= row["responseMs"] <= 60000:
                raise ValueError
            if row["ok"] != (status in (200, 206)):
                raise ValueError
        elif row["ok"]:
            if not (0 <= row["firstMs"] <= 15000 and
                    0 < row["width"] <= 16384 and 0 < row["height"] <= 16384):
                raise ValueError
        elif (row["firstMs"], row["width"], row["height"]) != (-1, 0, 0):
            raise ValueError
        values.append(tuple(row[k] for k in columns))
    return values


class Store:
    def __init__(self, path, write, read):
        if not all(re.fullmatch(r"[\x21-\x7e]{32,512}", v) for v in (write, read)) or write == read:
            raise ValueError("Configure distinct read and write tokens")
        self.path = path
        # Bound input work even for malformed JSON, then enforce each metric's own budget.
        self.community_input = CommunityLimit(per_origin=24, global_limit=360)
        self.community_limit = CommunityLimit()
        self.http_community_limit = CommunityLimit()
        self.keys = {"/v1/report": ("POST", "Bearer " + write),
                     "/v1/quality": ("GET", "Bearer " + read),
                     COMMUNITY: ("GET", "Bearer " + read)}
        with closing(sqlite3.connect(path)) as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS samples (
                    id TEXT NOT NULL, time INTEGER NOT NULL, ok INTEGER NOT NULL,
                    firstMs INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL,
                    PRIMARY KEY(id,time)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS by_time ON samples(time);
                CREATE TABLE IF NOT EXISTS community (
                    profile TEXT NOT NULL, region TEXT NOT NULL, carrier TEXT NOT NULL,
                    id TEXT NOT NULL, time INTEGER NOT NULL, ok INTEGER NOT NULL,
                    firstMs INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL,
                    PRIMARY KEY(profile,region,carrier,id,time)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS community_time ON community(time);
                CREATE TABLE IF NOT EXISTS http_samples (
                    id TEXT NOT NULL, time INTEGER NOT NULL, ok INTEGER NOT NULL,
                    status INTEGER NOT NULL, responseMs INTEGER NOT NULL,
                    PRIMARY KEY(id,time)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS http_samples_time ON http_samples(time);
                CREATE TABLE IF NOT EXISTS http_community (
                    profile TEXT NOT NULL, region TEXT NOT NULL, carrier TEXT NOT NULL,
                    id TEXT NOT NULL, time INTEGER NOT NULL, ok INTEGER NOT NULL,
                    status INTEGER NOT NULL, responseMs INTEGER NOT NULL,
                    PRIMARY KEY(profile,region,carrier,id,time)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS http_community_time ON http_community(time);
            """)
            regional_quality.initialize(db)
            with db:
                regional_quality.prune(db, int(time.time() * 1000))

    def write(self, values, now, *, community=False, http=False, visitor=None):
        # Never interpolate a request parameter into a table or column name.
        table = ("http_" if http else "") + ("community" if community else "samples")
        quota = MAX_COMMUNITY_ROWS if community else (MAX_HTTP_ROWS if http else None)
        placeholders = ",".join("?" for _ in values[0])
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute(f"DELETE FROM {table} WHERE time < ?", (now - WINDOW,))
            before = db.total_changes
            insert = f"INSERT OR IGNORE INTO {table} VALUES({placeholders})"
            fresh = []
            if community and http and visitor is not None:
                # A replay mixed with new rows must not acquire the new sender's vote.
                for row in values:
                    if db.execute(insert, row).rowcount == 1:
                        fresh.append(row)
            else:
                db.executemany(insert, values)
            accepted = db.total_changes - before
            if quota is not None and accepted and db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0] > quota:
                db.rollback()
                return None
            if community and http:
                # The optional ranking must not change reporting or quota semantics.
                db.execute("SAVEPOINT nearby")
                try:
                    regional_quality.record(db, fresh, visitor, now)
                except (sqlite3.Error, ValueError, OSError):
                    db.execute("ROLLBACK TO nearby")
                db.execute("RELEASE nearby")
            return {"accepted": accepted}

    def summary(self, now, http=False):
        table = "http_samples" if http else "samples"
        with closing(sqlite3.connect(self.path)) as db, db:
            db.row_factory = sqlite3.Row
            if http:
                db.execute("DELETE FROM http_samples WHERE time < ?", (now - WINDOW,))
            rows = db.execute(f"""
                WITH stats AS (
                    SELECT id, MAX(time) AS time, COUNT(*) AS samples, SUM(ok) AS passes
                    FROM {table} WHERE time >= ? GROUP BY id
                    ORDER BY time DESC, id LIMIT 2000
                )
                SELECT s.*, stats.passes, stats.samples FROM stats JOIN {table} s USING(id,time)
                ORDER BY s.time DESC, s.id
            """, (now - WINDOW,))
            return {"samples": [dict(r, ok=bool(r["ok"])) for r in rows]}

    def community_summary(self, now, http=False):
        table = "http_community" if http else "community"
        with closing(sqlite3.connect(self.path)) as db, db:
            db.row_factory = sqlite3.Row
            db.execute(f"DELETE FROM {table} WHERE time < ?", (now - WINDOW,))
            if http:
                regional_quality.prune(db, now)
            rows = db.execute(f"""
                WITH stats AS (
                    SELECT profile, region, carrier, id, MAX(time) AS time,
                           COUNT(*) AS samples, SUM(ok) AS passes
                    FROM {table} GROUP BY profile, region, carrier, id
                )
                SELECT profile, region, carrier, COUNT(*) AS addresses, SUM(c.ok) AS latestOk,
                       SUM(stats.samples) AS samples, SUM(stats.passes) AS passes,
                       MAX(stats.time) AS time
                FROM stats JOIN {table} c USING(profile, region, carrier, id, time)
                GROUP BY profile, region, carrier ORDER BY time DESC, profile, region, carrier
            """)
            return {"groups": [dict(r) for r in rows]}

    def __call__(self, env, start):
        def reply(code, data, mime="application/json"):
            raw = data if isinstance(data, bytes) else json.dumps(data, separators=(",", ":")).encode()
            start(f"{code} {HTTPStatus(code).phrase}", [
                ("Content-Type", mime + "; charset=utf-8"), ("Content-Length", str(len(raw))),
                ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff"),
                ("Referrer-Policy", "no-referrer"),
                ("Content-Security-Policy", "default-src 'none'; script-src 'self'; "
                 "style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'")])
            return [raw]

        url = env["PATH_INFO"]
        if url in STATIC and env["REQUEST_METHOD"] == "GET":
            filename, mime = STATIC[url]
            return reply(200, Path(__file__).with_name(filename).read_bytes(), mime)
        if url == "/v1/nearby":
            if env["REQUEST_METHOD"] != "GET":
                return reply(405, {})
            if env.get("QUERY_STRING"):
                return reply(400, {})
            who = regional_quality.visitor(env, lookup)
            return reply(200, regional_quality.nearby(self.path, who, int(time.time() * 1000)))
        if url == "/v1/region":
            if env["REQUEST_METHOD"] != "GET":
                return reply(405, {})
            return reply(200, visitor_region(env))
        if url not in self.keys:
            return reply(404, {})
        method = env["REQUEST_METHOD"]
        public_post = url == COMMUNITY and method == "POST"
        if public_post:
            if not self.community_input.allow(env):
                return reply(429, {"error": "community request limit"})
        else:
            allowed, expected = self.keys[url]
            if method != allowed:
                return reply(405, {})
            if not hmac.compare_digest(env.get("HTTP_AUTHORIZATION", "").encode(), expected.encode()):
                return reply(401, {})
        now = int(time.time() * 1000)
        try:
            if method == "GET":
                query = parse_qs(env.get("QUERY_STRING", ""), keep_blank_values=True)
                if "metric" in query and query["metric"] != ["http"]:
                    return reply(400, {"error": "invalid metric"})
                read = self.community_summary if url == COMMUNITY else self.summary
                return reply(200, read(now, http="metric" in query))
            if env.get("CONTENT_TYPE", "").split(";")[0].strip().lower() != "application/json":
                return reply(415, {})
            length = int(env.get("CONTENT_LENGTH") or 0)
            if not 0 < length <= MAX_BYTES:
                return reply(413, {})
            raw = env["wsgi.input"].read(length)
            if len(raw) != length:
                return reply(400, {})
            body = json.loads(raw.decode("utf-8"))
            if type(body) is not dict:
                raise ValueError
            http = "metric" in body
            if http and body.pop("metric") != "http":
                return reply(400, {"error": "invalid metric"})
            if public_post:
                limit = self.http_community_limit if http else self.community_limit
                if not limit.allow(env):
                    return reply(429, {"error": "community request limit"})
            parse = parse_community if public_post else parse_samples
            rows = parse(body, now, http)
            who = regional_quality.visitor(env, lookup) if public_post and http and rows[0][0] != "custom" else None
            result = self.write(rows, now, community=public_post, http=http, visitor=who)
            if result is None:
                return reply(429, {"error": "capacity reached"})
            return reply(200, result)
        except (ValueError, RecursionError):
            return reply(400, {"error": "invalid batch"})
        except sqlite3.Error:
            return reply(503, {"error": "store unavailable"})


def create_app():
    return Store(os.environ["KANKAN_DB"], os.environ["KANKAN_HOME_WRITE_TOKEN"],
                 os.environ["KANKAN_HOME_READ_TOKEN"])
