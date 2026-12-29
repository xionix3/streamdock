# -*- coding: utf-8 -*-
"""Vergangene Sendungen beim Anbieter: Liste, seine Uhr, die drei Adressformen. Aufruf: python3 enigma2/tests/test_archiv.py"""
import base64
import json
import os
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qsl, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "StreamDock"))
import sdbox  # noqa: E402
import sdcore  # noqa: E402
import sdfetch  # noqa: E402
import sdupdate  # noqa: E402

NOW = int(time.time())
HOUR = NOW // 3600 * 3600
SHIFT = -5 * 3600                       # die Uhr dieses Anbieters steht in New York
b64 = lambda s: base64.b64encode(s.encode()).decode()          # noqa: E731
local = lambda t: time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(t + SHIFT))          # noqa: E731
state = {"forms": ("m3u8", "ts", "php"), "flags": True, "listing": True}
asked = []


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        u, body = urlparse(self.path), None
        q = dict(parse_qsl(u.query))
        if u.path == "/player_api.php":
            a = q.get("action")
            if a is None:
                body = json.dumps({"user_info": {"auth": 1}, "server_info": {"time_now": local(NOW), "timestamp_now": NOW}}).encode()
            elif a == "get_live_categories":
                body = b'[{"category_id": "1", "category_name": "AT"}]'
            elif a == "get_live_streams":
                body = json.dumps([{"stream_id": 7, "name": "AT: ORF 1", "category_id": "1", "tv_archive": 1, "tv_archive_duration": "2"},
                                   {"stream_id": 8, "name": "AT: ORF 2", "category_id": "1", "tv_archive": 0, "tv_archive_duration": 0},
                                   {"stream_id": 9, "name": "AT: ATV", "category_id": "1", "tv_archive": "1", "tv_archive_duration": None}]).encode()
            elif a == "get_simple_data_table":
                rows = [{"title": b64("Sendung %d" % k), "description": b64("Text"), "start": local(HOUR - k * 3600), "start_timestamp": str(HOUR - k * 3600),
                         "stop_timestamp": str(HOUR - k * 3600 + 3600), "has_archive": int(state["flags"] and 0 < k < 20)} for k in range(-3, 80)] if state["listing"] else []
                body = json.dumps({"epg_listings": rows + [rows[0], None, {"start_timestamp": "x"}] if rows else {}}).encode()
        elif u.path.startswith("/timeshift/"):
            asked.append(u.path)
            ext = u.path.rsplit(".", 1)[1]
            if ext in state["forms"]:
                body = b"#EXTM3U\n#EXTINF:10,\nseg.ts\n" if ext == "m3u8" else b"\x47" + b"\x00" * 187
        elif u.path == "/streaming/timeshift.php":
            asked.append(self.path)
            body = b"\x47" + b"\x00" * 187 if "php" in state["forms"] else b"<html>Fehler</html>"
        self.send_response(200 if body is not None else 404)
        self.end_headers()
        self.wfile.write(body or b"")


srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
threading.Thread(target=srv.serve_forever, daemon=True).start()
x = sdfetch.Xtream("http://127.0.0.1:%d" % srv.server_address[1], "ich", "geheim")

live = x.live_channels()
assert [c.archive for c in live] == [2, 0, 3], [c.archive for c in live]

old = x.past_shows("7", 2)
assert [p["title"] for p in old] == ["Sendung %d" % k for k in range(19, 0, -1)] and all(p["past"] and p["stop"] <= time.time() for p in old), old[:2]
assert x.shift == SHIFT, x.shift
state["flags"] = False                                       # manche Panels kennzeichnen nichts: dann gilt alles im Zeitraum
assert len(x.past_shows("7", 2)) in (47, 48) and x.past_shows("7", None) == [], len(x.past_shows("7", 2))
state["listing"] = False                                     # gar kein Programm: volle Stunden
h = x.past_shows("7", 1)
assert len(h) == 24 and h[-1]["stop"] <= time.time() and h[0]["start"] < h[-1]["start"] and h[-1]["title"].endswith("Uhr"), h[-1]
state.update(flags=True, listing=True)

show = old[-1]
url = x.archive_open("7", show["start"], show["stop"])
stamp = time.strftime("%Y-%m-%d:%H-%M", time.gmtime(show["start"] + SHIFT))
assert url == "%s/timeshift/ich/geheim/70/%s/7.m3u8" % (x.base, stamp), url
state["forms"] = ("ts",)
assert x.archive_open("7", show["start"], show["stop"]).endswith("/7.ts") and x.form == 1
del asked[:]
x.archive_open("7", show["start"], show["stop"])
assert len(asked) == 1 and asked[0].endswith(".ts"), "die Form, die zuletzt ging, zuerst: %r" % asked
state["forms"] = ("php",)
assert "timeshift.php?" in x.archive_open("7", show["start"], show["stop"]) and x.form == 2
state["forms"] = ()
try:
    x.archive_open("7", show["start"], show["stop"])
    raise AssertionError("gibt es nicht mehr")
except IOError as e:
    assert "nicht (mehr) gespeichert" in str(e)
state["forms"] = ("m3u8",)
y = sdfetch.Xtream(x.base, "ich", "geheim")                  # Uhr aus der Kontoauskunft, wenn die Liste noch nicht da war
assert stamp in y.archive_open("7", show["start"], show["stop"]) and y.shift == SHIFT

for local_time, t, want in (("2026-12-28 20:15:00", 1798488900, 0), ("2026-12-28 21:15:07", 1798488900, 3600), ("2026-12-29 01:45:00", 1798488900, 19800),
                            ("", 1798488900, None), (None, 5, None), ("2020-01-01 00:00:00", 1798488900, None), ("99-1-1 1:1", 5, None)):
    assert sdfetch.clock_shift(local_time, t) == want, (local_time, sdfetch.clock_shift(local_time, t))

# Senderliste auf der Box: merkt sich das Archiv; eine von einem älteren Plugin sagt „unbekannt“, dann fragt das Programm nach
d = tempfile.mkdtemp()
prov = sdupdate.Provider(xt=x)
sdupdate.save_catalog(prov, live, d, "4097")
_m, chans, cat = sdupdate.load_catalog_fast(d)
assert [c.archive for c in chans] == [2, 0, 3] and cat.by_id(sdcore.LIVE, "7").archive == 2
p = os.path.join(d, "catalog.json")
with open(p, encoding="utf-8") as fh:
    j = json.load(fh)
j["rows"] = [r[:14] for r in j["rows"]]
with open(p, "w", encoding="utf-8") as fh:
    json.dump(j, fh)
box = sdbox.Box({"source": "xtream"}, d)
box._provider = prov
assert [c.archive for c in box.channels] == [None] * 3 and len(box.past(box.by_id["7"])) == 19
box.by_id["8"].archive = 0
assert box.past(box.by_id["8"]) == []
ref = box.archive_ref(box.by_id["7"], show)
assert ref.startswith("4097:0:1:0:0:0:0:0:0:0:http%3a//127.0.0.1%3a") and "/timeshift/ich/geheim/70/" in ref and ref.count(":") == 11 and "Sendung 1 · " in ref, ref
assert sdbox.day_label(NOW - 86400) == "Gestern"
print("OK – Vergangene Sendungen (Enigma2)")
