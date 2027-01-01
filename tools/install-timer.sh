#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
units=${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user
name=kde-connect-extensions
mkdir -p "$units"
cat >"$units/$name.service" <<EOF
[Unit]
Description=Rebase and test KDE Connect extensions against upstream releases

[Service]
Type=oneshot
WorkingDirectory=${PWD//%/%%}
EnvironmentFile=-%E/kde-connect-extensions.env
ExecStart=/usr/bin/bash tools/weekly.sh
TimeoutStartSec=1h
Nice=10
NoNewPrivileges=yes
PrivateTmp=yes
EOF
cat >"$units/$name.timer" <<'EOF'
[Unit]
Description=Weekly KDE Connect extension rebuild

[Timer]
OnCalendar=Mon *-*-* 09:00:00
Persistent=true

[Install]
WantedBy=timers.target
EOF
systemctl --user daemon-reload
systemctl --user enable --now "$name.timer"
systemctl --user list-timers "$name.timer"
