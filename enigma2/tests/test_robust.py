# -*- coding: utf-8 -*-
"""Die Box übersteht Unsinn vom Anbieter und Stromausfall beim Schreiben. Aufruf: python3 enigma2/tests/test_robust.py [Runden]"""
import os
import random
import subprocess
import sys
import tempfile
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "StreamDock"))
import sdbouquets  # noqa: E402
import sdbox  # noqa: E402
import sdfetch  # noqa: E402
import sdupdate  # noqa: E402

RUNDEN = int(sys.argv[1]) if len(sys.argv) > 1 else 150
R = random.Random(3)

# ------------------------------------------------------------------ Unsinn vom Anbieter
port = 20000 + os.getpid() % 30000
prov = subprocess.Popen([sys.executable, os.path.join(HERE, "..", "..", "scripts", "fake-xtream.py"), str(port), "60", "40", "20"],
                        env=dict(os.environ, UNSINN="9"), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
try:
    for _ in range(100):
        try:
            urllib.request.urlopen("http://127.0.0.1:%d/control?stats=1" % port, timeout=2).read()
            break
        except OSError:
            time.sleep(0.1)
    x = sdfetch.Xtream("http://127.0.0.1:%d" % port, "t", "t")
    good = {}
    for n in range(RUNDEN):
        for name, f in (("Anmelden", x.authenticate), ("Sender", x.live_channels), ("Kategorien", lambda: x.categories(R.choice(["LIVE", "MOVIE", "SERIES"]))),
                        ("Filme", lambda: x.movies("1")), ("Serien", lambda: x.series("1")), ("Folgen", lambda: x.episodes("900001")),
                        ("Programm", lambda: x.short_epg("100000")), ("Archiv", lambda: x.past_shows("100000", R.choice([None, 0, 2, 31])))):
            try:
                r = f()
                good[name] = good.get(name, 0) + 1
                if name == "Sender" and r:
                    sdupdate.build(r, {"custom": "Test=sport"}, {"favorites": [], "dismissed": []}, sdupdate.sdcore.load_presets())
                if name == "Archiv":
                    assert [e["start"] for e in r] == sorted(set(e["start"] for e in r)) and all(e["start"] < e["stop"] and e["title"] for e in r), r[:3]
                if name == "Programm":
                    keys = [(e["start"], e["title"]) for e in r]
                    assert len(keys) == len(set(keys)), "Sendung doppelt"
            except (OSError, ValueError):          # so meldet es die Oberfläche: Text statt Absturz
                pass
    assert len(good) == 8 and min(good.values()) > RUNDEN // 3, good
finally:
    prov.kill()

# ------------------------------------------------------------------ Stromausfall, voller Speicher
d = tempfile.mkdtemp()
for i in (1, 2):
    sdupdate.save_state({"favorites": [{"id": "f%d" % i}], "dismissed": []}, d)
    sdupdate.save_selection({"LIVE": [str(i)], "MOVIE": [], "SERIES": []}, d)
    sdbox.save_reminders([{"start": i, "ref": "x"}], d)
assert sdupdate.load_state(d)["favorites"][0]["id"] == "f2" and sdupdate.load_selection(d)["LIVE"] == ["2"]
for name in ("state.json", "selection.json", "reminders.json"):
    open(os.path.join(d, name), "w").close()                       # leer, wie nach dem Ausstecken
assert sdupdate.load_state(d)["favorites"][0]["id"] == "f1" and sdupdate.load_selection(d)["LIVE"] == ["1"] and sdbox.load_reminders(d)[0]["start"] == 1
sdupdate.save_state({"favorites": [{"id": "f3"}], "dismissed": []}, d)
os.remove(os.path.join(d, "state.json"))
assert sdupdate.load_state(d)["favorites"][0]["id"] == "f1", "die leere Datei darf die Reserve nicht ersetzen"
assert not [f for f in os.listdir(d) if f.endswith(".tmp")]

e2 = tempfile.mkdtemp()
index = os.path.join(e2, "bouquets.tv")
mine = '#NAME Bouquets (TV)\n#SERVICE 1:7:1:0:0:0:0:0:0:0:FROM BOUQUET "userbouquet.favourites.tv" ORDER BY bouquet\n'
with open(index, "w") as fh:
    fh.write(mine)
for n in (1, 2):
    sdbouquets.write_bouquets([("Sport", [("Sender %d" % n, "http://x/%d" % n, str(n))])], e2_dir=e2)
text = open(index).read()
assert text.startswith(mine) and text.count("streamdock") == 1, text
assert open(index + ".vor-streamdock").read() == mine, "Sicherung vor der ersten Änderung"
real, os.fsync = os.fsync, lambda fd: (_ for _ in ()).throw(OSError("geht hier nicht"))
sdbouquets.replace_file(os.path.join(d, "x"), "1")
os.fsync = real
real, os.replace = os.replace, lambda a, b: (_ for _ in ()).throw(OSError(28, "No space left on device"))
try:
    sdbouquets.replace_file(index, "kaputt")
    raise AssertionError("Fehler verschluckt")
except OSError:
    pass
os.replace = real
assert open(index).read() == text and not os.path.exists(index + ".tmp")
print("OK – Box übersteht Unsinn vom Anbieter und Stromausfall (%s)" % ", ".join("%s %d" % kv for kv in sorted(good.items())))
