"""
Fernseher-Seite (/tv): Schnittstellen für Filme, Serien und vergangene Sendungen. Listen, Regeln und Adressen stehen in vod.py.

Abgespielt wird der Reihe nach: direkt beim Anbieter – durchgereicht über diesen Server (gleiche Datei, mit Spulen) – unterwegs von
ffmpeg umgepackt, wenn der Browser das Format oder den Ton nicht kann. Die Adressen zum Durchreichen sind signiert und laufen ab.
"""
from __future__ import annotations

import asyncio
import hashlib
import hmac
import logging
import re
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from typing import Callable, Dict, List, Optional

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import Response
from pydantic import BaseModel
from starlette.concurrency import run_in_threadpool

from . import db, epg, net, picons, sdcore, tv, vod

log = logging.getLogger("streamdock.tv")

FAV = "*fav"
PAST = "past"
FAV_KIND = {vod.MOVIE: "MOVIE", vod.SERIES: "SERIES"}


class PositionIn(BaseModel):
    s: str
    k: str                              # movie, series (Folge) oder past
    i: str
    p: int
    d: int = 0
    parent: Optional[str] = None        # Serie, zu der die Folge gehört
    last: bool = False                  # letzte Folge
    start: Optional[int] = None         # Beginn der vergangenen Sendung


class UnseenIn(BaseModel):
    s: str
    k: str
    i: str


class FavoriteIn(BaseModel):
    s: str
    k: str
    i: str
    group: Optional[str] = None         # None = aus allen Gruppen entfernen


def position_key(s: str, k: str, i: str, start: Optional[int] = None) -> str:
    """Kennung des Stands – dieselbe wie in den Apps (AppViewModel.resumeKey, episodeKey, pastKey)."""
    if k == PAST:
        return "a|%s|%s|%d" % (s, i, start or 0)
    return "%s|%s|%s" % ("m" if k == vod.MOVIE else "e", s, i)


# ------------------------------------------------------------------ Favoriten (dasselbe Dokument wie bei den Sendern)

def _favorites(data: dict, kind: str, adult: bool) -> List[dict]:
    favs = [f for f in data.get("favorites") or [] if isinstance(f, dict) and f.get("kind") == FAV_KIND[kind]]
    groups = set(sdcore.visible_groups(data, sorted({str(f.get("group") or "Favoriten") for f in favs}), adult))
    return [f for f in favs if str(f.get("group") or "Favoriten") in groups]


def favorite_items(data: dict, kind: str, sid: str, path: str, adult: bool) -> List[dict]:
    """Gemerkte Filme bzw. Serien, die es bei diesem Anbieter gibt: über ihre Nummer, sonst über den Titel."""
    favs = _favorites(data, kind, adult)
    here = {str(f.get("lastStreamId")): f for f in favs if f.get("lastSource") == sid and f.get("lastStreamId")}
    found = {x["i"]: x for x in vod.by_ids(path, list(here), adult)}
    rest = [str(f.get("label") or "") for f in favs if str(f.get("lastStreamId")) not in found or f.get("lastSource") != sid]
    for x in vod.by_names(path, rest, adult).values():
        found.setdefault(x["i"], x)
    return sorted(found.values(), key=lambda x: sdcore.label_key(x["n"]))


def _is_favorite(f: dict, sid: str, iid: str, key: str) -> bool:
    return f.get("lastSource") == sid and str(f.get("lastStreamId")) == iid or f.get("anchorKey") == key


# ------------------------------------------------------------------ Beim Anbieter öffnen

_open_now: Dict[str, list] = {}
_open_guard = threading.Lock()


def _enter(who: str, close: Callable[[], None]) -> None:
    with _open_guard:
        _open_now.setdefault(who, []).append(close)


def _leave(who: str, close: Callable[[], None]) -> None:
    with _open_guard:
        lst = _open_now.get(who) or []
        if close in lst:
            lst.remove(close)
        if not lst:
            _open_now.pop(who, None)


def _close_others(who: str) -> bool:
    """Frühere Verbindungen derselben Wiedergabe trennen -> gab es welche?"""
    with _open_guard:
        lst = _open_now.pop(who, [])
    for close in lst:
        close()
    return bool(lst)


def open_url(url: str, headers: Dict[str, str], who: str):
    """Beim Anbieter öffnen. Viele erlauben nur eine Verbindung je Zugang, und beim Spulen fragt der Browser oft neu, bevor er die
    alte Verbindung schließt: Lehnt der Anbieter ab, wird die zuerst getrennt und dann noch einmal gefragt."""
    dropped = False
    for attempt in range(4):
        try:
            return urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=20)
        except urllib.error.HTTPError as ex:
            dropped = _close_others(who) or dropped
            if ex.code == 416 or not dropped or attempt == 3:
                raise
        time.sleep(0.5 * (attempt + 1))


def picture_type(data: bytes) -> Optional[str]:
    for magic, mime in ((b"\xff\xd8\xff", "image/jpeg"), (b"\x89PNG", "image/png"), (b"GIF8", "image/gif")):
        if data.startswith(magic):
            return mime
    return "image/webp" if data[:4] == b"RIFF" and data[8:12] == b"WEBP" else None


def make_router(current_user: Callable, visible_sources: Callable, source_json: Callable,
                relay_ok: Callable[[Request], bool] = lambda req: False) -> APIRouter:
    """relay_ok(request): darf der Server für dieses Gerät durchreichen? (wie in tv.make_router)"""
    r = APIRouter()
    pictures = asyncio.Semaphore(8)

    def source_of(user_id: int, sid: str):
        c = db.connect()
        try:
            for row in visible_sources(c, user_id):
                if row["id"] == sid:
                    return row, source_json(row, user_id)
        finally:
            c.close()
        raise HTTPException(404, "Anbieter nicht gefunden")

    def listing(u, sid: str, kind: str):
        """-> (Datei mit der Liste, Anbieter); Datei None = wird gerade zum ersten Mal geladen"""
        if kind not in vod.KINDS:
            raise HTTPException(400, "Unbekannte Art")
        _row, src = source_of(u["id"], sid)
        try:
            return vod.ensure(sid, src, kind), src
        except IOError as e:
            raise HTTPException(502, str(e))

    def ready(u, sid: str, kind: str):
        path, src = listing(u, sid, kind)
        if path is None:
            raise HTTPException(503, "Die Liste wird gerade geladen – bitte gleich nochmal")
        return path, src

    def state_of(u):
        """-> (Stände, Favoriten-Dokument)"""
        c = db.connect()
        try:
            return vod.positions(c, u["id"]), tv._load_favorites(c, u["id"])[1]
        finally:
            c.close()

    def picture_url(url: str) -> str:
        return "/tv/bild?" + urllib.parse.urlencode({"u": url, "g": _sign_picture(url)})

    def dress(items: List[dict], sid: str, kind: str, known: dict, data: dict, adult: bool, relay_pictures: bool) -> List[dict]:
        """Was die Seite zu jedem Bild zeigt: Fortschritt, Haken, Stern."""
        marked = {str(f.get("lastStreamId")) for f in _favorites(data, kind, adult) if f.get("lastSource") == sid}
        for x in items:
            if x["i"] in marked:
                x["f"] = 1
            e = known.get(position_key(sid, vod.MOVIE, x["i"])) if kind == vod.MOVIE else None
            if e:
                x["p"], x["d"], x["done"] = vod._number(e.get("p")), vod._number(e.get("d")), vod.done(e)
            if relay_pictures and x["l"].lower().startswith("http:"):
                x["l"] = picture_url(x["l"])
        return items

    @r.get("/api/v1/tv/vod/categories")
    def vod_categories(s: str, k: str, u=Depends(current_user)):
        """Kategorien der Filme (k=movie) bzw. Serien (k=series); {"loading": true} = die Liste wird gerade geholt, gleich nochmal fragen."""
        path, _src = listing(u, s, k)
        if path is None:
            return {"loading": True}
        adult = tv.adult_visible(u)
        known, data = state_of(u)
        head = []
        again = vod.by_ids(path, vod.again(known, s, k), adult)
        if again:
            head.append({"i": vod.AGAIN, "n": "Weiterschauen", "k": len(again)})
        favs = favorite_items(data, k, s, path, adult)
        if favs:
            head.append({"i": FAV, "n": "Favoriten", "k": len(favs)})
        return {"cats": head + vod.categories(path, adult)}

    @r.get("/api/v1/tv/vod/items")
    def vod_items(request: Request, s: str, k: str, c: str, o: int = 0, n: int = 100, img: int = 0, u=Depends(current_user)):
        """Filme bzw. Serien einer Kategorie, n Stück ab o. img=1: http-Bilder über diesen Server (die Seite läuft über https)."""
        path, _src = ready(u, s, k)
        adult = tv.adult_visible(u)
        known, data = state_of(u)
        o, n = max(0, min(o, 1 << 30)), max(1, min(n, 300))
        if c == vod.AGAIN or c == FAV:
            lst = vod.by_ids(path, vod.again(known, s, k), adult) if c == vod.AGAIN else favorite_items(data, k, s, path, adult)
            page = {"total": len(lst), "items": lst[o:o + n]}
        else:
            page = vod.page(path, c, o, n, adult)
        dress(page["items"], s, k, known, data, adult, bool(img) and relay_ok(request))
        return page

    @r.get("/api/v1/tv/vod/search")
    def vod_search(request: Request, s: str, k: str, q: str, img: int = 0, u=Depends(current_user)):
        path, _src = ready(u, s, k)
        adult = tv.adult_visible(u)
        known, data = state_of(u)
        items = dress(vod.search(path, q[:200], adult), s, k, known, data, adult, bool(img) and relay_ok(request))
        return {"total": len(items), "items": items}

    @r.get("/api/v1/tv/vod/info")
    def vod_info(request: Request, s: str, k: str, i: str, img: int = 0, u=Depends(current_user)):
        """Handlung, Jahr, Dauer …, bei Serien auch die Folgen und mit welcher es weitergeht."""
        path, src = ready(u, s, k)
        adult = tv.adult_visible(u)
        hit = vod.by_ids(path, [i], adult)
        if not hit:
            raise HTTPException(404, "Gibt es beim Anbieter nicht mehr")
        known, data = state_of(u)
        relay_pictures = bool(img) and relay_ok(request)
        item = dress(hit, s, k, known, data, adult, relay_pictures)[0]
        try:
            more = vod.facts({}) if src["type"] != "xtream" else vod.movie_info(src, i) if k == vod.MOVIE else vod.series_info(src, i)
        except Exception as e:
            log.info("Angaben zu %s/%s: %s", k, i, e)
            if k == vod.SERIES:
                code = getattr(e, "code", None)
                raise HTTPException(502, "Der Anbieter liefert die Folgen gerade nicht%s – bitte später nochmal" % ((" (HTTP %s)" % code) if code else ""))
            more = vod.facts({})                                      # der Film lässt sich auch ohne Angaben ansehen
        if not item["l"] and more["cover"]:
            item["l"] = picture_url(more["cover"]) if relay_pictures and more["cover"].lower().startswith("http:") else more["cover"]
        key = sdcore.normalize(item["n"]).key
        out = dict(more, item=item, groups=sorted({str(f.get("group") or "Favoriten") for f in _favorites(data, k, adult) if _is_favorite(f, s, i, key)}))
        if k == vod.SERIES:
            best = None
            for n, ep in enumerate(out["episodes"]):
                e = known.get(position_key(s, k, ep["i"]))
                if e:
                    ep["p"], ep["d2"], ep["done"] = vod._number(e.get("p")), vod._number(e.get("d")), vod.done(e)
                    if best is None or vod._number(e.get("t")) >= best[0]:
                        best = (vod._number(e.get("t")), n)
            # Weiter geht es mit der zuletzt angesehenen Folge bzw. (ist die fertig) mit der nächsten
            n = best[1] if best else 0
            out["next"] = n + 1 if best and out["episodes"][n].get("done") and n + 1 < len(out["episodes"]) else n
            out["begun"] = best is not None
        return out

    def address(u, sid: str, kind: str, iid: str, ext: str) -> str:
        if kind not in vod.KINDS:
            raise HTTPException(400, "Unbekannte Art")
        _row, src = source_of(u["id"], sid)
        url = None
        if src["type"] == "xtream":
            if src.get("server") and src.get("username"):
                url = vod.file_url(src, kind, iid, re.sub(r"[^a-z0-9]", "", ext.lower())[:8] or "mp4")
        elif kind == vod.MOVIE:
            try:
                url = vod.url_of(vod.ensure(sid, src, kind), iid)
            except IOError:
                url = None
        if not net.is_web(url):
            raise HTTPException(404, "Gibt es beim Anbieter nicht mehr")
        return url

    def film_path(user_id: int, sid: str, kind: str, name: str, a: int = 0, m: int = 0) -> str:
        exp = int(time.time()) + tv.PLAY_HOURS * 3600
        q = {"u": user_id, "e": exp, "g": tv.sign(user_id, sid, "%s/%s/%d/%d" % (kind, name, a, m), exp)}
        if kind == PAST:
            q.update(a=a, m=m)
        return "/tv/film/%s/%s/%s?%s" % (urllib.parse.quote(sid, safe=""), kind, urllib.parse.quote(name, safe=""), urllib.parse.urlencode(q))

    @r.get("/api/v1/tv/vod/playurl")
    def vod_playurl(request: Request, s: str, k: str, i: str, x: str = "mp4", u=Depends(current_user)):
        """Wege zum Film: direkt beim Anbieter, durchgereicht, umgepackt."""
        ext = re.sub(r"[^a-z0-9]", "", x.lower())[:8] or "mp4"
        url, relay = address(u, s, k, i, ext), relay_ok(request)
        return {"direct": [url], "proxy": film_path(u["id"], s, k, "%s.%s" % (i, ext)) if relay else None, "repack": bool(relay and tv.ffmpeg_path())}

    @r.get("/api/v1/tv/vod/probe")
    def vod_probe(s: str, k: str, i: str, x: str = "mp4", u=Depends(current_user)):
        """Länge und Formate einer Datei – fragt die Seite nur, wenn der Browser sie nicht abspielt."""
        got = vod.probe(address(u, s, k, i, x), tv.UPSTREAM_UA)
        return dict({"seconds": 0, "video": "", "audio": ""}, **got, ok=bool(got))

    @r.post("/api/v1/tv/vod/position")
    def vod_position(body: PositionIn, u=Depends(current_user)):
        if body.k not in (vod.MOVIE, vod.SERIES, PAST) or body.p < 0 or len(body.i) > 200:
            raise HTTPException(400, "Unbekannte Stelle")
        source_of(u["id"], body.s)
        parent = "%s|%s" % (body.s, body.parent[:80]) if body.k == vod.SERIES and body.parent else None
        with db.tx() as c:
            saved = vod.note(c, u["id"], position_key(body.s, body.k, body.i, body.start), min(body.p, 1 << 31), min(max(body.d, 0), 1 << 31), parent, body.last)
        return {"saved": saved}

    @r.post("/api/v1/tv/vod/unseen")
    def vod_unseen(body: UnseenIn, u=Depends(current_user)):
        """Als nicht angesehen markieren: einen Film oder alle Folgen einer Serie."""
        source_of(u["id"], body.s)
        with db.tx() as c:
            vod.forget_position(c, u["id"], position_key(body.s, vod.MOVIE, body.i) if body.k == vod.MOVIE else "%s|%s" % (body.s, body.i))
        return {"ok": True}

    @r.post("/api/v1/tv/vod/favorite")
    def vod_favorite(body: FavoriteIn, u=Depends(current_user)):
        path, _src = ready(u, body.s, body.k)
        hit = vod.by_ids(path, [body.i], tv.adult_visible(u))
        if not hit:
            raise HTTPException(404, "Gibt es beim Anbieter nicht mehr")
        x, n = hit[0], sdcore.normalize(hit[0]["n"])
        group = (body.group or "").strip()[:60]
        with db.tx() as c:
            version, data = tv._load_favorites(c, u["id"])
            mine = [f for f in data["favorites"] if isinstance(f, dict) and f.get("kind") == FAV_KIND[body.k] and _is_favorite(f, body.s, body.i, n.key)]
            if body.group is None:
                data["favorites"] = [f for f in data["favorites"] if f not in mine]
            elif not group:
                raise HTTPException(400, "Gruppe fehlt")
            elif not any(f.get("group") == group for f in mine):
                pos = max([f.get("position") or 0 for f in data["favorites"] if isinstance(f, dict) and f.get("group") == group] + [-1]) + 1
                data["favorites"].append({"id": str(uuid.uuid4()), "kind": FAV_KIND[body.k], "label": x["n"], "anchorKey": n.key, "slotKey": n.slot_key,
                                          "epgId": None, "categoryKey": sdcore.category_key(x.get("c")), "quality": n.quality, "lastStreamId": body.i,
                                          "position": pos, "group": group, "presetId": None, "lastSource": body.s})
                if group not in data["groups"]:
                    data["groups"].append(group)
            else:
                return {"groups": sorted({f["group"] for f in mine})}
            tv._save_favorites(c, u["id"], version, data)
            return {"groups": sorted({f["group"] for f in data["favorites"] if isinstance(f, dict) and f.get("kind") == FAV_KIND[body.k]
                                      and _is_favorite(f, body.s, body.i, n.key)})}

    # -------------------------------------------------------------- Vergangene Sendungen

    def past_channel(u, sid: str, iid: str):
        row, src = source_of(u["id"], sid)
        try:
            ch = tv.catalog(row, src)["by_id"].get(iid)
        except Exception as e:
            raise HTTPException(502, "Senderliste vom Anbieter nicht erreichbar: %s" % e)
        if ch is None or sdcore.is_adult(ch.category_name) and not tv.adult_visible(u):
            raise HTTPException(404, "Sender nicht gefunden")
        if not ch.archive or src["type"] != "xtream":
            raise HTTPException(404, "Von diesem Sender speichert der Anbieter nichts")
        return ch, src

    @r.get("/api/v1/tv/past")
    def past(s: str, i: str, u=Depends(current_user)):
        """Was der Anbieter von diesem Sender gespeichert hat, neueste Sendung zuerst: [Beginn, Ende, Titel, Text, gesehen bis, Länge, fertig]"""
        ch, src = past_channel(u, s, i)
        try:
            shows = vod.past(src, s, i, ch.archive)
        except Exception as e:
            log.info("Archiv %s/%s: %s", s, i, e)
            code = getattr(e, "code", None)
            raise HTTPException(502, "Der Anbieter liefert die Liste gerade nicht%s" % ((" (HTTP %s)" % code) if code else ""))
        known, _data = state_of(u)
        out = []
        for a, b, title, text in shows:
            e = known.get(position_key(s, PAST, i, a))
            out.append([a, b, title, text] + ([vod._number(e.get("p")), vod._number(e.get("d")), vod.done(e)] if e else []))
        return {"days": ch.archive, "shows": out}

    @r.get("/api/v1/tv/pasturl")
    def pasturl(request: Request, s: str, i: str, a: int, m: int, u=Depends(current_user)):
        """Wege zu einer gespeicherten Sendung ab der Minute a (Unix-Sekunden), m Minuten lang."""
        ch, src = past_channel(u, s, i)
        t = time.time()
        if not t - (ch.archive + 2) * 86400 <= a <= t or not 1 <= m <= 1500:
            raise HTTPException(400, "So weit zurück speichert der Anbieter nicht")
        a -= a % 60
        relay = relay_ok(request)
        return {"start": a, "direct": vod.past_urls(src, s, i, a, m), "proxy": film_path(u["id"], s, PAST, i + ".ts", a, m) if relay else None,
                "repack": bool(relay and tv.ffmpeg_path())}

    # -------------------------------------------------------------- Durchreichen und Umpacken

    @r.api_route("/tv/film/{source}/{kind}/{name}", methods=["GET", "HEAD"], include_in_schema=False)
    def film(request: Request, source: str, kind: str, name: str, u: int, e: int, g: str, a: int = 0, m: int = 0,
             f: str = "", t: int = 0, v: str = ""):
        """f = "" gleiche Datei; mp4 bzw. ts = umgepackt ab Sekunde t (v = Bildformat, falls bekannt)."""
        if not relay_ok(request):
            raise HTTPException(403, "Durchreichen ist in der Verwaltung auf das Heimnetz beschränkt")
        if e < time.time() or not hmac.compare_digest(tv.sign(u, source, "%s/%s/%d/%d" % (kind, name, a, m), e), g):
            raise HTTPException(403, "Adresse abgelaufen – nochmal öffnen")
        c = db.connect()
        try:
            row = c.execute("SELECT * FROM users WHERE id = ?", (u,)).fetchone()
        finally:
            c.close()
        if row is None or row["disabled"]:
            raise HTTPException(403, "Konto gesperrt")
        iid, _dot, ext = name.rpartition(".")
        who = "%d|%s|%s" % (u, name, g)
        if kind == PAST:
            _row, src = source_of(u, source)
            m3u8, ts, php = vod.past_urls(src, source, iid, a, m)
            urls = [ts, php, m3u8] if f else [ts, php]
        else:
            urls = [address(row, source, kind, iid, ext)]
        if f in ("mp4", "ts"):
            return repacked(request, urls, max(0, min(t, 200000)) if kind != PAST else 0, v, f == "ts", who)
        return same_file(request, urls, ext, who)

    def same_file(request: Request, urls: List[str], ext: str, who: str):
        headers = {"User-Agent": tv.UPSTREAM_UA}
        rng = (request.headers.get("range") or "").strip()
        if request.method == "HEAD":
            headers["Range"] = "bytes=0-0"
        elif re.fullmatch(r"bytes=\d*-\d*", rng):
            headers["Range"] = rng
        resp, problem = None, None
        for url in urls:
            try:
                resp = open_url(url, headers, who)
                break
            except urllib.error.HTTPError as ex:
                if ex.code == 416:
                    return Response(status_code=416, headers={k: x for k, x in (("Content-Range", ex.headers.get("Content-Range")),) if x})
                problem = problem or ex.code
            except Exception as ex:
                problem = problem or type(ex).__name__
        if resp is None:
            raise HTTPException(502, "Der Anbieter liefert das nicht%s" % ((" (HTTP %s)" % problem) if isinstance(problem, int) else ""))
        out = {"Cache-Control": "no-store"}
        partial = resp.status == 206
        size = re.search(r"/(\d+)$", resp.headers.get("Content-Range") or "")
        if partial or (resp.headers.get("Accept-Ranges") or "").lower() == "bytes":
            out["Accept-Ranges"] = "bytes"
        mime = vod.MIME.get(ext.lower(), "application/octet-stream")
        if request.method == "HEAD":
            tv.close_upstream(resp)
            length = size.group(1) if size else resp.headers.get("Content-Length") if not partial else None
            if length:
                out["Content-Length"] = length
            return Response(status_code=200, headers=out, media_type=mime)
        for h in ("Content-Length", "Content-Range"):
            if resp.headers.get(h):
                out[h] = resp.headers[h]
        close = lambda: tv.close_upstream(resp)                        # noqa: E731
        _enter(who, close)

        async def body():
            try:
                while True:
                    try:
                        chunk = await run_in_threadpool(resp.read1 if hasattr(resp, "read1") else resp.read, 256 * 1024)
                    except Exception:                                  # Anbieter abgerissen bzw. von uns getrennt
                        break
                    if not chunk:
                        break
                    yield chunk
            finally:
                _leave(who, close)
                close()

        return tv.LiveResponse(body(), status_code=206 if partial else 200, media_type=mime, headers=out)

    def repacked(request: Request, urls: List[str], at: int, video: str, ts: bool, who: str):
        ff = tv.ffmpeg_path()
        if not ff:
            raise HTTPException(501, "Umwandeln geht hier nicht (ffmpeg fehlt am Server)")
        mime = "video/mp2t" if ts else "video/mp4"
        if request.method == "HEAD":
            return Response(media_type=mime)
        rng = (request.headers.get("range") or "").strip()
        if ts and rng and rng != "bytes=0-":
            raise HTTPException(416, "Neu öffnen")                    # mitten hinein geht hier nicht
        proc, first, err = None, b"", ""
        for attempt in range(2):
            for url in urls:
                proc = subprocess.Popen(vod.repack_cmd(ff, url, tv.UPSTREAM_UA, at, video, ts), stdin=subprocess.DEVNULL,
                                        stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                guard = threading.Timer(25, proc.kill)                # Anbieter antwortet nicht: nicht ewig warten
                guard.start()
                try:
                    first = proc.stdout.read1(64 * 1024)
                finally:
                    guard.cancel()
                if first:
                    break
                proc.kill()
                err = err or ((proc.stderr.read() or b"").decode("utf-8", "replace").strip().splitlines() or [""])[-1][:160]
                proc.stdout.close(); proc.stderr.close(); proc.wait()
            if first or not _close_others(who):
                break
            time.sleep(1.0)
        if not first:
            log.info("Umpacken: %s", re.sub(r"https?://\S+", "…", err))
            raise HTTPException(502, "Der Anbieter liefert das nicht")
        # Fehlermeldungen weiter abholen, sonst bleibt ffmpeg bei vollem Puffer stehen
        threading.Thread(target=lambda: proc.stderr.read(), daemon=True).start()
        close = proc.kill
        _enter(who, close)

        async def body():
            try:
                yield first
                while True:
                    chunk = await run_in_threadpool(proc.stdout.read1, 256 * 1024)
                    if not chunk:
                        break
                    yield chunk
            finally:
                _leave(who, close)
                proc.kill()                                            # Verbindung zum Anbieter sofort freigeben
                try:
                    await run_in_threadpool(proc.wait, 5)
                except Exception:
                    pass

        return tv.LiveResponse(body(), media_type=mime, headers={"Cache-Control": "no-store"})

    # -------------------------------------------------------------- Bilder

    @r.get("/tv/bild", include_in_schema=False)
    async def picture(u: str, g: str):
        """Filmbild durchreichen: Auf einer https-Seite zeigt der Browser keine Bilder von http-Adressen."""
        if not hmac.compare_digest(_sign_picture(u), g):
            raise HTTPException(403, "Unbekanntes Bild")
        async with pictures:
            try:
                data = await run_in_threadpool(picons.fetch, u)
            except Exception:
                raise HTTPException(404, "Bild nicht erreichbar")
        mime = picture_type(data)
        if mime is None:
            raise HTTPException(404, "Kein Bild")
        return Response(data, media_type=mime, headers={"Cache-Control": "public, max-age=2592000", "X-Content-Type-Options": "nosniff"})

    return r


def _sign_picture(url: str) -> str:
    return hmac.new(tv._secret(), ("bild|" + url).encode("utf-8", "replace"), hashlib.sha256).hexdigest()[:32]
