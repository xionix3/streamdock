"""
Filme, Serien und vergangene Sendungen für den Browser des Fernsehers (/tv).

Die Listen großer Anbieter haben weit über 100 000 Einträge (mehr als 100 MB JSON). Sie werden deshalb stückweise gelesen und
landen je Anbieter in einer eigenen kleinen Datenbank neben dem Zwischenspeicher fürs Programm – nie ganz im Speicher. Geladen
wird erst, wenn jemand „Filme“ oder „Serien“ öffnet, danach höchstens einmal am Tag im Hintergrund.

Abgespielt wird wie bei den Sendern direkt beim Anbieter. Kann der Browser das nicht (https-Seite, http-Anbieter), reicht der
Server den Film durch; kann er das Format nicht (MKV, Dolby-Ton), packt ffmpeg ihn unterwegs um – das Bild bleibt unverändert.
"""
from __future__ import annotations

import base64
import binascii
import calendar
import hashlib
import html
import io
import json
import logging
import os
import re
import shutil
import sqlite3
import subprocess
import threading
import time
import urllib.parse
from typing import Dict, Iterator, List, Optional

from . import db, epg, net, sdcore

log = logging.getLogger("streamdock.vod")

MOVIE, SERIES = "movie", "series"
KINDS = {MOVIE: ("get_vod_categories", "get_vod_streams", "stream_id"), SERIES: ("get_series_categories", "get_series", "series_id")}
MAX_AGE = 24 * 3600                     # danach im Hintergrund neu laden – bis dahin gilt die bisherige Liste
RETRY = 60                              # nach einem Fehler frühestens so viele Sekunden später wieder versuchen
CHUNK = 1 << 20
MAX_ENTRY = 8 * CHUNK                   # größer ist kein einzelner Eintrag – dann ist die Antwort kaputt
NO_CAT = "Ohne Kategorie"
NEW, AGAIN = "*neu", "*weiter"          # „Neu hinzugefügt“ und „Weiterschauen“

SCHEMA = """
CREATE TABLE items (id TEXT NOT NULL, name TEXT NOT NULL, logo TEXT NOT NULL, cat TEXT NOT NULL, ext TEXT NOT NULL, url TEXT NOT NULL,
    added INTEGER NOT NULL, sort TEXT NOT NULL, words TEXT NOT NULL);
CREATE TABLE cats (id TEXT NOT NULL, name TEXT NOT NULL, pos INTEGER NOT NULL, n INTEGER NOT NULL, adult INTEGER NOT NULL);
"""

_guard = threading.Lock()
_state: Dict[str, dict] = {}            # je Datei: lädt gerade, letzter Fehler


# ------------------------------------------------------------------ Lesen

def json_rows(path: str) -> Iterator[dict]:
    """Einträge einer JSON-Liste, einer nach dem anderen – die ganze Liste ist nie im Speicher."""
    dec = json.JSONDecoder()
    with epg._open(path) as raw:
        fh = _text_of(raw)
        buf = fh.read(CHUNK).lstrip("\ufeff \r\n\t")
        if not buf.startswith("["):
            # Manche Panels schicken statt der Liste ein Objekt mit Nummern bzw. {} – das ist dann klein
            data = json.loads(buf + fh.read(4 * MAX_ENTRY))
            for row in data.values() if isinstance(data, dict) else ():
                if isinstance(row, dict):
                    yield row
            return
        pos, end = 1, False
        while True:
            while pos < len(buf) and buf[pos] in " \r\n\t,":
                pos += 1
            if pos < len(buf) and buf[pos] == "]":
                return
            try:
                if pos >= len(buf):
                    raise ValueError
                row, pos = dec.raw_decode(buf, pos)
            except ValueError:
                more = fh.read(CHUNK)
                if not more or len(buf) - pos > MAX_ENTRY:
                    raise ValueError("Die Liste des Anbieters ist unvollständig")
                buf, pos = buf[pos:] + more, 0
                continue
            except RecursionError:
                raise ValueError("Die Liste des Anbieters ist unbrauchbar")
            if isinstance(row, dict):
                yield row
            if pos > CHUNK:
                buf, pos = buf[pos:], 0


def _number(v) -> int:
    try:
        n = int(float(v)) if not isinstance(v, bool) and isinstance(v, (int, float, str)) else 0
    except (ValueError, OverflowError):
        return 0
    return n if 0 <= n < 1 << 40 else 0


def words_of(name: str) -> List[str]:
    return re.findall(r"[^\W_]+", sdcore.fold(name))


def _sort(words: List[str]) -> str:
    """Alphabetisch wie in den Apps, Zahlen nach ihrem Wert („Teil 2“ vor „Teil 10“)."""
    return " ".join(re.sub(r"\d+", lambda m: m.group().lstrip("0").zfill(9), w) for w in words)


def _items(kind: str, rows: Iterator[dict], id_key: str) -> Iterator[tuple]:
    for r in rows:
        iid = epg._text(r.get(id_key))
        if not iid:
            continue
        ext = re.sub(r"[^a-z0-9]", "", epg._text(r.get("container_extension")).lower())[:8] or "mp4"
        yield (iid[:80], epg._text(r.get("name"))[:300] or "?", epg._text(r.get("stream_icon" if kind == MOVIE else "cover"))[:600],
               epg._text(r.get("category_id")), ext, "", _number(r.get("added" if kind == MOVIE else "last_modified")))


def _text_of(raw) -> io.TextIOWrapper:
    return io.TextIOWrapper(raw if isinstance(raw, io.BufferedReader) else io.BufferedReader(raw), encoding="utf-8", errors="replace")


def _m3u_items(path: str, kind: str) -> Iterator[tuple]:
    """Filme aus einer M3U-Liste, Zeile für Zeile. Serien stehen dort nur als einzelne Folgen ohne Zusammenhang – die gibt es dann nicht.
    Nummern wie in sdcore.parse_m3u und in den Apps: Danach merken sich alle Geräte, wie weit man einen Film gesehen hat."""
    if kind != MOVIE:
        return
    info, grp, n = None, "", 0
    with epg._open(path) as raw:
        for line in _text_of(raw):
            line = line.strip()
            up = line[:10].upper()
            if up.startswith("#EXTINF"):
                info = line
            elif up.startswith("#EXTGRP:"):
                grp = line[8:].strip()
            elif line and not line.startswith("#") and info is not None:
                if "/movie/" in line:
                    attrs = {m.group(1).lower(): m.group(2) for m in sdcore._ATTR.finditer(info)}
                    title = re.sub(r'"[^"]*"', "", info).partition(",")[2].strip()
                    ext = re.search(r"\.([A-Za-z0-9]{2,5})$", line.split("?", 1)[0])
                    yield (sdcore.stream_id_from_url(line) or "m3u-%d" % n, epg._text(title or attrs.get("tvg-name"))[:300] or "?",
                           epg._text(attrs.get("tvg-logo"))[:600], epg._text(attrs.get("group-title") or grp), ext.group(1).lower() if ext else "mp4", line, 0)
                info, grp, n = None, "", n + 1


# ------------------------------------------------------------------ Laden

def _stem(sid: str) -> str:
    return "vod-%s-" % re.sub(r"[^A-Za-z0-9_]", "_", sid)


def path_of(sid: str, src: dict, kind: str) -> str:
    """In M3U-Listen stehen die Zugangsdaten in jeder Adresse: Dort hat jeder Zugang seine eigene Liste."""
    own = "" if src["type"] == "xtream" else hashlib.sha256((src.get("m3uUrl") or "").encode("utf-8", "replace")).hexdigest()[:12] + "-"
    return os.path.join(epg.cache_dir(), _stem(sid) + own + kind + ".db")


def api_url(src: dict, **params) -> str:
    q = {"username": src.get("username") or "", "password": src.get("password") or ""}
    q.update(params)
    return "%s/player_api.php?%s" % (epg.xtream_base(src["server"]), urllib.parse.urlencode(q))


def build(sid: str, src: dict, kind: str) -> int:
    """Liste holen und als Datenbank ablegen -> Zahl der Einträge. Die bisherige bleibt, bis die neue fertig ist."""
    dest = path_of(sid, src, kind)
    raw, tmp = dest + ".json", dest + ".neu"
    names: Dict[str, str] = {}
    try:
        if src["type"] == "xtream":
            cat_action, action, id_key = KINDS[kind]
            try:
                for c in epg._get_json(api_url(src, action=cat_action)) or []:
                    if isinstance(c, dict):
                        names[epg._text(c.get("category_id"))] = epg._text(c.get("category_name"))
            except Exception as e:                                    # Kategorien sind nur Beiwerk
                log.info("Kategorien %s/%s: %s", sid, kind, e)
            epg._fetch(api_url(src, action=action), raw)
            rows = _items(kind, json_rows(raw), id_key)
        elif kind == SERIES:
            rows = iter(())
        else:
            url = src.get("m3uUrl") or ""
            if not url:
                raise IOError("keine Adresse der M3U-Liste")
            epg._fetch(url, raw)
            rows = _m3u_items(raw, kind)
        if os.path.exists(tmp):
            os.remove(tmp)
        c = sqlite3.connect(tmp, isolation_level=None)
        try:
            c.execute("PRAGMA journal_mode = OFF")
            c.execute("PRAGMA synchronous = OFF")
            c.executescript(SCHEMA)
            c.execute("BEGIN")
            order: Dict[str, List[int]] = {}
            batch, n = [], 0
            for iid, name, logo, cat, ext, url, added in rows:
                cat = names.get(cat) or (cat if src["type"] != "xtream" else "") or NO_CAT
                order.setdefault(cat, [len(order), 0])[1] += 1
                w = words_of(name)
                batch.append((iid, name, logo, cat, ext, url, added, _sort(w), " " + " ".join(w)))
                n += 1
                if len(batch) >= 2000:
                    c.executemany("INSERT INTO items VALUES (?,?,?,?,?,?,?,?,?)", batch)
                    batch = []
            c.executemany("INSERT INTO items VALUES (?,?,?,?,?,?,?,?,?)", batch)
            # Reihenfolge der Kategorien wie beim Anbieter
            pos = dict((nm, i) for i, nm in enumerate(names.values()))
            c.executemany("INSERT INTO cats VALUES (?,?,?,?,?)",
                          [(nm, nm, pos.get(nm, 100000 + i), k, int(sdcore.is_adult(nm))) for nm, (i, k) in order.items()])
            c.execute("CREATE INDEX items_id ON items (id)")
            c.execute("CREATE INDEX items_cat ON items (cat, sort)")
            c.execute("CREATE INDEX items_added ON items (added)")
            c.execute("COMMIT")
        finally:
            c.close()
        if n == 0 and os.path.exists(dest):
            raise IOError("leere Liste")                              # fast immer eine Störung – die bisherige gilt weiter
        os.replace(tmp, dest)
        if n == 0:                                                    # nichts bekommen: nicht erst morgen wieder nachsehen
            t = time.time()
            os.utime(dest, (t, t - MAX_AGE + 600))
        return n
    finally:
        for p in (raw, tmp):
            try:
                os.remove(p)
            except OSError:
                pass


def ensure(sid: str, src: dict, kind: str) -> Optional[str]:
    """-> Datei mit der Liste; None = wird gerade zum ersten Mal geladen. Eine ältere wird nebenher erneuert.
    Wirft IOError, wenn es die Liste noch nie gab und das Laden gerade gescheitert ist."""
    path = path_of(sid, src, kind)
    try:
        age = time.time() - os.path.getmtime(path)
    except OSError:
        age = None
    with _guard:
        st = _state.setdefault(path, {"busy": False, "error": "", "at": 0.0})
        due = (age is None or age > MAX_AGE) and not st["busy"]
        if due and st["error"] and time.time() - st["at"] < RETRY:
            if age is None:
                raise IOError(st["error"])
            due = False
        if due:
            st.update(busy=True, error="", at=time.time())
            threading.Thread(target=_load, args=(path, sid, dict(src), kind), name="vod", daemon=True).start()
    return path if age is not None else None


def _load(path: str, sid: str, src: dict, kind: str) -> None:
    error, t = "", time.time()
    try:
        n = build(sid, src, kind)
        log.info("%s von %s: %d Einträge in %.0f s", "Filme" if kind == MOVIE else "Serien", sid, n, time.time() - t)
    except ValueError as e:                                           # Hinweisseite, abgerissene Antwort …
        error = str(e) if str(e).startswith("Die Liste") else "Der Anbieter schickt gerade keine gültige Liste"
    except Exception as e:
        code = getattr(e, "code", None)
        error = "Der Anbieter liefert die Liste nicht%s" % ((" (HTTP %s)" % code) if code else ": %s" % (str(e)[:120] or type(e).__name__))
    if error:
        log.warning("%s/%s: %s", sid, kind, error)
    with _guard:
        _state[path] = {"busy": False, "error": error, "at": time.time()}


def forget(sid: str) -> None:
    """Anbieter geändert bzw. gelöscht: Listen beim nächsten Öffnen neu laden."""
    d = epg.cache_dir()
    for name in os.listdir(d):
        if name.startswith(_stem(sid)) and name.endswith(".db"):
            p = os.path.join(d, name)
            with _guard:
                if p in _state:
                    _state[p]["error"] = ""
            try:
                os.remove(p)
            except OSError:
                pass


# ------------------------------------------------------------------ Abfragen

def _open(path: str) -> sqlite3.Connection:
    c = sqlite3.connect("file:%s?mode=ro&immutable=1" % urllib.parse.quote(path), uri=True, timeout=10)
    c.row_factory = sqlite3.Row
    return c


def _json(r) -> dict:
    return {"i": r["id"], "n": r["name"], "l": r["logo"], "x": r["ext"], "c": r["cat"]}


def _shown(adult: bool) -> str:
    """Bedingung: ohne Erwachsenen-Kategorien, außer sie sind freigeschaltet."""
    return "" if adult else " AND cat NOT IN (SELECT id FROM cats WHERE adult = 1)"


def categories(path: str, adult: bool) -> List[dict]:
    c = _open(path)
    try:
        out = [{"i": r["id"], "n": r["name"], "k": r["n"]} for r in c.execute("SELECT * FROM cats ORDER BY pos") if adult or not r["adult"]]
        if out and c.execute("SELECT 1 FROM items WHERE added > 0 LIMIT 1").fetchone():
            out.insert(0, {"i": NEW, "n": "Neu hinzugefügt", "k": min(300, sum(x["k"] for x in out))})
        return out
    finally:
        c.close()


def page(path: str, cat: str, offset: int, limit: int, adult: bool) -> dict:
    offset, limit = max(0, offset), max(1, min(limit, 300))
    c = _open(path)
    try:
        if cat == NEW:
            rows = c.execute("SELECT * FROM items WHERE added > 0%s ORDER BY added DESC LIMIT 300" % _shown(adult)).fetchall()
            return {"total": len(rows), "items": [_json(r) for r in rows[offset:offset + limit]]}
        row = c.execute("SELECT * FROM cats WHERE id = ?", (cat,)).fetchone()
        if row is None or row["adult"] and not adult:
            return {"total": 0, "items": []}
        rows = c.execute("SELECT * FROM items WHERE cat = ? ORDER BY sort, name LIMIT ? OFFSET ?", (cat, limit, offset)).fetchall()
        return {"total": row["n"], "items": [_json(r) for r in rows]}
    finally:
        c.close()


def by_ids(path: str, ids: List[str], adult: bool) -> List[dict]:
    """Einträge in dieser Reihenfolge – was es beim Anbieter nicht mehr gibt, fehlt."""
    c = _open(path)
    try:
        found = {}
        for k in range(0, len(ids), 400):
            part = ids[k:k + 400]
            for r in c.execute("SELECT * FROM items WHERE id IN (%s)%s" % (",".join("?" * len(part)), _shown(adult)), part):
                found.setdefault(r["id"], _json(r))
        return [found[i] for i in ids if i in found]
    finally:
        c.close()


def url_of(path: Optional[str], iid: str) -> Optional[str]:
    """Adresse eines Films aus einer M3U-Liste."""
    if not path:
        return None
    c = _open(path)
    try:
        r = c.execute("SELECT url FROM items WHERE id = ?", (iid,)).fetchone()
        return r["url"] if r else None
    finally:
        c.close()


def by_names(path: str, names: List[str], adult: bool) -> Dict[str, dict]:
    """Einträge mit genau diesem Titel (Groß-/Kleinschreibung, Zeichen und Akzente egal) – für Favoriten von einem anderen Anbieter."""
    keys = {" " + " ".join(words_of(n)): n for n in names[:2000]}
    c = _open(path)
    try:
        out: Dict[str, dict] = {}
        todo = [k for k in keys if k.strip()]
        if todo:
            c.execute("CREATE TEMP TABLE wanted (words TEXT PRIMARY KEY)")
            c.executemany("INSERT INTO wanted VALUES (?)", [(k,) for k in todo])
            for r in c.execute("SELECT i.* FROM items i JOIN wanted w ON w.words = i.words WHERE 1%s" % _shown(adult)):
                out.setdefault(keys[r["words"]], _json(r))
        return out
    finally:
        c.close()


def search(path: str, text: str, adult: bool, limit: int = 200) -> List[dict]:
    """Alle Wörter müssen vorkommen (Wortanfang genügt). Gibt es so nichts, auch mitten im Wort, dann mit einem Tippfehler."""
    q = words_of(text)[:8]
    if not q:
        return []
    c = _open(path)
    try:
        def find(patterns: List[List[str]]) -> List[sqlite3.Row]:
            cond = " AND ".join("(%s)" % " OR ".join(["words LIKE ?"] * len(p)) for p in patterns)
            return c.execute("SELECT * FROM items WHERE %s%s ORDER BY sort LIMIT ?" % (cond, _shown(adult)),
                             ["%" + x + "%" for p in patterns for x in p] + [limit]).fetchall()
        rows = find([[" " + w] for w in q]) or find([[w] for w in q if len(w) > 2] or [["\x00"]])
        if not rows and any(len(w) >= 4 for w in q):
            near = [_near(c, w) for w in q]
            rows = find(near) if all(near) else []
        first = " " + " ".join(q)
        return [_json(r) for r in sorted(rows, key=lambda r: not r["words"].startswith(first))]
    finally:
        c.close()


def _near(c: sqlite3.Connection, word: str) -> List[str]:
    """Wörter aus den Titeln, die sich höchstens um einen Buchstaben unterscheiden (bei langen um zwei)."""
    if len(word) < 4 or word.isdigit():
        return [" " + word]
    limit, seen = 2 if len(word) >= 8 else 1, set()
    # Der Anfang stimmt fast immer: Es genügen Titel, in denen ein Wort mit denselben zwei Buchstaben beginnt
    for (text,) in c.execute("SELECT words FROM items WHERE words LIKE ? LIMIT 20000", ("% " + word[:2] + "%",)):
        for w in text.split():
            if w not in seen and w[:2] == word[:2] and abs(len(w) - len(word)) <= limit:
                seen.add(w)
    return [" " + w for w in sorted(seen) if sdcore.levenshtein(w, word, limit) <= limit][:30]


# ------------------------------------------------------------------ Angaben zu Film und Serie (wie MediaInfo.kt)

_NOTHING = {"", "n/a", "na", "null", "none", "-", "0", "unknown", "nan", "undefined"}


def _clean(m: dict, *keys: str) -> str:
    for k in keys:
        v = m.get(k)
        if isinstance(v, bool) or not isinstance(v, (str, int, float)):
            continue
        s = epg._text(v)[:20000]
        s = re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]*>", " ", s))).strip()
        if s.lower() not in _NOTHING:
            return s
    return ""


def _minutes(m: dict) -> int:
    n = _number(_clean(m, "duration_secs")) // 60
    if n <= 0:
        t = _clean(m, "duration")
        p = re.match(r"(\d{1,3}):(\d{2})(?::(\d{2}))?$", t)
        if p:
            n = int(p.group(1)) * 60 + int(p.group(2)) if p.group(3) else int(p.group(1))
        else:
            p = re.match(r"(\d{1,4})", t) or re.match(r"(\d{1,4})", _clean(m, "episode_run_time", "runtime"))
            n = int(p.group(1)) if p else 0
    return n if 0 < n < 24 * 60 else 0


def facts(m: dict) -> dict:
    """Handlung, Jahr, Dauer … so, wie sie die verschiedenen Panels nennen."""
    if not isinstance(m, dict):
        m = {}
    year = re.search(r"(?<!\d)(18[89]\d|19\d\d|20\d\d|2100)(?!\d)", _clean(m, "releasedate", "releaseDate", "release_date", "year"))
    mins = _minutes(m)
    rating = _clean(m, "rating")
    try:
        r = float(rating.replace(",", "."))
        rating = "★ %s" % ("%.1f" % r).rstrip("0").rstrip(".").replace(".", ",") if 0 < r <= 10 else ""
    except ValueError:
        rating = ""
    dur = ("%d Std. %d Min." % (mins // 60, mins % 60) if mins % 60 else "%d Std." % (mins // 60)) if mins >= 60 else "%d Min." % mins if mins else ""
    line = [year.group(1) if year else "", dur, _clean(m, "genre")[:80], rating, _clean(m, "country")[:60]]
    return {"facts": " · ".join(x for x in line if x), "plot": _clean(m, "plot", "description", "overview")[:3000],
            "director": _clean(m, "director")[:120], "cast": _clean(m, "cast", "actors")[:400], "cover": _clean(m, "cover_big", "movie_image", "cover")[:600],
            "seconds": _number(_clean(m, "duration_secs")) or mins * 60, "audio": _codec(m, "audio")}


def _codec(m: dict, part: str) -> str:
    """Tonformat, falls der Anbieter es mitschickt (viele Panels hängen die Ausgabe von ffprobe an)."""
    v = m.get(part)
    return epg._text(v.get("codec_name")).lower()[:20] if isinstance(v, dict) else ""


def movie_info(src: dict, iid: str) -> dict:
    data = epg._get_json(api_url(src, action="get_vod_info", vod_id=iid))
    return facts(data.get("info") if isinstance(data, dict) else {})


def series_info(src: dict, iid: str) -> dict:
    """Angaben und Folgen, geordnet nach Staffel und Nummer."""
    data = epg._get_json(api_url(src, action="get_series_info", series_id=iid))
    data = data if isinstance(data, dict) else {}
    out = facts(data.get("info"))
    raw = data.get("episodes")
    groups = raw.items() if isinstance(raw, dict) else enumerate(raw) if isinstance(raw, list) else ()
    eps = []
    for season, lst in groups:
        for e in lst.values() if isinstance(lst, dict) else lst if isinstance(lst, list) else [lst] if isinstance(lst, dict) else ():
            iid2 = epg._text(e.get("id")) if isinstance(e, dict) else ""
            if not iid2:
                continue
            more = e.get("info") if isinstance(e.get("info"), dict) else {}
            eps.append({"i": iid2[:80], "s": _number(e.get("season")) or _number(season), "e": _number(e.get("episode_num")),
                        "t": epg._text(e.get("title"))[:300] or "Folge", "x": re.sub(r"[^a-z0-9]", "", epg._text(e.get("container_extension")).lower())[:8] or "mp4",
                        "d": _number(_clean(more, "duration_secs")) or _minutes(more) * 60, "a": _codec(more, "audio")})
    eps.sort(key=lambda e: (e["s"], e["e"]))
    out["episodes"] = eps
    return out


# ------------------------------------------------------------------ Vergangene Sendungen (Archiv des Anbieters, wie Archive.kt)

RESERVE = 600                           # Sendungen fangen selten pünktlich an: so viele Sekunden kommen hinten dazu
_shifts: Dict[str, tuple] = {}


def _clock_shift(local, t: int) -> Optional[int]:
    """Um so viele Sekunden geht die Uhr des Anbieters vor (seine Adressen verlangen seine Ortszeit)."""
    m = re.match(r"(\d{4})-(\d{1,2})-(\d{1,2})[ T](\d{1,2}):(\d{2})(?::(\d{2}))?", epg._text(local))
    if not m or t <= 0:
        return None
    try:
        s = calendar.timegm(tuple(int(x or 0) for x in m.groups()) + (0, 0, 0)) - t
    except (ValueError, OverflowError):
        return None
    quarter = (abs(s) + 450) // 900 * 900
    return None if abs(s) > 15 * 3600 else -quarter if s < 0 else quarter


def _title(v) -> str:
    """Titel kommen Base64-verpackt – von manchen Panels aber auch lesbar."""
    s = epg._text(v)
    try:
        t = base64.b64decode(s, validate=True).decode("utf-8")
        return " ".join(t.split()) if t.strip() and t.isprintable() or "\n" in t else s
    except (binascii.Error, ValueError):
        return s


def past(src: dict, sid: str, stream: str, days: int, now: Optional[int] = None) -> List[list]:
    """Gespeicherte Sendungen, neueste zuerst (zuoberst die laufende): [Beginn, Ende, Titel, Text]."""
    now = int(now or time.time())
    if days <= 0 or src["type"] != "xtream":
        return []
    rows, listed = [], False
    try:
        data = epg._get_json(api_url(src, action="get_simple_data_table", stream_id=stream))
        for r in (data.get("epg_listings") if isinstance(data, dict) else None) or []:
            if not isinstance(r, dict):
                continue
            a, b = _number(r.get("start_timestamp")), _number(r.get("stop_timestamp"))
            if not now - days * 86400 <= a < now - 60 or b <= a:
                continue
            shift = _clock_shift(r.get("start"), a)
            if shift is not None:
                _shifts[sid] = (time.time(), shift)
            has = epg._text(r.get("has_archive")) == "1"
            listed = listed or has and b <= now
            rows.append((has or b > now, [a, b, _title(r.get("title"))[:300], _title(r.get("description"))[:500]]))
    except ValueError:
        rows = []
    out = {r[0]: r for ok, r in rows if (ok or not listed) and r[2]}
    if not out:
        # Kein Programm: aus dem eigenen, was davon noch da ist, davor volle Stunden
        c = db.connect()
        try:
            out = {r[0]: [r[0], r[1], r[2], (r[3] or "")[:500]] for r in c.execute(
                "SELECT start, stop, title, descr FROM epg WHERE source_id = ? AND stream_id = ? AND start < ? AND stop > ?",
                (sid, stream, now - 60, now - days * 86400))}
        finally:
            c.close()
        first, before = now // 3600 * 3600, min(out) if out else now + 3600
        for i in range(min(days, 7) * 24):
            a = first - i * 3600
            if a + 3600 <= before:
                h = time.localtime(a).tm_hour
                out.setdefault(a, [a, a + 3600, "%d bis %d Uhr" % (h, (h + 1) % 24), ""])
    return [out[k] for k in sorted(out, reverse=True)][:1500]


def shift_of(src: dict, sid: str) -> int:
    hit = _shifts.get(sid)
    if hit and time.time() - hit[0] < 7 * 86400:
        return hit[1]
    shift = None
    try:
        info = epg._get_json(api_url(src))
        info = info.get("server_info") if isinstance(info, dict) else None
        if isinstance(info, dict):
            shift = _clock_shift(info.get("time_now"), _number(info.get("timestamp_now")))
    except Exception as e:
        log.info("Uhr des Anbieters %s: %s", sid, e)
    if shift is None:
        shift = calendar.timegm(time.localtime()) - calendar.timegm(time.gmtime())       # zur Not gilt die eigene Zeitzone
    _shifts[sid] = (time.time(), shift)
    return shift


def past_urls(src: dict, sid: str, stream: str, start: int, minutes: int) -> List[str]:
    """Adressen ab dieser Minute: HLS (darin kann der Browser spulen), MPEG-TS und die ältere Form derselben Panels."""
    base = epg.xtream_base(src["server"])
    user, pw = src.get("username") or "", src.get("password") or ""
    at = time.strftime("%Y-%m-%d:%H-%M", time.gmtime(start + shift_of(src, sid)))
    q = lambda s: urllib.parse.quote(s, safe="")                      # noqa: E731
    stem = "%s/timeshift/%s/%s/%d/%s/%s" % (base, q(user), q(pw), minutes, at, q(stream))
    return [stem + ".m3u8", stem + ".ts", "%s/streaming/timeshift.php?%s" % (base, urllib.parse.urlencode(
        {"username": user, "password": pw, "stream": stream, "start": at, "duration": minutes}))]


# ------------------------------------------------------------------ Abspielen

def file_url(src: dict, kind: str, iid: str, ext: str) -> str:
    q = lambda s: urllib.parse.quote(s, safe="")                      # noqa: E731
    return "%s/%s/%s/%s/%s.%s" % (epg.xtream_base(src["server"]), "movie" if kind == MOVIE else "series",
                                  q(src.get("username") or ""), q(src.get("password") or ""), q(iid), q(ext))


MIME = {"mp4": "video/mp4", "m4v": "video/mp4", "mov": "video/mp4", "mkv": "video/x-matroska", "webm": "video/webm", "ts": "video/mp2t",
        "avi": "video/x-msvideo", "mpg": "video/mpeg", "mpeg": "video/mpeg", "wmv": "video/x-ms-wmv", "flv": "video/x-flv"}
_probed: Dict[str, dict] = {}


def ffprobe_path() -> Optional[str]:
    return shutil.which("ffprobe")


def probe(url: str, agent: str) -> dict:
    """Länge und Formate einer Datei – dafür genügt der Anfang."""
    hit = _probed.get(url)
    if hit:
        return hit
    ff = ffprobe_path()
    if not ff:
        return {}
    try:
        p = subprocess.run([ff, "-v", "error", *net.FFMPEG, "-user_agent", agent, "-show_entries", "format=duration:stream=codec_type,codec_name", "-of", "json", url],
                           stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=25)
        data = json.loads(p.stdout or b"{}")
    except (subprocess.TimeoutExpired, ValueError, OSError):
        return {}
    codecs = {}
    for s in data.get("streams") or []:
        codecs.setdefault(s.get("codec_type"), s.get("codec_name"))
    out = {"seconds": _number((data.get("format") or {}).get("duration")), "video": codecs.get("video") or "", "audio": codecs.get("audio") or ""}
    if out["video"] or out["audio"]:
        if len(_probed) > 500:
            _probed.clear()
        _probed[url] = out
    return out


def repack_cmd(ff: str, url: str, agent: str, at: int = 0, video: str = "", ts: bool = False) -> List[str]:
    """Bild unverändert, Ton als AAC-Stereo, als MP4, das der Browser gleich beim Laden abspielt. Beginnt beim Schlüsselbild vor [at].
    ts: als MPEG-TS für Browser, die so ein MP4 ohne Länge nicht mögen (Safari) – kaum schneller als die Zeit, weil sie sonst überlaufen."""
    cmd = [ff, "-nostdin", "-hide_banner", "-loglevel", "error", *net.FFMPEG, "-user_agent", agent, "-fflags", "+genpts+discardcorrupt"]
    if ts:
        cmd += ["-readrate", "1.1"]
    if at > 0:
        cmd += ["-ss", str(at), "-noaccurate_seek"]
    cmd += ["-i", url, "-map", "0:v:0?", "-map", "0:a:0?", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-ac", "2", "-avoid_negative_ts", "make_zero"]
    if ts:
        return cmd + ["-f", "mpegts", "pipe:1"]
    if video == "hevc":
        cmd += ["-tag:v", "hvc1"]                                     # so gekennzeichnet verstehen es alle Browser, die HEVC können
    return cmd + ["-movflags", "frag_keyframe+empty_moov+default_base_moof", "-f", "mp4", "pipe:1"]


# ------------------------------------------------------------------ Gesehen bis … (dieselben Stände wie in den Apps, Positions.kt)

MIN_SECONDS, MAX_ENTRIES = 60, 600


def positions(c, user_id: int) -> Dict[str, dict]:
    r = c.execute("SELECT data FROM user_data WHERE user_id = ? AND name = 'positions'", (user_id,)).fetchone()
    try:
        data = json.loads(r["data"]) if r and r["data"] else {}
    except ValueError:
        data = {}
    items = data.get("items") if isinstance(data, dict) else None
    return {e["k"]: e for e in (items if isinstance(items, list) else []) if isinstance(e, dict) and isinstance(e.get("k"), str)}


def done(e: Optional[dict]) -> bool:
    p, d = _number((e or {}).get("p")), _number((e or {}).get("d"))
    return d > 0 and p >= d - max(60, d * 6 // 100)


def seen_json(e: Optional[dict]) -> Optional[dict]:
    return None if not e else {"p": _number(e.get("p")), "d": _number(e.get("d")), "done": done(e)}


def note(c, user_id: int, key: str, pos: int, dur: int, parent: Optional[str], last: bool) -> bool:
    """Stand merken – im selben Dokument, das die Apps abgleichen."""
    r = c.execute("SELECT version, data FROM user_data WHERE user_id = ? AND name = 'positions'", (user_id,)).fetchone()
    try:
        data = json.loads(r["data"]) if r and r["data"] else {}
    except ValueError:
        data = {}
    if not isinstance(data, dict):
        data = {}
    items = [e for e in (data.get("items") if isinstance(data.get("items"), list) else []) if isinstance(e, dict)]
    old = next((e for e in items if e.get("k") == key), None)
    if pos < MIN_SECONDS and old is None and (dur <= 0 or pos < dur):
        return False                                                  # nur hineingeschaut
    entry = {"k": key, "p": min(pos, dur) if dur > 0 else pos, "d": max(dur, 0), "t": int(time.time() * 1000)}
    if parent:
        entry["s"] = parent
    if last:
        entry["l"] = True
    items = [e for e in items if e.get("k") != key] + [entry]
    if len(items) > MAX_ENTRIES:
        items = sorted(items, key=lambda e: -_number(e.get("t")))[:MAX_ENTRIES - 50]
    data.update(v=1, items=items)
    if isinstance(data.get("gone"), dict):
        data["gone"].pop(key, None)
    c.execute("INSERT INTO user_data (user_id, name, version, data, device, updated_at) VALUES (?, 'positions', ?, ?, ?, ?) "
              "ON CONFLICT(user_id, name) DO UPDATE SET version=excluded.version, data=excluded.data, device=excluded.device, updated_at=excluded.updated_at",
              (user_id, (r["version"] if r else 0) + 1, json.dumps(data, ensure_ascii=False, separators=(",", ":")), "Fernseher (Browser)", db.now()))
    return True


def forget_position(c, user_id: int, key: str) -> None:
    """Wie „Als nicht angesehen markieren“ in den Apps: mit Zeitpunkt, sonst käme der Stand von einem anderen Gerät zurück."""
    r = c.execute("SELECT version, data FROM user_data WHERE user_id = ? AND name = 'positions'", (user_id,)).fetchone()
    try:
        data = json.loads(r["data"]) if r and r["data"] else {}
    except ValueError:
        data = {}
    if not isinstance(data, dict) or not isinstance(data.get("items"), list):
        return
    away = [e for e in data["items"] if isinstance(e, dict) and (e.get("k") == key or e.get("s") == key)]
    if not away:
        return
    data["items"] = [e for e in data["items"] if e not in away]
    gone = data.get("gone") if isinstance(data.get("gone"), dict) else {}
    gone.update({e["k"]: int(time.time() * 1000) for e in away if isinstance(e.get("k"), str)})
    data["gone"] = gone
    c.execute("UPDATE user_data SET version = ?, data = ?, device = ?, updated_at = ? WHERE user_id = ? AND name = 'positions'",
              (r["version"] + 1, json.dumps(data, ensure_ascii=False, separators=(",", ":")), "Fernseher (Browser)", db.now(), user_id))


def again(known: Dict[str, dict], sid: str, kind: str) -> List[str]:
    """Angefangene Filme bzw. Serien dieses Anbieters, zuletzt angesehene zuerst (Kennungen)."""
    newest: Dict[str, tuple] = {}
    for e in known.values():
        t = _number(e.get("t"))
        if kind == MOVIE and e["k"].startswith("m|%s|" % sid) and not e.get("s") and not done(e) and _number(e.get("p")) >= MIN_SECONDS:
            newest[e["k"][len(sid) + 3:]] = (t, False)
        elif kind == SERIES and isinstance(e.get("s"), str) and e["s"].startswith(sid + "|"):
            iid = e["s"][len(sid) + 1:]
            if t >= newest.get(iid, (0,))[0]:
                newest[iid] = (t, bool(e.get("l")) and done(e))        # letzte Folge fertig: Die Serie ist durch
    return [i for i, (_t, over) in sorted(newest.items(), key=lambda x: -x[1][0]) if not over]
