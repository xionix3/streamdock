# -*- coding: utf-8 -*-
"""Senderliste vom Anbieter holen (Xtream Codes oder M3U). Nur Standardbibliothek."""
from __future__ import annotations

import base64
import calendar
import json
import re
import ssl
import time
from urllib.parse import parse_qs, urlencode, urlparse
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from sdcore import LIVE, MOVIE, Channel, parse_m3u

# Gleiche Kennung wie die Apps – manche Anbieter sperren unbekannte Programme
USER_AGENT = "okhttp/4.12.0"


def _safe(url):
    """Adresse ohne Zugangsdaten für Fehlermeldungen."""
    u = urlparse(url)
    return "%s://%s%s" % (u.scheme, u.netloc, u.path)


def _get(url, timeout=90, limit=-1):
    """limit: nur so viele Bytes vom Anfang."""
    ctx = ssl.create_default_context()
    ctx.check_hostname = False          # viele Panels haben ungültige Zertifikate
    ctx.verify_mode = ssl.CERT_NONE
    req = Request(url, headers={"User-Agent": USER_AGENT})
    try:
        with urlopen(req, timeout=timeout, context=ctx) as r:
            return r.read(limit)
    except HTTPError as e:
        raise IOError("Anbieter %s antwortet HTTP %d (%s)" % (_safe(url), e.code, e.reason))
    except URLError as e:
        raise IOError("Anbieter %s nicht erreichbar: %s" % (_safe(url), getattr(e, "reason", e)))


def _text(v):
    """Angabe des Anbieters als Text – steht in einem Eintrag Unsinn (Liste, true …), bleibt nur der leer."""
    return str(v).replace("\x00", "").strip()[:2000] if isinstance(v, (str, int, float)) and not isinstance(v, bool) else ""


def _plain(v):
    """Titel und Beschreibung kommen Base64-verpackt – manche Anbieter schicken sie lesbar („News“ ist zufällig auch gültiges Base64)."""
    if not v:
        return ""
    try:
        t = base64.b64decode(str(v), validate=True).decode("utf-8")
        if all(ch.isprintable() or ch.isspace() for ch in t):
            return t.strip()
    except Exception:
        pass
    return str(v).strip()


# ------------------------------------------------------------------ Vergangene Sendungen (Archiv des Anbieters, Regeln wie in den Apps)
RESERVE = 600           # Sendungen fangen selten pünktlich an: so viele Sekunden kommen hinten dazu


def archive_days(row):
    """So viele Tage speichert der Anbieter die Sendungen dieses Senders, 0 = gar nicht."""
    if row.get("tv_archive") is not True and _text(row.get("tv_archive")).lower() not in ("1", "true"):
        return 0
    m = re.match(r"\d{1,6}", _text(row.get("tv_archive_duration")))
    return min(int(m.group()), 31) if m and int(m.group()) > 0 else 3


def clock_shift(local, t):
    """Um so viele Sekunden geht die Uhr des Anbieters vor (seine Adressen verlangen seine Ortszeit); None = keine brauchbare Angabe."""
    m = re.match(r"(\d{4})-(\d{1,2})-(\d{1,2})[ T](\d{1,2}):(\d{2})(?::(\d{2}))?", _text(local))
    if not m or t <= 0:
        return None
    try:
        s = calendar.timegm(tuple(int(x or 0) for x in m.groups()) + (0, 0, 0)) - t
    except (ValueError, OverflowError):
        return None
    quarter = (abs(s) + 450) // 900 * 900
    return None if abs(s) > 15 * 3600 else -quarter if s < 0 else quarter


def normalize_base(raw):
    s = (raw or "").strip()
    if not s:
        return s
    if not s.lower().startswith(("http://", "https://")):
        s = "http://" + s
    s = s.split("?", 1)[0].rstrip("/")
    for suffix in ("/player_api.php", "/get.php", "/xmltv.php", "/c"):
        if s.lower().endswith(suffix):
            s = s[: -len(suffix)]
    return s.rstrip("/")


def xtream_from_link(link):
    """http://host:port/get.php?username=U&password=P -> (server, user, pass) oder None."""
    u = urlparse(link.strip())
    if not u.path.endswith("get.php"):
        return None
    q = parse_qs(u.query)
    user, pw = (q.get("username") or [""])[0], (q.get("password") or [""])[0]
    if not user or not pw:
        return None
    return "%s://%s" % (u.scheme or "http", u.netloc), user, pw


class Xtream(object):
    def __init__(self, server, user, password):
        self.base = normalize_base(server)
        self.user, self.password = user.strip(), password.strip()
        self.shift = None                   # so weit geht die Uhr des Anbieters vor (für vergangene Sendungen)
        self.form = 0                       # die Form der Archiv-Adresse, die bei ihm zuletzt ging

    def api(self, action=None, **extra):
        q = {"username": self.user, "password": self.password}
        if action:
            q["action"] = action
        q.update(extra)
        return json.loads(_get(self.base + "/player_api.php?" + urlencode(q)).decode("utf-8", "replace"))

    def authenticate(self):
        d = self.api()
        info = d.get("user_info") if isinstance(d, dict) else None
        # Üblich ist 1; manche Panels schreiben true oder nennen nur den Zustand des Zugangs
        if not isinstance(info, dict) or not (str(info.get("auth")).lower() in ("1", "true") or info.get("auth") is None and info.get("status")):
            raise IOError("Anmeldung fehlgeschlagen – Server/Benutzer/Passwort prüfen")
        return info

    @staticmethod
    def _items(d):
        if isinstance(d, list):
            return d
        if isinstance(d, dict):
            return list(d.values())
        return []

    def live_channels(self):
        cats = dict((_text(c.get("category_id")), _text(c.get("category_name")))
                    for c in self._items(self.api("get_live_categories")) if isinstance(c, dict))
        out = []
        for s in self._items(self.api("get_live_streams")):
            stream = _text(s.get("stream_id")) if isinstance(s, dict) else ""
            if not stream:
                continue
            cid, num = _text(s.get("category_id")) or None, _text(s.get("num"))
            out.append(Channel(
                stream, _text(s.get("name"))[:300], LIVE, cid, cats.get(cid),
                _text(s.get("epg_channel_id")) or None, _text(s.get("stream_icon")) or None,
                int(num) if num.isdigit() else None, archive=archive_days(s),
            ))
        return out

    # ------------------------------------------------------------ Kategorien, Filme, Serien
    _CAT_ACTIONS = {"LIVE": "get_live_categories", "MOVIE": "get_vod_categories", "SERIES": "get_series_categories"}

    def categories(self, kind="LIVE"):
        """-> [(id, name)] in Anbieter-Reihenfolge"""
        out = []
        for c in self._items(self.api(self._CAT_ACTIONS[kind])):
            if isinstance(c, dict) and _text(c.get("category_id")):
                out.append((_text(c.get("category_id")), _text(c.get("category_name")) or "Ohne Namen"))
        return out

    def movies(self, category_id):
        """Filme einer Kategorie -> [Channel(kind=MOVIE, extension=…)]"""
        out = []
        for s in self._items(self.api("get_vod_streams", category_id=category_id)):
            if isinstance(s, dict) and _text(s.get("stream_id")):
                out.append(Channel(_text(s.get("stream_id")), _text(s.get("name"))[:300], MOVIE, str(category_id), None,
                                   None, _text(s.get("stream_icon")) or None, None, None, _text(s.get("container_extension")) or "mp4"))
        return out

    def series(self, category_id):
        """Serien einer Kategorie -> [(series_id, name)]"""
        out = []
        for s in self._items(self.api("get_series", category_id=category_id)):
            if isinstance(s, dict) and _text(s.get("series_id")):
                out.append((_text(s.get("series_id")), _text(s.get("name"))[:300]))
        return out

    def episodes(self, series_id):
        """-> [(season, number, title, episode_id, extension)] sortiert"""
        info = self.api("get_series_info", series_id=series_id)
        eps = info.get("episodes") if isinstance(info, dict) else None
        out = []
        groups = eps.items() if isinstance(eps, dict) else enumerate(eps) if isinstance(eps, list) else []
        for season, lst in groups:
            for e in [lst] if isinstance(lst, dict) else lst if isinstance(lst, list) else []:
                if not isinstance(e, dict) or not _text(e.get("id")):
                    continue
                try:
                    num = int(e.get("episode_num") or 0)
                except (TypeError, ValueError):
                    num = 0
                try:
                    sea = int(e.get("season") or season or 0)
                except (TypeError, ValueError):
                    sea = 0
                out.append((sea, num, _text(e.get("title"))[:300], _text(e.get("id")), _text(e.get("container_extension")) or "mp4"))
        return sorted(out, key=lambda x: (x[0], x[1]))

    def short_epg(self, stream_id, limit=30):
        """Programm direkt vom Anbieter (ohne StreamDock-Konto): [{start, stop, title, desc}]"""
        r = self.api("get_short_epg", stream_id=stream_id, limit=limit)
        out, now, seen = [], int(time.time()), set()
        for e in self._items(r.get("epg_listings") if isinstance(r, dict) else None):
            try:
                start, stop = int(e.get("start_timestamp") or 0), int(e.get("stop_timestamp") or 0)
            except (AttributeError, TypeError, ValueError, OverflowError):
                continue
            title = _plain(e.get("title"))
            if now < stop < 4102444800 and (start, title) not in seen:           # manche Anbieter schicken alles doppelt
                seen.add((start, title))
                out.append({"start": start, "stop": stop, "title": title, "desc": _plain(e.get("description"))[:400]})
        return sorted(out, key=lambda x: x["start"])

    # ------------------------------------------------------------ Vergangene Sendungen
    def past_shows(self, stream_id, days=None):
        """Was der Anbieter von diesem Sender gespeichert hat, älteste zuerst: [{start, stop, title, desc, past}].
        days: so viele Tage hebt er auf; None = die Senderliste stammt noch von einem älteren Plugin – dann sagt es das Programm."""
        r = self.api("get_simple_data_table", stream_id=stream_id)
        now, rows, known = int(time.time()), {}, False
        for e in self._items(r.get("epg_listings") if isinstance(r, dict) else None):
            try:
                start, stop = int(e.get("start_timestamp") or 0), int(e.get("stop_timestamp") or 0)
            except (AttributeError, TypeError, ValueError, OverflowError):
                continue
            if not now - (days or 31) * 86400 <= start < stop <= now:
                continue
            shift = clock_shift(e.get("start"), start)
            self.shift = shift if shift is not None else self.shift
            has = _text(e.get("has_archive")) == "1"
            known = known or has
            title = _plain(e.get("title"))[:300]
            if title:
                rows[start] = (has, {"start": start, "stop": stop, "title": title, "desc": _plain(e.get("description"))[:400], "past": True})
        out = [p for _t, (has, p) in sorted(rows.items()) if has or not known]
        if days is None and not known:
            return []
        if not out:                                          # kein Programm: die letzten Tage in vollen Stunden
            first = now // 3600 * 3600
            for i in range(min(days or 1, 7) * 24, 0, -1):
                a = first - i * 3600
                h = time.localtime(a).tm_hour
                out.append({"start": a, "stop": a + 3600, "title": "%d bis %d Uhr" % (h, (h + 1) % 24), "desc": "", "past": True})
        return out

    def archive_urls(self, stream_id, start, minutes):
        """Die drei Formen, in denen Panels eine gespeicherte Sendung anbieten: HLS (darin kann man spulen), MPEG-TS, die ältere Adresse."""
        if self.shift is None:
            try:
                info = self.api().get("server_info")
                self.shift = clock_shift(info.get("time_now"), int(info.get("timestamp_now")))
            except Exception:
                pass
            if self.shift is None:                           # zur Not gilt die Zeitzone der Box
                self.shift = calendar.timegm(time.localtime()) - calendar.timegm(time.gmtime())
        at = time.strftime("%Y-%m-%d:%H-%M", time.gmtime(start + self.shift))
        stem = "%s/timeshift/%s/%s/%d/%s/%s" % (self.base, self.user, self.password, minutes, at, stream_id)
        return [stem + ".m3u8", stem + ".ts", "%s/streaming/timeshift.php?%s" % (self.base, urlencode(
            {"username": self.user, "password": self.password, "stream": stream_id, "start": at, "duration": minutes}))]

    def archive_open(self, stream_id, start, stop):
        """Adresse, unter der es diese Sendung wirklich gibt."""
        start -= start % 60
        urls = self.archive_urls(stream_id, start, max(1, (stop + RESERVE - start + 59) // 60))
        for n in range(len(urls)):
            k = (self.form + n) % len(urls)
            try:
                head = _get(urls[k], timeout=20, limit=65536 if k == 0 else 1024)
            except (IOError, OSError, ValueError):
                continue
            if b"#EXTINF" in head if k == 0 else head[:1] == b"\x47":
                self.form = k
                return urls[k]
        raise IOError("Diese Sendung hat dein Anbieter nicht (mehr) gespeichert.")

    def movie_url(self, stream_id, ext):
        return "%s/movie/%s/%s/%s.%s" % (self.base, self.user, self.password, stream_id, ext or "mp4")

    def episode_url(self, episode_id, ext):
        return "%s/series/%s/%s/%s.%s" % (self.base, self.user, self.password, episode_id, ext or "mp4")

    def live_url(self, stream_id, fmt="ts"):
        return "%s/live/%s/%s/%s.%s" % (self.base, self.user, self.password, stream_id, fmt)

    def xmltv_url(self):
        return "%s/xmltv.php?%s" % (self.base, urlencode({"username": self.user, "password": self.password}))


def m3u_channels(url):
    text = _get(url, timeout=180).decode("utf-8", "replace")
    return [c for c in parse_m3u(text.splitlines()) if c.kind == LIVE]
