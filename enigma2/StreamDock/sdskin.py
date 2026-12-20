# -*- coding: utf-8 -*-
"""
StreamDock für Enigma2 – Bildschirm-Gestaltung (entworfen für 1920x1080, zur Laufzeit an HD angepasst).

Aufbau wie im Jellyfin-Plugin: dunkler Hintergrund, Seitenleiste mit Symbolen, große Infofläche oben,
Glasflächen als PNG (Enigma2 überblendet eLabel-Hintergründe nicht, deshalb Alpha-PNGs mit alphatest="blend").
"""
from __future__ import absolute_import, division

import os
import re

from enigma import getDesktop

IMAGES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "images")

BG = "#000d0f13"
PANEL = "#00171a20"
TOAST_BG = "#00263040"
ACCENT = "#004fc3f7"
TEXT = "#00eef0f3"
DIM = "#008e98a3"
DIMMER = "#00626b75"
DARK_TEXT = "#000d0f13"
SEL_BG = "#00203c4c"
PROGRESS_BG = "#00262c35"
RED_C = "#00e53935"
GREEN_C = "#0043a047"
YELLOW_C = "#00fbc02d"
BLUE_C = "#001e88e5"

# Ganzzahlige Farben für MultiContent / setForegroundColor
C_TEXT = 0xEEF0F3
C_DIM = 0x8E98A3
C_DIMMER = 0x626B75
C_ACCENT = 0x4FC3F7
C_WARN = 0xFFB74D
C_ALERT = 0xFF6B6B
C_DARK = 0x0D0F13
C_WHITE = 0xFFFFFF

RAIL = [("search", "Suche"), ("live", "Live-TV"), ("all", "Alle Sender"), ("guide", "TV-Programm"),
        ("lists", "Senderlisten"), ("bell", "Erinnerungen"), ("settings", "Einstellungen")]
RAIL_X, RAIL_Y0, RAIL_STEP = 48, 150, 80
TAB_COUNT, TAB_X0, TAB_Y, TAB_STEP, TAB_W, TAB_H = 5, 160, 498, 280, 270, 52
ROW_H = 64
LIST_X, LIST_Y, LIST_W, LIST_H = 150, 566, 1740, 448


def factor():
    try:
        h = getDesktop(0).size().height()
    except Exception:
        h = 1080
    return (h or 1080) / 1080.0


def res_dir():
    """Grafiken gibt es pixelgenau für 1080p (images/) und 720p (images/hd/); andere werden skaliert."""
    f = factor()
    if abs(f - 1.0) < 0.01:
        return IMAGES, False
    if abs(f - 2 / 3.0) < 0.01:
        return os.path.join(IMAGES, "hd"), False
    return IMAGES, True


def img(name):
    return os.path.join(res_dir()[0], name)


def scale_attr():
    return ' scale="1"' if res_dir()[1] else ""


def S(v):
    """Full-HD-Maß -> aktuelle Auflösung."""
    return int(round(v * factor()))


def scale_skin(xml):
    f = factor()
    if abs(f - 1.0) < 0.001:
        return xml

    def sc(v):
        return str(int(round(int(v) * f)))

    xml = re.sub(r'(position|size)="(-?\d+),(-?\d+)"', lambda m: '%s="%s,%s"' % (m.group(1), sc(m.group(2)), sc(m.group(3))), xml)
    xml = re.sub(r'font="([A-Za-z]+);(\d+)"', lambda m: 'font="%s;%s"' % (m.group(1), sc(m.group(2))), xml)
    xml = re.sub(r'(itemHeight|borderWidth|scrollbarWidth)="(\d+)"', lambda m: '%s="%s"' % (m.group(1), sc(m.group(2))), xml)
    return xml


# ------------------------------------------------------------------ Bausteine
def label(name, x, y, w, h, size=28, color=TEXT, bg=None, halign="left", valign="center", extra=""):
    bgattr = 'backgroundColor="%s"' % bg if bg else 'backgroundColor="%s" transparent="1"' % BG
    return ('<widget name="%s" position="%d,%d" size="%d,%d" font="Regular;%d" foregroundColor="%s" %s halign="%s" '
            'valign="%s" %s />' % (name, x, y, w, h, size, color, bgattr, halign, valign, extra))


def rect(x, y, w, h, color, z=0):
    return '<eLabel position="%d,%d" size="%d,%d" backgroundColor="%s" zPosition="%d" />' % (x, y, w, h, color, z)


def epixmap(name, x, y, w, h, z=0):
    """Feste Grafik (Glasfläche, Symbol), pixelgenau für 1080p/720p."""
    return '<ePixmap pixmap="%s" position="%d,%d" size="%d,%d" alphatest="blend"%s zPosition="%d" />' % (
        img(name), x, y, w, h, scale_attr(), z)


def pixmap_widget(name, x, y, w, h, image=None, z=0, blend=True):
    extra = ' pixmap="%s"%s' % (img(image), scale_attr()) if image else ""
    return '<widget name="%s" position="%d,%d" size="%d,%d" alphatest="%s" zPosition="%d"%s />' % (
        name, x, y, w, h, "blend" if blend else "off", z, extra)


def progress(name, x, y, w, h, z=2):
    return ('<widget name="%s" position="%d,%d" size="%d,%d" foregroundColor="%s" backgroundColor="%s" borderWidth="0" '
            'zPosition="%d" />' % (name, x, y, w, h, ACCENT, PROGRESS_BG, z))


def clock():
    return ('<widget source="global.CurrentTime" render="Label" position="1640,26" size="220,50" font="Regular;38" '
            'foregroundColor="%s" backgroundColor="%s" transparent="1" halign="right" valign="center" zPosition="2">'
            '<convert type="ClockToText">Default</convert></widget>' % (TEXT, BG))


def preview(x, y, w, h, frame):
    """Live-Bild des laufenden Senders (Pig) mit abgerundetem Rahmen."""
    return "\n".join([
        '<widget source="session.VideoPicture" render="Pig" position="%d,%d" size="%d,%d" zPosition="1" '
        'backgroundColor="#ff000000" />' % (x, y, w, h),
        pixmap_widget("preview_frame", x, y, w, h, frame, z=2),
    ])


def keybar(y=1028, hint=True, z=2):
    out = []
    x = 60
    zattr = 'zPosition="%d"' % z
    for name, col in (("key_red", RED_C), ("key_green", GREEN_C), ("key_yellow", YELLOW_C), ("key_blue", BLUE_C)):
        out.append(rect(x, y + 6, 6, 28, col, z))
        out.append(label(name, x + 16, y, 280, 40, 25, TEXT, extra=zattr + ' noWrap="1"'))
        x += 300
    if hint:
        out.append(label("key_hint", 1270, y, 590, 40, 22, DIM, halign="right", extra=zattr + ' noWrap="1"'))
    return "\n".join(out)


def status_label(x=560, y=440, w=800, h=140):
    return label("status", x, y, w, h, 32, TEXT, bg=PANEL, halign="center", extra='zPosition="9"')


def toast_label(x=310, y=930, w=1300, h=80):
    """Kurze Meldung über der Tastenzeile (verschwindet nach ein paar Sekunden)."""
    return label("toast", x, y, w, h, 25, TEXT, bg=TOAST_BG, halign="center", extra='zPosition="8"')


def screen(name, body, title="StreamDock", bg=BG):
    return scale_skin('<screen name="%s" position="0,0" size="1920,1080" flags="wfNoBorder" backgroundColor="%s" '
                      'title="%s">\n%s\n</screen>' % (name, bg, title, body))


def rail():
    """Seitenleiste: Symbole immer sichtbar, Namen nur, wenn sie offen ist."""
    out = [pixmap_widget("rail_shade", 0, 0, 1920, 1080, z=5)]
    for i, (key, _name) in enumerate(RAIL):
        y = RAIL_Y0 + i * RAIL_STEP
        out.append(epixmap("icon_%s.png" % key, RAIL_X, y, 44, 44, 7))
        out.append(label("rail%d" % i, 132, y - 4, 440, 52, 30, TEXT, extra='noWrap="1" zPosition="7"'))
    out.append(pixmap_widget("rail_sel", RAIL_X - 14, RAIL_Y0 - 14, 72, 72, "rail_sel.png", z=6))
    return "\n".join(out)


def list_widget(name, x, y, w, h, item_height, sel_bg=SEL_BG, z=1):
    return ('<widget name="%s" position="%d,%d" size="%d,%d" itemHeight="%d" scrollbarMode="showOnDemand" '
            'backgroundColor="%s" foregroundColor="%s" backgroundColorSelected="%s" foregroundColorSelected="#00ffffff" '
            'transparent="1" zPosition="%d" />' % (name, x, y, w, h, item_height, BG, TEXT, sel_bg, z))


# ------------------------------------------------------------------ Bildschirme
def main_skin():
    """Live-TV: links Seitenleiste, oben der gewählte Sender mit Live-Bild, darunter Gruppen und Senderliste."""
    body = [
        pixmap_widget("bg", 0, 0, 1920, 1080, z=-5, blend=False),
        label("brand", 160, 34, 800, 36, 24, ACCENT, extra='noWrap="1"'),
        clock(),
        label("account", 980, 34, 640, 36, 22, DIM, halign="right", extra='noWrap="1"'),
        # gewählter Sender
        pixmap_widget("hero_logo", 160, 96, 220, 124, "logo_ph_big.png", z=2),
        label("hero_title", 404, 92, 790, 70, 50, TEXT, extra='noWrap="1"'),
        label("hero_sub", 404, 164, 790, 36, 25, DIM, extra='noWrap="1"'),
        label("hero_when", 160, 240, 1030, 36, 25, ACCENT, extra='noWrap="1"'),
        label("hero_now", 160, 276, 1030, 58, 40, TEXT, extra='noWrap="1"'),
        progress("hero_prog", 160, 342, 560, 6),
        label("hero_desc", 160, 360, 1030, 76, 25, DIM, valign="top"),
        label("hero_next", 160, 440, 1030, 36, 25, "#00b8c0c8", extra='noWrap="1"'),
        preview(1220, 92, 640, 360, "preview_frame.png"),
        label("preview_label", 1220, 456, 640, 32, 23, DIM, halign="right", extra='noWrap="1"'),
        # Gruppen
        pixmap_widget("tab_sel", TAB_X0, TAB_Y, TAB_W, TAB_H, "tab_sel.png", z=1),
    ]
    for i in range(TAB_COUNT):
        body.append(label("tab%d" % i, TAB_X0 + i * TAB_STEP + 10, TAB_Y, TAB_W - 20, TAB_H, 26, DIM, halign="center",
                          extra='noWrap="1" zPosition="2"'))
    body += [
        label("tabs_more", TAB_X0 + TAB_COUNT * TAB_STEP + 10, TAB_Y, 1860 - (TAB_X0 + TAB_COUNT * TAB_STEP + 10), TAB_H, 24,
              DIM, halign="right", extra='noWrap="1"'),
        epixmap("glass_list.png", 140, 556, 1760, 464, -1),
        list_widget("list", LIST_X, LIST_Y, LIST_W, LIST_H, ROW_H),
        rail(),
        keybar(),
        toast_label(),
        status_label(),
    ]
    return screen("StreamDockMain", "\n".join(body))


def programme_skin():
    """Programm eines Senders: links Sender und Live-Bild, rechts die Sendungen, unten die Beschreibung."""
    body = [
        pixmap_widget("bg", 0, 0, 1920, 1080, z=-5, blend=False),
        label("brand", 160, 34, 1000, 36, 24, ACCENT, extra='noWrap="1"'),
        clock(),
        pixmap_widget("hero_logo", 160, 100, 220, 124, "logo_ph_big.png", z=2),
        label("hero_title", 160, 240, 600, 64, 42, TEXT, extra='noWrap="1"'),
        label("hero_sub", 160, 306, 600, 34, 24, DIM, extra='noWrap="1"'),
        preview(160, 360, 600, 338, "preview_small.png"),
        label("preview_label", 160, 704, 600, 32, 23, DIM, extra='noWrap="1"'),
        epixmap("glass_prog.png", 800, 92, 1060, 690, -1),
        list_widget("list", 810, 104, 1040, 666, 74),
        epixmap("glass_info.png", 800, 798, 1060, 200, -1),
        label("info_title", 826, 810, 1010, 44, 32, TEXT, extra='noWrap="1"'),
        label("info_when", 826, 852, 1010, 32, 24, ACCENT, extra='noWrap="1"'),
        label("info_desc", 826, 888, 1010, 102, 24, DIM, valign="top"),
        keybar(),
        toast_label(160, 930, 1700, 80),
        status_label(),
    ]
    return screen("StreamDockProgramme", "\n".join(body))


def browse_skin():
    """Alle Sender: links die Kategorien des Anbieters, in der Mitte ihre Sender, rechts Vorschau und Markierte."""
    body = [
        pixmap_widget("bg", 0, 0, 1920, 1080, z=-5, blend=False),
        label("brand", 60, 34, 900, 36, 24, ACCENT, extra='noWrap="1"'),
        clock(),
        label("account", 980, 34, 640, 36, 22, DIM, halign="right", extra='noWrap="1"'),
        label("cats_title", 64, 84, 520, 44, 30, TEXT, extra='noWrap="1"'),
        epixmap("glass_cats.png", 50, 136, 540, 800, -1),
        list_widget("cats", 60, 146, 520, 780, 52),
        label("list_title", 624, 84, 600, 44, 30, TEXT, extra='noWrap="1"'),
        label("list_count", 1150, 84, 290, 44, 22, DIM, halign="right", extra='noWrap="1"'),
        epixmap("glass_chans.png", 610, 136, 840, 800, -1),
        list_widget("list", 620, 146, 820, 768, 64),
        preview(1470, 136, 390, 219, "preview_browse.png"),
        label("preview_label", 1470, 360, 390, 30, 21, DIM, extra='noWrap="1"'),
        label("info_title", 1470, 404, 390, 40, 28, TEXT, extra='noWrap="1"'),
        label("info_now", 1470, 446, 390, 64, 23, DIM, valign="top"),
        label("info_next", 1470, 512, 390, 30, 22, DIM, extra='noWrap="1"'),
        label("marked_title", 1470, 566, 390, 36, 26, ACCENT, extra='noWrap="1"'),
        label("marked", 1470, 606, 390, 330, 22, TEXT, valign="top"),
        keybar(),
        toast_label(),
        status_label(),
    ]
    return screen("StreamDockBrowse", "\n".join(body))


def pair_skin():
    """Mit Handy anmelden: QR-Code links, Anleitung rechts."""
    body = [
        pixmap_widget("bg", 0, 0, 1920, 1080, z=-5, blend=False),
        label("brand", 360, 34, 1200, 36, 24, ACCENT, extra='noWrap="1"'),
        label("title", 360, 68, 1200, 64, 46, TEXT, extra='noWrap="1"'),
        clock(),
        epixmap("glass_check.png", 340, 180, 1240, 632, -1),
        pixmap_widget("qr", 380, 236, 480, 480, z=2, blend=False),
        label("steps", 900, 220, 640, 420, 30, TEXT, valign="top"),
        label("address", 900, 650, 640, 120, 22, DIM, valign="top"),
        label("status", 360, 840, 1200, 120, 30, ACCENT, valign="top"),
        keybar(),
    ]
    return screen("StreamDockPair", "\n".join(body))


def list_skin(name, widget="list", item_height=60):
    """Auswahl- und Einstellungslisten: Titel, Glasfläche mit Liste, Erklärung darunter."""
    if widget == "config":
        lst = ('<widget name="config" position="360,196" size="1200,600" itemHeight="%d" font="Regular;30" '
               'scrollbarMode="showOnDemand" backgroundColor="%s" foregroundColor="%s" backgroundColorSelected="%s" '
               'foregroundColorSelected="#00ffffff" transparent="1" zPosition="1" />' % (item_height, BG, TEXT, SEL_BG))
    else:
        lst = list_widget(widget, 360, 196, 1200, 600, item_height)
    body = [
        pixmap_widget("bg", 0, 0, 1920, 1080, z=-5, blend=False),
        label("brand", 360, 34, 1200, 36, 24, ACCENT, extra='noWrap="1"'),
        label("title", 360, 68, 1200, 64, 46, TEXT, extra='noWrap="1"'),
        label("subtitle", 360, 130, 1200, 34, 24, DIM, extra='noWrap="1"'),
        clock(),
        epixmap("glass_check.png", 340, 180, 1240, 632, -1),
        lst,
        label("description", 360, 830, 1200, 96, 26, DIM, valign="top"),
        label("status", 360, 930, 1200, 80, 26, ACCENT, valign="top"),
        keybar(),
    ]
    return screen(name, "\n".join(body))
