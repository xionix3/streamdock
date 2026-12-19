# -*- coding: utf-8 -*-
"""Enigma2 mit StreamDock-Konto: Favoriten-Gruppen aus dem Konto -> Senderlisten, Programm vom eigenen Server."""
import json
import os
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlparse

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "enigma2", "StreamDock"))
import base64  # noqa: E402
import time  # noqa: E402

import sdaccount  # noqa: E402
import sdbox  # noqa: E402
import sdupdate  # noqa: E402

PORT = {}
STREAMS = [(1101, "|AT| ORF 1 FHD", "orf1.at"), (1102, "|AT| ORF2 FHD", "orf2.at"), (1201, "DE: Sky Sport 1 FHD", None),
           (1301, "|AT| SERVUS TV HD", None)]
FAVS = {"version": 1, "groups": ["Sport", "Österreich"], "favorites": [
    {"id": "f1", "kind": "LIVE", "label": "ORF 1", "anchorKey": "at orf 1", "quality": "FHD", "lastStreamId": "101", "position": 1, "group": "Österreich"},
    {"id": "f2", "kind": "LIVE", "label": "ORF 2", "anchorKey": "at orf 2", "lastStreamId": "102", "position": 2, "group": "Österreich"},
    {"id": "f3", "kind": "LIVE", "label": "Sky Sport 1", "anchorKey": "de sky sport 1", "position": 0, "group": "Sport"},
    {"id": "f4", "kind": "LIVE", "label": "ServusTV", "anchorKey": "", "position": 0, "group": "Österreich"},
    {"id": "f5", "kind": "MOVIE", "label": "Film", "anchorKey": "film", "position": 0, "group": "Filme"},
]}
seen = {}
STORE = {"version": 3, "conflict": False}
NOW = int(time.time())
PROGS = {"1101": [[NOW - 600, NOW + 1200, "ZIB"], [NOW + 1200, NOW + 4800, "Tagesschau extra"]]}


def b64(t):
    return base64.b64encode(t.encode()).decode()


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_PUT(self):
        n = int(self.headers.get("Content-Length") or 0)
        body = json.loads(self.rfile.read(n) or b"{}")
        if self.headers.get("Authorization") != "Bearer tok":
            return self.send(401, {"detail": "Sitzung abgelaufen"})
        if self.path == "/api/v1/data/favorites":
            if STORE["conflict"]:
                # Ein anderes Gerät war schneller
                STORE["conflict"] = False
                STORE["version"] += 1
            if body.get("baseVersion") != STORE["version"]:
                return self.send(409, {"version": STORE["version"], "data": FAVS})
            FAVS.clear()
            FAVS.update(body["data"])
            STORE["version"] += 1
            return self.send(200, {"version": STORE["version"]})
        self.send(404, {})

    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        body = json.loads(self.rfile.read(n) or b"{}")
        if self.path == "/api/v1/auth/login":
            seen["device"] = body.get("device")
            if body.get("password") != "geheim":
                return self.send(401, {"detail": "Benutzername oder Passwort falsch"})
            return self.send(200, {"token": "tok", "user": {"username": "patrick"}})
        if self.path == "/api/v1/auth/redeem":
            if body.get("code") != "EINLADUNG":
                return self.send(401, {"detail": "Einladung ungültig oder abgelaufen"})
            seen["redeem_device"] = body.get("device")
            return self.send(200, {"token": "tok", "user": {"username": "patrick"}})
        if self.path == "/api/v1/me/password":
            if body.get("old") != "geheim":
                return self.send(400, {"detail": "Bisheriges Passwort stimmt nicht"})
            seen["password"] = (body.get("new"), body.get("logoutOthers"))
            self.send_response(204)
            self.end_headers()
            return
        self.send(404, {})

    def do_GET(self):
        u = urlparse(self.path)
        if u.path == "/api/v1/health":
            return self.send(200, {"ok": True, "service": "streamdock-sync"})
        if u.path.startswith("/api/"):
            if self.headers.get("Authorization") != "Bearer tok":
                return self.send(401, {"detail": "Sitzung abgelaufen"})
            if u.path == "/api/v1/me":
                return self.send(200, {"user": {"displayName": "Patrick"}, "data": {"favorites": {"version": STORE["version"]}}, "sources": [
                    {"id": "src1", "name": "Mein Anbieter", "type": "xtream", "server": "http://127.0.0.1:%d" % PORT["p"],
                     "username": "u", "password": "p", "m3uUrl": ""}]})
            if u.path == "/api/v1/data/favorites":
                return self.send(200, {"version": STORE["version"], "data": FAVS})
            qq = parse_qs(u.query)
            if u.path == "/api/v1/epg/search":
                word = qq["q"][0].lower()
                return self.send(200, [{"s": "src1", "i": i, "start": p[0], "stop": p[1], "title": p[2], "desc": "Text"}
                                       for i, ps in PROGS.items() for p in ps if word in p[2].lower()] +
                                 [{"s": "fremd", "i": "1101", "start": NOW, "stop": NOW + 60, "title": "Tagesschau fremd", "desc": ""}])
            if u.path == "/api/v1/epg/channels":
                if STORE.get("old_server"):
                    return self.send(404, {"detail": "Not Found"})
                ids = qq["ids"][0].split(",")
                return self.send(200, dict((i, [p + ["Text"] for p in PROGS[i]]) for i in ids if i in PROGS))
            if u.path == "/api/v1/epg/channel":
                return self.send(200, [{"start": p[0], "stop": p[1], "title": p[2], "desc": "Text"} for p in PROGS.get(qq["i"][0], [])])
            if u.path == "/api/v1/epg/nownext":
                ids = qq["ids"][0].split(",")
                return self.send(200, dict((i, PROGS[i]) for i in ids if i in PROGS))
            if u.path == "/api/v1/picon":
                logo = qq["url"][0]
                seen.setdefault("picons", []).append(logo)
                if logo.endswith("1201.jpg"):
                    return self.send(415, {"detail": "Kein lesbares Bild"})
                data = b"\x89PNG\r\n\x1a\n" + logo.encode()
                self.send_response(200)
                self.send_header("Content-Type", "image/png")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)
                return
            if u.path == "/api/v1/update/enigma2":
                b = int(parse_qs(u.query).get("build", ["0"])[0])
                return self.send(200, {"available": b < 50, "build": 50})
            return self.send(404, {})
        q = parse_qs(u.query)
        action = (q.get("action") or [None])[0]
        if action is None:
            return self.send(200, {"user_info": {"auth": 1}})
        if action == "get_live_categories":
            return self.send(200, [{"category_id": "1", "category_name": "AT"}])
        if action == "get_vod_categories":
            return self.send(200, [{"category_id": "10", "category_name": "Action"}, {"category_id": "11", "category_name": "Kids"}])
        if action == "get_vod_streams":
            return self.send(200, [{"stream_id": 502, "name": "Zorro", "container_extension": "mp4"},
                                   {"stream_id": 501, "name": "Alien", "container_extension": "mkv"}])
        if action == "get_series_categories":
            return self.send(200, [{"category_id": "20", "category_name": "Drama"}])
        if action == "get_series":
            return self.send(200, [{"series_id": 901, "name": "EN - Lost"}, {"series_id": 900, "name": "Dark"},
                                   {"series_id": 902, "name": "DE - Babylon Berlin"}])
        if action == "get_series_info":
            return self.send(200, {"episodes": {"1": [{"id": "7002", "episode_num": 2, "title": "Lügen", "season": 1, "container_extension": "mkv"},
                                                      {"id": "7001", "episode_num": 1, "title": "Geheimnisse", "season": 1}]}})
        if action == "get_short_epg":
            return self.send(200, {"epg_listings": [{"title": b64("Lokales Programm"), "description": b64("Info"),
                                                     "start_timestamp": str(NOW - 60), "stop_timestamp": str(NOW + 600)}]})
        return self.send(200, [{"stream_id": sid, "name": n, "category_id": "1", "epg_channel_id": e,
                                "stream_icon": ("http://logos.invalid/%d.jpg" % sid) if sid != 1301 else ""} for sid, n, e in STREAMS])


def names(path):
    with open(path, encoding="utf-8") as fh:
        return [l.rsplit(":", 1)[1] for l in fh.read().splitlines() if l.startswith("#SERVICE")]


def main():
    srv = HTTPServer(("127.0.0.1", 0), H)
    PORT["p"] = srv.server_port
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = "http://127.0.0.1:%d" % srv.server_port
    fails = []

    try:
        sdaccount.Account(base + "/falsch").login("patrick", "geheim")
        fails.append("falsche Adresse nicht erkannt")
    except sdaccount.AccountError as e:
        if "kein StreamDock-Server" not in str(e):
            fails.append("Hinweis bei falscher Adresse: %s" % e)
    acc = sdaccount.Account(base)
    try:
        acc.login("patrick", "falsch")
        fails.append("falsches Passwort angenommen")
    except sdaccount.AccountError as e:
        if e.code != 401:
            fails.append("401 erwartet: %r" % e)
    acc.login("patrick", "geheim")
    if acc.token != "tok" or not seen.get("device", "").startswith("Enigma2"):
        fails.append("Anmeldung: %r %r" % (acc.token, seen))
    if not acc.update_info(10) or acc.update_info(50):
        fails.append("Update-Prüfung")
    try:
        acc.change_password("falsch", "neues-pw")
        fails.append("falsches bisheriges Passwort angenommen")
    except sdaccount.AccountError as e:
        if str(e) != "Bisheriges Passwort stimmt nicht":
            fails.append("Meldung beim Passwort ändern: %r" % str(e))
    acc.change_password("geheim", "neues-pw", True)
    # Mit Handy anmelden: Empfänger der Box, Seite für die Handy-Kamera, Einladung bzw. Zugang vom Handy
    import sdpair
    from urllib.request import Request as _Req, urlopen as _open
    from urllib.error import HTTPError as _HErr
    rec = sdpair.Receiver("Wohnzimmer-Box", port=0)
    url = rec.start()

    def post(body):
        try:
            with _open(_Req(url.split("?")[0], data=json.dumps(body).encode(), headers={"Content-Type": "application/json"}), timeout=10) as r:
                return r.status, json.loads(r.read())
        except _HErr as e:
            return e.code, json.loads(e.read())
    with _open(url, timeout=10) as r:
        if "Wohnzimmer-Box" not in r.read().decode("utf-8"):
            fails.append("Seite für die Handy-Kamera")
    k = url.split("k=")[1]
    if post({"k": "falsch", "server": base, "invite": "EINLADUNG"})[0] != 403:
        fails.append("Empfänger: falscher Schlüssel angenommen")
    code, res = post({"k": k, "server": base, "invite": "NICHTS"})
    if code != 400 or "ungültig" not in res.get("error", ""):
        fails.append("Empfänger: ungültige Einladung: %r %r" % (code, res))
    code, res = post({"k": k, "server": base, "invite": "EINLADUNG"})
    if code != 200 or not rec.result or rec.result["token"] != "tok" or rec.result["server"] != base or seen.get("redeem_device") != "Wohnzimmer-Box":
        fails.append("Empfänger: Einladung einlösen: %r %r %r" % (code, res, rec.result))
    if post({"k": k, "server": base, "username": "patrick", "password": "geheim"})[0] != 409:
        fails.append("Empfänger: zweite Anmeldung")
    rec.stop()
    rec2 = sdpair.Receiver("Box", port=0)
    rec2.start()
    code, res = rec2.handle(json.dumps({"k": rec2.secret, "server": base, "username": "patrick", "password": "geheim"}).encode())
    if code != 200 or rec2.result["password"] != "geheim" or rec2.result["username"] != "patrick":
        fails.append("Empfänger: mit Zugang vom Handy: %r %r" % (code, rec2.result))
    rec2.stop()
    png = sdpair.qr_png(url, os.path.join(tempfile.mkdtemp(), "qr.png"), size=300)
    with open(png, "rb") as fh:
        if fh.read(8) != b"\x89PNG\r\n\x1a\n":
            fails.append("QR-Code als PNG")
    if seen.get("password") != ("neues-pw", True):
        fails.append("Passwort ändern: %r" % seen.get("password"))

    tmp = tempfile.mkdtemp()
    e2, epg = os.path.join(tmp, "e2"), os.path.join(tmp, "epg")
    os.makedirs(e2)
    with open(os.path.join(e2, "bouquets.tv"), "w") as fh:
        fh.write("#NAME Bouquets (TV)\n")
    st = sdupdate.run({"source": "account", "acc_server": base, "acc_token": "tok", "acc_source": "src1", "stype": "4097", "epg": True}, None, e2, epg)
    sport = names(os.path.join(e2, "userbouquet.streamdock_sport.tv"))
    at = names(os.path.join(e2, "userbouquet.streamdock_osterreich.tv"))
    if sport != ["Sky Sport 1"] or at != ["ORF 1", "ORF 2", "ServusTV"]:
        fails.append("Senderlisten aus dem Konto: %r %r" % (sport, at))
    with open(os.path.join(e2, "bouquets.tv"), encoding="utf-8") as fh:
        order = [l for l in fh.read().splitlines() if "streamdock" in l]
    if not order or "sport" not in order[0]:
        fails.append("Reihenfolge wie in der App (Sport zuerst): %r" % order)
    if os.path.exists(os.path.join(e2, "userbouquet.streamdock_filme.tv")):
        fails.append("Filme dürfen keine Senderliste werden")
    with open(os.path.join(epg, "streamdock.channels.xml"), encoding="utf-8") as fh:
        ch = fh.read()
    with open(os.path.join(epg, "streamdock.sources.xml"), encoding="utf-8") as fh:
        src = fh.read()
    if '"1101@src1"' not in ch or "/api/v1/epg/xmltv?token=tok" not in src:
        fails.append("EPG vom eigenen Server: %s / %s" % (ch[:200], src[:300]))
    if st.get("missing"):
        fails.append("nicht zugeordnet: %r" % st)

    # Ganze IPTV-Liste, Filme, Serien (Auswahl je Kategorie) + Senderliste für die Suche
    state = os.path.join(tmp, "state")
    sdupdate.save_selection({"LIVE": ["1"], "MOVIE": ["10"], "SERIES": ["20"]}, state)
    acc_settings = {"source": "account", "acc_server": base, "acc_token": "tok", "acc_source": "src1", "stype": "4097", "epg": True,
                    "vod_lang": "de", "series_limit": 2}
    st2 = sdupdate.run(acc_settings, state, e2, epg)
    iptv = names(os.path.join(e2, "userbouquet.streamdock_iptv_at.tv"))
    films = os.path.join(e2, "userbouquet.streamdock_filme_action.tv")
    series = os.path.join(e2, "userbouquet.streamdock_serien_drama.tv")
    if iptv[:2] != ["|AT| ORF 1 FHD", "|AT| ORF2 FHD"] or len(iptv) != 4:
        fails.append("ganze IPTV-Liste (Kategorie): %r" % iptv)
    if not os.path.exists(films) or names(films) != ["Alien", "Zorro"] or "/movie/u/p/501.mkv" not in open(films).read().replace("%3a", ":"):
        fails.append("Filme: %r" % (os.path.exists(films) and open(films).read()))
    if os.path.exists(os.path.join(e2, "userbouquet.streamdock_filme_kids.tv")):
        fails.append("nicht gewählte Film-Kategorie angelegt")
    stxt = open(series).read() if os.path.exists(series) else ""
    eps = ["S01E01 Geheimnisse", "S01E02 Lügen"]
    if names(series) != ["DE - Babylon Berlin"] + eps + ["Dark"] + eps or "1:64:2:" not in stxt or \
            "/series/u/p/7001.mp4" not in stxt.replace("%3a", ":"):
        fails.append("Serien (Deutsch zuerst, höchstens 2): %s" % stxt)
    cats = sdupdate.sort_categories([("1", "EN Series"), ("2", "Netflix"), ("3", "DE Serien"), ("4", "Amazon [DE]")], "de")
    if [c[1] for c in cats] != ["Amazon [DE]", "DE Serien", "Netflix", "EN Series"]:
        fails.append("Kategorien Deutsch zuerst: %r" % cats)
    if st2.get("favVersion") != 3:
        fails.append("Favoriten-Stand fehlt: %r" % st2)

    box = sdbox.Box(acc_settings, state)
    # Schnell geladene Senderliste = gleiche Aufbereitung und Verzeichnisse wie sdcore
    import sdcore
    ref_cat = sdcore.Catalog(box.channels)
    for attr in ("_id", "_key", "_slot", "_epg", "_cat", "_core"):
        a_, b_ = getattr(ref_cat, attr), getattr(box.catalog, attr)
        if set(a_) != set(b_):
            fails.append("schnelle Senderliste weicht ab: %s" % attr)
    for c in box.channels:
        n = sdcore.normalize(c.name)
        if (n.key, n.tokens, n.extra, n.quality, n.slot_key, n.event_text) != \
                (c.norm.key, c.norm.tokens, c.norm.extra, c.norm.quality, c.norm.slot_key, c.norm.event_text) or \
                c.category_key != sdcore.category_key(c.category_name):
            fails.append("Aufbereitung gespeichert != berechnet: %s" % c.name)
    # Bereich „Alle Sender“: gewählte Kategorien (Kennung aus der Senderliste) und Sterne für Favoriten
    chosen = box.chosen_categories()
    if [c for c, _ in chosen] != ["1"] or len(box.channels_of_category("1")) != 4:
        fails.append("gewählte Kategorien: %r" % chosen)
    if not [c.stream_id for c in box.channels if box.favorite_map().get(c.stream_id)]:
        fails.append("Favoriten-Sterne fehlen")
    # Umfang der Senderlisten: beides / nur Favoriten / nur gewählte Kategorien
    import glob

    def bouquets():
        return set(os.path.basename(f)[len("userbouquet.streamdock_"):-3] for f in glob.glob(os.path.join(e2, "userbouquet.streamdock_*.tv")))
    full = bouquets()
    sdupdate.run(dict(acc_settings, lists_mode="fav"), state, e2, epg)
    fav_only = bouquets()
    sdupdate.run(dict(acc_settings, lists_mode="cats"), state, e2, epg)
    cats_only = bouquets()
    sel_lists = set(b for b in full if b.startswith(("iptv_", "filme_", "serien_")))
    if not sel_lists or fav_only != full - sel_lists or cats_only != sel_lists:
        fails.append("Umfang: alle=%r nur Favoriten=%r nur Kategorien=%r" % (sorted(full), sorted(fav_only), sorted(cats_only)))
    sdupdate.run(acc_settings, state, e2, epg)
    # Picons für die Sender der Senderlisten (Server wandelt um), eigene Picons nicht überschreiben, aufräumen
    import sdpicons
    pdir = os.path.join(tmp, "picon")
    os.makedirs(pdir)
    orf2 = sdpicons.picon_name("1102")
    with open(os.path.join(pdir, orf2 + ".png"), "wb") as fh:
        fh.write(b"\x89PNG\r\n\x1a\neigenes")
    fetch = sdpicons.make_fetcher(sdaccount.Account(base, "tok"))
    p1 = sdpicons.sync(fetch, pdir, state)
    orf1 = os.path.join(pdir, sdpicons.picon_name("1101") + ".png")
    if not os.path.exists(orf1) or open(orf1, "rb").read() != b"\x89PNG\r\n\x1a\nhttp://logos.invalid/1101.jpg" or \
            open(os.path.join(pdir, orf2 + ".png"), "rb").read() != b"\x89PNG\r\n\x1a\neigenes" or p1["failed"] != 1:
        fails.append("Picons: %r %r" % (p1, sorted(os.listdir(pdir))))
    if sdpicons.picon_name("1101") != "1_0_1_44D_0_7D0_A0000_0_0_0":
        fails.append("Picon-Name: %s" % sdpicons.picon_name("1101"))
    n_calls = len(seen.get("picons", []))
    p2 = sdpicons.sync(fetch, pdir, state)
    if p2["new"] or len(seen["picons"]) != n_calls:
        fails.append("Picons beim zweiten Mal neu geholt: %r" % p2)
    sdupdate.save_selection({"LIVE": [], "MOVIE": [], "SERIES": []}, state)
    sdupdate.run(dict(acc_settings, lists_mode="fav"), state, e2, epg)
    m = sdupdate.load_epgmap(state)
    sdupdate.save_epgmap(sdupdate.Provider(source_id="src1", account=True), [("x", [])], state, "4097")
    p3 = sdpicons.sync(fetch, pdir, state)
    if p3["removed"] < 1 or os.path.exists(orf1) or not os.path.exists(os.path.join(pdir, orf2 + ".png")):
        fails.append("Picons aufräumen: %r" % p3)
    with open(os.path.join(state, "epgmap.json"), "w") as fh:
        json.dump(m, fh)
    sdupdate.save_selection({"LIVE": ["1"], "MOVIE": ["10"], "SERIES": ["20"]}, state)
    if sdpicons.choose_dir(None, [pdir + "/"]) != pdir:
        fails.append("Picon-Ordner mit vorhandenen Picons nicht gewählt")
    orig_dl = sdpicons._download
    sdpicons._download = lambda url: b"\xff\xd8\xff JPEG"
    if sdpicons.make_fetcher(None)("http://x/a.jpg") is not None:
        fails.append("ohne Konto JPEG als Picon übernommen")
    sdpicons._download = orig_dl
    # EPG der Box: Programm vom Server für die Sender der Senderlisten
    epg_items = sdupdate.box_epg(acc_settings, state)
    by_ref = dict(epg_items)
    orf_ref = [r for r in by_ref if r.startswith("4097:0:1:44D:")]
    if not orf_ref or [e[2] for e in by_ref[orf_ref[0]]] != ["ZIB", "Tagesschau extra"] or by_ref[orf_ref[0]][0][4] != "Text":
        fails.append("EPG für die Box: %r" % epg_items)
    STORE["old_server"] = True
    if len(sdupdate.box_epg(acc_settings, state)) != len(epg_items):
        fails.append("EPG für die Box mit älterem Server")
    STORE["old_server"] = False
    orf = [c.name for c in box.search_channels("orf")]
    if box.stale() or box.source_id != "src1" or orf != ["|AT| ORF 1 FHD", "|AT| ORF2 FHD"]:
        fails.append("Sendersuche: %r %r" % (box.stale(), orf))
    progs = box.search_programmes("tagesschau")
    if [(p["title"], c.stream_id) for p, c in progs] != [("Tagesschau extra", "1101")]:
        fails.append("Sendungssuche (nur eigene Quelle): %r" % progs)
    orf1 = box.by_id["1101"]
    nn = box.nownext([orf1, box.by_id["1102"]])
    if [p["title"] for p in nn.get("1101", [])] != ["ZIB", "Tagesschau extra"] or "1102" in nn:
        fails.append("Jetzt/danach: %r" % nn)
    if [p["title"] for p in box.programmes(orf1)] != ["ZIB", "Tagesschau extra"]:
        fails.append("Programm eines Senders")
    if not sdbox.when({"start": NOW - 60, "stop": NOW + 60}).startswith("läuft bis"):
        fails.append("Zeitangabe")
    if box.favorite_groups() != ["Sport", "Österreich"] or [c.name for c in box.group_channels("Österreich")] != \
            ["|AT| ORF 1 FHD", "|AT| ORF2 FHD", "|AT| SERVUS TV HD"]:
        fails.append("Favoriten-Gruppen auf der Box (A–Z): %r" % box.favorite_groups())
    # Selbst sortiert (in der App gezogen): eigene Reihenfolge auf der Box und in den Senderlisten
    # Gruppenwechsel aus dem Speicher: keine neue Server-Abfrage, bis die Favoriten älter als FAV_TTL sind
    hit = box.cached_group("Österreich")
    if hit is None or hit[1] != "Österreich" or [c.name for _, c in hit[2]] != [c.name for c in box.group_channels("Österreich")]:
        fails.append("Gruppe aus dem Speicher: %r" % (hit,))
    have, missing = box.nownext_cached([orf1, box.by_id["1102"]])
    if missing or set(have) != {"1101", "1102"}:
        fails.append("Jetzt/Danach aus dem Speicher: %r %r" % (sorted(have), missing))
    FAVS["customOrder"] = ["Österreich"]
    if [c.name for c in box.group_channels("Österreich")] != [c.name for _, c in hit[2]]:
        fails.append("Favoriten vor Ablauf schon neu geladen")
    box._fav = (box._fav[0] - sdbox.FAV_TTL - 1,) + box._fav[1:]          # Speicher abgelaufen
    if box.favorites_fresh() or box.cached_group("Österreich") is None:
        fails.append("abgelaufener Speicher: trotzdem sofort zeigen, aber als aufzufrischen melden")
    if not box.refresh_favorites() or not box.favorites_fresh():
        fails.append("Auffrischen im Hintergrund erkennt die geänderte Reihenfolge nicht")
    if box.refresh_favorites():
        fails.append("Auffrischen ohne Änderung meldet eine Änderung")
    # Zuordnungen werden gemerkt (auch „kein Sender“) und überstehen einen Neustart der Box-Sicht
    memo = box._memo
    if not memo.hits or not os.path.exists(memo.path):
        fails.append("Zuordnungen nicht gespeichert")
    memo.misses["test-ohne-sender"] = time.time()
    memo.dirty = True
    memo.save()
    again = sdbox.ResolveMemo(memo.path, memo.stamp)
    if again.hits != memo.hits or "test-ohne-sender" not in again.misses:
        fails.append("gespeicherte Zuordnungen nicht wieder geladen")
    newer = sdbox.ResolveMemo(memo.path, memo.stamp + 1)          # neue Senderliste: Treffer neu, Fehlschläge bleiben
    if newer.hits or "test-ohne-sender" not in newer.misses:
        fails.append("Zuordnungen nach neuer Senderliste: %r" % (sorted(newer.hits),))
    own = [c.name for c in box.group_channels("Österreich")]
    if own != ["|AT| SERVUS TV HD", "|AT| ORF 1 FHD", "|AT| ORF2 FHD"]:
        fails.append("eigene Reihenfolge auf der Box: %r" % own)
    sdupdate.run({"source": "account", "acc_server": base, "acc_token": "tok", "acc_source": "src1", "stype": "4097"}, None, e2, epg)
    at_own = names(os.path.join(e2, "userbouquet.streamdock_osterreich.tv"))
    if at_own != ["ServusTV", "ORF 1", "ORF 2"]:
        fails.append("eigene Reihenfolge in der Senderliste: %r" % at_own)
    del FAVS["customOrder"]
    box.invalidate_favorites()
    # Ausgeblendete Gruppe fehlt auf der Box, Erwachsenen-Gruppe nur mit Freigabe (Einstellung „adult“)
    FAVS["hiddenGroups"] = ["Sport"]
    FAVS["adultGroups"] = ["Österreich"]
    if box.favorite_groups(fresh=True) != ["Favoriten"]:
        fails.append("ausgeblendet/Erwachsene auf der Box: %r" % box.favorite_groups())
    box.settings["adult"] = True
    if box.favorite_groups() != ["Österreich"]:
        fails.append("Erwachsenen-Gruppe mit Freigabe: %r" % box.favorite_groups())
    box.settings["adult"] = False
    del FAVS["hiddenGroups"]
    sdupdate.run({"source": "account", "acc_server": base, "acc_token": "tok", "acc_source": "src1", "stype": "4097"}, None, e2, epg)
    if os.path.exists(os.path.join(e2, "userbouquet.streamdock_osterreich.tv")) or not os.path.exists(os.path.join(e2, "userbouquet.streamdock_sport.tv")):
        fails.append("Erwachsenen-Gruppe als Senderliste: %r" % sorted(os.listdir(e2)))
    FAVS["hiddenGroups"] = ["Sport"]
    sdupdate.run({"source": "account", "acc_server": base, "acc_token": "tok", "acc_source": "src1", "stype": "4097", "adult": True}, None, e2, epg)
    if not os.path.exists(os.path.join(e2, "userbouquet.streamdock_osterreich.tv")):
        fails.append("Erwachsenen-Gruppe mit Freigabe fehlt: %r" % sorted(os.listdir(e2)))
    del FAVS["hiddenGroups"], FAVS["adultGroups"]
    # Jugendschutz-PIN: gleiches Verfahren wie Pin.kt
    import hashlib
    stored = "s1:0011223344556677:" + hashlib.sha256(b"0011223344556677:1234").hexdigest()
    if not sdcore.pin_matches(stored, "1234") or not sdcore.pin_matches(stored, " 1234 ") or sdcore.pin_matches(stored, "4321") \
            or sdcore.pin_matches("kaputt", "1234") or sdcore.pin_matches(None, ""):
        fails.append("PIN-Prüfung")
    STORE["conflict"] = True
    sky = box.by_id["1201"]
    if box.add_favorite(sky, "Österreich") != "added" or box.add_favorite(sky, "Österreich") != "exists":
        fails.append("Favorit hinzufügen")
    new = [f for f in FAVS["favorites"] if f.get("lastStreamId") == "1201" and f["group"] == "Österreich"]
    if len(new) != 1 or new[0]["anchorKey"] != "de sky sport 1" or new[0]["position"] != 3 or new[0]["lastSource"] != "src1":
        fails.append("Favorit im App-Format: %r" % new)
    if box.account.favorites_version() != STORE["version"]:
        fails.append("Favoriten-Stand für den Abgleich")
    entries = dict((c.stream_id, f) for f, c in box.group_entries("Österreich"))
    if "1201" not in entries or box.remove_favorites("Österreich", [entries["1201"]]) != 1 or \
            any(f.get("lastStreamId") == "1201" and f["group"] == "Österreich" for f in FAVS["favorites"]):
        fails.append("Favorit im Konto entfernen")
    added, existed = box.add_favorites([box.by_id["1101"], box.by_id["1201"]], "Neu")
    if (added, existed) != (2, 0) or "Neu" not in FAVS["groups"] or box.add_favorites([box.by_id["1101"]], "Neu") != (0, 1):
        fails.append("mehrere Sender auf einmal: %r" % ((added, existed),))
    ref = box.ref(orf1)
    if not ref.startswith("4097:0:1:44D:0:7D0:A0000:0:0:0:http%3a//127.0.0.1") or not ref.endswith(":|AT| ORF 1 FHD"):
        fails.append("Service-Referenz: %s" % ref)
    if box.channel_from_ref(ref) is not orf1 or sdbox.parse_ref("1:0:19:283D:3FB:1:C00000:0:0:0:") is not None:
        fails.append("Sender aus Referenz")

    # Eigener Zugang (ohne Konto): Favoriten bleiben auf der Box, Programm direkt vom Anbieter
    local = {"source": "xtream", "server": base, "username": "u", "password": "p", "stype": "4097"}
    lstate = os.path.join(tmp, "local")
    lbox = sdbox.Box(local, lstate)
    if not lbox.stale():
        fails.append("ohne Senderliste muss neu geladen werden")
    lbox.refresh_catalog()
    if lbox.add_favorite(lbox.by_id["1301"], "Meine") != "added" or "Meine" not in lbox.favorite_groups():
        fails.append("Favorit lokal: %r" % lbox.favorite_groups())
    if [c.name for c in lbox.group_channels("Meine")] != ["|AT| SERVUS TV HD"]:
        fails.append("lokale Gruppe")
    mine = lbox.group_entries("Meine")
    if lbox.remove_favorites("Meine", [mine[0][0]]) != 1 or lbox.group_entries("Meine"):
        fails.append("lokal entfernen")
    # Erinnerungen (Hinweis)
    if not sdbox.add_hint("ref1", "ORF 1", "ZIB", NOW + 3600, 0, lstate) or sdbox.add_hint("ref1", "ORF 1", "ZIB", NOW + 3600, 0, lstate):
        fails.append("Erinnerung doppelt")
    if sdbox.due_hints(NOW, lstate) or len(sdbox.due_hints(NOW + 3560, lstate)) != 1 or sdbox.load_reminders(lstate):
        fails.append("Erinnerung fällig")
    if [p["title"] for p in lbox.programmes(lbox.by_id["1101"])] != ["Lokales Programm"] or lbox.search_programmes("x"):
        fails.append("Programm ohne Konto")

    try:
        sdupdate.run({"source": "account", "acc_server": base, "acc_token": "alt"}, None, e2, epg)
        fails.append("abgelaufene Anmeldung nicht erkannt")
    except sdaccount.AccountError as e:
        if e.code != 401:
            fails.append("401 erwartet: %r" % e)

    srv.shutdown()
    for f in fails:
        print("FEHLER:", f)
    if fails:
        sys.exit(1)
    print("OK – Enigma2 mit StreamDock-Konto")


if __name__ == "__main__":
    main()
