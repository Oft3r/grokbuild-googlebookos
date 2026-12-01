#!/usr/bin/env bash
set -euo pipefail

export DISPLAY=":1"
export HOME="${HOME:-/home/droid}"
export USER="${USER:-droid}"
export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"
export DBUS_SESSION_BUS_ADDRESS="unix:path=${XDG_RUNTIME_DIR}/bus"
export ELECTRON_OZONE_PLATFORM_HINT="x11"
export GTK_THEME="Adwaita:dark"
export PATH="/usr/local/lib/grok-bin:$PATH"
export BROWSER="/usr/local/lib/grok-bin/xdg-open"
unset WAYLAND_DISPLAY

SCALE_FACTOR="${GROK_SCALE_FACTOR:-1.15}"

cleanup() {
    kill "${APP_WATCHDOG_PID:-}" "${OB_PID:-}" "${VNC_PID:-}" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

# Clean up stale X11 lock if left behind after hard VM shutdown
rm -f /tmp/.X1-lock /tmp/.X11-unix/X1

# Start Xtigervnc with dynamic remote resize (RANDR / ExtendedDesktopSize)
/usr/bin/Xtigervnc :1 \
    -localhost yes \
    -SecurityTypes None \
    -AlwaysShared \
    -AcceptSetDesktopSize=1 \
    -geometry 1600x900 -FrameRate 60 -CompareFB 1 \
    -depth 24 \
    -dpi 96 \
    -rfbport 5901 \
    -pn &
VNC_PID=$!

# Wait for X11 display :1 to accept connections
for _ in $(seq 1 50); do
    if xset -display :1 q >/dev/null 2>&1; then
        break
    fi
    sleep 0.1
done

# Dark obsidian background matching Grok Build so there is never a gray flash
xsetroot -display :1 -solid "#0B0D12" || true

# Bidirectional X11 <-> VNC clipboard sync
vncconfig -display :1 -nowin &
autocutsel -display :1 -fork || true
autocutsel -display :1 -selection PRIMARY -fork || true

# Start borderless, auto-maximizing Openbox WM
openbox --config-file "$HOME/.config/grok-openbox/rc.xml" &
OB_PID=$!
sleep 0.5

# Ensure single-instance lock isn't held by an older Wayland session
for p in $(ps -eo pid,args | awk '/\/usr\/share\/cursor\/cursor/ && !/--type=/ && !/\.js/ {print $1}'); do
    kill "$p" 2>/dev/null || true
done
sleep 0.5

# Keep Grok Build alive inside the dedicated X11 display
(
    while kill -0 "$VNC_PID" 2>/dev/null; do
        /usr/share/cursor/cursor \
            --ozone-platform=x11 \
            --disable-gpu \
            --password-store=basic \
            --force-device-scale-factor="$SCALE_FACTOR" \
            --wait || true
        sleep 1
    done
) &
APP_WATCHDOG_PID=$!

wait "$VNC_PID"
