"""Tests für StreamDock Sync. Aufruf: python3 server/tests/test_server.py (braucht fastapi + httpx)."""
import hashlib
import json
import re
import os
import sqlite3
import sys
import tempfile
import threading
import time

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, ROOT)
TMP = tempfile.mkdtemp()
os.environ["STREAMDOCK_DB"] = os.path.join(TMP, "sd.db")
os.environ["STREAMDOCK_ADMIN_NETWORKS"] = "127.0.0.0/8,10.0.0.0/8"   # Test-Client kommt als 'testclient'
os.environ["STREAMDOCK_TRUSTED_PROXIES"] = "10.9.9.9"
os.environ["STREAMDOCK_EPG"] = "0"          # EPG-Dienst im Test nicht automatisch starten
os.environ["STREAMDOCK_UPDATES"] = "0"      # Update-Prüfung ebenso
os.environ["STREAMDOCK_ABO"] = "0"          # Abo-Erinnerungen ebenso

from fastapi.testclient import TestClient  # noqa: E402

from app import abo, db, epg, main, picons, security, updates  # noqa: E402
from app.security import totp_at  # noqa: E402
from app import sdcore as _sdcore, tv as _tv  # noqa: E402

_chs = [_sdcore.Channel(str(i), n, category_name=c) for i, n, c in [
    (1, "DE: Sky Sport 1 HD", "DE | Sport"), (2, "DE: Sky Sport 1 FHD", "DE | Sport"), (3, "AT: Sky Sport 1", "AT | Sport"),
    (4, "DE: Sky Sport 2 HD", "DE | Sport"), (5, "DE: Sky Sport 1 RAW", "DE | Sport"), (6, "DE: ZDF", "DE | Voll")]]
_alt = [c.stream_id for c in _tv.alternatives({"catalog": _sdcore.Catalog(_chs)}, _chs[0].norm.key, _chs[0].norm.slot_key,
                                               _chs[0].category_key, _chs[0].name)]
assert _alt[0] == "2" and "1" in _alt and "3" in _alt and "4" not in _alt and "6" not in _alt, _alt
# automatisches Umschalten nur auf denselben Sender: keine Suchtreffer wie „… :Sportsnet+ 14“ für „Sport1+“
_chs2 = [_sdcore.Channel(str(i), n, category_name=c) for i, n, c in [
    (7, "DE: SPORT1+ HD", "DE | Sport"), (8, "Eredivisie: PSV Eindhoven vs PEC Zwolle @ Dec 20 1:50 PM :Sportsnet+  14", "Events"),
    (9, "AT: SPORT1+", "AT | Sport")]]
_a2 = lambda strict: [c.stream_id for c in _tv.alternatives({"catalog": _sdcore.Catalog(_chs2)}, _chs2[0].norm.key,  # noqa: E731
                                                          _chs2[0].norm.slot_key, _chs2[0].category_key, _chs2[0].name, strict=strict)]
assert _a2(True) == ["7", "9"] and "8" in _a2(False), (_a2(True), _a2(False))

fails = []


def check(cond, msg):
    if not cond:
        fails.append(msg)


class Peer:
    """TestClient meldet sich als 'testclient' – für Netzwerkregeln eine echte IP vortäuschen."""

    def __init__(self, ip):
        self.ip = ip

    def __enter__(self):
        self.orig = main._client_ip
        main._client_ip = lambda request: self.ip
        return self

    def __exit__(self, *a):
        main._client_ip = self.orig


# ------------------------------------------------------------------ Attrappe: IPTV-Anbieter + epgshare01

def fake_provider():
    """Kleiner HTTP-Server: player_api.php, xmltv.php und ein epgshare01-Verzeichnis."""
    import gzip
    import json
    import threading
    import urllib.parse
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

    now = int(time.time())

    def t(x):
        return time.strftime("%Y%m%d%H%M%S +0000", time.gmtime(x))

    def xml(channels, progs):
        out = ['<?xml version="1.0" encoding="UTF-8"?>', '<!DOCTYPE tv SYSTEM "xmltv.dtd">', "<tv>"]
        for cid, name in channels:
            out.append('<channel id="%s"><display-name>%s</display-name></channel>' % (cid, name))
        for cid, title in progs:
            out.append('<programme start="%s" stop="%s" channel="%s"><title>%s</title><desc>Beschreibung</desc></programme>'
                       % (t(now - 600), t(now + 3000), cid, title))
            out.append('<programme start="%s" stop="%s" channel="%s"><title>Danach</title></programme>' % (t(now + 3000), t(now + 6600), cid))
            out.append('<programme start="%s" stop="%s" channel="%s"><title>Alt</title></programme>' % (t(now - 9 * 86400), t(now - 9 * 86400 + 60), cid))
        out.append("</tv>")
        return "\n".join(out).encode("utf-8")

    streams = [
        {"stream_id": 101, "name": "DE: Das Erste HD", "category_id": "1", "epg_channel_id": ""},
        {"stream_id": 102, "name": "AT: ORF 1 FHD", "category_id": "2", "epg_channel_id": "orf1.at"},
        {"stream_id": 103, "name": "DE: ZDF", "category_id": "1", "epg_channel_id": None},
        {"stream_id": 104, "name": "DE: RTL", "category_id": "1"},
        {"stream_id": 105, "name": "DE: Unbekannt 77", "category_id": "1"},
        {"stream_id": 106, "name": "AT: ORF 2 HD", "category_id": "2"},
        {"stream_id": 107, "name": "Nachtprogramm Spezial", "category_id": "3"},
    ]
    files = {
        "/xmltv.php": xml([("orf1.at", "ORF 1")], [("orf1.at", "ZIB")]),
        "/epgshare/epg_ripper_DE1.xml.gz": gzip.compress(xml(
            [("Das.Erste.HD.de", "Das Erste HD"), ("ZDF.HD.de", "ZDF HD"), ("RTL.HD.de", "RTL HD"), ("ORF1.HD.at", "ORF 1")],
            [("Das.Erste.HD.de", "Tagesschau"), ("ZDF.HD.de", "heute"), ("RTL.HD.de", "Punkt 12")])),
        "/epgshare/epg_ripper_AT1.xml.gz": gzip.compress(xml([("ORF2.at", "ORF 2")], [])),
        "/epgshare/": b'<a href="epg_ripper_DE1.xml.gz">x</a><a href="epg_ripper_AT1.xml.gz">x</a><a href="epg_ripper_DE_SPORT1.xml.gz">x</a>',
    }

    live_hits = []
    live_body = [None]                      # echter Transport-Stream für „Ton umwandeln“ (sonst 20 leere Pakete)

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            qs = dict(urllib.parse.parse_qsl(u.query))
            if u.path == "/player_api.php":
                if qs.get("username") != "oma_x":
                    body = b'{"user_info":{"auth":0}}'
                elif not qs.get("action"):
                    # Kontoinfo: Abo läuft in 20 Tagen ab
                    body = json.dumps({"user_info": {"auth": 1, "status": "Active", "exp_date": str(now + 20 * 86400)},
                                       "server_info": {}}).encode()
                elif qs.get("action") == "get_live_categories":
                    body = json.dumps([{"category_id": "1", "category_name": "DE | Vollprogramm"},
                                       {"category_id": "2", "category_name": "AT | Österreich"},
                                       {"category_id": "3", "category_name": "XXX | Erwachsene"}]).encode()
                else:
                    body = json.dumps(streams).encode()
            elif u.path.startswith("/live/"):
                live_hits.append(u.path)
                body = live_body[0] or (b"\x47" + b"\x00" * 187) * 20
            elif u.path in files:
                body = files[u.path]
            else:
                self.send_response(404); self.end_headers(); return
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
    srv.live_hits = live_hits
    srv.live_body = live_body
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, "http://127.0.0.1:%d" % srv.server_address[1]


def fake_github():
    """GitHub-API-Attrappe: Release mit Dateien, Download leitet auf einen anderen Host um (ohne Token!)."""
    import json
    import threading
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    seen = {}

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            port = self.server.server_address[1]
            if self.path.endswith("/releases/latest"):
                ok = self.headers.get("Authorization") == "Bearer ghp_test"
                body = json.dumps({"tag_name": "build-42", "body": "Neu: alles", "assets": [
                    {"name": "StreamDock.apk", "url": "http://127.0.0.1:%d/asset/apk" % port},
                    {"name": "StreamDock-Windows-Setup.msi", "url": "http://127.0.0.1:%d/asset/msi" % port},
                ]}).encode() if ok else b'{"message":"Bad credentials"}'
                self.send_response(200 if ok else 401)
            elif self.path.startswith("/asset/"):
                self.send_response(302)
                self.send_header("Location", "http://localhost:%d/s3/%s" % (port, self.path.rsplit("/", 1)[1]))
                self.end_headers()
                return
            elif self.path.startswith("/s3/"):
                seen[self.path] = self.headers.get("Authorization")
                body = b"APKDATA" if self.path.endswith("apk") else b"MSIDATA!"
                self.send_response(400 if self.headers.get("Authorization") else 200)
            else:
                self.send_response(404); self.end_headers(); return
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, "http://127.0.0.1:%d" % srv.server_address[1], seen


def only_local(real):
    """Im Test keine echten Server ansprechen."""
    def opener(req, *a, **kw):
        url = req.full_url if hasattr(req, "full_url") else req
        if not url.startswith("http://127.0.0.1:"):
            raise OSError("im Test gesperrt: " + url)
        return real(req, *a, **kw)
    return opener


def code_now(secret, offset=0):
    return totp_at(secret, int(time.time() // 30) + offset)


def run():
    with TestClient(main.app) as web, Peer("127.0.0.1"):
        H = {"X-StreamDock-Admin": "1"}
        check(web.get("/api/v1/health").json()["ok"], "health")
        setup_code = open(os.path.join(TMP, "setup-code.txt")).read().strip()

        st = web.get("/api/admin/state").json()
        check(st["setupRequired"] is True and st["user"] is None, "setup nötig: %r" % st)
        check(web.post("/api/admin/setup/start", json={"setupCode": "FALSCH"}).status_code == 403, "falscher Setup-Code")
        r = web.post("/api/admin/setup/start", json={"setupCode": setup_code}).json()
        secret = r["secret"]
        check(r["uri"].startswith("otpauth://totp/"), "otpauth-URI")
        bad = web.post("/api/admin/setup/finish", json={"setupCode": setup_code, "username": "patrick-admin",
                                                         "password": "sehr-geheim-123", "code": "000000"})
        check(bad.status_code == 400, "falscher TOTP bei Einrichtung")
        ok = web.post("/api/admin/setup/finish", json={"setupCode": setup_code, "username": "patrick-admin",
                                                        "password": "sehr-geheim-123", "code": code_now(secret)})
        check(ok.status_code == 200 and main.ADMIN_COOKIE in ok.cookies, "Einrichtung: %s %s" % (ok.status_code, ok.text))
        check(not os.path.exists(os.path.join(TMP, "setup-code.txt")), "Setup-Code-Datei gelöscht")
        check(web.post("/api/admin/setup/start", json={"setupCode": setup_code}).status_code in (403, 409), "Setup nur einmal")
        check(web.get("/api/admin/state").json()["user"]["username"] == "patrick-admin", "eingeloggt nach Setup")
        ui = web.get("/api/admin/state").headers.get("X-StreamDock-UI")
        js = web.get("/admin/admin.js").text
        check(ui and len(ui) == 12 and ('const UI_HASH = "%s"' % ui) in js, "Oberflächen-Kennung %r" % ui)
        page = web.get("/admin").text
        check(('/admin/admin.js?v=%s"' % ui) in page and 'rel="icon"' in page, "admin.js mit Versions-Kennung (Proxy-Cache), Symbol im Tab")
        check(web.get("/admin/favicon.png").headers.get("content-type") == "image/png", "Symbol der Verwaltung")
        check(('/tv/tv.js?v=%s"' % ui) in web.get("/tv").text and web.get("/tv/favicon.png").status_code == 200, "TV-Seite versioniert")
        root = web.get("/", follow_redirects=False)
        check(root.status_code in (302, 307) and root.headers.get("location") == "/tv", "Startseite = Fernsehen, Verwaltung unter /admin")
        check('name="sd-admin" content="1"' in web.get("/tv").text, "Weg zur Verwaltung auf /tv nur mit Admin-Anmeldung (hier angemeldet)")
        anon = TestClient(main.app).get("/tv").text                       # anderer Browser, keine Admin-Sitzung
        check('name="sd-admin" content=""' in anon and "Verwaltung (Admin)" in anon and 'class="sdadmin hidden"' in anon,
              "ohne Admin-Anmeldung kein Weg zur Verwaltung auf /tv")
        check("liveBufferLatencyChasing: false" in web.get("/tv/tv.js").text, "TV-Player springt nicht zum Live-Rand (sonst Ruckeln)")
        tvp = web.get("/tv").text
        check("__SD_VERSION__" not in tvp and "__SD_VERSION__" not in page and 'name="sd-version" content="' in tvp,
              "Version auf /tv und in der Verwaltung sichtbar")
        check("xionix3.github.io/streamdock" in tvp, "Hinweis auf die Apps für Windows, macOS und Linux")

        # CSRF: ohne Header keine Änderungen
        check(web.post("/api/admin/users", json={"username": "x", "password": "123456"}).status_code == 403, "CSRF-Header nötig")
        # Anbieter + Benutzer anlegen
        src = web.post("/api/admin/sources", headers=H, json={"name": "Anbieter A", "type": "xtream",
                                                             "server": "http://a.tv:8080", "username": "ua", "password": "pa"}).json()
        u = web.post("/api/admin/users", headers=H, json={"username": "papa", "password": "papa123",
                                                         "canAddSources": False, "sourceIds": [src["id"]]}).json()
        check(u["sourceIds"] == [src["id"]], "Zuweisung: %r" % u)
        check(len(web.get("/api/admin/users").json()) == 1, "Admin erscheint nicht in Benutzerliste")

        # Admin-Konto darf sich NICHT in der App anmelden
        check(web.post("/api/v1/auth/login", json={"username": "patrick-admin", "password": "sehr-geheim-123"}).status_code == 403,
              "Admin-Login in App gesperrt")

        # Gerät: Login mit Benutzer/Passwort
        app_login = web.post("/api/v1/auth/login", json={"username": "papa", "password": "papa123", "device": "Wohnzimmer-TV"})
        check(app_login.status_code == 200, "App-Login: %s" % app_login.text)
        tok = {"Authorization": "Bearer " + app_login.json()["token"]}
        me = web.get("/api/v1/me", headers=tok).json()
        check(len(me["sources"]) == 1 and me["sources"][0]["managed"] and me["sources"][0]["password"] == "pa", "me: %r" % me)
        check(web.post("/api/v1/sources", headers=tok, json={"name": "Eigener", "type": "m3u", "m3uUrl": "http://x"}).status_code == 403,
              "eigene Quellen verboten")
        check(web.put("/api/v1/sources/" + src["id"], headers=tok, json={"name": "X", "type": "m3u"}).status_code == 403,
              "verwaltete Quelle nicht änderbar")
        # Geräte-Token hat keinen Admin-Zugriff (auch nicht als Bearer)
        saved = dict(web.cookies)
        web.cookies.clear()
        check(web.get("/api/admin/users", headers=tok).status_code == 401, "Geräte-Token öffnet keine Admin-API")
        web.cookies.update(saved)

        # Zentraler Anbieter: Adresse am Anbieter, Zugangsdaten pro Benutzer
        central = web.post("/api/admin/sources", headers=H, json={"name": "Zentral", "type": "xtream", "server": "http://alt.tv:80"}).json()
        tpl = web.post("/api/admin/sources", headers=H, json={"name": "M3U-Vorlage", "type": "m3u",
                                                             "m3uUrl": "http://m.tv/get.php?username={username}&password={password}"}).json()
        u2 = web.post("/api/admin/users", headers=H, json={"username": "oma", "password": "oma12345", "assignments": [
            {"sourceId": central["id"], "username": "oma_x", "password": "geheim1"},
            {"sourceId": tpl["id"], "username": "oma_m", "password": "geheim2"}]}).json()
        check(len(u2["assignments"]) == 2 and u2["assignments"][0]["username"], "Zuweisung mit Zugangsdaten: %r" % u2)
        tk2 = {"Authorization": "Bearer " + web.post("/api/v1/auth/login", json={"username": "oma", "password": "oma12345"}).json()["token"]}
        srcs = {x["name"]: x for x in web.get("/api/v1/me", headers=tk2).json()["sources"]}
        check(srcs["Zentral"]["username"] == "oma_x" and srcs["Zentral"]["password"] == "geheim1", "persönliche Zugangsdaten: %r" % srcs)
        check(srcs["M3U-Vorlage"]["m3uUrl"] == "http://m.tv/get.php?username=oma_m&password=geheim2", "M3U-Vorlage: %r" % srcs["M3U-Vorlage"])
        web.put("/api/admin/sources/" + central["id"], headers=H, json={"name": "Zentral", "type": "xtream", "server": "http://neu.tv:8080"})
        srcs = {x["name"]: x for x in web.get("/api/v1/me", headers=tk2).json()["sources"]}
        check(srcs["Zentral"]["server"] == "http://neu.tv:8080" and srcs["Zentral"]["username"] == "oma_x", "Adresse zentral geändert")
        # nur sourceIds (ohne Zugangsdaten) ändert vorhandene Zugangsdaten nicht
        web.put("/api/admin/users/%d" % u2["id"], headers=H, json={"sourceIds": [central["id"]]})
        srcs = {x["name"]: x for x in web.get("/api/v1/me", headers=tk2).json()["sources"]}
        check(list(srcs) == ["Zentral"] and srcs["Zentral"]["password"] == "geheim1", "Zugangsdaten bleiben bei sourceIds: %r" % srcs)

        # EPG-Dienst: Senderliste holen, Länder erkennen, Programm automatisch zuordnen
        srv, base = fake_provider()
        epg.EPGSHARE = base + "/epgshare/"
        epg.urllib.request.urlopen = only_local(epg.urllib.request.urlopen)
        web.put("/api/admin/sources/" + central["id"], headers=H, json={"name": "Zentral", "type": "xtream", "server": base})
        web.delete("/api/admin/sources/" + tpl["id"], headers=H)
        st = epg.run_once()
        check(st["state"] == "done" and st["matched"] == 5, "EPG zugeordnet: %r" % st)

        # Abos: Ablaufdatum vom Anbieter (Xtream exp_date), von Hand, vom Benutzer; Erinnerung per Mail
        abo.urllib.request.urlopen = only_local(abo.urllib.request.urlopen)
        r = web.post("/api/admin/abo/refresh", headers=H).json()
        oma_ref = "a:%s:%d" % (central["id"], u2["id"])
        ents = {e["ref"]: e for e in r["entries"]}
        check(r["refresh"]["found"] >= 1 and oma_ref in ents and ents[oma_ref]["status"] == "soon" and 19 <= ents[oma_ref]["daysLeft"] <= 20,
              "Abo vom Anbieter: %r" % r)
        me_src = {x["name"]: x for x in web.get("/api/v1/me", headers=tk2).json()["sources"]}
        check(me_src["Zentral"]["expiresAt"] == ents[oma_ref]["expiresAt"], "Ablaufdatum in der App: %r" % me_src["Zentral"])
        later = int(time.time()) + 200 * 86400
        r = web.put("/api/admin/abo/entry", headers=H, json={"ref": oma_ref, "expiresAt": later}).json()
        e = {x["ref"]: x for x in r["entries"]}[oma_ref]
        check(e["expiresAt"] == later and e["status"] == "ok" and e["manual"] == later, "von Hand hat Vorrang: %r" % e)
        check(web.put("/api/admin/abo/entry", headers=H, json={"ref": "a:gibt-es-nicht:1", "expiresAt": later}).status_code == 404,
              "unbekannter Zugang")
        # Benutzer trägt selbst ein (eigene Zugangsdaten der Zuweisung) – zentral ohne eigene Daten nicht
        soon = int(time.time()) + 5 * 86400
        r = web.put("/api/v1/sources/%s/expiry" % central["id"], headers=tk2, json={"expiresAt": soon})
        check(r.status_code == 200 and r.json()["expiresAt"] == soon, "Benutzer setzt Ablaufdatum: %s %s" % (r.status_code, r.text))
        check(web.put("/api/v1/sources/%s/expiry" % central["id"], headers=tok, json={"expiresAt": soon}).status_code == 404,
              "fremder Zugang nicht änderbar")
        # Mail: Erinnerung genau einmal je Stufe
        sent = []
        abo.send_mail = lambda st_, subj, body: sent.append((subj, body))
        web.put("/api/admin/abo/settings", headers=H, json={"warnDays": 30, "remindDays": 7, "mail": True, "mailTo": "ich@example.org",
                                                            "smtpHost": "mail.example.org", "smtpUser": "ich", "smtpPassword": "pw-geheim"})
        st_ = web.get("/api/admin/abo", headers=H).json()["settings"]
        check(st_["mail"] and st_["smtpPasswordSet"] and "smtpPassword" not in st_, "SMTP-Passwort nicht ausgeliefert: %r" % st_)
        n1 = abo.notify()
        n2 = abo.notify()
        check(n1 >= 1 and n2 == 0 and len(sent) == 1 and "Zentral" in sent[0][1] and "oma" in sent[0][1], "Erinnerung einmal: %r" % sent)
        ents_ = web.get("/api/admin/abo", headers=H).json()["entries"]
        check(any(e["users"] == ["oma"] for e in ents_), "Abo zeigt den Benutzer, nicht den Anbieter-Login")
        check(not any(e["ref"].startswith("s:") and not e["own"] and not e["users"] for e in ents_),
              "zentraler Anbieter ohne Mitbenutzer ist kein eigener Abo-Eintrag: %r" % ents_)
        check(abo.notify(now=soon + 3600) >= 1 and "abgelaufen" in sent[-1][0], "Mail nach Ablauf: %r" % sent[-1:])
        # Benutzer selbst erinnern: nur mit E-Mail und eingeschaltet, nur eigene Abos, Antwort an den Admin
        web.put("/api/admin/users/%d" % u2["id"], headers=H, json={"email": "oma@example.org"})
        users_ = {x["username"]: x for x in web.get("/api/admin/users", headers=H).json()}
        check(users_["oma"]["email"] == "oma@example.org" and users_["oma"]["abos"][central["id"]]["expiresAt"] == soon,
              "Benutzer mit E-Mail und Abo: %r" % users_["oma"])
        web.put("/api/admin/users/%d" % u2["id"], headers=H, json={"assignments": [
            {"sourceId": central["id"], "username": "oma_x", "password": "geheim1"}]})
        check(web.get("/api/admin/users", headers=H).json() and {x["username"]: x for x in web.get("/api/admin/users", headers=H).json()}["oma"]["abos"][central["id"]]["expiresAt"] == soon,
              "Abo-Ende bleibt beim Bearbeiten des Benutzers")
        to_ = []
        abo.send_mail = lambda st_, subj, body, to=None: (sent.append((subj, body)), to_.append(to))
        check(abo.notify_users() == 0, "Benutzer-Mails aus")
        me_ = web.get("/api/v1/me", headers=tk2).json()
        check(me_["aboMailAvailable"] is False and me_["user"]["email"] == "oma@example.org" and me_["user"]["aboMail"] is False,
              "Mail-Erinnerung in der App noch nicht angeboten: %r" % me_["user"])
        check(web.put("/api/v1/me/abo-mail", headers=tk2, json={"email": "oma@example.org", "enabled": True}).status_code == 409,
              "ohne Freigabe am Server nicht einschaltbar")
        web.put("/api/admin/abo/settings", headers=H, json={"warnDays": 30, "remindDays": 7, "mail": True, "mailTo": "ich@example.org",
                                                            "mailUsers": True, "smtpHost": "mail.example.org", "smtpTlsName": "mx.example.org"})
        check(web.get("/api/admin/abo", headers=H).json()["settings"]["smtpTlsName"] == "mx.example.org", "Name im Zertifikat")
        check(abo.notify_users() == 0, "Benutzer hat die Erinnerung nicht selbst eingeschaltet")
        check(web.get("/api/v1/me", headers=tk2).json()["aboMailAvailable"] is True, "Mail-Erinnerung in der App angeboten")
        check(web.put("/api/v1/me/abo-mail", headers=tk2, json={"email": "keine-adresse", "enabled": True}).status_code == 400,
              "ungültige E-Mail")
        r = web.put("/api/v1/me/abo-mail", headers=tk2, json={"email": " oma@example.org ", "enabled": True})
        check(r.status_code == 200 and r.json() == {"email": "oma@example.org", "aboMail": True}, "Benutzer schaltet ein: %s" % r.text)
        check({x["username"]: x for x in web.get("/api/admin/users", headers=H).json()}["oma"]["aboMail"] is True, "Verwaltung sieht es")
        check(abo.notify_users() == 1 and "oma@example.org" in to_ and "Zentral" in sent[-1][1], "Benutzer-Mail: %r %r" % (to_, sent[-1:]))
        check(abo.notify_users() == 0, "Benutzer-Mail nur einmal")
        web.put("/api/admin/abo/settings", headers=H, json={"mail": False, "clearSmtpPassword": True})
        check(not web.get("/api/admin/abo", headers=H).json()["settings"]["smtpPasswordSet"], "SMTP-Passwort gelöscht")
        st0 = abo.settings(main.db.connect())
        check("interne Adresse" in abo.explain(TimeoutError("timed out"), st0), "Hinweis bei Zeitüberschreitung")
        check("Benutzername und Passwort" in abo.explain(__import__("smtplib").SMTPAuthenticationError(535, b"no"), st0), "Hinweis Anmeldung")
        check(abo.state(int(time.time()) - 10, 30)["status"] == "expired" and abo.state(None, 30)["status"] is None, "Abo-Status")
        # Server-Version und Selbst-Update (im Test nicht eingerichtet)
        sv = web.get("/api/admin/server", headers=H).json()
        check(sv["installed"] is False and sv["auto"] is True and sv["version"], "Server-Status: %r" % sv)
        check(web.put("/api/admin/server", headers=H, json={"auto": False}).json()["auto"] is False, "Selbst-Update abschaltbar")
        check(web.post("/api/admin/server/update-now", headers=H).status_code == 409, "ohne Einrichtung kein Update")
        main.SELFUPDATE_BIN = __file__   # „eingerichtet“
        r = web.post("/api/admin/server/update-now", headers=H)
        check(r.status_code == 202 and r.json()["pending"] is True, "Update angestoßen: %s %s" % (r.status_code, r.text))
        os.remove(os.path.join(TMP, "update-now"))
        check({f["name"] for f in st["files"]} >= {"epgshare01 DE1", "epgshare01 AT1"} and
              "epgshare01 DE_SPORT1" not in {f["name"] for f in st["files"]}, "Länderdateien automatisch: %r" % st["files"])
        g = web.get("/api/v1/epg", headers=tk2).json()
        got = {x["i"]: x["p"] for x in g["items"]}
        check(set(got) == {"101", "102", "103", "104"} and "106" not in got, "EPG je Sender: %r" % sorted(got))
        check(got.get("102", [[0, 0, ""]])[0][2] == "ZIB", "Anbieter-EPG (tvg-id) hat Vorrang: %r" % got.get("102"))
        check(got.get("101", [[0, 0, ""]])[0][2] == "Tagesschau", "per Name zugeordnet: %r" % got.get("101"))
        check(all(p[1] > time.time() - 3 * 3600 for v in got.values() for p in v), "alte Sendungen weggelassen")
        check(web.get("/api/v1/epg/info", headers=tk2).json()["generatedAt"] > 0, "EPG-Stand")
        check(len(got["101"][0]) == 3, "kompakt ohne Beschreibung: %r" % got["101"][0])
        det = web.get("/api/v1/epg/detail", headers=tk2, params={"s": central["id"], "i": "101", "start": got["101"][0][0]}).json()
        check(det.get("desc") == "Beschreibung", "Beschreibung auf Abruf: %r" % det)
        sr = web.get("/api/v1/epg/search", headers=tk2, params={"q": "tagesschau"}).json()
        check(len(sr) == 1 and sr[0]["i"] == "101" and sr[0]["desc"] == "Beschreibung", "Programmsuche: %r" % sr)
        sr2 = web.get("/api/v1/epg/search", headers=tk2, params={"q": "beschreibung zib"}).json()
        check([x["i"] for x in sr2] == ["102"], "Suche in Titel+Text: %r" % sr2)
        ch = web.get("/api/v1/epg/channel", headers=tk2, params={"s": central["id"], "i": "101"}).json()
        check(ch and ch[0]["title"] == "Tagesschau" and ch[0]["desc"] == "Beschreibung", "Programm eines Senders: %r" % ch)
        nn = web.get("/api/v1/epg/nownext", headers=tk2, params={"s": central["id"], "ids": "101,102,999"}).json()
        check(set(nn) == {"101", "102"} and nn["102"][0][2] == "ZIB" and len(nn["101"]) <= 2, "Jetzt/danach: %r" % nn)
        check(web.get("/api/v1/epg/channel", headers=tk2, params={"s": "fremd", "i": "101"}).status_code == 404, "fremde Quelle")
        many = web.get("/api/v1/epg/channels", headers=tk2, params={"s": central["id"], "ids": "101,102,999"}).json()
        check(set(many) == {"101", "102"} and many["101"][0][2] == "Tagesschau" and many["101"][0][3] == "Beschreibung",
              "Programm mehrerer Sender: %r" % many)
        check(web.get("/api/v1/epg").status_code == 401, "EPG nur angemeldet")
        # Fernseher im Browser (/tv): Seite, Senderliste, Kategorien, Suche, Favoriten, Stream durchreichen
        page = web.get("/tv")
        check(page.status_code == 200 and "tv.js" in page.text and "script-src 'self'" in page.headers.get("content-security-policy", ""),
              "TV-Seite: %s" % page.status_code)
        check(web.get("/tv/tv.js").status_code == 200 and web.get("/tv/mpegts.js").status_code == 200 and
              web.get("/tv/geheim.py").status_code == 404, "TV-Dateien")
        check(web.get("/api/v1/tv/sources").status_code == 401, "TV-Schnittstelle nur angemeldet")
        S_ = central["id"]
        check([x["name"] for x in web.get("/api/v1/tv/sources", headers=tk2).json()] == ["Zentral"], "TV: Anbieter")
        # Großer Schreibvorgang (TV-Programm nach Neustart) sperrt die Datenbank: Lesen + Anmeldung dürfen nicht hängen
        _lk = main.db.connect()
        _lk.execute("UPDATE sessions SET last_seen = last_seen - 3600")
        _lk.execute("BEGIN IMMEDIATE")
        _t0 = time.time()
        _r1 = web.get("/api/v1/tv/sources", headers=tk2)
        _r2 = web.get("/api/admin/users", headers=H)
        _dt = time.time() - _t0
        _lk.execute("ROLLBACK")
        _lk.close()
        check(_r1.status_code == 200 and _r2.status_code == 200 and _dt < 3,
              "Datenbank gesperrt: Anfragen laufen trotzdem (%s %s, %.1f s)" % (_r1.status_code, _r2.status_code, _dt))
        check(web.get("/api/v1/tv/account", headers=tk2).json() == {"adminLink": False}, "TV: kein Link zur Verwaltung ohne Haken")
        oma = next(x for x in web.get("/api/admin/users", headers=H).json() if x["username"] == "oma")
        check(oma["adminLink"] is False, "Benutzerliste: Haken Link zur Verwaltung aus")
        check(web.put("/api/admin/users/%d" % oma["id"], headers=H, json={"adminLink": True}).json()["adminLink"] is True, "Haken setzen")
        check(web.get("/api/v1/tv/account", headers=tk2).json() == {"adminLink": True}, "TV: Link zur Verwaltung mit Haken")
        web.put("/api/admin/users/%d" % oma["id"], headers=H, json={"adminLink": False})
        check(web.get("/api/v1/tv/account", headers=tk2).json() == {"adminLink": False}, "TV: Haken wieder aus")
        check(web.get("/api/v1/tv/account").status_code == 401, "TV-Konto nur angemeldet")
        tcats = web.get("/api/v1/tv/categories", headers=tk2, params={"s": S_}).json()
        check([x["n"] for x in tcats] == ["DE | Vollprogramm", "AT | Österreich"] and tcats[0]["k"] == 4, "TV: Kategorien %r" % tcats)
        tch = web.get("/api/v1/tv/category", headers=tk2, params={"s": S_, "c": "AT | Österreich"}).json()
        check([x["i"] for x in tch] == ["102", "106"] and not tch[0].get("g"), "TV: Sender der Kategorie %r" % tch)
        tsr = web.get("/api/v1/tv/search", headers=tk2, params={"s": S_, "q": "orf"}).json()
        check(sorted(x["i"] for x in tsr) == ["102", "106"], "TV: Suche %r" % tsr)
        add = web.post("/api/v1/tv/favorites/add", headers=tk2, json={"s": S_, "ids": ["102", "106"], "group": "Österreich"}).json()
        again = web.post("/api/v1/tv/favorites/add", headers=tk2, json={"s": S_, "ids": ["102"], "group": "Österreich"}).json()
        check(add == {"added": 2, "existed": 0} and again == {"added": 0, "existed": 1}, "TV: Favoriten hinzufügen %r %r" % (add, again))
        home = web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json()
        g0 = home["groups"][0] if home.get("groups") else {}
        check(g0.get("name") == "Österreich" and [x["i"] for x in g0.get("items", [])] == ["102", "106"] and g0["items"][0].get("f"),
              "TV: Favoriten-Gruppen %r" % home)
        favd = web.get("/api/v1/data/favorites", headers=tk2).json()
        check(favd["data"]["groups"] == ["Österreich"] and favd["data"]["favorites"][0]["anchorKey"] and
              favd["data"]["favorites"][0]["lastSource"] == S_, "TV: Favoriten im App-Format %r" % favd)
        # Ohne eigene Reihenfolge A–Z, selbst sortiert (customOrder) nach Position
        fd = favd["data"]
        for f in fd["favorites"]:
            f["position"] = 0 if f["lastStreamId"] == "106" else 1
        names_az = [x["n"] for x in web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json()["groups"][0]["items"]]
        check(names_az == sorted(names_az, key=lambda n: n.lower()), "TV: A–Z %r" % names_az)
        fd["customOrder"] = ["Österreich"]
        web.put("/api/v1/data/favorites", headers=tk2, json={"baseVersion": favd["version"], "data": fd})
        own = [x["i"] for x in web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json()["groups"][0]["items"]]
        check(own == ["106", "102"], "TV: eigene Reihenfolge %r" % own)
        # Ausgeblendete bzw. Erwachsenen-Gruppen zeigt der Browser nicht
        for key in ("hiddenGroups", "adultGroups"):
            cur = web.get("/api/v1/data/favorites", headers=tk2).json()
            cur["data"][key] = ["Österreich"]
            web.put("/api/v1/data/favorites", headers=tk2, json={"baseVersion": cur["version"], "data": cur["data"]})
            hg = web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json().get("groups")
            check(not hg, "TV: %s ausgeblendet %r" % (key, hg))
            cur = web.get("/api/v1/data/favorites", headers=tk2).json()
            cur["data"][key] = []
            web.put("/api/v1/data/favorites", headers=tk2, json={"baseVersion": cur["version"], "data": cur["data"]})
        # Jugendschutz wie in den Apps: Erwachsenen-Kategorie ausgeblendet, Freischalten (mit PIN, falls gesetzt)
        check(web.get("/api/v1/tv/adult", headers=tk2).json() == {"visible": False, "until": None, "pin": False}, "TV: Jugendschutz an")
        check(web.get("/api/v1/tv/category", headers=tk2, params={"s": S_, "c": "XXX | Erwachsene"}).status_code == 403 and
              not web.get("/api/v1/tv/search", headers=tk2, params={"s": S_, "q": "nachtprogramm"}).json(), "TV: Erwachsenen-Sender verborgen")
        a1 = web.post("/api/v1/tv/adult", headers=tk2, json={"visible": True, "minutes": 60}).json()
        check(a1["visible"] and a1["until"] and a1["until"] > time.time() + 3000, "TV: ohne PIN freischalten %r" % a1)
        check("XXX | Erwachsene" in [x["n"] for x in web.get("/api/v1/tv/categories", headers=tk2, params={"s": S_}).json()] and
              [x["i"] for x in web.get("/api/v1/tv/search", headers=tk2, params={"s": S_, "q": "nachtprogramm"}).json()] == ["107"],
              "TV: freigeschaltet sichtbar")
        cur = web.get("/api/v1/data/favorites", headers=tk2).json()
        cur["data"]["parentalPin"] = "s1:abcd:" + hashlib.sha256(b"abcd:1234").hexdigest()
        cur["data"]["adultGroups"] = ["Österreich"]
        web.put("/api/v1/data/favorites", headers=tk2, json={"baseVersion": cur["version"], "data": cur["data"]})
        check(web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json().get("groups"), "TV: Erwachsenen-Gruppe nach Freischalten")
        a2 = web.post("/api/v1/tv/adult", headers=tk2, json={"visible": False}).json()
        check(a2 == {"visible": False, "until": None, "pin": True} and
              not web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json().get("groups"), "TV: wieder ausgeblendet %r" % a2)
        check(web.post("/api/v1/tv/adult", headers=tk2, json={"visible": True, "pin": "9999"}).status_code == 403, "TV: falsche PIN")
        a3 = web.post("/api/v1/tv/adult", headers=tk2, json={"visible": True, "pin": "1234"}).json()
        check(a3["visible"] and a3["until"] is None, "TV: mit PIN dauerhaft auf diesem Gerät %r" % a3)
        web.post("/api/v1/tv/adult", headers=tk2, json={"visible": False})
        cur = web.get("/api/v1/data/favorites", headers=tk2).json()
        cur["data"]["parentalPin"] = None
        cur["data"]["adultGroups"] = []
        web.put("/api/v1/data/favorites", headers=tk2, json={"baseVersion": cur["version"], "data": cur["data"]})
        tch = web.get("/api/v1/tv/category", headers=tk2, params={"s": S_, "c": "AT | Österreich"}).json()
        check(tch[0].get("g") == ["Österreich"], "TV: Stern bei Favoriten %r" % tch)
        rm = web.post("/api/v1/tv/favorites/remove", headers=tk2, json={"group": "Österreich", "ids": [g0["items"][1]["f"]]}).json()
        home = web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json()
        check(rm == {"removed": 1} and len(home["groups"][0]["items"]) == 1, "TV: entfernen %r" % home)
        # Andere Quelle wählen (wie in den Apps): Liste mit der aktuellen markiert, Favorit umstellen gilt für alle Geräte
        fid = home["groups"][0]["items"][0]["f"]
        alts = web.get("/api/v1/tv/alternatives", headers=tk2, params={"s": S_, "f": fid}).json()
        check(any(a["i"] == "102" and a["cur"] for a in alts), "TV: Alternativen mit aktueller Quelle %r" % alts)
        check(web.get("/api/v1/tv/alternatives", headers=tk2, params={"s": S_, "i": "102"}).json()[0]["i"] == "102",
              "TV: Alternativen ohne Favorit")
        check(web.get("/api/v1/tv/alternatives", headers=tk2, params={"s": S_, "i": "999"}).status_code == 404, "TV: unbekannter Sender")
        rl = web.post("/api/v1/tv/favorites/relink", headers=tk2, json={"s": S_, "fav": fid, "i": "106"})
        home2 = web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json()
        fd2 = [f for f in web.get("/api/v1/data/favorites", headers=tk2).json()["data"]["favorites"] if f["id"] == fid][0]
        check(rl.status_code == 200 and [x["i"] for x in home2["groups"][0]["items"]] == ["106"] and fd2["lastStreamId"] == "106"
              and "2" in fd2["anchorKey"], "TV: Favorit auf andere Quelle umgestellt %r %r" % (home2, fd2))
        web.post("/api/v1/tv/favorites/relink", headers=tk2, json={"s": S_, "fav": fid, "i": "102"})
        check([x["i"] for x in web.get("/api/v1/tv/home", headers=tk2, params={"s": S_}).json()["groups"][0]["items"]] == ["102"],
              "TV: zurück umgestellt")
        check(web.post("/api/v1/tv/favorites/relink", headers=tk2, json={"s": S_, "fav": "weg", "i": "102"}).status_code == 404,
              "TV: unbekannter Favorit")
        pinfo = web.get("/api/v1/tv/playurl", headers=tk2, params={"s": S_, "i": "102"}).json()
        direct = pinfo.get("direct") or []
        check(len(direct) == 2 and direct[0].endswith("/live/oma_x/geheim1/102.m3u8") and direct[1].endswith("/102.ts") and
              direct[0].startswith("http://127.0.0.1:"), "TV: Bild direkt vom Anbieter %r" % pinfo)
        purl = pinfo.get("proxy")
        check(bool(purl), "TV: im Heimnetz zusätzlich durchreichen möglich")
        stream = web.get(purl)
        check(stream.status_code == 200 and stream.content[:1] == b"\x47" and len(stream.content) == 188 * 20 and
              stream.headers.get("content-type") == "video/mp2t" and srv.live_hits[-1] == "/live/oma_x/geheim1/102.ts",
              "TV: Stream durchgereicht %s %r" % (stream.status_code, srv.live_hits[-1:]))
        # Dolby-Ton (AC-3) spielt kein Browser: am Server in AAC umwandeln (ffmpeg), Bild bleibt
        import shutil as _sh, subprocess as _sp
        check(pinfo.get("audioFix") == bool(_sh.which("ffmpeg")), "TV: Ton umwandeln möglich = ffmpeg da %r" % pinfo)
        if _sh.which("ffmpeg") and _sh.which("ffprobe"):
            srv.live_body[0] = _sp.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=size=320x180:rate=25", "-f", "lavfi",
                                        "-i", "sine=frequency=440:sample_rate=48000", "-t", "2", "-c:v", "libx264", "-c:a", "ac3",
                                        "-f", "mpegts", "pipe:1"], capture_output=True, check=True).stdout
            fixed = web.get(purl + "&a=aac")
            probe = _sp.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name", "-of", "csv=p=0", "-"],
                            input=fixed.content, capture_output=True).stdout.decode().split()
            check(fixed.status_code == 200 and fixed.headers.get("content-type") == "video/mp2t" and sorted(set(probe)) == ["aac", "h264"],
                  "TV: Ton AC-3 → AAC umgewandelt, Bild unverändert %s %r" % (fixed.status_code, probe))
            srv.live_body[0] = None
        _ffp = _tv.ffmpeg_path
        _tv.ffmpeg_path = lambda: None
        check(web.get(purl + "&a=aac").status_code == 501 and
              web.get("/api/v1/tv/playurl", headers=tk2, params={"s": S_, "i": "102"}).json().get("audioFix") is False,
              "TV: ohne ffmpeg kein Ton umwandeln")
        _tv.ffmpeg_path = _ffp
        check(web.get(purl.replace("&g=", "&g=0")).status_code == 403 and
              web.get(purl.replace("/102.ts", "/106.ts")).status_code == 403, "TV: Stream-Adresse signiert")
        check(web.get("/api/v1/tv/playurl", headers=tk2, params={"s": "fremd", "i": "102"}).status_code == 404, "TV: fremder Anbieter")
        # Von außen (über den Reverse-Proxy bzw. fremde Adresse): standardmäßig auch durchreichen (https-Seite + http-Anbieter),
        # in der Verwaltung auf das Heimnetz beschränkbar
        out = web.get("/api/v1/tv/playurl", headers=dict(tk2, **{"X-Forwarded-For": "8.8.8.8"}), params={"s": S_, "i": "102"}).json()
        check(out.get("proxy") and web.get("/api/admin/tv", headers=H).json() == {"relayAnywhere": True},
              "TV: von außen durchreichen (Standard) %r" % out)
        web.put("/api/admin/tv", headers=H, json={"relayAnywhere": False})
        hits = len(srv.live_hits)
        out = web.get("/api/v1/tv/playurl", headers=dict(tk2, **{"X-Forwarded-For": "8.8.8.8"}), params={"s": S_, "i": "102"}).json()
        check(out.get("proxy") is None and len(out.get("direct") or []) == 2, "TV: von außen kein Durchreichen %r" % out)
        check(web.get(purl, headers={"X-Forwarded-For": "8.8.8.8"}).status_code == 403 and len(srv.live_hits) == hits,
              "TV: Durchreichen von außen gesperrt")
        check(web.get("/api/v1/tv/playurl", headers=tk2, params={"s": S_, "i": "102"}).json().get("proxy"), "TV: im Heimnetz weiter")
        # Fernseher nimmt nichts mehr ab (Standby, Leitung steht noch): Verbindung zum Anbieter wird frei
        import asyncio
        freed = []

        async def stuck():
            async def picture():
                try:
                    while True:
                        yield b"G" * 1000
                finally:
                    freed.append(True)

            got = []

            async def send(message):
                got.append(message)
                if len(got) > 5:
                    await asyncio.sleep(3600)
            res = _tv.LiveResponse(picture(), media_type="video/mp2t")
            res.stuck_seconds = 0.2
            await asyncio.wait_for(res.stream_response(send), 10)
            return len(got)
        check(asyncio.run(stuck()) == 6 and freed == [True], "TV: hängende Verbindung wird getrennt")
        web.put("/api/admin/tv", headers=H, json={"relayAnywhere": True})
        with Peer("8.8.8.8"):
            check(web.get("/api/admin/state").status_code == 403, "Verwaltung von außen gesperrt")
            check(web.put("/api/admin/access", headers=H, json={"anywhere": False}).status_code == 403, "Umschalten von außen gesperrt")
        acc = web.get("/api/admin/access").json()
        check(acc["anywhere"] is False and acc["home"] is True, "Zugriff: %r" % acc)
        # Anbieter mehreren Benutzern auf einmal zuweisen (jeder mit eigenen Zugangsdaten)
        su = web.get("/api/admin/sources/" + central["id"] + "/users", headers=H).json()
        ids = {x["user"]: x["userId"] for x in su}
        check(len(su) >= 2 and all("assigned" in x for x in su), "Anbieter-Benutzer: %r" % su)
        items = [{"userId": x["userId"], "username": x["username"] or "neu_" + x["user"], "password": x["password"] or "pw"} for x in su]
        su2 = web.put("/api/admin/sources/" + central["id"] + "/users", headers=H, json={"items": items}).json()
        check(all(x["assigned"] for x in su2), "alle zugewiesen")
        keep = [i for i in items if i["userId"] == ids["oma"]]
        su3 = web.put("/api/admin/sources/" + central["id"] + "/users", headers=H, json={"items": keep}).json()
        check([x["user"] for x in su3 if x["assigned"]] == ["oma"] and [x["username"] for x in su3 if x["assigned"]] == ["oma_x"],
              "nur noch oma, Zugangsdaten bleiben: %r" % su3)
        orig = [{"userId": x["userId"], "username": x["username"], "password": x["password"], "m3uUrl": x["m3uUrl"]} for x in su if x["assigned"]]
        web.put("/api/admin/sources/" + central["id"] + "/users", headers=H, json={"items": orig})
        # Gemeinsame Senderliste: bei zugeordneten Benutzern als Gruppe, Änderungen kommen bei allen an
        for nm in ("lisa", "max"):
            ids[nm] = web.post("/api/admin/users", headers=H, json={"username": nm, "password": nm + "12345"}).json()["id"]
        lisa_tok = {"Authorization": "Bearer " + web.post("/api/v1/auth/login", json={"username": "lisa", "password": "lisa12345"}).json()["token"]}
        web.put("/api/v1/data/favorites", headers=lisa_tok, json={"baseVersion": 0, "data": {
            "version": 1, "groups": ["Favoriten"], "smartLists": [],
            "favorites": [{"id": "own1", "kind": "LIVE", "label": "ServusTV", "anchorKey": "servustv", "group": "Favoriten", "position": 0}]}})
        entry = {"id": "e1", "kind": "LIVE", "label": "AT: ORF 1 HD", "anchorKey": "orf 1", "quality": "HD", "lastStreamId": "101"}
        lst = web.post("/api/admin/lists", headers=H, json={"name": "NFL", "entries": [entry, dict(entry, id="e2", label="ZDF")],
                                                              "sortedAz": False, "userIds": [ids["lisa"], ids["max"]]}).json()
        check(lst["count"] == 2 and sorted(lst["userIds"]) == sorted([ids["lisa"], ids["max"]]) and not lst["problems"], "Liste: %r" % lst)

        def favs_of(name):
            return web.get("/api/admin/users/%d/favorites" % ids[name], headers=H).json()
        fo = favs_of("lisa")
        nfl = [f for f in fo["data"]["favorites"] if f["group"] == "NFL"]
        check("NFL" in fo["data"]["groups"] and [f["label"] for f in nfl] == ["AT: ORF 1 HD", "ZDF"] and
              all(f["id"].startswith("sl:") for f in nfl) and "NFL" in fo["data"]["customOrder"], "Liste bei lisa: %r" % fo["data"])
        own_before = [f for f in fo["data"]["favorites"] if not f["id"].startswith("sl:")]
        v1 = fo["version"]
        lst = web.put("/api/admin/lists/" + lst["id"], headers=H, json={"name": "Football", "entries": [entry],
                                                                         "sortedAz": True, "userIds": [ids["lisa"]]}).json()
        fo, fp = favs_of("lisa"), favs_of("max")
        check(fo["version"] > v1 and "Football" in fo["data"]["groups"] and "NFL" not in fo["data"]["groups"] and
              [f["label"] for f in fo["data"]["favorites"] if f["group"] == "Football"] == ["AT: ORF 1 HD"] and
              "Football" not in fo["data"]["customOrder"], "Liste umbenannt/geändert: %r" % fo["data"])
        check([f for f in fo["data"]["favorites"] if not f["id"].startswith("sl:")] == own_before and
              [f["label"] for f in own_before] == ["ServusTV"], "eigene Favoriten bleiben: %r" % own_before)
        check(not any(f["id"].startswith("sl:") for f in fp["data"]["favorites"]) and "NFL" not in fp["data"]["groups"],
              "max nicht mehr zugeordnet: %r" % fp["data"])
        check(web.delete("/api/admin/lists/" + lst["id"], headers=H).status_code == 204, "Liste löschen")
        fo = favs_of("lisa")
        check("Football" not in fo["data"]["groups"] and not any(f["id"].startswith("sl:") for f in fo["data"]["favorites"]),
              "Liste beim Löschen entfernt")
        # Benutzer anlegen mit erzeugtem Namen/Passwort, zurücksetzen, selbst ändern
        sg = web.get("/api/admin/suggest", params={"name": "Oma Erna"}, headers=H).json()
        check(sg["username"] == "oma.erna" and re.match(r"^[a-z]+-[a-z]+-\d{4}$", sg["password"]), "Vorschlag: %r" % sg)
        nu = web.post("/api/admin/users", headers=H, json={"displayName": "Oma Erna"}).json()
        check(nu["username"] == "oma.erna" and len(nu.get("password", "")) >= 10, "erzeugt beim Anlegen: %r" % nu)
        check(web.get("/api/admin/suggest", params={"name": "Oma Erna"}, headers=H).json()["username"] == "oma.erna2", "vergebener Name → oma.erna2")
        nu2 = web.post("/api/admin/users", headers=H, json={}).json()
        check(re.match(r"^[a-z]+\d{2}$", nu2["username"]) is not None, "ohne Anzeigename → Tier + Zahl: %r" % nu2["username"])
        login = lambda pw: web.post("/api/v1/auth/login", json={"username": "oma.erna", "password": pw, "device": "Tablet"})
        t1 = {"Authorization": "Bearer " + login(nu["password"]).json()["token"]}
        t2 = {"Authorization": "Bearer " + login(nu["password"]).json()["token"]}
        rp = web.post("/api/admin/users/%d/password" % nu["id"], headers=H, json={}).json()
        check(rp["username"] == "oma.erna" and rp["password"] != nu["password"], "zurückgesetzt: %r" % rp)
        check(login(nu["password"]).status_code == 401 and login(rp["password"]).status_code == 200, "altes Passwort ungültig, neues gilt")
        check(web.get("/api/v1/me", headers=t1).status_code == 200, "Geräte bleiben beim Zurücksetzen angemeldet")
        check(web.post("/api/v1/me/password", headers=t1, json={"old": "falsch", "new": "omas-eigenes"}).status_code == 400, "falsches altes Passwort")
        check(web.post("/api/v1/me/password", headers=t1, json={"old": rp["password"], "new": "omas-eigenes"}).status_code == 204, "selbst ändern")
        check(login("omas-eigenes").status_code == 200 and web.get("/api/v1/me", headers=t2).status_code == 200, "eigenes Passwort, andere Geräte bleiben")
        check(web.post("/api/v1/me/password", headers=t1, json={"old": "omas-eigenes", "new": "noch-ein-anderes", "logoutOthers": True}).status_code == 204,
              "ändern + andere abmelden")
        check(web.get("/api/v1/me", headers=t2).status_code == 401 and web.get("/api/v1/me", headers=t1).status_code == 200, "nur andere abgemeldet")
        web.post("/api/admin/users/%d/password" % nu["id"], headers=H, json={"logoutDevices": True})
        check(web.get("/api/v1/me", headers=t1).status_code == 401, "Zurücksetzen mit Abmelden")
        # Gerät hinzufügen: Einladung (Handy -> neues Gerät übers Heimnetz) und Kopplung (/tv wartet auf Freigabe)
        pu = web.post("/api/admin/users", headers=H, json={"username": "kopplung", "password": "kopplung-123"}).json()
        th = {"Authorization": "Bearer " + web.post("/api/v1/auth/login", json={"username": "kopplung", "password": "kopplung-123", "device": "Handy"}).json()["token"]}
        inv = web.post("/api/v1/pair/invite", headers=th).json()
        check(len(inv["code"]) == 8 and inv["expiresIn"] == 600, "Einladung: %r" % inv)
        rd = web.post("/api/v1/auth/redeem", json={"code": inv["code"].lower()[:4] + "-" + inv["code"][4:], "device": "Wohnzimmer-TV"})
        check(rd.status_code == 200 and rd.json()["user"]["username"] == "kopplung", "Einladung einlösen: %s" % rd.text)
        check(web.get("/api/v1/me", headers={"Authorization": "Bearer " + rd.json()["token"]}).status_code == 200, "eingelöste Sitzung gilt")
        check(web.post("/api/v1/auth/redeem", json={"code": inv["code"], "device": "x"}).status_code == 401, "Einladung nur einmal")
        st = web.post("/api/v1/pair/start", json={"device": "LG Schlafzimmer"}).json()
        check(len(st["code"]) == 6 and st["secret"], "Kopplung starten: %r" % st)
        check(web.get("/api/v1/pair/poll", params={"code": st["code"], "secret": "falsch"}).status_code == 404, "falsches Geheimnis")
        check(web.get("/api/v1/pair/poll", params=st).json()["status"] == "waiting", "wartet auf Freigabe")
        ap = web.post("/api/v1/pair/approve", headers=th, json={"code": st["code"]})
        check(ap.status_code == 200 and ap.json()["device"] == "LG Schlafzimmer", "Freigabe: %s" % ap.text)
        check(web.post("/api/v1/pair/approve", headers=th, json={"code": st["code"]}).status_code == 409, "zweite Freigabe")
        done = web.get("/api/v1/pair/poll", params=st).json()
        check(done["status"] == "done" and done["user"]["username"] == "kopplung", "abgeholt: %r" % done)
        check(web.get("/api/v1/me", headers={"Authorization": "Bearer " + done["token"]}).status_code == 200, "Kopplungs-Sitzung gilt")
        check(web.get("/api/v1/pair/poll", params=st).status_code == 404, "nur einmal abholbar")
        st2 = web.post("/api/v1/pair/start", json={"device": "Samsung"}).json()
        check(web.post("/api/v1/pair/login", json={"code": st2["code"], "username": "kopplung", "password": "falsch"}).status_code == 401,
              "Browser-Freigabe mit falschem Passwort")
        check(web.post("/api/v1/pair/login", json={"code": st2["code"], "username": "kopplung", "password": "kopplung-123"}).json()["device"] == "Samsung",
              "Browser-Freigabe")
        check(web.get("/api/v1/pair/poll", params=st2).json()["status"] == "done", "nach Browser-Freigabe abholbar")
        check(web.post("/api/v1/pair/approve", headers=th, json={"code": "ZZZZZZ"}).status_code == 404, "unbekannter Code")
        qr = web.get("/api/v1/pair/qr.svg", params={"d": "http://example/pair?c=ABC234"})
        check(qr.status_code == 200 and qr.text.lstrip().startswith("<svg"), "QR-Code als SVG")
        check("Gerät bei StreamDock anmelden" in web.get("/pair?c=ABC234").text, "Freigabe-Seite")
        web.delete("/api/admin/users/%d" % pu["id"], headers=H)
        for x in (nu, nu2):
            web.delete("/api/admin/users/%d" % x["id"], headers=H)
        check(web.put("/api/admin/access", headers=H, json={"anywhere": True}).json()["anywhere"] is True, "von überall einschalten")
        with Peer("8.8.8.8"):
            check(web.get("/api/admin/state").json()["user"]["username"] == "patrick-admin", "Verwaltung von außen erreichbar")
            check(web.get("/api/admin/users", headers={"X-Forwarded-For": "8.8.4.4"}).status_code == 200, "auch über fremden Proxy")
            r = web.put("/api/admin/access", headers=H, json={"anywhere": False})
            check(r.status_code == 409 and "aussperren" in r.text, "nicht selbst aussperren: %s" % r.text)
        check(web.put("/api/admin/access", headers=H, json={"anywhere": False}).json()["anywhere"] is False, "wieder nur Heimnetz")
        with Peer("8.8.8.8"):
            check(web.get("/api/admin/state").status_code == 403, "wieder gesperrt")
        web.put("/api/admin/tv", headers=H, json={"relayAnywhere": False})
        with Peer("8.8.8.8"):
            out = web.get("/api/v1/tv/playurl", headers=tk2, params={"s": S_, "i": "102"}).json()
            check(out.get("proxy") is None and web.get(purl).status_code == 403 and len(srv.live_hits) == hits,
                  "TV: fremde Adresse ohne Durchreichen (nur Heimnetz) %r" % out)
        web.put("/api/admin/tv", headers=H, json={"relayAnywhere": True})
        # Picons: Logo (JPEG, ohne Rand) -> PNG 220x132, transparent, zentriert; Cache; Fehlerfälle
        import io
        from PIL import Image
        buf = io.BytesIO()
        Image.new("RGB", (400, 400), (200, 30, 40)).save(buf, "JPEG")
        orig_fetch, calls = picons.fetch, []
        picons.fetch = lambda url: calls.append(url) or buf.getvalue()
        r = web.get("/api/v1/picon", headers=tk2, params={"url": "http://logos.example/orf1.jpg"})
        pic = Image.open(io.BytesIO(r.content)) if r.status_code == 200 else None
        check(pic is not None and r.content[:4] == b"\x89PNG" and pic.size == (220, 132) and pic.convert("RGBA").getpixel((2, 2))[3] == 0
              and pic.convert("RGBA").getpixel((110, 66))[3] == 255, "Picon: %s" % r.status_code)
        web.get("/api/v1/picon", headers=tk2, params={"url": "http://logos.example/orf1.jpg"})
        check(len(calls) == 1, "Picon aus dem Zwischenspeicher")
        picons.fetch = lambda url: b"kein bild"
        check(web.get("/api/v1/picon", headers=tk2, params={"url": "http://logos.example/x.png"}).status_code == 415, "kein Bild")
        picons.fetch = orig_fetch
        check(web.get("/api/v1/picon", params={"url": "http://logos.example/a.png"}).status_code == 401, "Picon nur angemeldet")
        check(web.get("/api/v1/picon", headers=tk2, params={"url": "http://127.0.0.1:8787/x.png"}).status_code == 400,
              "Picon: keine Adressen im Heimnetz")
        check(not picons.public_http_url("ftp://logos.example/a.png") and not picons.public_http_url("http://192.168.1.40/a.png"),
              "nur öffentliches http(s)")
        xt = web.get("/api/v1/epg/xmltv", params={"token": tk2["Authorization"][7:]})
        check(xt.status_code == 200 and '<programme start=' in xt.text and 'channel="101@%s"' % central["id"] in xt.text
              and "<title>Tagesschau</title>" in xt.text and "<desc>Beschreibung</desc>" in xt.text, "XMLTV für Enigma2: %r" % xt.text[:300])
        check(web.get("/api/v1/epg/xmltv", params={"token": "falsch"}).status_code == 401, "XMLTV nur mit Token")
        hits = web.get("/api/admin/channels", params={"q": "orf 1", "uid": u2["id"]}).json()
        check(len(hits) == 1 and hits[0]["streamId"] == "102" and hits[0]["anchorKey"] == "at orf 1" and hits[0]["quality"] == "FHD"
              and hits[0]["now"] == "ZIB", "Sendersuche in der Verwaltung: %r" % hits)
        check(web.get("/api/admin/channels", params={"q": "zdf"}).json()[0]["name"] == "DE: ZDF", "Sendersuche ohne Benutzer")
        check(web.get("/api/admin/epg").json()["stored"] > 0, "EPG-Status")
        # Quellen gestört: nichts Neues -> bisheriges Programm bleibt, früher neuer Versuch
        stored = web.get("/api/admin/epg").json()["stored"]
        orig_prog = epg.Guide.programmes
        epg.Guide.programmes = lambda self, wanted, lo, hi: iter(())
        st = epg.run_once()
        epg.Guide.programmes = orig_prog
        check(st.get("kept") and st.get("retry") and web.get("/api/admin/epg").json()["stored"] == stored,
              "EPG bleibt bei leerem Lauf: %r" % st)
        # epgshare01-Verzeichnis gesperrt: übliche Dateinamen direkt versuchen
        orig_open = epg.urllib.request.urlopen

        def listing_blocked(req, *a, **k):
            url = getattr(req, "full_url", req)
            if url.endswith("/epgshare/"):
                raise OSError("HTTP Error 403: Forbidden")
            return orig_open(req, *a, **k)
        epg.urllib.request.urlopen = listing_blocked
        notes = []
        files = epg._country_files({"DE": 3, "AT": 2, "XX": 1}, [], 6, notes)
        check(files == ["DE1", "AT1"] and notes and "403" in notes[0], "epgshare01 ohne Verzeichnis: %r %r" % (files, notes))
        st = epg.run_once()
        epg.urllib.request.urlopen = orig_open
        check(st["state"] == "done" and not st.get("retry") and {"epgshare01 DE1", "epgshare01 AT1"} <= {f["name"] for f in st["files"]},
              "EPG ohne epgshare01-Verzeichnis: %r" % st)
        # Anbieter nicht erreichbar: Senderliste und Programm bleiben
        web.put("/api/admin/sources/" + central["id"], headers=H, json={"name": "Zentral", "type": "xtream", "server": "http://127.0.0.1:9"})
        st = epg.run_once()
        check(st.get("retry") and web.get("/api/admin/epg").json()["stored"] > 0 and web.get("/api/admin/epg").json()["channelCount"] > 0,
              "Anbieter weg: Programm bleibt %r" % st)
        gone = next((x for x in st["sources"] if x["id"] == central["id"]), {})
        check(gone.get("kept") and gone["channels"] == 7 and st["programmes"] > 0 and st["matched"] >= 2, "letzte Senderliste gilt weiter: %r" % st)
        st = epg.run_once()
        check(not st.get("retry") and st["programmes"] > 0, "Anbieter länger weg: wieder im normalen Takt %r" % st)
        old_ok = epg._status["sources"]
        for x in old_ok:
            x["okAt"] = x["okAt"] - 4 * 86400
        st = epg.run_once()
        check(not any(x["id"] == central["id"] for x in st["sources"]), "nach drei Tagen gilt die alte Senderliste nicht mehr: %r" % st)
        web.put("/api/admin/sources/" + central["id"], headers=H, json={"name": "Zentral", "type": "xtream", "server": base})
        epg.run_once()
        # Datei nicht ladbar: die letzte reicht noch ein paar Tage
        notes, dest = [], os.path.join(epg.cache_dir(), "epgshare-DE1.xml.gz")
        check(os.path.exists(dest) and epg._fetch_or_old("http://127.0.0.1:9/x", dest, 0, notes, "DE1") == dest and "nehme die Datei von" in notes[0],
              "alte Programmdatei statt gar keiner: %r" % notes)
        # Anderer Zugang beim Anbieter: altes Abo-Ende gilt nicht mehr, sonst schon
        with main.db.tx() as c:
            c.execute("UPDATE assignments SET expires_at = 1900000000, expires_auto = 1900000001 WHERE user_id = ? AND source_id = ?", (u2["id"], central["id"]))
        who = next(x for x in web.get("/api/admin/sources/%s/users" % central["id"]).json() if x["userId"] == u2["id"])
        put = lambda name: web.put("/api/admin/sources/%s/users" % central["id"], headers=H, json={"items": [
            {"userId": u2["id"], "username": name, "password": "neu", "m3uUrl": ""}]})
        until = lambda: tuple(main.db.connect().execute("SELECT expires_at, expires_auto FROM assignments WHERE user_id = ? AND source_id = ?",
                                                   (u2["id"], central["id"])).fetchone())
        put(who["username"])
        check(until() == (1900000000, 1900000001), "gleicher Zugang: Abo-Ende bleibt %r" % (until(),))
        put("ganz-anders")
        check(until() == (None, None), "anderer Zugang: Abo-Ende weg %r" % (until(),))
        put(who["username"])
        # Konsole: Status mit TV-Programm
        import contextlib
        from app import cli
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            cli.main(["status"])
        check("TV-Programm: Stand" in out.getvalue() and "nur aus dem Heimnetz" in out.getvalue(), "Konsole: %s" % out.getvalue())
        srv.shutdown()

        # App-Updates über den Server (privates Repo: Token nur am Server, Geräte laden vom Server)
        gh, gh_base, seen = fake_github()
        updates.API = gh_base
        check(web.get("/api/v1/update/android", headers=tk2).json()["available"] is False, "ohne Update nichts da")
        check(web.put("/api/admin/updates/token", headers=H, json={"token": "ghp_test"}).status_code == 200, "Token setzen")
        check(web.get("/api/admin/updates").json()["tokenSet"] is True, "Token gesetzt")
        ust = updates.check_once()
        check(ust.get("build") == 42 and not ust.get("error"), "Update geholt: %r" % ust)
        check(all(v is None for v in seen.values()) and len(seen) == 2, "Token nicht an Umleitungsziel: %r" % seen)
        ui = web.get("/api/v1/update/android", headers=tk2, params={"build": 41}).json()
        check(ui["available"] is True and ui["build"] == 42 and ui["size"] == 7, "Update angeboten: %r" % ui)
        check(web.get("/api/v1/update/android", headers=tk2, params={"build": 42}).json()["available"] is False, "aktuell")
        f = web.get("/api/v1/update/android/file", headers=dict(tk2, **{"Accept-Encoding": "gzip"}))
        check(f.status_code == 200 and f.content == b"APKDATA", "APK-Download: %r" % f.content[:20])
        check(web.get("/api/v1/update/android/file").status_code == 401, "Download nur angemeldet")
        check(web.get("/api/v1/update/linux", headers=tk2).json()["available"] is False, "Linux nicht im Release")
        check("path" not in json.dumps(web.get("/api/admin/updates").json()), "keine Pfade an die Verwaltung")
        updates._wake.clear()
        check(web.post("/api/v1/updates/notify").status_code == 202 and updates._wake.is_set(), "Build meldet neue Version")
        updates._wake.clear()
        gh.shutdown()

        # Fehlerbericht vom Gerät -> in der Verwaltung sichtbar
        mailed = []
        abo.send_mail = lambda st_, subj, body, to=None: mailed.append((subj, body))
        web.put("/api/admin/abo/settings", headers=H, json={"mailTo": "ich@example.org", "smtpHost": "mail.example.org"})
        check(web.get("/api/admin/abo", headers=H).json()["settings"]["crashMail"] is True, "Absturz-Mails standardmäßig an")
        check(web.post("/api/v1/crash", headers=dict(tk2, **{"X-Device": "Pixel"}), json={"text": "boom", "version": "0.1.9"}).status_code == 204, "Crash-Upload")
        for _ in range(50):
            if mailed:
                break
            time.sleep(0.05)
        check(mailed and "boom" in mailed[0][0] and "Pixel" in mailed[0][1], "Absturz-Mail an den Admin: %r" % mailed)
        check(web.post("/api/v1/crash", headers=dict(tk2, **{"X-Device": "Pixel"}), json={"text": "boom2", "version": "0.1.9"}).status_code == 204, "zweiter Bericht")
        time.sleep(0.3)
        check(len(mailed) == 1, "höchstens eine Absturz-Mail in 10 Minuten")
        web.delete("/api/admin/crashes", headers=H)
        check(web.post("/api/v1/crash", headers=dict(tk2, **{"X-Device": "Pixel"}), json={"text": "boom", "version": "0.1.9"}).status_code == 204, "Crash-Upload")
        cr = web.get("/api/admin/crashes").json()
        check(len(cr) == 1 and cr[0]["user"] == "oma" and cr[0]["device"] == "Pixel", "Crash-Liste: %r" % cr)
        check(web.delete("/api/admin/crashes", headers=H).status_code == 204 and web.get("/api/admin/crashes").json() == [], "Crashes löschen")
        # Rohdaten älterer Apps: Steuerzeichen und Zeichensalat bleiben draußen, der Rest bleibt lesbar; Mail nennt den Grund
        roh = "Absturz im System-Code (nativ)\r\nZeit: 22:03 – Größe 3×4\n\x08\ufffd\x12FSTRONG\x00\n\ufffd\ufffd\n\n\n\tan Stelle 1\nMeldung: EGL_BAD_ALLOC\n"
        main._crash_mailed[0] = 0.0
        mailed.clear()
        check(web.post("/api/v1/crash", headers=dict(tk2, **{"X-Device": "Stick"}), json={"text": roh, "version": "1.2.3"}).status_code == 204, "Bericht mit Rohdaten")
        want = "Absturz im System-Code (nativ)\nZeit: 22:03 – Größe 3×4\nFSTRONG\n\n\tan Stelle 1\nMeldung: EGL_BAD_ALLOC"
        cr = web.get("/api/admin/crashes").json()
        check(cr[0]["text"] == want, "Bericht lesbar: %r" % cr[0]["text"])
        for _ in range(50):
            if mailed:
                break
            time.sleep(0.05)
        check(mailed and "EGL_BAD_ALLOC" in mailed[0][0], "Betreff nennt den Grund: %r" % mailed)
        web.delete("/api/admin/crashes", headers=H)

        # Favoriten-Sync mit Versionen
        check(web.get("/api/v1/data/favorites", headers=tok).json()["version"] == 0, "leer")
        v1 = web.put("/api/v1/data/favorites", headers=tok, json={"baseVersion": 0, "data": {"favorites": [1]}}).json()
        check(v1["version"] == 1, "v1")
        conflict = web.put("/api/v1/data/favorites", headers=tok, json={"baseVersion": 0, "data": {"favorites": [2]}})
        check(conflict.status_code == 409 and conflict.json()["data"] == {"favorites": [1]}, "Konflikt erkannt")
        check(web.put("/api/v1/data/favorites", headers=tok, json={"baseVersion": 1, "data": {"favorites": [3]}}).json()["version"] == 2, "v2")

        # zweites Gerät sieht alles
        t2 = {"Authorization": "Bearer " + web.post("/api/v1/auth/login", json={"username": "papa", "password": "papa123"}).json()["token"]}
        check(web.get("/api/v1/data/favorites", headers=t2).json()["data"] == {"favorites": [3]}, "Gerät 2 synchron")

        # Einstellungs-Abgleich pro Gerät: anfangs ungefragt, dann für dieses und ein anderes Gerät schaltbar
        m1 = web.get("/api/v1/me", headers=tok).json()
        check(m1["device"]["current"] and m1["device"]["settingsSync"] is None and len(m1["devices"]) >= 2, "Geräteliste: %r" % m1.get("devices"))
        other = next(d for d in m1["devices"] if not d["current"])
        check(web.put("/api/v1/devices/" + m1["device"]["id"], headers=tok, json={"settingsSync": True}).status_code == 200, "eigenes Gerät an")
        check(web.put("/api/v1/devices/" + other["id"], headers=tok, json={"settingsSync": False}).status_code == 200, "anderes Gerät aus")
        m2 = web.get("/api/v1/me", headers=t2).json()
        check(m2["device"]["settingsSync"] is False, "anderes Gerät sieht seinen Schalter: %r" % m2["device"])
        check(web.put("/api/v1/devices/0123456789abcdef", headers=tok, json={"settingsSync": True}).status_code == 404, "fremdes Gerät")
        check(web.put("/api/v1/devices/" + m1["device"]["id"], headers=tk2, json={"settingsSync": True}).status_code == 404, "Gerät eines anderen Benutzers")
        # Gerät entfernen (eigenes Konto) und in der Verwaltung
        extra = {"Authorization": "Bearer " + web.post("/api/v1/auth/login", json={"username": "papa", "password": "papa123", "device": "Alte Box"}).json()["token"]}
        did = next(d["id"] for d in web.get("/api/v1/me", headers=tok).json()["devices"] if d["name"] == "Alte Box")
        check(web.delete("/api/v1/devices/" + did, headers=tok).status_code == 204 and web.get("/api/v1/me", headers=extra).status_code == 401,
              "Gerät entfernt -> abgemeldet")
        check(web.delete("/api/v1/devices/" + did, headers=tok).status_code == 404, "schon weg")
        extra = {"Authorization": "Bearer " + web.post("/api/v1/auth/login", json={"username": "papa", "password": "papa123", "device": "Alte Box 2"}).json()["token"]}
        adev = web.get("/api/admin/users/%d/devices" % u["id"]).json()
        did2 = next(d["id"] for d in adev if d["name"] == "Alte Box 2")
        check(web.delete("/api/admin/users/%d/devices/%s" % (u["id"], did2), headers=H).status_code == 204
              and web.get("/api/v1/me", headers=extra).status_code == 401, "Verwaltung entfernt Gerät")
        st1 = web.put("/api/v1/data/settings", headers=tok, json={"baseVersion": 0, "data": {"quality": "UHD"}}).json()
        check(st1["version"] == 1 and web.get("/api/v1/data/settings", headers=t2).json()["data"] == {"quality": "UHD"}, "Einstellungen als Datenblock")

        # Verwaltung sieht und ändert die Favoriten des Benutzers (gleiche Versionierung wie die Geräte)
        af = web.get("/api/admin/users/%d/favorites" % u["id"]).json()
        check(af["version"] == 2 and af["data"] == {"favorites": [3]}, "Admin sieht Favoriten: %r" % af)
        check(web.put("/api/admin/users/%d/favorites" % u["id"], headers=H, json={"baseVersion": 1, "data": {}}).status_code == 409, "Admin-Konflikt")
        check(web.put("/api/admin/users/%d/favorites" % u["id"], headers=H, json={"baseVersion": 2, "data": {"favorites": [4]}}).json()["version"] == 3, "Admin speichert")
        check(web.get("/api/v1/data/favorites", headers=t2).json()["device"] == "Verwaltung", "Gerät sieht Änderung der Verwaltung")

        # Admin sperrt Benutzer -> Geräte sofort abgemeldet
        web.put("/api/admin/users/%d" % u["id"], headers=H, json={"disabled": True})
        check(web.get("/api/v1/me", headers=tok).status_code == 401, "gesperrt -> abgemeldet")

        # Admin-Logout, dann Login nur mit Passwort + Code
        web.post("/api/admin/logout", headers=H)
        web.cookies.clear()
        check(web.get("/api/admin/users").status_code == 401, "nach Logout gesperrt")
        check(web.post("/api/admin/login", json={"username": "patrick-admin", "password": "sehr-geheim-123", "code": "123456"}).status_code == 401,
              "falscher Code")
        # derselbe Code wie bei der Einrichtung darf nicht noch einmal funktionieren (Replay)
        used = code_now(secret)
        r1 = web.post("/api/admin/login", json={"username": "patrick-admin", "password": "sehr-geheim-123", "code": used})
        if r1.status_code == 200:
            web.post("/api/admin/logout", headers=H); web.cookies.clear()
            r2 = web.post("/api/admin/login", json={"username": "patrick-admin", "password": "sehr-geheim-123", "code": used})
            check(r2.status_code == 401, "Code-Wiederverwendung abgelehnt")
        nxt = web.post("/api/admin/login", json={"username": "patrick-admin", "password": "sehr-geheim-123", "code": code_now(secret, 1)})
        check(nxt.status_code == 200, "Login mit Passwort + Code: %s" % nxt.text)

    # Netzwerk-Sperre: aus dem Internet ist die Verwaltung nicht erreichbar
    with TestClient(main.app) as web, Peer("8.8.8.8"):
        check(web.get("/admin").status_code == 403, "Admin-Seite von außen gesperrt")
        check(web.post("/api/admin/login", json={"username": "a", "password": "b", "code": "1"}).status_code == 403, "Admin-API von außen gesperrt")
        check(web.get("/api/v1/health").status_code == 200, "App-API von außen erreichbar")

    # Nicht eingetragener Reverse-Proxy im Heimnetz: Verwaltung trotzdem gesperrt
    with TestClient(main.app) as web:
        r = web.get("/admin", headers={"X-Forwarded-For": "8.8.8.8"})
        check(r.status_code == 403, "Proxy ohne Eintrag darf Verwaltung nicht öffnen (%s)" % r.status_code)
        check(web.get("/api/v1/health", headers={"X-Forwarded-For": "8.8.8.8"}).status_code == 200, "App-API über Proxy ok")

    # Reverse-Proxy: X-Forwarded-For nur vom eingetragenen Proxy
    p = security.NetworkPolicy("192.168.0.0/16", "10.9.9.9")
    check(p.client_ip("10.9.9.9", "8.8.8.8") == "8.8.8.8", "XFF vom Proxy")
    check(p.client_ip("192.168.1.5", "8.8.8.8") == "192.168.1.5", "XFF von Fremden ignoriert")

    # Platte voll bzw. Datenbank gesperrt: verständliche Meldung, nichts bleibt hängen, danach geht es normal weiter
    connect = db.connect

    def no_room():
        c = connect()
        c.execute("PRAGMA max_page_count = %d" % c.execute("PRAGMA page_count").fetchone()[0])
        return c

    def locked():
        raise sqlite3.OperationalError("database is locked")

    def write(size):
        with db.tx() as c:
            c.execute("INSERT INTO settings (key, value) VALUES ('test_platte', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", ("x" * size,))

    @main.app.get("/test-platte")
    def _write_much():
        write(3_000_000)
        return {}

    with TestClient(main.app, raise_server_exceptions=False) as web:
        for broken, word in ((no_room, "Speicherplatz"), (locked, "beschäftigt")):
            db.connect = broken
            r = web.get("/test-platte")
            check(r.status_code == 503 and word in r.json()["detail"], "Datenbankfehler: Meldung (%s %s)" % (r.status_code, r.text[:120]))
            db.connect = connect
            done = threading.Thread(target=write, args=(10,), daemon=True)
            done.start()
            done.join(5)
            check(not done.is_alive(), "Datenbankfehler (%s): danach klemmt nichts" % word)
        check(web.get("/test-platte").status_code == 200, "Platte wieder frei: Schreiben geht")
    write(0)

    # Throttle
    t = security.Throttle(limit=2, lock_seconds=60)
    t.fail("k"); t.fail("k")
    check(t.blocked("k"), "Sperre nach Fehlversuchen")


if __name__ == "__main__":
    # Normalisierung muss mit dem Enigma2-Plugin (und damit mit der App) identisch sein
    here = os.path.join(ROOT, "app", "sdcore.py")
    there = os.path.join(ROOT, "..", "enigma2", "StreamDock", "sdcore.py")
    if os.path.exists(there):
        check(open(here, encoding="utf-8").read() == open(there, encoding="utf-8").read(),
              "server/app/sdcore.py weicht von enigma2/StreamDock/sdcore.py ab – bitte kopieren")
    run()
    for f in fails:
        print("FEHLER:", f)
    print("OK – Sync-Server-Tests bestanden" if not fails else "%d Fehler" % len(fails))
    sys.exit(1 if fails else 0)
