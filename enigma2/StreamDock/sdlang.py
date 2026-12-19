# -*- coding: utf-8 -*-
"""
Sprache eines Films/einer Serie/Kategorie erkennen ("DE | Action", "|EN| Drama", "Deutsche Filme", "TR: Film …").
Python-Gegenstück zu core/Languages.kt – gleiche Regeln, gleiche Testfälle (tests/test_spec.py).
"""
from __future__ import annotations

import re

from sdcore import fold, raw_tokens

NAMES = [
    ("de", "Deutsch"), ("en", "Englisch"), ("tr", "Türkisch"), ("exyu", "Ex-YU / Balkan"), ("fr", "Französisch"),
    ("it", "Italienisch"), ("es", "Spanisch"), ("pl", "Polnisch"), ("nl", "Niederländisch"), ("pt", "Portugiesisch"),
    ("ar", "Arabisch"), ("ru", "Russisch"), ("ro", "Rumänisch"), ("hu", "Ungarisch"), ("cs", "Tschechisch"),
    ("el", "Griechisch"), ("sq", "Albanisch"), ("nordic", "Skandinavisch"), ("hi", "Indisch"),
]

# Eindeutige Wörter – zählen überall in der Kategorie
WORDS = {
    "german": "de", "deutsch": "de", "deutsche": "de", "deutscher": "de", "germany": "de", "deutschland": "de",
    "austria": "de", "osterreich": "de", "oesterreich": "de",
    "english": "en", "usa": "en", "british": "en",
    "turkish": "tr", "turk": "tr", "turkce": "tr", "turkiye": "tr",
    "french": "fr", "francais": "fr", "france": "fr",
    "italian": "it", "italiano": "it", "italia": "it",
    "spanish": "es", "espanol": "es", "latino": "es",
    "polish": "pl", "polski": "pl", "polska": "pl",
    "dutch": "nl", "nederlands": "nl",
    "portuguese": "pt", "portugues": "pt", "brasil": "pt", "brazil": "pt",
    "arabic": "ar", "arab": "ar",
    "russian": "ru", "russia": "ru",
    "romanian": "ro", "romania": "ro",
    "hungarian": "hu", "magyar": "hu",
    "czech": "cs", "cesky": "cs",
    "greek": "el", "greece": "el",
    "albanian": "sq", "shqip": "sq",
    "exyu": "exyu", "balkan": "exyu", "yugoslavia": "exyu", "croatian": "exyu", "serbian": "exyu", "bosnian": "exyu",
    "swedish": "nordic", "danish": "nordic", "norwegian": "nordic", "finnish": "nordic", "nordic": "nordic",
    "scandinavian": "nordic",
    "hindi": "hi", "bollywood": "hi", "indian": "hi",
}

# Kurzcodes – nur am Anfang/Ende der Kategorie oder als Titel-Präfix mit Trennzeichen
CODES = {
    "de": "de", "ger": "de", "deu": "de", "dt": "de", "at": "de", "ch": "de",
    "en": "en", "eng": "en", "uk": "en", "us": "en", "gb": "en",
    "tr": "tr", "tur": "tr",
    "fr": "fr", "fra": "fr", "fre": "fr",
    "it": "it", "ita": "it",
    "es": "es", "esp": "es", "spa": "es",
    "pl": "pl", "pol": "pl",
    "nl": "nl", "nld": "nl",
    "pt": "pt", "por": "pt", "br": "pt",
    "ar": "ar", "ara": "ar",
    "ru": "ru", "rus": "ru",
    "ro": "ro", "rom": "ro",
    "hu": "hu", "hun": "hu",
    "cz": "cs", "cs": "cs",
    "gr": "el",
    "al": "sq", "alb": "sq",
    "yu": "exyu", "hr": "exyu", "rs": "exyu", "ba": "exyu", "srb": "exyu",
    "se": "nordic", "dk": "nordic", "no": "nordic", "fi": "nordic", "swe": "nordic",
    "in": "hi", "ind": "hi",
}

_PREFIX = re.compile(r"^\s*[\[(|]?\s*([a-z]{2,3})\s*[\])|:\-–]")


def detect(category_name, title=""):
    """-> Sprachcode (de, en, tr, …) oder None"""
    if category_name:
        t = raw_tokens(category_name)
        for tok in t:
            if tok in WORDS:
                return WORDS[tok]
        for i in range(len(t) - 1):          # "EX-YU" -> "exyu"
            if t[i] + t[i + 1] in WORDS:
                return WORDS[t[i] + t[i + 1]]
        if t:
            if t[0] in CODES:
                return CODES[t[0]]
            if len(t) > 1 and t[-1] in CODES:
                return CODES[t[-1]]
        m = _PREFIX.search(fold(category_name))
        if m and m.group(1) in CODES:
            return CODES[m.group(1)]
    m = _PREFIX.search(fold(title or ""))
    if m and m.group(1) in CODES:
        return CODES[m.group(1)]
    return None


def preferred(setting):
    """'de,en' -> ['de', 'en']; '' -> [] (keine Bevorzugung)"""
    return [x for x in (setting or "").split(",") if x]


def rank(langs, category_name, title=""):
    """Sortier-Rang: bevorzugte Sprachen in ihrer Reihenfolge, dann ohne erkennbare Sprache, dann andere."""
    if not langs:
        return 0
    code = detect(category_name, title)
    if code in langs:
        return langs.index(code)
    return len(langs) if code is None else len(langs) + 1


def choices():
    """Auswahl für die Einstellungen"""
    return [("de", "Deutsch"), ("de,en", "Deutsch, dann Englisch")] + \
        [(c, n) for c, n in NAMES if c != "de"] + [("", "keine – alle gleich")]
