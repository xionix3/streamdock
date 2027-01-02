# -*- coding: utf-8 -*-
"""
Oberflächen-Test auf dem Prüfstand (harness): echte Skins, echte Tastenbelegung (keymap.xml von OpenPLi 9.2),
Hintergrund-Aufgaben über eTimer. Ersetzt den alten Attrappen-Test.
"""
import json
import os
import shutil
import tempfile
import time

from harness import SKIN_ERRORS, Session, answer, choose, press, pump, type_text  # sets up sys.path and stubs
import enigma  # noqa: E402
from Components.ActionMap import WARNINGS  # noqa: E402
from Tools import Notifications  # noqa: E402

import demo  # noqa: E402
import plugin  # noqa: E402
import sdbox  # noqa: E402
import sdlogos  # noqa: E402
import sdupdate  # noqa: E402

TMP = tempfile.mkdtemp(prefix="sdui-")
sdupdate.STATE_DIR = TMP
sdlogos.CACHE_DIR = os.path.join(TMP, "logos")
enigma.DESKTOP[:] = [1920, 1080]
TEXT = enigma.eListboxPythonMultiContent.TYPE_TEXT


def _no_net(url, base):
    raise IOError("kein Netz im Test")


sdlogos._download = _no_net
demo.make_logos()

runs = []


def fake_run(settings, *a, **k):
    runs.append(settings)
    return {"bouquets": 3, "entries": 40, "added": 2}


sdupdate.run = fake_run
sdupdate.box_epg = lambda settings, *a, **k: []


class FakeAccount(object):
    """Ersetzt sdaccount.Account: Anmeldung, Update-Info, Download."""
    build = 0
    sources = [{"id": "a1", "name": "Anbieter A"}, {"id": "b2", "name": "B"}]

    def __init__(self, server, token=None):
        self.server, self.token = server, token

    def login(self, user, pw):
        if pw != "richtig":
            raise IOError("401 falsches Passwort")
        self.token = "tok123"

    def me(self):
        return {"user": {"displayName": "Patrick"}, "sources": FakeAccount.sources}

    def update_info(self, build):
        return {"available": FakeAccount.build > build, "build": FakeAccount.build} if FakeAccount.build else None

    def download_update(self, dest):
        raise IOError("kein Download im Test")

    pin = None

    def favorites(self):
        return {"groups": [], "favorites": [], "parentalPin": FakeAccount.pin}

    changed = []

    def change_password(self, old, new, logout_others=False):
        if old != "richtig":
            raise IOError("Bisheriges Passwort stimmt nicht")
        FakeAccount.changed.append((new, logout_others))


plugin.sdaccount.Account = FakeAccount


def texts(entry):
    return " | ".join(e[7] for e in entry[1:] if e[0] == TEXT)


def settle(cond=None, timeout=5):
    assert pump(cond, timeout=timeout) or cond is None, "Bedingung nicht erreicht"
    pump(timeout=0.2)


def rows(scr):
    return [e[0] for e in scr["list"].list]


def select(scr, pred):
    for i, d in enumerate(rows(scr)):
        if pred(d):
            scr["list"].moveToIndex(i)
            pump(timeout=0.1)
            return d
    raise AssertionError("keine passende Zeile")


# ------------------------------------------------------------------ keine Namen, die Enigma2s Screen selbst benutzt
import re  # noqa: E402
RESERVED = {"shown", "already_shown", "alreadyShown", "instance", "parent", "desktop", "scale", "renderer", "summaries",
            "helpList", "keyboardMode", "execing", "active_components", "handledWidgets", "screenPath", "screenTitle",
            "screenImage", "standAlone", "stand_alone", "mandatoryWidgets", "close_on_next_exec", "onShow", "onHide"}
used = set(re.findall(r"self\.([A-Za-z_]+) = ", open(os.path.join(os.path.dirname(plugin.__file__), "plugin.py")).read()))
assert not (used & RESERVED), "Attribut überschreibt Enigma2-Screen: %s" % sorted(used & RESERVED)

# ------------------------------------------------------------------ Plugin-Einträge
descs = plugin.Plugins()
assert len(descs) == 5, descs
assert [e[0] for e in plugin.menu_entry("mainmenu")] == ["StreamDock"] and plugin.menu_entry("setup") == []

# ------------------------------------------------------------------ Einstellungen und Anmeldung
s = Session()
plugin.cfg.source.value = "xtream"
setup = s.open(plugin.StreamDockSetup)
labels = [e[0] for e in setup["config"].list]
assert "Server (http://host:port)" in labels and "Serien je Kategorie höchstens" in labels, labels
assert plugin.current_settings()["series_limit"] == 200 and plugin.current_settings()["vod_lang"] == "de"
assert setup["description"].getText(), "Erklärung zur gewählten Zeile fehlt"
plugin.cfg.source.value = "m3u"
press(setup, "right")
assert "M3U-Link" in [e[0] for e in setup["config"].list]
plugin.cfg.source.value = "account"
press(setup, "right")
acc_labels = [e[0] for e in setup["config"].list]
assert "Plugin-Updates" in acc_labels and "Server-Adresse" in acc_labels and "Liste: Österreich" not in acc_labels, acc_labels
assert setup["key_blue"].getText() == "Anmelden"
plugin.cfg.acc_server.value, plugin.cfg.acc_user.value, plugin.cfg.acc_pass.value = "http://srv:8787", "patrick", "falsch"
press(setup, "blue")
settle(lambda: "fehlgeschlagen" in setup["status"].getText())
plugin.cfg.acc_pass.value = "richtig"

press(setup, "blue")
settle(lambda: "Angemeldet" in setup["status"].getText())
assert plugin.cfg.acc_token.value == "tok123" and "Anbieter A" in setup["status"].getText()
assert "Anbieter" in [e[0] for e in setup["config"].list]
press(setup, "cancel")
assert s.top is None

FakeAccount.sources = [{"id": "a1", "name": "Anbieter A"}]
setup = s.open(plugin.StreamDockSetup)
press(setup, "blue")
settle(lambda: s.top is None)
assert s.closed_log[-1] == ("StreamDockSetup", ("home",)), "mit einem Anbieter gleich weiter zu Live-TV"
settle(lambda: runs and not plugin._running[0])
assert runs, "nach der Anmeldung werden die Senderlisten erstellt"

# Konto-Passwort ändern (Einstellungen → MENÜ): bisheriges, neues, wiederholen, andere Geräte abmelden?
setup = s.open(plugin.StreamDockSetup)
assert "MENÜ Konto" in setup["key_hint"].getText(), setup["key_hint"].getText()
press(setup, "menu")
choose(s, "Konto-Passwort ändern")
type_text(s, "falsch")
type_text(s, "neues-pw")
type_text(s, "neues-pw")
answer(s, False)
settle(lambda: "nicht geändert" in setup["status"].getText())
assert "stimmt nicht" in s.top.text and not FakeAccount.changed, s.top.text
answer(s, True)
press(setup, "menu")
choose(s, "Konto-Passwort ändern")
type_text(s, "richtig")
type_text(s, "kurz")
assert "mindestens 6" in s.top.text
answer(s, True)
press(setup, "menu")
choose(s, "Konto-Passwort ändern")
type_text(s, "richtig")
type_text(s, "neues-pw")
type_text(s, "anders")
assert "nicht überein" in s.top.text and not FakeAccount.changed
answer(s, True)
press(setup, "menu")
choose(s, "Konto-Passwort ändern")
type_text(s, "richtig")
type_text(s, "neues-pw")
type_text(s, "neues-pw")
assert s.top.default is False, "andere Geräte abmelden: Standard Nein"
answer(s, False)
settle(lambda: FakeAccount.changed)
assert FakeAccount.changed == [("neues-pw", False)] and plugin.cfg.acc_pass.value == "neues-pw"
assert "bleiben angemeldet" in s.top.text, s.top.text
answer(s, True)
press(setup, "cancel")
plugin.cfg.acc_pass.value = "richtig"

# Mit Handy anmelden (Einstellungen → MENÜ): QR-Code, Handy schickt die Anmeldung, Box übernimmt sie
class FakeReceiver(object):
    last = None

    def __init__(self, device, **kw):
        self.device, self.result, self.stopped = device, None, False
        FakeReceiver.last = self

    def start(self):
        return "http://192.168.1.40:8790/pair?k=abc"

    def stop(self):
        self.stopped = True


keep = dict((n, getattr(plugin.cfg, n).value) for n in ("source", "acc_server", "acc_user", "acc_token", "acc_name", "acc_sources", "acc_source"))
real_receiver, plugin.sdpair.Receiver = plugin.sdpair.Receiver, FakeReceiver
setup = s.open(plugin.StreamDockSetup)
press(setup, "menu")
choose(s, "Mit Handy anmelden")
pair = s.top
assert isinstance(pair, plugin.StreamDockPair) and "Gerät hinzufügen" in pair["steps"].getText(), pair["steps"].getText()
assert "192.168.1.40:8790" in pair["address"].getText() and pair["qr"].visible
FakeReceiver.last.result = {"server": "http://srv:8787", "token": "tok-pair", "username": "oma", "name": "Oma", "password": "",
                            "sources": [{"id": "src1", "name": "Anbieter A"}, {"id": "src2", "name": "Anbieter B"}]}
settle(lambda: s.top is setup)
assert plugin.cfg.source.value == "account" and plugin.cfg.acc_token.value == "tok-pair" and plugin.cfg.acc_user.value == "oma"
assert FakeReceiver.last.stopped and "Anbieter wählen" in setup["status"].getText(), setup["status"].getText()
press(setup, "cancel")
plugin.sdpair.Receiver = real_receiver
for n, v in keep.items():
    if n != "acc_sources":
        getattr(plugin.cfg, n).value = v
plugin.set_sources(json.loads(keep["acc_sources"]))
plugin.cfg.acc_source.value = keep["acc_source"]

# Jugendschutz: neu eingeschaltet gilt erst mit der PIN des Kontos – auch über GELB (synchronisieren), nicht nur über GRÜN
import hashlib  # noqa: E402
FakeAccount.pin = "s1:salz:" + hashlib.sha256(b"salz:1234").hexdigest()
setup = s.open(plugin.StreamDockSetup)
assert plugin.cfg.source.value == "account" and plugin.cfg.acc_token.value and not plugin.cfg.adult.value
assert "Erwachsenen-Inhalte zeigen (Jugendschutz-PIN)" in [e[0] for e in setup["config"].list]
n = len(runs)
plugin.cfg.adult.value = True
press(setup, "yellow")
settle(lambda: s.top is not setup)
type_text(s, "9999")
assert not plugin.cfg.adult.value and "Falsche PIN" in setup["status"].getText() and len(runs) == n, setup["status"].getText()
plugin.cfg.adult.value = True
press(setup, "yellow")
settle(lambda: s.top is not setup)
type_text(s, "1234")
settle(lambda: len(runs) > n and not plugin._running[0])
assert runs[-1]["adult"] and plugin.cfg.adult.value
settle(lambda: s.top is not setup)
answer(s, True)
press(setup, "cancel")
plugin.cfg.adult.value = False
plugin.cfg.adult.save()
setup = s.open(plugin.StreamDockSetup)
plugin.cfg.adult.value = True
press(setup, "blue")                       # neu anmelden: Freischalten erst danach mit der PIN
settle(lambda: s.top is None)
assert not plugin.cfg.adult.value, "Anmelden schaltet Erwachsenen-Inhalte nicht ohne PIN frei"
settle(lambda: not plugin._running[0])
FakeAccount.pin = None

# ------------------------------------------------------------------ Live-TV
box = demo.DemoBox()
plugin._box["box"], plugin._box["key"] = box, plugin._box_key()
plugin.cfg.last_group.value = "Österreich"
plugin.cfg.plugin_update.value = "ask"
FakeAccount.build = 999
plugin._offered[0] = 999          # die Box hat schon einen Hinweis in der Warteschlange – trotzdem direkt fragen
menu_closed = []
start_from_menu = plugin.menu_entry("mainmenu")[0][1]
start_from_menu(s, close=menu_closed.append)
main = s.top
settle(lambda: main.section == "live" and rows(main) and rows(main)[0]["t"] == "ch")
assert main.group == "Österreich" and main.tabs[main.tab] == "Österreich", (main.group, main.tabs)
assert "LIVE-TV" in main["brand"].getText() and "Patrick" in main["account"].getText()
assert "ORF 1" in texts(main["list"].list[0]), texts(main["list"].list[0])
assert main["hero_title"].getText() == "AT: ORF 1 HD" and main["hero_when"].getText().startswith("JETZT")
assert main["key_green"].getText() == "Entfernen"
# Plugin-Update beim Öffnen: Frage direkt in StreamDock
settle(lambda: s.top is not main)
assert "Build 999" in s.top.text, s.top.text
answer(s, False)
assert s.top is main and plugin._declined[0] == 999
plugin._open_check[0] = 0
main.check_update_on_open()
pump(timeout=0.5)
assert s.top is main, "nach „Nein“ in dieser Sitzung nicht nochmal fragen"
setup = s.open(plugin.StreamDockSetup)
settle(lambda: "neu: Build 999" in setup["subtitle"].getText())
press(setup, "cancel")
assert s.top is main
FakeAccount.build = 0

# Gruppen mit ◀/▶ – zweimal schnell hintereinander landet zwei Gruppen weiter
press(main, "right")
press(main, "right")
settle(lambda: main.group == main.groups[3])
assert main.tabs[main.tab] == main.group == "Sky Sport", (main.tab, main.group)
press(main, "left")
settle(lambda: main.group == "Deutschland")
# Gruppenwechsel kommt aus dem Speicher (sofort, ohne „Lade Favoriten …“); Jetzt/Danach wird zeilenweise nachgetragen
assert getattr(main.box, "cached_hits", 0) >= 3, getattr(main.box, "cached_hits", 0)
settle(lambda: all(d.get("progs") for d in main.rows if d.get("t") == "ch"))
assert not main["status"].visible, "beim Gruppenwechsel keine Ladeanzeige"
settle(lambda: getattr(main.box, "prefetched", None) is not None)
assert set(main.box.prefetched) == {"Österreich", "Sky Sport"}, main.box.prefetched
# Favoriten älter als FAV_TTL: trotzdem sofort zeigen, im Hintergrund auffrischen
main.box.stale = True
press(main, "right")
settle(lambda: main.group == "Sky Sport")
assert not main["status"].visible and getattr(main.box, "refreshed", 0) == 1
press(main, "left")
settle(lambda: main.group == "Deutschland")
# CH+ / CH− blättern seitenweise (Gruppe bleibt), Position steht vor dem Hinweis
press(main, "nextBouquet")
assert main.group == "Deutschland" and main["list"].getSelectionIndex() == len(rows(main)) - 1
press(main, "left")
press(main, "left")
settle(lambda: main.group == "Favoriten")
# ◀ auf dem ersten Reiter öffnet die Seitenleiste
press(main, "left")
assert main.focus == "rail" and main["rail1"].visible
press(main, "down")
press(main, "down")
press(main, "ok")
settle(lambda: main.section == "guide" and rows(main))
assert main.focus == "list" and not main["rail1"].visible
assert main.tabs[:2] == ["Jetzt", "Danach"], main.tabs
press(main, "right")
press(main, "right")
assert main.tab == 2 and "20:15" in main.tabs[2]
d = rows(main)[0]
assert d["slot"]["start"] <= main.guide_slots()[2][1] < d["slot"]["stop"]
press(main, "cancel")
settle(lambda: main.section == "live" and rows(main))

# Antwort kommt erst, wenn schon ein anderer Bereich offen ist -> verworfen (keine Programm-Zeilen unter Live-TV)
slow = box.programmes_many
box.programmes_many = lambda chans, hours=30: time.sleep(0.6) or slow(chans, hours)
main.open_section("guide")
assert main.section == "guide"
press(main, "cancel")
settle(lambda: main.section == "live" and rows(main))
pump(timeout=1.0)
assert "LIVE-TV" in main["brand"].getText() and main.tabs == main.groups and "slot" not in rows(main)[0], main["brand"].getText()
assert not main["status"].visible
box.programmes_many = slow

# Liste lange offen: Jede Minute kommt für vorbeie Sendungen die nächste nach – beim selben Sender höchstens alle fünf Minuten
settle(lambda: all(d.get("progs") for d in main.rows if d.get("t") == "ch"))
assert main.clock_timer.isActive()
asked, holen = [], box.nownext
box.nownext = lambda chans: asked.append([c.stream_id for c in chans]) or holen(chans)
vorhin = [{"start": time.time() - 3600, "stop": time.time() - 5, "title": "Vorhin"}]
main["list"].moveToIndex(0)
main.rows[0]["progs"] = vorhin
main.renew()
settle(lambda: main.rows[0]["progs"] is not vorhin)
assert asked == [[main.rows[0]["c"].stream_id]] and main["hero_when"].getText().startswith("JETZT"), asked
assert main.rows[0]["progs"][0]["title"] in texts(main["list"].list[0]), texts(main["list"].list[0])
main.rows[0]["progs"] = vorhin
main.renew()
pump(timeout=0.3)
assert len(asked) == 1 and main.rows[0]["progs"] is vorhin, "altes Programm vom Anbieter: nicht jede Minute fragen"
box.nownext = holen
main.show_live(main.group)
settle(lambda: main.rows and main.rows[0].get("progs") and main.rows[0]["progs"] is not vorhin)

# Umschalten: 1× OK Live-Bild, 2× OK Vollbild
main["list"].moveToIndex(1)
pump(timeout=0.1)
ch = rows(main)[1]["c"]
press(main, "ok")
assert s.nav.live.toString() == box.ref(ch), s.nav.live.toString()
assert "Läuft: %s" % ch.name in main["preview_label"].getText()
assert not menu_closed and s.top is main
press(main, "ok")
assert s.top is not main and s.closed_log[-1] == ("StreamDockMain", ("watch",))
assert menu_closed == [True], "Vollbild muss auch das Hauptmenü schließen"
start_from_menu(s, close=menu_closed.append)
settle(lambda: s.top.section == "live" and rows(s.top))
press(s.top, "cancel")
assert s.top is None and menu_closed == [True], "Exit muss zum Menü zurückkehren"

# ------------------------------------------------------------------ Suche, markieren, mehrere hinzufügen
main = s.open(plugin.StreamDockMain)
settle(lambda: main.section == "live" and rows(main))
press(main, "red")
type_text(s, "zeit")
settle(lambda: main.section == "search" and main.tabs)
assert main.tabs[1].startswith("Sendungen") and main.tab == 1, main.tabs
assert all(d["t"] == "prog" for d in rows(main))
assert main["key_green"].getText() == "Favorit +"
press(main, "left")
assert main.tab == 0
assert main["list"].list and rows(main)[0]["t"] in ("ch", "info")
press(main, "red")
type_text(s, "orf")
settle(lambda: main.section == "search" and main.tab == 0 and len(rows(main)) >= 3)
press(main, "menu")
choose(s, "Mehrere Sender markieren")
assert main.marking
press(main, "ok")
press(main, "ok")
assert main.marked == {0, 1}, main.marked
press(main, "green")
settle(lambda: s.top is not main)
choose(s, "Sky Sport")
settle(lambda: box.added)
assert box.added[-1] == (["AT: ORF 1 HD", "AT: ORF 2 HD"], "Sky Sport"), box.added
assert not main.marking and "2 Sender in „Sky Sport“" in main["toast"].getText(), main["toast"].getText()
# neue Gruppe anlegen
main["list"].moveToIndex(2)
pump(timeout=0.1)
press(main, "green")
settle(lambda: s.top is not main)
choose(s, "Neue Gruppe")
type_text(s, "Kultur")
settle(lambda: box.added[-1][1] == "Kultur")

# Sendung in der Zukunft: Erinnerung oder Umschalten
press(main, "red")
type_text(s, "zeit")
settle(lambda: main.section == "search" and main.tab == 1 and rows(main)[0]["t"] == "prog")
fut = select(main, lambda d: d["t"] == "prog" and d["p"]["start"] > time.time() + 600)
press(main, "ok")
choose(s, "Erinnerung")
assert "Erinnerung gesetzt" in main["toast"].getText(), main["toast"].getText()
assert len(sdbox.load_reminders()) == 1
press(main, "blue")
choose(s, "Umschalten –")
assert "Umschalten" in main["toast"].getText() or "umgeschaltet" in main["toast"].getText(), main["toast"].getText()
assert any(t.justplay for t in s.nav.RecordTimer.timer_list), "Zap-Timer fehlt"

# Programm eines Senders
press(main, "yellow")
prog = s.top
assert isinstance(prog, plugin.StreamDockProgramme)
settle(lambda: prog.progs)
pump(timeout=0.3)                         # vergangene Sendungen kommen nach und schieben sich darüber
assert prog["list"].list and "läuft" in texts(prog["list"].list[prog["list"].getSelectionIndex()])
last = len(prog["list"].list) - 1
assert rows(prog)[last]["p"]["start"] != fut["p"]["start"]
prog["list"].moveToIndex(last)
pump(timeout=0.1)
assert prog["info_title"].getText()
press(prog, "yellow")
assert "Erinnerung gesetzt" in prog["toast"].getText() and len(sdbox.load_reminders()) == 2, prog["toast"].getText()
assert any(e[0] == enigma.eListboxPythonMultiContent.TYPE_PIXMAP_ALPHABLEND for e in prog["list"].list[last][1:]), "Glocke fehlt"
press(prog, "green")
settle(lambda: s.top is not prog)
choose(s, "Favoriten")
settle(lambda: box.added[-1][1] == "Favoriten")
press(prog, "cancel")
assert s.top is main

# ------------------------------------------------------------------ Vergangene Sendungen (Sender 101 hat ein Archiv, 102 nicht)
old_live = s.nav.live
prog = s.open(plugin.StreamDockProgramme, box, box.by_id["102"])
settle(lambda: prog.progs)
pump(timeout=0.3)
assert not any(p.get("past") for p in prog.progs) and prog["key_yellow"].getText() != "Von Anfang an", "Sender ohne Archiv"
press(prog, "cancel")
prog = s.open(plugin.StreamDockProgramme, box, box.by_id["101"])
settle(lambda: prog.progs and prog.progs[0].get("past"))
now = time.time()
sel = prog["list"].data()["p"]
assert not sel.get("past") and sel["start"] <= now < sel["stop"], "ausgewählt bleibt die laufende Sendung: %r" % sel
assert prog["key_yellow"].getText() == "Von Anfang an", prog["key_yellow"].getText()
assert [p["start"] for p in prog.progs] == sorted(p["start"] for p in prog.progs), "Reihenfolge"
idx = prog["list"].getSelectionIndex()
prog["list"].moveToIndex(idx - 1)
gone = prog["list"].data()["p"]
assert gone.get("past") and gone["stop"] <= now and "gespeichert" in texts(prog["list"].list[idx - 1]), texts(prog["list"].list[idx - 1])
assert prog["key_yellow"].getText() == "" and prog["key_blue"].getText() == "" and "OK Sendung ansehen" in prog["key_hint"].getText()
press(prog, "blue")                       # Umschalten gibt es bei Vergangenem nicht
assert s.top is prog
press(prog, "ok")
assert s.nav.live is None, "der Sender muss vorher aus sein (oft nur eine Verbindung erlaubt)"
settle(lambda: s.top is not prog)
film = s.top
assert isinstance(film, plugin.archive_player()) and "timeshift" in s.nav.live.toString() and "101.m3u8" in s.nav.live.toString(), s.nav.live.toString()
for k in ("channelUp", "channelDown", "up", "down", "movieList"):
    press(film, k)
assert s.top is film
film.show()
press(film, "leavePlayerOnExit")          # blendet nur die Infoleiste aus
assert s.top is film and not film.shown
press(film, "leavePlayerOnExit")
assert s.top is prog and s.nav.live is old_live, "danach läuft wieder, was vorher lief"
prog["list"].moveToIndex(idx)
press(prog, "yellow")                     # laufende Sendung von Anfang an
settle(lambda: s.top is not prog)
press(s.top, "leavePlayer")
assert s.top is prog
press(prog, "yellow")
settle(lambda: s.top is not prog)
s.top.doEofInternal(True)
assert s.top is prog and s.nav.live is old_live, "am Ende von selbst zurück"
box.archive_gone = True
prog["list"].moveToIndex(idx - 1)
press(prog, "ok")
settle(lambda: not prog.opening)
assert s.top is prog and "nicht (mehr) gespeichert" in prog["toast"].getText() and s.nav.live is old_live, prog["toast"].getText()
box.archive_gone = False
press(prog, "ok")                         # gleich wieder hinaus: das Live-Bild kommt trotzdem zurück
press(prog, "cancel")
assert s.top is main
pump(timeout=0.5)
assert s.top is main and s.nav.live is old_live, "zurückgegangen, bevor die Sendung offen war"
prog = s.open(plugin.StreamDockProgramme, box, box.by_id["101"], True)      # aus dem Menü: gleich bei der letzten vergangenen
settle(lambda: prog.progs and prog.progs[0].get("past"))
assert prog["list"].data()["p"].get("past") and not prog.progs[prog["list"].getSelectionIndex() + 1].get("past")
press(prog, "cancel")

# ------------------------------------------------------------------ Erinnerungen ansehen und löschen
main.open_section("bell")
assert main.section == "reminders"
kinds = [d["r"].get("zap", False) for d in rows(main)]
assert len(kinds) == 3 and kinds.count(True) == 1, kinds
select(main, lambda d: not d["r"].get("zap"))
press(main, "green")
answer(s, True)
assert len(sdbox.load_reminders()) == 1 and len(rows(main)) == 2
select(main, lambda d: d["r"].get("zap"))
press(main, "green")
answer(s, True)
assert not any(t.justplay for t in s.nav.RecordTimer.timer_list)

# ------------------------------------------------------------------ Entfernen aus einer Gruppe
press(main, "cancel")
settle(lambda: main.section == "live" and rows(main))
group = main.group
fav = rows(main)[0]["fav"]
press(main, "green")
answer(s, True)
settle(lambda: box.removed)
assert box.removed[-1] == (group, [fav.id]), box.removed
settle(lambda: "entfernt" in main["toast"].getText())

# ------------------------------------------------------------------ Senderlisten und Kategorien
main.open_section("lists")
assert [d["a"] for d in rows(main)] == ["source", "mode", "sel_LIVE", "sel_MOVIE", "sel_SERIES", "cats", "update"]
assert main["hero_title"].getText() == "Senderlisten" and "Anbieter: Anbieter A" in main["hero_now"].getText()
assert "einziger" in rows(main)[0]["hint"]
# Umfang ändern -> gleich synchronisieren
n = len(runs)
main["list"].moveToIndex(1)
pump(timeout=0.1)
press(main, "ok")
choose(s, "nur Favoriten")
settle(lambda: len(runs) > n and not plugin._running[0])
assert runs[-1]["lists_mode"] == "fav" and "nur Favoriten" in rows(main)[1]["title"], rows(main)[1]["title"]
plugin.cfg.lists_mode.value = "both"
main.show_lists()
main["list"].moveToIndex(4)
pump(timeout=0.1)
cat_loaded = []
orig_load = plugin.StreamDockCategories.load
plugin.StreamDockCategories.load = lambda self: cat_loaded.append(self) or self.loaded(
    [("2", "TR | Dizi"), ("1", "DE | Krimi"), ("3", "EN | Netflix Series"), ("4", "DE | Netflix Serien")])
press(main, "ok")
cat = s.top
assert isinstance(cat, plugin.StreamDockCategories) and cat_loaded
names = [d["name"] for d in rows(cat)]
assert names[:2] == ["DE | Krimi", "DE | Netflix Serien"], names
press(cat, "ok")
press(cat, "yellow")
press(cat, "yellow")
press(cat, "blue")
type_text(s, "netflix")
assert [d["name"] for d in rows(cat)] == ["DE | Netflix Serien", "EN | Netflix Series"]
press(cat, "ok")
press(cat, "green")
answer(s, False)
assert s.top is main
assert sdupdate.load_selection()["SERIES"] == ["4"], sdupdate.load_selection()
assert "1 gewählt" in rows(main)[4]["hint"], rows(main)[4]
# Erwachsenen-Kategorien fehlen in der Auswahl, eine früher gewählte bleibt beim Speichern erhalten
sdupdate.save_selection({"LIVE": [], "MOVIE": [], "SERIES": ["4", "9"]})
plugin.StreamDockCategories.load = lambda self: self.loaded([("4", "DE | Netflix Serien"), ("9", "XXX | Adult")])
main["list"].moveToIndex(4)
pump(timeout=0.1)
press(main, "ok")
cat = s.top
assert [d["name"] for d in rows(cat)] == ["DE | Netflix Serien"] and "1 von 1" in cat["subtitle"].getText(), rows(cat)
press(cat, "ok")
press(cat, "green")
answer(s, False)
assert sdupdate.load_selection()["SERIES"] == ["9"], sdupdate.load_selection()
plugin.cfg.adult.value = True
main["list"].moveToIndex(4)
pump(timeout=0.1)
press(main, "ok")
assert "XXX | Adult" in [d["name"] for d in rows(s.top)]
press(s.top, "cancel")
plugin.cfg.adult.value = False
sdupdate.save_selection({"LIVE": [], "MOVIE": [], "SERIES": ["4"]})
plugin.StreamDockCategories.load = orig_load
main.show_lists()

# Senderlisten synchronisieren
n = len(runs)
main["list"].moveToIndex(6)
pump(timeout=0.1)
press(main, "ok")
settle(lambda: len(runs) > n and not plugin._running[0])
assert "3 Senderlisten" in plugin.cfg.laststatus.value, plugin.cfg.laststatus.value

# Anbieter wechseln (zwei Anbieter im Konto): Kopfzeile, MENÜ, neu synchronisieren
assert plugin.set_sources([{"id": "a1", "name": "Anbieter A"}, {"id": "b2", "name": "Anbieter B"}])
main.update_account()
assert "Anbieter: Anbieter A  (2 im Konto)" in main["account"].getText(), main["account"].getText()
n = len(runs)
orig_with_box = plugin.with_box
plugin.with_box = lambda ok, fail, refresh=False: ok(box)      # Senderliste des anderen Anbieters = Vorführ-Daten
press(main, "menu")
choose(s, "Anbieter wechseln")
choose(s, "Anbieter B")
settle(lambda: len(runs) > n and not plugin._running[0])
assert plugin.cfg.acc_source.value == "b2" and runs[-1]["acc_source"] == "b2" and "Anbieter B" in main["account"].getText()
settle(lambda: main.section == "live")
plugin.with_box = orig_with_box
plugin._box["box"], plugin._box["key"] = box, plugin._box_key()
main.open_section("lists")
assert rows(main)[0]["title"] == "Anbieter: Anbieter B" and "2 Anbieter" in rows(main)[0]["hint"]

# Alle Sender: Kategorien links, Sender daneben – markieren über mehrere Kategorien, gesammelt hinzufügen
main["list"].moveToIndex(5)
pump(timeout=0.1)
press(main, "ok")
br = s.top
assert isinstance(br, plugin.StreamDockBrowse), br
settle(lambda: br.cat_rows and br.chans)
assert [d["name"] for d in br.cat_rows] == ["AT| Österreich HD", "DE| Deutschland HD", "DE| Sky Sport"], br.cat_rows
assert br.focus == "cats" and len(br.chans) == 6 and "Tipp" in br["toast"].getText()
# OK links = ganze Kategorie an/aus (rechts alle markiert), ohne die Liste neu zu laden
sets = []
orig_set = br["list"].setList
br["list"].setList = lambda lst: sets.append(1) or orig_set(lst)
press(br, "ok")
assert len(br.marked) == 6 and all(e[0].stream_id in br.marked for e in br["list"].list) and "alle 6" in br["toast"].getText()
assert "OK alle an/aus" in br["key_hint"].getText() and br["key_green"].getText() == "Hinzufügen (6)"
press(br, "ok")
assert not br.marked and not sets, "Markieren baut die Liste nicht neu auf"
br["list"].setList = orig_set
press(br, "down")
settle(lambda: br.cur_cid == "DE| Deutschland HD")
assert [c.stream_id for c in br.chans] == ["203", "201", "202"] and plugin.cfg.last_cat.value == "DE| Deutschland HD"
settle(lambda: all(br.nn.get(c.stream_id) for c in br.chans))
br.nn["203"] = vorhin
br.renew()
settle(lambda: br.nn["203"] is not vorhin)
assert br.nn["203"][0]["title"] in texts(br["list"].list[0]) and br.clock_timer.isActive(), texts(br["list"].list[0])
assert br["list_title"].getText() == "DE| Deutschland HD" and br["list_count"].getText() == "3 Sender"
press(br, "right")
assert br.focus == "list" and br["list"].sel_enabled and not br["cats"].sel_enabled
assert "3sat" in br["info_title"].getText() and "★ in Deutschland" in br["info_next"].getText()
press(br, "ok")
press(br, "down")
press(br, "ok")
assert set(br.marked) == {"203", "202"} and br["key_green"].getText() == "Hinzufügen (2)", br.marked
press(br, "left")
press(br, "down")
settle(lambda: br.cur_cid == "DE| Sky Sport")
press(br, "right")
press(br, "ok")
assert set(br.marked) == {"203", "202", "301"}, "Markierungen bleiben beim Wechsel der Kategorie"
assert "Markiert: 3" in br["marked_title"].getText() and "DE: 3sat HD" in br["marked"].getText()
assert "✓2" in texts(br["cats"].list[1]), texts(br["cats"].list[1])
press(br, "yellow")
assert s.nav.live.toString() == box.ref(br.chans[0]) and "GELB nochmal" in br["preview_label"].getText()
press(br, "blue")
assert set(br.marked) == {"203", "202"}, "BLAU = keine in dieser Kategorie"
press(br, "blue")
assert set(br.marked) == {"203", "202", "301"}, "BLAU = alle in dieser Kategorie"
press(br, "green")
settle(lambda: s.top is not br)
choose(s, "Neue Gruppe")
type_text(s, "Doku")
settle(lambda: box.added[-1][1] == "Doku")
assert box.added[-1][0] == ["DE: 3sat HD", "DE: ZDF HD", "DE: Sky Sport 1 HD"], box.added[-1]
settle(lambda: not br.marked and "Doku" in (br.favmap.get("203") or []))
assert br["key_green"].getText() == "Hinzufügen" and br["marked_title"].getText() == "Nichts markiert"
# Filter und „nur gewählte“
press(br, "red")
type_text(s, "deutsch")
assert [d["name"] for d in br.cat_rows] == ["DE| Deutschland HD"] and br.cur_cid == "DE| Deutschland HD"
press(br, "menu")
choose(s, "Filter")
assert len(br.cat_rows) == 3
press(br, "right")
press(br, "ok")
press(br, "cancel")
assert isinstance(s.top, plugin.MessageBox) and "noch nicht hinzugefügt" in s.top.text
answer(s, False)
assert s.top is br
press(br, "menu")
choose(s, "Markierungen aufheben")
press(br, "cancel")
settle(lambda: s.top is main and main.section == "lists")
# mit gewählten Kategorien stehen diese oben (●) und lassen sich allein zeigen
sdupdate.save_selection({"LIVE": ["DE| Sky Sport"], "MOVIE": [], "SERIES": ["4"]})
main.open_section("all")
br = s.top
settle(lambda: br.cat_rows and br.chans)
assert br.cat_rows[0]["name"] == "DE| Sky Sport" and br.cat_rows[0]["chosen"] and "Tipp" not in br["toast"].getText()
press(br, "menu")
choose(s, "Nur gewählte")
assert [d["name"] for d in br.cat_rows] == ["DE| Sky Sport"]
press(br, "cancel")
settle(lambda: s.top is main)
press(main, "cancel")
settle(lambda: main.section == "live" and rows(main))
press(main, "cancel")
assert s.top is None

# ------------------------------------------------------------------ Plugin-Update (Menü und automatisch)
msgs = []
FakeAccount.build = 999
plugin.plugin_update_check("ask", msgs.append)
settle(lambda: msgs and "Build 999" in msgs[-1])
FakeAccount.build = 0
plugin.plugin_update_check("ask", msgs.append)
settle(lambda: "aktuell" in msgs[-1])
installs = []
orig_install = plugin.install_plugin_update
plugin.install_plugin_update = lambda acc, build=0, auto=False: installs.append((build, auto))
FakeAccount.build = 1000
plugin.plugin_update_check("auto")
settle(lambda: installs)
assert installs == [(1000, True)], installs
plugin.install_plugin_update = orig_install
del Notifications.notifications[:]

# Plugin-Update aus dem MENÜ von StreamDock: Frage, Installation und Neustart-Frage direkt im Plugin
import subprocess  # noqa: E402
import types  # noqa: E402
plugin.cfg.source.value = "account"
main = s.open(plugin.StreamDockMain)
settle(lambda: main.section == "live" and rows(main))
FakeAccount.build = 1001
press(main, "menu")
choose(s, "Nach Plugin-Update suchen")
settle(lambda: s.top is not main)
assert "Build 1001" in s.top.text and "installieren" in s.top.text, s.top.text
answer(s, True)
settle(lambda: s.top is not main)
assert "fehlgeschlagen" in s.top.text, s.top.text          # Download klappt im Test nicht
answer(s, True)
orig_run, orig_dl = subprocess.run, FakeAccount.download_update
subprocess.run = lambda *a, **k: types.SimpleNamespace(returncode=0, stdout=b"")
FakeAccount.download_update = lambda self, dest: dest
plugin._restart_on_standby[0] = False
press(main, "menu")
choose(s, "Nach Plugin-Update suchen")
settle(lambda: s.top is not main)
answer(s, True)
settle(lambda: s.top is not main)
assert "GUI jetzt neu starten" in s.top.text, s.top.text
answer(s, False)
assert plugin._restart_on_standby[0], "ohne Neustart: neue Version beim nächsten Standby"
subprocess.run, FakeAccount.download_update = orig_run, orig_dl
FakeAccount.build = 0
press(main, "cancel")
assert s.top is None
del Notifications.notifications[:]

# Abo: Datum aus dem Konto, Kopfzeile rot, MENÜ → Abo ändern (am Server), tägliche Erinnerung
from Screens.MessageBox import MessageBox  # noqa: E402
now = time.time()
plugin.cfg.source.value = "account"
SID = plugin.cfg.acc_source.value                      # gleicher Anbieter wie oben – Senderliste bleibt geladen
FakeAccount.sources = [{"id": SID, "name": "Anbieter A", "expiresAt": int(now + 10 * 86400)}]
FakeAccount.expiry_set = []


def fake_set_expiry(self, sid, exp):
    FakeAccount.expiry_set.append((sid, exp))
    return {"id": sid, "name": "Anbieter A", "expiresAt": exp}


FakeAccount.set_expiry = fake_set_expiry
plugin.set_sources(FakeAccount.sources)
main = s.open(plugin.StreamDockMain)
settle(lambda: main.section == "live" and rows(main))
assert "Abo noch 10 Tage" in main["account"].getText(), main["account"].getText()
assert main["account"].instance.fg & 0xFFFFFF == plugin.sdskin.C_ALERT, "Abo läuft bald ab: Kopfzeile rot"
press(main, "menu")
choose(s, "Abo läuft in 10 Tagen ab")
assert s.top.text, "Eingabe beginnt mit dem bisherigen Datum"
type_text(s, "31.02.2030")
assert isinstance(s.top, MessageBox) and "Kein gültiges Datum" in s.top.text, s.top.text
answer(s, True)
assert not FakeAccount.expiry_set
press(main, "menu")
choose(s, "Abo läuft in 10 Tagen ab")
type_text(s, "31.12.2099")
settle(lambda: FakeAccount.expiry_set and isinstance(s.top, MessageBox))
sid, exp = FakeAccount.expiry_set[0]
assert sid == SID and time.localtime(exp)[:3] == (2099, 12, 31), FakeAccount.expiry_set
assert "Abo bis 31.12.2099" in s.top.text, s.top.text
answer(s, True)
assert "Abo" not in main["account"].getText() and main["account"].instance.fg & 0xFFFFFF == plugin.sdskin.C_DIM
press(main, "cancel")

del Notifications.notifications[:]
FakeAccount.sources = [{"id": SID, "name": "Anbieter A", "expiresAt": int(now + 3 * 86400)}]
up = plugin.AutoUpdater()
up.timer.stop()
up.started = 0
plugin.cfg.abo_reminded.value = ""
up.check_abo()
settle(lambda: Notifications.notifications)
text = Notifications.notifications[0][2][0]
assert "„Anbieter A“" in text and "in 3 Tagen" in text, text
del Notifications.notifications[:]
up.check_abo()
pump(timeout=0.3)
assert not Notifications.notifications, "nur einmal am Tag"
plugin.cfg.abo_reminded.value = ""
plugin.cfg.abo_remind.value = False
up.check_abo()
pump(timeout=0.3)
assert not Notifications.notifications, "Erinnerung abgeschaltet"
plugin.cfg.abo_remind.value = True

# Automatischer Abgleich: nach einem Fehler nicht jede Minute wieder beim Anbieter anklopfen
tries = []


def failing_run(settings, *a, **k):
    tries.append(1)
    raise IOError("Anbieter nicht erreichbar")


good_run, sdupdate.run = sdupdate.run, failing_run
plugin.cfg.autoupdate.value = "6"
plugin.cfg.lastrun.value = "0"
plugin._failed_at[0] = 0.0
up.check_lists()
settle(lambda: tries and not plugin._running[0])
assert "nicht erreichbar" in plugin.cfg.laststatus.value
up.check_lists()
pump(timeout=0.3)
assert len(tries) == 1, "gleich nach einem Fehler kein neuer Versuch"
plugin._failed_at[0] -= plugin.RETRY_SECONDS + 1
up.check_lists()
settle(lambda: len(tries) == 2 and not plugin._running[0])
sdupdate.run = good_run
plugin._failed_at[0] -= plugin.RETRY_SECONDS + 1
up.check_lists()
settle(lambda: not plugin._running[0])
assert plugin._failed_at[0] == 0.0 and int(plugin.cfg.lastrun.value) > 0
# Ein Fehler in einem Schritt hält die anderen nicht auf (und reißt die Oberfläche der Box nicht mit)
seen = []
up.check_hints = lambda: 1 / 0
up.check_lists = lambda: seen.append(1)
up.check()
assert seen, "nach einem Fehler geht es mit dem nächsten Schritt weiter"

# eigener Zugang: Datum vom Anbieter (nach dem Synchronisieren), an der Box eingetragenes hat Vorrang
plugin.cfg.source.value = "xtream"
plugin.remember_expiry(int(now - 86400))
assert plugin.abo_short() == "Abo abgelaufen" and plugin.account_text().endswith("Abo abgelaufen")
plugin.cfg.abo_manual.value = str(int(now + 400 * 86400))
assert plugin.abo_short() == "" and plugin.current_expiry() == int(now + 400 * 86400)
plugin.cfg.abo_manual.value = plugin.cfg.abo_auto.value = ""
assert plugin.current_expiry() is None and plugin.abo_short() == ""
del Notifications.notifications[:]

# Kontextmenü der normalen Senderliste: kein IPTV-Sender
plugin.cfg.source.value = "m3u"
plugin.channel_context(s, enigma.eServiceReference("1:0:19:283D:3FB:1:C00000:0:0:0:"))
assert "kein IPTV-Sender" in s.top.text, s.top.text
answer(s, True)

for e in SKIN_ERRORS + WARNINGS:
    print("WARNUNG:", e)
assert not SKIN_ERRORS and not WARNINGS
shutil.rmtree(TMP, ignore_errors=True)
print("OK – Oberfläche auf dem Prüfstand (Live-TV, Programm, Suche, Favoriten, Erinnerungen, Listen, Einstellungen)")
