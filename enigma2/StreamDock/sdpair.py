# -*- coding: utf-8 -*-
"""
„Mit Handy anmelden“: Die Box öffnet im Heimnetz einen kleinen Empfänger und zeigt dessen Adresse als QR-Code.
Das angemeldete Handy (StreamDock-App → Einstellungen → Gerät hinzufügen) schickt Server-Adresse + Einladung,
ohne App gibt man Server, Benutzername und Passwort auf der Seite am Handy ein – an der Box nichts eintippen.
Ohne Enigma2 testbar (siehe tests/test_account.py).
"""
from __future__ import annotations

import json
import os
import secrets
import socket
import threading

try:
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    from urllib.parse import parse_qs, urlparse
except ImportError:  # pragma: no cover
    raise

import sdaccount

PORT = 8790
QR_FILE = "/tmp/streamdock-pair.png"


def lan_address():
    """IPv4 der Box im Heimnetz (es wird nichts gesendet)."""
    for probe in ("10.255.255.255", "192.168.255.255", "8.8.8.8"):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect((probe, 1))
            ip = s.getsockname()[0]
            if ip and not ip.startswith("127."):
                return ip
        except OSError:
            pass
        finally:
            s.close()
    return None


def qr_png(text, path=QR_FILE, size=440):
    """QR-Code als PNG (schwarz auf weiß) in etwa size x size Bildpunkten."""
    import segno
    q = segno.make(text, error="m")
    modules = q.symbol_size(border=2)[0]
    q.save(path, kind="png", scale=max(2, size // modules), border=2, dark="#000000", light="#ffffff")
    return path


def default_login(payload, device):
    """-> {server, token, username, name, password}. Wirft bei Fehlern (Meldung geht ans Handy)."""
    acc = sdaccount.Account(payload["server"], device=device)
    if payload.get("invite"):
        acc.redeem(payload["invite"])
        password = ""
    else:
        acc.login(payload["username"], payload["password"])
        password = payload["password"]
    me = acc.me()
    user = me.get("user") or {}
    return {"server": acc.base, "token": acc.token, "username": user.get("username") or payload.get("username") or "",
            "name": user.get("displayName") or user.get("username") or "", "password": password,
            "sources": [{"id": s.get("id"), "name": s.get("name")} for s in me.get("sources") or []]}


class Receiver(object):
    """Empfänger im Heimnetz. Ergebnis in .result (nach erfolgreicher Anmeldung), Fehler in .error."""

    def __init__(self, device, login=default_login, port=PORT):
        self.device = device
        self.secret = secrets.token_urlsafe(15)
        self.login = login
        self.port = port
        self.result = None
        self.url = None
        self._server = None
        self._wrong = 0
        self._lock = threading.Lock()

    def start(self):
        ip = lan_address()
        if not ip:
            raise IOError("Die Box hängt in keinem Netz – Server-Adresse und Zugang bitte eintippen")
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, code, ctype, body):
                data = body.encode("utf-8")
                self.send_response(code)
                self.send_header("Content-Type", ctype + "; charset=utf-8")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                u = urlparse(self.path)
                if u.path != "/pair":
                    return self._send(404, "text/plain", "Nicht gefunden")
                ok = (parse_qs(u.query).get("k") or [""])[0] == owner.secret and owner.result is None
                self._send(200 if ok else 403, "text/html", page(owner.device, ok))

            def do_POST(self):
                if urlparse(self.path).path != "/pair":
                    return self._send(404, "text/plain", "Nicht gefunden")
                n = int(self.headers.get("Content-Length") or 0)
                if not 0 < n <= 16384:
                    return self._send(400, "application/json", json.dumps({"error": "Ungültige Anfrage"}))
                code, body = owner.handle(self.rfile.read(n))
                self._send(code, "application/json", json.dumps(body))

        srv = None
        for port in (self.port, 0):
            try:
                srv = ThreadingHTTPServer(("", port), Handler)
                break
            except OSError:
                srv = None
        if srv is None:
            raise IOError("Empfänger konnte nicht starten")
        srv.daemon_threads = True
        self._server = srv
        self.url = "http://%s:%d/pair?k=%s" % (ip, srv.server_address[1], self.secret)
        t = threading.Thread(target=srv.serve_forever, name="streamdock-pair")
        t.daemon = True
        t.start()
        return self.url

    def handle(self, raw):
        """-> (HTTP-Status, Antwort) für eine Anmeldung vom Handy."""
        try:
            o = json.loads(raw.decode("utf-8"))
        except Exception:
            return 400, {"error": "Ungültige Anfrage"}
        if not isinstance(o, dict) or o.get("k") != self.secret:
            self._wrong += 1
            if self._wrong > 20:
                self.stop()
            return 403, {"error": "QR-Code abgelaufen – an der Box neu anzeigen lassen"}
        server = (o.get("server") or "").strip()
        if not server or not (o.get("invite") or o.get("username")):
            return 400, {"error": "Server-Adresse und Zugang fehlen"}
        payload = {"server": server, "invite": o.get("invite") or "", "username": (o.get("username") or "").strip(),
                   "password": o.get("password") or ""}
        with self._lock:
            if self.result is not None:
                return 409, {"error": "Die Box ist schon angemeldet"}
            try:
                res = self.login(payload, self.device)
            except Exception as e:
                msg = str(e).split(": ", 1)[-1] if isinstance(e, sdaccount.AccountError) else str(e)
                return 400, {"error": msg or "Anmeldung fehlgeschlagen"}
            self.result = res
        return 200, {"ok": True, "device": self.device}

    def stop(self):
        srv, self._server = self._server, None
        if srv is not None:
            threading.Thread(target=lambda: (srv.shutdown(), srv.server_close())).start()
        try:
            os.remove(QR_FILE)
        except OSError:
            pass


def page(device, ok):
    """Seite für die Handy-Kamera (gleich wie bei den Apps)."""
    dev = (device or "Box").replace("&", "&amp;").replace("<", "&lt;").replace('"', "&quot;")
    return _PAGE.replace("__DEVICE__", dev).replace("__STATE__", "" if ok else "expired")


_PAGE = u"""<!doctype html>
<html lang="de"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>StreamDock – __DEVICE__ anmelden</title>
<style>
body{margin:0;font:16px/1.45 system-ui,sans-serif;background:#0e1013;color:#e8eaed}main{max-width:440px;margin:0 auto;padding:26px 18px}
h1{font-size:21px;margin:0 0 6px}p{color:#9aa0a6}.card{background:#171a1f;border:1px solid #2a2f37;border-radius:14px;padding:16px;margin-top:16px}
a.btn,button{display:block;width:100%;padding:14px;border-radius:10px;border:0;font:600 16px system-ui,sans-serif;text-align:center;text-decoration:none;background:#4fc3f7;color:#062433}
label{display:block;font-size:14px;color:#9aa0a6;margin:10px 0 4px}input{box-sizing:border-box;width:100%;padding:12px;border-radius:10px;border:1px solid #2a2f37;background:#0b0d10;color:#e8eaed;font-size:16px}
.ok{color:#81c784}.err{color:#ef9a9a}.hidden{display:none}#msg{margin-top:12px;min-height:22px}
</style></head><body><main>
<h1>„__DEVICE__“ bei StreamDock anmelden</h1>
<div id="expired" class="hidden"><p class="err">Dieser QR-Code ist abgelaufen. An der Box „Mit Handy anmelden“ nochmal öffnen.</p></div>
<div id="live">
<div id="app" class="hidden"><a class="btn" id="open">Mit der StreamDock-App übernehmen</a>
<p style="font-size:14px">Die App schickt die Anmeldung von diesem Handy – nichts eintippen.</p></div>
<div class="card"><b>Ohne App</b>
<label for="s">Server-Adresse</label><input id="s" inputmode="url" autocapitalize="none" spellcheck="false" placeholder="z. B. https://tv.example.at">
<label for="u">Benutzername</label><input id="u" autocomplete="username" autocapitalize="none" spellcheck="false">
<label for="p">Passwort</label><input id="p" type="password" autocomplete="current-password">
<div style="height:14px"></div><button id="go">Auf „__DEVICE__“ anmelden</button><div id="msg"></div></div></div>
</main><script>
(function(){var $=function(i){return document.getElementById(i)};
if("__STATE__"==="expired"){$("expired").classList.remove("hidden");$("live").classList.add("hidden");return}
var k=new URLSearchParams(location.search).get("k")||"";
try{$("s").value=localStorage.getItem("sd.server")||""}catch(e){}
if(/Android/i.test(navigator.userAgent)){$("open").href="intent://pair?u="+encodeURIComponent(location.href)+"#Intent;scheme=streamdock;package=at.streamdock.app;end";$("app").classList.remove("hidden")}
function say(t,ok){var m=$("msg");m.textContent=t;m.className=ok?"ok":"err"}
$("go").onclick=function(){var s=$("s").value.trim(),u=$("u").value.trim(),p=$("p").value;
if(!s||!u||!p){say("Bitte alle drei Felder ausfüllen.");return}
try{localStorage.setItem("sd.server",s)}catch(e){}
$("go").disabled=true;say("Melde an …",true);
fetch("/pair",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({k:k,server:s,username:u,password:p})})
.then(function(r){return r.json().then(function(j){return{ok:r.ok,j:j}})})
.then(function(x){$("go").disabled=false;if(x.ok){$("p").value="";say("✓ Angemeldet – an der Box geht es gleich weiter.",true)}else say(x.j.error||"Anmeldung fehlgeschlagen")})
.catch(function(){$("go").disabled=false;say("Box nicht erreichbar")})}})();
</script></body></html>"""
