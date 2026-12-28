# -*- coding: utf-8 -*-
"""Bouquets (Senderlisten) und EPGImport-Quellen für Enigma2 schreiben."""
from __future__ import annotations

import os
import re
import zlib

from sdcore import fold

E2_DIR = "/etc/enigma2"
EPG_DIR = "/etc/epgimport"
PREFIX = "userbouquet.streamdock_"
ONID = 0x7D0       # fester Wert, damit (SID, TSID, ONID) pro Stream eindeutig ist
NAMESPACE = 0xA0000


def slug(title):
    s = re.sub(r"[^a-z0-9]+", "_", fold(title)).strip("_")
    return s or "liste"


def ids_for(stream_id):
    try:
        n = int(stream_id)
    except (TypeError, ValueError):
        n = zlib.crc32(str(stream_id).encode("utf-8")) & 0xFFFFFFF
    sid = (n & 0xFFFF) or 1
    tsid = (n >> 16) & 0xFFFF
    return sid, tsid


def service_ref(stype, stream_id):
    sid, tsid = ids_for(stream_id)
    return "%s:0:1:%X:%X:%X:%X:0:0:0:" % (stype, sid, tsid, ONID, NAMESPACE)


def bouquet_text(title, entries, stype):
    """entries: [(name, url, stream_id)] – ohne url wird eine Trennzeile (z. B. Serienname) eingefügt."""
    lines = ["#NAME StreamDock · %s" % title]
    marker = 0
    for name, url, stream_id in entries:
        name = (name or "").replace("\n", " ")
        if not url:
            marker += 1
            lines.append("#SERVICE 1:64:%d:0:0:0:0:0:0:0::%s" % (marker, name))
        else:
            lines.append("#SERVICE %s%s:%s" % (service_ref(stype, stream_id), url.replace(":", "%3a"), name))
        lines.append("#DESCRIPTION %s" % name)
    return "\n".join(lines) + "\n"


def write_bouquets(groups, stype="4097", position="bottom", e2_dir=E2_DIR):
    """
    groups: [(title, [(name, url, stream_id)])]
    Vorhandene StreamDock-Bouquets bleiben an ihrer Position in bouquets.tv (falls der Benutzer sie verschoben hat),
    neue werden oben/unten eingefügt, nicht mehr benötigte entfernt.
    """
    wanted = []
    for title, entries in groups:
        if not entries:
            continue
        base, n = slug(title), 1
        fname = PREFIX + base + ".tv"
        while fname in wanted:                # „Sport“ und „Sport!“ ergäben dieselbe Datei – die zweite Liste fehlte dann
            n += 1
            fname = "%s%s_%d.tv" % (PREFIX, base, n)
        tmp = os.path.join(e2_dir, fname + ".tmp")
        with open(tmp, "w", encoding="utf-8") as fh:
            fh.write(bouquet_text(title, entries, stype))
        os.rename(tmp, os.path.join(e2_dir, fname))
        wanted.append(fname)

    index = os.path.join(e2_dir, "bouquets.tv")
    lines = []
    if os.path.exists(index):
        with open(index, encoding="utf-8", errors="replace") as fh:
            lines = fh.read().splitlines()
    if not lines:
        lines = ["#NAME Bouquets (TV)"]

    def ref_line(f):
        return '#SERVICE 1:7:1:0:0:0:0:0:0:0:FROM BOUQUET "%s" ORDER BY bouquet' % f

    present = []
    kept = []
    for ln in lines:
        m = re.search(r'FROM BOUQUET "(%s[^"]+)"' % re.escape(PREFIX), ln)
        if m:
            if m.group(1) in wanted and m.group(1) not in present:
                present.append(m.group(1))
                kept.append(ln)
            continue  # nicht mehr benötigt -> Zeile weg
        kept.append(ln)
    new = [ref_line(f) for f in wanted if f not in present]
    if new:
        if position == "top":
            head = 1 if kept and kept[0].startswith("#NAME") else 0
            kept = kept[:head] + new + kept[head:]
        else:
            kept = kept + new
    with open(index + ".tmp", "w", encoding="utf-8") as fh:
        fh.write("\n".join(kept) + "\n")
    os.rename(index + ".tmp", index)

    for f in os.listdir(e2_dir):
        if f.startswith(PREFIX) and f.endswith(".tv") and f not in wanted:
            try:
                os.remove(os.path.join(e2_dir, f))
            except OSError:
                pass
    return wanted


def _xml(s):
    return (s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;"))


def write_epgimport(xmltv_url, mapping, stype="4097", epg_dir=EPG_DIR, description="StreamDock (EPG vom Anbieter)"):
    """mapping: [(epg_id, stream_id)] – EPGImport ordnet über die Service-Referenz zu."""
    if not os.path.isdir(epg_dir):
        os.makedirs(epg_dir)
    channels = os.path.join(epg_dir, "streamdock.channels.xml")
    with open(channels, "w", encoding="utf-8") as fh:
        fh.write('<?xml version="1.0" encoding="utf-8"?>\n<channels>\n')
        for epg_id, stream_id in mapping:
            fh.write('  <channel id="%s">%s</channel>\n' % (_xml(epg_id), service_ref(stype, stream_id)))
        fh.write("</channels>\n")
    with open(os.path.join(epg_dir, "streamdock.sources.xml"), "w", encoding="utf-8") as fh:
        fh.write(
            '<?xml version="1.0" encoding="utf-8"?>\n<sources>\n'
            '  <sourcecat sourcecatname="StreamDock">\n'
            '    <source type="gen_xmltv" nocheck="1" channels="%s">\n'
            "      <description>%s</description>\n"
            "      <url><![CDATA[%s]]></url>\n"
            "    </source>\n  </sourcecat>\n</sources>\n" % (channels, _xml(description), xmltv_url)
        )
