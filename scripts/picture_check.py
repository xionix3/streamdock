"""Ist im Bildausschnitt wirklich ein Fernsehbild (Testbild) oder nur Schwarz? picture_check.py <png> l t r b
Bewegt es sich? picture_check.py --moved <png> <späteres png> l t r b
Steht dort ein weißes Zeichen (Knopf der Leiste)? picture_check.py --icon <png> x y
Vollbild (Mitte des Schirms, 16:9; rechter unterer Teil, dort liegt keine Einblendung): picture_check.py --moved <png> <späteres png>"""
import sys

from PIL import Image


def crop(path, args):
    l, t, r, b = (int(x) for x in args)
    box = Image.open(path).convert("RGB").crop((l, t, r, b)).resize((64, 36))
    return [box.getpixel((x, y)) for y in range(36) for x in range(64)]


def full(path):
    w, h = Image.open(path).size
    vw = min(w, h * 16 // 9)
    vh = vw * 9 // 16
    x, y = (w - vw) // 2, (h - vh) // 2
    return [x + vw * 55 // 100, y + vh * 45 // 100, x + vw * 95 // 100, y + vh * 90 // 100]


if sys.argv[1] == "--moved":
    area = sys.argv[4:8] or full(sys.argv[2])
    one, two = crop(sys.argv[2], area), crop(sys.argv[3], area)
    changed = sum(1 for p, q in zip(one, two) if max(abs(p[i] - q[i]) for i in range(3)) > 40) / len(one)
    print("verändert %.1f %%" % (changed * 100))
    sys.exit(0 if changed > 0.002 else 1)

if sys.argv[1] == "--icon":
    x, y = int(sys.argv[3]), int(sys.argv[4])
    box = crop(sys.argv[2], [x - 40, y - 40, x + 40, y + 40])
    white = sum(1 for p in box if min(p) > 225) / len(box)
    print("  weiß %.0f %%" % (white * 100))
    sys.exit(0 if 0.02 < white < 0.6 else 1)

px = crop(sys.argv[1], sys.argv[2:6])
bright = sum(1 for p in px if max(p) > 90) / len(px)
colors = len({(p[0] // 64, p[1] // 64, p[2] // 64) for p in px})
print("hell %.0f %% · %d Farben" % (bright * 100, colors))
sys.exit(0 if bright > 0.5 and colors >= 4 else 1)
