# Datenschutzerklärung StreamDock

Stand: 29. Dezember 2026

StreamDock ist ein Abspielprogramm für IPTV-Zugänge (Xtream Codes, M3U) für Android, Google TV, iPhone, iPad,
Windows, macOS, Linux, Enigma2 und Fernseher (LG, Samsung). Diese Erklärung gilt für die Apps aus den App-Stores,
aus den GitHub-Releases und für die Website xionix3.github.io/streamdock.

**Kurz:** Der Entwickler betreibt keinen Server für die App und erhält von ihr keine Daten. Es gibt keine
Werbung, keine Analyse- oder Tracking-Dienste und kein Nutzerkonto beim Entwickler. Die App spricht nur mit den
Adressen, die du selbst einträgst.

## Verantwortlich

Patrick Schlögl (geister-it), Günstalstraße 25, 7442 Hammerteich, Österreich.
Kontakt: [streamdock@geister-it.at](mailto:streamdock@geister-it.at) oder über
[github.com/xionix3/streamdock/issues](https://github.com/xionix3/streamdock/issues).

## Welche Daten wohin gehen

| Wohin | Was | Wozu |
|---|---|---|
| **Dein IPTV-Anbieter** (Adresse, die du einträgst) | Benutzername und Passwort des Zugangs, Abrufe der Senderliste, des Programms, von Senderlogos und der Streams; dabei sieht der Anbieter wie jeder Server deine IP-Adresse | Anmelden, Senderliste und Programm laden, abspielen |
| **Ein StreamDock-Sync-Server**, nur wenn du dich mit einem Konto anmeldest (Adresse, die du einträgst, z. B. ein eigener Server im Heimnetz) | Benutzername, Passwort (nur bei der Anmeldung), Gerätename (Hersteller und Modell bzw. Rechnername), Favoriten, Einstellungen, Anbieter-Zugänge, Erinnerungen, wie weit Filme, Folgen und vergangene Sendungen angesehen sind (Kennung und Stelle, für „Weiterschauen“); nach einem Absturz ein Fehlerbericht (Fehlermeldung, App-Version, kein Inhalt) | Favoriten, Einstellungen und „Weiterschauen“ zwischen deinen Geräten abgleichen, App-Updates für die direkt installierte Fassung |
| **Google Play-Dienste** (nur Android, nur beim Scannen eines QR-Codes unter „Gerät hinzufügen“) | Das Kamerabild wird auf dem Gerät ausgewertet; StreamDock bekommt nur den Inhalt des QR-Codes. Google kann laut eigenen Angaben Nutzungs- und Diagnosedaten des Scanners erheben | Gerät per QR-Code anmelden |
| **Geräte in deinem Heimnetz** (nur während „Mit Handy anmelden“ angezeigt wird) | Das neue Gerät öffnet kurz einen Empfänger im WLAN (Port 8790); das Handy schickt ihm Serveradresse und einen einmal gültigen Code | Anmelden ohne Tippen |

Ein Sync-Server ist freiwillig. Wer ihn betreibt (meist du selbst oder jemand aus deinem Umfeld), ist für die dort
gespeicherten Daten verantwortlich. Der Entwickler hat darauf keinen Zugriff.

## Was auf dem Gerät gespeichert wird

Zugangsdaten, Favoriten, Einstellungen, Erinnerungen und ein Zwischenspeicher der Senderliste und des Programms,
im privaten Speicher der App. Auf Android kann die Datensicherung des Systems (Google-Konto) diese
App-Daten sichern, wenn du sie eingeschaltet hast.

Aufnahmen (nur Windows, macOS und Linux) liegen als Videodateien in deinem Ordner *Videos* (am Mac *Filme*) unter
*StreamDock* oder dort, wo du es einstellst. Sie bleiben auf deinem PC, StreamDock lädt sie nirgends hoch.

## Berechtigungen (Android)

Internet und Netzwerkstatus (Streams laden), Wiedergabe im Hintergrund (Ton bei gesperrtem Bildschirm),
Benachrichtigungen und Start nach dem Einschalten (Erinnerungen an Sendungen). Die Kamera nutzt nur der
Google-Scanner, StreamDock selbst hat kein Kamera-Recht.

## Löschen

„Abmelden“ bzw. „Alle Daten löschen“ in den Einstellungen löscht die Daten auf dem Gerät, Deinstallieren löscht
alles. Aufnahmen am PC löschst du selbst (in der App unter „Aufnahmen“ oder im Ordner). Daten auf einem Sync-Server löscht dessen Betreiber (Verwaltung → Benutzer).

## App-Stores

Wenn du StreamDock aus Google Play, dem Microsoft Store oder dem App Store lädst, verarbeitet der jeweilige Store
Daten zu Kauf, Installation und Updates nach seinen eigenen Datenschutzbestimmungen. Die Stores zeigen dem
Entwickler zusammengefasste Zahlen ohne Personenbezug (zum Beispiel Installationen und Abstürze); er nutzt sie nur,
um Fehler zu beheben.

## Website

Die Website liegt bei GitHub Pages (GitHub Inc., USA). GitHub speichert beim Aufruf technisch nötige Daten wie die
IP-Adresse in Server-Protokollen (siehe GitHub-Datenschutzerklärung). Die Website setzt keine Cookies, lädt keine
Schriften oder Skripte von fremden Servern und enthält keine Analyse. Downloads kommen direkt von GitHub.
Wenn du eine E-Mail schreibst, verarbeite ich Adresse und Nachricht, um zu antworten, und lösche sie, wenn sie dafür
nicht mehr nötig sind.

## Kinder

StreamDock richtet sich an Erwachsene. Erwachsenen-Kategorien lassen sich mit einer Jugendschutz-PIN sperren.

## Deine Rechte

Da der Entwickler keine Daten von dir erhält, kann er dazu keine Auskunft geben oder etwas löschen. Fragen gerne
über den oben genannten Kontakt. Du hast das Recht auf Beschwerde bei der Datenschutzbehörde
(Österreich: dsb.gv.at).
