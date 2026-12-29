# -*- coding: utf-8 -*-
"""Abo-Laufzeit (sdabo) – verhält sich wie Abo.kt in den Apps."""
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "StreamDock"))
import sdabo  # noqa: E402

now = time.mktime((2026, 12, 20, 12, 0, 0, 0, 0, -1))
assert sdabo.status(None, now) is None and sdabo.label(None, now) is None
assert sdabo.status(now + 40 * 86400, now) == sdabo.OK
assert sdabo.status(now + 10 * 86400, now) == sdabo.SOON
assert sdabo.status(now - 60, now) == sdabo.EXPIRED
assert sdabo.days_left(now + 10 * 86400 - 5, now) == 10 and sdabo.days_left(now - 5, now) == 0
assert sdabo.label(now + 86000, now).startswith("Abo läuft morgen ab")
assert sdabo.label(now + 5 * 86400, now).startswith("Abo läuft in 5 Tagen ab")
assert sdabo.label(now - 86400, now) == "Abo abgelaufen am 19.12.2026"

end = sdabo.parse("31.12.2026", now)
assert time.localtime(end)[:5] == (2026, 12, 31, 23, 59)
assert sdabo.parse("31.12.26", now) == end and sdabo.parse("2026-12-31", now) == end and sdabo.parse(" 31.12. ", now) == end
assert time.localtime(sdabo.parse("1.3.", now))[:3] == (2027, 3, 1), "vergangener Tag -> nächstes Jahr"
assert sdabo.parse("", now) is None and sdabo.parse("  ", now) is None
for bad in ("31.02.2027", "13.13.2026", "morgen", "1.1.1999"):
    try:
        sdabo.parse(bad, now)
    except ValueError as e:
        assert str(e)
    else:
        raise AssertionError(bad)

assert sdabo.from_xtream({"exp_date": "1798761599"}) == 1798761599
assert sdabo.from_xtream({"exp_date": 1798761599}) == 1798761599
assert sdabo.from_xtream({"exp_date": "1798761599000"}) == 1798761599
assert sdabo.from_xtream({"exp_date": "2027-01-31"}) == sdabo.parse("31.01.2027", now)
for none in ({"exp_date": None}, {"exp_date": "null"}, {"exp_date": "0"}, {}, None, {"exp_date": "253402300799"}, {"exp_date": "1e300"},
             {"exp_date": "0000-00-00 00:00:00"}, {"exp_date": [1]}, {"exp_date": True}):
    assert sdabo.from_xtream(none) is None, none
assert "„X“" in sdabo.reminder("X", now + 3 * 86400, now) and "in 3 Tagen" in sdabo.reminder("X", now + 3 * 86400, now)
assert "abgelaufen" in sdabo.reminder("", now - 10, now)
print("OK – Abo-Laufzeit (Enigma2)")
