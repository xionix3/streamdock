"""Oberflächenbaum vom Emulator (uiautomator dump, auf stdin) auswerten – für scripts/tv-uitest.sh.

  focus            Texte des fokussierten Eintrags und seiner Unterelemente
  focus-bounds     l t r b des fokussierten Eintrags
  bounds <Regex>   l t r b des bedienbaren Elements, in dem der Text vorkommt
  has <Regex>      Exit-Code 0, wenn der Text irgendwo steht
"""
import re
import sys
import xml.etree.ElementTree as E

cmd, arg = sys.argv[1], (sys.argv[2] if len(sys.argv) > 2 else "")
try:
    root = E.fromstring(sys.stdin.read())
except Exception:
    sys.exit(2)


def texts(n):
    return [t for t in (m.get("text") or m.get("content-desc") for m in n.iter("node")) if t]


def show(n):
    print(" ".join(re.findall(r"-?\d+", n.get("bounds", ""))))


parent = {c: p for p in root.iter() for c in p}
if cmd.startswith("focus"):
    # innerstes fokussiertes Element (ein Rahmen darum kann ebenfalls als fokussiert gelten)
    hit = [n for n in root.iter("node") if n.get("focused") == "true"]
    if not hit:
        sys.exit(1)
    show(hit[-1]) if cmd == "focus-bounds" else print("|".join(texts(hit[-1]))[:140])
else:
    for n in root.iter("node"):
        if re.search(arg, (n.get("text") or "") + "\n" + (n.get("content-desc") or ""), re.M):
            if cmd == "has":
                sys.exit(0)
            while n is not None and n.get("clickable") != "true" and parent.get(n) is not None and parent[n].tag == "node":
                n = parent[n]
            show(n)
            sys.exit(0)
    sys.exit(1)
