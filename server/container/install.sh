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
