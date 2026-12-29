#!/usr/bin/env python3
"""Nachgemachter Xtream-Anbieter mit sehr großer Senderliste – für Speichertests am Emulator.

    python3 scripts/fake-xtream.py 8080 20000 140000 40000 [epg.json]   # Port, Live, Filme, Serien[, Programm-Datei]

Antwortet auf player_api.php (Anmeldung, Kategorien, Listen, Kurz-EPG). Namen, Kategorien und
Bild-Adressen wie bei echten großen Anbietern; Bilder gibt es nicht (404), Streams nur mit STREAM_FILE (Testbild).

Steuerung im Test: /control?bad=1 (alle Streams gestört, bad=0 wieder gut), /control?next=<Datei> (die nächste
Live-Verbindung bekommt diese Datei, die danach wieder das Testbild), /control?all=<Datei> (alle; all= wieder normal),
/control?open=1 (Antwort: Zahl der gerade offenen Stream-Verbindungen), /control?cut=1 (alle offenen Streams abbrechen),
/control?archiv=ts (vergangene Sendungen nur als Strom ohne Spulen, archiv=hls wieder als HLS, archiv=springt als HLS mit springenden Zeiten, archiv=aus gar nicht mehr),
/control?stats=1 (offen, insgesamt, höchstens gleichzeitig – seit /control?reset=1), /control?epg=60 (jeder Sender hat ein
Programm mit so langen Sendungen in Sekunden, epg=0 wieder keines).
STREAM_SECONDS=<Länge des Testbilds>; mit REALTIME=1 kommen Live-Streams in Echtzeit wie bei einem richtigen Anbieter.
HLS_DIR=<Ordner mit seg*.ts zu je 4 s>: Live-Sender auch als HLS (…/123.m3u8), wie ihn das iPhone bevorzugt.
FILM_DIR=<Ordner mit film.mkv und film.mp4>: Filme als richtige Filmdateien statt als MPEG-TS (VLC kennt sonst die Länge nicht).
Jede Serie hat drei kurze Folgen (EPISODE_SECONDS, sonst 15 s – nur wenn STREAM_SECONDS bekannt ist, sonst volle Länge).
UNSINN=<Startzahl>: Antworten zufällig verfälscht (Werte fehlen, falsch, doppelt, überlang; abgeschnitten, Fehlerseiten) – die App muss das aushalten.
"""
import base64
import glob
import json
import os
import random
import sys
import calendar
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

PORT, LIVE, MOVIES, SERIES = (int(a) for a in (sys.argv[1:5] + ["8080", "20000", "140000", "40000"][len(sys.argv[1:5]):])[:4])
EPG_FILE = sys.argv[5] if len(sys.argv) > 5 else None
STREAM = os.environ.get("STREAM_FILE")
SECONDS = float(os.environ.get("STREAM_SECONDS") or 0)
REALTIME = os.environ.get("REALTIME") == "1"
EPISODE = float(os.environ.get("EPISODE_SECONDS") or 15)
SEGMENTS = sorted(glob.glob(os.path.join(os.environ["HLS_DIR"], "seg*.ts"))) if os.environ.get("HLS_DIR") else []
FILMS = {e: f for e in ("mkv", "mp4") for f in [os.path.join(os.environ.get("FILM_DIR") or "", "film." + e)] if os.environ.get("FILM_DIR") and os.path.exists(f)}
T0 = time.time() - 40
rnd = random.Random(7)
WORDS = ("der die das und mit von im am zum the of and a in on to love night day man woman house war king queen dark "
         "light last first secret story world life death city road girl boy home time dead lost black white red blue star "
         "moon sun fire ice water blood heart dream game power money family friend sport news kino film serie doku").split()
LANGS = ["DE", "AT", "CH", "EN", "FR", "IT", "ES", "TR", "PL", "NL", "AR", "RU"]


# Echte Listen haben zehntausende verschiedene Wörter (Filmtitel, Namen) – mit nur ~80 Wörtern teilt die App fast
# alle Bausteine und braucht viel weniger Speicher als bei echten Anbietern.
SYL = "ka lo mi ra ne to su ber lin wald stein man der ster ion ell ach rich burg ton ia ex or ung heit".split()
VOCAB = ["".join(rnd.choice(SYL) for _ in range(rnd.randint(2, 4))) for _ in range(40000)]


def word():
    if rnd.random() < 0.45:
        return rnd.choice(WORDS)
    u = rnd.random()
    return VOCAB[int(len(VOCAB) * u * u * u)]


def title(n=None):
    return " ".join(word().capitalize() for _ in range(n or rnd.randint(2, 5)))


def cats(prefix, n):
    return [{"category_id": str(prefix + i), "category_name": "%s| %s %d" % (LANGS[i % len(LANGS)], title(2), i), "parent_id": 0}
            for i in range(n)]


def logo():
    return "http://10.0.2.2:%d/images/%032x.jpg" % (PORT, rnd.getrandbits(128))


LIVE_CATS, VOD_CATS, SER_CATS = cats(1, 300), cats(1000, 600), cats(5000, 300)


def live():
    out = []
    for i in range(LIVE):
        c = LIVE_CATS[i % len(LIVE_CATS)]
        q = rnd.choice(["HD", "FHD", "SD", "4K", "HEVC", ""])
        out.append({"num": i + 1, "name": "%s: %s %s" % (c["category_name"][:2], title(), q), "stream_type": "live",
                    "stream_id": 100000 + i, "stream_icon": logo(), "epg_channel_id": "%s.%s" % (title(1).lower(), c["category_name"][:2].lower()),
                    "added": "1700000000", "category_id": c["category_id"], "custom_sid": "", "tv_archive": 1 if i % 3 == 0 else 0,
                    "direct_source": "", "tv_archive_duration": 2 if i % 3 == 0 else 0})
    return out


ARABIC, WIDE = "٠١٢٣٤٥٦٧٨٩", "０１２３４５６７８９"


def vod_title(i):
    # Wie bei großen arabischen/asiatischen Anbietern: Zahlen auch in anderen Ziffern (machte die Sortierung widersprüchlich)
    k = rnd.randrange(4)   # zufällig, nicht nach Nummer (sonst hängt die Art an der Sprache der Kategorie)
    if k == 0:
        return "".join(rnd.choice(ARABIC) for _ in range(rnd.randint(1, 3))) + " " + title(2)
    if k == 1:
        return str(rnd.randint(1, 999)) + " " + title(2)
    if k == 2:
        return "".join(rnd.choice(WIDE) for _ in range(rnd.randint(1, 3))) + " " + title(2)
    return title()


def vod():
    out = []
    for i in range(MOVIES):
        c = VOD_CATS[i % len(VOD_CATS)]
        out.append({"num": i + 1, "name": "%s - %s (%d)%s" % (c["category_name"][:2], vod_title(i), rnd.randint(1950, 2026), " [4K]" if i % 7 == 0 else ""),
                    "stream_type": "movie", "stream_id": 500000 + i, "stream_icon": logo(), "rating": "6.5", "rating_5based": 3.2,
                    "added": "1700000000", "category_id": c["category_id"], "container_extension": "mkv" if i % 3 else "mp4",
                    "custom_sid": "", "direct_source": ""})
    return out


def series():
    out = []
    for i in range(SERIES):
        c = SER_CATS[i % len(SER_CATS)]
        out.append({"num": i + 1, "name": "%s - %s" % (c["category_name"][:2], title()), "series_id": 900000 + i, "cover": logo(),
                    "plot": "Eine Serie über " + title(6), "cast": title(4), "director": title(2), "genre": "Drama",
                    "releaseDate": "2020-01-01", "last_modified": "1700000000", "rating": "7", "category_id": c["category_id"]})
    return out


def episodes(series_id):
    e = lambda season, n, i: {"id": "%s%d" % (series_id, i), "episode_num": n, "season": season, "title": "Folge %d" % i, "container_extension": "ts"}
    return {"seasons": [], "info": {"name": "Serie " + series_id, "plot": "Worum es in dieser Serie geht: um alles Mögliche, und das in drei Folgen.",
                                    "releaseDate": "2020-09-01", "genre": "Drama", "rating": "7"}, "episodes": {"1": [e(1, 1, 1), e(1, 2, 2)], "2": [e(2, 1, 3)]}}


def film(vod_id):
    """Angaben zu einem Film; jeder dritte ohne (dann schicken die Panels eine leere Liste)."""
    if int(vod_id) % 3 == 2:
        return {"info": [], "movie_data": {"stream_id": int(vod_id)}}
    return {"info": {"plot": "Handlung von Film %s: Ein Dorf in den Bergen, ein altes Geheimnis &amp; ein Sommer, der alles ändert. " % vod_id * 3, "releasedate": "2021-06-01",
                     "duration_secs": 7080, "duration": "01:58:00", "genre": "Drama, Krimi", "rating": "7.1", "country": "Österreich",
                     "director": "Eva Muster", "cast": "Hans Beispiel, Ute Probe, Karl Test"}, "movie_data": {"stream_id": int(vod_id)}}


ZONE = 19800                                  # der Anbieter steht in Indien: seine Uhr geht 5 1/2 Stunden vor


def theirs(t):
    return time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(t + ZONE))


def archive_table():
    """Programm samt Vergangenheit (get_simple_data_table): Sendungen zu je 30 Minuten, zwei Tage zurück bis morgen."""
    now, b64 = int(time.time()), lambda t: base64.b64encode(t.encode()).decode()
    first = now // 1800 * 1800 - 96 * 1800
    return {"epg_listings": [{"id": str(i), "title": b64("Vergangenes %d" % i), "description": b64("Worum es in Folge %d ging." % i), "start": theirs(t), "end": theirs(t + 1800),
                              "start_timestamp": str(t), "stop_timestamp": str(t + 1800), "now_playing": int(t <= now < t + 1800),
                              "has_archive": int(t + 1800 <= now)} for i in range(144) for t in [first + i * 1800]]}


def epg_file(path, streams):
    """Programm wie vom Sync-Server (/api/v1/epg): je Stream eine Liste, HD/FHD/4K-Varianten (je 3 Streams) mit
    gleichem Programm, 70 % der Sender mit Programm, -3 h bis +36 h."""
    import time
    now = int(time.time())
    shows = [title(rnd.randint(1, 3)) for _ in range(400)]
    items, progs = [], 0
    for g in range(0, len(streams), 3):
        if rnd.random() > 0.7:
            continue
        p, t = [], now - 3 * 3600 - rnd.randint(0, 3600)
        while t < now + 36 * 3600:
            d = rnd.choice([15, 25, 30, 45, 60, 90, 120]) * 60
            p.append([t, t + d, rnd.choice(shows) if rnd.random() < 0.5 else title()])
            t += d
        for s in streams[g:g + 3]:
            items.append({"s": "testanbieter", "i": str(s["stream_id"]), "p": p})
            progs += len(p)
    with open(path, "w") as f:
        json.dump({"generatedAt": now, "items": items}, f, separators=(",", ":"), ensure_ascii=False)
    print("Programm: %d Streams, %d Sendungen, %.1f MB" % (len(items), progs, os.path.getsize(path) / 1e6), flush=True)


print("erzeuge Listen …", flush=True)
DATA = {
    None: {"user_info": {"username": "test", "auth": 1, "status": "Active", "exp_date": "1893456000", "max_connections": "1"},
           "server_info": {"url": "10.0.2.2", "port": str(PORT), "timezone": "Asia/Kolkata", "timestamp_now": int(time.time()), "time_now": theirs(time.time())}},
    "get_live_categories": LIVE_CATS, "get_vod_categories": VOD_CATS, "get_series_categories": SER_CATS,
    "get_live_streams": live(), "get_vod_streams": vod(), "get_series": series(),
    "get_short_epg": {"epg_listings": []},
}
BODY = {k: json.dumps(v, separators=(",", ":")).encode() for k, v in DATA.items()}
if EPG_FILE:
    epg_file(EPG_FILE, DATA["get_live_streams"])
print("Größen:", {k: "%.1f MB" % (len(v) / 1e6) for k, v in BODY.items() if len(v) > 100000}, flush=True)


UNSINN = random.Random(int(os.environ["UNSINN"])) if os.environ.get("UNSINN") else None
MUELL = [None, "", "abc", " ", "0", -1, 1e300, "99999999999999999999999", True, False, [], {}, "\u0000\u001f\t\n", "🏈 ÄÖÜ مباراة كرة القدم", "x" * 3000, "W" * 180, "'\"<b>&amp;\\", [1, [2]], {"a": None}]


def verfaelscht(v):
    r = UNSINN
    if r.random() < 0.02:
        return r.choice(MUELL)
    if isinstance(v, dict):
        return {k: verfaelscht(x) for k, x in v.items() if r.random() > 0.02}
    if isinstance(v, list):
        return [y for x in v for y in ([verfaelscht(x), x, x] if r.random() < 0.08 else [verfaelscht(x)])]
    return v


def unsinn(action, body):
    """-> (Code, Inhalt)"""
    r = UNSINN
    if action == "get_short_epg":
        t = int(time.time()) - 600
        body = json.dumps({"epg_listings": [{"title": base64.b64encode(("Sendung %d " % i + title(3)).encode()).decode(), "start_timestamp": str(t + i * 1800),
                                             "stop_timestamp": str(t + i * 1800 + 1800)} for i in range(8)]}).encode()
    body = json.dumps(verfaelscht(json.loads(body))).encode()
    if r.random() < (0.05 if action is None else 0.15):
        kind = r.randrange(5)
        if kind == 0:
            return 200, body[:r.randrange(len(body) + 1)]
        if kind == 1:
            b = bytearray(body)
            for _ in range(1 + len(b) // 200):
                b[r.randrange(len(b))] = r.randrange(256)
            return 200, bytes(b)
        return [(200, b"<html><body>Wartungsarbeiten</body></html>"), (200, b""), (r.choice([401, 403, 404, 429, 500, 503]), b"")][kind - 2]
    return 200, body


ROUNDS = 80                                  # so oft läuft das Testbild im Archiv, bis dessen Zeiten wieder bei null beginnen (6,7 Stunden)


def times(k, first):
    """Um so viele Sekunden sind die Zeiten im Abschnitt k des Archivs zu verschieben. „springt“: Der Sender ist während der Aufzeichnung
    alle zehn Minuten neu gestartet, die Zeiten beginnen (ab dem ersten Abschnitt der Sendung gerechnet) jedes Mal bei null."""
    n = len(SEGMENTS)
    return ((k - first) % 150 - k % n) * 4 if ARCHIVE == "springt" else k // n % ROUNDS * n * 4


def later(ts, seconds):
    """Alle Zeiten eines MPEG-TS um so viele Sekunden nach hinten schieben."""
    b, add, top = bytearray(ts), seconds * 90000, (1 << 33) - 1

    def stamp(i):
        t = ((b[i] >> 1 & 7) << 30 | b[i + 1] << 22 | (b[i + 2] >> 1) << 15 | b[i + 3] << 7 | b[i + 4] >> 1) + add & top
        b[i:i + 5] = bytes([b[i] & 0xF0 | (t >> 30) << 1 | 1, t >> 22 & 255, (t >> 15 & 127) << 1 | 1, t >> 7 & 255, (t & 127) << 1 | 1])
    for p in range(0, len(b) - 187, 188):
        i, kind = p + 4, b[p + 3] >> 4 & 3
        if kind & 2:
            if b[i] and b[i + 1] & 0x10:             # Uhr des Senders (PCR)
                t = (int.from_bytes(b[i + 2:i + 6], "big") << 1 | b[i + 6] >> 7) + add & top
                b[i + 2:i + 7] = (t >> 1).to_bytes(4, "big") + bytes([(t & 1) << 7 | b[i + 6] & 127])
            i += 1 + b[i]
        if kind & 1 and b[p + 1] & 0x40 and i < p + 170 and b[i:i + 3] == b"\0\0\1" and (0xC0 <= b[i + 3] < 0xF0 or b[i + 3] == 0xBD):
            if b[i + 7] & 0x80:
                stamp(i + 9)
            if b[i + 7] & 0x40:
                stamp(i + 14)
    return bytes(b)


EPG_LEN = 0                                  # Länge der Sendungen in Sekunden, 0 = kein Programm


def programm():
    k = int(time.time()) // EPG_LEN
    return json.dumps({"epg_listings": [{"title": base64.b64encode(("Sendung %d" % n).encode()).decode(), "start_timestamp": str(n * EPG_LEN),
                                         "stop_timestamp": str((n + 1) * EPG_LEN)} for n in range(k, k + 4)]}).encode()


BAD = False
ARCHIVE = "hls"
NEXT = None                                  # Datei für die nächste Live-Verbindung
ALL = None                                   # Datei für alle Live-Verbindungen
OPEN = set()                                 # gerade offene Stream-Verbindungen
TOTAL = MOST = CUT = 0                       # Verbindungen insgesamt und höchstens gleichzeitig; Nummer des letzten Abbruchs
LOCK = threading.Lock()


class H(BaseHTTPRequestHandler):
    def do_GET(self):
        global BAD, NEXT, ALL, TOTAL, MOST, CUT, EPG_LEN, ARCHIVE
        u = urlparse(self.path)
        if u.path == "/control":
            q = parse_qs(u.query, keep_blank_values=True)
            if "bad" in q:
                BAD = q["bad"][0] == "1"
            if "next" in q:
                NEXT = q["next"][0] or None
            if "all" in q:
                ALL = q["all"][0] or None
            if "cut" in q:
                CUT += 1
            if "epg" in q:
                EPG_LEN = int(q["epg"][0] or 0)
            if "archiv" in q:
                ARCHIVE = q["archiv"][0]
            if "reset" in q:
                TOTAL, MOST = 0, len(OPEN)
            self.send_response(200); self.end_headers()
            self.wfile.write(("%d %d %d" % (len(OPEN), TOTAL, MOST) if "stats" in q else str(len(OPEN))).encode())
            print("CONTROL %s · offen: %d" % (u.query, len(OPEN)), flush=True); return
        if BAD and u.path.startswith("/live/"):
            print("STREAM-GESTOERT", self.path.rsplit("/", 1)[-1], flush=True)
            self.send_response(404); self.end_headers(); return
        if u.path.startswith("/timeshift/"):
            self.timeshift(u.path.split("/")); return
        if SEGMENTS and u.path.startswith("/live/") and (u.path.endswith(".m3u8") or "/seg" in u.path):
            self.hls(u.path); return
        if STREAM and u.path.startswith(("/live/", "/movie/", "/series/")):
            self.stream(); return
        if not u.path.endswith("player_api.php"):
            self.send_response(404); self.end_headers(); return
        q = parse_qs(u.query)
        action = q.get("action", [None])[0]
        body = json.dumps(episodes(q.get("series_id", ["0"])[0])).encode() if action == "get_series_info" else \
            json.dumps(film(q.get("vod_id", ["0"])[0])).encode() if action == "get_vod_info" else \
            json.dumps(archive_table()).encode() if action == "get_simple_data_table" else BODY.get(action, b"[]")
        if EPG_LEN and action == "get_short_epg":
            body = programm()
        code, body = unsinn(action, body) if UNSINN else (200, body)
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        print("GET", action, len(body), flush=True)

    def timeshift(self, path):
        """Vergangene Sendung: /timeshift/<Benutzer>/<Passwort>/<Minuten>/<2026-12-28:20-15>/<Sender>.m3u8 (fertige HLS-Liste) bzw. .ts (Strom ohne Länge)."""
        minutes, at, ending = int(path[4]), path[5], path[6].rsplit(".", 1)[-1]
        begin = calendar.timegm(time.strptime(at, "%Y-%m-%d:%H-%M")) - ZONE
        first = begin // 4
        if len(path) > 7:                            # Abschnitt der HLS-Liste – die Zeiten laufen weiter, obwohl das Testbild von vorn beginnt
            k = int(path[7][3:-3])
            with open(SEGMENTS[k % len(SEGMENTS)], "rb") as f:
                self.answer(later(f.read(), times(k, first)), "video/mp2t")
            return
        seconds = min(minutes * 60, int(time.time()) - begin)
        print("ARCHIV %s %d min ab %s (%+d s)" % (path[6], minutes, at, begin - time.time()), flush=True)
        if seconds <= 0 or ARCHIVE == "aus" or ending == "m3u8" and (ARCHIVE not in ("hls", "springt") or not SEGMENTS):
            self.send_response(404); self.end_headers(); return
        if ending == "m3u8":
            out = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:0", "#EXT-X-PLAYLIST-TYPE:VOD"]
            for k in range(first, first + seconds // 4):
                jump = (k - first) % 150 == 0 if ARCHIVE == "springt" else k % (len(SEGMENTS) * ROUNDS) == 0
                out += (["#EXT-X-DISCONTINUITY"] if jump else []) + ["#EXTINF:4.0,", "%s/seg%d.ts" % (path[6], k)]
            self.answer(("\n".join(out) + "\n#EXT-X-ENDLIST\n").encode(), "application/vnd.apple.mpegurl")
        else:
            self.stream()

    def answer(self, body, kind):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def hls(self, path):
        """Laufender HLS-Stream: Liste mit den letzten fünf Abschnitten, das Testbild beginnt am Ende wieder von vorn."""
        if path.endswith(".m3u8"):
            n, name = int((time.time() - T0) / 4), path.rsplit("/", 1)[-1][:-5]
            out = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:%d" % (n - 5),
                   "#EXT-X-DISCONTINUITY-SEQUENCE:%d" % ((n - 6) // len(SEGMENTS))]
            for k in range(n - 5, n):
                out += (["#EXT-X-DISCONTINUITY"] if k % len(SEGMENTS) == 0 else []) + ["#EXTINF:4.0,", "%s/seg%d.ts" % (name, k)]
            body, kind = ("\n".join(out) + "\n").encode(), "application/vnd.apple.mpegurl"
        else:
            k = int(path.rsplit("/seg", 1)[-1][:-3])
            with open(SEGMENTS[k % len(SEGMENTS)], "rb") as f:
                body, kind = f.read(), "video/mp2t"
            print("HLS", "/".join(path.split("/")[-2:]), flush=True)
        self.answer(body, kind)

    def stream(self):
        global NEXT, TOTAL, MOST
        # Testbild mit Ton (STREAM_FILE, MPEG-TS) für jeden Sender und Film
        file, is_live, start = STREAM, self.path.startswith(("/live/", "/timeshift/")), 0
        if self.path.startswith("/live/"):
            file, NEXT = NEXT or ALL or STREAM, None
        ending = self.path.rsplit(".", 1)[-1]
        if self.path.startswith("/movie/"):
            file = FILMS.get(ending, file)
        size = os.path.getsize(file)
        if self.path.startswith("/series/") and SECONDS:
            size = int(size * min(1, EPISODE / SECONDS)) // 188 * 188
        if is_live:                                  # hat wie beim echten Anbieter keine Länge (sonst sucht der Player das Ende)
            self.send_response(200)
        else:                                        # Film: Spulen über „Range“
            r, _, to = (self.headers.get("Range") or "").replace("bytes=", "").partition("-")
            start, whole = min(int(r), size) if r.isdigit() else 0, size
            if r.isdigit() and to.isdigit():
                size = min(size, int(to) + 1)
            self.send_response(206 if r.isdigit() else 200)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(size - start))
            if r.isdigit():
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, size - 1, whole))
        self.send_header("Content-Type", {"film.mkv": "video/x-matroska", "film.mp4": "video/mp4"}.get(os.path.basename(file), "video/mp2t"))
        self.end_headers()
        print("STREAM" if not start else "STREAM-AB-%d%%" % (100 * start // size), self.path.rsplit("/", 1)[-1], os.path.basename(file), flush=True)
        me, cut, t0, sent = object(), CUT, time.time(), 0
        rate = size / SECONDS if SECONDS and REALTIME and is_live else 0
        with LOCK:
            OPEN.add(me)
            TOTAL += 1
            MOST = max(MOST, len(OPEN))
        try:
            with open(file, "rb") as f:
                f.seek(start)
                while True:
                    b = f.read(min(188 * (70 if rate else 700), size - start - sent))
                    if not b or cut != CUT:
                        break
                    self.wfile.write(b)              # wartet, solange der Player nichts abnimmt; bricht ab, wenn er zumacht
                    sent += len(b)
                    if rate:                         # Echtzeit, mit 4 s Vorsprung
                        time.sleep(max(0, sent / rate - (time.time() - t0) - 4))
        except ConnectionError:
            pass
        finally:
            with LOCK:
                OPEN.discard(me)
            print("STREAM-ZU", self.path.rsplit("/", 1)[-1], flush=True)

    def log_message(self, *a):
        pass


ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
