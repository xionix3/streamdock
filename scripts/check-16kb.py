#!/usr/bin/env python3
"""Prüft, ob alle 64-Bit-Bibliotheken in einer APK oder einem App-Bundle für Speicherseiten mit 16 KB taugen.

Google Play verlangt das für Releases in der Produktion: Jedes ladbare Segment (PT_LOAD) einer .so-Datei
für arm64-v8a und x86_64 muss mindestens auf 16 KB (16384) ausgerichtet sein.

Aufruf: python3 scripts/check-16kb.py app-release.apk [app-release.aab ...]
Ende mit 1, wenn eine Bibliothek nicht passt.
"""
import struct
import sys
import zipfile

NEED = 16384
ABIS = ('arm64-v8a', 'x86_64')
PT_LOAD = 1


def load_alignments(data):
    """Ausrichtung aller PT_LOAD-Segmente einer ELF-Datei (nur 64 Bit) → Liste, oder None, wenn es keine ELF64 ist"""
    if len(data) < 64 or data[:4] != b'\x7fELF' or data[4] != 2:
        return None
    end = '<' if data[5] == 1 else '>'
    e_phoff = struct.unpack_from(end + 'Q', data, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from(end + 'HH', data, 54)
    out = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if off + 56 > len(data):
            break
        p_type = struct.unpack_from(end + 'I', data, off)[0]
        if p_type == PT_LOAD:
            out.append(struct.unpack_from(end + 'Q', data, off + 48)[0])
    return out


def check(path):
    bad, good = [], []
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            name = info.filename
            if not name.endswith('.so'):
                continue
            parts = name.split('/')
            if len(parts) < 3 or parts[-2] not in ABIS:
                continue
            aligns = load_alignments(z.read(name))
            if aligns is None:
                bad.append((name, 'keine 64-Bit-ELF-Datei'))
            elif not aligns or min(aligns) < NEED:
                bad.append((name, 'Ausrichtung ' + ', '.join(str(a) for a in aligns)))
            else:
                good.append((name, min(aligns)))
    for name, a in good:
        print(f'  ok      {name} ({a})')
    for name, why in bad:
        print(f'  FEHLER  {name}: {why}')
    return good, bad


def main(paths):
    failed = False
    for p in paths:
        print(f'{p}:')
        good, bad = check(p)
        if not good and not bad:
            print('  (keine 64-Bit-Bibliotheken)')
        failed = failed or bool(bad)
    if failed:
        print(f'Nicht alle Bibliotheken sind auf {NEED} Byte ausgerichtet. Google Play nimmt das für die Produktion nicht an.')
        return 1
    print(f'Alle 64-Bit-Bibliotheken sind auf mindestens {NEED} Byte ausgerichtet.')
    return 0


if __name__ == '__main__':
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(sys.argv[1:]))
