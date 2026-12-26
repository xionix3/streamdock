#!/usr/bin/env bash
# Macht aus der gebauten StreamDock.app das Paket für den Mac App Store: Version und Build-Nummer eintragen,
# Profil einbetten, für die Sandbox signieren (auch die Bibliotheken in den JAR-Dateien), als .pkg verpacken.
#   macstore.sh <StreamDock.app> <Version> <Build-Nummer> <Ziel.pkg>
# Umgebung (aus scripts/apple-signing.mjs mit PLATFORM=mac): SIGN_APP, SIGN_INSTALLER, MAC_PROFILE_FILE
set -euo pipefail
abs() { echo "$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"; }
APP="$(abs "$1")"; VERSION="$2"; BUILD="$3"; mkdir -p "$(dirname "$4")"; OUT="$(abs "$4")"
: "${SIGN_APP:?}" "${MAC_PROFILE_FILE:?}"   # SIGN_INSTALLER leer = Paket unsigniert (nur bauen)
DIR="$(cd "$(dirname "$0")/../desktop/macos" && pwd)"
PL="$APP/Contents/Info.plist"
pb() { /usr/libexec/PlistBuddy -c "$1" "$PL"; }
put() { pb "Set :$1 $3" 2>/dev/null || pb "Add :$1 $2 $3"; }

put CFBundleShortVersionString string "$VERSION"
put CFBundleVersion string "$BUILD"
put LSApplicationCategoryType string public.app-category.entertainment
put ITSAppUsesNonExemptEncryption bool false
# Nur Deutsch (sonst „Sprachen: Englisch“ im App Store)
put CFBundleDevelopmentRegion string de
pb 'Delete :CFBundleLocalizations' 2>/dev/null || true
pb 'Add :CFBundleLocalizations array'; pb 'Add :CFBundleLocalizations:0 string de'
test "$(pb 'Print :CFBundleIdentifier')" = "at.streamdock.app"

cp "$MAC_PROFILE_FILE" "$APP/Contents/embedded.provisionprofile"
xattr -cr "$APP"

sign() { codesign --force --timestamp --options runtime --sign "$SIGN_APP" "$@"; }
is_macho() { file -b "$1" | grep -q 'Mach-O'; }
MAIN="$APP/Contents/MacOS/$(pb 'Print :CFBundleExecutable')"

# 1. Native Bibliotheken in JAR-Dateien (Skiko, JNA)
TMP="$(mktemp -d)"
while IFS= read -r -d '' JAR; do
  ENTRIES=()
  while IFS= read -r e; do ENTRIES+=("$e"); done < <(unzip -Z1 "$JAR" | grep -E '\.(dylib|jnilib)$' || true)
  [ "${#ENTRIES[@]}" -eq 0 ] && continue
  rm -rf "$TMP/x"; mkdir -p "$TMP/x"
  unzip -q -o "$JAR" "${ENTRIES[@]}" -d "$TMP/x"
  for e in "${ENTRIES[@]}"; do is_macho "$TMP/x/$e" && sign "$TMP/x/$e" > /dev/null 2>&1; done
  (cd "$TMP/x" && zip -q "$JAR" "${ENTRIES[@]}")
done < <(find "$APP/Contents" -name '*.jar' -print0)
rm -rf "$TMP"

# 2. Bibliotheken ohne Rechte, Hilfsprogramme (java, jspawnhelper …) mit geerbter Sandbox, zuletzt die App
while IFS= read -r -d '' f; do
  [ "$f" = "$MAIN" ] && continue
  is_macho "$f" || continue
  if file -b "$f" | grep -q 'executable'; then sign --entitlements "$DIR/macstore-helper.plist" "$f"; else sign "$f"; fi
done < <(find "$APP/Contents" -type f -print0)
[ -d "$APP/Contents/runtime" ] && sign "$APP/Contents/runtime"
sign --entitlements "$DIR/macstore.plist" "$APP"

codesign --verify --deep --strict --verbose=2 "$APP"
codesign -dvv "$APP" 2>&1 | grep -E 'Authority|TeamIdentifier|^Identifier' | head -n 6
codesign -d --entitlements - "$APP" 2>/dev/null | grep -c 'app-sandbox'
lipo -archs "$MAIN"

if [ -n "${SIGN_INSTALLER:-}" ]; then
  productbuild --component "$APP" /Applications --sign "$SIGN_INSTALLER" "$OUT"
  pkgutil --check-signature "$OUT" | head -n 6
else
  # nur bauen (kein Hochladen): ohne Installer-Zertifikat, siehe scripts/apple-signing.mjs
  productbuild --component "$APP" /Applications "$OUT"
  echo "Paket unsigniert (wird nicht hochgeladen)"
fi
ls -la "$OUT"
