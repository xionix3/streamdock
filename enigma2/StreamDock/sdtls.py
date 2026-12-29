# -*- coding: utf-8 -*-
"""
Gesicherte Verbindungen zum Sync-Server und zu den Updates.

Viele Boxen haben eine jahrealte Liste von Zertifizierungsstellen. Früher wurde dann ganz auf die Prüfung verzichtet – wer sich
dazwischensetzt, hätte Zugangsdaten mitlesen und der Box ein fremdes Update unterschieben können. Jetzt liegen die wichtigsten
Stammzertifikate dem Plugin bei (roots.pem), und ohne gültiges Zertifikat gibt es keine Verbindung. Ausnahme: der eigene Server im
Heimnetz, der oft nur ein selbst ausgestelltes hat.
"""
import ipaddress
import os
import socket
import ssl
from urllib.error import URLError
from urllib.parse import urlsplit
from urllib.request import urlopen

ROOTS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "roots.pem")
HOME_NAMES = (".local", ".lan", ".home", ".box", ".internal", ".intranet", ".home.arpa")


_contexts = {}


def context():
    """Zertifikate der Box und die aus dem Plugin (einmal gelesen – auf der Box dauert das einen Moment)."""
    if ROOTS not in _contexts:
        ctx = ssl.create_default_context()
        try:
            ctx.load_verify_locations(cafile=ROOTS)
        except (IOError, ssl.SSLError):            # Datei fehlt oder ist beschädigt: dann nur die der Box
            pass
        _contexts[ROOTS] = ctx
    return _contexts[ROOTS]


def at_home(host):
    """Steht dieser Server im Heimnetz?"""
    host = (host or "").strip("[]").lower()
    if not host:
        return False
    try:
        return ipaddress.ip_address(host).is_private
    except ValueError:
        pass
    if "." not in host or host.endswith(HOME_NAMES):
        return True
    try:
        found = {i[4][0].split("%")[0] for i in socket.getaddrinfo(host, None)}
        return bool(found) and all(ipaddress.ip_address(a).is_private for a in found)
    except (socket.error, ValueError):
        return False


def open_url(req, timeout, own=False):
    """urlopen mit geprüftem Zertifikat. own: eigener Server des Benutzers – im Heimnetz reicht ein selbst ausgestelltes."""
    try:
        return urlopen(req, timeout=timeout, context=context())
    except URLError as e:
        reason = getattr(e, "reason", None)
        if not isinstance(reason, ssl.SSLError) or "CERTIFICATE_VERIFY_FAILED" not in str(reason):
            raise
        host = urlsplit(req.full_url).hostname or ""
        if own and at_home(host):
            return urlopen(req, timeout=timeout, context=ssl._create_unverified_context())
        raise URLError("Zertifikat von %s nicht gültig – stimmen Datum und Uhrzeit der Box?" % host)
