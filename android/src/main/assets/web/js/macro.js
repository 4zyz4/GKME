// GKME-Web — global macro library: data model, persistence and capture.
//
// Mirrors com.zyz4.gkme.model.Macro / data.MacroRepository / input.MacroCapture.
// A macro records the final mapped output (gamepad bits, sticks, triggers,
// keyboard scan codes, mouse and touchpad), so replay does not depend on the
// layout or mappings that were active while recording.

import { BIT } from "./controls.js";

export const MACRO_EVENT_TYPE = {
  BUTTON: "BUTTON",
  KEY: "KEY",
  STICK: "STICK",
  TRIGGER: "TRIGGER",
  MOUSE_BUTTON: "MOUSE_BUTTON",
  MOUSE_MOVE: "MOUSE_MOVE",
  TOUCHPAD: "TOUCHPAD",
};

export const MACRO_STICK_LEFT = 0;
export const MACRO_STICK_RIGHT = 1;
export const MACRO_TRIGGER_LEFT = 0;
export const MACRO_TRIGGER_RIGHT = 1;

export const MACRO_MIN_DURATION_MS = 80;
const MACRO_SAMPLE_INTERVAL_MS = 12;
const MACRO_MOUSE_MERGE_WINDOW_MS = 8;

/** Gamepad output bits recorded as BUTTON events (mouse bits are separate). */
export const MACRO_BUTTON_BITS = [
  BIT.A, BIT.B, BIT.X, BIT.Y, BIT.LB, BIT.RB, BIT.LT, BIT.RT,
  BIT.SELECT, BIT.START, BIT.L3, BIT.R3,
  BIT.DPAD_BIT_UP, BIT.DPAD_BIT_DOWN, BIT.DPAD_BIT_LEFT, BIT.DPAD_BIT_RIGHT,
  BIT.HOME, BIT.TOUCHPAD_CLICK, BIT.MIC_MUTE,
];

const MOUSE_BIT_ORDER = [1, 2, 4, 8, 16];
const MOUSE_ALL_MASK = 1 | 2 | 4 | 8 | 16;

export function newMacroId() {
  try {
    if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
      return crypto.randomUUID();
    }
  } catch {}
  return "m-" + Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 10);
}

function cloneEvent(event) {
  return {
    timeMs: Math.max(0, Math.round(Number(event.timeMs) || 0)),
    type: event.type,
    code: Number(event.code) || 0,
    pressed: !!event.pressed,
    x: Number(event.x) || 0,
    y: Number(event.y) || 0,
    value: Number(event.value) || 0,
    dx: Number(event.dx) || 0,
    dy: Number(event.dy) || 0,
    wheel: Number(event.wheel) || 0,
    pan: Number(event.pan) || 0,
    touch: !!event.touch,
    click: !!event.click,
    contacts: Array.isArray(event.contacts)
      ? event.contacts.map((c) => ({ id: Number(c.id) || 0, x: Number(c.x) || 0, y: Number(c.y) || 0 }))
      : [],
    precision: !!event.precision,
    precisionButtons: Number(event.precisionButtons) || 0,
  };
}

/** Clamp the duration, drop invalid time stamps and sort events. */
export function normalizeMacro(macro) {
  const src = macro || {};
  const rawEvents = Array.isArray(src.events) ? src.events : [];
  const maxTime = rawEvents.reduce((m, e) => Math.max(m, Math.round(Number(e.timeMs) || 0)), 0);
  const duration = Math.max(Math.round(Number(src.durationMs) || 0), maxTime, 0);
  const events = rawEvents
    .filter((e) => e && Object.values(MACRO_EVENT_TYPE).includes(e.type) && (Number(e.timeMs) || 0) >= 0)
    .map((e) => {
      const ev = cloneEvent(e);
      ev.timeMs = Math.max(0, Math.min(duration, ev.timeMs));
      return ev;
    })
    .sort((a, b) => a.timeMs - b.timeMs);
  return {
    id: src.id || newMacroId(),
    name: String(src.name || "").trim(),
    durationMs: duration,
    createdAt: Number(src.createdAt) || 0,
    events,
  };
}

export function macroEventCount(macro) {
  return (macro && macro.events ? macro.events.length : 0);
}

/** Trim to [startMs, endMs] and shift times so the result starts at 0. */
export function trimMacro(macro, startMs, endMs) {
  const safe = normalizeMacro(macro);
  const start = Math.max(0, Math.min(safe.durationMs, Math.round(startMs) || 0));
  const end = Math.max(start, Math.min(safe.durationMs, Math.round(endMs) || 0));
  if (start === 0 && end === safe.durationMs) return safe;
  const ordered = safe.events.slice().sort((a, b) => a.timeMs - b.timeMs);

  const analogSeeds = new Map();
  const buttonSeeds = new Map();
  let touchpadSeed = null;
  for (const event of ordered) {
    if (event.timeMs >= start) break;
    switch (event.type) {
      case MACRO_EVENT_TYPE.STICK:
      case MACRO_EVENT_TYPE.TRIGGER:
        analogSeeds.set(event.type + ":" + event.code, event);
        break;
      case MACRO_EVENT_TYPE.BUTTON:
      case MACRO_EVENT_TYPE.KEY:
      case MACRO_EVENT_TYPE.MOUSE_BUTTON:
        buttonSeeds.set(event.type + ":" + event.code, event);
        break;
      case MACRO_EVENT_TYPE.TOUCHPAD:
        touchpadSeed = event;
        break;
      default:
        break;
    }
  }

  const seeds = [];
  for (const event of analogSeeds.values()) seeds.push(cloneEvent({ ...event, timeMs: 0 }));
  for (const event of buttonSeeds.values()) {
    if (event.pressed) seeds.push(cloneEvent({ ...event, timeMs: 0 }));
  }
  if (touchpadSeed && (touchpadSeed.touch || touchpadSeed.click ||
      touchpadSeed.precisionButtons !== 0 || touchpadSeed.contacts.length)) {
    seeds.push(cloneEvent({ ...touchpadSeed, timeMs: 0 }));
  }
  const kept = ordered
    .filter((e) => e.timeMs >= start && e.timeMs <= end)
    .map((e) => cloneEvent({ ...e, timeMs: e.timeMs - start }));
  return normalizeMacro({ ...safe, durationMs: end - start, events: seeds.concat(kept) });
}

export function macroToJsonObject(macro) {
  const m = normalizeMacro(macro);
  return {
    version: 1,
    id: m.id,
    name: m.name,
    durationMs: m.durationMs,
    createdAt: m.createdAt,
    events: m.events.map((e) => {
      const o = { time: e.timeMs, type: e.type };
      switch (e.type) {
        case MACRO_EVENT_TYPE.BUTTON:
        case MACRO_EVENT_TYPE.KEY:
        case MACRO_EVENT_TYPE.MOUSE_BUTTON:
          o.code = e.code;
          o.pressed = e.pressed;
          break;
        case MACRO_EVENT_TYPE.STICK:
          o.code = e.code;
          o.x = e.x;
          o.y = e.y;
          break;
        case MACRO_EVENT_TYPE.TRIGGER:
          o.code = e.code;
          o.value = e.value;
          break;
        case MACRO_EVENT_TYPE.MOUSE_MOVE:
          o.dx = e.dx;
          o.dy = e.dy;
          o.wheel = e.wheel;
          o.pan = e.pan;
          break;
        case MACRO_EVENT_TYPE.TOUCHPAD:
          o.x = e.x;
          o.y = e.y;
          o.touch = e.touch;
          o.click = e.click;
          o.precision = e.precision;
          if (e.precision) o.precisionButtons = e.precisionButtons;
          o.contacts = e.contacts.map((c) => ({ id: c.id, x: c.x, y: c.y }));
          break;
        default:
          break;
      }
      return o;
    }),
  };
}

export function macroToJson(macro) {
  return JSON.stringify(macroToJsonObject(macro), null, 2);
}

/** Parse a single-macro or layout JSON object/string. Returns null when invalid. */
export function macroFromJson(input) {
  let root = input;
  if (typeof input === "string") {
    try { root = JSON.parse(input); } catch { return null; }
  }
  if (!root || typeof root !== "object") return null;
  const events = Array.isArray(root.events) ? root.events : [];
  const parsed = [];
  for (const raw of events) {
    if (!raw || typeof raw !== "object") continue;
    const type = Object.values(MACRO_EVENT_TYPE).includes(raw.type) ? raw.type : null;
    if (!type) continue;
    const contacts = type === MACRO_EVENT_TYPE.TOUCHPAD && Array.isArray(raw.contacts)
      ? raw.contacts.filter((c) => c && typeof c === "object").map((c) => ({
        id: Number(c.id) || 0,
        x: Number(c.x) || 0,
        y: Number(c.y) || 0,
      }))
      : [];
    parsed.push(cloneEvent({
      timeMs: Math.max(0, Number(raw.time) || 0),
      type,
      code: Number(raw.code) || 0,
      pressed: !!raw.pressed,
      x: Number(raw.x) || 0,
      y: Number(raw.y) || 0,
      value: Number(raw.value) || 0,
      dx: Number(raw.dx) || 0,
      dy: Number(raw.dy) || 0,
      wheel: Number(raw.wheel) || 0,
      pan: Number(raw.pan) || 0,
      touch: !!raw.touch,
      click: !!raw.click,
      contacts,
      precision: !!raw.precision,
      precisionButtons: Number(raw.precisionButtons) || 0,
    }));
  }
  return normalizeMacro({
    id: typeof root.id === "string" && root.id.trim() ? root.id : newMacroId(),
    name: typeof root.name === "string" ? root.name : "",
    durationMs: Number(root.durationMs) || 0,
    createdAt: Number(root.createdAt) || 0,
    events: parsed,
  });
}

// ── Persistence ──

const MACROS_KEY = "gkme.macros.v1";

export class MacroRepository {
  list() {
    try {
      const raw = localStorage.getItem(MACROS_KEY);
      const parsed = raw ? JSON.parse(raw) : [];
      if (!Array.isArray(parsed)) return [];
      return parsed
        .map(normalizeMacro)
        .sort((a, b) => a.createdAt - b.createdAt || a.name.toLowerCase().localeCompare(b.name.toLowerCase()));
    } catch {
      return [];
    }
  }

  _write(list) {
    try {
      localStorage.setItem(MACROS_KEY, JSON.stringify(list));
    } catch {}
  }

  load(id) {
    return this.list().find((m) => m.id === id) || null;
  }

  save(macro) {
    const list = this.list();
    const normalized = normalizeMacro(macro);
    if (!normalized.id) normalized.id = newMacroId();
    const index = list.findIndex((m) => m.id === normalized.id);
    if (index >= 0) list[index] = normalized;
    else list.push(normalized);
    this._write(list);
    return normalized;
  }

  delete(id) {
    this._write(this.list().filter((m) => m.id !== id));
  }

  rename(id, name) {
    const list = this.list();
    const index = list.findIndex((m) => m.id === id);
    if (index < 0) return null;
    const trimmed = String(name || "").trim() || list[index].name;
    list[index] = normalizeMacro({ ...list[index], name: trimmed });
    this._write(list);
    return list[index];
  }

  uniqueName(baseName) {
    const existing = new Set(this.list().map((m) => m.name));
    const base = String(baseName || "").trim() || "Macro";
    if (!existing.has(base)) return base;
    let index = 2;
    while (existing.has(base + " (" + index + ")")) index++;
    return base + " (" + index + ")";
  }

  /** Import a single-macro JSON: always allocate a new id and a unique name. */
  importMacro(json) {
    const parsed = macroFromJson(json);
    if (!parsed) throw new Error("invalid macro");
    const name = this.uniqueName(parsed.name || "Macro");
    return this.save({ ...parsed, id: newMacroId(), name });
  }

  /** Import a batch of macros embedded in a layout export. Macros whose id
   *  already exists are reused; the rest get a new id and a unique name. */
  importMacros(macros) {
    const out = [];
    for (const raw of macros || []) {
      const parsed = normalizeMacro(raw);
      const existing = this.load(parsed.id);
      if (existing) {
        out.push({ oldId: parsed.id, macro: existing });
        continue;
      }
      const name = this.uniqueName(parsed.name || "Macro");
      const saved = this.save({ ...parsed, id: newMacroId(), name });
      out.push({ oldId: parsed.id, macro: saved });
    }
    return out;
  }
}

// ── Capture ──

function keyboardCodes(sample) {
  const set = new Set(sample.keys || []);
  const modifiers = sample.modifiers >>> 0;
  for (let i = 0; i < 8; i++) {
    if (modifiers & (1 << i)) set.add(0xE0 + i);
  }
  return set;
}

function dpadBits(hat) {
  let bits = 0;
  if (hat & 1) bits |= BIT.DPAD_BIT_UP;
  if (hat & 2) bits |= BIT.DPAD_BIT_DOWN;
  if (hat & 4) bits |= BIT.DPAD_BIT_LEFT;
  if (hat & 8) bits |= BIT.DPAD_BIT_RIGHT;
  return bits >>> 0;
}

function sampleButtons(sample) {
  return ((sample.buttons >>> 0) | dpadBits(sample.dpad)) >>> 0;
}

function touchesEqual(a, b) {
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    for (let i = 0; i < a.length; i++) {
      if (!a[i] && !b[i]) continue;
      if (!a[i] || !b[i]) return false;
      if (a[i].id !== b[i].id || a[i].x !== b[i].x || a[i].y !== b[i].y || !!a[i].active !== !!b[i].active) return false;
    }
    return true;
  }
  return a == null && b == null;
}

function precisionEqual(a, b) {
  if (!a || !b) return (!a && !b);
  if ((a.buttons >>> 0) !== (b.buttons >>> 0)) return false;
  const ac = a.contacts || [];
  const bc = b.contacts || [];
  if (ac.length !== bc.length) return false;
  for (let i = 0; i < ac.length; i++) {
    if (ac[i].id !== bc[i].id || ac[i].x !== bc[i].x || ac[i].y !== bc[i].y) return false;
  }
  return true;
}

function touchpadEqual(a, b) {
  return touchesEqual(a.touches, b.touches) && precisionEqual(a.precisionTouchpad, b.precisionTouchpad);
}

/**
 * Samples the final output of the app at a fixed cadence and turns state
 * changes into discrete macro events. `sampleProvider()` must return:
 * { buttons, dpad, leftStickX/Y, rightStickX/Y, leftTrigger, rightTrigger,
 *   keys:Set<number>, modifiers, mouseButtons, touches, precisionTouchpad }
 */
export class MacroCapture {
  constructor(sampleProvider) {
    this._provider = sampleProvider;
    this._active = false;
    this._start = 0;
    this._lastSample = null;
    this._events = [];
    this._lastReportedMouseButtons = 0;
  }

  isActive() {
    return this._active;
  }

  start() {
    this._events = [];
    this._active = true;
    this._start = performance.now();
    this._lastSample = this._provider();
    this._lastReportedMouseButtons = 0;
  }

  cancel() {
    this._active = false;
    this._lastSample = null;
    this._events = [];
  }

  tick() {
    if (!this._active) return;
    const now = this._elapsed();
    const sample = this._provider();
    this._diff(this._lastSample, sample, now);
    this._lastSample = sample;
  }

  /** Called with the mouse deltas about to be sent, merged within 8ms. */
  onMouseReport(dx, dy, wheel, pan) {
    if (!this._active) return;
    if (!dx && !dy && !wheel && !pan) return;
    this._addMouseMove(this._elapsed(), dx | 0, dy | 0, wheel | 0, pan | 0);
  }

  stop() {
    if (!this._active) return null;
    const now = this._elapsed();
    const sample = this._provider();
    this._diff(this._lastSample, sample, now);
    this._lastSample = null;
    this._active = false;
    if (!this._events.length) return null;
    const maxEvent = this._events.reduce((m, e) => Math.max(m, e.timeMs), 0);
    const duration = Math.max(now, maxEvent);
    const events = this._events.slice();
    this._events = [];
    return normalizeMacro({ name: "", durationMs: duration, events, createdAt: Date.now() });
  }

  _elapsed() {
    return Math.max(0, Math.min(0x7fffffff, Math.round(performance.now() - this._start)));
  }

  _diff(previous, current, time) {
    if (!previous) return;

    const prevButtons = sampleButtons(previous);
    const curButtons = sampleButtons(current);
    const changed = (prevButtons ^ curButtons) >>> 0;
    if (changed) {
      for (const bit of MACRO_BUTTON_BITS) {
        if (!(changed & bit)) continue;
        this._add({
          timeMs: time,
          type: MACRO_EVENT_TYPE.BUTTON,
          code: bit,
          pressed: (curButtons & bit) !== 0,
        });
      }
    }

    // Sticks / triggers keep sampling every tick while off-centre so slowing
    // or resting a finger never reduces the sample rate.
    if (current.leftStickX !== 0 || current.leftStickY !== 0 ||
        current.leftStickX !== previous.leftStickX || current.leftStickY !== previous.leftStickY) {
      this._add({ timeMs: time, type: MACRO_EVENT_TYPE.STICK, code: MACRO_STICK_LEFT, x: current.leftStickX, y: current.leftStickY });
    }
    if (current.rightStickX !== 0 || current.rightStickY !== 0 ||
        current.rightStickX !== previous.rightStickX || current.rightStickY !== previous.rightStickY) {
      this._add({ timeMs: time, type: MACRO_EVENT_TYPE.STICK, code: MACRO_STICK_RIGHT, x: current.rightStickX, y: current.rightStickY });
    }
    const lt = Math.max(0, Math.min(255, current.leftTrigger | 0));
    const rt = Math.max(0, Math.min(255, current.rightTrigger | 0));
    if (lt > 0 || lt !== previous.leftTrigger) {
      this._add({ timeMs: time, type: MACRO_EVENT_TYPE.TRIGGER, code: MACRO_TRIGGER_LEFT, value: lt });
    }
    if (rt > 0 || rt !== previous.rightTrigger) {
      this._add({ timeMs: time, type: MACRO_EVENT_TYPE.TRIGGER, code: MACRO_TRIGGER_RIGHT, value: rt });
    }

    const prevKeys = keyboardCodes(previous);
    const curKeys = keyboardCodes(current);
    for (const code of prevKeys) {
      if (!curKeys.has(code)) this._add({ timeMs: time, type: MACRO_EVENT_TYPE.KEY, code, pressed: false });
    }
    for (const code of curKeys) {
      if (!prevKeys.has(code)) this._add({ timeMs: time, type: MACRO_EVENT_TYPE.KEY, code, pressed: true });
    }

    const prevMouse = (previous.mouseButtons | 0) & MOUSE_ALL_MASK;
    const curMouse = (current.mouseButtons | 0) & MOUSE_ALL_MASK;
    if (prevMouse !== curMouse) {
      for (const mask of MOUSE_BIT_ORDER) {
        if (!((prevMouse ^ curMouse) & mask)) continue;
        this._add({ timeMs: time, type: MACRO_EVENT_TYPE.MOUSE_BUTTON, code: mask, pressed: (curMouse & mask) !== 0 });
      }
    }

    if (!touchpadEqual(previous, current)) {
      const precision = current.precisionTouchpad;
      const contacts = precision
        ? (precision.contacts || []).map((c) => ({ id: c.id, x: c.x, y: c.y }))
        : (current.touches || []).filter((t) => t && t.active).map((t) => ({ id: t.id, x: t.x, y: t.y }));
      this._add({
        timeMs: time,
        type: MACRO_EVENT_TYPE.TOUCHPAD,
        x: 0,
        y: 0,
        touch: contacts.length > 0,
        click: false,
        precision: !!precision,
        precisionButtons: precision ? (precision.buttons >>> 0) : 0,
        contacts,
      });
    }
  }

  _addMouseMove(time, dx, dy, wheel, pan) {
    const last = this._events[this._events.length - 1];
    if (last && last.type === MACRO_EVENT_TYPE.MOUSE_MOVE &&
        time - last.timeMs <= MACRO_MOUSE_MERGE_WINDOW_MS) {
      last.dx = Math.max(-32768, Math.min(32767, last.dx + dx));
      last.dy = Math.max(-32768, Math.min(32767, last.dy + dy));
      last.wheel = Math.max(-32768, Math.min(32767, last.wheel + wheel));
      last.pan = Math.max(-32768, Math.min(32767, last.pan + pan));
      return;
    }
    this._add({ timeMs: time, type: MACRO_EVENT_TYPE.MOUSE_MOVE, dx, dy, wheel, pan });
  }

  _add(event) {
    this._events.push(cloneEvent(event));
  }
}

export { MACRO_SAMPLE_INTERVAL_MS };
