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
#  11. Absturz im System-Code (absichtlich ausgelöst): Beim nächsten Start steht ein lesbarer Bericht bereit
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
  local r=1 m i                                        # bis zu drei Mal: Das Testbild bewegt sich an manchen Stellen kaum
  for i in 1 2 3; do
    sleep 2; adb exec-out screencap -p > "$OUT-spaeter.png"
    m="$(python3 scripts/picture_check.py --moved "$OUT-$1.png" "$OUT-spaeter.png")" && { r=0; break; }
  done
  rm -f "$OUT-spaeter.png"; say "  Bild: $m"; return $r
}
# Kleines Bild prüfen: Leiste da, Bild läuft (nicht schwarz), Fokus vollständig darüber. $1 = Name des Fotos
mini_ok() {
  local bar f pic; shot "$1"
  bar="$(tree bounds "$BAR")" || { say "  keine Leiste mit kleinem Bild"; return 1; }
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
  c="$(adb logcat -d -b crash 2>/dev/null | grep -A12 -E "Process: $P" | head -16)"
  c="$c$(adb shell run-as $P cat files/crash-last.txt 2>/dev/null | head -14)"
  [ -n "$c" ] && { say "ABSTURZ/FEHLER:"; echo "$c" | tee -a "$LOG"; adb shell run-as $P rm -f files/crash-last.txt 2>/dev/null; return 0; }
  return 1
}

start; sleep 10; start --es sd_xtream "'http://10.0.2.2:8080|test|test'"; sleep 60
if [ $TV = 0 ]; then
  say "== 15. Handy quer"
  adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1
  start --es sd_screen LIVE; sleep 6; shot 19-quer
  q="$(tree bounds "Einstellunge")"; say "Einstellungen in der Seitenleiste: ${q:-nicht zu sehen}"; read -r l t r b <<< "${q:-0 0 0 0}"
  if [ $((b - t)) -gt 60 ] && adb shell input tap $(((l + r) / 2)) $(((t + b) / 2)) && sleep 4 && tree has "Jetzt synchronisieren|Nicht angemeldet"; then
    ok "quer: Einstellungen erreichbar"; else bad "quer: Einstellungen nicht erreichbar"; fi
  shot 19-quer-einstellungen
  adb shell settings put system user_rotation 0; sleep 4
fi

say "== Ergebnis: $([ $fail = 0 ] && echo bestanden || echo FEHLER)"
exit $fail
