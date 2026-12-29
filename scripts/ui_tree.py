"""Oberflächenbaum vom Emulator (uiautomator dump, auf stdin) auswerten – für scripts/tv-uitest.sh.

  focus            Texte des fokussierten Eintrags und seiner Unterelemente
  focus-bounds     l t r b des fokussierten Eintrags
  bounds <Regex>   l t r b des bedienbaren Elements, in dem der Text vorkommt (last = beim letzten statt beim ersten Treffer)
  has <Regex>      Exit-Code 0, wenn der Text irgendwo steht
  selected         Texte der gerade gewählten Einträge (Bereich, Kategorie), einer je Zeile
  stumm            bedienbare Elemente ohne Text und ohne Beschreibung – dafür hat TalkBack nichts vorzulesen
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
elif cmd == "selected":
    # Compose meldet „gewählt“ außer bei Reitern als angehakt
    print("\n".join("|".join(texts(n))[:80] for n in root.iter("node") if "true" in (n.get("selected"), n.get("checked"))))
elif cmd == "stumm":
    for n in root.iter("node"):
        if (n.get("clickable") == "true" or n.get("focusable") == "true" and n.get("class") != "android.view.View") and n.get("enabled") == "true" \
                and not texts(n) and "EditText" not in n.get("class", "") and n.get("scrollable") != "true":
            show(n)
else:
    hit = [n for n in root.iter("node") if re.search(arg, (n.get("text") or "") + "\n" + (n.get("content-desc") or ""), re.M)]
    if not hit:
        sys.exit(1)
    if cmd == "has":
        sys.exit(0)
    # Steht der Text auch in einer Überschrift, zählt der Treffer, den man bedienen kann
    usable = []
    for n in hit:
        while n is not None and n.get("clickable") != "true":
            n = parent.get(n) if parent.get(n) is not None and parent[n].tag == "node" else None
        if n is not None:
            usable.append(n)
    show((usable or hit)[-1 if cmd == "last" else 0])
