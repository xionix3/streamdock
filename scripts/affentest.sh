#!/usr/bin/env bash
# Zufällige Bedienung der Android-App am Emulator („Monkey“) mit nachgemachtem Anbieter (wie scripts/tv-uitest.sh):
# findet Abstürze, Hänger und Fenster, die nach dem Schließen im Speicher bleiben.
#   scripts/affentest.sh out/handy     → out/handy-log.txt, out/handy-affe-<n>.txt, bei Fehlern Bild und Systemprotokoll
set -u
OUT="$1"
P=at.streamdock.app
mkdir -p "$(dirname "$OUT")"; LOG="$OUT-log.txt"; : > "$LOG"
fehler=0
say() { echo "$*" | tee -a "$LOG"; }
bad() { say "FEHLER $*"; fehler=1; }
start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null 2>&1; }
# Hänger: Was tat der Hauptthread gerade? Die Datei dazu darf nur root lesen (am Emulator möglich)
spur() {
  adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
  local f; f="$(adb shell "ls -t /data/anr/ 2>/dev/null | head -1" | tr -d '\r')"
  [ -n "$f" ] || { say "       keine Spur zum Hänger gefunden"; return; }
  adb exec-out cat "/data/anr/$f" > "$OUT-spur-$1.txt"
  awk '/^"main"/{p=1} p&&/^$/{exit} p' "$OUT-spur-$1.txt" | head -45 | tee -a "$LOG"
}
# Stand der Hauptthread der App dabei im Leerlauf, hing nicht sie, sondern der Fensterwechsel im Emulator
ruhig() { awk '/^"main"/{p=1} p&&/^$/{exit} p' "$OUT-spur-$1.txt" 2>/dev/null | grep -m1 "#00" | grep -q "epoll_pwait"; }
TV=0; adb shell pm list features 2>/dev/null | grep -q leanback && TV=1
for i in 1 2 3; do inst="$(adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk 2>&1 | tail -3 | tr '\n' ' ')"; case "$inst" in *Success*) break ;; esac; sleep 20; done
case "$inst" in *Success*) ;; *) bad "Installation: $inst"; exit 1 ;; esac
say "Gerät: $(adb shell getprop ro.product.model | tr -d '\r') · Android $(adb shell getprop ro.build.version.release | tr -d '\r') · TV $TV"
# Nichts, was den Emulator selbst lahmlegt: keine Systemtasten; am Fernseher keine Berührungen, dafür Pfeiltasten, OK und Zurück
if [ $TV = 1 ]; then ART="--pct-touch 0 --pct-motion 0 --pct-trackball 0 --pct-nav 62 --pct-majornav 33 --pct-syskeys 0 --pct-appswitch 1 --pct-anyevent 4"
else ART="--pct-touch 50 --pct-motion 20 --pct-trackball 0 --pct-nav 8 --pct-majornav 17 --pct-syskeys 0 --pct-appswitch 1 --pct-anyevent 4"; fi
adb logcat -c
sleep 60                                               # frisch gestartet ist der Emulator minutenlang selbst ausgelastet
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -le 24 ]; then       # Let’s Encrypt kennt die App dort nur durch OldAndroidTls:
  start --es sd_xtream "'https://valid.x1.test-certs.letsencrypt.org|a|b'"; sleep 25  # auf dem Bild darf nicht „Sichere Verbindung … nicht möglich“ stehen
  adb exec-out screencap -p > "$OUT-letsencrypt.png"; adb shell pm clear $P >/dev/null; sleep 3
fi
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"; sleep 45
for n in 1 2 3 4 5 6; do
  # Der Affe löscht auch einmal den Anbieter oder setzt alles zurück: jedes Mal neu eintragen, in einem anderen Bereich beginnen
  bereich="$(echo LIVE FAVORITES MOVIES SERIES GUIDE SETTINGS | cut -d' ' -f$n)"
  # (gerade Runden: der Anbieter, der zufällig Unsinn schickt – fake-xtream.py mit UNSINN)
  port=$((8080 + (n + 1) % 2)); start --es sd_xtream "'http://10.0.2.2:$port|test|test'"; sleep 12
  start --es sd_screen "$bereich"; sleep 4
  for versuch in 1 2 3; do
    timeout 420 adb shell monkey -p $P -s $((n * 7919 + versuch - 1)) --throttle 110 $ART -v 2200 > "$OUT-affe-$n.txt" 2>&1
    # Android 5.0 stürzt manchmal selbst ab, wenn ein Decoder mitten im kaputten Stream aufgibt (libmedia_jni; mit 5.1 behoben): weiter
    grep -q "JMediaCodec::createByteBufferFromABuffer" "$OUT-affe-$n.txt" || break
    say "HINWEIS $n: Systemfehler von Android 5.0 im Decoder nach $(grep -o "Events injected: [0-9]*" "$OUT-affe-$n.txt" | grep -o "[0-9]*$") Eingaben, neuer Versuch"
  done
  fremd="$(grep "^// CRASH" "$OUT-affe-$n.txt" | grep -v "CRASH: $P " | head -1)"       # z. B. die Tastatur von Google – nicht die App
  [ -z "$fremd" ] || say "HINWEIS $n: Etwas anderes ist abgestürzt ($fremd)"
  c="$(grep -c "^// CRASH: $P " "$OUT-affe-$n.txt")"; a="$(grep -c "NOT RESPONDING" "$OUT-affe-$n.txt")"
  e="$(grep -o "Events injected: [0-9]*" "$OUT-affe-$n.txt" | grep -o "[0-9]*$")"
  bereich="$bereich$([ $port = 8081 ] && echo ", Unsinn")"
  if [ "$c" != 0 ]; then bad "$n ($bereich): Absturz nach ${e:-?} Eingaben"; grep -A14 "^// CRASH" "$OUT-affe-$n.txt" | tee -a "$LOG"; adb exec-out screencap -p > "$OUT-absturz-$n.png"
  elif [ "$a" != 0 ]; then
    adb exec-out screencap -p > "$OUT-haengt-$n.png"; grep -m3 -A6 "NOT RESPONDING" "$OUT-affe-$n.txt" | tee -a "$LOG"; spur "$n"
    if grep "NOT RESPONDING" "$OUT-affe-$n.txt" | grep -q "$P" && ! ruhig "$n"; then bad "$n ($bereich): reagiert nicht mehr nach ${e:-?} Eingaben"
    else say "HINWEIS $n ($bereich): Der überlastete Emulator kam nicht nach (nach ${e:-?} Eingaben) – die App selbst wartete nur auf Arbeit"; fi
  else say "OK     $n ($bereich): ${e:-?} Eingaben ohne Absturz"; fi
  # Danach: Player zu, zurück zur Startseite – dann darf nur noch ein Fenster im Speicher sein
  adb shell input keyevent KEYCODE_BACK; sleep 1; start; sleep 3
  for i in 1 2 3; do adb shell "run-as $P kill -USR1 \$(pidof $P)" >/dev/null 2>&1; sleep 2; done        # ART räumt den Speicher auf
  m="$(adb shell dumpsys meminfo $P | tr -d '\r')"
  say "       Fenster: $(echo "$m" | grep -oE "Activities: +[0-9]+" | grep -oE "[0-9]+$") · Ansichten: $(echo "$m" | grep -oE "Views: +[0-9]+" | head -1 | grep -oE "[0-9]+$") · Speicher: $(echo "$m" | grep -m1 -oE "TOTAL PSS: +[0-9]+|TOTAL +[0-9]+" | grep -oE "[0-9]+$") kB"
  rm -f "$OUT-affe-$n.txt.tmp"; tail -n 40 "$OUT-affe-$n.txt" > "$OUT-affe-$n.txt.tmp"; [ "$c$a" = 00 ] && mv "$OUT-affe-$n.txt.tmp" "$OUT-affe-$n.txt" || rm -f "$OUT-affe-$n.txt.tmp"
done
adb logcat -d -b crash > "$OUT-abstuerze.txt" 2>/dev/null; [ -s "$OUT-abstuerze.txt" ] || rm -f "$OUT-abstuerze.txt"
adb shell "run-as $P sh -c 'cat files/crash-last.txt'" > "$OUT-fehlerbericht.txt" 2>/dev/null; grep -q "Zeit:" "$OUT-fehlerbericht.txt" 2>/dev/null && bad "Fehlerbericht der App liegt da (siehe Datei)" || rm -f "$OUT-fehlerbericht.txt"
[ $fehler = 0 ] && say "== Ergebnis: OK" || say "== Ergebnis: FEHLER"
exit $fehler
