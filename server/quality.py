"""Single-household quality store. Run behind an HTTPS reverse proxy."""
import hmac
import json
import os
import re
import sqlite3
import time
from contextlib import closing
from http import HTTPStatus
from pathlib import Path

WINDOW = 7 * 86400000
MAX_BYTES = 512 * 1024
FIELDS = {"id", "time", "ok", "firstMs", "width", "height"}
STATIC = {"/": ("index.html", "text/html"), "/report.js": ("report.js", "text/javascript")}


def parse(raw, now):
    body = json.loads(raw)
    if type(body) is not dict or set(body) != {"samples"}:
        raise ValueError
    rows = body["samples"]
    if type(rows) is not list or not 1 <= len(rows) <= 2000:
        raise ValueError
    values = []
    for row in rows:
        if type(row) is not dict or set(row) != FIELDS:
            raise ValueError
        if type(row["id"]) is not str or not re.fullmatch("[0-9a-f]{64}", row["id"]):
            raise ValueError
        if type(row["ok"]) is not bool or any(type(row[k]) is not int
                for k in ("time", "firstMs", "width", "height")):
            raise ValueError
        if not now - WINDOW <= row["time"] <= now + 300000:
            raise ValueError
        if row["ok"]:
            if not (0 <= row["firstMs"] <= 15000 and
                    0 < row["width"] <= 16384 and 0 < row["height"] <= 16384):
                raise ValueError
        elif (row["firstMs"], row["width"], row["height"]) != (-1, 0, 0):
            raise ValueError
        values.append(tuple(row[k] for k in ("id", "time", "ok", "firstMs", "width", "height")))
    return values


class Store:
    def __init__(self, path, write, read):
        if not all(re.fullmatch(r"[\x21-\x7e]{32,512}", v) for v in (write, read)) or write == read:
            raise ValueError("Configure distinct read and write tokens")
        self.path = path
        self.keys = {"/v1/report": ("POST", "Bearer " + write),
                     "/v1/quality": ("GET", "Bearer " + read)}
        with closing(sqlite3.connect(path)) as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS samples (
                    id TEXT NOT NULL, time INTEGER NOT NULL, ok INTEGER NOT NULL,
                    firstMs INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL,
                    PRIMARY KEY(id,time)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS by_time ON samples(time);
            """)

    def write(self, values, now):
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("DELETE FROM samples WHERE time < ?", (now - WINDOW,))
            before = db.total_changes
            db.executemany("INSERT OR IGNORE INTO samples VALUES(?,?,?,?,?,?)", values)
            return {"accepted": db.total_changes - before}

    def summary(self, now):
        with closing(sqlite3.connect(self.path)) as db:
            db.row_factory = sqlite3.Row
            rows = db.execute("""
                WITH stats AS (
                    SELECT id, MAX(time) AS time, COUNT(*) AS samples, SUM(ok) AS passes
                    FROM samples WHERE time >= ? GROUP BY id
                    ORDER BY time DESC, id LIMIT 2000
                )
                SELECT s.*, stats.passes, stats.samples FROM stats JOIN samples s USING(id,time)
                ORDER BY s.time DESC, s.id
            """, (now - WINDOW,))
            return {"samples": [dict(r, ok=bool(r["ok"])) for r in rows]}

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
        if url not in self.keys:
            return reply(404, {})
        method, expected = self.keys[url]
        if env["REQUEST_METHOD"] != method:
            return reply(405, {})
        if not hmac.compare_digest(env.get("HTTP_AUTHORIZATION", "").encode(), expected.encode()):
            return reply(401, {})
        now = int(time.time() * 1000)
        try:
            if method == "GET":
                return reply(200, self.summary(now))
            if env.get("CONTENT_TYPE", "").split(";")[0].strip().lower() != "application/json":
                return reply(415, {})
            length = int(env.get("CONTENT_LENGTH") or 0)
            if not 0 < length <= MAX_BYTES:
                return reply(413, {})
            raw = env["wsgi.input"].read(length)
            if len(raw) != length:
                return reply(400, {})
            values = parse(raw.decode("utf-8"), now)
            return reply(200, self.write(values, now))
        except (ValueError, RecursionError):
            return reply(400, {"error": "invalid batch"})
        except sqlite3.Error:
            return reply(503, {"error": "store unavailable"})


def create_app():
    return Store(os.environ["KANKAN_DB"], os.environ["KANKAN_HOME_WRITE_TOKEN"],
                 os.environ["KANKAN_HOME_READ_TOKEN"])
