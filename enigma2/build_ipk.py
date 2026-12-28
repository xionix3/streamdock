# -*- coding: utf-8 -*-
"""Baut enigma2-plugin-extensions-streamdock_<version>_all.ipk (ohne opkg-Tools, nur Standardbibliothek)."""
import io
import os
import shutil
import sys
import tarfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
PKG = "enigma2-plugin-extensions-streamdock"
TARGET = "usr/lib/enigma2/python/Plugins/Extensions/StreamDock"
IMAGE_DIRS = ["images", "images/hd"]
PACKAGES = ["segno"]          # mitgelieferte Bibliotheken (QR-Code für „Mit Handy anmelden“)


def files(src):
    """Alle Python-Dateien des Plugins, Stammzertifikate und Symbol – keine feste Liste mehr (dort fehlten sonst neue Module)."""
    return sorted(f for f in os.listdir(src) if f.endswith((".py", ".pem"))) + ["plugin.png"]


def tar_gz(entries):
    """entries: [(arcname, bytes|None für Ordner, mode)]"""
    buf = io.BytesIO()
    now = int(time.time())
    with tarfile.open(fileobj=buf, mode="w:gz", format=tarfile.GNU_FORMAT) as tar:
        for name, data, mode in entries:
            ti = tarfile.TarInfo(name)
            ti.mtime, ti.uid, ti.gid, ti.uname, ti.gname, ti.mode = now, 0, 0, "root", "root", mode
            if data is None:
                ti.type = tarfile.DIRTYPE
                tar.addfile(ti)
            else:
                ti.size = len(data)
                tar.addfile(ti, io.BytesIO(data))
    return buf.getvalue()


def ar(members):
    out = io.BytesIO()
    out.write(b"!<arch>\n")
    now = int(time.time())
    for name, data in members:
        hdr = "%-16s%-12d%-6d%-6d%-8s%-10d`\n" % (name, now, 0, 0, "100644", len(data))
        out.write(hdr.encode("ascii"))
        out.write(data)
        if len(data) % 2:
            out.write(b"\n")
    return out.getvalue()


def main():
    version = os.environ.get("STREAMDOCK_VERSION", "1.1.0")
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "dist")
    os.makedirs(out_dir, exist_ok=True)
    src = os.path.join(HERE, "StreamDock")
    shutil.copy(os.path.join(ROOT, "spec", "presets-dach.tsv"), os.path.join(src, "presets-dach.tsv"))

    data = []
    parts = TARGET.split("/")
    for i in range(1, len(parts) + 1):
        data.append(("./" + "/".join(parts[:i]) + "/", None, 0o755))
    for f in files(src) + ["presets-dach.tsv"]:
        with open(os.path.join(src, f), "rb") as fh:
            data.append(("./%s/%s" % (TARGET, f), fh.read(), 0o644))
    for pkg in PACKAGES:
        data.append(("./%s/%s/" % (TARGET, pkg), None, 0o755))
        for f in sorted(os.listdir(os.path.join(src, pkg))):
            if f.endswith(".py") or f == "LICENSE":
                with open(os.path.join(src, pkg, f), "rb") as fh:
                    data.append(("./%s/%s/%s" % (TARGET, pkg, f), fh.read(), 0o644))
    # Grafiken der Oberfläche (Glasflächen, Symbole) – Full HD und HD
    for d in IMAGE_DIRS:
        data.append(("./%s/%s/" % (TARGET, d), None, 0o755))
        for f in sorted(os.listdir(os.path.join(src, d))):
            if f.endswith(".png"):
                with open(os.path.join(src, d, f), "rb") as fh:
                    data.append(("./%s/%s/%s" % (TARGET, d, f), fh.read(), 0o644))
    # Build-Nummer für Plugin-Updates über den eigenen Server
    data.append(("./%s/build.txt" % TARGET, os.environ.get("STREAMDOCK_BUILD", "0").encode("ascii"), 0o644))

    control = (
        "Package: %s\nVersion: %s\nDescription: StreamDock - IPTV-Senderlisten mit stabilen Favoriten (AT/DE)\n"
        "Section: extra\nPriority: optional\nMaintainer: Patrick\nArchitecture: all\nSource: https://github.com/xionix3/StreamDock\n"
        % (PKG, version)
    )
    postinst = (
        "#!/bin/sh\nmkdir -p /etc/enigma2/streamdock\n"
        "echo \"StreamDock installiert - bitte GUI neu starten (Menue > Standby > Neustart der GUI).\"\nexit 0\n"
    )
    postrm = (
        "#!/bin/sh\nif [ \"$1\" = \"remove\" ] || [ \"$1\" = \"purge\" ]; then\n"
        "  rm -rf /usr/lib/enigma2/python/Plugins/Extensions/StreamDock\nfi\nexit 0\n"
    )
    ctrl = tar_gz([("./", None, 0o755), ("./control", control.encode(), 0o644),
                   ("./postinst", postinst.encode(), 0o755), ("./postrm", postrm.encode(), 0o755)])
    ipk = ar([("debian-binary", b"2.0\n"), ("control.tar.gz", ctrl), ("data.tar.gz", tar_gz(data))])
    path = os.path.join(out_dir, "%s_%s_all.ipk" % (PKG, version))
    with open(path, "wb") as fh:
        fh.write(ipk)
    shutil.copy(path, os.path.join(out_dir, "StreamDock-enigma2.ipk"))
    print(path, len(ipk), "Bytes")


if __name__ == "__main__":
    main()
