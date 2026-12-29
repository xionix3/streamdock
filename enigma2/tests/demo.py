# -*- coding: utf-8 -*-
"""Vorführ-Daten für Oberflächen-Test und Bildschirmfotos: erfundene Sendungen, erzeugte Logos."""
import os
import time

import sdcore
import sdlogos

NOW = int(time.time())
DAY0 = int(time.mktime(time.localtime(NOW)[:3] + (0, 0, 0, 0, 0, -1)))

CHANNELS = [
    ("101", "AT: ORF 1 HD", "AT| Österreich HD", (180, 30, 40)),
    ("102", "AT: ORF 2 HD", "AT| Österreich HD", (190, 40, 50)),
    ("103", "AT: ORF III HD", "AT| Österreich HD", (120, 40, 140)),
    ("104", "AT: ServusTV HD", "AT| Österreich HD", (30, 30, 30)),
    ("105", "AT: ATV HD", "AT| Österreich HD", (220, 120, 20)),
    ("106", "AT: PULS 4 HD", "AT| Österreich HD", (30, 140, 200)),
    ("201", "DE: Das Erste HD", "DE| Deutschland HD", (20, 60, 140)),
    ("202", "DE: ZDF HD", "DE| Deutschland HD", (240, 120, 0)),
    ("203", "DE: 3sat HD", "DE| Deutschland HD", (200, 30, 60)),
    ("301", "DE: Sky Sport 1 HD", "DE| Sky Sport", (10, 40, 100)),
]

TITLES = {
    "101": ["Mittagsmagazin", "Die Bergretter", "Zeit im Bild", "Universum", "Der Alte", "Spätnachrichten"],
    "102": ["Aktuell nach eins", "Seitenblicke", "Studio 2", "Bundesland heute", "Zeit im Bild 2", "kulturMontag"],
    "103": ["Landleben", "Erlebnis Bühne", "Heimat Österreich", "Dokumentation", "Kulturerbe", "Nachtcafé"],
    "104": ["Servus am Nachmittag", "Terra Mater", "Quizmaster", "Talk im Hangar-7", "Servus Nachrichten", "Bergwelten"],
    "105": ["Krimi am Nachmittag", "Bauer sucht Frau", "ATV Aktuell", "Spielfilm", "Die Reportage", "Magazin"],
    "106": ["Café Puls", "Pfusch am Bau", "PULS 24 News", "Die Show", "Late Night", "Wetter"],
    "201": ["Tagesschau", "Brisant", "Wer weiß denn sowas?", "Tatort", "Tagesthemen", "Nachtmagazin"],
    "202": ["heute", "Die Rosenheim-Cops", "Lanz", "Der Bergdoktor", "heute journal", "Dokumentation"],
    "203": ["Kulturzeit", "nano", "Wissenschaft", "Theaterabend", "Musik", "Filmtipp"],
    "301": ["Bundesliga live", "Analyse", "Sport-News", "Premier League", "Highlights", "Golf"],
}
DESC = ("Eine Sendung aus den Vorführ-Daten: Neue Hinweise führen das Team in eine unerwartete Richtung, "
        "während draußen das Wetter umschlägt.")


def logo_dir():
    return sdlogos.CACHE_DIR


def make_logos():
    """Kleine erzeugte Logos (Farbfläche mit Kürzel) in den Logo-Zwischenspeicher legen."""
    try:
        from PIL import Image, ImageDraw, ImageFont
    except ImportError:
        return False
    if not os.path.isdir(sdlogos.CACHE_DIR):
        os.makedirs(sdlogos.CACHE_DIR)
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 46)
    for sid, name, _cat, col in CHANNELS:
        img = Image.new("RGBA", (220, 124), (0, 0, 0, 0))
        d = ImageDraw.Draw(img)
        d.rounded_rectangle([6, 14, 214, 110], radius=16, fill=col + (255,))
        short = name.split(": ")[-1].replace(" HD", "")
        d.text((110, 62), short[:9], font=font if len(short) < 7 else font.font_variant(size=30), fill=(255, 255, 255, 255), anchor="mm")
        img.save(sdlogos._path_for(logo_url(sid)) + ".png")
    return True


def logo_url(sid):
    return "http://demo.invalid/logo/%s.png" % sid


def channels():
    out = []
    for sid, name, cat, _col in CHANNELS:
        c = sdcore.Channel(sid, name, sdcore.LIVE, None, cat, None, logo_url(sid), None, "http://demo.invalid/live/u/p/%s.ts" % sid,
                           archive=3 if sid in ("101", "201") else 0)
        out.append(c)
    return out


def programmes(sid, now=None):
    """Lückenloses Programm ab heute 0 Uhr, je Sender versetzt."""
    now = now or NOW
    titles = TITLES[sid]
    out, t, i = [], DAY0 - 3600, int(sid) % 4
    lengths = [45, 30, 60, 90, 25, 50, 105]
    while t < now + 30 * 3600:
        ln = lengths[i % len(lengths)] * 60
        out.append({"start": t, "stop": t + ln, "title": titles[i % len(titles)], "desc": DESC})
        t += ln
        i += 1
    return out


class FakeAccount(object):
    pass


class DemoBox(object):
    """Wie sdbox.Box, aber mit Vorführ-Daten und ohne Netz."""

    def __init__(self, account=True):
        self.channels = channels()
        self.by_id = dict((c.stream_id, c) for c in self.channels)
        self.account = FakeAccount() if account else None
        self.source_id = "demo"
        self.groups = {"Favoriten": ["101", "201", "301"], "Österreich": ["101", "102", "103", "104", "105", "106"],
                       "Deutschland": ["201", "202", "203"], "Sky Sport": ["301"], "Sky Serien & Filme": [],
                       "Sport": ["301"], "NFL": []}
        self.added, self.removed = [], []

    def past(self, c):
        return [dict(p, past=True) for p in programmes(c.stream_id) if p["stop"] <= time.time()] if c.archive else []

    def archive_ref(self, c, p):
        if getattr(self, "archive_gone", False):
            raise IOError("Diese Sendung hat dein Anbieter nicht (mehr) gespeichert.")
        return "4097:0:1:0:0:0:0:0:0:0:http%%3a//demo.invalid/timeshift/u/p/60/x/%s.m3u8:%s" % (c.stream_id, p["title"])

    def ref(self, c):
        return "4097:0:1:%X:0:7D0:A0000:0:0:0:%s:%s" % (int(c.stream_id), (c.url or "").replace(":", "%3a"), c.name)

    def favorite_groups(self):
        return list(self.groups)

    def group_entries(self, g):
        out = []
        for i, sid in enumerate(self.groups.get(g, [])):
            c = self.by_id[sid]
            out.append((sdcore.Favorite(id="f%s-%s" % (g, sid), kind="LIVE", label=c.name, anchor_key=c.norm.key, group=g,
                                        position=i), c))
        return out

    def group_channels(self, g):
        return [c for _, c in self.group_entries(g)]

    def load_group(self, group, fresh=False):
        groups = self.favorite_groups()
        g = group if group in groups else groups[0]
        return groups, g, self.group_entries(g)

    def cached_group(self, group):
        self.cached_hits = getattr(self, "cached_hits", 0) + 1
        return self.load_group(group)

    def nownext_cached(self, chans):
        return {}, list(chans)          # Jetzt/Danach kommt nach (Zeilen werden einzeln ersetzt)

    def prefetch_groups(self, groups):
        self.prefetched = list(groups)

    def favorites_fresh(self):
        return not getattr(self, "stale", False)

    def refresh_favorites(self):
        self.refreshed = getattr(self, "refreshed", 0) + 1
        self.stale = False
        return False

    def programmes(self, c, hours=36):
        return [p for p in programmes(c.stream_id) if p["stop"] > time.time()]

    def programmes_many(self, chans, hours=30):
        return dict((c.stream_id, programmes(c.stream_id)) for c in chans)

    def nownext(self, chans):
        out = {}
        for c in chans:
            lst = [p for p in programmes(c.stream_id) if p["stop"] > time.time()][:2]
            out[c.stream_id] = [{"start": p["start"], "stop": p["stop"], "title": p["title"]} for p in lst]
        return out

    def search_channels(self, q, limit=300):
        cat = sdcore.Catalog(self.channels)
        return sdcore.search(cat, q)[:limit]

    def search_programmes(self, q, limit=150):
        out = []
        for c in self.channels:
            for p in programmes(c.stream_id):
                if q.lower() in p["title"].lower() and p["stop"] > time.time():
                    out.append((p, c))
        return sorted(out, key=lambda x: x[0]["start"])[:limit]

    def categories(self):
        return sorted(set(c.category_name for c in self.channels))

    def source_categories(self):
        seen, out = set(), []
        for c in self.channels:
            if c.category_name not in seen:
                seen.add(c.category_name)
                out.append((c.category_name, c.category_name))
        return out

    def chosen_categories(self):
        import sdupdate
        names = dict(self.source_categories())
        return [(cid, names[cid]) for cid in sdupdate.load_selection().get("LIVE") or [] if cid in names]

    def channels_of_category(self, cid):
        return [c for c in self.channels if c.category_name == cid]

    def favorite_map(self):
        out = {}
        for g, sids in self.groups.items():
            for sid in sids:
                out.setdefault(sid, []).append(g)
        for names, g in self.added:
            for c in self.channels:
                if c.name in names and g not in out.setdefault(c.stream_id, []):
                    out[c.stream_id].append(g)
        return out

    def category_channels(self, name):
        return [c for c in self.channels if c.category_name == name]

    def add_favorites(self, chans, group):
        self.added.append(([c.name for c in chans], group))
        return len(chans), 0

    def add_favorite(self, c, group):
        return "added" if self.add_favorites([c], group)[0] else "exists"

    def remove_favorites(self, group, favs):
        self.removed.append((group, [f.id for f in favs]))
        return len(favs)
