#!/usr/bin/env bash
# Dateien direkt in die Veröffentlichung v$STREAMDOCK_VERSION laden – ohne Actions-Artefakte (deren Speicher ist
# begrenzt und war voll). Jeder Build-Job lädt seine Dateien selbst hoch; wer zuerst fertig ist, legt sie an.
#   publish.sh [--latest] datei...      --latest: als neueste Version markieren (Android-Job, sobald alles getestet ist)
set -euo pipefail
TAG="v$STREAMDOCK_VERSION"
R="$GITHUB_REPOSITORY"
LATEST=0
if [ "${1:-}" = "--latest" ]; then LATEST=1; shift; fi
# Was sich geändert hat, steht in der Beschreibung des Commits
NEU="$(git log -1 --format=%b 2>/dev/null | grep -vE '^(Co-Authored-By:|Claude-Session:|🤖|https://claude\.ai/)|\[skip ci\]' | sed -e :a -e '/^[[:space:]]*$/{$d;N;ba' -e '}' || true)"
NOTES="${NEU:+## Was ist neu
$NEU

## Dateien
}Automatisch gebaut aus $GITHUB_SHA.
- **StreamDock.apk** – Android / Google TV (aktualisiert sich selbst über den Sync-Server)
- **StreamDock-GooglePlay.aab** – App-Bundle für Google Play
- **StreamDock-Windows-Setup.msi** – Windows (Installer) · **StreamDock-Windows-portable.zip** – ohne Installation
- **StreamDock-Linux-amd64.deb** – Debian/Ubuntu (braucht libmpv2) · **StreamDock-Linux.tar.gz** – andere Distributionen
- **StreamDock-enigma2.ipk** – Enigma2-Plugin (OpenPLi)
- **streamdock-sync-proxmox.sh** – Sync-Server für Proxmox (auf dem Host ausführen)
- StreamDock-Diagnose.zip – nur zum Entschlüsseln von Fehlerberichten, nichts zum Installieren"
for i in 1 2 3 4 5; do
  if gh release view "$TAG" -R "$R" >/dev/null 2>&1; then break; fi
  # Erst als Vorabversion anlegen: Scheitern Tests im Android-Job, bleibt sie sichtbar als unfertig markiert
  if gh release create "$TAG" -R "$R" --title "StreamDock $STREAMDOCK_VERSION" --notes "$NOTES" \
       --target "$GITHUB_SHA" --latest=false --prerelease; then break; fi
  sleep $((i * 3))
done
# Ohne Dateien nur anlegen (Job „release“)
[ "$#" -eq 0 ] && { echo "Veröffentlichung $TAG bereit"; exit 0; }
ls -la "$@"
gh release upload "$TAG" -R "$R" --clobber "$@"
if [ "$LATEST" = 1 ]; then gh release edit "$TAG" -R "$R" --prerelease=false --latest; fi
# Eigene Sync-Server Bescheid geben, damit sie die neuen Dateien gleich holen (sonst erst bei der nächsten Prüfung).
# Adressen (durch Leerzeichen getrennt) in der Repository-Variable STREAMDOCK_NOTIFY_URL; ohne Variable passiert nichts.
for NOTIFY in ${STREAMDOCK_NOTIFY_URL:-}; do
  if curl -fsS -m 15 -X POST "$NOTIFY/api/v1/updates/notify" >/dev/null; then
    echo "Sync-Server benachrichtigt"
  else
    echo "Ein Sync-Server war nicht erreichbar – er holt die Version bei der nächsten Prüfung"
  fi
done
