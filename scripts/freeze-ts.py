#!/usr/bin/env python3
"""Lässt in einer MPEG-TS-Datei ab einer Stelle nur das Bild stehen, der Ton läuft weiter – für den Bedienungstest.

    python3 scripts/freeze-ts.py testbild.ts steht.ts 8      # ab Sekunde 8

Dafür springt die Zeit der Bildspur um 10 Minuten nach vorne (wie bei gestörten Anbieter-Streams): Der Player hat die Bilder,
zeigt sie aber erst, wenn der Ton dort angekommen ist.
"""
import sys

JUMP = 600 * 90000


def stamp(b, i):
    return ((b[i] >> 1) & 7) << 30 | b[i + 1] << 22 | (b[i + 2] >> 1) << 15 | b[i + 3] << 7 | b[i + 4] >> 1


def put(b, i, t):
    t &= (1 << 33) - 1
    b[i] = (b[i] & 0xF0) | ((t >> 30) & 7) << 1 | 1
    b[i + 1] = (t >> 22) & 0xFF
    b[i + 2] = ((t >> 15) & 0x7F) << 1 | 1
    b[i + 3] = (t >> 7) & 0xFF
    b[i + 4] = (t & 0x7F) << 1 | 1


src, dst, after = sys.argv[1], sys.argv[2], float(sys.argv[3])
data = bytearray(open(src, "rb").read())
first = None
moved = 0
for p in range(0, len(data) - 187, 188):
    if data[p] != 0x47 or not data[p + 1] & 0x40 or not data[p + 3] & 0x10:       # nur Pakete, in denen ein PES-Kopf beginnt
        continue
    i = p + 4 + (1 + data[p + 4] if data[p + 3] & 0x20 else 0)
    if data[i:i + 3] != b"\0\0\1" or not 0xE0 <= data[i + 3] <= 0xEF:             # nur Bildspur
        continue
    flags = data[i + 7]
    if not flags & 0x80:
        continue
    pts = stamp(data, i + 9)
    first = pts if first is None else first
    if (pts - first) / 90000 < after:
        continue
    put(data, i + 9, pts + JUMP)
    if flags & 0x40:
        put(data, i + 14, stamp(data, i + 14) + JUMP)
    moved += 1
open(dst, "wb").write(data)
print("Bilder verschoben:", moved)
