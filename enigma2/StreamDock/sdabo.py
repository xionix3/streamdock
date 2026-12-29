# -*- coding: utf-8 -*-
"""
Abo-Laufzeit eines Anbieter-Zugangs (Unix-Sekunden) – wie `Abo.kt` in den Apps.
Kommt vom StreamDock-Server (Konto), vom Anbieter (Xtream `exp_date`) oder wird an der Box eingetragen.
Nur Standardbibliothek.
"""
from __future__ import annotations

import re
import time

WARN_DAYS = 30           # ab so vielen Tagen vor Ablauf wird gewarnt (rot)
OK, SOON, EXPIRED = "ok", "soon", "expired"


def _now(now):
    return time.time() if now is None else now


def status(exp, now=None):
    """None (unbekannt), OK, SOON (weniger als WARN_DAYS Tage) oder EXPIRED."""
    if not exp:
        return None
    now = _now(now)
    if exp <= now:
        return EXPIRED
    if exp - now < WARN_DAYS * 86400:
        return SOON
    return OK


def days_left(exp, now=None):
    """Ganze Tage bis zum Ablauf (aufgerundet, 0 = abgelaufen)."""
    left = exp - _now(now)
    return 0 if left <= 0 else int((left + 86399) // 86400)


def date(exp):
    return time.strftime("%d.%m.%Y", time.localtime(exp))


def label(exp, now=None):
    """„Abo bis 31.12.2026“, „Abo läuft in 12 Tagen ab (…)“, „Abo abgelaufen am …“ – None, wenn unbekannt."""
    st = status(exp, now)
    if st is None:
        return None
    if st == EXPIRED:
        return "Abo abgelaufen am %s" % date(exp)
    if st == SOON:
        d = days_left(exp, now)
        return ("Abo läuft morgen ab (%s)" % date(exp)) if d == 1 else ("Abo läuft in %d Tagen ab (%s)" % (d, date(exp)))
    return "Abo bis %s" % date(exp)


def reminder(name, exp, now=None):
    """Text für die Erinnerung auf dem Fernseher."""
    who = ("bei „%s“ " % name) if name else ""
    if status(exp, now) == EXPIRED:
        return "Dein IPTV-Abo %sist am %s abgelaufen.\nVerlängern oder im StreamDock-Menü ein neues Datum eintragen." % (who, date(exp))
    d = days_left(exp, now)
    when = "morgen" if d == 1 else "in %d Tagen" % d
    return "Dein IPTV-Abo %släuft %s ab (%s).\nRechtzeitig verlängern, damit die Sender weiterlaufen." % (who, when, date(exp))


_ISO = re.compile(r"^(\d{4})-(\d{1,2})-(\d{1,2})$")
_DE = re.compile(r"^(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{2}|\d{4})?$")


def parse(text, now=None):
    """
    „31.12.2026“, „31.12.26“, „31.12.“ (dieses bzw. nächstes Jahr) oder „2026-12-31“ -> Ende dieses Tages (Ortszeit)
    in Unix-Sekunden. Leer -> None. Unlesbar -> ValueError mit deutscher Meldung.
    """
    t = (text or "").strip()
    if not t:
        return None
    m = _ISO.match(t)
    if m:
        y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
    else:
        m = _DE.match(t)
        if not m:
            raise ValueError("Datum bitte als TT.MM.JJJJ eingeben, z. B. 31.12.2026")
        d, mo, yy = int(m.group(1)), int(m.group(2)), m.group(3) or ""
        lt = time.localtime(_now(now))
        if len(yy) == 4:
            y = int(yy)
        elif len(yy) == 2:
            y = 2000 + int(yy)
        elif mo < lt.tm_mon or (mo == lt.tm_mon and d < lt.tm_mday):
            y = lt.tm_year + 1
        else:
            y = lt.tm_year
    if not (1 <= mo <= 12 and 1 <= d <= 31 and 2000 <= y <= 2100):
        raise ValueError("Kein gültiges Datum: %s" % t)
    secs = int(time.mktime((y, mo, d, 23, 59, 0, 0, 0, -1)))
    back = time.localtime(secs)
    if back.tm_mday != d or back.tm_mon != mo:          # 31.02. o. Ä.
        raise ValueError("Kein gültiges Datum: %s" % t)
    return secs


def from_xtream(info):
    """`user_info.exp_date` des Anbieters (Text oder Zahl, oft „null“) -> Unix-Sekunden oder None."""
    t = str((info or {}).get("exp_date") or "").strip()
    m = re.match(r"^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2}))?", t)
    try:
        if m:                                          # manche Panels schicken ein Datum als Text …
            y, mo, d, h, mi = m.groups()
            v = int(time.mktime((int(y), int(mo), int(d), int(h or 23), int(mi or 59), 0, 0, 0, -1)))
        else:
            v = int(float(t))
    except (TypeError, ValueError, OverflowError):
        return None
    if v > 100000000000:                               # … oder Millisekunden
        v //= 1000
    return v if 1000000000 <= v <= 4102444800 else None       # 2001 bis 2100; das Jahr 9999 heißt „unbegrenzt“


def to_int(v):
    try:
        v = int(v)
    except (TypeError, ValueError):
        return None
    return v if v > 0 else None
