# -*- coding: utf-8 -*-
"""
Senderlogos: herunterladen (Hintergrund) -> Datei-Zwischenspeicher -> mit ePicLoad in genau der Anzeigegröße
dekodieren (eigener Thread) -> dekodierte Bilder im Speicher halten. Vorbild: Bild-Pipeline des Jellyfin-Plugins.
"""
from __future__ import absolute_import

import hashlib
import os
import time
from collections import OrderedDict

CACHE_DIR = "/tmp/streamdock-logos"
MAX_BYTES = 600 * 1024
CACHE_BYTES = 32 * 1024 * 1024     # /tmp liegt im Arbeitsspeicher der Box – beim Blättern durch tausende Sender begrenzen
RETRY_SECONDS = 30 * 60            # nicht ladbares Logo: später nochmal (vielleicht war nur das Netz weg)
BG_ARGB = "#FF0d0f13"      # Ränder bei anderem Seitenverhältnis: durchsichtig


def _defer(fn, *args):
    from twisted.internet import threads
    return threads.deferToThread(fn, *args)


class PixCache(object):
    """Dekodierte Bilder nach (Datei, Breite, Höhe), begrenzt nach Pixelspeicher."""

    def __init__(self, budget=24 * 1024 * 1024):
        self.items = OrderedDict()
        self.used = 0
        self.budget = budget

    def get(self, key):
        ptr = self.items.get(key)
        if ptr is not None:
            self.items.pop(key)
            self.items[key] = ptr
        return ptr

    def put(self, key, ptr):
        if ptr is None or key in self.items:
            return
        self.items[key] = ptr
        self.used += key[1] * key[2] * 4
        while self.used > self.budget and len(self.items) > 1:
            old = next(iter(self.items))
            del self.items[old]
            self.used -= old[1] * old[2] * 4


class Decoder(object):
    """Ein paar ePicLoad-Instanzen; jede bekommt erst eine neue Datei, wenn sie fertig gemeldet hat."""

    def __init__(self, workers=2):
        self.idle, self.busy, self.queue, self.waiting = [], {}, [], {}
        try:
            from enigma import ePicLoad
        except ImportError:  # pragma: no cover
            ePicLoad = None
        self.loaders = []
        for _i in range(workers if ePicLoad is not None else 0):
            pl = ePicLoad()
            pl.setPara((1, 1, 1, 1, 0, 1, BG_ARGB))      # Seitenverhältnis halten, besser verkleinern
            pl.PictureData.get().append(lambda info, pl=pl: self._finished(pl))
            self.loaders.append(pl)
            self.idle.append(pl)

    def decode(self, path, w, h, callback):
        key = (path, w, h)
        if key in self.waiting:
            self.waiting[key].append(callback)
            return
        self.waiting[key] = [callback]
        self.queue.append(key)
        self._pump()

    def _pump(self):
        while self.idle and self.queue:
            key = self.queue.pop()          # zuletzt angefragt = gerade sichtbar
            pl = self.idle.pop()
            self.busy[id(pl)] = key
            try:
                failed = pl.startDecode(key[0], key[1], key[2], True)
            except Exception:
                failed = True
            if failed:
                self.busy.pop(id(pl), None)
                self.idle.append(pl)
                self._deliver(key, None)

    def _finished(self, pl):
        key = self.busy.pop(id(pl), None)
        try:
            ptr = pl.getData()
        except Exception:
            ptr = None
        self.idle.append(pl)
        if key is not None:
            self._deliver(key, ptr)
        self._pump()

    def _deliver(self, key, ptr):
        for cb in self.waiting.pop(key, []):
            try:
                cb(ptr)
            except Exception as e:  # pragma: no cover
                print("[StreamDock] Logo:", e)


_downloads = [0]


def _path_for(url):
    return os.path.join(CACHE_DIR, hashlib.md5(url.encode("utf-8")).hexdigest())


def _prune(limit=None):
    """Älteste Logos löschen, bis der Zwischenspeicher wieder höchstens drei Viertel der Grenze belegt."""
    limit = CACHE_BYTES if limit is None else limit
    files = []
    for f in os.listdir(CACHE_DIR):
        path = os.path.join(CACHE_DIR, f)
        try:
            st = os.stat(path)
            files.append((st.st_mtime, st.st_size, path))
        except OSError:
            continue
    total = sum(size for _, size, _ in files)
    if total <= limit:
        return
    for _, size, path in sorted(files):
        if total <= limit * 3 // 4:
            break
        try:
            os.remove(path)
            total -= size
        except OSError:
            pass


def _download(url, base):
    """Im Hintergrund: Logo laden, nur JPEG/PNG behalten (ePicLoad kann kein WebP/SVG)."""
    try:
        from urllib.request import Request, urlopen
    except ImportError:  # pragma: no cover
        from urllib2 import Request, urlopen
    if not os.path.isdir(CACHE_DIR):
        try:
            os.makedirs(CACHE_DIR)
        except OSError:
            pass
    req = Request(url, headers={"User-Agent": "Mozilla/5.0 StreamDock-Enigma2"})
    data = urlopen(req, timeout=8).read(MAX_BYTES + 1)
    if not data or len(data) < 64 or len(data) > MAX_BYTES:
        return None
    if data[:3] == b"\xff\xd8\xff":
        ext = ".jpg"
    elif data[:8] == b"\x89PNG\r\n\x1a\n":
        ext = ".png"
    else:
        return None
    with open(base + ".part", "wb") as fh:
        fh.write(data)
    os.rename(base + ".part", base + ext)
    _downloads[0] += 1
    if _downloads[0] % 50 == 0:
        _prune()
    return base + ext


class Logos(object):
    def __init__(self):
        self.cache = PixCache()
        self.decoder = None
        self.inflight = {}
        self.failed = {}            # Adresse -> Zeitpunkt

    def _cached_file(self, base):
        for ext in (".png", ".jpg"):
            if os.path.exists(base + ext):
                return base + ext
        return None

    def pixmap(self, url, w, h, callback=None):
        """Logo in genau w x h Bildpunkten. Sofort, wenn schon im Speicher – sonst None und später callback(ptr)."""
        if not url or not url.startswith("http") or time.time() - self.failed.get(url, 0) < RETRY_SECONDS:
            return None
        key = (url, int(w), int(h))
        ptr = self.cache.get(key)
        if ptr is not None:
            return ptr

        def decoded(p):
            if p is not None:
                self.cache.put(key, p)
            if callback:
                callback(p)

        def have_file(path):
            if not path:
                self.failed[url] = time.time()
                if callback:
                    callback(None)
                return
            if self.decoder is None:
                self.decoder = Decoder()
            if not self.decoder.loaders:
                return
            self.decoder.decode(path, int(w), int(h), decoded)

        base = _path_for(url)
        path = self._cached_file(base)
        if path:
            have_file(path)
            return None
        if base in self.inflight:
            self.inflight[base].append(have_file)
            return None
        self.inflight[base] = [have_file]

        def done(p):
            for cb in self.inflight.pop(base, []):
                cb(p)

        _defer(_download, url, base).addCallbacks(done, lambda err: done(None))
        return None


_logos = [None]


def logos():
    if _logos[0] is None:
        _logos[0] = Logos()
    return _logos[0]
