#!/usr/bin/env bash
# Speicher-/Absturztest am (TV-)Emulator mit einem nachgemachten großen Xtream-Anbieter (scripts/fake-xtream.py auf Port 8080).
#   scripts/tv-memtest.sh out/tv-api30
# Schritte: frischer Start, Anbieter eintragen + Laden, Neustart mit Zwischenspeicher, „Sender aktualisieren“.
# Ergebnis: out/…-*.png, out/…-log.txt; Exit-Code 1, wenn die App abstürzt oder einen Fehler abfängt.
set -u
OUT="$1"
P=at.streamdock.app
APK=app/build/outputs/apk/direct/debug/app-direct-debug.apk
mkdir -p "$(dirname "$OUT")"
LOG="$OUT-log.txt"
: > "$LOG"
say() { echo "$*" | tee -a "$LOG"; }
fail=0

# Wenig Speicher wie bei günstigen Fernsehern: Heap-Grenze setzen (Emulator mit root) und Zygote neu starten
if [ -n "${HEAP:-}" ] && adb root >/dev/null 2>&1; then
  sleep 3; adb wait-for-device
  adb shell setprop dalvik.vm.heapsize "$HEAP"; adb shell setprop dalvik.vm.heapgrowthlimit "${GROWTH:-$HEAP}"
  adb shell stop; sleep 2; adb shell start
  for i in $(seq 1 90); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 2; done
  sleep 10
fi
say "Gerät: $(adb shell getprop ro.product.model) · Android $(adb shell getprop ro.build.version.release)" \
    "· heapsize $(adb shell getprop dalvik.vm.heapsize) · heapgrowthlimit $(adb shell getprop dalvik.vm.heapgrowthlimit)"
adb install -r "$APK" >/dev/null && say "installiert"
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb logcat -c

start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null; }
shot() { adb exec-out screencap -p > "$OUT-$1.png"; }
alive() { [ -n "$(adb shell pidof $P | tr -d '\r')" ]; }
heap() { adb shell dumpsys meminfo $P 2>/dev/null | grep -E "^ *(Java Heap|TOTAL PSS|TOTAL):" | tr -s ' ' | tr '\n' ';'; }
crashed() {
  local c
  # nur Abstürze dieser App (Systemdienste des Emulators stürzen manchmal selbst ab)
  c="$(adb logcat -d -b crash 2>/dev/null | grep -A12 -E "Process: $P" | head -16)"
  c="$c$(adb shell run-as $P cat files/crash-last.txt 2>/dev/null | head -12)"
  [ -n "$c" ] && { say "ABSTURZ/FEHLER:"; echo "$c" | tee -a "$LOG"; adb shell run-as $P rm -f files/crash-last.txt 2>/dev/null; return 0; }
  return 1
}
# Beobachten: [Sekunden] [Name] – alle 10 s lebt die App? Speicher protokollieren
watch_app() {
  local secs=$1 name=$2 t=0
  while [ $t -lt "$secs" ]; do
    sleep 10; t=$((t + 10))
    if ! alive; then say "[$name] App nach ${t}s BEENDET"; fail=1; crashed; return; fi
    [ $((t % 30)) -eq 0 ] && say "[$name] ${t}s: $(heap)"
  done
  crashed && fail=1
  say "[$name] ok nach ${secs}s"
}

say "== 1. Frischer Start (ohne Anbieter)"
start; watch_app 30 start; shot 1-start

say "== 2. Anbieter eintragen und laden"
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"   # einfache Anführungszeichen für die Shell am Gerät (|)
watch_app "${LOAD_SECS:-420}" laden; shot 2-geladen

say "== 3. Neustart mit Zwischenspeicher"
adb shell am force-stop $P; sleep 2; adb logcat -c
start; watch_app "${RESTART_SECS:-240}" neustart; shot 3-neustart

say "== 4. Sender aktualisieren"
start --ez sd_refresh true
watch_app "${LOAD_SECS:-420}" aktualisieren; shot 4-aktualisiert

say "== 5. Bereiche öffnen"
for s in LIVE MOVIES SERIES SEARCH; do
  if [ $s = SEARCH ]; then start --es sd_query love --es sd_screen SEARCH; else start --es sd_screen $s; fi
  sleep 8; alive || { say "[$s] BEENDET"; fail=1; crashed; break; }
  shot "5-$s"
done
crashed && fail=1
adb logcat -d > "$OUT-logcat.txt" 2>/dev/null || true
say "ERGEBNIS: $([ $fail = 0 ] && echo bestanden || echo FEHLGESCHLAGEN)"
exit $fail
