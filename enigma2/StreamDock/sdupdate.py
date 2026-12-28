# -*- coding: utf-8 -*-
"""
Ein kompletter Aktualisierungslauf ohne Enigma2-Abhängigkeiten (läuft im Hintergrund-Thread):
Senderliste laden -> Favoriten/Senderpaket stabil zuordnen -> Bouquets + EPG-Quelle schreiben.
"""
from __future__ import annotations

import json
import os
import time
import uuid

import sdabo
import sdaccount
import sdbouquets
import sdcore
import sdfetch
import sdlang

STATE_DIR = "/etc/enigma2/streamdock"
GROUP_ORDER = ["Österreich", "Deutschland", "Sky Sport", "Sky Serien & Filme", "Sport"]
QUALITY_ORDERS = {
    "FHD": ["FHD", "HD", "UNKNOWN", "UHD", "SD"],
    "HD": ["HD", "FHD", "UNKNOWN", "UHD", "SD"],
    "UHD": ["UHD", "FHD", "HD", "UNKNOWN", "SD"],
    "SD": ["SD", "HD", "UNKNOWN", "FHD", "UHD"],
}


def load_state(state_dir=None):
    path = os.path.join(state_dir or STATE_DIR, "state.json")
    if not os.path.exists(path):
        return {"favorites": [], "dismissed": []}
    try:
        with open(path, encoding="utf-8") as fh:
            d = json.load(fh)
        return {"favorites": d.get("favorites", []), "dismissed": d.get("dismissed", [])}
    except Exception:
        return {"favorites": [], "dismissed": []}


def save_state(state, state_dir=None):
    state_dir = state_dir or STATE_DIR
    if not os.path.isdir(state_dir):
        os.makedirs(state_dir)
    path = os.path.join(state_dir, "state.json")
    with open(path + ".tmp", "w", encoding="utf-8") as fh:
        json.dump(state, fh, ensure_ascii=False, indent=1)
    os.rename(path + ".tmp", path)


def parse_custom(text):
    """'NFL=nfl; Formel 1=sky sport f1' -> [('NFL','nfl'), ('Formel 1','sky sport f1')]"""
    out = []
    for part in (text or "").replace("\n", ";").split(";"):
        if "=" in part:
            title, q = part.split("=", 1)
            if title.strip() and q.strip():
                out.append((title.strip(), q.strip()))
        elif part.strip():
            out.append((part.strip(), part.strip()))
    return out


class Provider(object):
    """Einheitlicher Zugriff auf den Anbieter: eigener Zugang (Xtream/M3U/Datei) oder aus dem StreamDock-Konto."""

    def __init__(self, xt=None, m3u=None, fmt="ts", source_id=None, account=None, expires_at=None):
        self.xt, self.m3u, self.fmt, self.source_id, self.account = xt, m3u, fmt, source_id, account
        self.expires_at = expires_at        # Abo gültig bis (Unix-Sekunden) – vom Konto bzw. vom Anbieter, None = unbekannt
        self._live = None

    def live_channels(self):
        if self._live is None:
            self._live = self.xt.live_channels() if self.xt is not None else sdfetch.m3u_channels(self.m3u)
        return self._live

    def url(self, c):
        return self.xt.live_url(c.stream_id, self.fmt) if self.xt is not None else c.url

    def xmltv(self):
        if self.account is not None:
            return self.account.xmltv_url()
        return self.xt.xmltv_url() if self.xt is not None else None

    def epg_id(self, c):
        """Kennung im XMLTV: vom eigenen Server "<Stream>@<Quelle>", sonst die des Anbieters."""
        if self.account is not None:
            return "%s@%s" % (c.stream_id, self.source_id)
        return c.epg_id

    def categories(self, kind="LIVE"):
        """-> [(id, name)]; bei M3U ist die Gruppe zugleich die Kennung."""
        if self.xt is not None:
            return self.xt.categories(kind)
        if kind != "LIVE":
            return []
        seen, out = set(), []
        for c in self.live_channels():
            n = c.category_name or "Ohne Kategorie"
            if n not in seen:
                seen.add(n)
                out.append((n, n))
        return out

    def category_of(self, c):
        return (c.category_id or c.category_name or "Ohne Kategorie") if self.xt is not None else (c.category_name or "Ohne Kategorie")


def _xtream_or_m3u(server, user, pw, m3u, fmt, **kw):
    x = (server, user, pw) if server and user else sdfetch.xtream_from_link(m3u or "")
    if x:
        xt = sdfetch.Xtream(*x)
        info = xt.authenticate()
        if "expires_at" not in kw:                       # Konto: der Server weiß es (auch von Hand eingetragen)
            kw["expires_at"] = sdabo.from_xtream(info)
        return Provider(xt=xt, fmt=fmt, **kw)
    return Provider(m3u=m3u, fmt=fmt, **kw)


def open_provider(settings):
    fmt = settings.get("livefmt", "ts")
    src = settings.get("source", "xtream")
    if src == "account":
        acc = sdaccount.Account(settings.get("acc_server", ""), settings.get("acc_token") or None)
        if not acc.token:
            raise IOError("Noch nicht angemeldet – im Plugin unter Einstellungen mit der blauen Taste anmelden")
        me = acc.me()
        s = sdaccount.pick_source(me, settings.get("acc_source"))
        if s is None:
            raise IOError("Im Konto ist noch kein Anbieter – in der Verwaltung zuweisen")
        server = s.get("server", "") if s.get("type") == "xtream" else ""
        return _xtream_or_m3u(server, s.get("username", ""), s.get("password", ""), s.get("m3uUrl", ""), fmt,
                              source_id=s.get("id"), account=acc, expires_at=sdabo.to_int(s.get("expiresAt")))
    if src == "file":
        try:
            with open(settings.get("link_file", "/etc/enigma2/streamdock-link.txt"), encoding="utf-8") as fh:
                link = fh.read().strip().splitlines()[0].strip()
        except Exception:
            raise IOError("Link-Datei /etc/enigma2/streamdock-link.txt fehlt oder ist leer")
        return _xtream_or_m3u("", "", "", link, fmt)
    if src == "m3u":
        return _xtream_or_m3u("", "", "", settings.get("m3u", ""), fmt)
    return _xtream_or_m3u(settings.get("server", ""), settings.get("username", ""), settings.get("password", ""), "", fmt)


def fetch(settings):
    """-> (channels, url_fn(channel)->url, xmltv_url|None)"""
    p = open_provider(settings)
    return p.live_channels(), p.url, p.xmltv()


# ------------------------------------------------------------------ Auswahl: ganze IPTV-Liste, Filme, Serien

def load_selection(state_dir=None):
    """Welche Kategorien als eigene Senderlisten angelegt werden: {"LIVE": [ids], "MOVIE": [...], "SERIES": [...]}"""
    try:
        with open(os.path.join(state_dir or STATE_DIR, "selection.json"), encoding="utf-8") as fh:
            d = json.load(fh)
        return dict((k, [str(x) for x in d.get(k, [])]) for k in ("LIVE", "MOVIE", "SERIES"))
    except Exception:
        return {"LIVE": [], "MOVIE": [], "SERIES": []}


def save_selection(sel, state_dir=None):
    state_dir = state_dir or STATE_DIR
    if not os.path.isdir(state_dir):
        os.makedirs(state_dir)
    path = os.path.join(state_dir, "selection.json")
    with open(path + ".tmp", "w", encoding="utf-8") as fh:
        json.dump(sel, fh, ensure_ascii=False)
    os.rename(path + ".tmp", path)


DEFAULT_SERIES_LIMIT = 200      # je Kategorie, in den Einstellungen änderbar (0 = alle)


def _safe_episodes(xt, series_id):
    try:
        return xt.episodes(series_id)
    except Exception:
        return []


def _lang_sorted(items, langs, category_name, name_of):
    """Bevorzugte Sprache zuerst, innerhalb davon alphabetisch (natürliche Reihenfolge)."""
    return sorted(items, key=lambda x: (sdlang.rank(langs, category_name, name_of(x)),
                                        sdcore.natural_key(sdcore.Channel("0", name_of(x)))))


def extra_groups(prov, channels, sel, settings=None):
    """
    Zusätzliche Senderlisten aus der Auswahl:
    -> (live: [(title, [(name, channel)])], vod: [(title, [(name, url|None, id|None)])])
    Filme und Serien: bevorzugte Sprache zuerst (settings["vod_lang"], z. B. "de" oder "de,en"),
    Serien höchstens settings["series_limit"] je Kategorie (0 = alle). Vor den Folgen steht jeweils
    ein Trenner mit dem Seriennamen (url None).
    """
    settings = settings or {}
    langs = sdlang.preferred(settings.get("vod_lang", "de"))
    try:
        limit = int(settings.get("series_limit", DEFAULT_SERIES_LIMIT))
    except (TypeError, ValueError):
        limit = DEFAULT_SERIES_LIMIT
    live, vod = [], []
    if sel.get("LIVE"):
        names = dict(prov.categories("LIVE"))
        for cid in sel["LIVE"]:
            items = sorted((c for c in channels if prov.category_of(c) == cid), key=sdcore.natural_key)
            if items:
                live.append(("IPTV · %s" % names.get(cid, cid), [(c.name, c) for c in items]))
    xt = prov.xt
    if xt is not None and sel.get("MOVIE"):
        names = dict(xt.categories("MOVIE"))
        for cid in sel["MOVIE"]:
            cname = names.get(cid, cid)
            items = _lang_sorted(xt.movies(cid), langs, cname, lambda c: c.name)
            vod.append(("Filme · %s" % cname,
                        [(c.name, xt.movie_url(c.stream_id, c.extension), "m" + c.stream_id) for c in items]))
    if xt is not None and sel.get("SERIES"):
        from concurrent.futures import ThreadPoolExecutor
        names = dict(xt.categories("SERIES"))
        for cid in sel["SERIES"]:
            cname = names.get(cid, cid)
            shows = _lang_sorted(xt.series(cid), langs, cname, lambda s: s[1])
            if limit > 0:
                shows = shows[:limit]
            with ThreadPoolExecutor(max_workers=4) as pool:
                eps = list(pool.map(lambda s: _safe_episodes(xt, s[0]), shows))
            entries = []
            for (sid, sname), lst in zip(shows, eps):
                if not lst:
                    continue
                entries.append((sname, None, None))
                for sea, num, title, eid, ext in lst:
                    entries.append(("S%02dE%02d %s" % (sea, num, title or sname), xt.episode_url(eid, ext), "e" + eid))
            vod.append(("Serien · %s" % cname, entries))
    return live, vod


def sort_categories(cats, setting):
    """Kategorien für die Auswahl: bevorzugte Sprache zuerst, dann ohne Sprache, dann andere – jeweils alphabetisch."""
    langs = sdlang.preferred(setting)
    return sorted(cats, key=lambda x: (sdlang.rank(langs, x[1]), sdcore.fold(x[1])))


def save_catalog(prov, channels, state_dir, stype):
    """
    Senderliste auf der Box für die Suche im Plugin (mit Wiedergabe-Adresse). Die Namens-Aufbereitung wird
    mitgespeichert, damit das Plugin auch 50.000 Sender in wenigen Sekunden laden kann.
    """
    if not state_dir:
        return
    if not os.path.isdir(state_dir):
        os.makedirs(state_dir)
    rows = []
    for c in channels:
        n = c.norm
        rows.append([c.stream_id, c.name, c.category_name, c.epg_id, prov.url(c), n.key, n.extra, n.quality, n.slot_key,
                     n.event_text, c.category_key, sdcore.core_key_of(n.tokens, n.key).replace(" ", ""), c.logo or None,
                     prov.category_of(c)])
    data = {"v": 2, "time": int(time.time()), "stype": stype, "source": prov.source_id, "account": prov.account is not None,
            "rows": rows}
    path = os.path.join(state_dir, "catalog.json")
    with open(path + ".tmp", "w", encoding="utf-8") as fh:
        json.dump(data, fh, ensure_ascii=False, separators=(",", ":"))
    os.rename(path + ".tmp", path)


def load_catalog(state_dir=None):
    """-> (Metadaten, [sdcore.Channel mit url]) oder (None, [])"""
    meta, chans, _ = load_catalog_fast(state_dir)
    return meta, chans


def load_catalog_fast(state_dir=None):
    """-> (Metadaten, Sender, sdcore.Catalog) – ohne die Namen erneut aufzubereiten."""
    try:
        with open(os.path.join(state_dir or STATE_DIR, "catalog.json"), encoding="utf-8") as fh:
            d = json.load(fh)
    except Exception:
        return None, [], sdcore.Catalog([])
    if d.get("v") != 2:            # ältere Form: Namen einmal aufbereiten und gleich in der schnellen Form speichern
        chans = [sdcore.Channel(x["i"], x.get("n") or "", sdcore.LIVE, None, x.get("c"), x.get("e"), None, None, x.get("u"))
                 for x in d.pop("channels", [])]
        try:
            prov = Provider(source_id=d.get("source"), account=True if d.get("account") else None)
            prov.url = lambda c: c.url
            save_catalog(prov, chans, state_dir or STATE_DIR, d.get("stype") or "4097")
        except Exception as e:  # pragma: no cover
            print("[StreamDock] Senderliste umwandeln:", e)
        return d, chans, sdcore.Catalog(chans)
    new, Norm, Ch, LIVE = object.__new__, sdcore.Norm, sdcore.Channel, sdcore.LIVE
    chans, cores = [], []
    for r in d.pop("rows", []):
        c = new(Ch)
        c.stream_id, c.name, c.category_name, c.epg_id, c.url = r[0], r[1], r[2], r[3], r[4]
        c.kind, c.category_id, c.number, c.extension = LIVE, None, None, None
        c.logo = r[12] if len(r) > 12 else None
        c.category_id = r[13] if len(r) > 13 else None
        c.norm = Norm(r[1], r[5], r[5].split(" ") if r[5] else [], r[6], r[7], r[8], r[9])
        c.category_key = r[10]
        chans.append(c)
        cores.append(r[11])
    return d, chans, fast_catalog(chans, cores)


def fast_catalog(chans, cores):
    """Wie sdcore.Catalog(chans), aber mit vorab berechneten Kern-Namen (gleiche Verzeichnisse, siehe Test)."""
    cat = object.__new__(sdcore.Catalog)
    cat.items = chans
    cat._id, cat._key, cat._slot, cat._epg, cat._cat, cat._core = {}, {}, {}, {}, {}, {}
    for c, core in zip(chans, cores):
        k = c.kind
        cat._id[(k, c.stream_id)] = c
        cat._key.setdefault((k, c.norm.key), []).append(c)
        if c.norm.slot_key:
            cat._slot.setdefault((k, c.norm.slot_key), []).append(c)
        if c.epg_id and c.epg_id.strip():
            cat._epg.setdefault((k, c.epg_id.lower()), []).append(c)
        cat._cat.setdefault(c.category_key, []).append(c)
        cat._core.setdefault((k, core), []).append(c)
    return cat


def save_epgmap(prov, groups, state_dir, stype):
    """Welche Sender in den Senderlisten stehen (für das EPG der Box): {"source", "items": [[stream_id, ref]]}"""
    if not state_dir:
        return
    seen, items = set(), []
    for _, entries in groups:
        for _, c in entries:
            if c.stream_id not in seen:
                seen.add(c.stream_id)
                items.append([c.stream_id, sdbouquets.service_ref(stype, c.stream_id)])
    path = os.path.join(state_dir, "epgmap.json")
    with open(path + ".tmp", "w", encoding="utf-8") as fh:
        json.dump({"source": prov.source_id, "account": prov.account is not None, "items": items}, fh)
    os.rename(path + ".tmp", path)


def load_epgmap(state_dir=None):
    try:
        with open(os.path.join(state_dir or STATE_DIR, "epgmap.json"), encoding="utf-8") as fh:
            return json.load(fh)
    except Exception:
        return None


def box_epg(settings, state_dir=None, hours=36):
    """
    Programm für die Sender der Senderlisten vom eigenen Server holen.
    -> [(Service-Referenz, [(Beginn, Dauer, Titel, "", Beschreibung, 0)])] für eEPGCache.importEvents
    """
    m = load_epgmap(state_dir)
    if not m or not m.get("account") or settings.get("source") != "account" or not settings.get("acc_token"):
        return []
    acc = sdaccount.Account(settings.get("acc_server", ""), settings.get("acc_token"))
    refs = dict((str(i), ref) for i, ref in m.get("items", []))
    data = acc.epg_channels(m.get("source"), list(refs), hours)
    out = []
    for sid, progs in data.items():
        ref = refs.get(str(sid))
        if not ref or not progs:
            continue
        events = [(int(p[0]), max(60, int(p[1]) - int(p[0])), p[2] or "", "", (p[3] if len(p) > 3 else "") or "", 0)
                  for p in progs if p and p[1] > p[0]]
        if events:
            out.append((ref, events))
    return out


def custom_lists(cat, settings):
    """„Eigene Listen“ aus einer Suche – ohne Erwachsenen-Kategorien, solange sie nicht freigeschaltet sind."""
    show = bool(settings.get("adult"))
    return [(title, [(c.name, c) for c in sdcore.search(cat, query) if show or not sdcore.is_adult(c.category_name)])
            for title, query in parse_custom(settings.get("custom", ""))]


def build(channels, settings, state, presets):
    """Reine Logik (testbar): -> (groups, state, stats). groups = [(title, [(name, channel)])]"""
    cat = sdcore.Catalog(channels)
    enabled = set(settings.get("groups", GROUP_ORDER))
    entries = [e for e in presets if e.group in enabled]
    order = QUALITY_ORDERS.get(settings.get("quality", "FHD"), sdcore.DEFAULT_QUALITY_ORDER)
    favs = [sdcore.Favorite.from_dict(d) for d in state.get("favorites", [])]
    dismissed = set(state.get("dismissed", []))
    before = len(favs)
    favs = sdcore.apply_presets(favs, sdcore.match_presets(entries, cat, order), dismissed,
                                lambda: str(uuid.uuid4()), presets)
    stats = {"added": len(favs) - before, "relinked": 0, "missing": 0, "channels": len(channels)}
    resolved = {}
    for f in favs:
        ch, method, _ = sdcore.resolve(f, cat)
        resolved[f.id] = ch
        if ch is not None:
            if method not in ("SAME_ID", "NONE"):
                stats["relinked"] += 1
            f.last_stream_id = ch.stream_id
        else:
            stats["missing"] += 1

    groups = []
    titles = [g for g in GROUP_ORDER if g in enabled] + sorted(set(f.group for f in favs) - set(GROUP_ORDER))
    for title in titles:
        items = []
        seen = set()
        for f in sdcore.ordered_in_group(favs, title):
            ch = resolved.get(f.id)
            if ch is not None and ch.stream_id not in seen:
                seen.add(ch.stream_id)
                items.append((f.label, ch))
        groups.append((title, items))
    groups += custom_lists(cat, settings)

    new_state = {"favorites": [f.to_dict() for f in favs], "dismissed": sorted(dismissed)}
    return groups, new_state, stats


# ------------------------------------------------------------------ StreamDock-Konto

def build_account(channels, order, favs, settings, custom=()):
    """Bouquets = Favoriten-Gruppen des Kontos (gleiche Reihenfolge wie in der App: A–Z bzw. selbst sortiert)."""
    cat = sdcore.Catalog(channels)
    stats = {"added": 0, "relinked": 0, "missing": 0, "channels": len(channels)}
    groups = []
    for title in order:
        items, seen = [], set()
        for f in sdcore.ordered_in_group(favs, title, custom):
            ch, method, _ = sdcore.resolve(f, cat)
            if ch is None:
                stats["missing"] += 1
                continue
            if method not in ("SAME_ID", "NONE"):
                stats["relinked"] += 1
            if ch.stream_id not in seen:
                seen.add(ch.stream_id)
                items.append((f.label, ch))
        groups.append((title, items))
    return groups + custom_lists(cat, settings), stats


# ------------------------------------------------------------------ Lauf

def run(settings, state_dir=STATE_DIR, e2_dir=sdbouquets.E2_DIR, epg_dir=sdbouquets.EPG_DIR):
    t0 = time.time()
    prov = open_provider(settings)
    channels = prov.live_channels()
    if not channels:
        raise IOError("Der Anbieter hat eine leere Senderliste geliefert")
    sel = load_selection(state_dir) if state_dir else {"LIVE": [], "MOVIE": [], "SERIES": []}
    mode = settings.get("lists_mode") or "both"         # both | fav (nur Favoriten) | cats (nur gewählte Kategorien)
    groups, stats = [], {"added": 0, "relinked": 0, "missing": 0, "channels": len(channels)}
    if mode != "cats":
        if prov.account is not None:
            fav_version, data = prov.account.favorites_blob()
            order, favs = sdaccount.favorites_from_app(data)
            order = sdcore.visible_groups(data, order, bool(settings.get("adult")))
            groups, stats = build_account(channels, order, favs, settings, sdcore.custom_groups(data))
            stats["favVersion"] = fav_version
        else:
            presets = sdcore.load_presets()
            groups, state, stats = build(channels, settings, load_state(state_dir), presets)
            save_state(state, state_dir)
    extra_live, vod = extra_groups(prov, channels, sel, settings) if mode != "fav" else ([], [])
    groups = groups + extra_live
    if not any(items for _, items in groups) and not any(e for _, e in vod):
        raise IOError({"fav": "Nichts zu synchronisieren – es gibt noch keine Favoriten",
                       "cats": "Nichts zu synchronisieren – unter Senderlisten Kategorien (Sender, Filme, Serien) wählen"}.get(
            mode, "Nichts zu synchronisieren – Favoriten anlegen oder unter Senderlisten Kategorien wählen"))
    stype = settings.get("stype", "4097")
    out = [(title, [(name, prov.url(c), c.stream_id) for name, c in items]) for title, items in groups] + vod
    files = sdbouquets.write_bouquets(out, stype, settings.get("position", "bottom"), e2_dir)
    xmltv = prov.xmltv()
    if settings.get("epg", True) and xmltv:
        mapping, seen = [], set()
        for _, items in groups:
            for _, c in items:
                e = prov.epg_id(c)
                if e and c.stream_id not in seen:
                    seen.add(c.stream_id)
                    mapping.append((e, c.stream_id))
        desc = "StreamDock (Programm vom eigenen Server)" if prov.account is not None else "StreamDock (EPG vom Anbieter)"
        sdbouquets.write_epgimport(xmltv, mapping, stype, epg_dir, desc)
    save_catalog(prov, channels, state_dir, stype)
    save_epgmap(prov, groups, state_dir, stype)
    stats["bouquets"] = len(files)
    stats["entries"] = sum(len([e for e in entries if e[1]]) for _, entries in out)
    stats["seconds"] = round(time.time() - t0, 1)
    stats["expiresAt"] = prov.expires_at
    return stats


def summary(stats):
    parts = ["%d Senderlisten, %d Sender" % (stats.get("bouquets", 0), stats.get("entries", 0))]
    if stats.get("added"):
        parts.append("%d neu" % stats["added"])
    if stats.get("relinked"):
        parts.append("%d neu zugeordnet" % stats["relinked"])
    if stats.get("missing"):
        parts.append("%d nicht im Angebot" % stats["missing"])
    return ", ".join(parts)
