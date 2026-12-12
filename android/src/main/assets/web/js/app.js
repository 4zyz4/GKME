// GKME-Web — application controller.
//
// Wires the connection, layout engine, input aggregation, haptics and the
// settings UI together, mirroring the Android GkViewModel + MainActivity roles.

import { Connection, getDeviceName, setDeviceName } from "./protocol.js";
import { GamepadLayout, DEFAULT_APPEARANCE, normalizeButton, onScreenGridSize } from "./layout.js";
import {
  BIT, Kb, KB_MODIFIER_CODES, MODIFIER_BITS, CONTROLS, getControl, DPAD,
  DISPLAY_MODES, defaultSizeFor, controlDisplayName, CUSTOM_BUTTON_DEFAULT_TEXT, MACRO_BUTTON_DEFAULT_TEXT,
  mouseButtonsFromBits, SETTINGS_BUTTON_ACTION, SETTINGS_BUTTON_DIRECTIONS,
  resolveSettingsButtonDirection, settingsButtonActionLabel,
} from "./controls.js";
import {
  PHYSICAL_BUTTONS, mappingOutputs, mappingTiming, shapeStick, routeSticks,
  directionOf, directionAt, splitOutputs, dpadFromBits,
} from "./physical.js";
import {
  loadSettings, saveSettings, ensurePresets, savePresets, getActivePresetName,
  setActivePresetName, InputState, DEFAULT_SETTINGS,
} from "./state.js";
import { Haptics } from "./haptics.js";
import { MotionSensors } from "./sensors.js";
import {
  GyroProcessor, GYRO_ACTIVATE_MODE, GYRO_BASE_DIRECTION, GYRO_COORDINATE_SYSTEM,
  GYRO_MODE, GYRO_MODES, GYRO_ORIENTATION,
} from "./gyro.js";
import { PAGES } from "./settings-pages.js";
import { BUILTIN_PRESETS, BUILTIN_PRESET_ORDER } from "./presets.js";
import { LayoutEditor } from "./editor.js";
import { GlobalSettingsPanel } from "./global-settings.js";
import { showConfirm, showInput, showIosFullscreenHint } from "./dialog.js";
import { setForceLandscape } from "./orientation.js";
import { t, applyStaticTranslations, keypadDefaultTexts } from "./i18n.js";
import {
  MacroCapture, MacroRepository, MACRO_EVENT_TYPE, MACRO_MIN_DURATION_MS,
  MACRO_SAMPLE_INTERVAL_MS, macroToJsonObject, normalizeMacro,
} from "./macro.js";
import { showMacroSaveDialog } from "./macro-page.js";

// ── Settings animation constants (mirrors MainActivitySettings.kt) ──
const SETTINGS_OPEN_DURATION = 300;
const SETTINGS_CLOSE_DURATION = 300;
const CATEGORY_SWITCH_DURATION = 150;
const PAGE_SWITCH_OFFSET = 24; // dp (1 CSS px ≈ 1 dp)
// Android easeOutQuint(): PathInterpolator(0.22f, 1f, 0.36f, 1f).
const EASE_OUT_QUINT = "cubic-bezier(0.22, 1, 0.36, 1)";
// PointerAcceleration.REFERENCE_HZ — mouse acceleration is calibrated at 120 Hz.
const MOUSE_ACCEL_REFERENCE_HZ = 120;

class App {
  constructor() {
    applyStaticTranslations();
    this.settings = loadSettings();
    // The web build has no appearance editor; always use the Android default profile.
    this.settings.appearance = JSON.parse(JSON.stringify(DEFAULT_APPEARANCE));
    this.presets = ensurePresets();
    this.activePreset = getActivePresetName();
    if (!this.presets[this.activePreset]) this.activePreset = "full_con";
    this.conn = new Connection();
    this.state = new InputState();
    this.haptics = new Haptics(this.settings);

    // ── Global macro library ──
    this.macroRepository = new MacroRepository();
    this.macros = this.macroRepository.list();
    this.macroCapture = null;
    this._recordTimer = null;
    this._recordMode = false;
    this._macroToken = 0;
    this._macroTimers = [];
    this._macroSourceKey = null;
    this._macroExclusive = false;
    // Macro output layer (mirrors GkViewModel's macro* fields).
    this.macroOut = {
      buttons: 0 >>> 0,
      leftX: 0, leftY: 0, rightX: 0, rightY: 0,
      leftTrigger: 0, rightTrigger: 0,
      mouseButtons: 0,
      mouseDx: 0, mouseDy: 0, mouseWheel: 0, mousePan: 0,
      keys: new Set(),
      modifiers: 0,
      touches: null,
      precisionTouchpad: null,
      touchActive: false,
      playing: false,
    };
    // 「按下时阻止」sources and outputs suppressed after a non-restoring block.
    this._keyBlocks = new Map();
    this._suppressedOutputs = new Set();
    // Outputs that were held when a restoring block began (GkViewModel's
    // restorableOutputs). Only these may reappear when the block ends.
    this._restorableOutputs = new Set();
    // Motion sensors (phone gyro / accelerometer), see js/sensors.js + js/gyro.js.
    this.sensors = new MotionSensors();
    this.sensors.start();
    this.gyroProcessor = new GyroProcessor();
    this._gyroOutput = null;
    this._gyroTouchHeld = false;
    this._gyroPhysicalHeld = false;
    this._gyroMouseAccumX = 0;
    this._gyroMouseAccumY = 0;
    this._gyroLastFrame = 0;

    this.kbKeys = new Set();
    this.kbModifiers = 0;
    this.shiftActive = false;

    // Fractional mousepad accumulators (the wire format carries integers).
    this.mouseAccumX = 0;
    this.mouseAccumY = 0;
    this.wheelAccumX = 0;
    this.wheelAccumY = 0;

    this.physicalButtons = 0;
    this.physicalEnabled = false;
    // Physical-controller mapped outputs (mirrors GkViewModel.applyPhysicalMappings).
    this.mappedKbKeys = new Set();
    this.mappedKbModifiers = 0;
    // Keyboard scan codes produced by on-screen custom buttons / keypads.
    this.customKbKeys = new Set();
    this.customKbModifiers = 0;
    this._physSources = new Map();
    this._physMouseVec = { x: 0, y: 0 };
    this._physMouseAccumX = 0;
    this._physMouseAccumY = 0;
    this._physMouseLast = 0;

    // Per-source chord state for mapped custom bits / keypad regions.
    this._comboStates = new Map();

    this._raf = null;
    this._sendTimer = null;
    this._wakeLock = null;
    this._lastInputJson = "";
    this._connState = "disconnected";

    this._bindDom();
    this._bindConnection();
    this._buildLayout();
    this._applyOrientationMode();
    this.layout.resize();
    this._buildSettings();
    this.editor = new LayoutEditor(this);
    this.globalSettings = new GlobalSettingsPanel(this);
    this._startLoops();
    // First connection is manual: wait for the user to tap 连接.
    this._updateStatus("disconnected");
    if (this.settings.screen.keepAwake) this._acquireWakeLock();
  }

  // ── DOM ──
  _bindDom() {
    this.topbar = document.getElementById("topbar");
    this.statusText = document.getElementById("statusText");
    this.connectOverlay = document.getElementById("connectOverlay");
    this.connectMsg = document.getElementById("connectMsg");
    this.connectBtn = document.getElementById("connectBtn");
    this.canvas = document.getElementById("gamepad");
    this.settingsPanel = document.getElementById("settings");
    this.settingsBody = document.getElementById("settingsBody");
    this.settingsNav = document.getElementById("settingsNav");
    this.settingsNavList = document.getElementById("settingsNavList");
    this.settingsClose = document.getElementById("settingsClose");
    this.toast = document.getElementById("toast");

    this.settingsClose.addEventListener("click", () => this.closeSettings());
    window.addEventListener("gamepadconnected", () => this._onGamepadsChanged());
    window.addEventListener("gamepaddisconnected", () => this._onGamepadsChanged());
    // iOS Safari ignores `user-scalable=no` and keeps its own pinch-zoom / rotate
    // recognizer running on multi-finger input even with `touch-action: none`;
    // every extra finger then costs main-thread time. Cancel the proprietary
    // gesture events (only Safari fires these, so this is a no-op elsewhere).
    for (const type of ["gesturestart", "gesturechange", "gestureend"]) {
      document.addEventListener(type, (e) => e.preventDefault(), { passive: false });
    }
    // The canvas is only repainted when something changes; iOS may drop the
    // backing store while the page is in the background, so repaint on resume.
    const repaint = () => { if (this.layout) this.layout.render(); };
    document.addEventListener("visibilitychange", () => { if (!document.hidden) repaint(); });
    window.addEventListener("pageshow", repaint);
    window.addEventListener("focus", repaint);
    const onViewportChange = () => this._onViewportChange();
    window.addEventListener("resize", onViewportChange);
    window.addEventListener("orientationchange", () => setTimeout(onViewportChange, 300));
    if (window.visualViewport) window.visualViewport.addEventListener("resize", onViewportChange);
    document.addEventListener("fullscreenchange", () => setTimeout(() => { this.layout.resize(); this._positionStatus(); }, 300));

    this.connectBtn.addEventListener("click", () => {
      // iOS 13+ only grants motion access from a user gesture.
      this.sensors.requestPermission().catch(() => {});
      this.conn.connect();
      this._enterFullscreen();
    });
  }

  _toast(msg, ms = 2200) {
    this.toast.textContent = msg;
    this.toast.classList.add("show");
    clearTimeout(this._toastTimer);
    this._toastTimer = setTimeout(() => this.toast.classList.remove("show"), ms);
  }

  _isIOS() {
    return /iPad|iPhone|iPod/.test(navigator.userAgent) ||
      (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
  }

  /** Browsers without a usable Screen Orientation API (notably iOS Safari)
   *  cannot lock the screen; fall back to rotating the page itself. */
  _shouldForceLandscape() {
    if (typeof window.matchMedia !== "function") return false;
    if (!window.matchMedia("(orientation: portrait)").matches) return false;
    // iOS never implements Screen Orientation lock() reliably, so always fall
    // back to the CSS rotation there.
    if (this._isIOS()) return true;
    const lockable = !!(screen.orientation && typeof screen.orientation.lock === "function");
    return !lockable && window.matchMedia("(pointer: coarse)").matches;
  }

  _applyOrientationMode() {
    const force = this._shouldForceLandscape();
    if (force !== this._forceLandscape) {
      this._forceLandscape = force;
      setForceLandscape(force);
    }
    // iOS Safari sizes 100vh/100vw to the largest viewport, so set the rotated
    // body explicitly from the live visual viewport to keep layout in sync.
    if (force) {
      document.body.style.width = window.innerHeight + "px";
      document.body.style.height = window.innerWidth + "px";
    } else {
      document.body.style.width = "";
      document.body.style.height = "";
    }
  }

  _onViewportChange() {
    this._applyOrientationMode();
    if (!this.layout) return;
    this.layout.resize();
    this._positionStatus();
  }

  _enterFullscreen() {
    const el = document.documentElement;

    if (!document.fullscreenElement && el.requestFullscreen) {
      el.requestFullscreen().catch(() => {});
    } else if (this._isIOS() && !navigator.standalone) {
      showIosFullscreenHint();
    }

    if (screen.orientation && screen.orientation.lock) {
      screen.orientation.lock("landscape").catch(() => {});
    }
    // Toggling fullscreen can change the usable viewport; re-evaluate rotation.
    this._onViewportChange();
  }

  async _acquireWakeLock() {
    if (!("wakeLock" in navigator)) return;
    try {
      this._wakeLock = await navigator.wakeLock.request("screen");
    } catch {}
  }

  async _releaseWakeLock() {
    try { await this._wakeLock?.release(); } catch {}
    this._wakeLock = null;
  }

  // ── Layout ──
  _buildLayout() {
    this.layout = new GamepadLayout(this.canvas, {
      onOpenSettings: () => this.openSettings(),
      settingsButtonHasActions: () => this._settingsButtonHasActions(),
      onSettingsWheelStart: () => this._showSettingsWheel(),
      onSettingsWheelMove: (sx, sy, ex, ey) => this._updateSettingsWheel(sx, sy, ex, ey),
      onSettingsWheelEnd: (sx, sy, ex, ey, execute) => this._endSettingsWheel(sx, sy, ex, ey, execute),
      onRecordToggle: () => this._toggleMacroRecording(),
      onMacroDown: (b) => this._onMacroButtonDown(b),
      onMacroUp: (b, cancelled) => this._onMacroButtonUp(b, cancelled),
      onButtonDown: (id, bit) => {
        if (this._macroExclusive) return;
        this.state._touchButtons = (this.state._touchButtons | bit) >>> 0;
        // Send the press before any (possibly blocking) haptic call so the
        // host sees it without waiting for the next timer tick.
        this._sendFrame();
        this.haptics.buttonPulse(true);
      },
      onButtonUp: (id, bit) => {
        if (this._macroExclusive) return;
        this.state._touchButtons = (this.state._touchButtons & ~bit) >>> 0;
        this._sendFrame();
        this.haptics.buttonPulse(false);
      },
      onStick: (axis, x, y) => {
        if (this._macroExclusive) return;
        if (axis === "left") { this.state.leftStickX = x; this.state.leftStickY = y; }
        else { this.state.rightStickX = x; this.state.rightStickY = y; }
      },
      onDpad: (hat) => {
        if (this._macroExclusive) return;
        this.state._touchDpad = hat >>> 0;
        this._sendFrame();
        const pressed = (hat >>> 0) !== 0;
        if (pressed !== this._dpadPressed) {
          this._dpadPressed = pressed;
          this.haptics.buttonPulse(pressed);
        }
      },
      onTrigger: (which, value) => {
        if (this._macroExclusive) return;
        if (which === "left") this.state.leftTrigger = value;
        else this.state.rightTrigger = value;
      },
      onTouchpad: (touches) => {
        if (this._macroExclusive) return;
        this.state.touches = touches;
      },
      // Keep the precision-touchpad contacts in the snapshot (mirrors
      // GamepadState.precisionTouchpad): every frame carries the current full
      // state, so contacts keep being reported for as long as a finger is down
      // — the host's tap/gesture detection needs that stream, and a single
      // down/up pair around one poll tick would otherwise look like noise.
      // `immediate` marks a contact-count change (a finger down or lifted) and
      // is sent right away so short taps are never collapsed between frames.
      onPrecisionTouchpad: (contacts, immediate) => {
        if (this._macroExclusive) return;
        this.state.precisionTouchpad = { contacts, buttons: 0 };
        if (immediate) this._sendFrame();
      },
      onMouseMove: (dx, dy, speed, b) => this._onMouseMove(dx, dy, speed, b),
      onMouseScroll: (dx, dy, b) => this._onMouseScroll(dx, dy, b),
      onMouseButton: (bit, down) => this._onMouseButton(bit, down),
      // Mirrors ACTION_DOWN: a new mousepad gesture drops the fractional
      // cursor/scroll accumulators left over from the previous one.
      onMouseGestureStart: () => {
        this.mouseAccumX = 0;
        this.mouseAccumY = 0;
        this.wheelAccumX = 0;
        this.wheelAccumY = 0;
      },
      // Mirrors ACTION_POINTER_DOWN: only the scroll accumulators are cleared.
      onMouseExtraPointer: () => {
        this.wheelAccumX = 0;
        this.wheelAccumY = 0;
      },
      onHaptic: (down) => this.haptics.buttonPulse(down),
      onCustomBits: (bits, down, meta) => this._applyCustomBits(bits, down, meta),
      onKey: (code, down) => this._onKey(code, down),
      onEditChanged: () => this.editor && this.editor.onEditChanged(),
      onEditEnd: () => this.editor && this.editor.onEditEnd(),
      onSelect: (id) => this.editor && this.editor.onSelect(id),
      onOverlapSelection: (ids, x, y) => {
        if (this.editor) this.editor.showOverlapPicker(ids, x, y);
      },
    });
    this.layout.setDisplayMode(this.settings.displayMode);
    this.layout.keyboardShift = false;
    this.layout.setPreset(this.presets[this.activePreset]);
    this._positionStatus();

    this._applyAppearanceToLayout();
  }

  _loadPreset(name) {
    if (!this.presets[name]) return;
    this.activePreset = name;
    setActivePresetName(name);
    this.clearAllKeyBlocks();
    this.layout.setPreset(this.presets[name]);
    if (this.gyroProcessor) this.gyroProcessor.reset();
    this._positionStatus();
    this._toast(t("presets.loaded", this.presetDisplayName(name)));
  }

  _saveCurrentPreset() {
    this.presets[this.activePreset] = this.layout.serialize();
    savePresets(this.presets);
    this._toast(t("presets.saved", this.presetDisplayName(this.activePreset)));
  }

  _applyCustomBits(bits, down, meta) {
    if (this._macroExclusive) return;
    const source = (meta && meta.source) || "custom";
    // 按下时阻止其他按键：active while this custom button is held.
    const button = this.layout.getButton(source.replace(/^custom:/, ""));
    if (button && button.blockKeysEnabled) {
      if (down) {
        this.setKeyBlock(source, button.blockedBits || [], true, button.blockRestoreOnRelease !== false);
      } else {
        this.clearKeyBlock(source);
      }
    }
    const timing = (meta && meta.timing) || "SIMULTANEOUS";
    let interval = 0;
    if (timing === "FRAME_BY_FRAME") interval = 16;
    else if (timing === "CUSTOM_INTERVAL") {
      interval = Math.max(1, Math.min(100, Number(meta && meta.intervalMs) || 16));
    }

    const target = down ? Array.from(new Set(bits || [])) : [];
    let st = this._comboStates.get(source);
    if (!st) {
      st = { target: [], applied: new Set(), timers: [] };
      this._comboStates.set(source, st);
    }
    if (st.target.length === target.length && st.target.every((v, i) => v === target[i])) return;
    st.target = target;
    for (const timer of st.timers) clearTimeout(timer);
    st.timers = [];

    const up = Array.from(st.applied).filter((bit) => !target.includes(bit)).reverse();
    const press = target.filter((bit) => !st.applied.has(bit));
    const apply = (list, isDown) => {
      for (const value of list) {
        const bit = Number(value) | 0;
        if (bit < 0) {
          // Negative outputs are keyboard scan codes; the union is recomputed
          // below so overlapping sources never release each other's keys.
          if (isDown) st.applied.add(bit);
          else st.applied.delete(bit);
          continue;
        }
        if (isDown) {
          this.state._customBits = (this.state._customBits | bit) >>> 0;
          st.applied.add(bit);
        } else {
          this.state._customBits = (this.state._customBits & ~bit) >>> 0;
          st.applied.delete(bit);
        }
      }
      this._syncCustomKeyboard();
      this._sendFrame();
    };

    if (interval <= 0) {
      if (up.length) apply(up, false);
      if (press.length) apply(press, true);
    } else {
      let delay = 0;
      const schedule = (list, isDown) => {
        for (const bit of list) {
          if (delay === 0) apply([bit], isDown);
          else st.timers.push(setTimeout(() => apply([bit], isDown), delay));
          delay += interval;
        }
      };
      schedule(up, false);
      schedule(press, true);
    }

    // Custom buttons / custom keypad emit through this path instead of
    // onButtonDown/Up, so fire the button pulse here too (skip empty mappings
    // to avoid double pulses when sliding across an unconfigured keypad).
    if (bits && bits.length) this.haptics.buttonPulse(down);
  }

  /** Recomputes the keyboard union produced by every on-screen chord source. */
  _syncCustomKeyboard() {
    const union = [];
    for (const state of this._comboStates.values()) {
      for (const value of state.applied) union.push(value);
    }
    const { modifiers, keys } = splitOutputs(union);
    this.customKbKeys = keys;
    this.customKbModifiers = modifiers >>> 0;
  }

  _onKey(code, down) {
    if (this._macroExclusive) return;
    if (KB_MODIFIER_CODES.has(code)) {
      const mbit = this._modifierBitFor(code);
      if (down) {
        this.kbModifiers |= mbit;
      } else {
        this.kbModifiers &= ~mbit;
      }
    } else if (down) {
      this.kbKeys.add(code);
    } else {
      this.kbKeys.delete(code);
    }
    this._sendFrame();
    // Shift affects keyboard labels.
    const shift = code === Kb.LShift || code === Kb.RShift;
    if (shift) {
      this.shiftActive = down;
      this.layout.setKeyboardShift(down);
    }
    this.haptics.buttonPulse(down);
  }

  // ── Mousepad input (mirrors MainActivityControls.moveRaw / doScroll) ──
  _onMouseMove(dx, dy, speed, b) {
    if (this._macroExclusive) return;
    const accel = Array.isArray(b.mouseAcceleration) ? Number(b.mouseAcceleration[1]) || 0 : 0;
    // PointerAcceleration.multiplier(): normalise px/ms to the 120 Hz reference.
    const accelScale = accel > 0 && speed > 0 ? 1 + accel * (speed * 1000) / MOUSE_ACCEL_REFERENCE_HZ : 1;
    const sens = Number.isFinite(b.mouseSensitivity) ? b.mouseSensitivity : 1;
    this.mouseAccumX += dx * accelScale * sens;
    this.mouseAccumY += dy * accelScale * sens;
    let ix = Math.trunc(this.mouseAccumX);
    let iy = Math.trunc(this.mouseAccumY);
    this.mouseAccumX -= ix;
    this.mouseAccumY -= iy;
    if (!ix && !iy) return;
    // The host writes these into a 16-bit HID field.
    ix = Math.max(-32767, Math.min(32767, ix));
    iy = Math.max(-32767, Math.min(32767, iy));
    this.state.mouseDx += ix;
    this.state.mouseDy += iy;
    this._sendFrame();
  }

  _onMouseScroll(dx, dy, b) {
    if (this._macroExclusive) return;
    // Android: vertical keeps the sign, horizontal is negated unless inverted.
    const sDx = b.invertScrollH ? dx : -dx;
    const sDy = b.invertScrollV ? -dy : dy;
    const sens = Number.isFinite(b.scrollSensitivity) ? b.scrollSensitivity : 0.1;
    // WebSocket is equivalent to Android's Wi-Fi/USB path: 120-count units.
    const factor = 33;
    this.wheelAccumY += sDy * sens * factor;
    this.wheelAccumX += sDx * sens * factor;
    let wy = Math.trunc(this.wheelAccumY);
    let wx = Math.trunc(this.wheelAccumX);
    this.wheelAccumY -= wy;
    this.wheelAccumX -= wx;
    if (!wx && !wy) return;
    wy = Math.max(-32767, Math.min(32767, wy));
    wx = Math.max(-32767, Math.min(32767, wx));
    this.state.mouseWheel += wy;
    this.state.mousePan += wx;
    this._sendFrame();
  }

  _onMouseButton(bit, down) {
    if (this._macroExclusive) return;
    if (down) this.state.mouseGestureButtons = (this.state.mouseGestureButtons | bit) >>> 0;
    else this.state.mouseGestureButtons = (this.state.mouseGestureButtons & ~bit) >>> 0;
    this._sendFrame();
  }

  _modifierBitFor(code) {
    switch (code) {
      case Kb.LCtrl: return MODIFIER_BITS.LCtrl;
      case Kb.LShift: return MODIFIER_BITS.LShift;
      case Kb.LAlt: return MODIFIER_BITS.LAlt;
      case Kb.LGui: return MODIFIER_BITS.LGui;
      case Kb.RCtrl: return MODIFIER_BITS.RCtrl;
      case Kb.RShift: return MODIFIER_BITS.RShift;
      case Kb.RAlt: return MODIFIER_BITS.RAlt;
      case Kb.RGui: return MODIFIER_BITS.RGui;
      default: return 0;
    }
  }

  // ── Connection ──
  _bindConnection() {
    this.conn.addEventListener("status", (e) => this._updateStatus(e.detail.state));
    this.conn.addEventListener("vibration", (e) => {
      this.haptics.rumble(e.detail.largeMotor, e.detail.smallMotor);
    });
    this.conn.addEventListener("led", (e) => {
      this._onLed(e.detail);
    });
    this.conn.addEventListener("serverDisconnect", (e) => {
      this._toast(e.detail ? t("app.hostDisconnectedReason", e.detail) : t("app.hostDisconnected"));
    });
  }

  _updateStatus(state) {
    this._connState = state;
    const map = {
      connecting: t("status.connecting"),
      connected: t("status.connected"),
      disconnected: t("status.disconnected"),
    };
    this.statusText.textContent = map[state] || map.disconnected;
    this.connectOverlay.classList.toggle("hidden", state === "connected");
    if (state === "connected" && this.settings.screen.keepAwake) this._acquireWakeLock();
    this._positionStatus();
  }

  /** Keep the status label centred on the touchpad, matching where the
   *  device actually is on screen (and out of the settings overlay). */
  _positionStatus() {
    if (!this.layout || !this.topbar) return;
    const tp = this.layout.buttons.find((b) => b.isTouchpad || b.isMousepad);
    // Mirrors Android: the status label is a child of the touchpad view, so it
    // is only shown when such a control (or a mousepad) exists in the layout.
    this.topbar.classList.toggle("no-touchpad", !tp);
    let left;
    let top;
    if (tp) {
      const r = this.layout.gridRect(tp);
      left = r.x + r.w / 2;
      top = r.y + r.h / 2;
    } else {
      left = this.layout.cssW / 2;
      top = this.layout.cssH * 0.28;
    }
    this.topbar.style.left = left + "px";
    this.topbar.style.top = top + "px";
  }

  _onLed(led) {
    this._ledColor = led.color;
    // Optional LED-bound appearance could be applied here.
  }

  // ── Motion / gyro (mirrors GkViewModel's gyro section) ──

  /**
   * Effective gyro configuration: per-layout overrides fall back to the app
   * defaults. `inverted` is the landscape-secondary display rotation, matching
   * Android's ROTATION_270 check.
   */
  gyroConfig() {
    const g = this.settings.gyro || {};
    const layout = this.layout || {};
    const pick = (override, fallback) => (override !== null && override !== undefined ? override : fallback);
    const rawAngle = typeof screen !== "undefined" && screen.orientation && Number.isFinite(screen.orientation.angle)
      ? screen.orientation.angle
      : (typeof window !== "undefined" && Number.isFinite(Number(window.orientation)) ? Number(window.orientation) : 0);
    const angle = ((Math.round(rawAngle) % 360) + 360) % 360;
    const orientation = pick(layout.gyroOrientation, g.orientation);
    const activateMode = pick(layout.gyroActivateMode, g.activateMode);
    const mode = pick(layout.gyroMode, g.mode);
    return {
      enabled: g.enabled !== false,
      orientation: Object.values(GYRO_ORIENTATION).includes(orientation) ? orientation : GYRO_ORIENTATION.LANDSCAPE,
      activateMode: activateMode === GYRO_ACTIVATE_MODE.BUTTON ? GYRO_ACTIVATE_MODE.BUTTON : GYRO_ACTIVATE_MODE.ALWAYS,
      mode: GYRO_MODES.includes(mode) ? mode : GYRO_MODE.HANDHELD,
      sensitivity: pick(layout.gyroModeSensitivity, g.sensitivity != null ? g.sensitivity : 20),
      deadZone: pick(layout.gyroDeadZone, g.deadZone != null ? g.deadZone : 0),
      reverseDeadZone: pick(layout.gyroReverseDeadZone, g.reverseDeadZone != null ? g.reverseDeadZone : 0),
      baseDirection: g.baseDirection === GYRO_BASE_DIRECTION.HORIZONTAL
        ? GYRO_BASE_DIRECTION.HORIZONTAL
        : GYRO_BASE_DIRECTION.VERTICAL,
      coordinateSystem: Object.values(GYRO_COORDINATE_SYSTEM).includes(g.coordinateSystem)
        ? g.coordinateSystem
        : GYRO_COORDINATE_SYSTEM.YAW_ROLL,
      inverted: angle === 270,
    };
  }

  /** Updates an app-wide gyro option (base direction / coordinate system). */
  setGlobalGyro(patch) {
    if (!this.settings.gyro) this.settings.gyro = {};
    Object.assign(this.settings.gyro, patch);
    this.gyroProcessor.reset();
    saveSettings(this.settings);
  }

  /**
   * Every pressed on-screen control with `gyroActivate` counts as an activation
   * source (joysticks only while deflected, since controlActive is cleared at
   * centre).
   */
  _refreshGyroTouchActivation() {
    let held = false;
    if (this.layout) {
      for (const [id, active] of this.layout.controlActive) {
        if (!active) continue;
        const button = this.layout.getButton(id);
        if (button && button.gyroActivate) {
          held = true;
          break;
        }
      }
    }
    this._gyroTouchHeld = held;
  }

  _updateGyro(dt) {
    const cfg = this.gyroConfig();
    const active = cfg.enabled && (
      cfg.activateMode === GYRO_ACTIVATE_MODE.BUTTON
        ? (this._gyroTouchHeld || this._gyroPhysicalHeld)
        : true
    );
    this.sensors.setOrientation(cfg.orientation, cfg.inverted);
    const sample = this.sensors.sample();
    const out = this.gyroProcessor.update(sample, cfg, active, dt);
    this._gyroOutput = out;

    const st = this.state;
    if (out.active) {
      st.gyroX = out.forwardGyro.x;
      st.gyroY = out.forwardGyro.y;
      st.gyroZ = out.forwardGyro.z;
      st.accelX = out.forwardAccel.x;
      st.accelY = out.forwardAccel.y;
      st.accelZ = out.forwardAccel.z;
    } else {
      st.gyroX = 0;
      st.gyroY = 0;
      st.gyroZ = 0;
      st.accelX = 0;
      st.accelY = 0;
      st.accelZ = 0;
    }
  }

  /**
   * Gyro → mouse integration, one step per send tick (mirrors the Android send
   * loop's `gyroMouseAccum` += -mapped * sens * 50).
   */
  _gyroMouseStep() {
    const out = this._gyroOutput;
    if (this._macroExclusive) {
      this._gyroMouseAccumX = 0;
      this._gyroMouseAccumY = 0;
      return;
    }
    if (!out || !out.active || out.mode !== GYRO_MODE.MOUSE) return;
    if (!this.conn.connected) {
      this._gyroMouseAccumX = 0;
      this._gyroMouseAccumY = 0;
      return;
    }
    this._gyroMouseAccumX += -out.mappedX * out.sens * 50;
    this._gyroMouseAccumY += -out.mappedY * out.sens * 50;
    const rawMx = Math.trunc(this._gyroMouseAccumX);
    const rawMy = Math.trunc(this._gyroMouseAccumY);
    const mx = Math.max(-127, Math.min(127, rawMx));
    const my = Math.max(-127, Math.min(127, rawMy));
    this._gyroMouseAccumX -= rawMx;
    this._gyroMouseAccumY -= rawMy;
    if (!mx && !my) return;
    const st = this.state;
    st.mouseDx = Math.max(-32768, Math.min(32767, st.mouseDx + mx));
    st.mouseDy = Math.max(-32768, Math.min(32767, st.mouseDy + my));
  }

  // ── Loops ──
  _startLoops() {
    const loop = (now) => {
      const dt = this._gyroLastFrame
        ? Math.max(0, Math.min(0.05, (now - this._gyroLastFrame) / 1000))
        : 1 / 60;
      this._gyroLastFrame = now;
      this._pollPhysicalGamepad();
      this._applyPhysicalStickMouse();
      this._refreshGyroTouchActivation();
      this._updateGyro(dt);
      const eff = this._recomputeEffective();
      this.layout.setPressedBits(eff.buttons);
      // Keyboard highlights include modifier usages (they are tracked as a separate
      // bitfield on the wire, not in the six-key scan-code list).
      const pressedKeys = new Set(eff.keys);
      for (let i = 0; i < 8; i++) {
        if ((eff.modifiers >>> i) & 1) pressedKeys.add(0xe0 + i);
      }
      this.layout.setPressedKeys(pressedKeys);
      // Mirror the combined host state (including gyro stick) onto the on-screen
      // controls, so gyro / physical-controller / macro mappings stay in sync too.
      const gyroOut = this._macroExclusive ? null : this._gyroOutput;
      const gs = gyroOut && gyroOut.active ? gyroOut.stick : null;
      this.layout.setStickValues(
        clampS16(eff.leftStickX + (gs ? gs.lx : 0)),
        clampS16(eff.leftStickY + (gs ? gs.ly : 0)),
        clampS16(eff.rightStickX + (gs ? gs.rx : 0)),
        clampS16(eff.rightStickY + (gs ? gs.ry : 0)),
      );
      this.layout.setTriggerValues(eff.leftTrigger, eff.rightTrigger);
      // Only repaints when input / visuals actually changed (see render()).
      this.layout.paint();
      this._raf = requestAnimationFrame(loop);
    };
    this._raf = requestAnimationFrame(loop);

    this._restartSendLoop();
  }

  _restartSendLoop() {
    if (this._sendTimer) clearInterval(this._sendTimer);
    const hz = Math.max(10, Math.min(1000, this.settings.pollingHz || 125));
    const interval = Math.round(1000 / hz);
    this._sendTimer = setInterval(() => {
      this._gyroMouseStep();
      this._sendFrame();
    }, interval);
  }

  _sendFrame() {
    const st = this.state;
    const eff = this._recomputeEffective();
    if (!this.conn.connected) {
      st.clearMouseDeltas();
      this._clearMacroMouseDeltas();
      return;
    }
    // Mouse deltas are observed here (mirrors ConnectionManager.onMouseOutputObserved).
    if (this.macroCapture) {
      this.macroCapture.onMouseReport(eff.mouseDx, eff.mouseDy, eff.mouseWheel, eff.mousePan);
    }

    // Gyro stick contributions are added on top of the touch/physical values
    // without mutating the persistent snapshot (mirrors GkViewModel's combined
    // phoneStick + physicalStick + gyro output).
    const gyro = this._macroExclusive ? null : this._gyroOutput;
    const input = {
      buttons: eff.buttons >>> 0,
      dpad: eff.dpad >>> 0,
      leftStickX: eff.leftStickX,
      leftStickY: eff.leftStickY,
      rightStickX: eff.rightStickX,
      rightStickY: eff.rightStickY,
      leftTrigger: eff.leftTrigger,
      rightTrigger: eff.rightTrigger,
      touches: eff.touches,
      precisionTouchpad: eff.precisionTouchpad,
      scanCodes: Array.from(eff.keys),
      modifiers: eff.modifiers >>> 0,
      mouseDx: eff.mouseDx | 0,
      mouseDy: eff.mouseDy | 0,
      mouseWheel: eff.mouseWheel | 0,
      mousePan: eff.mousePan | 0,
      mouseButtons: eff.mouseButtons >>> 0,
      gyroX: eff.gyroX,
      gyroY: eff.gyroY,
      gyroZ: eff.gyroZ,
      accelX: eff.accelX,
      accelY: eff.accelY,
      accelZ: eff.accelZ,
    };
    if (gyro && gyro.active) {
      input.leftStickX = clampS16(input.leftStickX + gyro.stick.lx);
      input.leftStickY = clampS16(input.leftStickY + gyro.stick.ly);
      input.rightStickX = clampS16(input.rightStickX + gyro.stick.rx);
      input.rightStickY = clampS16(input.rightStickY + gyro.stick.ry);
    }
    this.conn.sendGamepadInput(input);
    // Mouse deltas are one-shot; periodic frames must not repeat them. The
    // precision-touchpad state is deliberately NOT cleared: a real touchpad
    // reports its contacts every scan, and the host relies on the repeats.
    st.clearMouseDeltas();
    this._clearMacroMouseDeltas();
  }

  _clearMacroMouseDeltas() {
    const m = this.macroOut;
    m.mouseDx = 0;
    m.mouseDy = 0;
    m.mouseWheel = 0;
    m.mousePan = 0;
  }

  /** Union of every active 「按下时阻止」 output (negative = keyboard code). */
  _blockedTokenSet() {
    const out = new Set();
    for (const block of this._keyBlocks.values()) {
      for (const raw of block.bits) out.add(raw);
    }
    return out;
  }

  /** Whether any input source currently requests `raw` (before blocking). */
  _isRawRequested(raw) {
    const code = raw < 0 ? -raw : 0;
    if (code) {
      if (this.kbKeys.has(code) || this.customKbKeys.has(code) ||
          this.mappedKbKeys.has(code) || this.macroOut.keys.has(code)) return true;
      if (code >= 0xE0 && code <= 0xE7) {
        const bit = 1 << (code - 0xE0);
        const mods = (this.kbModifiers | this.customKbModifiers | this.mappedKbModifiers | this.macroOut.modifiers) >>> 0;
        return (mods & bit) !== 0;
      }
      return false;
    }
    const st = this.state;
    const macro = this.macroOut;
    if ((st._touchButtons & raw) !== 0) return true;
    if ((st._physicalButtons & raw) !== 0) return true;
    if ((st._customBits & raw) !== 0) return true;
    if ((macro.buttons & raw) !== 0) return true;
    const hat = (st._touchDpad | st._physicalDpad) >>> 0;
    if (raw === BIT.DPAD_BIT_UP && (hat & DPAD.UP)) return true;
    if (raw === BIT.DPAD_BIT_DOWN && (hat & DPAD.DOWN)) return true;
    if (raw === BIT.DPAD_BIT_LEFT && (hat & DPAD.LEFT)) return true;
    if (raw === BIT.DPAD_BIT_RIGHT && (hat & DPAD.RIGHT)) return true;
    if (raw === BIT.LT && (st.leftTrigger > 0 || macro.leftTrigger > 0)) return true;
    if (raw === BIT.RT && (st.rightTrigger > 0 || macro.rightTrigger > 0)) return true;
    const gesture = this._gestureBitForOutput(raw);
    if (gesture && (st.mouseGestureButtons & gesture) !== 0) return true;
    return false;
  }

  /** Mouse-pad gesture bit (1/2/4/8/16) for a gamepad mouse output bit. */
  _gestureBitForOutput(raw) {
    switch (raw) {
      case BIT.MOUSE_LMB: return 1;
      case BIT.MOUSE_RMB: return 2;
      case BIT.MOUSE_MMB: return 4;
      case BIT.MOUSE_BACK: return 8;
      case BIT.MOUSE_FORWARD: return 16;
      default: return 0;
    }
  }

  /**
   * Rebuilds the outgoing snapshot from every source. Macro output is merged
   * with user / physical input, and blocked outputs are filtered out while
   * their ownership stays intact so they can reappear on release.
   */
  _recomputeEffective() {
    const st = this.state;
    st.recomputeButtons();
    const macro = this.macroOut;

    // Outputs whose non-restoring block ended stay released until pressed again.
    for (const raw of [...this._suppressedOutputs]) {
      if (!this._isRawRequested(raw)) this._suppressedOutputs.delete(raw);
    }
    // A restoring block may only bring back outputs that never let go while
    // it was active; releasing (and pressing again) during the block drops it.
    for (const raw of [...this._restorableOutputs]) {
      if (!this._isRawRequested(raw)) this._restorableOutputs.delete(raw);
    }

    const blocked = this._blockedTokenSet();
    for (const raw of this._suppressedOutputs) blocked.add(raw);
    let blockMask = 0;
    let blockDpad = 0;
    const blockKeys = new Set();
    for (const raw of blocked) {
      if (raw < 0) {
        blockKeys.add(-raw);
        continue;
      }
      blockMask = (blockMask | raw) >>> 0;
      if (raw === BIT.DPAD_BIT_UP) blockDpad |= DPAD.UP;
      else if (raw === BIT.DPAD_BIT_DOWN) blockDpad |= DPAD.DOWN;
      else if (raw === BIT.DPAD_BIT_LEFT) blockDpad |= DPAD.LEFT;
      else if (raw === BIT.DPAD_BIT_RIGHT) blockDpad |= DPAD.RIGHT;
    }

    let buttons;
    let dpad;
    let leftStickX;
    let leftStickY;
    let rightStickX;
    let rightStickY;
    let leftTrigger;
    let rightTrigger;
    let keys;
    let modifiers;
    let gesture;
    let mouseDx;
    let mouseDy;
    let mouseWheel;
    let mousePan;

    if (this._macroExclusive) {
      buttons = 0;
      dpad = 0;
      leftStickX = 0;
      leftStickY = 0;
      rightStickX = 0;
      rightStickY = 0;
      leftTrigger = 0;
      rightTrigger = 0;
      keys = new Set();
      modifiers = 0;
      gesture = 0;
      mouseDx = 0;
      mouseDy = 0;
      mouseWheel = 0;
      mousePan = 0;
    } else {
      buttons = (st._touchButtons | st._physicalButtons | st._customBits) >>> 0;
      dpad = (st._touchDpad | st._physicalDpad) >>> 0;
      leftStickX = st.leftStickX;
      leftStickY = st.leftStickY;
      rightStickX = st.rightStickX;
      rightStickY = st.rightStickY;
      leftTrigger = st.leftTrigger;
      rightTrigger = st.rightTrigger;
      keys = new Set(this.kbKeys);
      for (const code of this.mappedKbKeys) keys.add(code);
      for (const code of this.customKbKeys) keys.add(code);
      modifiers = (this.kbModifiers | this.mappedKbModifiers | this.customKbModifiers) >>> 0;
      gesture = st.mouseGestureButtons >>> 0;
      mouseDx = st.mouseDx;
      mouseDy = st.mouseDy;
      mouseWheel = st.mouseWheel;
      mousePan = st.mousePan;
    }

    // ── Macro output layer ──
    buttons = (buttons | macro.buttons) >>> 0;
    if (macro.buttons & BIT.DPAD_BIT_UP) dpad |= DPAD.UP;
    if (macro.buttons & BIT.DPAD_BIT_DOWN) dpad |= DPAD.DOWN;
    if (macro.buttons & BIT.DPAD_BIT_LEFT) dpad |= DPAD.LEFT;
    if (macro.buttons & BIT.DPAD_BIT_RIGHT) dpad |= DPAD.RIGHT;
    leftStickX = clampS16(leftStickX + macro.leftX);
    leftStickY = clampS16(leftStickY + macro.leftY);
    rightStickX = clampS16(rightStickX + macro.rightX);
    rightStickY = clampS16(rightStickY + macro.rightY);
    leftTrigger = Math.max(leftTrigger, macro.leftTrigger);
    rightTrigger = Math.max(rightTrigger, macro.rightTrigger);
    for (const code of macro.keys) keys.add(code);
    modifiers = (modifiers | macro.modifiers) >>> 0;
    mouseDx = Math.max(-32768, Math.min(32767, mouseDx + macro.mouseDx));
    mouseDy = Math.max(-32768, Math.min(32767, mouseDy + macro.mouseDy));
    mouseWheel = Math.max(-32768, Math.min(32767, mouseWheel + macro.mouseWheel));
    mousePan = Math.max(-32768, Math.min(32767, mousePan + macro.mousePan));

    // ── Blocked outputs ──
    buttons = (buttons & ~blockMask) >>> 0;
    dpad &= ~blockDpad;
    if (blockMask & BIT.LT) leftTrigger = 0;
    if (blockMask & BIT.RT) rightTrigger = 0;
    for (const code of blockKeys) {
      keys.delete(code);
      if (code >= 0xE0 && code <= 0xE7) modifiers &= ~(1 << (code - 0xE0));
    }
    let macroMouse = macro.mouseButtons >>> 0;
    for (const [raw, hid] of [
      [BIT.MOUSE_LMB, 1], [BIT.MOUSE_RMB, 2], [BIT.MOUSE_MMB, 4],
      [BIT.MOUSE_BACK, 8], [BIT.MOUSE_FORWARD, 16],
    ]) {
      if (blockMask & raw) {
        gesture &= ~hid;
        macroMouse &= ~hid;
      }
    }

    // ── Touchpad ──
    const useMacroTouch = macro.touchActive;
    let touches = useMacroTouch ? (macro.touches || []) : (this._macroExclusive ? [] : st.touches);
    let precisionTouchpad = useMacroTouch
      ? macro.precisionTouchpad
      : (this._macroExclusive ? null : st.precisionTouchpad);
    if (!useMacroTouch && precisionTouchpad && !this._hasPrecisionTouchpad()) {
      precisionTouchpad = null;
    }

    const gyro = this._macroExclusive ? null : this._gyroOutput;
    const gyroActive = !!(gyro && gyro.active);
    return {
      buttons: buttons >>> 0,
      dpad: dpad >>> 0,
      leftStickX,
      leftStickY,
      rightStickX,
      rightStickY,
      leftTrigger,
      rightTrigger,
      keys,
      modifiers: modifiers >>> 0,
      mouseButtons: (mouseButtonsFromBits(buttons) | gesture | macroMouse) >>> 0,
      mouseDx,
      mouseDy,
      mouseWheel,
      mousePan,
      touches,
      precisionTouchpad,
      gyroX: gyroActive ? st.gyroX : 0,
      gyroY: gyroActive ? st.gyroY : 0,
      gyroZ: gyroActive ? st.gyroZ : 0,
      accelX: gyroActive ? st.accelX : 0,
      accelY: gyroActive ? st.accelY : 0,
      accelZ: gyroActive ? st.accelZ : 0,
    };
  }

  _hasPrecisionTouchpad() {
    return this.layout.buttons.some((b) => b.isMousepad && b.precisionTouchpad);
  }

  // ── 按下时阻止其他按键 (mirrors GkViewModel.setKeyBlock) ──

  setKeyBlock(sourceKey, bits, active, restoreOnRelease = true) {
    const was = this._keyBlocks.get(sourceKey);
    if (!active || !bits || !bits.length) {
      if (!was) return;
      this._keyBlocks.delete(sourceKey);
      this._afterKeyBlockRemoved(was);
    } else {
      const restore = restoreOnRelease !== false;
      // Outputs already held when the block starts are the only ones allowed
      // to come back when it ends; presses made during the block are dropped.
      const held = (bits || []).filter((raw) => this._isRawRequested(raw));
      if (restore) {
        for (const raw of held) this._restorableOutputs.add(raw);
      }
      this._keyBlocks.set(sourceKey, {
        bits: bits.slice(),
        restore,
        held: new Set(held),
      });
    }
    this._sendFrame();
  }

  clearKeyBlock(sourceKey) {
    const was = this._keyBlocks.get(sourceKey);
    if (!was) return;
    this._keyBlocks.delete(sourceKey);
    this._afterKeyBlockRemoved(was);
    this._sendFrame();
  }

  clearAllKeyBlocks() {
    const removed = [...this._keyBlocks.values()];
    this._keyBlocks.clear();
    for (const block of removed) this._afterKeyBlockRemoved(block);
    this._sendFrame();
  }

  /** 阻止结束时：开始时已按住的输出恢复；阻止期间新按下的保持松开。 */
  _afterKeyBlockRemoved(removed) {
    const blocked = this._blockedTokenSet();
    for (const raw of removed.bits) {
      if (blocked.has(raw)) continue;
      if (!this._isRawRequested(raw)) {
        this._restorableOutputs.delete(raw);
        continue;
      }
      if (!this._restorableOutputs.has(raw)) this._suppressedOutputs.add(raw);
      this._restorableOutputs.delete(raw);
    }
  }

  // ── Macro library (mirrors GkViewModel macro API) ──

  refreshMacros() {
    this.macros = this.macroRepository.list();
  }

  refreshMacroListIfVisible() {
    if (!this.settingsPanel) return;
    if (this.settingsPanel.classList.contains("hidden")) return;
    if (this._category !== "macros") return;
    this._selectCategory("macros", false);
  }

  macroById(id) {
    if (!id) return null;
    return this.macroRepository.load(id);
  }

  saveMacro(macro) {
    const saved = this.macroRepository.save(macro);
    this.refreshMacros();
    return saved;
  }

  deleteMacro(id) {
    this.macroRepository.delete(id);
    this.refreshMacros();
  }

  renameMacro(id, name) {
    const saved = this.macroRepository.rename(id, name);
    this.refreshMacros();
    return saved;
  }

  // ── Macro recording (mirrors MainActivityMacros recording flow) ──

  startMacroRecordingFlow() {
    if (this._recordMode) return;
    this.closeSettings();
    setTimeout(() => {
      if (this._recordMode) return;
      this._enterMacroRecordingMode();
    }, 320);
  }

  _enterMacroRecordingMode() {
    if (this._recordMode) return;
    const button = this.layout.buttons.find((b) => b.isSettings && b.visible !== false);
    if (!button) {
      this.openSettings();
      return;
    }
    this._recordOriginalPos = { id: button.id, x: button.x, y: button.y };
    this._recordMode = true;
    this.layout.setRecordMode(true);
    this.layout.recordActive = false;
    this.layout.render();
    this._toast(t("macro.recordHint"), 3600);
  }

  _toggleMacroRecording() {
    if (!this._recordMode) return;
    if (!this.macroCapture) {
      this.macroCapture = new MacroCapture(() => this._macroSample());
      this.macroCapture.start();
      this.layout.recordActive = true;
      this.layout.render();
      if (this._recordTimer) clearInterval(this._recordTimer);
      this._recordTimer = setInterval(() => {
        if (this.macroCapture) this.macroCapture.tick();
      }, MACRO_SAMPLE_INTERVAL_MS);
    } else {
      this._finishMacroRecording();
    }
  }

  _finishMacroRecording() {
    if (!this.macroCapture) return;
    const macro = this.macroCapture.stop();
    this.macroCapture = null;
    if (this._recordTimer) clearInterval(this._recordTimer);
    this._recordTimer = null;
    this._recordMode = false;
    this.layout.recordActive = false;
    this.layout.setRecordMode(false);
    // Restore the settings button to its original slot (the dragged position
    // was only for the recording overlay, like Android's translation reset).
    if (this._recordOriginalPos) {
      const original = this.layout.buttons.find((b) => b.id === this._recordOriginalPos.id);
      if (original) {
        original.x = this._recordOriginalPos.x;
        original.y = this._recordOriginalPos.y;
      }
      this._recordOriginalPos = null;
    }
    this.layout.render();

    this._category = "macros";
    this.openSettings();
    setTimeout(() => {
      if (!macro || macro.durationMs < MACRO_MIN_DURATION_MS) {
        this._toast(t("macro.tooShort"));
        return;
      }
      if (this.settingsPanel.classList.contains("hidden") || this._category !== "macros") return;
      showMacroSaveDialog(this, macro, {
        onSaved: () => this.refreshMacroListIfVisible(),
      });
    }, 340);
  }

  /** Final output snapshot consumed by MacroCapture (12ms cadence). */
  _macroSample() {
    const eff = this._recomputeEffective();
    return {
      buttons: eff.buttons >>> 0,
      dpad: eff.dpad >>> 0,
      leftStickX: eff.leftStickX | 0,
      leftStickY: eff.leftStickY | 0,
      rightStickX: eff.rightStickX | 0,
      rightStickY: eff.rightStickY | 0,
      leftTrigger: eff.leftTrigger | 0,
      rightTrigger: eff.rightTrigger | 0,
      keys: eff.keys,
      modifiers: eff.modifiers >>> 0,
      mouseButtons: eff.mouseButtons >>> 0,
      touches: eff.touches,
      precisionTouchpad: eff.precisionTouchpad,
    };
  }

  // ── Macro playback (mirrors GkViewModel.playMacro) ──

  _onMacroButtonDown(b) {
    if (this._macroExclusive) return;
    const macro = this.macroById(b.macroId);
    if (!macro) {
      this._toast(t("macro.notFound"));
      return;
    }
    this.haptics.buttonPulse(true);
    if (b.macroLongPress) {
      this.playMacro(b.macroId, {
        loop: !!b.macroLoop,
        exclusive: !!b.macroExclusive,
        sourceKey: "macro:" + b.id,
      });
    }
  }

  _onMacroButtonUp(b, cancelled = false) {
    this.haptics.buttonPulse(false);
    if (b.macroLongPress) {
      this.stopMacro("macro:" + b.id);
      return;
    }
    if (cancelled || this._macroExclusive) return;
    const macro = this.macroById(b.macroId);
    if (!macro) {
      this._toast(t("macro.notFound"));
      return;
    }
    this.playMacro(b.macroId, {
      loop: false,
      exclusive: !!b.macroExclusive,
      sourceKey: "macro:" + b.id,
    });
  }

  playMacro(macroId, { loop = false, exclusive = false, sourceKey = "macro" } = {}) {
    const macro = this.macroById(macroId);
    if (!macro) return false;
    this.stopAllMacros();
    const safe = normalizeMacro(macro);
    this._macroSourceKey = sourceKey;
    if (exclusive) {
      this._macroExclusive = true;
      this._releaseNonMacroInputsForExclusive();
    }
    const token = ++this._macroToken;
    this.macroOut.playing = true;

    // One timer at a time: each tick applies every event that is due, then
    // schedules the next one. A recording can hold thousands of 12ms samples,
    // so one setTimeout per event would be far too expensive.
    const scheduleCycle = () => {
      if (token !== this._macroToken) return;
      const start = performance.now();
      let index = 0;
      const pump = () => {
        if (token !== this._macroToken) return;
        const now = performance.now();
        let applied = false;
        while (index < safe.events.length && safe.events[index].timeMs <= now - start + 0.5) {
          this._applyMacroEvent(safe.events[index], false);
          index++;
          applied = true;
        }
        if (applied) this._sendFrame();
        if (token !== this._macroToken) return;
        if (index < safe.events.length) {
          const delay = Math.max(1, safe.events[index].timeMs - (performance.now() - start));
          this._macroTimers = [setTimeout(pump, delay)];
          return;
        }
        const tail = Math.max(0, safe.durationMs - (performance.now() - start));
        this._macroTimers = [setTimeout(() => {
          if (token !== this._macroToken) return;
          if (loop) {
            this._macroTimers = [];
            this._releaseMacroOutputs();
            this._sendFrame();
            scheduleCycle();
          } else {
            this._finishMacroPlayback(token);
          }
        }, tail)];
      };
      pump();
    };
    scheduleCycle();
    this._sendFrame();
    return true;
  }

  stopMacro(sourceKey) {
    if (this._macroSourceKey !== sourceKey) return;
    this.stopAllMacros();
  }

  stopAllMacros() {
    this._macroToken++;
    this._clearMacroTimers();
    this._releaseMacroOutputs();
    this._macroExclusive = false;
    this.macroOut.playing = false;
    this._macroSourceKey = null;
    this._sendFrame();
  }

  _finishMacroPlayback(token) {
    if (token !== this._macroToken) return;
    this._clearMacroTimers();
    this._releaseMacroOutputs();
    this._macroExclusive = false;
    this.macroOut.playing = false;
    this._macroSourceKey = null;
    this._sendFrame();
  }

  _clearMacroTimers() {
    for (const timer of this._macroTimers) clearTimeout(timer);
    this._macroTimers = [];
  }

  _applyMacroEvent(event, send = true) {
    const m = this.macroOut;
    switch (event.type) {
      case MACRO_EVENT_TYPE.BUTTON:
        m.buttons = (event.pressed
          ? (m.buttons | event.code)
          : (m.buttons & ~event.code)) >>> 0;
        break;
      case MACRO_EVENT_TYPE.KEY: {
        const code = event.code | 0;
        if (code >= 0xE0 && code <= 0xE7) {
          const bit = 1 << (code - 0xE0);
          m.modifiers = (event.pressed ? (m.modifiers | bit) : (m.modifiers & ~bit)) >>> 0;
        } else if (event.pressed) {
          m.keys.add(code);
        } else {
          m.keys.delete(code);
        }
        break;
      }
      case MACRO_EVENT_TYPE.STICK:
        if (event.code === 0) { m.leftX = clampS16(event.x); m.leftY = clampS16(event.y); }
        else { m.rightX = clampS16(event.x); m.rightY = clampS16(event.y); }
        break;
      case MACRO_EVENT_TYPE.TRIGGER: {
        const value = Math.max(0, Math.min(255, event.value | 0));
        if (event.code === 0) m.leftTrigger = value;
        else m.rightTrigger = value;
        break;
      }
      case MACRO_EVENT_TYPE.MOUSE_BUTTON:
        m.mouseButtons = (event.pressed
          ? (m.mouseButtons | (event.code & 0x1f))
          : (m.mouseButtons & ~event.code)) >>> 0;
        break;
      case MACRO_EVENT_TYPE.MOUSE_MOVE:
        m.mouseDx += event.dx | 0;
        m.mouseDy += event.dy | 0;
        m.mouseWheel += event.wheel | 0;
        m.mousePan += event.pan | 0;
        break;
      case MACRO_EVENT_TYPE.TOUCHPAD:
        m.touchActive = true;
        if (event.precision) {
          m.precisionTouchpad = {
            contacts: (event.contacts || []).map((c) => ({ id: c.id, x: c.x, y: c.y })),
            buttons: (event.precisionButtons >>> 0) & 0x1f,
          };
          m.touches = [];
        } else {
          m.precisionTouchpad = null;
          m.touches = (event.contacts || []).map((c) => ({ id: c.id, x: c.x, y: c.y, active: true }));
        }
        break;
      default:
        break;
    }
    if (send) this._sendFrame();
  }

  _releaseMacroOutputs() {
    const m = this.macroOut;
    m.buttons = 0;
    m.leftX = 0;
    m.leftY = 0;
    m.rightX = 0;
    m.rightY = 0;
    m.leftTrigger = 0;
    m.rightTrigger = 0;
    m.mouseButtons = 0;
    m.keys.clear();
    m.modifiers = 0;
    m.touchActive = false;
    m.touches = null;
    m.precisionTouchpad = null;
    this._clearMacroMouseDeltas();
  }

  /** Clears every non-macro source when exclusive playback starts. */
  _releaseNonMacroInputsForExclusive() {
    const st = this.state;
    st._touchButtons = 0;
    st._physicalButtons = 0;
    st._customBits = 0;
    st._touchDpad = 0;
    st._physicalDpad = 0;
    st.leftStickX = 0;
    st.leftStickY = 0;
    st.rightStickX = 0;
    st.rightStickY = 0;
    st.leftTrigger = 0;
    st.rightTrigger = 0;
    st.touches = [];
    st.precisionTouchpad = null;
    st.mouseGestureButtons = 0;
    st.clearMouseDeltas();
    st.recomputeButtons();
    this.kbKeys.clear();
    this.customKbKeys.clear();
    this.mappedKbKeys.clear();
    this.kbModifiers = 0;
    this.customKbModifiers = 0;
    this.mappedKbModifiers = 0;
    for (const combo of this._comboStates.values()) {
      for (const timer of combo.timers) clearTimeout(timer);
    }
    this._comboStates.clear();
    for (const source of this._physSources.values()) {
      for (const timer of source.timers) clearTimeout(timer);
    }
    this._physSources.clear();
    this._physMouseVec = { x: 0, y: 0 };
    this._gyroPhysicalHeld = false;
    this._gyroTouchHeld = false;
  }

  // ── Physical controller forwarding (Gamepad API) ──
  //
  // Mirrors GkViewModel.onPhysicalControllerInput: raw inputs are resolved
  // through the layout's physicalInputMappings, shaped/routed with the layout's
  // stick settings, then applied as a union of the active chord sources.
  _pollPhysicalGamepad() {
    if (!navigator.getGamepads) return;
    const layout = this.layout;
    const mappings = layout.physicalInputMappings || {};
    const clearAll = () => {
      this._setPhysicalSource("buttons", [], "SIMULTANEOUS", 16);
      this._setPhysicalSource("leftStick", [], "SIMULTANEOUS", 16);
      this._setPhysicalSource("rightStick", [], "SIMULTANEOUS", 16);
      this._physMouseVec = { x: 0, y: 0 };
      this._gyroPhysicalHeld = false;
    };
    if (!this.settings.physical.forward || this._macroExclusive) {
      clearAll();
      return;
    }

    const pads = [];
    for (const p of navigator.getGamepads()) if (p && p.connected) pads.push(p);
    this.physicalPresent = pads.length > 0;
    if (!pads.length) {
      clearAll();
      return;
    }

    const pressed = new Set();
    let leftRaw = 0;
    let rightRaw = 0;
    let lx = 0;
    let ly = 0;
    let rx = 0;
    let ry = 0;
    for (const pad of pads) {
      for (const input of PHYSICAL_BUTTONS) {
        const index = input.gamepadButton;
        if (index == null) continue;
        const button = pad.buttons[index];
        if (!button) continue;
        const value = Number(button.value) || 0;
        const down = button.pressed || value > 0.5;
        if (input.trigger === "left") {
          // Analog triggers are forwarded continuously (like Android's
          // physicalLeftTriggerAnalog), even below the digital threshold.
          leftRaw = Math.max(leftRaw, Math.round(value * 255));
          if (down) pressed.add(input.key);
        } else if (input.trigger === "right") {
          rightRaw = Math.max(rightRaw, Math.round(value * 255));
          if (down) pressed.add(input.key);
        } else if (down) {
          pressed.add(input.key);
        }
      }
      const axes = pad.axes || [];
      lx = Math.round((Number(axes[0]) || 0) * 32767);
      ly = Math.round((Number(axes[1]) || 0) * 32767);
      rx = Math.round((Number(axes[2]) || 0) * 32767);
      ry = Math.round((Number(axes[3]) || 0) * 32767);
    }

    // ── Digital mapping ──
    const outputs = new Set();
    let timing = "SIMULTANEOUS";
    let intervalMs = 16;
    for (const key of pressed) {
      const mapping = mappingTiming(mappings, key);
      const outs = mappingOutputs(mappings, key);
      if (outs.length && mapping.comboTiming !== "SIMULTANEOUS" && timing === "SIMULTANEOUS") {
        timing = mapping.comboTiming;
        intervalMs = mapping.comboIntervalMs;
      }
      for (const out of outs) outputs.add(out);
    }
    this._setPhysicalSource("buttons", Array.from(outputs), timing, intervalMs);
    // A trigger only drives the analog axis it is mapped to; remapping it away
    // from LT/RT stops its own axis from moving.
    const leftAnalog = mappingOutputs(mappings, "LT").includes(BIT.LT) ? leftRaw : 0;
    const rightAnalog = mappingOutputs(mappings, "RT").includes(BIT.RT) ? rightRaw : 0;

    // ── Analog sticks ──
    const leftSettings = layout.leftStickSettings;
    const rightSettings = layout.rightStickSettings;
    const [shapedLx, shapedLy] = shapeStick(leftSettings, lx, ly);
    const [shapedRx, shapedRy] = shapeStick(rightSettings, rx, ry);
    const routed = routeSticks(leftSettings, shapedLx, shapedLy, rightSettings, shapedRx, shapedRy);

    // ── Gyro activation ──
    // Mirrors applyPhysicalMappings: a pressed button (or a deflected stick)
    // whose mapping is flagged `gyroActivate` keeps the gyro active.
    let gyroHeld = false;
    for (const key of pressed) {
      if (mappingTiming(mappings, key).gyroActivate) {
        gyroHeld = true;
        break;
      }
    }
    if (!gyroHeld && mappingTiming(mappings, "LEFT_JOYSTICK").gyroActivate && (shapedLx || shapedLy)) gyroHeld = true;
    if (!gyroHeld && mappingTiming(mappings, "RIGHT_JOYSTICK").gyroActivate && (shapedRx || shapedRy)) gyroHeld = true;
    this._gyroPhysicalHeld = gyroHeld;

    this._setStickDirectionSource("leftStick", leftSettings, shapedLx, shapedLy);
    this._setStickDirectionSource("rightStick", rightSettings, shapedRx, shapedRy);
    this._physMouseVec = { x: routed.mouseX, y: routed.mouseY };

    // Physical sticks only override the virtual ones when the touch stick is idle.
    if (!layout.controlActive.get("leftJoystick")) {
      this.state.leftStickX = routed.leftX;
      this.state.leftStickY = routed.leftY;
    }
    if (!layout.controlActive.get("rightJoystick")) {
      this.state.rightStickX = routed.rightX;
      this.state.rightStickY = routed.rightY;
    }
    // The analog trigger axis is driven by the mapping: a trigger remapped away
    // from LT/RT no longer moves its own axis (mirrors applyPhysicalMappings).
    if (!layout.controlActive.get("btnLT")) this.state.leftTrigger = leftAnalog;
    if (!layout.controlActive.get("btnRT")) this.state.rightTrigger = rightAnalog;
  }

  /** Sets one 4/8-way stick direction source from the shaped stick vector. */
  _setStickDirectionSource(name, settings, x, y) {
    const direction = directionOf(settings && settings.mode, x, y);
    if (!direction) {
      this._setPhysicalSource(name, [], "SIMULTANEOUS", 16);
      return;
    }
    const target = directionAt(settings, direction);
    this._setPhysicalSource(name, target.outputs, target.comboTiming, target.comboIntervalMs);
  }

  /**
   * One chord source: applies output transitions (simultaneous or frame-by-frame)
   * and keeps a per-source applied set. The union of all sources is finally
   * written into the input snapshot.
   */
  _setPhysicalSource(name, outputs, timing, intervalMs) {
    const target = Array.from(new Set((outputs || []).map((v) => Number(v) | 0)));
    let state = this._physSources.get(name);
    if (!state) {
      state = { target: [], applied: new Set(), timers: [] };
      this._physSources.set(name, state);
    }
    if (state.target.length === target.length && state.target.every((v, i) => v === target[i])) return;
    state.target = target;
    for (const timer of state.timers) clearTimeout(timer);
    state.timers = [];

    const up = Array.from(state.applied).filter((v) => !target.includes(v)).reverse();
    const press = target.filter((v) => !state.applied.has(v));
    let stepMs = 0;
    if (timing === "FRAME_BY_FRAME") stepMs = 16;
    else if (timing === "CUSTOM_INTERVAL") stepMs = Math.max(1, Math.min(100, Number(intervalMs) || 16));

    const apply = (list, down) => {
      for (const value of list) {
        if (down) state.applied.add(value);
        else state.applied.delete(value);
      }
      this._syncPhysicalOutputs();
    };

    if (stepMs <= 0) {
      if (up.length) apply(up, false);
      if (press.length) apply(press, true);
      return;
    }
    let delay = 0;
    const schedule = (list, down) => {
      for (const value of list) {
        if (delay === 0) apply([value], down);
        else state.timers.push(setTimeout(() => apply([value], down), delay));
        delay += stepMs;
      }
    };
    schedule(up, false);
    schedule(press, true);
  }

  /** Rebuilds the physical output union from every chord source. */
  _syncPhysicalOutputs() {
    const union = new Set();
    for (const state of this._physSources.values()) {
      for (const value of state.applied) union.add(value);
    }
    const { bits, modifiers, keys } = splitOutputs(Array.from(union));
    this.state._physicalButtons = bits >>> 0;
    this.state._physicalDpad = dpadFromBits(bits);
    this.mappedKbKeys = keys;
    this.mappedKbModifiers = modifiers >>> 0;
    this._sendFrame();
  }

  /**
   * Integrates the mouse-mode stick velocity into per-frame deltas. Runs from the
   * animation loop because the physical poll only reports state changes.
   */
  _applyPhysicalStickMouse() {
    const now = performance.now();
    const dt = this._physMouseLast ? Math.min(0.05, (now - this._physMouseLast) / 1000) : 0;
    this._physMouseLast = now;
    const vec = this._physMouseVec || { x: 0, y: 0 };
    if (!vec.x && !vec.y) {
      this._physMouseAccumX = 0;
      this._physMouseAccumY = 0;
      return;
    }
    if (!(dt > 0)) return;
    const speed = 2000; // GkViewModel.PHYSICAL_STICK_MOUSE_SPEED_PX_PER_SEC
    this._physMouseAccumX += vec.x * speed * dt;
    this._physMouseAccumY += vec.y * speed * dt;
    const dx = Math.max(-127, Math.min(127, Math.trunc(this._physMouseAccumX)));
    const dy = Math.max(-127, Math.min(127, Math.trunc(this._physMouseAccumY)));
    this._physMouseAccumX -= dx;
    this._physMouseAccumY -= dy;
    if (!dx && !dy) return;
    const st = this.state;
    st.mouseDx = Math.max(-32768, Math.min(32767, st.mouseDx + dx));
    st.mouseDy = Math.max(-32768, Math.min(32767, st.mouseDy + dy));
    this._sendFrame();
  }

  // ── Settings UI ──
  /** Center of the reveal (in the panel's viewport space) and the radius
   *  needed to cover it, anchored on the settings button when possible. */
  _settingsRevealGeometry() {
    // Panel-local coordinates equal the gamepad layout's coordinate space.
    const w = this.layout ? this.layout.cssW : window.innerWidth;
    const h = this.layout ? this.layout.cssH : window.innerHeight;
    let cx = w / 2;
    let cy = h / 2;
    const button = this.layout && this.layout.buttons.find((b) => b.isSettings && b.visible);
    if (button) {
      const r = this.layout.gridRect(button);
      cx = r.x + r.w / 2;
      cy = r.y + r.h / 2;
    }
    const maxRadius = Math.hypot(Math.max(cx, w - cx), Math.max(cy, h - cy));
    return { cx, cy, maxRadius };
  }

  /** A full-screen rectangle with a circular hole of radius `r` at (cx, cy),
   *  i.e. the inverse of a circle clip. The circle is wound opposite to the
   *  outer rectangle so the nonzero fill rule punches it out — this mirrors
   *  CircularRevealLayout.clipOutPath (the panel stays visible everywhere but
   *  the growing hole). */
  _settingsHolePath(cx, cy, r) {
    const w = this.layout ? this.layout.cssW : window.innerWidth;
    const h = this.layout ? this.layout.cssH : window.innerHeight;
    const rr = Math.max(r, 0.0001);
    const d =
      `M0 0 H${w} V${h} H0 Z ` +
      `M${cx - rr} ${cy} a${rr} ${rr} 0 1 0 ${2 * rr} 0 a${rr} ${rr} 0 1 0 ${-2 * rr} 0 Z`;
    return `path("${d}")`;
  }

  // ── Settings-button radial wheel (mirrors MainActivitySettingsButtonWheel) ──

  _settingsButtonHasActions() {
    const actions = this.settings.settingsButtonActions || {};
    return Object.values(actions).some((a) => a && a !== SETTINGS_BUTTON_ACTION.NONE);
  }

  _showSettingsWheel() {
    this._hideSettingsWheel();
    const actions = this.settings.settingsButtonActions || {};
    const fourWay = this.settings.settingsButtonFourWay !== false;
    const overlay = document.createElement("div");
    overlay.id = "settingsWheel";
    overlay.className = "show";
    for (const direction of SETTINGS_BUTTON_DIRECTIONS) {
      if (fourWay && direction.diagonal) continue;
      const action = actions[direction.id];
      if (!action || action === SETTINGS_BUTTON_ACTION.NONE) continue;
      const item = document.createElement("div");
      item.className = "settingswheelitem";
      item.dataset.dir = direction.id;
      item.textContent = settingsButtonActionLabel(action);
      overlay.appendChild(item);
    }
    document.body.appendChild(overlay);
    this._settingsWheel = overlay;
  }

  _updateSettingsWheel(startX, startY, x, y) {
    if (!this._settingsWheel) return;
    const dir = resolveSettingsButtonDirection(
      x - startX, y - startY, this.settings.settingsButtonFourWay !== false
    );
    for (const item of this._settingsWheel.querySelectorAll(".settingswheelitem")) {
      item.classList.toggle("selected", item.dataset.dir === dir);
    }
  }

  _endSettingsWheel(startX, startY, x, y, execute) {
    const dir = execute
      ? resolveSettingsButtonDirection(
        x - startX, y - startY, this.settings.settingsButtonFourWay !== false
      )
      : null;
    this._hideSettingsWheel();
    if (!dir) return;
    const action = (this.settings.settingsButtonActions || {})[dir];
    if (action && action !== SETTINGS_BUTTON_ACTION.NONE) {
      this._executeSettingsButtonAction(action);
    }
  }

  _hideSettingsWheel() {
    if (this._settingsWheel) {
      this._settingsWheel.remove();
      this._settingsWheel = null;
    }
  }

  _executeSettingsButtonAction(action) {
    switch (action) {
      case SETTINGS_BUTTON_ACTION.OPEN_SETTINGS:
        this.openSettings();
        break;
      case SETTINGS_BUTTON_ACTION.OPEN_MACROS:
        this.openSettings("macros");
        break;
      case SETTINGS_BUTTON_ACTION.PREVIOUS_LAYOUT:
        this._switchPresetBy(-1);
        break;
      case SETTINGS_BUTTON_ACTION.NEXT_LAYOUT:
        this._switchPresetBy(1);
        break;
      case SETTINGS_BUTTON_ACTION.OPEN_LAYOUT_PICKER:
        this.openSettings("presets");
        break;
      case SETTINGS_BUTTON_ACTION.TOGGLE_SERVICE:
        // The web gamepad has no background service; show the connection page.
        this.openSettings("connection");
        break;
      case SETTINGS_BUTTON_ACTION.EDIT_LAYOUT:
        this.enterEditMode();
        break;
      default:
        break;
    }
  }

  _switchPresetBy(delta) {
    const names = this.presetNames();
    if (names.length < 2) return;
    const current = Math.max(0, names.indexOf(this.activePreset));
    const next = ((current + delta) % names.length + names.length) % names.length;
    this._loadPreset(names[next]);
  }

  openSettings(category) {
    const panel = this.settingsPanel;
    if (!panel.classList.contains("hidden")) {
      if (category) this._selectCategory(category, false);
      return;
    }
    this.topbar.classList.add("hidden");
    this.toast.classList.remove("show");
    this._renderSettingsNav();
    this._selectCategory(category || this._category || "connection", false);

    // Circular reveal expanding from the settings button (mirrors
    // MainActivity.animateSettingsOpen / ViewAnimationUtils.createCircularReveal).
    const { cx, cy, maxRadius } = this._settingsRevealGeometry();
    this._settingsAnim?.cancel();
    panel.style.clipPath = `circle(0px at ${cx}px ${cy}px)`;
    panel.classList.remove("hidden");
    const anim = panel.animate(
      [
        { clipPath: `circle(0px at ${cx}px ${cy}px)` },
        { clipPath: `circle(${maxRadius}px at ${cx}px ${cy}px)` },
      ],
      { duration: SETTINGS_OPEN_DURATION, easing: EASE_OUT_QUINT, fill: "both" }
    );
    this._settingsAnim = anim;
    anim.onfinish = () => {
      if (this._settingsAnim !== anim) return;
      this._settingsAnim = null;
      anim.cancel();
      panel.style.clipPath = "";
    };
  }

  closeSettings() {
    const panel = this.settingsPanel;
    const finish = () => {
      panel.classList.add("hidden");
      this.topbar.classList.remove("hidden");
      this._positionStatus();
      // Persist whatever was edited.
      saveSettings(this.settings);
      this.presets[this.activePreset] = this.layout.serialize();
      savePresets(this.presets);
    };

    if (panel.classList.contains("hidden")) {
      finish();
      return;
    }

    // Grow a circular hole from the settings button to erase the panel outward
    // (mirrors MainActivity.animateSettingsClose / CircularRevealLayout).
    const { cx, cy, maxRadius } = this._settingsRevealGeometry();
    this._settingsAnim?.cancel();
    panel.style.clipPath = this._settingsHolePath(cx, cy, 0);
    const anim = panel.animate(
      [
        { clipPath: this._settingsHolePath(cx, cy, 0) },
        { clipPath: this._settingsHolePath(cx, cy, maxRadius) },
      ],
      { duration: SETTINGS_CLOSE_DURATION, easing: EASE_OUT_QUINT, fill: "both" }
    );
    this._settingsAnim = anim;
    anim.onfinish = () => {
      if (this._settingsAnim !== anim) return;
      this._settingsAnim = null;
      anim.cancel();
      panel.style.clipPath = "";
      finish();
    };
  }

  _renderSettingsNav() {
    const cats = [
      ["connection", t("nav.connection")],
      ["presets", t("nav.layout")],
      ["macros", t("nav.macros")],
      ["physical", t("nav.physical")],
      ["vibration", t("nav.vibration")],
      ["gyro", t("nav.gyro")],
      ["misc", t("nav.misc")],
      ["about", t("nav.about")],
    ];
    const list = this.settingsNavList || this.settingsNav;
    list.innerHTML = "";
    for (const [id, label] of cats) {
      const b = document.createElement("button");
      b.className = "navitem";
      b.dataset.cat = id;
      b.textContent = label;
      b.addEventListener("click", () => this._selectCategory(id));
      list.appendChild(b);
    }
  }

  _selectCategory(id, animate = true) {
    const previous = this._category;
    this._category = id;
    const shouldAnimate = animate && previous !== undefined && previous !== id;

    // Sidebar highlight: wipe the fill left→right while cross-fading the label
    // (mirrors MainActivity.animateSidebarItem / SidebarItemDrawable).
    for (const b of this.settingsNav.querySelectorAll(".navitem")) {
      if (!shouldAnimate) b.style.transition = "none";
      b.classList.toggle("active", b.dataset.cat === id);
      if (!shouldAnimate) requestAnimationFrame(() => { b.style.transition = ""; });
    }

    const oldPage = this._pageEl || null;
    const newPage = document.createElement("div");
    newPage.className = "settingspage";
    const builder = PAGES[id];
    if (builder) builder(this, newPage);

    if (shouldAnimate && oldPage) {
      // Old page slides up + fades out; new page rises from below + fades in
      // (mirrors MainActivity.animatePageSwitch).
      for (const c of [...this.settingsBody.children]) {
        if (c !== oldPage) c.remove();
      }
      oldPage.getAnimations().forEach((a) => a.cancel());
      oldPage.style.transform = "";
      oldPage.style.opacity = "";
      this.settingsBody.appendChild(newPage);
      newPage.scrollTop = 0;

      const outAnim = oldPage.animate(
        [
          { transform: "translateY(0)", opacity: 1 },
          { transform: `translateY(-${PAGE_SWITCH_OFFSET}px)`, opacity: 0 },
        ],
        { duration: CATEGORY_SWITCH_DURATION, easing: EASE_OUT_QUINT, fill: "forwards" }
      );
      outAnim.onfinish = () => oldPage.remove();

      newPage.animate(
        [
          { transform: `translateY(${PAGE_SWITCH_OFFSET}px)`, opacity: 0 },
          { transform: "translateY(0)", opacity: 1 },
        ],
        { duration: CATEGORY_SWITCH_DURATION, easing: EASE_OUT_QUINT }
      );
    } else {
      this.settingsBody.innerHTML = "";
      this.settingsBody.appendChild(newPage);
      newPage.scrollTop = 0;
    }
    this._pageEl = newPage;
  }

  /** Rebuild pages whose device list depends on the connected gamepads. */
  _onGamepadsChanged() {
    if (this.globalSettings) this.globalSettings.refreshCurrentTab();
    if (this.settingsPanel.classList.contains("hidden")) return;
    if (this._category === "vibration" || this._category === "physical") {
      this._selectCategory(this._category);
    }
  }

  _buildSettings() {
    this._renderSettingsNav();
  }

  /** Re-render everything that carries UI text after a language switch. */
  _onLanguageChanged() {
    applyStaticTranslations();
    this._renderSettingsNav();
    this._updateStatus(this._connState);
    this._selectCategory(this._category || "misc", false);
    if (this.editor) this.editor.refreshLanguage();
    if (this.globalSettings) this.globalSettings.refreshLanguage();
    this._positionStatus();
  }

  // ── Layout editing ──
  enterEditMode() {
    if (this.editor.isOpen) return;
    this.closeSettings();
    this.editor.open();
  }

  /** Opens the per-layout global settings page (LayoutGlobalSettingsPanel). */
  _openLayoutGlobalSettings() {
    if (!this.editor || !this.editor.isOpen) return;
    this.layout.blockSelection = true;
    this.layout.selectedId = null;
    this.layout.render();
    this.editor.clearParams();
    this.editor.panel.classList.add("hidden");
    if (this.globalSettings) this.globalSettings.show();
  }

  /** Returns from the global settings page to the floating editor. */
  _closeLayoutGlobalSettings() {
    this.layout.blockSelection = false;
    if (this.globalSettings) this.globalSettings.hide();
    if (this.editor && this.editor.isOpen) {
      this.editor.panel.classList.remove("hidden");
    }
  }

  // ── Preset management (used by the 布局预设 settings page) ──
  isBuiltInPreset(name) {
    return BUILTIN_PRESET_ORDER.includes(name);
  }

  presetNames() {
    const builtins = BUILTIN_PRESET_ORDER.filter((name) => this.presets[name]);
    const custom = Object.keys(this.presets).filter((name) => !BUILTIN_PRESET_ORDER.includes(name));
    return builtins.concat(custom);
  }

  presetDisplayName(name) {
    if (name === "full_con") return t("presets.fullController");
    if (name === "keyboard") return t("presets.keyboard");
    if (name === "mouse") return t("presets.mouse");
    return name;
  }

  createDefaultPreset() {
    return { version: 1, buttons: [] };
  }

  async newPreset() {
    const nn = await showInput(t("presets.newTitle"), { hint: t("presets.inputNewName"), prefill: "custom_" + (Object.keys(this.presets).length + 1) });
    if (!nn) return false;
    if (this.presets[nn]) { this._toast(t("presets.exists")); return false; }
    this.presets[nn] = this.createDefaultPreset();
    savePresets(this.presets);
    this._loadPreset(nn);
    return true;
  }

  async copyCurrentPreset() {
    const src = this.activePreset;
    const copyBase = this.presetDisplayName(src).replace(/^(复制_|Copy_|複製_)/, "");
    const nn = await showInput(t("presets.copyTitle"), { hint: t("presets.inputNewName"), prefill: t("presets.copyPrefix") + copyBase });
    if (!nn) return false;
    if (this.presets[nn]) { this._toast(t("presets.exists")); return false; }
    this.presets[nn] = JSON.parse(JSON.stringify(this.presets[src]));
    savePresets(this.presets);
    this._loadPreset(nn);
    return true;
  }

  async renameCurrentPreset() {
    const src = this.activePreset;
    if (this.isBuiltInPreset(src)) { this._toast(t("presets.builtinRename")); return false; }
    const nn = await showInput(t("presets.renameTitle"), { prefill: src });
    if (!nn || nn === src) return false;
    if (this.presets[nn]) { this._toast(t("presets.nameExists")); return false; }
    this.presets[nn] = this.presets[src];
    delete this.presets[src];
    this.activePreset = nn;
    setActivePresetName(nn);
    savePresets(this.presets);
    return true;
  }

  async deleteCurrentPreset() {
    const src = this.activePreset;
    if (this.isBuiltInPreset(src)) { this._toast(t("presets.builtinDelete")); return false; }
    if (!(await showConfirm(t("presets.deleteTitle"), t("presets.deleteConfirm", this.presetDisplayName(src)), { positiveText: t("presets.delete") }))) return false;
    delete this.presets[src];
    savePresets(this.presets);
    const rest = Object.keys(this.presets);
    this._loadPreset(rest.length ? rest[0] : "full_con");
    return true;
  }

  async restoreCurrentDefault() {
    const src = this.activePreset;
    if (!this.isBuiltInPreset(src)) return false;
    if (!(await showConfirm(t("presets.restoreDefaults"), t("presets.restoreConfirm", this.presetDisplayName(src)), { positiveText: t("presets.restoreDefaults") }))) return false;
    this.presets[src] = JSON.parse(JSON.stringify(BUILTIN_PRESETS[src]));
    savePresets(this.presets);
    this._loadPreset(src);
    this._toast(t("presets.restored", this.presetDisplayName(src)));
    return true;
  }

  exportCurrentPreset() {
    const preset = this.layout.serialize();
    // Embed the macros referenced by this layout (mirrors toJsonWithMacros).
    const ids = [];
    const seen = new Set();
    for (const b of preset.buttons || []) {
      if (!b || !b.isMacro || !b.macroId || seen.has(b.macroId)) continue;
      seen.add(b.macroId);
      ids.push(b.macroId);
    }
    const macros = ids
      .map((id) => this.macroRepository.load(id))
      .filter(Boolean)
      .map((m) => macroToJsonObject(m));
    const out = JSON.parse(JSON.stringify(preset));
    if (macros.length) out.macros = macros;
    this._exportJson(this.activePreset + ".json", out);
  }

  async importPresetFromFile(file) {
    try {
      const text = await file.text();
      const obj = JSON.parse(text);
      if (!obj || typeof obj !== "object" || Array.isArray(obj)) throw new Error("invalid layout");
      const embedded = Array.isArray(obj.macros) ? obj.macros.slice() : [];
      delete obj.macros;
      const nn = await showInput(t("presets.importTitle"), { hint: t("presets.inputName"), prefill: file.name.replace(/\.json$/, "") });
      if (!nn) return false;
      if (embedded.length) {
        const importThem = await showConfirm(
          t("macro.importLayoutTitle"),
          t("macro.importLayoutPrompt", embedded.length),
          { positiveText: t("macro.importAction"), negativeText: t("macro.skipAction") }
        );
        if (importThem) {
          const pairs = this.macroRepository.importMacros(embedded);
          const remap = new Map(pairs.map((p) => [p.oldId, p.macro.id]));
          for (const b of obj.buttons || []) {
            if (b && b.isMacro && b.macroId && remap.has(b.macroId)) b.macroId = remap.get(b.macroId);
          }
          this.refreshMacros();
        }
      }
      this.presets[nn] = obj;
      savePresets(this.presets);
      this._loadPreset(nn);
      return true;
    } catch {
      this._toast(t("presets.importFailed"));
      return false;
    }
  }

  _exportJson(filename, obj) {
    const blob = new Blob([JSON.stringify(obj, null, 2)], { type: "application/json" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = filename;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  }

  _showAddControl() {
    const overlay = document.createElement("div");
    overlay.className = "modal";
    const box = document.createElement("div");
    box.className = "modalbox";
    box.appendChild(Object.assign(document.createElement("div"), { className: "modaltitle", textContent: t("app.addControlTitle") }));

    // Mirrors MainActivityEditor.showAddButtonDialog(): gamepad / mouse /
    // keyboard / custom tabs, each with its own grid.
    const groups = [[t("app.addGamepad"), []], [t("app.addMouse"), []], [t("app.addKeyboard"), []], [t("app.addCustom"), []]];
    for (const id of Object.keys(CONTROLS)) {
      if (id === "btnSettings") continue;
      if (getControl(id)?.isKeyboard) groups[2][1].push(id);
      else if (id === "mousepad" || id.startsWith("btnMouse")) groups[1][1].push(id);
      else if (id === "btnCustomCircle" || id === "btnCustomRect" || id === "customKeypad" ||
               id === "btnMacroCircle" || id === "btnMacroRect") groups[3][1].push(id);
      else groups[0][1].push(id);
    }

    const tabs = document.createElement("div");
    tabs.className = "modaltabs";
    const grid = document.createElement("div");
    grid.className = "modalgrid";
    let selected = 0;
    const fill = () => {
      grid.innerHTML = "";
      for (const id of groups[selected][1]) {
        const b = document.createElement("button");
        b.textContent = controlDisplayName(id);
        b.addEventListener("click", () => {
          this._addControl(id);
          overlay.remove();
        });
        grid.appendChild(b);
      }
      Array.from(tabs.children).forEach((el, i) => el.classList.toggle("on", i === selected));
    };
    groups.forEach(([label], i) => {
      const tab = document.createElement("button");
      tab.textContent = label;
      tab.addEventListener("click", () => { selected = i; fill(); });
      tabs.appendChild(tab);
    });
    box.appendChild(tabs);
    fill();
    box.appendChild(grid);
    const close = document.createElement("button");
    close.className = "modalclose";
    close.textContent = t("common.close");
    close.addEventListener("click", () => overlay.remove());
    box.appendChild(close);
    overlay.appendChild(box);
    overlay.addEventListener("click", (e) => { if (e.target === overlay) overlay.remove(); });
    document.body.appendChild(overlay);
  }

  async _addControl(baseId) {
    const [baseW, baseH] = defaultSizeFor(baseId);
    // Default sizes are defined in the legacy 120-column system.
    const scale = this.layout.cols / 120;
    const w = Math.max(1, Math.round(baseW * scale));
    const h = Math.max(1, Math.round(baseH * scale));
    let id = baseId;
    let n = 1;
    while (this.layout.buttons.some((b) => b.id === id)) id = baseId + "_" + n++;
    const spot = this._findFreeSpot(w, h);
    const raw = { id, x: spot.x, y: spot.y, w, h };
    if (baseId === "btnCustomRect" || baseId === "btnCustomCircle") {
      raw.isCustom = true;
      raw.customText = (await showInput(t("app.customTextTitle"), { hint: t("app.customTextHint"), prefill: CUSTOM_BUTTON_DEFAULT_TEXT })) || CUSTOM_BUTTON_DEFAULT_TEXT;
      raw.customBits = [];
    }
    if (baseId === "btnMacroCircle" || baseId === "btnMacroRect") {
      raw.isCustom = true;
      raw.isMacro = true;
      raw.customText = MACRO_BUTTON_DEFAULT_TEXT;
      raw.customBits = [];
      raw.roundShape = baseId === "btnMacroCircle";
    }
    if (baseId === "customKeypad") {
      raw.isKeypad = true;
      raw.keypadTexts = keypadDefaultTexts();
      raw.keypadBits = [[], [], [], [], [], [], [], [], []];
    }
    const b = normalizeButton(raw);
    this.layout.buttons.push(b);
    this.layout.selectedId = b.id;
    this.layout.render();
    this._positionStatus();
    this.editor.onSelect(b.id);
  }

  _findFreeSpot(w, h) {
    // Rotated (90/270°) controls occupy swapped on-screen cells, so compare
    // against their visual size rather than the raw w/h.
    const occupied = (x, y) =>
      this.layout.buttons.some((b) => {
        const [bw, bh] = onScreenGridSize(b);
        return x < b.x + bw && x + w > b.x && y < b.y + bh && y + h > b.y;
      });
    const rows = this.layout._layout.rows || 53;
    const cols = this.layout.cols || 120;
    // In free mode coordinates are pixels; scan in small steps so the search
    // stays cheap even on a large viewport.
    const step = this.layout.useGrid ? 1 : 4;
    for (let y = 1; y + h <= rows; y += step) {
      for (let x = 1; x + w <= cols; x += step) {
        if (!occupied(x, y)) return { x, y };
      }
    }
    return { x: Math.round(cols * 0.33), y: Math.round(rows * 0.38) };
  }

  _applyAppearanceToLayout() {
    this.layout.setAppearance(this.settings.appearance || JSON.parse(JSON.stringify(DEFAULT_APPEARANCE)));
  }
}

function clampS16(value) {
  return Math.max(-32768, Math.min(32767, Math.round(value)));
}

window.addEventListener("DOMContentLoaded", () => {
  window.gkme = new App();
});
