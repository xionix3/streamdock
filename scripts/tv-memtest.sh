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

# Echte Heap-Grenze wie am TV-Stick (Skyworth: 256/384 MB). Über -prop beim Emulator-Start greift sie nicht –
# deshalb als root setzen und das Android-System neu starten (die App bekommt dann wirklich nur so viel).
if [ -n "${HEAP:-}" ]; then
  adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
  adb shell setprop dalvik.vm.heapsize "$HEAP"
  [ -n "${GROWTH:-}" ] && adb shell setprop dalvik.vm.heapgrowthlimit "$GROWTH"
  adb shell stop; sleep 2; adb shell start
  for i in $(seq 1 120); do
    sleep 2
    adb shell pm path android >/dev/null 2>&1 && [ "$(adb shell getprop init.svc.bootanim | tr -d '\r')" != running ] && break
  done
  sleep 20
fi
say "Gerät: $(adb shell getprop ro.product.model) · Android $(adb shell getprop ro.build.version.release)" \
    "· heapsize $(adb shell getprop dalvik.vm.heapsize) · heapgrowthlimit $(adb shell getprop dalvik.vm.heapgrowthlimit)"
adb install -r "$APK" >/dev/null && say "installiert"
adb shell pm path android >/dev/null 2>&1 || say "WARNUNG: Paketdienst nach Neustart nicht bereit"
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb logcat -c

start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null; }
shot() { adb exec-out screencap -p > "$OUT-$1.png"; }
alive() { [ -n "$(adb shell pidof $P | tr -d '\r')" ]; }
heap() { adb shell dumpsys meminfo $P 2>/dev/null | grep -E "^ *(Java Heap|Native Heap|Graphics|Private Other|TOTAL PSS|TOTAL):" | tr -s ' ' | tr '\n' ';'; }
# Speicher aufgeschlüsselt, dann GC erzwingen (ART: SIGUSR1) und nochmal – zeigt, ob Nicht-Java-Speicher nur auf den GC wartet
gcprobe() {
  local pid; pid="$(adb shell pidof $P | tr -d '\r')"
  say "[$1] vor GC: $(heap)"
  adb shell run-as $P kill -10 "$pid" 2>/dev/null; sleep 6
  adb shell run-as $P kill -10 "$pid" 2>/dev/null; sleep 6
  say "[$1] nach GC: $(heap)"
  adb shell dumpsys meminfo $P 2>/dev/null | sed -n '/App Summary/,/TOTAL SWAP/p' | tee -a "$LOG" >/dev/null
}
crashed() {
  local c
  # nur Abstürze dieser App (Systemdienste des Emulators stürzen manchmal selbst ab)
  c="$(adb logcat -d -b crash 2>/dev/null | grep -A12 -E "Process: $P|>>> $P" | head -16)"
  c="$c$(adb shell run-as $P cat files/crash-last.txt 2>/dev/null | head -12)"
  [ -n "$c" ] && { say "ABSTURZ/FEHLER:"; echo "$c" | tee -a "$LOG"; adb shell run-as $P rm -f files/crash-last.txt 2>/dev/null; return 0; }
  return 1
}
# Beobachten: [Sekunden] [Name] – alle 10 s lebt die App? Speicher protokollieren
watch_app() {
  local secs=$1 name=$2 t=0 h j max=0
  while [ $t -lt "$secs" ]; do
    sleep 5; t=$((t + 5))
    if ! alive; then say "[$name] App nach ${t}s BEENDET (höchster Java-Heap bis dahin ${max} kB)"; fail=1; crashed; return; fi
    h="$(heap)"
    j="$(echo "$h" | sed -n 's/.*Java Heap: *\([0-9]*\).*/\1/p')"
    [ -n "$j" ] && [ "$j" -gt "$max" ] && max=$j
    [ $((t % 30)) -eq 0 ] && say "[$name] ${t}s: $h"
  done
  crashed && fail=1
  say "[$name] ok nach ${secs}s – höchster Java-Heap ${max} kB"
}

say "== 1. Frischer Start (ohne Anbieter)"
start; watch_app 30 start; shot 1-start

if [ -n "${EPG_FILE:-}" ] && [ -f "$EPG_FILE" ]; then
  # Programm wie vom Sync-Server (die App lädt files/epg.json beim Start)
  adb shell am force-stop $P; sleep 1
  adb push "$EPG_FILE" /data/local/tmp/sd-epg.json >/dev/null
  adb shell "cat /data/local/tmp/sd-epg.json | run-as $P sh -c 'cat > files/epg.json'"
  say "Programm-Datei: $(adb shell run-as $P ls -l files/epg.json 2>&1 | awk '{print $5}') Bytes"
fi

say "== 2. Anbieter eintragen und laden"
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"   # einfache Anführungszeichen für die Shell am Gerät (|)
watch_app "${LOAD_SECS:-420}" laden; shot 2-geladen; gcprobe laden

say "== 3. Neustart mit Zwischenspeicher"
adb shell am force-stop $P; sleep 2; adb logcat -c
start; watch_app "${RESTART_SECS:-240}" neustart; shot 3-neustart

say "== 4. Sender aktualisieren"
start --ez sd_refresh true
watch_app "${LOAD_SECS:-420}" aktualisieren; shot 4-aktualisiert; gcprobe aktualisieren

say "== 5. Bereiche öffnen"
for s in LIVE MOVIES SERIES SEARCH; do
  if [ $s = SEARCH ]; then start --es sd_query love --es sd_screen SEARCH; else start --es sd_screen $s; fi
  sleep 8; alive || { say "[$s] BEENDET"; fail=1; crashed; break; }
  shot "5-$s"
done
crashed && fail=1

say "== 6. Suche beim Tippen (schnell nacheinander, wie mit der Fernbedienungs-Tastatur)"
max6=0
for q in s sk sky "sky " "sky s" "sky sp" "sky spo" "sky spor" "sky sport" "sky sport " "sky sport 1" l lo lov love "love s" a ab abc; do
  start --es sd_query "'$q'" --es sd_screen SEARCH
  sleep 0.3
  if ! alive; then say "[tippen] App BEENDET bei „$q“"; fail=1; crashed; break; fi
done
for t in 1 2 3 4 5 6; do
  sleep 5
  alive || { say "[tippen] App nach dem Tippen BEENDET"; fail=1; crashed; break; }
  j="$(heap | sed -n 's/.*Java Heap: *\([0-9]*\).*/\1/p')"; [ -n "$j" ] && [ "$j" -gt "$max6" ] && max6=$j
done
shot 6-suche
crashed && fail=1
say "[tippen] höchster Java-Heap ${max6} kB"
adb logcat -d > "$OUT-logcat.txt" 2>/dev/null || true
# Speicher-Proben: welche Operation lässt den Nicht-Java-Speicher wachsen? (frisch gestartet, je 300.000-mal)
if [ "${PROBES:-0}" = 1 ]; then   # braucht eine Debug-App mit sd_probe
  say "== 7. Speicher-Proben"
  adb shell pm clear $P >/dev/null   # ohne Anbieter: nur die Probe läuft
  for k in lower nfkd regex norm slot; do
    adb shell am force-stop $P; sleep 2; adb logcat -c
    start; sleep 12
    say "[probe $k] vorher: $(heap)"
    start --es sd_probe "$k"
    for i in $(seq 1 40); do adb logcat -d -s SdProbe:I | grep -q "PROBE DONE $k" && break; sleep 3; done
    sleep 3
    say "[probe $k] nachher: $(heap) ($(adb logcat -d -s SdProbe:I | grep -c 'PROBE DONE') fertig)"
  done
fi

say "ERGEBNIS: $([ $fail = 0 ] && echo bestanden || echo FEHLGESCHLAGEN)"
exit $fail
