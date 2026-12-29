# StreamDock Sync

Kleiner Server für Konten, Anbieter-Zugänge und Favoriten:

- **Du als Admin** legst in der Weboberfläche Benutzer und Anbieter (Xtream/M3U) an und weist sie zu.
- **Benutzer** melden sich in der App mit Benutzername und Passwort an. Auf jedem Gerät sind ihre Anbieter und Favoriten dann sofort da. Am Gerät wählen sie nur noch, welche Anbieter aktiv sind.
  Beim Anlegen erzeugt die Verwaltung ein Passwort (z. B. `tanne-wolke-4827`, änderbar) und auf Wunsch den Benutzernamen (aus dem Anzeigenamen, sonst Tier + Zahl) und zeigt die Zugangsdaten einmal zum Kopieren. Danach ist das Passwort nicht mehr einsehbar: Benutzer ändern es selbst (Android/PC: Einstellungen → Konto → Passwort ändern, `/tv`: Konto, Enigma2: MENÜ → „Konto-Passwort ändern …“), die Verwaltung kann es nur zurücksetzen (Benutzer bearbeiten → „Passwort zurücksetzen …“, Geräte bleiben angemeldet oder werden auf Wunsch abgemeldet).
- Wenn du es erlaubst, können Benutzer auch eigene Anbieter in der App hinzufügen. Diese werden ebenfalls synchronisiert.

## Installation auf Proxmox

`streamdock-sync-proxmox.sh` aus den Releases auf den Proxmox-Host kopieren und dort als root ausführen:

```bash
bash streamdock-sync-proxmox.sh
```

Das Skript legt einen unprivilegierten Debian-Container an (1 CPU, 1 GB RAM, 8 GB), installiert den Server als gehärteten Dienst und zeigt am Ende Folgendes an:

- **Verwaltung:** `http://<IP>:8787/admin`
- **Einrichtungscode:** wird nur einmal gebraucht, um deinen Admin samt 2FA anzulegen

Aktualisieren: Der Server sieht alle 3 Minuten in den GitHub-Releases nach und aktualisiert sich selbst (abschaltbar in der Verwaltung unter „Updates“, dort auch „Jetzt aktualisieren“). Startet eine neue Version nicht, läuft automatisch wieder die bisherige. Von Hand: auf dem Proxmox-Host `streamdock-sync-update` – das richtet bei älteren Installationen auch das Selbst-Update ein. Daten und Einstellungen bleiben erhalten.

Alternativ mit Docker: `docker compose up -d --build`, danach den Code mit `docker compose exec sync python -m app.cli setup-code` anzeigen.

## Sicherheit der Verwaltung

| Schutz | Umsetzung |
|---|---|
| Nur du kannst Admin werden | Den ersten Admin legt nur an, wer den Einrichtungscode hat. Der steht ausschließlich auf der Server-Konsole und wird danach gelöscht. |
| Zwei Faktoren | Anmeldung mit Passwort (mind. 10 Zeichen) **und** einem 6-stelligen Code aus einer Authenticator-App. Ein bereits benutzter Code wird abgelehnt. |
| Nur aus dem Heimnetz | `/admin` und die Admin-API sind standardmäßig nur aus privaten Netzen bzw. VPN erreichbar, auch hinter einem Reverse-Proxy. Die Admin-Netze lassen sich in `/etc/streamdock-sync.env` einschränken (z. B. auf `192.168.1.0/24`). Wer will, schaltet die Verwaltung **von überall** frei: Verwaltung → Hilfe → „Zugriff auf die Verwaltung“ bzw. `streamdock-sync admin-access anywhere` (gilt sofort). Passwort + 2FA und die Sperre nach Fehlversuchen bleiben; den Reverse-Proxy dann am besten zusätzlich absichern. |
| Getrennte Konten | Admin-Konten können sich nicht in der App anmelden, und Geräte-Tokens haben keinen Zugriff auf die Verwaltung. |
| Sitzungen | HttpOnly-Cookie mit SameSite=Strict, Ablauf nach 2 h Leerlauf bzw. spätestens nach 12 h. Ändernde Anfragen brauchen zusätzlich einen CSRF-Header. |
| Raten bremsen | Nach 5 Fehlversuchen wird die Admin-Anmeldung für 15 min gesperrt, die App-Anmeldung für 60 s. |
| Browser-Härtung | Strikte Content-Security-Policy (kein fremdes Script), kein Einbetten in Frames, keine öffentliche API-Doku. |
| Eigene Anbieter der Benutzer | Wer eigene Anbieter hinzufügen darf (je Benutzer abschaltbar), bestimmt Adressen, die der Server abruft – auch im Heimnetz. Geöffnet werden nur http- und https-Adressen, nie Dateien des Servers. Trotzdem nur Leuten erlauben, denen du vertraust. |
| Dienst | Läuft als eigener Benutzer mit systemd-Härtung (ProtectSystem=strict u. a.). Sicherheitsupdates spielt der Container automatisch ein. |

Admin-Zugang vergessen? Auf dem Proxmox-Host `streamdock-sync reset-admin` ausführen (bzw. `pct exec <CTID> -- /usr/local/bin/streamdock-sync reset-admin`). Das liefert einen neuen Einrichtungscode, Benutzer und Anbieter bleiben erhalten.

## Von unterwegs erreichbar machen (Reverse-Proxy)

Port 80 nicht direkt auf den Container weiterleiten: Dann gingen Logins und Anbieter-Zugangsdaten unverschlüsselt durchs Internet. Stattdessen so vorgehen:

1. Am Router **80 und 443 auf den Reverse-Proxy** weiterleiten (z. B. Nginx Proxy Manager), nicht auf den Container.
2. Im Proxy einen Host anlegen: Domain z. B. `sync.deinedomain.at`, **Schema `http`** (nicht https, der Server selbst spricht kein TLS), Ziel `<Container-IP>`, Port `8787`. SSL mit Let's Encrypt, „Force SSL“ an.
3. Im Container die IP des Proxys eintragen und den Dienst neu starten:
   `pct exec <CTID> -- sed -i 's/^STREAMDOCK_TRUSTED_PROXIES=.*/STREAMDOCK_TRUSTED_PROXIES=<Proxy-IP>/' /etc/streamdock-sync.env`
   `pct exec <CTID> -- systemctl restart streamdock-sync`
4. In der App als Server `https://sync.deinedomain.at` eintragen.

Die Verwaltung bleibt von außen gesperrt. Anfragen über einen nicht eingetragenen Proxy werden für `/admin` immer abgewiesen, über einen eingetragenen zählt die echte Client-IP. Zusätzlich kann man im Proxy unter „Advanced“ die Verwaltung ganz abschalten:

```
location ~ ^/(admin|api/admin) { return 403; }
```

## TV-Programm (EPG)

Läuft automatisch, nichts einzutragen: Der Server holt alle 6 Stunden die Senderlisten der Anbieter,
erkennt daran die Länder (z. B. „DE:“, „|AT|“, „UK Sport“) und lädt
- das XMLTV des Anbieters (`xmltv.php` bzw. `url-tvg` aus der M3U) und
- die passenden Länderdateien von epgshare01.online.

Zugeordnet wird per EPG-ID, sonst per Name (ohne Länderkürzel, mit passendem Land). Die Geräte holen nur
das kompakte Programm ihrer Anbieter; Beschreibungen und die Volltextsuche kommen bei Bedarf vom Server.

Status, Quellen und „Jetzt aktualisieren“: Verwaltung → Reiter **TV-Programm**, auf der Konsole `streamdock-sync epg`.
Bekommt ein Lauf kein Programm (Anbieter oder epgshare01 gestört), bleibt das bisherige Programm stehen und der Server
versucht es nach 30 Minuten wieder. Ist das epgshare01-Verzeichnis nicht lesbar, werden die üblichen Dateinamen (z. B. `DE1`, `AT1`) direkt geholt.
Abschalten: `STREAMDOCK_EPG=0`, Intervall: `STREAMDOCK_EPG_INTERVAL` (Sekunden).

## Senderlisten & Zuweisungen (Verwaltung)

**Gemeinsame Senderlisten** (Reiter „Senderlisten“): Eine Liste (z. B. „NFL“) einmal zusammenstellen und mehreren
Benutzern zuordnen. Bei jedem erscheint sie als Favoriten-Gruppe; die Sender ordnet jedes Gerät seinem eigenen
Anbieter-Zugang zu. Änderungen an der Liste kommen bei allen an (spätestens beim nächsten Abgleich).
Sender kommen in der Reihenfolge, in der sie hinzugefügt wurden; sortieren per Ziehen am Griff ⋮⋮ (markierte wandern
gemeinsam mit), „⇈ ganz oben“/„⇊ ganz unten“, einmal „A–Z ordnen“ oder dauerhaft automatisch A–Z.
Eine gute Liste eines Benutzers übernimmt man einmalig (Kopie): im Listen-Editor „aus Favoriten eines Benutzers
übernehmen …“ oder in dessen Favoriten bei der Gruppe „→ Senderliste“.

**Anbieter mehreren Benutzern zuweisen**: Reiter „Anbieter“ → „Benutzer …“ – Haken setzen und bei jedem seine eigenen
Zugangsdaten eintragen.

## API (für die App)

| Methode | Pfad | Zweck |
|---|---|---|
| POST | `/api/v1/auth/login` | `{username, password, device}` → `{token, user}` |
| POST | `/api/v1/auth/logout` | Gerät abmelden |
| GET | `/api/v1/me` | Benutzer und alle Anbieter (zugewiesen und eigene) |
| POST/PUT/DELETE | `/api/v1/sources[/id]` | eigene Anbieter verwalten |
| GET/PUT | `/api/v1/data/favorites` | Favoriten mit Versionsnummer; bei 409 hat ein anderes Gerät zuerst geschrieben |

Authentifizierung über `Authorization: Bearer <token>`.
