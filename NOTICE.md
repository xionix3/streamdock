# StreamDock – Lizenz und Hinweise

Copyright © 2026 geister-it (Patrick Schlögl)

StreamDock ist freie Software: Du kannst es unter den Bedingungen der **GNU General Public License, Version 3
oder (nach deiner Wahl) jeder späteren Version** weitergeben und verändern (`GPL-3.0-or-later`, Volltext in
[LICENSE](LICENSE)). StreamDock wird ohne jede Gewährleistung bereitgestellt.

## Zusätzliche Erlaubnis: App-Stores (Abschnitt 7 GPLv3)

Als zusätzliche Erlaubnis nach Abschnitt 7 der GPLv3 darfst du dieses Programm und darauf beruhende Werke auch
über App-Stores und vergleichbare Vertriebswege verbreiten (zum Beispiel Google Play, Apple App Store, Mac App
Store, Microsoft Store), auch wenn deren Nutzungsbedingungen zusätzliche Einschränkungen enthalten, die mit der
GPL nicht vereinbar sind. Voraussetzung ist, dass der vollständige zugehörige Quelltext der verbreiteten Fassung
unter den Bedingungen der GPL frei zugänglich ist. Diese Erlaubnis gilt nur für Code, an dem die Rechteinhaber
von StreamDock die Rechte halten, nicht für Bibliotheken Dritter. Wer StreamDock verändert, darf diese
Erlaubnis für seine Änderungen beibehalten oder entfernen.

*Additional permission under GNU GPL version 3 section 7: You may convey this program and works based on it
through application stores or similar distribution channels (e.g. Google Play, Apple App Store, Mac App Store,
Microsoft Store), even if their terms impose restrictions that are incompatible with the GNU GPL, provided that
the complete corresponding source code of the conveyed version is freely available under the terms of the GPL.
This permission applies only to code whose copyright is held by the StreamDock copyright holders, not to
third-party libraries. If you modify StreamDock, you may extend this permission to your changes or delete it.*

## Keine Inhalte

StreamDock ist ein Abspielprogramm. Es enthält **keine Sender, Streams, Zugänge oder Listen** und stellt keine
bereit. Du trägst die Zugangsdaten deines eigenen Anbieters ein und bist dafür verantwortlich, nur Angebote zu
nutzen, für die du die nötigen Rechte hast.

## Verwendete Software anderer

| Bestandteil | Verwendet in | Lizenz |
|---|---|---|
| AndroidX, Jetpack Compose, Media3 (ExoPlayer), Compose for TV | Android | Apache-2.0 |
| Google Code Scanner (Google Play-Dienste) | Android | Nutzungsbedingungen von Google |
| Compose Multiplatform (JetBrains) | Windows, macOS, Linux | Apache-2.0 |
| Kotlin, kotlinx.coroutines | alle Apps | Apache-2.0 |
| OkHttp, Okio (Square) | alle Apps | Apache-2.0 |
| Coil | alle Apps | Apache-2.0 |
| ZXing core | alle Apps | Apache-2.0 |
| Reorderable (Calvin Liang) | alle Apps | Apache-2.0 |
| JNA | Windows, macOS, Linux | Apache-2.0 oder LGPL-2.1 |
| libmpv / mpv mit FFmpeg (Windows-Paket: Build von shinchiro/mpv-winbuild-cmake) | Windows | GPL-2.0-or-later bzw. GPL-3.0; Quelltext: github.com/mpv-player/mpv, ffmpeg.org, github.com/shinchiro/mpv-winbuild-cmake |
| libmpv (Linux: aus der Distribution) | Linux | wie von der Distribution geliefert |
| libmpv mit FFmpeg, x264 u. a. (macOS-Paket: Build „encodersgpl“ von media-kit/libmpv-darwin-build) | macOS (Download) | GPL-2.0-or-later; Quelltext: github.com/media-kit/libmpv-darwin-build |
| libmpv mit FFmpeg u. a. (LGPL-Build von media-kit/libmpv-darwin-build) | macOS (Mac App Store) | LGPL-2.1-or-later bzw. LGPL-3.0; Quelltext: github.com/media-kit/libmpv-darwin-build |
| MobileVLCKit (libVLC, VideoLAN) | iPhone/iPad | LGPL-2.1-or-later; Quelltext: code.videolan.org/videolan/VLCKit |
| FastAPI, Starlette, Pydantic, Uvicorn | Sync-Server | MIT bzw. BSD-3-Clause |
| segno | Sync-Server, Enigma2 | BSD-3-Clause |
| Pillow | Sync-Server | MIT-CMU (HPND) |
| defusedxml | Sync-Server | PSF-2.0 |
| mpegts.js | Browser-App `/tv` | Apache-2.0 |
| QR Code Generator for JavaScript (Kazuhiko Arase) | Verwaltung | MIT |

Die Lizenztexte liegen den jeweiligen Projekten bei.
