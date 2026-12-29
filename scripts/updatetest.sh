#!/usr/bin/env bash
# Update über die vorige öffentliche Fassung (alt.apk, gleich unterschrieben – baut ui-test.yml im Branch test/ui-update… mit):
# Bleiben Anbieter, Favoriten, angefangene Filme, Einstellungen und Erinnerungen, startet die neue Fassung mit den alten Daten?
#   scripts/updatetest.sh out/handy     → out/handy-log.txt, out/handy-*.png; Exit-Code 1 bei Fehlern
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
ui() { adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null; }
tree() { ui | python3 scripts/ui_tree.py "$@"; }
tippe() {                                              # $1 = Text (Regex), $2 = Dauer in ms (lang drücken), $3 = last
  local l t r b; read -r l t r b <<< "$(tree "${3:-bounds}" "$1")"; [ -n "${b:-}" ] || { say "   nicht gefunden: $1"; return 1; }
  local x=$(((l + r) / 2)) y=$(((t + b) / 2)); if [ -n "${2:-}" ]; then adb shell input swipe $x $y $x $y "$2"; else adb shell input tap $x $y; fi; sleep 2
}
wartet() { local i; for i in $(seq 1 "${2:-15}"); do tree has "$1" && return 0; sleep 1; done; return 1; }
datei() { adb shell "run-as $P cat $1" 2>/dev/null; }
stuerzt() { local c; c="$(adb logcat -d -b crash 2>/dev/null | grep -A20 -E "Process: $P|>>> $P" | head -30)"; [ -n "$c" ] || return 1; bad "$1: Absturz"; echo "$c" | tee -a "$LOG"; adb logcat -b crash -c; return 0; }
TV=0; adb shell pm list features 2>/dev/null | grep -q leanback && TV=1
hoch() { [ $TV = 1 ] && return; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0; sleep 2; }

adb install -r alt.apk >/dev/null && say "Gerät: $(adb shell getprop ro.product.model | tr -d '\r') · Android $(adb shell getprop ro.build.version.release | tr -d '\r') · alte Fassung installiert"
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell settings put global hide_error_dialogs 1         # „Pixel Launcher reagiert nicht“ läge sonst über allem
adb logcat -b crash -c; sleep 30
start --es sd_xtream "'http://10.0.2.2:8080|test|test'"; sleep 45
start --es sd_screen LIVE; wartet "^[A-Z][A-Z]: " 60 || bad "alte Fassung: Senderliste nicht geladen"
tippe "^[A-Z][A-Z]: " 900; tippe "Mehrere ausw"; tippe "^Alle$" "" last; tippe "^Zu Favoriten$"; tippe "Neue Gruppe"
adb shell input text Altbestand; sleep 1; adb shell input keyevent KEYCODE_ENTER; sleep 1; tippe "^OK$|Anlegen|Hinzuf"; sleep 3
start --es sd_screen MOVIES; sleep 5; if [ $TV = 1 ]; then adb shell input keyevent KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT; sleep 1; fi
tippe "^[A-Z][A-Z] - "; sleep 45; adb shell input keyevent KEYCODE_BACK; sleep 2; adb shell input keyevent KEYCODE_BACK; sleep 3; hoch
start --es sd_screen FAVORITES; sleep 4; foto alt-favoriten
adb shell input keyevent KEYCODE_HOME; sleep 3; adb shell am force-stop $P; T="$(adb shell date +%s | tr -d '\r')"
printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"list\">[{&quot;id&quot;:&quot;t1&quot;,&quot;title&quot;:&quot;Test&quot;,&quot;channel&quot;:&quot;Sender&quot;,&quot;source&quot;:&quot;testanbieter&quot;,&quot;streamId&quot;:&quot;100003&quot;,&quot;start&quot;:$((T + 7200)),&quot;end&quot;:$((T + 9000)),&quot;switch&quot;:false}]</string></map>" \
  | adb shell "run-as $P sh -c 'cat > shared_prefs/reminders.xml'"
start; sleep 12; adb shell input keyevent KEYCODE_HOME; sleep 3
mkdir -p stand; datei files/favorites.json > stand/fav-alt.json; datei files/positions.json > stand/pos-alt.json; datei shared_prefs/settings.xml > stand/set-alt.xml
stuerzt "alte Fassung"
adb shell dumpsys alarm > stand/alarm-alt.txt 2>/dev/null

adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk >/dev/null && say "neue Fassung darüber installiert"; sleep 15
stuerzt "nach dem Update"
adb shell dumpsys alarm 2>/dev/null | grep -q "$P.REMINDER" && ok "Erinnerung nach dem Update wieder geplant" || bad "Erinnerung nach dem Update nicht geplant"
adb shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $P/.MainActivity >/dev/null 2>&1
wartet "Altbestand" 60 && ok "Favoriten-Gruppe ist da" || bad "Favoriten-Gruppe fehlt"
foto neu-favoriten; stuerzt "neue Fassung startet"
wartet "^[A-Z][A-Z]: " 20 && ok "Favoriten sind da" || bad "Favoriten fehlen"
start --es sd_screen MOVIES; sleep 6; foto neu-filme; tree has "^[A-Z][A-Z] - " && ok "Filme sind da" || bad "Filme fehlen"
start --es sd_screen LIVE; sleep 4; tippe "^[A-Z][A-Z]: "; sleep 8; foto neu-player; adb shell input keyevent KEYCODE_BACK; sleep 3; adb shell input keyevent KEYCODE_HOME; sleep 3
stuerzt "neue Fassung bedient"
datei files/favorites.json > stand/fav-neu.json; datei files/positions.json > stand/pos-neu.json; datei shared_prefs/settings.xml > stand/set-neu.xml
python3 - <<'PY' | tee -a "$LOG"
import json, xml.etree.ElementTree as E
def fav(f):
    d = json.load(open(f)); return sorted((x.get("group"), x.get("name") or x.get("anchorKey") or x.get("id")) for x in d.get("favorites", d if isinstance(d, list) else []))
a, b = fav("stand/fav-alt.json"), fav("stand/fav-neu.json")
print("%s %d Favoriten vorher, %d nachher" % ("OK    " if a and a == b else "FEHLER", len(a), len(b)))
pa, pb = open("stand/pos-alt.json").read(), open("stand/pos-neu.json").read()       # „Weiterschauen“ (gibt es seit Ende 2026)
if pa.strip(): print("%s angefangene Filme: %d Zeichen vorher, %d nachher" % ("OK    " if len(pb) >= len(pa) - 20 else "FEHLER", len(pa), len(pb)))
def prefs(f): return {n.get("name"): (n.tag, n.get("value") or n.text or sorted(x.text or "" for x in n)) for n in E.parse(f).getroot()}
a, b = prefs("stand/set-alt.xml"), prefs("stand/set-neu.xml")
weg = [k for k in a if k not in b]; anders = [k for k in a if k in b and a[k] != b[k]]
print("%s Einstellungen: %d vorher, fehlen: %s, geändert: %s" % ("FEHLER" if weg else "OK    ", len(a), weg or "keine", anders or "keine"))
PY
grep -q "^FEHLER" "$LOG" && fail=1
[ $fail = 0 ] && say "== Ergebnis: OK" || say "== Ergebnis: FEHLER"
exit $fail
