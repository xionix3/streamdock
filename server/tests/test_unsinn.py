"""Jede Schnittstelle des Servers mit zufälligem Unsinn aufrufen: Erlaubt sind Ablehnungen (4xx), aber nie ein Fehler im Programm (5xx).

    python3 server/tests/test_unsinn.py [Runden] [Startzahl]          (braucht fastapi + httpx, wie test_server.py)

Gilt für App-Schnittstellen (Geräte-Token), Verwaltung (Sitzung mit Header) und /tv; der Anbieter dahinter schickt ebenfalls Unsinn.
"""
import collections
import contextlib
import json
import os
import random
import sqlite3
import subprocess
import sys
import tempfile
import time
import traceback
import types
import urllib.parse

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, ROOT)
TMP = tempfile.mkdtemp()
os.environ.update(STREAMDOCK_DB=os.path.join(TMP, "sd.db"), STREAMDOCK_ADMIN_NETWORKS="127.0.0.0/8", STREAMDOCK_EPG="0",
                  STREAMDOCK_UPDATES="0", STREAMDOCK_ABO="0")

from fastapi.testclient import TestClient  # noqa: E402

from app import main  # noqa: E402
from app.security import totp_at  # noqa: E402

main._client_ip = lambda request: "127.0.0.1"
for t in [v for v in vars(main).values() if type(v).__name__ == "Throttle"]:        # Sperre nach Fehlversuchen: hier nicht
    t.limit = 10 ** 9
RUNDEN = int(sys.argv[1]) if len(sys.argv) > 1 else 25
R = random.Random(int(sys.argv[2]) if len(sys.argv) > 2 else 1)
MUELL = [None, "", " ", "abc", "0", 0, -1, 1, 2 ** 31, 2 ** 63, 2 ** 70, 1.5, 1e300, True, False, [], {}, [None], [[]], [{}], {"a": 1}, "\u0000", "🏈 ÄÖÜ", "\ud83d",
         "x" * 5000, "'; DROP TABLE users; --", "../../etc/passwd", "%00", "http://127.0.0.1:9/x", "ftp://x", "http://[", "http://x:99999/", "NaN", "2026-13-45"]


def werte(schema, comps, tief=0):
    """Etwas, das zum Schema passt – oder Müll."""
    if R.random() < 0.15 or tief > 4:
        return R.choice(MUELL)
    if "$ref" in schema:
        return werte(comps[schema["$ref"].rsplit("/", 1)[1]], comps, tief + 1)
    for k in ("anyOf", "allOf", "oneOf"):
        if k in schema:
            return werte(R.choice(schema[k]), comps, tief + 1)
    t = schema.get("type")
    if t == "object" or "properties" in schema:
        need = schema.get("required", [])
        return {k: (R.choice(BEKANNT[k]) if k in BEKANNT and R.random() < 0.7 else werte(v, comps, tief + 1))
                for k, v in schema.get("properties", {}).items() if k in need and R.random() < 0.96 or R.random() < 0.6}
    if t == "array":
        return [werte(schema.get("items", {}), comps, tief + 1) for _ in range(R.randrange(4))]
    if t == "integer":
        return R.choice([0, 1, 2, 5, 36, 200, -5, int(time.time()) + 86400 * 20])
    if t == "number":
        return R.random() * 100
    if t == "boolean":
        return R.random() < 0.5
    if t == "null":
        return None
    return R.choice(["abc", "Test", "papa", "x", "ORF 1", "http://127.0.0.1:%d" % PORT, "Sport"])


PORT = R.randrange(20000, 60000)
PROV = subprocess.Popen([sys.executable, os.path.join(ROOT, "..", "scripts", "fake-xtream.py"), str(PORT), "60", "40", "20"],
                        env=dict(os.environ, UNSINN="4"), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
BEKANNT = collections.defaultdict(list)
fehler = collections.OrderedDict()
codes = collections.Counter()


def lauf():
    web = TestClient(main.app, raise_server_exceptions=True)
    H = {"X-StreamDock-Admin": "1"}
    with web:
        code = open(os.path.join(TMP, "setup-code.txt")).read().strip()
        secret = web.post("/api/admin/setup/start", json={"setupCode": code}).json()["secret"]
        ok = web.post("/api/admin/setup/finish", json={"setupCode": code, "username": "chef", "password": "sehr-geheim-123",
                                                       "code": totp_at(secret, int(time.time() // 30))})
        assert ok.status_code == 200, ok.text
        admin = dict(web.cookies)
        stand = os.path.join(TMP, "stand.db")
        with contextlib.closing(sqlite3.connect(os.environ["STREAMDOCK_DB"])) as a, contextlib.closing(sqlite3.connect(stand)) as b:
            a.backup(b)

        def frisch():
            """Benutzer, Anbieter und Gerät, wie sie sein sollen (der Unsinn löscht sie gelegentlich)."""
            web.cookies.clear(); web.cookies.update(admin)
            if web.get("/api/admin/users", headers=H).status_code != 200:            # abgemeldet, ausgesperrt …: Stand nach der Einrichtung
                with contextlib.closing(sqlite3.connect(stand)) as a, contextlib.closing(sqlite3.connect(os.environ["STREAMDOCK_DB"])) as b:
                    a.backup(b)
            name = "u%d" % R.randrange(10 ** 9)
            src = web.post("/api/admin/sources", headers=H, json={"name": "Anbieter", "type": "xtream", "server": "http://127.0.0.1:%d" % PORT, "username": "t", "password": "t"}).json()
            u = web.post("/api/admin/users", headers=H, json={"username": name, "password": "geheim123", "sourceIds": [src["id"]], "canAddSources": True}).json()
            r = web.post("/api/v1/auth/login", json={"username": name, "password": "geheim123", "device": "TV"}).json()
            tok = {"Authorization": "Bearer " + r["token"], "X-Device": "TV"}
            me = web.get("/api/v1/me", headers=tok).json()
            own = web.post("/api/v1/sources", headers=tok, json={"name": "Eigener", "type": "xtream", "server": "http://127.0.0.1:%d" % PORT, "username": "t", "password": "t"}).json()
            BEKANNT.update({"sid": [src["id"], own.get("id", "x")], "s": [src["id"], own.get("id", "x")], "uid": [u["id"], 99999], "did": [d["id"] for d in me.get("devices", [])] or ["x"],
                            "source": [src["id"]], "sourceId": [src["id"]], "sourceIds": [[src["id"]]], "name": ["favorites", "settings", "positions", "tv.js", "Anbieter"],
                            "platform": ["android", "windows", "linux", "enigma2"], "i": ["100000", "100001", "500000", "500003", "900000"], "ids": ["100000,100001", ""],
                            "k": ["movie", "series", "movie", "series", "past"], "x": ["mp4", "mkv"], "c": ["*neu", "*weiter", "*fav"], "a": [int(time.time()) - 7200, 0], "m": [1, 90], "id": ["100000", 100000],
                            "url": ["http://127.0.0.1:%d/x.png" % PORT], "username": [name], "password": ["geheim123"], "type": ["xtream", "m3u"], "lid": [1, 2],
                            "baseVersion": [0, 1, 2], "server": ["http://127.0.0.1:%d" % PORT], "kind": ["live", "movie", "series", "LIVE"], "q": ["orf", "s"]})
            return tok

        tok = frisch()
        spec = main.app.openapi()
        comps = spec.get("components", {}).get("schemas", {})
        wege = [(p, m, o) for p, ops in spec["paths"].items() for m, o in ops.items()]
        for r in main.app.routes:                                    # auch, was nicht in der Beschreibung steht (/tv, /pair …)
            for m in getattr(r, "methods", None) or []:
                if m != "HEAD" and (r.path, m.lower()) not in {(p, x) for p, x, _ in wege}:
                    wege.append((r.path, m.lower(), {"parameters": [{"name": n, "in": "path" if "{%s" % n in r.path else "query", "schema": {"type": "string"}}
                                                                     for n in (getattr(r, "param_convertors", {}) or {})]}))
        print("%d Wege" % len(wege))
        for runde in range(RUNDEN):
            R.shuffle(wege)
            for path, method, op in wege:
                if path == "/api/admin/server/update-now":
                    continue
                web.cookies.clear()
                wer = R.random()
                head = {} if wer < 0.12 else dict(tok, **H)
                if wer >= 0.12:
                    web.cookies.update(admin)
                url, query = path, {}
                for p in op.get("parameters", []):
                    v = R.choice(BEKANNT[p["name"]]) if BEKANNT.get(p["name"]) and R.random() < 0.7 else werte(p.get("schema", {}), comps)
                    v = "" if v is None else str(v).encode("utf-8", "replace").decode()
                    if p["in"] == "path":
                        url = url.replace("{%s}" % p["name"], urllib.parse.quote(v, safe="") or "x")
                    elif p["in"] == "query" and R.random() < 0.93:
                        query[p["name"]] = v[:3000]
                kw = {}
                body = op.get("requestBody", {}).get("content", {}).get("application/json", {}).get("schema")
                if body is not None:
                    k = R.random()
                    if k < 0.05:
                        kw["content"] = R.choice([b"", b"{", b"\xff\xfe", b"null", b"[]", b"[" * 20000])
                        head["Content-Type"] = "application/json"
                    else:
                        kw["content"] = json.dumps(werte(body, comps)).encode("utf-8", "surrogatepass")
                        head["Content-Type"] = "application/json"
                t = time.time()
                a = types.SimpleNamespace(status_code=0)
                try:
                    a = web.request(method.upper(), url, params=query, headers=head, follow_redirects=False, **kw)
                    codes[a.status_code] += 1
                    if a.status_code >= 500 and a.status_code not in (502, 503):         # 502: Der Anbieter dahinter schickt ja auch Unsinn
                        fehler.setdefault("%s %s → %d %s" % (method, path, a.status_code, a.text[:120]), "%s %s %s" % (url, query, kw))
                except Exception as e:
                    ort = [f for f in traceback.extract_tb(e.__traceback__) if "/server/app/" in f.filename]
                    fehler.setdefault("%s %s → %s: %s (%s)" % (method, path, type(e).__name__, str(e)[:120], "%s:%d" % (os.path.basename(ort[-1].filename), ort[-1].lineno) if ort else "?"),
                                      "%s %s %s" % (url, query, str(kw)[:300]))
                if time.time() - t > 12:
                    fehler.setdefault("%s %s dauert %d s" % (method, path, time.time() - t), "%s %s %s" % (url, query, str(kw)[:300]))
                if method in ("delete", "put", "post") and R.random() < 0.15 or path.startswith("/api/admin/") and method != "get" and a.status_code < 300:
                    tok = frisch()


try:
    lauf()
finally:
    PROV.kill()
print("Antworten:", dict(sorted(codes.items())))
for f, wie in fehler.items():
    print("FEHLER", f, "\n       ", wie[:400])
print("ok" if not fehler else "%d Fehler" % len(fehler))
sys.exit(1 if fehler else 0)
