"""SQLite-Speicher für StreamDock Sync. Eine Datei, keine weiteren Dienste nötig."""
from __future__ import annotations

import json
import os
import sqlite3
import threading
import time

SCHEMA = """
PRAGMA foreign_keys = ON;
CREATE TABLE IF NOT EXISTS users (
    id              INTEGER PRIMARY KEY,
    username        TEXT NOT NULL UNIQUE COLLATE NOCASE,
    display_name    TEXT,
    password_hash   TEXT NOT NULL,
    is_admin        INTEGER NOT NULL DEFAULT 0,
    can_add_sources INTEGER NOT NULL DEFAULT 1,
    disabled        INTEGER NOT NULL DEFAULT 0,
    totp_secret     TEXT,
    totp_last_step  INTEGER NOT NULL DEFAULT 0,
    created_at      INTEGER NOT NULL
);
-- owner_id NULL = vom Admin verwaltete Quelle (kann Benutzern zugewiesen werden)
CREATE TABLE IF NOT EXISTS sources (
    id          TEXT PRIMARY KEY,
    name        TEXT NOT NULL,
    type        TEXT NOT NULL CHECK (type IN ('xtream', 'm3u')),
    server      TEXT NOT NULL DEFAULT '',
    username    TEXT NOT NULL DEFAULT '',
    password    TEXT NOT NULL DEFAULT '',
    m3u_url     TEXT NOT NULL DEFAULT '',
    owner_id    INTEGER REFERENCES users(id) ON DELETE CASCADE,
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS assignments (
    user_id   INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    source_id TEXT NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, source_id)
);
CREATE TABLE IF NOT EXISTS sessions (
    token_hash TEXT PRIMARY KEY,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    device     TEXT,
    created_at INTEGER NOT NULL,
    last_seen  INTEGER NOT NULL
);
-- Sitzungen der Weboberfläche (nur Admins, getrennt von Geräte-Sitzungen)
CREATE TABLE IF NOT EXISTS admin_sessions (
    token_hash TEXT PRIMARY KEY,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    ip         TEXT,
    created_at INTEGER NOT NULL,
    last_seen  INTEGER NOT NULL
);
-- Gerät hinzufügen ohne Tippen: 'invite' = ein angemeldetes Gerät lädt ein (Code einmal einlösbar),
-- 'pair' = ein neues Gerät (z. B. /tv) wartet auf Freigabe von einem angemeldeten Gerät
CREATE TABLE IF NOT EXISTS pairings (
    code        TEXT PRIMARY KEY,
    kind        TEXT NOT NULL,
    secret_hash TEXT,
    user_id     INTEGER REFERENCES users(id) ON DELETE CASCADE,
    device      TEXT,
    token       TEXT,
    created_at  INTEGER NOT NULL,
    expires_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS crash_reports (
    id         INTEGER PRIMARY KEY,
    user_id    INTEGER REFERENCES users(id) ON DELETE SET NULL,
    device     TEXT,
    version    TEXT,
    text       TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS settings (
    key   TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
-- Senderlisten der Anbieter (vom EPG-Dienst gefüllt, für die Suche in der Verwaltung)
CREATE TABLE IF NOT EXISTS channels (
    source_id TEXT NOT NULL,
    stream_id TEXT NOT NULL,
    name      TEXT NOT NULL,
    key       TEXT NOT NULL,
    epg_id    TEXT,
    category  TEXT,
    logo      TEXT,
    num       INTEGER,
    archive   INTEGER NOT NULL DEFAULT 0,    -- so viele Tage hebt der Anbieter die Sendungen auf
    PRIMARY KEY (source_id, stream_id)
);
-- Gemeinsame Senderlisten: vom Admin zusammengestellt, bei zugeordneten Benutzern als Favoriten-Gruppe
CREATE TABLE IF NOT EXISTS shared_lists (
    id         TEXT PRIMARY KEY,
    name       TEXT NOT NULL,
    entries    TEXT NOT NULL DEFAULT '[]',
    sorted_az  INTEGER NOT NULL DEFAULT 1,
    updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS shared_list_users (
    list_id    TEXT NOT NULL REFERENCES shared_lists(id) ON DELETE CASCADE,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    group_name TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (list_id, user_id)
);
-- Fernsehprogramm, bereits den Sendern zugeordnet
CREATE TABLE IF NOT EXISTS epg (
    source_id TEXT NOT NULL,
    stream_id TEXT NOT NULL,
    start     INTEGER NOT NULL,
    stop      INTEGER NOT NULL,
    title     TEXT NOT NULL,
    descr     TEXT NOT NULL DEFAULT '',
    ft        TEXT NOT NULL DEFAULT ''   -- für die Suche: Titel + Text ohne Akzente, klein
);
CREATE INDEX IF NOT EXISTS epg_by_channel ON epg (source_id, stream_id, start);
-- Abo-Erinnerungen: je Zugang, Ablaufdatum und Stufe (warn, remind, expired) höchstens einmal
CREATE TABLE IF NOT EXISTS abo_notices (
    ref     TEXT NOT NULL,
    expires INTEGER NOT NULL,
    stage   TEXT NOT NULL,
    sent_at INTEGER NOT NULL,
    PRIMARY KEY (ref, expires, stage)
);
CREATE TABLE IF NOT EXISTS user_data (
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name       TEXT NOT NULL,
    version    INTEGER NOT NULL,
    data       TEXT NOT NULL,
    device     TEXT,
    updated_at INTEGER NOT NULL,
    PRIMARY KEY (user_id, name)
);
"""

_lock = threading.Lock()
_keeper = None
_path = None


def init(path: str) -> None:
    global _path
    _path = path
    d = os.path.dirname(os.path.abspath(path))
    os.makedirs(d, exist_ok=True)
    # Temp-Dateien von SQLite (Sortieren, Index bauen) neben die Datenbank statt nach /tmp:
    # /tmp ist im Container oft ein kleines tmpfs (Debian 13) bzw. per PrivateTmp abgeschottet
    tmp = os.path.join(d, "tmp")
    os.makedirs(tmp, exist_ok=True)
    os.environ.setdefault("SQLITE_TMPDIR", tmp)
    c = connect()
    try:
        c.execute("PRAGMA journal_mode = WAL")
        c.executescript(SCHEMA)
        migrate(c)
    finally:
        c.close()
    # Eine Verbindung bleibt immer offen. Mit der letzten räumt SQLite seine Begleitdateien (-wal, -shm) weg und legt sie bei der
    # nächsten neu an – auf einer vollen Platte ging dann nicht einmal mehr das Lesen (Anmelden, Senderlisten).
    global _keeper
    old, _keeper = _keeper, sqlite3.connect(path, check_same_thread=False)
    _keeper.execute("SELECT count(*) FROM settings").fetchone()
    if old is not None:
        old.close()


def migrate(c: sqlite3.Connection) -> None:
    """Ältere Datenbanken anheben. Zugangsdaten liegen jetzt pro Benutzer in der Zuweisung."""
    # Pro Gerät: Einstellungen mit den anderen Geräten abgleichen? (NULL = noch nicht gefragt)
    scols = {r[1] for r in c.execute("PRAGMA table_info(sessions)")}
    if "settings_sync" not in scols:
        c.execute("ALTER TABLE sessions ADD COLUMN settings_sync INTEGER")
    # /tv: Erwachsenen-Inhalte auf diesem Gerät sichtbar bis (Unix-Sekunden; 0 = ausgeblendet)
    if "adult_until" not in scols:
        c.execute("ALTER TABLE sessions ADD COLUMN adult_until INTEGER NOT NULL DEFAULT 0")
    if "ft" not in {r[1] for r in c.execute("PRAGMA table_info(epg)")}:
        c.execute("ALTER TABLE epg ADD COLUMN ft TEXT NOT NULL DEFAULT ''")
    # Vergangene Sendungen: welche Sender der Anbieter wie viele Tage speichert. Das steht in seiner Senderliste – die nach dem
    # Update gleich neu holen, nicht erst mit dem nächsten Programm in ein paar Stunden
    if "archive" not in {r[1] for r in c.execute("PRAGMA table_info(channels)")}:
        c.execute("ALTER TABLE channels ADD COLUMN archive INTEGER NOT NULL DEFAULT 0")
        r = c.execute("SELECT value FROM settings WHERE key = 'epg_status'").fetchone()
        try:
            st = json.loads(r[0]) if r else {}
        except ValueError:
            st = {}
        if isinstance(st, dict) and st:
            st["retry"] = True
            c.execute("UPDATE settings SET value = ? WHERE key = 'epg_status'", (json.dumps(st),))
    # E-Mail des Benutzers (Abo-Erinnerungen an ihn selbst)
    ucols = {r[1] for r in c.execute("PRAGMA table_info(users)")}
    if "email" not in ucols:
        c.execute("ALTER TABLE users ADD COLUMN email TEXT")
    # Will der Benutzer per Mail an sein Abo erinnert werden? (schaltet er selbst in der App ein)
    if "abo_mail" not in ucols:
        c.execute("ALTER TABLE users ADD COLUMN abo_mail INTEGER NOT NULL DEFAULT 0")
    # Sieht in /tv den Link zur Verwaltung (setzt der Admin für seinen eigenen Benutzer)
    if "admin_link" not in ucols:
        c.execute("ALTER TABLE users ADD COLUMN admin_link INTEGER NOT NULL DEFAULT 0")
    # Abo-Laufzeit: von Hand eingetragen (expires_at) bzw. vom Anbieter gemeldet (expires_auto)
    for table in ("sources", "assignments"):
        have = {r[1] for r in c.execute("PRAGMA table_info(%s)" % table)}
        for col in ("expires_at", "expires_auto", "expires_checked"):
            if col not in have:
                c.execute("ALTER TABLE %s ADD COLUMN %s INTEGER" % (table, col))
    cols = {r[1] for r in c.execute("PRAGMA table_info(assignments)")}
    if "username" not in cols:
        c.execute("ALTER TABLE assignments ADD COLUMN username TEXT NOT NULL DEFAULT ''")
        c.execute("ALTER TABLE assignments ADD COLUMN password TEXT NOT NULL DEFAULT ''")
        c.execute("ALTER TABLE assignments ADD COLUMN m3u_url TEXT NOT NULL DEFAULT ''")
        # Bisher standen die Zugangsdaten am Anbieter -> in jede Zuweisung übernehmen
        c.execute(
            "UPDATE assignments SET "
            "username = (SELECT s.username FROM sources s WHERE s.id = assignments.source_id), "
            "password = (SELECT s.password FROM sources s WHERE s.id = assignments.source_id)"
        )


def connect() -> sqlite3.Connection:
    c = sqlite3.connect(_path, timeout=10, isolation_level=None)
    c.row_factory = sqlite3.Row
    c.execute("PRAGMA foreign_keys = ON")
    c.execute("PRAGMA journal_size_limit = 16777216")        # nach dem Einlesen des Programms wieder klein, nicht hunderte MB
    return c


class tx:
    """Schreibtransaktion (seriell, damit SQLite nie 'database is locked' meldet)."""

    def __enter__(self) -> sqlite3.Connection:
        _lock.acquire()
        try:
            self.c = connect()
            try:
                self.c.execute("BEGIN IMMEDIATE")
            except BaseException:
                self.c.close()
                raise
        except BaseException:
            _lock.release()              # sonst hinge nach einer vollen Platte jedes weitere Schreiben bis zum Neustart
            raise
        return self.c

    def __exit__(self, exc_type, exc, tb):
        try:
            if exc_type:
                try:
                    self.c.execute("ROLLBACK")
                except sqlite3.Error:    # hat SQLite schon selbst gemacht (Platte voll) – es zählt der eigentliche Fehler
                    pass
            else:
                self.c.execute("COMMIT")
        finally:
            self.c.close()
            _lock.release()
        return False


def now() -> int:
    return int(time.time())
