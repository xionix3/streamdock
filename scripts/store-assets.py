#!/usr/bin/env python3
"""
Store-Grafiken und TV-Banner zeichnen (ohne Inhalte, nur Marke und Text).

    pip install cairocffi   (Schrift: Inter, sonst DejaVu Sans)
    python3 scripts/store-assets.py

Erzeugt:
  docs/store/icon-512.png            App-Symbol Google Play (512 × 512, randlos)
  docs/store/feature-graphic.png     Vorstellungsgrafik Google Play (1024 × 500)
  docs/store/tv-banner.png           TV-Banner Google Play (1280 × 720)
  app/src/main/res/drawable-xhdpi/banner.png   Banner im Android-TV-Startbildschirm (320 × 180)
  desktop/msix/Assets/*.png          Bilder für das Microsoft-Store-Paket (Kacheln, Symbole)
  desktop/icons/streamdock.icns      Programmsymbol für macOS
"""
import math
import os

import cairocffi as cairo

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
STORE = os.path.join(ROOT, "docs", "store")

BG = (0x0B / 255, 0x0D / 255, 0x10 / 255)
PANEL = (0x14 / 255, 0x17 / 255, 0x1C / 255)
ACCENT = (0x4F / 255, 0xC3 / 255, 0xF7 / 255)
DEEP = (0x1E / 255, 0x88 / 255, 0xE5 / 255)
TEXT = (0xE8 / 255, 0xEA / 255, 0xED / 255)
MUTED = (0x8E / 255, 0x98 / 255, 0xA3 / 255)
FONT = "Inter"


def font(ctx, size, bold=True):
    ctx.select_font_face(FONT, cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD if bold else cairo.FONT_WEIGHT_NORMAL)
    ctx.set_font_size(size)


def rounded(ctx, x, y, w, h, r):
    ctx.new_sub_path()
    ctx.arc(x + w - r, y + r, r, -math.pi / 2, 0)
    ctx.arc(x + w - r, y + h - r, r, 0, math.pi / 2)
    ctx.arc(x + r, y + h - r, r, math.pi / 2, math.pi)
    ctx.arc(x + r, y + r, r, math.pi, 3 * math.pi / 2)
    ctx.close_path()


def accent_gradient(x, y, w, h):
    g = cairo.LinearGradient(x, y, x + w, y + h)
    g.add_color_stop_rgb(0, *ACCENT)
    g.add_color_stop_rgb(1, *DEEP)
    return g


def play(ctx, cx, cy, size, color=BG):
    """Abspiel-Dreieck, optisch mittig (Schwerpunkt), Ecken leicht gerundet."""
    h = size
    w = size * 0.9
    x0 = cx - w / 3          # Schwerpunkt eines Dreiecks liegt bei einem Drittel
    pts = [(x0, cy - h / 2), (x0 + w, cy), (x0, cy + h / 2)]
    ctx.set_line_join(cairo.LINE_JOIN_ROUND)
    ctx.set_line_width(size * 0.08)
    ctx.move_to(*pts[0])
    for p in pts[1:]:
        ctx.line_to(*p)
    ctx.close_path()
    ctx.set_source_rgb(*color)
    ctx.fill_preserve()
    ctx.stroke()


def badge(ctx, x, y, s):
    """Rundes Quadrat mit Verlauf und Dreieck (wie das App-Symbol)."""
    rounded(ctx, x, y, s, s, s * 0.22)
    ctx.set_source(accent_gradient(x, y, s, s))
    ctx.fill()
    play(ctx, x + s / 2, y + s / 2, s * 0.42)


def text_width(ctx, t):
    return ctx.text_extents(t)[4]


def fit_text(ctx, t, max_w, size, bold=True):
    font(ctx, size, bold)
    while text_width(ctx, t) > max_w and size > 6:
        size -= 1
        font(ctx, size, bold)
    return size


def background(ctx, w, h):
    ctx.set_source_rgb(*BG)
    ctx.paint()
    g = cairo.RadialGradient(w * 0.15, h * 0.2, 0, w * 0.15, h * 0.2, max(w, h) * 0.9)
    g.add_color_stop_rgba(0, ACCENT[0], ACCENT[1], ACCENT[2], 0.16)
    g.add_color_stop_rgba(1, ACCENT[0], ACCENT[1], ACCENT[2], 0.0)
    ctx.set_source(g)
    ctx.paint()


def save(surface, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    surface.write_to_png(path)
    print(path)


def icon_512():
    s = 512
    surf = cairo.ImageSurface(cairo.FORMAT_RGB24, s, s)
    ctx = cairo.Context(surf)
    ctx.set_source(accent_gradient(0, 0, s, s))
    ctx.paint()
    play(ctx, s / 2, s / 2, s * 0.40)
    save(surf, os.path.join(STORE, "icon-512.png"))


def logo_row(ctx, x, y_mid, badge_size, title_size, max_w):
    badge(ctx, x, y_mid - badge_size / 2, badge_size)
    tx = x + badge_size * 1.28
    size = fit_text(ctx, "StreamDock", max_w - (tx - x), title_size)
    asc = ctx.font_extents()[0]
    ctx.set_source_rgb(*TEXT)
    ctx.move_to(tx, y_mid + asc * 0.36)
    ctx.show_text("StreamDock")
    return tx, size


def feature_graphic():
    w, h = 1024, 500
    surf = cairo.ImageSurface(cairo.FORMAT_RGB24, w, h)
    ctx = cairo.Context(surf)
    background(ctx, w, h)
    tx, _ = logo_row(ctx, 96, 196, 132, 92, w - 192)
    font(ctx, 40)
    ctx.set_source_rgb(*ACCENT)
    ctx.move_to(96, 330)
    ctx.show_text("Favoriten, die bleiben.")
    font(ctx, 26, bold=False)
    ctx.set_source_rgb(*MUTED)
    ctx.move_to(96, 382)
    ctx.show_text("IPTV-Player für Xtream Codes und M3U · Handy, Tablet, Google TV")
    save(surf, os.path.join(STORE, "feature-graphic.png"))


def tv_banner(w, h, path):
    surf = cairo.ImageSurface(cairo.FORMAT_RGB24, w, h)
    ctx = cairo.Context(surf)
    background(ctx, w, h)
    pad = w * 0.075
    logo_row(ctx, pad, h / 2, h * 0.44, h * 0.25, w - 2 * pad)
    save(surf, path)


def msix_assets():
    """Kacheln und Symbole für das MSIX-Paket: Symbol (rundes Quadrat mit Verlauf) auf durchsichtigem Grund."""
    out = os.path.join(ROOT, "desktop", "msix", "Assets")
    os.makedirs(out, exist_ok=True)

    def draw(w, h, share, name):
        surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, w, h)
        ctx = cairo.Context(surf)
        size = min(w, h) * share
        badge(ctx, (w - size) / 2, (h - size) / 2, size)
        surf.write_to_png(os.path.join(out, name))

    for scale in (100, 200, 400):
        f = scale / 100
        draw(round(150 * f), round(150 * f), 0.62, "Square150x150Logo.scale-%d.png" % scale)
        draw(round(310 * f), round(150 * f), 0.62, "Wide310x150Logo.scale-%d.png" % scale)
        draw(round(44 * f), round(44 * f), 1.0, "Square44x44Logo.scale-%d.png" % scale)
        draw(round(50 * f), round(50 * f), 1.0, "StoreLogo.scale-%d.png" % scale)
    for n in (16, 24, 32, 48, 256):
        draw(n, n, 1.0, "Square44x44Logo.targetsize-%d.png" % n)
        draw(n, n, 1.0, "Square44x44Logo.targetsize-%d_altform-unplated.png" % n)
    print(out, len(os.listdir(out)), "Bilder")


def mac_icon():
    s = 1024
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, s, s)
    ctx = cairo.Context(surf)
    m = 100                                   # Apple-Raster: Symbol 824 von 1024
    badge(ctx, m, m, s - 2 * m)
    tmp = os.path.join(ROOT, "desktop", "icons", "streamdock-1024.png")
    surf.write_to_png(tmp)
    from PIL import Image
    Image.open(tmp).save(os.path.join(ROOT, "desktop", "icons", "streamdock.icns"))
    os.remove(tmp)


if __name__ == "__main__":
    icon_512()
    feature_graphic()
    tv_banner(1280, 720, os.path.join(STORE, "tv-banner.png"))
    tv_banner(320, 180, os.path.join(ROOT, "app", "src", "main", "res", "drawable-xhdpi", "banner.png"))
    msix_assets()
    mac_icon()
