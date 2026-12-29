# -*- coding: utf-8 -*-
"""
Zufällige Bedienung des Plugins auf dem Prüfstand („Affe“): Auf der Box reißt jede unbehandelte Ausnahme die ganze Oberfläche mit.
Server und Anbieter fallen dabei zufällig aus oder liefern nichts.

    python3 enigma2/tests/test_affe.py [Schritte] [Startzahl]
"""
import collections
import os
import random
import sys
import tempfile
import time
import traceback

from harness import SKIN_ERRORS, Session, pump  # sets up sys.path and stubs
import enigma  # noqa: E402
from Components.ActionMap import ActionMap  # noqa: E402
from Screens.ChoiceBox import ChoiceBox  # noqa: E402
from Screens.MessageBox import MessageBox  # noqa: E402
from Screens.VirtualKeyBoard import VirtualKeyBoard  # noqa: E402

import demo  # noqa: E402
import plugin  # noqa: E402
import sdlogos  # noqa: E402
import sdupdate  # noqa: E402

SCHRITTE = int(sys.argv[1]) if len(sys.argv) > 1 else 1500
SEED = int(sys.argv[2]) if len(sys.argv) > 2 else 1
R = random.Random(SEED)
TMP = tempfile.mkdtemp(prefix="sdaffe-")
sdupdate.STATE_DIR = TMP
sdlogos.CACHE_DIR = os.path.join(TMP, "logos")
enigma.DESKTOP[:] = R.choice([[1920, 1080], [1280, 720]])


def stoerung(wert):
    """Meist das Richtige, manchmal ein Ausfall."""
    x = R.random()
    if x < 0.04:
        raise IOError("Server nicht erreichbar")
    if x < 0.05:
        raise ValueError("Expecting value: line 1 column 1 (char 0)")
    return wert() if callable(wert) else wert


def _no_net(url, base):
    raise IOError("kein Netz im Test")


sdlogos._download = _no_net
demo.make_logos()
sdupdate.run = lambda settings, *a, **k: stoerung({"bouquets": 3, "entries": 40, "added": R.choice([0, 2]), "missing": R.choice([0, 3])})
sdupdate.box_epg = lambda settings, *a, **k: []


class FakeAccount(object):
    def __init__(self, server, token=None):
        self.server, self.token = server, token

    def login(self, user, pw):
        stoerung(None)
        self.token = "tok"

    def me(self):
        return stoerung({"user": {"displayName": R.choice(["Patrick", "", "ÄÖÜ" * 20])}, "sources": R.choice([[], [{"id": "a1", "name": "A"}], [{"id": "a1", "name": "A"}, {"id": "b2", "name": None}]])})

    def update_info(self, build):
        return stoerung(R.choice([None, {"available": True, "build": 99999}, {"available": False, "build": 1}]))

    def download_update(self, dest):
        raise IOError("kein Download im Test")

    def favorites(self):
        return stoerung({"groups": [], "favorites": [], "parentalPin": None})

    def change_password(self, old, new, logout_others=False):
        stoerung(None)

    def set_expiry(self, sid, when):
        return stoerung({"id": sid, "expiresAt": when})


plugin.sdaccount.Account = FakeAccount


class Receiver(object):
    result = None

    def __init__(self, device, **kw):
        pass

    def start(self):
        return stoerung("http://192.168.1.40:8790/pair?k=abc")

    def stop(self):
        pass


plugin.sdpair.Receiver = Receiver


class ChaosBox(demo.DemoBox):
    def cached_group(self, group):                     # aus dem Speicher: fällt nie aus
        return demo.DemoBox.load_group(self, group)

    def __getattribute__(self, name):
        v = object.__getattribute__(self, name)
        if callable(v) and name in ("load_group", "programmes", "programmes_many", "nownext", "search_channels", "search_programmes", "add_favorites", "add_favorite",
                                    "past", "archive_ref", "remove_favorites", "refresh_favorites", "source_categories", "channels_of_category", "category_channels"):
            return lambda *a, **k: stoerung(lambda: v(*a, **k))
        return v


def frisch():
    plugin._box["box"], plugin._box["key"] = ChaosBox(), plugin._box_key()


class Prov(object):
    account, source_id = None, "a1"

    def categories(self, kind):
        return stoerung(R.choice([[], [("%d" % i, "%s| Kategorie %d" % (R.choice(["DE", "AT", "XXX", ""]), i)) for i in range(R.choice([1, 7, 90]))]]))


sdupdate.open_provider = lambda settings: Prov()


def oeffnen():
    """Meist über den Hauptbildschirm, manchmal gleich in einen, den man sonst selten erreicht."""
    x = R.random()
    if x < 0.55:
        return s.open(plugin.StreamDockMain)
    if x < 0.65:
        return s.open(plugin.StreamDockSetup)
    if x < 0.82:
        return s.open(plugin.StreamDockBrowse, plugin._box["box"])
    if x < 0.92:
        return s.open(plugin.StreamDockCategories, R.choice(["LIVE", "MOVIE", "SERIES"]))
    return s.open(plugin.StreamDockProgramme, plugin._box["box"], R.choice(plugin._box["box"].channels), R.random() < 0.3)


plugin.cfg.source.value = "account"
plugin.cfg.acc_server.value, plugin.cfg.acc_user.value, plugin.cfg.acc_token.value = "http://srv:8787", "patrick", "tok"
s = Session()
spur = collections.deque(maxlen=25)
gedrueckt = collections.Counter()
schirme = collections.Counter()
TEXTE = ["orf", "", "1234", "ä🏈", "x" * 300, None, "20:15", "%s %d", "NFL=nfl; Sport", "0"]

try:
    for n in range(SCHRITTE):
        top = s.top
        if top is None:
            frisch()
            top = oeffnen()
            spur.append("öffnen " + type(top).__name__)
        schirme[type(top).__name__] += 1
        if R.random() < 0.05:                             # Minutentakt: läuft auch in Bildschirmen, die gerade verdeckt sind
            for scr in list(s.stack):
                if hasattr(scr, "renew"):
                    spur.append("Minute " + type(scr).__name__)
                    vorbei = [{"start": time.time() - 3600, "stop": time.time() - R.choice([1, 3000]), "title": "Vorhin"}]
                    for d in getattr(scr, "rows", [])[:R.choice([1, 9])]:
                        if "progs" in d:
                            d["progs"] = vorbei
                    for c in getattr(scr, "chans", [])[:R.choice([1, 9])]:
                        scr.nn[c.stream_id] = vorbei
                    scr._lr_asked.clear()
                    scr.renew()
        if isinstance(top, ChoiceBox):
            e = R.choice(list(top.list) + [None])
            spur.append("Auswahl %r" % (e[0] if e else None))
            top.close(e)
        elif isinstance(top, MessageBox):
            v = R.choice([True, False, None])
            spur.append("Meldung %r → %r" % (str(getattr(top, "text", ""))[:60], v))
            top.close(v)
        elif isinstance(top, VirtualKeyBoard):
            v = R.choice(TEXTE)
            spur.append("Text %r" % (v if v is None else v[:20]))
            top.close(v)
        else:
            maps = sorted([v for v in list(top.values()) if isinstance(v, ActionMap) and v.enabled], key=lambda m: m.prio)
            alle = {}
            for m in reversed(maps):
                alle.update(m.actions)
            # „cancel“ seltener, sonst ist man dauernd wieder draußen
            tasten = [k for k in alle if k not in ("cancel", "red") or R.random() < 0.25] or list(alle)
            if not tasten:
                raise AssertionError("%s ohne Tasten" % type(top).__name__)
            k = R.choice(sorted(tasten))
            for _ in range(R.choice([1, 1, 1, 2, 5])):
                if s.top is not top:
                    break
                spur.append("%s:%s" % (type(top).__name__, k))
                gedrueckt["%s:%s" % (type(top).__name__, k)] += 1
                alle[k]()
        pump(timeout=R.choice([0, 0, 0.004, 0.02, 0.06]))
        assert not SKIN_ERRORS, SKIN_ERRORS[:3]
    ende = time.time() + 3
    while s.top is not None and time.time() < ende:
        s.top.close(*([None] if isinstance(s.top, (ChoiceBox, MessageBox, VirtualKeyBoard)) else []))
        pump(timeout=0.02)
    pump(timeout=0.5)
except Exception:
    traceback.print_exc()
    print("Startzahl %d, Schritt %d, zuletzt: %s" % (SEED, n, " · ".join(spur)))
    sys.exit(1)
print("OK – %d zufällige Schritte ohne Ausnahme: %s" % (SCHRITTE, ", ".join("%s %d" % kv for kv in schirme.most_common())))
