# -*- coding: utf-8 -*-
"""
Logik der Plugin-Oberfläche ohne Enigma2-Abhängigkeiten (testbar):
Sender- und Sendungssuche, Programm, Jetzt/Danach, Favoriten hinzufügen, Wiedergabe-Referenzen.
"""
from __future__ import annotations

import json
import os
import time
import uuid

import sdaccount
import sdbouquets
import sdcore
import sdupdate

WEEKDAYS = ["Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"]
REMINDER_LEAD = 60          # Umschalt-Erinnerung 1 Minute vor Beginn


def hhmm(ts):
    return time.strftime("%H:%M", time.localtime(ts))


def day_label(ts, now=None):
    d, n = time.localtime(ts), time.localtime(now or time.time())
    days = (time.mktime((d.tm_year, d.tm_mon, d.tm_mday, 12, 0, 0, 0, 0, -1)) -
            time.mktime((n.tm_year, n.tm_mon, n.tm_mday, 12, 0, 0, 0, 0, -1))) / 86400.0
    days = int(round(days))
    if days == 0:
        return "Heute"
    if days == 1:
        return "Morgen"
    if days == -1:
        return "Gestern"
    return "%s %s" % (WEEKDAYS[d.tm_wday], time.strftime("%d.%m.", d))


def when(p, now=None):
    """'läuft (bis 21:00)' oder 'Heute 20:15–21:00'"""
    now = now or time.time()
    if p["start"] <= now < p["stop"]:
        return "läuft bis %s" % hhmm(p["stop"])
    return "%s %s–%s" % (day_label(p["start"], now), hhmm(p["start"]), hhmm(p["stop"]))


def parse_ref(refstr):
    """IPTV-Service-Referenz -> (url, name) oder None"""
    parts = (refstr or "").split(":")
    if len(parts) < 11 or "%3a" not in parts[10].lower():
        return None
    url = parts[10].replace("%3a", ":").replace("%3A", ":")
    return url, ":".join(parts[11:])


FAV_TTL = 120.0      # s: danach werden die Favoriten des Kontos im Hintergrund aufgefrischt (angezeigt wird sofort)
NN_TTL = 300.0       # s: Jetzt/Danach je Sender so lange gültig (solange die laufende Sendung nicht vorbei ist)
MISS_KEEP = 12 * 3600.0   # s: „kein passender Sender“ so lange merken – auch über neue Senderlisten hinweg
PERF_LOG = "/tmp/streamdock-perf.log"


def perf(msg):
    """Zeitmessung für die Fehlersuche (klein gehalten, liegt im RAM unter /tmp)."""
    try:
        if os.path.exists(PERF_LOG) and os.path.getsize(PERF_LOG) > 60000:
            os.remove(PERF_LOG)
        with open(PERF_LOG, "a") as fh:
            fh.write("%s %s\n" % (time.strftime("%H:%M:%S"), msg))
    except Exception:
        pass


class ResolveMemo(object):
    """Merkt sich, welcher Sender zu einem Favoriten gehört – auch „keiner“. Favoriten ohne passenden Sender
    laufen sonst jedes Mal durch den Ähnlichkeitsvergleich mit allen Sendern (auf der Box Sekunden pro Eintrag).
    Treffer gelten bis zur nächsten Senderliste, Fehlschläge MISS_KEEP lang. Liegt neben catalog.json."""

    def __init__(self, path, stamp):
        self.path, self.stamp, self.dirty = path, stamp, False
        self.hits, self.misses = {}, {}
        try:
            with open(path) as fh:
                d = json.load(fh)
        except Exception:
            d = {}
        now = time.time()
        if d.get("stamp") == stamp:
            self.hits = dict(d.get("hits") or {})
        self.misses = dict((k, t) for k, t in (d.get("misses") or {}).items() if now - t < MISS_KEEP)

    @staticmethod
    def key(f):
        return "\x1f".join(str(getattr(f, n, None) or "") for n in
                            ("kind", "label", "anchor_key", "last_stream_id", "slot_key", "epg_id", "category_key"))

    def lookup(self, f, cat):
        """-> (bekannt?, Sender|None) ohne zu rechnen."""
        k = self.key(f)
        if k in self.misses:
            return True, None
        sid = self.hits.get(k)
        if sid is None:
            return False, None
        ch = cat.by_id(f.kind, sid)
        return (ch is not None), ch

    def resolve(self, f, cat):
        known, ch = self.lookup(f, cat)
        if known:
            return ch
        ch, _, _ = sdcore.resolve(f, cat)
        k = self.key(f)
        if ch is None:
            self.misses[k] = time.time()
        else:
            self.hits[k] = ch.stream_id
        self.dirty = True
        return ch

    def save(self):
        if not self.dirty:
            return
        self.dirty = False
        try:
            tmp = self.path + ".tmp"
            with open(tmp, "w") as fh:
                json.dump({"stamp": self.stamp, "hits": dict(self.hits), "misses": dict(self.misses)}, fh)
            os.replace(tmp, self.path)
        except Exception:
            pass


class Box(object):
    """Senderliste der Box (aus dem letzten Aktualisierungslauf) + Zugriff auf Konto/Anbieter."""

    def __init__(self, settings, state_dir=None):
        self.settings = settings
        self.state_dir = state_dir or sdupdate.STATE_DIR
        self.account = None
        if settings.get("source") == "account" and settings.get("acc_token"):
            self.account = sdaccount.Account(settings.get("acc_server", ""), settings.get("acc_token"))
        self._provider = None
        self._fav = None         # (Zeitpunkt, Gruppen, Favoriten, eigene Reihenfolge, Stand der lokalen Datei, Erwachsene)
        self._entries = {}       # Gruppe -> [(Favorit, Sender)]
        self._nn = {}            # Stream-ID -> (Zeitpunkt, [Sendung, Sendung])
        self._load()

    def allowed(self, c):
        """Sender zeigen? Erwachsenen-Kategorien nur, wenn in den Einstellungen freigeschaltet (wie in den Apps)."""
        return bool(self.settings.get("adult")) or not sdcore.is_adult(c.category_name)

    # ------------------------------------------------------------ Senderliste
    def _load(self):
        self.meta, self.channels, self.catalog = sdupdate.load_catalog_fast(self.state_dir)
        self.meta = self.meta or {}
        self.by_id = dict((c.stream_id, c) for c in self.channels)
        self.mtime = self.catalog_mtime(self.state_dir)
        self._entries = {}
        self._memo = ResolveMemo(os.path.join(self.state_dir or sdupdate.STATE_DIR, "resolve-cache.json"), self.mtime)

    @staticmethod
    def catalog_mtime(state_dir=None):
        try:
            return os.path.getmtime(os.path.join(state_dir or sdupdate.STATE_DIR, "catalog.json"))
        except OSError:
            return 0

    @property
    def ready(self):
        return bool(self.channels)

    @property
    def source_id(self):
        return self.meta.get("source")

    def stale(self):
        """Senderliste fehlt oder gehört zu einem anderen Zugang?"""
        if not self.channels:
            return True
        if (self.account is not None) != bool(self.meta.get("account")):
            return True
        wanted = self.settings.get("acc_source")
        return self.account is not None and bool(wanted) and wanted != self.meta.get("source")

    def provider(self):
        if self._provider is None:
            self._provider = sdupdate.open_provider(self.settings)
        return self._provider

    def refresh_catalog(self):
        prov = self.provider()
        channels = prov.live_channels()
        if not channels:
            raise IOError("Der Anbieter liefert gerade keine Sender – die bisherigen bleiben")
        sdupdate.save_catalog(prov, channels, self.state_dir, self.settings.get("stype", "4097"))
        self._load()
        return len(self.channels)

    def categories(self):
        return sorted(set(c.category_name or "Ohne Kategorie" for c in self.channels), key=lambda s: sdcore.fold(s))

    @staticmethod
    def _cat_id(c):
        return c.category_id or c.category_name or "Ohne Kategorie"

    def source_categories(self):
        """Alle Kategorien des Anbieters mit Sendern: [(Kennung, Name)] in der Reihenfolge des Anbieters."""
        seen, out = set(), []
        for c in self.channels:
            cid = self._cat_id(c)
            if cid not in seen and self.allowed(c):
                seen.add(cid)
                out.append((cid, c.category_name or "Ohne Kategorie"))
        return out

    def chosen_categories(self):
        """Unter „Senderlisten → Ganze IPTV-Liste“ gewählte Kategorien: [(Kennung, Name)] – leer, wenn keine gewählt."""
        names = dict(self.source_categories())
        by_name = dict((n, cid) for cid, n in names.items())
        out = []
        for cid in sdupdate.load_selection(self.state_dir).get("LIVE") or []:
            cid = cid if cid in names else by_name.get(cid)      # M3U bzw. ältere Senderliste: Name statt Kennung
            if cid is not None and cid not in [x for x, _ in out]:
                out.append((cid, names[cid]))
        return out

    def channels_of_category(self, cid):
        return sorted((c for c in self.channels if self._cat_id(c) == cid), key=sdcore.natural_key)

    def favorite_map(self):
        """{stream_id: [Gruppen]} – in welchen Favoriten-Gruppen ein Sender schon ist."""
        _, favs = self._favorites()
        out = {}
        for f in favs:
            ch = self._memo.resolve(f, self.catalog)
            if ch is not None and f.group not in out.setdefault(ch.stream_id, []):
                out[ch.stream_id].append(f.group)
        self._memo.save()
        return out

    def category_channels(self, name):
        return sorted((c for c in self.channels if (c.category_name or "Ohne Kategorie") == name), key=sdcore.natural_key)

    # ------------------------------------------------------------ Suche
    def search_channels(self, query, limit=300):
        return [c for c in sdcore.search(self.catalog, query) if self.allowed(c)][:limit]

    def search_programmes(self, query, limit=150):
        """Sendungen (nur mit StreamDock-Konto): [(programm, channel)] nach Beginn sortiert"""
        if self.account is None or not self.source_id:
            return []
        out = []
        for h in self.account.epg_search(query, limit):
            if h.get("s") != self.source_id:
                continue
            c = self.by_id.get(str(h.get("i")))
            if c is not None and self.allowed(c):
                out.append((h, c))
        return sorted(out, key=lambda x: x[0]["start"])

    # ------------------------------------------------------------ Programm
    def programmes(self, c, hours=36):
        if self.account is not None and self.source_id:
            return self.account.epg_channel(self.source_id, c.stream_id, hours)
        prov = self.provider()
        return prov.xt.short_epg(c.stream_id) if prov.xt is not None else []

    def past(self, c):
        """Vergangene Sendungen dieses Senders, älteste zuerst – leer, wenn der Anbieter nichts speichert."""
        if c.archive == 0:
            return []
        xt = self.provider().xt
        return xt.past_shows(c.stream_id, c.archive) if xt is not None else []

    def programmes_many(self, chans, hours=30):
        """{stream_id: [{start, stop, title, desc}]} – für das TV-Programm (Jetzt, Danach, 20:15 …)."""
        if self.account is not None and self.source_id:
            raw = self.account.epg_channels(self.source_id, [c.stream_id for c in chans], hours)
            return dict((k, [{"start": p[0], "stop": p[1], "title": p[2], "desc": p[3] if len(p) > 3 else ""} for p in v])
                        for k, v in raw.items())
        prov = self.provider()
        if prov.xt is None:
            return {}
        from concurrent.futures import ThreadPoolExecutor

        def one(c):
            try:
                return c.stream_id, prov.xt.short_epg(c.stream_id, 30)
            except Exception:
                return c.stream_id, []
        with ThreadPoolExecutor(max_workers=6) as pool:
            return dict(pool.map(one, chans[:60]))

    def nownext(self, chans):
        """{stream_id: [prog, prog]} – prog = {start, stop, title}. Ergebnis wird gemerkt (nownext_cached)."""
        if self.account is not None and self.source_id:
            raw = self.account.epg_nownext(self.source_id, [c.stream_id for c in chans])
            out = dict((k, [{"start": p[0], "stop": p[1], "title": p[2]} for p in v]) for k, v in raw.items())
            asked = chans
        else:
            prov = self.provider()
            if prov.xt is None:
                return {}
            from concurrent.futures import ThreadPoolExecutor

            def one(c):
                try:
                    return c.stream_id, prov.xt.short_epg(c.stream_id, 2)[:2]
                except Exception:
                    return c.stream_id, []
            asked = chans[:80]
            with ThreadPoolExecutor(max_workers=6) as pool:
                out = dict(pool.map(one, asked))
        now = time.time()
        for c in asked:
            self._nn[c.stream_id] = (now, out.get(c.stream_id) or [])
        return out

    def nownext_cached(self, chans):
        """-> ({stream_id: progs} aus dem Speicher, [Sender ohne gültige Angaben])"""
        now = time.time()
        have, missing = {}, []
        for c in chans:
            e = self._nn.get(c.stream_id)
            if e is not None and now - e[0] < NN_TTL and (not e[1] or e[1][0].get("stop", 0) > now):
                have[c.stream_id] = e[1]
            else:
                missing.append(c)
        return have, missing

    # ------------------------------------------------------------ Favoriten
    def _state_stamp(self):
        try:
            return os.path.getmtime(os.path.join(self.state_dir, "state.json"))
        except OSError:
            return 0

    def invalidate_favorites(self):
        """Nach eigenen Änderungen bzw. auf Wunsch: Favoriten beim nächsten Mal neu holen."""
        self._fav = None
        self._entries = {}

    def favorites_known(self):
        """Favoriten liegen im Speicher (egal wie alt) – zum sofortigen Anzeigen."""
        f = self._fav
        if f is None or f[5] != bool(self.settings.get("adult")):
            return False
        return self.account is not None or f[4] == self._state_stamp()

    def favorites_fresh(self):
        return self.favorites_known() and (self.account is None or time.time() - self._fav[0] < FAV_TTL)

    def refresh_favorites(self):
        """Im Hintergrund: Favoriten neu vom Konto holen. -> True, wenn sich etwas geändert hat."""
        old = self._fav
        self._favorites(fresh=True)
        new = self._fav
        if old is None:
            return True
        return (old[1] != new[1] or set(old[3]) != set(new[3]) or
                [f.to_dict() for f in old[2]] != [f.to_dict() for f in new[2]])

    def _favorites(self, fresh=False):
        if not fresh and self.favorites_fresh():
            f = self._fav
            self._custom = f[3]
            return f[1], f[2]
        stamp = self._state_stamp()
        groups, favs = self._load_favorites()
        self._fav = (time.time(), groups, favs, set(self._custom), stamp, bool(self.settings.get("adult")))
        self._entries = {}
        return groups, favs

    def _load_favorites(self):
        if self.account is not None:
            data = self.account.favorites()
            order, favs = sdaccount.favorites_from_app(data)
            self._custom = sdcore.custom_groups(data)
            groups = [g for g in (data.get("groups") or []) if g]
            groups = groups + [g for g in order if g not in groups]
            # ausgeblendete Gruppen und (ohne Freigabe in den Einstellungen) Erwachsenen-Gruppen nicht auf der Box
            return sdcore.visible_groups(data, groups, bool(self.settings.get("adult"))), favs
        self._custom = set()
        state = sdupdate.load_state(self.state_dir)
        favs = [sdcore.Favorite.from_dict(d) for d in state.get("favorites", [])]
        groups = list(self.settings.get("groups", sdupdate.GROUP_ORDER))
        return groups + sorted(set(f.group for f in favs) - set(groups)), favs

    def favorite_groups(self, fresh=False):
        return self._favorites(fresh)[0] or ["Favoriten"]

    def group_entries(self, group):
        """[(Favorit, Sender)] in der Reihenfolge der Gruppe – Favoriten ohne passenden Sender fehlen."""
        _, favs = self._favorites()
        hit = self._entries.get(group)
        if hit is not None:
            return hit
        t0, todo = time.time(), 0
        out, seen = [], set()
        for f in sdcore.ordered_in_group(favs, group, getattr(self, "_custom", ())):
            known, _ = self._memo.lookup(f, self.catalog)
            todo += 0 if known else 1
            ch = self._memo.resolve(f, self.catalog)
            if ch is not None and ch.stream_id not in seen:
                seen.add(ch.stream_id)
                out.append((f, ch))
        self._entries[group] = out
        self._memo.save()
        if todo:
            perf("Gruppe %s: %d Sender, %d neu zugeordnet in %.2f s" % (group, len(out), todo, time.time() - t0))
        return out

    def load_group(self, group, fresh=False):
        """-> (Gruppen, gewählte Gruppe, Einträge) – im Hintergrund aufrufen (Konto: Server-Abfrage)."""
        groups = self.favorite_groups(fresh)
        g = group if group in groups else (groups[0] if groups else "Favoriten")
        return groups, g, self.group_entries(g)

    def prefetch_groups(self, groups):
        """Einträge und Jetzt/Danach für diese Gruppen vorab holen (im Hintergrund)."""
        for g in groups:
            if not self.favorites_known():
                return
            chans = [c for _, c in self.group_entries(g)][:300]
            missing = self.nownext_cached(chans)[1]
            if missing:
                try:
                    self.nownext(missing)
                except Exception:
                    pass

    def cached_group(self, group):
        """Wie load_group, aber nur aus dem Speicher (sofort, auch wenn die Favoriten älter als FAV_TTL sind –
        die frischt der Aufrufer im Hintergrund auf) – None, wenn dafür erst geladen bzw. gerechnet werden müsste."""
        if not self.favorites_known():
            return None
        f = self._fav
        groups = f[1] or ["Favoriten"]
        g = group if group in groups else groups[0]
        entries = self._entries.get(g)
        if entries is None:
            out, seen = [], set()
            for fav in sdcore.ordered_in_group(f[2], g, f[3]):
                known, ch = self._memo.lookup(fav, self.catalog)
                if not known:
                    return None                 # neuer Favorit: erst im Hintergrund zuordnen
                if ch is not None and ch.stream_id not in seen:
                    seen.add(ch.stream_id)
                    out.append((fav, ch))
            entries = self._entries[g] = out
        return groups, g, entries

    def group_channels(self, group):
        return [c for _, c in self.group_entries(group)]

    def add_favorites(self, chans, group):
        """-> (hinzugefügt, schon vorhanden) – im Konto für alle Geräte, sonst nur auf der Box"""
        try:
            return self._add_favorites(chans, group)
        finally:
            self.invalidate_favorites()

    def _add_favorites(self, chans, group):
        if self.account is not None:
            return self.account.add_favorites(chans, group, self.source_id)
        state = sdupdate.load_state(self.state_dir)
        favs = state.setdefault("favorites", [])
        same = [f for f in favs if f.get("group") == group]
        keys = set(f.get("anchor_key") for f in same)
        pos = max([f.get("position") or 0 for f in same] + [-1]) + 1
        added = existed = 0
        for c in chans:
            if c.norm.key in keys:
                existed += 1
                continue
            keys.add(c.norm.key)
            favs.append(sdcore.Favorite.from_channel(c, str(uuid.uuid4()), group, pos).to_dict())
            pos += 1
            added += 1
        if added:
            sdupdate.save_state(state, self.state_dir)
        return added, existed

    def add_favorite(self, c, group):
        """-> "added" | "exists" """
        return "added" if self.add_favorites([c], group)[0] else "exists"

    def remove_favorites(self, group, favorites):
        """Favoriten aus einer Gruppe entfernen. -> Anzahl. Ohne Konto bleiben entfernte Paket-Sender weg."""
        try:
            return self._remove_favorites(group, favorites)
        finally:
            self.invalidate_favorites()

    def _remove_favorites(self, group, favorites):
        if self.account is not None:
            return self.account.remove_favorites(group, favorites)
        ids = set(f.id for f in favorites)
        state = sdupdate.load_state(self.state_dir)
        keep, gone = [], []
        for d in state.get("favorites", []):
            (gone if d.get("group") == group and d.get("id") in ids else keep).append(d)
        if gone:
            state["favorites"] = keep
            state["dismissed"] = sorted(set(state.get("dismissed", [])) | set(d["preset_id"] for d in gone if d.get("preset_id")))
            sdupdate.save_state(state, self.state_dir)
        return len(gone)

    # ------------------------------------------------------------ Wiedergabe
    def ref(self, c):
        """Vollständige Service-Referenz (gleich wie in den Senderlisten -> EPG passt)."""
        stype = self.meta.get("stype") or self.settings.get("stype", "4097")
        return "%s%s:%s" % (sdbouquets.service_ref(stype, c.stream_id), (c.url or "").replace(":", "%3a"), c.name)

    def archive_ref(self, c, p):
        """Service-Referenz für eine gespeicherte Sendung (prüft, unter welcher Adresse der Anbieter sie hat)."""
        xt = self.provider().xt
        if xt is None:
            raise IOError("Bei diesem Zugang gibt es keine vergangenen Sendungen.")
        url = xt.archive_open(c.stream_id, int(p["start"]), int(p["stop"]))
        title = "%s · %s %s" % (p.get("title") or c.name, day_label(p["start"]), hhmm(p["start"]))
        return "4097:0:1:0:0:0:0:0:0:0:%s:%s" % (url.replace(":", "%3a"), title.replace(":", "."))

    def channel_from_ref(self, refstr):
        p = parse_ref(refstr)
        if not p:
            return None
        url, name = p
        sid = sdcore.stream_id_from_url(url)
        if sid and sid in self.by_id and (self.by_id[sid].url or "").split("?")[0].rsplit("/", 1)[0] == url.split("?")[0].rsplit("/", 1)[0]:
            return self.by_id[sid]
        for c in self.channels:
            if c.url == url:
                return c
        if name:
            for c in self.channels:
                if c.name == name:
                    return c
        return None


# ------------------------------------------------------------------ Erinnerungen (Hinweis kurz vor Beginn)

def _reminder_path(state_dir=None):
    return os.path.join(state_dir or sdupdate.STATE_DIR, "reminders.json")


def load_reminders(state_dir=None):
    items = sdupdate.sdbouquets.read_json(_reminder_path(state_dir))
    return [r for r in items if isinstance(r, dict) and r.get("start")] if isinstance(items, list) else []


def save_reminders(items, state_dir=None):
    sdupdate._write_json("reminders.json", items, state_dir)


def add_hint(ref, channel, title, start, stop=0, state_dir=None):
    """-> False, wenn es diese Erinnerung schon gibt"""
    items = load_reminders(state_dir)
    if any(r.get("ref") == ref and r.get("start") == int(start) for r in items):
        return False
    items.append({"ref": ref, "channel": channel, "title": title, "start": int(start), "stop": int(stop or 0)})
    save_reminders(sorted(items, key=lambda r: r["start"]), state_dir)
    return True


def remove_hint(item, state_dir=None):
    items = [r for r in load_reminders(state_dir) if not (r.get("ref") == item.get("ref") and r.get("start") == item.get("start"))]
    save_reminders(items, state_dir)


def due_hints(now=None, state_dir=None):
    """Fällige Erinnerungen (ab 1 Minute vor Beginn) herausnehmen; verpasste (> 5 Min. nach Beginn) verwerfen."""
    now = now or time.time()
    items = load_reminders(state_dir)
    due = [r for r in items if r["start"] - REMINDER_LEAD <= now <= r["start"] + 300]
    keep = [r for r in items if now < r["start"] - REMINDER_LEAD]
    if len(keep) != len(items):
        save_reminders(keep, state_dir)
    return due
