#!/usr/bin/env bash
# Bleiben geschlossene Fenster im Speicher? Player viele Male öffnen und schließen (Zurück, Home/kleines Fenster), aufräumen
# lassen und nachzählen. Bleibt etwas übrig: Speicherabbild ziehen und mit shark-cli (LeakCanary) zeigen, wer es festhält.
#   scripts/lecktest.sh out/handy     → out/handy-log.txt, out/handy-leck.txt
set -u
OUT="$1"
P=at.streamdock.app
mkdir -p "$(dirname "$OUT")"; LOG="$OUT-log.txt"; : > "$LOG"
fehlt=0
say() { echo "$*" | tee -a "$LOG"; }
start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null 2>&1; }
tree() { adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null | python3 scripts/ui_tree.py "$@"; }
tippe() { local l t r b; read -r l t r b <<< "$(tree bounds "$1")"; [ -n "${b:-}" ] || { say "   nicht gefunden: $1"; fehlt=$((fehlt + 1)); [ $fehlt -le 3 ] && adb exec-out screencap -p > "$OUT-fehlt-$fehlt.png"; return 1; }; adb shell input tap $(((l + r) / 2)) $(((t + b) / 2)); }
taste() { adb shell input keyevent "$1"; }
zahl() {                                               # Fenster im Speicher, nachdem ART aufgeräumt hat
  for i in 1 2 3; do adb shell "run-as $P kill -USR1 \$(pidof $P)" >/dev/null 2>&1; sleep 2; done
  local m; m="$(adb shell dumpsys meminfo $P | tr -d '\r')"
  n="$(echo "$m" | grep -oE "Activities: +[0-9]+" | grep -oE "[0-9]+$")"
  say "$1: Fenster $n · Ansichten $(echo "$m" | grep -oE "Views: +[0-9]+" | head -1 | grep -oE "[0-9]+$") · $(echo "$m" | grep -m1 -oE "TOTAL PSS: +[0-9]+|TOTAL +[0-9]+" | grep -oE "[0-9]+$") kB"
}
adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk >/dev/null && say "Gerät: $(adb shell getprop ro.product.model | tr -d '\r') · Android $(adb shell getprop ro.build.version.release | tr -d '\r')"
adb shell settings put global hide_error_dialogs 1         # „Pixel Launcher reagiert nicht“ läge sonst über allem
adb shell settings put global window_animation_scale 0; sleep 40
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"; sleep 45
start --es sd_screen LIVE; sleep 5
zahl "Anfang"
for i in 1 2 3 4 5 6; do tippe ": .*(HD|4K|SD)" && sleep 5 && taste KEYCODE_BACK; sleep 3; done
zahl "6x geöffnet, mit Zurück klein weiter"
for i in 1 2 3 4 5 6; do tippe ": .*(HD|4K|SD)" && sleep 5 && taste KEYCODE_HOME; sleep 3; start; sleep 3; done
zahl "6x geöffnet, mit Home verlassen, App wieder geholt"
for i in 1 2 3 4 5 6; do start --es sd_screen MOVIES; sleep 4; tippe "^[A-Z][A-Z] - " && sleep 5 && taste KEYCODE_BACK; sleep 2; done
zahl "6x Film, mit Zurück beendet"
if [ "${n:-0}" -gt 3 ]; then
  adb shell "am dumpheap $P /data/local/tmp/heap.hprof"; sleep 20
  adb pull /data/local/tmp/heap.hprof heap.hprof >/dev/null && ls -l heap.hprof | tee -a "$LOG"
  curl -sL -o shark.zip https://github.com/square/leakcanary/releases/download/v2.14/shark-cli-2.14.zip && unzip -q -o shark.zip && ls -d shark-cli* | tee -a "$LOG"
  timeout 600 ./shark-cli-2.14/bin/shark-cli -h heap.hprof analyze > "$OUT-leck.txt" 2>&1; head -c 9000 "$OUT-leck.txt"
  say "== Ergebnis: FEHLER"; exit 1
fi
[ $fehlt -gt 6 ] && { say "== Ergebnis: FEHLER (nicht richtig gelaufen, siehe Bilder)"; exit 1; }
say "== Ergebnis: OK"
