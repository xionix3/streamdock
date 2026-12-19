# -*- coding: utf-8 -*-
"""
Plugin-Updates ohne eigenen Sync-Server: direkt aus den öffentlichen GitHub-Releases von StreamDock.
Gleiche Schnittstelle wie sdaccount.Account (update_info, download_update), damit plugin.py beide gleich behandelt.
"""
import json
import os
import re
import ssl

try:
    from urllib.request import Request, urlopen
    from urllib.error import URLError
except ImportError:  # pragma: no cover
    from urllib2 import Request, urlopen, URLError

REPO = "xionix3/StreamDock"
API = "https://api.github.com"
ASSET = "StreamDock-enigma2.ipk"
USER_AGENT = "StreamDock-Enigma2/1.0"


def build_of(tag):
    """'v1.2.205' -> 205"""
    m = re.search(r"(\d+)$", tag or "")
    return int(m.group(1)) if m else 0


def parse_release(rel):
    """GitHub-Release (JSON) -> (Build, Download-Adresse der ipk) oder (0, None)."""
    if not isinstance(rel, dict) or rel.get("draft") or rel.get("prerelease"):
        return 0, None
    for a in rel.get("assets") or []:
        if a.get("name") == ASSET and a.get("browser_download_url"):
            return build_of(rel.get("tag_name")), a["browser_download_url"]
    return 0, None


class GitHubUpdates(object):
    def __init__(self, repo=REPO, api=API):
        self.repo = repo
        self.api = api.rstrip("/")
        self._url = None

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

    def latest(self):
        req = Request("%s/repos/%s/releases/latest" % (self.api, self.repo),
                      headers={"User-Agent": USER_AGENT, "Accept": "application/vnd.github+json"})
        with self._open(req, 30) as r:
            return parse_release(json.loads(r.read().decode("utf-8")))

    def update_info(self, build):
        new, url = self.latest()
        self._url = url
        if not url:
            return None
        return {"available": new > int(build), "build": new}

    def download_update(self, dest):
        url = self._url or self.latest()[1]
        if not url:
            raise IOError("Kein Plugin-Paket im neuesten Release gefunden")
        req = Request(url, headers={"User-Agent": USER_AGENT})
        tmp = dest + ".part"
        with self._open(req, 300) as r, open(tmp, "wb") as out:
            while True:
                chunk = r.read(65536)
                if not chunk:
                    break
                out.write(chunk)
        os.rename(tmp, dest)
        return dest
