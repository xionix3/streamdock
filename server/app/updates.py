"""
App-Updates über den eigenen Server: Der Server holt die neuesten Dateien aus den GitHub-Releases von
StreamDock und reicht sie an angemeldete Geräte weiter (Android-APK, Windows-MSI, Linux-deb, Enigma2-ipk).
Ein GitHub-Token ist optional (höheres Abfragelimit bzw. für ein privates Repository, STREAMDOCK_UPDATE_REPO).
"""
from __future__ import annotations

import json
import logging
import os
import re
import threading
import time
import urllib.parse
import urllib.error
import urllib.request
from typing import Dict, Optional

from . import db

log = logging.getLogger("streamdock.updates")

REPO = os.environ.get("STREAMDOCK_UPDATE_REPO", "xionix3/StreamDock")
API = os.environ.get("STREAMDOCK_GITHUB_API", "https://api.github.com")
INTERVAL = int(os.environ.get("STREAMDOCK_UPDATE_INTERVAL", str(2 * 3600)))
ASSETS = {
    "android": "StreamDock.apk",
    "windows": "StreamDock-Windows-Setup.msi",
    "linux": "StreamDock-Linux-amd64.deb",
    "enigma2": "StreamDock-enigma2.ipk",
}

_lock = threading.Lock()
_wake = threading.Event()


def data_dir() -> str:
    return os.path.dirname(os.path.abspath(os.environ.get("STREAMDOCK_DB", "/data/streamdock.db")))


def update_dir() -> str:
    d = os.path.join(data_dir(), "updates")
    os.makedirs(d, exist_ok=True)
    return d


def token_path() -> str:
    return os.path.join(data_dir(), "github-token")


def token() -> str:
    t = os.environ.get("STREAMDOCK_GITHUB_TOKEN", "").strip()
    if t:
        return t
    try:
        with open(token_path(), encoding="utf-8") as fh:
            return fh.read().strip()
    except OSError:
        return ""


def set_token(value: str) -> None:
    p = token_path()
    if not value:
        if os.path.exists(p):
            os.remove(p)
        return
    fd = os.open(p, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as fh:
        fh.write(value.strip().encode("utf-8", "ignore").decode())


class _DropAuthOnRedirect(urllib.request.HTTPRedirectHandler):
    """GitHub leitet Downloads an einen Speicherdienst weiter – dorthin darf der Token nicht mit."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        new = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new is not None and urllib.parse.urlparse(newurl).netloc != urllib.parse.urlparse(req.full_url).netloc:
            new.remove_header("Authorization")
        return new


_opener = urllib.request.build_opener(_DropAuthOnRedirect)


def _req(url: str, accept: str = "application/vnd.github+json"):
    h = {"Accept": accept, "User-Agent": "StreamDock-Sync", "X-GitHub-Api-Version": "2022-11-28"}
    t = token()
    if t:
        h["Authorization"] = "Bearer " + t
    return _opener.open(urllib.request.Request(url, headers=h), timeout=60)


def status() -> Dict:
    c = db.connect()
    try:
        r = c.execute("SELECT value FROM settings WHERE key = 'update_status'").fetchone()
    finally:
        c.close()
    st = json.loads(r[0]) if r else {}
    st["tokenSet"] = bool(token())
    return st


def _save(st: Dict) -> None:
    with db.tx() as c:
        c.execute("INSERT INTO settings (key, value) VALUES ('update_status', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                  (json.dumps(st),))


def build_of(tag: str) -> int:
    m = re.search(r"(\d+)$", tag or "")
    return int(m.group(1)) if m else 0


def _latest_release() -> Dict:
    """Neueste Veröffentlichung des (öffentlichen) Repositorys."""
    with _req("%s/repos/%s/releases/latest" % (API, REPO)) as resp:
        return json.loads(resp.read().decode("utf-8"))


def check_once() -> Dict:
    """Neueste Version holen (nur Dateien, die sich geändert haben)."""
    st = status()
    st.pop("tokenSet", None)
    st["checkedAt"] = int(time.time())
    try:
        rel = _latest_release()
        tag = rel.get("tag_name") or ""
        build = build_of(tag)
        files = dict(st.get("files") or {})
        for platform, name in ASSETS.items():
            # Wird die Datei bei GitHub gerade noch hochgeladen, gibt es sie erst beim nächsten Nachsehen
            asset = next((a for a in rel.get("assets") or [] if a.get("name") == name and a.get("state", "uploaded") == "uploaded"), None)
            if asset is None:
                continue
            have = files.get(platform) or {}
            path = os.path.join(update_dir(), "%s-%d%s" % (platform, build, os.path.splitext(name)[1]))
            if have.get("build") == build and os.path.exists(path):
                continue
            tmp = path + ".part"
            with _req(asset["url"], accept="application/octet-stream") as resp, open(tmp, "wb") as out:
                while True:
                    chunk = resp.read(1 << 16)
                    if not chunk:
                        break
                    out.write(chunk)
            os.replace(tmp, path)
            old = have.get("path")
            if old and old != path and os.path.exists(old):
                os.remove(old)
            files[platform] = {"build": build, "path": path, "name": name, "size": os.path.getsize(path)}
        st.update(build=build, tag=tag, files=files, notes=(rel.get("body") or "")[:2000], error=None)
    except Exception as e:  # Netzwerk, Token, GitHub
        log.warning("Update-Prüfung: %s", e)
        st["error"] = str(e)
    _save(st)
    return st


def latest(platform: str) -> Optional[Dict]:
    f = (status().get("files") or {}).get(platform)
    if f and os.path.exists(f.get("path", "")):
        return f
    return None


MIN_GAP = int(os.environ.get("STREAMDOCK_UPDATE_MIN_GAP", "20"))   # Sekunden zwischen zwei Prüfungen


def _loop() -> None:
    time.sleep(int(os.environ.get("STREAMDOCK_UPDATE_DELAY", "60")))
    while True:
        gap = MIN_GAP - (time.time() - int(status().get("checkedAt") or 0))
        if gap > 0:
            time.sleep(gap)
        if _lock.acquire(blocking=False):
            try:
                check_once()
            except Exception:
                log.exception("Update-Prüfung fehlgeschlagen")
            finally:
                _lock.release()
        _wake.wait(INTERVAL)
        _wake.clear()


POKE_AFTER = int(os.environ.get("STREAMDOCK_UPDATE_POKE", "120"))


def poke() -> None:
    """Ein Gerät fragt nach Updates: ist die letzte Prüfung älter als 2 Minuten, gleich neu bei GitHub nachsehen."""
    if time.time() - int(status().get("checkedAt") or 0) > POKE_AFTER:
        _wake.set()


def start() -> None:
    if os.environ.get("STREAMDOCK_UPDATES", "1") == "0":
        return
    threading.Thread(target=_loop, name="updates", daemon=True).start()


def check_now() -> None:
    _wake.set()


def notify() -> None:
    """Der Build meldet eine neue Version: gleich nachsehen (höchstens alle MIN_GAP Sekunden, siehe _loop)."""
    _wake.set()
