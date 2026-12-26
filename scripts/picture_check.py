"""Ist im Bildausschnitt wirklich ein Fernsehbild (Testbild) oder nur Schwarz? picture_check.py <png> l t r b"""
import sys

from PIL import Image

im = Image.open(sys.argv[1]).convert("RGB")
l, t, r, b = (int(x) for x in sys.argv[2:6])
box = im.crop((l, t, r, b)).resize((64, 36))
px = [box.getpixel((x, y)) for y in range(36) for x in range(64)]
bright = sum(1 for p in px if max(p) > 90) / len(px)
colors = len({(p[0] // 64, p[1] // 64, p[2] // 64) for p in px})
print("hell %.0f %% · %d Farben" % (bright * 100, colors))
sys.exit(0 if bright > 0.5 and colors >= 4 else 1)
