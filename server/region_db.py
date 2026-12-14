"""Offline province/ISP lookup for trusted Cloudflare client addresses only.

Build: python region_db.py CACHE_DIR OUTPUT_DIR [--download]
The public source files are fetched only during an explicit build. The runtime
does no network I/O and never records addresses. Restart workers after updates.
"""
from functools import lru_cache
from hashlib import sha256
from ipaddress import IPv4Address, IPv6Address, ip_address
from pathlib import Path
from struct import Struct
from zlib import crc32

SOURCE = "https://raw.githubusercontent.com/lionsoul2014/ip2region/90ffc814a235c539d554a55fa01593769cbecf1f/"
INPUTS = {
    "data/ipv4_source.txt": "67fa8390b65e51b8de4da9d64012f7270feefc0c81dd008083a95352b1ec02f5",
    "data/ipv6_source.txt": "022fcac8f293ae5f7deff1bdcd79d243ae3ee2f3c1cd17a953f2c9634f207bda",
    "LICENSE.md": "fe01f2f8fcaafac539154e6aa80b0b7f8af54e01dc4d52322f72971991c6280e",
}
PROVINCES = {
    "北京市": 11, "天津市": 12, "河北省": 13, "山西省": 14, "内蒙古": 15,
    "辽宁省": 21, "吉林省": 22, "黑龙江省": 23, "上海市": 31, "江苏省": 32,
    "浙江省": 33, "安徽省": 34, "福建省": 35, "江西省": 36, "山东省": 37,
    "河南省": 41, "湖北省": 42, "湖南省": 43, "广东省": 44, "广西": 45,
    "海南省": 46, "重庆市": 50, "四川省": 51, "贵州省": 52, "云南省": 53,
    "西藏": 54, "陕西省": 61, "甘肃省": 62, "青海省": 63, "宁夏": 64,
    "新疆": 65, "台湾省": 71, "香港特别行政区": 81, "澳门特别行政区": 82,
    "广州": 44, "武汉": 42,
}
PROVIDERS = {
    "移动": 1, "中国移动": 1, "中移铁通": 1, "铁通": 1,
    "联通": 2, "中国联通": 2, "电信": 3, "中国电信": 3,
    "": 0, "0": 0,
}
CARRIERS = ("unknown", "mobile", "unicom", "telecom", "other")
UNKNOWN = ("00", "unknown")
DEFAULT_DB = Path(__file__).with_name("regions.bin")
HEADER = Struct(">4sIII")  # magic, IPv4 count, IPv6 count, payload checksum
V4, V6 = Struct(">4s4sBB"), Struct(">16s16sBB")


def _ranges(path, address_type):
    last = None
    with path.open(encoding="utf-8") as stream:
        for row in stream:
            start, end, _, province, _, provider, country = row.rstrip("\r\n").split("|")
            if country != "CN":
                continue
            first, final = int(address_type(start)), int(address_type(end))
            if final < first or (last and first <= last[1]):
                raise ValueError("invalid or overlapping source range")
            info = PROVINCES.get(province, 0), PROVIDERS.get(provider, 4)
            if last and first == last[1] + 1 and last[2] == info:
                last = last[0], final, info
            else:
                if last:
                    yield last
                last = first, final, info
    if last:
        yield last


def build(cache, output, download=False):
    cache.mkdir(parents=True, exist_ok=True)
    output.mkdir(parents=True, exist_ok=True)
    for name, digest in INPUTS.items():
        target = cache / Path(name).name
        if download:
            from urllib.request import urlopen
            from shutil import copyfileobj
            partial = target.with_suffix(".partial")
            with urlopen(SOURCE + name, timeout=90) as response, partial.open("wb") as dest:
                copyfileobj(response, dest)
        else:
            partial = target
        sha = sha256()
        with partial.open("rb") as data:
            for chunk in iter(lambda: data.read(1024 * 1024), b""):
                sha.update(chunk)
        if sha.hexdigest() != digest:
            raise ValueError(f"checksum mismatch: {name}")
        if download:
            partial.replace(target)
    payload = bytearray()
    counts = []
    for family, kind, layout, width in ((4, IPv4Address, V4, 4), (6, IPv6Address, V6, 16)):
        count = 0
        for start, end, info in _ranges(cache / f"ipv{family}_source.txt", kind):
            payload.extend(layout.pack(start.to_bytes(width, "big"), end.to_bytes(width, "big"), *info))
            count += 1
        if not count:
            raise ValueError("empty address table")
        counts.append(count)
    (output / "LICENSE.md").write_bytes((cache / "LICENSE.md").read_bytes())
    staging = output / "regions.bin.partial"
    staging.write_bytes(HEADER.pack(b"KRG1", *counts, crc32(payload)) + payload)
    staging.replace(output / "regions.bin")
    _read.cache_clear()
    return counts


@lru_cache(maxsize=2)
def _read(path):
    try:
        data = Path(path).read_bytes()
    except OSError:
        return None
    if len(data) < HEADER.size:
        return None
    magic, n4, n6, checksum = HEADER.unpack_from(data)
    if (magic != b"KRG1" or len(data) != HEADER.size + n4 * V4.size + n6 * V6.size
            or crc32(memoryview(data)[HEADER.size:]) != checksum):
        return None
    return data, n4, n6


def lookup(ip: str, path=DEFAULT_DB) -> tuple[str, str]:
    """Return an estimate, never an identity. Pass one trusted edge IP, never XFF."""
    if not isinstance(ip, str) or len(ip) > 45 or "%" in ip:
        return UNKNOWN
    try:
        address = ip_address(ip)
    except ValueError:
        return UNKNOWN
    if isinstance(address, IPv6Address) and address.ipv4_mapped:
        address = address.ipv4_mapped
    if not address.is_global or address.is_multicast:
        return UNKNOWN
    db = _read(path)
    if db is None:
        return UNKNOWN
    data, n4, n6 = db
    if address.version == 4:
        offset, layout, high = HEADER.size, V4, n4
    else:
        offset, layout, high = HEADER.size + V4.size * n4, V6, n6
    packed = address.packed
    low = 0
    while low < high:
        mid = (low + high) // 2
        first, final, province, carrier = layout.unpack_from(data, offset + layout.size * mid)
        if packed < first:
            high = mid
        elif packed > final:
            low = mid + 1
        else:
            if carrier >= len(CARRIERS) or province > 99:
                return UNKNOWN
            return f"{province:02d}", CARRIERS[carrier]
    return UNKNOWN


if __name__ == "__main__":
    import argparse
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("cache", type=Path)
    cli.add_argument("output", type=Path)
    cli.add_argument("--download", action="store_true")
    args = cli.parse_args()
    v4, v6 = build(args.cache, args.output, args.download)
    print(f"IPv4: {v4} ranges, IPv6: {v6} ranges")
