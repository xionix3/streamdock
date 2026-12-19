"""
Kommandozeile für den Server (nur mit Zugriff auf die Konsole des Containers nutzbar):

  streamdock-sync reset-admin      Admin-Zugang zurücksetzen (Passwort/2FA vergessen) -> neuer Einrichtungscode
  streamdock-sync setup-code       aktuellen Einrichtungscode anzeigen
  streamdock-sync status           Kurzübersicht (inkl. TV-Programm und Zugriff auf die Verwaltung)
  streamdock-sync epg              TV-Programm: Stand, Quellen, Hinweise
  streamdock-sync admin-access anywhere|home
                                   Verwaltung von überall bzw. nur aus dem Heimnetz erreichbar
"""
from __future__ import annotations

import os
import sys
import time

from . import db
from . import main as srv


def _init():
    db.init(os.environ.get("STREAMDOCK_DB", "/data/streamdock.db"))


def reset_admin() -> None:
    _init()
    with db.tx() as c:
        n = c.execute("SELECT COUNT(*) FROM users WHERE is_admin = 1").fetchone()[0]
        c.execute("DELETE FROM admin_sessions")
        c.execute("DELETE FROM users WHERE is_admin = 1")
    print("%d Admin-Konto/-Konten entfernt. Benutzer, Anbieter und Favoriten bleiben erhalten." % n)
    srv.ensure_setup_code(force=True)
    print("Weboberfläche öffnen und mit diesem Code einen neuen Admin einrichten.")


def show_code() -> None:
    _init()
    path = os.path.join(srv.data_dir(), "setup-code.txt")
    if srv.setting_has_admin():
        print("Es ist bereits ein Admin eingerichtet. Zum Zurücksetzen: streamdock-sync reset-admin")
    elif os.path.exists(path):
        print("Einrichtungscode: " + open(path).read().strip())
    else:
        srv.ensure_setup_code(force=True)


def status() -> None:
    _init()
    c = db.connect()
    try:
        users = c.execute("SELECT COUNT(*) FROM users WHERE is_admin = 0").fetchone()[0]
        admins = c.execute("SELECT COUNT(*) FROM users WHERE is_admin = 1").fetchone()[0]
        sources = c.execute("SELECT COUNT(*) FROM sources").fetchone()[0]
        devices = c.execute("SELECT COUNT(*) FROM sessions").fetchone()[0]
    finally:
        c.close()
    print("Admin eingerichtet: %s | Benutzer: %d | Anbieter: %d | angemeldete Geräte: %d"
          % ("ja" if admins else "NEIN", users, sources, devices))
    print("Verwaltung erreichbar: %s" % ("von überall (Passwort + 2FA)" if srv.admin_anywhere() else "nur aus dem Heimnetz"))
    epg_status()


def _when(t) -> str:
    return time.strftime("%d.%m.%Y %H:%M", time.localtime(int(t))) if t else "nie"


def epg_status() -> None:
    _init()
    from . import epg
    c = db.connect()
    try:
        stored = c.execute("SELECT COUNT(*) FROM epg").fetchone()[0]
        now = int(time.time())
        current = c.execute("SELECT COUNT(*) FROM epg WHERE stop > ? AND start < ?", (now, now + 6 * 3600)).fetchone()[0]
        channels = c.execute("SELECT COUNT(*) FROM channels").fetchone()[0]
    finally:
        c.close()
    st = epg.status()
    print("TV-Programm: Stand %s | %d Sendungen gespeichert (%d in den nächsten 6 h) | %s von %d Sendern zugeordnet | letzter Lauf: %s (%s)"
          % (_when(epg.generated_at()), stored, current, st.get("matched", "–"), channels,
             _when(st.get("finishedAt") or st.get("startedAt")), st.get("state", "?")))
    try:
        import shutil
        du = shutil.disk_usage(srv.data_dir())
        mem = ""
        if os.path.exists("/proc/meminfo"):
            info = dict(l.split(":", 1) for l in open("/proc/meminfo") if ":" in l)
            mem = " | Arbeitsspeicher frei: %d MB von %d MB" % (int(info["MemAvailable"].split()[0]) // 1024,
                                                                 int(info["MemTotal"].split()[0]) // 1024)
        print("Speicher frei: %d MB von %d MB%s" % (du.free // 2**20, du.total // 2**20, mem))
    except Exception:
        pass
    prev = st.get("previous")
    if prev:
        print("Voriger Lauf: %s (%s) – %s Sendungen" % (_when(prev.get("finishedAt")), prev.get("state"), prev.get("programmes", "–")))
        for e in prev.get("errors") or []:
            print("  Hinweis (vorher): %s" % e)
        if prev.get("error"):
            print("  FEHLER (vorher): %s" % prev["error"])
    for f in st.get("files") or []:
        print("  Quelle: %s – %s Kanäle" % (f.get("name"), f.get("channels")))
    for x in st.get("sources") or []:
        print("  Senderliste: %s – %s Sender" % (x.get("name"), x.get("channels")))
    for e in st.get("errors") or []:
        print("  Hinweis: %s" % e)
    if st.get("error"):
        print("  FEHLER: %s" % st["error"])


def admin_access(args) -> None:
    _init()
    mode = (args[0] if args else "").lower()
    if mode not in ("anywhere", "home"):
        print("streamdock-sync admin-access anywhere   – Verwaltung von überall (Passwort + 2FA)")
        print("streamdock-sync admin-access home       – nur aus dem Heimnetz")
        print("derzeit: %s" % ("von überall" if srv.admin_anywhere() else "nur aus dem Heimnetz"))
        sys.exit(2)
    with db.tx() as c:
        c.execute("INSERT INTO settings (key, value) VALUES ('admin_anywhere', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                  ("1" if mode == "anywhere" else "0",))
    print("Verwaltung jetzt %s erreichbar (gilt sofort, kein Neustart nötig)." % ("von überall" if mode == "anywhere" else "nur aus dem Heimnetz"))
    if srv.policy.allow_all and mode == "home":
        print("Achtung: In /etc/streamdock-sync.env steht STREAMDOCK_ADMIN_NETWORKS=* – das gilt weiterhin.")


def main(argv=None) -> None:
    args = (argv if argv is not None else sys.argv[1:]) or ["status"]
    if args[0] == "admin-access":
        return admin_access(args[1:])
    cmd = {"reset-admin": reset_admin, "setup-code": show_code, "status": status, "epg": epg_status}.get(args[0])
    if cmd is None:
        print(__doc__)
        sys.exit(2)
    cmd()


if __name__ == "__main__":
    main()
