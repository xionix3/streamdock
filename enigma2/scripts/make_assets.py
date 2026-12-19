#!/usr/bin/env python3
"""
Erzeugt die PNG-Grafiken der Enigma2-Oberfläche in StreamDock/images (Full-HD) und images/hd (720p).

Enigma2 überblendet Flächen (eLabel backgroundColor) nicht, sondern überschreibt die Pixel samt Alpha.
Alles Halbtransparente (Glasflächen, Verläufe, abgerundete Rahmen) ist deshalb ein PNG mit Alpha,
das die Box mit alphatest="blend" zeichnet. Aufbau wie im Jellyfin-Plugin für Enigma2.
"""
import math
import os
import sys

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "StreamDock", "images")
BG = (13, 15, 19)
ACCENT = (79, 195, 247)
SS = 4
os.makedirs(OUT, exist_ok=True)


def rounded(w, h, r, fill, outline=None, width=0):
    big = Image.new("RGBA", (w * SS, h * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(big)
    d.rounded_rectangle([0, 0, w * SS - 1, h * SS - 1], radius=r * SS, fill=fill, outline=outline, width=width * SS)
    return big.resize((w, h), Image.LANCZOS)


def glass(w, h, r=22, tint=(255, 255, 255), alpha=20, border=52):
    """Halbtransparente Fläche mit leichtem Glanz oben und feinem hellen Rand."""
    base = rounded(w, h, r, tint + (alpha,), outline=tint + (border,), width=2)
    hl = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    hd = ImageDraw.Draw(hl)
    for y in range(int(h * 0.4)):
        a = int(14 * (1 - y / (h * 0.4)))
        hd.line([(0, y), (w, y)], fill=(255, 255, 255, a))
    mask = rounded(w, h, r, (255, 255, 255, 255)).split()[3]
    hl.putalpha(Image.composite(hl.split()[3], Image.new("L", (w, h), 0), mask))
    return Image.alpha_composite(base, hl)


def frame_with_corners(w, h, r, border=3):
    """Rahmen um das Live-Bild: Ecken in Hintergrundfarbe (wirkt abgerundet), feiner heller Rand."""
    img = Image.new("RGBA", (w * SS, h * SS), BG + (255,))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, w * SS - 1, h * SS - 1], radius=r * SS, fill=(0, 0, 0, 0),
                        outline=(255, 255, 255, 70), width=border * SS)
    return img.resize((w, h), Image.LANCZOS)


def icon(kind, size=44, color=(235, 238, 242, 255)):
    s = size * SS
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    lw = int(s * 0.09)
    if kind == "search":
        r = s * 0.30
        d.ellipse([s * 0.12, s * 0.12, s * 0.12 + 2 * r, s * 0.12 + 2 * r], outline=color, width=lw)
        d.line([s * 0.62, s * 0.62, s * 0.88, s * 0.88], fill=color, width=lw)
    elif kind == "live":       # Fernseher mit Antenne
        d.rounded_rectangle([s * 0.08, s * 0.30, s * 0.92, s * 0.86], radius=s * 0.07, outline=color, width=lw)
        d.line([s * 0.32, s * 0.08, s * 0.5, s * 0.28], fill=color, width=lw)
        d.line([s * 0.68, s * 0.08, s * 0.5, s * 0.28], fill=color, width=lw)
        d.polygon([(s * 0.42, s * 0.46), (s * 0.42, s * 0.72), (s * 0.64, s * 0.59)], fill=color)
    elif kind == "guide":      # Programm-Raster
        d.rounded_rectangle([s * 0.08, s * 0.12, s * 0.92, s * 0.88], radius=s * 0.07, outline=color, width=lw)
        d.line([s * 0.08, s * 0.36, s * 0.92, s * 0.36], fill=color, width=lw)
        d.line([s * 0.36, s * 0.36, s * 0.36, s * 0.88], fill=color, width=lw)
        d.line([s * 0.36, s * 0.62, s * 0.92, s * 0.62], fill=color, width=int(lw * 0.8))
    elif kind == "all":        # alle Sender: Raster
        for i in range(2):
            for j in range(2):
                x0, y0 = s * (0.10 + i * 0.44), s * (0.10 + j * 0.44)
                d.rounded_rectangle([x0, y0, x0 + s * 0.36, y0 + s * 0.36], radius=s * 0.07, outline=color, width=lw)
    elif kind == "lists":
        for i in range(3):
            y = s * (0.22 + i * 0.28)
            d.ellipse([s * 0.08, y - s * 0.06, s * 0.2, y + s * 0.06], fill=color)
            d.line([s * 0.3, y, s * 0.92, y], fill=color, width=lw)
    elif kind == "bell":
        d.pieslice([s * 0.18, s * 0.12, s * 0.82, s * 0.86], 180, 360, fill=color)
        d.rectangle([s * 0.18, s * 0.48, s * 0.82, s * 0.72], fill=color)
        d.rounded_rectangle([s * 0.08, s * 0.68, s * 0.92, s * 0.78], radius=s * 0.04, fill=color)
        d.ellipse([s * 0.40, s * 0.78, s * 0.60, s * 0.94], fill=color)
    elif kind == "settings":
        c = s / 2
        for i in range(8):
            a = i * math.pi / 4
            d.line([c + math.cos(a) * s * 0.18, c + math.sin(a) * s * 0.18, c + math.cos(a) * s * 0.42,
                    c + math.sin(a) * s * 0.42], fill=color, width=int(lw * 1.6))
        d.ellipse([c - s * 0.30, c - s * 0.30, c + s * 0.30, c + s * 0.30], fill=color)
        d.ellipse([c - s * 0.13, c - s * 0.13, c + s * 0.13, c + s * 0.13], fill=(0, 0, 0, 0))
    elif kind == "star":
        pts = []
        for i in range(10):
            a = -math.pi / 2 + i * math.pi / 5
            rr = s * (0.46 if i % 2 == 0 else 0.19)
            pts.append((s / 2 + math.cos(a) * rr, s * 0.53 + math.sin(a) * rr))
        d.polygon(pts, fill=color)
    elif kind == "zap":        # Umschalten: Pfeil im Kreis
        d.ellipse([s * 0.08, s * 0.08, s * 0.92, s * 0.92], outline=color, width=lw)
        d.polygon([(s * 0.36, s * 0.28), (s * 0.36, s * 0.72), (s * 0.72, s * 0.5)], fill=color)
    elif kind == "check_on":
        d.rounded_rectangle([s * 0.06, s * 0.06, s * 0.94, s * 0.94], radius=s * 0.2, fill=ACCENT + (255,))
        d.line([s * 0.26, s * 0.52, s * 0.44, s * 0.70, s * 0.76, s * 0.32], fill=(13, 15, 19, 255), width=int(lw * 1.3), joint="curve")
    elif kind == "check_off":
        d.rounded_rectangle([s * 0.06, s * 0.06, s * 0.94, s * 0.94], radius=s * 0.2, outline=(255, 255, 255, 150), width=lw)
    return img.resize((size, size), Image.LANCZOS)


def logo_placeholder(w, h):
    img = rounded(w, h, 8, (255, 255, 255, 18), outline=(255, 255, 255, 40), width=1)
    d = ImageDraw.Draw(img)
    # kleiner Fernseher als Zeichen "kein Logo"
    cw, ch = w * 0.34, h * 0.42
    x0, y0 = (w - cw) / 2, (h - ch) / 2
    d.rounded_rectangle([x0, y0, x0 + cw, y0 + ch], radius=3, outline=(255, 255, 255, 70), width=2)
    return img


def hero_tile(kind, w=220, h=124):
    """Große Kachel statt Senderlogo für Bereiche ohne Sender (Senderlisten, Erinnerungen …)."""
    img = rounded(w, h, 14, ACCENT + (46,), outline=ACCENT + (120,), width=2)
    ic = icon(kind, 64, (255, 255, 255, 235))
    img.alpha_composite(ic, ((w - 64) // 2, (h - 64) // 2))
    return img


def _c(v):
    return max(0.0, min(1.0, v))


def gradient_overlay(w, h, fn):
    img = Image.new("RGBA", (w, h))
    px = img.load()
    for y in range(h):
        for x in range(w):
            px[x, y] = BG + (int(_c(fn(x / float(w), y / float(h))) * 255),)
    return img


def rail_alpha(fx, fy):
    """Abdunkelung links, wenn die Seitenleiste offen ist."""
    return _c(1.12 - fx / 0.40) * 0.94


def glow():
    """Hintergrund: dunkel mit einem dezenten Schimmer der Akzentfarbe oben rechts."""
    w, h = 960, 540
    img = Image.new("RGBA", (w, h), BG + (255,))
    px = img.load()
    for y in range(h):
        for x in range(w):
            d = math.hypot((x - w * 0.86) / (w * 0.75), (y - h * 0.05) / (h * 0.85))
            a = _c(1 - d) ** 2 * 0.16
            px[x, y] = tuple(int(BG[i] * (1 - a) + ACCENT[i] * a) for i in range(3)) + (255,)
    return img.resize((1920, 1080), Image.BICUBIC)


ASSETS = {}


def asset(name, img):
    ASSETS[name] = img


asset("bg.png", glow())
asset("rail_overlay.png", gradient_overlay(960, 540, rail_alpha).resize((1920, 1080), Image.BICUBIC))
for name, (w, h, r) in {
    "glass_list.png": (1760, 464, 24),
    "glass_prog.png": (1060, 690, 24),
    "glass_info.png": (1060, 200, 22),
    "glass_check.png": (1240, 632, 24),
    "glass_cats.png": (540, 800, 22),
    "glass_chans.png": (840, 800, 22),
}.items():
    asset(name, glass(w, h, r))
asset("preview_frame.png", frame_with_corners(640, 360, 18))
asset("preview_small.png", frame_with_corners(600, 338, 16))
asset("preview_browse.png", frame_with_corners(390, 219, 14))
asset("rail_sel.png", rounded(72, 72, 36, ACCENT + (255,)))
asset("tab_sel.png", rounded(270, 52, 26, ACCENT + (255,)))
asset("logo_ph.png", logo_placeholder(100, 56))
asset("logo_ph_big.png", logo_placeholder(220, 124))
for k in ("search", "live", "all", "guide", "lists", "bell", "settings"):
    asset("icon_%s.png" % k, icon(k))
for k in ("lists", "bell", "zap", "search", "all"):
    asset("hero_%s.png" % k, hero_tile(k))
asset("icon_star.png", icon("star", 30, (255, 183, 77, 255)))
asset("icon_bell_s.png", icon("bell", 28, ACCENT + (255,)))
asset("icon_zap_s.png", icon("zap", 28, ACCENT + (255,)))
asset("check_on.png", icon("check_on", 36))
asset("check_off.png", icon("check_off", 36))

for f in os.listdir(OUT):
    if f.endswith(".png"):
        os.remove(os.path.join(OUT, f))
HD = os.path.join(OUT, "hd")
os.makedirs(HD, exist_ok=True)
for f in os.listdir(HD):
    os.remove(os.path.join(HD, f))
for name, im in sorted(ASSETS.items()):
    out = im.convert("RGB") if name == "bg.png" else im
    out.save(os.path.join(OUT, name), optimize=True)
    w, h = im.size
    small = im.resize((int(round(w * 2 / 3.0)), int(round(h * 2 / 3.0))), Image.LANCZOS)
    (small.convert("RGB") if name == "bg.png" else small).save(os.path.join(HD, name), optimize=True)
print("%d Grafiken in %s (+ hd/)" % (len(ASSETS), OUT))
