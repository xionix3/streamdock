"""
StreamDock im Browser des Fernsehers (/tv): LG webOS, Samsung Tizen, Hisense VIDAA und jeder andere Browser.

Vom Server kommen nur Seite, Senderliste, Favoriten (aufgelöst wie in den Apps), Kategorien, Suche und Programm –
wenige KB. Das Bild kommt direkt vom Anbieter auf den Fernseher (wie in den Apps), läuft also über die Leitung dort,
wo der Fernseher steht. Nur für Geräte im eigenen Heimnetz kann der Server den Stream ersatzweise durchreichen
(signierte, zeitlich begrenzte Adresse), falls der Browser die Anbieter-Adresse nicht selbst abspielen kann.
"""
from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import shutil
import socket
import subprocess
import threading
import time
import urllib.parse
import urllib.request
import uuid
from typing import Callable, Dict, List, Optional

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import StreamingResponse
from starlette.concurrency import run_in_threadpool
from pydantic import BaseModel

from . import db, epg, net, sdcore
from .security import Throttle

log = logging.getLogger("streamdock.tv")

PLAY_HOURS = 12
UPSTREAM_UA = "VLC/3.0.20 LibVLC/3.0.20"


def close_upstream(resp) -> None:
    """Verbindung zum Anbieter sofort trennen – viele erlauben nur eine gleichzeitige Verbindung je Zugang, und der
    nächste Sender bzw. Versuch (z. B. mit umgewandeltem Ton) startet sonst nicht."""
    try:
        resp.fp.raw._sock.shutdown(socket.SHUT_RDWR)
    except Exception:
        pass
    try:
        resp.close()
    except Exception:
        pass


class LiveResponse(StreamingResponse):
    """Bild zum Browser durchreichen. Nimmt er eine Minute lang nichts mehr ab, ist Schluss: Ein Fernseher im Standby hält die
    Leitung oft offen, und der Zugang beim Anbieter (meist nur eine Verbindung) bliebe stundenlang besetzt."""
    stuck_seconds = 60.0

    async def stream_response(self, send) -> None:
        async def patient(message):
            await asyncio.wait_for(send(message), self.stuck_seconds)
        try:
            await super().stream_response(patient)
        except asyncio.TimeoutError:
            log.info("Fernseher nimmt kein Bild mehr ab – Verbindung zum Anbieter getrennt")
        finally:
            await self.body_iterator.aclose()                # gibt den Anbieter frei (finally in body())


def ffmpeg_path() -> Optional[str]:
    """ffmpeg für „Ton umwandeln“ beim Durchreichen (AC-3/E-AC-3 → AAC): Browser spielen Dolby-Ton nicht ab.
    Wird bei jedem Aufruf gesucht – der Container installiert ffmpeg nach einem Update im Hintergrund nach."""
    return shutil.which("ffmpeg")


def audio_fix_cmd(ff: str, url: str) -> List[str]:
    """Bild unverändert, erster Tonkanal als AAC-Stereo, wieder als MPEG-TS."""
    return [ff, "-nostdin", "-hide_banner", "-loglevel", "error", *net.FFMPEG, "-user_agent", UPSTREAM_UA, "-i", url,
            "-map", "0:v:0?", "-map", "0:a:0?", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-ac", "2",
            "-f", "mpegts", "pipe:1"]
CACHE_SECONDS = 6 * 3600

_cache: Dict[str, dict] = {}
_locks: Dict[str, threading.Lock] = {}
_locks_guard = threading.Lock()


# ------------------------------------------------------------------ Senderliste je Anbieter

def _lock(sid: str) -> threading.Lock:
    with _locks_guard:
        return _locks.setdefault(sid, threading.Lock())


def _stamp(c) -> str:
    r = c.execute("SELECT value FROM settings WHERE key = 'epg_generated'").fetchone()
    return r[0] if r else "0"


def _creds(src: dict):
    return src.get("username") or "", src.get("password") or "", src.get("m3uUrl") or ""


def _m3u_urls(src_row, m3u: str) -> Dict[str, str]:
    if not m3u:
        return {}
    # Die Zugangsdaten stehen in jeder Adresse – jeder Zugang zu diesem Anbieter hat deshalb seine eigene Liste
    path = epg._fetch(m3u, os.path.join(epg.cache_dir(), "m3u-%s-%s" % (re.sub(r"[^A-Za-z0-9_-]", "_", src_row["id"]),
                                                                        hashlib.sha256(m3u.encode("utf-8", "replace")).hexdigest()[:12])),
                      max_age=CACHE_SECONDS)
    with epg._open(path) as fh:
        lines = fh.read().decode("utf-8", "replace").splitlines()
    return dict((ch.stream_id, ch.url) for ch in sdcore.parse_m3u(lines) if ch.kind == sdcore.LIVE)


def catalog(src_row, src: dict) -> dict:
    """
    Senderliste eines Anbieters (aus der Senderliste des EPG-Dienstes, sonst direkt vom Anbieter), mit der gleichen
    Namens-Aufbereitung wie in den Apps. Zwischengespeichert, bis der EPG-Dienst neu eingelesen hat.
    """
    sid = src_row["id"]
    c = db.connect()
    try:
        stamp = _stamp(c)
        hit = _cache.get(sid)
        if hit and hit["stamp"] == stamp and (hit["from_db"] or time.time() - hit["time"] < CACHE_SECONDS):
            return hit
        with _lock(sid):
            hit = _cache.get(sid)
            if hit and hit["stamp"] == stamp and (hit["from_db"] or time.time() - hit["time"] < CACHE_SECONDS):
                return hit
            rows = c.execute("SELECT stream_id, name, category, epg_id, logo, num, archive FROM channels WHERE source_id = ? "
                             "ORDER BY rowid", (sid,)).fetchall()
            from_db = bool(rows)
            if not rows:
                user, pw, m3u = _creds(src)
                try:
                    chans, _ = epg.load_channels(src_row, user, pw, m3u)
                    if not chans and hit:
                        raise IOError("leere Senderliste")
                except Exception:
                    if not hit:
                        raise
                    hit["stamp"], hit["time"] = stamp, time.time() - CACHE_SECONDS + 600     # die bisherige gilt weiter, in 10 min neuer Versuch
                    return hit
                rows = [(ch.stream, ch.name, ch.category, ch.epg, ch.logo, ch.num, ch.archive) for ch in chans]
            chans = [sdcore.Channel(r[0], r[1] or "", sdcore.LIVE, None, r[2] or None, r[3], r[4] or None, r[5], archive=r[6] or 0)
                     for r in rows]
            by_cat: Dict[str, List[sdcore.Channel]] = {}
            for ch in chans:
                by_cat.setdefault(ch.category_name or "Ohne Kategorie", []).append(ch)
            entry = {"stamp": stamp, "time": time.time(), "from_db": from_db, "chans": chans,
                     "catalog": sdcore.Catalog(chans), "by_id": dict((ch.stream_id, ch) for ch in chans),
                     "by_cat": by_cat, "sorted": set(), "urls": {}}
            _cache[sid] = entry
            return entry
    finally:
        c.close()


def channel_json(ch, groups=None, fav_id=None) -> dict:
    d = {"i": ch.stream_id, "n": ch.name, "l": ch.logo or "", "c": ch.category_name or ""}
    if groups:
        d["g"] = groups
    if fav_id:
        d["f"] = fav_id
    if ch.archive:
        d["a"] = ch.archive                              # vergangene Sendungen: so viele Tage zurück
    return d


# ------------------------------------------------------------------ Favoriten (gleiches Format wie die Apps)

def favorites_from_app(data):
    """App-Format -> (Gruppen-Reihenfolge, [(Favorit, Roh-Eintrag)]) – nur Live-Sender."""
    out = []
    for d in (data or {}).get("favorites") or []:
        if not isinstance(d, dict) or (d.get("kind") or "LIVE") != "LIVE":
            continue
        label = d.get("label") or ""
        anchor, slot, quality = d.get("anchorKey") or "", d.get("slotKey"), d.get("quality") or "UNKNOWN"
        if not anchor:
            n = sdcore.normalize(label)
            anchor, slot = n.key, slot or n.slot_key
            if quality == "UNKNOWN":
                quality = n.quality
        out.append((sdcore.Favorite(
            id=d.get("id"), kind="LIVE", label=label, anchor_key=anchor, slot_key=slot, epg_id=d.get("epgId"),
            category_key=d.get("categoryKey"), quality=quality, last_stream_id=d.get("lastStreamId"),
            position=d.get("position") or 0, group=d.get("group") or "Favoriten", preset_id=d.get("presetId")), d))
    order = [g for g in ((data or {}).get("groups") or []) if any(f.group == g for f, _ in out)]
    order += sorted(set(f.group for f, _ in out) - set(order))
    return order, out


def _load_favorites(c, user_id: int):
    r = c.execute("SELECT version, data FROM user_data WHERE user_id = ? AND name = 'favorites'", (user_id,)).fetchone()
    if r is None:
        return 0, {"version": 1, "groups": [], "favorites": [], "smartLists": []}
    data = json.loads(r["data"]) if r["data"] else {}
    if not isinstance(data, dict):
        data = {}
    for k, v in (("version", 1), ("groups", []), ("favorites", []), ("smartLists", [])):
        data.setdefault(k, v)
    return r["version"], data


def _save_favorites(c, user_id: int, version: int, data: dict) -> int:
    nv = version + 1
    c.execute("INSERT INTO user_data (user_id, name, version, data, device, updated_at) VALUES (?, 'favorites', ?, ?, ?, ?) "
              "ON CONFLICT(user_id, name) DO UPDATE SET version=excluded.version, data=excluded.data, "
              "device=excluded.device, updated_at=excluded.updated_at",
              (user_id, nv, json.dumps(data, ensure_ascii=False, separators=(",", ":")), "Fernseher (Browser)", db.now()))
    return nv


def resolved_groups(cat: dict, data: dict, show_adult: bool = False):
    """-> [(Gruppe, [(Sender, Favoriten-ID)])] und {stream_id: [Gruppen]}"""
    order, favs = favorites_from_app(data)
    # Ausgeblendete Gruppen nie, Erwachsenen-Gruppen nur nach Freischaltung (Jugendschutz, wie in den Apps)
    order = sdcore.visible_groups(data, order, show_adult)
    custom = sdcore.custom_groups(data)
    groups, favmap = [], {}
    for g in order:
        items, seen = [], set()
        for f, _raw in sdcore.ordered_in_group(favs, g, custom, key=lambda x: x[0]):
            ch, _, _ = sdcore.resolve(f, cat["catalog"])
            if ch is not None and ch.stream_id not in seen:
                seen.add(ch.stream_id)
                items.append((ch, f.id))
                if g not in favmap.setdefault(ch.stream_id, []):
                    favmap[ch.stream_id].append(g)
        groups.append((g, items))
    return groups, favmap


# ------------------------------------------------------------------ signierte Stream-Adressen

def _secret() -> bytes:
    with db.tx() as c:
        r = c.execute("SELECT value FROM settings WHERE key = 'tv_secret'").fetchone()
        if r:
            return bytes.fromhex(r[0])
        s = secrets.token_hex(32)
        c.execute("INSERT INTO settings (key, value) VALUES ('tv_secret', ?)", (s,))
        return bytes.fromhex(s)


def sign(user_id: int, source: str, stream: str, expires: int) -> str:
    msg = ("%d|%s|%s|%d" % (user_id, source, stream, expires)).encode("utf-8")
    return hmac.new(_secret(), msg, hashlib.sha256).hexdigest()[:40]


def play_path(user_id: int, source: str, stream: str, now: Optional[int] = None) -> str:
    exp = int(now or time.time()) + PLAY_HOURS * 3600
    q = urllib.parse.urlencode({"u": user_id, "e": exp, "g": sign(user_id, source, stream, exp)})
    return "/tv/play/%s/%s.ts?%s" % (urllib.parse.quote(source, safe=""), urllib.parse.quote(stream, safe=""), q)


def direct_urls(src_row, src: dict, stream: str) -> List[str]:
    """Adressen beim Anbieter, die der Fernseher selbst abspielt: HLS zuerst (TV-Browser können das ohne Hilfe), dann TS."""
    user, pw, _m3u = _creds(src)
    if src["type"] == "xtream":
        base = epg.xtream_base(src["server"])
        if not base or not user:
            return []
        stem = "%s/live/%s/%s/%s" % (base, urllib.parse.quote(user, safe=""), urllib.parse.quote(pw, safe=""),
                                     urllib.parse.quote(stream, safe=""))
        return [stem + ".m3u8", stem + ".ts"]
    url = upstream_url(src_row, src, stream)
    return [url] if url else []


def upstream_url(src_row, src: dict, stream: str) -> Optional[str]:
    user, pw, m3u = _creds(src)
    if src["type"] == "xtream":
        base = epg.xtream_base(src["server"])
        if not base or not user:
            return None
        return "%s/live/%s/%s/%s.ts" % (base, urllib.parse.quote(user, safe=""), urllib.parse.quote(pw, safe=""),
                                        urllib.parse.quote(stream, safe=""))
    cat = catalog(src_row, src)
    if m3u not in cat["urls"]:
        cat["urls"][m3u] = _m3u_urls(src_row, m3u)
    url = cat["urls"][m3u].get(stream)
    return url if net.is_web(url) else None


# ------------------------------------------------------------------ Schnittstelle

class AddIn(BaseModel):
    s: str
    ids: List[str]
    group: str


class RemoveIn(BaseModel):
    group: str
    ids: List[str]


class RelinkIn(BaseModel):
    s: str
    fav: str
    i: str


QUALITY_ORDER = {"UHD": 0, "FHD": 1, "HD": 2, "SD": 4}


def alternatives(cat: dict, anchor: str, slot: Optional[str], category: Optional[str], label: str, limit: int = 40,
                 strict: bool = False):
    """
    Andere Quellen desselben Senders (wie „Andere Quelle wählen“ in den Apps): gleicher Name, gleicher Platz
    in derselben Kategorie, gleicher Name ohne Länderkürzel, dann Suchtreffer.
    strict: ohne Suchtreffer – fürs automatische Umschalten (sonst landet man z. B. von „Sport1+“ bei „Sportsnet+“).
    """
    catalog = cat["catalog"]
    out, seen = [], set()

    def add(lst):
        for c in sorted(lst, key=lambda x: (QUALITY_ORDER.get(x.norm.quality, 3), sdcore.natural_key(x))):
            if c.stream_id not in seen:
                seen.add(c.stream_id)
                out.append(c)

    add(catalog.by_key(sdcore.LIVE, anchor))
    if slot:
        add([c for c in catalog.by_slot(sdcore.LIVE, slot) if c.category_key == category])
    toks = [t for t in (anchor or "").split(" ") if t]
    if toks:
        add(catalog.by_core(sdcore.LIVE, sdcore.core_key_of(toks, anchor)))
    if not strict:
        add(sdcore.search(catalog, anchor or label)[:limit])
    return out[:limit]


class AdultIn(BaseModel):
    visible: bool
    pin: Optional[str] = None
    # Minuten; None = dauerhaft auf diesem Gerät (bis „wieder ausblenden“ oder Abmelden)
    minutes: Optional[int] = None


ADULT_FOREVER = 4102444800          # 1. 1. 2100
_pin_fails = Throttle(limit=5, lock_seconds=300)


def adult_until(token_hash: str) -> int:
    c = db.connect()
    try:
        r = c.execute("SELECT adult_until FROM sessions WHERE token_hash = ?", (token_hash,)).fetchone()
        return int(r[0] or 0) if r else 0
    finally:
        c.close()


def adult_visible(u) -> bool:
    """Erwachsenen-Inhalte für diese Sitzung freigeschaltet? (Standard: ausgeblendet, wie in den Apps)"""
    return adult_until(u["th"]) > time.time()


def make_router(current_user: Callable, visible_sources: Callable, source_json: Callable,
                is_home: Callable[[Request], bool] = lambda req: False) -> APIRouter:
    """is_home(request): darf der Server den Stream für dieses Gerät durchreichen (Heimnetz bzw. Einstellung
    „auch von außen“ in der Verwaltung)?"""
    r = APIRouter()

    def source_of(c, user_id: int, sid: str):
        for row in visible_sources(c, user_id):
            if row["id"] == sid:
                return row, source_json(row, user_id)
        raise HTTPException(404, "Anbieter nicht gefunden")

    def cat_for(user_id: int, sid: str) -> dict:
        c = db.connect()
        try:
            row, src = source_of(c, user_id, sid)
        finally:
            c.close()
        try:
            return catalog(row, src)
        except HTTPException:
            raise
        except ValueError:                             # Hinweisseite, abgerissene Antwort …
            raise HTTPException(502, "Der Anbieter schickt gerade keine gültige Senderliste – bitte später nochmal versuchen")
        except Exception as e:
            raise HTTPException(502, "Senderliste vom Anbieter nicht erreichbar: %s" % e)

    def favmap_for(u, cat: dict):
        """Favoriten auflösen kostet bei großen Listen ~2 s (Ähnlichkeitssuche) – je Katalog-Stand, Favoriten-Version
        und Jugendschutz-Zustand nur einmal (vorher bei jedem Gruppen- und Kategorie-Wechsel in /tv)."""
        c = db.connect()
        try:
            v, data = _load_favorites(c, u["id"])
        finally:
            c.close()
        show = adult_visible(u)
        memo = cat.setdefault("resolved", {})
        key = (u["id"], v, show)
        hit = memo.get(key)
        if hit is None:
            if len(memo) > 50:
                memo.clear()
            hit = memo[key] = resolved_groups(cat, data, show)
        return hit

    def adult_state(u) -> dict:
        c = db.connect()
        try:
            _v, data = _load_favorites(c, u["id"])
        finally:
            c.close()
        until = adult_until(u["th"])
        vis = until > time.time()
        return {"visible": vis, "until": until if vis and until < ADULT_FOREVER else None, "pin": bool(data.get("parentalPin"))}

    @r.get("/api/v1/tv/adult")
    def tv_adult(u=Depends(current_user)):
        """Jugendschutz auf diesem Gerät: Erwachsenen-Kategorien sichtbar? PIN gesetzt (in den Apps)?"""
        return adult_state(u)

    @r.post("/api/v1/tv/adult")
    def tv_adult_set(body: AdultIn, u=Depends(current_user)):
        """Erwachsenen-Inhalte zeigen (mit der Jugendschutz-PIN aus den Apps, falls gesetzt) oder wieder ausblenden."""
        until = 0
        if body.visible:
            c = db.connect()
            try:
                _v, data = _load_favorites(c, u["id"])
            finally:
                c.close()
            stored = data.get("parentalPin")
            key = "pin:%d" % u["id"]
            if stored:
                if _pin_fails.blocked(key):
                    raise HTTPException(429, "Zu viele falsche Versuche – in 5 Minuten nochmal")
                if not sdcore.pin_matches(stored, body.pin or ""):
                    _pin_fails.fail(key)
                    raise HTTPException(403, "Falsche PIN")
                _pin_fails.reset(key)
            until = ADULT_FOREVER if body.minutes is None else int(time.time()) + max(1, min(body.minutes, 7 * 24 * 60)) * 60
        with db.tx() as c:
            c.execute("UPDATE sessions SET adult_until = ? WHERE token_hash = ?", (until, u["th"]))
        return adult_state(u)

    @r.get("/api/v1/tv/account")
    def tv_account(u=Depends(current_user)):
        """Kleinkram fürs Konto-Menü: Link zur Verwaltung nur für den Benutzer, bei dem der Admin das eingeschaltet hat."""
        return {"adminLink": bool(u["admin_link"]) if "admin_link" in u.keys() else False}

    @r.get("/api/v1/tv/sources")
    def tv_sources(u=Depends(current_user)):
        c = db.connect()
        try:
            return [{"id": s["id"], "name": s["name"]} for s in visible_sources(c, u["id"])]
        finally:
            c.close()

    @r.get("/api/v1/tv/home")
    def tv_home(s: str, u=Depends(current_user)):
        """Favoriten-Gruppen mit den aufgelösten Sendern dieses Anbieters."""
        cat = cat_for(u["id"], s)
        groups, favmap = favmap_for(u, cat)
        return {"groups": [{"name": g, "items": [channel_json(ch, favmap.get(ch.stream_id), fid) for ch, fid in items]}
                           for g, items in groups], "channels": len(cat["chans"])}

    @r.get("/api/v1/tv/categories")
    def tv_categories(s: str, u=Depends(current_user)):
        cat = cat_for(u["id"], s)
        adult = adult_visible(u)
        return [{"n": name, "k": len(lst)} for name, lst in cat["by_cat"].items() if adult or not sdcore.is_adult(name)]

    @r.get("/api/v1/tv/category")
    def tv_category(s: str, c: str, u=Depends(current_user)):
        cat = cat_for(u["id"], s)
        if sdcore.is_adult(c) and not adult_visible(u):
            raise HTTPException(403, "Erwachsenen-Inhalte sind ausgeblendet – unter Konto mit der PIN freischalten")
        lst = cat["by_cat"].get(c, [])
        if c not in cat["sorted"]:
            lst.sort(key=sdcore.natural_key)
            cat["sorted"].add(c)
        _groups, favmap = favmap_for(u, cat)
        return [channel_json(ch, favmap.get(ch.stream_id)) for ch in lst]

    @r.get("/api/v1/tv/search")
    def tv_search(s: str, q: str, limit: int = 300, u=Depends(current_user)):
        cat = cat_for(u["id"], s)
        _groups, favmap = favmap_for(u, cat)
        hits = sdcore.search(cat["catalog"], q)
        if not adult_visible(u):
            hits = [ch for ch in hits if not sdcore.is_adult(ch.category_name)]
        return [channel_json(ch, favmap.get(ch.stream_id)) for ch in hits[:max(1, min(limit, 1000))]]

    @r.post("/api/v1/tv/favorites/add")
    def tv_add(body: AddIn, u=Depends(current_user)):
        group = (body.group or "").strip()[:60]
        if not group:
            raise HTTPException(400, "Gruppe fehlt")
        cat = cat_for(u["id"], body.s)
        chans = [cat["by_id"][i] for i in body.ids if i in cat["by_id"]]
        added = existed = 0
        with db.tx() as c:
            version, data = _load_favorites(c, u["id"])
            favs = data["favorites"]
            same = [f for f in favs if isinstance(f, dict) and f.get("group") == group and (f.get("kind") or "LIVE") == "LIVE"]
            keys = set(f.get("anchorKey") or sdcore.normalize(f.get("label") or "").key for f in same)
            pos = max([f.get("position") or 0 for f in same] + [-1]) + 1
            for ch in chans:
                if ch.norm.key in keys:
                    existed += 1
                    continue
                keys.add(ch.norm.key)
                favs.append({"id": str(uuid.uuid4()), "kind": "LIVE", "label": ch.name, "anchorKey": ch.norm.key,
                             "slotKey": ch.norm.slot_key, "epgId": ch.epg_id or None, "categoryKey": ch.category_key,
                             "quality": ch.norm.quality, "lastStreamId": ch.stream_id, "position": pos, "group": group,
                             "presetId": None, "lastSource": body.s})
                pos += 1
                added += 1
            if added:
                if group not in data["groups"]:
                    data["groups"].append(group)
                _save_favorites(c, u["id"], version, data)
        return {"added": added, "existed": existed}

    @r.post("/api/v1/tv/favorites/remove")
    def tv_remove(body: RemoveIn, u=Depends(current_user)):
        ids = set(body.ids)
        with db.tx() as c:
            version, data = _load_favorites(c, u["id"])
            keep = [f for f in data["favorites"] if not (isinstance(f, dict) and f.get("group") == body.group and f.get("id") in ids)]
            removed = len(data["favorites"]) - len(keep)
            if removed:
                data["favorites"] = keep
                _save_favorites(c, u["id"], version, data)
        return {"removed": removed}

    @r.get("/api/v1/tv/alternatives")
    def tv_alternatives(s: str, i: str = "", f: str = "", auto: int = 0, u=Depends(current_user)):
        """Andere Quellen für einen Sender bzw. Favoriten (f = Favoriten-ID) – die aktuelle ist markiert."""
        cat = cat_for(u["id"], s)
        fav = None
        if f:
            c = db.connect()
            try:
                _v, data = _load_favorites(c, u["id"])
            finally:
                c.close()
            fav = next((x for x, _raw in favorites_from_app(data)[1] if x.id == f), None)
        ch = cat["by_id"].get(i)
        if fav is None and ch is None:
            raise HTTPException(404, "Sender nicht gefunden")
        if fav is not None:
            cur = sdcore.resolve(fav, cat["catalog"])[0]
            alts = alternatives(cat, fav.anchor_key, sdcore.fav_slot(fav), fav.category_key, fav.label, strict=bool(auto))
        else:
            cur = ch
            alts = alternatives(cat, ch.norm.key, ch.norm.slot_key, ch.category_key, ch.name, strict=bool(auto))
        if not adult_visible(u):
            alts = [a for a in alts if not sdcore.is_adult(a.category_name)]
        cur_id = cur.stream_id if cur is not None else i
        return [dict(channel_json(a), q=a.norm.quality, cur=a.stream_id == cur_id) for a in alts]

    @r.post("/api/v1/tv/favorites/relink")
    def tv_relink(body: RelinkIn, u=Depends(current_user)):
        """Favorit auf eine andere Quelle umstellen – wie „Andere Quelle wählen“ in den Apps (gilt für alle Geräte)."""
        cat = cat_for(u["id"], body.s)
        ch = cat["by_id"].get(body.i)
        if ch is None:
            raise HTTPException(404, "Sender nicht gefunden")
        with db.tx() as c:
            version, data = _load_favorites(c, u["id"])
            d = next((x for x in data["favorites"] if isinstance(x, dict) and x.get("id") == body.fav), None)
            if d is None:
                raise HTTPException(404, "Favorit nicht gefunden – Liste neu laden")
            anchor = d.get("anchorKey") or sdcore.normalize(d.get("label") or "").key
            d.update(lastStreamId=ch.stream_id, lastSource=body.s, quality=ch.norm.quality)
            if ch.norm.key != anchor:            # anderer Name: Anker mitnehmen, sonst landet die Zuordnung wieder beim alten
                d.update(anchorKey=ch.norm.key, slotKey=ch.norm.slot_key, categoryKey=ch.category_key,
                         epgId=ch.epg_id or d.get("epgId"))
            _save_favorites(c, u["id"], version, data)
        return {"item": channel_json(ch)}

    @r.get("/api/v1/tv/playurl")
    def tv_playurl(request: Request, s: str, i: str, u=Depends(current_user)):
        """Wie spielt der Fernseher den Sender ab: direkt beim Anbieter; durchreichen nur im eigenen Heimnetz."""
        c = db.connect()
        try:
            row, src = source_of(c, u["id"], s)
        finally:
            c.close()
        try:
            direct = direct_urls(row, src, i)
        except Exception:
            direct = []
        proxy = play_path(u["id"], s, i) if is_home(request) else None
        return {"direct": direct, "proxy": proxy, "audioFix": bool(proxy and ffmpeg_path())}

    @r.get("/tv/play/{source}/{stream}.ts", include_in_schema=False)
    def tv_play(request: Request, source: str, stream: str, u: int, e: int, g: str, a: str = ""):
        if not is_home(request):
            raise HTTPException(403, "Durchreichen ist in der Verwaltung auf das Heimnetz beschränkt – von außen spielt der Fernseher direkt beim Anbieter")
        if e < time.time() or not hmac.compare_digest(sign(u, source, stream, e), g):
            raise HTTPException(403, "Adresse abgelaufen – Sender neu wählen")
        c = db.connect()
        try:
            row = c.execute("SELECT * FROM users WHERE id = ?", (u,)).fetchone()
            if row is None or row["disabled"]:
                raise HTTPException(403, "Konto gesperrt")
            src_row, src = source_of(c, u, source)
        finally:
            c.close()
        url = upstream_url(src_row, src, stream)
        if not url:
            raise HTTPException(404, "Sender nicht gefunden")
        if a == "aac":
            return _audio_fixed(url)
        try:
            resp = urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": UPSTREAM_UA}), timeout=15)
        except Exception as ex:
            code = getattr(ex, "code", None)
            raise HTTPException(502, "Anbieter liefert den Sender nicht%s" % ((" (%s)" % code) if code else ""))

        async def body():
            # asynchron: verlässt der Fernseher den Sender, endet das hier sofort (nicht erst beim nächsten Datenpaket)
            try:
                while True:
                    chunk = await run_in_threadpool(resp.read1 if hasattr(resp, "read1") else resp.read, 64 * 1024)
                    if not chunk:
                        break
                    yield chunk
            finally:
                close_upstream(resp)

        return LiveResponse(body(), media_type="video/mp2t", headers={"Cache-Control": "no-store"})

    def _audio_fixed(url: str):
        """Durchreichen mit umgewandeltem Ton (AC-3/E-AC-3 spielt kein Browser): ffmpeg, Bild bleibt unverändert."""
        ff = ffmpeg_path()
        if not ff:
            raise HTTPException(501, "Ton umwandeln geht hier nicht (ffmpeg fehlt am Server)")
        proc = subprocess.Popen(audio_fix_cmd(ff, url), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        guard = threading.Timer(20, proc.kill)            # Anbieter antwortet nicht: nicht ewig warten
        guard.start()
        try:
            first = proc.stdout.read1(64 * 1024)
        finally:
            guard.cancel()
        if not first:
            proc.kill()
            err = (proc.stderr.read() or b"").decode("utf-8", "replace").strip().splitlines()
            raise HTTPException(502, "Anbieter liefert den Sender nicht" + ((" (%s)" % err[-1][:120]) if err else ""))

        async def body():
            try:
                yield first
                while True:
                    chunk = await run_in_threadpool(proc.stdout.read1, 64 * 1024)
                    if not chunk:
                        break
                    yield chunk
            finally:
                proc.kill()                               # Verbindung zum Anbieter sofort freigeben
                try:
                    await run_in_threadpool(proc.wait, 5)
                except Exception:
                    pass

        return LiveResponse(body(), media_type="video/mp2t", headers={"Cache-Control": "no-store"})

    return r
