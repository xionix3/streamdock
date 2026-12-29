"""
EPG-Dienst: holt das Fernsehprogramm automatisch und ordnet es den Sendern der Anbieter zu.

Quellen (ohne Konfiguration):
  1. XMLTV des Anbieters selbst (xmltv.php bzw. url-tvg aus der M3U)
  2. Länder-Dateien von epgshare01.online – welche Länder, ergibt sich aus der Senderliste
     (Präfixe wie "DE:", "|AT|", Kategorien wie "UK Sport" …)

Zuordnung: EPG-ID (tvg-id) → gleicher Name → Name ohne Länderkürzel (mit passendem Land).
Ergebnis liegt in SQLite; Geräte holen nur das, was zu ihren Anbietern gehört.
Nebenbei entsteht die Senderliste je Anbieter (für die Suche in der Verwaltung).
"""
from __future__ import annotations

import gzip
import hashlib
import json
import logging
import os
import re
import shutil
import threading
import time
import urllib.parse
import urllib.request
from typing import Dict, Iterable, List, Optional, Tuple

from defusedxml.ElementTree import iterparse

from . import db, net, sdcore  # noqa: F401 – net: nur http und https

log = logging.getLogger("streamdock.epg")

EPGSHARE = os.environ.get("STREAMDOCK_EPGSHARE", "https://epgshare01.online/epgshare01/")
INTERVAL = int(os.environ.get("STREAMDOCK_EPG_INTERVAL", str(6 * 3600)))
RETRY = int(os.environ.get("STREAMDOCK_EPG_RETRY", str(30 * 60)))      # nach einem Lauf ohne Programm früher nochmal
KEEP_BEFORE = 3 * 3600          # laufende Sendungen
KEEP_AFTER = 4 * 86400          # so weit reichen die Länderdateien
KEEP_LIST = 3 * 86400           # Anbieter nicht erreichbar: so lange gilt seine letzte Senderliste weiter
MAX_DOWNLOAD = 600 * 1024 * 1024
MAX_FILES = 14
UA = "Mozilla/5.0 (StreamDock Sync EPG)"

# Token in Sendername/Kategorie -> Länderkürzel von epgshare01 (epg_ripper_<CC><n>.xml.gz)
COUNTRY = {
    "de": "DE", "ger": "DE", "deu": "DE", "germany": "DE", "deutschland": "DE", "deutsch": "DE",
    "at": "AT", "aut": "AT", "austria": "AT", "osterreich": "AT", "oesterreich": "AT",
    "ch": "CH", "swiss": "CH", "schweiz": "CH", "suisse": "CH",
    "uk": "UK", "gb": "UK", "british": "UK", "england": "UK",
    "us": "US", "usa": "US", "ca": "CA", "canada": "CA",
    "fr": "FR", "france": "FR", "it": "IT", "italy": "IT", "italia": "IT",
    "es": "ES", "spain": "ES", "espana": "ES", "pt": "PT", "portugal": "PT",
    "nl": "NL", "netherlands": "NL", "holland": "NL", "be": "BE", "belgium": "BE",
    "pl": "PL", "poland": "PL", "polska": "PL", "tr": "TR", "turkey": "TR", "turkiye": "TR",
    "gr": "GR", "greece": "GR", "ro": "RO", "romania": "RO", "hu": "HU", "hungary": "HU",
    "cz": "CZ", "czech": "CZ", "sk": "SK", "slovakia": "SK", "hr": "HR", "croatia": "HR",
    "rs": "RS", "serbia": "RS", "ba": "BA", "bosnia": "BA", "si": "SI", "slovenia": "SI",
    "mk": "MK", "macedonia": "MK", "al": "AL", "albania": "AL", "bg": "BG", "bulgaria": "BG",
    "se": "SE", "sweden": "SE", "norway": "NO", "dk": "DK", "denmark": "DK", "fi": "FI", "finland": "FI",
    "ie": "IE", "ireland": "IE", "au": "AU", "australia": "AU", "nz": "NZ", "india": "IN",
    "br": "BR", "brazil": "BR", "mx": "MX", "mexico": "MX", "ru": "RU", "russia": "RU",
    "ua": "UA", "ukraine": "UA", "il": "IL", "israel": "IL", "za": "ZA", "jp": "JP", "japan": "JP",
}
EXYU = ["HR", "RS", "BA", "SI"]
# Sender-Familien mit eigenen Dateien bei epgshare01
SPECIAL = {"dazn": "DAZN", "bein": "BEIN", "aljazeera": "ALJAZEERA"}

_lock = threading.Lock()
_wake = threading.Event()
_status: Dict = {"state": "idle"}


# ------------------------------------------------------------------ Hilfen

def data_dir() -> str:
    return os.path.dirname(os.path.abspath(os.environ.get("STREAMDOCK_DB", "/data/streamdock.db")))


def cache_dir() -> str:
    d = os.path.join(data_dir(), "epg-cache")
    os.makedirs(d, exist_ok=True)
    return d


def _fetch(url: str, dest: str, max_age: int = 0) -> str:
    """Lädt url nach dest (Zwischenspeicher wird bis max_age Sekunden wiederverwendet)."""
    if max_age and os.path.exists(dest) and time.time() - os.path.getmtime(dest) < max_age:
        return dest
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Encoding": "gzip"})
    tmp = dest + ".part"
    total = 0
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            first = resp.read(1 << 16)
            # Unkomprimiertes XMLTV (Anbieter, oft mehrere 100 MB) gleich gepackt ablegen – spart ~85 % Platz im Container
            out = open(tmp, "wb") if first[:2] == b"\x1f\x8b" else gzip.open(tmp, "wb", compresslevel=3)
            with out:
                chunk = first
                while chunk:
                    total += len(chunk)
                    if total > MAX_DOWNLOAD:
                        raise IOError("Datei zu groß")
                    out.write(chunk)
                    chunk = resp.read(1 << 16)
        os.replace(tmp, dest)
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)
    return dest


def _fetch_or_old(url: str, dest: str, max_age: int, notes: List[str], label: str) -> str:
    """Wie _fetch. Klappt es gerade nicht, tut es die letzte Datei auch: Sie reicht mehrere Tage voraus."""
    try:
        return _fetch(url, dest, max_age)
    except Exception as e:
        if not os.path.exists(dest):
            raise
        notes.append("%s: %s – nehme die Datei von %s" % (label, e, time.strftime("%d.%m. %H:%M", time.localtime(os.path.getmtime(dest)))))
        return dest


def _open(path: str):
    with open(path, "rb") as fh:
        magic = fh.read(2)
    return gzip.open(path, "rb") if magic == b"\x1f\x8b" else open(path, "rb")


def _get_json(url: str):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw = resp.read()
    if raw[:2] == b"\x1f\x8b":
        raw = gzip.decompress(raw)
    return json.loads(raw.decode("utf-8", "replace"))


_TIME = re.compile(r"(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?\s*([+-]\d{4})?")


def parse_time(s: Optional[str]) -> int:
    """XMLTV-Zeit "20261119201500 +0100" -> Unix-Sekunden."""
    if not s:
        return 0
    m = _TIME.match(s.strip())
    if not m:
        return 0
    y, mo, d, h, mi, sec, off = m.groups()
    import calendar
    t = calendar.timegm((int(y), int(mo), int(d), int(h), int(mi), int(sec or 0), 0, 0, 0))
    if off:
        sign = 1 if off[0] == "+" else -1
        t -= sign * (int(off[1:3]) * 3600 + int(off[3:5]) * 60)
    return t


def name_key(name: str) -> str:
    return sdcore.key_of(name or "")


def core_key(name: str) -> str:
    toks = sdcore.raw_tokens(name or "")
    kept = [t for t in toks if t not in sdcore._QUALITY and t not in sdcore._NOISE] or toks
    if len(kept) > 1 and (kept[0] in COUNTRY or kept[0] in sdcore.COUNTRY_TOKENS):
        kept = kept[1:]
    if len(kept) > 2 and kept[0] == "ex" and kept[1] == "yu":
        kept = kept[2:]
    return " ".join(kept)


def countries_of(name: str, category: Optional[str]) -> List[str]:
    out: List[str] = []
    for text, first_only in ((name, True), (category or "", False)):
        toks = sdcore.raw_tokens(text)
        if not toks:
            continue
        if "exyu" in toks or (len(toks) > 1 and toks[0] == "ex" and toks[1] == "yu"):
            out += EXYU
        cand = toks[:1] if first_only else toks[:3]
        for t in cand:
            if t in COUNTRY:
                out.append(COUNTRY[t])
        if out:
            break
    return out


# ------------------------------------------------------------------ Senderlisten der Anbieter

class Chan:
    __slots__ = ("source", "stream", "name", "epg", "category", "logo", "num", "archive", "countries")

    def __init__(self, source, stream, name, epg, category, logo, num, archive=0):
        self.source, self.stream, self.name, self.epg = source, stream, name, epg
        self.category, self.logo, self.num = category, logo, num
        self.archive = archive                       # so viele Tage speichert der Anbieter die Sendungen, 0 = gar nicht
        self.countries = countries_of(name, category)


def _last_channels(c, sid: str) -> List[Chan]:
    """Senderliste dieses Anbieters vom letzten Lauf."""
    return [Chan(sid, r["stream_id"], r["name"], r["epg_id"], r["category"], r["logo"], r["num"], r["archive"])
            for r in c.execute("SELECT * FROM channels WHERE source_id = ?", (sid,))]


def _provider_guide(src, user: str, pw: str) -> List[str]:
    if src["type"] != "xtream":
        return []
    return ["%s/xmltv.php?%s" % (xtream_base(src["server"]), urllib.parse.urlencode({"username": user, "password": pw}))]


def _credentials(c, s) -> Tuple[str, str, str]:
    """Zugangsdaten zum Abrufen: eigener Zugang oder die erste Zuweisung mit Daten."""
    if s["owner_id"] is not None:
        return s["username"], s["password"], s["m3u_url"]
    r = c.execute(
        "SELECT username, password, m3u_url FROM assignments WHERE source_id = ? AND (username != '' OR m3u_url != '') LIMIT 1",
        (s["id"],)).fetchone()
    user = (r["username"] if r else "") or s["username"]
    pw = (r["password"] if r else "") or s["password"]
    m3u = (r["m3u_url"] if r else "") or sdcore_fill(s["m3u_url"], user, pw)
    return user, pw, m3u


def sdcore_fill(url: str, user: str, pw: str) -> str:
    return (url or "").replace("{username}", user).replace("{password}", pw)


def _text(v) -> str:
    """Angabe des Anbieters als Text. Steht in einem Eintrag Unsinn (eine Liste, true …), soll nur der leer bleiben –
    nicht die ganze Senderliste unbrauchbar sein."""
    if isinstance(v, bool) or not isinstance(v, (str, int, float)):
        return ""
    return str(v).replace("\x00", "").encode("utf-8", "replace").decode("utf-8").strip()


def archive_days(row: dict) -> int:
    """So viele Tage hebt der Anbieter die Sendungen dieses Senders auf, 0 = gar nicht."""
    if row.get("tv_archive") is not True and _text(row.get("tv_archive")).lower() not in ("1", "true"):
        return 0
    n = re.match(r"\d{1,6}", _text(row.get("tv_archive_duration")))
    return min(int(n.group()), 31) if n and int(n.group()) > 0 else 3


def xtream_base(server: str) -> str:
    s = (server or "").strip()
    if not s:
        return s
    if not s.lower().startswith(("http://", "https://")):
        s = "http://" + s
    s = s.split("?", 1)[0].rstrip("/")
    for suffix in ("/player_api.php", "/get.php", "/xmltv.php", "/c"):
        if s.lower().endswith(suffix):
            s = s[: -len(suffix)]
    return s.rstrip("/")


def load_channels(src, user: str, pw: str, m3u: str) -> Tuple[List[Chan], List[str]]:
    """Live-Sender eines Anbieters + dessen eigene EPG-Adressen."""
    sid = src["id"]
    if src["type"] == "xtream":
        base = xtream_base(src["server"])
        q = urllib.parse.urlencode({"username": user, "password": pw})
        cats = {}
        try:
            for c in _get_json("%s/player_api.php?%s&action=get_live_categories" % (base, q)) or []:
                if isinstance(c, dict):
                    cats[_text(c.get("category_id"))] = _text(c.get("category_name"))
        except Exception as e:  # Kategorien sind nur Beiwerk
            log.info("Kategorien %s: %s", src["name"], e)
        data = _get_json("%s/player_api.php?%s&action=get_live_streams" % (base, q))
        rows = data.values() if isinstance(data, dict) else data if isinstance(data, list) else []
        out = []
        for r in rows:
            stream = _text(r.get("stream_id")) if isinstance(r, dict) else ""
            if not stream:
                continue
            out.append(Chan(sid, stream, _text(r.get("name"))[:300], _text(r.get("epg_channel_id")) or None,
                            cats.get(_text(r.get("category_id"))), _text(r.get("stream_icon")) or None, _text(r.get("num")), archive_days(r)))
        return out, _provider_guide(src, user, pw)
    # M3U
    if not m3u:
        return [], []
    path = _fetch(m3u, os.path.join(cache_dir(), "m3u-%s" % re.sub(r"[^A-Za-z0-9_-]", "_", sid)))
    with _open(path) as fh:
        lines = fh.read().decode("utf-8", "replace").splitlines()
    epg_urls: List[str] = []
    if lines and lines[0].upper().startswith("#EXTM3U"):
        m = re.search(r'(?:url-tvg|x-tvg-url)="([^"]+)"', lines[0], re.I)
        if m:
            epg_urls = [u.strip() for u in m.group(1).split(",") if u.strip()]
    out = []
    for ch in sdcore.parse_m3u(lines):
        if ch.kind != sdcore.LIVE:
            continue
        out.append(Chan(sid, ch.stream_id, ch.name, ch.epg_id, ch.category_name, ch.logo, None))
    return out, epg_urls


# ------------------------------------------------------------------ XMLTV

class Guide:
    """Eine XMLTV-Datei: Kanäle (id -> Namen) für die Zuordnung."""

    def __init__(self, label: str, path: str, provider: bool):
        self.label, self.path, self.provider = label, path, provider
        self.ids: Dict[str, str] = {}          # lower(id) -> id
        self.by_key: Dict[str, List[str]] = {}
        self.by_core: Dict[str, List[str]] = {}

    def read_channels(self) -> None:
        with _open(self.path) as fh:
            root = None
            for ev, el in iterparse(fh, events=("start", "end")):
                if ev == "start":
                    if root is None:
                        root = el
                    continue
                tag = el.tag
                if tag == "channel":
                    cid = el.get("id")
                    if cid:
                        self.ids[cid.lower()] = cid
                        names = [d.text for d in el.findall("display-name") if d.text]
                        for n in names or [cid.replace(".", " ")]:
                            k = name_key(n)
                            if k:
                                self.by_key.setdefault(k, []).append(cid)
                            ck = core_key(n)
                            if ck:
                                self.by_core.setdefault(ck, []).append(cid)
                    root.clear()                # Speicher klein halten
                elif tag == "programme":
                    break                       # Kanäle stehen am Anfang

    def programmes(self, wanted: Dict[str, List[Tuple[str, str]]], lo: int, hi: int):
        with _open(self.path) as fh:
            root = None
            for ev, el in iterparse(fh, events=("start", "end")):
                if ev == "start":
                    if root is None:
                        root = el
                    continue
                if el.tag != "programme":
                    if el.tag == "channel":
                        root.clear()
                    continue
                targets = wanted.get(el.get("channel") or "")
                if targets:
                    start, stop = parse_time(el.get("start")), parse_time(el.get("stop"))
                    if stop == 0:
                        stop = start + 1800
                    if stop > lo and start < hi:
                        title = (el.findtext("title") or "").strip()
                        sub = (el.findtext("sub-title") or "").strip()
                        desc = (el.findtext("desc") or "").strip()
                        if sub and sub.lower() not in title.lower():
                            desc = (sub + " – " + desc) if desc else sub
                        ft = sdcore.fold(title + " " + desc[:300])
                        for t in targets:
                            yield t[0], t[1], start, stop, title[:200], desc[:400], ft
                root.clear()


def _country_files(counts: Dict[str, int], specials: Iterable[str], total: int, notes: Optional[List[str]] = None) -> List[str]:
    """Welche epgshare01-Dateien passen? (Verzeichnis wird gelesen, damit neue Länder automatisch dazukommen.)
    Ist das Verzeichnis nicht lesbar, werden die üblichen Namen (z. B. DE1, AT1) direkt versucht."""
    files: List[str] = []
    try:
        req = urllib.request.Request(EPGSHARE, headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=30) as resp:
            listing = resp.read().decode("utf-8", "replace")
        files = sorted(set(re.findall(r"epg_ripper_([A-Z0-9_]+?\d+)\.xml\.gz", listing)))
        if not files and notes is not None:
            notes.append("epgshare01: Verzeichnis ohne Dateien gelesen – versuche die üblichen Namen direkt")
    except Exception as e:
        log.warning("epgshare01 nicht erreichbar: %s", e)
        if notes is not None:
            notes.append("epgshare01: Verzeichnis nicht lesbar (%s) – versuche die üblichen Namen direkt" % e)
    need = [cc for cc, n in sorted(counts.items(), key=lambda kv: -kv[1]) if n >= 2]
    need += [s for s in specials if s not in need]
    out: List[str] = []
    for cc in need:
        hits = [f for f in files if re.fullmatch(re.escape(cc) + r"\d+", f)]
        for f in hits or ([] if files else [cc + "1"]):
            if f not in out:
                out.append(f)
    return out[:MAX_FILES]


# ------------------------------------------------------------------ Lauf

def run_once() -> Dict:
    """Komplett: Senderlisten holen, Quellen wählen, zuordnen, speichern."""
    started = time.time()
    prev = status()
    st: Dict = {"state": "running", "startedAt": int(started), "sources": [], "files": [], "errors": []}
    if prev.get("state") not in (None, "idle", "running"):
        # Ergebnis des letzten fertigen Laufs sichtbar lassen, während der neue läuft
        st["previous"] = {k: prev.get(k) for k in ("state", "finishedAt", "programmes", "matched", "errors", "error", "kept")}
    elif prev.get("state") == "running" and prev.get("startedAt"):
        st["errors"].append("Der vorige Lauf (Start %s) wurde abgebrochen – evtl. zu wenig Arbeitsspeicher im Container"
                            % time.strftime("%d.%m. %H:%M", time.localtime(prev["startedAt"])))
    _housekeeping(st["errors"])
    _set_status(st)
    seen_ok = {x["id"]: x.get("okAt") or 0 for x in prev.get("sources") or [] if isinstance(x, dict) and x.get("id")}
    lost = False                                       # ein Anbieter, der beim letzten Mal noch ging, ist weg
    c = db.connect()
    try:
        srcs = c.execute("SELECT * FROM sources").fetchall()
        channels: List[Chan] = []
        provider_urls: List[Tuple[str, str]] = []      # (label, url)
        for s in srcs:
            user, pw, m3u = _credentials(c, s)
            if s["type"] == "xtream" and not user:
                continue
            try:
                ch, urls = load_channels(s, user, pw, m3u)
                if not ch:
                    raise IOError("leer")                # fast immer eine Störung beim Anbieter: unten gilt die letzte Liste weiter
                channels += ch
                provider_urls += [(s["name"], u) for u in urls]
                st["sources"].append({"id": s["id"], "name": s["name"], "channels": len(ch), "okAt": int(started)})
            except Exception as e:
                st["errors"].append("%s: Senderliste – %s" % (s["name"], e))
                # Anbieter gerade nicht erreichbar: mit seiner letzten Senderliste weiter – sonst wäre sein Programm bis zum
                # nächsten Lauf (Stunden) auf allen Geräten weg
                ok_at = seen_ok.get(s["id"], 0)
                old = _last_channels(c, s["id"]) if started - ok_at < KEEP_LIST else []
                if old:
                    channels += old
                    provider_urls += [(s["name"], u) for u in _provider_guide(s, user, pw)]
                    st["sources"].append({"id": s["id"], "name": s["name"], "channels": len(old), "okAt": ok_at, "kept": True})
                    lost = lost or not any(x.get("id") == s["id"] and x.get("kept") for x in prev.get("sources") or [])
    finally:
        c.close()

    if channels:
        _save_channels(channels)          # bei Totalausfall die bisherige Senderliste behalten (Suche, Browser)
    if not channels:
        st["errors"].append("Keine Senderliste von den Anbietern bekommen (Zugangsdaten bzw. Anbieter-Adresse prüfen) – "
                            "bisheriges Programm bleibt, neuer Versuch in %d Minuten" % (RETRY // 60))
        st.update(state="done", finishedAt=int(time.time()), matched=0, programmes=0, retry=True)
        _set_status(st)
        return st

    counts: Dict[str, int] = {}
    specials = set()
    for ch in channels:
        for cc in set(ch.countries):
            counts[cc] = counts.get(cc, 0) + 1
        low = ch.name.lower()
        for k, v in SPECIAL.items():
            if k in low:
                specials.add(v)
    st["countries"] = counts

    guides: List[Guide] = []
    for label, url in provider_urls:
        try:
            # Dateiname aus der Adresse: Mit der laufenden Nummer bekam ein Anbieter nach einer Änderung das Programm eines anderen
            name = "provider-%s.xml" % hashlib.sha1(url.encode("utf-8")).hexdigest()[:16]
            p = _fetch_or_old(url, os.path.join(cache_dir(), name), INTERVAL - 600, st["errors"], "%s: EPG des Anbieters" % label)
            g = Guide(label, p, True)
            g.read_channels()
            if g.ids:
                guides.append(g)
                st["files"].append({"name": "Anbieter: %s" % label, "channels": len(g.ids)})
        except Exception as e:
            st["errors"].append("%s: EPG des Anbieters – %s" % (label, e))
    for f in _country_files(counts, specials, len(channels), st["errors"]):
        try:
            p = _fetch_or_old(EPGSHARE + "epg_ripper_%s.xml.gz" % f, os.path.join(cache_dir(), "epgshare-%s.xml.gz" % f),
                              20 * 3600, st["errors"], "epgshare01 %s" % f)
            g = Guide("epgshare01 %s" % f, p, False)
            g.read_channels()
            guides.append(g)
            st["files"].append({"name": "epgshare01 %s" % f, "channels": len(g.ids)})
        except Exception as e:
            st["errors"].append("epgshare01 %s: %s" % (f, e))

    wanted: List[Dict[str, List[Tuple[str, str]]]] = [dict() for _ in guides]
    matched = 0
    for ch in channels:
        hit = match(ch, guides)
        if hit is not None:
            gi, cid = hit
            wanted[gi].setdefault(cid, []).append((ch.source, ch.stream))
            matched += 1

    now = int(time.time())
    lo, hi = now - KEEP_BEFORE, now + KEEP_AFTER
    # In Etappen in eine Zwischentabelle schreiben (wenig Speicher, Datenbank bleibt für die Geräte frei)
    with db.tx() as c:
        c.execute("DROP TABLE IF EXISTS epg_new")
        c.execute(EPG_NEW_DDL)
    count = 0
    for gi, g in enumerate(guides):
        if not wanted[gi]:
            continue
        try:
            batch = []
            for row in g.programmes(wanted[gi], lo, hi):
                batch.append(row)
                if len(batch) >= 5000:
                    count += _insert_new(batch)
                    batch = []
            count += _insert_new(batch)
        except Exception as e:
            st["errors"].append("%s: %s" % (g.label, e))
    if count == 0 and _stored() > 0:
        # Nichts Neues bekommen (Quellen gestört): lieber das bisherige Programm behalten als alles leeren
        with db.tx() as c:
            c.execute("DROP TABLE IF EXISTS epg_new")
        st["errors"].append("Diesmal kein Programm bekommen – bisheriges Programm bleibt, neuer Versuch in %d Minuten" % (RETRY // 60))
        st.update(state="done", finishedAt=int(time.time()), matched=matched, channels=len(channels), programmes=0,
                  kept=True, retry=True)
        _set_status(st)
        log.warning("EPG: keine Sendungen bekommen – bisheriges Programm bleibt")
        return st
    _swap_programmes()
    if count == 0:
        st["errors"].append("Kein Programm gefunden (%d von %d Sendern zugeordnet, %d Quellen) – neuer Versuch in %d Minuten"
                            % (matched, len(channels), len(guides), RETRY // 60))
    st.update(state="done", finishedAt=int(time.time()), matched=matched, channels=len(channels), programmes=count,
              retry=count == 0 or lost)
    _set_status(st)
    log.info("EPG: %d/%d Sender zugeordnet, %d Sendungen", matched, len(channels), count)
    return st


def match(ch: Chan, guides: List[Guide]) -> Optional[Tuple[int, str]]:
    """Beste XMLTV-Kennung für einen Sender (Anbieter-EPG zuerst)."""
    order = sorted(range(len(guides)), key=lambda i: 0 if guides[i].provider else 1)
    if ch.epg:
        e = ch.epg.lower()
        for i in order:
            if e in guides[i].ids:
                return i, guides[i].ids[e]
    k, ck = name_key(ch.name), core_key(ch.name)
    cc = [x.lower() for x in ch.countries]
    for i in order:
        cands = guides[i].by_key.get(k)
        if cands:
            return i, _prefer(cands, cc)
    for i in order:
        cands = guides[i].by_core.get(ck)
        if not cands:
            continue
        # Ohne Länderkürzel nur, wenn eindeutig oder das Land passt (z. B. "Sport 1" DE vs. andere)
        pick = _prefer(cands, cc, strict=len(set(cands)) > 1)
        if pick:
            return i, pick
    return None


def _prefer(cands: List[str], countries: List[str], strict: bool = False) -> Optional[str]:
    for cid in cands:
        suffix = cid.rsplit(".", 1)[-1].lower() if "." in cid else ""
        if suffix and suffix in countries or (suffix == "uk" and "gb" in countries):
            return cid
    if strict:
        return None
    return cands[0]


# ------------------------------------------------------------------ Speicher

def _save_channels(channels: List[Chan]) -> None:
    with db.tx() as c:
        c.execute("DELETE FROM channels")
        c.executemany(
            "INSERT OR IGNORE INTO channels (source_id, stream_id, name, key, epg_id, category, logo, num, archive) VALUES (?,?,?,?,?,?,?,?,?)",
            [(ch.source, ch.stream, ch.name, name_key(ch.name), ch.epg, ch.category, ch.logo,
              int(ch.num) if str(ch.num or "").isdigit() else None, ch.archive) for ch in channels])


def _housekeeping(notes: List[str]) -> None:
    """Alte Zwischenspeicher-Dateien weg und vor knappem Platz warnen (der Container hat oft nur 2 GB)."""
    d = cache_dir()
    now = time.time()
    for name in os.listdir(d):
        p = os.path.join(d, name)
        try:
            # Film- und Serienlisten (vod.py) bleiben länger: Wer nur ab und zu schaut, wartet sonst jedes Mal auf die ganze Liste
            days = 45 if name.startswith("vod-") and name.endswith(".db") else 3
            if name.endswith(".part") or now - os.path.getmtime(p) > days * 86400:
                os.remove(p)
        except OSError:
            pass
    try:
        free = shutil.disk_usage(data_dir()).free // (1024 * 1024)
    except OSError:
        return
    if free < 600:
        notes.append("Wenig Speicher im Container: nur %d MB frei – auf dem Proxmox-Host z. B. "
                     "„pct resize <CTID> rootfs +4G“ (das TV-Programm braucht zeitweise einige 100 MB)" % free)


def _stored() -> int:
    c = db.connect()
    try:
        return c.execute("SELECT COUNT(*) FROM epg").fetchone()[0]
    finally:
        c.close()


def _insert_new(rows) -> int:
    if not rows:
        return 0
    with db.tx() as c:
        c.executemany("INSERT INTO epg_new (source_id, stream_id, start, stop, title, descr, ft) VALUES (?,?,?,?,?,?,?)", rows)
    return len(rows)


EPG_NEW_DDL = """CREATE TABLE epg_new (
    source_id TEXT NOT NULL, stream_id TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL,
    title TEXT NOT NULL, descr TEXT NOT NULL DEFAULT '', ft TEXT NOT NULL DEFAULT '')"""


def _swap_programmes() -> None:
    """Neue Tabelle an die Stelle der alten setzen. Früher wurde alles sortiert umkopiert – das brauchte
    zeitweise Platz für das ganze Programm im Temp-Verzeichnis (bei Debian 13 ein kleines tmpfs) und
    scheiterte mit „database or disk is full“. Jetzt: nur der Index wird gebaut, dann umbenannt."""
    with db.tx() as c:
        c.execute("DROP TABLE IF EXISTS epg")            # nimmt den alten Index mit
        c.execute("CREATE INDEX epg_by_channel ON epg_new (source_id, stream_id, start)")
        # Manche Anbieter schicken Sendungen doppelt – daran stürzten die Apps beim Öffnen des Programms ab
        c.execute("DELETE FROM epg_new WHERE rowid IN (SELECT b.rowid FROM epg_new a JOIN epg_new b ON a.source_id = b.source_id "
                  "AND a.stream_id = b.stream_id AND a.start = b.start AND a.title = b.title AND a.rowid < b.rowid)")
        c.execute("ALTER TABLE epg_new RENAME TO epg")
        c.execute("INSERT INTO settings (key, value) VALUES ('epg_generated', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                  (str(int(time.time())),))


def _set_status(st: Dict) -> None:
    global _status
    _status = dict(st)
    try:
        with db.tx() as c:
            c.execute("INSERT INTO settings (key, value) VALUES ('epg_status', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                      (json.dumps(st),))
    except Exception:
        pass


def status() -> Dict:
    if _status.get("state") == "idle":
        c = db.connect()
        try:
            r = c.execute("SELECT value FROM settings WHERE key = 'epg_status'").fetchone()
        finally:
            c.close()
        if r:
            try:
                return json.loads(r[0])
            except ValueError:
                pass
    return dict(_status)


def generated_at() -> int:
    c = db.connect()
    try:
        r = c.execute("SELECT value FROM settings WHERE key = 'epg_generated'").fetchone()
        return int(r[0]) if r else 0
    finally:
        c.close()


# ------------------------------------------------------------------ Hintergrund

def _first_wait() -> float:
    """Nach einem Neustart (Selbst-Update alle paar Minuten möglich) nicht jedes Mal das ganze Programm neu laden:
    das sperrt die Datenbank minutenlang. Nur wenn der letzte erfolgreiche Lauf älter als INTERVAL ist."""
    if os.environ.get("STREAMDOCK_EPG_DELAY"):
        return float(os.environ["STREAMDOCK_EPG_DELAY"])
    try:
        st = status()
    except Exception:
        return 20.0
    fin = float(st.get("finishedAt") or 0)
    if st.get("state") == "done" and not st.get("retry") and fin and st.get("programmes"):
        age = time.time() - fin
        if 0 <= age < INTERVAL:
            return max(20.0, INTERVAL - age)
    return 20.0


def _loop() -> None:
    _wake.wait(_first_wait())                       # „Jetzt aktualisieren“ in der Verwaltung weckt sofort
    _wake.clear()
    while True:
        wait = INTERVAL
        if _lock.acquire(blocking=False):
            try:
                if run_once().get("retry"):
                    wait = RETRY
            except Exception as e:
                log.exception("EPG-Lauf fehlgeschlagen")
                _set_status({"state": "error", "error": str(e), "finishedAt": int(time.time())})
                wait = RETRY
            finally:
                _lock.release()
        _wake.wait(wait)
        _wake.clear()


def start() -> None:
    if os.environ.get("STREAMDOCK_EPG", "1") == "0":
        return
    threading.Thread(target=_loop, name="epg", daemon=True).start()


def refresh_now() -> None:
    _wake.set()
