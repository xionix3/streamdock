# -*- coding: utf-8 -*-
"""
Picons für die IPTV-Sender der StreamDock-Senderlisten: Senderlogo des Anbieters -> PNG im Picon-Ordner der Box.
Dann zeigen Infoleiste, Senderliste und EPG die Logos wie bei Satelliten-Sendern.

- Dateiname nach der Service-Referenz: 1_0_1_<SID>_<TSID>_7D0_A0000_0_0_0.png (gilt für jeden Player-Typ, siehe
  getPiconName in OpenPLi: nach "4097_…" wird "1_0_1_…" gesucht).
- Mit StreamDock-Konto wandelt der eigene Server jedes Logo in ein echtes PNG um (die Box kann JPEG nicht umwandeln);
  ohne Konto werden nur Logos genommen, die schon PNG sind.
- Nur eigene Picons werden ersetzt oder gelöscht (Liste in picons.json).
"""
from __future__ import absolute_import

import json
import os
import time
from concurrent.futures import ThreadPoolExecutor

import sdbouquets
import sdupdate

CANDIDATES = ["/media/hdd/picon", "/media/usb/picon", "/media/mmc/picon", "/usr/share/enigma2/picon", "/picon"]
DEFAULT_DIR = "/usr/share/enigma2/picon"
MIN_FREE = 20 * 1024 * 1024
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
MAX_BYTES = 600 * 1024
RETRY_SECONDS = 3 * 86400       # Logos, die nicht gingen, erst nach ein paar Tagen wieder versuchen


def picon_name(stream_id):
    sid, tsid = sdbouquets.ids_for(stream_id)
    return "1_0_1_%X_%X_%X_%X_0_0_0" % (sid, tsid, sdbouquets.ONID, sdbouquets.NAMESPACE)


def _has_png(d):
    try:
        return any(f.endswith(".png") for f in os.listdir(d))
    except OSError:
        return False


def choose_dir(active=None, search=None):
    """
    Ordner, in dem Enigma2 Picons sucht. Wichtig: Hat die Box schon Picons, muss es genau dieser Ordner sein –
    Enigma2 bleibt beim ersten Ordner, in dem es ein Picon gefunden hat.
    active/search: aus Components.Renderer.Picon.piconLocator (auf der Box), sonst bekannte Orte.
    """
    if active and os.path.isdir(active):
        return active.rstrip("/")
    for d in (search or []):
        if os.path.isdir(d) and _has_png(d):
            return d.rstrip("/")
    for d in CANDIDATES:
        if os.path.isdir(d) and _has_png(d):
            return d
    for d in CANDIDATES:
        if os.path.isdir(d):
            return d
    return DEFAULT_DIR


def _manifest_path(state_dir):
    return os.path.join(state_dir or sdupdate.STATE_DIR, "picons.json")


def load_manifest(state_dir=None):
    try:
        with open(_manifest_path(state_dir), encoding="utf-8") as fh:
            return json.load(fh)
    except Exception:
        return {"dir": None, "files": {}}


def save_manifest(m, state_dir=None):
    path = _manifest_path(state_dir)
    if not os.path.isdir(os.path.dirname(path)):
        os.makedirs(os.path.dirname(path))
    with open(path + ".tmp", "w", encoding="utf-8") as fh:
        json.dump(m, fh)
    os.rename(path + ".tmp", path)


def wanted(state_dir=None):
    """{Picon-Name: Logo-Adresse} für alle Sender in den Senderlisten (aus epgmap.json und catalog.json)."""
    m = sdupdate.load_epgmap(state_dir) or {}
    ids = [str(i) for i, _ref in m.get("items", [])]
    if not ids:
        return {}
    _meta, chans, _cat = sdupdate.load_catalog_fast(state_dir)
    logos = dict((c.stream_id, c.logo) for c in chans if getattr(c, "logo", None))
    return dict((picon_name(i), logos[i]) for i in ids if logos.get(i))


def _download(url):
    try:
        from urllib.request import Request, urlopen
    except ImportError:  # pragma: no cover
        from urllib2 import Request, urlopen
    req = Request(url, headers={"User-Agent": "StreamDock-Enigma2"})
    data = urlopen(req, timeout=10).read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise IOError("Logo zu groß")
    return data


def make_fetcher(account=None):
    """-> fetch(url) -> PNG-Bytes oder None. Mit Konto wandelt der eigene Server um, sonst nur fertige PNGs."""
    if account is not None:
        return lambda url: account.picon(url)

    def direct(url):
        data = _download(url)
        return data if data.startswith(PNG_MAGIC) else None
    return direct


def _write(path, data):
    tmp = path + ".sdtmp"
    with open(tmp, "wb") as fh:
        fh.write(data)
    os.rename(tmp, path)


def _free_bytes(d):
    try:
        st = os.statvfs(d)
        return st.f_bavail * st.f_frsize
    except (OSError, AttributeError):
        return MIN_FREE * 10


def sync(fetch, picon_dir, state_dir=None, limit=600, workers=4, now=None):
    """
    Picons anlegen/erneuern/aufräumen. -> {"dir", "new", "kept", "removed", "failed"}
    Nur Dateien aus der eigenen Liste werden überschrieben oder gelöscht.
    """
    want = wanted(state_dir)
    man = load_manifest(state_dir)
    files = dict(man.get("files") or {})
    now = now or time.time()
    # Logos, die nicht gingen: {Name: [Adresse, Zeitpunkt]} – bei neuer Adresse gleich, sonst nach RETRY_SECONDS wieder
    # versuchen (war nur das Netz weg, fehlten die Picons sonst für immer). Ältere Einträge ohne Zeitpunkt: jetzt.
    failed = dict((n, f) for n, f in (man.get("failed") or {}).items()
                  if isinstance(f, list) and len(f) == 2 and 0 <= now - f[1] < RETRY_SECONDS)
    old_dir = man.get("dir")
    stats = {"dir": picon_dir, "new": 0, "kept": 0, "removed": 0, "failed": 0}
    if not want and not files:
        return stats                         # nichts zu tun – keinen Ordner anlegen
    # eigene Picons im alten Ordner aufräumen, wenn der Ordner gewechselt hat
    if old_dir and old_dir != picon_dir:
        for name in list(files):
            try:
                os.remove(os.path.join(old_dir, name + ".png"))
            except OSError:
                pass
        files = {}
    if not os.path.isdir(picon_dir):
        os.makedirs(picon_dir)
    if _free_bytes(picon_dir) < MIN_FREE:
        raise IOError("Zu wenig Speicher im Picon-Ordner %s" % picon_dir)
    for name in [n for n in files if n not in want]:
        try:
            os.remove(os.path.join(picon_dir, name + ".png"))
        except OSError:
            pass
        files.pop(name, None)
        stats["removed"] += 1
    todo = []
    for name, url in want.items():
        path = os.path.join(picon_dir, name + ".png")
        if files.get(name) == url and os.path.exists(path):
            stats["kept"] += 1
        elif os.path.exists(path) and name not in files:
            stats["kept"] += 1               # fremdes Picon (z. B. eigenes Paket) nicht überschreiben
        elif failed.get(name, [None])[0] == url:
            stats["failed"] += 1
        else:
            todo.append((name, url, path))
    todo = todo[:limit]

    def one(job):
        name, url, path = job
        try:
            data = fetch(url)
            if not data or not data.startswith(PNG_MAGIC):
                return name, url, False
            _write(path, data)
            return name, url, True
        except Exception:
            return name, url, False

    with ThreadPoolExecutor(max_workers=workers) as pool:
        for name, url, ok in pool.map(one, todo):
            if ok:
                files[name] = url
                failed.pop(name, None)
                stats["new"] += 1
            else:
                failed[name] = [url, int(now)]
                stats["failed"] += 1
    failed = dict((n, u) for n, u in failed.items() if n in want)
    save_manifest({"dir": picon_dir, "files": files, "failed": failed}, state_dir)
    return stats
