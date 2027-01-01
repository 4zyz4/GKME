<p align="center">
  <img src="android/src/main/res/mipmap/icon.png" alt="GKME" width="128"/>
</p>

<h1 align="center">GKME</h1>

<p align="center">
  <strong>G</strong>amepad <strong>K</strong>eyboard <strong>M</strong>ouse <strong>E</strong>mulator<br/>
  also. <strong>G</strong>eneral <strong>K</strong>ey <strong>M</strong>apping <strong>E</strong>ngine
</p>

<p align="center">
  <a href="https://github.com/4zyz4/GKME/stargazers"><img src="https://img.shields.io/github/stars/4zyz4/GKME?logo=github&label=Stars&color=yellow" alt="GitHub Stars"/></a>
  <a href="https://github.com/4zyz4/GKME/releases"><img src="https://img.shields.io/github/downloads/4zyz4/GKME/total?logo=github&label=Downloads&color=brightgreen" alt="Total Downloads"/></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License: GPL v3"/></a>
  <a href="https://gkme.databk.top"><img src="https://img.shields.io/badge/website-gkme.databk.top-blue?logo=googlechrome&logoColor=white" alt="Official Website"/></a>
</p>

<p align="center">
  <strong>English</strong> | <a href="README.zh-CN.md">简体中文</a>
</p>

Turn your Android phone into a virtual gamepad — or a virtual keyboard and mouse! Supports WiFi LAN, direct USB, and direct Bluetooth connections.

- QQ group: **639317971**
- Official website: [gkme.databk.top](https://gkme.databk.top)
- PC client repository: [4zyz4/GKME-Windows](https://github.com/4zyz4/GKME-Windows)
- Web gamepad repository: [4zyz4/GKME-Web](https://github.com/4zyz4/GKME-Web)
- Internal developer architecture docs are in [`docs/`](docs/README.md) (protocol, transport, input, UI, haptics, controlled side, native, etc.)

## Table of Contents

- [Screenshots](#screenshots)
- [Core Concepts](#core-concepts)
- [Features](#features)
- [Quick Start](#quick-start)
- [Download & Build](#download--build)
- [System Requirements](#system-requirements)
- [Comparison with Similar Projects](#comparison-with-similar-projects)
- [License](#license)
- [Sponsor](#sponsor)
- [Acknowledgements](#acknowledgements)

---

## Screenshots

<p align="center">
  <img src="screenshots/gamepad-en.png" alt="On-screen gamepad with the full controller layout" width="100%"/>
</p>

<p align="center">
  <img src="screenshots/connection-en.png" alt="Connection methods and working modes" width="49%"/>
  <img src="screenshots/layouts-en.png" alt="Layout presets with graphical previews" width="49%"/>
</p>

<p align="center">
  <img src="screenshots/appearance-en.png" alt="Appearance customization with live preview" width="49%"/>
  <img src="screenshots/vibration-en.png" alt="HD vibration and button haptics" width="49%"/>
</p>

---

## Core Concepts

GKME organizes its functionality along two dimensions: the **connection method** determines how input reaches the target device, and the **working mode** determines the role the phone plays in the link.

### Connection Methods

| Connection | Description | Requirements |
|------------|-------------|--------------|
| **WiFi LAN** | Auto-discovery or manual IP entry, UDP + protobuf communication, automatic reconnection; can switch between "as controller" (default) and "as controlled device" | Phone and PC on the same LAN |
| **USB (AOA)** | Default and recommended USB transport. No adb and no USB debugging required: the PC switches the phone into Android Open Accessory and streams over the accessory endpoints with the same protobuf frames. Selected with the **AOA** chip under USB mode | Phone USB mode on File transfer (MTP); first use may install a WinUSB driver on the PC |
| **USB (ADB)** | Fallback USB transport for systems where AOA is unavailable or restricted. Direct cable connection through `adb forward`, no LAN needed and lower latency; USB discovery aligns with WiFi broadcast. Selected with the **ADB** chip under USB mode | USB debugging enabled on the phone; adb available on the PC |
| **Bluetooth HID** | The phone emulates a Bluetooth HID gamepad and connects directly to a PC or another phone; supports Windows / Android / Linux, with optional "gamepad only" or "generic keyboard & mouse" modes | Android 9+ |
| **Bluetooth (Connect GKME)** | The phone and the controlled device running GKME talk directly over BLE GATT (gamepad, mouse/keyboard, precision touchpad, rumble and LED supported; audio and microphone are heavily downsampled and best-effort over BLE). Choose **Connect GKME** under Bluetooth transport and start the service; the phone advertises a connectable BLE GKME service and the controlled device lists a Bluetooth card to connect | Controlled device running GKME required (BLE GATT transport on Windows or Linux/BlueZ); no pairing needed |
| **Emotion (DSU)** | Compatible with the DSU UDP protocol used by [EMotion](https://github.com/DecidedX/EMotion-Desktop) | — |
| **Local (Shizuku)** | No PC or other device needed; creates a virtual gamepad on the current device via Shizuku + uinput | Shizuku installed and running |

### Working Modes

| Mode | Phone role | Description |
|------|------------|-------------|
| **Controller** | Input source | Sends touch, motion, and physical gamepad input to the PC (WiFi / USB / Bluetooth / DSU) |
| **Controlled device** | Receiver | Receives input from one or more remote controllers at once — each controller gets its own virtual gamepad, while the virtual keyboard/mouse and precision touchpad are shared and merged across controllers; supports injecting simulated keyboard and mouse, and runs as a foreground service |
| **Local mode** | Input source + receiver | Acts as both controller and controlled device, creates a local virtual gamepad, and enters floating mode |
| **Floating mode** | Overlay | The app minimizes and the gamepad floats above other apps as an overlay window, so you can play and control at the same time |
| **Web gamepad** | Browser as controller | The controlled device runs a built-in HTTP + WebSocket server (port 37285); open the address in a browser on the LAN or scan the QR code to control it, no PC client needed (optional HTTPS for gyroscope) |

> Multi-device scenarios: broadcasts and handshakes carry a device identifier (ANDROID_ID) for easier identification and connection; when the controlled device scans multiple IPs for the same device, a merged card is used.

---

## Features

GKME is built around two signature strengths: **a deeply configurable custom layout system** and **a complete macro workflow**. Around them sit broad emulation, passthrough, motion, haptics, audio and connection capabilities.

### Custom Layout: Every Control Is Configurable

The layout editor is an on-device control-surface designer. Start from a built-in preset or build a layout from scratch; every control can be positioned, resized, rotated, styled and tuned individually, and layouts are stored as presets that can be switched instantly.

#### Building and editing layouts

| Feature | Description |
|---------|-------------|
| **Built-in and user presets** | Built-in presets for a full controller, a 75% keyboard and a mouse layout. Create, copy, rename, delete and reorder presets, restore built-in presets to defaults, and preview each preset graphically before switching. |
| **Grid and free placement** | Snap controls to a grid with adjustable density (30–240 columns, default 120), or turn the grid off for pixel-precise free placement. The grid is shown only while editing. High-precision coordinates are stored, so positions survive grid-density changes and stay compatible with the web editor. |
| **Direct manipulation** | Drag controls to move them, drag handles to resize, drag follow areas, and rotate controls in 90° steps. The floating parameter panel can be dragged and collapsed. |
| **Multi-select editing** | Drag in empty space to box-select; drag a selection as a group while keeping relative positions; pinch with two fingers to resize one control or a whole selection (rectangles resize width and height independently, aspect-locked controls scale uniformly); batch-delete selected controls. Tapping a stack of overlapping controls opens a picker to choose the exact control to edit. |
| **Overlap handling** | Each control can decide whether it triggers when overlapping another control; the picker also lets you select a control hidden underneath another one. |
| **Macro-aware JSON** | Export and import layouts as JSON. Exporting embeds the macros referenced by the layout's macro buttons; importing asks whether to import them too and remaps macro IDs automatically. |

#### Control library

| Category | Controls |
|----------|----------|
| **Gamepad** | A/B/X/Y, separate D-pad direction buttons, integrated D-pad, left/right sticks, LT/RT triggers, LB/RB, Select/Home/Menu, Share/touchpad click, L3/R3, mic mute and the gamepad touchpad. |
| **Keyboard** | A complete on-screen key set for the built-in 75% keyboard: letters, digits, modifiers, F1–F12, navigation keys and arrow keys. Key labels show the shifted character while Shift is held. |
| **Mouse** | Mouse touchpad and left/right/middle/back/forward mouse buttons. |
| **Custom** | Circular and rectangular custom buttons, a 4-way or 8-way custom keypad, and circular or rectangular macro buttons. |

#### Per-control settings

Position and size, 90° rotation, idle/active opacity (0–100%), overlap trigger and "used to activate gyro" are available on most controls; button-like controls also support swipe trigger and auto-hold. Each control type adds its own options:

| Control | Notable options |
|---------|-----------------|
| **Left / right stick** | Rectangular follow area: tap anywhere in the configured rectangle to snap the stick center to the finger; adjustable area size, opacity and overlap trigger. Stick sensitivity 10–300%. Dead zone and anti-dead zone. Sensitivity curve with Instant, Delayed and Dynamic presets, multi-point editing and full-screen magnified editing. Touchpad mode maps finger velocity instead of position (flick to move, stop to recenter). Fast-response prediction uses touch history to reduce latency. Double-tap for L3/R3. |
| **Linear trigger** | Emulate a pressure-sensitive linear trigger by sliding instead of tapping; choose slide direction (up/down/left/right), travel distance (1–40) and fast-response prediction. Swipe trigger is available as an alternative trigger style. |
| **Gamepad touchpad** | Extended touch area: touches anywhere inside a configurable rectangle are mapped proportionally to touchpad coordinates while the visible touchpad keeps its size; area size and opacity are adjustable. Double-tap for touchpad click. |
| **Mouse touchpad** | Seven independently remappable gestures: single tap, two-finger tap, three-finger tap, double-tap then drag, one-finger swipe, two-finger swipe and three-finger swipe. Actions include none, move cursor, left/right/middle click or drag, and scroll as appropriate for each gesture. Mouse sensitivity 0.1–3.0×, swipe threshold 0–20, scroll sensitivity 0.01–1.00, pointer acceleration 0–0.5, and vertical/horizontal scroll inversion. Precision touchpad mode sends raw multi-finger contacts for the host's Windows Precision Touchpad stack and disables the local gesture mapping. |
| **Integrated D-pad / custom keypad** | Center shape square or circle; center size 0–70% (0 hides the center); follow area with adjustable size, opacity and overlap trigger. The custom keypad adds 4-way or 8-way modes with diagonals, an independent display text, output chord and combo timing for every region, and a double-tap center output. |
| **Custom button** | Custom display text; map any combination of gamepad, mouse and keyboard outputs; chord timing (simultaneous, frame-by-frame, or custom 1–100 ms). Press-to-block: while held, selected outputs are locked and any already-held ones are released first; optionally restore still-requested keys on release. Also supports auto-hold, swipe trigger, overlap trigger and gyro activation. |
| **Macro button** | Bind any macro from the global library; choose click-once or hold-to-play, looping while held, and exclusive playback. Reuses the appearance and geometry options of custom buttons. |

#### Layout-wide settings

The full-screen Global Settings page inside layout editing controls the whole preset; every value is saved with the preset.

| Setting | Description |
|---------|-------------|
| **Grid** | Toggle grid snapping and adjust density from 30 to 240 columns with a live preview. |
| **Gyro mapping** | Motion orientation (landscape, portrait, inverted portrait or unspecified); activation mode (always on, or only while a control marked "used to activate gyro" is held); behavior (gamepad gyro, gyro-to-mouse, gyro-to-left/right-stick view, accelerometer steering left/right); coordinate system (yaw, roll, yaw+roll, world) for gyro-to-mouse/stick modes; base direction (vertical/flat) for steering; sensitivity 1–100; gyro dead zone and anti-dead zone; shared sensitivity curve with presets, multi-point editing and full-screen zoom. |
| **Physical controller remapping** | Grouped buttons and four back paddles can be remapped to gamepad, mouse or keyboard outputs, with combo timing and a gyro-activation flag. Left/right sticks can stay native or map to 4-way buttons, 8-way buttons, the left/right stick axis or mouse, each with dead zone, anti-dead zone, curve, per-direction output chords/timing, and mouse sensitivity 10–300%. The physical touchpad can pass through natively or act as a mouse with single-tap, two-finger tap, double-tap-drag and one/two-finger swipe gestures, sensitivity and scroll inversion. |
| **Volume key mapping** | Each volume key can emit a chord of gamepad, mouse and keyboard outputs with its own combo timing. |

### Macros: Record, Inspect, Trim, Replay

Macros are a first-class, global resource in GKME. Record real output on the main screen, inspect it as a timeline, trim it precisely, and bind it to reusable on-screen buttons.

| Capability | Description |
|------------|-------------|
| **Recording** | Open Settings → Macros → Record, return to the gamepad, and tap the draggable record button (the Settings button changes into it) to start and stop. Name, re-record or discard when finished. Sampling runs every 12 ms for buttons, sticks, triggers, keyboard and touchpad, and mouse motion/wheel reports are merged at 8 ms. |
| **What is recorded** | The final mapped output: gamepad buttons, stick positions, trigger values, keyboard scan codes, mouse buttons/motion/wheel, normal and precision touchpad contacts, volume-key combos, remapped physical gamepad output, and external keyboard/mouse output. Gyro input is not recorded. |
| **Preview** | Analog channels (left/right stick axes, LT/RT) are drawn as curves; each digital channel gets its own row with bright press and dim release lines. Single-finger drag pans the timeline, pinch zooms from 1× to 8×, double-tap resets, and the content reveals from left to right on entry. Channel and frame/occurrence summaries appear below. |
| **Trim** | Drag handles on the preview, pan and zoom for alignment, and see live start, end and duration. The minimum length is 80 ms; reset restores the whole macro. Inputs already active before the cut are reconstructed at 0 ms so the trimmed macro starts from the correct state; changes are saved when leaving the detail page and macro buttons using that macro pick up the new version immediately. |
| **Library and sharing** | The macro library is shared by all layouts. Rename or delete macros, import/export single macros as JSON, and re-import safely (new IDs, automatic `(2)`, `(3)` suffixes for duplicate names). |
| **Layout export** | Exporting a layout embeds the macros used by its macro buttons. Importing asks whether to import those macros too, remaps IDs to the new macros, reuses an existing macro with the same ID, and resolves name clashes automatically. |

Macro buttons can play a macro in several ways:

| Mode | Behavior |
|------|----------|
| **Click once** | Tap the button once to play the whole macro. |
| **Hold to play** | Hold to play; releasing immediately stops the macro. |
| **Hold + loop** | Hold to loop the macro for as long as the button is held; releasing stops it. |
| **Exclusive mode** | While playing, all other input is blocked (touch, physical gamepad, external keyboard/mouse and mousepad), output already held is cleared, and all macro output is released when playback ends. |
| **Blended (default)** | Macro output is merged with live input: buttons are unioned, sticks add and clamp, triggers take the maximum, keyboard state is kept separately, mouse buttons are unioned and mouse motion accumulates. |

Only one macro plays at a time; starting another stops and releases the previous one.

### Device Emulation & Input

| Feature | Description |
|---------|-------------|
| **On-screen gamepad** | Full emulation: A/B/X/Y, sticks, D-pad, analog triggers, shoulder buttons, touchpad click, mic mute and more, with Xbox / PlayStation / Switch glyph styles. |
| **On-screen keyboard & mouse** | Complete on-screen keyboard mapping (including the 75% keyboard preset and Shift-shifted labels), mouse touchpad, mouse buttons and custom keypads with 4-way / 8-way modes. |
| **External keyboard passthrough** | Plug a USB or Bluetooth keyboard into the phone. In WiFi or USB controller mode, GKME forwards keys as HID keyboard reports: letters, digits, punctuation, F1–F12, navigation/arrow keys and left/right modifiers. Up to six normal keys are held per report with overflow queued in order; physical keys are tracked per source so releasing one source does not release keys held by touch. Not available in Bluetooth HID, local, controlled-device or DSU modes. |
| **External mouse passthrough** | In WiFi or USB controller mode, connect a USB, Bluetooth or 2.4G-receiver mouse: GKME captures the pointer, hides the phone cursor, and forwards relative movement, left/right/middle buttons, back/forward buttons, vertical/horizontal wheel and drag. Multiple mice merge without releasing each other's buttons. Capture pauses in Settings or layout editing and resumes on return. Not available in Bluetooth HID, local, controlled-device or DSU modes. |
| **External gamepad forwarding** | Connect physical gamepads over OTG or Bluetooth; multiple controllers can be connected at once. Automatic driver selection tries GKME-USB, DualSense Bluetooth, SDL3 and then InputManager; manual drivers also include Joy-Con pair (experimental). GKME-USB covers Xbox 360/One, DualShock 4, DualSense/Edge, Switch Pro, Switch 2 Pro, Flydigi APEX 6/6 Pro, SInput and Steam Controller 2026, while SDL3 adds broad HID compatibility. Inspect driver, motor, motion, touchpad and trigger capabilities; remap every button and paddle; choose input, gyro, rumble, audio, voice-coil and adaptive-trigger devices independently; background input keeps working in floating/background mode, with an evdev fallback through Shizuku for event-driven drivers. |
| **Motion control** | Use the phone's gyroscope/accelerometer or a connected controller's gyro. Modes: gamepad gyro, gyro-to-mouse, gyro-to-left/right-stick view and accelerometer steering (virtual wheel) for the left/right stick. Configure orientation, coordinate system, base direction, sensitivity, dead zone, anti-dead zone and a shared sensitivity curve with presets, multi-point and full-screen zoomed editing; enable gyro always or only while a control marked "used to activate gyro" is held. |
| **Volume keys & hardware gestures** | Map volume up/down to chords with combo timing per layout. With screen Home/Select buttons or a physical controller: hold Home for 1 s to start the service when stopped; hold Home for 5 s to stop the service when running; hold Home + Select for 3 s while stopped to switch to Bluetooth, clear the saved pairing and enter fresh pairing. |
| **Screen-off mode** | A pure black overlay covers the screen while the service keeps running; tap the screen or use Back to exit. It dims the display without actually powering it off. |

### Appearance & Personalization

| Feature | Description |
|---------|-------------|
| **Button display styles** | Xbox, PlayStation and Nintendo Switch button styles; keyboard labels switch to the shifted character while Shift is held. |
| **Full appearance editor** | Background, buttons, stick base and cap, gamepad touchpad, mouse touchpad, and integrated D-pad/custom keypad trigger regions all support solid colors or custom images, outline color/width and icon/text colors. Global maximum icon size from 0 to 99 sp or unlimited; live preview and full-screen zoom. |
| **Appearance profiles** | Export and import appearance as a ZIP containing the JSON profile and all image assets. |
| **LED sync and simulation** | Appearance color fields can bind to the controller LED color in real time, and LED colors/player indicators are forwarded from the host. When no host LED data is available, GKME simulates LED states (for example waiting breathing, unpaired Bluetooth triple-flash, connected solid, low-battery amber breathing). |

### Haptics & Audio

| Feature | Description |
|---------|-------------|
| **Button haptics** | Press and release feedback can each be set to none, a system effect or a custom vibration effect. System effects include 12 presets; custom effects tune duration (1–500 ms), intensity (1–255) and frequency (0–100), with a test button. |
| **Game rumble routing** | Route game rumble to the phone motor or any connected controller; swap left/right motors and choose separate targets for connected and disconnected states. |
| **Phone HD vibration** | On supported phones: RichTap HD vibration (prebaked effects and custom frequency/duration) and Android 16+ PWLE envelope effects generated from PCM by PCM2PWLE; falls back to the normal vibrator when HD is unavailable. |
| **Switch HD rumble** | Synthesizes Switch Pro/Joy-Con HD rumble locally on the phone and converts PC-side PCM into Switch HD rumble, including Bluetooth Joy-Con pairs. |
| **Controller audio & voice coils** | PC audio can play through the phone speaker, a selected Android audio device or the controller speaker, using a direct low-latency AAudio stream (AudioTrack fallback). DualSense USB speaker and isochronous PCM voice-coil haptics are supported, along with GKME-USB voice-coil/motor paths for Flydigi APEX 6 Pro, SInput and Steam Controller 2026; voice-coil motors can be swapped. |
| **Adaptive triggers** | Receive DualSense adaptive-trigger effects from the PC, forward them to a physical DualSense trigger, or render them on the phone motor or controller motor; swap left/right triggers. Where supported, effect frequencies are reproduced as Switch HD rumble or DualSense voice-coil tones. |
| **Microphone forwarding** | Optionally capture the phone microphone and expose it as the virtual controller's microphone input (mono PCM; best-effort low-bitrate over BLE GKME). |

### Connections, Modes & PC-side Capabilities

| Feature | Description |
|---------|-------------|
| **Connection options** | WiFi LAN, USB (AOA or ADB), Bluetooth HID, Bluetooth BLE GKME, Emotion/DSU and local Shizuku; see [Core Concepts](#core-concepts) for details. |
| **Controlled device** | Receive multiple controllers at once; each gets its own virtual gamepad (Xbox One S via uinput, or DS4/DualSense/Switch Pro via uhid) with per-controller type selection. One shared virtual keyboard/mouse and precision touchpad merge input from every controller (OR-ed modifiers and mouse buttons, union of keys, per-controller touch IDs). Runs as a foreground service with background keepalive. |
| **Local mode** | Shizuku + uinput/uhid creates a local virtual gamepad (choose Xbox One S, DS4, DualSense or Switch Pro), virtual keyboard/mouse and precision touchpad. Physical gamepads mapped to mouse work through the virtual mouse; auto-enter floating mode and vibration forwarding are optional. No PC needed. |
| **Web gamepad** | The controlled device runs a built-in HTTP + WebSocket server on port 37285; any browser on the LAN becomes a controller via the shown URL or QR code, with haptics returned to the browser and selectable network interface. Optional HTTPS uses a self-signed certificate to provide a secure context for gyroscope input. |
| **Floating mode** | Moves the gamepad into an overlay above other apps with a hide/show toggle and configurable opacity; local mode can enter it automatically. |
| **Background keepalive** | A session foreground service plus a 1×1 transparent overlay keeps the process alive while the service runs. Overlay permission and battery whitelist can be granted through Shizuku when available, with manual setup cards as fallback. |
| **PC-side & protocol capabilities** | Switch Pro and dual Joy-Con emulation over USB (with HD rumble synthesized on the phone); HID report mapping for Windows / Android / Linux; selectable polling rate from 30 to 1000 Hz; phone battery and charging state recognized by Steam in WiFi DS4/DS5 modes; independent device routing for input, motion, audio, rumble and adaptive triggers; multi-controller identity through device IDs with merged cards for multiple IPs. |

### System & Polish

| Feature | Description |
|---------|-------------|
| **Settings button wheel** | Slide the on-screen Settings button outward to open a 4-way or 8-way wheel. Map directions to previous/next layout, layout picker, Settings, Macros, start/stop service or edit layout; a normal tap still opens Settings. |
| **Update check** | Silently checks GitHub Releases every 3 days; when a new version is found it offers a download link to the official website and can be dismissed for that version. Manual check is available on the About page. |
| **Log viewer** | Settings → Log shows the latest 1000 runtime log entries, with one-tap copy and clear for troubleshooting. |
| **UI polish** | Circular-reveal Settings, animated category and content transitions, animated editing panels, dialogs, preview zoom and curve zoom. |
| **Privacy & languages** | No account, no ads and no telemetry. Available in English, Simplified Chinese, Traditional Chinese, Russian and French. |

---

## Quick Start

### WiFi Connection

Connect the phone and PC to the same WiFi, open the app, and tap start service; the PC will discover it and can connect with one click. You can also enter the IP manually.

### Bluetooth Connection

Bluetooth mode offers three transports:

- **Emulate Xbox directly** (default; supports Windows, Android, iOS and Xbox consoles): choose Bluetooth → Emulate Xbox directly and start the service. Add this phone as a Bluetooth device in Windows or via Xbox accessory pairing, and confirm the matching code on both devices. If Android hides the prompt, keep Bluetooth settings open on the phone and retry. Remove an old pairing before switching HID profiles. This mode requires BLE peripheral support and sends gamepad input and rumble only. It uses the Xbox Wireless Controller PnP ID (`045E:0B13`) and HID over GATT so Windows / Xbox can load its built-in XInput driver. No GKME install is needed on the controlled device. Based on [Zephyr Pad](https://github.com/josiasmartins/zephyr-pad) ([MIT](android/src/main/resources/META-INF/zephyr-pad/LICENSE.txt)).

  Before starting Emulate Xbox directly, stop other Bluetooth gamepad apps such as Zephyr Pad, including their background services. Otherwise, Windows or Xbox may list the same phone as two XInput controllers, and the game may read the wrong one.

- **HID gamepad**: search and pair from the Bluetooth settings of your PC or another Android phone, and the phone becomes a real wireless gamepad (no desktop GKME needed, but vibration and gyro are unavailable).
- **Connect GKME**: open GKME on the controlled device (Windows or Linux/BlueZ), then choose Connect GKME on the phone and start the service. The phone advertises a connectable BLE GKME GATT service, so the controlled device discovers it automatically (no pairing or classic discoverability needed) and shows a Bluetooth card; click Connect to use gamepad, mouse/keyboard, precision touchpad, rumble and LED. Over BLE the input loop is capped at 60 Hz and frames are batched; downlink audio uses a compact 40 ms IMA-ADPCM frame (8 kHz mono speaker + 2 kHz stereo voice coils, ~6.5 KB/s) and the microphone uses 4 kHz 8-bit (40 ms frames, ~4.5 KB/s), keeping recognizable audio while staying within the BLE link budget so controls stay low-latency.

### USB Connection

Connect the phone to the PC with a cable and select **USB** in the app. USB offers two transports: **AOA (default and recommended)** and **ADB**. AOA needs no adb and no USB debugging, so it is the right choice for most users.

#### AOA (recommended)

1. Keep the phone's USB mode on **File transfer (MTP)**.
2. Turn **USB debugging off** if it is on (recommended: with USB debugging on, the phone enumerates as accessory + ADB and may need an extra WinUSB binding).
3. In GKME choose USB, keep the **AOA** chip selected, and tap **Start service**.
4. Connect the phone to the PC with a cable. The desktop app shows an **AOA** card; click **Connect**. The first connection may prompt Windows to install a WinUSB driver for the phone.
5. Android launches GKME through the manifest accessory filter even if the app is not in the foreground. The desktop sends the standard AOA handshake and streams the same protobuf frames over the accessory's bulk endpoints.
6. After using AOA, unplug and replug the cable to return the phone to MTP/ADB.

#### ADB (fallback)

Use ADB when AOA is unavailable or restricted by the system. On first use, enable USB debugging on the phone:

1. Open "Settings → About phone" and tap "Build number" 7 times to enable developer options;
2. Go back to "Settings → System → Developer options" and enable "USB debugging";
3. Connect the phone to the PC with a cable and allow USB debugging for that PC on the phone.

In GKME choose USB, select the **ADB** chip, and start the service. The PC side prefers an already-running adb, then adb from PATH / Android SDK, and finally the bundled adb in the program directory under `platform-tools` (the bundled `platform-tools` has been trimmed to contain only adb). PC-side USB discovery aligns with WiFi broadcast; once a USB device is detected, just click "Connect". ADB reaches the phone through `adb forward`.

Start the USB service in GKME before connecting from the PC (for AOA, an accessory attach can also bring GKME up through the manifest filter when the system allows background launch). On MIUI / HyperOS and other aggressive battery managers, also allow GKME to auto-start and run in the background; otherwise the accessory attach cannot bring the service up and the desktop will report no data.

### Local Mode (Shizuku)

Select "Local" as the connection method and tap "Start service"; the app will create a virtual gamepad on the current device via Shizuku authorization and enter floating mode, without needing any PC or other device.

- On first use, install and start [Shizuku](https://shizuku.rikka.app/); the connection page guides you through authorization, and if not ready it keeps polling and continues starting automatically after authorization.
- While the service is running, minimizing the app returns to floating mode when "Auto-enter floating mode" is enabled (on by default); turn it off to enter floating mode only manually.
- Local mode creates a virtual mouse, so a physical gamepad mapped to the mouse (or stick/gyro-to-mouse) works normally; movement from the on-screen touchpad is still not injected, avoiding conflicts with screen touch.
- Local mode forwards virtual-gamepad rumble to the selected vibration device (phone or physical gamepad). When the system setting `vibrate_input_devices` is off or missing, the app forwards it; when it is on, the system redirects the phone vibrator output to the input device, so the app forwards only when the phone actually uses RichTap HD vibration (RichTap bypasses the system vibrator).

### Controlled Device Mode

Select "As controlled device" under the WiFi "Control type" and tap "Start service" to enter the controlled connection page (its layout and interaction mirror the PC-side host). The controlled device scans for and can connect to multiple remote controllers at once; each controller creates its own virtual gamepad via Shizuku + uinput/uhid, while the virtual keyboard/mouse and precision touchpad are created once and merge every controller's input on the host side (keyboard modifiers are OR-ed and keys unioned, mouse buttons are OR-ed with relative motion passed through, and touchpad contacts get per-controller identifiers). Returning shows a confirmation dialog warning that the service will stop.

### Web Gamepad (Controlled Device)

After the controlled device starts its service, it runs a built-in HTTP + WebSocket server (port 37285) hosting the web gamepad. Any device on the same LAN can open the address shown on the "Web gamepad" card in a browser, or scan the card's QR code, to turn the browser into a controller: the web page sends `Hello` / `GamepadInput` over `/ws`, the controlled device bridges it to the local virtual gamepad and returns haptics, matching the logic of the PC-side web gamepad. The card lets you select a network interface and shows the current `IP:port` and a link QR code.

Enable **HTTPS** on the card to serve the same page over TLS on the same port. The app generates a self-signed certificate covering every LAN address; on the first visit the phone asks you to continue past the warning, after which the page is a secure context and gyroscope input (`wss://`) becomes available. HTTP stays available when the switch is off.

### Floating Mode

In floating mode the app minimizes and the gamepad floats above other apps as an overlay window, so you can consult guides or watch videos while playing; the displayed buttons inherit the configured opacity. On first use, grant the "Display over other apps" permission.

### External Gamepad Forwarding

Connect an Android-compatible gamepad to the phone via an OTG cable or Bluetooth, useful for wireless connectivity and motion support of telescopic controllers:

- Supports mainstream gamepads such as Xbox 360 / Xbox One / PlayStation (DS4/DS5) / Nintendo Switch Pro
- Based on SDL3 + HIDAPI, with multiple gamepads supported at once; view driver, rumble, motion, touchpad, and trigger capabilities and re-detect at any time
- The GKME-USB driver takes over Flydigi APEX 6 Pro (voice-coil haptics + adaptive-trigger rendering), SInput (dual-band rumble and touchpads) and Steam Controller 2026 (Triton 8 kHz mu-law PCM haptics) over USB
- Supports DualSense adaptive trigger passthrough, gamepad LED/player indicator passthrough, and gamepad speaker audio with voice coil actuator haptics
- Every button on physical gamepads can be remapped
- Customizable vibration feedback: strong and weak vibration can be freely mapped to the phone or gamepad motors, with left/right motor swapping

---

## Download & Build

### Related Repositories

GKME is split across three repositories:

| Component | Repository | Description |
|-----------|------------|-------------|
| **Android app** (this repo) | [4zyz4/GKME](https://github.com/4zyz4/GKME) | Phone-side app: on-screen gamepad, keyboard/mouse, controlled device, local mode |
| **PC client** | [4zyz4/GKME-Windows](https://github.com/4zyz4/GKME-Windows) | Windows / Linux desktop receiver: virtual gamepad emulation, USB/IP, WiFi discovery, built-in web gamepad server |
| **Web gamepad** | [4zyz4/GKME-Web](https://github.com/4zyz4/GKME-Web) | Browser-based virtual gamepad served by the PC client or by the phone in controlled device mode |

> The Android app pulls in the web gamepad as a Git submodule checked out at `android/src/main/assets/web`.

### Download Releases

Go to [GitHub Releases](https://github.com/4zyz4/GKME/releases) to download the latest version, or visit the [official website](https://gkme.databk.top) for more information.

### Nightly Builds

Nightly builds are produced automatically from the latest `master` commits and published to the [`nightly` pre-release](https://github.com/4zyz4/GKME/releases/tag/nightly). They are **test builds that may contain bugs or incomplete features** — please don't use them as your daily driver, and back up your data before upgrading.

### Build from Source

```bash
git clone --recursive https://github.com/4zyz4/GKME.git
cd GKME
./gradlew assembleDebug
```

If you cloned without `--recursive`, run `git submodule update --init` in the repository root to check out the web gamepad submodule.

---

## System Requirements

### Runtime Environment

| Item | Requirement |
|------|-------------|
| Base | Android **8.0 (API 26)** or later, 1080p+ resolution recommended |
| Bluetooth mode | Android **9+ (API 28)** |
| Multi-motor support | Android S+ (API 31) |
| PC side | HID report mapping for Windows / Android / Linux; USB (AOA) needs no adb (first use may require a WinUSB driver on the PC); USB (ADB) requires adb (Android SDK platform-tools), or you can place `platform-tools` in the PC program directory as a bundled adb (the bundled version keeps only adb) |

### Permissions & Services as Needed

The following features require additional permissions or third-party service support:

| Feature | Requirement |
|---------|-------------|
| Floating mode | "Display over other apps" (overlay) permission |
| USB mode | USB (AOA) mode is the default and needs no USB debugging (see [Quick Start](#usb-connection)); USB (ADB) fallback requires "USB debugging" enabled on the phone |
| Local mode / Controlled device mode | [Shizuku](https://shizuku.rikka.app/) installed and running (creates a virtual gamepad via Shizuku + uinput) |
| Web gamepad | Browser and controlled device on the same LAN (port 37285) |

---

## Comparison with Similar Projects

GKME sits at the intersection of phone-as-gamepad, Android-side virtual input, DSU motion, and browser gamepads. The tables below compare representative open-source and free projects; they are based on public documentation and repository implementations as of December 26, 2026, and features or project status may change.

Legend: ✅ supported · ⚠️ partial / limited · — not offered or not documented.

### Core capabilities

| Project | WiFi | USB | Bluetooth | DSU | Local uinput | Controlled receiver | Web gamepad | Keyboard & mouse | Motion | Advanced haptics / AT | Layout & macros | Multi-controller | iOS | Open source |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **GKME** | ✅ | ✅ AOA / ADB | ✅ HID / BLE | ✅ | ✅ Shizuku | ✅ | ✅ | ✅ | ✅ | ✅ PWLE / HD rumble / voice coil / AT | ✅ | ✅ | ✅ Web | ✅ GPL-3.0 |
| [OmniPad](https://github.com/WizardOfXerox/OmniPad) | ✅ | ✅ ADB | ✅ HID | ✅ | — | — | ✅ | ✅ | ✅ | ⚠️ basic rumble | ✅ | ✅ 16 | ✅ native / Web | ✅ MIT |
| [NEXPAD](https://github.com/parmarsanket/NEXPAD) | ✅ | ✅ AOA / ADB | ⚠️ RFCOMM | ✅ | — | — | — | — | ✅ | ⚠️ basic rumble | ✅ | ⚠️ | — | ✅ Apache-2.0 |
| [TouchPlay](https://github.com/shantoshdurai/touchplay-releases) | ✅ | ✅ tethering | ✅ HID | — | — | — | — | ✅ | ✅ Gyro Aim | ⚠️ rumble | ✅ | ✅ 8 | — | ⚠️ server |
| [PadForge](https://github.com/hifihedgehog/PadForge) | ✅ Web / Remote Play | — | — | ✅ | — | — | ✅ | ✅ | ✅ | ✅ AT / lightbar / audio | ✅ | ✅ 16 | ✅ Web | ⚠️ CC BY-NC-SA |
| [Monect PC Remote](https://www.monect.com/) | ✅ | ✅ | ✅ in-app | — | — | — | ✅ | ✅ | ✅ | ⚠️ | ✅ | ⚠️ | ✅ | — |
| [PulsePad](https://github.com/princewithwifi/PlusePad) | ✅ | ✅ ADB | — | — | — | — | — | ✅ | — | ⚠️ basic rumble | ✅ | — | — | ✅ MIT |
| [AndroidDSU](https://github.com/PlayXboxtion963/AndroidDSU) | ✅ DSU | — | — | ✅ | — | — | — | — | ✅ | ⚠️ rumble | ⚠️ | — | — | ✅ MIT |
| [Steam Controller for Android](https://github.com/SonicDX12/SteamController-Android) | — | ✅ OTG | ✅ BLE | — | ✅ Shizuku | — | — | ✅ Desktop | ⚠️ parsed | ⚠️ basic rumble | ✅ | — | — | ✅ MIT |
| [lemoGamePad ultimate](https://github.com/Alamshowkatdar/lemoGamePad-ultimate) | ✅ | ✅ tethering | ✅ HID | — | — | — | ✅ | — | ✅ | ⚠️ basic rumble | ✅ | ✅ 8 | ✅ Web | ✅ MIT |
| [VGamepad](https://github.com/PJSoftCo/VGamepad) | ✅ | — | ✅ in-app | ✅ Cemuhook | — | — | — | ⚠️ basic | ✅ | ⚠️ basic rumble | ✅ | ✅ multi | ✅ native | — |

### Extended comparison

| Project | Desktop OS | Streaming / preview / cloud gaming | Touchpad | External gamepad input / passthrough | Gyro aim | Tilt steering | Macros / combos | Virtual controller output | Adaptive triggers | Audio / mic / lighting | Auto profile per game | Config share / import-export | Account / ads / telemetry |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **GKME** | Win / Linux | — | ✅ | ✅ Multi-gamepad | ✅ | ✅ | ✅ Record/playback | Xbox / DS4 / DS5 / Switch Pro / Joy-Con | ✅ | ✅ | — | ✅ JSON / ZIP | ✅ None |
| [OmniPad](https://github.com/WizardOfXerox/OmniPad) | Win / Linux / macOS | ✅ Video / audio | ✅ | — | ✅ | ✅ | ✅ Timed macros | X360 / DS4 / KBM | — | ⚠️ Audio / mic | ✅ Win | ✅ Import/export | ✅ None |
| [NEXPAD](https://github.com/parmarsanket/NEXPAD) | Win | — | ✅ | — | ✅ | ✅ | — | X360 / DS4 | — | — | — | ✅ Layout export | ✅ None |
| [TouchPlay](https://github.com/shantoshdurai/touchplay-releases) | Win / Linux | ✅ Mirror / 2nd screen / cloud gaming | ✅ | — | ✅ | ✅ | ⚠️ Combos | X360 / DS4 | — | — | — | ✅ Layout codes | ⚠️ Anonymous analytics |
| [PadForge](https://github.com/hifihedgehog/PadForge) | Win | ✅ Remote Play (video + sound) | ✅ | ✅ | ✅ | ✅ | ✅ Rich macros | Xbox / PS / Switch / Steam / KBM / VR | ✅ | ✅ | ✅ | ✅ Import/export | ✅ None |
| [Monect PC Remote](https://www.monect.com/) | Win / macOS | ✅ Video / camera / virtual displays | ✅ | — | ✅ Sensors | ✅ Sensors | ⚠️ Scripts | X360 / DirectInput | — | — | — | ✅ Community layouts | ❌ Ads / IAP / account |
| [PulsePad](https://github.com/princewithwifi/PlusePad) | Win / Linux / macOS* | — | — | — | — | — | — | Xbox 360 / evdev | — | — | — | — | ✅ None |
| [AndroidDSU](https://github.com/PlayXboxtion963/AndroidDSU) | — | — | ✅ DSU touchpad | — | ✅ DSU motion | — | — | DSU (Cemuhook) | — | — | — | — | ✅ None |
| [Steam Controller for Android](https://github.com/SonicDX12/SteamController-Android) | — | — | ⚠️ Mouse / scroll only | ✅ Steam Controller 2026 | ⚠️ Parsed | — | — | X360 / XOne / DS4 / DS5 / KBM | — | — | ✅ | ✅ JSON backup | ✅ None |
| [lemoGamePad ultimate](https://github.com/Alamshowkatdar/lemoGamePad-ultimate) | Win / Linux | ✅ PC screen preview | — | — | ✅ | ✅ | — | X360 / DS4 | — | — | — | ✅ QR / share codes | ✅ None |
| [VGamepad](https://github.com/PJSoftCo/VGamepad) | Win / Linux / macOS | — | — | — | ✅ | ✅ | — | Xbox / PS / Joy-Con | — | — | — | — | ⚠️ Free tier ads / IAP |

Notes:

- **Controlled receiver**: Android receives input from a remote controller and creates local virtual gamepads. GKME is the only project in this list that documents this as a full working mode.
- **Bluetooth**: includes phones acting as Bluetooth HID, GKME's BLE GATT link, and Android-side BLE controller input (Steam Controller for Android); see each cell for direction. NEXPAD uses Bluetooth RFCOMM (requires NEXPAD Desktop, 125 Hz), not standard HID, so it is marked ⚠️.
- **Advanced haptics / AT**: PWLE envelopes, Switch Pro HD rumble, voice-coil audio, and DualSense adaptive-trigger/LED sync; basic rumble alone is marked ⚠️.
- **Layout & macros**: the core table combines them; the extended table splits out macros/combos and config sharing. Combos or simple scripts alone are marked ⚠️.
- **Streaming / preview / cloud gaming**: PC video or audio streamed to a phone/browser, second screens, screen previews, and phone-side cloud-gaming overlays; phone-to-PC screen mirroring alone is not counted.
- **External gamepad input / passthrough**: physical gamepads connected to a phone via OTG/Bluetooth and forwarded, or PC-side support for a wide range of physical gamepads as mapped inputs (PadForge, Steam Controller for Android).
- **Audio / mic / lighting**: controller or phone audio return, microphone input, and LED/lighting sync; partial support is marked ⚠️.
- **Auto profile per game**: automatic layout/profile switching based on the foreground game; OmniPad uses Windows foreground-process detection, and Steam Controller for Android binds profiles to apps.
- **Account / ads / telemetry**: ✅ None = no account, no ads, and no telemetry found; TouchPlay has no account or ads but uses anonymous Firebase analytics; Monect has ads and in-app purchases, and some features require an account.
- **OmniPad**: the server supports up to 16 input slots; streaming/audio and auto profile switching are mainly Windows-side; iOS is a sideloaded IPA, with a Web client as well.
- **PadForge**: v7.0.0 adds Remote Play, streaming the PC's screen and sound to a phone, tablet, or another PC's browser, with touch, controller, or mouse and keyboard input; the web controller supports up to 16 players.
- **VGamepad**: in 2026 the server added Bluetooth connectivity (the app pairs with the server; not standard Bluetooth HID), with Windows / macOS / Linux support and multiple controllers connected concurrently. Joy-Con/Cemuhook data is output on `127.0.0.1:26760` as a DSU motion source. Keyboard/mouse support is limited to basic WASD/mouse navigation; the free Lite tier has ads and IAP/subscriptions, the paid version is a one-time purchase; no account is required, and the privacy policy states that no data is collected.
- **PulsePad** on macOS currently runs only the daemon; the virtual gamepad is not implemented (marked `*`).
- **AndroidDSU** has no PC client and outputs DSU directly to emulators that support CemuHook; **Steam Controller for Android** is an Android-only app with no desktop platform.
- **lemoGamePad ultimate** supports iOS through its browser pad (Safari iOS 13+); there is no native iOS app. Its Bluetooth HID mode has no rumble, screen preview, or multi-controller slots.
- **TouchPlay** is closed source on Android; only its PC server sources are published. **PadForge** is source-available under CC BY-NC-SA (non-commercial), not an OSI open-source license.

GKME's differentiator is not any single row but the combination: five transports, both controller and controlled-device roles, a web gamepad served by the phone itself, and deep haptics/audio integration — all sharing one layout and mapping configuration.

---

## License

This project is released under the [GNU General Public License v3.0](LICENSE).

Copyright (C) 2026 4zyz4

```
This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <https://www.gnu.org/licenses/>.
```

---

## Sponsor

If you find GKME helpful, consider supporting its development via WeChat Pay or Alipay: [4zyz4/sponsor](https://github.com/4zyz4/sponsor).

---

## Acknowledgements

### Referenced & Derived Projects

| Project | Purpose |
|---------|---------|
| [**HIDMaestro**](https://github.com/hifihedgehog/HIDMaestro) | Virtual gamepad driver framework |
| [**usbip-win2**](https://github.com/vadimgrn/usbip-win2) | PC-side virtual HID device bridging driver |
| [**Moonlight**](https://github.com/moonlight-stream/moonlight-android) | Reference for DualSense touchpad recognition algorithm |
| [**Axixi2233/moonlight-android**](https://github.com/Axixi2233/moonlight-android) | Early origin of the GKME-USB driver (since heavily rewritten) |
| [**ApexSenseBridge**](https://github.com/ReynArts/ApexSenseBridge) | Flydigi APEX 6 GPA6 haptics and trigger protocol reference |
| [**openflydigi**](https://github.com/mkaliaha/openflydigi) | Flydigi GPA6 protocol documentation reference |
| [**qiin2333/moonlight-vplus**](https://github.com/qiin2333/moonlight-vplus) | Source of DS Bluetooth driver |
| [**EMotion**](https://github.com/DecidedX/EMotion-Desktop) | DSU UDP protocol compatibility reference |
| [**NEXPAD**](https://github.com/parmarsanket/NEXPAD) | Reference for the AOA 2.0 accessory mode and cold-start attach flow |
| [**Zephyr Pad**](https://github.com/josiasmartins/zephyr-pad) | Xbox Bluetooth (HID over GATT) emulation reference (MIT) |

### Open-Source Libraries Used

| Library | Purpose |
|---------|---------|
| [SDL3 / HIDAPI](https://libsdl.org/) | Physical gamepad input and HID access; Steam Controller (Triton) and SInput HID protocol reference |
| [Dagger Hilt](https://dagger.dev/hilt/) | Dependency injection framework |
| [Shizuku](https://shizuku.rikka.app/) | Authorization for creating virtual gamepads in local / controlled device modes |
| [BouncyCastle](https://www.bouncycastle.org/) | Runtime self-signed certificate for the web gamepad's HTTPS |
