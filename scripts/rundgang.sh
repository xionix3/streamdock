#!/usr/bin/env bash
# Rundgang durch die ganze Android-App am Emulator: jeden Bereich, jedes Menü und jeden Dialog einmal öffnen und fotografieren
# (nachgemachter Anbieter wie bei scripts/tv-uitest.sh). Prüft nichts außer Abstürzen – die Bilder sind zum Ansehen da.
#   scripts/rundgang.sh out/handy     → out/handy-01-willkommen.png …, out/handy-log.txt
set -u
OUT="$1"
P=at.streamdock.app
mkdir -p "$(dirname "$OUT")"; LOG="$OUT-log.txt"; : > "$LOG"
say() { echo "$*" | tee -a "$LOG"; }
nr=0
foto() {                                               # dazu: Knöpfe, für die eine Sprachausgabe (TalkBack) nichts vorzulesen hätte
  nr=$((nr + 1)); adb exec-out screencap -p > "$OUT-$(printf %02d $nr)-$1.png"
  local st; st="$(tree stumm | tr '\n' ';')"; say "$(printf %02d $nr) $1${st:+   OHNE BESCHREIBUNG: $st}"
}
start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null 2>&1; }
ui() { adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null; }
tree() { ui | python3 scripts/ui_tree.py "$@"; }
tippe() {                                              # $1 = Text (Regex), $2 = Dauer in ms (lang drücken), $3 = last: letzter Treffer
  local l t r b; read -r l t r b <<< "$(tree "${3:-bounds}" "$1")"
  [ -n "${b:-}" ] || { say "   nicht gefunden: $1"; return 1; }
  local x=$(((l + r) / 2)) y=$(((t + b) / 2))
  if [ -n "${2:-}" ]; then adb shell input swipe $x $y $x $y "$2"; else adb shell input tap $x $y; fi
  sleep 2
}
lang() { tippe "$1" 900; }
zurueck() { adb shell input keyevent KEYCODE_BACK; sleep 2; }
runter() { adb shell input swipe $((W / 2)) $((H * 7 / 10)) $((W / 2)) $((H * 3 / 10)) 400; sleep 2; }
hin() { local i; for i in 1 2 3 4 5 6; do tippe "$1" && return; runter; done; return 1; }      # hinunterblättern, bis es zu sehen ist
bereich() { start --es sd_screen "$1"; sleep "${2:-4}"; }
vorne() { adb shell dumpsys activity activities 2>/dev/null | grep -m1 -E "mResumedActivity|topResumedActivity" | grep -c "$P/.MainActivity"; }      # 1 = App, 0 = Player
TV=0; adb shell pm list features 2>/dev/null | grep -q leanback && TV=1
read -r W H <<< "$(adb shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+' | tr x ' ')"
adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk >/dev/null && say "installiert · ${W}x${H} · TV $TV"
adb shell settings put global hide_error_dialogs 1         # „Pixel Launcher reagiert nicht“ läge sonst über allem
adb logcat -c

start; sleep 12; foto willkommen
tippe "Anbieter direkt" && foto anbieter-eintragen; zurueck; zurueck
start; sleep 3; tippe "Mit StreamDock-Konto" && foto konto-anmelden; zurueck; zurueck
start; sleep 3; tippe "Mit Handy anmelden" && { sleep 2; foto handy-anmelden; }; zurueck
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"; sleep 45
adb shell am force-stop $P; T="$(adb shell date +%s | tr -d '\r')"
python3 - "$T" > epg-rundgang.json <<'PY'
import json, sys
t = int(sys.argv[1]); t -= t % 1800
namen = ["Zeit im Bild", "Universum: Die Alpen von oben – Leben zwischen Fels und Eis", "Tatort", "Sport am Sonntag", "Wetter", "Der Bergdoktor", "Kulturmontag"]
items = []
for n in range(10):
    p, a, k = [], t - 3600, n
    while a < t + 20 * 3600:
        d = (15 + 15 * (k % 6)) * 60; p.append([a, a + d, namen[k % 7]]); a += d; k += 1
    if n != 7: items.append({"s": "testanbieter", "i": str(100000 + n), "p": p})
print(json.dumps({"generatedAt": t, "items": items}))
PY
adb shell "run-as $P sh -c 'cat > files/epg.json'" < epg-rundgang.json
start; sleep 14; foto favoriten-leer
bereich LIVE; foto live
[ $TV = 0 ] && tippe "^Kategorie" && { foto kategorie-waehlen; zurueck; }
plakat() { if [ $TV = 0 ]; then tippe "^[A-Z][A-Z] - "; else adb shell input keyevent KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT; sleep 1; tippe "^[A-Z][A-Z] - "; fi; }
lang ": .*(HD|4K|SD)" && foto sender-menue
tippe "Mehrere ausw" && foto auswahl; tippe "^Alle$" "" last && foto auswahl-alle; tippe "^Zu Favoriten$" && foto gruppe-waehlen
tippe "Neue Gruppe" && { foto neue-gruppe; adb shell input text "Testgruppe"; sleep 1; adb shell input keyevent KEYCODE_ENTER; sleep 1; tippe "^OK$|Anlegen|Hinzuf"; sleep 2; foto live-mit-sternen; }
bereich FAVORITES; foto favoriten
lang ": .*(HD|4K|SD)" && foto favorit-menue; tippe "Andere Quelle" && { sleep 2; foto andere-quelle; zurueck; }
bereich FAVORITES 2; lang ": .*(HD|4K|SD)"; tippe "verschieben" && { foto verschieben; zurueck; }
bereich FAVORITES 2; lang "^Testgruppe" && foto gruppen-menue; tippe "samt Favoriten" && { foto gruppe-loeschen; tippe "Abbrechen"; }
bereich FAVORITES 2; lang ": .*(HD|4K|SD)"; tippe "Programm & Er" && { sleep 2; foto sender-programm; tippe "tippen f.r Erinnerung" && foto erinnern-waehlen; zurueck; zurueck; }
bereich GUIDE 6; foto programm; tippe "Universum" && { foto sendung; zurueck; }
bereich GUIDE 4; tippe "^20:15$|^Morgen$" && { sleep 2; foto programm-abend; }; tippe "^Jetzt$"
bereich MOVIES 6; foto filme; plakat; sleep 10; adb shell 'for i in 1 2 3 4 5 6 7 8; do input keyevent KEYCODE_MEDIA_FAST_FORWARD; sleep 0.5; done'; sleep 5; foto film-steuerung
zurueck; [ "$(vorne)" = 1 ] || zurueck; sleep 2; foto filme-angefangen; bereich MOVIES 2; lang "^[A-Z][A-Z] - " && { foto film-menue; tippe "^Infos zum Film"; sleep 4; foto film-infos; zurueck; }
bereich SERIES 6; foto serien; plakat; sleep 5; foto folgen; tippe "Folge 2"; sleep 32; bereich SERIES 3; plakat; sleep 4; foto folgen-gesehen; zurueck
start --es sd_screen SEARCH --es sd_query Moon; sleep 6; foto suche; adb shell input keyevent KEYCODE_BACK; sleep 1; foto suche-ohne-tastatur
bereich SETTINGS; foto einstellungen-1; tippe "^Testanbieter" && { foto anbieter-menue; tippe "Bearbeiten" && { foto anbieter-bearbeiten; zurueck; zurueck; }; }
bereich SETTINGS 3; tippe "^Testanbieter" && tippe "Abo g" && { foto abo-datum; zurueck; zurueck; }
bereich SETTINGS 3; tippe "^Testanbieter" && tippe "schen …" && { foto anbieter-loeschen; tippe "Abbrechen"; }
bereich SETTINGS 3; runter; foto einstellungen-2; tippe "Sprachen bei Live" && { foto sprachen; zurueck; }
runter; foto einstellungen-3; bereich SETTINGS 3; hin "Jugendschutz-PIN" && { foto pin; zurueck; zurueck; }
bereich SETTINGS 2; runter; runter; runter; foto einstellungen-4; tippe "Alle Daten" && { foto alles-loeschen; tippe "Abbrechen"; }
bereich LIVE 3; tippe ": .*(HD|4K|SD)"; sleep 8; adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 1; foto player-info
adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 1; foto player-steuerung; sleep 5; adb shell input keyevent KEYCODE_MENU; sleep 2; foto player-favoriten; zurueck
if [ $TV = 1 ]; then adb shell input keyevent KEYCODE_DPAD_LEFT; else adb shell input tap 500 500; read -r l t r b <<< "$(tree bounds "^Senderliste öffnen$")"; sleep 5; adb shell "input tap 500 500; sleep 0.8; input tap $((( ${l:-0} + ${r:-0} ) / 2)) $((( ${t:-0} + ${b:-0} ) / 2))"; fi
sleep 3; foto player-senderliste; zurueck; adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 1; zurueck; [ "$(vorne)" = 1 ] || zurueck; sleep 4; foto kleines-bild
bereich FAVORITES 3; foto favoriten-kleines-bild
if [ $TV = 0 ]; then
  adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 3
  for s in LIVE FAVORITES GUIDE SETTINGS SEARCH; do bereich $s; foto "quer-$s"; done
  adb shell settings put system user_rotation 0; sleep 3
fi
adb shell settings put system font_scale 1.3; sleep 3
for s in LIVE FAVORITES GUIDE SETTINGS MOVIES; do bereich $s 5; foto "gross-$s"; done
bereich LIVE 3; lang ": .*(HD|4K|SD)" && { foto gross-menue; zurueck; }
adb shell settings put system font_scale 1.0; sleep 2
if [ $TV = 0 ]; then                                    # schmales Handy (320 dp breit) und Tablet (800 × 1280 dp), hochkant und quer
  adb shell wm size 720x1520; adb shell wm density 360; sleep 6
  for s in LIVE FAVORITES GUIDE SETTINGS MOVIES SEARCH; do bereich $s 5; foto "schmal-$s"; done
  bereich LIVE 3; lang ": .*(HD|4K|SD)" && { foto schmal-menue; zurueck; }
  adb shell wm size 1600x2560; adb shell wm density 320; sleep 6
  for s in LIVE FAVORITES GUIDE SETTINGS MOVIES; do bereich $s 5; foto "tablet-$s"; done
  adb shell settings put system user_rotation 1; sleep 4
  for s in LIVE GUIDE MOVIES; do bereich $s 5; foto "tablet-quer-$s"; done
  adb shell settings put system user_rotation 0; adb shell wm size reset; adb shell wm density reset; sleep 4
fi
c="$(adb logcat -d -b crash 2>/dev/null | grep -A14 -E "Process: $P|>>> $P")"; [ -n "$c" ] && { say "ABSTURZ:"; echo "$c" | tee -a "$LOG"; exit 1; }
say "fertig: $nr Bilder"
