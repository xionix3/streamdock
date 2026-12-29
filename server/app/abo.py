"""Abo-Laufzeiten der Anbieter-Zugänge: Ablaufdatum anzeigen, beim Anbieter abfragen und rechtzeitig per Mail erinnern.

Ein „Abo“ ist ein Zugang bei einem IPTV-Anbieter:
  - eigener Zugang eines Benutzers (in der App angelegt)     -> Ref "s:<source-id>"
  - zentraler Anbieter mit eigenen Zugangsdaten am Anbieter  -> Ref "s:<source-id>" (gilt für alle ohne eigene Daten)
  - Zuweisung mit eigenen Zugangsdaten des Benutzers          -> Ref "a:<source-id>:<user-id>"
Das Ablaufdatum trägt der Admin oder der Benutzer ein (expires_at). Xtream-Anbieter melden es meist selbst
(player_api.php -> user_info.exp_date); das landet in expires_auto. Ein eingetragenes Datum hat Vorrang.
"""
from __future__ import annotations

import json
import logging
import math
import os
import re
import smtplib
import socket
import ssl
import threading
import time
import urllib.parse
import urllib.request
from email.message import EmailMessage
from typing import Dict, List, Optional

from . import db

log = logging.getLogger("streamdock.abo")

DAY = 86400
DEFAULTS = {
    "abo_warn_days": "30",       # ab so vielen Tagen vor Ablauf: rot in der Verwaltung + erste Mail
    "abo_remind_days": "7",      # zweite Erinnerung (0 = keine)
    "abo_mail": "0",             # Mails verschicken
    "abo_mail_to": "",
    "abo_auto": "1",             # Ablaufdatum bei Xtream-Anbietern automatisch abfragen
    "abo_mail_users": "0",       # Benutzer dürfen sich (in der App) per Mail erinnern lassen
    "crash_mail": "1",           # Absturzberichte der Apps per Mail an den Admin (wenn SMTP eingetragen)
    "smtp_host": "",
    "smtp_port": "587",
    "smtp_security": "starttls",  # starttls | ssl | none
    "smtp_user": "",
    "smtp_password": "",
    "smtp_from": "",
    "smtp_tls_name": "",          # Zertifikat für diesen Namen prüfen (bei interner Adresse des Mailservers)
}
UA = "StreamDock-Sync"


# ------------------------------------------------------------------ Einstellungen

def settings(c) -> Dict[str, str]:
    out = dict(DEFAULTS)
    for k, v in c.execute("SELECT key, value FROM settings WHERE key IN (%s)" % ",".join("?" * len(DEFAULTS)), tuple(DEFAULTS)):
        out[k] = v
    return out


def public_settings(c) -> dict:
    s = settings(c)
    return {
        "warnDays": _int(s["abo_warn_days"], 30), "remindDays": _int(s["abo_remind_days"], 7),
        "mail": s["abo_mail"] == "1", "mailTo": s["abo_mail_to"], "auto": s["abo_auto"] == "1",
        "mailUsers": s["abo_mail_users"] == "1", "crashMail": s["crash_mail"] == "1",
        "smtpHost": s["smtp_host"], "smtpPort": _int(s["smtp_port"], 587), "smtpSecurity": s["smtp_security"],
        "smtpUser": s["smtp_user"], "smtpFrom": s["smtp_from"], "smtpPasswordSet": bool(s["smtp_password"]),
        "smtpTlsName": s["smtp_tls_name"],
    }


def save_settings(c, values: Dict[str, Optional[str]]) -> None:
    for k, v in values.items():
        if k not in DEFAULTS or v is None:
            continue
        c.execute("INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)", (k, str(v)))


def _int(v, default: int) -> int:
    try:
        return int(v)
    except (TypeError, ValueError):
        return default


# ------------------------------------------------------------------ Abos auflisten

def _has_creds(username: str, m3u: str) -> bool:
    """Eigene Zugangsdaten? (Eine M3U-Vorlage mit {username} zählt nicht – die füllt erst die Zuweisung.)"""
    m3u = (m3u or "").strip()
    return bool((username or "").strip() or (m3u and "{username}" not in m3u and "{password}" not in m3u))


def _fill(url: str, user: str, pw: str) -> str:
    return (url or "").replace("{username}", user or "").replace("{password}", pw or "")


def effective(manual: Optional[int], auto: Optional[int]) -> Optional[int]:
    return manual if manual else (auto or None)


def state(exp: Optional[int], warn_days: int, now: Optional[int] = None) -> dict:
    """Ablaufdatum -> Anzeige: status ok | soon | expired (None = unbekannt), daysLeft."""
    if not exp:
        return {"expiresAt": None, "status": None, "daysLeft": None}
    now = now or db.now()
    left = (exp - now) / DAY
    days = math.ceil(left) if left > 0 else math.floor(left)
    status = "expired" if exp <= now else ("soon" if left < warn_days else "ok")
    return {"expiresAt": exp, "status": status, "daysLeft": days}


def _legacy_users(c, s) -> List[str]:
    """Benutzer, die (noch) den Zugang am zentralen Anbieter mitbenutzen – leer, wenn er keinen hat."""
    if not _has_creds(s["username"], s["m3u_url"]):
        return []
    return [r[0] for r in c.execute(
        "SELECT u.username FROM assignments a JOIN users u ON u.id = a.user_id "
        "WHERE a.source_id = ? AND a.username = '' AND a.m3u_url = '' ORDER BY u.username", (s["id"],))]


def entries(c, warn_days: Optional[int] = None) -> List[dict]:
    warn = warn_days if warn_days is not None else _int(settings(c)["abo_warn_days"], 30)
    out = []
    for s in c.execute(
        "SELECT s.*, u.username AS owner FROM sources s LEFT JOIN users u ON u.id = s.owner_id ORDER BY s.name COLLATE NOCASE"
    ).fetchall():
        users = []
        if s["owner_id"] is None:
            # Der zentrale Anbieter selbst ist kein Abo. Nur wenn Benutzer (Altbestand) noch keine eigenen
            # Zugangsdaten haben und den Zugang am Anbieter mitbenutzen, steht er für diese Benutzer da.
            users = _legacy_users(c, s) or None
        else:
            users = [s["owner"]]
        if users is not None:
            e = {"ref": "s:" + s["id"], "sourceId": s["id"], "source": s["name"], "type": s["type"],
                 "own": s["owner_id"] is not None, "users": users,
                 "manual": s["expires_at"], "auto": s["expires_auto"], "checkedAt": s["expires_checked"]}
            e.update(state(effective(s["expires_at"], s["expires_auto"]), warn))
            out.append(e)
        for a in c.execute(
            "SELECT a.*, u.username AS uname FROM assignments a JOIN users u ON u.id = a.user_id WHERE a.source_id = ? "
            "AND (a.username != '' OR a.m3u_url != '') ORDER BY u.username", (s["id"],)
        ).fetchall():
            if s["owner_id"] is not None:
                continue
            e = {"ref": "a:%s:%d" % (s["id"], a["user_id"]), "sourceId": s["id"], "source": s["name"], "type": s["type"],
                 "own": False, "users": [a["uname"]], "userId": a["user_id"],
                 "manual": a["expires_at"], "auto": a["expires_auto"], "checkedAt": a["expires_checked"]}
            e.update(state(effective(a["expires_at"], a["expires_auto"]), warn))
            out.append(e)
    out.sort(key=lambda e: (e["expiresAt"] is None, e["expiresAt"] or 0, e["source"].lower()))
    return out


def set_expiry(c, ref: str, expires_at: Optional[int]) -> bool:
    """Ablaufdatum von Hand setzen (None = löschen, dann gilt wieder das vom Anbieter gemeldete)."""
    val = int(expires_at) if expires_at else None
    if ref.startswith("s:"):
        return c.execute("UPDATE sources SET expires_at = ? WHERE id = ?", (val, ref[2:])).rowcount > 0
    if ref.startswith("a:"):
        try:
            sid, uid = ref[2:].rsplit(":", 1)
            uid_i = int(uid)
        except ValueError:
            return False
        return c.execute("UPDATE assignments SET expires_at = ? WHERE source_id = ? AND user_id = ?", (val, sid, uid_i)).rowcount > 0
    return False


# ------------------------------------------------------------------ Beim Anbieter abfragen (Xtream)

def _xtream_target(type_: str, server: str, username: str, password: str, m3u: str):
    """-> (Basis-Adresse, Benutzer, Passwort) für player_api.php, sonst None."""
    from .epg import xtream_base   # spät importieren (epg zieht viel nach)
    if type_ == "xtream" and server and username:
        return xtream_base(server), username, password
    if m3u and "get.php" in m3u:
        u = urllib.parse.urlparse(m3u)
        q = dict(urllib.parse.parse_qsl(u.query))
        if q.get("username"):
            base = "%s://%s%s" % (u.scheme or "http", u.netloc, u.path.rsplit("/get.php", 1)[0])
            return base.rstrip("/"), q["username"], q.get("password", "")
    return None


def provider_expiry(target) -> Optional[int]:
    """user_info.exp_date des Anbieters (Unix-Sekunden) oder None (unbegrenzt bzw. nicht gemeldet)."""
    base, user, pw = target
    url = base + "/player_api.php?" + urllib.parse.urlencode({"username": user, "password": pw})
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=15) as resp:
        data = json.loads(resp.read(512 * 1024).decode("utf-8", "replace"))
    info = data.get("user_info") if isinstance(data, dict) else None
    if not isinstance(info, dict):
        return None
    return from_provider(info.get("exp_date"))


def from_provider(raw) -> Optional[int]:
    """`exp_date` -> Unix-Sekunden, None = unbegrenzt oder nicht genannt. Üblich sind Sekunden; es gibt auch Panels mit
    Millisekunden, einem Datum als Text oder dem Jahr 9999 für „unbegrenzt“ (wie Abo.fromProvider in den Apps)."""
    t = str(raw if raw is not None else "").strip()
    m = re.match(r"^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2}))?", t)
    try:
        if m:
            y, mo, d, h, mi = (int(x) if x else None for x in m.groups())
            s = int(time.mktime((y, mo, d, 23 if h is None else h, 59 if mi is None else mi, 0, 0, 0, -1)))
        else:
            s = int(float(t))
    except (ValueError, OverflowError):
        return None
    if s > 100_000_000_000:
        s //= 1000
    return s if 1_000_000_000 <= s <= 4_102_444_800 else None


def refresh_from_providers(force: bool = False) -> Dict[str, int]:
    """Bei allen Xtream-Zugängen das Ablaufdatum abfragen (höchstens einmal pro Tag, außer force)."""
    now = db.now()
    c = db.connect()
    try:
        if settings(c)["abo_auto"] != "1" and not force:
            return {"checked": 0, "found": 0, "failed": 0}
        jobs = []
        for s in c.execute("SELECT * FROM sources").fetchall():
            if not _has_creds(s["username"], s["m3u_url"]):
                continue
            if s["owner_id"] is None and not _legacy_users(c, s):
                continue   # zentraler Anbieter, den niemand mehr mit seinem Zugang nutzt
            if force or not s["expires_checked"] or now - s["expires_checked"] > DAY - 600:
                t = _xtream_target(s["type"], s["server"], s["username"], s["password"], s["m3u_url"])
                if t:
                    jobs.append(("s", s["id"], None, t))
        for a in c.execute(
            "SELECT a.*, s.type, s.server, s.m3u_url AS s_m3u FROM assignments a JOIN sources s ON s.id = a.source_id "
            "WHERE s.owner_id IS NULL"
        ).fetchall():
            if not (a["username"] or a["m3u_url"]):
                continue
            if force or not a["expires_checked"] or now - a["expires_checked"] > DAY - 600:
                m3u = a["m3u_url"] or _fill(a["s_m3u"], a["username"], a["password"])
                t = _xtream_target(a["type"], a["server"], a["username"], a["password"], m3u)
                if t:
                    jobs.append(("a", a["source_id"], a["user_id"], t))
    finally:
        c.close()
    found = failed = 0
    for kind, sid, uid, target in jobs:
        try:
            exp = provider_expiry(target)
        except Exception as e:   # Anbieter nicht erreichbar: beim nächsten Mal wieder
            failed += 1
            log.info("Ablaufdatum nicht abfragbar (%s): %s", sid, type(e).__name__)
            continue
        found += 1 if exp else 0
        with db.tx() as c:
            if kind == "s":
                c.execute("UPDATE sources SET expires_auto = ?, expires_checked = ? WHERE id = ?", (exp, now, sid))
            else:
                c.execute("UPDATE assignments SET expires_auto = ?, expires_checked = ? WHERE source_id = ? AND user_id = ?",
                          (exp, now, sid, uid))
    return {"checked": len(jobs), "found": found, "failed": failed}


# ------------------------------------------------------------------ Mail

class _TlsName:
    """Mit einer Adresse verbinden, das Zertifikat aber für einen anderen Namen prüfen
    (Mailserver im eigenen Netz: interne IP eintragen, Zertifikat lautet auf den öffentlichen Namen)."""
    tls_name: Optional[str] = None

    def _get_socket(self, host, port, timeout):
        if self.tls_name:
            self._host = self.tls_name   # server_hostname für STARTTLS bzw. SSL
        return super()._get_socket(host, port, timeout)


class _SMTP(_TlsName, smtplib.SMTP):
    pass


class _SMTPS(_TlsName, smtplib.SMTP_SSL):
    pass


def mail_ready(s: Dict[str, str]) -> bool:
    return bool(s["smtp_host"].strip())


def users_can_subscribe(s: Dict[str, str]) -> bool:
    """Können sich Benutzer in der App per Mail erinnern lassen?"""
    return s["abo_mail_users"] == "1" and mail_ready(s)


def _resolved(host: str) -> str:
    """„ (→ 1.2.3.4)“, wenn der Name auf andere Adressen auflöst – zeigt, wohin der Server wirklich verbindet."""
    try:
        ips = sorted({a[4][0] for a in socket.getaddrinfo(host, None, type=socket.SOCK_STREAM)})
    except OSError:
        return ""
    ips = [ip for ip in ips if ip != host]
    return " (→ %s)" % ", ".join(ips[:3]) if ips else ""


def explain(e: Exception, s: Dict[str, str]) -> str:
    """Fehler beim Mailversand verständlich machen."""
    host = s["smtp_host"].strip()
    port = s["smtp_port"] or ("465" if s["smtp_security"] == "ssl" else "587")
    if isinstance(e, (socket.timeout, TimeoutError)):
        return ("Keine Verbindung zu %s%s:%s (Zeitüberschreitung). Läuft der Mailserver im eigenen Netz, kommt man über den öffentlichen "
                "Namen von innen oft nicht hin: dann seine interne Adresse eintragen und unter „Name im Zertifikat“ den öffentlichen Namen "
                "(oder im eigenen DNS den Namen auf die interne Adresse zeigen lassen)." % (host, _resolved(host), port))
    if isinstance(e, ConnectionRefusedError):
        return "%s%s nimmt auf Port %s keine Verbindungen an – Port und Verschlüsselung prüfen (587 = STARTTLS, 465 = SSL)." % (
            host, _resolved(host), port)
    if isinstance(e, socket.gaierror):
        return "Mailserver „%s“ nicht gefunden – Name prüfen." % host
    if isinstance(e, ssl.SSLCertVerificationError):
        return ("Zertifikat passt nicht (%s). Bei interner Adresse unter „Name im Zertifikat“ den Namen eintragen, "
                "auf den das Zertifikat lautet." % (getattr(e, "verify_message", "") or e))
    if isinstance(e, smtplib.SMTPAuthenticationError):
        return "Anmeldung am Mailserver abgelehnt – Benutzername und Passwort prüfen."
    if isinstance(e, smtplib.SMTPRecipientsRefused):
        return "Empfänger abgelehnt: " + ", ".join(e.recipients)
    if isinstance(e, smtplib.SMTPSenderRefused):
        return "Absender abgelehnt (%s) – der Absender muss zum Postfach passen." % e.sender
    return str(e) or type(e).__name__


def send_mail(s: Dict[str, str], subject: str, body: str, to: Optional[str] = None) -> None:
    """Über den eingetragenen SMTP-Server. Ohne `to` an den Admin; sonst an `to`, Antworten gehen an den Admin."""
    host = s["smtp_host"].strip()
    admin = s["abo_mail_to"].strip()
    to = (to or admin).strip()
    if not host or not to:
        raise ValueError("Mailserver und Empfänger eintragen")
    msg = EmailMessage()
    msg["Subject"] = subject
    msg["From"] = s["smtp_from"].strip() or s["smtp_user"].strip() or admin or to
    msg["To"] = to
    if admin and to != admin:
        msg["Reply-To"] = admin
    msg.set_content(body)
    sec = s["smtp_security"]
    port = _int(s["smtp_port"], 465 if sec == "ssl" else 587)
    ctx = ssl.create_default_context()
    cls = _SMTPS if sec == "ssl" else _SMTP
    smtp = cls(timeout=20, **({"context": ctx} if sec == "ssl" else {}))
    smtp.tls_name = s["smtp_tls_name"].strip() or None
    smtp.connect(host, port)
    try:
        if sec == "starttls":
            smtp.starttls(context=ctx)
        if s["smtp_user"].strip():
            smtp.login(s["smtp_user"].strip(), s["smtp_password"])
        smtp.send_message(msg)
    finally:
        try:
            smtp.quit()
        except Exception:
            pass


def _fmt_date(t: int) -> str:
    return time.strftime("%d.%m.%Y", time.localtime(t))


def _line(e: dict) -> str:
    who = ", ".join(u for u in e["users"] if u) or "–"
    if e["status"] == "expired":
        when = "abgelaufen am %s" % _fmt_date(e["expiresAt"])
    else:
        d = e["daysLeft"]
        when = "gültig bis %s (%s)" % (_fmt_date(e["expiresAt"]), "noch heute" if d < 1 else ("noch 1 Tag" if d == 1 else "noch %d Tage" % d))
    return "• %s – %s: %s" % (e["source"], who, when)


def _stage(exp: int, now: int, warn: int, remind: int) -> Optional[str]:
    if exp <= now:
        return "expired" if now - exp < 7 * DAY else None   # alte Einträge nicht mehr anmahnen
    if remind > 0 and exp - now <= remind * DAY:
        return "remind"
    if exp - now <= warn * DAY:
        return "warn"
    return None


_COVERS = {"warn": ["warn"], "remind": ["warn", "remind"], "expired": ["warn", "remind", "expired"]}


def due_notices(c, now: Optional[int] = None) -> List[tuple]:
    """Fällige Erinnerungen: [(Eintrag, Stufe)]. Stufen: warn, remind, expired – je Ablaufdatum einmal."""
    now = now or db.now()
    s = settings(c)
    warn, remind = _int(s["abo_warn_days"], 30), _int(s["abo_remind_days"], 7)
    out = []
    for e in entries(c, warn):
        exp = e["expiresAt"]
        if not exp:
            continue
        stage = _stage(exp, now, warn, remind)
        if stage and c.execute("SELECT 1 FROM abo_notices WHERE ref = ? AND expires = ? AND stage = ?",
                               (e["ref"], exp, stage)).fetchone() is None:
            out.append((e, stage))
    return out


def user_notices(c, now: Optional[int] = None) -> Dict[int, tuple]:
    """Fällige Erinnerungen an die Benutzer selbst: {user_id: (Benutzer-Zeile, [(Eintrag, Stufe)])} – nur wer sie
    eingeschaltet hat (App → Einstellungen → Konto) und eine E-Mail hinterlegt hat."""
    now = now or db.now()
    s = settings(c)
    warn, remind = _int(s["abo_warn_days"], 30), _int(s["abo_remind_days"], 7)
    users = {r["username"].lower(): r for r in c.execute(
        "SELECT id, username, display_name, email FROM users WHERE is_admin = 0 AND disabled = 0 AND abo_mail = 1 "
        "AND email IS NOT NULL AND email != ''")}
    out: Dict[int, tuple] = {}
    for e in entries(c, warn):
        exp = e["expiresAt"]
        stage = _stage(exp, now, warn, remind) if exp else None
        if not stage:
            continue
        for name in e["users"]:
            u = users.get((name or "").lower())
            if u is None:
                continue
            ref = "%s#u%d" % (e["ref"], u["id"])
            if c.execute("SELECT 1 FROM abo_notices WHERE ref = ? AND expires = ? AND stage = ?", (ref, exp, stage)).fetchone() is None:
                out.setdefault(u["id"], (u, []))[1].append((e, stage, ref))
    return out


def _user_line(e: dict) -> str:
    if e["status"] == "expired":
        return "• %s: abgelaufen am %s" % (e["source"], _fmt_date(e["expiresAt"]))
    d = e["daysLeft"]
    left = "läuft heute ab" if d < 1 else ("noch 1 Tag" if d == 1 else "noch %d Tage" % d)
    return "• %s: gültig bis %s (%s)" % (e["source"], _fmt_date(e["expiresAt"]), left)


def notify_users(now: Optional[int] = None) -> int:
    """Benutzer, die es eingeschaltet haben, an ihre eigenen Abos erinnern. -> Anzahl Mails."""
    now = now or db.now()
    c = db.connect()
    try:
        s = settings(c)
        if not users_can_subscribe(s):
            return 0
        due = user_notices(c, now)
    finally:
        c.close()
    sent = 0
    for uid, (u, items) in due.items():
        expired = all(e["status"] == "expired" for e, _, _ in items)
        subject = "StreamDock: dein Abo ist abgelaufen" if expired else "StreamDock: dein Abo läuft bald ab"
        body = "\n".join(["Hallo %s," % (u["display_name"] or u["username"]), "",
                          "kurze Erinnerung zu deinem Fernsehen mit StreamDock:", ""] + [_user_line(e) for e, _, _ in items] +
                         ["", "Bitte kümmere dich rechtzeitig um die Verlängerung. Fragen? Einfach auf diese Mail antworten.", "",
                          "StreamDock"])
        try:
            send_mail(s, subject, body, to=u["email"])
        except Exception as e:
            log.warning("Abo-Erinnerung an Benutzer %s nicht verschickt: %s", u["username"], e)
            continue
        sent += 1
        with db.tx() as c:
            for e, stage, ref in items:
                for st in _COVERS[stage]:
                    c.execute("INSERT OR IGNORE INTO abo_notices (ref, expires, stage, sent_at) VALUES (?,?,?,?)",
                              (ref, e["expiresAt"], st, now))
    return sent


def notify(now: Optional[int] = None) -> int:
    """Fällige Erinnerungen als eine Sammel-Mail an den Admin verschicken (und ggf. an die Benutzer). -> Einträge in der Admin-Mail."""
    now = now or db.now()
    try:
        notify_users(now)
    except Exception as e:
        log.warning("Abo-Erinnerungen an Benutzer: %s", e)
    c = db.connect()
    try:
        s = settings(c)
        if s["abo_mail"] != "1" or not s["smtp_host"].strip() or not s["abo_mail_to"].strip():
            return 0
        due = due_notices(c, now)
    finally:
        c.close()
    if not due:
        return 0
    expired = [e for e, st in due if st == "expired"]
    soon = [e for e, st in due if st != "expired"]
    n = len(due)
    subject = "StreamDock: %s" % (
        ("%d Abo abgelaufen" % len(expired) if len(expired) == 1 else "%d Abos abgelaufen" % len(expired)) if expired and not soon
        else ("1 Abo läuft bald ab" if n == 1 else "%d Abos laufen bald ab" % n))
    parts = ["Hallo,", ""]
    if soon:
        parts += ["diese Abos laufen bald ab:", ""] + [_line(e) for e in soon] + [""]
    if expired:
        parts += ["diese Abos sind abgelaufen:", ""] + [_line(e) for e in expired] + [""]
    parts += ["Das Ablaufdatum änderst du in der StreamDock-Verwaltung unter „Abos“.", "", "StreamDock Sync"]
    send_mail(s, subject, "\n".join(parts))
    with db.tx() as c:
        for e, stage in due:
            # spätere Stufe erledigt die früheren mit (keine Warnung nach der Erinnerung)
            for st in _COVERS[stage]:
                c.execute("INSERT OR IGNORE INTO abo_notices (ref, expires, stage, sent_at) VALUES (?,?,?,?)",
                          (e["ref"], e["expiresAt"], st, now))
    log.info("Abo-Erinnerung verschickt (%d Einträge)", n)
    return n


# ------------------------------------------------------------------ Hintergrund

def _loop() -> None:
    time.sleep(90)   # Start nicht ausbremsen
    while True:
        try:
            refresh_from_providers()
        except Exception:
            log.exception("Ablaufdaten abfragen fehlgeschlagen")
        try:
            notify()
        except Exception as e:
            log.warning("Abo-Erinnerung nicht verschickt: %s", e)
        time.sleep(3600)


def start() -> None:
    if os.environ.get("STREAMDOCK_ABO", "1") == "0":
        return
    threading.Thread(target=_loop, name="abo", daemon=True).start()
