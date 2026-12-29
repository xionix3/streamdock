# -*- coding: utf-8 -*-
"""Gesicherte Verbindungen der Box (sdtls.py): Aufruf python3 enigma2/tests/test_tls.py (braucht openssl)."""
import http.server
import os
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from urllib.error import URLError
from urllib.request import Request

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "StreamDock"))
import sdaccount  # noqa: E402
import sdrelease  # noqa: E402
import sdtls  # noqa: E402

TMP = tempfile.mkdtemp()
CERT, KEY = os.path.join(TMP, "cert.pem"), os.path.join(TMP, "key.pem")
subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", KEY, "-out", CERT, "-days", "2", "-subj", "/CN=localhost",
                "-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1"], check=True, capture_output=True)


class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        body = b'{"tag_name": "v1.2.999", "assets": []}'
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
sctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
sctx.load_cert_chain(CERT, KEY)
srv.socket = sctx.wrap_socket(srv.socket, server_side=True)
threading.Thread(target=srv.serve_forever, daemon=True).start()
URL = "https://127.0.0.1:%d/" % srv.server_address[1]
fails = []


def check(ok, name):
    print(("OK     " if ok else "FEHLER ") + name)
    if not ok:
        fails.append(name)


def refused(f):
    try:
        f()
    except URLError as e:
        return "Zertifikat von" in str(e.reason)
    return False


# Updates: ohne gültiges Zertifikat gibt es keins – auch nicht aus dem Heimnetz
check(refused(lambda: sdtls.open_url(Request(URL), 5)), "ungültiges Zertifikat abgelehnt")
check(refused(lambda: sdrelease.GitHubUpdates(api=URL).latest()), "Update: ungültiges Zertifikat abgelehnt")
# Eigener Server im Heimnetz: selbst ausgestelltes Zertifikat reicht
check(sdtls.open_url(Request(URL), 5, own=True).status == 200, "eigener Server im Heimnetz")
check(sdaccount.Account(URL)._open(Request(URL), 5).status == 200, "Konto: eigener Server im Heimnetz")
home, sdtls.at_home = sdtls.at_home, lambda host: False
check(refused(lambda: sdtls.open_url(Request(URL), 5, own=True)), "eigener Server im Internet: abgelehnt")
try:
    sdaccount.Account(URL).call("GET", "/x")
    text = ""
except sdaccount.AccountError as e:
    text = str(e)
check("Zertifikat" in text and "Uhrzeit" in text, "verständliche Meldung: " + text)
sdtls.at_home = home
# Zertifizierungsstelle aus der mitgelieferten Liste: geprüft und angenommen
roots, sdtls.ROOTS = sdtls.ROOTS, CERT
check(sdtls.open_url(Request(URL), 5).status == 200, "bekannte Stelle: angenommen")
sdtls.ROOTS = os.path.join(TMP, "gibt-es-nicht.pem")
check(refused(lambda: sdtls.open_url(Request(URL), 5)), "Liste fehlt: nur die der Box")
sdtls.ROOTS = roots
for host, want in {"192.168.1.4": True, "10.0.0.7": True, "127.0.0.1": True, "[fd00::1]": True, "server": True, "nas.local": True, "fritz.box": True,
                   "8.8.8.8": False, "1.2.3.4": False, "": False, "localhost": True}.items():
    check(sdtls.at_home(host) is want, "Heimnetz %r: %s" % (host, want))

# Die Liste selbst: vollständig lesbar und noch mindestens zwei Jahre gültig
ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
ctx.load_verify_locations(cafile=sdtls.ROOTS)
certs = ctx.get_ca_certs()
check(len(certs) == open(sdtls.ROOTS).read().count("BEGIN CERTIFICATE") >= 25, "roots.pem: %d Zertifikate" % len(certs))
soon = [dict(x[0] for x in c["subject"]).get("commonName") for c in certs if ssl.cert_time_to_seconds(c["notAfter"]) < time.time() + 2 * 365 * 86400]
check(not soon, "roots.pem: läuft bald ab: %s" % (soon or "keins"))
names = " ".join(str(c["subject"]) for c in certs)
check(all(n in names for n in ("ISRG Root X1", "USERTrust ECC", "DigiCert Global Root G2", "GTS Root R1", "Sectigo")), "roots.pem: die wichtigsten sind dabei")
print("== " + ("alles in Ordnung" if not fails else "FEHLER: " + ", ".join(fails)))
sys.exit(1 if fails else 0)
