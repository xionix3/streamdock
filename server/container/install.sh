#!/bin/sh
# Updater und seine systemd-Units aus /opt/streamdock-sync/container einrichten (als root im Container).
# Läuft bei der Installation und nach jedem Selbst-Update.
set -e
d=$(dirname "$0")
install -m 0755 "$d/streamdock-sync-selfupdate" /usr/local/bin/streamdock-sync-selfupdate
for u in streamdock-sync-selfupdate.service streamdock-sync-selfupdate.timer streamdock-sync-selfupdate.path; do
  install -m 0644 "$d/$u" "/etc/systemd/system/$u"
done
systemctl daemon-reload
systemctl enable -q streamdock-sync-selfupdate.timer streamdock-sync-selfupdate.path
systemctl restart streamdock-sync-selfupdate.timer streamdock-sync-selfupdate.path
# ffmpeg für „Ton umwandeln“ beim Fernsehen im Browser (Dolby AC-3 → AAC) – einmalig im Hintergrund nachinstallieren
# (eigene systemd-Unit: sonst beendet systemd den Hintergrundprozess mit dem Update-Dienst)
if ! command -v ffmpeg >/dev/null 2>&1 && command -v apt-get >/dev/null 2>&1; then
  cmd='DEBIAN_FRONTEND=noninteractive apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends ffmpeg'
  if command -v systemd-run >/dev/null 2>&1; then
    systemctl is-active -q streamdock-ffmpeg-install 2>/dev/null || \
      systemd-run -q --unit=streamdock-ffmpeg-install --collect sh -c "$cmd >/var/log/streamdock-ffmpeg.log 2>&1" || true
  else
    nohup sh -c "$cmd" >/var/log/streamdock-ffmpeg.log 2>&1 </dev/null &
  fi
fi
