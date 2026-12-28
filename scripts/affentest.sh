#!/usr/bin/env bash
# Nur zum Nachsehen: Let’s Encrypt auf alten Android-Fassungen
set -u
OUT="$1"; P=at.streamdock.app; mkdir -p "$(dirname "$OUT")"; LOG="$OUT-log.txt"; : > "$LOG"
say() { echo "$*" | tee -a "$LOG"; }
for i in 1 2 3; do inst="$(adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk 2>&1 | tail -1)"; case "$inst" in *Success*) break ;; esac; sleep 20; done
say "Installation: $inst"
sleep 40
for h in valid.x1 valid.x2 valid.yr valid.ye expired.x1; do
  H=$h.test-certs.letsencrypt.org
  say "$h: Rechner $(curl -s -o /dev/null -m 15 -w '%{http_code} %{ssl_verify_result}' https://$H/player_api.php) · Emulator $(adb shell "ping -c 1 -W 5 $H" 2>&1 | tr -d '\r' | sed -n '1,2p' | tr '\n' ' ' | cut -c1-160)"
  adb logcat -c
  adb shell pm clear $P >/dev/null; adb shell am start -n $P/.MainActivity --es sd_xtream "'https://$H|a|b'" >/dev/null 2>&1; sleep 22
  adb exec-out screencap -p > "$OUT-$h.png" 2>/dev/null || { adb shell screencap -p /sdcard/b.png; adb pull /sdcard/b.png "$OUT-$h.png" >/dev/null 2>&1; }
  adb logcat -d 2>/dev/null | grep -iE "CertPath|SSLHandshake|Trust anchor|expired" | tail -5 >> "$LOG"
done
say "== Ergebnis: OK"
