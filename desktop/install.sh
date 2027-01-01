#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cmake --install .build/linux --prefix "$HOME/.local"
# KF6 discovers KDE Connect plugins through Qt's search path. Include the settings
# app as well as the daemon, without touching the distribution's plugin directory.
config=${XDG_CONFIG_HOME:-$HOME/.config}/environment.d
mkdir -p "$config"
cat > "$config/80-kdeconnect-llm.conf" <<'EOF'
QT_PLUGIN_PATH=${HOME}/.local/lib/kdeconnect-llm${QT_PLUGIN_PATH:+:$QT_PLUGIN_PATH}
EOF
systemctl --user daemon-reload
systemd-run --user --collect --property=PartOf=graphical-session.target \
    --setenv="QT_PLUGIN_PATH=$HOME/.local/lib/kdeconnect-llm${QT_PLUGIN_PATH:+:$QT_PLUGIN_PATH}" \
    "$(command -v kdeconnectd)" --replace
