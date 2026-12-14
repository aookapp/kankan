"""Regional HTTP quality hints. The optional publisher catalog is local, never fetched.

Read-only operational export:
  python -B server/regional_quality.py --db DB --catalog CATALOG [--out REPORT]
"""
from __future__ import annotations

import argparse
import hmac
import ipaddress
import json
import math
import os
import re
import secrets
import sqlite3
import statistics
import tempfile
import time
from contextlib import closing
from dataclasses import dataclass
from functools import lru_cache
from itertools import groupby
from pathlib import Path

TTL = 1800
SLOT = TTL * 1000
RETENTION = 7 * 86400000
MAX_AGE = 15 * 60000
MAX_SKEW = 60000
EVIDENCE = 6 * 3600000
MIN_NETWORKS = 3
MAX_VOTES = 200000
MAX_ITEMS = 2000
MAX_CATALOG = 8 * 1024 * 1024
AREA = re.compile(r"(?:1[1-5]|2[1-3]|3[1-7]|4[1-6]|5[0-4]|6[1-5]|71|81|82)\.(?:mobile|telecom|unicom)")
ID = re.compile(r"[0-9a-f]{64}")


def _ids(values):
    if type(values) is not list or any(type(x) is not str or not ID.fullmatch(x) for x in values):
        raise ValueError("Expected a list of address digests")
    return frozenset(values)


def _unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate catalog key")
    return result


@dataclass(frozen=True)
class Catalog:
    national: frozenset
    mobile: frozenset
    regions: dict

    def includes(self, area, key, profile="all"):
        if profile == "custom" or (profile == "hn" and area != "41.mobile"):
            return False
        if profile == "cn":
            return key in self.national
        return profile in ("all", "hn") and (
            key in self.national or (area.endswith(".mobile") and key in self.mobile)
            or key in self.regions.get(area, ())
        )


@lru_cache(maxsize=2)
def _catalog(path, signature):
    # The signature invalidates cached content on an atomic catalog replacement.
    with path.open("rb") as source:
        raw = source.read(MAX_CATALOG + 1)
    if len(raw) > MAX_CATALOG:
        raise ValueError("Publisher catalog too large")
    data = json.loads(raw.decode("utf-8-sig"), object_pairs_hook=_unique)
    if (type(data) is not dict or set(data) != {"schema", "national", "mobile", "regions"}
            or type(data["schema"]) is not int or data["schema"] != 1
            or type(data["regions"]) is not dict
            or any(not AREA.fullmatch(area) for area in data["regions"])):
        raise ValueError("Invalid publisher catalog")
    return Catalog(_ids(data["national"]), _ids(data["mobile"]),
                   {area: _ids(ids) for area, ids in data["regions"].items()})


def catalog(path):
    if not path:
        return None
    try:
        file = Path(path)
        if not file.is_file():
            return None
        stat = file.stat()
        return _catalog(file, (stat.st_ino, stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns))
    except (OSError, ValueError, RecursionError, TypeError):
        return None


@dataclass(frozen=True, repr=False)
class Visitor:
    area: str
    prefix: bytes
    catalog: Catalog


def _address(value):
    if type(value) is not str or len(value) > 45 or "%" in value:
        raise ValueError
    ip = ipaddress.ip_address(value)
    if ip.version == 6 and ip.ipv4_mapped is not None:
        return ip.ipv4_mapped
    return ip


def visitor(env, lookup):
    """No user-provided area, identity, GeoIP fallback header or XFF is authoritative."""
    if os.environ.get("KANKAN_TRUST_CF_PROXY") != "1" or lookup is None:
        return None
    try:
        if not _address(env.get("REMOTE_ADDR")).is_loopback:
            return None
        ip = _address(env.get("HTTP_CF_CONNECTING_IP"))
        if not ip.is_global or ip.is_multicast:
            return None
        routes = catalog(os.environ.get("KANKAN_RANK_CATALOG"))
        if routes is None:
            return None
        region, carrier = lookup(str(ip))
        if type(region) is not str or type(carrier) is not str:
            return None
        area = region + "." + carrier
        if not AREA.fullmatch(area):
            return None
        # Only the transient prefix reaches the deduper. Never bind it to SQL.
        return Visitor(area, ip.packed[:3 if ip.version == 4 else 7], routes)
    except (OSError, ValueError, TypeError, sqlite3.Error):
        return None


def initialize(db):
    db.executescript("""
        CREATE TABLE IF NOT EXISTS regional_salts (
            slot INTEGER PRIMARY KEY, salt BLOB NOT NULL
        );
        CREATE TABLE IF NOT EXISTS regional_votes (
            area TEXT NOT NULL, id TEXT NOT NULL, slot INTEGER NOT NULL,
            voter BLOB NOT NULL, received INTEGER NOT NULL, observed INTEGER NOT NULL,
            ok INTEGER NOT NULL, ms INTEGER NOT NULL,
            PRIMARY KEY(slot,id,voter), UNIQUE(area,id,observed)
        ) WITHOUT ROWID;
        CREATE INDEX IF NOT EXISTS regional_area ON regional_votes(area,id,slot);
    """)


def prune(db, now):
    cutoff = now - RETENTION
    db.execute("DELETE FROM regional_votes WHERE slot<=? AND received<=?", (cutoff // SLOT, cutoff))
    db.execute("DELETE FROM regional_salts WHERE slot<?", (now // SLOT - 1,))


def record(db, accepted, who, now):
    """Called after the legacy INSERT and capacity check, inside the same transaction."""
    prune(db, now)
    if who is None:
        return
    # At most one sample per URL in a batch, independent of client ordering.
    unique = {}
    for profile, region, carrier, key, stamp, ok, _, ms in accepted:
        if (who.area != region + "." + carrier or not now - MAX_AGE <= stamp <= now + MAX_SKEW
                or not who.catalog.includes(who.area, key, profile)):
            continue
        if key not in unique or stamp > unique[key][0]:
            unique[key] = stamp, ok, ms
    if not unique or db.execute("SELECT COUNT(*) FROM regional_votes").fetchone()[0] + len(unique) > MAX_VOTES:
        return

    slot = now // SLOT
    db.execute("INSERT OR IGNORE INTO regional_salts VALUES (?,?)", (slot, secrets.token_bytes(32)))
    salts = dict(db.execute("SELECT slot,salt FROM regional_salts WHERE slot IN (?,?)", (slot - 1, slot)))
    for key, (stamp, ok, ms) in unique.items():
        # Tags are unlinkable across streams and half-hour windows. Keep the previous
        # salt just long enough to enforce 30 rolling minutes across a slot boundary.
        material = bytes.fromhex(key) + who.prefix
        tag = hmac.digest(salts[slot], material, "sha256")[:16]
        previous = hmac.digest(salts[slot - 1], material, "sha256")[:16] if slot - 1 in salts else None
        db.execute("""
            INSERT OR IGNORE INTO regional_votes (area,id,slot,voter,received,observed,ok,ms)
            SELECT ?,?,?,?,?,?,?,? WHERE NOT EXISTS (
                SELECT 1 FROM regional_votes WHERE slot=? AND id=? AND voter=? AND received>?
            )
        """, (who.area, key, slot, tag, now, stamp, ok, ms, slot - 1, key, previous, now - SLOT))


def _score(good, total):
    """95% Wilson lower bound. Latency costs at most 20% of the reliability score."""
    p, z = len(good) / total, 1.96
    margin = z * math.sqrt((p * (1 - p) + z * z / (4 * total)) / total)
    lower = (p + z * z / (2 * total) - margin) / (1 + z * z / total)
    latency = min(1, statistics.median(good) / 5000) if good else 1
    return max(0, min(100, round(100 * lower * (1 - 0.2 * latency))))


def _rank(rows, now):
    last_slot = last_score = last_seen = degraded = score = None
    poor = healthy = 0
    for slot, ballot in groupby(rows, key=lambda row: row[2]):
        votes = list(ballot)
        n = len(votes)
        if n < MIN_NETWORKS:
            # A lone network can neither sustain nor erase a previous consensus.
            continue
        if last_slot is None or slot != last_slot + 1:
            poor = healthy = 0
            last_score = degraded = score = None
        good = [ms for _, _, _, _, ok, ms in votes if ok]
        # A lone later voter cannot push the expiry time into the future or
        # veto a two-thirds recovery. The clock starts when this slot met quorum.
        last_seen = sorted(row[3] for row in votes)[MIN_NETWORKS - 1]
        poor = poor + 1 if len(good) * 5 <= n else 0
        healthy = healthy + 1 if len(good) * 3 >= 2 * n else 0
        if poor >= 2:
            degraded = last_seen
        elif healthy >= 2:
            degraded = None
        value = _score(good, n)
        if last_score is not None:
            # Give each qualifying window equal weight, not each individual upload.
            score = (last_score + value + 1) // 2
        last_score, last_slot = value, slot

    if score is None or last_seen <= now - EVIDENCE:
        return None
    state = "normal"
    if degraded is not None and degraded > now - EVIDENCE:
        state = "recovering" if healthy else "cooldown"
    return score, state


def rankings(db, routes, now, area=None):
    if routes is None or not db.execute(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='regional_votes'").fetchone():
        return {}
    # The extra slot lets a just-in-range window establish a consecutive pair.
    sql = """SELECT area,id,slot,received,ok,ms FROM regional_votes
             WHERE slot>=? AND received<=?"""
    params = [(now - EVIDENCE) // SLOT - 1, now]
    if area is not None:
        sql += " AND area=?"
        params.append(area)
    rows = db.execute(sql + " ORDER BY area,id,slot", params)
    result = {}
    for (scope, key), ballots in groupby(rows, key=lambda row: row[:2]):
        if not AREA.fullmatch(scope) or not ID.fullmatch(key) or not routes.includes(scope, key):
            continue
        rank = _rank(ballots, now)
        if rank is not None:
            score, state = rank
            result.setdefault(scope, []).append({"id": key, "score": score, "state": state})
    order = {"normal": 0, "recovering": 1, "cooldown": 2}
    for scope, items in result.items():
        items.sort(key=lambda item: (order[item["state"]], -item["score"], item["id"]))
        result[scope] = items[:MAX_ITEMS]
    return result


def nearby(path, who, now):
    region, carrier = ("00", "unknown")
    items = []
    if who is not None:
        region, carrier = who.area.split(".")
        try:
            with closing(sqlite3.connect(Path(path).resolve().as_uri() + "?mode=ro", uri=True)) as db:
                items = rankings(db, who.catalog, now, who.area).get(who.area, [])
        except (sqlite3.Error, OSError, ValueError, TypeError, OverflowError):
            pass
    return {"schema": 1, "region": region, "carrier": carrier, "ttl": TTL, "items": items}


def report(path, catalog_path, now):
    routes = catalog(catalog_path)
    if routes is None:
        raise ValueError("Invalid or missing publisher catalog")
    with closing(sqlite3.connect(Path(path).resolve().as_uri() + "?mode=ro", uri=True)) as db:
        regions = rankings(db, routes, now)
    return {"schema": 1, "generatedAt": now, "regions": regions}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db", type=Path, required=True)
    parser.add_argument("--catalog", type=Path, required=True)
    parser.add_argument("--now-ms", type=int)
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    now = args.now_ms if args.now_ms is not None else int(time.time() * 1000)
    if now <= 0 or now > 2**53 - 1:
        parser.error("Invalid timestamp")
    try:
        output = json.dumps(report(args.db, args.catalog, now), separators=(",", ":"))
        if args.out is None:
            print(output)
        else:
            if args.out.exists() and any(args.out.samefile(path) for path in (args.db, args.catalog)):
                parser.error("Choose an output separate from the input files")
            staging = None
            try:
                with tempfile.NamedTemporaryFile("w", encoding="utf-8", delete=False, dir=args.out.parent) as temp:
                    staging = Path(temp.name)
                    temp.write(output + "\n")
                staging.replace(args.out)
            finally:
                if staging is not None:
                    staging.unlink(missing_ok=True)
    except (OSError, ValueError, sqlite3.Error):
        parser.error("Cannot prepare regional report")


if __name__ == "__main__":
    main()
