# -*- coding: utf-8 -*-
"""
Ende-zu-Ende-Test des Enigma2-Aktualisierungslaufs gegen einen lokalen Fake-Xtream-Server:
Woche 1 anlegen, Woche 2 mit umbenannten Sendern und neuen IDs -> Senderlisten bleiben gleich.
"""
import json
import os
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlparse

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "enigma2", "StreamDock"))
import sdupdate  # noqa: E402

CATS = [{"category_id": "1", "category_name": "AT| Österreich"}, {"category_id": "2", "category_name": "DE| Sky Sport"},
        {"category_id": "3", "category_name": "NFL"}]
WEEK1 = [
    (101, "AT: ORF 1 HD", "1", "orf1.at"), (102, "AT: ORF 2 HD", "1", "orf2.at"), (103, "AT: ServusTV HD", "1", "servustv.at"),
    (201, "|DE| SKY SPORT 1 HD", "2", "skysport1.de"), (202, "|DE| SKY SPORT 2 HD", "2", "skysport2.de"),
    (301, "NFL  | 01 - 1pm Chiefs vs Broncos", "3", None), (302, "NFL  | 02 - 4pm Rams vs Seahawks", "3", None),
]
WEEK2 = [
    (1101, "|AT| ORF 1 ᴴᴰ", "1", "orf1.at"), (1102, "|AT| ORF2 FHD", "1", "orf2.at"), (1103, "|AT| SERVUS TV FHD", "1", "servustv.at"),
    (1201, "DE: Sky Sport 1 FHD", "2", "skysport1.de"), (1202, "DE: Sky Sport 2 FHD", "2", "skysport2.de"),
    (1301, "NFL  | 01 - TNF Bills @ Jets", "3", None), (1302, "NFL  | 02 -", "3", None),
]
current = {"streams": WEEK1}


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        u = urlparse(self.path)
        q = parse_qs(u.query)
        action = (q.get("action") or [None])[0]
        if u.path != "/player_api.php":
            self.send_response(404); self.end_headers(); return
        if action is None:
            body = {"user_info": {"auth": 1, "status": "Active"}, "server_info": {}}
        elif action == "get_live_categories":
            body = CATS
        elif action == "get_live_streams":
            body = [{"num": i + 1, "name": n, "stream_id": sid, "category_id": cat, "epg_channel_id": epg, "stream_icon": ""}
                    for i, (sid, n, cat, epg) in enumerate(current["streams"])]
        else:
            body = []
        data = json.dumps(body).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(data)


def bouquet(e2, name):
    with open(os.path.join(e2, "userbouquet.streamdock_%s.tv" % name), encoding="utf-8") as fh:
        return [l for l in fh.read().splitlines() if l.startswith("#SERVICE")]


def main():
    srv = HTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    tmp = tempfile.mkdtemp()
    e2, epg, state = (os.path.join(tmp, d) for d in ("e2", "epg", "state"))
    os.makedirs(e2)
    with open(os.path.join(e2, "bouquets.tv"), "w") as fh:
        fh.write('#NAME Bouquets (TV)\n#SERVICE 1:7:1:0:0:0:0:0:0:0:FROM BOUQUET "userbouquet.favourites.tv" ORDER BY bouquet\n')
    settings = {"source": "xtream", "server": "127.0.0.1:%d" % srv.server_port, "username": "u", "password": "p",
                "groups": ["Österreich", "Sky Sport"], "custom": "NFL=nfl", "quality": "FHD", "stype": "4097", "epg": True}
    fails = []

    s1 = sdupdate.run(settings, state, e2, epg)
    at1, sky1, nfl1 = bouquet(e2, "osterreich"), bouquet(e2, "sky_sport"), bouquet(e2, "nfl")
    names = lambda lines: [l.rsplit(":", 1)[1] for l in lines]
    if names(at1) != ["ORF 1", "ORF 2", "ServusTV"]:
        fails.append("Woche 1 Österreich: %r" % names(at1))
    if names(sky1) != ["Sky Sport 1", "Sky Sport 2"]:
        fails.append("Woche 1 Sky Sport: %r" % names(sky1))
    if len(nfl1) != 2:
        fails.append("Woche 1 NFL: %r" % names(nfl1))
    if "%3a" not in at1[0] or "/live/u/p/101.ts" not in at1[0]:
        fails.append("Service-Zeile falsch: %s" % at1[0])
    idx = open(os.path.join(e2, "bouquets.tv")).read()
    if "userbouquet.favourites.tv" not in idx or idx.count("userbouquet.streamdock_") != 3:
        fails.append("bouquets.tv falsch:\n" + idx)
    if "orf1.at" not in open(os.path.join(epg, "streamdock.channels.xml")).read():
        fails.append("EPG-Zuordnung fehlt")

    # Woche 2: Anbieter baut um (neue IDs, andere Schreibweisen, neue Events)
    current["streams"] = WEEK2
    s2 = sdupdate.run(settings, state, e2, epg)
    at2, sky2 = bouquet(e2, "osterreich"), bouquet(e2, "sky_sport")
    if names(at2) != ["ORF 1", "ORF 2", "ServusTV"] or "/1101.ts" not in at2[0] or "/1103.ts" not in at2[2]:
        fails.append("Woche 2 Österreich: %r" % at2)
    if names(sky2) != ["Sky Sport 1", "Sky Sport 2"] or "/1201.ts" not in sky2[0]:
        fails.append("Woche 2 Sky Sport: %r" % sky2)
    if s2.get("missing"):
        fails.append("Woche 2: %d Favoriten verloren (%r)" % (s2["missing"], s2))
    if s2.get("added"):
        fails.append("Woche 2: Senderpaket wurde doppelt angelegt (%r)" % s2)

    srv.shutdown()
    print("Woche 1:", sdupdate.summary(s1))
    print("Woche 2:", sdupdate.summary(s2))
    for f in fails:
        print("FEHLER:", f)
    print("OK – Enigma2-Aktualisierung stabil" if not fails else "%d Fehler" % len(fails))
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
