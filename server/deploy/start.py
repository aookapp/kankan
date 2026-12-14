"""Start the active quality service or an isolated, data-free standby listener."""
import os
import sqlite3
import sys
from contextlib import closing
from pathlib import Path


def port():
    value = os.environ.get("KANKAN_QUALITY_PORT", "18761")
    if not value.isascii() or not value.isdecimal() or not 1024 <= int(value) <= 65535:
        raise SystemExit("Invalid KANKAN_QUALITY_PORT")
    return int(value)


def check_database(file, initialize):
    if not file.exists() or not file.stat().st_size:
        if initialize and not any(Path(str(file) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")):
            return
        raise SystemExit("Missing database. Restore a backup or opt in to first initialization.")
    # A previously deployed version can have only the original household table.
    # Store initializes newer tables on startup. Do not require the new schema here.
    with closing(sqlite3.connect(file.as_uri() + "?mode=ro", uri=True)) as db:
        tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        if not tables.intersection({"samples", "community", "http_samples", "http_community"}):
            raise SystemExit("No quality report tables found")
        if db.execute("PRAGMA quick_check(1)").fetchone() != ("ok",):
            raise SystemExit("SQLite quick check failed")


def check_mounts():
    import region_db
    import regional_quality

    file = Path(os.environ["KANKAN_DB"])
    uid, gid = os.geteuid(), os.getegid()
    state = file.parent.stat()
    if (not uid or not gid or state.st_uid != uid or state.st_gid != gid
            or (state.st_mode & 0o777) != 0o700 or not os.access(file.parent, os.R_OK | os.W_OK | os.X_OK)):
        raise SystemExit("State directory must be owned by the non-root service UID:GID with mode 0700")
    for suffix in ("", "-wal", "-shm", "-journal"):
        part = Path(str(file) + suffix)
        if part.is_symlink() or (part.exists() and (not part.is_file() or not os.access(part, os.R_OK | os.W_OK))):
            raise SystemExit("Invalid SQLite state file or permissions")
    check_database(file, os.environ.get("KANKAN_QUALITY_INIT") == "1")
    if region_db._read(region_db.DEFAULT_DB) is None:
        raise SystemExit("Missing or invalid offline location data")
    if regional_quality.catalog(os.environ["KANKAN_RANK_CATALOG"]) is None:
        raise SystemExit("Missing or invalid approved catalog")


def standby_mode():
    mode = os.environ.get("KANKAN_QUALITY_STANDBY", "0")
    if mode not in ("0", "1"):
        raise SystemExit("Invalid KANKAN_QUALITY_STANDBY")
    return mode == "1"


def standby(env, respond):
    # No request body, credentials, database, directory or business imports.
    probe = (env.get("REQUEST_METHOD") == "GET" and env.get("PATH_INFO") == "/healthz"
             and not env.get("QUERY_STRING"))
    body = b'{"mode":"standby"}'
    respond("200 OK" if probe else "503 Service Unavailable", [
        ("Content-Type", "application/json"), ("Content-Length", str(len(body))),
        ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff"),
    ])
    return [body]


def health():
    # The region endpoint accepts no visibility token and never writes to SQLite.
    import http.client
    import json

    waiting = standby_mode()
    with closing(http.client.HTTPConnection("127.0.0.1", port(), timeout=3)) as client:
        client.request("GET", "/healthz" if waiting else "/v1/region")
        response = client.getresponse()
        if response.status != 200:
            raise SystemExit(1)
        payload = json.loads(response.read(4096))
        if waiting:
            if payload != {"mode": "standby"}:
                raise SystemExit(1)
        elif not isinstance(payload, dict) or set(payload) != {"region", "carrier"}:
            raise SystemExit(1)


def start():
    bind = "127.0.0.1:" + str(port())
    os.umask(0o077)
    if standby_mode():
        if not os.geteuid() or not os.getegid():
            raise SystemExit("Standby must use a non-root UID:GID")
        app = "start:standby"
    else:
        check_mounts()
        app = "quality:create_app()"
    os.environ.pop("GUNICORN_CMD_ARGS", None)
    os.execv(sys.executable, [
        sys.executable, "-m", "gunicorn", "--bind", bind, "--workers", "1", "--threads", "2",
        "--timeout", "20", "--graceful-timeout", "25", "--worker-tmp-dir", "/tmp",
        "--umask", "63", app,
    ])


if __name__ == "__main__":
    if sys.argv[1:] == ["health"]:
        health()
    else:
        start()
