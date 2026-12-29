# -*- coding: utf-8 -*-
"""
StreamDock Kernlogik für Enigma2 – Python-Portierung von core/ (Kotlin).
Muss sich identisch verhalten: geprüft durch die gemeinsamen Testvektoren in spec/.
Keine Abhängigkeiten außer der Standardbibliothek (Python 3).
"""
from __future__ import annotations

import hashlib
import hmac
import os
import re
import unicodedata

LIVE, MOVIE, SERIES = "LIVE", "MOVIE", "SERIES"
QUALITY_RANK = {"UNKNOWN": 0, "SD": 1, "HD": 2, "FHD": 3, "UHD": 4}

# ------------------------------------------------------------------ Normalisierung

_QUALITY = {
    "sd": "SD", "480p": "SD", "576p": "SD", "lq": "SD",
    "hd": "HD", "720p": "HD", "hq": "HD",
    "fhd": "FHD", "1080p": "FHD", "1080i": "FHD",
    "uhd": "UHD", "4k": "UHD", "2160p": "UHD", "8k": "UHD",
}
_NOISE = {
    "hevc", "h265", "h264", "x265", "x264", "avc",
    "raw", "backup", "bkp", "bk", "alt", "test", "new", "neu",
    "50fps", "60fps", "25fps", "fps",
    "vip", "premium", "prem",
    "multi", "multiaudio", "multisub", "sub", "subs",
    "ac3", "eac3", "dd", "dolby", "atmos",
    "geo", "geoblocked", "only",
}
_NUMBER_WORDS = {
    "eins": "1", "zwei": "2", "drei": "3", "vier": "4",
    "one": "1", "two": "2", "three": "3", "four": "4", "five": "5",
}
_NON_ALNUM = re.compile(r"[^a-z0-9+]+")
_LETTER_DIGIT = re.compile(r"(?<=[a-z])(?=[0-9])|(?<=[0-9])(?=[a-z])")
# Event-/Platz-Kanäle: ein fester Teil (Platz) und ein Event-Text, den der Anbieter laufend tauscht.
# Reihenfolge wichtig; Formate der Schlüssel: A/A2 "präfix#nummer", sonst "fester teil#". Alle Muster stammen aus echten
# Senderlisten (Dezember 2026) – siehe spec/normalization.tsv.
_CC = r"(?:[a-z]{2,3}(?:/[a-z]{2,3})?\s*[|:]\s*)?"            # optionales Länderkürzel "UK:", "DE |", "BE/FR:"
# E: "Event @ Datum :Dienst LAND  12" bzw. leer ":Viaplay SE  19" – fester Teil HINTEN
_SLOT_E = re.compile(r"(.*):\s*([^:|]*?[a-z][^:|]*?)\s+([0-9]{1,3})\s*", re.ASCII)
# D: "NEXT | Spiel | Datum | 8K EXCLUSIVE | DE: DAZN PPV 12" – letzter Teil "LAND: Name Nummer"
_SLOT_D = re.compile(r"(.*)\|\s*([a-z]{2,3}(?:/[a-z]{2,3})?\s*:\s*[^|]*?[a-z][^|]*?\s[0-9]{1,3})\s*", re.ASCII)
# A: "NFL | 15 - Spiel", "PPV: 05 | UFC 310", "NHL | 4K -"
_SLOT_A = re.compile(r"\s*(" + _CC + r"[^|:]+?)\s*[|:]\s*([0-9]{1,3}|4k|uhd|fhd)\s*(?:(?:[-–—|]|:(?![0-9]))\s*(.*?))?\s*",
                     re.ASCII)  # ":" direkt vor Ziffern ist eine Uhrzeit ("PSF01 | 12:00 …"), kein Trenner
# A2: "UEFA - 19 Spiel" (gleiche Liste hat auch "UEFA | 37 -")
_SLOT_A2 = re.compile(r"\s*([^|:0-9]*?[a-z][^|:0-9]*?)\s+[-–—]\s+([0-9]{1,3})(?:\s+(.*?))?\s*", re.ASCII)
# G: "Setanta | Event 16", "Super League Plus | Event 4 Spiel …"
_SLOT_G = re.compile(r"\s*(" + _CC + r"[^|:]+?)\s*\|\s*((?:event|match|board|court|game)\s+[0-9]{1,3})\b\s*(.*?)\s*", re.ASCII)
# B: fester Teil, der mit einer Nummer endet, vor dem ersten Trenner: "DAZN 2 | Spiel", "PDC Board 03 : …",
#    "Live Football 13:", "(MX) (VIX 01) | …", "US (ESPN+ 001) | …", "UK: EU GAME PASS 2 - NO EVENT -"
#    (nicht "UK: LIGUE 1 PPV | MATCH 6" – Wörter nach der Nummer –, nicht "F1: FAHRER | TEAM" – braucht 2 Buchstaben)
_SLOT_B = re.compile(r"\s*(" + _CC + r"[^|:]*?[a-z]{2}[^|:]*?(?<![/0-9])[0-9]+[)\]]?)\s*([|:]|\s[-–—]\s)\s*(.*?)\s*",
                     re.ASCII)  # "24/7" ist keine Nummer
_EVENTISH = re.compile(r"no event|\bvs?\b|@|\||[0-9]{1,2}[:.][0-9]{2}|[0-9]{1,2} ?[ap]m\b", re.ASCII)       # " - " trennt nur bei Event-Text („SPECTRUM NEWS 1 - DAYTON“ nicht)
# T: nur Name mit Nummer am Ende ("PPV EVENT 36", "UK: TNT SPORTS EVENT 10") – gleicher Schlüssel wie mit Event-Text
_SLOT_T = re.compile(r"\s*(.*?[a-z].*?\s[0-9]{1,3})\s*", re.ASCII)


def fold(s):
    t = unicodedata.normalize("NFKD", s)
    t = "".join(ch for ch in t if not unicodedata.category(ch).startswith("M"))
    for a, b in (("ß", "ss"), ("ø", "o"), ("Ø", "o"), ("æ", "ae"), ("œ", "oe"), ("ł", "l"), ("đ", "d")):
        t = t.replace(a, b)
    return t.lower()


def _strip_zeros(d):
    return d.lstrip("0") or "0"


def raw_tokens(s):
    folded = fold(s).replace("+", " plus ")
    out = []
    for part in _NON_ALNUM.split(folded):
        if not part:
            continue
        if part in _QUALITY or part in _NOISE:
            out.append(part)
            continue
        nw = _NUMBER_WORDS.get(part)
        if nw is not None:
            out.append(nw)
            continue
        for p in _LETTER_DIGIT.split(part):
            if not p:
                continue
            out.append(_strip_zeros(p) if p.isdigit() else p)
    return out


def key_of(raw):
    allt = raw_tokens(raw)
    kept = [t for t in allt if t not in _QUALITY and t not in _NOISE]
    return " ".join(kept or allt)


COUNTRY_TOKENS = {
    "de": "de", "ger": "de", "deu": "de", "germany": "de", "deutschland": "de", "deutsch": "de",
    "at": "at", "aut": "at", "austria": "at", "osterreich": "at", "oesterreich": "at",
    "ch": "ch", "uk": "uk", "us": "us", "dach": "dach",
}


def core_key_of(tokens, key):
    return " ".join(tokens[1:]) if len(tokens) > 1 and tokens[0] in COUNTRY_TOKENS else key


def category_key(name):
    if not name:
        return None
    k = key_of(name)
    return k or None


def detect_slot(raw):
    f = fold(raw)

    def stable(text, ev):
        k = key_of(text)
        return (k + "#", (ev or "").strip() or None) if k else (None, None)

    m = _SLOT_E.fullmatch(f)
    if m and (not m.group(1).strip() or "@" in m.group(1)):
        return stable(m.group(2) + " " + m.group(3), m.group(1))
    m = _SLOT_D.fullmatch(f)
    if m:
        return stable(m.group(2), m.group(1))
    for rx in (_SLOT_A, _SLOT_A2):
        m = rx.fullmatch(f)
        if m:
            prefix = key_of(m.group(1))
            if prefix and not (len(prefix) == 2 and prefix.isalpha()):   # "US: 007: Titel" – nur Länderkürzel
                slot = m.group(2)
                if slot.isdigit():
                    slot = _strip_zeros(slot)
                return prefix + "#" + slot, (m.group(3) or "").strip() or None
    m = _SLOT_B.fullmatch(f)
    if m and (m.group(2) in "|:" or _EVENTISH.search(m.group(3))):
        return stable(m.group(1), m.group(3))
    m = _SLOT_G.fullmatch(f)
    if m:
        return stable(m.group(1) + " " + m.group(2), m.group(3))
    m = _SLOT_T.fullmatch(f)
    if m:
        return stable(m.group(1), None)
    return None, None


class Norm(object):
    __slots__ = ("raw", "key", "tokens", "extra", "quality", "slot_key", "event_text")

    def __init__(self, raw, key, tokens, extra, quality, slot_key, event_text):
        self.raw, self.key, self.tokens, self.extra = raw, key, tokens, extra
        self.quality, self.slot_key, self.event_text = quality, slot_key, event_text


def normalize(raw):
    allt = raw_tokens(raw)
    quality = "UNKNOWN"
    key_tokens, extra = [], []
    for t in allt:
        q = _QUALITY.get(t)
        if q is not None:
            if QUALITY_RANK[q] > QUALITY_RANK[quality]:
                quality = q
            extra.append(t)
        elif t in _NOISE:
            extra.append(t)
        else:
            key_tokens.append(t)
    if not key_tokens:
        key_tokens = list(allt)
    slot, ev = detect_slot(raw)
    return Norm(raw, " ".join(key_tokens), key_tokens, extra, quality, slot, ev)


# ------------------------------------------------------------------ Ähnlichkeit

def levenshtein(a, b, limit):
    """Editierdistanz inkl. Vertauschung benachbarter Zeichen, mit Abbruch."""
    if abs(len(a) - len(b)) > limit:
        return limit + 1
    prev2 = [0] * (len(b) + 1)
    prev = list(range(len(b) + 1))
    cur = [0] * (len(b) + 1)
    for i in range(1, len(a) + 1):
        cur[0] = i
        row_min = cur[0]
        for j in range(1, len(b) + 1):
            c = 0 if a[i - 1] == b[j - 1] else 1
            v = min(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + c)
            if i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                v = min(v, prev2[j - 2] + 1)
            cur[j] = v
            if v < row_min:
                row_min = v
        if row_min > limit + 1:
            return limit + 1
        prev2, prev, cur = prev, cur, prev2
    return prev[len(b)]


def token_dice(a, b):
    if not a or not b:
        return 0.0
    used = [False] * len(b)
    hits = 0.0
    for x in a:
        best, bi = 0.0, -1
        for i, y in enumerate(b):
            if used[i]:
                continue
            if x == y:
                s = 1.0
            elif x[0].isdigit() or y[0].isdigit():
                s = 0.0
            elif min(len(x), len(y)) >= 3 and (x.startswith(y) or y.startswith(x)):
                s = 0.85
            elif min(len(x), len(y)) >= 4 and levenshtein(x, y, 1) <= 1:
                s = 0.9
            else:
                s = 0.0
            if s > best:
                best, bi = s, i
        if bi >= 0:
            used[bi] = True
            hits += best
    return 2 * hits / (len(a) + len(b))


def jaro_winkler(s1, s2):
    if s1 == s2:
        return 1.0
    if not s1 or not s2:
        return 0.0
    rng = max(0, max(len(s1), len(s2)) // 2 - 1)
    m1, m2 = [False] * len(s1), [False] * len(s2)
    matches = 0
    for i in range(len(s1)):
        lo, hi = max(0, i - rng), min(i + rng + 1, len(s2))
        for j in range(lo, hi):
            if m2[j] or s1[i] != s2[j]:
                continue
            m1[i] = m2[j] = True
            matches += 1
            break
    if matches == 0:
        return 0.0
    t = k = 0
    for i in range(len(s1)):
        if not m1[i]:
            continue
        while not m2[k]:
            k += 1
        if s1[i] != s2[k]:
            t += 1
        k += 1
    m = float(matches)
    jaro = (m / len(s1) + m / len(s2) + (m - t / 2.0) / m) / 3.0
    prefix = 0
    while prefix < min(4, len(s1), len(s2)) and s1[prefix] == s2[prefix]:
        prefix += 1
    return jaro + prefix * 0.1 * (1 - jaro)


def _numbers(tokens):
    return sorted(t for t in tokens if t[0].isdigit())


def similarity(a, b):
    if a.key == b.key:
        return 1.0
    if _numbers(a.tokens) != _numbers(b.tokens):
        return 0.0
    return max(token_dice(a.tokens, b.tokens), jaro_winkler(a.key, b.key) * 0.97)


# ------------------------------------------------------------------ Katalog

class Channel(object):
    __slots__ = ("stream_id", "name", "kind", "category_id", "category_name", "epg_id", "logo", "number", "url",
                 "extension", "archive", "norm", "category_key")

    def __init__(self, stream_id, name, kind=LIVE, category_id=None, category_name=None, epg_id=None, logo=None,
                 number=None, url=None, extension=None, archive=0):
        self.stream_id, self.name, self.kind = str(stream_id), name, kind
        self.category_id, self.category_name = category_id, category_name
        self.epg_id, self.logo, self.number, self.url, self.extension = epg_id or None, logo, number, url, extension
        self.archive = archive                  # so viele Tage speichert der Anbieter die Sendungen, 0 = gar nicht
        self.norm = normalize(name)
        self.category_key = category_key(category_name)


class Catalog(object):
    def __init__(self, channels):
        self.items = list(channels)
        self._id, self._key, self._slot, self._epg, self._cat, self._core = {}, {}, {}, {}, {}, {}
        for c in self.items:
            self._id[(c.kind, c.stream_id)] = c
            self._key.setdefault((c.kind, c.norm.key), []).append(c)
            if c.norm.slot_key:
                self._slot.setdefault((c.kind, c.norm.slot_key), []).append(c)
            if c.epg_id and c.epg_id.strip():
                self._epg.setdefault((c.kind, c.epg_id.lower()), []).append(c)
            self._cat.setdefault(c.category_key, []).append(c)
            self._core.setdefault((c.kind, core_key_of(c.norm.tokens, c.norm.key).replace(" ", "")), []).append(c)

    def by_id(self, kind, sid):
        return self._id.get((kind, sid)) if sid is not None else None

    def by_key(self, kind, key):
        return self._key.get((kind, key), [])

    def by_slot(self, kind, slot):
        return self._slot.get((kind, slot), [])

    def by_epg(self, kind, epg):
        return self._epg.get((kind, epg.lower()), [])

    def by_core(self, kind, core):
        """Name ohne Länderkürzel; Leerzeichen zählen nicht ("ServusTV" = "Servus TV")."""
        return self._core.get((kind, core.replace(" ", "")), [])

    def in_category(self, ck):
        return self._cat.get(ck, [])


# ------------------------------------------------------------------ Favoriten

class Favorite(object):
    FIELDS = ("id", "kind", "label", "anchor_key", "slot_key", "epg_id", "category_key", "quality",
              "last_stream_id", "position", "group", "preset_id")

    def __init__(self, **kw):
        for f in self.FIELDS:
            setattr(self, f, kw.get(f))
        if self.position is None:
            self.position = 0
        if not self.group:
            self.group = "Favoriten"
        if not self.quality:
            self.quality = "UNKNOWN"

    @classmethod
    def from_channel(cls, c, fid, group="Favoriten", position=0, label=None, preset_id=None):
        return cls(id=fid, kind=c.kind, label=label or c.name, anchor_key=c.norm.key, slot_key=c.norm.slot_key,
                   epg_id=(c.epg_id or None), category_key=c.category_key, quality=c.norm.quality,
                   last_stream_id=c.stream_id, position=position, group=group, preset_id=preset_id)

    def to_dict(self):
        return dict((f, getattr(self, f)) for f in self.FIELDS)

    @classmethod
    def from_dict(cls, d):
        return cls(**dict((f, d.get(f)) for f in cls.FIELDS))


EPG_MIN, RENAME_MIN, FUZZY_MIN_CATEGORY, FUZZY_MIN_GLOBAL = 0.60, 0.80, 0.90, 0.93
CERTAIN = {"SAME_ID", "SAME_KEY", "NAME", "SLOT", "EPG_ID"}


def _anchor(f):
    toks = [t for t in (f.anchor_key or "").split(" ") if t]
    return Norm(f.label, f.anchor_key, toks, [], f.quality, f.slot_key, None)


def _order_key(f):
    def k(c):
        return (0 if c.stream_id == f.last_stream_id else 1,
                0 if c.category_key == f.category_key else 1,
                abs(QUALITY_RANK[c.norm.quality] - (QUALITY_RANK["FHD"] if f.quality in (None, "UNKNOWN") else QUALITY_RANK.get(f.quality, 0))),
                -QUALITY_RANK[c.norm.quality],
                len(c.name),
                c.stream_id)
    return k


def _pick(cands, f):
    return min(cands, key=_order_key(f)) if cands else None


def _best_fuzzy(anchor, pool, minimum):
    best, best_score = None, 0.0
    first = anchor.tokens[0] if anchor.tokens else None
    for c in pool:
        if first is not None and not any(t[:3] == first[:3] for t in c.norm.tokens) and \
                not any(any(ct[:3] == t[:3] for ct in c.norm.tokens) for t in anchor.tokens):
            continue
        s = similarity(anchor, c.norm)
        if s > best_score:
            best, best_score = c, s
    return (best, best_score) if best is not None and best_score >= minimum else None


def fav_slot(f):
    """Platz des Favoriten; ältere Favoriten (vor neuen Platz-Mustern angelegt) aus dem gemerkten Namen."""
    return f.slot_key or detect_slot(f.label or "")[0]


def resolve(f, cat):
    """-> (channel|None, method, score)"""
    anchor = _anchor(f)
    slot = fav_slot(f)
    prev = cat.by_id(f.kind, f.last_stream_id)
    if prev is not None and (prev.norm.key == f.anchor_key or (slot and prev.norm.slot_key == slot)):
        return prev, "SAME_ID", 1.0
    c = _pick(cat.by_key(f.kind, f.anchor_key), f)
    if c is not None:
        return c, "SAME_KEY", 1.0
    core = core_key_of(anchor.tokens, anchor.key)
    cands = cat.by_core(f.kind, core)
    if cands:
        country = COUNTRY_TOKENS.get(anchor.tokens[0]) if anchor.tokens else None
        pool = cands
        if country is not None:
            same = [x for x in cands if x.norm.tokens and COUNTRY_TOKENS.get(x.norm.tokens[0]) == country]
            pool = same or cands
        c = _pick(pool, f)
        if c is not None:
            return c, "NAME", 0.97
    if slot:
        alls = cat.by_slot(f.kind, slot)
        same = [x for x in alls if x.category_key == f.category_key]
        pool = same or (alls if len(alls) == 1 else [])
        c = _pick(pool, f)
        if c is not None:
            return c, "SLOT", 0.95
    if f.epg_id:
        scored = [(x, similarity(anchor, x.norm)) for x in cat.by_epg(f.kind, f.epg_id)]
        scored = [p for p in scored if p[1] >= EPG_MIN]
        if scored:
            x, s = max(scored, key=lambda p: p[1])
            return x, "EPG_ID", s
    if prev is not None:
        s = similarity(anchor, prev.norm)
        if s >= RENAME_MIN:
            return prev, "RENAMED_SAME_ID", s
    r = _best_fuzzy(anchor, [x for x in cat.in_category(f.category_key) if x.kind == f.kind], FUZZY_MIN_CATEGORY)
    if r:
        return r[0], "FUZZY", r[1]
    r = _best_fuzzy(anchor, [x for x in cat.items if x.kind == f.kind], FUZZY_MIN_GLOBAL)
    if r:
        return r[0], "FUZZY", r[1]
    return None, "NONE", 0.0


# ------------------------------------------------------------------ Senderpaket AT/DE

_COUNTRY = {
    "de": "de", "ger": "de", "deu": "de", "germany": "de", "deutschland": "de", "deutsch": "de",
    "at": "at", "aut": "at", "austria": "at", "osterreich": "at", "oesterreich": "at",
    "dach": "dach",
}
DEFAULT_QUALITY_ORDER = ["FHD", "HD", "UNKNOWN", "UHD", "SD"]


class PresetEntry(object):
    __slots__ = ("id", "group", "country", "name", "aliases")

    def __init__(self, pid, group, country, aliases):
        self.id, self.group, self.country, self.name, self.aliases = pid, group, country, aliases[0], aliases


def load_presets(path=None):
    path = path or os.path.join(os.path.dirname(os.path.abspath(__file__)), "presets-dach.tsv")
    out = []
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("#"):
                continue
            p = line.split("\t")
            out.append(PresetEntry(p[0], p[1], p[2], p[3:]))
    return out


def country_of(c):
    if c.norm.tokens and c.norm.tokens[0] in _COUNTRY:
        return _COUNTRY[c.norm.tokens[0]]
    if c.category_key:
        for t in c.category_key.split(" "):
            if t in _COUNTRY:
                return _COUNTRY[t]
    return None


def core_key(c):
    t = c.norm.tokens
    return " ".join(t[1:]) if len(t) > 1 and t[0] in _COUNTRY else c.norm.key


def match_presets(entries, cat, quality_order=None):
    order = quality_order or DEFAULT_QUALITY_ORDER
    by_core = {}
    for c in cat.items:
        if c.kind != LIVE:
            continue
        country = country_of(c)
        if country is None:
            continue
        by_core.setdefault(core_key(c), []).append((c, country))
    used, out = set(), []
    for e in entries:
        seen, cands = set(), []
        for a in e.aliases:
            k = key_of(a)
            if k in seen:
                continue
            seen.add(k)
            cands.extend(p for p in by_core.get(k, []) if p[0].stream_id not in used)
        if not cands:
            continue

        def rank(p, e=e):
            c, country = p
            q = order.index(c.norm.quality) if c.norm.quality in order else 99
            sid = int(c.stream_id) if c.stream_id.isdigit() else float("inf")
            return (0 if country == e.country else 1, q, len(c.norm.extra), len(c.name), sid)
        best = min(cands, key=rank)
        used.add(best[0].stream_id)
        out.append((e, best[0]))
    return out


def apply_presets(existing, matches, dismissed, new_id, entries):
    have = set(f.preset_id for f in existing if f.preset_id)
    result = list(existing)
    next_pos = {}
    for f in existing:
        next_pos[f.group] = max(next_pos.get(f.group, 0), f.position + 1)
    order = dict((e.id, i) for i, e in enumerate(entries))
    for e, c in sorted(matches, key=lambda m: order.get(m[0].id, 1 << 30)):
        if e.id in have or e.id in dismissed:
            continue
        pos = next_pos.get(e.group, 0)
        next_pos[e.group] = pos + 1
        result.append(Favorite.from_channel(c, new_id(), e.group, pos, e.name, e.id))
    return result


# ------------------------------------------------------------------ Suche (für eigene Gruppen)

def matches_query(c, q_tokens):
    """Alle Suchwörter müssen passen (exakt, Wortanfang, 1 Tippfehler ab 4 Zeichen)."""
    toks = c.norm.tokens + c.norm.extra
    for i, q in enumerate(q_tokens):
        last = i == len(q_tokens) - 1
        numeric = q[0].isdigit()
        ok = False
        for t in toks:
            if t == q or ((not numeric or last) and t.startswith(q)) or \
                    (not numeric and len(q) >= 4 and t[:1] == q[:1] and abs(len(t) - len(q)) <= 1 and
                     levenshtein(t, q, 1) <= 1):
                ok = True
                break
        if not ok:
            return False
    return True


def natural_key(c):
    return [(0, int(t), "") if t.isdigit() else (1, 0, t) for t in c.norm.tokens]


_RUNS = re.compile(r"[0-9]+|[^0-9]+")


def label_key(s):
    """Alphabetisch wie NaturalOrder.kt: Groß/klein und Akzente egal, Zahlen nach Wert ("ORF 2" vor "ORF 10"),
    Sonderzeichen ignoriert."""
    k = unicodedata.normalize("NFD", s or "")
    k = "".join(ch for ch in k if not unicodedata.combining(ch)).lower().replace("\u00df", "ss")
    k = " ".join(re.findall(r"[^\W_]+", k))
    return [(0, int(t), "") if t[0] in "0123456789" else (1, 0, t) for t in _RUNS.findall(k)]


def custom_groups(data):
    """Gruppen mit eigener Reihenfolge (App-Format "customOrder"); alle anderen werden A–Z angezeigt."""
    return set(g for g in ((data or {}).get("customOrder") or []) if isinstance(g, str))


def ordered_in_group(favs, group, custom=(), key=None):
    """Favoriten einer Gruppe in Anzeige-Reihenfolge: selbst sortiert -> position, sonst A–Z nach Name.
    key: holt den Favoriten aus einem Eintrag (z. B. lambda x: x[0])."""
    get = key or (lambda f: f)
    items = [x for x in favs if get(x).group == group]
    if group in custom:
        return sorted(items, key=lambda x: get(x).position)
    return sorted(items, key=lambda x: (label_key(get(x).label), get(x).position))

def visible_groups(data, groups, show_adult=False):
    """Favoriten-Gruppen ohne ausgeblendete ("hiddenGroups") und – außer [show_adult] – ohne Erwachsenen-Gruppen."""
    data = data or {}
    hidden = set(g for g in (data.get("hiddenGroups") or []) if isinstance(g, str))
    adult = set(g for g in (data.get("adultGroups") or []) if isinstance(g, str))
    return [g for g in groups if g not in hidden and (show_adult or g not in adult)]


# Erwachsenen-Kategorien – gleiche Regel wie in den Apps (AppViewModel.ADULT)
ADULT = re.compile(r"(xxx|adult|porn|erotik|\b18\+)", re.I)


def is_adult(category_name):
    return bool(category_name) and ADULT.search(category_name) is not None


def pin_matches(stored, pin):
    """Jugendschutz-PIN prüfen – gleiches Verfahren wie Pin.kt ("s1:<salt>:<sha256(salt:pin)>")."""
    parts = (stored or "").split(":")
    if len(parts) != 3 or parts[0] != "s1":
        return False
    want = hashlib.sha256(("%s:%s" % (parts[1], (pin or "").strip())).encode("utf-8")).hexdigest()
    return hmac.compare_digest(want, parts[2])


def search(cat, query, kinds=(LIVE,), category_keys=None):
    q = raw_tokens(query)
    if not q:
        return []
    res = [c for c in cat.items
           if c.kind in kinds and (not category_keys or c.category_key in category_keys) and matches_query(c, q)]
    return sorted(res, key=natural_key)


# ------------------------------------------------------------------ M3U

_ATTR = re.compile(r'([A-Za-z0-9_-]+)="([^"]*)"')


def stream_id_from_url(url):
    last = url.split("?", 1)[0].rstrip("/").rsplit("/", 1)[-1]
    sid = last.split(".", 1)[0]
    return sid if sid.isdigit() else None


def parse_m3u(lines):
    out, info, grp = [], None, None
    for raw in lines:
        line = raw.strip()
        if not line:
            continue
        up = line.upper()
        if up.startswith("#EXTINF"):
            info = line
        elif up.startswith("#EXTGRP:"):
            grp = line[8:].strip()
        elif line.startswith("#"):
            continue
        elif info is not None:
            attrs = dict((m.group(1).lower(), m.group(2)) for m in _ATTR.finditer(info))
            in_q, comma = False, -1
            for i, ch in enumerate(info):
                if ch == '"':
                    in_q = not in_q
                elif ch == "," and not in_q:
                    comma = i
                    break
            title = info[comma + 1:].strip() if comma >= 0 else ""
            name = title or attrs.get("tvg-name", "") or "Kanal %d" % (len(out) + 1)
            kind = MOVIE if "/movie/" in line else SERIES if "/series/" in line else LIVE
            group = attrs.get("group-title") or grp
            out.append(Channel(stream_id_from_url(line) or "m3u-%d" % len(out), name, kind, group, group,
                               attrs.get("tvg-id") or None, attrs.get("tvg-logo") or None, None, line))
            info, grp = None, None
    return out
