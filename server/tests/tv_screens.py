"""
TV-Oberfläche (/tv) im echten Browser prüfen und Bildschirmfotos machen (Chrome + Playwright, nicht in CI).
Aufruf: python3 server/tests/tv_screens.py <Ausgabeordner> [Stream.ts]
Startet einen Vorführ-Anbieter, einen Server mit Vorführ-Konto und bedient die Seite mit der Tastatur wie eine Fernbedienung.
"""
import json
import os
import sys
import tempfile
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, ROOT)
TMP = tempfile.mkdtemp(prefix="sdtv-")
os.environ["STREAMDOCK_DB"] = os.path.join(TMP, "sd.db")
os.environ["STREAMDOCK_EPG"] = "0"
os.environ["STREAMDOCK_UPDATES"] = "0"

OUT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else "/tmp/sdtv")
TS = sys.argv[2] if len(sys.argv) > 2 else "/tmp/demo.ts"

CHANNELS = [
    ("101", "AT: ORF 1 HD", "AT | Österreich", (180, 30, 40)), ("102", "AT: ORF 2 HD", "AT | Österreich", (190, 40, 50)),
    ("103", "AT: ORF III HD", "AT | Österreich", (120, 40, 140)), ("104", "AT: ServusTV HD", "AT | Österreich", (40, 40, 40)),
    ("105", "AT: ATV HD", "AT | Österreich", (220, 120, 20)), ("106", "AT: PULS 4 HD", "AT | Österreich", (30, 140, 200)),
    ("201", "DE: Das Erste HD", "DE | Vollprogramm", (20, 60, 140)), ("202", "DE: ZDF HD", "DE | Vollprogramm", (240, 120, 0)),
    ("203", "DE: 3sat HD", "DE | Vollprogramm", (200, 30, 60)), ("204", "DE: arte HD", "DE | Vollprogramm", (230, 80, 30)),
    ("301", "DE: Sky Sport 1 HD", "DE | Sky Sport", (10, 40, 100)), ("302", "DE: Sky Sport 2 HD", "DE | Sky Sport", (10, 40, 100)),
]
for n in range(1, 31):
    CHANNELS.append(("4%02d" % n, "DE: Regional %d" % n, "DE | Regional", (60, 60 + n * 4, 90)))
TITLES = ["Zeit im Bild", "Tagesschau", "Universum", "Der Bergdoktor", "Sport am Abend", "Kulturzeit", "Bundesland heute", "Tatort"]


def logo_png(name, col):
    from PIL import Image, ImageDraw, ImageFont
    import io
    img = Image.new("RGBA", (220, 124), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([6, 14, 214, 110], radius=16, fill=col + (255,))
    short = name.split(": ")[-1].replace(" HD", "")[:9]
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 40 if len(short) < 7 else 28)
    d.text((110, 62), short, font=font, fill=(255, 255, 255, 255), anchor="mm")
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


NO_CORS = os.environ.get("TV_NO_CORS") == "1"     # Anbieter ohne CORS: im Heimnetz über den Server


def provider():
    logos = dict((sid, logo_png(n, col)) for sid, n, _c, col in CHANNELS if not sid.startswith("4"))
    ts = open(TS, "rb").read() if os.path.exists(TS) else b"\x47" + b"\x00" * 187

    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *a):
            pass

        def send(self, body, ctype="application/json"):
            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            q = dict(urllib.parse.parse_qsl(u.query))
            if u.path == "/player_api.php":
                if q.get("action") == "get_live_categories":
                    cats = []
                    for _s, _n, c, _col in CHANNELS:
                        if c not in cats:
                            cats.append(c)
                    return self.send(json.dumps([{"category_id": str(i), "category_name": c} for i, c in enumerate(cats)]).encode())
                cats = []
                for _s, _n, c, _col in CHANNELS:
                    if c not in cats:
                        cats.append(c)
                base = "http://127.0.0.1:%d" % self.server.server_address[1]
                return self.send(json.dumps([{"stream_id": int(s), "name": n, "category_id": str(cats.index(c)),
                                              "stream_icon": ("%s/logo/%s.png" % (base, s)) if s in logos else ""}
                                             for s, n, c, _col in CHANNELS]).encode())
            if u.path.startswith("/logo/"):
                sid = u.path[6:].split(".")[0]
                if sid in logos:
                    return self.send(logos[sid], "image/png")
            if u.path.startswith("/live/"):
                self.send_response(200)
                self.send_header("Content-Type", "video/mp2t")
                if not NO_CORS:
                    self.send_header("Access-Control-Allow-Origin", "*")      # wie viele Xtream-Anbieter
                self.send_header("Content-Length", str(len(ts)))
                self.end_headers()
                try:
                    self.wfile.write(ts)
                except Exception:
                    pass
                return
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()

    srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return "http://127.0.0.1:%d" % srv.server_address[1]


def setup(base):
    from app import db
    from app.security import hash_password
    db.init(os.environ["STREAMDOCK_DB"])
    now = int(time.time())
    with db.tx() as c:
        c.execute("INSERT INTO users (username, display_name, password_hash, created_at) VALUES (?,?,?,?)",
                  ("patrick", "Patrick", hash_password("demo1234"), now))
        uid = c.execute("SELECT id FROM users WHERE username = 'patrick'").fetchone()[0]
        c.execute("INSERT INTO sources (id, name, type, server, created_at, updated_at) VALUES ('src1','Mein Anbieter','xtream',?,?,?)",
                  (base, now, now))
        c.execute("INSERT INTO sources (id, name, type, server, created_at, updated_at) VALUES ('src2','Zweitanbieter','xtream',?,?,?)",
                  (base, now, now))
        for sid in ("src1", "src2"):
            c.execute("INSERT INTO assignments (user_id, source_id, username, password) VALUES (?,?,?,?)", (uid, sid, "u", "p"))
        rows = []
        day0 = now - now % 3600 - 3600
        for i, (sid, _n, _c, _col) in enumerate(CHANNELS):
            t, k = day0 - (i % 3) * 900, i
            while t < now + 6 * 3600:
                ln = (30 + (k % 4) * 15) * 60
                rows.append(("src1", sid, t, t + ln, TITLES[k % len(TITLES)], "", ""))
                t += ln
                k += 1
        c.executemany("INSERT INTO epg (source_id, stream_id, start, stop, title, descr, ft) VALUES (?,?,?,?,?,?,?)", rows)
        favs = {"version": 1, "groups": ["Österreich", "Deutschland"], "smartLists": [], "favorites": []}
        from app import sdcore
        for pos, (sid, n, cat, _col) in enumerate(CHANNELS[:10]):
            nm = sdcore.normalize(n)
            favs["favorites"].append({"id": "f%s" % sid, "kind": "LIVE", "label": n, "anchorKey": nm.key, "slotKey": nm.slot_key,
                                      "quality": nm.quality, "lastStreamId": sid, "position": pos,
                                      "group": "Österreich" if sid.startswith("1") else "Deutschland"})
        c.execute("INSERT INTO user_data (user_id, name, version, data, device, updated_at) VALUES (?,?,?,?,?,?)",
                  (uid, "favorites", 1, json.dumps(favs), "Demo", now))


def server():
    import uvicorn
    from app import main
    cfg = uvicorn.Config(main.app, host="127.0.0.1", port=8899, log_level="warning")
    srv = uvicorn.Server(cfg)
    threading.Thread(target=srv.run, daemon=True).start()
    for _ in range(100):
        if srv.started:
            return
        time.sleep(0.05)


def main():
    base = provider()
    setup(base)
    server()
    os.makedirs(OUT, exist_ok=True)
    from playwright.sync_api import sync_playwright
    errors = []
    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path="/usr/bin/google-chrome", args=["--autoplay-policy=no-user-gesture-required"])
        page = b.new_context(viewport={"width": 1920, "height": 1080}, bypass_csp=True).new_page()
        page.on("pageerror", lambda e: errors.append("Seitenfehler: %s" % e))
        page.on("console", lambda m: m.type == "error" and "404" not in m.text and not (NO_CORS and any(x in m.text for x in ("CORS", "Failed to fetch", "ERR_FAILED"))) and
                errors.append("Konsole: %s" % m.text))
        page.on("response", lambda r: r.status >= 400 and not r.url.endswith("/favicon.ico") and not ".m3u8" in r.url and
                errors.append("HTTP %d %s" % (r.status, r.url)))
        proxied = []
        page.on("request", lambda r: "/tv/play/" in r.url and proxied.append(r.url))

        def shot(name, wait=600):
            page.wait_for_timeout(wait)
            page.screenshot(path=os.path.join(OUT, name + ".png"))
            print(os.path.join(OUT, name + ".png"))

        def key(*names, wait=120):
            for n in names:
                page.keyboard.press(n)
                page.wait_for_timeout(wait)

        page.goto("http://127.0.0.1:8899/tv")
        page.wait_for_selector("#login:not(.hidden)")
        shot("01-anmelden", 300)
        # Mit Handy anmelden: Code vom Bildschirm, das Handy (angemeldet) gibt frei – der Fernseher meldet sich selbst an
        page.wait_for_function("document.getElementById('lcode').textContent.length > 5")
        code = page.inner_text("#lcode").replace(" ", "")
        import urllib.request

        def post(path, body, token=None):
            h = {"Content-Type": "application/json"}
            if token:
                h["Authorization"] = "Bearer " + token
            req = urllib.request.Request("http://127.0.0.1:8899" + path, data=json.dumps(body).encode(), headers=h)
            return json.loads(urllib.request.urlopen(req).read())
        phone = post("/api/v1/auth/login", {"username": "patrick", "password": "demo1234", "device": "Handy"})["token"]
        if post("/api/v1/pair/approve", {"code": code}, phone).get("device") != "Fernseher (Browser)":
            errors.append("Freigabe vom Handy")
        page.wait_for_function("window.StreamDockTV && window.StreamDockTV.state.groups.length > 0", timeout=15000)
        page.wait_for_timeout(800)
        key("ArrowDown")
        shot("02-live-tv", 900)
        key("Enter")
        page.wait_for_timeout(2500)
        playing = page.evaluate("(function(){var v=document.getElementById('video');return {t:v.currentTime,w:v.videoWidth,"
                                "cls:v.className,mode:window.StreamDockTV.state.playMode};})()")
        print("Vorschau:", playing)
        want = "proxy" if NO_CORS else "mpegts"
        if playing.get("mode") != want or bool(proxied) != NO_CORS:
            errors.append("Wiedergabeweg falsch (erwartet %s): %r, durchgereicht: %d" % (want, playing, len(proxied)))
        shot("03-vorschau", 200)
        key("Enter")
        page.wait_for_timeout(1500)
        shot("04-vollbild", 200)
        key("Enter")
        shot("05-senderliste-vollbild", 400)
        key("Escape", "Escape")
        # Alle Sender: Seitenleiste -> Alle Sender
        key("ArrowLeft", "ArrowLeft")
        key("ArrowDown", "Enter", wait=400)
        page.wait_for_function("window.StreamDockTV.state.section === 'all' && window.StreamDockTV.state.chans.length > 0")
        key("ArrowDown", wait=500)
        key("ArrowRight", "Enter", "Enter", wait=200)
        key("ArrowLeft", "ArrowDown", wait=500)
        key("ArrowRight", "ArrowDown", "Enter", wait=300)
        shot("06-alle-sender", 600)
        key("ArrowRight", "Enter", wait=400)
        shot("07-hinzufuegen", 300)
        key("ArrowDown", "ArrowDown", "Enter", wait=300)
        page.keyboard.type("Doku")
        key("Enter", wait=1200)
        st = page.evaluate("window.StreamDockTV.state.groups.map(function(g){return g.name + ':' + g.items.length})")
        print("Gruppen:", st)
        if "Doku:3" not in st:
            errors.append("Hinzufügen fehlgeschlagen: %r" % st)
        shot("08-hinzugefuegt", 300)
        # Suche mit seitenweisem Blättern
        key("Escape")
        key("ArrowLeft", "ArrowUp", "ArrowUp", "Enter", wait=300)
        page.keyboard.type("regional")
        key("Enter", wait=1200)
        key("PageDown", "PageDown", wait=300)
        shot("09-suche", 600)
        n = page.evaluate("window.StreamDockTV.lists().res.index")
        if n < 14:
            errors.append("Blättern in der Suche: Position %s" % n)
        # Konto → Passwort ändern (bisheriges, neues, wiederholen, andere Geräte: Nein)
        key("ArrowLeft", "ArrowDown", "ArrowDown", "ArrowDown", "ArrowDown", "Enter", wait=300)
        shot("10-konto", 300)
        key("Enter", wait=300)
        for text in ("demo1234", "neues-passwort", "neues-passwort"):
            page.keyboard.type(text)
            key("Enter", wait=300)
        key("ArrowDown", "Enter", wait=900)
        shot("11-passwort-geaendert", 200)
        import urllib.request
        req = urllib.request.Request("http://127.0.0.1:8899/api/v1/auth/login", data=json.dumps(
            {"username": "patrick", "password": "neues-passwort"}).encode(), headers={"Content-Type": "application/json"})
        try:
            urllib.request.urlopen(req).read()
            print("Passwort geändert:", page.inner_text("#toast") if page.query_selector("#toast") else "")
        except Exception as e:
            errors.append("Anmeldung mit neuem Passwort: %s" % e)
        if page.evaluate("window.StreamDockTV.state.token") is None:
            errors.append("Fernseher wurde abgemeldet")
        b.close()
    for e in errors:
        print("FEHLER:", e)
    print("OK" if not errors else "%d Fehler" % len(errors))
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
