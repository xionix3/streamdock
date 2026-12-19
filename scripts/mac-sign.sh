#!/usr/bin/env bash
# Mac-App mit „Developer ID“ signieren und als DMG verpacken – ohne die Signatur von Compose Desktop.
# Grund: Compose sucht das Zertifikat über `security find-certificate` und erwartet den Namen als "alis"<blob>="…".
# Enthält der Name Umlaute (PATRICK SCHLÖGL), gibt `security` ihn als Hex aus und Compose findet nichts.
# Hier wird über den SHA-1-Fingerabdruck der Identität signiert, der Name spielt keine Rolle.
#
#   mac-sign.sh <StreamDock.app> <Identität (SHA-1)> <Schlüsselbund> <entitlements.plist> <Ziel.dmg>
set -euo pipefail
abs() { echo "$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"; }
APP="$(abs "$1")"; ID="$2"; KC="$3"; ENT="$(abs "$4")"; mkdir -p "$(dirname "$5")"; DMG="$(abs "$5")"

sign() { codesign --force --options runtime --timestamp --keychain "$KC" -s "$ID" "$@"; }
is_macho() { file -b "$1" | grep -q 'Mach-O'; }

# 1. Native Bibliotheken in JAR-Dateien (Skiko, JNA …): Apple prüft beim Beglaubigen auch den Inhalt der Archive
TMP="$(mktemp -d)"
while IFS= read -r -d '' JAR; do
  ENTRIES=()   # ohne mapfile: am Mac ist /bin/bash noch Version 3.2
  while IFS= read -r e; do ENTRIES+=("$e"); done < <(unzip -Z1 "$JAR" | grep -E '\.(dylib|jnilib)$' || true)
  [ "${#ENTRIES[@]}" -eq 0 ] && continue
  rm -rf "$TMP/x"; mkdir -p "$TMP/x"
  unzip -q -o "$JAR" "${ENTRIES[@]}" -d "$TMP/x"
  for e in "${ENTRIES[@]}"; do
    if is_macho "$TMP/x/$e"; then sign "$TMP/x/$e" >/dev/null 2>&1 || { echo "Signieren fehlgeschlagen: $JAR!$e"; exit 1; }; fi
  done
  (cd "$TMP/x" && zip -q "$JAR" "${ENTRIES[@]}")
  echo "JAR: $(basename "$JAR"): ${#ENTRIES[@]} Bibliothek(en)"
done < <(find "$APP/Contents" -name '*.jar' -print0)
rm -rf "$TMP"

# 2. Alle Mach-O-Dateien im Paket (Laufzeit, libmpv, Starter); Programme mit den Rechten der gehärteten Laufzeit
N=0
while IFS= read -r -d '' f; do
  is_macho "$f" || continue
  if file -b "$f" | grep -q 'executable'; then sign --entitlements "$ENT" "$f"; else sign "$f"; fi
  N=$((N + 1))
done < <(find "$APP/Contents" -type f -print0)
echo "Mach-O-Dateien signiert: $N"

# 3. Mitgelieferte Java-Laufzeit (eigenes Paket), dann die App selbst
if [ -d "$APP/Contents/runtime" ]; then sign "$APP/Contents/runtime"; fi
sign --entitlements "$ENT" "$APP"
codesign --verify --deep --strict --verbose=2 "$APP"
codesign -dv --verbose=2 "$APP" 2>&1 | grep -E 'Authority|TeamIdentifier|Runtime|flags' || true

# 4. DMG mit Verknüpfung auf „Programme“, ebenfalls signiert
STAGE="$(mktemp -d)"
ditto "$APP" "$STAGE/$(basename "$APP")"
ln -s /Applications "$STAGE/Applications"
rm -f "$DMG"
hdiutil create -volname "StreamDock" -srcfolder "$STAGE" -ov -format UDZO "$DMG" >/dev/null
rm -rf "$STAGE"
codesign --force --timestamp --keychain "$KC" -s "$ID" "$DMG"
ls -la "$DMG"
