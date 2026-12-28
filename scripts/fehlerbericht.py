#!/usr/bin/env python3
"""Fehlerbericht einer veröffentlichten Android-Version entschlüsseln: gekürzte Namen aus Bibliotheken werden wieder zu
echten Klassen, Methoden und Zeilen. Eigene Klassen (at.streamdock…) stehen schon lesbar im Bericht.

  python3 scripts/fehlerbericht.py bericht.txt                           # Version steht im Bericht („App: 1.2.324 (324, play)“)
  python3 scripts/fehlerbericht.py bericht.txt StreamDock-Diagnose.zip   # Zuordnung schon da

Die Zuordnung (von R8) liegt jeder Veröffentlichung als StreamDock-Diagnose.zip bei, je eine für Play und Direktversion.
"""
import io
import re
import sys
import urllib.request
import zipfile

RELEASE = "https://github.com/xionix3/StreamDock/releases/download/v%s/StreamDock-Diagnose.zip"
FRAME = re.compile(r"^(\s*(?:at |#\d+ ))([\w$.]+)\.([\w$<>]+)(\(([^)]*)\).*)$")
NAMED = re.compile(r"^((?:Caused by: |Suppressed: )?)([a-z][\w$]*(?:\.[\w$]+)+)(:.*|)$")
CLASS = re.compile(r"^(\S.*) -> (\S+):$")
MEMBER = re.compile(r"^\s+(?:(\d+):(\d+):)?(\S+) ([^\s(]+)\(([^)]*)\)(?::(\d+))?(?::(\d+))? -> (\S+)$")


def read_mapping(lines, wanted):
    """Nur die Blöcke der gesuchten Klassen (die ganze Zuordnung hat rund 50 MB) → {kurz: (Klasse, Datei, Methoden)}"""
    found, cur = {}, None
    for ln in lines:
        if not ln.startswith((" ", "#")):
            m = CLASS.match(ln)
            cur = found.setdefault(m.group(2), [m.group(1), "", []]) if m and m.group(2) in wanted else None
        elif cur is not None:
            if '"sourceFile"' in ln:
                cur[1] = re.sub(r'.*"fileName":"([^"]*)".*', r"\1", ln.strip())
            else:
                m = MEMBER.match(ln)
                if m:
                    a, b, _, name, _, x, y, short = m.groups()
                    cur[2].append((short, int(a or 0), int(b or 0), name, int(x or 0), int(y or x or 0)))
    return found


def frames(entry, method, line):
    """Alle Stellen, die in dieser Zeile stecken – R8 zieht Methoden ineinander, die innerste steht zuerst."""
    cls, file, members = entry
    hits = [m for m in members if m[0] == method]
    exact = [m for m in hits if m[1] <= line <= m[2]] if line else []
    out = []
    for _, a, b, name, x, y in exact or hits:
        at = x + (line - a if exact and y > x else 0)
        full = name if "." in name else cls + "." + name
        where = "%s%s" % (file or cls.rsplit(".", 1)[-1].split("$")[0], ":%d" % at if at else "")
        text = "%s(%s)%s" % (full, where, "" if exact or len(hits) == 1 else "   ?")
        if text not in out:
            out.append(text)
    return out


def decode(report, mapping):
    lines = report.splitlines()
    parsed = [FRAME.match(ln) for ln in lines]
    named = [NAMED.match(ln) for ln in lines]
    found = read_mapping(mapping, {m.group(2) for m in parsed + named if m})
    for ln, m, n in zip(lines, parsed, named):
        entry = found.get(m.group(2)) if m else None
        if entry:
            num = re.search(r":(\d+)$", m.group(5))
            hits = frames(entry, m.group(3), int(num.group(1)) if num else 0)
            yield from (m.group(1) + h for h in hits or [entry[0] + "." + m.group(3) + m.group(4)])
        elif n and n.group(2) in found:
            yield n.group(1) + found[n.group(2)][0] + n.group(3)
        else:
            yield ln


def main():
    report = open(sys.argv[1], encoding="utf-8", errors="replace").read()
    m = re.search(r"^App: ([\d.]+) \(\d+(?:, (\w+))?\)", report, re.M)
    if len(sys.argv) > 2:
        data = open(sys.argv[2], "rb").read()
    elif m:
        data = urllib.request.urlopen(RELEASE % m.group(1), timeout=60).read()
    else:
        sys.exit("Im Bericht steht keine Version – Zuordnung als zweites Argument angeben")
    part = "directRelease" if m and m.group(2) == "direct" else "playRelease"
    with zipfile.ZipFile(io.BytesIO(data)) as z, z.open(part + "/mapping.txt") as f:
        for ln in decode(report, io.TextIOWrapper(f, encoding="utf-8")):
            print(ln)


if __name__ == "__main__":
    main()
