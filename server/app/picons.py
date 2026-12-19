"""
Picons für Enigma2-Boxen: Senderlogo des Anbieters holen und als echtes PNG in Picon-Größe liefern
(transparent, Logo zentriert). Enigma2 lädt Picons nur als PNG/SVG – viele Anbieter liefern JPEG oder
riesige Bilder; die Box selbst kann ohne Zusatzpakete nicht umwandeln.
"""
from __future__ import annotations

import hashlib
import io
import ipaddress
import os
import socket
import urllib.error
import urllib.parse
import urllib.request

MAX_BYTES = 2 * 1024 * 1024


class BadImage(Exception):
    """Die Adresse lieferte kein lesbares Bild."""
UA = "StreamDock-Sync/1.0 (Picons)"


def public_http_url(url: str) -> bool:
    """Nur http(s) zu öffentlichen Adressen – der Server soll nicht als Sprungbrett ins Heimnetz dienen."""
    try:
        p = urllib.parse.urlsplit(url)
    except ValueError:
        return False
    if p.scheme not in ("http", "https") or not p.hostname:
        return False
    try:
        infos = socket.getaddrinfo(p.hostname, p.port or (443 if p.scheme == "https" else 80), proto=socket.IPPROTO_TCP)
    except (OSError, ValueError):
        return False
    for info in infos:
        ip = ipaddress.ip_address(info[4][0].split("%")[0])
        if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved or ip.is_multicast or ip.is_unspecified:
            return False
    return bool(infos)


class _SafeRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not public_http_url(newurl):
            raise urllib.error.HTTPError(newurl, 403, "Weiterleitung nicht erlaubt", headers, fp)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch(url: str, check=public_http_url) -> bytes:
    if check is not None and not check(url):
        raise ValueError("Adresse nicht erlaubt")
    opener = urllib.request.build_opener(_SafeRedirect)
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "image/*"})
    with opener.open(req, timeout=12) as r:
        data = r.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise ValueError("Logo zu groß")
    return data


def render(data: bytes, w: int = 220, h: int = 132) -> bytes:
    """Logo -> PNG w×h, transparent, Logo mit etwas Rand zentriert (auch kleine Logos werden vergrößert)."""
    from PIL import Image
    Image.MAX_IMAGE_PIXELS = 25_000_000
    im = Image.open(io.BytesIO(data))
    im.load()
    im = im.convert("RGBA")
    box = im.getchannel("A").getbbox()          # durchsichtige Ränder weg
    if box:
        im = im.crop(box)
    if im.width < 2 or im.height < 2:
        raise ValueError("leeres Logo")
    pad = max(2, int(min(w, h) * 0.06))
    scale = min((w - 2 * pad) / im.width, (h - 2 * pad) / im.height)
    size = (max(1, int(round(im.width * scale))), max(1, int(round(im.height * scale))))
    im = im.resize(size, Image.LANCZOS)
    canvas = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    canvas.paste(im, ((w - size[0]) // 2, (h - size[1]) // 2), im)
    out = io.BytesIO()
    canvas.save(out, "PNG", optimize=True)
    return out.getvalue()


def cached(cache_dir: str, url: str, w: int, h: int, fetcher=fetch) -> bytes:
    key = hashlib.sha1(("%s|%d|%d" % (url, w, h)).encode("utf-8")).hexdigest()
    path = os.path.join(cache_dir, key + ".png")
    if os.path.exists(path):
        with open(path, "rb") as fh:
            return fh.read()
    data = fetcher(url)
    try:
        png = render(data, w, h)
    except ImportError:
        raise
    except Exception as e:
        raise BadImage(str(e))
    os.makedirs(cache_dir, exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "wb") as fh:
        fh.write(png)
    os.replace(tmp, path)
    return png
