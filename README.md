# Grok Build (formerly Cursor) on GooglebookOS (Android Laptop ARM64) — Complete Guide, Scripts & Native APK

This repository contains the complete, in-depth technical guide, Debian 13 ARM64 Linux VM automation scripts, and the native Android wrapper application (**`GrokBuild-debug.apk`**) to run **Grok Build (`cursor` ARM64)** on **GooglebookOS / Android Laptop** as a standalone desktop-grade application.

### Key Highlights

* **Native Android App Drawer App (`GrokBuild-debug.apk`):** Dedicated adaptive vector icon in the Android app drawer, taskbar, and Recents — no need to manually open Terminal or type commands.
* **Automatic Linux VM Wakeup:** If the Debian Terminal VM is asleep, the APK wakes `com.android.virtualization.terminal` in the background, waits until Grok Build is reachable, and automatically brings itself back to the front.
* **Full Multi-Window, Borderless Dialogs & Bi-Directional OAuth/MCP Support:** Running inside a dedicated **Openbox + Xtigervnc** headless session enables instant focus switching between the **Editor** window, the rewritten **Agents Window (`workbench.glass.main.js`)**, and borderless always-on-top centered dialogs. Built-in dark overlays (`files.simpleDialog.enable`, `window.dialogStyle: custom`), dark GTK3 styling, foreground outbound browser relay (`Connect Slack`, `Connect GitHub`, MCP OAuth), and inbound `cursor://` / `grok-build://` deep-link forwarding make project opening and OAuth flows work seamlessly between Android Chrome and Grok Build.
* **CSWSH Security & OAuth Relay Gateway:** A lightweight Node.js local gateway ([`grok_web_bridge.js`](scripts/grok_web_bridge.js)) fronts internal `websockify` (`127.0.0.1:18087`), strictly rejecting external WebSocket `Origin` headers (blocking Cross-Site WebSocket Hijacking), relaying outbound `http(s)://` links to the foreground APK over SSE (`GET /api/events` + loopback `POST /api/host-open-url`), and exposing a non-browser `POST /api/open-url` endpoint restricted exclusively to `cursor://` and `grok-build://` URIs.
* **Single Native Window Bar:** Openbox strips all outer Linux window borders (`decor=no`, `maximized=yes`) and `"window.controlsStyle": "hidden"` disables Grok Build's internal minimize/maximize/close controls, leaving only Android's single native window bar.
* **Native GooglebookOS System Pointer, 1:1 Accuracy & Full Hover Support:** Disables `noVNC`'s touch-fallback fake `<canvas>` cursor, eliminates Electron's `(16, 10)` Wayland CSD shadow pointer offset, and bridges native Android `MotionEvent.ACTION_HOVER_MOVE` + DOM `pointermove` directly into `HiDpiRFB` — solving Chromium Android WebView's dropped-hover bug (`noVNC #1727`) so menu gliding (`File` → `Edit` → `Selection`), tooltips, and hover highlights work smoothly even immediately after clicks.
* **Bi-Directional Android ↔ Grok Build Clipboard Bridge:** Custom JavaScript interface (`AndroidClipboardBridge`) paired with `autocutsel` / `vncconfig` for seamless `Ctrl+C` / `Ctrl+V` between Android apps and Grok Build.
* **Tuned HiDPI Clarity & Smooth Refresh:** Dynamic framebuffer capped at `1.25x` with lossless zlib compression (`compressionLevel = 2`, `qualityLevel = 7`), `Xtigervnc -FrameRate 60 -CompareFB 1`, and internal `1.15x` UI scale.
* **Unattended APT Auto-Updates:** Official ARM64 APT repository + `unattended-upgrades` + a smart `DPkg::Post-Invoke` hook that reapplies patches and restarts the service **only** when the `cursor` package actually upgrades.
* **Optional Terminal Wayland Launch:** Includes [`wayland-electron-proxy.py`](scripts/wayland-electron-proxy.py) to run `grok-build` directly from Terminal without pointer offset.

---

## Why This Architecture Differs from `vscode-googlebookos`

In [`vscode-googlebookos`](https://github.com/Oft3r/vscode-googlebookos), the Android APK connects to VS Code's built-in `code-tunnel serve-web` web server. Empirical inspection of the official **Grok Build (`cursor_3.32.24_arm64.deb`, Nov 30, 2026)** package and live testing revealed **three hard platform constraints** that drove this dedicated architecture:

1. **Grok Build / Cursor removed `serve-web`:**
   * Its `/usr/share/cursor/bin/cursor-tunnel` binary no longer ships a `serve-web` subcommand (only `tunnel`, `ext`, `status`, `version`, `update`, `help`).
   * Its official CDN (`cursor.blob.core.windows.net/remote-releases/<commit>/vscode-reh-web-linux-arm64.tar.gz`) returns **`HTTP 404`**; only `vscode-reh-linux-arm64.tar.gz` (headless Remote-SSH server, no browser UI) is published.
   * All proprietary AI features (Tab autocomplete, Composer, and the rewritten *Agents Window* under `out/vs/glass/`) are compiled into the desktop Electron client rather than a standalone web workbench.
2. **Limitations of GooglebookOS's Terminal Wayland bridge (`sommelier` / `ANDROID-WL-1`):**
   * **Tied to the Terminal app:** When Terminal is minimized, `sommelier` windows do not pop to the foreground as independent Android app windows.
   * **Broken 2nd-window switching (Agents Window):** Grok Build separates the **Editor** (`window1`) and **Agents Window** (`window2`) into two top-level windows. GooglebookOS's `sommelier` bridge fails to reliably raise/focus the second top-level window when toggling between Editor and Agents mode.
   * **CSD shadow pointer offset:** `ANDROID-WL-1` advertises only 7 basic Wayland globals (no `zxdg_decoration_manager_v1`) and does not offset pointer events by Electron's `(16, 10)` client-side drop-shadow `xdg_surface.set_window_geometry` margins.
3. **Unified Solution (`Xtigervnc :1` + `Openbox` + `HiDpiRFB` + WebView APK):**
   * Running the real ARM64 Grok Build desktop binary on an isolated X11 display (`:1`) managed by **Openbox** and streaming over local loopback (`127.0.0.1`, `< 1 ms` latency) to the APK's fullscreen `WebView` solves Terminal independence, instant **Editor ↔ Agents Window** switching, single window chrome, native pointer tracking, and clipboard sync simultaneously.

---

## System Architecture

```mermaid
flowchart LR
    subgraph Android["Android Host (GooglebookOS)"]
        APK["Grok Build APK (com.oft3r.grokbuild) - WebView + Hover Bridge + Auto-Wake VM"]
        Clip["AndroidClipboardBridge (ClipboardManager)"]
        HostBridge["AndroidHostBridge (openExternalUrl + notifyDomHover)"]
        Browser["Android System Browser (OAuth / Connect Slack / External Links)"]
    end

    subgraph VM["Linux Terminal VM (Debian 13 ARM64)"]
        Gateway["grok-web-bridge.service (:18086) - CSWSH Guard + SSE + Deep-Link API"]
        NoVNC["grok-novnc.service (127.0.0.1:18087) - websockify + HiDpiRFB"]
        VNC["grok-desktop.service (127.0.0.1:5901) - Xtigervnc :1 (60fps, CompareFB)"]
        WM["Openbox WM (Borderless Main & Centered On-Top Dialogs)"]
        Sync["vncconfig + autocutsel (CLIPBOARD / PRIMARY)"]
        Grok["Grok Build ARM64 (Electron X11, 1.15x scale)"]
        EdWin["Window 1: Editor"]
        AgWin["Window 2: Agents Window (glass)"]
        XdgRelay["grok-xdg-open.sh (PATH override -> /api/host-open-url)"]
    end

    APK -- "HTTP / WS + cursor:// (:18086)" --> Gateway
    Browser -- "cursor:// / grok-build:// OAuth Callback" --> APK
    APK <--> Clip
    Clip <-- "JS Bridge (Ctrl+C / Ctrl+V)" --> Gateway
    Gateway -- "SSE /api/events" --> HostBridge
    HostBridge -- "Foreground ACTION_VIEW" --> Browser
    Gateway -- "Verified Origin (:18087)" --> NoVNC
    Gateway -- "--open-url (cursor://)" --> Grok
    NoVNC -- "RFB Loopback (:5901)" --> VNC
    VNC <--> WM
    VNC <--> Sync
    WM --> Grok
    Grok --> EdWin
    Grok --> AgWin
    Grok -- "Connect Slack / MCP OAuth / Links" --> XdgRelay
    XdgRelay -- "POST /api/host-open-url" --> Gateway
```

---

## Startup, Auto-Wake & Runtime Flow

```mermaid
flowchart TD
    Start["User taps Grok Build icon in Android app drawer"] --> Check{"HTTP GET localhost:18086 reachable?"}
    Check -- "Yes (200..499)" --> Ready["State READY: WebView loads http://localhost:18086/"]
    Check -- "No (VM asleep)" --> Wake["AndroidVmStarter wakes com.android.virtualization.terminal"]
    Wake --> Poll["State WAKING_VM: polls every 1s (up to 40 attempts)"]
    Poll --> BootVM["VM boots grok-desktop, grok-novnc, and grok-web-bridge services"]
    BootVM --> Reachable{"localhost:18086 ready?"}
    Reachable -- "No" --> Poll
    Reachable -- "Yes" --> Front["bringLauncherToFront() hides Terminal and surfaces Grok Build"]
    Front --> Ready
    Reachable -- "Timeout (40 attempts)" --> Timeout["TIMEOUT screen with Retry and Open Terminal actions"]
    Ready --> WS["HiDpiRFB connects to ws://localhost:18086/websockify & EventSource /api/events"]
    WS --> Resize["Requests physical resolution capped at 1.25x (e.g. 1600x876)"]
    Resize --> NativeCursor["Disables noVNC fallback cursor; keeps native GooglebookOS pointer"]
    NativeCursor --> Run["Seamless Editor / Agents Window switching, borderless dialogs, clipboard & OAuth flows"]
```

---

## Unattended Auto-Update Pipeline (APT)

```mermaid
flowchart LR
    Timer["apt-daily-upgrade.timer"] --> UA["unattended-upgrades (site=downloads.cursor.com)"]
    UA --> Dpkg["Upgrades cursor (ARM64) package"]
    Dpkg --> Hook["DPkg::Post-Invoke (99cursor-wayland-fix)"]
    Hook --> Script["/usr/local/sbin/cursor-wayland-fix.sh"]
    Script --> Changed{"Was /usr/share/cursor/bin/cursor overwritten?"}
    Changed -- "No (unrelated APT package)" --> Noop["Exits cleanly without interrupting Grok Build"]
    Changed -- "Yes (Grok Build upgraded)" --> Patch["Re-applies Wayland/proxy flags and restarts grok-desktop.service"]
    Patch --> Reconnect["noVNC auto-reconnects in 1s — no APK reinstall needed"]
```

---

## Repository Structure

```text
.
├── README.md                                  # Complete technical documentation
├── GrokBuild-debug.apk                        # Ready-to-install Android APK v2.3.0 (com.oft3r.grokbuild)
├── scripts/
│   ├── setup-vm.sh                            # Automated end-to-end setup script for Debian 13 ARM64
│   ├── grok-desktop-session.sh                # Xtigervnc :1 + Openbox + autocutsel + Grok Build watchdog
│   ├── openbox-rc.xml                         # Borderless, auto-maximizing, multi-window & dialog Openbox rules
│   ├── grok-novnc-index.html                  # Custom HiDpiRFB client (native pointer + hover + clipboard + SSE)
│   ├── grok_web_bridge.js                     # CSWSH Origin-validated proxy, SSE URL relay & cursor:// gateway
│   ├── grok-xdg-open.sh                       # Foreground browser relay for Connect Slack / MCP OAuth links
│   └── wayland-electron-proxy.py              # Wayland proxy fixing (16,10) CSD pointer offset for CLI launch
└── app/                                       # Android / Kotlin / Jetpack Compose source project
    ├── build.gradle.kts                       # Gradle config (targetSdk 36, archivesName = GrokBuild)
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml            # INTERNET + Terminal queries + cursor:// & grok-build:// deep links
        │   ├── res/
        │   │   ├── drawable/                  # Custom adaptive vector icon for Grok Build
        │   │   ├── mipmap-anydpi-v26/         # ic_launcher.xml / ic_launcher_round.xml
        │   │   └── values/strings.xml         # App label ("Grok Build")
        │   └── java/com/oft3r/grokbuild/
        │       ├── MainActivity.kt            # Fullscreen WebView + Hover/Clipboard/Host Bridges + Deep Links + Auto-Wake
        │       ├── GrokLauncherViewModel.kt   # Pure JVM-testable MVVM state machine & deep-link queue
        │       └── GrokLauncherModels.kt      # UI state, HttpServerProbe, HttpDeepLinkForwarder & HoverCoordinateHelper
        └── test/java/com/oft3r/grokbuild/
            ├── GrokLauncherViewModelTest.kt   # JVM unit tests for connection, wake & deep-link state machine
            ├── HoverCoordinateHelperTest.kt   # JVM unit tests for window-to-WebView hover math & locale-safe JS formatting
            ├── HttpGrokLauncherClientTest.kt  # Live ServerSocket integration tests for probe & deep-link client
            └── GrokLauncherScreenRobolectricTest.kt # Headless Compose UI tests via Robolectric
```

---

## Step-by-Step Technical Breakdown

### Step 1: Official ARM64 APT Repository for Grok Build (`cursor`)

GooglebookOS runs a **Debian 13 (`trixie`) ARM64** Linux development VM. Grok Build publishes official `arm64` packages through Anysphere's APT repository:

1. Install prerequisites and the official Anysphere GPG signing key:
   ```bash
   sudo apt-get update
   sudo apt-get install -y gpg wget curl apt-transport-https unattended-upgrades python3 nodejs \
     tigervnc-standalone-server openbox novnc websockify autocutsel wmctrl xdotool x11-xserver-utils

   curl -fsSL https://downloads.cursor.com/keys/anysphere.asc | gpg --dearmor > /tmp/anysphere.gpg
   sudo install -D -o root -g root -m 644 /tmp/anysphere.gpg /usr/share/keyrings/anysphere.gpg
   rm -f /tmp/anysphere.gpg
   ```
2. Configure the DEB822 APT source (`/etc/apt/sources.list.d/cursor.sources`) and install:
   ```bash
   sudo tee /etc/apt/sources.list.d/cursor.sources >/dev/null << 'EOF'
   Types: deb
   URIs: https://downloads.cursor.com/aptrepo
   Suites: stable
   Components: main
   Architectures: arm64
   Signed-By: /usr/share/keyrings/anysphere.gpg
   EOF

   sudo apt-get update
   sudo apt-get install -y cursor
   ```
   This installs `/usr/share/cursor/cursor` along with `/usr/bin/grok-build` and `/usr/bin/cursor`.

---

### Step 2: Dedicated Borderless X11 Desktop Session (`grok-desktop-session.sh`)

To guarantee seamless switching between **Editor** and **Agents Window** with zero outer Linux window borders:

* **`Xtigervnc :1`** runs isolated on `127.0.0.1:5901` (never colliding with Weston on `:0`) with:
  * `-AcceptSetDesktopSize=1` for instant RANDR dynamic resizing whenever the Android APK window is resized or maximized.
  * `-FrameRate 60 -CompareFB 1` for up to 60 updates/sec while skipping unchanged screen bands.
  * `-AlwaysShared -SecurityTypes None -localhost yes`.
* **Openbox (`~/.config/grok-openbox/rc.xml`)** enforces clean app-like window rules:
  * Normal windows (`class="cursor" type="normal"` — note lowercase `WM_CLASS`): `<decor>no</decor>`, `<maximized>yes</maximized>`, `<focus>yes</focus>`, `<layer>normal</layer>`.
  * Dialogs & utility popups (`type="dialog"` and `type="utility"`): borderless (`<decor>no</decor>`, `<maximized>no</maximized>`), force-centered (`<position force="yes"><x>center</x><y>center</y></position>`), focused, and kept on top (`<layer>above</layer>`).
  * `<raiseOnFocus>yes</raiseOnFocus>` and `<focusNew>yes</focusNew>` ensure clicking **Agents** or **Editor** immediately raises and focuses the target window.
* **`vncconfig -nowin` + `autocutsel`** keep X11 `CLIPBOARD`, `PRIMARY`, and the RFB clipboard channel synchronized.
* **Grok Build Watchdog:** Exports `GTK_THEME="Adwaita:dark"`, prepends `/usr/local/lib/grok-bin` to `$PATH` (with `BROWSER="/usr/local/lib/grok-bin/xdg-open"`), and runs `/usr/share/cursor/cursor --ozone-platform=x11 --disable-gpu --password-store=basic --force-device-scale-factor=1.15 --wait`, automatically restarting it if exited to prevent blank screens.

---

### Step 3: Custom `noVNC` Client (`HiDpiRFB` + Native Pointer + Performance Tuning)

Instead of `noVNC`'s default UI (which adds sidebars and triggers a broken touch-fallback cursor on Android WebView), [`scripts/grok-novnc-index.html`](scripts/grok-novnc-index.html) is served at `/usr/local/share/grok-novnc/index.html`:

1. **Native GooglebookOS Pointer & Full Hover Support:**
   * On touchscreen laptops (`navigator.maxTouchPoints > 0`), `noVNC`'s `cursor.js` sets `cursor: none` (hiding the Android system pointer) and draws a software `<canvas>` cursor that freezes after clicks in Android WebView.
   * `HiDpiRFB` calls `this._cursor.detach()`, replaces `this._cursor` with a no-op, and enforces `cursor: default !important` while keeping `pseudoEncodingCursor` negotiated so `Xtigervnc` does not paint a duplicate cursor into the stream either.
   * Because Chromium Android WebView can drop legacy `mousemove` events during unpressed hover — especially after clicks (`noVNC #1727`) — `HiDpiRFB` adds `sendHoverAtClient(clientX, clientY)` with coordinate deduplication, listens to both `pointermove` (non-touch) and `mousemove` on `window`, defers `releaseCapture()` cleanup safely after `mouseup`, and exposes `window.__androidHoverMove(nx, ny)` for the native Android `ACTION_HOVER_MOVE` fallback bridge.
2. **Smooth Refresh & Crisp Text:**
   * On QHD+ (`2560 × 1600`, `devicePixelRatio = 2`) screens, requesting full `2x` uncompressed frames pushed `2560 × 1402` (~14.4 MB/frame) through software rendering, causing slide-show stuttering.
   * `HiDpiRFB` caps the remote framebuffer multiplier to **`1.25x`** (`~1600 × 876`, **61% fewer pixels**), enables lossless zlib Tight compression (`compressionLevel = 2`, `qualityLevel = 7`), and pairs it with Electron's **`1.15x`** scale factor.
3. **Bi-Directional Clipboard Sync:**
   * Remote `clipboard` event → invokes `window.AndroidClipboard.writeText(text)`.
   * Window focus or `Ctrl+V` → reads `window.AndroidClipboard.readText()` and pushes it via `rfb.clipboardPasteFrom(txt)`.
4. **Foreground External Link Relay (SSE):**
   * Opens a same-origin `EventSource('/api/events')` stream and listens for `open-url` events, invoking `window.AndroidHost.openExternalUrl(url)` inside the foreground APK whenever Grok Build opens an external `http(s)://` URL.

---

### Step 4: Persistent `systemd` Services & CSWSH Security Gateway

1. **`/etc/systemd/system/grok-desktop.service`:** Starts `/usr/local/bin/grok-desktop-session.sh` on boot (`GROK_SCALE_FACTOR=1.15`).
2. **`/etc/systemd/system/grok-novnc.service`:** Runs `websockify --web=/usr/local/share/grok-novnc 127.0.0.1:18087 127.0.0.1:5901` (strictly bound to loopback).
3. **`/etc/systemd/system/grok-web-bridge.service`:** Runs `/usr/local/bin/grok_web_bridge.js` on `0.0.0.0:18086` and enforces three security & integration layers:
   * **CSWSH Protection:** Rejects WebSocket upgrades from non-localhost `Origin` headers (`HTTP 403`), permitting only `http://localhost:18086` and `http://127.0.0.1:18086`.
   * **Outbound Browser Relay:** Serves `GET /api/events` (same-origin SSE stream to the foreground APK) and `POST /api/host-open-url` (loopback non-browser callers only, strict `http://` / `https://` validation).
   * **Inbound Deep-Link Dispatch:** Serves `POST /api/open-url` (non-browser callers only, strict `cursor://` / `grok-build://` validation) to deliver OAuth callbacks into Grok Build via `--open-url` on `DISPLAY=:1`.

---

### Step 5: Persistent Login, Built-In Dark Dialogs & Single Window Bar

* **`~/.cursor/argv.json`:** Sets `"password-store": "basic"` so authentication tokens persist across VM reboots without an unlocked GNOME Keyring daemon.
* **`~/.config/Cursor/User/settings.json`:**
  * `"window.controlsStyle": "hidden"` removes duplicate `-`, `□`, `×` buttons from both the Editor and the rewritten Agents Window (`workbench.glass.main.js`).
  * `"files.simpleDialog.enable": true` and `"window.dialogStyle": "custom"` replace external Linux GTK file pickers and alert boxes with Grok Build's built-in dark UI overlays in Editor mode.
* **`~/.config/gtk-3.0/settings.ini` + `GTK_THEME=Adwaita:dark` + Borderless Openbox Dialogs:** Because the Agents Window (`workbench.glass.main.js`) hardcodes `files.simpleDialog.enable = false`, its folder picker falls back to GTK3. Dark GTK3 styling combined with Openbox's `<decor>no</decor>` and `<layer>above</layer>` rules renders it as a clean, borderless, centered dark modal without Linux maximize/close chrome.
* **OAuth & MCP Callbacks (Outbound & Inbound):**
  * **Outbound (`Connect Slack`, `Connect GitHub`, MCP OAuth, docs):** GooglebookOS's default `url_forwarder` runs inside the background `Terminal` app, so Android 16 Background Activity Launch (BAL) restrictions silently block it from opening Chrome while you are inside `GrokBuild-debug.apk`. To solve this, [`scripts/grok-xdg-open.sh`](scripts/grok-xdg-open.sh) (mounted at `/usr/local/lib/grok-bin/xdg-open` ahead of `$PATH` inside the VNC session) relays `http(s)://` URLs via `POST /api/host-open-url` → SSE `/api/events` → `AndroidHostBridge.openExternalUrl()` inside the **foreground** APK (falling back to `/usr/bin/url_forwarder_wrapper` only when no APK SSE client is connected), opening Android Chrome instantaneously.
  * **Inbound (`cursor://` / `grok-build://`):** When Chrome finishes OAuth and redirects to `cursor://anysphere.cursor-mcp/oauth/callback?...`, `GrokBuild-debug.apk` catches the intent and forwards it to `POST /api/open-url`, completing MCP OAuth directly inside Grok Build.

---

### Step 6: Native Android App (`com.oft3r.grokbuild`, `GrokBuild-debug.apk` v2.3.0)

Built with Kotlin, Jetpack Compose, MVVM, and Test-Driven Development (TDD — 13 passing automated tests across JVM unit, live `ServerSocket` HTTP integration, hover coordinate math, and headless Compose Robolectric suites):

* **`GrokLauncherViewModel`:** Probes `http://localhost:18086/`. If unreachable, wakes `com.android.virtualization.terminal` in the background, polls until reachable, transitions to `READY`, calls `bringLauncherToFront()` to conceal Terminal behind Grok Build, and flushes any queued `cursor://` / `grok-build://` deep links via `HttpDeepLinkForwarder`.
* **`MainActivity`:** Hosts a hardware-accelerated edge-to-edge `WebView` with `LOAD_NO_CACHE` (so tuning `/usr/local/share/grok-novnc/index.html` takes effect immediately without reinstalling the APK), `AndroidClipboardBridge` synced on focus/resume, `AndroidHostBridge` (`openExternalUrl()` for foreground `Intent.ACTION_VIEW` launches and `notifyDomHover()` for zero-overhead hover health tracking), native `dispatchGenericMotionEvent(ACTION_HOVER_MOVE)` + `HoverCoordinateHelper` (forwarding normalized 60 Hz hover coordinates to `window.__androidHoverMove(nx, ny)` whenever WebView drops DOM hover after clicks), `onNewIntent()` deep-link capture (`cursor://` / `grok-build://`), and Back mapped to `moveTaskToBack(true)`.
* **AOSP & Play Protect Compliance:** `minSdk = 26`, `targetSdk = 36`, 64-bit `arm64-v8a` support, explicit `android:exported="true"`, and minimal permissions (`INTERNET` only).

---

### Step 7: Optional Native Wayland Launch from Terminal (`wayland-electron-proxy.py`)

If you also want to run `grok-build` directly from the Terminal app over Wayland:

* [`scripts/wayland-electron-proxy.py`](scripts/wayland-electron-proxy.py) runs as a systemd user service (`wayland-electron-proxy.service`) on `$XDG_RUNTIME_DIR/wayland-electron-0`, forwarding 1:1 to `wayland-proxy-0` (`sommelier`).
* On server → client `xdg_toplevel::configure` events, it injects `XDG_TOPLEVEL_STATE_MAXIMIZED (1)` so Electron drops its `(16, 10, 16, 32)` invisible CSD shadow margins and emits **`set_window_geometry(0, 0, W, H)`**, achieving exact 1:1 pointer alignment on Wayland too.
* `/usr/share/cursor/bin/grok-build` and `/usr/share/cursor/bin/cursor` automatically select `wayland-electron-0` when present.

---

### Step 8: Unattended Updates & Smart Post-Invoke Hook

* `/etc/apt/apt.conf.d/51unattended-upgrades-cursor` whitelists `"site=downloads.cursor.com";`.
* `/etc/apt/apt.conf.d/99cursor-wayland-fix` invokes `/usr/local/sbin/cursor-wayland-fix.sh` via `DPkg::Post-Invoke`.
* The script tracks `UPDATED=1` so **`grok-desktop.service` only restarts when `cursor` itself was upgraded** — installing unrelated APT packages never interrupts your active Grok Build session.

---

### Step 9: Fine-Tuning Fluidity vs. Sharpness (Optional)

You can trade between higher FPS and higher Retina pixel density in seconds (no APK rebuild required):

* **Maximum FPS:** In `/usr/local/share/grok-novnc/index.html`, change the `1.25` cap in `const dpr = Math.min(Math.max(window.devicePixelRatio || 1, 1), 1.25);` to `1.0`, and set `GROK_SCALE_FACTOR=1.0` in `/etc/systemd/system/grok-desktop.service` (`sudo systemctl daemon-reload && sudo systemctl restart grok-desktop.service`).
* **Higher Retina Sharpness:** Raise the `dpr` cap to `1.5` and set `GROK_SCALE_FACTOR=1.3`.
* **Quick UI Zoom:** Press `Ctrl` + `+` or `Ctrl` + `-` directly inside Grok Build.

---

## Quick Installation (Automated)

1. Run the setup script inside the GooglebookOS Linux Terminal VM:
   ```bash
   chmod +x scripts/setup-vm.sh
   ./scripts/setup-vm.sh
   ```
2. Install [`GrokBuild-debug.apk`](GrokBuild-debug.apk) from the Android **Files** app.
3. Open **Grok Build** from the Android app drawer.

---

## Building & Testing the APK from Source (ARM64 VM)

Redirect Gradle caches to the VM's native `ext4` disk (avoiding `virtiofs` / Android FUSE lock overhead) using the native ARM64 `aapt2` binary:

```bash
CACHE_DIR="$HOME/.cache/projects/$(basename "$PWD")-$(pwd -P | sha1sum | cut -c1-8)/gradle"

# Run unit, HTTP integration, and headless Compose UI (Robolectric) tests
./gradlew testDebugUnitTest --project-cache-dir="$CACHE_DIR" --no-daemon

# Build GrokBuild-debug.apk
./gradlew assembleDebug --project-cache-dir="$CACHE_DIR" --no-daemon
```
