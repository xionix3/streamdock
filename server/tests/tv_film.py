"""
Fernseher-Seite (/tv) im echten Browser: Umschalten, Filme, Serien und vergangene Sendungen mit Fernbedienung und Maus (Chrome + Playwright, ffmpeg).
Aufruf: python3 server/tests/tv_film.py <Ausgabeordner> [zapping films series archive mouse relayed dolby]   ohne Angabe: alles
Startet einen nachgemachten Anbieter (scripts/fake-xtream.py) und einen echten Sync-Server (scripts/test-server.py). Ein Teil läuft über
https wie hinter einem Reverse-Proxy: Dort darf der Browser nichts von http-Adressen laden, alles geht über den Server.
"""
import asyncio
import hashlib
import io
import json
import os
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else "/tmp/tv-film")
TMP = tempfile.mkdtemp(prefix="tvfilm-")
CHROME = next((p for p in ("/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/usr/bin/chromium") if os.path.exists(p)), None)
fails = []
started = []


def ok(cond, text):
    print(("OK     " if cond else "FEHLER ") + text, flush=True)
    if not cond:
        fails.append(text)
    return bool(cond)


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def ff(*args):
    subprocess.run(["ffmpeg", "-v", "error", "-y"] + list(args), check=True)


def media():
    """Testfilme: 4 Minuten; „dolby“ mit einem Ton, den Chrome nicht kann; dazu Abschnitte für vergangene Sendungen."""
    ts = os.path.join(TMP, "stream.ts")
    ff("-f", "lavfi", "-i", "testsrc2=size=640x360:rate=25", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "240",
       "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "50", "-c:a", "aac", "-b:a", "96k", "-f", "mpegts", ts)
    for name, sound in (("aac", "copy"), ("dolby", "ac3")):
        d = os.path.join(TMP, name)
        os.makedirs(d)
        ff("-i", ts, "-c:v", "copy", "-c:a", sound, "-movflags", "+faststart", os.path.join(d, "film.mp4"))
        ff("-i", ts, "-c:v", "copy", "-c:a", sound, os.path.join(d, "film.mkv"))
    os.makedirs(os.path.join(TMP, "hls"))
    ff("-i", ts, "-c", "copy", "-f", "segment", "-segment_time", "4", "-segment_format", "mpegts", os.path.join(TMP, "hls", "seg%03d.ts"))
    return ts


def run(cmd, **env):
    p = subprocess.Popen([sys.executable] + cmd, env=dict(os.environ, **env), stdout=open(os.path.join(TMP, "log-%d.txt" % len(started)), "w"), stderr=subprocess.STDOUT)
    started.append(p)
    return p


def up(url):
    for _ in range(150):
        try:
            return urllib.request.urlopen(url, timeout=5).read()
        except OSError:
            time.sleep(0.2)
    raise SystemExit("antwortet nicht: " + url)


class World:
    """Anbieter und Server, wahlweise mit https davor."""

    def __init__(self, ts, films):
        self.pp, self.sp = free_port(), free_port()
        run([os.path.join(ROOT, "scripts", "fake-xtream.py"), str(self.pp), "60", "400", "50"], STREAM_FILE=ts, STREAM_SECONDS="240", REALTIME="1",
            HLS_DIR=os.path.join(TMP, "hls"), FILM_DIR=os.path.join(TMP, films))
        up("http://127.0.0.1:%d/control?epg=1800" % self.pp)
        run([os.path.join(ROOT, "scripts", "test-server.py"), str(self.sp), "http://127.0.0.1:%d" % self.pp])
        self.url = "http://127.0.0.1:%d" % self.sp
        up(self.url + "/tv")
        r = urllib.request.Request(self.url + "/api/v1/auth/login", data=json.dumps({"username": "test", "password": "testtest", "device": "PC"}).encode(),
                                   headers={"Content-Type": "application/json"})
        self.token = json.loads(urllib.request.urlopen(r).read())["token"]

    def control(self, q):
        return urllib.request.urlopen("http://127.0.0.1:%d/control?%s" % (self.pp, q), timeout=10).read().decode()

    def https(self):
        """TLS davor wie beim Reverse-Proxy -> Adresse"""
        key, cert, port, target = os.path.join(TMP, "key.pem"), os.path.join(TMP, "cert.pem"), free_port(), self.sp
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", cert, "-days", "2", "-subj", "/CN=localhost"], check=True, capture_output=True)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(cert, key)

        async def pump(r, w):
            try:
                while True:
                    d = await r.read(65536)
                    if not d:
                        break
                    w.write(d)
                    await w.drain()
            except Exception:
                pass
            finally:
                w.close()

        async def conn(r, w):
            r2, w2 = await asyncio.open_connection("127.0.0.1", target)
            await asyncio.gather(pump(r, w2), pump(r2, w))

        async def serve():
            srv = await asyncio.start_server(conn, "127.0.0.1", port, ssl=ctx)
            async with srv:
                await srv.serve_forever()
        threading.Thread(target=lambda: asyncio.run(serve()), daemon=True).start()
        time.sleep(0.5)
        return "https://localhost:%d" % port


def poster(url):
    from PIL import Image, ImageDraw
    h = hashlib.md5(url.encode()).digest()
    im = Image.new("RGB", (300, 440), tuple(40 + x % 170 for x in h[:3]))
    d = ImageDraw.Draw(im)
    d.ellipse([60 + h[6] % 80, 60, 200 + h[6] % 80, 200], fill=tuple(20 + x % 200 for x in h[3:6]))
    d.rectangle([20, 330, 200 + h[7] % 80, 350], fill=(255, 255, 255))
    buf = io.BytesIO()
    im.save(buf, "JPEG", quality=80)
    return buf.getvalue()


GRID = "StreamDockTV.lists().grid"


class Tv:
    def __init__(self, pw, world, base=None, size=(1920, 1080), ua=None, quiet=()):
        self.problems, self.world = [], world
        self.b = pw.chromium.launch(executable_path=CHROME, args=["--autoplay-policy=no-user-gesture-required"])
        kw = {"viewport": {"width": size[0], "height": size[1]}, "ignore_https_errors": True}
        if ua:
            kw["user_agent"] = ua
        self.page = p = self.b.new_context(**kw).new_page()
        skip = ("404", "ERR_CONNECTION_REFUSED", "ERR_NAME_NOT") + tuple(quiet)
        p.on("pageerror", lambda e: self.problems.append("Seitenfehler: %s" % e))
        p.on("console", lambda m: m.type == "error" and not any(x in m.text for x in skip) and self.problems.append("Konsole: %s" % m.text))
        p.on("response", lambda r: r.status >= 500 and not any(x in r.url for x in quiet) and self.problems.append("HTTP %d %s" % (r.status, r.url[:160])))
        p.add_init_script("try{localStorage.setItem('sd.token','%s');localStorage.setItem('sd.user','Test')}catch(e){}" % world.token)
        p.route(lambda u: "/tv/bild" in u or "/images/" in u, lambda r: r.fulfill(body=poster(r.request.url), content_type="image/jpeg"))
        self.js = p.evaluate
        p.goto((base or world.url) + "/tv")
        self.wait("window.StreamDockTV && StreamDockTV.state.groups.length > 0", "Seite geladen")

    def wait(self, cond, text, sec=20):
        for _ in range(sec * 10):
            if self.js("!!(%s)" % cond):
                return True
            self.page.wait_for_timeout(100)
        return ok(False, "wartet vergeblich: " + text)

    def shot(self, name, ms=300):
        self.page.wait_for_timeout(ms)
        self.page.screenshot(path=os.path.join(OUT, name + ".png"))

    def key(self, *names, ms=120):
        for k in names:
            self.page.keyboard.press(k)
            self.page.wait_for_timeout(ms)

    def long_ok(self):
        self.page.keyboard.down("Enter")
        self.page.wait_for_timeout(750)
        self.page.keyboard.up("Enter")
        self.page.wait_for_timeout(250)

    def section(self, name):
        self.js("(function(){var t=StreamDockTV; t.state.focus='rail'; t.state.railIdx=%d})()" % ["search", "live", "all", "movie", "series"].index(name))
        self.key("Enter")
        if name in ("movie", "series"):
            self.wait("StreamDockTV.vod() && StreamDockTV.vod().cats.length > 0 && %s.total > 0" % GRID, "Listen von „%s“" % name)
            self.wait("%s.cur()" % GRID, "erste Seite")

    def category(self, name):
        i = self.js("(function(){var c=StreamDockTV.vod().cats; for (var i=0;i<c.length;i++) { if (c[i].n.indexOf(%s) === 0) { return i; } } return -1})()" % json.dumps(name))
        if i < 0:
            return False
        self.js("(function(){var l=StreamDockTV.lists().cats; StreamDockTV.state.focus='cats'; l.index=%d; l.draw()})()" % i)
        self.key("Enter")
        return self.wait("%s.cur()" % GRID, "Kategorie „%s“" % name)

    def cats(self):
        return self.js("StreamDockTV.vod().cats.map(function(c){return c.n})")

    def menu(self):
        return self.js("[].map.call(document.querySelectorAll('#mlist .row'), function(r){return r.textContent})")

    def film(self):
        """-> {way, pos, t, dur, title, paused} der laufenden Wiedergabe, None = keine"""
        return self.js("(function(){var f=StreamDockTV.film(), v=document.getElementById('video'); return f && {way: f.way && f.way.t, ready: f.ready, t: v.currentTime, "
                       "pos: (f.base || 0) + v.currentTime, dur: f.dur, title: f.title, sub: f.sub, paused: v.paused, w: v.videoWidth, cls: v.className}})()")

    def plays(self, text, sec=25):
        """Bild da und läuft?"""
        self.wait("StreamDockTV.film() && StreamDockTV.film().ready && document.getElementById('video').videoWidth > 0", text, sec)
        a = self.film() or {"t": -1}
        self.page.wait_for_timeout(1500)
        b = self.film() or {"t": -2}
        return ok(b["t"] > a["t"] + 0.5 and b.get("w", 0) > 0 and b.get("cls") == "full", "%s: läuft (%s, %.0f s von %s)" % (text, b.get("way"), b.get("pos", -1), b.get("dur")))

    def toast(self):
        return self.js("document.getElementById('toast').textContent")

    def close(self, name):
        for p in self.problems:
            ok(False, "%s – %s" % (name, p))
        self.b.close()


def zapping(pw, w):
    print("== Zwischen zwei Sendern wechseln", flush=True)
    tv = Tv(pw, w)

    def now():
        return tv.js("StreamDockTV.state.playing.n")

    def leads_to(name):
        """Steht im Hinweis, wohin ▶ führt? (lange Namen gekürzt)"""
        h = tv.js("document.getElementById('ohint').textContent")
        return "▶ zurück zu %s ·" % (name if len(name) <= 28 else name[:27].rstrip() + "…") in h

    def runs(text):
        for _ in range(12):                               # gleich nach dem Umschalten läuft kurz noch der vorige
            tv.wait("document.getElementById('video').videoWidth > 0", text)
            t = tv.js("document.getElementById('video').currentTime")
            tv.page.wait_for_timeout(1500)
            if tv.js("document.getElementById('video').currentTime") > t + 0.5:
                return ok(True, text + ": Bild läuft")
        return ok(False, text + ": Bild läuft nicht")

    tv.key("Enter")
    tv.wait("StreamDockTV.state.playing && document.getElementById('video').videoWidth > 0", "Sender läuft")
    tv.key("Enter")
    tv.wait("StreamDockTV.state.watching", "Vollbild")
    a = now()
    ok("▶" not in tv.js("document.getElementById('ohint').textContent"), "noch kein letzter Sender")
    runs(a)
    tv.page.wait_for_timeout(10500)                       # gezählt wird, was länger als 10 s läuft
    tv.key("ArrowDown", ms=800)
    b = now()
    ok(b != a and leads_to(a), "%s → %s, ▶ führt zurück" % (a, b))
    tv.shot("00-umgeschaltet", 100)
    runs(b)
    tv.key("ArrowRight", ms=800)
    ok(now() == a and leads_to(b), "nur kurz hineingeschaut, ▶ zurück: %s" % now())
    runs(a)
    tv.key("ArrowRight", ms=800)
    ok(now() == b, "▶ wieder hin: %s" % now())
    runs(b)
    tv.key("0", ms=800)
    ok(now() == a, "0 geht auch: %s" % now())
    tv.key("ArrowRight", "ArrowRight", "ArrowRight", ms=150)
    ok(now() == b, "schnell dreimal: %s" % now())
    runs(b)
    tv.key("Escape", ms=600)
    ok(not tv.js("StreamDockTV.state.watching"), "Zurück = Übersicht")
    tv.close("Umschalten")


def films(pw, w):
    print("== Filme mit der Fernbedienung", flush=True)
    tv = Tv(pw, w)
    tv.key("Enter")
    tv.page.wait_for_timeout(2500)
    tv.section("movie")
    ok(tv.js("document.getElementById('video').className") == "corner", "der laufende Sender bleibt klein im Bild")
    ok(tv.cats()[:2] == ["Suchen …", "Neu hinzugefügt"] and tv.js(GRID + ".total") == 300, "Kategorien: %r" % tv.cats()[:3])
    tv.shot("01-filme", 700)
    tv.key("ArrowRight", "ArrowRight", "ArrowDown")
    ok(tv.js(GRID + ".index") == 8, "mit den Pfeilen durch die Bilder")
    tv.key("ArrowUp", "ArrowUp", ms=300)                  # schneller hintereinander gilt als gehaltene Taste
    ok(tv.js(GRID + ".index") >= 294, "oben ▲ → letzte Reihe (%s)" % tv.js(GRID + ".index"))
    tv.wait(GRID + ".cur()", "letzte Seite nachgeladen")
    tv.key("ArrowDown")
    ok(tv.js(GRID + ".index") < 7, "unten ▼ → erste Reihe")
    tv.category("DE|")
    tv.key("ArrowRight", "Enter")
    tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.info", "Angaben zum Film")
    tv.shot("02-film", 500)
    tv.key("Enter")
    tv.plays("Film")
    at = tv.film()["pos"]
    tv.key("ArrowRight", "ArrowRight", ms=80)
    tv.shot("03-spulen", 100)
    tv.page.wait_for_timeout(2500)
    ok(at + 18 < tv.film()["pos"] < at + 30, "2× ▶ → 20 s vor (%.0f → %.0f)" % (at, tv.film()["pos"]))
    tv.page.wait_for_timeout(700)
    tv.key(*["ArrowRight"] * 6, ms=60)                    # gehalten geht es schneller: 3 × 10 s, 3 × 30 s
    tv.page.wait_for_timeout(1000)
    tv.plays("nach dem Spulen")
    ok(130 < tv.film()["pos"] < 160, "gehalten immer schneller (%.0f s)" % tv.film()["pos"])
    tv.key("Enter")
    a = tv.film()
    tv.page.wait_for_timeout(900)
    ok(tv.film()["paused"] and tv.film()["t"] == a["t"], "OK = Pause")
    tv.shot("04-pause", 100)
    tv.key("Enter")
    tv.page.wait_for_timeout(300)
    tv.key("Escape")
    tv.wait("!StreamDockTV.film() && /Weiter ab/.test(document.getElementById('vb').textContent)", "zurück: „Weiter ab …“")
    ok(True, "Zurück → " + tv.js("document.getElementById('vb').textContent"))
    tv.shot("05-weiter")
    tv.key("Enter")
    tv.plays("Weiterschauen")
    ok(tv.film()["pos"] > 120, "an der gemerkten Stelle (%.0f s)" % tv.film()["pos"])
    tv.key("Escape")
    tv.wait("!StreamDockTV.film()", "Film zu")
    tv.key("Escape")
    tv.wait("StreamDockTV.vod().cats[1].n === 'Weiterschauen'", "Kategorie „Weiterschauen“")
    tv.category("Weiterschauen")
    tv.key("Enter")
    tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.info", "Angaben")
    tv.key("ArrowRight", "ArrowRight", "ArrowRight", "Enter")
    tv.wait("!/Weiter ab/.test(document.getElementById('vb').textContent)", "„Als ungesehen markieren“")
    tv.key("Escape")
    tv.wait("StreamDockTV.vod().cats[1].n !== 'Weiterschauen'", "danach nicht mehr unter „Weiterschauen“")
    # Suche und Favoriten
    tv.key("y")
    tv.page.wait_for_timeout(200)
    tv.page.keyboard.type("man sun")
    tv.key("Enter")
    tv.wait("StreamDockTV.vod().cat === '*suche'", "Suche")
    ok(tv.js(GRID + ".total") >= 1 and tv.js("StreamDockTV.state.focus") == "grid", "Suche: %d Treffer" % tv.js(GRID + ".total"))
    tv.long_ok()
    ok(tv.menu()[:2] == ["Öffnen", "Zu Favoriten …"], "Menü: %r" % tv.menu())
    tv.key("ArrowDown", "Enter", "Enter", ms=350)
    tv.wait("StreamDockTV.vod().cats.some(function(c){return c.n === 'Favoriten'})", "Kategorie „Favoriten“")
    tv.shot("06-suche")
    tv.close("Filme")


def series(pw, w):
    print("== Serien", flush=True)
    tv = Tv(pw, w)
    tv.section("series")
    tv.category("DE|")
    tv.key("Enter")
    tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.info", "Folgen")
    ok(tv.js("StreamDockTV.vod().detail.seasons.join()") == "1,2" and "S1 E1" in tv.js("document.getElementById('vb').textContent"), "Staffeln und erste Folge")
    tv.shot("10-serie", 400)
    tv.key("ArrowDown", "ArrowDown", "Enter")
    tv.plays("Folge 2")
    ok("S1 E2" in tv.film()["sub"], "die gewählte Folge: " + tv.film()["sub"])
    tv.wait("StreamDockTV.film() && /S2 E1/.test(StreamDockTV.film().sub)", "nächste Folge von selbst", 40)
    tv.plays("nächste Folge")
    tv.key("Escape")
    tv.wait("!StreamDockTV.film() && /Weiter mit S2 E1/.test(document.getElementById('vb').textContent)", "weiter mit der nächsten Folge")
    tv.shot("11-serie-danach")
    tv.close("Serien")


def not_just_begun():
    """Die Sendungen des Testservers beginnen zur Viertelstunde. In ihrer ersten Minute gibt es noch nichts „von Anfang an“."""
    t = time.time() % 900
    if t < 80 or t > 840:
        time.sleep((80 - t) % 900)


def archive(pw, w, base=None, https=False):
    not_just_begun()
    print("== Vergangene Sendungen%s" % (" über https" if https else ""), flush=True)
    tv = Tv(pw, w, base, quiet=("/tv/film/", "502", "Loader error", "IOException", "CORS policy", "ERR_FAILED"))
    ways = []
    for form in ("hls", "ts"):
        w.control("archiv=" + form)
        tv.section("live")
        tv.js("(function(){var l=StreamDockTV.lists().list; for (var i=0;i<l.items.length;i++) { if (l.items[i].a) { l.index=i; l.draw(); l.moved(); return; } }})()")
        tv.long_ok()
        m = tv.menu()
        if not ok(len(m) > 3 and "Sendung von Anfang an" in m[1] and "Vergangene Sendungen" in m[2], "Menü: %r" % m[:3]):
            break
        tv.key("ArrowDown", "ArrowDown", "Enter")
        tv.wait("document.querySelectorAll('#mlist .row').length > 5 && /Vergangenes/.test(document.getElementById('mlist').textContent)", "Liste der Sendungen")
        tv.shot("20-sendungen")
        tv.key("ArrowDown", "ArrowDown", "Enter")
        tv.plays("Sendung (%s)" % form, 40)
        ways.append(tv.film()["way"])
        at = tv.film()["pos"]
        tv.key(*["ArrowRight"] * 6, ms=60)
        tv.page.wait_for_timeout(1500)
        tv.plays("nach dem Spulen", 40)
        ok(at + 60 <= tv.film()["pos"] < at + 200, "gespult (%.0f → %.0f)" % (at, tv.film()["pos"]))
        tv.shot("21-sendung-" + form, 100)
        tv.key("Escape")
        tv.wait("!StreamDockTV.film()", "Sendung zu")
    print("       Wege: %r" % ways)
    # laufende Sendung von Anfang an, zurück zum Live-Bild
    not_just_begun()
    w.control("archiv=hls")
    tv.key("Enter")
    tv.wait("StreamDockTV.state.playing && document.getElementById('video').videoWidth > 0", "Sender läuft")
    tv.key("Enter")
    tv.page.wait_for_timeout(500)
    tv.long_ok()
    tv.key("ArrowDown", "Enter")
    tv.plays("von Anfang an", 40)
    ok(tv.film()["pos"] < 70, "beginnt vorne (%.0f s)" % tv.film()["pos"])
    tv.key("ArrowUp")
    tv.wait("!StreamDockTV.film() && StreamDockTV.state.watching && document.getElementById('video').videoWidth > 0", "▲ = zurück zum Live-Bild")
    # gibt es nicht mehr
    w.control("archiv=aus")
    tv.long_ok()
    tv.key("ArrowDown", "ArrowDown", "Enter")
    tv.wait("/Vergangenes/.test(document.getElementById('mlist').textContent)", "Liste")
    tv.key("ArrowDown", "ArrowDown", "ArrowDown", "Enter")
    tv.wait("/nicht \\(mehr\\) gespeichert/.test(document.getElementById('toast').textContent)", "sagt, dass es sie nicht mehr gibt", 60)
    tv.wait("!StreamDockTV.film() && StreamDockTV.state.watching", "danach wieder das Live-Bild")
    w.control("archiv=hls")
    tv.close("Archiv")


def mouse(pw, w):
    print("== Mit der Maus am PC", flush=True)
    tv = Tv(pw, w, size=(1366, 768))
    p = tv.page
    p.mouse.click(46, 308)
    tv.wait("StreamDockTV.vod() && %s.cur()" % GRID, "Filme angeklickt")
    for r in p.query_selector_all("#Vc .row"):
        if "Neu hinzugefügt" in r.text_content():
            b = r.bounding_box()
            p.mouse.click(b["x"] + 50, b["y"] + 12)
            break
    tv.wait("StreamDockTV.vod().cat === '*neu' && %s.total === 300 && %s.cur()" % (GRID, GRID), "Kategorie angeklickt")
    p.mouse.move(800, 400)
    p.mouse.wheel(0, 400)
    p.wait_for_timeout(300)
    ok(tv.js(GRID + ".top") > 0, "Mausrad blättert (Reihe %s)" % tv.js(GRID + ".top"))
    for _ in range(14):
        p.mouse.wheel(0, 1200)
        p.wait_for_timeout(50)
    tv.wait("%s.index === 299 && %s.cur()" % (GRID, GRID), "bis zum Ende, Seiten nachgeladen")
    p.mouse.click(700, 250, button="right")
    p.wait_for_timeout(300)
    ok(tv.menu()[:1] == ["Öffnen"], "Rechtsklick = Menü")
    tv.key("Escape")
    p.mouse.click(700, 250)
    tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.info", "Film angeklickt")
    b = p.query_selector("#vb .button").bounding_box()
    p.mouse.click(b["x"] + 30, b["y"] + 15)
    tv.plays("Abspielen angeklickt")
    b = p.query_selector("#fbar").bounding_box()
    p.mouse.click(b["x"] + b["width"] * 0.6, b["y"] + b["height"] / 2)
    p.wait_for_timeout(2000)
    ok(140 < tv.film()["pos"] < 155, "Klick auf den Balken springt (%.0f s)" % tv.film()["pos"])
    p.mouse.click(600, 300)
    p.wait_for_timeout(700)
    ok(tv.film()["paused"], "Klick ins Bild = Pause")
    p.mouse.dblclick(600, 300)
    tv.wait("!StreamDockTV.film() && StreamDockTV.vod().detail", "Doppelklick = zurück")
    p.mouse.click(900, 650, button="right")
    tv.wait("!StreamDockTV.vod().detail", "Rechtsklick = zurück zur Übersicht")
    p.mouse.click(46, 189)
    tv.wait("StreamDockTV.state.section === 'live' && getComputedStyle(document.getElementById('hero')).display === 'block'", "Live-TV sieht aus wie vorher")
    tv.close("Maus")


def relayed(pw, w, base):
    print("== Über https (alles über den Server)", flush=True)
    tv = Tv(pw, w, base)
    tv.section("movie")
    ok(tv.js(GRID + ".cur().l").startswith("/tv/bild?"), "Bilder über den Server")
    tv.key("ArrowRight", "Enter")
    tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.info", "Angaben")
    tv.key("Enter")
    tv.plays("Film")
    ok(tv.film()["way"] == "server", "über den Server")
    b = tv.page.query_selector("#fbar").bounding_box()
    tv.page.mouse.click(b["x"] + b["width"] * 0.9, b["y"] + b["height"] / 2)
    tv.page.wait_for_timeout(2500)
    ok(214 < tv.film()["pos"] < 226, "Spulen auch dort (%.0f s)" % tv.film()["pos"])
    tv.wait("!StreamDockTV.film()", "am Ende von selbst zurück", 45)
    ok(tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.item.done", "gilt als angesehen"), "gilt als angesehen")
    tv.key("Escape")
    ok("Weiterschauen" not in tv.cats(), "steht nicht unter „Weiterschauen“")
    tv.close("https")


def dolby(pw, w):
    print("== Film mit Dolby-Ton, Fernseher im Standby", flush=True)
    tv = Tv(pw, w)
    tv.section("movie")
    tv.key("ArrowRight", "Enter")
    tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.info", "Angaben")
    tv.key("Enter")
    tv.wait("StreamDockTV.film() && StreamDockTV.film().way && StreamDockTV.film().way.t === 'mp4' && StreamDockTV.film().ready", "fehlender Ton bemerkt, wird umgewandelt", 30)
    tv.plays("umgewandelt")
    n = tv.js("document.getElementById('video').webkitAudioDecodedByteCount")
    ok(n > 1000, "Ton ist da (%d Bytes)" % n)
    ok(238 < tv.film()["dur"] < 243, "Länge bekannt (%s s)" % tv.film()["dur"])
    tv.key("ArrowRight", "ArrowRight", "ArrowRight", ms=60)
    tv.page.wait_for_timeout(1500)
    tv.plays("nach dem Spulen")
    ok(25 < tv.film()["pos"] < 60, "gespult (%.0f s)" % tv.film()["pos"])
    tv.key("Escape")
    tv.close("Dolby")
    ua = "Mozilla/5.0 (Web0S; Linux/SmartTV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/87.0.4280.88 Safari/537.36 WebAppManager"
    tv = Tv(pw, w, ua=ua)
    tv.section("movie")
    tv.key("ArrowRight", "Enter")
    tv.wait("StreamDockTV.vod().detail && StreamDockTV.vod().detail.info", "Angaben")
    tv.key("Enter")
    tv.plays("am Fernseher")
    ok(tv.film()["way"] == "direkt", "Fernseher spielen Dolby selbst: direkt vom Anbieter")
    hide = "(function(h){Object.defineProperty(document,'hidden',{value:h,configurable:true}); document.dispatchEvent(new Event('visibilitychange'))})(%s)"
    at = tv.film()["pos"]
    tv.js(hide % "true")
    tv.page.wait_for_timeout(1500)
    ok(w.control("open=1") == "0", "Standby: Verbindung zum Anbieter frei")
    tv.js(hide % "false")
    tv.plays("wieder eingeschaltet")
    ok(at - 3 <= tv.film()["pos"] < at + 12, "an derselben Stelle (%.0f → %.0f)" % (at, tv.film()["pos"]))
    tv.key("Escape")
    tv.close("Fernseher")


def main():
    os.makedirs(OUT, exist_ok=True)
    from playwright.sync_api import sync_playwright
    ts = media()
    a = World(ts, "aac")
    base = a.https()
    d = World(ts, "dolby")
    with sync_playwright() as pw:
        for part, args in ((zapping, (a,)), (films, (a,)), (series, (a,)), (archive, (a,)), (archive, (a, base, True)), (mouse, (a,)), (relayed, (a, base)), (dolby, (d,))):
            if sys.argv[2:] and part.__name__ not in sys.argv[2:]:
                continue
            try:
                part(pw, *args)
            except Exception as e:
                ok(False, "%s abgebrochen: %s: %s" % (part.__name__, type(e).__name__, str(e).splitlines()[0][:300]))
    print("== %s" % ("alles in Ordnung" if not fails else "%d FEHLER" % len(fails)))
    return 1 if fails else 0


if __name__ == "__main__":
    code = 1
    try:
        code = main()
    finally:
        for p in started:
            p.kill()
        if code:
            for i in range(len(started)):
                shutil.copy(os.path.join(TMP, "log-%d.txt" % i), OUT)
        shutil.rmtree(TMP, ignore_errors=True)
    os._exit(code)
