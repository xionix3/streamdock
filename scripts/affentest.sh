#!/usr/bin/env bash
# Nur zum Nachsehen: Namensauflösung und Let’s Encrypt auf alten Android-Fassungen
set -u
OUT="$1"; P=at.streamdock.app; mkdir -p "$(dirname "$OUT")"; LOG="$OUT-log.txt"; : > "$LOG"
say() { echo "$*" | tee -a "$LOG"; }
H=valid-isrgrootx1.letsencrypt.org
say "Rechner: $(getent hosts $H) · $(curl -sI --max-time 15 https://$H | head -1)"
say "Rechner fragt 8.8.8.8: $(command -v dig >/dev/null && dig +short +time=3 +tries=1 @8.8.8.8 $H | head -2 | tr '\n' ' ')"
grep -v '^#' /etc/resolv.conf | tee -a "$LOG"
for i in 1 2 3; do inst="$(adb install -r app/build/outputs/apk/direct/debug/app-direct-debug.apk 2>&1 | tail -1)"; case "$inst" in *Success*) break ;; esac; sleep 20; done
say "Installation: $inst"
adb root; sleep 8; adb wait-for-device
sleep 30
zeig() {
  say "--- $1"
  say "$(adb shell getprop 2>/dev/null | tr -d '\r' | grep -i 'dns')"
  for z in 10.0.2.2 10.0.2.3 8.8.8.8 $H; do say "ping $z: $(adb shell "ping -c 1 -W 5 $z" 2>&1 | tr -d '\r' | sed -n '1,2p' | tr '\n' ' ')"; done
}
bild() {
  adb logcat -c
  adb shell pm clear $P >/dev/null; adb shell am start -n $P/.MainActivity --es sd_xtream "'https://$H|a|b'" >/dev/null 2>&1; sleep 25
  adb exec-out screencap -p > "$OUT-$1.png" 2>/dev/null || { adb shell screencap -p /sdcard/b.png; adb pull /sdcard/b.png "$OUT-$1.png" >/dev/null 2>&1; }
  adb logcat -d 2>/dev/null | grep -iE "unknownhost|CertPath|SSLHandshake|letsencrypt|resolv" | tail -15 >> "$LOG"
}
zeig "wie gestartet"; bild 1
say "$(adb shell ndc network list 2>&1 | tr -d '\r' | head -8)"
say "$(adb shell dumpsys connectivity 2>/dev/null | tr -d '\r' | grep -iE 'dns|netid|NetworkAgentInfo' | cut -c1-300 | head -12)"
for n in 100 101 102 103; do say "ndc $n: $(adb shell ndc resolver setnetdns $n "''" 8.8.8.8 1.1.1.1 2>&1 | tr -d '\r')"; done
zeig "nach setnetdns 8.8.8.8"; bild 2
for n in 100 101 102 103; do say "ndc $n: $(adb shell ndc resolver setnetdns $n "''" 10.0.2.3 2>&1 | tr -d '\r')"; done
zeig "nach setnetdns 10.0.2.3"; bild 3
IP="$(getent ahostsv4 $H | head -1 | cut -d' ' -f1)"
say "hosts: $(adb remount 2>&1 | tail -1) $(adb shell "mount -o rw,remount /system; echo '$IP $H' >> /system/etc/hosts; cat /system/etc/hosts" 2>&1 | tr -d '\r' | tr '\n' ' ')"
zeig "mit hosts"; bild 4
say "== Ergebnis: OK"
