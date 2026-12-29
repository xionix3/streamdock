"""
Abrufe des Servers: nur http und https.

Anbieter und Listen tragen auch normale Benutzer ein. Stünde darin „file:///…“, läse der Server ihnen seine eigenen Dateien vor,
samt Datenbank: urllib öffnet von Haus aus auch file:, ftp: und data:, ffmpeg kennt noch viel mehr.
"""
from __future__ import annotations

import urllib.request

# Mehr dürfen ffmpeg und ffprobe nicht öffnen, auch nicht aus einer Wiedergabeliste heraus
FFMPEG = ["-protocol_whitelist", "http,https,httpproxy,tcp,tls,crypto"]


def is_web(url) -> bool:
    return isinstance(url, str) and url.lower().startswith(("http://", "https://"))


def only_web() -> None:
    """Gilt ab jetzt für jedes urllib.request.urlopen in diesem Programm, auch nach einer Weiterleitung."""
    opener = urllib.request.OpenerDirector()
    for handler in (urllib.request.ProxyHandler, urllib.request.UnknownHandler, urllib.request.HTTPHandler, urllib.request.HTTPSHandler,
                    urllib.request.HTTPDefaultErrorHandler, urllib.request.HTTPRedirectHandler, urllib.request.HTTPErrorProcessor):
        opener.add_handler(handler())
    urllib.request.install_opener(opener)


only_web()
