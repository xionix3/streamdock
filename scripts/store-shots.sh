#!/usr/bin/env bash
# Store-Bilder am Emulator: Debug-APK installieren, Demo starten, Bereiche öffnen, Bildschirmfotos.
#   scripts/store-shots.sh shots/phone        -> shots/phone-1-favoriten.png …
# Läuft in .github/workflows/store-bilder.yml (reactivecircus/android-emulator-runner).
set -u
OUT="$1"
P=at.streamdock.app
APK=app/build/outputs/apk/direct/debug/app-direct-debug.apk
mkdir -p "$(dirname "$OUT")"
adb install -r "$APK"
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null || true
# Aufgeräumte Statusleiste (Demo-Modus der Systemoberfläche)
adb shell settings put global sysui_demo_allowed 1 || true
for args in "command enter" "command clock -e hhmm 2015" "command battery -e level 100 -e plugged false" \
            "command network -e wifi show -e level 4 -e mobile hide" "command notifications -e visible false"; do
  adb shell am broadcast -a com.android.systemui.demo -e $args >/dev/null 2>&1 || true
done
start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null; }
shot() { adb exec-out screencap -p > "$OUT-$1.png"; echo "$OUT-$1.png"; }

start --ez sd_demo true
sleep 20
for s in "FAVORITES 1-favoriten" "GUIDE 2-programm" "LIVE 3-live" "MOVIES 4-filme" "SEARCH 5-suche" "SETTINGS 6-einstellungen"; do
  set -- $s
  if [ "$1" = SEARCH ]; then start --es sd_query sport --es sd_screen SEARCH; else start --es sd_screen "$1"; fi
  sleep 6
  shot "$2"
done
# Wiedergabe: Sender „Kino Klassik“ (Tears of Steel, Blender Foundation, CC BY)
start --es play_source demo --es play_stream k1
sleep 25
shot 7-wiedergabe
adb shell input keyevent KEYCODE_DPAD_CENTER
sleep 2
shot 8-wiedergabe-info
ls -la "$(dirname "$OUT")"
