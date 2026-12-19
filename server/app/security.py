"""Passwörter (scrypt), Tokens und einfacher Schutz gegen Passwort-Raten."""
from __future__ import annotations

import base64
import ipaddress
import struct
import hashlib
import hmac
import secrets
import threading
import time

_N, _R, _P = 2 ** 14, 8, 1


def hash_password(pw: str) -> str:
    salt = secrets.token_bytes(16)
    h = hashlib.scrypt(pw.encode("utf-8"), salt=salt, n=_N, r=_R, p=_P, dklen=32)
    return "scrypt$%d$%d$%d$%s$%s" % (_N, _R, _P, base64.b64encode(salt).decode(), base64.b64encode(h).decode())


def verify_password(pw: str, stored: str) -> bool:
    try:
        _, n, r, p, salt, h = stored.split("$")
        calc = hashlib.scrypt(pw.encode("utf-8"), salt=base64.b64decode(salt), n=int(n), r=int(r), p=int(p), dklen=32)
        return hmac.compare_digest(calc, base64.b64decode(h))
    except Exception:
        return False


def new_token() -> str:
    return secrets.token_urlsafe(32)


def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def new_totp_secret() -> str:
    return base64.b32encode(secrets.token_bytes(20)).decode().rstrip("=")


def totp_at(secret: str, step: int, digits: int = 6) -> str:
    key = base64.b32decode(secret + "=" * (-len(secret) % 8), casefold=True)
    mac = hmac.new(key, struct.pack(">Q", step), hashlib.sha1).digest()
    off = mac[-1] & 0x0F
    code = (struct.unpack(">I", mac[off:off + 4])[0] & 0x7FFFFFFF) % (10 ** digits)
    return str(code).zfill(digits)


def verify_totp(secret: str, code: str, last_step: int = 0, now: float | None = None) -> int:
    """Prüft einen 6-stelligen Code (±30 s Toleranz). Gibt den Zeitschritt zurück (0 = ungültig).
    Bereits verwendete Zeitschritte werden abgelehnt (kein Wiederverwenden abgefangener Codes)."""
    code = (code or "").strip().replace(" ", "")
    if not code.isdigit() or len(code) != 6:
        return 0
    step = int((now if now is not None else time.time()) // 30)
    for s in (step, step - 1, step + 1):
        if s > last_step and hmac.compare_digest(totp_at(secret, s), code):
            return s
    return 0


def otpauth_uri(secret: str, account: str, issuer: str = "StreamDock Sync") -> str:
    from urllib.parse import quote
    return "otpauth://totp/%s:%s?secret=%s&issuer=%s&algorithm=SHA1&digits=6&period=30" % (
        quote(issuer), quote(account), secret, quote(issuer))


class NetworkPolicy:
    """Wer darf die Admin-Oberfläche erreichen? Standard: nur private Netze (Heimnetz/VPN)."""

    PRIVATE = "127.0.0.0/8,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,100.64.0.0/10,::1/128,fc00::/7,fe80::/10"

    def __init__(self, allowed: str | None, trusted_proxies: str | None):
        allowed = (allowed or self.PRIVATE).strip()
        self.allow_all = allowed == "*"
        self.allowed = [] if self.allow_all else [ipaddress.ip_network(x.strip(), strict=False) for x in allowed.split(",") if x.strip()]
        self.proxies = [ipaddress.ip_network(x.strip(), strict=False) for x in (trusted_proxies or "").split(",") if x.strip()]

    @staticmethod
    def _in(ip: str, nets) -> bool:
        try:
            a = ipaddress.ip_address(ip)
        except ValueError:
            return False
        return any(a in n for n in nets)

    def client_ip(self, peer: str, forwarded_for: str | None) -> str:
        """X-Forwarded-For nur auswerten, wenn die Anfrage von einem eingetragenen Reverse-Proxy kommt."""
        if forwarded_for and self._in(peer, self.proxies):
            hops = [h.strip() for h in forwarded_for.split(",") if h.strip()]
            for h in reversed(hops):          # von rechts: erster Eintrag, der kein eigener Proxy ist
                if not self._in(h, self.proxies):
                    return h
        return peer

    def admin_allowed(self, ip: str) -> bool:
        return self.allow_all or self._in(ip, self.allowed)


class Throttle:
    """Nach `limit` Fehlversuchen wird ein Schlüssel (Benutzer/IP) für `lock_seconds` gesperrt."""

    def __init__(self, limit: int = 5, lock_seconds: int = 60):
        self.limit, self.lock_seconds = limit, lock_seconds
        self._fails: dict[str, list[float]] = {}
        self._mx = threading.Lock()

    def blocked(self, key: str) -> bool:
        with self._mx:
            ts = [t for t in self._fails.get(key, []) if time.time() - t < self.lock_seconds]
            self._fails[key] = ts
            return len(ts) >= self.limit

    def fail(self, key: str) -> None:
        with self._mx:
            self._fails.setdefault(key, []).append(time.time())

    def reset(self, key: str) -> None:
        with self._mx:
            self._fails.pop(key, None)
