#!/usr/bin/env bash
# Speichertest im iPhone-Simulator mit dem nachgemachten großen Xtream-Anbieter (scripts/fake-xtream.py auf Port 8080),
# wie scripts/tv-memtest.sh: Anbieter eintragen + Laden, Neustart mit Zwischenspeicher, „Sender aktualisieren“.
#   scripts/ios-memtest.sh <App-Pfad> out/ios-neu
# Gemessen wird der Speicher des App-Prozesses am Mac (Simulator-Apps laufen als Mac-Prozesse):
# phys_footprint (das zählt iOS für das Beenden wegen Speicher) und RSS. Exit 1 bei Absturz.
set -u
APP="$1"; OUT="$2"
B=at.streamdock.app
mkdir -p "$(dirname "$OUT")"
LOG="$OUT-log.txt"; : > "$LOG"
say() { echo "$*" | tee -a "$LOG"; }
fail=0
UDID="$(xcrun simctl list devices available -j | python3 -c 'import json,re,sys; d=json.load(sys.stdin)["devices"]; c=[x for k,v in d.items() if "iOS" in k for x in v if re.search("iPhone.*Pro", x["name"])]; print(c[-1]["udid"])')"
xcrun simctl boot "$UDID" || true
xcrun simctl bootstatus "$UDID" -b >/dev/null
xcrun simctl install "$UDID" "$APP"
DATA="$(xcrun simctl get_app_container "$UDID" $B data)"
CRASH="$DATA/Library/Application Support/StreamDock/crash-last.txt"
say "Simulator: $(xcrun simctl list devices | grep "$UDID" | sed 's/^ *//') · $(sw_vers -productName) $(sw_vers -productVersion)"

pid() { pgrep -f "StreamDock.app/StreamDock" | head -1; }
mem() {
  local p; p="$(pid)"; [ -n "$p" ] || { echo "läuft nicht"; return; }
  local fp rss
  fp="$(footprint -p "$p" 2>/dev/null | awk '/phys_footprint:/ {print $2, $3; exit}')"
  [ -n "$fp" ] || fp="$(footprint "$p" 2>/dev/null | grep -m1 -iE 'footprint' | sed 's/^ *//')"
  rss="$(ps -o rss= -p "$p" | awk '{printf "%.0f MB", $1/1024}')"
  echo "footprint ${fp:-?} · RSS $rss"
}
launch() { xcrun simctl launch --terminate-running-process "$UDID" $B "$@" >/dev/null; }
phase() {  # Name, Sekunden
  local name="$1" secs="$2" peak=0 t=0
  while [ $t -lt "$secs" ]; do
    sleep 15; t=$((t + 15))
    local m; m="$(mem)"; say "[$name] ${t}s: $m"
    local r; r="$(ps -o rss= -p "$(pid)" 2>/dev/null | tr -d ' ')"; [ -n "$r" ] && [ "$r" -gt "$peak" ] && peak=$r
    if [ -z "$(pid)" ]; then say "[$name] App BEENDET nach ${t}s"; fail=1; break; fi
  done
  say "[$name] höchster RSS: $((peak / 1024)) MB"
  xcrun simctl io "$UDID" screenshot "$OUT-$name.png" >/dev/null 2>&1
  if [ -f "$CRASH" ]; then say "[$name] Absturzbericht:"; cat "$CRASH" >> "$LOG"; fail=1; fi
}

say "== 1. Anbieter eintragen und laden"
launch -sdXtream "http://127.0.0.1:8080|test|test"
phase laden 300
say "== 2. Neustart (Zwischenspeicher)"
launch
phase neustart 120
say "== 3. Sender aktualisieren"
launch -sdRefresh YES
phase aktualisieren 300
xcrun simctl spawn "$UDID" log show --last 15m --predicate 'process == "StreamDock"' --style compact 2>/dev/null \
  | grep -iE "memory|jetsam|terminat|crash|error" | tail -n 60 > "$OUT-systemlog.txt" || true
say "ERGEBNIS: $([ $fail = 0 ] && echo ok || echo FEHLER)"
exit $fail
