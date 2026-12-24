#!/usr/bin/env bash
# Bedienungstest am Emulator (Fernseher bzw. Handy) mit nachgemachtem Anbieter samt Testbild
# (scripts/fake-xtream.py mit STREAM_FILE auf Port 8080):
#   1. Filme öffnen – Namen mit arabischen und breiten Ziffern („Comparison method violates …“ darf nicht kommen)
#   2. Live-Liste: ganz oben ▲ → letzter Eintrag, dann ▼ → wieder erster
#   3. Sender abspielen, Zurück → kleines Bild mit Ton, anderer Sender → groß, Zurück → klein,
#      Favoriten + Zurück → beendet (kein Ton mehr), App läuft weiter
#   scripts/tv-uitest.sh out/ui-tv
# Ergebnis: out/…-*.png, out/…-log.txt; Exit-Code 1, wenn ein Schritt nicht passt oder die App abstürzt.
set -u
OUT="$1"
P=at.streamdock.app
APK=app/build/outputs/apk/direct/debug/app-direct-debug.apk
mkdir -p "$(dirname "$OUT")"
LOG="$OUT-log.txt"
: > "$LOG"
say() { echo "$*" | tee -a "$LOG"; }
fail=0
ok() { say "OK     $1"; }
bad() { say "FEHLER $1"; fail=1; }

say "Gerät: $(adb shell getprop ro.product.model) · Android $(adb shell getprop ro.build.version.release)"
adb install -r "$APK" >/dev/null && say "installiert"
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null || true
UID_APP="$(adb shell dumpsys package $P | grep -m1 -o 'userId=[0-9]*' | cut -d= -f2)"
adb logcat -c

start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null; }
shot() { adb exec-out screencap -p > "$OUT-$1.png"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 1.5; done; }
ui() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null; }
# Texte des fokussierten Eintrags und seiner Unterelemente (aus dem Oberflächenbaum)
focus() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb shell cat /sdcard/ui.xml 2>/dev/null | python3 -c '
import sys, xml.etree.ElementTree as E
try:
    r = E.fromstring(sys.stdin.read())
except Exception:
    sys.exit()
for n in r.iter("node"):
    if n.get("focused") == "true":
        t = [m.get("text") or m.get("content-desc") for m in n.iter("node")]
        print("|".join(x for x in t if x)[:140])
        break
'
}
ime() { adb shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; }
TV=0; adb shell pm list features 2>/dev/null | grep -q leanback && TV=1
# In die Senderliste: am TV nach rechts, am Handy nach unten; Tastatur des Suchfelds wieder zu
enter_list() {
  local f i
  for i in $(seq 1 10); do
    f="$(focus)"; say "  Fokus: $f"
    if ime; then key KEYCODE_BACK; key KEYCODE_DPAD_DOWN; continue; fi
    case "$f" in
      *": "*) return 0 ;;                       # Sendername „AT: …“
      *suchen*) key KEYCODE_DPAD_DOWN ;;
      *) if [ $TV = 1 ]; then key KEYCODE_DPAD_RIGHT; else key KEYCODE_DPAD_DOWN; fi ;;
    esac
  done
  return 1
}
top() { adb shell dumpsys activity activities 2>/dev/null | grep -m1 -E "mResumedActivity|topResumedActivity" | grep -o "\.[A-Za-z]*Activity" | head -1; }
# Spielt die App gerade Ton ab? (AudioTrack dieser App im Zustand „started“)
sound() { adb shell dumpsys audio 2>/dev/null | grep -E "u/pid:$UID_APP/" | grep -c "state:started"; }
crashed() {
  local c
  c="$(adb logcat -d -b crash 2>/dev/null | grep -A12 -E "Process: $P" | head -16)"
  c="$c$(adb shell run-as $P cat files/crash-last.txt 2>/dev/null | head -14)"
  [ -n "$c" ] && { say "ABSTURZ/FEHLER:"; echo "$c" | tee -a "$LOG"; adb shell run-as $P rm -f files/crash-last.txt 2>/dev/null; return 0; }
  return 1
}

say "== 1. Start, Anbieter eintragen, laden"
start; sleep 10
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"
sleep "${LOAD_SECS:-90}"; shot 1-geladen
crashed && bad "Absturz beim Laden"

say "== 2. Filme (fremde Ziffern in den Namen)"
start --es sd_screen MOVIES; sleep 8; shot 2-filme
if ui | grep -q "Comparison method"; then bad "Filme: Sortierfehler angezeigt"; else ok "Filme ohne Sortierfehler"; fi
crashed && bad "Absturz/abgefangener Fehler bei Filmen"

say "== 3. Live-Liste rundherum"
start --es sd_screen LIVE; sleep 6
say "Fokus am Anfang: $(focus)"
enter_list && ok "Senderliste erreicht: $(focus)" || bad "Senderliste nicht erreicht"
# Kategorie „Alle“ mit allen Testsendern: ▲ bzw. ▼ immer wieder drücken (frische Tastendrücke, kein Halten).
# Rundherum heißt: der Fokus bleibt nie stehen und dieselben Sender kommen in festem Abstand wieder.
cycles() {   # $1 = Taste, $2 = Name
  local seq=() f i p n found=0 stuck=0
  for i in $(seq 1 16); do key "$1"; f="$(focus)"; seq+=("$f"); say "  $2 $i: $f"; done
  n=${#seq[@]}
  for i in $(seq 1 $((n - 1))); do [ "${seq[$i]}" = "${seq[$((i - 1))]}" ] && stuck=1; [ -z "${seq[$i]}" ] && stuck=1; done
  for p in $(seq 2 $((n - 3))); do
    local same=1
    for i in $(seq 0 $((n - p - 1))); do [ "${seq[$i]}" = "${seq[$((i + p))]}" ] || { same=0; break; }; done
    [ $same = 1 ] && { found=$p; break; }
  done
  say "  → bleibt stehen: $stuck · wiederholt sich alle $found Schritte"
  [ $stuck = 0 ] && [ "$found" -ge 2 ]
}
cycles KEYCODE_DPAD_UP "▲" && ok "Liste rundherum nach oben (oben → unten)" || bad "Liste rundherum nach oben"
shot 3-nach-oben
cycles KEYCODE_DPAD_DOWN "▼" && ok "Liste rundherum nach unten (unten → oben)" || bad "Liste rundherum nach unten"
shot 3-nach-unten
first="$(focus)"

say "== 4. Abspielen und kleines Bild"
key KEYCODE_DPAD_CENTER; sleep 12; shot 4-vollbild
say "vorne: $(top) · Ton: $(sound)"
[ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "Sender läuft im Vollbild mit Ton" || bad "Sender läuft nicht"
key KEYCODE_BACK; sleep 6; shot 5-klein
say "vorne: $(top) · Ton: $(sound)"
if [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -ge 1 ]; then ok "Zurück: Liste vorne, Ton läuft weiter (kleines Bild)"; else bad "kleines Bild mit Ton"; fi
ui | grep -q "OK = groß\|text=\"$(echo "$first" | cut -d'|' -f1 | cut -c1-12)" && say "  kleines Bild sichtbar (Text gefunden)"

say "== 5. Anderen Sender wählen"
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; sleep 12; shot 6-anderer-sender
say "vorne: $(top) · Ton: $(sound)"
[ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "anderer Sender groß mit Ton" || bad "anderer Sender"
key KEYCODE_BACK; sleep 6; shot 7-wieder-klein
[ "$(top)" = ".MainActivity" ] && [ "$(sound)" -ge 1 ] && ok "wieder klein mit Ton" || bad "wieder klein"

say "== 6. Beenden über Zurück auf den Favoriten"
key KEYCODE_BACK; sleep 3          # Live → Favoriten
say "vorne: $(top) · Ton: $(sound)"
key KEYCODE_BACK; sleep 4; shot 8-beendet
say "vorne: $(top) · Ton: $(sound)"
if [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -eq 0 ]; then ok "kleines Bild beendet, App bleibt offen"; else bad "Beenden des kleinen Bilds"; fi

crashed && bad "Absturz/abgefangener Fehler"
adb logcat -d -t 400 2>/dev/null | grep -E "AndroidRuntime|ExoPlayer|StreamDock" | tail -40 > "$OUT-logcat.txt"
say "== Ergebnis: $([ $fail = 0 ] && echo bestanden || echo FEHLER)"
exit $fail
