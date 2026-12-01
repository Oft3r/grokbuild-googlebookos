# Grok Build (antes Cursor) en GooglebookOS (Android Laptop ARM64) — Guía Completa, Scripts y APK Nativo

Este repositorio contiene la arquitectura completa, explicación técnica a fondo, scripts de automatización para la VM Linux Debian 13 (`arm64`) y la aplicación nativa de Android (**`GrokBuild-debug.apk`**) para ejecutar **Grok Build (`cursor` ARM64)** en **GooglebookOS / Android Laptop** como una app independiente de escritorio.

### Características principales

* **App nativa en el cajón de aplicaciones (`GrokBuild-debug.apk` v2):** Icono adaptativo propio en el launcher, barra de tareas y Apps Recientes de Android, sin tener que abrir la Terminal ni escribir comandos.
* **Auto-despertar automático de la VM Linux:** Si la VM está dormida, el APK inicia `com.android.virtualization.terminal` en segundo plano, espera a que Grok Build esté listo y vuelve a ponerse al frente automáticamente.
* **Soporte completo de múltiples ventanas (Editor ↔ Modo Agente):** Al ejecutarse dentro de un escritorio dedicado **Openbox + Xtigervnc**, alternar entre la ventana del **Editor**, la nueva **Agents Window (`workbench.glass.main.js`)** y los diálogos emergentes funciona de forma instantánea.
* **Una sola barra de ventana:** Openbox elimina los bordes externos de Linux y `"window.controlsStyle": "hidden"` oculta los botones duplicados (`-`, `□`, `×`) dentro de Grok Build, dejando únicamente la barra nativa de Android.
* **Puntero nativo de GooglebookOS y alineación 1:1:** Desactiva el cursor falso de `noVNC` (que se congelaba en dispositivos táctiles) y elimina el desfase de coordenadas `(16, 10)` de Electron.
* **Portapapeles bidireccional Android ↔ Grok Build:** Puente JavaScript nativo (`AndroidClipboardBridge`) + `autocutsel`/`vncconfig` para copiar y pegar (`Ctrl+C` / `Ctrl+V`) entre Android y Grok Build.
* **Fluidez optimizada y nitidez HiDPI:** Framebuffer dinámico a `1.25x` con compresión zlib sin pérdida (`compressionLevel = 2`), `Xtigervnc -FrameRate 60 -CompareFB 1` y escala interna `1.15x`.
* **Actualizaciones automáticas desatendidas:** Repositorio APT oficial ARM64 + `unattended-upgrades` + hook `DPkg::Post-Invoke` que re-aplica parches y reinicia el servicio únicamente cuando el paquete `cursor` realmente cambia.
* **Lanzamiento opcional por Terminal (Wayland):** Incluye [`wayland-electron-proxy.py`](scripts/wayland-electron-proxy.py) para lanzar `grok-build` directo desde la Terminal sin desfase del puntero.

---

## ¿Por qué esta arquitectura es distinta a `vscode-googlebookos`?

En Visual Studio Code (`vscode-googlebookos`), el APK apunta a un servidor web nativo (`code-tunnel serve-web`). Al inspeccionar empíricamente el paquete oficial de **Grok Build (`cursor_3.32.24_arm64.deb`, 30 nov 2026)** y probar sus binarios y endpoints en vivo, confirmamos **tres restricciones reales** que obligaron a diseñar esta arquitectura dedicada:

1. **Grok Build / Cursor eliminó `serve-web`:**
   * Su binario `/usr/share/cursor/bin/cursor-tunnel` no incluye el subcomando `serve-web` (solo `tunnel`, `ext`, `status`, `version`, `update`, `help`).
   * Su CDN oficial (`cursor.blob.core.windows.net/remote-releases/<commit>/vscode-reh-web-linux-arm64.tar.gz`) devuelve **`HTTP 404`**; únicamente publican `vscode-reh-linux-arm64.tar.gz` (host remoto para SSH, sin interfaz web).
   * Toda la interfaz propietaria (Tab autocomplete, Composer y la nueva *Agents Window* `out/vs/glass/`) vive dentro del cliente Electron de escritorio.
2. **Limitaciones del puente Wayland (`sommelier` / `ANDROID-WL-1`) de GooglebookOS:**
   * **Atado a la app Terminal:** Si Terminal está minimizado, las ventanas de `sommelier` no se traen solas al frente como una app independiente de Android.
   * **Bloqueo al cambiar a la segunda ventana (Modo Agente):** Grok Build separa el **Editor** (`window1`) y la **Agents Window** (`window2`) en dos ventanas top-level distintas. El puente `sommelier` no conmuta el foco entre ambas, impidiendo pasar a Modo Agente.
   * **Desfase de puntero por sombras CSD:** `ANDROID-WL-1` no anuncia `zxdg_decoration_manager_v1` y no compensa el desplazamiento `(16, 10)` de `xdg_surface.set_window_geometry` que dibuja Electron en ventanas sin marco.
3. **Solución unificada (`Xtigervnc :1` + `Openbox` + `HiDpiRFB` + APK WebView):**
   * Al ejecutar el binario real ARM64 de Grok Build en un display X11 aislado (`:1`) gobernado por **Openbox** y transmitirlo por loopback local (`127.0.0.1`, latencia `< 1 ms`) al `WebView` del APK, resolvemos de golpe la independencia de Terminal, el cambio multi-ventana **Editor ↔ Modo Agente**, la barra única, el puntero exacto y el portapapeles.

---

## Arquitectura del Sistema

```mermaid
flowchart LR
    subgraph Android["Android Host (GooglebookOS)"]
        APK["Grok Build APK (com.oft3r.grokbuild) - WebView + Auto-Wake VM"]
        Clip["AndroidClipboardBridge (ClipboardManager)"]
        Browser["Navegador de Android (Sign In / Enlaces externos)"]
    end

    subgraph VM["Linux Terminal VM (Debian 13 ARM64)"]
        NoVNC["grok-novnc.service (:18086) - websockify + HiDpiRFB"]
        VNC["grok-desktop.service (:5901) - Xtigervnc :1 (60fps, CompareFB)"]
        WM["Openbox WM (sin bordes, auto-maximizado, foco multi-ventana)"]
        Sync["vncconfig + autocutsel (CLIPBOARD / PRIMARY)"]
        Grok["Grok Build ARM64 (Electron X11, scale 1.15x)"]
        EdWin["Ventana 1: Editor"]
        AgWin["Ventana 2: Agents Window (glass)"]
        URLFwd["url_forwarder.desktop (xdg-open)"]
    end

    APK -- "HTTP / WebSocket (:18086)" --> NoVNC
    APK <--> Clip
    Clip <-- "JS bridge (Ctrl+C / Ctrl+V)" --> NoVNC
    NoVNC -- "RFB loopback (:5901)" --> VNC
    VNC <--> WM
    VNC <--> Sync
    WM --> Grok
    Grok --> EdWin
    Grok --> AgWin
    Grok -- "OAuth / Links" --> URLFwd
    URLFwd --> Browser
```

---

## Flujo de Arranque, Auto-Wake y Operación

```mermaid
flowchart TD
    Start["Usuario toca el icono Grok Build en Android"] --> Check{"HTTP GET localhost:18086 responde?"}
    Check -- "Si (200..499)" --> Ready["Estado READY: WebView carga http://localhost:18086/"]
    Check -- "No (VM dormida)" --> Wake["AndroidVmStarter despierta com.android.virtualization.terminal"]
    Wake --> Poll["Estado WAKING_VM: sondea cada 1s (hasta 40 intentos)"]
    Poll --> BootVM["VM inicia grok-desktop.service y grok-novnc.service"]
    BootVM --> Reachable{"localhost:18086 listo?"}
    Reachable -- "No" --> Poll
    Reachable -- "Si" --> Front["bringLauncherToFront() oculta Terminal y muestra Grok Build"]
    Front --> Ready
    Reachable -- "Timeout (40 intentos)" --> Timeout["Pantalla TIMEOUT con botones Reintentar y Abrir Terminal"]
    Ready --> WS["HiDpiRFB conecta a ws://localhost:18086/websockify"]
    WS --> Resize["Solicita resolucion fisica limitada a 1.25x (ej. 1600x876)"]
    Resize --> NativeCursor["Desactiva cursor falso de noVNC y usa puntero nativo de GooglebookOS"]
    NativeCursor --> Run["Usuario trabaja en Editor, Modo Agente y dialogos con portapapeles sincronizado"]
```

---

## Flujo de Auto-Actualizaciones Desatendidas (APT)

```mermaid
flowchart LR
    Timer["apt-daily-upgrade.timer"] --> UA["unattended-upgrades (site=downloads.cursor.com)"]
    UA --> Dpkg["Actualiza paquete cursor (ARM64)"]
    Dpkg --> Hook["DPkg::Post-Invoke (99cursor-wayland-fix)"]
    Hook --> Script["/usr/local/sbin/cursor-wayland-fix.sh"]
    Script --> Changed{"Se sobrescribio /usr/share/cursor/bin/cursor?"}
    Changed -- "No (fue otro paquete APT)" --> Noop["Sale sin interrumpir Grok Build"]
    Changed -- "Si (actualizacion de Grok Build)" --> Patch["Re-aplica flags Wayland/proxy y reinicia grok-desktop.service"]
    Patch --> Reconnect["noVNC reconecta automaticamente en 1s sin reinstalar el APK"]
```

---

## Estructura del Repositorio

```text
.
├── README.md                                  # Documentación técnica completa
├── GrokBuild-debug.apk                        # APK v2 listo para instalar (com.oft3r.grokbuild)
├── scripts/
│   ├── setup-vm.sh                            # Instalador automatizado completo para Debian 13 ARM64
│   ├── grok-desktop-session.sh                # Sesión Xtigervnc :1 + Openbox + autocutsel + watchdog Grok Build
│   ├── openbox-rc.xml                         # Reglas de Openbox (sin bordes, maximizado, foco multi-ventana)
│   ├── grok-novnc-index.html                  # Cliente HiDpiRFB personalizado (puntero nativo + portapapeles)
│   └── wayland-electron-proxy.py              # Proxy Wayland para corregir desfase (16,10) al lanzar desde Terminal
└── app/                                       # Código fuente Android / Kotlin / Jetpack Compose
    ├── build.gradle.kts                       # Configuración Gradle (targetSdk 36, archivesName = GrokBuild)
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml            # Permisos mínimos (INTERNET + queries Terminal)
        │   ├── res/
        │   │   ├── drawable/                  # Icono vectorial adaptativo de Grok Build
        │   │   ├── mipmap-anydpi-v26/         # ic_launcher.xml / ic_launcher_round.xml
        │   │   └── values/strings.xml         # Nombre de la app ("Grok Build")
        │   └── java/com/oft3r/grokbuild/
        │       ├── MainActivity.kt            # WebView edge-to-edge + AndroidClipboardBridge + Auto-Wake
        │       ├── GrokLauncherViewModel.kt   # Máquina de estados MVVM (CHECKING/WAKING_VM/READY/TIMEOUT)
        │       └── GrokLauncherModels.kt      # Contratos e implementación HttpServerProbe
        └── test/java/com/oft3r/grokbuild/
            ├── GrokLauncherViewModelTest.kt   # Tests unitarios JVM de la máquina de estados
            ├── HttpGrokLauncherClientTest.kt  # Tests de integración HTTP real con ServerSocket
            └── GrokLauncherScreenRobolectricTest.kt # Tests headless de UI Compose con Robolectric
```

---

## Desglose Técnico Paso a Paso

### Paso 1: Repositorio APT Oficial ARM64 de Grok Build (`cursor`)

En GooglebookOS, la VM de desarrollo ejecuta **Debian 13 (`trixie`) ARM64**. Grok Build mantiene su repositorio APT oficial con soporte `arm64`:

1. Instala dependencias y la llave GPG oficial de Anysphere:
   ```bash
   sudo apt-get update
   sudo apt-get install -y gpg wget curl apt-transport-https unattended-upgrades python3 \
     tigervnc-standalone-server openbox novnc websockify autocutsel wmctrl xdotool x11-xserver-utils

   curl -fsSL https://downloads.cursor.com/keys/anysphere.asc | gpg --dearmor > /tmp/anysphere.gpg
   sudo install -D -o root -g root -m 644 /tmp/anysphere.gpg /usr/share/keyrings/anysphere.gpg
   rm -f /tmp/anysphere.gpg
   ```
2. Crea la fuente APT en formato DEB822 (`/etc/apt/sources.list.d/cursor.sources`) e instala:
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
   Esto instala `/usr/share/cursor/cursor` y enlaza `/usr/bin/grok-build` y `/usr/bin/cursor`.

---

### Paso 2: Sesión Headless X11 con Openbox sin bordes (`grok-desktop-session.sh`)

Para que **Editor** y **Modo Agente** convivan y cambien el foco al instante sin bordes duplicados:

* **`Xtigervnc :1`** corre aislado en `127.0.0.1:5901` (sin interferir con Weston `:0`) con:
  * `-AcceptSetDesktopSize=1` (redimensionado dinámico RANDR al cambiar el tamaño de la ventana Android).
  * `-FrameRate 60 -CompareFB 1` (hasta 60 actualizaciones/s enviando solo las franjas modificadas).
  * `-AlwaysShared -SecurityTypes None -localhost yes`.
* **Openbox (`~/.config/grok-openbox/rc.xml`)** aplica reglas explícitas:
  * Ventanas normales (`class="Cursor"`): `<decor>no</decor>`, `<maximized>yes</maximized>`, `<focus>yes</focus>`.
  * Diálogos (`type="dialog"`): centrados automáticamente y en capa superior (`<layer>above</layer>`).
  * `<raiseOnFocus>yes</raiseOnFocus>` y `<focusNew>yes</focusNew>` garantizan que pulsar **Modo Agente** o **Editor** eleve la ventana destino de inmediato.
* **`vncconfig -nowin` + `autocutsel`** mantienen sincronizados `CLIPBOARD`, `PRIMARY` y el canal RFB del portapapeles.
* **Watchdog de Grok Build:** Lanza `/usr/share/cursor/cursor --ozone-platform=x11 --disable-gpu --password-store=basic --force-device-scale-factor=1.15 --wait` y lo relanza automáticamente si se cierra el proceso, evitando pantallas negras vacías.

---

### Paso 3: Cliente `noVNC` Personalizado (`HiDpiRFB` + Puntero Nativo + Fluidez)

En lugar de usar la interfaz estándar de `noVNC` (que muestra barras laterales y activa un cursor *fallback* defectuoso en pantallas táctiles), servimos [`scripts/grok-novnc-index.html`](scripts/grok-novnc-index.html) en `/usr/local/share/grok-novnc/index.html`:

1. **Puntero nativo de GooglebookOS:**
   * En dispositivos táctiles (`navigator.maxTouchPoints > 0`), `noVNC` ponía `cursor: none` y dibujaba un `<canvas>` de cursor propio que se congelaba tras el primer clic en Android WebView.
   * Nuestra subclase `HiDpiRFB` desacopla `this._cursor.detach()`, lo reemplaza por un *no-op* y fija `cursor: default !important`, mientras mantiene negociado `pseudoEncodingCursor` con `Xtigervnc` (para que X11 tampoco dibuje un segundo cursor en el video).
   * Además escucha `pointerup`, `pointercancel`, `blur` y `pointermove` para llamar a `releaseCapture()` si la capa `#noVNC_mouse_capture_elem` quedara atrapada.
2. **Fluidez y nitidez balanceadas:**
   * En pantallas QHD+ (`2560 × 1600`, `devicePixelRatio = 2`), pedir `2x` sin compresión generaba fotogramas de `2560 × 1402` (~14.4 MB/frame), provocando efecto diapositivas.
   * `HiDpiRFB` limita el multiplicador a **`1.25x`** (`~1600 × 876`, **61% menos píxeles**), usa compresión **zlib sin pérdida** para texto/UI (`compressionLevel = 2`, `qualityLevel = 7`) y empareja la escala interna de Grok Build en **`1.15x`**.
3. **Portapapeles bidireccional:**
   * Evento `clipboard` de `noVNC` → llama a `window.AndroidClipboard.writeText(text)`.
   * Al enfocar la ventana o pulsar `Ctrl+V` → lee `window.AndroidClipboard.readText()` y lo inyecta con `rfb.clipboardPasteFrom(txt)`.

---

### Paso 4: Servicios `systemd` Persistentes

1. **`/etc/systemd/system/grok-desktop.service`:** Ejecuta `/usr/local/bin/grok-desktop-session.sh` al arrancar la VM (`GROK_SCALE_FACTOR=1.15`).
2. **`/etc/systemd/system/grok-novnc.service`:** Ejecuta `websockify --web=/usr/local/share/grok-novnc 0.0.0.0:18086 127.0.0.1:5901` y depende de `grok-desktop.service`.

---

### Paso 5: Sesión Persistente y Barra de Ventana Única

* **`~/.cursor/argv.json`:** Define `"password-store": "basic"` para conservar los tokens de sesión sin requerir GNOME Keyring en la VM headless.
* **`~/.config/Cursor/User/settings.json`:** Define `"window.controlsStyle": "hidden"`, lo cual apaga los botones internos `-`, `□`, `×` tanto en el Editor como en la *Agents Window* (`workbench.glass.main.js`).
* **Inicio de sesión web (OAuth):** La VM usa `url_forwarder.desktop` como navegador predeterminado, reenviando automáticamente cualquier URL externa de login al navegador de Android.

---

### Paso 6: Aplicación Nativa Android (`com.oft3r.grokbuild`, `GrokBuild-debug.apk` v2)

Construida con Kotlin, Jetpack Compose, arquitectura MVVM y pruebas unitarias/Robolectric (TDD):

* **`GrokLauncherViewModel`:** Sondea `http://localhost:18086/`. Si la VM está dormida, dispara el Intent a `com.android.virtualization.terminal`, sondea hasta que `:18086` responde, cambia al estado `READY` y llama a `bringLauncherToFront()` para devolver a Grok Build al frente.
* **`MainActivity`:** Renderiza el `WebView` edge-to-edge con aceleración de hardware, `LOAD_NO_CACHE` (los ajustes en `index.html` aplican sin reinstalar el APK), `AndroidClipboardBridge` sincronizado en `onResume` y `onWindowFocusChanged`, apertura de URLs externas en el navegador de Android y botón Atrás mapeado a `moveTaskToBack(true)`.
* **Cumplimiento AOSP / Play Protect:** `minSdk = 26`, `targetSdk = 36`, soporte `arm64-v8a`, `android:exported="true"` explícito y únicamente permiso `INTERNET`.

---

### Paso 7: Lanzamiento Opcional desde Terminal por Wayland (`wayland-electron-proxy.py`)

Si además deseas lanzar `grok-build` directamente desde la app Terminal por Wayland:

* [`scripts/wayland-electron-proxy.py`](scripts/wayland-electron-proxy.py) corre como servicio de usuario (`wayland-electron-proxy.service`) escuchando en `$XDG_RUNTIME_DIR/wayland-electron-0` y reenviando 1:1 hacia `wayland-proxy-0` (`sommelier`).
* En los eventos `xdg_toplevel::configure` (servidor → cliente), inyecta el estado `XDG_TOPLEVEL_STATE_MAXIMIZED (1)` para que Electron elimine los márgenes de sombra invisibles `(16, 10, 16, 32)` y reporte **`set_window_geometry(0, 0, W, H)`** exacto, logrando puntero 1:1 también en Wayland.
* Los scripts `/usr/share/cursor/bin/grok-build` y `/usr/share/cursor/bin/cursor` seleccionan `wayland-electron-0` automáticamente.

---

### Paso 8: Actualizaciones Automáticas y Hook Inteligente

* `/etc/apt/apt.conf.d/51unattended-upgrades-cursor` autoriza `"site=downloads.cursor.com";`.
* `/etc/apt/apt.conf.d/99cursor-wayland-fix` invoca `/usr/local/sbin/cursor-wayland-fix.sh` tras cada operación de `dpkg`.
* El script usa una bandera `UPDATED=1` para **reiniciar `grok-desktop.service` exclusivamente cuando el paquete `cursor` fue actualizado**, sin interrumpir tu sesión al instalar otros paquetes con `apt`.

---

### Paso 9: Ajuste Fino de Rendimiento vs. Nitidez (Opcional)

Puedes ajustar la relación entre fluidez y nitidez en segundos (sin recompilar el APK):

* **Máxima fluidez (aún más FPS):** En `/usr/local/share/grok-novnc/index.html`, cambia el tope `1.25` en `const dpr = Math.min(Math.max(window.devicePixelRatio || 1, 1), 1.25);` a `1.0`, y ajusta `GROK_SCALE_FACTOR=1.0` en `/etc/systemd/system/grok-desktop.service` (`sudo systemctl daemon-reload && sudo systemctl restart grok-desktop.service`).
* **Más nitidez Retina:** Sube el tope de `dpr` a `1.5` y `GROK_SCALE_FACTOR=1.3`.
* **Zoom rápido dentro del editor:** Usa `Ctrl` + `+` / `Ctrl` + `-` directamente dentro de Grok Build.

---

## Instalación Rápida (Automatizada)

1. Ejecuta el script de instalación dentro de la Terminal VM de GooglebookOS:
   ```bash
   chmod +x scripts/setup-vm.sh
   ./scripts/setup-vm.sh
   ```
2. Instala [`GrokBuild-debug.apk`](GrokBuild-debug.apk) desde la app **Archivos (Files)** de Android.
3. Abre **Grok Build** desde el cajón de aplicaciones.

---

## Compilar y Probar el APK desde Código Fuente (VM ARM64)

Redirigiendo la caché de Gradle al disco `ext4` nativo de la VM (evitando sobrecarga de `virtiofs` / Android FUSE) y usando `aapt2` nativo ARM64:

```bash
CACHE_DIR="$HOME/.cache/projects/$(basename "$PWD")-$(pwd -P | sha1sum | cut -c1-8)/gradle"

# Ejecutar pruebas unitarias, de integración HTTP y UI Compose (Robolectric)
./gradlew testDebugUnitTest --project-cache-dir="$CACHE_DIR" --no-daemon

# Compilar GrokBuild-debug.apk
./gradlew assembleDebug --project-cache-dir="$CACHE_DIR" --no-daemon
```
