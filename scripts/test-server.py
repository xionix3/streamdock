#!/usr/bin/env python3
"""Echter Sync-Server mit Testdaten für die Bedienungstests: Benutzer „test“, Passwort „testtest“, ein zugewiesener Anbieter
(scripts/fake-xtream.py), drei Favoriten-Gruppen und Fernsehprogramm für die ersten Sender.

    python3 scripts/test-server.py 8787 http://127.0.0.1:8080      # Port, Adresse des nachgemachten Anbieters

Braucht server/requirements.txt. Die Datenbank liegt in einem Temp-Ordner und ist nach dem Test weg.
"""
import json
import os
import sys
import tempfile
import time
import urllib.request

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8787
PROVIDER = sys.argv[2] if len(sys.argv) > 2 else "http://127.0.0.1:8080"
DB = os.path.join(tempfile.mkdtemp(), "test.db")
os.environ.update(STREAMDOCK_DB=DB, STREAMDOCK_EPG="0", STREAMDOCK_UPDATES="0", STREAMDOCK_ABO="0")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "server"))

import uvicorn  # noqa: E402

from app import db, sdcore  # noqa: E402
from app.main import app  # noqa: E402
from app.security import hash_password  # noqa: E402

SHOWS = ["Zeit im Bild", "Universum: Die Alpen von oben – Leben zwischen Fels und Eis", "Tatort", "Sport am Sonntag", "Wetter",
         "Der Bergdoktor", "Kulturmontag"]


def fill() -> None:
    with urllib.request.urlopen(PROVIDER + "/player_api.php?username=t&password=t&action=get_live_streams", timeout=30) as r:
        live = json.load(r)
    with urllib.request.urlopen(PROVIDER + "/player_api.php?username=t&password=t&action=get_series", timeout=30) as r:
        series = json.load(r)
    now = db.now()
    favs = []

    def add(item, group, pos, kind="LIVE", key="stream_id"):
        n = sdcore.normalize(item["name"])
        favs.append({"id": "f%d" % len(favs), "kind": kind, "label": item["name"], "anchorKey": n.key, "slotKey": n.slot_key, "epgId": None,
                     "categoryKey": None, "quality": n.quality, "lastStreamId": str(item[key]), "position": pos, "group": group,
                     "presetId": None, "lastSource": "testanbieter"})

    for i, x in enumerate(live[:6]):
        add(x, "Nachrichten", i)
    for i, x in enumerate(live[6:9]):
        add(x, "Sport", i)
    add(series[0], "Sport", 3, "SERIES", "series_id")
    data = {"version": 1, "favorites": favs, "groups": ["Nachrichten", "Sport", "Kinder"], "smartLists": [], "customOrder": [],
            "hiddenGroups": [], "adultGroups": []}
    with db.tx() as c:
        c.execute("INSERT INTO users (username, display_name, password_hash, is_admin, can_add_sources, created_at) VALUES (?,?,?,0,1,?)",
                  ("test", "Test", hash_password("testtest"), now))
        uid = c.execute("SELECT id FROM users").fetchone()[0]
        c.execute("INSERT INTO sources (id, name, type, server, created_at, updated_at) VALUES (?,?,?,?,?,?)",
                  ("testanbieter", "Testanbieter", "xtream", PROVIDER, now, now))
        c.execute("INSERT INTO assignments (user_id, source_id, username, password, expires_at) VALUES (?,?,?,?,?)",
                  (uid, "testanbieter", "t", "t", now + 12 * 86400))
        c.execute("INSERT INTO user_data (user_id, name, version, data, device, updated_at) VALUES (?,?,1,?,?,?)",
                  (uid, "favorites", json.dumps(data), "Testserver", now))
        c.execute("INSERT INTO settings (key, value) VALUES ('epg_generated', ?)", (str(now),))
        for n, x in enumerate(live[:20]):
            if n % 7 == 6:                                   # ein paar Sender ohne Programm
                continue
            t, k = now - now % 1800 - 3600, n
            while t < now + 24 * 3600:
                d = (15 + 15 * (k % 6)) * 60
                c.execute("INSERT INTO epg (source_id, stream_id, start, stop, title, descr, ft) VALUES (?,?,?,?,?,?,?)",
                          ("testanbieter", str(x["stream_id"]), t, t + d, SHOWS[k % 7], "Beschreibung der Sendung.", sdcore.fold(SHOWS[k % 7])))
                t += d
                k += 1


db.init(DB)
fill()
print("Testserver auf Port %d, Datenbank %s" % (PORT, DB), flush=True)
uvicorn.run(app, host="0.0.0.0", port=PORT, log_level="info")
