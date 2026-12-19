#!/usr/bin/env bash
# Microsoft-Store-Paket (MSIX) aus dem fertigen Windows-Programm (Compose, createDistributable).
# Aufruf (Windows, Git Bash): bash scripts/msix.sh <Version X.Y.Z> <Zieldatei.msix>
# Nicht signiert: Der Store signiert das Paket bei der Einreichung.
set -euo pipefail
V="$1"; OUT="$2"
# Kennung aus Partner Center → Produkt „StreamDock – IPTV-Player“ → Produktidentität (reserviert am 19. 12. 2026;
# „StreamDock“ allein war im Microsoft Store schon vergeben)
IDENTITY_NAME="${MSIX_IDENTITY_NAME:-geister-it.StreamDockIPTV-Player}"   # Store-ID 9NHJDT1TSDZ0
PUBLISHER="${MSIX_PUBLISHER:-CN=BBB42536-7AA2-4078-A41D-E4631FA25B73}"
PUBLISHER_NAME="${MSIX_PUBLISHER_NAME:-geister-it}"
APP="desktop/build/compose/binaries/main/app/StreamDock"
DIR="$(mktemp -d)"
cp -r "$APP"/. "$DIR/"
mkdir -p "$DIR/Assets"
cp desktop/msix/Assets/*.png "$DIR/Assets/"
# Store-Version: X.Y.Z.0 (vierte Stelle muss 0 sein)
sed -e "s/Version=\"VERSION\"/Version=\"$V.0\"/" -e "s/IDENTITY_NAME/$IDENTITY_NAME/" -e "s/\"PUBLISHER\"/\"$PUBLISHER\"/" \
    -e "s/PUBLISHER_NAME/$PUBLISHER_NAME/" desktop/msix/AppxManifest.xml > "$DIR/AppxManifest.xml"
grep -q "Version=\"$V.0\"" "$DIR/AppxManifest.xml"
! grep -q -E "IDENTITY_NAME|\"PUBLISHER\"|PUBLISHER_NAME" "$DIR/AppxManifest.xml"

KIT="$(ls -d "/c/Program Files (x86)/Windows Kits/10/bin/10."*/x64 | sort -V | tail -1)"
echo "Windows SDK: $KIT"
W="$(cygpath -w "$DIR")"
(cd "$DIR" && MSYS_NO_PATHCONV=1 "$KIT/makepri.exe" createconfig /cf "$W\\priconfig.xml" /dq de-DE /o)
perl -0pi -e 's/<packaging>.*?<\/packaging>//s' "$DIR/priconfig.xml"
(cd "$DIR" && MSYS_NO_PATHCONV=1 "$KIT/makepri.exe" new /pr "$W" /cf "$W\\priconfig.xml" /of "$W\\resources.pri" /o)
rm -f "$DIR/priconfig.xml"
mkdir -p "$(dirname "$OUT")"
MSYS_NO_PATHCONV=1 "$KIT/makeappx.exe" pack /d "$W" /p "$(cygpath -w "$OUT")" /o
ls -la "$OUT"
