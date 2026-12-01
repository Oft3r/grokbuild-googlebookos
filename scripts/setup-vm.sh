#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "=== [1/7] Installing dependencies and Anysphere GPG key ==="
sudo apt-get update
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y \
    gpg wget curl apt-transport-https unattended-upgrades python3 \
    tigervnc-standalone-server openbox novnc websockify autocutsel wmctrl xdotool x11-xserver-utils

curl -fsSL https://downloads.cursor.com/keys/anysphere.asc | gpg --dearmor > /tmp/anysphere.gpg
sudo install -D -o root -g root -m 644 /tmp/anysphere.gpg /usr/share/keyrings/anysphere.gpg
rm -f /tmp/anysphere.gpg

sudo tee /etc/apt/sources.list.d/cursor.sources >/dev/null << 'EOF'
Types: deb
URIs: https://downloads.cursor.com/aptrepo
Suites: stable
Components: main
Architectures: arm64
Signed-By: /usr/share/keyrings/anysphere.gpg
EOF

echo "=== [2/7] Installing Grok Build (cursor ARM64) ==="
sudo apt-get update
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y cursor

echo "=== [3/7] Installing Wayland pointer-alignment proxy (for optional terminal launch) ==="
sudo install -m 755 "$SCRIPT_DIR/wayland-electron-proxy.py" /usr/local/bin/wayland-electron-proxy.py
mkdir -p "$HOME/.config/systemd/user"
cat << 'EOF' > "$HOME/.config/systemd/user/wayland-electron-proxy.service"
[Unit]
Description=Wayland CSD-Shadow Fix Proxy for Electron Apps (Grok Build / VS Code)
After=sommelier.service

[Service]
Type=simple
ExecStart=/usr/bin/python3 /usr/local/bin/wayland-electron-proxy.py
Restart=always
RestartSec=1

[Install]
WantedBy=default.target
EOF

echo "=== [4/7] Configuring CLI Wayland flags & APT self-healing hook ==="
sudo tee /usr/local/sbin/cursor-wayland-fix.sh >/dev/null << 'EOF'
#!/bin/sh
ln -sf /usr/share/cursor/bin/cursor /usr/bin/cursor
ln -sf /usr/share/cursor/bin/grok-build /usr/bin/grok-build

for F in /usr/share/cursor/bin/cursor /usr/share/cursor/bin/grok-build; do
    [ -f "$F" ] || continue
    if grep -q -- '--ozone-platform=wayland --disable-gpu "\$@"' "$F" < /dev/null && ! grep -q 'wayland-electron-0' "$F" < /dev/null; then
        sed -i 's|ELECTRON_RUN_AS_NODE=1 "$ELECTRON" "$CLI" --ozone-platform=wayland --disable-gpu "$@"|if [ -S "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/wayland-electron-0" ] \&\& [ "${WAYLAND_DISPLAY:-wayland-proxy-0}" = "wayland-proxy-0" ]; then WAYLAND_DISPLAY="wayland-electron-0"; export WAYLAND_DISPLAY; fi; ELECTRON_RUN_AS_NODE=1 "$ELECTRON" "$CLI" --ozone-platform=wayland --disable-gpu "$@"|' "$F"
        UPDATED=1
    elif ! grep -q -- '--ozone-platform=wayland' "$F" < /dev/null; then
        sed -i 's|ELECTRON_RUN_AS_NODE=1 "$ELECTRON" "$CLI" "$@"|if [ -S "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/wayland-electron-0" ] \&\& [ "${WAYLAND_DISPLAY:-wayland-proxy-0}" = "wayland-proxy-0" ]; then WAYLAND_DISPLAY="wayland-electron-0"; export WAYLAND_DISPLAY; fi; ELECTRON_RUN_AS_NODE=1 "$ELECTRON" "$CLI" --ozone-platform=wayland --disable-gpu "$@"|' "$F"
        UPDATED=1
    fi
done
if [ "${UPDATED:-0}" -eq 1 ]; then
    systemctl try-restart grok-desktop.service >/dev/null 2>&1 || true
fi
exit 0
EOF
sudo chmod 755 /usr/local/sbin/cursor-wayland-fix.sh
sudo /usr/local/sbin/cursor-wayland-fix.sh

sudo tee /etc/apt/apt.conf.d/51unattended-upgrades-cursor >/dev/null << 'EOF'
Unattended-Upgrade::Origins-Pattern {
    "site=downloads.cursor.com";
};
EOF

sudo tee /etc/apt/apt.conf.d/99cursor-wayland-fix >/dev/null << 'EOF'
DPkg::Post-Invoke { "/usr/local/sbin/cursor-wayland-fix.sh || true"; };
EOF

echo "=== [5/7] Configuring persistent auth & single native window bar ==="
mkdir -p "$HOME/.cursor" "$HOME/.config/Cursor/User" "$HOME/.config/grok-openbox"
if [ ! -f "$HOME/.cursor/argv.json" ]; then
cat << 'EOF' > "$HOME/.cursor/argv.json"
{
	"enable-crash-reporter": true,
	"ozone-platform": "wayland",
	"disable-gpu": true,
	"password-store": "basic"
}
EOF
fi

python3 - << 'PYEOF'
import json, os
p = os.path.expanduser("~/.config/Cursor/User/settings.json")
data = {}
if os.path.exists(p):
    with open(p) as f:
        data = json.load(f)
data["window.controlsStyle"] = "hidden"
with open(p, "w") as f:
    json.dump(data, f, indent=4)
    f.write("\n")
PYEOF

echo "=== [6/7] Installing Openbox config, headless desktop session & HiDPI noVNC client ==="
cp "$SCRIPT_DIR/openbox-rc.xml" "$HOME/.config/grok-openbox/rc.xml"
sudo install -m 755 "$SCRIPT_DIR/grok-desktop-session.sh" /usr/local/bin/grok-desktop-session.sh

sudo mkdir -p /usr/local/share/grok-novnc
sudo ln -sfn /usr/share/novnc/core /usr/local/share/grok-novnc/core
sudo ln -sfn /usr/share/novnc/vendor /usr/local/share/grok-novnc/vendor
sudo install -m 644 "$SCRIPT_DIR/grok-novnc-index.html" /usr/local/share/grok-novnc/index.html

echo "=== [7/7] Installing systemd services (grok-desktop & grok-novnc :18086) ==="
sudo tee /etc/systemd/system/grok-desktop.service >/dev/null << EOF
[Unit]
Description=Grok Build Headless X11 Desktop (TigerVNC :1 + Openbox)
After=network.target

[Service]
Type=simple
User=$USER
WorkingDirectory=$HOME
Environment="HOME=$HOME"
Environment="USER=$USER"
Environment="GROK_SCALE_FACTOR=1.15"
ExecStart=/usr/local/bin/grok-desktop-session.sh
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
EOF

sudo tee /etc/systemd/system/grok-novnc.service >/dev/null << EOF
[Unit]
Description=Grok Build noVNC WebSocket Bridge (:18086 -> 127.0.0.1:5901)
After=grok-desktop.service
Requires=grok-desktop.service

[Service]
Type=simple
User=$USER
ExecStart=/usr/bin/websockify --web=/usr/local/share/grok-novnc 0.0.0.0:18086 127.0.0.1:5901
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
EOF

systemctl --user daemon-reload
systemctl --user enable --now wayland-electron-proxy.service
sudo systemctl daemon-reload
sudo systemctl enable --now grok-desktop.service grok-novnc.service

echo "=== Setup completed successfully! ==="
