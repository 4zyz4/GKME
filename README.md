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

- 💬 QQ group: **639317971**
- 🌐 Official website: [gkme.databk.top](https://gkme.databk.top)
- 💻 PC client repository: [4zyz4/GKME-Windows](https://github.com/4zyz4/GKME-Windows)
- 🕸️ Web gamepad repository: [4zyz4/GKME-Web](https://github.com/4zyz4/GKME-Web)
- 📖 Internal developer architecture docs are in [`docs/`](docs/README.md) (protocol, transport, input, UI, haptics, controlled side, native, etc.)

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
| **USB (ADB)** | Direct cable connection, the PC communicates with the phone via `adb forward`, no LAN needed and lower latency; USB discovery aligns with WiFi broadcast. Selected with the **ADB** chip under USB mode | USB debugging enabled on the phone; adb available on the PC |
| **USB (AOA)** | Same cable without adb or USB debugging: the PC switches the phone into Android Open Accessory and streams over the accessory endpoints. Selected with the **AOA** chip under USB mode (default) | Phone USB mode on File transfer (MTP); first use may install a WinUSB driver on the PC |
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

### 🎮 Device Emulation & Input

| Feature | Description |
|---------|-------------|
| **On-screen gamepad** | Full emulation: ABXY buttons, sticks, D-pad, analog triggers, shoulder buttons, DS4 touchpad |
| **Keyboard & mouse** | Full keyboard mapping and mouse control; the touchpad supports multi-touch, scrolling, and 7 customizable gestures with configurable swipe thresholds; custom keypads support 4-way / 8-way modes |
| **Volume key mapping** | Set key combinations for the phone's volume keys |
| **Chord timing** | Mapped combinations can be sent simultaneously (default), frame by frame, or with a custom 1–100 ms press interval, making shortcuts such as Ctrl+C more reliable |
| **Motion control** | Uses the gyroscope and accelerometer of the phone or an external gamepad, mappable to mouse/stick/gamepad input, with deadzone/anti-deadzone and accelerometer steering |
| **Sensitivity curves** | The gyro/accelerometer-to-stick and gyro-to-mouse curves share the same sensitivity curve, with multi-point and full-screen magnified editing |
| **External gamepad forwarding** | Connect physical gamepads via OTG or Bluetooth (SDL3 + HIDAPI, plus the in-house GKME-USB driver), with multiple gamepads supported at once; every button can be remapped and forwarded together with touch input |
| **Screen-off mode** | Turns the screen off while the service keeps running to save power |

### 🎨 Customization & Appearance

| Feature | Description |
|---------|-------------|
| **Custom button layout** | Fully customizable layout with drag-to-resize and drag-to-move; import/export layouts as JSON |
| **Macro recording** | Record gamepad, keyboard, and mouse output on the main screen; preview curves/points and trim the beginning/end, import/export single macros, and map them to circle/rectangle macro buttons with exclusive, long-press, and loop modes |
| **Layout preset system** | Create, copy, rename, and delete presets with graphical previews |
| **Button display styles** | Xbox / PlayStation / Nintendo Switch button styles; shows the shifted character when Shift is held |
| **Appearance customization** | Backgrounds, buttons, sticks, and touchpads support solid colors or custom images, adjustable control opacity (100% by default), exportable as ZIP configs, and colors can bind to gamepad LEDs |
| **Global layout settings** | Gyro settings are upgraded to a full-screen global settings page, with physical gamepad and volume key mapping moved into it; settings are saved with layout presets |
| **Transition animations** | Animated transitions for settings page switches, the layout editing overlay, and parameter changes |
| **Update check** | Silently checks GitHub Releases every 3 days; when a new release is found it offers a download link to the official website and can be dismissed for that version (manual check is available on the About page) |

### ⚡ Haptics & Feedback

| Feature | Description |
|---------|-------------|
| **Vibration feedback** | Vibrate on button press/release; in-game vibration can be mapped to phone or gamepad motors, with freely assignable strong/weak vibration and left/right motor swapping |
| **Android 16+ envelope haptics (PWLE)** | Drives the phone motor with native PWLE envelopes generated by PCM2PWLE (amplitude + frequency), as part of HD vibration (type 4) |
| **Switch Pro HD rumble** | Synthesizes Switch Pro HD rumble locally on the phone and converts PC-side PCM into Switch HD rumble |
| **Gamepad audio / voice coil actuators** | Phone speaker and controller audio use a direct low-latency AAudio stream (falling back to AudioTrack when unavailable); a physical DualSense speaker plays PC audio and supports voice coil actuator haptics |
| **Adaptive triggers** | Receives DualSense adaptive trigger effects from the PC and forwards them to the physical gamepad over USB |
| **LED sync** | Forwards gamepad LED colors and player indicators; appearance colors can bind to the LED in real time |

### 🖥️ PC-side & Protocol Capabilities

| Feature | Description |
|---------|-------------|
| **Switch Pro / Joy-Con emulation** | The PC side can emulate a Switch Pro gamepad and dual Joy-Cons over USB; dual Joy-Cons support HD rumble, with rumble parameters synthesized locally on the phone |
| **Multi-platform compatibility** | HID report mapping for Windows / Android / Linux |
| **Variable polling rate** | Selectable polling rate from 30–1000 Hz |
| **Battery sync** | Phone battery level and charging state are recognized by Steam (WiFi DS4 and DS5 modes only) |
| **Multi-gamepad support** | Input, motion, audio, haptics, and adaptive triggers can each select a different device |

---

## Quick Start

### WiFi Connection

Connect the phone and PC to the same WiFi, open the app, and tap start service; the PC will discover it and can connect with one click. You can also enter the IP manually.

### Bluetooth Connection

Bluetooth mode offers two transports:

- **HID gamepad**: search and pair from the Bluetooth settings of your PC or another Android phone, and the phone becomes a real wireless gamepad (no desktop GKME needed, but vibration and gyro are unavailable).
- **Connect GKME**: open GKME on the controlled device (Windows or Linux/BlueZ), then choose Connect GKME on the phone and start the service. The phone advertises a connectable BLE GKME GATT service, so the controlled device discovers it automatically (no pairing or classic discoverability needed) and shows a Bluetooth card; click Connect to use gamepad, mouse/keyboard, precision touchpad, rumble and LED. Over BLE the input loop is capped at 60 Hz and frames are batched; downlink audio uses a compact 40 ms IMA-ADPCM frame (8 kHz mono speaker + 2 kHz stereo voice coils, ~6.5 KB/s) and the microphone uses 4 kHz 8-bit (40 ms frames, ~4.5 KB/s), keeping recognizable audio while staying within the BLE link budget so controls stay low-latency.

### USB Connection (ADB)

Connect the phone to the PC with a cable and select USB mode in the app. On first use, enable USB debugging on the phone:

1. Open "Settings → About phone" and tap "Build number" 7 times to enable developer options;
2. Go back to "Settings → System → Developer options" and enable "USB debugging";
3. Connect the phone to the PC with a cable and allow USB debugging for that PC on the phone.

The PC side prefers an already-running adb, then adb from PATH / Android SDK, and finally the bundled adb in the program directory under `platform-tools` (the bundled `platform-tools` has been trimmed to contain only adb). PC-side USB discovery aligns with WiFi broadcast; once a USB device is detected, just click "Connect".

In USB mode, two chips select the transport: **AOA** (default) or **ADB**. ADB requires USB debugging and reaches the PC through `adb forward`. **AOA (Android Open Accessory)** needs neither adb nor USB debugging: turn USB debugging off (simplest; with it on the phone enumerates as accessory + ADB and may need an extra WinUSB binding), keep the phone's USB mode on File transfer (MTP), select AOA, start the service, and the desktop app offers an AOA card. The desktop sends the standard AOA handshake and streams the same protobuf frames over the accessory's bulk endpoints; Android launches GKME through the manifest accessory filter even if the app was not in the foreground. The first connect may install a WinUSB driver for the phone on the PC (prompted). After using AOA, unplug and replug the cable to return to MTP/ADB.

Start the USB service in GKME before connecting from the PC. On MIUI / HyperOS and other aggressive battery managers, also allow GKME to auto-start and run in the background; otherwise the accessory attach cannot bring the service up and the desktop will report no data.

### Local Mode (Shizuku)

Select "Local" as the connection method and tap "Start service"; the app will create a virtual gamepad on the current device via Shizuku authorization and enter floating mode, without needing any PC or other device.

- On first use, install and start [Shizuku](https://shizuku.rikka.app/); the connection page guides you through authorization, and if not ready it keeps polling and continues starting automatically after authorization.
- While the service is running, minimizing the app always returns to floating mode.
- Local mode creates a virtual mouse, so a physical gamepad mapped to the mouse (or stick/gyro-to-mouse) works normally; movement from the on-screen touchpad is still not injected, avoiding conflicts with screen touch.
- Local mode does not expose haptics data (to avoid a feedback loop between phone vibration and the virtual gamepad); the FF capability is still exposed to the system.

### Controlled Device Mode

Select "As controlled device" under the WiFi "Control type" and tap "Start service" to enter the controlled connection page (its layout and interaction mirror the PC-side host). The controlled device scans for and can connect to multiple remote controllers at once; each controller creates its own virtual gamepad via Shizuku + uinput, while the virtual keyboard/mouse and precision touchpad are created once and merge every controller's input on the host side (keyboard modifiers are OR-ed and keys unioned, mouse buttons are OR-ed with relative motion passed through, and touchpad contacts get per-controller identifiers). Returning shows a confirmation dialog warning that the service will stop.

### Web Gamepad (Controlled Device)

After the controlled device starts its service, it runs a built-in HTTP + WebSocket server (port 37285) hosting the web gamepad. Any device on the same LAN can open the address shown on the "Web gamepad" card in a browser, or scan the card's QR code, to turn the browser into a controller: the web page sends `Hello` / `GamepadInput` over `/ws`, the controlled device bridges it to the local virtual gamepad and returns haptics, matching the logic of the PC-side web gamepad. The card lets you select a network interface and shows the current `IP:port` and a link QR code.

Enable **HTTPS** on the card to serve the same page over TLS on the same port. The app generates a self-signed certificate covering every LAN address; on the first visit the phone asks you to continue past the warning, after which the page is a secure context and gyroscope input (`wss://`) becomes available. HTTP stays available when the switch is off.

### Floating Mode

In floating mode the app minimizes and the gamepad floats above other apps as an overlay window, so you can consult guides or watch videos while playing; the displayed buttons inherit the configured opacity. On first use, grant the "Display over other apps" permission.

### External Gamepad Forwarding

Connect an Android-compatible gamepad to the phone via an OTG cable or Bluetooth, useful for wireless connectivity and motion support of telescopic controllers:

- Supports mainstream gamepads such as Xbox 360 / Xbox One / PlayStation (DS4/DS5) / Nintendo Switch Pro
- Based on SDL3 + HIDAPI, with multiple gamepads supported at once; view driver, rumble, motion, touchpad, and trigger capabilities and re-detect at any time
- The in-house GKME-USB driver takes over Flydigi APEX 6 Pro (voice-coil haptics + adaptive-trigger rendering), SInput (dual-band rumble and touchpads) and Steam Controller 2026 (Triton 8 kHz mu-law PCM haptics) over USB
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
| USB (ADB) mode | "USB debugging" enabled on the phone (see [Quick Start](#usb-connection-adb)); USB (AOA) mode needs no USB debugging |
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

### Open-Source Libraries Used

| Library | Purpose |
|---------|---------|
| [SDL3 / HIDAPI](https://libsdl.org/) | Physical gamepad input and HID access; Steam Controller (Triton) and SInput HID protocol reference |
| [Dagger Hilt](https://dagger.dev/hilt/) | Dependency injection framework |
| [Shizuku](https://shizuku.rikka.app/) | Authorization for creating virtual gamepads in local / controlled device modes |
| [BouncyCastle](https://www.bouncycastle.org/) | Runtime self-signed certificate for the web gamepad's HTTPS |
