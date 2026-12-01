#!/bin/sh
# Intercepts http(s):// URLs launched by Grok Build on DISPLAY=:1 and relays them
# to the foreground Grok Build Android APK via grok-web-bridge (:18086) so Android 16's
# Background Activity Launch restrictions never block Chrome from opening.
URL="$1"
case "$URL" in
    http://*|https://*)
        if command -v python3 >/dev/null 2>&1; then
            RES=$(python3 - "$URL" << 'PYEOF' 2>/dev/null
import json, sys, urllib.request
payload = json.dumps({"url": sys.argv[1]}).encode("utf-8")
req = urllib.request.Request(
    "http://127.0.0.1:18086/api/host-open-url",
    data=payload,
    headers={"Content-Type": "application/json"},
    method="POST",
)
try:
    with urllib.request.urlopen(req, timeout=2) as r:
        data = json.loads(r.read().decode("utf-8"))
        print("DELIVERED" if data.get("delivered") else "FALLBACK")
except Exception:
    print("FALLBACK")
PYEOF
            )
            if [ "$RES" = "DELIVERED" ]; then
                exit 0
            fi
        fi
        exec /usr/bin/url_forwarder_wrapper "$URL"
        ;;
    *)
        exec /usr/bin/xdg-open "$@"
        ;;
esac
