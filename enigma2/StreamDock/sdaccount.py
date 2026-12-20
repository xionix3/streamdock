# -*- coding: utf-8 -*-
"""
StreamDock-Konto auf der Box: Anmeldung am eigenen Sync-Server, Anbieter und Favoriten aus dem Konto,
Fernsehprogramm (XMLTV) vom Server und Plugin-Updates. Nur Standardbibliothek.
"""
from __future__ import annotations

import json
import os
import socket
import ssl
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import Request, urlopen

import sdcore

USER_AGENT = "StreamDock-Enigma2/1.0"


def box_name():
    """'Enigma2 sf8008' o. ä. (nur ASCII – geht in einen HTTP-Header)."""
    model = ""
    for p in ("/proc/stb/info/vumodel", "/proc/stb/info/model", "/proc/stb/info/boxtype", "/etc/hostname"):
        try:
            with open(p) as fh:
                model = fh.read().strip()
            if model:
                break
        except OSError:
            continue
    name = "Enigma2 " + (model or socket.gethostname() or "Box")
    return "".join(ch if 32 <= ord(ch) < 127 else "-" for ch in name)[:60]


def normalize(url):
    s = (url or "").strip().rstrip("/")
    if s and not s.lower().startswith(("http://", "https://")):
        s = "https://" + s
    return s


class AccountError(IOError):
    def __init__(self, code, message):
        IOError.__init__(self, message)
        self.code = code


class Account(object):
    def __init__(self, server, token=None, device=None):
        self.base = normalize(server)
        self.token = token
        self.device = device or box_name()

    # ------------------------------------------------------------ HTTP
    def _open(self, req, timeout):
        try:
            return urlopen(req, timeout=timeout)
        except URLError as e:
            # Ältere Boxen haben oft veraltete Zertifikatslisten
            if isinstance(getattr(e, "reason", None), ssl.SSLError):
                ctx = ssl.create_default_context()
                ctx.check_hostname = False
                ctx.verify_mode = ssl.CERT_NONE
                return urlopen(req, timeout=timeout, context=ctx)
            raise

    def call(self, method, path, body=None, timeout=60):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        headers = {"User-Agent": USER_AGENT, "X-Device": self.device, "Accept": "application/json"}
        if data is not None:
            headers["Content-Type"] = "application/json"
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        req = Request(self.base + path, data=data, headers=headers, method=method)
        try:
            with self._open(req, timeout) as r:
                raw = r.read()
        except HTTPError as e:
            try:
                detail = json.loads(e.read().decode("utf-8", "replace")).get("detail")
            except Exception:
                detail = None
            if e.code == 401:
                raise AccountError(401, detail or "Nicht (mehr) angemeldet – im Plugin neu anmelden")
            where = "StreamDock-Server %s%s" % (self.base, path.split("?", 1)[0])
            if e.code in (404, 405) and not isinstance(detail, str):
                raise AccountError(e.code, "%s antwortet HTTP %d – unter dieser Adresse läuft kein StreamDock-Server. "
                                           "Tipp: im Heimnetz direkt http://<IP des Servers>:8787 eintragen." % (where, e.code))
            raise AccountError(e.code, "%s: %s" % (where, detail if isinstance(detail, str) else "HTTP %d" % e.code))
        except URLError as e:
            raise AccountError(0, "StreamDock-Server %s nicht erreichbar: %s" % (self.base, getattr(e, "reason", e)))
        return json.loads(raw.decode("utf-8", "replace")) if raw else {}

    # ------------------------------------------------------------ Konto
    def check(self):
        """Antwortet hier wirklich ein StreamDock-Server?"""
        r = self.call("GET", "/api/v1/health")
        if not isinstance(r, dict) or r.get("service") != "streamdock-sync":
            raise AccountError(0, "Unter %s antwortet kein StreamDock-Server" % self.base)
        return r

    def login(self, username, password):
        self.check()
        r = self.call("POST", "/api/v1/auth/login", {"username": username.strip(), "password": password, "device": self.device})
        self.token = r["token"]
        return self.token

    def redeem(self, code):
        """Einladung eines angemeldeten Geräts einlösen (Mit Handy anmelden) -> Sitzung wie nach login()."""
        self.check()
        r = self.call("POST", "/api/v1/auth/redeem", {"code": code, "device": self.device})
        self.token = r["token"]
        return self.token

    def me(self):
        return self.call("GET", "/api/v1/me")

    def set_expiry(self, source_id, expires_at):
        """Abo gültig bis (Unix-Sekunden, None = Eintrag löschen) für den eigenen Zugang -> Anbieter wie in me()."""
        return self.call("PUT", "/api/v1/sources/%s/expiry" % quote(str(source_id), safe=""), {"expiresAt": expires_at})

    def change_password(self, old, new, logout_others=False):
        """Eigenes Konto-Passwort ändern. Andere Geräte bleiben angemeldet, außer logout_others."""
        try:
            self.call("POST", "/api/v1/me/password", {"old": old, "new": new, "logoutOthers": bool(logout_others)})
        except AccountError as e:
            if e.code in (400, 422, 429):     # Meldung ohne Server-Adresse davor
                raise AccountError(e.code, str(e).split(": ", 1)[-1])
            raise

    def favorites(self):
        return self.favorites_blob()[1]

    def favorites_blob(self):
        """-> (Version, Favoriten im App-Format)"""
        r = self.call("GET", "/api/v1/data/favorites") or {}
        data = r.get("data")
        return int(r.get("version") or 0), data if isinstance(data, dict) else {}

    def xmltv_url(self, hours=72):
        """Programm vom Server (bereits zugeordnet) – Kanal-Kennung '<Stream-ID>@<Quelle>'."""
        return "%s/api/v1/epg/xmltv?%s" % (self.base, urlencode({"token": self.token or "", "hours": hours}))

    def favorites_version(self):
        """Stand der Favoriten im Konto (ändert sich, sobald ein Gerät etwas speichert)."""
        return int(((self.me().get("data") or {}).get("favorites") or {}).get("version") or 0)

    def edit_favorites(self, change):
        """
        Favoriten im Konto ändern: change(data) bearbeitet die Daten (App-Format) und gibt ein Ergebnis zurück;
        None = nichts zu speichern. Speichert ein anderes Gerät gleichzeitig, wird neu geladen und wiederholt.
        """
        for _ in range(4):
            cur = self.call("GET", "/api/v1/data/favorites") or {}
            data = cur.get("data") if isinstance(cur.get("data"), dict) else {}
            data.setdefault("version", 1)
            data.setdefault("groups", [])
            data.setdefault("favorites", [])
            data.setdefault("smartLists", [])
            result = change(data)
            if result is None:
                return None
            try:
                self.call("PUT", "/api/v1/data/favorites", {"baseVersion": int(cur.get("version") or 0), "data": data})
                return result
            except AccountError as e:
                if e.code != 409:
                    raise
        raise AccountError(409, "Favoriten wurden gerade woanders geändert – bitte nochmal versuchen")

    def add_favorites(self, channels, group, source_id=None):
        """Sender zu einer Gruppe hinzufügen (gleiches Format wie die Apps). -> (hinzugefügt, schon vorhanden)"""
        import uuid
        counts = [0, 0]

        def change(data):
            counts[0] = counts[1] = 0
            favs = data["favorites"]
            same = [f for f in favs if isinstance(f, dict) and f.get("group") == group and (f.get("kind") or "LIVE") == "LIVE"]
            keys = set(f.get("anchorKey") or sdcore.normalize(f.get("label") or "").key for f in same)
            pos = max([f.get("position") or 0 for f in same] + [-1]) + 1
            for c in channels:
                if c.norm.key in keys:
                    counts[1] += 1
                    continue
                keys.add(c.norm.key)
                favs.append({
                    "id": str(uuid.uuid4()), "kind": "LIVE", "label": c.name, "anchorKey": c.norm.key,
                    "slotKey": c.norm.slot_key, "epgId": c.epg_id or None, "categoryKey": c.category_key,
                    "quality": c.norm.quality, "lastStreamId": c.stream_id, "position": pos,
                    "group": group, "presetId": None, "lastSource": source_id,
                })
                pos += 1
                counts[0] += 1
            if not counts[0]:
                return None
            if group not in data["groups"]:
                data["groups"].append(group)
            return True

        self.edit_favorites(change)
        return counts[0], counts[1]

    def add_favorite(self, channel, group, source_id=None):
        """-> "added" | "exists" """
        added, _ = self.add_favorites([channel], group, source_id)
        return "added" if added else "exists"

    def remove_favorites(self, group, favorites):
        """Favoriten (sdcore.Favorite aus favorites_from_app) aus einer Gruppe entfernen. -> Anzahl"""
        ids = set(f.id for f in favorites if f.id)
        labels = set(f.label for f in favorites if not f.id)
        removed = [0]

        def change(data):
            keep = []
            for f in data["favorites"]:
                gone = isinstance(f, dict) and f.get("group") == group and (f.get("kind") or "LIVE") == "LIVE" and \
                    ((f.get("id") and f.get("id") in ids) or (not f.get("id") and f.get("label") in labels))
                if not gone:
                    keep.append(f)
            removed[0] = len(data["favorites"]) - len(keep)
            if not removed[0]:
                return None
            data["favorites"] = keep
            return True

        self.edit_favorites(change)
        return removed[0]

    # ------------------------------------------------------------ Fernsehprogramm
    def epg_search(self, query, limit=150):
        """Sendungen (Titel/Beschreibung), die noch laufen oder kommen: [{s, i, start, stop, title, desc}]"""
        return self.call("GET", "/api/v1/epg/search?" + urlencode({"q": query, "limit": limit})) or []

    def epg_channel(self, source_id, stream_id, hours=36):
        """[{start, stop, title, desc}]"""
        return self.call("GET", "/api/v1/epg/channel?" + urlencode({"s": source_id, "i": stream_id, "hours": hours})) or []

    def epg_channels(self, source_id, stream_ids, hours=36):
        """
        Programm mehrerer Sender für das EPG der Box: {stream_id: [[start, stop, title, desc], …]}.
        Ältere Server ohne Sammelabfrage: Sender einzeln abfragen.
        """
        ids = [str(x) for x in stream_ids]
        out = {}
        try:
            for k in range(0, len(ids), 100):
                part = ids[k:k + 100]
                r = self.call("GET", "/api/v1/epg/channels?" + urlencode({"s": source_id, "ids": ",".join(part), "hours": hours}))
                if isinstance(r, dict):
                    out.update(r)
            return out
        except AccountError as e:
            if e.code not in (404, 405):
                raise
        for i in ids:
            progs = self.epg_channel(source_id, i, hours)
            if progs:
                out[i] = [[p["start"], p["stop"], p.get("title") or "", p.get("desc") or ""] for p in progs]
        return out

    def epg_nownext(self, source_id, stream_ids):
        """{stream_id: [[start, stop, title], …]} (höchstens 2 je Sender)"""
        out = {}
        ids = [str(x) for x in stream_ids]
        for k in range(0, len(ids), 150):
            part = ids[k:k + 150]
            r = self.call("GET", "/api/v1/epg/nownext?" + urlencode({"s": source_id, "ids": ",".join(part)}))
            if isinstance(r, dict):
                out.update(r)
        return out

    # ------------------------------------------------------------ Plugin-Updates
    def update_info(self, build):
        r = self.call("GET", "/api/v1/update/enigma2?build=%d" % int(build))
        return r if r.get("available") else None

    def picon(self, url, w=220, h=132):
        """Senderlogo als fertiges Picon-PNG vom eigenen Server (wandelt JPEG usw. um)."""
        try:
            from urllib.parse import urlencode
        except ImportError:  # pragma: no cover
            from urllib import urlencode
        headers = {"User-Agent": USER_AGENT, "X-Device": self.device, "Authorization": "Bearer " + (self.token or "")}
        req = Request(self.base + "/api/v1/picon?" + urlencode({"url": url, "w": w, "h": h}), headers=headers)
        with self._open(req, 30) as r:
            return r.read(2 * 1024 * 1024)

    def download_update(self, dest):
        headers = {"User-Agent": USER_AGENT, "X-Device": self.device, "Authorization": "Bearer " + (self.token or "")}
        req = Request(self.base + "/api/v1/update/enigma2/file", headers=headers)
        tmp = dest + ".part"
        with self._open(req, 300) as r, open(tmp, "wb") as out:
            while True:
                chunk = r.read(65536)
                if not chunk:
                    break
                out.write(chunk)
        os.rename(tmp, dest)
        return dest


def pick_source(me, wanted_id):
    """Gewählten Anbieter aus /me – sonst den ersten."""
    sources = me.get("sources") or []
    for s in sources:
        if s.get("id") == wanted_id:
            return s
    return sources[0] if sources else None


def favorites_from_app(data):
    """Favoriten im App-Format (camelCase) -> (Gruppen-Reihenfolge, [sdcore.Favorite]) – nur Live-Sender."""
    favs = []
    for d in data.get("favorites") or []:
        if not isinstance(d, dict) or (d.get("kind") or "LIVE") != "LIVE":
            continue
        label = d.get("label") or ""
        anchor = d.get("anchorKey") or ""
        slot = d.get("slotKey")
        quality = d.get("quality") or "UNKNOWN"
        if not anchor:
            # In der Verwaltung per Name angelegt: Schlüssel aus dem Namen
            n = sdcore.normalize(label)
            anchor, slot = n.key, slot or n.slot_key
            if quality == "UNKNOWN":
                quality = n.quality
        favs.append(sdcore.Favorite(
            id=d.get("id"), kind="LIVE", label=label, anchor_key=anchor, slot_key=slot, epg_id=d.get("epgId"),
            category_key=d.get("categoryKey"), quality=quality, last_stream_id=d.get("lastStreamId"),
            position=d.get("position") or 0, group=d.get("group") or "Favoriten", preset_id=d.get("presetId"),
        ))
    order = [g for g in (data.get("groups") or []) if any(f.group == g for f in favs)]
    order += sorted(set(f.group for f in favs) - set(order))
    return order, favs
