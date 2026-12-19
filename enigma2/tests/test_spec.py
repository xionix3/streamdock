# -*- coding: utf-8 -*-
"""Prüft die Python-Portierung gegen die gemeinsamen Testvektoren (spec/). Aufruf: python3 enigma2/tests/test_spec.py"""
import os
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "enigma2", "StreamDock"))
import sdcore as c  # noqa: E402

SPEC = os.path.join(ROOT, "spec")
fails = []


def normalization():
    for line in open(os.path.join(SPEC, "normalization.tsv"), encoding="utf-8"):
        line = line.rstrip("\n")
        if not line.strip() or line.startswith("#"):
            continue
        inp, key, slot, quality = line.split("\t")
        n = c.normalize(inp)
        got = (n.key, n.slot_key or "-", n.quality)
        if got != (key, slot, quality):
            fails.append("normalize(%r): erwartet %r, bekommen %r" % (inp, (key, slot, quality), got))


def resolver():
    title, old, new, fav = "", [], [], ""

    def ch(p):
        return c.Channel(p[1], p[2], c.LIVE, p[3], p[3], (p[4] if len(p) > 4 else "") or None)
    for line in open(os.path.join(SPEC, "resolver-scenarios.tsv"), encoding="utf-8"):
        line = line.rstrip("\n")
        if not line.strip() or line.startswith("#"):
            continue
        p = line.split("\t")
        if p[0] == "title":
            title, old, new = p[1], [], []
        elif p[0] == "old":
            old.append(ch(p))
        elif p[0] == "new":
            new.append(ch(p))
        elif p[0] == "fav":
            fav = p[1]
        elif p[0] == "expect":
            src = c.Catalog(old).by_id(c.LIVE, fav)
            f = c.Favorite.from_channel(src, "f1")
            got, method, score = c.resolve(f, c.Catalog(new))
            gid = got.stream_id if got else "-"
            if (gid, method) != (p[1], p[2]):
                fails.append("Szenario %r: erwartet %s %s, bekommen %s %s (%.2f)" % (title, p[1], p[2], gid, method, score))


def presets():
    entries = c.load_presets(os.path.join(SPEC, "presets-dach.tsv"))
    cat = c.Catalog([
        c.Channel("1", "AT: ORF 1 HD", category_name="AT| Österreich"),
        c.Channel("2", "AT: ORF 1 SD", category_name="AT| Österreich"),
        c.Channel("3", "ORF2 W FHD", category_name="ÖSTERREICH"),
        c.Channel("4", "|DE| SKY SPORT 1 HD", category_name="DE| Sky Sport"),
        c.Channel("5", "|DE| SKY SPORT 1 FHD", category_name="DE| Sky Sport"),
        c.Channel("6", "|DE| SKY SPORT 1 RAW FHD", category_name="DE| Sky Sport"),
        c.Channel("7", "UK: Sky Sports 1 HD", category_name="UK Sports"),
        c.Channel("8", "Sky Sport 1 HD", category_name="UK"),
        c.Channel("9", "DE: Sport1 HD", category_name="DE Sport"),
        c.Channel("10", "DE: DAZN 1 HD", category_name="DE Sport"),
        c.Channel("11", "DE: Das Erste HD", category_name="DE Vollprogramm"),
        c.Channel("12", "DE: ZDF HD", category_name="DE Vollprogramm"),
        c.Channel("13", "DE: ZDFneo HD", category_name="DE Vollprogramm"),
        c.Channel("14", "DE: Kabel1 HD", category_name="DE Vollprogramm"),
    ])
    got = dict((e.name, ch.stream_id) for e, ch in c.match_presets(entries, cat))
    exp = {"ORF 1": "1", "ORF 2": "3", "Sky Sport 1": "5", "Sport1": "9", "DAZN 1": "10",
           "Das Erste": "11", "ZDF": "12", "ZDFneo": "13", "Kabel Eins": "14"}
    if got != exp:
        fails.append("Senderpaket: erwartet %r, bekommen %r" % (exp, got))
    n = [0]

    def nid():
        n[0] += 1
        return "id%d" % n[0]
    m = c.match_presets(entries, cat)
    first = c.apply_presets([], m, set(), nid, entries)
    again = c.apply_presets(first, m, set(), nid, entries)
    if len(again) != len(first):
        fails.append("Senderpaket dupliziert")
    rest = [f for f in first if f.preset_id != "dach:zdf"]
    if any(f.preset_id == "dach:zdf" for f in c.apply_presets(rest, m, {"dach:zdf"}, nid, entries)):
        fails.append("gelöschter Paket-Sender kam zurück")


def search_and_m3u():
    cat = c.Catalog([c.Channel(str(100 + i), "NFL  | %02d - Event %d" % (i, i), category_name="NFL") for i in range(1, 13)]
                    + [c.Channel("200", "US: NFL NETWORK", category_name="US Sport")])
    ids = [x.stream_id for x in c.search(cat, "nfl", category_keys={"nfl"})]
    if ids != [str(100 + i) for i in range(1, 13)]:
        fails.append("Suche NFL: %r" % ids)
    text = ('#EXTM3U\n#EXTINF:-1 tvg-id="sky1.de" group-title="DE | Sport, Live",DE: SKY SPORT 1 HD\n'
            'http://h:8080/live/u/p/12345.ts\n#EXTINF:-1 group-title="Filme",Ein Film, mit Komma (2024)\n'
            'http://h:8080/movie/u/p/999.mkv\n')
    lst = c.parse_m3u(text.splitlines())
    if [(x.stream_id, x.name, x.kind) for x in lst] != [("12345", "DE: SKY SPORT 1 HD", "LIVE"),
                                                         ("999", "Ein Film, mit Komma (2024)", "MOVIE")]:
        fails.append("M3U: %r" % [(x.stream_id, x.name, x.kind) for x in lst])


def languages():
    """Gleiche Fälle wie core/CoreSpec.kt (Languages.detect)."""
    import sdlang
    cases = [
        ("DE | Action", "John Wick", "de"), ("|EN| Drama", "Oppenheimer", "en"), ("Deutsche Filme 2024", "Irgendwas", "de"),
        ("TÜRK FILMLERI", "Ayla", "tr"), ("TR: Aksiyon", "Film", "tr"), ("4K UHD Movies", "DE - Der Schuh des Manitu", "de"),
        ("Action", "It Follows", "-"), ("NETFLIX SERIEN [DE]", "Dark", "de"), ("EX-YU FILMOVI", "Film", "exyu"),
        ("Movies EN", "Title", "en"), ("Make It Big", "Some Movie", "-"), ("FR - Films", "Amélie", "fr"),
        ("Serien", "DE – Dark", "de"),
    ]
    for cat, title, exp in cases:
        got = sdlang.detect(cat, title) or "-"
        if got != exp:
            fails.append("Sprache(%r, %r): erwartet %s, bekommen %s" % (cat, title, exp, got))
    langs = sdlang.preferred("de,en")
    order = sorted(["FR - Films", "Action", "EN - Drama", "DE | Krimi"], key=lambda n: sdlang.rank(langs, n))
    if order != ["DE | Krimi", "EN - Drama", "Action", "FR - Films"]:
        fails.append("Sprach-Reihenfolge: %r" % order)


def preset_copy():
    a = open(os.path.join(SPEC, "presets-dach.tsv"), encoding="utf-8").read()
    p = os.path.join(ROOT, "enigma2", "StreamDock", "presets-dach.tsv")
    if os.path.exists(p) and open(p, encoding="utf-8").read() != a:
        fails.append("enigma2/StreamDock/presets-dach.tsv weicht von spec/ ab – enigma2/build_ipk.py ausführen")


if __name__ == "__main__":
    preset_copy()
    normalization()
    resolver()
    presets()
    search_and_m3u()
    languages()
    for f in fails:
        print("FEHLER:", f)
    print("OK – alle Python-Tests bestanden" if not fails else "%d Fehler" % len(fails))
    sys.exit(1 if fails else 0)
