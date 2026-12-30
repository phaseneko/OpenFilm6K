# OpenFilm6K

**Film simulation for Sony A6000 cameras.**

OpenFilm6K is an open-source film-simulation system for Sony cameras that run its camera app (α6000, α5000, α7 series, NEX, RX100 III). Shoot with the camera, and your Android phone renders the final film-look photo automatically — LUT color, halation glow, grain, vignette and more, all editable in a node-graph editor. Photos arriving from any intake path (camera upload, folder watch, FTP, Rewind, Luma) can optionally be denoised on the phone before grading with an ISO or day/night condition; the untouched originals can also be kept in a separate album. The phone can also compose its own watermark template — text, rules, rectangles, photo slots and camera-brand logos — which the camera stamps onto each shot.

```
┌────────────┐   photo (HTTP)   ┌──────────────────────┐
│  A6000     │ ───────────────▶ │  Android phone       │
│  camera    │ ◀─────────────── │  render host + editor│
│  (camera/) │  film list ping  │  (host/)             │
└────────────┘                  └──────────────────────┘
```

| Directory | What it is |
|---|---|
| `host/` | Android app: render host + node-graph film editor (Java + GLES3, plus a native C++ engine) |
| `host/films/` | Bundled film stocks: `pipelines/*.properties` (node chains) + `luts/*.cube` |
| `camera/` | Android app for the camera itself: capture, manual controls, upload to the host |
| `host/assets/watermarks/` | Four sample watermark templates, installed on first launch |
| `docs/screenshots/` | Usage screenshots |

## Screenshots

### The camera app (on the A6000)

![Camera UI](docs/screenshots/camera-ui.png)

### The phone app (render host + editor)

| ![Phone app 1](docs/screenshots/phone-1.png) | ![Phone app 2](docs/screenshots/phone-2.png) | ![Phone app 3](docs/screenshots/phone-3.png) |
|---|---|---|

## Installation

**Prebuilt APKs:** [github.com/phaseneko/OpenFilm6K/releases/latest](https://github.com/phaseneko/OpenFilm6K/releases/latest)
— `OpenFilm6K-Host.apk` for the phone, `OpenFilm6K-Camera.apk` for the camera.
Building from source is described below.

### Prerequisites

- Android SDK (build-tools 30.0.3 + 36.0.0, platform android-28), NDK (a recent clang toolchain for arm64 **and** NDK r16 `ndk-build` for the camera), JDK 8–17.
- An Android phone (the render host) and a Sony A6000 with a side-load ability for camera apps (developer-friendly firmware access, e.g. the [PMCA installer](https://github.com/ma1co/Sony-PMCA-RE) or `adb` over Wi-Fi).
- The phone and the camera must be on the same Wi-Fi network (the camera connects to the phone's hotspot or shared network; the phone's IP must be the network gateway — this is how the camera finds the host).

### 1. Build the APKs

```bash
# phone host — produces OpenFilm6K-Host.apk
cd host && bash build/build.sh

# camera app — produces OpenFilm6K-Camera.apk
cd camera && bash build.sh
```

### 2. Install the phone host

Install `OpenFilm6K-Host.apk` on the Android phone like any APK, then launch it once. On first launch the app:

- starts the render host on port **8800** (a persistent status-bar notification shows it is running),
- creates its data folders on the SD card.

### 3. First launch

Two permissions are involved on first launch:

- **File access (required)** — on first start the app asks for storage access (**All files access** on Android 11+; a plain storage permission on older versions). Grant it: without it the bundled film library cannot install.
- **Accessibility service (optional)** — if you want the app to stay resident in the background (recommended when using it as the camera's render host), enable it in the system settings: **Settings → Accessibility → OpenFilm6K**.

After file access is granted, the film library (19 film pipelines, LUTs and scene previews) — bundled **inside the host APK** — installs itself automatically: a progress dialog writes it to `/sdcard/OpenFilm6K/`, and a result dialog reports the file count. The install is **incremental**: only missing files are written, so existing edits and custom films stay as they are. After upgrading the APK you can pull in newly bundled files from **Settings → Reinstall data** (same progress dialog, also incremental).

### 4. Install the camera app on the A6000

Side-load `OpenFilm6K-Camera.apk` onto the camera ([PMCA installer](https://github.com/ma1co/Sony-PMCA-RE), or `adb connect <camera-ip>:5555 && adb install -r OpenFilm6K-Camera.apk`). Launch it from the camera's application list.

The camera app needs **no film assets on the camera** — it pulls the film list from the phone at runtime and uploads every shot for rendering.

> Note: the camera's SD-card filesystem (Sony FuFsys) only lets the app write into pre-existing directories. The app writes its log (`LOG.TXT`) to the first writable folder (`OpenFilm6K`, `DCIM/OpenFilm6K`, `DCIM`).

## Using the camera app

The camera app is controlled entirely with the camera's physical keys (no touchscreen). Once it has been opened, switching the camera off and on again brings it back automatically.

### Boot & connection

First connect the camera to the Wi-Fi hotspot of the phone that runs the host app. On launch the app joins the network, pings the phone host (`:8800`), pulls the film list, and shows the live viewfinder. The HUD shows film, exposure, battery and AF status.

The connecting screen shows a large `connecting` with two smaller lines below it: `Any key to skip` and `Offline Mode` (marked with a round lamp).

- No key: wait for the connection to finish, then the main screen opens (shoot & upload as you go).
- Any key: skip the wait — the main screen opens at once while the link keeps coming up in the background (shoot & upload as you go).
- **Centre key**: enter **Offline Mode** (shoot first, upload later) — the camera does not join Wi-Fi and photos stay on the card; the top-right corner of the main screen shows how many photos are waiting (round lamp + number). While shooting, **long-press the centre key on the main screen** (a small bar fills under the number while you hold) to open the upload screen: the app connects, uploads every pending photo and then turns Wi-Fi off and returns to offline shooting. The upload screen is black with only `DEVELOPING n/m` and a progress bar, and ignores every key except MENU (exit and cancel). The mode is chosen only on each cold start / relaunch. Offline records are kept on the card (journalled at every shutter press, so a sudden power-off loses nothing): the next time the app connects normally they are **uploaded automatically and the records cleared**.

### Keys

Every action is available on every supported body — only the key that carries it
differs: **buttons down the left, bodies across the top.**

| Button | α6000 | α7 series | NEX series | RX100 III | α5000 |
|---|---|---|---|---|---|
| Shutter ½ | auto-focus (center / spot) | auto-focus | auto-focus | auto-focus | auto-focus|
| Shutter full | shoot → grade → upload | shoot → grade → upload | shoot → grade → upload | shoot → grade → upload | shoot → grade → upload|
| ↑ ↓ ← → | move the highlight (Mode / Shutter / Aperture / ISO / EV / Film) | move the highlight | move the highlight | move the highlight | move the highlight; UP again on the Film row: enter focus-area adjust |
| Center | cycle camera mode (P→A→S→M); in the film browser, load the film; in focus-adjust: short leave · long metering mode | cycle camera mode; in the film browser, load the film; in focus-adjust: short leave · long metering mode | confirm / cycle camera mode; in the film browser, load the film; in focus-adjust: short leave · long metering mode | short: enter focus-area adjust (the point recentres on entry); in the film browser, load the film; in focus-adjust: short leave · long metering mode | open the film browser (no camera-mode key on this body); in the film browser, load the film; in focus-adjust: short leave · long metering mode |
| Fn | open the film browser | open the film browser | short: open the film browser · long: cycle favourite films · in the film browser: toggle favourite | open the film browser · in the film browser: toggle favourite (the menu stays open) | — (no Fn key)|
| AEL | short: enter/exit focus-area adjust · long: screen-lock (3 s countdown, any key wakes) | short: focus-area adjust · long: screen-lock | “Soft key A”: short: focus-area adjust · long: screen-lock | — | —|
| C1 | hold + a dial: cycle favourite films; in the film browser: toggle favourite | hold + a dial: cycle favourite films; in the film browser: toggle favourite | — (merged into Fn) | — | —|
| C2 | short: open the watermark & post-process menu · long: switch LCD/EVF view | short: open the watermark & post-process menu · long: switch LCD/EVF view | “Soft key B”: short: open the menu · long: switch LCD/EVF view | short (delete key): open the menu · long: switch LCD/EVF view | short (delete key): open the watermark & post-process menu · in the film browser: toggle favourite|
| C3 | — | quick AF-area-mode switch | — | — | —|
| C4 | — | same as C2 | — | — | —|
| MENU | quit the app | quit the app | — | — | — (no MENU key)|
| PLAY | — | — | quit the app | quit the app | —|
| Front dial | — | select film | — | — | — (no front dial) |
| Rear dial | exposure compensation (EV) | exposure compensation (EV) | exposure compensation (EV) | — (no rear dial) | — (no rear dial) |
| Control wheel | adjust the highlighted parameter | adjust the highlighted parameter | adjust the highlighted parameter | adjust the highlighted parameter | adjust the highlighted parameter|
| Zoom lever | — | — | — | W/T: optical zoom (wide / tele) | —|

In Offline Mode, **long-pressing the centre key on the main screen** uploads all pending photos (see "Boot & connection").

**Entering focus-area adjust** — press AEL (Soft key A on the NEX series, the centre key on the
RX100 III), or, on every body, press **UP once more while the highlight is already on the Film
row**. In that state the arrows move the focus point, the control wheel cycles the AF-area
mode, and the **centre key** is short press = leave focus-adjust, long press = next metering
mode the body offers (the HUD shows the current mode). On bodies without an AEL key (RX100 III,
α5000) the focus point goes back to the centre each time focus-adjust is entered; elsewhere
AEL held long recentres it.

The watermark menu (C2 / Soft key B / the delete key on the RX100 III and α5000, short press) has two columns:
left = watermark and frame modes, right = post-processing. The status bar shows a symbol:
*(blank)* none · **D** date · **E** exposure · **DE** date + exposure · **B**
white-card frame · **X** four-film collage · **F** film name · **FE** film name +
exposure · **USR** custom template. Templates composed on the phone appear at the top of the left
column. Exposure = shutter / aperture / ISO, e.g. `1/60 F2.8 ISO400`.

- The NEX series (NEX-5 / 5C / 5N / 5R / 5T — the whole NEX-5 family) and the RX100 III have no MENU key; on both, `PLAY` quits the
  app (handled by the firmware). The NEX's C1 action is merged into Fn.
- α5000: no front or rear dial (it does have the control wheel) and no Fn / MENU / AEL /
  C1 / C3 / C4 keys, so films cannot be picked the way other bodies do it; focus-area
  adjust is entered by pressing UP on the Film row. Here the **centre key opens the film
  browser** (this body has no key left for the camera-mode cycle) and, inside the
  browser, the **delete key toggles the favourite mark**; on the main screen the
  delete key keeps its C2 role. Screen-lock and the C1
  favourite mode are unavailable. The α5000 key codes follow the α6000 family and
  have not yet been confirmed on the body — report anything that does not react.
- RX100 III: no rear dial (the control wheel adjusts the highlighted parameter)
  and no AEL / C1 / C3 / C4. Focus-area adjust therefore lives on the **centre
  key** (short press enters/exits it, long press recentres the point; in that
  mode the arrows move the point, the control wheel cycles the AF-area mode and
  C1 exits to the film row). Screen-lock and the C1 favourite mode remain
  unavailable; the delete key acts as C2 and the W/T lever drives the optical
  zoom. Keep the still format at JPEG (RAW is not supported;
  the app switches it back automatically for itself and does not change the
  camera's own setting).
- `MOVIE` is consumed by the camera firmware before the app sees it.

### Film browser (FN)

Lists `random`, `favorite` and all films pulled from the phone. `>` marks the cursor, `*` the loaded film. ENTER loads a film; it becomes the default for subsequent shots.

### Shooting flow

Every full press: focus → capture → the photo is POSTed to the phone (`/ingest`) with the selected film and watermark mode → the phone renders it through the film pipeline and stores the graded result in the gallery album **OpenFilm6K** (`DCIM/OpenFilm6K`). The phone's status-bar notification updates with the graded thumbnail, the film name, the exposure and the capture time — tap it to open that photo in the gallery.

If the phone is unreachable the camera keeps the originals on its SD card and retries automatically after reconnecting. Photos taken in Offline Mode can also be uploaded all at once later by long-pressing the centre key on the main screen, or automatically on the next normal connection.

## Using the phone app

### Desktop & first launch

Launching OpenFilm6K shows the editor. The desktop area carries the app icon, a one-line description, and the author/links row.

### The editor

The editor edits **film pipelines**: each film is a chain of nodes; each node is one processing step.

- **Film & Scene group** — film selector (combobox), `New film` (blank or copy-of-current, any language name), `Delete film` (user films only; official films are locked), `Save to film` (writes the whole chain back), `Reload` (discard edits), and the scene selector (reference scenes + your own imported photos).
- **Day / Night group** — a film can carry **two calibrations**: `Day/night split` copies the current parameters into day and night halves (tabs ☀ Day / 🌙 Night). After saving, the host picks the right half automatically at ingest time; `⏱ Day/Night preview` compares both. The `Day/night` score line estimates how day- or night-like the loaded photo is.
- **Node ops group** — `Add node` (choose type: LUT color, Grade, Glow, Grain, Vignette, Sharpen, Overlay, Hue shift), `⧉ Copy config` / `📋 Paste config` for whole chains, per-node `Hide/Show` toggle, node deletion, and per-node parameter sliders.
- **Parameters** — every node exposes its parameters as sliders: exposure, contrast, saturation, temperature/tint, shadows/mids/highlights, glow threshold & radius, grain size/mono, vignette range, overlay blend & scale, hue presets, etc.
- **Settings dialog (⚙)** — import **custom reference photos** (jpg) and **custom LUTs** (`.cube`), delete them, switch the **language** (10 languages), preview the **watermark stamp** styles, denoise options, and a global **grain strength** coefficient (0–100% in 10% steps, default 100%; affects every graded photo in all modes and the editor preview).
- **Preview** — the main viewer shows the original (left) and the graded result (right); drag the divider to compare. Annotation mode: drag a box on the image to attach a note.

### Watermark templates

The **watermark template editor** is the tool for building your own watermark templates:
a template is a small canvas with a photo slot, text, rules, rectangles and a camera-brand
logo, with colour, blend, opacity, shadow and soft or torn edges per element. Four sample
templates come with the app, and the template list, the template in use and the camera menu
all follow the same order.

Brand logos are not shipped with the app. The editor offers to download them the first time
they are needed (over your own connection, with a progress bar); afterwards a logo follows
the shot's EXIF brand automatically and can be switched per element.

### Monitor mode

Watches folders on the phone and renders every photo that lands in them — no camera app
needed. Tick **Enable spy mode** in its dialog, then choose the film, the watermark/frame and
the post-processing; incoming files are rendered exactly like a camera-app shot and appear in
the notification. Watched folders are added one at a time, with two shortcuts for the common
locations: the camera folder and the **LUMIX Lab** save folder. Paired modes (half-frame,
double exposure) wait for the second frame before rendering. **Re-import** clears the processed-file
history, so everything currently in the watched folders is rendered again.

### Luma mode

For Panasonic bodies that pair with the phone through **Lumix Sync**: the camera publishes its
own Wi-Fi access point and the phone pulls the new shots from it.

1. On the camera open its Wi-Fi menu and start the access point: **Wi-Fi → Wi-Fi Function →
   New Connection → Remote Shooting & View** (the exact wording differs slightly between
   bodies). The camera shows the network name and password it publishes.
2. In Luma mode on the phone type exactly that network name and password, then tap
   **Transfer**.
3. The phone joins the camera network, pulls everything that arrived since the last
   transfer, renders it like a camera-app shot and returns to its previous network
   automatically — it is offline while pulling.
4. The bars show what was transferred; **No new photos** means the card holds nothing newer. **Re-import** forgets the transferred
files and starts a fresh transfer.

Newer bodies that work with **Lumix Lab** instead hand their photos to that app: save them
into the LUMIX Lab folder on the phone and use **Monitor mode** with the "Add LUMIX Lab save
folder" shortcut — every new file is rendered the same way.

### Notification photo inbox

Each successful ingest updates the standing notification: graded thumbnail on the left, film name, exposure (`1/125s F3.5 ISO400`) and capture time on the right. Tapping opens that photo in the system gallery.

### FTP mode (cameras that cannot run the camera app)

Cameras without PlayMemories support can use the films too: they upload their shots over **FTP** and the phone treats each one like a camera-app shot.

- Tap the FTP button in the title bar (left of the spy button), or switch on **FTP mode** in its dialog. The dialog shows the phone's address, port (2121), user and password, the same film / watermark & frame / post-process pickers as spy mode, and a refresh button that updates the address.
- On the camera enable `FTP Transfer Func.`, enter those values in its server settings (passive mode and auto upload on). Every uploaded shot is rendered with the selected film, stored in the gallery album and shown in the notification.
- Cameras with Sony FTP transfer include the A1, A9 II, A7S III, A7 IV, A7R V, A7C II, A7C R, A6700, FX3, FX30 and ZV-E1.
- The port is 2121 because port 21 requires root; set the same port on the camera.
- Keep the camera on a normal colour look: a B&W look is baked into the file and cannot be graded again.

### Rewindpix camera (Rewind mode)

The stock Rewindpix PS135 firmware does not carry the connection support the phone needs.
The companion build is derived from **your own** copy of the official V1.2.4 firmware with
`patch_rewindpix124.py` from the latest release; it stores only the differences, so no
official firmware is redistributed. The helper downloads the official updater for you.

The complete end-to-end guide — building, installing, Wi-Fi setup, rollback and emergency
recovery, written so an AI agent can follow it on its own — lives in
[`docs/rewindpix-firmware.md`](docs/rewindpix-firmware.md).

On the phone, Rewind mode keeps a roll in sync with that camera: enable **Rewind sync**, fill
the three film slots and the three stamp + post-processing combos, and set the labels the body
shows (camera label up to 10 uppercase characters, combo labels up to 8). Once the camera
joins the phone's hotspot the settings are pushed automatically; **Sync now** pushes them
again, **Pull all photos** takes everything on the card, **Refresh** rescans for the camera,
and the panel shows the camera status, the last sync and the transfer progress.

Photos from this camera also get a **color alignment** pass on the phone: its rendering is
mapped toward a reference camera before the film look, with separate day and night
calibrations chosen from the shot itself and a **strength** slider (0 = off). **Re-import**
forgets the already-imported files of this mode and processes the card again after asking
for confirmation.

1. Download `patch_rewindpix124.py` from the latest OpenFilm6K release assets.
2. With Python 3 installed run `python3 patch_rewindpix124.py -o FW_X94A_patched.bin`. The
   helper downloads the official updater, prepares the V1.2.4 image, and verifies the output.
3. Copy the patched file to the card root as `FW_X94A.BIN` and power the camera on — it
   installs the build while booting. New `HFS124.TXT` and `H17_*` files confirm it ran.
4. Put a plain-text `wifi.txt` in the card root with two lines — the phone hotspot's name
   (2.4 GHz) and its password (up to 26 characters). Without it the camera stays in its own
   access-point mode.
5. Power on and long-press the Wi-Fi key so it joins the hotspot. With **Rewind mode** enabled
   on the phone the roll, watermark and post-processing settings are pushed automatically,
   and shots are pulled back the same way.
6. To restore the camera, reinstall the official firmware with the official updater. For an
   emergency boot, remove every `FW_X94A*` file from the card root and power on.

### Films

A set of film simulations is bundled (CV-250, CV-500, ET-100, ET-64, PR-100, CC-200, CS-800T, EV-500, FC-400, GD-200, LK-200, NC-200, PAN-100, PI-100, PT-400, PX-I, PX-II, RC-400, RF-400, RF-800, SP-200, UM-400, OC-200, VV-200). RC-400 is a high-contrast urban negative with a teal-and-orange palette; VV-200 is a bright, airy colour negative with cyan-leaning skies, vivid reds and soft lifted shadows; OC-200 is a lush, high-contrast colour negative with warm golden tones, cyan-blue skies, rich orange-reds and neutral whites. You can create your own films in the editor, or import extra `.cube` LUTs via the settings dialog.

## Building from source / repo layout

Both apps are built with plain `aapt`/`javac`/`d8`/NDK pipelines — no Gradle required. See `host/build/build.sh` and `camera/build.sh`.

## Third-party components

| Component | Used for | Where | License |
|---|---|---|---|
| [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo) | JPEG codec in the host's native render engine | `host/jni/turbo/` | BSD-style + IJG |
| [IJG libjpeg 9e](https://www.ijg.org) | JPEG codec in the camera app | `camera/jni/libjpeg/` | IJG License |
| [DSEG fonts](https://github.com/keshikan/DSEG) | 7/14-segment display typefaces for the HUD and readouts | `camera/assets/`, `host/res/raw/` | SIL OFL 1.1 |
| Additional typefaces (Zhi Mang Xing, Great Vibes, Smiley Sans, Zhuque Fangsong, Poppins, Playfair Display, Libre Baskerville, Lora, EB Garamond, Bebas Neue, Oswald, JetBrains Mono, Archivo Black, Liberation Sans, WenQuanYi Zen Hei) | Watermark card typography | `host/res/raw/` | SIL OFL 1.1 (WenQuanYi: GPL-2.0 with font exception) |

Full license texts: [`THIRD_PARTY/`](THIRD_PARTY/) — every bundled typeface's licence is also readable inside the app.

## License

GPL-3.0 — see [LICENSE](LICENSE).

## Author

NekoV — phaseneko@gmail.com — github.com/phaseneko

## Other languages

[简体中文说明](README-cn.md)
