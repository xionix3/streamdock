#!/usr/bin/env python3
"""Website für GitHub Pages bauen: site/ kopieren, datenschutz.html aus DATENSCHUTZ.md erzeugen.
   python3 site/build.py <Zielordner>      (braucht: pip install markdown)"""
import pathlib, shutil, sys
import markdown

root = pathlib.Path(__file__).resolve().parent
out = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "_site")
if out.exists():
    shutil.rmtree(out)
shutil.copytree(root, out, ignore=shutil.ignore_patterns("build.py", "__pycache__"))

body = markdown.markdown((root.parent / "DATENSCHUTZ.md").read_text(encoding="utf-8"), extensions=["tables"])
(out / "datenschutz.html").write_text(f"""<!DOCTYPE html>
<html lang="de">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Datenschutz – StreamDock</title>
<link rel="icon" href="img/favicon.png">
<link rel="stylesheet" href="style.css">
</head>
<body>
<header class="top"><a class="brand" href="./"><img src="img/icon-192.png" width="36" height="36" alt="">StreamDock</a></header>
<article class="legal">
<a class="back" href="./">← Zurück zu StreamDock</a>
{body}
<p><a href="impressum.html">Impressum</a></p>
<p><a class="maker" href="https://www.geister-it.at/"><img src="img/geister-it-64.webp" width="44" height="44" alt="">Geister-IT</a></p>
</article>
</body>
</html>
""", encoding="utf-8")
print("Website gebaut:", out)
