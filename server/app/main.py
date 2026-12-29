"""
StreamDock Sync – kleiner Server für Konten, Anbieter-Zugänge und Favoriten.

- Admin legt Benutzer an und weist ihnen Anbieter (Xtream/M3U) zu.
- Benutzer melden sich in der App an; auf jedem Gerät sind ihre Anbieter und Favoriten sofort da.
- Benutzer können (wenn erlaubt) eigene Anbieter hinzufügen.
"""
from __future__ import annotations

import hashlib
import hmac
import io
import json
import logging
import os
import re
import secrets
import sqlite3
import threading
import time
import uuid
from contextlib import asynccontextmanager
from typing import List, Optional

from fastapi import Depends, FastAPI, Header, HTTPException, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import FileResponse, JSONResponse, RedirectResponse, StreamingResponse
from pydantic import BaseModel, Field

from . import abo, db, epg, gen, picons, sdcore, updates
from .security import (
    NetworkPolicy, Throttle, hash_password, new_token, new_totp_secret, otpauth_uri, token_hash, verify_password,
    verify_totp,
)

def _read_version() -> str:
    try:
        with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "VERSION"), encoding="ascii") as fh:
            return fh.read().strip() or "dev"
    except OSError:
        return "dev"


VERSION = _read_version()
SELFUPDATE_BIN = "/usr/local/bin/streamdock-sync-selfupdate"
MAX_DATA_BYTES = 2 * 1024 * 1024
DATA_NAME = re.compile(r"^[a-z0-9_-]{1,40}$")
ADMIN_COOKIE = "sd_admin"
ADMIN_IDLE = 2 * 3600          # Admin-Sitzung läuft nach 2 h Inaktivität ab
ADMIN_MAX = 12 * 3600          # … und spätestens nach 12 h
throttle = Throttle()                                  # App-Logins: 5 Fehlversuche -> 60 s
admin_throttle = Throttle(limit=5, lock_seconds=900)   # Admin-Logins: 5 Fehlversuche -> 15 min
log = logging.getLogger("streamdock.sync")
policy = NetworkPolicy(os.environ.get("STREAMDOCK_ADMIN_NETWORKS"), os.environ.get("STREAMDOCK_TRUSTED_PROXIES"))


def data_dir() -> str:
    return os.path.dirname(os.path.abspath(os.environ.get("STREAMDOCK_DB", "/data/streamdock.db")))


def setting(c, key: str) -> Optional[str]:
    r = c.execute("SELECT value FROM settings WHERE key = ?", (key,)).fetchone()
    return r[0] if r else None


def ensure_setup_code(force: bool = False) -> Optional[str]:
    """Solange es keinen Admin gibt, existiert ein Einrichtungscode – nur auf der Konsole/im Datenverzeichnis sichtbar."""
    with db.tx() as c:
        has_admin = c.execute("SELECT COUNT(*) FROM users WHERE is_admin = 1").fetchone()[0] > 0
        if has_admin and not force:
            c.execute("DELETE FROM settings WHERE key IN ('setup_code', 'setup_totp')")
            return None
        code = "-".join(secrets.token_hex(3).upper() for _ in range(3))
        c.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('setup_code', ?)", (token_hash(code),))
        c.execute("DELETE FROM settings WHERE key = 'setup_totp'")
    path = os.path.join(data_dir(), "setup-code.txt")
    try:
        with open(path, "w") as fh:
            fh.write(code + "\n")
        os.chmod(path, 0o600)
    except OSError:
        pass
    print("=" * 64)
    print("StreamDock Sync – Einrichtungscode für die Weboberfläche: %s" % code)
    print("(gespeichert in %s, wird nach der Einrichtung gelöscht)" % path)
    print("=" * 64, flush=True)
    return code


@asynccontextmanager
async def lifespan(_app):
    db.init(os.environ.get("STREAMDOCK_DB", "/data/streamdock.db"))
    if not setting_has_admin():
        c = db.connect()
        try:
            existing = setting(c, "setup_code")
        finally:
            c.close()
        if existing is None or not os.path.exists(os.path.join(data_dir(), "setup-code.txt")):
            ensure_setup_code()
    epg.start()
    updates.start()
    abo.start()
    yield


def setting_has_admin() -> bool:
    c = db.connect()
    try:
        return c.execute("SELECT COUNT(*) FROM users WHERE is_admin = 1").fetchone()[0] > 0
    finally:
        c.close()


app = FastAPI(title="StreamDock Sync", version=VERSION, lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


class _Zip(GZipMiddleware):
    """Antworten packen – Bild und Ton nicht: Das kostet nur Rechenzeit, und Abschnitte (Spulen im Film) gingen damit gar nicht."""

    async def __call__(self, scope, receive, send) -> None:
        if scope["type"] == "http" and scope["path"].startswith(("/tv/play/", "/tv/film/", "/tv/bild")):
            await self.app(scope, receive, send)
        else:
            await super().__call__(scope, receive, send)


app.add_middleware(_Zip, minimum_size=2000)

# ------------------------------------------------------------------ Modelle


class LoginIn(BaseModel):
    username: str
    password: str
    device: Optional[str] = None


class SourceIn(BaseModel):
    id: Optional[str] = Field(default=None, max_length=64)
    name: str = Field(min_length=1, max_length=80)
    type: str = Field(pattern="^(xtream|m3u)$")
    server: str = ""
    username: str = ""
    password: str = ""
    m3uUrl: str = ""


class DataIn(BaseModel):
    baseVersion: int = 0
    data: object


class RedeemIn(BaseModel):
    code: str = Field(min_length=4, max_length=20)
    device: Optional[str] = None


class PairStartIn(BaseModel):
    device: Optional[str] = None


class PairCodeIn(BaseModel):
    code: str = Field(min_length=4, max_length=20)


class PairLoginIn(BaseModel):
    code: str = Field(min_length=4, max_length=20)
    username: str
    password: str


class PasswordIn(BaseModel):
    old: str
    new: str = Field(min_length=6)
    logoutOthers: bool = False


class ResetPasswordIn(BaseModel):
    password: Optional[str] = Field(default=None, min_length=6)   # leer = Vorschlag erzeugen
    logoutDevices: bool = False


class AssignmentIn(BaseModel):
    sourceId: str
    username: str = ""
    password: str = ""
    m3uUrl: str = ""


class CrashIn(BaseModel):
    text: str = Field(max_length=40000)
    version: Optional[str] = None


class UserIn(BaseModel):
    username: Optional[str] = Field(default=None, min_length=1, max_length=60)
    password: Optional[str] = Field(default=None, min_length=6)
    displayName: Optional[str] = None
    isAdmin: Optional[bool] = None
    canAddSources: Optional[bool] = None
    disabled: Optional[bool] = None
    sourceIds: Optional[list[str]] = None
    assignments: Optional[list[AssignmentIn]] = None
    email: Optional[str] = Field(default=None, max_length=200)   # "" = löschen
    aboMail: Optional[bool] = None                                 # Abo-Erinnerung per Mail an den Benutzer
    adminLink: Optional[bool] = None                               # sieht in /tv den Link zur Verwaltung


# ------------------------------------------------------------------ Hilfsfunktionen


def user_json(u) -> dict:
    return {
        "id": u["id"], "username": u["username"], "displayName": u["display_name"] or u["username"],
        "isAdmin": bool(u["is_admin"]), "canAddSources": bool(u["can_add_sources"]), "disabled": bool(u["disabled"]),
    }


def fill_template(url: str, user: str, pw: str) -> str:
    return url.replace("{username}", user).replace("{password}", pw)


def source_json(s, user_id: Optional[int] = None) -> dict:
    keys = s.keys()
    a_user = s["a_user"] if "a_user" in keys else None
    a_pass = s["a_pass"] if "a_pass" in keys else None
    a_m3u = s["a_m3u"] if "a_m3u" in keys else None
    user = a_user or s["username"]
    pw = a_pass or s["password"]
    m3u = a_m3u or fill_template(s["m3u_url"], user, pw)
    return {
        "id": s["id"], "name": s["name"], "type": s["type"], "server": s["server"], "username": user,
        "password": pw, "m3uUrl": m3u,
        # managed = vom Admin zugewiesen -> in der App nur aktivierbar, nicht änderbar
        "managed": s["owner_id"] is None or (user_id is not None and s["owner_id"] != user_id),
        "ownerId": s["owner_id"], "updatedAt": s["updated_at"],
        # Abo gültig bis (Unix-Sekunden, None = unbekannt): eigene Zugangsdaten der Zuweisung, sonst der Anbieter
        "expiresAt": _source_expiry(s),
    }


def _source_expiry(s) -> Optional[int]:
    keys = s.keys()
    if "a_exp" in keys and (s["a_user"] or s["a_m3u"]):
        return abo.effective(s["a_exp"], s["a_exp_auto"])
    return abo.effective(s["expires_at"] if "expires_at" in keys else None, s["expires_auto"] if "expires_auto" in keys else None)


def visible_sources(c, user_id: int) -> list:
    """Eigene Anbieter + zugewiesene (Adresse vom Anbieter, Zugangsdaten aus der Zuweisung)."""
    own = c.execute("SELECT s.*, NULL AS a_user, NULL AS a_pass, NULL AS a_m3u FROM sources s WHERE s.owner_id = ?", (user_id,)).fetchall()
    assigned = c.execute(
        "SELECT s.*, a.username AS a_user, a.password AS a_pass, a.m3u_url AS a_m3u, "
        "a.expires_at AS a_exp, a.expires_auto AS a_exp_auto FROM sources s "
        "JOIN assignments a ON a.source_id = s.id WHERE a.user_id = ? AND s.owner_id IS NULL", (user_id,)).fetchall()
    return sorted(list(own) + list(assigned), key=lambda r: r["name"].lower())


def current_user(authorization: Optional[str] = Header(default=None)):
    if not authorization or not authorization.lower().startswith("bearer "):
        raise HTTPException(401, "Nicht angemeldet")
    return _session_user(authorization[7:].strip())


def _touch(sql: str, args: tuple) -> None:
    """Nebensache wie „zuletzt gesehen“: nie warten. Schreibt gerade ein großer Vorgang (TV-Programm nach einem
    Neustart), klappt es beim nächsten Mal – vorher hing hier jede Anfrage 10 s und endete mit Fehler 500."""
    c = db.connect()
    try:
        c.execute("PRAGMA busy_timeout = 300")
        c.execute(sql, args)
    except sqlite3.OperationalError:
        pass
    finally:
        c.close()


def _session_user(token: str):
    th = token_hash(token)
    c = db.connect()
    try:
        row = c.execute(
            "SELECT u.*, s.token_hash AS th, s.last_seen AS s_seen FROM sessions s JOIN users u ON u.id = s.user_id "
            "WHERE s.token_hash = ?", (th,)
        ).fetchone()
    finally:
        c.close()
    if row is None or row["disabled"] or row["is_admin"]:
        raise HTTPException(401, "Sitzung abgelaufen – bitte neu anmelden")
    t = db.now()
    if t - (row["s_seen"] or 0) >= 60:
        _touch("UPDATE sessions SET last_seen = ? WHERE token_hash = ?", (t, th))
    return row


def write_source(c, sid: str, body: SourceIn, owner_id: Optional[int], insert: bool) -> None:
    t = db.now()
    vals = (body.name.strip(), body.type, body.server.strip(), body.username.strip(), body.password, body.m3uUrl.strip())
    if insert:
        c.execute(
            "INSERT INTO sources (id, name, type, server, username, password, m3u_url, owner_id, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
            (sid,) + vals + (owner_id, t, t),
        )
    else:
        c.execute(
            "UPDATE sources SET name=?, type=?, server=?, username=?, password=?, m3u_url=?, updated_at=? WHERE id=?",
            vals + (t, sid),
        )


def new_source_id(c, wanted: Optional[str]) -> str:
    if wanted and re.match(r"^[A-Za-z0-9_-]{6,64}$", wanted):
        if c.execute("SELECT 1 FROM sources WHERE id = ?", (wanted,)).fetchone() is None:
            return wanted
    return str(uuid.uuid4())


# ------------------------------------------------------------------ Öffentlich / Konto


@app.get("/api/v1/health")
def health():
    return {"ok": True, "service": "streamdock-sync", "version": VERSION}


@app.post("/api/v1/auth/login")
def login(body: LoginIn, request: Request):
    key = "%s|%s" % (body.username.lower(), _client_ip(request) or "-")
    if throttle.blocked(key):
        raise HTTPException(429, "Zu viele Fehlversuche – bitte eine Minute warten")
    c = db.connect()
    try:
        u = c.execute("SELECT * FROM users WHERE username = ?", (body.username.strip(),)).fetchone()
    finally:
        c.close()
    if u is None or u["disabled"] or not verify_password(body.password, u["password_hash"]):
        throttle.fail(key)
        raise HTTPException(401, "Benutzername oder Passwort falsch")
    if u["is_admin"]:
        # Admin-Konten sind ausschließlich für die Weboberfläche (mit 2FA) – nie für Geräte
        throttle.fail(key)
        raise HTTPException(403, "Admin-Konten können sich nicht in der App anmelden – leg dir in der Weboberfläche einen normalen Benutzer an")
    throttle.reset(key)
    token = new_token()
    with db.tx() as c:
        c.execute(
            "INSERT INTO sessions (token_hash, user_id, device, created_at, last_seen) VALUES (?,?,?,?,?)",
            (token_hash(token), u["id"], (body.device or "")[:80], db.now(), db.now()),
        )
    return {"token": token, "user": user_json(u)}


# ------------------------------------------------------------------ Gerät hinzufügen ohne Tippen
# a) Einladung: ein angemeldetes Gerät (Handy) holt einen Code, schickt ihn mit der Server-Adresse übers Heimnetz an das
#    neue Gerät (das zeigt dafür einen QR-Code mit seiner eigenen Adresse), das neue Gerät löst ihn hier ein.
# b) Kopplung: ein neues Gerät, das den Server schon kennt (/tv), zeigt einen Code bzw. QR-Code; ein angemeldetes
#    Gerät oder der Browser des Handys (mit Benutzername/Passwort) gibt ihn frei, das neue Gerät holt die Sitzung ab.

PAIR_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"     # ohne I, O, 0, 1
PAIR_TTL = 600


def _pair_code(n: int) -> str:
    return "".join(secrets.choice(PAIR_ALPHABET) for _ in range(n))


def _norm_code(code: str) -> str:
    return "".join(ch for ch in (code or "").upper() if ch in PAIR_ALPHABET)


def _pair_cleanup(c) -> None:
    c.execute("DELETE FROM pairings WHERE expires_at < ?", (db.now(),))


def _new_session(c, user_id: int, device: str) -> str:
    token = new_token()
    c.execute("INSERT INTO sessions (token_hash, user_id, device, created_at, last_seen) VALUES (?,?,?,?,?)",
              (token_hash(token), user_id, (device or "")[:80], db.now(), db.now()))
    return token


@app.post("/api/v1/pair/invite")
def pair_invite(u=Depends(current_user)):
    """Einladung für ein neues Gerät desselben Kontos (10 Min., einmal einlösbar)."""
    with db.tx() as c:
        _pair_cleanup(c)
        code = _pair_code(8)
        c.execute("INSERT INTO pairings (code, kind, user_id, created_at, expires_at) VALUES (?,?,?,?,?)",
                  (code, "invite", u["id"], db.now(), db.now() + PAIR_TTL))
    return {"code": code, "expiresIn": PAIR_TTL}


@app.post("/api/v1/auth/redeem")
def pair_redeem(body: RedeemIn, request: Request):
    """Neues Gerät löst eine Einladung ein -> Sitzung wie nach der Anmeldung."""
    key = "redeem|%s" % (_client_ip(request) or "-")
    if throttle.blocked(key):
        raise HTTPException(429, "Zu viele Fehlversuche – bitte eine Minute warten")
    code = _norm_code(body.code)
    with db.tx() as c:
        _pair_cleanup(c)
        row = c.execute("SELECT p.*, u.disabled FROM pairings p JOIN users u ON u.id = p.user_id "
                        "WHERE p.code = ? AND p.kind = 'invite'", (code,)).fetchone()
        if row is None or row["disabled"]:
            throttle.fail(key)
            raise HTTPException(401, "Einladung ungültig oder abgelaufen – am Handy nochmal scannen")
        c.execute("DELETE FROM pairings WHERE code = ?", (code,))
        token = _new_session(c, row["user_id"], body.device or "")
        u = c.execute("SELECT * FROM users WHERE id = ?", (row["user_id"],)).fetchone()
    throttle.reset(key)
    log.info("Gerät „%s“ per Einladung bei %s angemeldet", body.device or "?", u["username"])
    return {"token": token, "user": user_json(u)}


@app.post("/api/v1/pair/start")
def pair_start(body: PairStartIn):
    """Neues Gerät (kennt den Server) wartet auf Freigabe. -> Code zum Anzeigen + Geheimnis zum Abholen."""
    secret = new_token()
    with db.tx() as c:
        _pair_cleanup(c)
        if c.execute("SELECT COUNT(*) FROM pairings WHERE kind = 'pair'").fetchone()[0] > 200:
            raise HTTPException(429, "Gerade zu viele offene Anmeldungen – bitte später nochmal")
        code = _pair_code(6)
        c.execute("INSERT INTO pairings (code, kind, secret_hash, device, created_at, expires_at) VALUES (?,?,?,?,?,?)",
                  (code, "pair", token_hash(secret), (body.device or "")[:80], db.now(), db.now() + PAIR_TTL))
    return {"code": code, "secret": secret, "expiresIn": PAIR_TTL}


@app.get("/api/v1/pair/poll")
def pair_poll(code: str, secret: str):
    """Freigegeben? Dann einmalig die Sitzung abholen."""
    code = _norm_code(code)
    with db.tx() as c:
        row = c.execute("SELECT * FROM pairings WHERE code = ? AND kind = 'pair'", (code,)).fetchone()
        if row is None or row["expires_at"] < db.now() or not hmac.compare_digest(row["secret_hash"] or "", token_hash(secret)):
            raise HTTPException(404, "Anmeldung abgelaufen – bitte neu starten")
        if not row["token"]:
            return {"status": "waiting"}
        c.execute("DELETE FROM pairings WHERE code = ?", (code,))
        u = c.execute("SELECT * FROM users WHERE id = ?", (row["user_id"],)).fetchone()
    return {"status": "done", "token": row["token"], "user": user_json(u)}


def _approve(c, code: str, user_id: int) -> str:
    row = c.execute("SELECT * FROM pairings WHERE code = ? AND kind = 'pair'", (code,)).fetchone()
    if row is None or row["expires_at"] < db.now():
        raise HTTPException(404, "Code unbekannt oder abgelaufen")
    if row["token"]:
        raise HTTPException(409, "Dieses Gerät wurde schon freigegeben")
    token = _new_session(c, user_id, row["device"] or "Fernseher")
    c.execute("UPDATE pairings SET token = ?, user_id = ? WHERE code = ?", (token, user_id, code))
    return row["device"] or "Fernseher"


@app.post("/api/v1/pair/approve")
def pair_approve(body: PairCodeIn, request: Request, u=Depends(current_user)):
    """Angemeldetes Gerät gibt ein wartendes Gerät für das eigene Konto frei."""
    key = "approve|%d" % u["id"]
    if throttle.blocked(key):
        raise HTTPException(429, "Zu viele Fehlversuche – bitte eine Minute warten")
    try:
        with db.tx() as c:
            device = _approve(c, _norm_code(body.code), u["id"])
    except HTTPException:
        throttle.fail(key)
        raise
    log.info("Gerät „%s“ von %s freigegeben", device, u["username"])
    return {"device": device}


@app.post("/api/v1/pair/login")
def pair_login(body: PairLoginIn, request: Request):
    """Freigabe im Browser des Handys (ohne App): mit Benutzername und Passwort."""
    key = "%s|%s" % (body.username.lower(), _client_ip(request) or "-")
    if throttle.blocked(key):
        raise HTTPException(429, "Zu viele Fehlversuche – bitte eine Minute warten")
    c = db.connect()
    try:
        u = c.execute("SELECT * FROM users WHERE username = ?", (body.username.strip(),)).fetchone()
    finally:
        c.close()
    if u is None or u["disabled"] or u["is_admin"] or not verify_password(body.password, u["password_hash"]):
        throttle.fail(key)
        raise HTTPException(401, "Benutzername oder Passwort falsch")
    throttle.reset(key)
    with db.tx() as c:
        device = _approve(c, _norm_code(body.code), u["id"])
    log.info("Gerät „%s“ im Browser von %s freigegeben", device, u["username"])
    return {"device": device}


@app.get("/api/v1/pair/qr.svg", include_in_schema=False)
def pair_qr(d: str):
    """QR-Code als SVG (für /tv und die Freigabe-Seite)."""
    if len(d) > 400:
        raise HTTPException(400, "zu lang")
    import segno
    buf = io.BytesIO()
    segno.make(d, error="m").save(buf, kind="svg", scale=10, border=2, dark="#000", light="#fff", xmldecl=False)
    return Response(buf.getvalue(), media_type="image/svg+xml", headers={"Cache-Control": "no-store"})


@app.get("/pair", include_in_schema=False)
def pair_page():
    """Seite hinter dem QR-Code von /tv: in der StreamDock-App bestätigen oder hier mit Benutzername/Passwort."""
    return FileResponse(os.path.join(_STATIC, "pair.html"), media_type="text/html; charset=utf-8", headers=SECURITY_HEADERS)


@app.post("/api/v1/auth/logout", status_code=204)
def logout(u=Depends(current_user)):
    with db.tx() as c:
        c.execute("DELETE FROM sessions WHERE token_hash = ?", (u["th"],))
    return Response(status_code=204)


@app.get("/api/v1/me")
def me(u=Depends(current_user)):
    c = db.connect()
    try:
        sources = [source_json(s, u["id"]) for s in visible_sources(c, u["id"])]
        data = {r["name"]: {"version": r["version"], "updatedAt": r["updated_at"]}
                for r in c.execute("SELECT name, version, updated_at FROM user_data WHERE user_id = ?", (u["id"],))}
        devices = [_device_json(r, u["th"]) for r in c.execute(
            "SELECT token_hash, device, last_seen, settings_sync FROM sessions WHERE user_id = ? ORDER BY last_seen DESC", (u["id"],))]
        s = abo.settings(c)
    finally:
        c.close()
    current = next((d for d in devices if d["current"]), None)
    user = user_json(u)
    user.update(email=u["email"] or "", aboMail=bool(u["abo_mail"]))
    return {"user": user, "sources": sources, "data": data, "device": current, "devices": devices,
            "aboMailAvailable": abo.users_can_subscribe(s)}


EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")


class AboMailIn(BaseModel):
    email: str = Field(default="", max_length=200)
    enabled: bool = False


@app.put("/api/v1/me/abo-mail")
def set_abo_mail(body: AboMailIn, u=Depends(current_user)):
    """Benutzer schaltet in der App die Mail-Erinnerung vor Abo-Ablauf ein/aus (verschickt vom Server)."""
    email = body.email.strip()
    if email and not EMAIL_RE.match(email):
        raise HTTPException(400, "Bitte eine gültige E-Mail-Adresse eingeben")
    if body.enabled and not email:
        raise HTTPException(400, "Für die Erinnerung bitte eine E-Mail-Adresse eingeben")
    with db.tx() as c:
        if body.enabled and not abo.users_can_subscribe(abo.settings(c)):
            raise HTTPException(409, "Mail-Erinnerungen sind auf diesem Server nicht eingeschaltet")
        c.execute("UPDATE users SET email = ?, abo_mail = ? WHERE id = ?", (email or None, int(body.enabled), u["id"]))
    return {"email": email, "aboMail": body.enabled}


def _device_json(r, current_th: str) -> dict:
    sync = r["settings_sync"]
    return {"id": r["token_hash"][:16], "name": r["device"] or "Gerät", "lastSeen": r["last_seen"],
            "settingsSync": None if sync is None else bool(sync), "current": r["token_hash"] == current_th}


class DeviceIn(BaseModel):
    settingsSync: bool


@app.delete("/api/v1/devices/{did}", status_code=204)
def remove_device(did: str, u=Depends(current_user)):
    """Gerät des eigenen Kontos entfernen (abmelden). Das eigene Gerät zu entfernen = abmelden."""
    if not re.match(r"^[0-9a-f]{16}$", did):
        raise HTTPException(400, "Ungültige Geräte-ID")
    with db.tx() as c:
        n = c.execute("DELETE FROM sessions WHERE user_id = ? AND substr(token_hash, 1, 16) = ?", (u["id"], did)).rowcount
    if not n:
        raise HTTPException(404, "Gerät nicht gefunden")
    return Response(status_code=204)


@app.put("/api/v1/devices/{did}")
def set_device(did: str, body: DeviceIn, u=Depends(current_user)):
    """Ein angemeldetes Gerät (auch ein anderes) zum Einstellungs-Abgleich an- oder abmelden."""
    if not re.match(r"^[0-9a-f]{16}$", did):
        raise HTTPException(400, "Ungültige Geräte-ID")
    with db.tx() as c:
        n = c.execute("UPDATE sessions SET settings_sync = ? WHERE user_id = ? AND substr(token_hash, 1, 16) = ?",
                      (int(body.settingsSync), u["id"], did)).rowcount
    if not n:
        raise HTTPException(404, "Gerät nicht gefunden")
    return {"ok": True}


@app.post("/api/v1/me/password", status_code=204)
def change_password(body: PasswordIn, u=Depends(current_user)):
    """Benutzer ändert sein Passwort selbst (App → Einstellungen → Konto). Andere Geräte bleiben angemeldet, außer gewünscht."""
    key = "pw|%d" % u["id"]
    if throttle.blocked(key):
        raise HTTPException(429, "Zu viele Fehlversuche – bitte eine Minute warten")
    if not verify_password(body.old, u["password_hash"]):
        throttle.fail(key)
        raise HTTPException(400, "Bisheriges Passwort stimmt nicht")
    throttle.reset(key)
    with db.tx() as c:
        c.execute("UPDATE users SET password_hash = ? WHERE id = ?", (hash_password(body.new), u["id"]))
        if body.logoutOthers:
            c.execute("DELETE FROM sessions WHERE user_id = ? AND token_hash != ?", (u["id"], u["th"]))
    return Response(status_code=204)


@app.post("/api/v1/sources")
def add_source(body: SourceIn, u=Depends(current_user)):
    if not u["can_add_sources"]:
        raise HTTPException(403, "Eigene Anbieter hinzufügen ist für dieses Konto nicht erlaubt")
    with db.tx() as c:
        sid = new_source_id(c, body.id)
        write_source(c, sid, body, u["id"], insert=True)
        row = c.execute("SELECT * FROM sources WHERE id = ?", (sid,)).fetchone()
    return source_json(row, u["id"])


def _own_source(c, sid: str, u):
    row = c.execute("SELECT * FROM sources WHERE id = ?", (sid,)).fetchone()
    if row is None:
        raise HTTPException(404, "Anbieter nicht gefunden")
    if row["owner_id"] != u["id"]:
        raise HTTPException(403, "Dieser Anbieter wird vom Administrator verwaltet")
    return row


@app.put("/api/v1/sources/{sid}")
def update_source(sid: str, body: SourceIn, u=Depends(current_user)):
    with db.tx() as c:
        _own_source(c, sid, u)
        write_source(c, sid, body, None, insert=False)
        row = c.execute("SELECT * FROM sources WHERE id = ?", (sid,)).fetchone()
    vod.forget(sid)
    return source_json(row, u["id"])


class ExpiryIn(BaseModel):
    expiresAt: Optional[int] = Field(default=None, ge=0)


@app.put("/api/v1/sources/{sid}/expiry")
def set_source_expiry(sid: str, body: ExpiryIn, u=Depends(current_user)):
    """Benutzer trägt ein, bis wann sein Abo läuft (eigener Anbieter bzw. eigene Zugangsdaten einer Zuweisung)."""
    with db.tx() as c:
        row = c.execute("SELECT * FROM sources WHERE id = ?", (sid,)).fetchone()
        if row is None:
            raise HTTPException(404, "Anbieter nicht gefunden")
        if row["owner_id"] == u["id"]:
            abo.set_expiry(c, "s:" + sid, body.expiresAt)
        else:
            a = c.execute("SELECT username, m3u_url FROM assignments WHERE user_id = ? AND source_id = ?", (u["id"], sid)).fetchone()
            if a is None:
                raise HTTPException(404, "Anbieter nicht gefunden")
            if not (a["username"] or a["m3u_url"]):
                raise HTTPException(403, "Dieser Zugang wird vom Administrator verwaltet")
            abo.set_expiry(c, "a:%s:%d" % (sid, u["id"]), body.expiresAt)
        src = next((s for s in visible_sources(c, u["id"]) if s["id"] == sid), None)
    return source_json(src, u["id"])


@app.delete("/api/v1/sources/{sid}", status_code=204)
def delete_source(sid: str, u=Depends(current_user)):
    with db.tx() as c:
        _own_source(c, sid, u)
        c.execute("DELETE FROM sources WHERE id = ?", (sid,))
    vod.forget(sid)
    return Response(status_code=204)


def _readable(text: str) -> str:
    """Nur lesbare Zeichen: Ältere Apps hängten bei Abstürzen im System-Code Rohdaten an den Bericht."""
    out: List[str] = []
    for ln in re.split(r"\r\n|\r|\n", text or ""):
        ln = "".join(ch for ch in ln if ch == "\t" or (ch.isprintable() and ch != "\ufffd")).rstrip()
        if ln or (out and out[-1]):
            out.append(ln)
    return "\n".join(out).strip()


@app.post("/api/v1/crash", status_code=204)
def upload_crash(body: CrashIn, u=Depends(current_user), x_device: Optional[str] = Header(default=None)):
    text = _readable(body.text)
    with db.tx() as c:
        c.execute("INSERT INTO crash_reports (user_id, device, version, text, created_at) VALUES (?,?,?,?,?)",
                  (u["id"], (x_device or "")[:80], (body.version or "")[:40], text, db.now()))
        c.execute("DELETE FROM crash_reports WHERE id NOT IN (SELECT id FROM crash_reports ORDER BY id DESC LIMIT 200)")
        s = abo.settings(c)
    if s["crash_mail"] == "1" and s["smtp_host"].strip() and s["abo_mail_to"].strip():
        user = u["display_name"] if "display_name" in u.keys() and u["display_name"] else u["username"]
        threading.Thread(target=_crash_mail, args=(s, user, (x_device or "")[:80], (body.version or "")[:40], text),
                         daemon=True).start()
    return Response(status_code=204)


_crash_mailed = [0.0]


def _crash_mail(s, user: str, device: str, version: str, text: str) -> None:
    """Neuer Absturzbericht -> Mail an den Admin (höchstens alle 10 Minuten eine, sonst Postfach voll)."""
    if time.time() - _crash_mailed[0] < 600:
        return
    _crash_mailed[0] = time.time()
    first = next((ln.strip() for ln in text.splitlines() if ln.strip()), "Absturz")
    why = next((ln[9:].strip() for ln in text.splitlines() if ln.startswith("Meldung: ")), "")      # Absturz im System-Code
    if why:
        first = why
    body = ("Neuer Absturzbericht aus einer StreamDock-App.\n\nBenutzer: %s\nGerät: %s\nVersion: %s\n\n%s\n\n"
            "Alle Berichte: Verwaltung → Fehlerberichte. Weitere Berichte in den nächsten 10 Minuten kommen ohne Mail dazu.\n"
            % (user, device or "?", version or "?", text[:8000]))
    try:
        abo.send_mail(s, "StreamDock: %s – %s (%s)" % (first[:80], user, device or "?"), body)
    except Exception as e:  # pragma: no cover - Mailserver nicht erreichbar
        log.warning("Absturz-Mail nicht verschickt: %s", e)


def _get_data(user_id: int, name: str) -> dict:
    c = db.connect()
    try:
        r = c.execute("SELECT * FROM user_data WHERE user_id = ? AND name = ?", (user_id, name)).fetchone()
    finally:
        c.close()
    if r is None:
        return {"version": 0, "data": None, "updatedAt": 0, "device": None}
    return {"version": r["version"], "data": json.loads(r["data"]), "updatedAt": r["updated_at"], "device": r["device"]}


def _put_data(user_id: int, name: str, body: DataIn, device: str):
    raw = json.dumps(body.data, ensure_ascii=False, separators=(",", ":"))
    if len(raw.encode("utf-8")) > MAX_DATA_BYTES:
        raise HTTPException(413, "Daten zu groß")
    with db.tx() as c:
        r = c.execute("SELECT version, data, updated_at, device FROM user_data WHERE user_id = ? AND name = ?",
                      (user_id, name)).fetchone()
        current = r["version"] if r else 0
        if body.baseVersion != current:
            # Ein anderes Gerät war schneller: aktuellen Stand zurückgeben, Client führt zusammen
            return JSONResponse(status_code=409, content={
                "version": current, "data": json.loads(r["data"]) if r else None,
                "updatedAt": r["updated_at"] if r else 0, "device": r["device"] if r else None,
            })
        nv = current + 1
        c.execute(
            "INSERT INTO user_data (user_id, name, version, data, device, updated_at) VALUES (?,?,?,?,?,?) "
            "ON CONFLICT(user_id, name) DO UPDATE SET version=excluded.version, data=excluded.data, "
            "device=excluded.device, updated_at=excluded.updated_at",
            (user_id, name, nv, raw, (device or "")[:80], db.now()),
        )
    return {"version": nv}


# ------------------------------------------------------------------ Fernsehprogramm (EPG)


@app.get("/api/v1/epg/info")
def epg_info(_u=Depends(current_user)):
    return {"generatedAt": epg.generated_at()}


@app.get("/api/v1/epg")
def epg_get(hours: int = 36, u=Depends(current_user)):
    """Programm für die Anbieter dieses Benutzers – kompakt (ohne Beschreibungen) und gestreamt:
    {"generatedAt": …, "items": [{"s": Quelle, "i": Stream, "p": [[Start, Ende, Titel], …]}, …]}"""
    hours = max(1, min(hours, 96))
    now = db.now()
    c = db.connect()
    try:
        ids = [r["id"] for r in visible_sources(c, u["id"])]
    finally:
        c.close()
    generated = epg.generated_at()

    def gen():
        yield '{"generatedAt":%d,"items":[' % generated
        if ids:
            cc = db.connect()
            try:
                q = ("SELECT source_id, stream_id, start, stop, title FROM epg WHERE source_id IN (%s) "
                     "AND stop > ? AND start < ? ORDER BY source_id, stream_id, start") % ",".join("?" * len(ids))
                cur_key, buf, first = None, [], True
                for r in cc.execute(q, ids + [now - 3 * 3600, now + hours * 3600]):
                    key = (r[0], r[1])
                    if key != cur_key:
                        if cur_key is not None:
                            yield ("" if first else ",") + json.dumps({"s": cur_key[0], "i": cur_key[1], "p": buf}, ensure_ascii=False, separators=(",", ":"))
                            first = False
                        cur_key, buf = key, []
                    buf.append([r[2], r[3], r[4]])
                if cur_key is not None:
                    yield ("" if first else ",") + json.dumps({"s": cur_key[0], "i": cur_key[1], "p": buf}, ensure_ascii=False, separators=(",", ":"))
            finally:
                cc.close()
        yield "]}"

    return StreamingResponse(gen(), media_type="application/json")


@app.get("/api/v1/epg/xmltv")
def epg_xmltv(token: str, hours: int = 72):
    """Programm als XMLTV für Enigma2 (EPGImport kann keine Header schicken -> Token in der Adresse).
    Kanal-Kennung: "<Stream-ID>@<Quelle>"."""
    from xml.sax.saxutils import escape, quoteattr
    u = _session_user(token)
    hours = max(1, min(hours, 120))
    now = db.now()
    c = db.connect()
    try:
        ids = [r["id"] for r in visible_sources(c, u["id"])]
    finally:
        c.close()

    def t(x: int) -> str:
        return time.strftime("%Y%m%d%H%M%S +0000", time.gmtime(x))

    def gen():
        yield '<?xml version="1.0" encoding="UTF-8"?>\n<tv generator-info-name="StreamDock">\n'
        if ids:
            cc = db.connect()
            try:
                q = ("SELECT source_id, stream_id, start, stop, title, descr FROM epg WHERE source_id IN (%s) "
                     "AND stop > ? AND start < ? ORDER BY source_id, stream_id, start") % ",".join("?" * len(ids))
                buf = []
                for r in cc.execute(q, ids + [now - 3 * 3600, now + hours * 3600]):
                    buf.append('<programme start="%s" stop="%s" channel=%s><title>%s</title>%s</programme>\n' % (
                        t(r[2]), t(r[3]), quoteattr("%s@%s" % (r[1], r[0])), escape(r[4]),
                        ("<desc>%s</desc>" % escape(r[5])) if r[5] else ""))
                    if len(buf) >= 500:
                        yield "".join(buf)
                        buf = []
                if buf:
                    yield "".join(buf)
            finally:
                cc.close()
        yield "</tv>\n"

    return StreamingResponse(gen(), media_type="application/xml")


@app.get("/api/v1/epg/detail")
def epg_detail(s: str, i: str, start: int, u=Depends(current_user)):
    """Beschreibung einer Sendung (wird erst beim Öffnen geholt – spart Speicher auf TV-Boxen)."""
    c = db.connect()
    try:
        if s not in {r["id"] for r in visible_sources(c, u["id"])}:
            raise HTTPException(404, "Nicht gefunden")
        r = c.execute("SELECT title, descr, start, stop FROM epg WHERE source_id = ? AND stream_id = ? AND start = ? LIMIT 1",
                      (s, i, start)).fetchone()
    finally:
        c.close()
    if r is None:
        raise HTTPException(404, "Nicht gefunden")
    return {"title": r[0], "desc": r[1], "start": r[2], "stop": r[3]}


@app.get("/api/v1/epg/channel")
def epg_channel(s: str, i: str, hours: int = 36, u=Depends(current_user)):
    """Programm eines Senders (mit kurzer Beschreibung) – für Boxen ohne eigenes EPG-Abbild."""
    hours = max(1, min(hours, 168))
    now = db.now()
    c = db.connect()
    try:
        if s not in {r["id"] for r in visible_sources(c, u["id"])}:
            raise HTTPException(404, "Nicht gefunden")
        rows = c.execute("SELECT start, stop, title, descr FROM epg WHERE source_id = ? AND stream_id = ? AND stop > ? "
                         "AND start < ? ORDER BY start LIMIT 400", (s, i, now, now + hours * 3600)).fetchall()
    finally:
        c.close()
    return [{"start": r[0], "stop": r[1], "title": r[2], "desc": (r[3] or "")[:400]} for r in rows]


@app.get("/api/v1/epg/channels")
def epg_channels(s: str, ids: str, hours: int = 36, u=Depends(current_user)):
    """Programm mehrerer Sender mit Beschreibung (Enigma2 schreibt es ins EPG der Box): {stream_id: [[start, stop, title, desc]]}"""
    wanted = [x for x in ids.split(",") if x][:300]
    hours = max(1, min(hours, 168))
    if not wanted:
        return {}
    now = db.now()
    c = db.connect()
    try:
        if s not in {r["id"] for r in visible_sources(c, u["id"])}:
            raise HTTPException(404, "Nicht gefunden")
        out = {}
        for k in range(0, len(wanted), 150):
            part = wanted[k:k + 150]
            rows = c.execute(("SELECT stream_id, start, stop, title, descr FROM epg WHERE source_id = ? AND stop > ? AND start < ? "
                              "AND stream_id IN (%s) ORDER BY stream_id, start") % ",".join("?" * len(part)),
                             [s, now - 3600, now + hours * 3600] + part).fetchall()
            for r in rows:
                out.setdefault(r[0], []).append([r[1], r[2], r[3], (r[4] or "")[:500]])
    finally:
        c.close()
    return out


@app.get("/api/v1/picon")
def picon(url: str, w: int = 220, h: int = 132, _u=Depends(current_user)):
    """Senderlogo als Picon (PNG, transparent) – für Enigma2-Boxen, die selbst nicht umwandeln können."""
    w, h = max(50, min(w, 800)), max(30, min(h, 480))
    try:
        png = picons.cached(os.path.join(data_dir(), "picon-cache"), url, w, h, fetcher=picons.fetch)
    except ImportError:
        raise HTTPException(501, "Pillow fehlt am Server – streamdock-sync-update ausführen")
    except picons.BadImage:
        raise HTTPException(415, "Kein lesbares Bild")
    except ValueError as e:
        raise HTTPException(400, str(e))
    except OSError:
        raise HTTPException(502, "Logo nicht erreichbar")
    return Response(png, media_type="image/png", headers={"Cache-Control": "max-age=604800"})


@app.get("/api/v1/epg/nownext")
def epg_nownext(s: str, ids: str, u=Depends(current_user)):
    """Jetzt + danach für mehrere Sender einer Quelle: {stream_id: [[start, stop, title], …]}"""
    wanted = [x for x in ids.split(",") if x][:500]
    if not wanted:
        return {}
    now = db.now()
    c = db.connect()
    try:
        if s not in {r["id"] for r in visible_sources(c, u["id"])}:
            raise HTTPException(404, "Nicht gefunden")
        out = {}
        for k in range(0, len(wanted), 250):
            part = wanted[k:k + 250]
            rows = c.execute(("SELECT stream_id, start, stop, title FROM epg WHERE source_id = ? AND stop > ? AND start < ? "
                              "AND stream_id IN (%s) ORDER BY stream_id, start") % ",".join("?" * len(part)),
                             [s, now, now + 12 * 3600] + part).fetchall()
            for r in rows:
                lst = out.setdefault(r[0], [])
                if len(lst) < 2:
                    lst.append([r[1], r[2], r[3]])
    finally:
        c.close()
    return out


@app.get("/api/v1/epg/search")
def epg_search(q: str, limit: int = 200, u=Depends(current_user)):
    """Sendungen suchen (Titel und Beschreibung) – nur was noch läuft oder kommt."""
    words = [w for w in sdcore.fold(q).split() if w]
    if not words:
        return []
    limit = max(1, min(limit, 500))
    now = db.now()
    c = db.connect()
    try:
        ids = [r["id"] for r in visible_sources(c, u["id"])]
        if not ids:
            return []
        rows = c.execute(
            ("SELECT source_id, stream_id, start, stop, title, descr FROM epg WHERE source_id IN (%s) AND stop > ? AND "
             + " AND ".join(["ft LIKE ?"] * len(words)) + " ORDER BY start LIMIT 3000") % ",".join("?" * len(ids)),
            ids + [now] + ["%" + w.replace("%", "").replace("_", "") + "%" for w in words]).fetchall()
    finally:
        c.close()
    hits = []
    for r in rows:
        t = sdcore.fold(r[4])
        score = 0 if t.startswith(words[0]) else 1 if all(w in t for w in words) else 2
        hits.append((score, r[2], {"s": r[0], "i": r[1], "start": r[2], "stop": r[3], "title": r[4], "desc": (r[5] or "")[:240]}))
    hits.sort(key=lambda h: (h[0], h[1]))
    return [h[2] for h in hits[:limit]]


# ------------------------------------------------------------------ App-Updates (über den eigenen Server)


@app.get("/api/v1/update/{platform}")
def update_info(platform: str, build: int = 0, _u=Depends(current_user)):
    if platform not in updates.ASSETS:
        raise HTTPException(404, "Unbekannte Plattform")
    updates.poke()
    f = updates.latest(platform)
    if f is None:
        return {"available": False, "build": 0}
    return {"available": f["build"] > build, "build": f["build"], "size": f["size"], "name": f["name"],
            "notes": updates.status().get("notes", "")}


@app.post("/api/v1/updates/notify", status_code=202)
def update_notify():
    """Vom Build (CI) nach dem Hochladen aufgerufen: neue Version sofort holen statt erst bei der nächsten Prüfung.
    Ohne Anmeldung – löst nur eine Prüfung bei GitHub aus (höchstens alle 20 s), gibt nichts preis."""
    updates.notify()
    return {"ok": True}


_UPDATE_TYPES = {".apk": "application/vnd.android.package-archive", ".msi": "application/x-msi",
                 ".deb": "application/vnd.debian.binary-package", ".ipk": "application/octet-stream"}


@app.get("/api/v1/update/{platform}/file")
def update_file(platform: str, _u=Depends(current_user)):
    f = updates.latest(platform) if platform in updates.ASSETS else None
    if f is None:
        raise HTTPException(404, "Kein Update vorhanden")
    ext = os.path.splitext(f["path"])[1]
    # bereits komprimiert -> nicht noch einmal durch gzip schicken
    return FileResponse(f["path"], media_type=_UPDATE_TYPES.get(ext, "application/octet-stream"), filename=f["name"],
                        headers={"Content-Encoding": "identity"})


@app.get("/api/v1/data/{name}")
def get_data(name: str, u=Depends(current_user)):
    if not DATA_NAME.match(name):
        raise HTTPException(400, "Ungültiger Name")
    return _get_data(u["id"], name)


@app.put("/api/v1/data/{name}")
def put_data(name: str, body: DataIn, u=Depends(current_user), x_device: Optional[str] = Header(default=None)):
    if not DATA_NAME.match(name):
        raise HTTPException(400, "Ungültiger Name")
    return _put_data(u["id"], name, body, x_device or "")


# ------------------------------------------------------------------ Admin (nur Weboberfläche)
#
# Sicherheitsmodell:
#  - Erreichbar nur aus erlaubten Netzen (Standard: private Netze/VPN), auch hinter einem Reverse-Proxy.
#  - Erster Admin nur mit Einrichtungscode, der ausschließlich auf der Server-Konsole steht.
#  - Login = Passwort + 6-stelliger Code aus einer Authenticator-App (TOTP), Codes nicht wiederverwendbar.
#  - Sitzung als HttpOnly-/SameSite=Strict-Cookie, 2 h Leerlauf / 12 h maximal, zusätzlich CSRF-Header nötig.
#  - Admin-Konten können sich NICHT in der App anmelden, Geräte-Tokens haben keinen Admin-Zugriff.


def _client_ip(request: Request) -> str:
    peer = request.client.host if request.client else ""
    return policy.client_ip(peer, request.headers.get("x-forwarded-for"))


def _is_https(request: Request) -> bool:
    if request.url.scheme == "https":
        return True
    peer = request.client.host if request.client else ""
    return policy._in(peer, policy.proxies) and request.headers.get("x-forwarded-proto", "").lower() == "https"


PROXY_HEADERS = ("x-forwarded-for", "x-real-ip", "forwarded")


def admin_anywhere() -> bool:
    """Verwaltung von überall erreichbar? (Schalter in der Verwaltung bzw. `streamdock-sync admin-access anywhere`,
    oder STREAMDOCK_ADMIN_NETWORKS=* in /etc/streamdock-sync.env) – Passwort + 2FA schützen weiterhin."""
    if policy.allow_all:
        return True
    c = db.connect()
    try:
        return setting(c, "admin_anywhere") == "1"
    finally:
        c.close()


def _home_problem(request: Request) -> Optional[str]:
    """None = Anfrage kommt aus dem Heimnetz (bzw. über einen eingetragenen Proxy von dort), sonst der Grund."""
    peer = request.client.host if request.client else ""
    # Kommt die Anfrage über einen Reverse-Proxy, der NICHT als vertrauenswürdig eingetragen ist,
    # wäre die echte Herkunft unbekannt (der Proxy sitzt ja im Heimnetz) -> nicht als Heimnetz werten.
    if any(h in request.headers for h in PROXY_HEADERS) and not policy._in(peer, policy.proxies):
        return "Die Verwaltung ist über diesen Proxy nicht erreichbar (STREAMDOCK_TRUSTED_PROXIES setzen oder direkt im Heimnetz öffnen)"
    if not policy.admin_allowed(_client_ip(request)):
        return "Die Verwaltung ist von dieser Adresse aus nicht erreichbar"
    return None


def admin_network(request: Request) -> str:
    if not admin_anywhere():
        problem = _home_problem(request)
        if problem:
            raise HTTPException(403, problem)
    return _client_ip(request)


def admin_user(request: Request, ip: str = Depends(admin_network)):
    if request.method not in ("GET", "HEAD") and request.headers.get("x-streamdock-admin") != "1":
        raise HTTPException(403, "Ungültige Anfrage")       # CSRF-Schutz
    token = request.cookies.get(ADMIN_COOKIE)
    if not token:
        raise HTTPException(401, "Nicht angemeldet")
    th = token_hash(token)
    t = db.now()
    c = db.connect()
    try:
        row = c.execute(
            "SELECT u.*, s.token_hash AS th, s.created_at AS s_created, s.last_seen AS s_seen, s.ip AS s_ip FROM admin_sessions s "
            "JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?", (th,)).fetchone()
    finally:
        c.close()
    if row is None or not row["is_admin"] or row["disabled"] or t - row["s_seen"] > ADMIN_IDLE or t - row["s_created"] > ADMIN_MAX:
        _touch("DELETE FROM admin_sessions WHERE token_hash = ?", (th,))
        raise HTTPException(401, "Sitzung abgelaufen – bitte neu anmelden")
    if t - row["s_seen"] >= 30 or row["s_ip"] != ip:
        _touch("UPDATE admin_sessions SET last_seen = ?, ip = ? WHERE token_hash = ?", (t, ip, th))
    return row


def _start_admin_session(response: Response, request: Request, user_id: int, ip: str) -> None:
    token = new_token()
    with db.tx() as c:
        c.execute("DELETE FROM admin_sessions WHERE last_seen < ?", (db.now() - ADMIN_MAX,))
        c.execute("INSERT INTO admin_sessions (token_hash, user_id, ip, created_at, last_seen) VALUES (?,?,?,?,?)",
                  (token_hash(token), user_id, ip, db.now(), db.now()))
    response.set_cookie(ADMIN_COOKIE, token, max_age=ADMIN_MAX, httponly=True, samesite="strict",
                        secure=_is_https(request), path="/")


class SetupStartIn(BaseModel):
    setupCode: str


class SetupFinishIn(BaseModel):
    setupCode: str
    username: str = Field(min_length=3, max_length=60)
    password: str = Field(min_length=10)
    code: str


class AdminLoginIn(BaseModel):
    username: str
    password: str
    code: str


class AdminPasswordIn(BaseModel):
    old: str
    new: str = Field(min_length=10)
    code: str


def _check_setup_code(c, code: str, ip: str) -> None:
    stored = setting(c, "setup_code")
    if admin_throttle.blocked("setup|" + ip):
        raise HTTPException(429, "Zu viele Fehlversuche – bitte 15 Minuten warten")
    if stored is None or not secrets.compare_digest(stored, token_hash(code.strip().upper())):
        admin_throttle.fail("setup|" + ip)
        raise HTTPException(403, "Einrichtungscode ist falsch")


@app.get("/api/admin/state")
def admin_state(request: Request, ip: str = Depends(admin_network)):
    setup = not setting_has_admin()
    user = None
    if not setup and request.cookies.get(ADMIN_COOKIE):
        try:
            user = user_json(admin_user(request, ip))
        except HTTPException:
            user = None
    return {"setupRequired": setup, "user": user, "version": VERSION}


@app.post("/api/admin/setup/start")
def admin_setup_start(body: SetupStartIn, ip: str = Depends(admin_network)):
    with db.tx() as c:
        if c.execute("SELECT COUNT(*) FROM users WHERE is_admin = 1").fetchone()[0] > 0:
            raise HTTPException(409, "Es gibt bereits einen Administrator")
        _check_setup_code(c, body.setupCode, ip)
        secret = new_totp_secret()
        c.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('setup_totp', ?)", (secret,))
    return {"secret": secret, "uri": otpauth_uri(secret, "admin")}


@app.post("/api/admin/setup/finish")
def admin_setup_finish(body: SetupFinishIn, request: Request, response: Response, ip: str = Depends(admin_network)):
    with db.tx() as c:
        if c.execute("SELECT COUNT(*) FROM users WHERE is_admin = 1").fetchone()[0] > 0:
            raise HTTPException(409, "Es gibt bereits einen Administrator")
        _check_setup_code(c, body.setupCode, ip)
        secret = setting(c, "setup_totp")
        step = verify_totp(secret or "", body.code)
        if not secret or not step:
            raise HTTPException(400, "Der 6-stellige Code passt nicht – Uhrzeit am Handy prüfen und neu versuchen")
        if c.execute("SELECT 1 FROM users WHERE username = ?", (body.username.strip(),)).fetchone():
            raise HTTPException(409, "Benutzername ist schon vergeben")
        cur = c.execute(
            "INSERT INTO users (username, display_name, password_hash, is_admin, can_add_sources, totp_secret, totp_last_step, created_at) "
            "VALUES (?,?,?,1,0,?,?,?)",
            (body.username.strip(), "Administrator", hash_password(body.password), secret, step, db.now()),
        )
        uid = cur.lastrowid
        c.execute("DELETE FROM settings WHERE key IN ('setup_code', 'setup_totp')")
    try:
        os.remove(os.path.join(data_dir(), "setup-code.txt"))
    except OSError:
        pass
    _start_admin_session(response, request, uid, ip)
    return {"ok": True}


@app.post("/api/admin/login")
def admin_login(body: AdminLoginIn, request: Request, response: Response, ip: str = Depends(admin_network)):
    keys = ("ip|" + ip, "user|" + body.username.strip().lower())
    if any(admin_throttle.blocked(k) for k in keys):
        raise HTTPException(429, "Zu viele Fehlversuche – bitte 15 Minuten warten")
    c = db.connect()
    try:
        u = c.execute("SELECT * FROM users WHERE username = ? AND is_admin = 1", (body.username.strip(),)).fetchone()
    finally:
        c.close()
    ok = u is not None and not u["disabled"] and verify_password(body.password, u["password_hash"])
    step = verify_totp(u["totp_secret"], body.code, u["totp_last_step"]) if ok and u["totp_secret"] else 0
    if not ok or not step:
        for k in keys:
            admin_throttle.fail(k)
        raise HTTPException(401, "Anmeldung fehlgeschlagen – Benutzer, Passwort oder Code falsch")
    for k in keys:
        admin_throttle.reset(k)
    with db.tx() as c:
        c.execute("UPDATE users SET totp_last_step = ? WHERE id = ?", (step, u["id"]))
    _start_admin_session(response, request, u["id"], ip)
    return {"user": user_json(u)}


@app.post("/api/admin/logout", status_code=204)
def admin_logout(request: Request, response: Response, a=Depends(admin_user)):
    with db.tx() as c:
        c.execute("DELETE FROM admin_sessions WHERE token_hash = ?", (a["th"],))
    response.delete_cookie(ADMIN_COOKIE, path="/")
    response.status_code = 204
    return response


@app.post("/api/admin/password", status_code=204)
def admin_password(body: AdminPasswordIn, a=Depends(admin_user)):
    step = verify_totp(a["totp_secret"] or "", body.code, a["totp_last_step"])
    if not verify_password(body.old, a["password_hash"]) or not step:
        raise HTTPException(400, "Altes Passwort oder Code falsch")
    with db.tx() as c:
        c.execute("UPDATE users SET password_hash = ?, totp_last_step = ? WHERE id = ?", (hash_password(body.new), step, a["id"]))
        c.execute("DELETE FROM admin_sessions WHERE user_id = ? AND token_hash != ?", (a["id"], a["th"]))
    return Response(status_code=204)


def _user_full(c, row) -> dict:
    j = user_json(row)
    rows = c.execute("SELECT source_id, username, password, m3u_url FROM assignments WHERE user_id = ?", (row["id"],)).fetchall()
    j["sourceIds"] = [r[0] for r in rows]
    j["assignments"] = [{"sourceId": r[0], "username": r[1], "password": r[2], "m3uUrl": r[3]} for r in rows]
    j["ownSources"] = c.execute("SELECT COUNT(*) FROM sources WHERE owner_id = ?", (row["id"],)).fetchone()[0]
    j["email"] = row["email"] if "email" in row.keys() else None
    j["aboMail"] = bool(row["abo_mail"]) if "abo_mail" in row.keys() else False
    j["adminLink"] = bool(row["admin_link"]) if "admin_link" in row.keys() else False
    # Abo je zugewiesenem Anbieter: eigene Zugangsdaten -> Ablauf der Zuweisung, sonst der Zugang am Anbieter
    warn = abo.public_settings(c)["warnDays"]
    j["abos"] = {}
    for a in c.execute("SELECT a.source_id, a.username, a.m3u_url, a.expires_at, a.expires_auto, s.expires_at AS s_exp, "
                       "s.expires_auto AS s_auto FROM assignments a JOIN sources s ON s.id = a.source_id WHERE a.user_id = ?", (row["id"],)):
        own = a["username"] or a["m3u_url"]
        exp = abo.effective(a["expires_at"], a["expires_auto"]) if own else abo.effective(a["s_exp"], a["s_auto"])
        j["abos"][a["source_id"]] = abo.state(exp, warn)
    j["createdAt"] = row["created_at"]
    j["lastSeen"] = c.execute("SELECT MAX(last_seen) FROM sessions WHERE user_id = ?", (row["id"],)).fetchone()[0]
    j["devices"] = c.execute("SELECT COUNT(*) FROM sessions WHERE user_id = ?", (row["id"],)).fetchone()[0]
    return j


def _set_assignments(c, user_id: int, ids: list[str]) -> None:
    """Nur Liste von Anbietern (ohne Zugangsdaten): bestehende Zugangsdaten bleiben erhalten."""
    keep = {r[0]: (r[1], r[2], r[3]) for r in c.execute(
        "SELECT source_id, username, password, m3u_url FROM assignments WHERE user_id = ?", (user_id,))}
    _write_assignments(c, user_id, [AssignmentIn(sourceId=i, username=keep.get(i, ("", "", ""))[0],
                                                 password=keep.get(i, ("", "", ""))[1], m3uUrl=keep.get(i, ("", "", ""))[2])
                                    for i in ids])


def _write_assignments(c, user_id: int, items: list) -> None:
    # Abo-Ende bleibt beim Bearbeiten erhalten (solange der Benutzer-Login beim Anbieter gleich bleibt)
    keep = {r["source_id"]: r for r in c.execute(
        "SELECT source_id, username, expires_at, expires_auto, expires_checked FROM assignments WHERE user_id = ?", (user_id,))}
    c.execute("DELETE FROM assignments WHERE user_id = ?", (user_id,))
    seen = set()
    for a in items:
        if a.sourceId in seen:
            continue
        seen.add(a.sourceId)
        if c.execute("SELECT 1 FROM sources WHERE id = ? AND owner_id IS NULL", (a.sourceId,)).fetchone():
            old = keep.get(a.sourceId)
            same = old is not None and (old["username"] or "") == a.username.strip()
            c.execute("INSERT INTO assignments (user_id, source_id, username, password, m3u_url, expires_at, expires_auto, expires_checked) "
                      "VALUES (?,?,?,?,?,?,?,?)",
                      (user_id, a.sourceId, a.username.strip(), a.password, a.m3uUrl.strip(),
                       old["expires_at"] if same else None, old["expires_auto"] if same else None, old["expires_checked"] if same else None))


def _plain_user(c, uid: int):
    row = c.execute("SELECT * FROM users WHERE id = ?", (uid,)).fetchone()
    if row is None or row["is_admin"]:
        raise HTTPException(404, "Benutzer nicht gefunden")
    return row


@app.get("/api/admin/users")
def admin_users(_a=Depends(admin_user)):
    c = db.connect()
    try:
        return [_user_full(c, r) for r in c.execute("SELECT * FROM users WHERE is_admin = 0 ORDER BY username COLLATE NOCASE").fetchall()]
    finally:
        c.close()


def _name_taken(c, name: str) -> bool:
    return c.execute("SELECT 1 FROM users WHERE username = ? COLLATE NOCASE", (name,)).fetchone() is not None


@app.get("/api/admin/suggest")
def admin_suggest(name: str = "", _a=Depends(admin_user)):
    """Vorschlag für Benutzername (aus dem Anzeigenamen bzw. Tier + Zahl) und Passwort."""
    c = db.connect()
    try:
        return {"username": gen.username(name, lambda n: _name_taken(c, n)), "password": gen.password()}
    finally:
        c.close()


@app.post("/api/admin/users")
def admin_create_user(body: UserIn, _a=Depends(admin_user)):
    """Benutzername bzw. Passwort leer → wird erzeugt. Die Antwort enthält das Passwort (nur dieses eine Mal)."""
    with db.tx() as c:
        name = (body.username or "").strip() or gen.username(body.displayName or "", lambda n: _name_taken(c, n))
        password = body.password or gen.password()
        if _name_taken(c, name):
            raise HTTPException(409, "Benutzername ist schon vergeben")
        cur = c.execute(
            "INSERT INTO users (username, display_name, password_hash, is_admin, can_add_sources, disabled, created_at) VALUES (?,?,?,0,?,?,?)",
            (name, body.displayName, hash_password(password),
             int(body.canAddSources if body.canAddSources is not None else True), int(bool(body.disabled)), db.now()),
        )
        if body.email is not None:
            c.execute("UPDATE users SET email = ? WHERE id = ?", (body.email.strip() or None, cur.lastrowid))
        if body.aboMail is not None:
            c.execute("UPDATE users SET abo_mail = ? WHERE id = ?", (int(body.aboMail), cur.lastrowid))
        if body.adminLink is not None:
            c.execute("UPDATE users SET admin_link = ? WHERE id = ?", (int(body.adminLink), cur.lastrowid))
        if body.assignments is not None:
            _write_assignments(c, cur.lastrowid, body.assignments)
        elif body.sourceIds is not None:
            _set_assignments(c, cur.lastrowid, body.sourceIds)
        out = _user_full(c, c.execute("SELECT * FROM users WHERE id = ?", (cur.lastrowid,)).fetchone())
        out["password"] = password
        return out


@app.post("/api/admin/users/{uid}/password")
def admin_reset_password(uid: int, body: ResetPasswordIn, _a=Depends(admin_user)):
    """Passwort zurücksetzen: neues (erzeugtes) Passwort, einmal in der Antwort. Geräte bleiben angemeldet, außer gewünscht."""
    password = body.password or gen.password()
    with db.tx() as c:
        row = _plain_user(c, uid)
        c.execute("UPDATE users SET password_hash = ? WHERE id = ?", (hash_password(password), uid))
        if body.logoutDevices:
            c.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
    log.info("Passwort von %s zurückgesetzt%s", row["username"], " (Geräte abgemeldet)" if body.logoutDevices else "")
    return {"username": row["username"], "password": password}


@app.put("/api/admin/users/{uid}")
def admin_update_user(uid: int, body: UserIn, _a=Depends(admin_user)):
    with db.tx() as c:
        row = _plain_user(c, uid)
        if body.username and body.username.strip().lower() != row["username"].lower():
            if c.execute("SELECT 1 FROM users WHERE username = ?", (body.username.strip(),)).fetchone():
                raise HTTPException(409, "Benutzername ist schon vergeben")
            c.execute("UPDATE users SET username = ? WHERE id = ?", (body.username.strip(), uid))
        if body.password:
            c.execute("UPDATE users SET password_hash = ? WHERE id = ?", (hash_password(body.password), uid))
            c.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
        for field, col in (("displayName", "display_name"), ("canAddSources", "can_add_sources"), ("disabled", "disabled")):
            v = getattr(body, field)
            if v is not None:
                c.execute("UPDATE users SET %s = ? WHERE id = ?" % col, (int(v) if isinstance(v, bool) else v, uid))
        if body.disabled:
            c.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
        if body.email is not None:
            c.execute("UPDATE users SET email = ? WHERE id = ?", (body.email.strip() or None, uid))
        if body.aboMail is not None:
            c.execute("UPDATE users SET abo_mail = ? WHERE id = ?", (int(body.aboMail), uid))
        if body.adminLink is not None:
            c.execute("UPDATE users SET admin_link = ? WHERE id = ?", (int(body.adminLink), uid))
        if body.assignments is not None:
            _write_assignments(c, uid, body.assignments)
        elif body.sourceIds is not None:
            _set_assignments(c, uid, body.sourceIds)
        return _user_full(c, c.execute("SELECT * FROM users WHERE id = ?", (uid,)).fetchone())


@app.get("/api/admin/users/{uid}/devices")
def admin_user_devices(uid: int, _a=Depends(admin_user)):
    c = db.connect()
    try:
        _plain_user(c, uid)
        return [_device_json(r, "") for r in c.execute(
            "SELECT token_hash, device, last_seen, settings_sync FROM sessions WHERE user_id = ? ORDER BY last_seen DESC", (uid,))]
    finally:
        c.close()


@app.delete("/api/admin/users/{uid}/devices/{did}", status_code=204)
def admin_remove_device(uid: int, did: str, _a=Depends(admin_user)):
    if not re.match(r"^[0-9a-f]{16}$", did):
        raise HTTPException(400, "Ungültige Geräte-ID")
    with db.tx() as c:
        _plain_user(c, uid)
        c.execute("DELETE FROM sessions WHERE user_id = ? AND substr(token_hash, 1, 16) = ?", (uid, did))
    return Response(status_code=204)


@app.post("/api/admin/users/{uid}/logout-devices", status_code=204)
def admin_logout_devices(uid: int, _a=Depends(admin_user)):
    with db.tx() as c:
        _plain_user(c, uid)
        c.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
    return Response(status_code=204)


@app.delete("/api/admin/users/{uid}", status_code=204)
def admin_delete_user(uid: int, _a=Depends(admin_user)):
    with db.tx() as c:
        _plain_user(c, uid)
        c.execute("DELETE FROM users WHERE id = ?", (uid,))
    return Response(status_code=204)


@app.get("/api/admin/users/{uid}/favorites")
def admin_get_favorites(uid: int, _a=Depends(admin_user)):
    c = db.connect()
    try:
        _plain_user(c, uid)
    finally:
        c.close()
    return _get_data(uid, "favorites")


@app.put("/api/admin/users/{uid}/favorites")
def admin_put_favorites(uid: int, body: DataIn, _a=Depends(admin_user)):
    c = db.connect()
    try:
        _plain_user(c, uid)
    finally:
        c.close()
    return _put_data(uid, "favorites", body, "Verwaltung")


@app.get("/api/admin/sources")
def admin_sources(_a=Depends(admin_user)):
    c = db.connect()
    try:
        out = []
        for s in c.execute("SELECT s.*, u.username AS owner FROM sources s LEFT JOIN users u ON u.id = s.owner_id ORDER BY s.name COLLATE NOCASE"):
            j = source_json(s)
            j["username"], j["password"] = s["username"], s["password"]   # Rohwerte (Altbestand/Standard)
            j["m3uUrl"] = s["m3u_url"]
            j["owner"] = s["owner"]
            j["users"] = [r[0] for r in c.execute(
                "SELECT u.username FROM assignments a JOIN users u ON u.id = a.user_id WHERE a.source_id = ? ORDER BY u.username",
                (s["id"],))]
            out.append(j)
        return out
    finally:
        c.close()


@app.post("/api/admin/sources")
def admin_create_source(body: SourceIn, _a=Depends(admin_user)):
    with db.tx() as c:
        sid = new_source_id(c, body.id)
        write_source(c, sid, body, None, insert=True)
        return source_json(c.execute("SELECT * FROM sources WHERE id = ?", (sid,)).fetchone())


@app.put("/api/admin/sources/{sid}")
def admin_update_source(sid: str, body: SourceIn, _a=Depends(admin_user)):
    with db.tx() as c:
        if c.execute("SELECT 1 FROM sources WHERE id = ?", (sid,)).fetchone() is None:
            raise HTTPException(404, "Anbieter nicht gefunden")
        write_source(c, sid, body, None, insert=False)
        out = source_json(c.execute("SELECT * FROM sources WHERE id = ?", (sid,)).fetchone())
    vod.forget(sid)
    return out


@app.delete("/api/admin/sources/{sid}", status_code=204)
def admin_delete_source(sid: str, _a=Depends(admin_user)):
    with db.tx() as c:
        c.execute("DELETE FROM sources WHERE id = ?", (sid,))
    vod.forget(sid)
    return Response(status_code=204)


# ------------------------------------------------------------------ Verwaltung: Abos (Ablaufdatum, Erinnerung per Mail)


class AboSettingsIn(BaseModel):
    warnDays: int = Field(default=30, ge=1, le=365)
    remindDays: int = Field(default=7, ge=0, le=365)
    mail: bool = False
    mailTo: str = Field(default="", max_length=200)
    auto: bool = True
    mailUsers: bool = False
    crashMail: bool = True
    smtpHost: str = Field(default="", max_length=200)
    smtpPort: int = Field(default=587, ge=1, le=65535)
    smtpSecurity: str = Field(default="starttls", pattern="^(starttls|ssl|none)$")
    smtpUser: str = Field(default="", max_length=200)
    smtpPassword: Optional[str] = Field(default=None, max_length=500)   # None/leer = unverändert
    clearSmtpPassword: bool = False
    smtpFrom: str = Field(default="", max_length=200)
    smtpTlsName: str = Field(default="", max_length=200)


class AboEntryIn(BaseModel):
    ref: str = Field(min_length=3, max_length=200)
    expiresAt: Optional[int] = Field(default=None, ge=0)


@app.get("/api/admin/abo")
def admin_abo(_a=Depends(admin_user)):
    c = db.connect()
    try:
        st = abo.public_settings(c)
        return {"settings": st, "entries": abo.entries(c, st["warnDays"])}
    finally:
        c.close()


@app.put("/api/admin/abo/settings")
def admin_abo_settings(body: AboSettingsIn, _a=Depends(admin_user)):
    vals = {
        "abo_warn_days": body.warnDays, "abo_remind_days": body.remindDays, "abo_mail": "1" if body.mail else "0",
        "abo_mail_to": body.mailTo.strip(), "abo_auto": "1" if body.auto else "0",
        "abo_mail_users": "1" if body.mailUsers else "0", "crash_mail": "1" if body.crashMail else "0",
        "smtp_host": body.smtpHost.strip(),
        "smtp_port": body.smtpPort, "smtp_security": body.smtpSecurity, "smtp_user": body.smtpUser.strip(),
        "smtp_from": body.smtpFrom.strip(), "smtp_tls_name": body.smtpTlsName.strip(),
    }
    if body.clearSmtpPassword:
        vals["smtp_password"] = ""
    elif body.smtpPassword:
        vals["smtp_password"] = body.smtpPassword
    with db.tx() as c:
        abo.save_settings(c, vals)
    return admin_abo()


@app.put("/api/admin/abo/entry")
def admin_abo_entry(body: AboEntryIn, _a=Depends(admin_user)):
    with db.tx() as c:
        if not abo.set_expiry(c, body.ref, body.expiresAt):
            raise HTTPException(404, "Zugang nicht gefunden")
    return admin_abo()


@app.post("/api/admin/abo/test-mail")
def admin_abo_test_mail(_a=Depends(admin_user)):
    c = db.connect()
    try:
        s = abo.settings(c)
    finally:
        c.close()
    try:
        abo.send_mail(s, "StreamDock: Test-Mail", "Die Abo-Erinnerungen von StreamDock Sync kommen an.\n\nStreamDock Sync")
    except Exception as e:
        raise HTTPException(400, "Mail nicht verschickt: " + abo.explain(e, s))
    return {"ok": True}


@app.post("/api/admin/abo/refresh")
def admin_abo_refresh(_a=Depends(admin_user)):
    """Ablaufdatum jetzt bei allen Xtream-Anbietern abfragen."""
    res = abo.refresh_from_providers(force=True)
    out = admin_abo()
    out["refresh"] = res
    return out


# ------------------------------------------------------------------ Verwaltung: Anbieter mehreren Benutzern zuweisen


class SourceUserIn(BaseModel):
    userId: int
    username: str = ""
    password: str = ""
    m3uUrl: str = ""


class SourceUsersIn(BaseModel):
    items: List[SourceUserIn]


@app.get("/api/admin/sources/{sid}/users")
def admin_source_users(sid: str, _a=Depends(admin_user)):
    """Alle Benutzer mit ihrer Zuweisung (und den eigenen Zugangsdaten) für diesen Anbieter."""
    c = db.connect()
    try:
        if c.execute("SELECT 1 FROM sources WHERE id = ? AND owner_id IS NULL", (sid,)).fetchone() is None:
            raise HTTPException(404, "Anbieter nicht gefunden")
        out = []
        for u in c.execute("SELECT id, username, display_name FROM users WHERE is_admin = 0 ORDER BY username COLLATE NOCASE"):
            a = c.execute("SELECT username, password, m3u_url FROM assignments WHERE user_id = ? AND source_id = ?", (u["id"], sid)).fetchone()
            out.append({"userId": u["id"], "user": u["username"], "displayName": u["display_name"], "assigned": a is not None,
                        "username": a[0] if a else "", "password": a[1] if a else "", "m3uUrl": a[2] if a else ""})
        return out
    finally:
        c.close()


@app.put("/api/admin/sources/{sid}/users")
def admin_set_source_users(sid: str, body: SourceUsersIn, _a=Depends(admin_user)):
    """Zuweisungen dieses Anbieters setzen: genannte Benutzer (mit ihren Zugangsdaten) bekommen ihn, alle anderen nicht."""
    with db.tx() as c:
        if c.execute("SELECT 1 FROM sources WHERE id = ? AND owner_id IS NULL", (sid,)).fetchone() is None:
            raise HTTPException(404, "Anbieter nicht gefunden")
        plain = {r[0] for r in c.execute("SELECT id FROM users WHERE is_admin = 0")}
        keep = set()
        for it in body.items:
            if it.userId not in plain or it.userId in keep:
                continue
            keep.add(it.userId)
            # Anderer Zugang beim Anbieter: Das bisherige Abo-Ende gilt für den nicht mehr
            same = "CASE WHEN assignments.username = excluded.username THEN assignments.%s END"
            c.execute("INSERT INTO assignments (user_id, source_id, username, password, m3u_url) VALUES (?,?,?,?,?) "
                      "ON CONFLICT(user_id, source_id) DO UPDATE SET expires_at = " + same % "expires_at" + ", expires_auto = " +
                      same % "expires_auto" + ", expires_checked = " + same % "expires_checked" + ", username = excluded.username, "
                      "password = excluded.password, m3u_url = excluded.m3u_url", (it.userId, sid, it.username.strip(), it.password, it.m3uUrl.strip()))
        for (uid,) in c.execute("SELECT user_id FROM assignments WHERE source_id = ?", (sid,)).fetchall():
            if uid not in keep:
                c.execute("DELETE FROM assignments WHERE user_id = ? AND source_id = ?", (uid, sid))
    return admin_source_users(sid)


# ------------------------------------------------------------------ Verwaltung: gemeinsame Senderlisten
# Der Admin stellt eine Liste einmal zusammen (z. B. „NFL“) und ordnet sie Benutzern zu. Bei jedem erscheint sie als
# Favoriten-Gruppe; die Sender ordnet jedes Gerät wie gewohnt seinem eigenen Anbieter-Zugang zu. Einträge der Liste
# haben beim Benutzer die Kennung „sl:<Liste>:<Eintrag>“ und werden bei jeder Änderung der Liste neu geschrieben.

SHARED_PREFIX = "sl:"
MAX_LIST_ENTRIES = 2000
_ENTRY_KEYS = ("id", "kind", "label", "anchorKey", "slotKey", "epgId", "categoryKey", "quality", "lastStreamId", "lastSource",
               "source")     # source: nur Anzeige in der Verwaltung (Anbieter · Kategorie)


class SharedListIn(BaseModel):
    name: str
    entries: List[dict] = []
    sortedAz: bool = False
    userIds: List[int] = []


def _clean_entries(entries: List[dict]) -> List[dict]:
    out, seen = [], set()
    for e in entries[:MAX_LIST_ENTRIES]:
        if not isinstance(e, dict) or not str(e.get("label") or "").strip():
            continue
        eid = str(e.get("id") or "").strip()[:64] or secrets.token_hex(8)
        if eid in seen or ":" in eid:
            eid = secrets.token_hex(8)
        seen.add(eid)
        d = {k: e.get(k) for k in _ENTRY_KEYS}
        d["id"], d["kind"] = eid, (e.get("kind") or "LIVE")
        d["label"] = str(e["label"]).strip()[:200]
        d["anchorKey"] = str(e.get("anchorKey") or "")[:200]
        d["quality"] = e.get("quality") or "UNKNOWN"
        out.append(d)
    return out


def _list_json(c, r, full: bool = False) -> dict:
    entries = json.loads(r["entries"] or "[]")
    j = {"id": r["id"], "name": r["name"], "count": len(entries), "sortedAz": bool(r["sorted_az"]), "updatedAt": r["updated_at"],
         "userIds": [x[0] for x in c.execute("SELECT user_id FROM shared_list_users WHERE list_id = ?", (r["id"],))]}
    if full:
        j["entries"] = entries
    return j


def _materialize(data: Optional[dict], lid: str, name: Optional[str], entries: List[dict], sorted_az: bool, old_group: str) -> dict:
    """Liste in die Favoriten eines Benutzers schreiben (name=None: Liste dort entfernen)."""
    d = dict(data) if isinstance(data, dict) else {}
    d.setdefault("version", 1)
    prefix = "%s%s:" % (SHARED_PREFIX, lid)
    favs = [f for f in (d.get("favorites") or []) if isinstance(f, dict) and not str(f.get("id", "")).startswith(prefix)]
    groups = [g for g in (d.get("groups") or []) if isinstance(g, str)] or ["Favoriten"]
    flags = {k: [g for g in (d.get(k) or []) if isinstance(g, str)] for k in ("customOrder", "hiddenGroups", "adultGroups")}

    def drop_if_empty(g):
        if g and g in groups and not any(f.get("group") == g for f in favs) and len(groups) > 1:
            groups.remove(g)
            for k in flags:
                flags[k] = [x for x in flags[k] if x != g]

    if old_group and old_group != name:
        drop_if_empty(old_group)
    if name:
        if name not in groups:
            groups.append(name)
        for i, e in enumerate(entries):
            f = {k: v for k, v in e.items() if k != "source"}
            f["id"], f["group"], f["position"], f["presetId"] = prefix + e["id"], name, i, None
            favs.append(f)
        flags["customOrder"] = [g for g in flags["customOrder"] if g != name] + ([] if sorted_az else [name])
    d["favorites"], d["groups"] = favs, groups
    d.update(flags)
    d.setdefault("smartLists", [])
    return d


def _apply_list(c, lid: str, name: Optional[str], entries: List[dict], sorted_az: bool, user_ids: List[int]) -> List[str]:
    """Liste bei den Benutzern anlegen/aktualisieren bzw. bei nicht mehr zugeordneten entfernen. Gibt Probleme zurück."""
    problems = []
    plain = {r[0]: r[1] for r in c.execute("SELECT id, username FROM users WHERE is_admin = 0")}
    want = [u for u in dict.fromkeys(user_ids) if u in plain]
    before = {r[0]: r[1] for r in c.execute("SELECT user_id, group_name FROM shared_list_users WHERE list_id = ?", (lid,))}
    for uid in set(before) | set(want):
        assigned = uid in want and name is not None
        r = c.execute("SELECT version, data FROM user_data WHERE user_id = ? AND name = 'favorites'", (uid,)).fetchone()
        data = json.loads(r["data"]) if r else None
        new = _materialize(data, lid, name if assigned else None, entries, sorted_az, before.get(uid, ""))
        raw = json.dumps(new, ensure_ascii=False, separators=(",", ":"))
        if len(raw.encode("utf-8")) > MAX_DATA_BYTES:
            problems.append("%s: Favoriten wären zu groß" % plain.get(uid))
            continue
        if r is None or raw != r["data"]:
            c.execute("INSERT INTO user_data (user_id, name, version, data, device, updated_at) VALUES (?,?,?,?,?,?) "
                      "ON CONFLICT(user_id, name) DO UPDATE SET version = version + 1, data = excluded.data, "
                      "device = excluded.device, updated_at = excluded.updated_at",
                      (uid, "favorites", 1, raw, ("Verwaltung (Senderliste)")[:80], db.now()))
        if assigned:
            c.execute("INSERT INTO shared_list_users (list_id, user_id, group_name) VALUES (?,?,?) "
                      "ON CONFLICT(list_id, user_id) DO UPDATE SET group_name = excluded.group_name", (lid, uid, name))
        else:
            c.execute("DELETE FROM shared_list_users WHERE list_id = ? AND user_id = ?", (lid, uid))
    return problems


@app.get("/api/admin/lists")
def admin_lists(_a=Depends(admin_user)):
    c = db.connect()
    try:
        return [_list_json(c, r) for r in c.execute("SELECT * FROM shared_lists ORDER BY name COLLATE NOCASE")]
    finally:
        c.close()


@app.get("/api/admin/lists/{lid}")
def admin_list(lid: str, _a=Depends(admin_user)):
    c = db.connect()
    try:
        r = c.execute("SELECT * FROM shared_lists WHERE id = ?", (lid,)).fetchone()
        if r is None:
            raise HTTPException(404, "Senderliste nicht gefunden")
        return _list_json(c, r, full=True)
    finally:
        c.close()


def _save_list(lid: Optional[str], body: SharedListIn) -> dict:
    name = body.name.strip()[:60]
    if not name:
        raise HTTPException(400, "Name fehlt")
    entries = _clean_entries(body.entries)
    with db.tx() as c:
        if lid is None:
            lid = secrets.token_hex(6)
            c.execute("INSERT INTO shared_lists (id, name, entries, sorted_az, updated_at) VALUES (?,?,?,?,?)",
                      (lid, name, json.dumps(entries, ensure_ascii=False), int(body.sortedAz), db.now()))
        else:
            if c.execute("SELECT 1 FROM shared_lists WHERE id = ?", (lid,)).fetchone() is None:
                raise HTTPException(404, "Senderliste nicht gefunden")
            c.execute("UPDATE shared_lists SET name = ?, entries = ?, sorted_az = ?, updated_at = ? WHERE id = ?",
                      (name, json.dumps(entries, ensure_ascii=False), int(body.sortedAz), db.now(), lid))
        problems = _apply_list(c, lid, name, entries, body.sortedAz, body.userIds)
        j = _list_json(c, c.execute("SELECT * FROM shared_lists WHERE id = ?", (lid,)).fetchone(), full=True)
    j["problems"] = problems
    return j


@app.post("/api/admin/lists")
def admin_create_list(body: SharedListIn, _a=Depends(admin_user)):
    return _save_list(None, body)


@app.put("/api/admin/lists/{lid}")
def admin_update_list(lid: str, body: SharedListIn, _a=Depends(admin_user)):
    return _save_list(lid, body)


@app.delete("/api/admin/lists/{lid}", status_code=204)
def admin_delete_list(lid: str, _a=Depends(admin_user)):
    with db.tx() as c:
        r = c.execute("SELECT * FROM shared_lists WHERE id = ?", (lid,)).fetchone()
        if r is None:
            raise HTTPException(404, "Senderliste nicht gefunden")
        _apply_list(c, lid, None, [], True, [])
        c.execute("DELETE FROM shared_lists WHERE id = ?", (lid,))
    return Response(status_code=204)


# ------------------------------------------------------------------ Verwaltung: EPG & Senderlisten


class AccessIn(BaseModel):
    anywhere: bool


@app.get("/api/admin/access")
def admin_access(request: Request, _a=Depends(admin_user)):
    return {"anywhere": admin_anywhere(), "fixed": policy.allow_all, "trustedProxy": bool(policy.proxies),
            "ip": _client_ip(request), "home": _home_problem(request) is None}


@app.put("/api/admin/access")
def admin_access_put(body: AccessIn, request: Request, _a=Depends(admin_user)):
    if policy.allow_all and not body.anywhere:
        raise HTTPException(409, "In /etc/streamdock-sync.env steht STREAMDOCK_ADMIN_NETWORKS=* – dort ändern")
    if not body.anywhere and _home_problem(request):
        raise HTTPException(409, "Du bist gerade nicht im Heimnetz – „nur aus dem Heimnetz“ würde dich aussperren")
    with db.tx() as c:
        c.execute("INSERT INTO settings (key, value) VALUES ('admin_anywhere', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                  ("1" if body.anywhere else "0",))
    log.warning("Verwaltung: Zugriff %s (von %s)", "von überall" if body.anywhere else "nur aus dem Heimnetz", _client_ip(request))
    return admin_access(request)


@app.get("/api/admin/epg")
def admin_epg(_a=Depends(admin_user)):
    st = epg.status()
    st["generatedAt"] = epg.generated_at()
    c = db.connect()
    try:
        st["stored"] = c.execute("SELECT COUNT(*) FROM epg").fetchone()[0]
        st["channelCount"] = c.execute("SELECT COUNT(*) FROM channels").fetchone()[0]
    finally:
        c.close()
    return st


@app.post("/api/admin/epg/refresh", status_code=202)
def admin_epg_refresh(_a=Depends(admin_user)):
    epg.refresh_now()
    return {"ok": True}


@app.get("/api/admin/channels")
def admin_channels(q: str = "", uid: Optional[int] = None, limit: int = 60, _a=Depends(admin_user)):
    """Sender in den echten Senderlisten suchen (für den Favoriten-Editor) – mit allen Merkmalen für einen Favoriten."""
    tokens = sdcore.raw_tokens(q)
    if not tokens:
        return []
    limit = max(1, min(limit, 200))
    now = db.now()
    c = db.connect()
    try:
        if uid is not None:
            ids = [r["id"] for r in visible_sources(c, uid)]
        else:
            ids = [r[0] for r in c.execute("SELECT id FROM sources WHERE owner_id IS NULL")]
        if not ids:
            return []
        rows = c.execute(
            "SELECT ch.*, s.name AS source_name FROM channels ch JOIN sources s ON s.id = ch.source_id WHERE ch.source_id IN (%s)"
            % ",".join("?" * len(ids)), ids).fetchall()
        hits = []
        for r in rows:
            kt = r["key"].split(" ")
            ok = all(any(k == t or (i == len(tokens) - 1 and k.startswith(t)) for k in kt) for i, t in enumerate(tokens))
            if ok:
                hits.append(r)
        joined = " ".join(tokens)
        hits.sort(key=lambda r: (r["key"] != joined, not r["key"].startswith(joined), len(r["name"]), r["name"].lower()))
        out = []
        for r in hits[:limit]:
            n = sdcore.normalize(r["name"])
            cur = c.execute("SELECT title FROM epg WHERE source_id = ? AND stream_id = ? AND start <= ? AND stop > ? LIMIT 1",
                            (r["source_id"], r["stream_id"], now, now)).fetchone()
            out.append({
                "sourceId": r["source_id"], "sourceName": r["source_name"], "streamId": r["stream_id"], "name": r["name"],
                "category": r["category"], "logo": r["logo"], "epgId": r["epg_id"], "anchorKey": n.key, "slotKey": n.slot_key,
                "quality": n.quality, "categoryKey": sdcore.category_key(r["category"]), "now": cur[0] if cur else None,
            })
        return out
    finally:
        c.close()


# ------------------------------------------------------------------ Verwaltung: Updates


class TokenIn(BaseModel):
    token: str = ""


class ServerUpdateIn(BaseModel):
    auto: bool


@app.get("/api/admin/server")
def admin_server(_a=Depends(admin_user)):
    """Version des Sync-Servers und Selbst-Update (Timer im Container, siehe deploy/streamdock-sync-proxmox.sh.in)."""
    c = db.connect()
    try:
        auto = setting(c, "server_auto_update") != "0"
    finally:
        c.close()
    st = {}
    try:
        with open(os.path.join(data_dir(), "selfupdate.json"), encoding="utf-8") as fh:
            st = json.load(fh)
    except (OSError, ValueError):
        pass
    pending = os.path.exists(os.path.join(data_dir(), "update-now"))
    return {"version": VERSION, "installed": os.path.exists(SELFUPDATE_BIN), "auto": auto, "status": st, "pending": pending}


@app.put("/api/admin/server")
def admin_server_set(body: ServerUpdateIn, _a=Depends(admin_user)):
    with db.tx() as c:
        c.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('server_auto_update', ?)", ("1" if body.auto else "0",))
    return admin_server()


@app.post("/api/admin/server/update-now", status_code=202)
def admin_server_update_now(_a=Depends(admin_user)):
    """Merker-Datei anlegen – eine systemd-Path-Unit im Container startet daraufhin die Aktualisierung."""
    if not os.path.exists(SELFUPDATE_BIN):
        raise HTTPException(409, "Selbst-Update ist noch nicht eingerichtet – einmal am Proxmox-Host streamdock-sync-update ausführen")
    with open(os.path.join(data_dir(), "update-now"), "w") as fh:
        fh.write(str(db.now()))
    return admin_server()


@app.get("/api/admin/updates")
def admin_updates(_a=Depends(admin_user)):
    st = updates.status()
    for f in (st.get("files") or {}).values():
        f.pop("path", None)
    return st


@app.put("/api/admin/updates/token")
def admin_update_token(body: TokenIn, _a=Depends(admin_user)):
    updates.set_token(body.token.strip())
    updates.check_now()
    return {"ok": True}


@app.post("/api/admin/updates/check", status_code=202)
def admin_update_check(_a=Depends(admin_user)):
    updates.check_now()
    return {"ok": True}


@app.get("/api/admin/crashes")
def admin_crashes(_a=Depends(admin_user)):
    c = db.connect()
    try:
        return [{"id": r["id"], "user": r["username"], "device": r["device"], "version": r["version"],
                 "createdAt": r["created_at"], "text": _readable(r["text"])}
                for r in c.execute("SELECT cr.*, u.username FROM crash_reports cr LEFT JOIN users u ON u.id = cr.user_id "
                                   "ORDER BY cr.id DESC LIMIT 200")]
    finally:
        c.close()


@app.delete("/api/admin/crashes/{cid}", status_code=204)
def admin_delete_crash(cid: int, _a=Depends(admin_user)):
    with db.tx() as c:
        c.execute("DELETE FROM crash_reports WHERE id = ?", (cid,))
    return Response(status_code=204)


@app.delete("/api/admin/crashes", status_code=204)
def admin_delete_crashes(_a=Depends(admin_user)):
    with db.tx() as c:
        c.execute("DELETE FROM crash_reports")
    return Response(status_code=204)


# ------------------------------------------------------------------ Web-Oberfläche

_STATIC = os.path.join(os.path.dirname(__file__), "static")
_STATIC_FILES = {"admin.js": "application/javascript", "qrcode.js": "application/javascript", "favicon.png": "image/png"}


@app.get("/", include_in_schema=False)
def root():
    # Startseite = Fernsehen im Browser; die Verwaltung bleibt unter /admin (eigene Anmeldung mit 2FA)
    return RedirectResponse("/tv")


SECURITY_HEADERS = {
    "Content-Security-Policy": "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; "
                               "img-src 'self' data: https: http:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
    "X-Frame-Options": "DENY",
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
    "Cache-Control": "no-store",
}


def _versioned(html: str, files, tag: str) -> str:
    """Skripte/Styles mit ?v=<Kennung> einbinden: Reverse-Proxys (z. B. „Cache Assets“ im Nginx Proxy Manager) halten
    .js/.css sonst trotz no-store fest – nach einem Update lief dann die alte Oberfläche weiter."""
    for f in files:
        html = html.replace('"%s"' % f, '"%s?v=%s"' % (f, tag))
    return html


@app.get("/admin", include_in_schema=False)
def admin_page(_ip: str = Depends(admin_network)):
    with open(os.path.join(_STATIC, "admin.html"), encoding="utf-8") as fh:
        html = _versioned(fh.read(), ("/admin/admin.js", "/admin/qrcode.js", "/admin/favicon.png"), UI_HASH)
    html = html.replace("__SD_VERSION__", VERSION)
    return Response(html, media_type="text/html; charset=utf-8", headers=SECURITY_HEADERS)


def _ui_hash() -> str:
    """Kennung der ausgelieferten Verwaltungs-Oberfläche – ändert sich mit jedem Update von admin.html/admin.js."""
    h = hashlib.sha256()
    for n in ("admin.html", "admin.js", "tv/index.html", "tv/tv.js", "tv/tv.css"):
        with open(os.path.join(_STATIC, n), "rb") as fh:
            h.update(fh.read())
    return h.hexdigest()[:12]


UI_HASH = _ui_hash()


@app.exception_handler(RequestValidationError)
async def _bad_input(_request: Request, exc: RequestValidationError):
    """Unbrauchbare Angaben: sagen, welches Feld. Die Eingabe selbst (auch Passwörter) geht nicht zurück."""
    wo = sorted({str(e["loc"][-1]) for e in exc.errors() if len(e.get("loc") or ()) > 1})
    text = "Ungültige Angabe" + (": " + ", ".join(wo)[:200] if wo else "")
    return JSONResponse({"detail": text.encode("utf-8", "replace").decode("utf-8")}, status_code=422)


@app.exception_handler(OverflowError)
async def _too_big(_request: Request, _exc: OverflowError):
    """Zahl, die nicht in die Datenbank passt (z. B. als Kennung) – kein Fehler im Programm."""
    return JSONResponse({"detail": "Ungültige Zahl"}, status_code=400)


@app.exception_handler(UnicodeEncodeError)
async def _bad_text(_request: Request, _exc: UnicodeEncodeError):
    """Halbes Zeichen in der Eingabe (abgeschnittenes Emoji), das keine Datenbank annimmt."""
    return JSONResponse({"detail": "Unlesbare Zeichen in der Eingabe"}, status_code=400)


@app.exception_handler(sqlite3.OperationalError)
async def _database(_request: Request, exc: sqlite3.OperationalError):
    """Platte voll, Datenbank gerade gesperrt (Sicherung …): sagen, was los ist, statt „Internal Server Error“."""
    log.error("Datenbank: %s", exc)
    t = str(exc).lower()
    text = ("Am StreamDock-Server ist kein Speicherplatz mehr frei – bitte dem Betreiber Bescheid geben" if "full" in t or "readonly" in t else
            "Der StreamDock-Server ist gerade beschäftigt – bitte gleich nochmal versuchen" if "locked" in t or "busy" in t else
            "Der StreamDock-Server hat ein Problem mit seiner Datenbank – bitte dem Betreiber Bescheid geben")
    return JSONResponse({"detail": text}, status_code=503)


@app.middleware("http")
async def _ui_version(request: Request, call_next):
    # Die geöffnete Verwaltung merkt so, dass der Server inzwischen aktualisiert wurde (Seite neu laden)
    resp = await call_next(request)
    if request.url.path.startswith("/api/admin"):
        resp.headers["X-StreamDock-UI"] = UI_HASH
    return resp


@app.get("/admin/{name}", include_in_schema=False)
def admin_static(name: str, _ip: str = Depends(admin_network)):
    if name not in _STATIC_FILES:
        raise HTTPException(404, "Nicht gefunden")
    path = os.path.join(_STATIC, name)
    if name == "admin.js":
        with open(path, encoding="utf-8") as fh:
            js = fh.read().replace('"__UI_HASH__"', '"%s"' % UI_HASH)
        return Response(js, media_type=_STATIC_FILES[name], headers=SECURITY_HEADERS)
    return FileResponse(path, media_type=_STATIC_FILES[name], headers=SECURITY_HEADERS)


# ------------------------------------------------------------------ StreamDock im Browser des Fernsehers (/tv)

from . import tv, tvmedia, vod  # noqa: E402

def _tv_home(request: Request) -> bool:
    """Fernseher steht im Heimnetz des Servers (direkt verbunden oder über einen eingetragenen Reverse-Proxy von dort)."""
    peer = request.client.host if request.client else ""
    if any(h in request.headers for h in PROXY_HEADERS) and not policy._in(peer, policy.proxies):
        return False
    return policy.admin_allowed(_client_ip(request))


def tv_relay_anywhere() -> bool:
    """/tv: Streams auch für Geräte außerhalb des Heimnetzes über den Server durchreichen (Standard: ja).
    Nötig, wenn /tv über https läuft und der Anbieter nur http sendet – das blockiert der Browser sonst."""
    c = db.connect()
    try:
        return setting(c, "tv_relay") != "home"
    finally:
        c.close()


def _tv_relay_ok(request: Request) -> bool:
    return tv_relay_anywhere() or _tv_home(request)


app.include_router(tv.make_router(current_user, visible_sources, source_json, _tv_relay_ok))
app.include_router(tvmedia.make_router(current_user, visible_sources, source_json, _tv_relay_ok))


class TvSettingsIn(BaseModel):
    relayAnywhere: bool


@app.get("/api/admin/tv")
def admin_tv(_a=Depends(admin_user)):
    return {"relayAnywhere": tv_relay_anywhere()}


@app.put("/api/admin/tv")
def admin_tv_put(body: TvSettingsIn, _a=Depends(admin_user)):
    with db.tx() as c:
        c.execute("INSERT INTO settings (key, value) VALUES ('tv_relay', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                  ("always" if body.relayAnywhere else "home",))
    return admin_tv()
_TV = os.path.join(_STATIC, "tv")
_TV_FILES = {"tv.js": "application/javascript; charset=utf-8", "tv.css": "text/css; charset=utf-8", "favicon.png": "image/png",
             "mpegts.js": "application/javascript; charset=utf-8", "mpegts-LICENSE.txt": "text/plain; charset=utf-8"}
TV_HEADERS = {
    "Content-Security-Policy": "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src * data: blob:; "
                               "media-src * blob:; connect-src *; worker-src 'self' blob:; base-uri 'none'; form-action 'none'",
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
    "Cache-Control": "no-cache",
}


def _admin_signed_in(request: Request) -> bool:
    """Gültige Admin-Sitzung in diesem Browser (nur lesen, verlängert nichts) – dann zeigt /tv den Weg zur Verwaltung."""
    token = request.cookies.get(ADMIN_COOKIE)
    if not token:
        return False
    if not admin_anywhere() and _home_problem(request):
        return False
    t = db.now()
    c = db.connect()                                      # nur lesen – nicht hinter Schreibvorgängen anstellen
    try:
        row = c.execute(
            "SELECT u.is_admin, u.disabled, s.created_at AS s_created, s.last_seen AS s_seen FROM admin_sessions s "
            "JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?", (token_hash(token),)).fetchone()
    finally:
        c.close()
    return bool(row and row["is_admin"] and not row["disabled"]
                and t - row["s_seen"] <= ADMIN_IDLE and t - row["s_created"] <= ADMIN_MAX)


@app.get("/tv", include_in_schema=False)
def tv_page(request: Request):
    with open(os.path.join(_TV, "index.html"), encoding="utf-8") as fh:
        html = _versioned(fh.read(), ("/tv/tv.css", "/tv/tv.js", "/tv/mpegts.js", "/tv/favicon.png"), UI_HASH)
    html = html.replace("__SD_VERSION__", VERSION).replace("__SD_ADMIN__", "1" if _admin_signed_in(request) else "")
    return Response(html, media_type="text/html; charset=utf-8", headers=TV_HEADERS)


@app.get("/tv/{name}", include_in_schema=False)
def tv_static(name: str):
    if name not in _TV_FILES:
        raise HTTPException(404, "Nicht gefunden")
    return FileResponse(os.path.join(_TV, name), media_type=_TV_FILES[name], headers=TV_HEADERS)


@app.middleware("http")
async def no_store(request: Request, call_next):
    resp = await call_next(request)
    if request.url.path.startswith("/api/"):
        resp.headers.setdefault("Cache-Control", "no-store")
        resp.headers.setdefault("X-Content-Type-Options", "nosniff")
    return resp
