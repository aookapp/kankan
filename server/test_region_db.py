import os
import tempfile
import unittest
from ipaddress import IPv4Address, IPv6Address
from pathlib import Path
from zlib import crc32

import region_db as db


class RegionTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "regions.bin"
        self.addCleanup(db._read.cache_clear)

    def table(self):
        v4 = db.V4.pack(IPv4Address("36.133.36.0").packed, IPv4Address("36.133.47.255").packed, 41, 1)
        v6 = db.V6.pack(IPv6Address("2409:8044::").packed, IPv6Address("2409:8044::ffff").packed, 41, 1)
        return db.HEADER.pack(b"KRG1", 1, 1, crc32(v4 + v6)) + v4 + v6

    def test_edges_and_mapped_addresses(self):
        self.path.write_bytes(self.table())
        for ip in ("36.133.36.0", "36.133.47.255", "::ffff:36.133.36.1", "2409:8044::", "2409:8044::ffff"):
            self.assertEqual(db.lookup(ip, self.path), ("41", "mobile"))
        for ip in ("36.133.35.255", "36.133.48.0", "2409:8043::", "2409:8044::1:0"):
            self.assertEqual(db.lookup(ip, self.path), db.UNKNOWN)

    def test_invalid_inputs(self):
        self.path.write_bytes(self.table())
        for ip in (None, 7, "", "192.168.0.1", "::1", "36.133.36.1,1.2.3.4",
                   "2409:8044::1%2", "ff02::1", "36.133.36.1:80"):
            self.assertEqual(db.lookup(ip, self.path), db.UNKNOWN)

    def test_missing_truncated_or_damaged_database(self):
        self.assertEqual(db.lookup("36.133.36.1", self.path), db.UNKNOWN)
        for data in (b"", self.table()[:-1], self.table()[:-1] + b"\x02"):
            self.path.write_bytes(data)
            db._read.cache_clear()
            self.assertEqual(db.lookup("36.133.36.1", self.path), db.UNKNOWN)

    def test_merge_keeps_gaps_and_carrier_changes(self):
        self.path.write_text(
            "1.0.0.0|1.0.0.1|中国|河南省|郑州市|移动|CN\n"
            "1.0.0.2|1.0.0.3|中国|河南省|洛阳市|中国移动|CN\n"
            "1.0.0.4|1.0.0.5|Australia|0|0|0|AU\n"
            "1.0.0.6|1.0.0.7|中国|河南省|0|铁通|CN\n"
            "1.0.0.8|1.0.0.9|中国|河南省|0|联通|CN\n"
            "1.0.0.10|1.0.0.11|中国|台湾省|0|中华电信|CN\n"
            "1.0.0.12|1.0.0.13|中国|广东省|0|0|CN\n",
            encoding="utf-8")
        ranges = list(db._ranges(self.path, IPv4Address))
        self.assertEqual([info for _, _, info in ranges], [(41, 1), (41, 1), (41, 2), (71, 4), (44, 0)])
        self.assertEqual(ranges[0][1], int(IPv4Address("1.0.0.3")))

    @unittest.skipUnless(os.environ.get("KANKAN_TEST_GEO"), "set KANKAN_TEST_GEO to check built data")
    def test_pinned_data(self):
        path = os.environ["KANKAN_TEST_GEO"]
        for ip in ("36.133.36.0", "2409:8044::"):
            self.assertEqual(db.lookup(ip, path), ("41", "mobile"))
        self.assertEqual(db.lookup("1.2.8.1", path), ("11", "unicom"))
        self.assertEqual(db.lookup("1.0.1.1", path), ("35", "telecom"))
        self.assertEqual(db.lookup("1.0.0.1", path), db.UNKNOWN)
        data, n4, n6 = db._read(path)
        self.assertEqual((n4, n6), (27496, 8099))
        start = db.HEADER.size
        for record, kind, count in ((db.V4, IPv4Address, n4), (db.V6, IPv6Address, n6)):
            for _ in range(count):
                begin, end, province, carrier = record.unpack_from(data, start)
                start += record.size
                for raw in (begin, end):
                    address = kind(raw)
                    if address.is_global:
                        self.assertEqual(db.lookup(str(address), path),
                                         (f"{province:02d}", db.CARRIERS[carrier]))


if __name__ == "__main__":
    unittest.main()
