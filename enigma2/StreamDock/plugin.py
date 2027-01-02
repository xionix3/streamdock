# -*- coding: utf-8 -*-
"""
StreamDock für Enigma2 (OpenPLi): legt aus deinem IPTV-Zugang automatisch saubere Senderlisten an
(Favoriten aus dem StreamDock-Konto oder Österreich/Deutschland/Sky/Sport, ganze IPTV-Liste, Filme, Serien),
hält sie stabil, auch wenn der Anbieter Sender umbenennt – und bietet Live-TV-Suche über Sender und Sendungen,
Programm, Erinnerungen und Favoriten direkt auf der Box.
"""
from __future__ import annotations

import os
import sys
import time

_HERE = os.path.dirname(os.path.abspath(__file__))
if _HERE not in sys.path:
    sys.path.insert(0, _HERE)

from Components.ActionMap import ActionMap  # noqa: E402
from Components.config import (  # noqa: E402
    ConfigClock, ConfigPassword, ConfigSelection, ConfigSubsection, ConfigText, ConfigYesNo, config, configfile,
    getConfigListEntry,
)
from Components.ConfigList import ConfigListScreen  # noqa: E402
from Components.Label import Label  # noqa: E402
from Components.MenuList import MenuList  # noqa: E402
from Components.MultiContent import (  # noqa: E402
    MultiContentEntryPixmapAlphaBlend, MultiContentEntryProgress, MultiContentEntryText,
)
from Components.Pixmap import Pixmap  # noqa: E402
from Components.ProgressBar import ProgressBar  # noqa: E402
from Plugins.Plugin import PluginDescriptor  # noqa: E402
from Screens.ChoiceBox import ChoiceBox  # noqa: E402
from Screens.MessageBox import MessageBox  # noqa: E402
from Screens.Screen import Screen  # noqa: E402
from Screens.VirtualKeyBoard import VirtualKeyBoard  # noqa: E402
from enigma import (  # noqa: E402
    RT_HALIGN_CENTER, RT_HALIGN_LEFT, RT_HALIGN_RIGHT, RT_VALIGN_CENTER, eListboxPythonMultiContent, ePoint,
    eServiceReference, eTimer, gFont, gRGB,
)
from twisted.internet import threads  # noqa: E402

import json  # noqa: E402

import sdabo  # noqa: E402
import sdaccount  # noqa: E402
import sdbox  # noqa: E402
import sdcore  # noqa: E402
import sdlang  # noqa: E402
import sdlogos  # noqa: E402
import sdpair  # noqa: E402
import sdpicons  # noqa: E402
import sdrelease  # noqa: E402
import sdskin  # noqa: E402
from sdskin import S  # noqa: E402
import sdupdate  # noqa: E402

VERSION = "0.3"


def plugin_build():
    try:
        with open(os.path.join(_HERE, "build.txt")) as fh:
            return int(fh.read().strip() or 0)
    except Exception:
        return 0

config.plugins.streamdock = ConfigSubsection()
cfg = config.plugins.streamdock
cfg.source = ConfigSelection(default="xtream", choices=[
    ("account", "StreamDock-Konto (Sync-Server)"), ("xtream", "Xtream Codes"), ("m3u", "M3U-Link"),
    ("file", "Link aus /etc/enigma2/streamdock-link.txt")])
cfg.acc_server = ConfigText(default="https://", fixed_size=False)
cfg.acc_user = ConfigText(default="", fixed_size=False)
cfg.acc_pass = ConfigPassword(default="", fixed_size=False)
cfg.acc_token = ConfigText(default="", fixed_size=False)
cfg.acc_name = ConfigText(default="", fixed_size=False)
cfg.acc_sources = ConfigText(default="[]", fixed_size=False)
cfg.abo_auto = ConfigText(default="", fixed_size=False)       # Abo bis (Unix-Sekunden) – vom Anbieter gemeldet (eigener Zugang)
cfg.abo_manual = ConfigText(default="", fixed_size=False)     # an der Box eingetragen (eigener Zugang) – hat Vorrang
cfg.abo_remind = ConfigYesNo(default=True)
cfg.abo_reminded = ConfigText(default="", fixed_size=False)   # Tag der letzten Abo-Prüfung (JJJJ-MM-TT)


def _source_choices():
    try:
        lst = [(s["id"], s.get("name") or s["id"]) for s in json.loads(cfg.acc_sources.value or "[]")]
    except Exception:
        lst = []
    return lst or [("", "(erst anmelden)")]


cfg.acc_source = ConfigSelection(default=_source_choices()[0][0], choices=_source_choices())


def set_sources(sources):
    """Anbieter des Kontos übernehmen ([{id, name, expiresAt}]) – gewählter bleibt, wenn es ihn noch gibt. -> geändert?"""
    new = json.dumps([{"id": x.get("id"), "name": x.get("name"), "expiresAt": sdabo.to_int(x.get("expiresAt"))}
                      for x in sources])
    if new == cfg.acc_sources.value:
        return False
    cfg.acc_sources.value = new
    choices = _source_choices()
    try:
        cfg.acc_source.setChoices(choices, default=choices[0][0])
    except Exception:
        pass
    if cfg.acc_source.value not in [c[0] for c in choices]:
        cfg.acc_source.value = choices[0][0]
    cfg.acc_sources.save()
    cfg.acc_source.save()
    return True


def source_name(sid=None):
    return dict(_source_choices()).get(cfg.acc_source.value if sid is None else sid) or ""


# ------------------------------------------------------------------ Abo-Laufzeit
def _acc_source_list():
    try:
        return json.loads(cfg.acc_sources.value or "[]")
    except Exception:
        return []


def current_expiry():
    """Abo gültig bis (Unix-Sekunden) für den Zugang dieser Box, None = unbekannt."""
    if cfg.source.value == "account":
        if not cfg.acc_token.value:
            return None
        s = next((x for x in _acc_source_list() if x.get("id") == cfg.acc_source.value), None)
        return sdabo.to_int(s.get("expiresAt")) if s else None
    return sdabo.to_int(cfg.abo_manual.value) or sdabo.to_int(cfg.abo_auto.value)


def remember_expiry(exp, sid=None):
    """Vom Konto bzw. Anbieter gemeldetes Ablaufdatum merken."""
    if cfg.source.value == "account":
        lst = _acc_source_list()
        sid = sid or cfg.acc_source.value
        for x in lst:
            if x.get("id") == sid:
                x["expiresAt"] = sdabo.to_int(exp)
        cfg.acc_sources.value = json.dumps(lst)
        cfg.acc_sources.save()
    else:
        cfg.abo_auto.value = str(sdabo.to_int(exp) or "")
        cfg.abo_auto.save()


def abo_short():
    """Kurzer Hinweis für die Kopfzeile, nur wenn das Abo bald abläuft bzw. abgelaufen ist."""
    exp = current_expiry()
    st = sdabo.status(exp)
    if st == sdabo.EXPIRED:
        return "Abo abgelaufen"
    if st == sdabo.SOON:
        d = sdabo.days_left(exp)
        return "Abo läuft morgen ab" if d == 1 else "Abo noch %d Tage" % d
    return ""


def enter_expiry(session, done=None):
    """MENÜ → Abo: Ablaufdatum eintragen (Konto: am Server, sonst an der Box). Leer = Eintrag löschen."""
    exp = current_expiry()

    def say(text, ok=True):
        session.open(MessageBox, text, MessageBox.TYPE_INFO if ok else MessageBox.TYPE_ERROR, timeout=10)

    def finish():
        configfile.save()
        if done:
            done()

    def got(text):
        if text is None:
            return
        try:
            new = sdabo.parse(text)
        except ValueError as e:
            return say(str(e), False)
        if cfg.source.value == "account":
            if not cfg.acc_token.value:
                return say("Erst am StreamDock-Konto anmelden (Einstellungen → BLAU).", False)
            acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value)
            sid = cfg.acc_source.value

            def ok(src):
                remember_expiry((src or {}).get("expiresAt"), sid)
                finish()
                say(sdabo.label(current_expiry()) or "Abo-Datum gelöscht.")

            threads.deferToThread(acc.set_expiry, sid, new).addCallbacks(
                ok, lambda err: say("Nicht gespeichert: " + _msg(err), False))
        else:
            cfg.abo_manual.value = str(new or "")
            cfg.abo_manual.save()
            finish()
            say(sdabo.label(current_expiry()) or "Abo-Datum gelöscht.")

    session.openWithCallback(got, VirtualKeyBoard, title="Abo gültig bis (TT.MM.JJJJ, leer = löschen)",
                             text=sdabo.date(exp) if exp else "")
cfg.plugin_update = ConfigSelection(default="ask", choices=[
    ("ask", "beim Start prüfen und nachfragen"), ("auto", "beim Start automatisch installieren"), ("off", "aus")])
cfg.vod_lang = ConfigSelection(default="de", choices=sdlang.choices())
cfg.series_limit = ConfigSelection(default=str(sdupdate.DEFAULT_SERIES_LIMIT), choices=[
    ("50", "50"), ("100", "100"), ("200", "200"), ("400", "400"), ("1000", "1000"), ("0", "alle")])
cfg.server = ConfigText(default="http://", fixed_size=False)
cfg.username = ConfigText(default="", fixed_size=False)
cfg.password = ConfigPassword(default="", fixed_size=False)
cfg.m3u = ConfigText(default="http://", fixed_size=False)
cfg.grp_at = ConfigYesNo(default=True)
cfg.grp_de = ConfigYesNo(default=True)
cfg.grp_skysport = ConfigYesNo(default=True)
cfg.grp_skyent = ConfigYesNo(default=True)
cfg.grp_sport = ConfigYesNo(default=True)
cfg.custom = ConfigText(default="", fixed_size=False)
cfg.quality = ConfigSelection(default="FHD", choices=[("FHD", "Full HD"), ("HD", "HD"), ("UHD", "4K / UHD"), ("SD", "SD")])
cfg.livefmt = ConfigSelection(default="ts", choices=[("ts", "MPEG-TS (.ts)"), ("m3u8", "HLS (.m3u8)")])
cfg.stype = ConfigSelection(default="4097", choices=[
    ("4097", "4097 – GStreamer (Standard)"), ("5001", "5001 – GstPlayer (ServiceApp)"), ("5002", "5002 – ExtEplayer3 (ServiceApp)")])
cfg.epg = ConfigYesNo(default=True)
cfg.picons = ConfigYesNo(default=True)
LISTS_MODES = [("both", "Favoriten + gewählte Kategorien"), ("fav", "nur Favoriten"), ("cats", "nur gewählte Kategorien")]
cfg.lists_mode = ConfigSelection(default="both", choices=LISTS_MODES)
cfg.adult = ConfigYesNo(default=False)          # Erwachsenen-Gruppen und -Kategorien auf der Box (mit Jugendschutz-PIN)
cfg.position = ConfigSelection(default="bottom", choices=[("bottom", "unten"), ("top", "oben")])
cfg.autoupdate = ConfigSelection(default="daily", choices=[
    ("off", "aus"), ("6", "alle 6 Stunden"), ("12", "alle 12 Stunden"), ("daily", "täglich um")])
cfg.time = ConfigClock(default=int(time.mktime((2000, 1, 1, 5, 0, 0, 0, 1, -1))))
cfg.lastrun = ConfigText(default="0")
cfg.laststatus = ConfigText(default="Noch nicht ausgeführt")
cfg.fav_version = ConfigText(default="0")
cfg.last_group = ConfigText(default="", fixed_size=False)
cfg.last_cat = ConfigText(default="", fixed_size=False)

GROUPS = [("Österreich", cfg.grp_at), ("Deutschland", cfg.grp_de), ("Sky Sport", cfg.grp_skysport),
          ("Sky Serien & Filme", cfg.grp_skyent), ("Sport", cfg.grp_sport)]


def current_settings():
    return {
        "source": cfg.source.value, "server": cfg.server.value, "username": cfg.username.value,
        "password": cfg.password.value, "m3u": cfg.m3u.value,
        "groups": [g for g, c in GROUPS if c.value], "custom": cfg.custom.value,
        "quality": cfg.quality.value, "livefmt": cfg.livefmt.value, "stype": cfg.stype.value,
        "epg": cfg.epg.value, "position": cfg.position.value,
        "acc_server": cfg.acc_server.value, "acc_token": cfg.acc_token.value, "acc_source": cfg.acc_source.value,
        "vod_lang": cfg.vod_lang.value, "series_limit": int(cfg.series_limit.value or 0),
        "lists_mode": cfg.lists_mode.value, "adult": bool(cfg.adult.value),
    }


def reload_lists():
    try:
        from enigma import eDVBDB
        db = eDVBDB.getInstance()
        db.reloadBouquets()
        db.reloadServicelist()
    except Exception as e:  # pragma: no cover
        print("[StreamDock] reload failed:", e)


_running = [False]
_waiters = []
_failed_at = [0.0]                 # letzter fehlgeschlagener Lauf
RETRY_SECONDS = 15 * 60            # so lange wartet der automatische Abgleich nach einem Fehler


def _msg(err):
    """Lesbare Fehlermeldung aus einem twisted-Failure oder einer Ausnahme."""
    val = getattr(err, "value", err)
    if getattr(val, "code", None) == 401:
        return "Anmeldung abgelaufen – MENÜ → Einstellungen → blaue Taste (Anmelden)"
    return getattr(err, "getErrorMessage", lambda: str(err))()


def change_account_password(session, on_status=None):
    """Konto-Passwort ändern: bisheriges, neues, wiederholen, andere Geräte abmelden? – mit der Fernbedienung."""
    if cfg.source.value != "account" or not cfg.acc_token.value:
        session.open(MessageBox, "Erst am StreamDock-Konto anmelden (Einstellungen → BLAU).", MessageBox.TYPE_INFO, timeout=8)
        return

    def say(text, ok=True):
        if on_status:
            on_status(text)
        session.open(MessageBox, text, MessageBox.TYPE_INFO if ok else MessageBox.TYPE_ERROR, timeout=10)

    def got_old(old):
        if old:
            session.openWithCallback(lambda new: got_new(old, new), VirtualKeyBoard,
                                     title="Neues Passwort (mind. 6 Zeichen)", text="")

    def got_new(old, new):
        if new is None:
            return
        if len(new) < 6:
            return say("Das neue Passwort braucht mindestens 6 Zeichen – nichts geändert.", False)
        session.openWithCallback(lambda again: got_again(old, new, again), VirtualKeyBoard,
                                 title="Neues Passwort wiederholen", text="")

    def got_again(old, new, again):
        if again is None:
            return
        if again != new:
            return say("Die beiden Eingaben stimmen nicht überein – nichts geändert.", False)
        session.openWithCallback(lambda yes: save(old, new, bool(yes)), MessageBox,
                                 "Andere Geräte (Handy, PC, Fernseher …) abmelden?\nNein = sie bleiben angemeldet.",
                                 MessageBox.TYPE_YESNO, default=False)

    def save(old, new, logout_others):
        acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value)

        def ok(_res):
            if cfg.acc_pass.value:          # gespeichertes Passwort (für BLAU = neu anmelden) mitziehen
                cfg.acc_pass.value = new
                cfg.acc_pass.save()
                configfile.save()
            say("Passwort geändert." + (" Andere Geräte sind abgemeldet." if logout_others else " Andere Geräte bleiben angemeldet."))

        def fail(err):
            say("Passwort nicht geändert: " + _msg(err), False)

        threads.deferToThread(acc.change_password, old, new, logout_others).addCallbacks(ok, fail)

    session.openWithCallback(got_old, VirtualKeyBoard, title="Konto-Passwort ändern – bisheriges Passwort", text="")


def apply_pairing(res):
    """Anmeldung vom Handy übernehmen (wie BLAU = Anmelden in den Einstellungen). -> Anzahl Anbieter"""
    if cfg.source.value != "account" or not cfg.acc_token.value:
        cfg.adult.value = False              # Freischalten erst mit der Jugendschutz-PIN dieses Kontos
        cfg.adult.save()
    cfg.source.value = "account"
    cfg.acc_server.value = res["server"]
    cfg.acc_user.value = res.get("username") or ""
    if res.get("password"):
        cfg.acc_pass.value = res["password"]
    cfg.acc_token.value = res["token"]
    set_sources(res.get("sources") or [])
    cfg.acc_name.value = res.get("name") or res.get("username") or ""
    for c in (cfg.source, cfg.acc_server, cfg.acc_user, cfg.acc_pass, cfg.acc_token, cfg.acc_sources, cfg.acc_name, cfg.acc_source):
        c.save()
    configfile.save()
    return len(res.get("sources") or [])


def run_update(on_done=None):
    """
    Startet einen Lauf im Hintergrund; on_done(ok, text) wird im Hauptthread aufgerufen.
    Läuft schon einer, wird on_done einfach an dessen Ende benachrichtigt.
    """
    if on_done:
        _waiters.append(on_done)
    if _running[0]:
        return
    _running[0] = True
    settings = current_settings()

    def finish(ok, text):
        _running[0] = False
        waiting = _waiters[:]
        del _waiters[:]
        for cb in waiting:
            try:
                cb(ok, text)
            except Exception as e:  # pragma: no cover
                print("[StreamDock] Rückmeldung:", e)

    def ok(stats):
        _failed_at[0] = 0.0
        reload_lists()
        text = time.strftime("%d.%m. %H:%M") + " – " + sdupdate.summary(stats)
        cfg.lastrun.value = str(int(time.time()))
        cfg.laststatus.value = text
        if stats.get("favVersion") is not None:
            cfg.fav_version.value = str(stats["favVersion"])
        if "expiresAt" in stats and settings.get("source") == cfg.source.value:
            remember_expiry(stats["expiresAt"], settings.get("acc_source"))
        for c in (cfg.lastrun, cfg.laststatus, cfg.fav_version):
            c.save()
        configfile.save()
        finish(True, text)
        import_box_epg()
        sync_picons()

    def fail(err):
        _failed_at[0] = time.time()
        text = time.strftime("%d.%m. %H:%M") + " – Fehler: " + _msg(err)
        cfg.laststatus.value = text
        cfg.laststatus.save()
        configfile.save()
        finish(False, text)

    d = threads.deferToThread(sdupdate.run, settings)
    d.addCallbacks(ok, fail)


_epg_busy = [False]


def import_box_epg(done=None):
    """
    Programm vom eigenen Server ins EPG der Box schreiben (für die Sender der Senderlisten) – dann zeigen
    Infoleiste, EPG-Taste und Programm-Ansicht es wie bei Satelliten-Sendern. Läuft in kleinen Portionen,
    damit die Bedienung flüssig bleibt.
    """
    if _epg_busy[0] or cfg.source.value != "account" or not cfg.acc_token.value:
        return
    _epg_busy[0] = True
    settings = current_settings()

    def ok(items):
        try:
            from enigma import eEPGCache
            cache = eEPGCache.getInstance()
        except Exception as e:
            _epg_busy[0] = False
            print("[StreamDock] EPG der Box nicht erreichbar:", e)
            return
        try:
            from twisted.internet import reactor
            later = reactor.callLater
        except Exception:  # pragma: no cover
            later = None
        count = [0]

        def step(i=0):
            for ref, events in items[i:i + 15]:
                try:
                    cache.importEvents(ref, events)
                    count[0] += len(events)
                except Exception as e:
                    print("[StreamDock] EPG", ref, e)
            if i + 15 < len(items):
                if later is not None:
                    later(0.05, step, i + 15)
                else:
                    step(i + 15)
            else:
                _epg_busy[0] = False
                print("[StreamDock] EPG: %d Sendungen für %d Sender übernommen" % (count[0], len(items)))
                if done:
                    done(len(items), count[0])

        step()

    def fail(err):
        _epg_busy[0] = False
        print("[StreamDock] EPG vom Server:", _msg(err))

    threads.deferToThread(sdupdate.box_epg, settings).addCallbacks(ok, fail)


_picons_busy = [False]


def _picon_locator():
    try:
        from Components.Renderer.Picon import piconLocator
        return piconLocator
    except Exception:
        return None


def sync_picons(done=None):
    """Picons für die Sender der Senderlisten anlegen (nach jedem Synchronisieren, im Hintergrund)."""
    if not cfg.picons.value or _picons_busy[0]:
        return
    _picons_busy[0] = True
    loc = _picon_locator()
    picon_dir = sdpicons.choose_dir(getattr(loc, "activePiconPath", None), list(getattr(loc, "searchPaths", None) or []))
    acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value) \
        if cfg.source.value == "account" and cfg.acc_token.value else None

    def ok(stats):
        _picons_busy[0] = False
        if loc is not None:
            try:
                if (picon_dir.rstrip("/") + "/") not in loc.searchPaths:
                    loc.addSearchPath(picon_dir)      # neuer Ordner: ohne Neustart der GUI finden
            except Exception as e:  # pragma: no cover
                print("[StreamDock] Picon-Ordner:", e)
        print("[StreamDock] Picons in %(dir)s: %(new)d neu, %(kept)d vorhanden, %(removed)d entfernt, %(failed)d ohne Logo" % stats)
        if done:
            done(stats)

    def fail(err):
        _picons_busy[0] = False
        print("[StreamDock] Picons:", _msg(err))
        if done:
            done(None)

    threads.deferToThread(sdpicons.sync, sdpicons.make_fetcher(acc), picon_dir).addCallbacks(ok, fail)


def is_configured():
    src = cfg.source.value
    if src == "account":
        return bool(cfg.acc_token.value)
    if src == "xtream":
        return len(cfg.server.value) > 8 and bool(cfg.username.value)
    if src == "m3u":
        return len(cfg.m3u.value) > 8
    return os.path.exists("/etc/enigma2/streamdock-link.txt")


# ------------------------------------------------------------------ Senderliste der Box (einmal laden, dann im Speicher)

_box = {"box": None, "key": None, "waiting": None}


def _box_key():
    s = current_settings()
    return (s["source"], s["acc_server"], s["acc_token"], s["acc_source"], s["server"], s["username"], s["m3u"],
            s["stype"], s["adult"], sdbox.Box.catalog_mtime())


def with_box(ok, fail, refresh=False):
    """ok(box) im Hauptthread – lädt die Senderliste nur, wenn sie sich geändert hat (und nur einmal gleichzeitig)."""
    if _box["box"] is not None and _box["key"] == _box_key() and not refresh:
        ok(_box["box"])
        return
    if _box["waiting"] is not None and not refresh:
        _box["waiting"].append((ok, fail))
        return
    _box["waiting"] = [(ok, fail)]
    settings = current_settings()

    def work():
        box = sdbox.Box(settings)
        if refresh or box.stale():
            box.refresh_catalog()
        return box

    def done(box):
        _box["box"], _box["key"] = box, _box_key()
        waiting, _box["waiting"] = _box["waiting"] or [], None
        for cb, _ in waiting:
            cb(box)

    def failed(err):
        waiting, _box["waiting"] = _box["waiting"] or [], None
        for _, cb in waiting:
            cb(err)

    threads.deferToThread(work).addCallbacks(done, failed)


def add_switch_timer(session, box, c, p):
    """Umschalten: Zap-Timer kurz vor Beginn (übersteht Neustart und Standby). -> (ok, Text)"""
    begin = int(p["start"]) - sdbox.REMINDER_LEAD
    if begin <= time.time():
        return False, "„%s“ läuft schon – mit OK umschalten." % (p.get("title") or c.name)
    ref = box.ref(c)
    try:
        from RecordTimer import RecordTimerEntry
        from ServiceReference import ServiceReference
        timers = session.nav.RecordTimer
        for t in getattr(timers, "timer_list", []):
            try:
                if t.begin == begin and t.service_ref.ref.toString() == ref:
                    return True, "Umschalten ist schon eingestellt."
            except Exception:
                continue
        entry = RecordTimerEntry(ServiceReference(ref), begin, begin + 1, p.get("title") or c.name, c.name, None,
                                 justplay=True)
        if timers.record(entry):
            return False, "Überschneidet sich mit einem anderen Timer – im Timer-Menü prüfen."
    except Exception as e:
        return False, "Umschalten nicht möglich: %s" % e
    return True, "Umschalten eingestellt: %s %s – die Box wechselt 1 Minute vorher auf %s (auch aus dem Standby)." % (
        sdbox.day_label(p["start"]), sdbox.hhmm(p["start"]), c.name)


def add_hint_reminder(box, c, p):
    """Erinnerung: Hinweis 1 Minute vor Beginn mit der Frage, ob umgeschaltet werden soll. -> (ok, Text)"""
    if int(p["start"]) - sdbox.REMINDER_LEAD <= time.time():
        return False, "„%s“ läuft schon – mit OK umschalten." % (p.get("title") or c.name)
    try:
        new = sdbox.add_hint(box.ref(c), c.name, p.get("title") or "", p["start"], p.get("stop", 0))
    except Exception as e:
        return False, "Erinnerung nicht möglich: %s" % e
    if not new:
        return True, "Erinnerung ist schon gesetzt."
    return True, "Erinnerung gesetzt: „%s“ %s %s auf %s – kurz vorher kommt ein Hinweis zum Umschalten." % (
        p.get("title") or "", sdbox.day_label(p["start"]), sdbox.hhmm(p["start"]), c.name)


def remind_menu(session, box, c, p, report):
    """Erinnerung (Hinweis) oder Umschalten (automatisch) für eine kommende Sendung."""
    def chosen(r):
        if r:
            ok, text = add_hint_reminder(box, c, p) if r[1] == "hint" else add_switch_timer(session, box, c, p)
            report(text)

    session.openWithCallback(chosen, ChoiceBox, title="„%s“ · %s %s · %s" % (
        p.get("title") or "", sdbox.day_label(p["start"]), sdbox.hhmm(p["start"]), c.name), list=[
        ("Erinnerung – Hinweis 1 Minute vorher, mit Frage zum Umschalten", "hint"),
        ("Umschalten – die Box wechselt automatisch auf den Sender", "zap")])


_choosing = [0]


def _choose_group(session, box, title, report, done):
    """Favoriten-Gruppe wählen oder neu anlegen -> done(Gruppe)"""
    def chosen(res):
        if not res:
            return
        if res[1] is None:
            session.openWithCallback(lambda name: name and name.strip() and done(name.strip()), VirtualKeyBoard,
                                     title="Name der neuen Favoriten-Gruppe", text="")
        else:
            done(res[1])

    def groups(lst):
        _choosing[0] = 0
        session.openWithCallback(chosen, ChoiceBox, title=title, list=[(g, g) for g in lst] + [("Neue Gruppe …", None)])

    def failed(e):
        _choosing[0] = 0
        report("Fehler: " + _msg(e))

    if time.time() - _choosing[0] < 20:              # schon unterwegs: mehrmals GRÜN öffnete die Auswahl mehrfach übereinander
        return
    _choosing[0] = time.time()
    report("Lade Favoriten-Gruppen …")
    threads.deferToThread(box.favorite_groups).addCallbacks(groups, failed)


def add_to_favorites(session, box, chans, report, done=None):
    """Einen oder mehrere Sender zu einer Gruppe -> im Konto/auf der Box speichern -> Senderlisten neu erstellen."""
    if not isinstance(chans, (list, tuple)):
        chans = [chans]
    what = "„%s“" % chans[0].name if len(chans) == 1 else "%d Sender" % len(chans)

    def save(group):
        report("Füge %s zu „%s“ hinzu …" % (what, group))

        def ok(res):
            added, existed = res
            if not added:
                report("%s %s schon in „%s“." % (what, "ist" if len(chans) == 1 else "sind", group))
                return
            more = (" (%d waren schon drin)" % existed) if existed else ""
            report("%s in „%s“%s%s – Senderlisten werden synchronisiert." % (
                what if len(chans) == 1 else "%d Sender" % added, group, more,
                " · für alle Geräte" if box.account is not None else ""))
            run_update()
            if done:
                done(group)

        threads.deferToThread(box.add_favorites, chans, group).addCallbacks(ok, lambda e: report("Fehler: " + _msg(e)))

    _choose_group(session, box, "%s hinzufügen zu …" % what, report, save)


def open_programme(session, box, c, cb, past=False):
    """Programm eines Senders im StreamDock-Aussehen; past = gleich bei den vergangenen Sendungen."""
    session.openWithCallback(cb, StreamDockProgramme, box, c, past)


_archive_player = [None]


def archive_player():
    """Player der Box (Spulen, Pause, Infoleiste) für eine gespeicherte Sendung: geht ohne Rückfrage zu und danach läuft wieder, was vorher lief."""
    if _archive_player[0] is None:
        from Screens.InfoBar import MoviePlayer

        class StreamDockArchive(MoviePlayer):
            ENABLE_RESUME_SUPPORT = False

            def __init__(self, session, service, before=None):
                MoviePlayer.__init__(self, session, service)
                self.skinName = "MoviePlayer"
                self.lastservice = before
                self.fromMovieSelection = False             # OpenATV: kommt nicht aus der Filmliste

            def leavePlayer(self):
                self.is_closing = True
                self.cur_service = None                     # OpenPLi merkt sich sonst die Adresse samt Zugangsdaten als „letzten Film“
                self.close()

            def leavePlayerOnExit(self):
                if self.shown:                              # Infoleiste zu sehen: EXIT blendet sie aus, erst dann ist Schluss
                    self.hide()
                else:
                    self.leavePlayer()

            def leavePlayerConfirmed(self, answer):
                self.leavePlayer()

            def doEofInternal(self, playing):
                if playing and self.execing:
                    self.leavePlayer()

            # Filmliste und Senderwechsel der Box passen hier nicht
            def showMovies(self):
                pass

            def up(self):
                pass

            def down(self):
                pass

            def channelUp(self):
                pass

            def channelDown(self):
                pass

        _archive_player[0] = StreamDockArchive
    return _archive_player[0]


# ------------------------------------------------------------------ Darstellung

def _load_png(path):
    try:
        from Tools.LoadPixmap import LoadPixmap
        return LoadPixmap(path)
    except Exception as e:
        print("[StreamDock] Grafik %s: %s" % (path, e))
        return None


_PNG = {}


def png(name):
    """Grafik aus images/ (passend zur Auflösung), einmal geladen."""
    path = sdskin.img(name)
    if path not in _PNG:
        _PNG[path] = _load_png(path)
    return _PNG[path]


class ResultList(MenuList):
    """Liste mit eigenen Zeilen; jeder Eintrag trägt seine Daten an Position 0."""

    def __init__(self, height=sdskin.ROW_H):
        MenuList.__init__(self, [], enableWrapAround=True, content=eListboxPythonMultiContent)
        self.l.setFont(0, gFont("Regular", S(30)))
        self.l.setFont(1, gFont("Regular", S(27)))
        self.l.setFont(2, gFont("Regular", S(23)))
        self.l.setItemHeight(S(height))

    def data(self):
        cur = self.getCurrent()
        return cur[0] if cur else None


def _t(x, y, w, h, font, text, color=None, right=False, center=False):
    flags = (RT_HALIGN_RIGHT if right else (RT_HALIGN_CENTER if center else RT_HALIGN_LEFT)) | RT_VALIGN_CENTER
    return MultiContentEntryText(pos=(S(x), S(y)), size=(S(w), S(h)), font=font, text=text or "", color=color,
                                 color_sel=color if color in (sdskin.C_ACCENT, sdskin.C_WARN) else None, flags=flags)


def _pix(x, y, w, h, ptr):
    return MultiContentEntryPixmapAlphaBlend(pos=(S(x), S(y)), size=(S(w), S(h)), png=ptr)


def _bar(x, y, w, h, pct):
    return MultiContentEntryProgress(pos=(S(x), S(y)), size=(S(w), S(h)), percent=max(0, min(100, int(pct))),
                                     borderWidth=0, foreColor=sdskin.C_ACCENT, foreColorSelected=sdskin.C_WHITE)


def _pct(p, now=None):
    now = now or time.time()
    return 100.0 * (now - p["start"]) / max(1, p["stop"] - p["start"])


def _cur_next(progs, now=None):
    now = now or time.time()
    cur = next((p for p in progs if p["start"] <= now < p["stop"]), None)
    nxt = next((p for p in progs if p["start"] > now), None)
    return cur, nxt


def _mins(sec):
    m = int(max(0, sec) // 60)
    return "%d Min." % m if m < 60 else "%d Std. %02d Min." % (m // 60, m % 60)


def _now_next(progs):
    cur, nxt = _cur_next(progs)
    parts = []
    if cur:
        parts.append("jetzt: %s (bis %s)" % (cur["title"], sdbox.hhmm(cur["stop"])))
    if nxt:
        parts.append("%s %s" % (sdbox.hhmm(nxt["start"]), nxt["title"]))
    return " · ".join(parts)


_playing = [None]


def _is_playing(session, ref):
    """Läuft dieser Sender gerade? (Referenz bis einschließlich Adresse vergleichen)"""
    try:
        cur = session.nav.getCurrentlyPlayingServiceReference()
        return cur is not None and cur.toString().split(":")[:11] == ref.split(":")[:11]
    except Exception:
        return True


def _playing_name(session):
    try:
        svc = session.nav.getCurrentService()
        name = svc.info().getName() if svc is not None else ""
        return name.replace("\xc2\x86", "").replace("\xc2\x87", "")
    except Exception:
        return ""


class _ScreenBase(object):
    """Gemeinsames: Hintergrund, Status-Einblendung, Aktionen für Sender (umschalten, Favorit, Erinnerung)."""

    # Nach dem Schließen räumt Enigma2 den Bildschirm ganz leer – dann gilt dieser Wert. Antworten aus dem Hintergrund, die erst
    # danach kommen, müssen deshalb zuerst hier nachsehen.
    _closed = True

    def _setup_common(self):
        self._closed = False
        self.onClose.append(self._mark_closed)
        self.onLayoutFinish.append(self._static_layers)

    def _mark_closed(self):
        self._closed = True

    def _static_layers(self):
        self.set_png("bg", "bg.png")
        for name in ("status", "toast"):
            if name in self:
                self[name].hide()

    def set_png(self, name, image, ptr=None):
        if name not in self or self[name].instance is None:
            return
        ptr = ptr if ptr is not None else png(image)
        if ptr is not None:
            self[name].instance.setPixmap(ptr)
            self[name].show()

    def set_status(self, text):
        if self._closed or "status" not in self:
            return
        if text:
            self["status"].setText(text)
            self["status"].show()
        else:
            self["status"].hide()

    def report(self, text):
        self.toast(text)

    def toast(self, text, seconds=6):
        """Meldung als Einblendung über der Tastenzeile – verschwindet nach ein paar Sekunden von selbst."""
        if self._closed or "toast" not in self:
            return
        self.last_toast = text
        if not text:
            self["toast"].hide()
            return
        self["toast"].setText(text)
        self["toast"].show()
        t = getattr(self, "_toast_timer", None)
        if t is None:
            t = self._toast_timer = eTimer()
            try:
                t.callback.append(self._toast_off)
            except AttributeError:  # pragma: no cover
                self._toast_conn = t.timeout.connect(self._toast_off)
        t.start(seconds * 1000, True)

    def _toast_off(self):
        if not self._closed and "toast" in self:
            self["toast"].hide()

    def failed(self, err):
        self.set_status("")
        self.toast("Fehler: " + _msg(err))

    def zap(self, c):
        """1× OK = umschalten (Live-Bild oben), 2× OK auf denselben Sender = Vollbild."""
        ref = self.box.ref(c)
        if _playing[0] == ref and _is_playing(self.session, ref):
            self.close("watch")
            return
        self.session.nav.playService(eServiceReference(ref))
        _playing[0] = ref
        if "preview_label" in self:
            self["preview_label"].setText("Läuft: %s  ·  %s nochmal = Vollbild" % (c.name, getattr(self, "zap_key", "OK")))

    def remind(self, c, p):
        remind_menu(self.session, self.box, c, p, self.toast)

    def watchClosed(self, res=None):
        if res == "watch":
            self.close("watch")

    def set_logo(self, name, c, w, h, placeholder):
        """Senderlogo groß (Infofläche); bis es da ist, das Platzhalter-Symbol."""
        url = getattr(c, "logo", None) if c is not None else None
        token = (url, w, h)
        self[name].sd_token = token
        ptr = sdlogos.logos().pixmap(url, S(w), S(h), lambda p: self._logo_ready(name, token, p, placeholder)) if url else None
        self.set_png(name, placeholder, ptr)

    def _logo_ready(self, name, token, ptr, placeholder):
        if not self._closed and getattr(self[name], "sd_token", None) == token:
            self.set_png(name, placeholder, ptr)


SECTIONS = [k for k, _ in sdskin.RAIL]
LIST_ROWS = sdskin.LIST_H // sdskin.ROW_H
RAIL_OF = {"reminders": "bell", "all": "all", "search": "search", "live": "live", "guide": "guide", "lists": "lists"}


def _timer(cb):
    t = eTimer()
    try:
        t.callback.append(cb)
    except AttributeError:  # pragma: no cover
        t._conn = t.timeout.connect(cb)
    return t


class _LogoRows(object):
    """
    Logos in langen Listen nachladen, ohne die ganze Liste neu aufzubauen: nur Zeilen um die Auswahl bekommen Logos,
    fertige Logos und Änderungen ersetzen genau ihre Zeile (invalidateEntry) – kein „Nachladen“ der ganzen Liste.
    Unterklassen liefern lr_count(), lr_url(i) und lr_build(i).
    """
    LR_WINDOW = 12

    def init_logo_rows(self, widget="list"):
        self._lr_widget = widget
        self._lr_window = (0, -1)
        self._lr_pending = set()
        self._lr_asked = {}
        self._lr_timer = _timer(self._lr_flush)

    def lr_in_window(self, i):
        return self._lr_window[0] <= i <= self._lr_window[1]

    def lr_reset(self, idx):
        self._lr_window = (max(0, idx - self.LR_WINDOW), idx + self.LR_WINDOW)
        self._lr_pending = set()

    def lr_logo(self, url, w, h, i):
        ptr = None
        if url and self.lr_in_window(i):
            ptr = sdlogos.logos().pixmap(url, S(w), S(h), lambda p, u=url: p is not None and self._lr_ready(u))
        return ptr or png("logo_ph.png")

    def _lr_ready(self, url):
        self._lr_pending.add(url)
        if not self._lr_timer.isActive():
            self._lr_timer.start(150, True)

    def _lr_flush(self):
        if self._closed:
            return
        urls, self._lr_pending = self._lr_pending, set()
        lo, hi = self._lr_window
        self.lr_update([i for i in range(lo, min(hi + 1, self.lr_count())) if self.lr_url(i) in urls])

    def lr_over(self, shown):
        """[(Sender, Sendungen)] der sichtbaren Zeilen -> Sender, deren Sendung vorbei ist. Höchstens alle 5 Minuten derselbe:
        Manche Anbieter schicken nur altes Programm."""
        now = time.time()
        over = [c for c, progs in shown if progs and progs[0].get("stop", 0) <= now and now - self._lr_asked.get(c.stream_id, 0) > 300]
        self._lr_asked.update((c.stream_id, now) for c in over)
        return over

    def lr_moved(self, idx):
        lo, hi = self._lr_window
        if lo + 3 <= idx <= hi - 3 or self.lr_count() == 0:
            return
        new = (max(0, idx - self.LR_WINDOW), idx + self.LR_WINDOW)
        self._lr_window = new
        self.lr_update([i for i in range(new[0], min(new[1] + 1, self.lr_count())) if not lo <= i <= hi])

    def lr_update(self, indices, widget=None, build=None):
        lst = self[widget or self._lr_widget]
        entries = lst.list
        build = build or self.lr_build
        for i in indices:
            if 0 <= i < len(entries):
                entries[i] = build(i)
                try:
                    lst.l.invalidateEntry(i)
                except Exception:  # pragma: no cover
                    pass


class StreamDockMain(_ScreenBase, _LogoRows, Screen):
    """
    Startbildschirm im Stil des Jellyfin-Plugins: links die Seitenleiste (Suche, Live-TV, TV-Programm,
    Senderlisten, Erinnerungen, Einstellungen), oben der gewählte Sender mit Live-Bild, darunter die
    Favoriten-Gruppen als Reiter und die Senderliste.
    """

    def __init__(self, session, query=None):
        Screen.__init__(self, session)
        self.skin = sdskin.main_skin()
        self.skinName = "StreamDockMain"
        self.setTitle("StreamDock")
        self.box = None
        self.section = "live"
        self.focus = "list"
        self.rail_index = SECTIONS.index("live")
        self.tabs, self.tab = [], 0
        self.groups, self.group = [], None
        self.rows = []
        self.marking, self.marked = False, set()
        self.query = query or ""
        self.pending_query = query or None       # Suche beim Öffnen (z. B. aus dem Kontextmenü) – nur einmal
        self.search_data = ([], [])
        self.guide_data = ([], {})
        self.desc_cache = {}
        self._render_pending = False
        for name in ("brand", "account", "hero_title", "hero_sub", "hero_when", "hero_now", "hero_desc", "hero_next",
                     "preview_label", "tabs_more", "status", "toast", "key_red", "key_green", "key_yellow", "key_blue",
                     "key_hint"):
            self[name] = Label("")
        for name in ("bg", "hero_logo", "preview_frame", "tab_sel", "rail_shade", "rail_sel"):
            self[name] = Pixmap()
        self["hero_prog"] = ProgressBar()
        for i in range(sdskin.TAB_COUNT):
            self["tab%d" % i] = Label("")
        for i, (_k, title) in enumerate(sdskin.RAIL):
            self["rail%d" % i] = Label(title)
        self["list"] = ResultList()
        self["actions"] = ActionMap(["OkCancelActions", "ColorActions", "MenuActions", "DirectionActions",
                                     "VirtualKeyboardActions", "EPGSelectActions", "ChannelSelectBaseActions"], {
            "ok": self.keyOk, "cancel": self.keyCancel, "red": self.keyRed, "green": self.keyGreen,
            "yellow": self.keyYellow, "blue": self.keyBlue, "menu": self.keyMenu, "left": self.keyLeft,
            "right": self.keyRight, "up": self.keyUp, "down": self.keyDown, "showVirtualKeyboard": self.keyRed,
            "info": self.keyYellow, "nextBouquet": lambda: self.page(1), "prevBouquet": lambda: self.page(-1),
        }, -1)
        self._setup_common()
        self["list"].onSelectionChanged.append(self.selectionChanged)
        self.onLayoutFinish.append(self.start)
        self.desc_timer = _timer(self.load_desc)
        self.prefetch_timer = _timer(self.prefetch_neighbours)
        self.status_timer = _timer(self._pending_status_show)
        self.clock_timer = _timer(self.renew)
        self.clock_timer.start(60000, False)
        self._pending_status = ""
        self.init_logo_rows("list")

    # ------------------------------------------------------------ Start
    def start(self, *args):
        self.show_rail(False)
        self.update_account()
        self.refresh_sources()
        self.check_update_on_open()
        self["preview_label"].setText(("Läuft: %s" % _playing_name(self.session)) if _playing_name(self.session) else "")
        if _running[0]:
            self.set_status("Senderlisten werden gerade synchronisiert …")
            run_update(lambda ok, text: self._closed or self.start())
            return
        self.set_status("Lade Senderliste …")
        with_box(self.boxReady, self.boxFailed)

    def check_update_on_open(self):
        """Gleich beim Öffnen von StreamDock nach einer neuen Plugin-Version sehen und direkt fragen."""
        mode = cfg.plugin_update.value
        if mode == "off" or time.time() - _open_check[0] < 300:
            return
        _open_check[0] = time.time()
        plugin_update_check(mode, None, ask=self._ask_update)

    def _ask_update(self, acc, new, build, auto=False):
        if self._closed:
            return

        def yes(ok):
            if not ok:
                _declined[0] = new
            elif not self._closed:
                self.set_status("Installiere StreamDock Build %d …" % new)
                install_plugin_update(acc, new, screen=self)

        if auto:
            yes(True)
            return

        self.session.openWithCallback(
            yes, MessageBox,
            "Neue StreamDock-Version verfügbar (Build %d, installiert ist %d).\nJetzt installieren?" % (new, build),
            MessageBox.TYPE_YESNO)

    def update_account(self):
        show_account(self["account"])

    def refresh_sources(self):
        """Anbieter des Kontos neu holen (neue in der Verwaltung angelegt?) – höchstens stündlich."""
        if cfg.source.value != "account" or not cfg.acc_token.value or time.time() - _sources_checked[0] < 3600:
            return
        _sources_checked[0] = time.time()
        acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value)

        def ok(me):
            if set_sources(me.get("sources") or []):
                configfile.save()
                if not self._closed:
                    self.update_account()
                    if self.section == "lists":
                        self.show_lists()

        threads.deferToThread(acc.me).addCallbacks(ok, lambda e: None)

    def choose_source(self):
        """Anbieter wechseln: Senderlisten, Suche und Programm kommen dann von diesem Anbieter."""
        choices = [c for c in _source_choices() if c[0]]
        if len(choices) < 2:
            self.toast("In deinem Konto gibt es nur einen Anbieter." if choices else
                       "Mit StreamDock-Konto anmelden, dann stehen hier deine Anbieter.")
            return

        def chosen(r):
            if not r or r[1] == cfg.acc_source.value:
                return
            cfg.acc_source.value = r[1]
            cfg.acc_source.save()
            configfile.save()
            self.update_account()
            self.set_status("Wechsle zu „%s“ – synchronisiere Senderlisten …" % r[0].lstrip("✓ "))

            def done(ok, text):
                if self._closed:
                    return
                self.set_status("")
                self.toast(text)
                self.start()

            run_update(done)

        self.session.openWithCallback(chosen, ChoiceBox, title="Welcher Anbieter soll auf dieser Box laufen?",
                                      list=[(("✓ " if k == cfg.acc_source.value else "") + n, k) for k, n in choices])

    def boxReady(self, box):
        if self._closed:
            return
        self.box = box
        self.set_status("")
        if self.pending_query:
            q, self.pending_query = self.pending_query, None
            self.search(q)
        else:
            self.show_live(cfg.last_group.value or None, fresh=True)    # beim Öffnen: aktueller Stand vom Konto

    def boxFailed(self, err):
        if self._closed:
            return
        self.set_status("")
        self.section = "lists"
        self.rows = [{"t": "action", "a": "pair", "title": "Mit Handy anmelden (QR-Code)",
                      "hint": "QR-Code mit der StreamDock-App am Handy scannen – an der Box nichts eintippen"},
                     {"t": "action", "a": "setup", "title": "Einstellungen öffnen",
                      "hint": "Zugang eintragen bzw. am StreamDock-Server anmelden"}]
        self.set_tabs([])
        self["brand"].setText("STREAMDOCK")
        self.render()
        self.toast("Senderliste nicht verfügbar: %s" % _msg(err))

    # ------------------------------------------------------------ Darstellung
    def set_tabs(self, tabs, index=0):
        self.tabs, self.tab = list(tabs), max(0, min(index, len(tabs) - 1)) if tabs else 0
        self.draw_tabs()

    def draw_tabs(self):
        n = len(self.tabs)
        start = max(0, min(self.tab - 2, n - sdskin.TAB_COUNT)) if n > sdskin.TAB_COUNT else 0
        for i in range(sdskin.TAB_COUNT):
            k = start + i
            w = self["tab%d" % i]
            w.setText(self.tabs[k] if k < n else "")
            if w.instance is not None:
                w.instance.setForegroundColor(gRGB(sdskin.C_DARK if k == self.tab else sdskin.C_DIM))
        if n and self["tab_sel"].instance is not None:
            self["tab_sel"].instance.move(ePoint(S(sdskin.TAB_X0 + (self.tab - start) * sdskin.TAB_STEP), S(sdskin.TAB_Y)))
            self["tab_sel"].show()
        else:
            self["tab_sel"].hide()
        more = ""
        if n > sdskin.TAB_COUNT:
            more = "%s %d / %d %s" % ("◀" if start > 0 else " ", self.tab + 1, n, "▶" if start + sdskin.TAB_COUNT < n else " ")
        self["tabs_more"].setText(more)

    def render(self, keep=False):
        idx = self["list"].getSelectionIndex() if keep else 0
        self.lr_reset(idx)
        out = [self.lr_build(i) for i in range(len(self.rows))]
        self["list"].setList(out)
        if out:
            self["list"].moveToIndex(min(idx, len(out) - 1))
        self.update_keys()
        self.selectionChanged()

    def lr_count(self):
        return len(self.rows)

    def lr_url(self, i):
        c = self.rows[i].get("c") if i < len(self.rows) else None
        return getattr(c, "logo", None)

    def lr_build(self, i):
        d = self.rows[i]
        mark = (i in self.marked) if self.marking and d["t"] in ("ch", "prog") else None
        self._lr_index = i
        return self.row(d, mark, time.time(), self.lr_in_window(i))

    def logo_ptr(self, c, w, h, want=True):
        url = getattr(c, "logo", None)
        ptr = None
        if url and want:
            ptr = sdlogos.logos().pixmap(url, S(w), S(h), lambda p, u=url: p is not None and self._lr_ready(u))
        return ptr or png("logo_ph.png")

    def row(self, d, mark, now, near):
        t = d["t"]
        ind, out = 0, [d]
        if mark is not None:
            ptr = png("check_on.png" if mark else "check_off.png")
            if ptr is not None:
                out.append(_pix(14, 14, 36, 36, ptr))
            ind = 52
        if t == "action":
            out += [_t(24, 4, 1680, 36, 0, d["title"], sdskin.C_ACCENT), _t(24, 38, 1680, 24, 2, d.get("hint", ""), sdskin.C_DIM)]
            return out
        if t == "info":
            return out + [_t(24, 0, 1680, sdskin.ROW_H, 1, d["title"], sdskin.C_DIM)]
        if t == "head":
            return out + [_t(24, 0, 1680, sdskin.ROW_H, 1, d["title"], sdskin.C_ACCENT)]
        if t == "rem":
            r = d["r"]
            when = "%s %s" % (sdbox.day_label(r["start"]), sdbox.hhmm(r["start"]))
            icon = png("icon_zap_s.png" if r.get("zap") else "icon_bell_s.png")
            if icon is not None:
                out.append(_pix(24, 18, 28, 28, icon))
            return out + [_t(70, 0, 260, sdskin.ROW_H, 1, when, sdskin.C_ACCENT),
                          _t(340, 4, 900, 36, 0, r.get("title") or ""),
                          _t(340, 38, 900, 24, 2, r.get("channel") or "", sdskin.C_DIM),
                          _t(1260, 0, 460, sdskin.ROW_H, 2, "Umschalten" if r.get("zap") else "Erinnerung", sdskin.C_DIM, right=True)]
        c = d["c"]
        x = 16 + ind
        if d.get("num"):
            out.append(_t(x, 0, 54, sdskin.ROW_H, 2, str(d["num"]), sdskin.C_DIMMER, right=True))
        out.append(_pix(x + 66, 5, 96, 54, self.logo_ptr(c, 96, 54, near)))
        if t == "prog":
            p = d["p"]
            running = p["start"] <= now < p["stop"]
            when = ("läuft · bis %s" % sdbox.hhmm(p["stop"])) if running else "%s %s" % (sdbox.day_label(p["start"], now), sdbox.hhmm(p["start"]))
            return out + [_t(x + 180, 4, 1060 - ind, 36, 0, p.get("title") or "?"),
                          _t(x + 180, 38, 1060 - ind, 24, 2, c.name, sdskin.C_DIM),
                          _t(1260, 0, 460, sdskin.ROW_H, 1, when, sdskin.C_ACCENT if running else None, right=True)]
        # Sender: Name links, laufende (oder gewählte) Sendung rechts mit Fortschritt
        if d.get("favs"):
            star = png("icon_star.png")
            if star is not None:
                out.append(_pix(738, 17, 30, 30, star))
        out.append(_t(x + 180, 0, (520 if d.get("favs") else 560) - ind, sdskin.ROW_H, 0, c.name))
        progs = d.get("progs") or []
        slot = d.get("slot")
        if slot is not None:
            p = slot
            nxt = None
        else:
            p, nxt = _cur_next(progs, now)
        if p:
            running = p["start"] <= now < p["stop"]
            out.append(_t(780, 4, 940, 34, 1, p.get("title") or ""))
            if running:
                out.append(_bar(780, 46, 150, 6, _pct(p, now)))
                tail = "bis %s" % sdbox.hhmm(p["stop"]) + (("  ·  danach %s %s" % (sdbox.hhmm(nxt["start"]), nxt["title"])) if nxt else "")
                out.append(_t(946, 36, 774, 26, 2, tail, sdskin.C_DIM))
            else:
                out.append(_t(780, 36, 940, 26, 2, "%s – %s" % (sdbox.hhmm(p["start"]), sdbox.hhmm(p["stop"])), sdskin.C_DIM))
        elif c.category_name:
            out.append(_t(780, 0, 940, sdskin.ROW_H, 2, c.category_name, sdskin.C_DIMMER))
        return out

    def update_keys(self):
        sec, n = self.section, len(self.marked)
        cnt = (" (%d)" % n) if self.marking and n else ""
        green = {"live": "Entfernen" + cnt, "reminders": "Löschen"}.get(sec, "Favorit +" + cnt)
        if sec == "lists":
            green = ""
        self["key_red"].setText("Suchen")
        self["key_green"].setText(green)
        self["key_yellow"].setText("Programm" if sec not in ("lists", "reminders") else "")
        self["key_blue"].setText("Erinnern" if sec not in ("lists", "reminders") else "")
        if self.focus == "rail":
            hint = "▲▼ Bereich · OK öffnen · ◀ zurück"
        elif self.marking:
            hint = "OK markieren · EXIT fertig"
        elif sec == "live":
            hint = "OK Umschalten · ◀▶ Gruppe · CH± Seite"
        elif sec == "guide":
            hint = "◀▶ Zeit · CH± Seite · OK Umschalten"
        elif sec == "search":
            hint = "◀▶ Sender / Sendungen · CH± Seite"
        else:
            hint = "OK auswählen · ◀ Seitenleiste"
        self.base_hint = hint
        self.update_pos()

    def update_pos(self):
        """Position in langen Listen vor dem Tastenhinweis: „37/230 · …“"""
        hint = getattr(self, "base_hint", "")
        n = len(self.rows)
        if self.focus != "rail" and n > LIST_ROWS:
            hint = "%d/%d  ·  %s" % (self["list"].getSelectionIndex() + 1, n, hint)
        self["key_hint"].setText(hint)

    # ------------------------------------------------------------ Infofläche oben
    def selectionChanged(self):
        if self._closed:
            return
        d = self["list"].data()
        self.desc_timer.stop()
        self.hero(d)
        self.update_pos()
        self.lr_moved(self["list"].getSelectionIndex())
        if d and d.get("c") is not None and d["t"] == "ch":
            self.desc_timer.start(450, True)

    def hero(self, d):
        now = time.time()
        for name in ("hero_title", "hero_sub", "hero_when", "hero_now", "hero_desc", "hero_next"):
            self[name].setText("")
        self["hero_prog"].hide()
        if not d:
            self.set_logo("hero_logo", None, 220, 124, "logo_ph_big.png")
            return
        t = d["t"]
        if t in ("action", "info", "head"):
            tile, heading = {"lists": ("hero_lists.png", "Senderlisten"), "reminders": ("hero_bell.png", "Erinnerungen"),
                             "search": ("hero_search.png", "Suche")}.get(self.section, ("hero_lists.png", "StreamDock"))
            self.set_logo("hero_logo", None, 220, 124, tile)
            self["hero_title"].setText(heading)
            self["hero_sub"].setText(d.get("hint", "") if t == "action" else "")
            self["hero_now"].setText(d.get("title", ""))
            self["hero_desc"].setText(d.get("desc", ""))
            return
        if t == "rem":
            r = d["r"]
            self.set_logo("hero_logo", None, 220, 124, "hero_zap.png" if r.get("zap") else "hero_bell.png")
            self["hero_title"].setText(r.get("channel") or "")
            self["hero_sub"].setText("Umschalten (Timer der Box)" if r.get("zap") else "Erinnerung mit Hinweis kurz vorher")
            self["hero_when"].setText("%s %s" % (sdbox.day_label(r["start"]).upper(), sdbox.hhmm(r["start"])))
            self["hero_now"].setText(r.get("title") or "")
            self["hero_desc"].setText("GRÜN = löschen")
            return
        c = d["c"]
        self.set_logo("hero_logo", c, 220, 124, "logo_ph_big.png")
        self["hero_title"].setText(c.name)
        sub = [c.category_name or ""]
        if self.section == "live" and self.group:
            sub.append("Favoriten: %s" % self.group)

        self["hero_sub"].setText("  ·  ".join(x for x in sub if x))
        if t == "prog" or d.get("slot"):
            p = d.get("p") or d.get("slot")
            nxt = None
        else:
            p, nxt = _cur_next(d.get("progs") or [], now)
        if not p:
            self["hero_now"].setText("Kein Programm verfügbar")
            return
        running = p["start"] <= now < p["stop"]
        if running:
            self["hero_when"].setText("JETZT  ·  %s – %s  ·  noch %s" % (sdbox.hhmm(p["start"]), sdbox.hhmm(p["stop"]), _mins(p["stop"] - now)))
            self["hero_prog"].setValue(int(_pct(p, now)))
            self["hero_prog"].show()
        else:
            self["hero_when"].setText("%s  ·  %s – %s  ·  %s" % (sdbox.day_label(p["start"], now).upper(), sdbox.hhmm(p["start"]),
                                                                   sdbox.hhmm(p["stop"]), _mins(p["stop"] - p["start"])))
        self["hero_now"].setText(p.get("title") or "")
        desc = p.get("desc") or self.desc_cache.get((c.stream_id, p["start"]), "")
        self["hero_desc"].setText(desc)
        if nxt:
            self["hero_next"].setText("Danach  %s  %s" % (sdbox.hhmm(nxt["start"]), nxt["title"]))

    def load_desc(self):
        """Beschreibung der laufenden Sendung nachladen (Jetzt/Danach kommt ohne Beschreibung)."""
        d = self["list"].data()
        if not d or d.get("c") is None or self.box is None:
            return
        c = d["c"]
        if any(k[0] == c.stream_id for k in self.desc_cache):
            return

        def ok(progs):
            if self._closed:
                return
            for p in progs or []:
                if p.get("desc"):
                    self.desc_cache[(c.stream_id, p["start"])] = p["desc"]
            self.desc_cache.setdefault((c.stream_id, 0), "")
            if self["list"].data() is d:
                self.hero(d)

        threads.deferToThread(self.box.programmes, c).addCallbacks(ok, lambda e: None)

    # ------------------------------------------------------------ Bereiche
    def show_rail(self, show):
        self.focus = "rail" if show else "list"
        for i in range(len(sdskin.RAIL)):
            (self["rail%d" % i].show if show else self["rail%d" % i].hide)()
        if show:
            self.set_png("rail_shade", "rail_overlay.png")
        else:
            self["rail_shade"].hide()
        self.move_rail_sel(self.rail_index if show else SECTIONS.index(RAIL_OF.get(self.section, "live")))
        self.update_keys()

    def move_rail_sel(self, i):
        if self["rail_sel"].instance is not None:
            self["rail_sel"].instance.move(ePoint(S(sdskin.RAIL_X - 14), S(sdskin.RAIL_Y0 + i * sdskin.RAIL_STEP - 14)))
        for k in range(len(sdskin.RAIL)):
            w = self["rail%d" % k]
            if w.instance is not None:
                w.instance.setForegroundColor(gRGB(sdskin.C_WHITE if k == i else sdskin.C_DIM))

    def open_section(self, key):
        self.show_rail(False)
        if self.box is None and key not in ("settings",):
            return
        if key == "search":
            self.keyRed()
        elif key == "live":
            self.show_live(self.group)
        elif key == "all":
            self.open_browse()
        elif key == "guide":
            self.show_guide(self.group)
        elif key == "lists":
            self.show_lists()
        elif key == "bell":
            self.show_reminders()
        elif key == "settings":
            self.openSetup()

    def _begin(self, section, brand):
        """Bereich wechseln. -> Nummer dieser Anfrage: Kommt eine Antwort erst, wenn schon etwas anderes offen ist,
        wird sie verworfen (sonst stünden z. B. Programm-Zeilen unter „Live-TV“)."""
        self._req = getattr(self, "_req", 0) + 1
        if section not in (self.section, "live"):
            # Reiter des vorigen Bereichs weg, solange der neue noch lädt: Mit ▶ stand man sonst auf einem, den es hier
            # nicht gibt – und die Box startete neu
            self.set_tabs([])
        self.section = section
        self.marking, self.marked = False, set()
        self["brand"].setText(brand)
        self.move_rail_sel(SECTIONS.index(RAIL_OF.get(section, "live")))
        self.status_timer.stop()
        self.set_status("")
        return self._req

    def _late(self, req):
        return self._closed or req != self._req

    def _failed_for(self, req):
        return lambda err: self._late(req) or self.failed(err)

    def show_live(self, group, note=None, fresh=False):
        """Favoriten-Gruppe mit Jetzt & Danach (Start-Ansicht).
        Schon geladene Gruppen erscheinen sofort (ohne Ladeanzeige, ohne Server-Abfrage); Jetzt/Danach, das noch
        fehlt, kommt im Hintergrund nach und ersetzt nur die betroffenen Zeilen."""
        box = self.box
        req = self._begin("live", "STREAMDOCK  ·  LIVE-TV")
        t0 = time.time()
        hit = None if fresh else box.cached_group(group)
        if hit is not None:
            self._live_rows(hit, note, req)
            sdbox.perf("Live %s: aus dem Speicher, %d Zeilen in %d ms" % (self.group, len(self.rows), (time.time() - t0) * 1000))
            if not box.favorites_fresh():
                # angezeigt ist sofort – Favoriten im Hintergrund auffrischen, Liste nur bei Änderungen ersetzen
                def refreshed(changed):
                    if changed and not self._late(req):
                        again = box.cached_group(self.group)
                        if again is not None:
                            self._live_rows(again, None, req, keep=True)
                        else:
                            self.show_live(self.group)
                threads.deferToThread(box.refresh_favorites).addCallbacks(refreshed, lambda e: None)
            return
        self._pending_status = "Lade Favoriten …"
        self.status_timer.start(400, True)           # Ladeanzeige nur, wenn es wirklich dauert

        def ok(res):
            if self._late(req):
                return                      # inzwischen andere Gruppe oder anderer Bereich gewählt
            self.status_timer.stop()
            self.set_status("")
            t1 = time.time()
            self._live_rows(res, note, req)
            sdbox.perf("Live %s: geladen in %d ms, %d Zeilen gezeichnet in %d ms" % (
                self.group, (t1 - t0) * 1000, len(self.rows), (time.time() - t1) * 1000))

        def fail(err):
            if not self._late(req):
                self.status_timer.stop()
                self.failed(err)

        threads.deferToThread(box.load_group, group, fresh).addCallbacks(ok, fail)

    def _pending_status_show(self):
        if self._pending_status and not self._closed:
            self.set_status(self._pending_status)

    def _live_rows(self, res, note, req, keep=False):
        box = self.box
        self.groups, self.group, entries = res
        if cfg.last_group.value != self.group:
            cfg.last_group.value = self.group
            cfg.last_group.save()
        self["brand"].setText("STREAMDOCK  ·  LIVE-TV  ·  %s" % self.group.upper())
        self.set_tabs(self.groups, self.groups.index(self.group) if self.group in self.groups else 0)
        chans = [c for _, c in entries][:300]
        nn, missing = box.nownext_cached(chans)
        self.rows = [{"t": "ch", "c": c, "fav": f, "num": i + 1, "progs": nn.get(c.stream_id) or []}
                     for i, (f, c) in enumerate(entries)]
        if not self.rows:
            self.rows = [{"t": "info", "title": "Diese Gruppe ist leer – Sender suchen (ROT) und mit GRÜN hinzufügen.",
                          "desc": "Oder in der App bzw. in der Verwaltung Favoriten anlegen."}]
        self.render(keep=keep)
        if note:
            self.toast(note)
        self.prefetch_timer.start(1500, True)     # Nachbar-Gruppen vorbereiten, damit ◀▶ gleich sitzt
        if missing:
            self._fetch_progs(missing, req)

    def renew(self):
        """Jede Minute: Fortschritt neu zeichnen, abgelaufene Sendungen nachladen – auch wenn die Liste lange offen bleibt."""
        if self._closed or self.box is None or self.section != "live":
            return
        lo, hi = self._lr_window
        self.lr_update(range(lo, min(hi + 1, len(self.rows))))
        self.hero(self["list"].data())
        over = self.lr_over([(d["c"], d.get("progs")) for d in self.rows[lo:hi + 1] if d.get("t") == "ch"])
        if over:
            self._fetch_progs(over, self._req)

    def _fetch_progs(self, chans, req):
        """Jetzt/Danach im Hintergrund holen und nur die betroffenen Zeilen ersetzen."""
        def got(more):
            if self._late(req):
                return
            changed = []
            for i, d in enumerate(self.rows):
                if d.get("t") == "ch":
                    p = more.get(d["c"].stream_id)
                    if p and p != d["progs"]:
                        d["progs"] = p
                        changed.append(i)
            if changed:
                self.lr_update(changed)
                if self["list"].getSelectionIndex() in changed:
                    self.hero(self["list"].data())

        threads.deferToThread(self.box.nownext, chans).addCallbacks(got, lambda e: None)

    def prefetch_neighbours(self):
        if self._closed or self.section != "live" or self.box is None or len(self.groups) < 2:
            return
        i = self.groups.index(self.group) if self.group in self.groups else 0
        near = [self.groups[(i + 1) % len(self.groups)], self.groups[(i - 1) % len(self.groups)]]

        def logos(_res):
            # Logos der ersten Zeilen schon dekodieren – sonst erscheinen sie nach dem Wechsel erst nach und nach
            if self._closed:
                return
            for g in near:
                for _f, c in (self.box.group_entries(g) if self.box.cached_group(g) else [])[:self.LR_WINDOW + 4]:
                    if getattr(c, "logo", None):
                        sdlogos.logos().pixmap(c.logo, S(96), S(54))

        threads.deferToThread(self.box.prefetch_groups, near).addCallbacks(logos, lambda e: None)

    def show_guide(self, group):
        """TV-Programm: was läuft jetzt, danach, um 20:15 und um 22:00 – für eine Favoriten-Gruppe."""
        box = self.box
        req = self._begin("guide", "STREAMDOCK  ·  TV-PROGRAMM")
        self.set_status("Lade Programm …")

        def work():
            groups = box.favorite_groups()
            g = group if group in groups else (groups[0] if groups else "Favoriten")
            chans = box.group_channels(g)
            try:
                progs = box.programmes_many(chans[:150])
            except Exception:
                progs = {}
            return groups, g, chans, progs

        def ok(res):
            if self._late(req):
                return
            self.set_status("")
            self.groups, self.group, chans, progs = res
            self.guide_data = (chans, progs)
            self["brand"].setText("STREAMDOCK  ·  TV-PROGRAMM  ·  %s" % self.group.upper())
            self.set_tabs([label for label, _ in self.guide_slots()], 0)
            self.fill_guide()

        threads.deferToThread(work).addCallbacks(ok, self._failed_for(req))

    def open_browse(self):
        """Alle Sender: Kategorien und Sender nebeneinander, markieren, gesammelt zu Favoriten."""
        def back(res=None):
            if self._closed:
                return
            if res == "watch":
                self.close("watch")
            elif self.section == "live":
                self.show_live(self.group)          # neue Favoriten gleich sehen
        self.session.openWithCallback(back, StreamDockBrowse, self.box)

    def guide_slots(self):
        now = time.time()
        lt = time.localtime(now)
        out = [("Jetzt", now), ("Danach", None)]
        for hh, mm in ((20, 15), (22, 0)):
            t = time.mktime((lt.tm_year, lt.tm_mon, lt.tm_mday, hh, mm, 0, 0, 0, -1))
            if t < now:
                t += 86400
            out.append(("%s %s" % ("Heute" if sdbox.day_label(t, now) == "Heute" else "Morgen", sdbox.hhmm(t)), t + 60))
        return out

    def fill_guide(self):
        chans, progs = self.guide_data
        label, t = self.guide_slots()[self.tab]
        rows = []
        for i, c in enumerate(chans):
            lst = progs.get(c.stream_id) or []
            if t is None:
                _cur, p = _cur_next(lst)
            else:
                p = next((x for x in lst if x["start"] <= t < x["stop"]), None)
            rows.append({"t": "ch", "c": c, "num": i + 1, "progs": lst, "slot": p})
        if not rows:
            rows = [{"t": "info", "title": "Keine Sender in dieser Gruppe."}]
        self.rows = rows
        self.render()

    def search(self, q):
        self.query = q
        box = self.box
        req = self._begin("search", "STREAMDOCK  ·  SUCHE  ·  „%s“" % q)
        self.set_status("Suche „%s“ …" % q)

        def work():
            chans = box.search_channels(q, 200)
            progs, perr = [], None
            try:
                progs = box.search_programmes(q)
            except Exception as e:
                perr = str(e)
            try:
                nn = box.nownext(chans[:60])
            except Exception:
                nn = {}
            return chans, progs, perr, nn

        def ok(res):
            if self._late(req):
                return
            self.set_status("")
            chans, progs, perr, nn = res
            self.search_data = ([{"t": "ch", "c": c, "progs": nn.get(c.stream_id) or []} for c in chans],
                                [{"t": "prog", "c": c, "p": p} for p, c in progs])
            tab = 0 if chans or not progs else 1
            self.set_tabs(["Sender (%d)" % len(chans), "Sendungen (%d)" % len(progs)], tab)
            self.fill_search()
            if box.account is None:
                self.toast("Sendungssuche gibt es mit StreamDock-Konto")
            elif perr:
                self.toast("Sendungssuche: " + perr)

        threads.deferToThread(work).addCallbacks(ok, self._failed_for(req))

    def fill_search(self):
        rows = list(self.search_data[min(self.tab, 1)])
        if not rows:
            rows = [{"t": "info", "title": "Keine Treffer – ROT für eine neue Suche."}]
        self.rows = rows
        self.render()

    def show_lists(self):
        self._begin("lists", "STREAMDOCK  ·  SENDERLISTEN")
        self.set_tabs([])
        sel = sdupdate.load_selection()
        n = dict((k, len(v)) for k, v in sel.items())
        self.rows = []
        if cfg.source.value == "account" and cfg.acc_token.value:
            nsrc = len([c for c in _source_choices() if c[0]])
            self.rows.append({"t": "action", "a": "source", "title": "Anbieter: %s" % (source_name() or "–"),
                              "hint": ("OK = wechseln · %d Anbieter in deinem Konto" % nsrc) if nsrc > 1 else "einziger Anbieter in deinem Konto",
                              "desc": "Von diesem Anbieter kommen Senderlisten, Suche, Programm und Picons auf dieser Box. "
                                      "Die Apps können mehrere gleichzeitig nutzen – die Box nimmt einen."})
        self.rows += [
            {"t": "action", "a": "mode", "title": "Senderlisten aus: %s" % dict(LISTS_MODES).get(cfg.lists_mode.value, "?"),
             "hint": "OK = ändern · was die Box als Senderlisten bekommt",
             "desc": "Deine Favoriten-Gruppen, die gewählten Kategorien (Sender, Filme, Serien) oder beides – "
                     "die Box hält sie automatisch synchron."},
            {"t": "action", "a": "sel_LIVE", "title": "Ganze IPTV-Liste – Kategorien wählen",
             "hint": "%d gewählt · jede Kategorie wird eine eigene Senderliste" % n.get("LIVE", 0),
             "desc": "Wähle Kategorien deines Anbieters, die als eigene Senderlisten in der normalen Senderliste der Box erscheinen."},
            {"t": "action", "a": "sel_MOVIE", "title": "Filme – Kategorien wählen", "hint": "%d gewählt" % n.get("MOVIE", 0),
             "desc": "Filme erscheinen als Senderlisten; die eingestellte Sprache kommt zuerst."},
            {"t": "action", "a": "sel_SERIES", "title": "Serien – Kategorien wählen", "hint": "%d gewählt" % n.get("SERIES", 0),
             "desc": "Jede Serie mit allen Folgen; wie viele Serien je Kategorie, steht in den Einstellungen."},
            {"t": "action", "a": "cats", "title": "Alle Sender des Anbieters ansehen …",
             "hint": "Kategorien → Sender → Vorschau → zu Favoriten",
             "desc": "Kategorie wählen, Sender ansehen (Vorschau oben), mit GRÜN zu einer Favoriten-Gruppe oder neuen Gruppe."},
            {"t": "action", "a": "update", "title": "Senderlisten jetzt synchronisieren", "hint": cfg.laststatus.value,
             "desc": "Holt Favoriten und Senderliste neu und schreibt das Programm ins EPG der Box."},
        ]
        self.render()

    def show_reminders(self):
        self._begin("reminders", "STREAMDOCK  ·  ERINNERUNGEN")
        self.set_tabs([])
        items = [dict(r) for r in sdbox.load_reminders()]
        for t in self.zap_timers():
            items.append({"start": t.begin + sdbox.REMINDER_LEAD, "title": t.name, "channel": t.description, "zap": True, "timer": t})
        items.sort(key=lambda r: r["start"])
        self.rows = [{"t": "rem", "r": r} for r in items] or [
            {"t": "info", "title": "Keine Erinnerungen – bei einer Sendung BLAU drücken.",
             "desc": "Erinnerung: kurz vorher kommt ein Hinweis. Umschalten: die Box wechselt automatisch auf den Sender."}]
        self.render()

    def zap_timers(self):
        try:
            return [t for t in self.session.nav.RecordTimer.timer_list
                    if getattr(t, "justplay", False) and "%3a//" in t.service_ref.ref.toString() and t.begin > time.time()]
        except Exception:
            return []

    # ------------------------------------------------------------ Tasten
    def keyUp(self):
        if self.focus == "rail":
            self.rail_index = (self.rail_index - 1) % len(SECTIONS)
            self.move_rail_sel(self.rail_index)
        else:
            self["list"].up()

    def keyDown(self):
        if self.focus == "rail":
            self.rail_index = (self.rail_index + 1) % len(SECTIONS)
            self.move_rail_sel(self.rail_index)
        else:
            self["list"].down()

    def keyLeft(self):
        if self.focus == "rail":
            self.show_rail(False)
        elif self.tabs and self.tab > 0:
            self.step_tab(-1)
        else:
            self.rail_index = SECTIONS.index(RAIL_OF.get(self.section, "live"))
            self.show_rail(True)

    def keyRight(self):
        if self.focus == "rail":
            self.open_section(SECTIONS[self.rail_index])
        elif self.tabs:
            self.step_tab(1)

    def page(self, step):
        """CH+ / CH− = eine Seite weiter / zurück (lange Listen, Suche)."""
        if self.focus == "rail":
            return
        (self["list"].pageDown if step > 0 else self["list"].pageUp)()

    def step_tab(self, step):
        if self.focus == "rail" or self.marking or not self.tabs:
            return
        new = self.tab + step
        if self.section == "live":
            if self.groups:
                # Reiter sofort weiterstellen – mehrmals ◀/▶ schnell hintereinander springt richtig weiter
                self.tab = new % len(self.groups)
                self.draw_tabs()
                self.show_live(self.groups[self.tab])
            return
        if self.section == "guide" and step and abs(step) == 1 and (new < 0 or new >= len(self.tabs)):
            return
        if not 0 <= new < len(self.tabs):
            return
        self.tab = new
        self.draw_tabs()
        if self.section == "guide":
            self.fill_guide()
        elif self.section == "search":
            self.fill_search()

    def keyOk(self):
        if self.focus == "rail":
            self.open_section(SECTIONS[self.rail_index])
            return
        d = self["list"].data()
        if not d:
            return
        t = d["t"]
        if self.marking and t in ("ch", "prog"):
            i = self["list"].getSelectionIndex()
            (self.marked.discard if i in self.marked else self.marked.add)(i)
            self.render(keep=True)
            if i + 1 < len(self.rows):
                self["list"].moveToIndex(i + 1)
            return
        if t == "action":
            self.action(d["a"])
        elif t == "ch":
            slot = d.get("slot")
            if slot and slot["start"] > time.time() + 30:
                self.remind(d["c"], slot)
            else:
                self.zap(d["c"])
        elif t == "prog":
            if d["p"]["start"] > time.time() + 30:
                self.remind(d["c"], d["p"])
            else:
                self.zap(d["c"])
        elif t == "rem":
            self.keyGreen()

    def action(self, a):
        if a == "setup":
            self.openSetup()
        elif a == "pair":
            self.openPair()
        elif a.startswith("sel_"):
            self.session.openWithCallback(lambda *r: self._closed or self.show_lists(), StreamDockCategories, a[4:])
        elif a == "cats":
            self.open_browse()
        elif a == "mode":
            self.choose_mode()
        elif a == "source":
            self.choose_source()
        elif a == "update":
            self.set_status("Senderlisten werden synchronisiert …")
            run_update(self._updated)

    def choose_mode(self):
        def chosen(r):
            if not r or r[1] == cfg.lists_mode.value:
                return
            cfg.lists_mode.value = r[1]
            cfg.lists_mode.save()
            configfile.save()
            self.show_lists()
            self["list"].moveToIndex(0)
            self.action("update")

        self.session.openWithCallback(chosen, ChoiceBox, title="Welche Senderlisten soll die Box bekommen?",
                                      list=[(("✓ " if k == cfg.lists_mode.value else "") + n, k) for k, n in LISTS_MODES])

    def _updated(self, ok, text):
        if self._closed:
            return
        self.set_status("")
        self.toast(text)
        if ok:
            with_box(lambda box: (setattr(self, "box", box), self.section == "lists" and self.show_lists()), self.failed)

    def keyCancel(self):
        if self.focus == "rail":
            self.show_rail(False)
        elif self.marking:
            self.marking, self.marked = False, set()
            self.render(keep=True)
            self.toast("Markieren beendet")
        elif self.section != "live" and self.box is not None:
            self.show_live(self.group)
        else:
            self.close()

    def keyRed(self):
        if self.box is not None:
            self.session.openWithCallback(self._searched, VirtualKeyBoard, title="Sender oder Sendung suchen", text=self.query)

    def _searched(self, text):
        if text and text.strip():
            self.search(text.strip())

    def targets(self):
        if self.marking and self.marked:
            return [self.rows[i] for i in sorted(self.marked) if i < len(self.rows)]
        d = self["list"].data()
        return [d] if d and d.get("c") is not None else []

    def keyGreen(self):
        if self.focus == "rail":
            return
        if self.section == "reminders":
            self.delete_reminder()
        elif self.section == "live":
            self.removeFavorites()
        elif self.section != "lists":
            self.addFavorites()

    def addFavorites(self):
        chans = []
        for d in self.targets():
            if d["c"] not in chans:
                chans.append(d["c"])
        if chans:
            add_to_favorites(self.session, self.box, chans, self.toast, self._added)

    def _added(self, group):
        if self._closed:
            return
        self.marking, self.marked = False, set()
        if self.section == "live" and group == self.group:
            self.show_live(group, getattr(self, "last_toast", None))
        else:
            self.render(keep=True)

    def removeFavorites(self):
        favs = [d["fav"] for d in self.targets() if d.get("fav") is not None]
        if not favs:
            return
        what = "„%s“" % favs[0].label if len(favs) == 1 else "%d Sender" % len(favs)
        group = self.group

        def yes(ok):
            if not ok:
                return

            def done(n):
                run_update()
                if not self._closed:
                    self.show_live(group, "%d aus „%s“ entfernt – Senderlisten werden synchronisiert" % (n, group))

            threads.deferToThread(self.box.remove_favorites, group, favs).addCallbacks(done, self.failed)

        self.session.openWithCallback(yes, MessageBox, "%s aus „%s“ entfernen?%s" % (
            what, group, "\n(Gilt für alle Geräte des Kontos.)" if self.box.account is not None else ""), MessageBox.TYPE_YESNO)

    def delete_reminder(self):
        d = self["list"].data()
        if not d or d["t"] != "rem":
            return
        r = d["r"]

        def yes(ok):
            if not ok:
                return
            if r.get("timer") is not None:
                try:
                    self.session.nav.RecordTimer.removeEntry(r["timer"])
                except Exception as e:
                    self.toast("Löschen nicht möglich: %s" % e)
            else:
                try:
                    sdbox.remove_hint(r)
                except Exception as e:
                    self.toast("Löschen nicht möglich: %s" % e)
            self.show_reminders()

        self.session.openWithCallback(yes, MessageBox, "„%s“ (%s %s) löschen?" % (
            r.get("title"), sdbox.day_label(r["start"]), sdbox.hhmm(r["start"])), MessageBox.TYPE_YESNO)

    def keyYellow(self):
        d = self["list"].data()
        if self.focus == "list" and d and d.get("c") is not None:
            open_programme(self.session, self.box, d["c"], self.watchClosed)

    def keyBlue(self):
        d = self["list"].data()
        if self.focus != "list" or not d or d.get("c") is None:
            return
        p = d.get("p") or d.get("slot")
        if not p or p["start"] <= time.time():
            p = next((x for x in d.get("progs") or [] if x["start"] > time.time()), None)
        if p:
            self.remind(d["c"], p)
        else:
            open_programme(self.session, self.box, d["c"], self.watchClosed)

    def keyMenu(self):
        if self.focus == "rail":
            return
        d = self["list"].data()
        lst = []
        if d and d.get("c") is not None and not self.marking:
            c = d["c"]
            lst += [("Umschalten auf „%s“" % c.name, "zap"), ("Programm von „%s“" % c.name, "epg")]
            if c.archive:
                lst.append(("Vergangene Sendungen von „%s“" % c.name, "past"))
            lst.append(("Zu Favoriten hinzufügen …", "fav_add"))
            if self.section == "live" and d.get("fav") is not None:
                lst.append(("Aus „%s“ entfernen" % self.group, "fav_remove"))
        if self.section in ("live", "search", "guide"):
            if self.marking:
                lst.append(("Markierte zu Favoriten hinzufügen (%d) …" % len(self.marked), "fav_add"))
                if self.section == "live":
                    lst.append(("Markierte aus „%s“ entfernen (%d)" % (self.group, len(self.marked)), "fav_remove"))
                lst += [("Alle markieren", "mark_all"), ("Markieren beenden", "mark")]
            else:
                lst.append(("Mehrere Sender markieren", "mark"))
        if cfg.source.value == "account" and len([c for c in _source_choices() if c[0]]) > 1:
            lst.append(("Anbieter wechseln (jetzt: %s) …" % source_name(), "source"))
        lst += [("Senderlisten jetzt synchronisieren", "update"),
                ("Nach Plugin-Update suchen (Build %d)" % plugin_build(), "plugin_update")]
        if cfg.source.value == "account" and cfg.acc_token.value:
            lst.append(("Konto-Passwort ändern …", "password"))
        else:
            lst.append(("Mit Handy anmelden (QR-Code) …", "pair"))
        abo = sdabo.label(current_expiry())
        lst.append((("%s – ändern …" % abo) if abo else "Abo-Ablauf eintragen …", "abo"))
        lst.append(("Einstellungen", "setup"))
        self.session.openWithCallback(lambda res: self._menu(res, d), ChoiceBox, title="StreamDock – Optionen", list=lst)

    def _menu(self, res, d):
        """d = die Zeile, für die das Menü aufging (die Liste kann sich inzwischen im Hintergrund erneuert haben)."""
        if not res:
            return
        what = res[1]
        now = self["list"].data()
        if what in ("fav_add", "fav_remove") and not self.marking and (now or {}).get("c") is not (d or {}).get("c"):
            self.toast("Die Liste hat sich gerade geändert – bitte nochmal wählen")
        elif what == "zap" and d:
            self.zap(d["c"])
        elif what in ("epg", "past") and d:
            open_programme(self.session, self.box, d["c"], self.watchClosed, what == "past")
        elif what == "fav_add":
            self.addFavorites()
        elif what == "fav_remove":
            self.removeFavorites()
        elif what == "mark":
            self.marking, self.marked = not self.marking, set()
            self.render(keep=True)
        elif what == "mark_all":
            self.marked = set(i for i, r in enumerate(self.rows) if r["t"] in ("ch", "prog"))
            self.render(keep=True)
        elif what == "password":
            change_account_password(self.session)
        elif what == "abo":
            enter_expiry(self.session, lambda: self._closed or self.update_account())
        elif what == "pair":
            self.openPair()
        elif what == "update":
            self.action("update")
        elif what == "source":
            self.choose_source()

        elif what == "plugin_update":
            self.toast("Suche nach Plugin-Update …")
            plugin_update_check("ask", self.toast, ask=self._ask_update)
        elif what == "setup":
            self.openSetup()

    def openSetup(self):
        def back(*res):
            if not self._closed:
                self.update_account()
                self.start()
        self.session.openWithCallback(back, StreamDockSetup)

    def openPair(self):
        def back(ok=False):
            if self._closed or not ok:
                return
            if len([c for c in _source_choices() if c[0]]) > 1:
                self.openSetup()                 # mehrere Anbieter: erst wählen
            else:
                self.update_account()
                self.start()
        self.session.openWithCallback(back, StreamDockPair)


# frühere Namen (Erweiterungsmenü, ältere Aufrufe)
StreamDockHome = StreamDockMain


def account_text():
    abo = abo_short()
    if cfg.source.value == "account" and cfg.acc_token.value:
        n = len([c for c in _source_choices() if c[0]])
        return "%s  ·  Anbieter: %s%s" % (cfg.acc_name.value or cfg.acc_user.value, source_name() or "–",
                                          ("  ·  " + abo) if abo else ("  (%d im Konto)" % n) if n > 1 else "")
    return "Eigener Zugang" + (("  ·  " + abo) if abo else "")


def show_account(label):
    """Kopfzeile rechts oben – rot, wenn das Abo bald abläuft bzw. abgelaufen ist."""
    label.setText(account_text())
    if label.instance is not None:
        label.instance.setForegroundColor(gRGB(sdskin.C_ALERT if abo_short() else sdskin.C_DIM))


class StreamDockBrowse(_ScreenBase, _LogoRows, Screen):
    """
    Alle Sender des Anbieters: links die Kategorien, daneben ihre Sender – beide Listen immer sichtbar.
    ◀ ▶ wechselt zwischen den Listen, OK markiert Sender (Markierungen bleiben beim Wechsel der Kategorie),
    GRÜN fügt alle markierten zu einer Favoriten-Gruppe hinzu oder legt eine neue an, GELB = Vorschau oben rechts.
    """
    VISIBLE_CATS, VISIBLE_CHANS = 15, 12

    def __init__(self, session, box):
        Screen.__init__(self, session)
        self.skin = sdskin.browse_skin()
        self.skinName = "StreamDockBrowse"
        self.setTitle("StreamDock – Alle Sender")
        self.box = box
        self.zap_key = "GELB"
        self.focus = "cats"
        self.cats = []                  # [{"cid", "name", "chosen", "n"}] – alle
        self.cat_rows = []                 # nach Filter / „nur gewählte“
        self.by_cat = {}                # Kennung -> [Sender]
        self.sorted_cats = set()
        self.cur_cid = None
        self.chans = []
        self.nn = {}
        self.marked = {}                # stream_id -> Sender
        self.mark_order = []
        self.favmap = {}
        self.filter = ""
        self.only_chosen = False
        self.nn_token = None
        for name in ("brand", "account", "cats_title", "list_title", "list_count", "preview_label", "info_title", "info_now",
                     "info_next", "marked_title", "marked", "status", "toast", "key_red", "key_green", "key_yellow",
                     "key_blue", "key_hint"):
            self[name] = Label("")
        for name in ("bg", "preview_frame"):
            self[name] = Pixmap()
        self["cats"] = ResultList(52)
        self["list"] = ResultList(64)
        self["actions"] = ActionMap(["OkCancelActions", "ColorActions", "DirectionActions", "MenuActions",
                                     "ChannelSelectBaseActions", "EPGSelectActions", "VirtualKeyboardActions"], {
            "ok": self.keyOk, "cancel": self.keyCancel, "left": self.keyLeft, "right": self.keyRight,
            "up": lambda: self.focused().up(), "down": lambda: self.focused().down(),
            "nextBouquet": lambda: self.focused().pageDown(), "prevBouquet": lambda: self.focused().pageUp(),
            "red": self.keyFilter, "showVirtualKeyboard": self.keyFilter, "green": self.keyAdd, "yellow": self.keyPreview,
            "blue": self.keyAllNone, "menu": self.keyMenu, "info": self.keyProgramme,
        }, -1)
        self._setup_common()
        self["cats"].onSelectionChanged.append(self.catChanged)
        self["list"].onSelectionChanged.append(self.chanChanged)
        self.cat_timer = _timer(self._cat_settled)
        self.clock_timer = _timer(self.renew)
        self.clock_timer.start(60000, False)
        self.init_logo_rows("list")
        self.onLayoutFinish.append(self.start)

    # ------------------------------------------------------------ Laden
    def start(self):
        self["brand"].setText("STREAMDOCK  ·  ALLE SENDER")
        show_account(self["account"])
        self["cats_title"].setText("Kategorien")
        self["key_red"].setText("Filter")
        self["key_yellow"].setText("Vorschau")
        self["key_blue"].setText("Alle / keine")
        name = _playing_name(self.session)
        self["preview_label"].setText(("Läuft: %s" % name) if name else "")
        self.set_focus("cats")
        self.show_marked()
        self.set_status("Lade Kategorien …")
        box = self.box

        def work():
            chosen = [cid for cid, _ in box.chosen_categories()]
            cats = box.source_categories()
            by_cat = {}
            for c in box.channels:
                by_cat.setdefault(c.category_id or c.category_name or "Ohne Kategorie", []).append(c)
            try:
                favmap = box.favorite_map()
            except Exception:
                favmap = {}
            return chosen, cats, by_cat, favmap

        threads.deferToThread(work).addCallbacks(self.loaded, self.failed)

    def loaded(self, res):
        if self._closed:
            return
        self.set_status("")
        chosen, cats, self.by_cat, self.favmap = res
        names = dict(cats)
        first = [{"cid": cid, "name": names[cid], "chosen": True} for cid in chosen if cid in names]
        rest = [{"cid": cid, "name": n, "chosen": False} for cid, n in cats if cid not in chosen]
        self.cats = first + rest
        for d in self.cats:
            d["n"] = len(self.by_cat.get(d["cid"], []))
        self.only_chosen = False
        self.render_cats()
        want = cfg.last_cat.value
        idx = next((i for i, d in enumerate(self.cat_rows) if d["cid"] == want), 0)
        if self.cat_rows:
            self["cats"].moveToIndex(idx)
            self.load_cat()
        else:
            self["list_title"].setText("Keine Senderliste vom Anbieter")
            self.toast("Noch keine Senderliste – unter Senderlisten synchronisieren.")
        if not chosen:
            self.toast("Tipp: Unter Senderlisten → „Ganze IPTV-Liste – Kategorien wählen“ kommen deine Kategorien nach oben.", 8)

    def channels_of(self, cid):
        lst = self.by_cat.get(cid, [])
        if cid not in self.sorted_cats:
            lst.sort(key=sdcore.natural_key)
            self.sorted_cats.add(cid)
        return lst

    # ------------------------------------------------------------ Kategorien
    def marked_in(self, cid):
        return sum(1 for c in self.channels_of(cid) if c.stream_id in self.marked) if self.marked else 0

    def cat_entry(self, d):
        cur = d["cid"] == self.cur_cid
        m = self.marked_in(d["cid"])
        row = [d]
        ptr = png("check_on.png" if d["n"] and m == d["n"] else "check_off.png")
        if ptr is not None:
            row.append(_pix(6, 8, 36, 36, ptr))
        row.append(_t(52, 0, 330, 52, 1, d["name"], sdskin.C_ACCENT if cur else None))
        if d["chosen"]:
            row.append(_t(384, 0, 18, 52, 2, "●", sdskin.C_ACCENT))
        if m and m < d["n"]:
            row.append(_t(400, 0, 54, 52, 2, "✓%d" % m, sdskin.C_ACCENT, right=True))
        row.append(_t(454, 0, 56, 52, 2, str(d["n"]), sdskin.C_DIMMER, right=True))
        return row

    def update_cat_rows(self, cids):
        idx = [i for i, d in enumerate(self.cat_rows) if d["cid"] in cids]
        self.lr_update(idx, widget="cats", build=lambda i: self.cat_entry(self.cat_rows[i]))

    def render_cats(self, keep=False):
        idx = self["cats"].getSelectionIndex() if keep else 0
        words = sdcore.fold(self.filter).split()
        self.cat_rows = [d for d in self.cats if (not self.only_chosen or d["chosen"]) and
                         all(w in sdcore.fold(d["name"]) for w in words)]
        out = [self.cat_entry(d) for d in self.cat_rows]
        self["cats"].setList(out)
        if out:
            self["cats"].moveToIndex(min(idx, len(out) - 1))
        n = len(self.cat_rows)
        self["cats_title"].setText("Kategorien (%d)" % n + (("  ·  „%s“" % self.filter) if self.filter else "") +
                                   ("  ·  gewählte" if self.only_chosen else ""))

    def toggle_cat(self, d):
        """OK in der linken Liste: alle Sender der Kategorie markieren bzw. die Markierung aufheben."""
        chans = self.channels_of(d["cid"])
        if not chans:
            return
        if all(c.stream_id in self.marked for c in chans):
            ids = set(c.stream_id for c in chans)
            for sid in ids:
                self.marked.pop(sid, None)
            self.mark_order = [x for x in self.mark_order if x not in ids]
            self.toast("„%s“: Markierung aufgehoben" % d["name"], 3)
        else:
            for c in chans:
                if c.stream_id not in self.marked:
                    self.marked[c.stream_id] = c
                    self.mark_order.append(c.stream_id)
            self.toast("„%s“: alle %d Sender markiert – GRÜN fügt sie hinzu" % (d["name"], len(chans)), 4)
        if d["cid"] == self.cur_cid:
            self.lr_update(range(len(self.chans)))
        self.update_cat_rows([d["cid"]])
        self.show_marked()
        self.update_keys()

    def catChanged(self):
        if not self._closed and self.focus == "cats":
            self.cat_timer.start(250, True)
        self.update_hint()

    def _cat_settled(self):
        if not self._closed:
            self.load_cat()

    def current_cat(self):
        cur = self["cats"].getCurrent()
        return cur[0] if cur else None

    def load_cat(self):
        d = self.current_cat()
        if d is None:
            return
        self.cat_timer.stop()
        if d["cid"] != self.cur_cid:
            self.chans = self.channels_of(d["cid"])
            if cfg.last_cat.value != d["cid"]:
                cfg.last_cat.value = d["cid"]
                cfg.last_cat.save()
            old, self.cur_cid = self.cur_cid, d["cid"]
            self.render_list()
            self.update_cat_rows([old, d["cid"]])
            self.fetch_nownext()
        self["list_title"].setText(d["name"])
        self["list_count"].setText("%d Sender" % len(self.chans))

    def renew(self):
        """Jede Minute: abgelaufene Sendungen nachladen – auch wenn die Liste lange offen bleibt."""
        if self._closed or not self.chans:
            return
        lo, hi = self._lr_window
        self.lr_update(range(lo, min(hi + 1, len(self.chans))))
        self.chanChanged()
        over = self.lr_over([(c, self.nn.get(c.stream_id)) for c in self.chans[lo:hi + 1]])
        if over:
            self.fetch_nownext(over)

    def fetch_nownext(self, again=None):
        chans = again or [c for c in self.chans[:300] if c.stream_id not in self.nn]
        if not chans:
            return
        if again is None:
            self.nn_token = object()
        token = self.nn_token

        def ok(nn):
            if self._closed or self.nn_token is not token:
                return
            self.nn.update(nn or {})
            for c in chans:
                self.nn.setdefault(c.stream_id, [])
            ids = set(c.stream_id for c in chans)
            self.lr_update([i for i, c in enumerate(self.chans) if c.stream_id in ids])
            self.chanChanged()

        threads.deferToThread(self.box.nownext, chans).addCallbacks(ok, lambda e: None)

    # ------------------------------------------------------------ Sender
    def lr_count(self):
        return len(self.chans)

    def lr_url(self, i):
        return getattr(self.chans[i], "logo", None) if i < len(self.chans) else None

    def lr_build(self, i):
        c = self.chans[i]
        row = [c]
        ptr = png("check_on.png" if c.stream_id in self.marked else "check_off.png")
        if ptr is not None:
            row.append(_pix(10, 14, 36, 36, ptr))
        logo = self.lr_logo(getattr(c, "logo", None), 96, 54, i)
        if logo is not None:
            row.append(_pix(58, 5, 96, 54, logo))
        favs = self.favmap.get(c.stream_id)
        row.append(_t(168, 2, 580 if favs else 630, 36, 0, c.name))
        p, _nxt = _cur_next(self.nn.get(c.stream_id) or [], time.time())
        if p:
            row.append(_t(168, 36, 600, 26, 2, "%s  ·  bis %s" % (p.get("title") or "", sdbox.hhmm(p["stop"])), sdskin.C_DIM))
        star = png("icon_star.png")
        if favs and star is not None:
            row.append(_pix(770, 17, 30, 30, star))
        return row

    def render_list(self, keep=False):
        idx = self["list"].getSelectionIndex() if keep else 0
        self.lr_reset(idx)
        out = [self.lr_build(i) for i in range(len(self.chans))]
        self["list"].setList(out)
        if out:
            self["list"].moveToIndex(min(idx, len(out) - 1))
        elif self.focus == "list":
            self.set_focus("cats")

    def current_chan(self):
        cur = self["list"].getCurrent()
        return cur[0] if cur else None

    def chanChanged(self):
        if self._closed:
            return
        c = self.current_chan()
        self.lr_moved(self["list"].getSelectionIndex())
        if c is None:
            for name in ("info_title", "info_now", "info_next"):
                self[name].setText("")
        else:
            self["info_title"].setText(c.name)
            p, nxt = _cur_next(self.nn.get(c.stream_id) or [])
            favs = self.favmap.get(c.stream_id)
            self["info_now"].setText(("Jetzt: %s (bis %s)" % (p.get("title") or "", sdbox.hhmm(p["stop"]))) if p else
                                     (c.category_name or ""))
            self["info_next"].setText(("★ in %s" % ", ".join(favs)) if favs else
                                      (("Danach: %s %s" % (sdbox.hhmm(nxt["start"]), nxt.get("title") or "")) if nxt else ""))
        self.update_hint()

    # ------------------------------------------------------------ Fokus & Anzeige
    def focused(self):
        return self["cats"] if self.focus == "cats" else self["list"]

    def set_focus(self, f):
        self.focus = f
        self["cats"].selectionEnabled(f == "cats")
        self["list"].selectionEnabled(f == "list")
        self.update_keys()

    def update_keys(self):
        n = len(self.marked)
        self["key_green"].setText(("Hinzufügen (%d)" % n) if n else "Hinzufügen")
        self.update_hint()

    def update_hint(self):
        lst = self.focused()
        total = len(self.cat_rows) if self.focus == "cats" else len(self.chans)
        visible = self.VISIBLE_CATS if self.focus == "cats" else self.VISIBLE_CHANS
        pos = ("%d/%d  ·  " % (lst.getSelectionIndex() + 1, total)) if total > visible else ""
        hint = "OK alle an/aus  ·  ▶ Sender  ·  CH± Seite" if self.focus == "cats" else "OK markieren  ·  ◀ Kategorien  ·  CH± Seite"
        self["key_hint"].setText(pos + hint)

    def show_marked(self):
        n = len(self.marked)
        if not n:
            self["marked_title"].setText("Nichts markiert")
            self["marked"].setText("OK markiert Sender – links eine ganze Kategorie, rechts einzelne, auch aus mehreren "
                                   "Kategorien. GRÜN fügt sie dann zu einer Favoriten-Gruppe hinzu oder legt eine neue an.")
            return
        self["marked_title"].setText("Markiert: %d Sender" % n)
        names = [self.marked[sid].name for sid in self.mark_order if sid in self.marked]
        txt = "\n".join(names[:10])
        if n > 10:
            txt += "\n… und %d weitere" % (n - 10)
        self["marked"].setText(txt)

    def marks_changed(self):
        self.lr_update(range(len(self.chans)))
        self.lr_update(range(len(self.cat_rows)), widget="cats", build=lambda i: self.cat_entry(self.cat_rows[i]))
        self.show_marked()
        self.update_keys()

    # ------------------------------------------------------------ Tasten
    def keyLeft(self):
        if self.focus == "list":
            self.set_focus("cats")

    def keyRight(self):
        if self.focus == "cats":
            self.load_cat()
            if self.chans:
                self.set_focus("list")
                self.chanChanged()

    def keyOk(self):
        if self.focus == "cats":
            d = self.current_cat()
            if d is not None:
                self.toggle_cat(d)
            return
        c = self.current_chan()
        if c is None:
            return
        if c.stream_id in self.marked:
            del self.marked[c.stream_id]
            self.mark_order = [s for s in self.mark_order if s != c.stream_id]
        else:
            self.marked[c.stream_id] = c
            self.mark_order.append(c.stream_id)
        idx = self["list"].getSelectionIndex()
        self.lr_update([idx])
        self.update_cat_rows([self.cur_cid])
        self.show_marked()
        self.update_keys()
        if idx + 1 < len(self.chans):
            self["list"].moveToIndex(idx + 1)

    def keyAllNone(self):
        if not self.chans:
            return
        if all(c.stream_id in self.marked for c in self.chans):
            ids = set(c.stream_id for c in self.chans)
            for sid in ids:
                self.marked.pop(sid, None)
            self.mark_order = [s for s in self.mark_order if s not in ids]
            self.toast("Markierung in „%s“ aufgehoben" % (self.current_cat() or {}).get("name", ""), 3)
        else:
            for c in self.chans:
                if c.stream_id not in self.marked:
                    self.marked[c.stream_id] = c
                    self.mark_order.append(c.stream_id)
            self.toast("Alle %d Sender markiert" % len(self.chans), 3)
        self.marks_changed()

    def keyPreview(self):
        c = self.current_chan() if self.focus == "list" else None
        if c is None and self.chans:
            c = self.chans[0]
        if c is not None:
            self.zap(c)

    def keyAdd(self):
        chans = [self.marked[sid] for sid in self.mark_order if sid in self.marked]
        if not chans:
            c = self.current_chan() if self.focus == "list" else None
            if c is None:
                self.toast("Erst Sender mit OK markieren.", 3)
                return
            chans = [c]
        add_to_favorites(self.session, self.box, chans, self.toast, self._added)

    def _added(self, group):
        if self._closed:
            return
        self.marked, self.mark_order = {}, []

        def ok(fm):
            if not self._closed:
                self.favmap = fm
                self.marks_changed()
                self.chanChanged()

        self.marks_changed()
        threads.deferToThread(self.box.favorite_map).addCallbacks(ok, lambda e: None)

    def keyFilter(self):
        def done(text):
            if text is None:
                return
            self.filter = text.strip()
            self.render_cats()
            self.set_focus("cats")
            if self.cat_rows:
                self.load_cat()
        self.session.openWithCallback(done, VirtualKeyBoard, title="Kategorien filtern (leer = alle)", text=self.filter)

    def keyMenu(self):
        lst = []
        c = self.current_chan() if self.focus == "list" else None
        if c is not None:
            lst.append(("Programm von „%s“" % c.name, "epg"))
            if c.archive:
                lst.append(("Vergangene Sendungen von „%s“" % c.name, "past"))
        if self.marked:
            lst.append(("Markierungen aufheben (%d)" % len(self.marked), "clear"))
        if any(d["chosen"] for d in self.cats):
            lst.append(("Alle Kategorien zeigen" if self.only_chosen else "Nur gewählte Kategorien zeigen", "chosen"))
        if self.filter:
            lst.append(("Filter „%s“ aufheben" % self.filter, "nofilter"))
        lst.append(("Kategorien für Senderlisten wählen …", "sel_LIVE"))

        def chosen(r):
            if not r:
                return
            what = r[1]
            if what in ("epg", "past"):
                self.keyProgramme(what == "past")
            elif what == "clear":
                self.marked, self.mark_order = {}, []
                self.marks_changed()
            elif what == "chosen":
                self.only_chosen = not self.only_chosen
                self.render_cats()
                self.set_focus("cats")
                self.load_cat()
            elif what == "nofilter":
                self.filter = ""
                self.render_cats()
                self.load_cat()
            elif what == "sel_LIVE":
                self.session.openWithCallback(lambda *a: self._closed or self.start(), StreamDockCategories, "LIVE")

        self.session.openWithCallback(chosen, ChoiceBox, title="Alle Sender – Optionen", list=lst)

    def keyProgramme(self, past=False):
        c = self.current_chan() if self.focus == "list" else None
        if c is not None:
            open_programme(self.session, self.box, c, self.watchClosed, past)

    def keyCancel(self):
        if not self.marked:
            self.close()
            return
        self.session.openWithCallback(lambda yes: yes and self.close(), MessageBox,
                                      "%d markierte Sender noch nicht hinzugefügt – trotzdem schließen?" % len(self.marked),
                                      MessageBox.TYPE_YESNO, default=False)


class StreamDockProgramme(_ScreenBase, Screen):
    """Programm eines Senders: links Sender und Live-Bild, rechts die Sendungen, unten die Beschreibung. Speichert der Anbieter
    vergangene Sendungen, stehen sie darüber."""

    def __init__(self, session, box, channel, past=False):
        Screen.__init__(self, session)
        self.skin = sdskin.programme_skin()
        self.skinName = "StreamDockProgramme"
        self.box, self.channel, self.want_past = box, channel, past
        self.setTitle("StreamDock – Programm")
        self.progs = []
        self.archive = bool(channel.archive)
        self.opening = False
        for name in ("brand", "hero_title", "hero_sub", "preview_label", "info_title", "info_when", "info_desc", "status",
                     "toast", "key_red", "key_green", "key_yellow", "key_blue", "key_hint"):
            self[name] = Label("")
        for name in ("bg", "hero_logo", "preview_frame"):
            self[name] = Pixmap()
        self["list"] = ResultList(74)
        self["brand"].setText("STREAMDOCK  ·  PROGRAMM")
        self["hero_title"].setText(channel.name)
        self["hero_sub"].setText(channel.category_name or "")
        self["key_red"].setText("Live ansehen")
        self["key_green"].setText("Favorit +")
        self["key_yellow"].setText("Erinnern")
        self["key_blue"].setText("Umschalten")
        self["key_hint"].setText("OK ansehen bzw. erinnern · EXIT zurück")
        self["actions"] = ActionMap(["OkCancelActions", "ColorActions", "EPGSelectActions", "ChannelSelectBaseActions"], {
            "nextBouquet": lambda: self["list"].pageDown(), "prevBouquet": lambda: self["list"].pageUp(),
            "ok": self.keyOk, "cancel": self.close, "red": lambda: self.zap(self.channel),
            "green": lambda: add_to_favorites(self.session, self.box, [self.channel], self.toast),
            "yellow": self.keyYellow, "blue": self.keyBlue, "info": self.close,
        }, -1)
        self._setup_common()
        self["list"].onSelectionChanged.append(self.selectionChanged)
        self.onLayoutFinish.append(self.load)

    def load(self):
        self.set_logo("hero_logo", self.channel, 220, 124, "logo_ph_big.png")
        name = _playing_name(self.session)
        self["preview_label"].setText(("Läuft: %s" % name) if name else "")
        self.set_status("Lade Programm …")

        def ok(progs):
            if self._closed:
                return
            self.set_status("")
            self.progs = progs
            self.render()
            if not progs:
                self["info_title"].setText("Kein Programm für diesen Sender")
                self["info_desc"].setText("ROT = trotzdem live ansehen")
            if self.channel.archive != 0:
                if self.want_past:
                    self.set_status("Lade vergangene Sendungen …")
                threads.deferToThread(self.box.past, self.channel).addCallbacks(self.pastLoaded, self.pastFailed)

        threads.deferToThread(self.box.programmes, self.channel).addCallbacks(ok, self.failed)

    def pastLoaded(self, old):
        """Vergangene Sendungen über das Programm setzen – ausgewählt bleibt, was gerade ausgewählt ist."""
        if self._closed:
            return
        self.set_status("")
        if not old:
            if self.want_past:
                self.toast("Von „%s“ ist gerade nichts gespeichert." % self.channel.name)
            return
        self.archive = True
        idx = self["list"].getSelectionIndex() if self.progs else 0
        self.progs = old + self.progs
        self.render()
        self["list"].moveToIndex(min(len(old) + (-1 if self.want_past else idx), len(self.progs) - 1))
        self.selectionChanged()

    def pastFailed(self, err):
        if self._closed:
            return
        self.set_status("")
        if self.want_past:
            self.toast("Vergangene Sendungen: " + _msg(err))

    def marks(self):
        """Startzeit -> "hint"/"zap" für schon gesetzte Erinnerungen dieses Senders."""
        ref = self.box.ref(self.channel)
        out = {}
        for r in sdbox.load_reminders():
            if r.get("ref") == ref:
                out[r["start"]] = "hint"
        try:
            for t in self.session.nav.RecordTimer.timer_list:
                if getattr(t, "justplay", False) and t.service_ref.ref.toString().split(":")[:11] == ref.split(":")[:11]:
                    out[t.begin + sdbox.REMINDER_LEAD] = "zap"
        except Exception:
            pass
        return out

    def render(self, keep=False):
        idx = self["list"].getSelectionIndex() if keep else 0
        now = time.time()
        marks = self.marks()
        rows = []
        for p in self.progs:
            running = p["start"] <= now < p["stop"]
            day = sdbox.day_label(p["start"], now)
            if p.get("past"):
                rows.append([{"p": p}, _t(18, 6, 200, 36, 0, sdbox.hhmm(p["start"])), _t(18, 42, 200, 26, 2, day, sdskin.C_DIM),
                             _t(220, 6, 720, 36, 0, p.get("title") or "?"),
                             _t(220, 40, 720, 26, 2, "%s  ·  gespeichert, OK = ansehen" % _mins(p["stop"] - p["start"]), sdskin.C_DIM)])
                continue
            e = [{"p": p},
                 _t(18, 6, 200, 36, 0, sdbox.hhmm(p["start"]), sdskin.C_ACCENT if running else None),
                 _t(18, 42, 200, 26, 2, "läuft" if running else day, sdskin.C_ACCENT if running else sdskin.C_DIM),
                 _t(220, 6, 720, 36, 0, p.get("title") or "?")]
            if running:
                e.append(_bar(220, 50, 160, 6, _pct(p, now)))
                e.append(_t(396, 40, 540, 26, 2, "noch %s" % _mins(p["stop"] - now), sdskin.C_DIM))
            else:
                e.append(_t(220, 40, 720, 26, 2, _mins(p["stop"] - p["start"]), sdskin.C_DIM))
            m = marks.get(int(p["start"]))
            if m:
                icon = png("icon_zap_s.png" if m == "zap" else "icon_bell_s.png")
                if icon is not None:
                    e.append(_pix(990, 23, 28, 28, icon))
            rows.append(e)
        self["list"].setList(rows)
        if rows:
            self["list"].moveToIndex(min(idx, len(rows) - 1))
        self.selectionChanged()

    def selectionChanged(self):
        d = self["list"].data()
        if not d or self._closed:
            return
        p = d["p"]
        now = time.time()
        self["info_title"].setText(p.get("title") or "")
        running = p["start"] <= now < p["stop"]
        self["info_when"].setText(("JETZT  ·  %s – %s  ·  noch %s" % (sdbox.hhmm(p["start"]), sdbox.hhmm(p["stop"]), _mins(p["stop"] - now)))
                                  if running else "%s  ·  %s – %s  ·  %s" % (sdbox.day_label(p["start"], now).upper(), sdbox.hhmm(p["start"]),
                                                                              sdbox.hhmm(p["stop"]), _mins(p["stop"] - p["start"])))
        self["info_desc"].setText((p.get("desc") or "").strip())
        past, again = bool(p.get("past")), running and self.archive
        self["key_yellow"].setText("Von Anfang an" if again else "" if past else "Erinnern")
        self["key_blue"].setText("" if past else "Umschalten")
        self["key_hint"].setText("OK Sendung ansehen · EXIT zurück" if past else "OK ansehen bzw. erinnern · EXIT zurück")

    def keyOk(self):
        d = self["list"].data()
        if d and d["p"].get("past"):
            self.play_past(d["p"])
        elif not d or d["p"]["start"] <= time.time() + 30:
            self.zap(self.channel)
        else:
            self.remind(self.channel, d["p"])

    def keyYellow(self):
        d = self["list"].data()
        p = d["p"] if d else None
        if p and (p.get("past") or self.archive and p["start"] <= time.time() < p["stop"]):
            self.play_past(p)
        else:
            self.mark(False)

    def keyBlue(self):
        d = self["list"].data()
        if not d or not d["p"].get("past"):
            self.mark(True)

    def play_past(self, p):
        """Gespeicherte Sendung ansehen (die laufende von Anfang an). Der Sender wird vorher angehalten: Viele Anbieter erlauben nur eine Verbindung."""
        if self.opening:
            return
        self.opening = True
        session, box, c = self.session, self.box, self.channel
        before = session.nav.getCurrentlyPlayingServiceOrGroup()
        self.set_status("Öffne Sendung …")
        session.nav.stopService()

        def ok(ref):
            if self._closed:                                # inzwischen zurückgegangen: wieder das Live-Bild
                if before is not None:
                    session.nav.playService(before)
                return
            self.opening = False
            self.set_status("")
            session.open(archive_player(), eServiceReference(ref), before)

        def fail(err):
            if before is not None:
                session.nav.playService(before)
            if not self._closed:
                self.opening = False
                self.failed(err)

        threads.deferToThread(box.archive_ref, c, p).addCallbacks(ok, fail)

    def mark(self, zap):
        d = self["list"].data()
        if not d:
            return
        ok, text = add_switch_timer(self.session, self.box, self.channel, d["p"]) if zap else \
            add_hint_reminder(self.box, self.channel, d["p"])
        self.toast(text)
        if ok:
            self.render(keep=True)


class StreamDockCategories(_ScreenBase, Screen):
    """Welche Kategorien als eigene Senderlisten angelegt werden (ganze IPTV-Liste, Filme, Serien)."""
    TITLES = {"LIVE": "Ganze IPTV-Liste", "MOVIE": "Filme", "SERIES": "Serien"}

    def __init__(self, session, kind):
        Screen.__init__(self, session)
        self.skin = sdskin.list_skin("StreamDockCategories")
        self.skinName = "StreamDockCategories"
        self.kind = kind
        self.setTitle("StreamDock – %s" % self.TITLES[kind])
        self.all = []
        self.sel = set(sdupdate.load_selection().get(kind, []))
        self.filter = ""
        for name in ("brand", "title", "subtitle", "description", "status", "key_red", "key_green", "key_yellow",
                     "key_blue", "key_hint"):
            self[name] = Label("")
        self["bg"] = Pixmap()
        self["list"] = ResultList(60)
        self["brand"].setText("STREAMDOCK  ·  SENDERLISTEN")
        self["title"].setText("%s: Kategorien" % self.TITLES[kind])
        self["description"].setText("Lade Kategorien vom Anbieter …")
        self["key_red"].setText("Abbrechen")
        self["key_green"].setText("Speichern")
        self["key_yellow"].setText("Alle / keine")
        self["key_blue"].setText("Filter")
        self["key_hint"].setText("OK an/aus  ·  CH± Seite")
        self["actions"] = ActionMap(["OkCancelActions", "ColorActions", "VirtualKeyboardActions", "ChannelSelectBaseActions"], {
            "nextBouquet": lambda: self["list"].pageDown(), "prevBouquet": lambda: self["list"].pageUp(),
            "ok": self.keyToggle, "cancel": self.close, "red": self.close, "green": self.keySave,
            "yellow": self.keyAll, "blue": self.keyFilter, "showVirtualKeyboard": self.keyFilter,
        }, -1)
        self._setup_common()
        self.onLayoutFinish.append(self.load)

    def load(self):
        settings = current_settings()
        threads.deferToThread(lambda: sdupdate.open_provider(settings).categories(self.kind)).addCallbacks(
            self.loaded, lambda e: self._closed or self["description"].setText("Fehler: " + _msg(e)))

    def loaded(self, cats):
        if self._closed:
            return
        self.all = sdupdate.sort_categories(cats, cfg.vod_lang.value)
        self.refresh()

    def _allowed(self):
        """Erwachsenen-Kategorien nur, wenn sie in den Einstellungen freigeschaltet sind (wie in den Apps)."""
        return [x for x in self.all if cfg.adult.value or not sdcore.is_adult(x[1])]

    def _shown(self):
        words = sdcore.fold(self.filter).split()
        return [x for x in self._allowed() if all(w in sdcore.fold(x[1]) for w in words)]

    def refresh(self, keep=False):
        idx = self["list"].getSelectionIndex() if keep else 0
        rows = []
        on, off = png("check_on.png"), png("check_off.png")
        for cid, name in self._shown():
            ptr = on if cid in self.sel else off
            e = [{"id": cid, "name": name}]
            if ptr is not None:
                e.append(_pix(16, 12, 36, 36, ptr))
            e.append(_t(70, 0, 1110, 60, 0, name, sdskin.C_WHITE if cid in self.sel else None))
            rows.append(e)
        self["list"].setList(rows)
        if rows:
            self["list"].moveToIndex(min(idx, len(rows) - 1))
        self.updateInfo()

    def updateInfo(self):
        allowed = self._allowed()
        chosen = len([c for c, _ in allowed if c in self.sel])
        self["subtitle"].setText(("%d von %d gewählt" % (chosen, len(allowed))) +
                                 (("  ·  Filter: „%s“" % self.filter) if self.filter else ""))
        if not self.all:
            text = ("Keine Kategorien – Filme und Serien gibt es nur bei Xtream-Zugängen." if self.kind != "LIVE"
                    else "Keine Kategorien gefunden.")
        else:
            text = "Jede gewählte Kategorie wird eine eigene Senderliste in der normalen Senderliste der Box."
            lang = dict(sdlang.choices()).get(cfg.vod_lang.value, "")
            if cfg.vod_lang.value:
                text += " %s steht oben." % lang
            if self.kind == "SERIES":
                limit = int(cfg.series_limit.value or 0)
                text += " Serien: %s je Kategorie mit allen Folgen." % (("höchstens %d" % limit) if limit else "alle")
        self["description"].setText(text)

    def keyToggle(self):
        d = self["list"].data()
        if not d:
            return
        (self.sel.discard if d["id"] in self.sel else self.sel.add)(d["id"])
        i = self["list"].getSelectionIndex()
        self.refresh(keep=True)
        if i + 1 < len(self["list"].list):
            self["list"].moveToIndex(i + 1)

    def keyAll(self):
        shown = [cid for cid, _ in self._shown()]
        if shown and all(cid in self.sel for cid in shown):
            self.sel.difference_update(shown)
        else:
            self.sel.update(shown)
        self.refresh(keep=True)

    def keyFilter(self):
        self.session.openWithCallback(self._filtered, VirtualKeyBoard, title="Kategorien filtern", text=self.filter)

    def _filtered(self, text):
        if text is not None:
            self.filter = text.strip()
            self.refresh()

    def keySave(self):
        sel = sdupdate.load_selection()
        sel[self.kind] = [cid for cid, _ in self.all if cid in self.sel]
        try:
            sdupdate.save_selection(sel)
        except Exception as e:
            self["status"].setText("Speichern fehlgeschlagen: %s" % e)
            return
        self.session.openWithCallback(self._saved, MessageBox,
                                      "Gespeichert. Senderlisten jetzt synchronisieren?", MessageBox.TYPE_YESNO)

    def _saved(self, yes):
        if yes:
            run_update(lambda ok, text: _notify(text, ok))
        self.close()


def _notify(text, ok=True):
    try:
        from Tools import Notifications
        Notifications.AddNotification(MessageBox, "StreamDock: " + text,
                                      MessageBox.TYPE_INFO if ok else MessageBox.TYPE_ERROR, timeout=10)
    except Exception as e:  # pragma: no cover
        print("[StreamDock]", text, e)


HELP = {
    "Liste": "Fertige Senderliste aus dem Österreich/Deutschland-Paket (nur ohne StreamDock-Konto).",
    "Zugang": "Woher die Sender kommen: StreamDock-Konto (Favoriten aus den Apps) oder direkt dein Anbieter.",
    "Server-Adresse": "Adresse deines StreamDock-Servers im Heimnetz, z. B. http://192.168.1.20:8787",
    "Benutzername": "Benutzername deines Kontos bzw. deines Anbieters.",
    "Passwort": "Wird nur auf der Box gespeichert. Mit BLAU anmelden.",
    "Anbieter": "Welcher Anbieter aus deinem Konto auf dieser Box verwendet wird.",
    "Eigene Listen (Name=Suchbegriff; …)": "Zusätzliche Senderlisten aus einer Suche, z. B. NFL=nfl; Formel 1=sky sport f1. TEXT = Tastatur.",
    "Bevorzugte Qualität": "Gibt es einen Sender mehrfach (HD, FHD, 4K), wird diese Qualität genommen.",
    "Stream-Format": "TS ist am verträglichsten; HLS nur, wenn TS ruckelt.",
    "Player (Service-Typ)": "4097 = GStreamer (Standard). 5001/5002 nur mit ServiceApp.",
    "Picons für IPTV-Sender": "Legt für die Sender der Senderlisten Picons aus den Logos des Anbieters an – dann zeigen "
                              "Infoleiste und Senderliste die Logos. Vorhandene Picons werden nicht überschrieben.",
    "EPG-Quelle für EPGImport anlegen": "Zusätzlich zum direkten Programm im EPG der Box, falls EPGImport installiert ist.",
    "Neue Listen einfügen": "Wo die StreamDock-Senderlisten in der Senderliste der Box stehen.",
    "Automatisch synchronisieren": "Wie oft die Senderlisten mit Konto und Anbieter abgeglichen werden. Favoriten aus dem "
                                   "Konto werden zusätzlich alle 15 Minuten geprüft.",
    "Uhrzeit": "Wann der tägliche Abgleich läuft.",
    "Senderlisten aus": "Was als Senderlisten auf der Box erscheint: deine Favoriten-Gruppen, die unter Senderlisten "
                        "gewählten Kategorien (Sender, Filme, Serien) oder beides.",
    "Filme & Serien: Sprache zuerst": "Diese Sprache steht bei Kategorien, Filmen und Serien oben.",
    "Serien je Kategorie höchstens": "Wie viele Serien je Kategorie mit allen Folgen angelegt werden.",
    "Erwachsenen-Inhalte zeigen (Jugendschutz-PIN)": "Aus = Erwachsenen-Kategorien und als „Erwachsene“ markierte Gruppen fehlen in "
                                                     "Suche, Alle Sender und Senderlisten. Hat das Konto eine Jugendschutz-PIN, "
                                                     "wird sie beim Einschalten verlangt.",
    "Abo-Erinnerung vor Ablauf": "Einmal am Tag ein Hinweis am Fernseher, wenn das Abo in weniger als 30 Tagen abläuft "
                                 "oder abgelaufen ist. Das Datum kommt vom Konto bzw. vom Anbieter oder wird in StreamDock "
                                 "unter MENÜ → Abo eingetragen.",
    "Plugin-Updates": "Beim Start der Box und beim Öffnen von StreamDock nach einer neuen Version suchen (über deinen StreamDock-Server bzw. ohne Konto direkt bei GitHub).",
}


class StreamDockPair(_ScreenBase, Screen):
    """Mit Handy anmelden: QR-Code mit der Adresse der Box im Heimnetz; das Handy schickt Server und Zugang.
    Schließt mit True, sobald die Box angemeldet ist."""

    def __init__(self, session):
        Screen.__init__(self, session)
        self.skin = sdskin.pair_skin()
        self._setup_common()
        for name in ("brand", "title", "steps", "address", "status", "key_red", "key_green", "key_yellow", "key_blue", "key_hint"):
            self[name] = Label("")
        self["bg"] = Pixmap()
        self["qr"] = Pixmap()
        self["brand"].setText("STREAMDOCK  ·  ANMELDEN")
        self["title"].setText("Mit Handy anmelden")
        self["key_red"].setText("Abbrechen")
        self["key_hint"].setText("EXIT Abbrechen")
        self["actions"] = ActionMap(["OkCancelActions", "ColorActions"], {"cancel": self.cancel, "red": self.cancel, "ok": self.noop}, -2)
        self.receiver = sdpair.Receiver(sdaccount.box_name())
        self.poll = _timer(self.check)
        self.onLayoutFinish.append(self.begin)
        self.onClose.append(self.end)

    def noop(self):
        pass

    def begin(self):
        try:
            url = self.receiver.start()
            path = sdpair.qr_png(url, size=S(480))
        except Exception as e:
            self["steps"].setText("Geht gerade nicht: %s\n\nIn den Einstellungen Server-Adresse und Zugang eintragen, dann BLAU." % e)
            return
        ptr = _load_png(path)
        if ptr is not None and self["qr"].instance is not None:
            self["qr"].instance.setPixmap(ptr)
            self["qr"].show()
        self["steps"].setText("1. Am Handy die StreamDock-App öffnen\n    Einstellungen → Konto → „Gerät hinzufügen“\n\n"
                              "2. Diesen QR-Code scannen – fertig.\n\nOhne App: mit der Handy-Kamera scannen und dort "
                              "Server, Benutzername und Passwort eingeben.")
        self["address"].setText("Handy und Box müssen im selben Netz sein.\nAdresse: %s" % url.split("?")[0])
        self.poll.start(500, False)

    def check(self):
        res = self.receiver.result
        if res is None or self._closed:
            return
        self.poll.stop()
        n = apply_pairing(res)
        self["status"].setText("Angemeldet als %s – %s" % (
            cfg.acc_name.value, "Senderlisten werden erstellt …" if n == 1 else "jetzt den Anbieter wählen"))
        if n == 1:
            run_update()
        self.close(True)

    def cancel(self):
        self.close(False)

    def end(self):
        self.poll.stop()
        self.receiver.stop()


class StreamDockSetup(ConfigListScreen, Screen):
    _closed = True                      # wie in _ScreenBase

    @staticmethod
    def version_text():
        b = plugin_build()
        t = "Plugin %s · installiert: %s" % (VERSION, ("Build %d" % b) if b else "Entwicklung")
        if _latest[0] > b:
            t += "  ·  neu: Build %d (MENÜ in StreamDock → Plugin-Update)" % _latest[0]
        elif _latest[0]:
            t += "  ·  neueste: Build %d – aktuell" % _latest[0]
        elif _latest_checked[0]:
            t += "  ·  neueste: " + ("Server" if cfg.source.value == "account" and cfg.acc_token.value else "GitHub") + " nicht erreichbar"
        else:
            t += "  ·  neueste: wird geprüft …"
        return t


    def __init__(self, session):
        Screen.__init__(self, session)
        self.skin = sdskin.list_skin("StreamDockSetup", widget="config", item_height=56)
        self.skinName = "StreamDockSetup"
        self.setTitle("StreamDock %s – Einstellungen" % VERSION)
        for name in ("brand", "title", "subtitle", "description", "status", "key_red", "key_green", "key_yellow",
                     "key_blue", "key_hint"):
            self[name] = Label("")
        self["bg"] = Pixmap()
        self["brand"].setText("STREAMDOCK")
        self["title"].setText("Einstellungen")
        self["subtitle"].setText(self.version_text())
        if plugin_build() > 0:
            plugin_update_check("ask", lambda text: None, on_checked=lambda: self._closed or
                                self["subtitle"].setText(self.version_text()), ask=lambda *a: None)
        self["status"].setText(cfg.laststatus.value)
        self["key_red"].setText("Abbrechen")
        self["key_green"].setText("Speichern")
        self["key_yellow"].setText("Jetzt synchronisieren")
        self["key_hint"].setText("◀▶ ändern · TEXT Tastatur")
        self["actions"] = ActionMap(["SetupActions", "ColorActions", "MenuActions"], {
            "cancel": self.keyCancel, "save": self.keySave, "red": self.keyCancel,
            "green": self.keySave, "yellow": self.keyRun, "blue": self.keyBlue, "menu": self.keyMenu,
        }, -2)
        ConfigListScreen.__init__(self, [], session=session)
        self.initial_source = cfg.acc_source.value
        self.logging_in = False
        self._closed = False
        self.initial_adult = bool(cfg.adult.value)
        self.adult_ok = self.initial_adult and cfg.source.value == "account" and bool(cfg.acc_token.value)  # schon mit PIN
        self.buildList()
        try:
            self["config"].onSelectionChanged.append(self.describe)
        except AttributeError:  # pragma: no cover
            pass
        self.onLayoutFinish.append(self._layout)

    def _layout(self):
        ptr = png("bg.png")
        if ptr is not None and self["bg"].instance is not None:
            self["bg"].instance.setPixmap(ptr)
        self.describe()

    def describe(self):
        cur = self["config"].getCurrent()
        if cur:
            text = HELP.get(cur[0]) or (HELP.get("Liste") if cur[0].startswith("Liste: ") else "") or ""
            if cur[0] == "Abo-Erinnerung vor Ablauf":
                text += "  Jetzt: " + (sdabo.label(current_expiry()) or "kein Datum bekannt") + "."
            self["description"].setText(text)

    def buildList(self):
        lst = [getConfigListEntry("Zugang", cfg.source)]
        account = cfg.source.value == "account"
        self["key_blue"].setText("Anmelden" if account else "")
        self["key_hint"].setText("◀▶ ändern · TEXT Tastatur · MENÜ " + ("Konto" if account and cfg.acc_token.value else "Mit Handy anmelden"))
        if account:
            lst += [getConfigListEntry("Server-Adresse", cfg.acc_server),
                    getConfigListEntry("Benutzername", cfg.acc_user),
                    getConfigListEntry("Passwort", cfg.acc_pass)]
            if cfg.acc_token.value:
                lst.append(getConfigListEntry("Anbieter", cfg.acc_source))
        elif cfg.source.value == "xtream":
            lst += [getConfigListEntry("Server (http://host:port)", cfg.server),
                    getConfigListEntry("Benutzername", cfg.username),
                    getConfigListEntry("Passwort", cfg.password)]
        elif cfg.source.value == "m3u":
            lst.append(getConfigListEntry("M3U-Link", cfg.m3u))
        if not account:
            lst += [getConfigListEntry("Liste: " + g, c) for g, c in GROUPS]
        lst += [
            getConfigListEntry("Eigene Listen (Name=Suchbegriff; …)", cfg.custom),
            getConfigListEntry("Bevorzugte Qualität", cfg.quality),
            getConfigListEntry("Stream-Format", cfg.livefmt),
            getConfigListEntry("Player (Service-Typ)", cfg.stype),
            getConfigListEntry("Picons für IPTV-Sender", cfg.picons),
            getConfigListEntry("EPG-Quelle für EPGImport anlegen", cfg.epg),
            getConfigListEntry("Neue Listen einfügen", cfg.position),
            getConfigListEntry("Senderlisten aus", cfg.lists_mode),
            getConfigListEntry("Erwachsenen-Inhalte zeigen (Jugendschutz-PIN)", cfg.adult),
            getConfigListEntry("Automatisch synchronisieren", cfg.autoupdate),
        ]
        lst += [getConfigListEntry("Filme & Serien: Sprache zuerst", cfg.vod_lang),
                getConfigListEntry("Serien je Kategorie höchstens", cfg.series_limit)]
        lst.append(getConfigListEntry("Plugin-Updates", cfg.plugin_update))
        lst.append(getConfigListEntry("Abo-Erinnerung vor Ablauf", cfg.abo_remind))
        if cfg.autoupdate.value == "daily":
            lst.append(getConfigListEntry("Uhrzeit", cfg.time))
        self["config"].list = lst
        self["config"].l.setList(lst)

    def keyLeft(self):
        ConfigListScreen.keyLeft(self)
        self.buildList()

    def keyRight(self):
        ConfigListScreen.keyRight(self)
        self.buildList()

    def _save(self):
        for x in self["config"].list:
            x[1].save()
        configfile.save()

    def _with_pin(self, then):
        """Erst die Jugendschutz-PIN, wenn Erwachsenen-Inhalte neu eingeschaltet sind – egal, mit welcher Taste gespeichert wird."""
        if cfg.adult.value and not self.adult_ok and cfg.source.value == "account" and cfg.acc_token.value:
            return self.check_adult_pin(then)
        then()

    def keySave(self):
        self._with_pin(self._save_close)

    def _save_close(self):
        self._save()
        if cfg.source.value == "account" and cfg.acc_token.value and (
                cfg.acc_source.value != self.initial_source or cfg.lastrun.value in ("", "0") or
                bool(cfg.adult.value) != self.initial_adult):
            run_update()
        self.close("home" if is_configured() else None)

    def check_adult_pin(self, done):
        """Erwachsenen-Inhalte einschalten: Hat das Konto eine Jugendschutz-PIN, muss sie stimmen."""
        self["status"].setText("Prüfe Jugendschutz …")
        acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value)

        def granted():
            self.adult_ok = True
            self["status"].setText("")
            done()

        def refuse(text):
            cfg.adult.value = False
            if self._closed:
                return
            try:
                self["config"].invalidateCurrent()
            except Exception:
                pass
            self["status"].setText(text)

        def got(data):
            if self._closed:
                cfg.adult.value = False
                return
            stored = (data or {}).get("parentalPin")
            if not stored:
                return granted()

            def entered(pin):
                if pin is not None and sdcore.pin_matches(stored, pin):
                    granted()
                else:
                    refuse("Falsche PIN – Erwachsenen-Inhalte bleiben ausgeblendet")

            self.session.openWithCallback(entered, VirtualKeyBoard, title="Jugendschutz-PIN", text="")

        def fail(err):
            refuse("PIN-Prüfung nicht möglich: %s" % _msg(err))

        threads.deferToThread(acc.favorites).addCallbacks(got, fail)

    def keyCancel(self):
        for x in self["config"].list:
            x[1].cancel()
        self.close()

    def keyRun(self):
        def go():
            self._save()
            self["status"].setText("Synchronisiere Senderlisten … (das kann eine Minute dauern)")
            run_update(self._done)

        self._with_pin(go)

    def keyMenu(self):
        lst = [("Mit Handy anmelden (QR-Code) …", "pair")]
        if cfg.source.value == "account" and cfg.acc_token.value:
            lst.append(("Konto-Passwort ändern …", "password"))
        self.session.openWithCallback(self._menu, ChoiceBox, title="StreamDock-Konto", list=lst)

    def _menu(self, choice):
        what = choice and choice[1]
        if what == "password":
            change_account_password(self.session, on_status=lambda t: self["status"].setText(t))
        elif what == "pair":
            self.session.openWithCallback(self._paired, StreamDockPair)

    def _paired(self, ok=False):
        if not ok:
            return
        self.buildList()
        if len(json.loads(cfg.acc_sources.value or "[]")) == 1:
            self.close("home")
        else:
            self["status"].setText("Angemeldet als %s – Anbieter wählen, dann GRÜN = Speichern." % cfg.acc_name.value)

    def keyBlue(self):
        """Am StreamDock-Server anmelden (Favoriten-Gruppen werden zu Senderlisten)."""
        if cfg.source.value != "account" or self.logging_in:
            return
        self.logging_in = True
        if not self.adult_ok:                # Freischalten erst nach dem Anmelden, mit der PIN dieses Kontos (GRÜN)
            cfg.adult.value = False
        self._save()
        self["status"].setText("Melde an …")
        server, user, pw = cfg.acc_server.value, cfg.acc_user.value, cfg.acc_pass.value

        def work():
            acc = sdaccount.Account(server)
            acc.login(user, pw)
            return acc.token, acc.me()

        def ok(res):
            self.logging_in = False
            token, me = res
            cfg.acc_token.value = token
            sources = [{"id": s.get("id"), "name": s.get("name")} for s in me.get("sources") or []]
            set_sources(sources)
            cfg.acc_name.value = (me.get("user") or {}).get("displayName") or user
            for c in (cfg.acc_token, cfg.acc_sources, cfg.acc_name, cfg.acc_source):
                c.save()
            configfile.save()
            if self._closed:                                   # inzwischen mit EXIT hinaus: angemeldet ist man trotzdem
                return
            self.buildList()
            names = ", ".join(s["name"] or "?" for s in sources) or "keine Anbieter"
            if len(sources) == 1:
                # Ein Anbieter: gleich Senderlisten erstellen und zur Live-TV-Suche
                self.initial_source = cfg.acc_source.value
                run_update()
                self.close("home")
                return
            self["status"].setText("Angemeldet als %s – Anbieter: %s. Anbieter wählen, dann GRÜN = Speichern." % (
                cfg.acc_name.value, names))

        def fail(err):
            if self._closed:
                return
            self.logging_in = False
            msg = getattr(err, "getErrorMessage", lambda: str(err))()
            self["status"].setText("Anmeldung fehlgeschlagen: " + msg)

        threads.deferToThread(work).addCallbacks(ok, fail)

    def _done(self, ok, text):
        try:
            self["status"].setText(text)
            self.session.open(MessageBox, text, MessageBox.TYPE_INFO if ok else MessageBox.TYPE_ERROR, timeout=10)
        except Exception:
            pass


FAV_CHECK_SECONDS = 15 * 60


def has_lists():
    """Gibt es überhaupt etwas, das automatisch aktualisiert werden soll?"""
    if cfg.source.value == "account":
        return bool(cfg.acc_token.value)
    sel = sdupdate.load_selection()
    return bool(current_settings()["groups"] or cfg.custom.value or any(sel.values()))


class AutoUpdater(object):
    """Prüft jede Minute, ob eine automatische Aktualisierung fällig ist."""

    def __init__(self):
        self.timer = eTimer()
        try:
            self.timer.callback.append(self.check)
        except AttributeError:  # ältere Images
            self.timer_conn = self.timer.timeout.connect(self.check)
        self.timer.start(60 * 1000, False)
        self.started = time.time()
        self.next_plugin_check = time.time() + 90           # ca. 2 Minuten nach dem GUI-Start
        self.last_fav_check = 0
        self.fav_checking = False
        self.next_epg = time.time() + 150                   # EPG der Box ca. 3 Minuten nach dem Start füllen
        self.preloaded = False
        self.abo_checking = False

    def check_epg(self):
        """Programm vom Server alle 6 Stunden ins EPG der Box schreiben."""
        if time.time() >= self.next_epg and not _running[0]:
            self.next_epg = time.time() + 6 * 3600
            import_box_epg()

    def preload(self):
        """Senderliste kurz nach dem Start schon laden – dann öffnet sich StreamDock sofort."""
        if self.preloaded or time.time() < self.started + 75:
            return
        self.preloaded = True
        if is_configured() and sdbox.Box.catalog_mtime():
            with_box(lambda box: None, lambda err: print("[StreamDock] Vorladen:", _msg(err)))

    def check_favorites(self):
        """Konto-Favoriten geändert (in der App, am Handy, in der Verwaltung)? -> Senderlisten neu erstellen."""
        if cfg.source.value != "account" or not cfg.acc_token.value or cfg.autoupdate.value == "off" or \
                cfg.lists_mode.value == "cats":
            return
        if self.fav_checking or _running[0] or time.time() - self.last_fav_check < FAV_CHECK_SECONDS:
            return
        self.last_fav_check = time.time()
        self.fav_checking = True
        acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value)

        def got(version):
            self.fav_checking = False
            if version != int(cfg.fav_version.value or 0):
                print("[StreamDock] Favoriten im Konto geändert (%s -> %s) – aktualisiere" % (cfg.fav_version.value, version))
                run_update()

        def fail(err):
            self.fav_checking = False

        threads.deferToThread(acc.favorites_version).addCallbacks(got, fail)

    def check_plugin_update(self):
        """Kurz nach dem GUI-Start und danach täglich: neue Plugin-Version (eigener Server bzw. GitHub-Releases)?"""
        if cfg.plugin_update.value == "off":
            return
        if time.time() < self.next_plugin_check or plugin_build() <= 0:
            return
        self.next_plugin_check = time.time() + 30 * 60          # bei Fehler (Netz noch nicht da) in 30 Min. nochmal

        def checked():
            self.next_plugin_check = time.time() + 24 * 3600

        plugin_update_check(None, None, checked)

    def check_hints(self):
        """Erinnerungen 1 Minute vor Beginn: Hinweis mit Frage zum Umschalten."""
        try:
            due = sdbox.due_hints()
        except Exception as e:  # pragma: no cover
            print("[StreamDock] Erinnerungen:", e)
            return
        for r in due:
            try:
                from Tools import Notifications
                Notifications.AddNotificationWithCallback(
                    lambda yes, ref=r["ref"]: yes and zap_to(ref), MessageBox,
                    "Erinnerung: „%s“ beginnt um %s auf %s.\nJetzt umschalten?" % (
                        r.get("title"), sdbox.hhmm(r["start"]), r.get("channel")),
                    type=MessageBox.TYPE_YESNO, timeout=120)
            except Exception as e:  # pragma: no cover
                print("[StreamDock] Erinnerung:", e)

    def check_abo(self):
        """Einmal am Tag (nicht im Standby): Hinweis, wenn das Abo bald abläuft bzw. abgelaufen ist."""
        if not cfg.abo_remind.value or self.abo_checking or time.time() < self.started + 180 or not is_configured():
            return
        today = time.strftime("%Y-%m-%d")
        if cfg.abo_reminded.value == today or _in_standby():
            return

        def remind(*_):
            self.abo_checking = False
            cfg.abo_reminded.value = today
            cfg.abo_reminded.save()
            configfile.save()
            exp = current_expiry()
            if sdabo.status(exp) in (sdabo.SOON, sdabo.EXPIRED):
                try:
                    from Tools import Notifications
                    Notifications.AddNotification(MessageBox, sdabo.reminder(
                        source_name() if cfg.source.value == "account" else "", exp), type=MessageBox.TYPE_INFO, timeout=30)
                except Exception as e:  # pragma: no cover
                    print("[StreamDock] Abo-Erinnerung:", e)

        if cfg.source.value == "account" and cfg.acc_token.value:     # aktuelles Datum vom Konto holen
            self.abo_checking = True
            acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value)

            def got(me):
                if set_sources(me.get("sources") or []):
                    configfile.save()
                remind()

            threads.deferToThread(acc.me).addCallbacks(got, remind)
        else:
            remind()

    def check(self):
        # Eine Ausnahme in einem Timer beendet die ganze Oberfläche der Box – jeder Schritt für sich abgesichert
        for step in (self.check_hints, self.check_abo, self.check_plugin_update, self.check_favorites, self.check_epg,
                     self.preload, self.check_lists):
            try:
                step()
            except Exception as e:
                print("[StreamDock] %s: %s" % (getattr(step, "__name__", "Automatik"), e))

    def check_lists(self):
        """Senderlisten nach Zeitplan abgleichen."""
        mode = cfg.autoupdate.value
        if mode == "off" or not has_lists():
            return
        last = int(cfg.lastrun.value or 0)
        now = time.time()
        if mode in ("6", "12"):
            due = now - last >= int(mode) * 3600
        else:
            h, m = cfg.time.value
            t = time.localtime(now)
            target = time.mktime((t.tm_year, t.tm_mon, t.tm_mday, h, m, 0, 0, 0, -1))
            due = now >= target and last < target
        if due and now - last > 600 and abs(now - _failed_at[0]) > RETRY_SECONDS:
            print("[StreamDock] automatische Aktualisierung")
            run_update()


_offered = [0]
_open_check = [0.0]
_declined = [0]          # „Nein“ zu diesem Build – in dieser GUI-Sitzung nicht mehr fragen
_latest = [0]            # zuletzt gesehener neuester Build (für die Anzeige in den Einstellungen)
_latest_checked = [False]  # Server schon gefragt (für „wird geprüft …“)
_sources_checked = [0.0]
_session = [None]


def zap_to(ref):
    """Auf einen Sender umschalten (von Erinnerungen aus)."""
    try:
        if _session[0] is not None:
            _session[0].nav.playService(eServiceReference(ref))
    except Exception as e:  # pragma: no cover
        print("[StreamDock] Umschalten:", e)
_restart_on_standby = [False]


def plugin_update_check(mode=None, report=None, on_checked=None, ask=None):
    """
    Neue Plugin-Version auf dem eigenen Server? mode: "ask" = nachfragen, "auto" = gleich installieren.
    report(text) gibt bei der manuellen Prüfung auch "ist aktuell" bzw. Fehler zurück.
    ask(acc, new, build) fragt direkt im offenen StreamDock statt über einen Hinweis der Box.
    """
    mode = mode or cfg.plugin_update.value
    build = plugin_build()
    if cfg.source.value == "account" and cfg.acc_token.value:
        acc = sdaccount.Account(cfg.acc_server.value, cfg.acc_token.value)     # über den eigenen Sync-Server
    else:
        acc = sdrelease.GitHubUpdates()                                         # direkt aus den GitHub-Releases

    def found(info):
        _latest_checked[0] = True
        if info and info.get("build"):
            _latest[0] = max(_latest[0], int(info["build"]))
        if on_checked:
            on_checked()
        if not info or info.get("build", 0) <= build:
            if report:
                report("StreamDock ist aktuell (Build %d)." % build)
            return
        new = info["build"]
        if ask is not None:   # StreamDock ist offen: direkt dort fragen bzw. (automatisch) installieren
            if mode == "auto" or new != _declined[0] or report:
                if report:
                    report("Neue Version: Build %d (installiert: %d)." % (new, build))
                ask(acc, new, build, mode == "auto")
            return
        if mode == "auto":
            if report:
                report("Installiere Build %d …" % new)
            install_plugin_update(acc, new, auto=True)
            return
        if not report and new == _offered[0]:
            return            # schon einmal gefragt – erst bei der nächsten Version wieder
        _offered[0] = new
        if report:
            report("Neue Version: Build %d (installiert: %d)." % (new, build))
        try:
            from Tools import Notifications
            Notifications.AddNotificationWithCallback(
                lambda yes: yes and install_plugin_update(acc, new), MessageBox,
                "StreamDock: neue Version verfügbar (Build %d, installiert ist %d).\nJetzt installieren?" % (new, build),
                type=MessageBox.TYPE_YESNO)
        except Exception as e:  # pragma: no cover
            print("[StreamDock] Update-Hinweis:", e)

    def fail(err):
        if report:
            report("Update-Prüfung fehlgeschlagen: " + _msg(err))

    threads.deferToThread(acc.update_info, build).addCallbacks(found, fail)


def restart_gui():
    try:
        from Screens.Standby import TryQuitMainloop
        if _session[0] is not None:
            _session[0].open(TryQuitMainloop, 3)
        else:
            from Tools import Notifications
            Notifications.AddNotification(TryQuitMainloop, 3)
    except Exception as e:  # pragma: no cover
        print("[StreamDock] GUI-Neustart:", e)


def _in_standby():
    try:
        from Screens import Standby
        return Standby.inStandby is not None
    except Exception:
        return False


def _standby_entered(*args):
    """Ein installiertes Update wird beim nächsten Standby aktiv (GUI-Neustart, wenn niemand zusieht)."""
    if _restart_on_standby[0]:
        _restart_on_standby[0] = False
        t = eTimer()
        _restart_on_standby.append(t)      # Referenz halten
        try:
            t.callback.append(restart_gui)
        except AttributeError:  # pragma: no cover
            _restart_on_standby.append(t.timeout.connect(restart_gui))
        t.start(5000, True)


def install_plugin_update(acc, build=0, auto=False, screen=None):
    """ipk vom eigenen Server bzw. aus den GitHub-Releases holen und mit opkg installieren. screen: offenes StreamDock fragt selbst nach dem Neustart."""
    def visible():
        return screen is not None and not getattr(screen, "_closed", True)

    def work():
        import subprocess
        path = acc.download_update("/tmp/streamdock-update.ipk")
        r = subprocess.run(["opkg", "install", "--force-reinstall", path], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if r.returncode != 0:
            lines = r.stdout.decode("utf-8", "replace").strip().splitlines()
            raise IOError(lines[-1] if lines else "opkg-Fehler %d" % r.returncode)
        return True

    def ok(_):
        if auto and _in_standby():
            restart_gui()
            return
        _restart_on_standby[0] = True
        try:
            config.misc.standbyCounter.addNotifier(_standby_entered, initial_call=False)
        except Exception:  # pragma: no cover
            pass
        if visible():
            screen.set_status("")
            screen.session.openWithCallback(
                lambda yes: yes and restart_gui(), MessageBox,
                "StreamDock wurde aktualisiert%s.\nGUI jetzt neu starten? Sonst wird die neue Version beim nächsten "
                "Standby aktiv." % ((" (Build %d)" % build) if build else ""), MessageBox.TYPE_YESNO)
            return
        try:
            from Tools import Notifications
            Notifications.AddNotificationWithCallback(
                lambda yes: yes and restart_gui(), MessageBox,
                "StreamDock wurde %saktualisiert%s.\nGUI jetzt neu starten? Sonst wird die neue Version beim nächsten "
                "Standby aktiv." % ("automatisch " if auto else "", (" (Build %d)" % build) if build else ""),
                type=MessageBox.TYPE_YESNO)
        except Exception as e:  # pragma: no cover
            print("[StreamDock] installiert:", e)

    def fail(err):
        if visible():
            screen.set_status("")
            screen.session.open(MessageBox, "StreamDock-Update fehlgeschlagen: %s" % _msg(err), MessageBox.TYPE_ERROR)
            return
        try:
            from Tools import Notifications
            Notifications.AddNotification(MessageBox, "StreamDock-Update fehlgeschlagen: %s" % _msg(err),
                                          type=MessageBox.TYPE_ERROR, timeout=15)
        except Exception:  # pragma: no cover
            pass

    threads.deferToThread(work).addCallbacks(ok, fail)


_updater = []


def autostart(reason, **kwargs):
    if reason == 0:
        if kwargs.get("session") is not None:
            _session[0] = kwargs["session"]
        if not _updater:
            _updater.append(AutoUpdater())


def main(session, **kwargs):
    """Angemeldet bzw. eingerichtet -> Live-TV-Suche, sonst zuerst die Einstellungen."""
    # OpenPLi übergibt beim Start aus dem Hauptmenü dessen close-Funktion.
    close_menu = kwargs.get("close")

    def home_closed(result=None):
        if result == "watch" and callable(close_menu):
            close_menu(True)

    def open_home():
        session.openWithCallback(home_closed, StreamDockHome)

    if is_configured():
        open_home()
    else:
        session.openWithCallback(lambda res=None: res == "home" and open_home(), StreamDockSetup)


def channel_context(session, service=None, **kwargs):
    """Kontextmenü der Senderliste: Sender zu einer StreamDock-Favoriten-Gruppe hinzufügen."""
    ref = service.toString() if service is not None else ""

    def say(text, kind=MessageBox.TYPE_INFO):
        session.open(MessageBox, text, kind, timeout=8)

    if not sdbox.parse_ref(ref):
        say("Das ist kein IPTV-Sender von StreamDock.")
        return

    def ready(box):
        c = box.channel_from_ref(ref)
        if c is None:
            say("Sender nicht in der Senderliste gefunden – StreamDock → MENÜ → Senderlisten jetzt synchronisieren.")
            return
        def report(text):
            # Zwischenstände nicht als Fenster zeigen, nur das Ergebnis
            if text.endswith("…"):
                return
            say(text, MessageBox.TYPE_ERROR if text.startswith("Fehler") else MessageBox.TYPE_INFO)

        add_to_favorites(session, box, c, report)

    with_box(ready, lambda e: say("Fehler: " + _msg(e), MessageBox.TYPE_ERROR))


def current_to_favorites(session, **kwargs):
    """Erweiterungen (blaue Taste beim Fernsehen): laufenden Sender zu einer Favoriten-Gruppe."""
    try:
        ref = session.nav.getCurrentlyPlayingServiceReference()
    except Exception:
        ref = None
    channel_context(session, ref)


def menu_entry(menuid, **kwargs):
    """Eigener Eintrag direkt im Hauptmenü (MENÜ-Taste beim Fernsehen)."""
    if menuid == "mainmenu":
        return [("StreamDock", main, "streamdock", 45)]
    return []


def Plugins(**kwargs):
    return [
        PluginDescriptor(name="StreamDock", description="Live-TV-Suche, Programm und IPTV-Senderlisten mit stabilen Favoriten",
                         where=[PluginDescriptor.WHERE_PLUGINMENU, PluginDescriptor.WHERE_EXTENSIONSMENU],
                         icon="plugin.png", fnc=main),
        PluginDescriptor(name="StreamDock", description="Live-TV-Suche, Programm und IPTV-Senderlisten mit stabilen Favoriten",
                         where=PluginDescriptor.WHERE_MENU, fnc=menu_entry),
        PluginDescriptor(name="StreamDock: zu Favoriten hinzufügen", description="Sender zu einer StreamDock-Gruppe hinzufügen",
                         where=PluginDescriptor.WHERE_CHANNEL_CONTEXT_MENU, fnc=channel_context),
        PluginDescriptor(name="StreamDock: laufenden Sender zu Favoriten", description="Sender zu einer StreamDock-Gruppe hinzufügen",
                         where=PluginDescriptor.WHERE_EXTENSIONSMENU, fnc=current_to_favorites),
        PluginDescriptor(where=PluginDescriptor.WHERE_SESSIONSTART, fnc=autostart),
    ]
