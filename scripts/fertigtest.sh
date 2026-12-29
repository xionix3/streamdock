#!/usr/bin/env bash
# Die fertige App, wie sie in die Stores geht (verkleinert mit R8), am Emulator: starten, Demo öffnen, Sender abspielen, alle Bereiche,
# dazu zufällige Bedienung. Fehlt nach dem Verkleinern eine Klasse, stürzt nur diese Fassung ab – die Testfassung nie.
#   scripts/fertigtest.sh out/handy     → out/handy-log.txt, out/handy-*.png
set -u
OUT="$1"
P=at.streamdock.app
mkdir -p "$(dirname "$OUT")"; LOG="$OUT-log.txt"; : > "$LOG"
fehler=0; nr=0
say() { echo "$*" | tee -a "$LOG"; }
bad() { say "FEHLER $*"; fehler=1; }
foto() { nr=$((nr + 1)); adb exec-out screencap -p > "$OUT-$(printf %02d $nr)-$1.png"; }
tree() { adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null | python3 scripts/ui_tree.py "$@"; }
tippe() { local l t r b; read -r l t r b <<< "$(tree bounds "$1")"; [ -n "${b:-}" ] || return 1; adb shell input tap $(((l + r) / 2)) $(((t + b) / 2)); sleep "${2:-2}"; }
stuerzt() { adb logcat -d -b crash 2>/dev/null | grep -A20 -E "Process: $P|>>> $P" | head -30; }
pruefe() { local c; c="$(stuerzt)"; if [ -n "$c" ]; then bad "$1: Absturz"; echo "$c" | tee -a "$LOG"; foto absturz; adb logcat -b crash -c; return 1; else say "OK     $1"; fi; }

# Hänger: Wartete der Hauptthread der App dabei nur auf Arbeit, kam der überlastete Emulator mit dem Fensterwechsel nicht nach
spur() {
  adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
  local f; f="$(adb shell "ls -t /data/anr/ 2>/dev/null | head -1" | tr -d '\r')"
  [ -n "$f" ] || { say "       keine Spur zum Hänger gefunden"; return; }
  adb exec-out cat "/data/anr/$f" > "$OUT-spur-$1.txt"
  awk '/^"main"/{p=1} p&&/^$/{exit} p' "$OUT-spur-$1.txt" | head -45 | tee -a "$LOG"
}
ruhig() { awk '/^"main"/{p=1} p&&/^$/{exit} p' "$OUT-spur-$1.txt" 2>/dev/null | grep -m1 "#00" | grep -q "epoll_pwait"; }

for i in 1 2 3; do inst="$(adb install -r app/build/outputs/apk/direct/release/app-direct-release.apk 2>&1 | tail -3 | tr '\n' ' ')"; case "$inst" in *Success*) break ;; esac; sleep 20; done
case "$inst" in *Success*) ;; *) bad "Installation: $inst"; exit 1 ;; esac
say "Gerät: $(adb shell getprop ro.product.model | tr -d '\r') · Android $(adb shell getprop ro.build.version.release | tr -d '\r') · $(du -k app/build/outputs/apk/direct/release/app-direct-release.apk | cut -f1) kB"
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell settings put global hide_error_dialogs 1         # „Pixel Launcher reagiert nicht“ läge sonst über allem
adb logcat -b crash -c; sleep 40
adb shell am start -n $P/.MainActivity >/dev/null 2>&1; sleep 15; foto start; pruefe "startet"
TV=0; adb shell pm list features 2>/dev/null | grep -q leanback && TV=1
BLIND=0
if ! tree has "StreamDock"; then                       # Android 5 gibt die Oberfläche nicht her: mit Tasten zum vierten Knopf
  BLIND=1; say "       (Oberfläche nicht auslesbar – weiter mit Tasten)"
  for i in $(seq $((4 - TV))); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 1; done
  adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 14
else tippe "Demo|ausprobieren" 12 || bad "kein Knopf für die Demo"; fi
foto demo; pruefe "Demo"
[ $BLIND = 1 ] || for b in "Live-TV" "^Programm$|TV-Programm" "^Suche$" "Einstellungen|^Mehr$" "Favoriten"; do tippe "$b" 4 || say "       nicht gefunden: $b"; foto "$(echo "$b" | tr -cd 'A-Za-z')"; done
pruefe "alle Bereiche"
if [ $BLIND = 0 ]; then
  tippe "Live-TV" 4; tippe "^Demo|^Test|Big Buck|Sender" 12; foto player; pruefe "Sender abspielen"
  adb shell input keyevent KEYCODE_BACK; sleep 3; adb shell input keyevent KEYCODE_BACK; sleep 2
fi
if [ $BLIND = 1 ] && [ $TV = 1 ]; then                 # Seitenleiste mit den Pfeiltasten, dann der erste Sender bei Live-TV
  for i in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DPAD_LEFT KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; sleep 4; foto "bereich-$i"; done
  adb shell input keyevent KEYCODE_DPAD_LEFT KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_CENTER; sleep 4
  adb shell input keyevent KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER; sleep 15; foto player-tasten; pruefe "mit Tasten durch alle Bereiche"
  adb shell input keyevent KEYCODE_BACK; sleep 3; adb shell input keyevent KEYCODE_BACK; sleep 2
fi
if [ $TV = 1 ]; then ART="--pct-touch 0 --pct-motion 0 --pct-trackball 0 --pct-nav 62 --pct-majornav 33 --pct-syskeys 0 --pct-appswitch 1 --pct-anyevent 4"
else ART="--pct-touch 50 --pct-motion 20 --pct-trackball 0 --pct-nav 8 --pct-majornav 17 --pct-syskeys 0 --pct-appswitch 1 --pct-anyevent 4"; fi
for n in 1 2 3; do
  adb shell am start -n $P/.MainActivity >/dev/null 2>&1; sleep 4; tippe "Demo|ausprobieren" 8
  timeout 420 adb shell monkey -p $P -s $((n * 104729)) --throttle 110 $ART -v 2000 > "$OUT-affe-$n.txt" 2>&1
  # Startbildschirm oder Systemleiste des überlasteten Emulators bleiben manchmal hängen – das zählt nicht als Fehler der App
  fremd="$(grep -m1 "^// CRASH\|NOT RESPONDING" "$OUT-affe-$n.txt" | grep -v ": $P ")"
  if [ -n "$fremd" ]; then say "HINWEIS zufällige Bedienung $n: Emulator überlastet ($fremd)"; pruefe "zufällige Bedienung $n (abgekürzt)"
  elif grep -q "NOT RESPONDING" "$OUT-affe-$n.txt" && ! grep -q "^// CRASH" "$OUT-affe-$n.txt" && spur "$n" && ruhig "$n"; then
    say "HINWEIS zufällige Bedienung $n: Der überlastete Emulator kam nicht nach – die App selbst wartete nur auf Arbeit"; pruefe "zufällige Bedienung $n (abgekürzt)"
  elif grep -q "^// CRASH\|NOT RESPONDING" "$OUT-affe-$n.txt"; then bad "zufällige Bedienung $n"; grep -m2 -A14 "^// CRASH\|NOT RESPONDING" "$OUT-affe-$n.txt" | tee -a "$LOG"; else pruefe "zufällige Bedienung $n" && rm -f "$OUT-affe-$n.txt"; fi
done
[ $fehler = 0 ] && say "== Ergebnis: OK" || say "== Ergebnis: FEHLER"
exit $fehler
