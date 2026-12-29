#!/usr/bin/env bash
# Android räumt auf: Das System beendet die App im Hintergrund oder baut ihre Fenster ab und später wieder auf. Auf TV-Sticks mit
# wenig Speicher passiert das täglich, am Entwicklergerät nie. Anbieter und Testbild wie bei scripts/tv-uitest.sh.
#   1. Jeder Bereich: Home, Prozess beendet, wieder geöffnet → derselbe Bereich samt Kategorie und Inhalt
#   2. Player: Prozess beendet, Player wieder geholt → die App ist zu sehen, kein schwarzes Fenster
#   3. Aus einer Erinnerung (bzw. mit dem QR-Link) geöffnet, beendet, wieder geöffnet → startet den Sender nicht noch einmal
#   4. Schriftgröße, Auflösung, Nachtmodus geändert, während ein Sender läuft → läuft ohne neue Verbindung weiter
#   5. Gerät neu gestartet → vorgemerkte Sendungen sind wieder geplant
#   6. „Aktivitäten nicht aufbewahren“: Im Vollbild zu Favoriten hinzugefügt → gespeichert; alle Bereiche bedienbar
#   scripts/neustarttest.sh out/handy     → out/handy-log.txt, out/handy-*.png; Exit-Code 1 bei Fehlern
set -u
OUT="$1"
P=at.streamdock.app
mkdir -p "$(dirname "$OUT")"; LOG="$OUT-log.txt"; : > "$LOG"
fail=0; nr=0
say() { echo "$*" | tee -a "$LOG"; }
ok() { say "OK     $1"; }
foto() { nr=$((nr + 1)); adb exec-out screencap -p > "$OUT-$(printf %02d $nr)-$1.png"; }
bad() { say "FEHLER $1"; foto fehler; fail=1; }
start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null 2>&1; }
TV=0; adb shell pm list features 2>/dev/null | grep -q leanback && TV=1
KACHEL=android.intent.category.LAUNCHER; [ $TV = 1 ] && KACHEL=android.intent.category.LEANBACK_LAUNCHER
kachel() { adb shell am start -a android.intent.action.MAIN -c $KACHEL -f 0x10200000 -n $P/.MainActivity >/dev/null 2>&1; }      # wie vom Startbildschirm
ui() { adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null; }
tree() { ui | python3 scripts/ui_tree.py "$@"; }
tippe() { local l t r b; read -r l t r b <<< "$(tree "${3:-bounds}" "$1")"; [ -n "${b:-}" ] || { say "   nicht gefunden: $1"; return 1; }; adb shell input tap $(((l + r) / 2)) $(((t + b) / 2)); sleep "${2:-2}"; }
wartet() { local i; for i in $(seq 1 "${2:-15}"); do tree has "$1" && return 0; sleep 1; done; return 1; }                       # bis ein Text da ist
# Vorne ist, was Android zuletzt gestartet hat – der „Fokus“ hängt am überlasteten Emulator mitunter noch minutenlang am Startbildschirm
fenster() { adb shell dumpsys activity activities 2>/dev/null | grep -m1 -E "topResumedActivity|mResumedActivity" | grep -oE "/[A-Za-z0-9_.]+" | head -1 | grep -oE "[A-Za-z0-9_]+$"; }
player() { local i; for i in $(seq 1 "${1:-20}"); do [ "$(fenster)" = PlayerActivity ] && return 0; sleep 1; done; return 1; }
streams() { grep -c "^STREAM " fake-xtream.log; }
hoch() { [ $TV = 1 ] && return; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0; sleep 2; }
stuerzt() {
  local c; c="$(adb logcat -d -b crash 2>/dev/null | grep -A20 -E "Process: $P|>>> $P" | head -30)"
  [ -n "$c" ] || return 1
  bad "$1: Absturz"; echo "$c" | tee -a "$LOG"; adb logcat -b crash -c; return 0
}
beenden() {                                            # wie das System bei knappem Speicher: Prozess weg, Fenster gemerkt
  adb shell input keyevent KEYCODE_HOME; sleep 4
  local pid; pid="$(adb shell pidof $P | tr -d '\r')"
  adb shell am kill $P; sleep 2
  [ -z "$(adb shell pidof $P | tr -d '\r')" ] || { adb shell "run-as $P kill -9 $pid" 2>/dev/null; sleep 2; }
  [ "$(adb shell pidof $P | tr -d '\r')" != "$pid" ] || say "   (Prozess ließ sich nicht beenden)"
}
prefs() { adb shell "run-as $P sh -c 'mkdir -p shared_prefs && cat > shared_prefs/$1.xml'"; }

adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk >/dev/null && say "Gerät: $(adb shell getprop ro.product.model | tr -d '\r') · Android $(adb shell getprop ro.build.version.release | tr -d '\r') · TV $TV"
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell settings put global hide_error_dialogs 1         # „Pixel Launcher reagiert nicht“ läge sonst über allem
adb logcat -b crash -c; sleep 30
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"; sleep 45
start --es sd_screen LIVE; wartet "^[A-Z][A-Z]: " 60 || bad "Senderliste nicht geladen"

say "== 1. Prozess beendet, wieder geöffnet"
bereich() {                                            # $1 = Bereich, $2 = Text, der danach da sein muss, $3 = vorher antippen
  start --es sd_screen "$1" ${4:-}; sleep 5; [ -n "${3:-}" ] && tippe "$3" 4
  local vor nach; vor="$(tree selected | sort | tr '\n' ' ')"
  beenden; kachel; sleep 6; wartet "$2" 30 || { bad "$1: Inhalt fehlt nach dem Wiederaufbau"; return; }
  nach="$(tree selected | sort | tr '\n' ' ')"; foto "$1"
  stuerzt "$1" && return
  [ "$vor" = "$nach" ] && ok "$1 wieder da ($nach)" || bad "$1: vorher „$vor“, nachher „$nach“"
}
if [ $TV = 1 ]; then KAT="^AT\\| "; else KAT=""; fi
bereich LIVE "^[A-Z][A-Z]: " "$KAT"
bereich GUIDE "TV-Programm|Programm"
bereich MOVIES "^[A-Z][A-Z] - "
bereich SERIES "^[A-Z][A-Z] - "
bereich SEARCH "Moon|moon" "" "--es sd_query Moon"
bereich SETTINGS "Testanbieter"
bereich FAVORITES "Favoriten"

say "== 2. Player: Prozess beendet"
adb shell am force-stop $P
[ $TV = 1 ] || prefs player <<< "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><boolean name=\"pip\" value=\"false\" /><boolean name=\"background\" value=\"false\" /></map>"
start --es sd_screen LIVE; wartet "^[A-Z][A-Z]: " 40; tippe "^[A-Z][A-Z]: " 6
if player; then
  beenden; kachel; sleep 8; hoch
  if wartet "Live-TV|^Live$" 30; then ok "App wieder da ($(fenster))"; else bad "nach dem Beenden im Player fehlt die App ($(fenster))"; fi
  stuerzt "Player beendet"
  # Player selbst wieder geholt (aus „Letzte Apps“) – geht über adb nur mit Root-Rechten
  if adb root 2>/dev/null | grep -qE "restarting|already"; then
    adb wait-for-device; sleep 3
    start --es sd_screen LIVE; wartet "^[A-Z][A-Z]: " 40; tippe "^[A-Z][A-Z]: " 6; player && { beenden; adb shell am start -n $P/.player.PlayerActivity >/dev/null 2>&1; sleep 10; hoch; }
    [ "$(fenster)" = MainActivity ] && ok "Player aus „Letzte Apps“: App ist zu sehen" || bad "Player aus „Letzte Apps“: $(fenster)"
    foto player-zurueck; stuerzt "Player aus Letzte Apps"
  else say "   (kein Root, Player aus „Letzte Apps“ nicht prüfbar)"; fi
else bad "Player geht nicht auf ($(fenster))"; stuerzt "Player öffnen"; fi

say "== 3. Alte Absichten"
adb shell am force-stop $P; sleep 1
start --es play_source testanbieter --es play_stream 100003
if player 45; then
  sleep 6; vor="$(streams)"; beenden; kachel; sleep 25              # erst zählen, wenn die Verbindung steht
  [ "$(fenster)" = MainActivity ] && [ "$(streams)" = "$vor" ] && ok "Erinnerung: Sender startet nicht noch einmal" || bad "Erinnerung startet noch einmal ($(fenster), Verbindungen $vor → $(streams))"
  adb shell am force-stop $P; sleep 1; vor="$(streams)"
  adb shell am start -f 0x10100000 -n $P/.MainActivity --es play_source testanbieter --es play_stream 100003 >/dev/null 2>&1; sleep 30
  [ "$(fenster)" = MainActivity ] && [ "$(streams)" = "$vor" ] && ok "Erinnerung aus „Letzte Apps“: startet nicht noch einmal" || bad "Erinnerung aus „Letzte Apps“ startet noch einmal ($(fenster))"
else bad "Erinnerung öffnet den Sender nicht ($(fenster))"; stuerzt "Erinnerung"; fi
hoch; adb shell am force-stop $P; sleep 1
LINK="Neues Gerät|Gerät hinzufügen|Gerät anmelden"
adb shell am start -a android.intent.action.VIEW -d "'streamdock://pair?u=http%3A%2F%2F10.0.2.2%3A9%2Fp%3Fk%3Dabc'" $P >/dev/null 2>&1; sleep 12; foto link
if tree has "$LINK"; then
  beenden; kachel; sleep 12; tree has "$LINK" && bad "QR-Link: Frage erscheint nach dem Wiederaufbau noch einmal" || ok "QR-Link: Frage nur einmal"
else say "   (Frage zum QR-Link nicht erkannt, siehe Bild)"; fi
stuerzt "alte Absichten"

say "== 4. Umbau des Fensters, während ein Sender läuft"
adb shell am force-stop $P; start --es sd_screen LIVE; wartet "^[A-Z][A-Z]: " 40; tippe "^[A-Z][A-Z]: " 8
if player; then
  dichte="$(adb shell wm density | grep -oE '[0-9]+' | tail -1)"
  umbau() {                                            # $1 = Name, Rest = Befehl
    local name="$1" vor m i; shift; vor="$(streams)"; adb shell "$@" >/dev/null 2>&1; sleep 7
    for i in 1 2 3 4 5; do                              # der Emulator ist nach so einem Umbau mitunter sekundenlang ausgelastet
      adb exec-out screencap -p > "$OUT-a.png"; sleep 2; adb exec-out screencap -p > "$OUT-b.png"
      m="$(python3 scripts/picture_check.py --moved "$OUT-a.png" "$OUT-b.png")" && break
      m="steht: $m"; sleep 2
    done
    if [ "$(fenster)" != PlayerActivity ] || [ "$(streams)" != "$vor" ] || [ "${m#steht}" != "$m" ]; then bad "$name: Fenster $(fenster), Verbindungen $vor → $(streams), Bild $m"; else ok "$name: läuft weiter ($m)"; fi
    rm -f "$OUT-a.png" "$OUT-b.png"
  }
  umbau "größere Schrift" "settings put system font_scale 1.15"
  umbau "andere Auflösung" "wm density $((dichte * 9 / 10))"
  umbau "Nachtmodus" "cmd uimode night yes"
  umbau "Nachtmodus aus" "cmd uimode night no"
  adb shell settings put system font_scale 1.0; adb shell wm density reset; sleep 5
  stuerzt "Umbau"
  adb shell input keyevent KEYCODE_BACK; sleep 4; adb shell settings put system font_scale 1.15; sleep 6; hoch
  tree has "OK: groß|Tippen: groß" && ok "kleines Bild übersteht den Umbau" || bad "kleines Bild nach dem Umbau weg"
  adb shell settings put system font_scale 1.0; sleep 4; stuerzt "Umbau mit kleinem Bild"
else bad "Player geht nicht auf ($(fenster))"; stuerzt "Player öffnen"; fi

say "== 5. Gerät neu gestartet"
adb shell am force-stop $P; T="$(adb shell date +%s | tr -d '\r')"
printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"list\">[{&quot;id&quot;:&quot;t1&quot;,&quot;title&quot;:&quot;Test&quot;,&quot;channel&quot;:&quot;Sender&quot;,&quot;source&quot;:&quot;testanbieter&quot;,&quot;streamId&quot;:&quot;100003&quot;,&quot;start&quot;:$((T + 7200)),&quot;end&quot;:$((T + 9000)),&quot;switch&quot;:false}]</string></map>" | prefs reminders
start; sleep 10; adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell settings put global always_finish_activities 1
adb reboot; sleep 10; adb wait-for-device
for i in $(seq 1 90); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
sleep 50; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard 2>/dev/null; adb shell settings put global window_animation_scale 0
adb shell dumpsys alarm 2>/dev/null | grep -q "$P.REMINDER" && ok "Erinnerung wieder geplant" || bad "Erinnerung nach dem Neustart nicht geplant"
adb logcat -b crash -c

say "== 6. Aktivitäten nicht aufbewahren ($(adb shell settings get global always_finish_activities | tr -d '\r'))"
start --es sd_screen LIVE; wartet "^[A-Z][A-Z]: " 90 || bad "Senderliste nicht geladen"
tippe "^[A-Z][A-Z]: " 8
if player; then
  say "   Fenster der App: $(adb shell dumpsys activity activities 2>/dev/null | grep -oE "Hist +#[0-9]+: ActivityRecord\{[^}]*$P/[^ ]+" | grep -oE "[A-Za-z]+Activity" | tr '\n' ' ')"
  adb shell input keyevent KEYCODE_MENU; sleep 3; foto favoriten-frage
  # Taste für Taste: „input text“ verdoppelt oder verschluckt am Emulator Buchstaben („Aabbau“, „Abubau“)
  tippe "Neue Gruppe" 3 && { for k in A B B A U; do adb shell input keyevent KEYCODE_$k; sleep 0.7; done; foto neue-gruppe; adb shell input keyevent KEYCODE_ENTER; }       # „Fertig“ auf der Tastatur
  foto favorit-dazu; sleep 4
  # Ein überlasteter Emulator verschluckt Buchstaben („babu“): Es zählt, dass eine neue Gruppe da ist
  neu="$(adb shell "run-as $P cat files/favorites.json" | python3 -c 'import json,sys; print(next((g for g in json.load(sys.stdin)["groups"] if g != "Favoriten"), ""))' 2>/dev/null)"
  [ -n "$neu" ] && ok "Favorit aus dem Vollbild gespeichert (Gruppe „$neu“)" || bad "Favorit aus dem Vollbild ist nicht gespeichert"
  adb shell input keyevent KEYCODE_BACK; sleep 8; hoch
  start --es sd_screen FAVORITES; wartet "^${neu:-Abbau}" 40 && ok "Gruppe in der App zu sehen" || bad "Gruppe fehlt in der App"
else bad "Player geht nicht auf ($(fenster))"; stuerzt "Player öffnen"; fi
stuerzt "Favoriten im Vollbild"
for b in LIVE MOVIES SERIES GUIDE SEARCH SETTINGS; do
  start --es sd_screen $b; sleep 5; adb shell input keyevent KEYCODE_HOME; sleep 3; kachel; sleep 6
  stuerzt "$b ohne Aufbewahren" || { [ "$(fenster)" = MainActivity ] && ok "$b kommt wieder" || bad "$b: $(fenster)"; }
done
adb shell settings put global always_finish_activities 0
[ $fail = 0 ] && say "== Ergebnis: OK" || say "== Ergebnis: FEHLER"
exit $fail
