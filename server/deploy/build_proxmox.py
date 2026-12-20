"""Baut dist/streamdock-sync-proxmox.sh: Installer-Vorlage + eingebetteter Server-Code (tar.gz, base64)."""
import base64
import io
import os
import subprocess
import sys
import tarfile
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.dirname(HERE)


def files() -> list:
    """Alles, was der Server braucht: requirements.txt und der ganze app-Ordner (ohne Zwischenspeicher).
    Früher eine feste Liste – dort fehlte am 24.11. das neue app/gen.py und der Server startete nach dem Update nicht."""
    out = ["requirements.txt"]
    out += ["container/" + n for n in sorted(os.listdir(os.path.join(SERVER, "container")))]
    for root, dirs, names in os.walk(os.path.join(SERVER, "app")):
        dirs[:] = sorted(d for d in dirs if d != "__pycache__")
        for n in sorted(names):
            if not n.endswith((".pyc", ".pyo")):
                out.append(os.path.relpath(os.path.join(root, n), SERVER).replace(os.sep, "/"))
    return out


def payload(version: str = "") -> bytes:
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as tar:
        for rel in files():
            tar.add(os.path.join(SERVER, rel), arcname=rel)
        if version:
            # app/VERSION: angezeigte Version und Vergleich beim Selbst-Update
            data = (version + "\n").encode("ascii")
            info = tarfile.TarInfo("app/VERSION")
            info.size = len(data)
            info.mode = 0o644
            tar.addfile(info, io.BytesIO(data))
    return buf.getvalue()


def selfcheck(python: str, data: bytes) -> None:
    """Eingepackten Server auspacken und mit `python` importieren – fehlt eine Datei, scheitert der Build statt die Installation."""
    with tempfile.TemporaryDirectory() as tmp:
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
            try:
                tar.extractall(tmp, filter="data")
            except TypeError:                  # älteres Python ohne filter
                tar.extractall(tmp)
        env = dict(os.environ, STREAMDOCK_DB=os.path.join(tmp, "sd.db"), STREAMDOCK_EPG="0", STREAMDOCK_UPDATES="0", PYTHONPATH=tmp)
        code = "import app.main, app.cli; print('Paket vollständig:', len(app.main.app.routes), 'Routen')"
        subprocess.run([python, "-c", code], cwd=tmp, env=env, check=True)


def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(SERVER, "..", "dist")
    os.makedirs(out_dir, exist_ok=True)
    version = os.environ.get("STREAMDOCK_VERSION", "1.1.0")
    with open(os.path.join(HERE, "streamdock-sync-proxmox.sh.in"), encoding="utf-8") as fh:
        script = fh.read().replace("__VERSION__", version)
    data = payload(version)
    if len(sys.argv) > 2:                      # build_proxmox.py <Ausgabe> <Python mit den Server-Abhängigkeiten>
        selfcheck(sys.argv[2], data)
    b64 = base64.encodebytes(data).decode("ascii")
    path = os.path.join(out_dir, "streamdock-sync-proxmox.sh")
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(script.rstrip("\n") + "\n" + b64)
    os.chmod(path, 0o755)
    print(path, os.path.getsize(path), "Bytes")


if __name__ == "__main__":
    main()
