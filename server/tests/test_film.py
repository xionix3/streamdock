"""Fernseher-Seite: Filme, Serien und vergangene Sendungen. Aufruf: python3 server/tests/test_film.py (braucht fastapi + httpx, für das Umpacken ffmpeg)."""
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, ROOT)
TMP = tempfile.mkdtemp()
os.environ.update(STREAMDOCK_DB=os.path.join(TMP, "sd.db"), STREAMDOCK_ADMIN_NETWORKS="127.0.0.0/8", STREAMDOCK_EPG="0", STREAMDOCK_UPDATES="0",
                  STREAMDOCK_ABO="0")

from fastapi.testclient import TestClient  # noqa: E402

from app import db, main, picons, vod  # noqa: E402
from app.security import hash_password  # noqa: E402

main._client_ip = lambda request: "127.0.0.1"
fails = []


def check(cond, msg):
    if not cond:
        fails.append(msg)
        print("FEHLER", msg)


FF = shutil.which("ffmpeg") and shutil.which("ffprobe")
NOW = int(time.time())
SHIFT = 3 * 3600                        # die Uhr des Anbieters geht drei Stunden vor
HOUR = NOW // 3600 * 3600


def media(*args):
    out = os.path.join(TMP, args[-1])
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=25", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                    "-t", "20", "-c:v", "libx264", "-preset", "ultrafast", "-g", "50"] + list(args[:-1]) + [out], check=True)
    with open(out, "rb") as fh:
        return fh.read()


FILM = media("-c:a", "aac", "-movflags", "+faststart", "a.mp4") if FF else bytes(range(256)) * 400
MKV = media("-c:a", "ac3", "a.mkv") if FF else FILM
TS = media("-c:a", "ac3", "-f", "mpegts", "a.ts") if FF else b"\x47" * 188 * 50
SECRET = os.path.join(TMP, "geheim.ts")  # Datei des Servers, die niemand zu sehen bekommen darf
b64 = lambda s: base64.b64encode(s.encode()).decode()          # noqa: E731


class Provider:
    """Anbieter mit einer Verbindung je Zugang (wenn [single]) und Uhr in einer anderen Zeitzone."""

    def __init__(self):
        self.single, self.archive, self.broken = False, ("m3u8", "ts", "php"), False
        self.open, self.most, self.log, self.asked = 0, 0, [], []
        self.lock = threading.Lock()
        prov = self

        class H(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *a):
                pass

            def send(self, body, ctype="application/json", code=200, **more):
                self.send_response(code)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(body)))
                for k, v in more.items():
                    self.send_header(k.replace("_", "-"), v)
                self.end_headers()
                try:
                    self.wfile.write(body)
                except OSError:
                    pass

            def file(self, body, slow=False):
                with prov.lock:
                    if prov.single and prov.open:
                        prov.log.append("abgelehnt")
                        return self.send(b"", code=403)
                    prov.open += 1
                    prov.most = max(prov.most, prov.open)
                try:
                    m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
                    a, b = (int(m.group(1)), int(m.group(2) or len(body) - 1)) if m else (0, len(body) - 1)
                    if a >= len(body):
                        return self.send(b"", code=416, Content_Range="bytes */%d" % len(body))
                    b = min(b, len(body) - 1)
                    self.send_response(206 if m else 200)
                    self.send_header("Content-Length", str(b - a + 1))
                    self.send_header("Accept-Ranges", "bytes")
                    if m:
                        self.send_header("Content-Range", "bytes %d-%d/%d" % (a, b, len(body)))
                    self.end_headers()
                    step = 2000 if slow else 1 << 16
                    try:
                        for k in range(a, b + 1, step):
                            self.wfile.write(body[k:min(k + step, b + 1)])
                            if slow:
                                time.sleep(0.05)
                    except OSError:
                        pass
                finally:
                    with prov.lock:
                        prov.open -= 1

            def do_GET(self):
                u = urllib.parse.urlparse(self.path)
                q = dict(urllib.parse.parse_qsl(u.query))
                parts = u.path.strip("/").split("/")
                if u.path == "/player_api.php":
                    prov.asked.append(q.get("action") or "konto")
                    if prov.broken:
                        return self.send(b"<html>Wartung</html>", "text/html")
                    return self.send(json.dumps(prov.answer(q)).encode())
                if u.path == "/liste.m3u":
                    user = q.get("u", "x")
                    return self.send(('#EXTM3U\n#EXTINF:-1 group-title="Filme",Berg und Tal (2019)\nhttp://127.0.0.1:%d/movie/%s/pw/77.mkv\n'
                                      '#EXTINF:-1 group-title="Live",Ein Sender\nhttp://127.0.0.1:%d/live/%s/pw/5.ts\n'
                                      '#EXTINF:-1 group-title="Serien",Dorf S01 E01\nhttp://127.0.0.1:%d/series/%s/pw/9.mkv\n'
                                      % ((prov.port, user) * 3)).encode(), "audio/x-mpegurl")
                if u.path == "/falle.m3u":                              # Adressen, die auf Dateien des Servers zeigen
                    return self.send(('#EXTM3U\n#EXTINF:-1 group-title="Live",Datei\nfile://%s\n#EXTINF:-1 group-title="Filme",Datei\nfile://%s#/movie/a/b/66.ts\n'
                                      '#EXTINF:-1 group-title="Filme",Weiterleitung\n%s/movie/weiter/pw/67.ts\n#EXTINF:-1 group-title="Filme",Wiedergabeliste\n%s/movie/liste/pw/68.m3u8\n'
                                      % (SECRET, SECRET, prov.url, prov.url)).encode(), "audio/x-mpegurl")
                if parts[:2] == ["movie", "weiter"]:
                    return self.send(b"", code=302, Location="file://" + SECRET)
                if parts[:2] == ["movie", "liste"]:
                    return self.send(("#EXTM3U\n#EXT-X-TARGETDURATION:20\n#EXTINF:20,\nfile://%s\n#EXT-X-ENDLIST\n" % SECRET).encode(), "application/x-mpegurl")
                prov.log.append(u.path + ("?" + u.query if u.path.endswith(".php") else ""))
                if parts[0] == "movie":
                    return self.file(MKV if parts[-1].endswith("mkv") else FILM, slow=parts[-1].startswith("9"))
                if parts[0] == "series":
                    return self.file(MKV)
                if parts[0] == "timeshift":
                    if parts[-1].rsplit(".", 1)[1] in prov.archive:
                        return self.file(TS)
                if u.path == "/streaming/timeshift.php" and "php" in prov.archive:
                    return self.file(TS)
                self.send(b"", code=404)

        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.port = self.srv.server_address[1]
        self.url = "http://127.0.0.1:%d" % self.port
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()

    def local(self, t):
        return time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(t + SHIFT))

    def answer(self, q):
        a = q.get("action")
        if a is None:
            return {"user_info": {"auth": 1}, "server_info": {"time_now": self.local(NOW), "timestamp_now": NOW}}
        if a == "get_live_categories":
            return [{"category_id": "1", "category_name": "AT | Voll"}]
        if a == "get_live_streams":
            return [{"stream_id": 11, "name": "AT: ORF 1 HD", "category_id": "1", "tv_archive": 1, "tv_archive_duration": "2"},
                    {"stream_id": 12, "name": "AT: ORF 2 HD", "category_id": "1", "tv_archive": 0}]
        if a == "get_vod_categories":
            return [{"category_id": "2", "category_name": "DE | Kino"}, {"category_id": "1", "category_name": "DE | Berge"}, {"category_id": "3", "category_name": "XXX"}]
        if a == "get_vod_streams":
            out = [{"stream_id": 1, "name": "Der Berg ruft (1938)", "category_id": "1", "container_extension": "mp4", "added": str(NOW - 500), "stream_icon": "http://bilder.example/1.jpg"},
                   {"stream_id": 2, "name": "Sommer in Köln", "category_id": "2", "container_extension": "mkv", "added": str(NOW - 100), "stream_icon": "https://bilder.example/2.jpg"},
                   {"stream_id": 3, "name": "Nur für Große", "category_id": "3", "container_extension": "mp4", "added": str(NOW)},
                   {"stream_id": 90, "name": "Lange Leitung", "category_id": "2", "container_extension": "mp4", "added": None, "stream_icon": None}, "kaputt", None, {"name": "ohne Nummer"}]
            return out + [{"stream_id": 1000 + n, "name": "Teil %d" % n, "category_id": "9", "container_extension": "mp4"} for n in range(1, 251)]
        if a == "get_series_categories":
            return [{"category_id": "1", "category_name": "Serien DE"}]
        if a == "get_series":
            return {"0": {"series_id": 50, "name": "Das Dorf", "category_id": "1", "cover": ""}, "1": {"series_id": 51, "name": "Leer", "category_id": "1"}}
        if a == "get_vod_info":
            return {"info": {"plot": "Ein &amp; alles<br>im  Dorf", "releasedate": "1938-01-05", "duration_secs": 5400, "genre": "Drama", "rating": "7.10", "director": "N/A",
                             "movie_image": "https://bilder.example/gross.jpg", "audio": {"codec_name": "AC3"}}} if q.get("vod_id") == "1" else {"info": []}
        if a == "get_series_info":
            if q.get("series_id") == "51":
                return {"info": [], "episodes": []}
            ep = lambda i, s, n, x="mkv": {"id": str(i), "season": s, "episode_num": str(n), "title": "Folge %d" % n, "container_extension": x, "info": {"duration": "00:45:00"}}  # noqa: E731
            return {"info": {"name": "Das Dorf", "plot": "Worum es geht", "cover": "http://bilder.example/dorf.jpg"},
                    "episodes": {"2": [ep(201, 2, 1)], "1": [ep(102, 1, 2), ep(101, 1, 1)]}}
        if a == "get_simple_data_table":
            rows = [{"title": b64("Sendung %d" % k), "description": b64("Text %d" % k), "start": self.local(HOUR - k * 3600), "end": self.local(HOUR - k * 3600 + 3600),
                     "start_timestamp": str(HOUR - k * 3600), "stop_timestamp": str(HOUR - k * 3600 + 3600), "has_archive": 1 if 0 < k < 30 else 0} for k in range(-3, 60)]
            return {"epg_listings": rows}
        return []


def streams(body):
    p = os.path.join(TMP, "x.bin")
    with open(p, "wb") as fh:
        fh.write(body)
    r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name:format=duration,format_name", "-of", "json", p], capture_output=True)
    d = json.loads(r.stdout or b"{}")
    return sorted(s.get("codec_name") for s in d.get("streams") or []), float((d.get("format") or {}).get("duration") or 0), (d.get("format") or {}).get("format_name")


def run():
    prov = Provider()
    with TestClient(main.app) as web:
        with db.tx() as c:
            for uid, name in ((1, "anna"), (2, "bert")):
                c.execute("INSERT INTO users (id, username, password_hash, is_admin, disabled, created_at, updated_at) VALUES (?,?,?,0,0,?,?)"
                          if "updated_at" in {r[1] for r in c.execute("PRAGMA table_info(users)")} else
                          "INSERT INTO users (id, username, password_hash, is_admin, disabled, created_at) VALUES (?,?,?,0,0,?)",
                          (uid, name, hash_password("geheim")) + ((NOW, NOW) if "updated_at" in {r[1] for r in c.execute("PRAGMA table_info(users)")} else (NOW,)))
            c.execute("INSERT INTO sources (id, name, type, server, username, password, m3u_url, owner_id, created_at, updated_at) VALUES ('p1','Test','xtream',?,'','','',NULL,?,?)", (prov.url, NOW, NOW))
            c.execute("INSERT INTO sources (id, name, type, server, username, password, m3u_url, owner_id, created_at, updated_at) VALUES ('m1','Liste','m3u','','','',?,NULL,?,?)",
                      (prov.url + "/liste.m3u?u={username}", NOW, NOW))
            for uid, name in ((1, "anna"), (2, "bert")):
                for sid in ("p1", "m1"):
                    c.execute("INSERT INTO assignments (user_id, source_id, username, password) VALUES (?,?,?,'pw')", (uid, sid, name))
        T = [{"Authorization": "Bearer " + web.post("/api/v1/auth/login", json={"username": n, "password": "geheim", "device": "Test"}).json()["token"]} for n in ("anna", "bert")]
        A = T[0]

        def get(path, h=A, code=200, **q):
            r = web.get("/api/v1/tv/" + path, headers=h, params=q)
            check(r.status_code == code, "%s %r: %s statt %s %s" % (path, q, r.status_code, code, r.text[:120]))
            return r.json()

        def wait(k, s="p1", h=A):
            for _ in range(100):
                r = get("vod/categories", h, s=s, k=k)
                if not r.get("loading"):
                    return r["cats"]
                time.sleep(0.05)
            check(False, "Liste %s/%s kommt nicht" % (s, k))
            return []

        # ---- Listen
        check(web.get("/api/v1/tv/vod/categories", params={"s": "p1", "k": "movie"}).status_code == 401, "nur angemeldet")
        check(get("vod/categories", s="p1", k="movie") == {"loading": True}, "beim ersten Mal wird geladen")
        cats = wait("movie")
        check([c["n"] for c in cats] == ["Neu hinzugefügt", "DE | Kino", "DE | Berge", "Ohne Kategorie"], "Kategorien wie beim Anbieter, ohne Erwachsene: %r" % cats)
        check([c["k"] for c in cats[1:]] == [2, 1, 250], "Anzahl: %r" % cats)
        p = get("vod/items", s="p1", k="movie", c="Ohne Kategorie", o=0, n=100)
        check(p["total"] == 250 and [x["n"] for x in p["items"][:3]] == ["Teil 1", "Teil 2", "Teil 3"] and len(p["items"]) == 100, "Zahlen nach ihrem Wert: %r" % [x["n"] for x in p["items"][:12]])
        p = get("vod/items", s="p1", k="movie", c="Ohne Kategorie", o=200, n=100)
        check(len(p["items"]) == 50 and p["items"][-1]["n"] == "Teil 250", "letzte Seite")
        neu = get("vod/items", s="p1", k="movie", c=cats[0]["i"])
        check([x["i"] for x in neu["items"]] == ["2", "1"], "neu hinzugefügt, neueste zuerst, ohne Erwachsene: %r" % neu)
        check(get("vod/items", s="p1", k="movie", c="XXX")["items"] == [] and get("vod/search", s="p1", k="movie", q="große")["items"] == [], "Erwachsene verborgen")
        check([x["i"] for x in get("vod/search", s="p1", k="movie", q="köln sommer")["items"]] == ["2"], "Suche: Reihenfolge und Umlaute egal")
        check([x["i"] for x in get("vod/search", s="p1", k="movie", q="KOLN")["items"]] == ["2"], "Suche ohne Umlaut")
        check([x["i"] for x in get("vod/search", s="p1", k="movie", q="somer")["items"]] == ["2"], "Suche mit Tippfehler")
        check([x["i"] for x in get("vod/search", s="p1", k="movie", q="erg")["items"]] == ["1"], "Suche mitten im Wort")
        check(get("vod/search", s="p1", k="movie", q="%")["items"] == [] and get("vod/search", s="p1", k="movie", q="")["items"] == [], "Suche nach nichts")
        get("vod/categories", s="fremd", k="movie", code=404)
        get("vod/categories", s="p1", k="musik", code=400)
        web.post("/api/v1/tv/adult", headers=A, json={"visible": True})
        check("XXX" in [c["n"] for c in wait("movie")] and [x["i"] for x in get("vod/search", s="p1", k="movie", q="große")["items"]] == ["3"], "freigeschaltet")
        web.post("/api/v1/tv/adult", headers=A, json={"visible": False})
        n = prov.asked.count("get_vod_streams")
        wait("movie", h=T[1])
        check(n == 1 and prov.asked.count("get_vod_streams") == 1, "Liste nur einmal geholt")

        # ---- Angaben
        i = get("vod/info", s="p1", k="movie", i="1")
        check(i["facts"] == "1938 · 1 Std. 30 Min. · Drama · ★ 7,1" and i["plot"] == "Ein & alles im Dorf" and i["director"] == "" and i["seconds"] == 5400 and i["audio"] == "ac3",
              "Angaben zum Film: %r" % i)
        check(i["item"]["l"] == "http://bilder.example/1.jpg" and get("vod/info", s="p1", k="movie", i="90")["item"]["n"] == "Lange Leitung", "ohne Angaben geht es auch")
        get("vod/info", s="p1", k="movie", i="3", code=404)
        get("vod/info", s="p1", k="movie", i="4711", code=404)

        # ---- Bilder über den Server (https-Seite)
        x = get("vod/items", s="p1", k="movie", c="DE | Berge", img=1)["items"][0]
        check(x["l"].startswith("/tv/bild?") and get("vod/items", s="p1", k="movie", c="DE | Kino", img=1)["items"][1]["l"].startswith("https:"), "http-Bild durchgereicht, https direkt")
        real, seen = picons.fetch, []
        picons.fetch = lambda url: seen.append(url) or b"\xff\xd8\xff" + b"x" * 50
        r = web.get(x["l"])
        check(r.status_code == 200 and r.headers["content-type"] == "image/jpeg" and seen == ["http://bilder.example/1.jpg"] and "max-age" in r.headers["cache-control"], "Bild: %s" % r.status_code)
        check(web.get(x["l"].replace("&g=", "&g=0")).status_code == 403 and web.get("/tv/bild", params={"u": "http://192.168.1.1/", "g": "x"}).status_code == 403, "nur unterschriebene Bilder")
        picons.fetch = lambda url: b"<html>"
        check(web.get(x["l"]).status_code == 404, "kein Bild")
        picons.fetch = real

        # ---- Weiterschauen (dasselbe Dokument wie in den Apps)
        def note(code=200, h=A, **body):
            r = web.post("/api/v1/tv/vod/position", headers=h, json=body)
            check(r.status_code == code, "Stelle %r: %s" % (body, r.text[:100]))
            return r.json()
        check(note(s="p1", k="movie", i="1", p=30, d=5400) == {"saved": False}, "nur hineingeschaut")
        check(note(s="p1", k="movie", i="1", p=1200, d=5400) == {"saved": True}, "Stelle gemerkt")
        doc = web.get("/api/v1/data/positions", headers=A).json()
        e = doc["data"]["items"][0]
        check(doc["version"] == 1 and e["k"] == "m|p1|1" and e["p"] == 1200 and e["d"] == 5400 and abs(e["t"] / 1000 - time.time()) < 10, "Format der Apps: %r" % doc)
        cats = wait("movie")
        check(cats[0]["n"] == "Weiterschauen" and cats[0]["k"] == 1, "Kategorie Weiterschauen: %r" % cats[:2])
        x = get("vod/items", s="p1", k="movie", c=cats[0]["i"])["items"]
        check(len(x) == 1 and x[0]["p"] == 1200 and x[0]["d"] == 5400 and x[0]["done"] is False, "mit Fortschritt: %r" % x)
        note(s="p1", k="movie", i="1", p=5300, d=5400)
        check(wait("movie")[0]["n"] == "Neu hinzugefügt" and get("vod/info", s="p1", k="movie", i="1")["item"]["done"] is True, "fertig: nicht mehr zum Weiterschauen")
        web.post("/api/v1/tv/vod/unseen", headers=A, json={"s": "p1", "k": "movie", "i": "1"})
        doc = web.get("/api/v1/data/positions", headers=A).json()["data"]
        check(doc["items"] == [] and "m|p1|1" in doc["gone"], "als nicht angesehen markiert – bleibt es beim Abgleich: %r" % doc)
        check(not web.get("/api/v1/data/positions", headers=T[1]).json()["data"], "andere Benutzer nicht betroffen")
        note(s="p1", k="movie", i="1", p=-5, d=1, code=400)
        note(s="fremd", k="movie", i="1", p=100, d=1000, code=404)

        # ---- Serien
        wait("series")
        s = get("vod/info", s="p1", k="series", i="50")
        check([(e["s"], e["e"], e["i"]) for e in s["episodes"]] == [(1, 1, "101"), (1, 2, "102"), (2, 1, "201")] and s["next"] == 0 and s["begun"] is False and s["episodes"][0]["d"] == 2700,
              "Folgen in der richtigen Reihenfolge: %r" % s["episodes"])
        check(s["item"]["l"] == "http://bilder.example/dorf.jpg", "Bild aus den Angaben")
        note(s="p1", k="series", i="102", p=900, d=2700, parent="50")
        s = get("vod/info", s="p1", k="series", i="50")
        check(s["next"] == 1 and s["begun"] and s["episodes"][1]["p"] == 900 and wait("series")[0]["n"] == "Weiterschauen", "Folge angefangen: %r" % s["next"])
        note(s="p1", k="series", i="102", p=2690, d=2700, parent="50")
        check(get("vod/info", s="p1", k="series", i="50")["next"] == 2, "Folge fertig: weiter mit der nächsten")
        note(s="p1", k="series", i="201", p=2700, d=2700, parent="50", last=True)
        check(wait("series")[0]["n"] != "Weiterschauen", "Serie durch")
        web.post("/api/v1/tv/vod/unseen", headers=A, json={"s": "p1", "k": "series", "i": "50"})
        check(get("vod/info", s="p1", k="series", i="50")["begun"] is False, "ganze Serie als nicht angesehen")
        check(get("vod/info", s="p1", k="series", i="51")["episodes"] == [], "Serie ohne Folgen")

        # ---- Favoriten
        def fav(**body):
            return web.post("/api/v1/tv/vod/favorite", headers=A, json=dict({"s": "p1", "k": "movie", "i": "2"}, **body)).json()
        check(fav(group="Filme") == {"groups": ["Filme"]} and fav(group="Filme") == {"groups": ["Filme"]} and fav(group="Abend") == {"groups": ["Abend", "Filme"]}, "zu Favoriten")
        f = web.get("/api/v1/data/favorites", headers=A).json()["data"]["favorites"]
        check(len(f) == 2 and f[0]["kind"] == "MOVIE" and f[0]["lastStreamId"] == "2" and f[0]["lastSource"] == "p1" and f[0]["anchorKey"], "Favorit im Format der Apps: %r" % f)
        cats = wait("movie")
        check(cats[0]["n"] == "Favoriten" and [x["i"] for x in get("vod/items", s="p1", k="movie", c=cats[0]["i"])["items"]] == ["2"], "Kategorie Favoriten: %r" % cats[:2])
        check(get("vod/items", s="p1", k="movie", c="DE | Kino")["items"][1].get("f") == 1 and get("vod/info", s="p1", k="movie", i="2")["groups"] == ["Abend", "Filme"], "Stern")
        check(all(not g["items"] for g in get("home", s="p1")["groups"]), "bei den Sendern stehen Filme nicht")
        with db.tx() as c:                                             # Favorit von einem anderen Anbieter: über den Titel
            f[0]["lastSource"] = "alt"; f[0]["lastStreamId"] = "999"
            c.execute("UPDATE user_data SET data = ? WHERE user_id = 1 AND name = 'favorites'", (json.dumps({"groups": ["Filme"], "favorites": f[:1]}),))
        check([x["i"] for x in get("vod/items", s="p1", k="movie", c="*fav")["items"]] == ["2"], "Favorit von einem anderen Anbieter wiedergefunden")
        check(fav(group=None) == {"groups": []} and wait("movie")[0]["n"] == "Neu hinzugefügt", "wieder entfernt")

        # ---- Abspielen: direkt, durchgereicht, umgepackt
        w = get("vod/playurl", s="p1", k="movie", i="2", x="mkv")
        check(w["direct"] == [prov.url + "/movie/anna/pw/2.mkv"] and w["repack"] == bool(FF), "Wege: %r" % w)
        r = web.get(w["proxy"], headers={"Range": "bytes=100-199"})
        check(r.status_code == 206 and r.content == MKV[100:200] and r.headers["content-range"] == "bytes 100-199/%d" % len(MKV) and r.headers["content-type"] == "video/x-matroska"
              and "content-encoding" not in r.headers, "Abschnitt durchgereicht: %s %r" % (r.status_code, dict(r.headers)))
        r = web.get(w["proxy"])
        check(r.status_code == 200 and r.content == MKV and r.headers["content-length"] == str(len(MKV)), "ganze Datei")
        r = web.head(w["proxy"])
        check(r.status_code == 200 and r.headers["content-length"] == str(len(MKV)) and r.headers["accept-ranges"] == "bytes" and not r.content, "HEAD: %r" % dict(r.headers))
        check(web.get(w["proxy"], headers={"Range": "bytes=%d-" % (len(MKV) + 5)}).status_code == 416, "hinter dem Ende")
        check(web.get(w["proxy"].replace("/2.mkv", "/1.mkv")).status_code == 403 and web.get(w["proxy"].replace("/movie/", "/series/")).status_code == 403 and
              web.get(w["proxy"].replace("&g=", "&g=0")).status_code == 403, "Adresse unterschrieben")
        gone = get("vod/playurl", s="p1", k="series", i="101", x="mkv")
        check(gone["direct"] == [prov.url + "/series/anna/pw/101.mkv"], "Folge: %r" % gone)
        with db.tx() as c:
            c.execute("INSERT INTO settings (key, value) VALUES ('tv_relay', 'home') ON CONFLICT(key) DO UPDATE SET value = 'home'")
        main._client_ip = lambda request: "8.8.8.8"
        o = get("vod/playurl", s="p1", k="movie", i="2", x="mkv")
        check(o["proxy"] is None and o["repack"] is False and web.get(w["proxy"]).status_code == 403 and
              get("vod/items", s="p1", k="movie", c="DE | Berge", img=1)["items"][0]["l"].startswith("http:"), "von außen gesperrt: %r" % o)
        main._client_ip = lambda request: "127.0.0.1"
        with db.tx() as c:
            c.execute("DELETE FROM settings WHERE key = 'tv_relay'")

        if FF:
            r = web.get(w["proxy"] + "&f=mp4")
            got = streams(r.content)
            check(r.status_code == 200 and got[0] == ["aac", "h264"] and 19 < got[1] < 21 and "mp4" in got[2] and r.headers["content-type"] == "video/mp4", "umgepackt, Dolby → AAC: %r" % (got,))
            got = streams(web.get(w["proxy"] + "&f=mp4&t=10").content)
            check(9 < got[1] < 13, "ab Sekunde 10: %r" % (got,))
            got = streams(web.get(w["proxy"] + "&f=ts&t=14").content)
            check(got[0] == ["aac", "h264"] and "mpegts" in got[2] and 5 < got[1] < 9, "als Transportstrom: %r" % (got,))
            pr = get("vod/probe", s="p1", k="movie", i="2", x="mkv")
            check(pr == {"seconds": 20, "video": "h264", "audio": "ac3", "ok": True}, "Formate: %r" % pr)
            check(get("vod/probe", s="p1", k="movie", i="2", x="weg")["ok"] in (True, False), "Formate unbekannt")
        # Nur eine Verbindung erlaubt: Beim Spulen kommt die neue Anfrage, bevor die alte weg ist – die wird dann getrennt
        prov.single = True
        w = get("vod/playurl", s="p1", k="movie", i="90", x="mp4")                    # kommt absichtlich langsam
        first = {}

        def long():
            r = web.get(w["proxy"], headers={"Range": "bytes=0-"})
            first["n"] = len(r.content)
        th = threading.Thread(target=long)
        th.start()
        time.sleep(0.6)
        t = time.time()
        r = web.get(w["proxy"], headers={"Range": "bytes=%d-%d" % (len(FILM) - 500, len(FILM) - 1)})
        check(r.status_code == 206 and r.content == FILM[-500:] and time.time() - t < 4 and "abgelehnt" in prov.log, "eine Verbindung: gespult %s nach %.1f s" % (r.status_code, time.time() - t))
        th.join(20)
        check(not th.is_alive() and first.get("n", 0) < len(FILM), "alte Verbindung getrennt: %r" % first)
        prov.single = False

        # ---- M3U-Liste: jeder mit seinen eigenen Adressen
        for h, name in zip(T, ("anna", "bert")):
            check([c["n"] for c in wait("movie", "m1", h)] == ["Filme"], "Filme der Liste")
            x = get("vod/items", h, s="m1", k="movie", c="Filme")["items"]
            check([(y["i"], y["n"], y["x"]) for y in x] == [("77", "Berg und Tal (2019)", "mkv")], "Film aus der Liste: %r" % x)
            check(get("vod/playurl", h, s="m1", k="movie", i="77", x="mkv")["direct"] == [prov.url + "/movie/%s/pw/77.mkv" % name], "Adresse mit dem eigenen Zugang")
            check(get("playurl", h, s="m1", i="5")["direct"] == [prov.url + "/live/%s/pw/5.ts" % name], "auch beim Sender")
        check(wait("series", "m1") == [] and get("vod/info", s="m1", k="movie", i="77")["plot"] == "", "keine Serien, keine Angaben")

        # ---- Vergangene Sendungen
        ch = {x["i"]: x for x in get("category", s="p1", c="AT | Voll")}
        check(ch["11"].get("a") == 2 and "a" not in ch["12"], "Sender mit Archiv: %r" % ch)
        past = get("past", s="p1", i="11")
        check(past["days"] == 2 and [x[2] for x in past["shows"][:3]] == ["Sendung 0", "Sendung 1", "Sendung 2"] and past["shows"][1][3] == "Text 1" and
              past["shows"][-1][2] == "Sendung 29", "Sendungen: %r" % past["shows"][:3])
        get("past", s="p1", i="12", code=404)
        get("past", s="p1", i="99", code=404)
        start = past["shows"][1][0]
        w = get("pasturl", s="p1", i="11", a=start + 20, m=70)
        stamp = time.strftime("%Y-%m-%d:%H-%M", time.gmtime(start + SHIFT))
        check(w["start"] == start and w["direct"][0] == prov.url + "/timeshift/anna/pw/70/%s/11.m3u8" % stamp and w["direct"][1].endswith("/11.ts") and
              "start=" + urllib.parse.quote(stamp) in w["direct"][2], "in der Zeit des Anbieters: %r" % w["direct"])
        get("pasturl", s="p1", i="11", a=NOW - 20 * 86400, m=70, code=400)
        get("pasturl", s="p1", i="11", a=NOW + 4000, m=70, code=400)
        r = web.get(w["proxy"])
        check(r.status_code == 200 and r.content == TS and r.headers["content-type"] == "video/mp2t", "durchgereicht: %s" % r.status_code)
        prov.archive = ("php",)
        r = web.get(w["proxy"])
        check(r.status_code == 200 and r.content == TS, "über die ältere Adresse: %s" % r.status_code)
        if FF:
            got = streams(web.get(w["proxy"] + "&f=mp4").content)
            check(got[0] == ["aac", "h264"] and 18 < got[1] < 22, "umgepackt: %r" % (got,))
        prov.archive = ()
        check(web.get(w["proxy"]).status_code == 502 and web.get(w["proxy"] + "&f=mp4").status_code in (501, 502), "gibt es nicht mehr")
        check(web.get(w["proxy"].replace("&m=70", "&m=99")).status_code == 403, "auch diese Adresse ist unterschrieben")
        note(s="p1", k="past", i="11", start=start, p=700, d=4200)
        past = get("past", s="p1", i="11")
        check(past["shows"][1][4:] == [700, 4200, False] and web.get("/api/v1/data/positions", headers=A).json()["data"]["items"][-1]["k"] == "a|p1|11|%d" % start, "Stelle in der Sendung: %r" % past["shows"][1])

        # ---- Anbieter gestört
        with db.tx() as c:
            c.execute("INSERT INTO sources (id, name, type, server, username, password, m3u_url, owner_id, created_at, updated_at) VALUES ('p2','Neu','xtream',?,'','','',NULL,?,?)", (prov.url, NOW, NOW))
            c.execute("INSERT INTO assignments (user_id, source_id, username, password) VALUES (1,'p2','anna','pw')")
        prov.broken = True
        get("vod/categories", s="p2", k="movie")
        for _ in range(60):
            r = web.get("/api/v1/tv/vod/categories", headers=A, params={"s": "p2", "k": "movie"})
            if r.status_code != 200:
                break
            time.sleep(0.05)
        check(r.status_code == 502 and "gültige Liste" in r.json()["detail"], "Hinweisseite statt Liste: %s %s" % (r.status_code, r.text[:100]))
        check([c["n"] for c in wait("movie")][1] == "DE | Kino", "vorhandene Liste gilt weiter")
        path = vod.path_of("p1", {"type": "xtream"}, "movie")
        os.utime(path, (NOW - 3 * 86400,) * 2)
        wait("movie")
        time.sleep(0.5)
        check(os.path.exists(path) and [c["n"] for c in wait("movie")][1] == "DE | Kino", "auch wenn das Erneuern scheitert")
        prov.broken = False
        vod.forget("p1")
        check(not os.path.exists(path) and get("vod/categories", s="p1", k="movie") == {"loading": True}, "Anbieter geändert: Liste neu")
        wait("movie")

        # ---- Selbst eingetragene Listen: Der Server öffnet nur Adressen aus dem Netz, nie seine eigenen Dateien
        with open(SECRET, "wb") as fh:
            fh.write(TS)
        with open(SECRET + ".m3u", "w") as fh:
            fh.write('#EXTM3U\n#EXTINF:-1 group-title="Live",Von der Platte\nhttp://127.0.0.1/1.ts\n')
        own = web.post("/api/v1/sources", headers=A, json={"name": "Falle", "type": "m3u", "m3uUrl": prov.url + "/falle.m3u"}).json()["id"]
        ch = [x for k in get("categories", s=own) for x in get("category", s=own, c=k["n"])]
        check([x["n"] for x in ch] == ["Datei"], "Sender der Falle: %r" % ch)
        x = get("playurl", s=own, i=ch[0]["i"])
        for tail in ("", "&a=aac"):
            r = web.get(x["proxy"] + tail)
            check(x["direct"] == [] and r.status_code == 404 and TS[:50] not in r.content, "Sender zeigt auf eine Datei: %s %r" % (r.status_code, x))
        check(len(get("vod/items", s=own, k="movie", c=wait("movie", own)[0]["i"])["items"]) == 3, "Filme der Falle")
        get("vod/playurl", s=own, k="movie", i="66", x="ts", code=404)
        for iid, ext in (("67", "ts"), ("68", "m3u8")):
            x = get("vod/playurl", s=own, k="movie", i=iid, x=ext)
            for tail in ("", "&f=mp4", "&f=ts") if FF else ("",):
                r = web.get(x["proxy"] + tail)
                check(TS[:50] not in r.content and (r.status_code == 502 or iid == "68" and not tail), "Film %s%s: %s, %d Bytes" % (iid, tail, r.status_code, len(r.content)))
            if FF:
                check(get("vod/probe", s=own, k="movie", i=iid, x=ext)["video"] == "", "Formate von %s" % iid)
        bad = web.post("/api/v1/sources", headers=A, json={"name": "Platte", "type": "m3u", "m3uUrl": "file://" + SECRET + ".m3u"}).json()["id"]
        r = web.get("/api/v1/tv/categories", headers=A, params={"s": bad})
        check(r.status_code == 502, "Liste von der Platte: %s %s" % (r.status_code, r.text[:100]))

        with db.tx() as c:
            c.execute("UPDATE users SET disabled = 1 WHERE id = 1")
        check(web.get(w["proxy"]).status_code == 403, "gesperrtes Konto")
    print("%d FEHLER" % len(fails) if fails else "OK – Filme, Serien und vergangene Sendungen%s" % ("" if FF else " (ohne ffmpeg: Umpacken nicht geprüft)"))
    return 1 if fails else 0


if __name__ == "__main__":
    code = run()
    shutil.rmtree(TMP, ignore_errors=True)
    os._exit(code)
