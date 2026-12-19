"""Vorschläge für Benutzernamen und Passwörter (Verwaltung → neuer Benutzer, Passwort zurücksetzen).

Passwörter: zwei kurze Wörter + vier Ziffern, z. B. „tanne-wolke-4827“ – mit der Fernbedienung
gut einzutippen, ~30 Bit Zufall (App-Anmeldungen sind zusätzlich gebremst: 5 Fehlversuche → 1 min Pause).
"""
import re
import secrets
import unicodedata

WORDS = """
acker adler ahorn amsel anker apfel arche ast atlas auge bach bagger ball banane bank bar bart baum becher beere berg
besen beutel biene birne blatt blitz blume boden bogen bohne boot brett brief brille brot bruecke brunnen buch burg
busch butter dach dachs damm daumen decke deich delfin dorf drache dose draht duene eber eiche eimer eis elch ente
erbse erde esel eule fackel faden fahne falke farn feder fee feld fels fenster ferse feuer fichte fisch flagge flasche
floh floss fluss fohlen forelle frosch fuchs funke gabel gans garten geige gipfel glas glocke gold gras grille hafen
hafer hahn hammer hase hecht hecke heft held hering herz heu himmel hirsch hof honig horn hose huhn hummel hund hut
igel insel jacke jaguar kaefer kahn kakao kamel kamin kanne karte kater kegel kerze kessel kiefer kirsche kissen
kiwi klee knopf koala koch koffer komet korb kran kranich krone kugel kuh kuppel lachs lager lampe land laterne laub
leiter lerche licht linde loewe loeffel luchs luft magnet mais mantel marder markt maus meer mond moos moewe muehle
muschel nadel nebel nest netz nuss oase ofen otter palme panda papier pfau pfeil pferd pilz pinsel planet pony quelle
rabe rad rakete rasen regen reh reiher rind ring robbe rose rucksack ruder saat sack salz sand sattel schaf schal
schiff schnee schuh see segel sessel sonne spatz specht spiegel stein stern stiefel storch strand strauch sturm
tal tanne tasse taube teich teller tiger tisch topf traube tulpe turm uhr ulme vogel wal wald wanne wasser welle
wiese wind wolke wurzel zange zebra zelt ziege zitrone zucker zug zweig
""".split()

ANIMALS = """
adler amsel biber dachs delfin drossel eule elch falke fink fuchs gams hase hirsch igel kauz koala kranich lachs
luchs marder moewe otter panda pinguin rabe reh robbe specht spatz storch taube tiger wal wiesel zebra
""".split()


def password() -> str:
    a, b = secrets.choice(WORDS), secrets.choice(WORDS)
    while b == a:
        b = secrets.choice(WORDS)
    return "%s-%s-%04d" % (a, b, secrets.randbelow(10000))


_UML = {"ä": "ae", "ö": "oe", "ü": "ue", "ß": "ss", "Ä": "ae", "Ö": "oe", "Ü": "ue"}


def slug(name: str) -> str:
    """„Oma Erna“ → „oma.erna“ (nur a–z, 0–9 und Punkte)."""
    s = "".join(_UML.get(ch, ch) for ch in (name or "").strip())
    s = unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode().lower()
    return re.sub(r"[^a-z0-9]+", ".", s).strip(".")[:40]


def username(display_name: str, taken) -> str:
    """Freier Benutzername: aus dem Anzeigenamen, sonst Tier + Zahl. `taken(name)` → True, wenn vergeben."""
    base = slug(display_name)
    if base:
        if not taken(base):
            return base
        for n in range(2, 100):
            if not taken("%s%d" % (base, n)):
                return "%s%d" % (base, n)
    for _ in range(200):
        cand = "%s%02d" % (secrets.choice(ANIMALS), secrets.randbelow(100))
        if not taken(cand):
            return cand
    return "benutzer%d" % secrets.randbelow(10 ** 6)
