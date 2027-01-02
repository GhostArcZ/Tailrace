#!/usr/bin/env python3
"""Makes app/src/main/res/raw/countries.bin: which country an address is registered in.

Source: the geo-whois-asn-country CSV files of https://github.com/sapics/ip-location-db (CC0).
Usage: python3 build.py <ipv4.csv> <ipv6.csv> <out>   (see README.md here)

The file, gzipped, numbers big-endian:
  1 byte   how many countries; then two letters for each
  then twice, for IPv4 (whole addresses) and IPv6 (their first 48 bits):
  4 bytes  how many ranges
  varints  each range's start, as the difference from the one before (7 bits a byte, low bits first)
  bytes    each range's country, 1-based; 0 is none
A range ends where the next one starts.
"""
import csv
import gzip
import ipaddress
import struct
import sys


def ranges(path, shift):
    """[start, country] in order; None fills the gaps."""
    with open(path, newline="") as f:
        rows = sorted((int(ipaddress.ip_address(first)), int(ipaddress.ip_address(last)), country) for first, last, country in csv.reader(f))
    out = []
    end = -1
    for first, last, country in rows:
        a = first >> shift
        b = last >> shift
        # Networks smaller than /48 fall together: the first one keeps the place.
        a = max(a, end + 1)
        if b < a:
            continue
        if a > end + 1:
            add(out, end + 1, None)
        add(out, a, country)
        end = b
    add(out, end + 1, None)
    return out


def add(out, start, country):
    if not out or out[-1][1] != country:
        out.append((start, country))


def varint(n):
    b = bytearray()
    while n > 127:
        b.append(n & 127 | 128)
        n >>= 7
    b.append(n)
    return bytes(b)


def main(v4, v6, target):
    tables = [ranges(v4, 0), ranges(v6, 80)]
    codes = sorted({c for t in tables for _, c in t if c})
    assert len(codes) < 256 and all(len(c) == 2 and c.isupper() for c in codes)
    index = {None: 0, **{c: i + 1 for i, c in enumerate(codes)}}
    out = bytearray([len(codes)]) + "".join(codes).encode()
    for table in tables:
        out += struct.pack(">i", len(table))
        before = 0
        for start, _ in table:
            out += varint(start - before)
            before = start
        out += bytes(index[c] for _, c in table)
    with open(target, "wb") as f, gzip.GzipFile("", "wb", 9, f, mtime=0) as z:
        z.write(out)
    print(len(codes), "countries,", len(tables[0]), "and", len(tables[1]), "ranges")


if __name__ == "__main__":
    main(*sys.argv[1:])
