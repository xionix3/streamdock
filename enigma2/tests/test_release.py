# -*- coding: utf-8 -*-
"""Plugin-Updates ohne eigenen Server: neuestes GitHub-Release lesen und die ipk laden (gegen einen lokalen Fake-Server)."""
import json
import os
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "enigma2", "StreamDock"))
import sdrelease  # noqa: E402

assert sdrelease.build_of("v1.2.205") == 205 and sdrelease.build_of("") == 0
assert sdrelease.parse_release({"tag_name": "v1.2.9", "prerelease": True, "assets": []}) == (0, None)
assert sdrelease.parse_release({"tag_name": "v1.2.9", "assets": [{"name": "x.apk", "browser_download_url": "u"}]}) == (0, None)

PORT = []


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        if self.path == "/repos/x/y/releases/latest":
            body = json.dumps({"tag_name": "v1.2.210", "assets": [
                {"name": "StreamDock.apk", "browser_download_url": "http://127.0.0.1:%d/apk" % PORT[0]},
                {"name": "StreamDock-enigma2.ipk", "browser_download_url": "http://127.0.0.1:%d/ipk" % PORT[0]}]}).encode()
        elif self.path == "/ipk":
            body = b"IPKDATA"
        else:
            self.send_response(404)
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


srv = HTTPServer(("127.0.0.1", 0), H)
PORT.append(srv.server_address[1])
threading.Thread(target=srv.serve_forever, daemon=True).start()
gh = sdrelease.GitHubUpdates(repo="x/y", api="http://127.0.0.1:%d" % PORT[0])
assert gh.update_info(200) == {"available": True, "build": 210}
assert gh.update_info(210) == {"available": False, "build": 210}
d = tempfile.mkdtemp()
p = gh.download_update(os.path.join(d, "u.ipk"))
assert open(p, "rb").read() == b"IPKDATA"
srv.shutdown()
print("OK – Plugin-Updates aus GitHub-Releases")
