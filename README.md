# StreamDock

IPTV-Player für Xtream Codes und M3U – für Android, Google TV, Handy, Tablet, Windows, macOS, Linux, Enigma2 und den
Browser des Fernsehers. Das Wichtigste: **Favoriten bleiben erhalten**, auch wenn der Anbieter seine Senderliste umbaut.

> **Keine Inhalte.** StreamDock ist nur ein Abspielprogramm. Es enthält keine Sender, Streams, Zugänge oder Listen.
> Du trägst die Zugangsdaten deines eigenen Anbieters ein. Nutze StreamDock nur mit Angeboten, für die du die Rechte hast.

## Warum Favoriten bei anderen Playern verschwinden

Viele IPTV-Apps löschen bei jeder Aktualisierung alle Sender und laden sie neu. Danach finden sie Favoriten nur bei
**zeichengenau gleichem Namen** wieder. StreamDock merkt sich bei einem Favoriten nicht nur die Stream-ID, sondern
mehrere Merkmale des Senders:

| Reihenfolge | Merkmal | Beispiel |
|---|---|---|
| 1 | gleiche Stream-ID, gleicher Sender | – |
| 2 | gleicher bereinigter Name | `AT: ORF 1 HD` = `\|AT\| ORF 1 ᴴᴰ` = `AT ▎ORF¹ FHD` |
| 3 | gleicher Event-Platz | `LIGA \| 01 - 13:00 Spiel A` → `LIGA \| 01 - 20:15 Spiel B` |
| 4 | gleiche EPG-ID | `RTL Nitro` → `NITRO` |
| 5 | ähnlicher Name | wird als „bitte prüfen“ markiert |
| – | nichts gefunden | Favorit bleibt als „derzeit nicht verfügbar“ stehen und wird nie gelöscht |

Zahlen müssen immer exakt übereinstimmen: Aus „ORF 1“ wird nie „ORF 2“.

## Funktionen

- **Senderpaket Österreich & Deutschland**: Bekannte österreichische und deutsche Sender aus deinem Zugang werden automatisch gefunden und als Favoriten-Gruppen angelegt. Neue Sender kommen automatisch dazu, selbst gelöschte nicht.
- **Suche über alles** (Live, Filme, Serien): verzeiht Tippfehler („sport plsu“), Schreibweisen („Sport-Plus“, „sportplus“, „ORF eins“) und Wortanfänge („spo plu 1“).
- **Smart-Listen**: Eine gespeicherte Suche füllt sich von selbst, zum Beispiel „alle Event-Kanäle einer Liga“.
- **Quellen-Wechsel**: Hängt ein Stream, probiert der Player automatisch andere Quellen desselben Senders.
- **Favoriten-Gruppen aus-/einblenden** (Menü der Gruppe) und als **„Erwachsene“** markieren: Erwachsenen-Kategorien und -Gruppen sind mit **Jugendschutz-PIN** (Einstellungen, gilt fürs ganze Konto) nur nach Eingabe sichtbar – wahlweise 1 h, 4 h, 24 h oder dauerhaft auf diesem Gerät. Enigma2 zeigt Erwachsenen-Gruppen nur, wenn in den Einstellungen freigegeben (fragt die PIN).
- **Favoriten-Gruppen A–Z sortiert**; einmal selbst sortiert (Handy/PC ziehen, TV „Nach oben/unten“) gilt die eigene Reihenfolge – auf allen Geräten, auch in den Enigma2-Senderlisten und im Browser. Zurück über „Wieder A–Z sortieren“ im Menü der Gruppe.
- **Mehrere Anbieter gleichzeitig**, mit Filter nach Anbieter. Fällt ein Anbieter aus oder wird er deaktiviert, zeigen Favoriten automatisch auf denselben Sender bei einem anderen.
- **StreamDock-Konto (Sync)**: einmal anmelden, dann sind Anbieter und Favoriten auf allen Geräten gleich. Am Gerät wird nur gewählt, welche Anbieter aktiv sind. Passwort ändern, Abmelden und „Alle Daten löschen“ findest du in den Einstellungen (Konto); am Fernseher-Browser unter „Konto“, auf der Enigma2-Box per MENÜ → „Konto-Passwort ändern …“. Das erste Passwort erzeugt die Verwaltung; vergessen → dort zurücksetzen lassen.
- **Mit Handy anmelden (QR-Code)**: Ein neues Gerät (Fernseher, Google TV, Enigma2-Box, PC, zweites Handy) zeigt bei der Anmeldung einen QR-Code. Am angemeldeten Handy in der StreamDock-App *Einstellungen → Konto → Gerät hinzufügen* → QR-Code scannen – das neue Gerät übernimmt Server und Konto, ohne Tippen. Beide müssen im selben WLAN sein (das neue Gerät öffnet dafür kurz Port 8790). Ohne App öffnet die Handy-Kamera eine Seite, auf der man Server, Benutzername und Passwort am Handy eingibt. Fernseher-Browser (`/tv`): QR-Code bzw. 6-stelligen Code zeigen, am Handy scannen oder am PC unter *Gerät hinzufügen* eintippen.
- **Live-TV-Player**: ▲/▼ bzw. CH± schaltet um (Name sofort, Bild nach kurzer Pause – gedrückt halten geht zügig durch die Liste), am Handy nach oben/unten wischen. **◀** (Handy: Knopf oben rechts) öffnet die **Senderliste** über dem Bild (am PC daneben), jeweils mit der laufenden Sendung. Hängt der Stream, lädt er zu lange oder steht das Bild, verbindet die App selbst neu (dann andere Quellen desselben Senders, danach immer wieder). Ist am Android-Gerät das WLAN weg, geht es weiter, sobald es wieder da ist.
- **Letzter Sender** (Android, PC, iPhone/iPad, Fernseher-Browser): **▶** auf der Fernbedienung, **→** am PC bzw. der Knopf ⇄ springt zum zuletzt gesehenen Sender und wieder zurück – praktisch bei zwei Spielen gleichzeitig. Wohin es geht, steht dabei („zurück zu …“). Bei Live-TV steht **„Zuletzt gesehen“** gleich nach „Alle“ (gilt je Gerät; Erwachsenen-Sender werden nicht gemerkt).
- **Sendernummer** (Android TV, PC, Fernseher-Browser): Zifferntasten schalten zur Nummer in der laufenden Liste, 0 zum letzten Sender. **Einschlaf-Timer** (Android, PC, iPhone/iPad): beendet die Wiedergabe nach 15 Minuten bis 2 Stunden – am Fernseher und Handy über den Mond in der Steuerung, sonst unter „Ton & Bild“.
- Ein Design für Handy (untere Leiste), Tablet und TV (Seitenleiste); Bedienung per Touch und Fernbedienung.
- **Handy/Tablet**: Ton läuft bei gesperrtem Bildschirm weiter (Pause und ⏮/⏭ zum Umschalten am Sperrbildschirm bzw. in der Benachrichtigung); Home-Taste bzw. Wischgeste während der Wiedergabe → kleines Fenster (Bild im Bild, ab Android 8). Beides in den Einstellungen abschaltbar.
- **Kleines Bild** (Android, PC, iPhone/iPad): Zurück aus einem laufenden Live-Sender lässt ihn unten klein mit Ton weiterlaufen, während du einen anderen suchst (Android und PC: abschaltbar; iPhone: Knopf ⌄). Am PC gibt es dazu ein **kleines Fenster**, das über den anderen Programmen bleibt (Knopf im Player bzw. Taste P).
- **Vergangene Sendungen** (alle Geräte): Speichert dein Anbieter Sendungen, steht am Sender ein kleines Uhr-Symbol. Über das Menü des Senders gibt es dann **„Vergangene Sendungen …“** und im laufenden Programm **„Sendung von Anfang an“** – mit Pause, Spulen und zurück zum Live-Bild. Wie viele Tage es zurückgeht, bestimmt der Anbieter; viele speichern nur einen Teil ihrer Sender oder gar nichts. Geht mit Xtream-Zugängen; mit M3U-Listen, die `catchup` angeben, in den Apps für Android, PC und iPhone/iPad.
- **Aufnehmen am PC** (Windows, macOS, Linux; nicht in der Fassung aus dem Mac App Store): Taste **R** bzw. ● im Player nimmt den laufenden Sender auf, im Programm lässt sich eine kommende Sendung vormerken. Aufgenommen wird unverändert über dieselbe Verbindung, auch wenn du den Player zumachst; die Dateien liegen im Ordner *Videos* (am Mac *Filme*) unter *StreamDock* und in der App unter **Aufnahmen**. Für vorgemerkte Aufnahmen muss StreamDock laufen. Nimm nur auf, wofür du die Rechte hast.
- **Weiterschauen** (Android, PC, iPhone/iPad, Fernseher-Browser): Filme und Folgen gehen dort weiter, wo du aufgehört hast. Angefangenes steht bei Filmen und Serien gleich als eigene Kategorie, Folgen starten hintereinander, Gesehenes bekommt ein Häkchen. Mit StreamDock-Konto gilt das auf allen Geräten: am Fernseher anfangen, am Handy weiterschauen.
- **Infos zum Film** (Android, PC, iPhone/iPad, Fernseher-Browser): Handlung, Jahr, Dauer und Mitwirkende, soweit der Anbieter sie liefert – über das Menü des Films (lange OK, lange tippen, Rechtsklick). Bei Serien steht über den Folgen, worum es geht.
- **Fernbedienung**: Listen laufen rundherum – ganz oben ▲ springt zum letzten Eintrag, ganz unten ▼ zum ersten. Das Menü öffnet **lange OK**, ☰ oder INFO.

## Installieren

| Gerät | Woher |
|---|---|
| Android, Google TV | `StreamDock.apk` aus den [Releases](https://github.com/xionix3/StreamDock/releases) (Google Play: geschlossener Test) |
| iPhone, iPad (ab iOS 16) | [App Store](https://apps.apple.com/app/id6849516541) |
| Windows | [Microsoft Store](https://apps.microsoft.com/detail/9NHJDT1TSDZ0) oder `StreamDock-Windows-Setup.msi` aus den Releases |
| macOS (ab 12, Apple-Chip) | `StreamDock-macOS.dmg` aus den Releases (signiert und von Apple beglaubigt; Mac App Store in Prüfung) |
| Linux | `StreamDock-Linux-amd64.deb` (`sudo apt install ./StreamDock-Linux-amd64.deb`, zieht libmpv mit) oder `StreamDock-Linux.tar.gz` |
| Enigma2 (OpenPLi) | `StreamDock-enigma2.ipk`, siehe unten |
| Sync-Server (Proxmox) | `streamdock-sync-proxmox.sh`, siehe unten |

Die APK aus den Releases aktualisiert sich über einen eigenen Sync-Server selbst; die Fassung aus Google Play
bekommt Updates über Google Play. Beide lassen sich nicht übereinander installieren (andere Signatur).

Google TV / Android TV ohne Play Store: APK mit einer App wie „Send Files to TV“ oder per USB-Stick auf den
Fernseher bringen, unter *Einstellungen → Apps → Sicherheit* „Unbekannte Quellen“ für den Dateimanager erlauben,
APK öffnen. Bedienung: **OK** spielt ab, **lange OK** öffnet das Menü. Im Player schaltet **▲/▼** um.

## Sync-Server (eigener Server, z. B. auf Proxmox)

Optional: Mit einem eigenen Sync-Server sind Anbieter und Favoriten auf allen Geräten gleich.
`streamdock-sync-proxmox.sh` aus den Releases auf dem Proxmox-Host ausführen (`bash streamdock-sync-proxmox.sh`).
Das Skript legt einen Container an und zeigt am Ende Adresse und Einrichtungscode. In der Weboberfläche legst du
Anbieter und Benutzer an; Benutzer melden sich in der App an. Die Verwaltung ist durch Einrichtungscode, Passwort
plus Authenticator-Code geschützt und standardmäßig nur aus dem Heimnetz erreichbar. Aktualisieren: auf dem Host
`streamdock-sync-update`. Details: [server/README.md](server/README.md).

## Enigma2 (OpenPLi, z. B. Octagon SF8008)

Das Plugin legt aus deinem Zugang automatisch Senderlisten (Bouquets) an: **StreamDock · Österreich**, **Deutschland**, **Sport** und eigene Listen per Suchbegriff (z. B. `Fußball=fussball`). Die Sender bekommen saubere Namen („ORF 1“ statt „|AT| ORF 1 ᴴᴰ“), damit greifen auch Picons nach Namen. Nach jeder Aktualisierung zeigen die Einträge auf die richtigen Streams, auch wenn der Anbieter umbenennt oder neue IDs vergibt. Die Reihenfolge der Listen bleibt dabei erhalten.

Installation (per Telnet/SSH auf der Box):
```sh
wget -q -O /tmp/StreamDock-enigma2.ipk https://github.com/xionix3/StreamDock/releases/latest/download/StreamDock-enigma2.ipk && opkg install /tmp/StreamDock-enigma2.ipk && init 4 && sleep 3 && init 3
```
Oder: `StreamDock-enigma2.ipk` aus den Releases per FTP nach `/tmp` kopieren, `opkg install /tmp/StreamDock-enigma2.ipk` ausführen und die GUI neu starten.
3. Unter *Menü → StreamDock* Zugang eintragen (TEXT-Taste öffnet die Tastatur) und **Gelb = Jetzt synchronisieren** drücken.

Bequemer geht es so: Den Xtream- oder M3U-Link als einzelne Zeile in `/etc/enigma2/streamdock-link.txt` ablegen und als Zugang „Link aus Datei“ wählen.

Automatische Aktualisierung: täglich zu einer Uhrzeit oder alle 6/12 Stunden. EPG: Mit StreamDock-Konto schreibt das Plugin das Programm vom eigenen Server direkt ins EPG der Box (nach jeder Aktualisierung und alle 6 Stunden) – Infoleiste, EPG-Taste und Programm zeigen es wie bei Satelliten-Sendern, EPGImport ist dafür nicht nötig. Zusätzlich wird eine Quelle für **EPGImport** angelegt, falls das installiert ist.

Mit **StreamDock-Konto** (Zugang „StreamDock-Konto“, blaue Taste = Anmelden) werden die Favoriten-Gruppen aus den Apps zu Senderlisten. Am einfachsten anmelden: **MENÜ → „Mit Handy anmelden (QR-Code)“** (auch in den Einstellungen per MENÜ bzw. beim ersten Start) – QR-Code mit der StreamDock-App am Handy scannen, an der Box nichts eintippen. Ein Wechsel zwischen den Favoriten-Gruppen (◀▶) kommt aus dem Speicher und ist sofort da; Jetzt/Danach wird zeilenweise nachgetragen. Ändert sich etwas an den Favoriten (App, Handy, Verwaltung), gleicht die Box das innerhalb von ca. 15 Minuten selbst ab.

StreamDock öffnest du über das **Hauptmenü**, die **blaue Taste** (Erweiterungen) oder *Plugins*. Links ist die Seitenleiste (◀ öffnet sie): **Suche**, **Live-TV** (deine Favoriten-Gruppen), **Alle Sender** (links die Kategorien des Anbieters, daneben ihre Sender: OK markiert – auch über mehrere Kategorien –, GELB = Vorschau, BLAU = alle/keine, GRÜN = alle markierten zu einer Favoriten-Gruppe oder neuen Gruppe), **TV-Programm**, **Senderlisten**, **Erinnerungen**, **Einstellungen**. Oben steht der gewählte Sender mit Logo, Sendung und Live-Bild, darunter die Reiter und die Liste.
- **◀ ▶**: Reiter wechseln (Favoriten-Gruppe, Uhrzeit im TV-Programm, Sender/Sendungen in der Suche). **CH+ / CH−**: seitenweise blättern (die Position steht unten rechts).
- **OK**: umschalten bzw. Vorschau oben, nochmal OK = Vollbild. Bei einer kommenden Sendung: Erinnerung oder Umschalten.
- **ROT**: Sender und Sendungen suchen (Sendungen mit StreamDock-Konto).
- **GRÜN**: in einer Favoriten-Gruppe = entfernen, sonst = zu einer Gruppe hinzufügen oder **neue Gruppe** anlegen (im Konto für alle Geräte). Sender mit ★ sind schon in einer Gruppe.
- **GELB / INFO**: Programm des Senders; speichert der Anbieter Sendungen, stehen darüber die vergangenen (OK = ansehen, GELB = laufende Sendung von Anfang an). **BLAU**: Erinnerung (Hinweis 1 Minute vorher) oder Umschalten (Zap-Timer, auch aus dem Standby).
- **MENÜ**: mehrere Sender markieren, andere Kategorie, Anbieter wechseln, jetzt synchronisieren, Plugin-Update, Einstellungen.
- Beim Fernsehen: blaue Taste → Erweiterungen → „StreamDock: laufenden Sender zu Favoriten“, in der Senderliste über das Kontextmenü.

**Senderlisten** (Bereich in der Seitenleiste): Anbieter (mit Konto: welcher der Box-Anbieter ist), **was synchronisiert wird** – Favoriten + gewählte Kategorien, nur Favoriten oder nur gewählte Kategorien – und welche Kategorien der ganzen IPTV-Liste, Filme und Serien als eigene Senderlisten erscheinen. Die gewählten Live-Kategorien stehen unter **Alle Sender** oben (●).

**Picons**: Nach jedem Synchronisieren legt das Plugin für die Sender der Senderlisten Picons aus den Logos des Anbieters an (im vorhandenen Picon-Ordner, sonst `/usr/share/enigma2/picon`). Mit Konto wandelt der eigene Server jedes Logo in ein echtes Picon-PNG um; ohne Konto werden nur PNG-Logos übernommen. Vorhandene Picons (z. B. ein eigenes Paket) werden nie überschrieben.

**Anbieter bei mehreren Zugängen**: Die Apps können mehrere Anbieter gleichzeitig nutzen – oben in der Kopfzeile antippen und einen oder alle wählen (fein in Einstellungen → Anbieter). Die Box nutzt genau einen: oben rechts steht welcher, wechseln unter Senderlisten → Anbieter oder MENÜ → „Anbieter wechseln“.

Filme und Serien: Die eingestellte Sprache kommt zuerst (Standard Deutsch, auch „Deutsch, dann Englisch“ usw.), sowohl in der Kategorien-Auswahl als auch in den Listen. Wie viele Serien je Kategorie angelegt werden, ist einstellbar (50 bis 1000 oder alle).

Plugin-Updates (mit Konto): ca. 2 Minuten nach dem GUI-Start und danach täglich wird geprüft – je nach Einstellung mit Nachfrage oder automatisch installiert. Die neue Version wird nach einem GUI-Neustart aktiv; lehnst du den ab, startet die GUI beim nächsten Standby neu. Beim Öffnen von StreamDock wird ebenfalls geprüft (höchstens stündlich). Manuell: MENÜ → „Nach Plugin-Update suchen“ – Frage, Installation und Neustart-Frage kommen direkt im Plugin.

## Fernseher mit eigenem System (LG webOS, Samsung Tizen, Hisense VIDAA) – im Browser

Der Sync-Server liefert StreamDock auch als Seite für den Browser des Fernsehers: **`http://<Server>:8787/tv`** im Browser des Fernsehers öffnen (am besten als Lesezeichen bzw. auf den Startbildschirm legen) und mit dem StreamDock-Konto anmelden.

- **Live-TV**: Favoriten-Gruppen als Reiter (◀ ▶), Sender mit Jetzt & Danach. OK = Vorschau oben rechts, nochmal OK = Vollbild; im Vollbild ▲▼ bzw. CH± = Sender wechseln, OK = Senderliste, Zurück = Übersicht.
- **Alle Sender**: Kategorien links, Sender daneben, rechts die Aktionen – OK markiert (auch über mehrere Kategorien), „Zu Favoriten …“ fügt alle markierten zu einer Gruppe oder neuen Gruppe hinzu (im Konto, also auf allen Geräten).
- **Filme** und **Serien**: links die Kategorien (mit „Weiterschauen“, „Favoriten“ und „Neu hinzugefügt“), daneben die Bilder, GELB = suchen. OK zeigt Handlung und Folgen; im Film OK = Pause, ◀▶ = Spulen. Wie weit du bist, gilt auf allen Geräten. Beim allerersten Öffnen holt der Server die Liste vom Anbieter, das kann eine Minute dauern.
- **Vergangene Sendungen** und **Sendung von Anfang an**: OK lang auf einem Sender mit Uhr-Symbol.
- **Suche** mit seitenweisem Blättern (CH± bzw. Bild auf/ab), **Anbieter** wechseln, **Konto**: Passwort ändern, Abmelden.
- **Anmelden ohne Tippen**: Der Anmeldebildschirm zeigt einen QR-Code und einen Code – mit der StreamDock-App am Handy scannen (oder Handy-Kamera → Seite mit Benutzername/Passwort am Handy) bzw. am PC unter „Gerät hinzufügen“ eintippen.
- Bedienung nur mit Pfeiltasten, OK und Zurück; Farbtasten, CH± und Zifferntasten (Sendernummer im Vollbild) zusätzlich, wo der Browser sie durchreicht. Mit dem Zeiger der LG-Fernbedienung oder einer Maus geht es auch.
- **Was über deinen Server läuft:** nur die Seite selbst, Senderliste, Favoriten, Suche und Programm (wenige KB). **Das Bild kommt direkt vom Anbieter auf den Fernseher** – über die Leitung dort, wo der Fernseher steht, genau wie bei den Apps. Dafür bekommt der Browser (wie jede App) die Stream-Adresse des Anbieters.
- Filme kommen ebenfalls direkt vom Anbieter. Kann der Browser das Format oder den Ton (Dolby) nicht, packt der Server sie unterwegs um – das Bild bleibt unverändert. HEVC spielen nur Browser, die es selbst können.
- Abspielwege bei Sendern der Reihe nach: HLS (`.m3u8`, können die TV-Browser selbst) → MPEG-TS über Media Source Extensions (mpegts.js, braucht CORS beim Anbieter) → MPEG-TS eingebaut. Geht nichts davon, reicht der Server den Stream durch (signierte Adresse, 12 h gültig) – in der Verwaltung unter „Hilfe“ lässt sich das auf das Heimnetz beschränken.
- Wird `/tv` über **https** geöffnet und der Anbieter sendet nur über **http**, blockiert der Browser das direkte Bild (gemischte Inhalte); dann kommt es ebenfalls über den Server.

## Aufbau

```
core/     Kernlogik: Normalisierung, Favoriten-Zuordnung, Suchindex, Senderpaket, M3U
shared/   App-Logik für Android und Desktop (Anbieter, Sync, Programm, Abgleich)
app/      Android / Google TV (Jetpack Compose, Compose for TV, Media3)
desktop/  Windows / macOS / Linux (Compose Multiplatform, Wiedergabe mit libmpv)
enigma2/  Enigma2-Plugin (Python 3) – dieselbe Logik, geprüft mit denselben Testvektoren
server/   Sync-Server (FastAPI + SQLite), Verwaltung, Browser-App für Fernseher, Proxmox-Installer
spec/     gemeinsame Testvektoren
```

Bauen: JDK 17 und Android SDK. `./gradlew :core:test :app:assembleDirectDebug` (Android), `./gradlew :desktop:run`
(Desktop, braucht libmpv), `python3 enigma2/build_ipk.py dist`. Tests: `python3 server/tests/test_server.py`,
`python3 server/tests/test_film.py`, `python3 enigma2/tests/test_ui.py`.

Mitmachen: Fehler und Wünsche gerne als [Issue](https://github.com/xionix3/StreamDock/issues).

## Lizenz und Datenschutz

GPL-3.0-or-later mit einer zusätzlichen Erlaubnis für App-Stores, siehe [NOTICE.md](NOTICE.md) und [LICENSE](LICENSE).
Datenschutz: [DATENSCHUTZ.md](DATENSCHUTZ.md) – die App schickt dem Entwickler keine Daten.
