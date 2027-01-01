#!/usr/bin/env bash
# Bedienungstest am Emulator (Fernseher bzw. Handy) mit nachgemachtem Anbieter samt Testbild
# (scripts/fake-xtream.py mit STREAM_FILE auf Port 8080):
#   1. Filme öffnen – Namen mit arabischen und breiten Ziffern („Comparison method violates …“ darf nicht kommen)
#   2. Live-Liste: ganz oben ▲ → letzter Eintrag, dann ▼ → wieder erster
#   3. Sender abspielen, Zurück → kleines Bild mit Ton: Bild nicht schwarz, läuft über eine eigene Videofläche, verdeckt keinen Eintrag
#   4. denselben Sender wählen → groß ohne neue Verbindung; anderer Sender → groß; schnell umschalten
#   5. gestörter Sender + Zurück → kein kleines Bild; Favoriten + Zurück → beendet, App läuft weiter
#   6. Handy: Player nach Verlassen der App wieder geöffnet + Zurück → App mit kleinem Bild; App weggewischt → Ton aus
#   7. Fernseher: Home-Taste und Standby geben die Verbindung zum Anbieter frei, danach läuft der Sender weiter
#   8. Bild steht, Ton läuft weiter → verbindet neu, aber nicht endlos; Ton in einem Format, das das Gerät nicht kann → Hinweis
#      (Teststreams: $STEHT und $DOLBY, siehe ui-test.yml)
#   9. Sendungen im TV-Programm vormerken (ab Android 13 mit Frage nach der Erlaubnis für Benachrichtigungen): Im Vollbild
#      wird rechtzeitig gefragt bzw. von selbst umgeschaltet
#  10. Handy quer: Auch „Einstellungen“ ganz unten in der Seitenleiste ist zu sehen und lässt sich öffnen
#  11. Senderliste im Vollbild (Fernseher ◀, Handy Knopf), Handy: nach oben/unten wischen schaltet um; letzter Sender
#      (Fernseher ▶, Handy Knopf) hin und her, „Zuletzt gesehen“ bei Live-TV
#      Zifferntasten schalten zur Nummer in der Liste; Einschlaf-Timer einstellen, abwarten (Vollbild und kleines Bild)
#  12. Film verlassen und wieder geöffnet: läuft dort weiter, steht unter „Weiterschauen“; Serie: Folgen laufen nacheinander
#      Infos zum Film (Menü) und von dort weiterschauen
#  13. Fernseher: Die Tastatur geht erst mit OK auf, nicht schon, wenn man über das Suchfeld fährt
#  14. Absturz im System-Code (absichtlich ausgelöst): Beim nächsten Start steht ein lesbarer Bericht bereit
#  15. „Jetzt: …“ in einer offenen Liste geht mit der Zeit weiter, am Handy auch der Name der Sendung am Sperrbildschirm
#  16. Netz eine Weile weg: Sobald es wieder da ist, läuft der Sender gleich weiter; App ohne Netz gestartet: Liste kommt nach
#  17. Vergangene Sendungen: Liste, abspielen, spulen – als HLS und als Strom ohne Spulen; laufende Sendung von Anfang an und zurück
#  18. Wiedergabetaste (Kopfhörer, Auto), obwohl nichts läuft: kein Absturz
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
UID_APP="$(adb shell pm list packages -U $P | tr -d '\r' | grep -m1 -oE "package:$P uid:[0-9]+" | grep -oE '[0-9]+$')"
say "Benutzer-Nummer der App: ${UID_APP:-?}"
adb shell settings put global hide_error_dialogs 1         # „Pixel Launcher reagiert nicht“ läge sonst über allem
adb logcat -c

start() { adb shell am start -n $P/.MainActivity "$@" >/dev/null; }
shot() { adb exec-out screencap -p > "$OUT-$1.png"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 1.5; done; }
ui() {                                                 # vorher löschen, sonst käme bei Problemen der alte Stand
  local m; adb shell rm -f /sdcard/ui.xml
  m="$(adb shell uiautomator dump /sdcard/ui.xml 2>&1 | tr -d '\r')"
  case "$m" in *ERROR*) say "  (Oberfläche nicht lesbar: ${m:0:80})" >&2 ;; esac
  adb shell cat /sdcard/ui.xml 2>/dev/null
}
tree() { ui | python3 scripts/ui_tree.py "$@"; }
focus() { tree focus; }                                # Texte des fokussierten Eintrags
BAR='OK: groß|Tippen: groß'                            # Hinweis in der Leiste mit dem kleinen Bild
streams() { grep -c "^STREAM " fake-xtream.log; }      # Verbindungen zum Test-Anbieter
control() { curl -s -o /dev/null "http://127.0.0.1:8080/control?$1"; }
offen() { curl -s "http://127.0.0.1:8080/control?open=1"; }                 # gerade offene Stream-Verbindungen
# Bewegt sich das Bild im Vollbild? $1 = Name des Fotos (das zweite kommt gut 2 s später)
bewegt() {
  shot "$1"
  local r=1 m i                                        # bis zu fünf Mal: Das Testbild bewegt sich an manchen Stellen kaum
  for i in 1 2 3 4 5; do
    sleep 2; adb exec-out screencap -p > "$OUT-spaeter.png"
    m="$(python3 scripts/picture_check.py --moved "$OUT-$1.png" "$OUT-spaeter.png")" && { r=0; break; }
  done
  rm -f "$OUT-spaeter.png"; say "  Bild: $m"; return $r
}
# Steht das Bild? Gut 10 s lang immer wieder zwei Fotos kurz hintereinander: Einmal gleich heißt, es steht
steht() {
  local i m
  for i in $(seq 1 7); do
    shot "$1"; adb exec-out screencap -p > "$OUT-spaeter.png"
    m="$(python3 scripts/picture_check.py --moved "$OUT-$1.png" "$OUT-spaeter.png")" || { rm -f "$OUT-spaeter.png"; say "  Bild beim $i. Versuch: $m"; return 0; }
  done
  rm -f "$OUT-spaeter.png"; say "  Bild: $m"; return 1
}
# Kleines Bild prüfen: Leiste da, Bild läuft (nicht schwarz), Fokus vollständig darüber. $1 = Name des Fotos
mini_ok() {
  local bar f pic; shot "$1"
  for f in 1 2 3; do bar="$(tree bounds "$BAR")" && break; sleep 1; done               # läuft ein langer Name durch, geht das Ablesen nicht immer
  [ -n "$bar" ] || { say "  keine Leiste mit kleinem Bild"; return 1; }
  read -r l t r b <<< "$bar"
  local h=$((b - t)) in; in=$((h / 12))
  local box="$((l + in * 2)) $((t + in * 2)) $((l + h * 16 / 9 - in * 4)) $((b - in * 2))"
  pic="$(python3 scripts/picture_check.py "$OUT-$1.png" $box)" || { say "  Leiste $bar – Bild schwarz/leer ($pic)"; return 1; }
  # Das Videobild muss direkt auf den Schirm gehen (SurfaceView): Über den Grafikchip gezeichnet blieb es auf einem TV-Stick
  # schwarz und riss den Rest der Oberfläche mit. Am Emulator sieht man das nicht, deshalb hier der Weg selbst.
  adb shell dumpsys SurfaceFlinger --list 2>/dev/null | grep SurfaceView | grep -q MainActivity \
    || { say "  kleines Bild läuft nicht über eine eigene Videofläche"; return 1; }
  adb exec-out screencap -p > "$OUT-spaeter.png"
  python3 scripts/picture_check.py --moved "$OUT-$1.png" "$OUT-spaeter.png" $box >/dev/null || { rm -f "$OUT-spaeter.png"; say "  kleines Bild steht"; return 1; }
  rm -f "$OUT-spaeter.png"
  say "  Leiste $bar · Bild: $pic · bewegt sich · eigene Videofläche"
}
ime() { adb shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; }
TV=0; adb shell pm list features 2>/dev/null | grep -q leanback && TV=1
# Handy wieder hochkant: „uiautomator dump“ friert es in der Lage ein, die es gerade hat (Player = quer)
hoch() { [ $TV = 1 ] && return; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0; sleep 2; }
# In die Senderliste: am TV nach rechts, am Handy nach unten. Geht dabei die Tastatur auf, merkt sich das TASTATUR
TASTATUR=0
enter_list() {
  local f i
  for i in $(seq 1 10); do
    f="$(focus)"; say "  Fokus: $f"
    if ime; then TASTATUR=1; say "  (Tastatur offen)"; key KEYCODE_BACK; key KEYCODE_DPAD_DOWN; continue; fi
    case "$f" in
      *": "*) return 0 ;;                       # Sendername „AT: …“
      *suchen*) key KEYCODE_DPAD_DOWN ;;
      *) if [ $TV = 1 ]; then key KEYCODE_DPAD_RIGHT; else key KEYCODE_DPAD_DOWN; fi ;;
    esac
  done
  return 1
}
# Fenster ganz vorne: „.PlayerActivity“ bzw. „.MainActivity“ für diese App, sonst mit Paketnamen (der Startbildschirm am
# Fernseher heißt auch MainActivity)
top() {
  local z; z="$(adb shell dumpsys activity activities 2>/dev/null | grep -m1 -E "mResumedActivity|topResumedActivity" | grep -oE "[A-Za-z0-9_.]+/[A-Za-z0-9_.]+" | head -1)"
  case "$z" in "$P"/*) echo ".${z##*.}" ;; *) echo "${z:-?}" ;; esac
}
# Spielt die App gerade Ton ab? (AudioTrack dieser App im Zustand „started“)
sound() { adb shell dumpsys audio 2>/dev/null | grep -E "u/pid:$UID_APP/" | grep -c "state:started"; }
crashed() {
  local c
  c="$(adb logcat -d -b crash 2>/dev/null | grep -A12 -E "Process: $P|>>> $P" | head -16)"
  c="$c$(adb shell run-as $P cat files/crash-last.txt 2>/dev/null | grep -v "No such file" | head -14)"
  [ -n "$c" ] && {
    say "ABSTURZ/FEHLER:"; echo "$c" | tee -a "$LOG"; adb shell run-as $P rm -f files/crash-last.txt 2>/dev/null
    # was davor geschah
    adb logcat -d -v time 2>/dev/null | grep -B1500 "FATAL EXCEPTION" | grep -E "ActivityManager|ActivityTaskManager|ExoPlayer|Media|Playback|Service|Notification|streamdock|AndroidRuntime" | tail -250 | cut -c1-260 > "$OUT-absturz-logcat.txt"
    return 0; }
  return 1
}

SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
letzter() { grep -oE "^STREAM [0-9]+" fake-xtream.log | tail -1 | grep -oE "[0-9]+$"; }      # Sender der letzten Verbindung
uhr() { adb shell date +%s | tr -d '\r'; }
tippe() {                                              # auf das Element mit diesem Text tippen
  local l t r b; read -r l t r b <<< "$(tree bounds "$1")"
  [ -n "${b:-}" ] || { say "  nicht gefunden: $1"; return 1; }
  adb shell input tap $(((l + r) / 2)) $(((t + b) / 2)); sleep 3
}
bis() { local i; for i in $(seq 1 "$1"); do eval "$2" && return 0; sleep 1; done; return 1; }       # höchstens so viele Sekunden warten
knopf() {                                              # Knopf in der Steuerung am Handy suchen → POS (angehalten bleibt sie stehen)
  local i l t r b=""
  adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 1
  for i in 1 2 3 4; do read -r l t r b <<< "$(tree bounds "$1")"; [ -n "${b:-}" ] && break; adb shell input tap 500 500; sleep 0.5; done
  [ -n "${2:-}" ] && shot "$2"
  adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 8
  [ -n "${b:-}" ] && POS="$(((l + r) / 2)) $(((t + b) / 2))" || { say "  kein Knopf $1"; return 1; }
}
liste() {                                              # öffnen: ◀ bzw. antippen und auf den Knopf (die Steuerung verschwindet nach 4 s)
  local i
  if [ $TV = 1 ]; then key KEYCODE_DPAD_LEFT; return; fi
  [ -n "${KNOPF:-}" ] || { knopf "^Senderliste öffnen$" && KNOPF="$POS"; } || return
  for i in 1 2 3; do adb shell "input tap 500 500; sleep 1; input tap $KNOPF"; sleep 2; tree has "^Senderliste$" && return; sleep 5; done
}
jetzt() { local i t; for i in 1 2 3 4; do t="$(ui | grep -oE 'Jetzt: Sendung [0-9]+' | head -1)"; [ -n "$t" ] && break; sleep 3; done; echo "$t"; }
schirm() { adb shell dumpsys media_session 2>/dev/null | grep -A40 "$P" | grep -m1 -oE 'description=.*' | tr -d '\r'; }

# Nur einzelne Teile (Branch test/ui-nur-erinnerung-jetzt …): liste erinnerung player absturz jetzt taste netz archiv, dazu klein
NUR="${NUR:-}"; NUR="${NUR##*ui-nur-}"; NUR="${NUR//-/ }"
teil() { [ -z "$NUR" ] || [[ " $NUR " == *" $1 "* ]]; }

say "== 1. Start, Anbieter eintragen, laden"
start; sleep 10
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"
sleep "${LOAD_SECS:-90}"; shot 1-geladen
crashed && bad "Absturz beim Laden"

# Der Startbildschirm des Emulators bricht unter Last manchmal ein: Seine Meldung läge sonst über allem
for i in 1 2 3; do
  b=""; read -r l t r b <<< "$(tree bounds '^(Wait|Warten)$')"; [ -n "${b:-}" ] || break
  say "  Meldung des Emulators weggetippt"; adb shell input tap $(((l + r) / 2)) $(((t + b) / 2)); sleep 4
done

if teil liste; then
say "== 2. Filme (fremde Ziffern in den Namen)"
start --es sd_screen MOVIES; sleep 8; shot 2-filme
if ui | grep -q "Comparison method"; then bad "Filme: Sortierfehler angezeigt"; else ok "Filme ohne Sortierfehler"; fi
if [ $TV = 1 ]; then
  for i in $(seq 1 6); do f="$(focus)"; case "$f" in *suchen*) break ;; *) key KEYCODE_DPAD_RIGHT ;; esac; done
  say "  Fokus: $f"; sleep 2; vorher="$(ime && echo offen || echo zu)"
  key KEYCODE_DPAD_CENTER; sleep 3; nachher="$(ime && echo offen || echo zu)"; shot 2-tastatur
  say "  Tastatur vor OK: $vorher, danach: $nachher"
  [ "$vorher" = zu ] && [ "$nachher" = offen ] && ok "Suchfeld: Tastatur erst mit OK" || bad "Suchfeld: Tastatur"
  adb shell input text moon; sleep 3; ime && key KEYCODE_BACK; sleep 1; key KEYCODE_DPAD_DOWN; f="$(focus)"; shot 2-suche
  case "$f" in *[Mm]oon*) ok "Suche in Filmen, ▼ zum Treffer: $f" ;; *) bad "Suche in Filmen: $f" ;; esac
fi
crashed && bad "Absturz/abgefangener Fehler bei Filmen"

say "== 3. Live-Liste rundherum"
start --es sd_screen LIVE; sleep 6
say "Fokus am Anfang: $(focus)"
enter_list && ok "Senderliste erreicht: $(focus)" || bad "Senderliste nicht erreicht"
[ $TV = 1 ] && [ $TASTATUR = 1 ] && bad "Tastatur geht auf, wenn man nur über das Suchfeld fährt"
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
key KEYCODE_BACK; sleep 6
say "vorne: $(top) · Ton: $(sound)"
if [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -ge 1 ] && mini_ok 5-klein; then ok "Zurück: Liste vorne, kleines Bild mit Ton"; else bad "kleines Bild mit Ton"; fi
# Einmal durch die ganze Liste: Der ausgewählte Sender darf nie unter dem kleinen Bild liegen
bar="$(tree bounds "$BAR")"; read -r _ bt _ _ <<< "${bar:-0 99999 0 0}"; hidden=0
for i in $(seq 1 11); do
  key KEYCODE_DPAD_DOWN; x="$(ui)"
  fb="$(python3 scripts/ui_tree.py focus-bounds <<< "$x")"; read -r _ ft _ fbm <<< "${fb:-0 0 0 0}"
  say "  ▼ $i: $(python3 scripts/ui_tree.py focus <<< "$x" | cut -c1-40) · $ft–$fbm (Leiste ab $bt)"
  [ "${fbm:-0}" -gt $((bt + 4)) ] && hidden=1
  [ -z "$fb" ] && hidden=1
done
shot 5-klein-liste
[ $hidden = 0 ] && ok "ausgewählter Sender nie verdeckt" || bad "ausgewählter Sender unter dem kleinen Bild"

if [ $TV = 1 ]; then
  say "== 4b. Fernbedienung: kleines Bild erreichen und groß machen"
  for i in $(seq 1 6); do key KEYCODE_DPAD_LEFT; f="$(focus)"; case "$f" in Live-TV*|Favoriten*|Suche*|Einstellungen*|Filme*|Serien*|TV-Programm*) break;; esac; done
  for i in $(seq 1 8); do f="$(focus)"; [ "$f" = "Einstellungen" ] && break; key KEYCODE_DPAD_DOWN; done
  say "  Seitenleiste: $f"
  key KEYCODE_DPAD_RIGHT; f="$(focus)"; say "  nach ▶: $f"; shot 5-klein-fokus
  if echo "$f" | grep -qE "$BAR"; then
    n1=$(streams); key KEYCODE_DPAD_CENTER; sleep 6; n2=$(streams)
    say "  vorne: $(top) · Ton: $(sound) · Verbindungen vorher/nachher: $n1/$n2"
    [ "$(top)" = ".PlayerActivity" ] && [ "$n1" = "$n2" ] && ok "kleines Bild per Fernbedienung groß gemacht" || bad "kleines Bild per Fernbedienung"
    key KEYCODE_BACK; sleep 5
  else bad "kleines Bild mit der Fernbedienung nicht erreichbar"; fi
  # zurück in die Senderliste
  start --es sd_screen LIVE; sleep 3; enter_list >/dev/null; say "  wieder in der Liste: $(focus)"
fi

say "== 5. Anderen Sender wählen, denselben wieder groß"
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; sleep 12; shot 6-anderer-sender
say "vorne: $(top) · Ton: $(sound)"
[ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "anderer Sender groß mit Ton" || bad "anderer Sender"
key KEYCODE_BACK; sleep 6
[ "$(top)" = ".MainActivity" ] && [ "$(sound)" -ge 1 ] && mini_ok 7-wieder-klein && ok "wieder klein mit Bild und Ton" || bad "wieder klein"
n1=$(streams); key KEYCODE_DPAD_CENTER; sleep 6; n2=$(streams)
say "vorne: $(top) · Ton: $(sound) · Verbindungen vorher/nachher: $n1/$n2"
[ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && [ "$n1" = "$n2" ] && ok "gleicher Sender: groß ohne neue Verbindung" || bad "gleicher Sender wieder groß"
key KEYCODE_BACK; sleep 5
[ "$(top)" = ".MainActivity" ] && [ "$(sound)" -ge 1 ] && mini_ok 7-nochmal-klein && ok "nochmal klein mit Bild und Ton" || bad "nochmal klein"

say "== 6. Schnell: Zurück und sofort den nächsten Sender"
key KEYCODE_DPAD_CENTER; sleep 5
adb shell "input keyevent KEYCODE_BACK; input keyevent KEYCODE_DPAD_DOWN; input keyevent KEYCODE_DPAD_CENTER"; sleep 12
say "vorne: $(top) · Ton: $(sound)"
[ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "nächster Sender läuft" || bad "nächster Sender nach schnellem Umschalten"
key KEYCODE_BACK; sleep 5
[ "$(top)" = ".MainActivity" ] && [ "$(sound)" -ge 1 ] && mini_ok 8-schnell && ok "danach wieder klein" || bad "klein nach schnellem Umschalten"

say "== 7. Gestörter Sender"
control bad=1
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; sleep 8; shot 9-gestoert
say "vorne: $(top) · Ton: $(sound)"
key KEYCODE_BACK; sleep 5; shot 9-gestoert-zurueck
say "vorne: $(top) · Ton: $(sound)"
if [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -eq 0 ] && ! tree has "$BAR"; then ok "gestörter Sender: Zurück beendet ihn (kein schwarzes kleines Bild)"; else bad "gestörter Sender im kleinen Bild"; fi
control bad=0

say "== 8. Beenden über Zurück auf den Favoriten"
key KEYCODE_DPAD_CENTER; sleep 10; key KEYCODE_BACK; sleep 5
say "vorne: $(top) · Ton: $(sound)"
[ "$(sound)" -ge 1 ] && mini_ok 10-vor-beenden || bad "kleines Bild nach der Störung"
key KEYCODE_BACK; sleep 3          # Live → Favoriten
say "vorne: $(top) · Ton: $(sound)"
[ "$(sound)" -ge 1 ] && ok "läuft auf der Favoriten-Seite weiter" || bad "Ton weg beim Wechsel zu den Favoriten"
key KEYCODE_BACK; sleep 4; shot 11-beendet
say "vorne: $(top) · Ton: $(sound)"
if [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -eq 0 ]; then ok "kleines Bild beendet, App bleibt offen"; else bad "Beenden des kleinen Bilds"; fi

if [ $TV = 0 ]; then
  say "== 9. Handy: App verlassen, Player wieder öffnen, Zurück"
  adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
  start --es sd_screen LIVE; sleep 4; enter_list >/dev/null
  key KEYCODE_DPAD_CENTER; sleep 10; key KEYCODE_HOME; sleep 4
  say "vorne: $(top) · Ton: $(sound)"
  adb shell am start -n $P/.player.PlayerActivity --ez resume true >/dev/null 2>&1; sleep 4      # wie aus der Benachrichtigung
  say "vorne: $(top) · Ton: $(sound)"
  key KEYCODE_BACK; sleep 6
  say "vorne: $(top) · Ton: $(sound)"
  [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -ge 1 ] && mini_ok 12-aus-benachrichtigung && ok "Zurück landet in der App mit kleinem Bild" || bad "Zurück aus dem wieder geöffneten Player"
  say "== 10. Handy: App aus den letzten Apps wischen"
  key KEYCODE_HOME; sleep 3; say "Startbildschirm, Ton: $(sound)"
  tid="$(adb shell dumpsys activity recents 2>/dev/null | grep -m1 -oE "Task\{[^}]*A=[0-9]*:$P[ }]" | grep -oE "#[0-9]+" | tr -d '#')"
  sid="$(adb shell am stack list 2>/dev/null | tr -d '\r' | awk -v t="taskId=$tid:" '/id=/ && !/taskId/ {split($0,a,"id="); split(a[2],b," "); s=b[1]} index($0,t) {print s; exit}')"
  adb shell am stack remove "${sid:-$tid}" >/dev/null 2>&1; sleep 5
  say "Aufgabe $tid (Stapel ${sid:-?}) entfernt, Ton: $(sound)"
  [ "$(sound)" -eq 0 ] && ok "App weggewischt: Ton aus" || bad "Ton läuft nach dem Wegwischen weiter"
fi

if [ $TV = 1 ]; then
  say "== 11. Fernseher: Home-Taste und Standby geben die Verbindung frei"
  start --es sd_screen LIVE; sleep 4; enter_list >/dev/null
  key KEYCODE_DPAD_CENTER; sleep 12
  say "läuft: vorne $(top) · Ton $(sound) · offene Verbindungen $(offen)"
  for weg in HOME SLEEP; do
    key KEYCODE_$weg; sleep 6; s=$(sound); o=$(offen)
    say "nach $weg: vorne $(top) · Ton $s · offene Verbindungen $o"
    [ "$s" -eq 0 ] && [ "$o" = 0 ] && ok "$weg: still und Verbindung frei" || bad "$weg: Verbindung bleibt offen"
    if [ $weg = HOME ]; then
      # Vom Startbildschirm landet man in der Senderliste; der Sender startet auf Knopfdruck
      start; sleep 5; say "App wieder geöffnet: vorne $(top) · Ton $(sound) · Fokus: $(focus)"
      enter_list >/dev/null; key KEYCODE_DPAD_CENTER
    else key KEYCODE_WAKEUP; fi             # aus dem Standby läuft er von selbst weiter
    sleep 12; say "zurück: vorne $(top) · Ton $(sound) · offene Verbindungen $(offen)"
    [ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && [ "$(offen)" = 1 ] && bewegt "15-nach-$weg" \
      && ok "nach $weg läuft der Sender wieder" || bad "nach $weg läuft der Sender nicht"
  done
  key KEYCODE_BACK; sleep 5
fi

if [ -n "${STEHT:-}" ]; then
  say "== 12. Bild steht, Ton läuft weiter"
  start --es sd_screen LIVE; sleep 4; enter_list >/dev/null
  control "next=$STEHT"; n1=$(streams)
  key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; sleep 11       # das Bild bleibt nach 12 s stehen, gut 6 s später verbindet die App neu
  if steht 16-steht; then say "  Bild steht wie gewollt · Ton $(sound)"; else bad "Teststream: Bild steht gar nicht"; fi
  sleep 24; n2=$(streams); say "Verbindungen vorher/nachher: $n1/$n2 · Ton $(sound)"
  bewegt 16-laeuft-wieder && [ "$(sound)" -ge 1 ] && [ "$n2" = $((n1 + 2)) ] && ok "stehendes Bild: einmal neu verbunden, läuft wieder" || bad "stehendes Bild"
  key KEYCODE_BACK; sleep 5
  if [ $TV = 1 ]; then
    # Hilft neu verbinden nicht, soll der Ton weiterlaufen statt endlos zu unterbrechen: höchstens zwei Versuche
    control "all=$STEHT"; n1=$(streams)
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; sleep 115; n2=$(streams)
    say "dauerhaft gestörtes Bild: Verbindungen vorher/nachher: $n1/$n2 · Ton $(sound)"
    [ "$n2" = $((n1 + 3)) ] && [ "$(sound)" -ge 1 ] && ok "dauerhaft stehendes Bild: nach zwei Versuchen Ruhe, Ton läuft" || bad "dauerhaft stehendes Bild"
    control "all="; key KEYCODE_BACK; sleep 4
  fi
fi

if [ -n "${DOLBY:-}" ]; then
  say "== 13. Ton in einem Format, das dieses Gerät nicht kann"
  control "all=$DOLBY"
  start --es sd_screen LIVE; sleep 4; enter_list >/dev/null
  key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; da=0
  for i in 1 2 3 4; do shot 17-dolby; tree has "Kein Ton: Dieses" && { da=1; break; }; done       # steht 8 s da
  if [ "$(sound)" -ge 1 ]; then ok "dieses Gerät spielt Dolby-Ton"
  elif [ $da = 1 ]; then ok "Hinweis „Kein Ton“ im Player"
  else bad "kein Hinweis im Player"; fi
  sleep 8; key KEYCODE_BACK; sleep 5; shot 17-dolby-klein
  [ "$(sound)" -ge 1 ] || { tree has "Kein Ton: Dieses" && ok "Hinweis auch beim kleinen Bild" || bad "kein Hinweis beim kleinen Bild"; }
  control "all="
fi
fi

# Nur auf Wunsch (test/ui-nur-klein…): immer wieder groß und klein – bleibt das kleine Bild einmal schwarz?
if [ -n "$NUR" ] && teil klein; then
say "== 6b. 15-mal groß und klein"
adb logcat -G 8M 2>/dev/null; start --es sd_screen LIVE; sleep 6; enter_list >/dev/null; schwarz=0
for i in $(seq 1 15); do
  adb logcat -c
  key KEYCODE_DPAD_CENTER; sleep 5; [ "$(top)" = ".PlayerActivity" ] || say "  $i: vorne $(top)"
  key KEYCODE_BACK; sleep 5
  if mini_ok "6b-$i"; then rm -f "$OUT-6b-$i.png"; else
    schwarz=$((schwarz + 1)); adb logcat -d | tail -4000 > "$OUT-6b-$i-logcat.txt"; adb shell dumpsys SurfaceFlinger > "$OUT-6b-$i-flinger.txt"
    sleep 5; mini_ok "6b-$i-spaeter" && say "  $i: nach 5 s doch da" || say "  $i: bleibt schwarz"
  fi
  [ $((i % 5)) = 0 ] || key KEYCODE_DPAD_DOWN                                        # meist ein anderer Sender: Der Decoder fängt neu an
done
[ $schwarz = 0 ] && ok "15-mal groß und klein: immer ein Bild" || bad "kleines Bild $schwarz von 15 Mal nicht da"
adb shell input keyevent KEYCODE_BACK
fi

if teil erinnerung; then
say "== 14. Erinnerungen: im TV-Programm vormerken, im Vollbild gefragt werden, von selbst umschalten"
# Wie frisch installiert: Erlaubnis noch nicht erteilt (beendet die App); Programm mit Sendungen, die in wenigen Minuten beginnen
adb shell pm revoke $P android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell pm clear-permission-flags $P android.permission.POST_NOTIFICATIONS user-set user-fixed 2>/dev/null
adb shell am force-stop $P; sleep 2; T="$(uhr)"
python3 - "$T" > epg-test.json <<'PY'
import json, sys
t = int(sys.argv[1])
items = []
for n in range(10):
    a = t + (290 if n % 2 == 0 else 400)
    name = ("Erst %d" if n % 2 == 0 else "Dann %d") % (100000 + n)
    items.append({"s": "testanbieter", "i": str(100000 + n), "p": [[t - 3600, a, "Vorher"], [a, a + 3600, name]]})
print(json.dumps({"generatedAt": t, "items": items}))
PY
adb shell "run-as $P sh -c 'cat > files/epg.json'" < epg-test.json
start; sleep 12; start --es sd_screen GUIDE; sleep 6; shot 18-programm; x="$(ui)"
A="$(grep -oE "Erst [0-9]+" <<< "$x" | head -1)"; B="$(grep -oE "Dann [0-9]+" <<< "$x" | head -1)"
say "im Programm: $A · $B"
tippe "${A:-Erst}"; shot 18-sendung; tippe "^Erinnern$"; v="$(top)"; say "nach „Erinnern“ vorne: $v"
if [ "$SDK" -ge 33 ]; then
  if [[ "$v" == *GrantPermissionsActivity ]]; then shot 18-erlaubnis; tippe "^(Allow|Zulassen)$"; ok "fragt nach der Erlaubnis für Benachrichtigungen"
  else bad "fragt nicht nach der Erlaubnis für Benachrichtigungen"; fi
fi
tippe "${B:-Dann}"; tippe "^Umschalten$"; shot 18-vorgemerkt
say "vorgemerkt: $(adb shell run-as $P cat shared_prefs/reminders.xml 2>/dev/null | grep -oE "(Erst|Dann) [0-9]+" | tr '\n' ' ')"
start --es sd_screen LIVE; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 6
for i in 1 2 3; do case "$(letzter)" in "${A#* }"|"${B#* }") key KEYCODE_DPAD_DOWN; sleep 5 ;; *) break ;; esac; done
say "läuft: Sender $(letzter) · vorne $(top) · Ton $(sound) · noch $((T + 290 - $(uhr))) s bis zur ersten Sendung"
da=0
while [ "$(uhr)" -lt $((T + 330)) ]; do tree has "Gleich: ${A:-Erst}" && { da=1; break; }; sleep 2; done
shot 18-frage; say "Frage zu sehen: $da · vorne $(top) · $((T + 290 - $(uhr))) s vor Beginn"
hinweis() { adb shell dumpsys notification --noredact 2>/dev/null | grep -q "Gleich: ${A:-Erst}"; }
bis 15 hinweis && ok "Benachrichtigung ist auch da" || bad "keine Benachrichtigung"
if [ $da = 1 ] && [ "$(top)" = ".PlayerActivity" ]; then
  ok "Erinnerung fragt im Vollbild"
  if [ $TV = 1 ]; then key KEYCODE_DPAD_CENTER; sleep 5; else tippe "^(Jetzt ansehen|JETZT ANSEHEN)$"; sleep 3; fi
  shot 18-angenommen; say "danach: Sender $(letzter) · vorne $(top) · Ton $(sound)"
  [ "$(letzter)" = "${A#* }" ] && [ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "„Jetzt ansehen“ wechselt zum Sender" || bad "„Jetzt ansehen“ wechselt nicht"
else bad "Erinnerung im Vollbild nicht zu sehen"; fi
if [ $TV = 1 ]; then                                   # aus „Alle“ starten: Die Kategorien des Testanbieters haben nur je einen Sender, also keine Liste
  key KEYCODE_BACK; sleep 2; start --es sd_screen LIVE; sleep 3; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 4
  for i in 1 2 3; do [ "$(letzter)" = "${B#* }" ] || break; key KEYCODE_DPAD_DOWN; sleep 5; done
  say "bis dahin: Sender $(letzter) · vorne $(top) · $((T + 400 - $(uhr))) s vor Beginn"
fi
offen=0
while [ "$(uhr)" -lt $((T + 430)) ] && [ "$(letzter)" != "${B#* }" ]; do      # am Fernseher mit offener Senderliste: Die gehört zum alten Sender
  [ $TV = 1 ] && { tree has "^Senderliste$" && offen=1 || key KEYCODE_DPAD_LEFT; }
  sleep 2
done
say "Umschalten: Sender $(letzter) · $((T + 400 - $(uhr))) s vor Beginn · Senderliste war offen: $offen"; sleep 3; shot 18-umgeschaltet
[ $TV = 1 ] && tree has "^Senderliste$" && key KEYCODE_BACK
[ "$(letzter)" = "${B#* }" ] && [ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "schaltet im Vollbild von selbst um" || bad "schaltet nicht von selbst um"
hinweis && bad "Benachrichtigung bleibt nach der Antwort stehen" || ok "Benachrichtigung ist nach der Antwort weg"
key KEYCODE_BACK; sleep 4
# Neu gestartet, noch rund um den Beginn der Sendung: Die Erinnerung ist erledigt, die App schaltet nicht noch einmal um
adb shell am force-stop $P; sleep 1; n="$(streams)"; start; sleep 25; shot 18-neu-gestartet; say "neu gestartet, $((T + 400 - $(uhr))) s vor Beginn: vorne $(top) · Verbindungen $n → $(streams)"
[ "$(top)" = ".MainActivity" ] && [ "$(streams)" = "$n" ] && ok "Erinnerung ist erledigt" || { bad "schaltet nach dem Neustart noch einmal um"; key KEYCODE_BACK; sleep 3; }

fi

if teil player; then
if [ $TV = 0 ]; then
  say "== 15. Handy quer"
  adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1
  start --es sd_screen LIVE; sleep 6; shot 19-quer
  q="$(tree bounds "Einstellunge")"; say "Einstellungen in der Seitenleiste: ${q:-nicht zu sehen}"; read -r l t r b <<< "${q:-0 0 0 0}"
  if [ $((b - t)) -gt 60 ] && adb shell input tap $(((l + r) / 2)) $(((t + b) / 2)) && sleep 4 && tree has "Jetzt synchronisieren|Nicht angemeldet"; then
    ok "quer: Einstellungen erreichbar"; else bad "quer: Einstellungen nicht erreichbar"; fi
  shot 19-quer-einstellungen
  hoch
fi

say "== 17. Senderliste im Vollbild"
hoch; start --es sd_screen LIVE; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 8; n1="$(letzter)"
liste; shot 21-senderliste
if tree has "^Senderliste$"; then
  ok "Senderliste offen"
  if [ $TV = 1 ]; then key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; else tippe "^Senderliste$"; fi
  bis 25 '[ "$(letzter)" != "$n1" ]'; sleep 4; n2="$(letzter)"; say "vorher Sender $n1, jetzt $n2 · vorne $(top) · Ton $(sound)"
  [ "$n1" != "$n2" ] && [ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "anderer Sender aus der Liste" || bad "Auswahl aus der Senderliste"
  liste; key KEYCODE_BACK
  [ "$(top)" = ".PlayerActivity" ] && ! tree has "^Senderliste$" && ok "Zurück schließt nur die Liste" || bad "Zurück bei offener Senderliste"
else bad "Senderliste geht nicht auf"; fi
if [ $TV = 0 ]; then
  n1="$(letzter)"; adb shell input swipe 600 800 600 300 150; bis 25 '[ "$(letzter)" != "$n1" ]'; sleep 3; n2="$(letzter)"; shot 21-gewischt
  adb shell input swipe 600 300 600 800 150; bis 25 '[ "$(letzter)" != "$n2" ]'; sleep 4; n3="$(letzter)"; say "gewischt: $n1 → $n2 → $n3 · Ton $(sound)"
  [ "$n1" != "$n2" ] && [ "$n1" = "$n3" ] && [ "$(sound)" -ge 1 ] && ok "Wischen schaltet um" || bad "Wischen schaltet nicht um"
fi

say "== 17b. Letzter Sender"                            # gezählt wird, was länger als 10 s läuft
sleep 14; n1="$(letzter)"
if [ $TV = 1 ]; then key KEYCODE_DPAD_DOWN; else adb shell input swipe 600 800 600 300 150; fi
bis 25 '[ "$(letzter)" != "$n1" ]'; sleep 16; n2="$(letzter)"
[ $TV = 1 ] || knopf "^Letzter Sender" 21-letzter-knopf
zurueck_zum_letzten() { if [ $TV = 1 ]; then key KEYCODE_DPAD_RIGHT; else adb shell "input tap 500 500; sleep 1; input tap ${POS:-0 0}"; fi; }
zurueck_zum_letzten; bis 25 '[ "$(letzter)" = "$n1" ]'; n3="$(letzter)"; shot 21-letzter-sender; sleep 4
if [ $TV = 1 ]; then                                     # INFO zeigt 6 s lang Sender, Sendung und die Tasten – auch ohne Programm vom Anbieter
  hin=0; for i in 1 2 3; do key KEYCODE_INFO; sleep 1; tree has "▶ zurück zu" && { hin=1; break; }; sleep 3; done
  shot 21-letzter-hinweis; [ $hin = 1 ] && ok "Hinweis sagt, wohin ▶ führt" || bad "Hinweis zum letzten Sender fehlt"
fi
zurueck_zum_letzten; bis 25 '[ "$(letzter)" = "$n2" ]'; n4="$(letzter)"; sleep 3
say "Sender $n1 → $n2, letzter: $n3, nochmal: $n4 · vorne $(top) · Ton $(sound)"
[ "$n1" != "$n2" ] && [ "$n3" = "$n1" ] && [ "$n4" = "$n2" ] && [ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "hin und her zum letzten Sender" || bad "letzter Sender"
# Nur kurz in einen dritten hineingeschaut: zurück und wieder hin
if [ $TV = 1 ]; then key KEYCODE_DPAD_DOWN; else adb shell input swipe 600 800 600 300 150; fi
bis 25 '[ "$(letzter)" != "$n2" ]'; n5="$(letzter)"; sleep 2; shot 21-kurz-hineingeschaut
zurueck_zum_letzten; bis 25 '[ "$(letzter)" = "$n2" ]'; n6="$(letzter)"; sleep 3
zurueck_zum_letzten; bis 25 '[ "$(letzter)" = "$n5" ]'; n7="$(letzter)"; sleep 3
say "kurz in $n5, zurück: $n6, wieder hin: $n7 · vorne $(top)"
[ "$n5" != "$n1" ] && [ "$n5" != "$n2" ] && [ "$n6" = "$n2" ] && [ "$n7" = "$n5" ] && ok "auch nach kurzem Hineinschauen hin und her" || bad "nach kurzem Hineinschauen nicht zurück"
key KEYCODE_BACK; sleep 4; hoch; start --es sd_screen LIVE; sleep 4; [ $TV = 0 ] && tippe "^Kategorie"; shot 21-zuletzt-gesehen
tree has "^Zuletzt gesehen" && ok "„Zuletzt gesehen“ ist da" || bad "„Zuletzt gesehen“ fehlt"
[ $TV = 0 ] && key KEYCODE_BACK

say "== 17c. Sendernummer mit den Zifferntasten"          # Liste mit 10 Sendern: 1 und 0 gehören zusammen, 3 und 4 gelten sofort
hoch; start --es sd_screen LIVE; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 8
key KEYCODE_3; sleep 5; z3="$(letzter)"; key KEYCODE_DPAD_DOWN; sleep 5; z4="$(letzter)"
adb shell input keyevent KEYCODE_1 KEYCODE_0; shot 21-nummer; sleep 6; z10="$(letzter)"; key KEYCODE_DPAD_DOWN; sleep 5; z1="$(letzter)"
key KEYCODE_4; sleep 5; w4="$(letzter)"; adb shell input keyevent KEYCODE_1 KEYCODE_DPAD_CENTER; sleep 5; w1="$(letzter)"
adb shell input keyevent KEYCODE_1 KEYCODE_1; shot 21-nummer-fehlt; sleep 5; w="$(letzter)"
say "3: $z3, ▼: $z4 · 10: $z10, ▼: $z1 · 4: $w4 · 1 OK: $w1 · 11: $w · vorne $(top) · Ton $(sound)"
[ "$z3" != "$z4" ] && [ "$z10" != "$z1" ] && [ "$w4" = "$z4" ] && [ "$w1" = "$z1" ] && [ "$w" = "$w1" ] && [ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] \
  && ok "Zifferntasten schalten zur Nummer in der Liste" || bad "Zifferntasten"
if [ $TV = 1 ]; then                                   # etwas länger auf OK als gewöhnlich: Der Knopf muss trotzdem reagieren
  sleep 6; adb shell "input keyevent KEYCODE_DPAD_CENTER; sleep 1.5; input keyevent KEYCODE_DPAD_CENTER; sleep 1; input keyevent --longpress KEYCODE_DPAD_CENTER"
  sleep 2; s="$(sound)"; shot 21-langes-ok; key KEYCODE_MEDIA_PLAY; sleep 6; t="$(sound)"
  say "OK, OK, langes OK: Ton $s · danach ▶: Ton $t"
  [ "$s" = 0 ] && [ "$t" -ge 1 ] && ok "etwas längeres OK auf Pause hält an" || bad "etwas längeres OK auf Pause tut nichts"
fi

say "== 17d. Einschlaf-Timer"
sicher() { local i f; for i in 1 2 3 4 5; do f="$("$@")"; [ -n "$f" ] && break; sleep 2; done; echo "$f"; }     # Oberfläche gerade nicht lesbar: noch einmal
mond() {                                               # Mond in der Leiste unten: am Fernseher OK, OK (Fokus auf Pause), ▼, OK
  local i
  for i in 1 2 3 4; do
    if [ $TV = 1 ]; then
      case "$(sicher focus)" in Einschlaf-Timer*) key KEYCODE_DPAD_CENTER; return 0 ;; esac
      if [ $i = 1 ]; then                              # das dritte OK hält an: Was stillsteht, lässt sich besser ablesen
        adb shell "input keyevent KEYCODE_DPAD_CENTER; sleep 1.5; input keyevent KEYCODE_DPAD_CENTER; sleep 1"; FOKUS="$(sicher focus)"; key KEYCODE_DPAD_CENTER
      fi
      key KEYCODE_DPAD_DOWN
    else
      tippe "^Einschlaf-Timer(, noch .*)?$" && return 0
      adb shell input tap 500 500; sleep 1
    fi
  done
  return 1
}
waehle() {                                             # Eintrag einer Auswahl: am Fernseher mit ▼ hin, am Handy antippen
  local i
  if [ $TV = 0 ]; then tippe "$1"; return; fi
  for i in 1 2 3 4 5 6 7 8; do sicher tree selected | grep -qE "$1" && { key KEYCODE_DPAD_CENTER; return 0; }; key KEYCODE_DPAD_DOWN; done
  say "  nicht gefunden: $1"; key KEYCODE_BACK; return 1
}
# sd_hold: Die Steuerung bleibt stehen – das Ablesen dauert am Emulator oft länger, als sie sonst zu sehen ist
key KEYCODE_BACK; sleep 2; hoch; start --es sd_screen LIVE --ez sd_hold true; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 10
[ $TV = 1 ] || key KEYCODE_MEDIA_PAUSE
if mond; then
  if [ $TV = 1 ]; then [[ "$FOKUS" =~ ^(Pau|Play|Wieder) ]] && ok "OK, OK: Steuerung offen, Fokus auf Pause" || bad "OK, OK: Fokus auf „$FOKUS“ statt auf Pause"; fi
  sleep 1; shot 21-einschlaf-timer; waehle "^30 Minuten"
  sleep 1; shot 21-einschlaf-timer-an; mond; sleep 1; shot 21-einschlaf-timer-laeuft
  tree has "noch (29|30) Min" && ok "Einschlaf-Timer eingestellt" || bad "Einschlaf-Timer läuft nicht"
  waehle "^Ausschalten"
  mond; sleep 1; shot 21-einschlaf-timer-aus; tree has "noch [0-9]+ Min" && bad "Einschlaf-Timer lässt sich nicht ausschalten" || ok "und wieder ausgeschaltet"; key KEYCODE_BACK
elif [ "$SDK" -ge 31 ]; then                          # solange die Steuerung zu sehen ist, liest uiautomator neuere Fassungen oft nicht aus
  say "HINWEIS Knopf „Einschlaf-Timer“ hier nicht ablesbar (siehe Foto)"; shot 21-einschlaf-timer
else bad "Knopf „Einschlaf-Timer“ nicht erreichbar"; shot 21-einschlaf-timer; fi
key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 3
hoch; start --es sd_screen LIVE --ez sd_hold false --ei sd_sleep 50; t0=$(date +%s); sleep 3; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 8; shot 21-gleich-schluss
v="$(top)"; s="$(sound)"; while [ $(($(date +%s) - t0)) -lt 60 ]; do sleep 1; done
say "vorher: vorne $v, Ton $s · danach: vorne $(top), Ton $(sound), offene Verbindungen $(offen)"
[ "$v" = ".PlayerActivity" ] && [ "$s" -ge 1 ] && [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -eq 0 ] && [ "$(offen)" = 0 ] && ok "Zeit um: Player zu, Ton aus, Verbindung frei" || bad "Einschlaf-Timer beendet das Vollbild nicht"
start --es sd_screen LIVE --ei sd_sleep 45; t0=$(date +%s); sleep 3; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 8; key KEYCODE_BACK; sleep 3
v="$(top)"; s="$(sound)"; while [ $(($(date +%s) - t0)) -lt 55 ]; do sleep 1; done; shot 21-klein-schluss
say "klein, vorher: vorne $v, Ton $s · danach: vorne $(top), Ton $(sound)"
[ "$v" = ".MainActivity" ] && [ "$s" -ge 1 ] && [ "$(sound)" -eq 0 ] && ! tree has "$BAR" && ok "Zeit um: auch das kleine Bild ist aus" || bad "Einschlaf-Timer beendet das kleine Bild nicht"
if [ $TV = 0 ]; then                                   # Handy gesperrt: Der Ton läuft weiter, mit dem Timer ist aber Schluss
  start --es sd_screen LIVE --ei sd_sleep 55; t0=$(date +%s); sleep 3; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 8; key KEYCODE_SLEEP; sleep 3
  s="$(sound)"; while [ $(($(date +%s) - t0)) -lt 62 ]; do sleep 1; done; t="$(sound)"; o="$(offen)"
  key KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 4; shot 21-gesperrt-schluss
  say "gesperrt, vorher: Ton $s · danach: Ton $t, offene Verbindungen $o · entsperrt: vorne $(top)"
  [ "$s" -ge 1 ] && [ "$t" -eq 0 ] && [ "$o" = 0 ] && ok "Zeit um bei gesperrtem Handy: Ton aus, Verbindung frei" || bad "Einschlaf-Timer beendet den Ton bei gesperrtem Handy nicht"
fi

say "== 18. Film: später dort weiter"
zum_plakat() {                                         # Fernseher: Fokus auf das erste Plakat der Seite („AT - Titel“)
  local i f
  for i in $(seq 1 8); do
    f="$(focus)"; case "$f" in [A-Z][A-Z]" - "*|[A-Z][A-Z0-9]|[A-Z][A-Z0-9]"|"*) break ;; *suchen*) key KEYCODE_DPAD_DOWN ;; *) key KEYCODE_DPAD_RIGHT ;; esac
  done
  say "  Fokus: $f"
}
plakat() { if [ $TV = 0 ]; then tippe "^[A-Z][A-Z] - "; else zum_plakat; key KEYCODE_DPAD_CENTER; fi; }
hoch; start --es sd_screen MOVIES; sleep 6; plakat; sleep 8
say "vorne $(top) · Ton $(sound)"
adb shell 'for i in 1 2 3 4 5 6 7 8; do input keyevent KEYCODE_MEDIA_FAST_FORWARD; sleep 0.5; done'; sleep 6; shot 22-film
key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 4
pos="$(adb shell run-as $P cat files/positions.json 2>/dev/null | grep -oE '"p":[0-9]+' | head -1 | cut -d: -f2)"
say "vorne $(top) · Ton $(sound) · gemerkt: ${pos:-nichts} s"
[ "$(top)" = ".MainActivity" ] && [ "$(sound)" -eq 0 ] && [ "${pos:-0}" -ge 100 ] && ok "Film zu, Stelle gemerkt" || bad "Stelle im Film nicht gemerkt"
hoch; [ $TV = 0 ] && tippe "^Kategorie"
shot 22-weiterschauen; tree has "^Weiterschauen" && ok "„Weiterschauen“ ist da" || bad "„Weiterschauen“ fehlt"
[ $TV = 0 ] && key KEYCODE_BACK
zeilen="$(wc -l < fake-xtream.log)"; start --es sd_screen MOVIES; sleep 4; plakat; da=0; shot 22-film-hinweis
for i in 1 2 3; do tree has "Weiter ab [0-9]" && { da=1; break; }; done; shot 22-film-weiter
soll=$((${pos:-0} * 100 / 300)); spult=0          # das Testbild ist 300 s lang: Ab welcher Stelle hat der Player geladen?
ab="$(tail -n +$((zeilen + 1)) fake-xtream.log | grep -oE "^STREAM-AB-[0-9]+" | grep -oE "[0-9]+" | tr '\n' ' ')"
for v in $ab; do [ "$v" -ge $((soll - 12)) ] && [ "$v" -le $((soll + 6)) ] && spult=1; done
say "Hinweis: $da · geladen ab ${ab:-0} % (gemerkt $soll %) · Ton $(sound)"
# Der Hinweis „Weiter ab …“ steht nur kurz da; bis die Oberfläche ausgelesen ist, kann er schon weg sein (Foto 22-film-hinweis)
[ $spult = 1 ] && [ "$(sound)" -ge 1 ] && ok "Film läuft dort weiter" || bad "Film beginnt von vorn"
if [ $TV = 1 ]; then                                    # Standby mitten im Film: Verbindung frei, danach an derselben Stelle weiter
  stelle() { adb shell run-as $P cat files/positions.json 2>/dev/null | grep -oE '"p":[0-9]+' | head -1 | cut -d: -f2; }
  key KEYCODE_SLEEP; sleep 5; p1="$(stelle)"; o="$(offen)"; s="$(sound)"; key KEYCODE_WAKEUP; sleep 12
  t="$(sound)"; v="$(top)"; key KEYCODE_SLEEP; sleep 5; p2="$(stelle)"; key KEYCODE_WAKEUP; sleep 6
  say "Standby im Film: Ton $s, offene Verbindungen $o, bei ${p1:-?} s · danach vorne $v, Ton $t, bei ${p2:-?} s"
  [ "$s" -eq 0 ] && [ "$o" = 0 ] && ok "Standby im Film: still und Verbindung frei" || bad "Standby im Film: Verbindung bleibt offen"
  [ "$t" -ge 1 ] && [ "${p2:-0}" -gt "${p1:-999999}" ] && [ "${p2:-0}" -lt $((${p1:-0} + 60)) ] && ok "Film läuft nach dem Standby an derselben Stelle weiter" || bad "Film nach dem Standby"
  key KEYCODE_MEDIA_PAUSE KEYCODE_SLEEP; sleep 4; key KEYCODE_WAKEUP; sleep 6; shot 22-film-angehalten; s="$(sound)"; key KEYCODE_MEDIA_PLAY; sleep 6
  [ "$s" -eq 0 ] && [ "$(sound)" -ge 1 ] && ok "angehaltener Film bleibt nach dem Standby angehalten, ▶ setzt ihn fort" || bad "angehaltener Film nach dem Standby (Ton $s, dann $(sound))"
fi
sleep 5; key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 3

say "== 18b. Infos zum Film"                             # langes OK bzw. lange drücken → Menü
hoch; start --es sd_screen MOVIES; sleep 6
if [ $TV = 1 ]; then
  zum_plakat; adb shell input keyevent --longpress KEYCODE_DPAD_CENTER; sleep 2; shot 22-film-menue
  for i in 1 2 3 4 5 6 7; do case "$(focus)" in "Infos zum Film"*) key KEYCODE_DPAD_CENTER; break ;; esac; key KEYCODE_DPAD_DOWN; done
else
  read -r l t r b <<< "$(tree bounds '^[A-Z][A-Z] - ')"; x=$(((l + r) / 2)); y=$(((t + b) / 2)); adb shell input swipe $x $y $x $y 900; sleep 2; shot 22-film-menue
  tippe "^Infos zum Film"
fi
sleep 4; shot 22-film-infos
tree has "Handlung von Film|liefert zu diesem Film keine Infos" && tree has "^Von vorn" && ok "Infos zum Film" || bad "Infos zum Film fehlen"
if [ $TV = 1 ]; then key KEYCODE_DPAD_CENTER; else tippe "^Weiterschauen"; fi; sleep 10
[ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && ok "von dort gleich weiterschauen" || bad "Film startet nicht aus den Infos (vorne $(top))"
key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 3

say "== 19. Serie: Folgen nacheinander"
hoch; start --es sd_screen SERIES; sleep 6; plakat; sleep 5; shot 23-folgen
if tree has "Folge 1"; then
  if [ $TV = 1 ]; then key KEYCODE_DPAD_CENTER; else tippe "Folge 1"; fi
  sleep 6; f1="$(letzter)"; say "läuft: $f1 · vorne $(top) · Ton $(sound)"; f2="$f1"; f3=""
  for i in $(seq 1 30); do x="$(letzter)"; [ "$x" != "$f1" ] && [ "$f2" = "$f1" ] && f2="$x"; [ "$x" != "$f1" ] && [ "$x" != "$f2" ] && f3="$x"; [ "$(top)" = ".MainActivity" ] && break; sleep 2; done
  say "danach: $f2, $f3 · vorne $(top) · Ton $(sound)"
  [ "$f2" = "$((f1 + 1))" ] && [ "$f3" = "$((f1 + 2))" ] && ok "nächste Folge startet von selbst" || bad "nächste Folge startet nicht"
  [ "$(top)" = ".MainActivity" ] && [ "$(sound)" -eq 0 ] && ok "nach der letzten Folge zurück in der App" || bad "nach der letzten Folge"
  hoch; start --es sd_screen SERIES; sleep 4; plakat; sleep 4; shot 23-folgen-gesehen; key KEYCODE_BACK
else bad "Serie zeigt keine Folgen"; fi

crashed && bad "Absturz/abgefangener Fehler"
adb logcat -d -t 400 2>/dev/null | grep -E "AndroidRuntime|ExoPlayer|StreamDock" | tail -40 > "$OUT-logcat.txt"
fi

if teil absturz; then
say "== 16. Absturz im System-Code, während das kleine Bild läuft: Bericht beim nächsten Start"
hoch; start --es sd_screen LIVE; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 10; key KEYCODE_BACK; sleep 6
say "vorher: vorne $(top) · Ton $(sound)"
adb shell run-as $P kill -6 "$(adb shell pidof $P | tr -d '\r')"; sleep 8
start; sleep 10; shot 20-nach-absturz
R="$OUT-absturzbericht.txt"; adb shell run-as $P cat files/crash-last.txt 2>/dev/null > "$R"
say "Bericht: $(wc -c < "$R") Zeichen"; head -40 "$R" | cut -c1-160 | tee -a "$LOG"
grep -q "^Absturz im System-Code" "$R" && ok "Bericht ist da" || bad "kein Bericht"
grep -q "^Lief gerade: .* · kleines Bild · 1280×720" "$R" && ok "Bericht sagt, was lief" || bad "Bericht sagt nicht, was lief"
if [ "$SDK" -ge 31 ]; then
  grep -q "^Signal: SIGABRT" "$R" && grep -q "^Abgestürzt in: " "$R" && grep -q "^  #00 " "$R" && grep -q "^Offene Dateien: " "$R" \
    && ok "Bericht nennt Signal, Stelle und offene Dateien" || bad "Bericht unvollständig"
fi
LC_ALL=C grep -qP '[\x00-\x08\x0b-\x1f]|\xef\xbf\xbd' "$R" && bad "Zeichensalat im Bericht" || ok "nur lesbare Zeichen"
key KEYCODE_DPAD_CENTER; sleep 2; tree has "unerwartet beendet" && bad "Hinweis auf den Absturz geht mit OK nicht weg" || ok "OK schließt den Hinweis"
adb logcat -b crash -c
fi

if teil jetzt; then
say "== 20. Laufende Sendung bleibt aktuell"             # Sendungen von je einer Minute
control epg=60; adb shell am force-stop $P; adb shell run-as $P rm -f files/epg.json; hoch; start; sleep 8; start --es sd_screen LIVE; sleep 12
a="$(jetzt)"; shot 25-jetzt; sleep 95; b="$(jetzt)"; shot 25-jetzt-spaeter; say "Liste: „$a“ → „$b“"
[ -n "$a" ] && [ -n "$b" ] && [ "$a" != "$b" ] && ok "„Jetzt“ in der offenen Liste geht weiter" || bad "„Jetzt“ in der offenen Liste bleibt stehen"
if [ $TV = 1 ]; then                                   # ☰ (Fire TV) öffnet dasselbe Menü wie langes OK, INFO im Vollbild zeigt die Sendung
  enter_list >/dev/null; key KEYCODE_MENU; sleep 1; shot 25-menue-taste; tree has "^Programm & Erinnerungen" && ok "☰ öffnet das Menü" || bad "☰ öffnet kein Menü"; key KEYCODE_BACK
  key KEYCODE_DPAD_CENTER; sleep 10; da=0; for i in 1 2 3; do key KEYCODE_INFO; tree has "Jetzt: .*Sendung" && { da=1; break; }; done; shot 25-info-taste
  [ $da = 1 ] && ok "INFO zeigt die Sendung" || bad "INFO zeigt nichts"
  key KEYCODE_BACK; sleep 1; key KEYCODE_BACK
fi
if [ $TV = 0 ]; then
  enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 12; a="$(schirm)"; sleep 75; b="$(schirm)"; say "Sperrbildschirm: „$a“ → „$b“"
  case "$a|$b" in *Sendung*"|"*Sendung*) [ "$a" != "$b" ] && ok "auch am Sperrbildschirm" || bad "Sendung am Sperrbildschirm bleibt stehen" ;; *) bad "keine Sendung am Sperrbildschirm" ;; esac
  key KEYCODE_BACK
fi
control epg=0
fi

if teil taste; then
say "== 20b. Wiedergabetaste (Kopfhörer, Auto), obwohl nichts läuft"
# Android schickt sie an die App, die zuletzt etwas gespielt hat, und startet dafür ihren Dienst
hoch; start --es sd_screen LIVE; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 10; s="$(sound)"
key KEYCODE_BACK; sleep 2; key KEYCODE_BACK; sleep 1; start --es sd_screen FAVORITES; sleep 2; key KEYCODE_BACK; sleep 3; t="$(sound)"
key KEYCODE_HOME; sleep 2; crashed >/dev/null; adb logcat -b crash -c
prozess() { adb shell ps 2>/dev/null | tr -d '\r' | grep -E " $P\$" | awk '{print $2}'; [ "$SDK" -lt 26 ] || adb shell pidof $P | tr -d '\r'; }
tasten() { local k; for k in MEDIA_PLAY MEDIA_PLAY_PAUSE HEADSETHOOK; do key KEYCODE_$k; sleep 4; done; sleep 4; }
p1="$(prozess)"; tasten; p2="$(prozess)"
say "Ton vorher $s, zu $t · Prozess $p1 → $p2 · vorne $(top)"
crashed && bad "Absturz durch die Wiedergabetaste" || ok "Wiedergabetaste ohne Player: App läuft weiter"
# Android hat die App mitten in der Wiedergabe beendet – die Taste startet dann ihren Dienst in einem neuen Prozess
start --es sd_screen LIVE; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 10; key KEYCODE_HOME; sleep 3; s="$(sound)"; p1="$(prozess)"
adb shell run-as $P kill -9 $p1; sleep 4; t="$(prozess)"; tasten; p2="$(prozess)"
say "im Hintergrund Ton $s · beendet: $p1 → ${t:-keiner} · nach der Taste: ${p2:-keiner} · vorne $(top)"
crashed && bad "Absturz: Wiedergabetaste, nachdem Android die App beendet hat" || ok "Wiedergabetaste, nachdem Android die App beendet hat"
start --es sd_screen LIVE; sleep 15                                                  # wieder ganz da, bevor es weitergeht
fi

if teil netz; then
say "== 21. Netz weg und wieder da"
anschluss() { adb shell "echo | nc -w 2 10.0.2.2 8080 >/dev/null 2>&1 && echo ja" 2>/dev/null | tr -d '\r'; }
netz() { adb shell "svc wifi $1; svc data $1" >/dev/null 2>&1; }
warte_netz() { local i; for i in $(seq 1 40); do [ "$(anschluss)" = ja ] && return 0; sleep 0.5; done; say "  Netz kommt nicht wieder"; return 1; }
key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 2
hoch; start --es sd_screen LIVE; sleep 4; enter_list >/dev/null; key KEYCODE_DPAD_CENTER; sleep 10; s="$(sound)"
netz disable; sleep 5
if [ "$(anschluss)" = ja ]; then netz enable; say "HINWEIS Netz lässt sich an diesem Gerät nicht abschalten"
else
  sleep 85; n="$(streams)"; v="$(sound)"; shot 26-ohne-netz        # Puffer längst leer
  for i in 1 2 3; do tree has "Kein Netz" && break; sleep 3; done; [ $i -lt 3 ] || tree has "Kein Netz" && ok "Hinweis „Kein Netz“ im Bild" || bad "kein Hinweis, dass das Netz fehlt"
  netz enable; warte_netz; t0=$(date +%s); for i in $(seq 1 80); do [ "$(streams)" -gt "$n" ] && break; sleep 0.4; done; t=$(($(date +%s) - t0))
  sleep 6; shot 26-netz-wieder-da; say "vorher Ton $s, ohne Netz Ton $v · nach $t s wieder verbunden, Ton $(sound)"
  [ "$s" -ge 1 ] && [ "$v" -eq 0 ] && [ $t -le 5 ] && [ "$(sound)" -ge 1 ] && ok "Netz wieder da: Sender läuft gleich weiter" || bad "Sender kommt nach dem Ausfall nicht gleich wieder"
  key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 1
  netz disable; adb shell am force-stop $P; adb shell run-as $P sh -c "'rm -f files/catalog_*'"; sleep 3; start; sleep 20; shot 27-start-ohne-netz
  ui > /tmp/ui-ohne.xml; netz enable; warte_netz; sleep 20; hoch; start --es sd_screen LIVE; sleep 4; shot 27-start-netz-da
  if enter_list >/dev/null; then ok "ohne Netz gestartet: Senderliste kommt von selbst nach"; else bad "ohne Netz gestartet: Senderliste fehlt weiterhin"; fi
fi
fi

if teil archiv; then
say "== 22. Vergangene Sendungen"                         # jeder dritte Testsender hat ein Archiv, Sendungen zu je 30 Minuten
key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 2
control epg=1800; control archiv=hls; adb shell am force-stop $P; adb shell run-as $P rm -f files/epg.json; hoch; start; sleep 12
zum_archiv() {                                         # Sender mit Archiv suchen: antippen bzw. mit „menue“ lange drücken
  local i l t r b x y
  hoch; start --es sd_screen LIVE; sleep 5
  if [ $TV = 1 ]; then
    enter_list >/dev/null
    for i in $(seq 1 10); do case "$(focus)" in *"Vergangene Sendungen abrufbar"*) break ;; esac; key KEYCODE_DPAD_DOWN; done
    say "  Sender: $(focus)"
    if [ "${1:-}" = menue ]; then adb shell input keyevent --longpress KEYCODE_DPAD_CENTER; sleep 2; else key KEYCODE_DPAD_CENTER; fi
  else
    read -r l t r b <<< "$(tree bounds '^Vergangene Sendungen abrufbar$')"; x=$(((${l:-0} + ${r:-0}) / 2)); y=$(((${t:-0} + ${b:-0}) / 2))
    if [ "${1:-}" = menue ]; then adb shell input swipe $x $y $x $y 1500; else adb shell input tap $x $y; fi; sleep 2
  fi
}
eintrag() {                                            # in einer offenen Liste: am Fernseher mit ▼ hin, am Handy antippen
  local i
  if [ $TV = 0 ]; then tippe "$1"; return; fi
  for i in $(seq 1 9); do focus | grep -qE "$1" && { key KEYCODE_DPAD_CENTER; return 0; }; key KEYCODE_DPAD_DOWN; done
  say "  nicht gefunden: $1"; return 1
}
sendung() { zum_archiv menue; shot 28-menue; eintrag "^Vergangene Sendungen …"; sleep 4; shot 28-sendungen; eintrag "$1"; }
neu() { tail -n +$((Z + 1)) fake-xtream.log | grep -E "^ARCHIV"; }                  # was die App seither vom Archiv verlangt hat
weg() { neu | "$1" -1 | grep -oE "[+-][0-9]+ s\)" | grep -oE "[0-9]+"; }            # so viele Sekunden zurück beginnt der erste bzw. letzte Abschnitt
gesehen() { adb shell run-as $P cat files/positions.json 2>/dev/null | tr -d '\\' | grep -oE '"k":"a\|[^"]*","p":[0-9]+' | head -1 | grep -oE "[0-9]+$"; }
vor() { adb shell 'for i in 1 2 3 4 5 6 7 8; do input keyevent KEYCODE_MEDIA_FAST_FORWARD; sleep 0.4; done'; sleep 9; }
zu() { key KEYCODE_BACK; sleep 1; [ "$(top)" = ".PlayerActivity" ] && key KEYCODE_BACK; sleep 3; }

Z="$(wc -l < fake-xtream.log)"; sendung "Vergangenes 95"; sleep 12
say "vorne $(top) · Ton $(sound) · Anbieter: $(neu | tr '\n' ' ')"
[ "$(top)" = ".PlayerActivity" ] && [ "$(sound)" -ge 1 ] && neu | grep -q "m3u8" && bewegt 28-laeuft && ok "gespeicherte Sendung läuft (HLS)" || bad "gespeicherte Sendung läuft nicht"
vor; shot 28-gespult; say "nach dem Spulen: Ton $(sound)"; s="$(sound)"; zu; g="$(gesehen)"; say "vorne $(top) · gemerkt: ${g:-nichts} s"
[ "$s" -ge 1 ] && [ "${g:-0}" -ge 100 ] && [ "$(top)" = ".MainActivity" ] && ok "gespult, Stelle gemerkt" || bad "Spulen in der gespeicherten Sendung"

control archiv=ts; Z="$(wc -l < fake-xtream.log)"; sendung "Vergangenes 94"; sleep 16
say "vorne $(top) · Ton $(sound) · Anbieter: $(neu | tr '\n' ' ')"
[ "$(sound)" -ge 1 ] && neu | tail -1 | grep -q "[0-9]\.ts" && bewegt 28-strom && ok "läuft auch als Strom ohne Spulen" || bad "Strom ohne Spulen"
a="$(weg head)"; vor; b="$(weg tail)"; shot 28-strom-gespult; say "Spulen: beginnt ${a:-?} s, dann ${b:-?} s zurück · Ton $(sound)"
# 8× 10 s vor – kommen die Tasten am langsamen Emulator einzeln an, geht es jedes Mal zur nächsten Minute (genauer kann der Anbieter nicht)
[ "$(sound)" -ge 1 ] && [ -n "$b" ] && [ $((a - b)) -ge 60 ] && [ $((a - b)) -le 540 ] && ok "Spulen verbindet neu, ab der richtigen Minute" || bad "Spulen im Strom"
zu

control archiv=hls
while [ $(($(date +%s) % 1800)) -lt 150 ]; do sleep 10; done                        # die Sendung muss schon eine Weile laufen
Z="$(wc -l < fake-xtream.log)"; start --es sd_screen LIVE --ez sd_hold true; sleep 2; zum_archiv; sleep 10; n1="$(streams)"
# Wo der Knopf ist, falls sich die Oberfläche nicht ablesen lässt (Zeitanzeige läuft): am Fernseher gleich nach ▼, am Handy je nach Navigationsleiste
LINKS=0; BEI="2060 937"; [ "$SDK" -lt 31 ] && BEI="1934 1002"
anfang() {                                             # Knopf in der Leiste unten: am Fernseher OK, OK, ▼, dann nach links bzw. rechts
  local i f l t r b
  if [ $TV = 0 ]; then
    key KEYCODE_MEDIA_PAUSE
    read -r l t r b <<< "$(tree bounds "$1")"; [ -n "${b:-}" ] && BEI="$(((l + r) / 2)) $(((t + b) / 2))" || say "  blind auf $BEI"
    for i in 1 2 3; do                                 # zu sehen? sonst die Leiste mit einem Tippen herholen
      shot "28-knopf${2:-}"; python3 scripts/picture_check.py --icon "$OUT-28-knopf${2:-}.png" $BEI && { adb shell input tap $BEI; return 0; }
      adb shell input tap 500 500; sleep 1
    done
    return 1
  fi
  adb shell "input keyevent KEYCODE_DPAD_CENTER; sleep 1.5; input keyevent KEYCODE_DPAD_CENTER; sleep 1; input keyevent KEYCODE_MEDIA_PAUSE; input keyevent KEYCODE_DPAD_DOWN; input keyevent KEYCODE_DPAD_DOWN"
  for i in 0 1 2 3 4 5; do
    sleep 1; f="$(focus)"
    [ -n "$f" ] || break
    grep -qE "$1" <<< "$f" && { LINKS=$i; shot "28-knopf${2:-}"; key KEYCODE_DPAD_CENTER; return 0; }
    adb shell input keyevent KEYCODE_DPAD_LEFT
  done
  [ -z "$f" ] || return 1
  say "  blind $LINKS× nach links"; while [ $i -lt $LINKS ]; do adb shell input keyevent KEYCODE_DPAD_LEFT; i=$((i + 1)); done
  sleep 1; shot "28-knopf${2:-}"; key KEYCODE_DPAD_CENTER
}
if anfang "^Sendung von Anfang an"; then
  sleep 12; shot 28-von-anfang; say "Anbieter: $(neu | tr '\n' ' ') · Ton $(sound) · seit Beginn $(($(date +%s) % 1800)) s"
  c="$(weg tail)"; [ -n "$c" ] && [ "$c" -le 1810 ] && [ "$(sound)" -ge 1 ] && ok "laufende Sendung von Anfang an" || bad "laufende Sendung von Anfang an (siehe Foto 28-knopf)"
  n2="$(streams)"
  if anfang "^Zum Live-Bild" -live; then sleep 10; shot 28-live; say "Verbindungen $n1 → $n2 → $(streams) · Ton $(sound)"; [ "$(streams)" -gt "$n2" ] && [ "$(sound)" -ge 1 ] && ok "und zurück zum laufenden Bild" || bad "zurück zum laufenden Bild (siehe Foto 28-knopf-live)"
  else bad "Knopf „Zum Live-Bild“ nicht erreichbar"; fi
else bad "Knopf „Sendung von Anfang an“ nicht erreichbar"; shot 28-knopf; fi
start --es sd_screen LIVE --ez sd_hold false; sleep 1; zu
control archiv=aus; sendung "Vergangenes 93"; sleep 14; shot 28-weg; da=0; for i in 1 2 3; do tree has "nicht \(mehr\) gespeichert" && { da=1; break; }; done
[ $da = 1 ] && ok "nicht mehr gespeichert: sagt es" || say "HINWEIS Meldung nicht abgelesen (siehe Foto 28-weg)"
zu; control archiv=hls; control epg=0
fi

crashed && bad "Absturz/abgefangener Fehler in den letzten Schritten"
say "== Ergebnis: $([ $fail = 0 ] && echo bestanden || echo FEHLER)"
exit $fail
