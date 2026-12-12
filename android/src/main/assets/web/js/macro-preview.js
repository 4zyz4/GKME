// GKME-Web — read-only macro preview with optional trim handles.
//
// Mirrors com.zyz4.gkme.view.MacroPreviewView:
// - analog channels (stick X/Y, trigger force) are drawn as curves, one lane each;
// - digital input gets one row per key: a short horizontal dash marks a press and
//   a dimmer, thinner dash marks a release, so every key has its own Y coordinate;
// - the timeline can be panned with one finger and pinch-zoomed (1x–8x), the wheel
//   zooms while Ctrl/Cmd is held and a double tap resets the view;
// - trim mode adds draggable handles on both ends and dims the excluded range;
// - curves and markers reveal from left to right with the settings animation.

import { MACRO_EVENT_TYPE, normalizeMacro } from "./macro.js";
import { BIT, bitName } from "./controls.js";
import { t } from "./i18n.js";

export function formatMacroTime(ms) {
  const safe = Math.max(0, Math.round(ms) || 0);
  const minutes = Math.floor(safe / 60000);
  const seconds = Math.floor(safe / 1000) % 60;
  const centiseconds = Math.floor((safe % 1000) / 10);
  return String(minutes).padStart(2, "0") + ":" +
    String(seconds).padStart(2, "0") + "." + String(centiseconds).padStart(2, "0");
}

export function formatMacroDuration(ms) {
  return (Math.max(0, ms) / 1000).toFixed(2) + " s";
}

const DIGITAL_TYPES = new Set([
  MACRO_EVENT_TYPE.BUTTON,
  MACRO_EVENT_TYPE.KEY,
  MACRO_EVENT_TYPE.MOUSE_BUTTON,
  MACRO_EVENT_TYPE.MOUSE_MOVE,
  MACRO_EVENT_TYPE.TOUCHPAD,
]);

const MOUSE_TO_GAMEPAD_BIT = {
  1: BIT.MOUSE_LMB,
  2: BIT.MOUSE_RMB,
  4: BIT.MOUSE_MMB,
  8: BIT.MOUSE_BACK,
  16: BIT.MOUSE_FORWARD,
};

const EASE_OUT_QUINT = "cubic-bezier(0.22, 1, 0.36, 1)";
const REVEAL_DURATION = 300;
const TRIM_MIN_RANGE_MS = 80;

// View window / layout constants (CSS pixels).
const MIN_ZOOM = 1;
const MAX_ZOOM = 8;
const PAD_TOP = 12;
const PAD_BOTTOM = 18;
const PAD_RIGHT = 12;
const GUTTER = 62;        // left label column
const ROW_HEIGHT = 15;    // preferred digital row height
const ROW_HEIGHT_MAX = 26;
const LANE_MIN_HEIGHT = 44;
const DIGITAL_GAP = 10;
const MIN_CANVAS_HEIGHT = 190;
const DRAG_THRESHOLD = 4;
const TAP_SLOP = 24;
const DOUBLE_TAP_MS = 320;

export class MacroPreview {
  constructor(canvas) {
    this.canvas = canvas;
    this.ctx = canvas.getContext("2d");
    this.macro = null;
    this.durationMs = 0;
    this.events = [];
    this.lanes = [];
    this.channels = [];
    this.trimEnabled = false;
    this.trimStartMs = 0;
    this.trimEndMs = 0;
    this.onTrimChanged = null;
    this._drag = null; // "start" | "end"
    this._reveal = 1;
    this._revealRaf = 0;
    this._bound = false;
    this._resizeObserver = null;
    // Horizontal view window.
    this._viewStartMs = 0;
    this._viewSpanMs = 0;
    // Gesture state.
    this._pointers = new Map();
    this._gesture = null;
    this._lastTap = null;
  }

  setMacro(macro, { trimEnabled = false, animate = true } = {}) {
    const safe = macro ? normalizeMacro(macro) : null;
    this.macro = safe;
    this.durationMs = safe ? safe.durationMs : 0;
    this.events = safe ? safe.events : [];
    this.trimEnabled = !!trimEnabled;
    this._rebuildLanes();
    this.resetView(false);
    this.resetTrim();
    if (animate) {
      this._startReveal();
    } else {
      this._cancelReveal();
      this._reveal = 1;
      this.render();
    }
  }

  resetTrim() {
    this.trimStartMs = 0;
    this.trimEndMs = this.durationMs;
    this._drag = null;
    this.render();
    if (this.trimEnabled && this.onTrimChanged) this.onTrimChanged(this.trimStartMs, this.trimEndMs);
  }

  /** Returns the timeline to the full-duration window. */
  resetView(repaint = true) {
    this._viewStartMs = 0;
    this._viewSpanMs = this.durationMs;
    this._pointers.clear();
    this._gesture = null;
    this._lastTap = null;
    if (repaint) this.render();
  }

  /** Replays the left-to-right reveal (used when the detail page opens). */
  playReveal() {
    this._startReveal();
  }

  destroy() {
    this._cancelReveal();
    if (this._resizeObserver) this._resizeObserver.disconnect();
    this._resizeObserver = null;
  }

  _startReveal() {
    this._cancelReveal();
    if (this.durationMs <= 0 || !this.events.length) {
      this._reveal = 1;
      this.render();
      return;
    }
    const start = performance.now();
    const tick = (now) => {
      const p = Math.min(1, (now - start) / REVEAL_DURATION);
      // CSS cubic-bezier(0.22, 1, 0.36, 1) approximation (easeOutQuint).
      this._reveal = 1 - Math.pow(1 - p, 5);
      this.render();
      if (p < 1) this._revealRaf = requestAnimationFrame(tick);
      else {
        this._reveal = 1;
        this._revealRaf = 0;
        this.render();
      }
    };
    this._reveal = 0;
    this._revealRaf = requestAnimationFrame(tick);
  }

  _cancelReveal() {
    if (this._revealRaf) cancelAnimationFrame(this._revealRaf);
    this._revealRaf = 0;
  }

  _rebuildLanes() {
    this.lanes = [];
    const has = (type, code) => this.events.some((e) => e.type === type && e.code === code);
    if (has(MACRO_EVENT_TYPE.STICK, 0)) this.lanes.push({ type: MACRO_EVENT_TYPE.STICK, code: 0, trigger: false, label: t("macroLane.leftStick") });
    if (has(MACRO_EVENT_TYPE.STICK, 1)) this.lanes.push({ type: MACRO_EVENT_TYPE.STICK, code: 1, trigger: false, label: t("macroLane.rightStick") });
    if (has(MACRO_EVENT_TYPE.TRIGGER, 0)) this.lanes.push({ type: MACRO_EVENT_TYPE.TRIGGER, code: 0, trigger: true, label: t("macroLane.leftTrigger") });
    if (has(MACRO_EVENT_TYPE.TRIGGER, 1)) this.lanes.push({ type: MACRO_EVENT_TYPE.TRIGGER, code: 1, trigger: true, label: t("macroLane.rightTrigger") });
    this.channels = this._buildChannels();
  }

  /** One row per digital key, in order of first appearance. */
  _buildChannels() {
    const channels = [];
    const byKey = new Map();
    for (const event of this.events) {
      let key = null;
      let label = null;
      if (event.type === MACRO_EVENT_TYPE.BUTTON) {
        key = "B:" + event.code;
        label = bitName(event.code);
      } else if (event.type === MACRO_EVENT_TYPE.KEY) {
        key = "K:" + event.code;
        label = bitName(-event.code);
      } else if (event.type === MACRO_EVENT_TYPE.MOUSE_BUTTON) {
        key = "M:" + event.code;
        label = bitName(MOUSE_TO_GAMEPAD_BIT[event.code] || 0);
      } else if (event.type === MACRO_EVENT_TYPE.MOUSE_MOVE) {
        key = "MM";
        label = t("macro.mouseMoveShort");
      } else if (event.type === MACRO_EVENT_TYPE.TOUCHPAD) {
        key = "TP";
        label = t("global.touchpad");
      }
      if (!key) continue;
      let channel = byKey.get(key);
      if (!channel) {
        channel = { key, type: event.type, code: event.code, label, events: [] };
        byKey.set(key, channel);
        channels.push(channel);
      }
      channel.events.push(event);
    }
    return channels;
  }

  _viewSpan() {
    const dur = this.durationMs;
    if (dur <= 0) return 1;
    const raw = this._viewSpanMs > 0 ? this._viewSpanMs : dur;
    return Math.min(dur, Math.max(dur / MAX_ZOOM, raw));
  }

  _viewStart() {
    const dur = this.durationMs;
    const span = this._viewSpan();
    return Math.min(Math.max(0, this._viewStartMs), Math.max(0, dur - span));
  }

  _applyViewClamp() {
    this._viewSpanMs = this._viewSpan();
    this._viewStartMs = this._viewStart();
  }

  _desiredHeight() {
    const laneH = this.lanes.length * LANE_MIN_HEIGHT;
    const rowsH = this.channels.length * ROW_HEIGHT;
    const gap = this.lanes.length && this.channels.length ? DIGITAL_GAP : 0;
    const height = PAD_TOP + laneH + gap + rowsH + PAD_BOTTOM;
    // Charts without analog curves are compact; curve lanes keep the old height.
    const minHeight = this.lanes.length ? MIN_CANVAS_HEIGHT : 130;
    return Math.max(minHeight, Math.ceil(height));
  }

  _applyHeight() {
    const height = this._desiredHeight();
    const current = parseFloat(this.canvas.style.height) || 0;
    if (Math.abs(current - height) > 0.5) this.canvas.style.height = height + "px";
  }

  _prepare() {
    const cssW = Math.max(1, this.canvas.offsetWidth);
    const cssH = Math.max(1, this.canvas.offsetHeight);
    const dpr = Math.max(1, window.devicePixelRatio || 1);
    if (this.canvas.width !== Math.round(cssW * dpr) || this.canvas.height !== Math.round(cssH * dpr)) {
      this.canvas.width = Math.round(cssW * dpr);
      this.canvas.height = Math.round(cssH * dpr);
    }
    this.ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    return { w: cssW, h: cssH };
  }

  /** Plot geometry for a given canvas size. */
  _layout(w, h) {
    const left = GUTTER;
    const right = Math.max(left + 10, w - PAD_RIGHT);
    const top = PAD_TOP;
    const bottom = h - PAD_BOTTOM;
    const avail = Math.max(0, bottom - top);
    const rows = this.channels.length;
    const hasLanes = this.lanes.length > 0;
    const gap = hasLanes && rows ? DIGITAL_GAP : 0;
    let rowH = 0;
    let rowBlock = 0;
    if (rows) {
      const share = hasLanes ? 0.45 : 1;
      rowH = Math.min(ROW_HEIGHT_MAX, Math.max(ROW_HEIGHT, (avail * share) / rows));
      rowBlock = rowH * rows;
    }
    const analogHeight = Math.max(0, avail - gap - rowBlock);
    const analogBottom = top + analogHeight;
    const digitalTop = hasLanes ? bottom - rowBlock : top + (avail - rowBlock) / 2;
    return { left, right, top, bottom, analogHeight, analogBottom, digitalTop, rowH, rowBlock, hasLanes };
  }

  _plotBounds() {
    const w = this.canvas.offsetWidth || 1;
    const h = this.canvas.offsetHeight || 1;
    const layout = this._layout(w, h);
    return layout;
  }

  render() {
    this._applyHeight();
    const { w, h } = this._prepare();
    const ctx = this.ctx;
    ctx.clearRect(0, 0, w, h);
    this.canvas.classList.toggle("zoomed", this.durationMs > 0 && this._viewSpan() < this.durationMs);
    const L = this._layout(w, h);
    const { left, right, top, bottom } = L;
    if (right <= left || bottom <= top) return;

    if (this.durationMs <= 0 || !this.events.length) {
      ctx.fillStyle = "#888888";
      ctx.font = "9px " + this._font();
      ctx.textAlign = "left";
      ctx.textBaseline = "middle";
      ctx.fillText(t("macro.noEvents"), left, (top + bottom) / 2);
      return;
    }

    // Vertical grid.
    ctx.strokeStyle = "rgba(255,255,255,0.10)";
    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const x = left + (right - left) * i / 4;
      ctx.beginPath();
      ctx.moveTo(x, top);
      ctx.lineTo(x, bottom);
      ctx.stroke();
    }
    // Axes.
    ctx.strokeStyle = "rgba(255,255,255,0.20)";
    ctx.beginPath();
    ctx.moveTo(left, top);
    ctx.lineTo(left, bottom);
    ctx.moveTo(left, bottom);
    ctx.lineTo(right, bottom);
    ctx.stroke();

    const reveal = Math.max(0, Math.min(1, this._reveal));
    ctx.save();
    ctx.beginPath();
    ctx.rect(left, top, (right - left) * reveal, bottom - top);
    ctx.clip();

    this.lanes.forEach((lane, index) => {
      const laneTop = top + (L.analogHeight * index) / this.lanes.length;
      const laneBottom = top + (L.analogHeight * (index + 1)) / this.lanes.length;
      this._drawLane(lane, left, right, laneTop + 2, laneBottom - 2);
    });

    if (this.channels.length) {
      if (L.hasLanes) {
        ctx.strokeStyle = "rgba(255,255,255,0.10)";
        ctx.beginPath();
        ctx.moveTo(left, L.analogBottom + DIGITAL_GAP / 2);
        ctx.lineTo(right, L.analogBottom + DIGITAL_GAP / 2);
        ctx.stroke();
      }
      this._drawChannels(L);
    }

    ctx.restore();

    this._drawGutter(L);

    // Time labels for the visible window.
    ctx.fillStyle = "#888888";
    ctx.font = "9px " + this._font();
    ctx.textBaseline = "alphabetic";
    const start = this._viewStart();
    const span = this._viewSpan();
    const steps = 4;
    for (let i = 0; i <= steps; i++) {
      const time = start + (span * i) / steps;
      const x = left + ((right - left) * i) / steps;
      const text = formatMacroTime(time);
      if (i === 0) ctx.textAlign = "left";
      else if (i === steps) ctx.textAlign = "right";
      else ctx.textAlign = "center";
      ctx.fillText(text, x, bottom + 12);
    }

    if (this.trimEnabled) this._drawTrim(L);
  }

  _font() {
    return '"Segoe UI", Roboto, system-ui, -apple-system, "Microsoft YaHei", sans-serif';
  }

  /** Row labels live in the left gutter, outside the scrollable plot clip. */
  _drawGutter(L) {
    const ctx = this.ctx;
    const maxWidth = GUTTER - 8;
    ctx.fillStyle = "#888888";
    ctx.font = "9px " + this._font();
    ctx.textAlign = "right";
    this.lanes.forEach((lane, index) => {
      const laneTop = L.top + (L.analogHeight * index) / this.lanes.length;
      ctx.textBaseline = "top";
      ctx.fillText(this._fitText(lane.label, maxWidth), L.left - 6, laneTop + 2);
    });
    if (L.rowH) {
      ctx.textBaseline = "middle";
      this.channels.forEach((channel, index) => {
        const centerY = L.digitalTop + L.rowH * (index + 0.5);
        ctx.fillText(this._fitText(channel.label, maxWidth), L.left - 6, centerY);
      });
    }
  }

  _fitText(text, maxWidth) {
    const ctx = this.ctx;
    if (ctx.measureText(text).width <= maxWidth) return text;
    let clipped = text;
    while (clipped.length > 1 && ctx.measureText(clipped + "…").width > maxWidth) {
      clipped = clipped.slice(0, -1);
    }
    return clipped + "…";
  }

  _drawLane(lane, left, right, top, bottom) {
    if (bottom <= top) return;
    const ctx = this.ctx;
    const mid = (top + bottom) / 2;
    ctx.strokeStyle = "rgba(255,255,255,0.10)";
    ctx.beginPath();
    ctx.moveTo(left, mid);
    ctx.lineTo(right, mid);
    ctx.stroke();

    const pathPoints = [];
    const yPoints = [];
    for (const event of this.events) {
      if (event.type !== lane.type || event.code !== lane.code) continue;
      const px = this._timeToX(event.timeMs, left, right);
      const value = lane.trigger ? event.value : event.x;
      pathPoints.push([px, this._valueToY(value, top, bottom, lane.trigger)]);
      if (!lane.trigger) {
        yPoints.push([px, this._valueToY(event.y, top, bottom, false)]);
      }
    }

    ctx.lineJoin = "round";
    ctx.lineCap = "round";
    if (yPoints.length) {
      ctx.strokeStyle = "#888888";
      ctx.lineWidth = 1.4;
      ctx.beginPath();
      yPoints.forEach(([x, y], i) => (i ? ctx.lineTo(x, y) : ctx.moveTo(x, y)));
      ctx.stroke();
      if (yPoints.length === 1) this._dot(yPoints[0][0], yPoints[0][1], 2, true);
    }
    if (pathPoints.length) {
      ctx.strokeStyle = "#FFFFFF";
      ctx.lineWidth = 1.6;
      ctx.beginPath();
      pathPoints.forEach(([x, y], i) => (i ? ctx.lineTo(x, y) : ctx.moveTo(x, y)));
      ctx.stroke();
      if (pathPoints.length === 1) this._dot(pathPoints[0][0], pathPoints[0][1], 2.2, true);
    }
  }

  /** Digital rows: one labelled lane per key, press/release drawn as short dashes. */
  _drawChannels(L) {
    const ctx = this.ctx;
    const { left, right, digitalTop, rowH } = L;
    if (!rowH) return;
    this.channels.forEach((channel, index) => {
      const rowTop = digitalTop + rowH * index;
      const centerY = rowTop + rowH / 2;
      if (index > 0) {
        ctx.strokeStyle = "rgba(255,255,255,0.06)";
        ctx.lineWidth = 1;
        ctx.beginPath();
        ctx.moveTo(left, rowTop);
        ctx.lineTo(right, rowTop);
        ctx.stroke();
      }

      let lastTickX = -Infinity;
      for (const event of channel.events) {
        const x = this._timeToX(event.timeMs, left, right);
        if (x < left - 6 || x > right + 6) continue;
        if (channel.type === MACRO_EVENT_TYPE.MOUSE_MOVE) {
          // Mouse moves are dense: collapse them per pixel into a faint tick.
          if (x - lastTickX < 3) continue;
          lastTickX = x;
          ctx.strokeStyle = "rgba(255,255,255,0.34)";
          ctx.lineWidth = 1;
          ctx.beginPath();
          ctx.moveTo(x - 2, centerY);
          ctx.lineTo(x + 2, centerY);
          ctx.stroke();
        } else if (channel.type === MACRO_EVENT_TYPE.TOUCHPAD) {
          const active = event.touch || event.click || event.contacts.length > 0;
          this._dash(x, centerY, active);
        } else {
          this._dash(x, centerY, event.pressed);
        }
      }
    });
  }

  /** Press = bright thick dash, release = dim thin dash. */
  _dash(x, y, pressed) {
    const ctx = this.ctx;
    ctx.lineCap = "round";
    if (pressed) {
      ctx.strokeStyle = "rgba(255,255,255,0.92)";
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(x - 3.6, y);
      ctx.lineTo(x + 3.6, y);
      ctx.stroke();
    } else {
      ctx.strokeStyle = "rgba(255,255,255,0.38)";
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(x - 2.4, y);
      ctx.lineTo(x + 2.4, y);
      ctx.stroke();
    }
  }

  _dot(x, y, r, filled) {
    const ctx = this.ctx;
    ctx.beginPath();
    ctx.arc(x, y, r, 0, Math.PI * 2);
    if (filled) {
      ctx.fillStyle = "rgba(255,255,255,0.90)";
      ctx.fill();
    } else {
      ctx.strokeStyle = "rgba(255,255,255,0.60)";
      ctx.lineWidth = 1.2;
      ctx.stroke();
    }
  }

  /** Handles clamp to the plot edge when zoomed past them, so they stay grabbable. */
  _trimHandlePositions(L) {
    const rawStart = this._timeToX(this.trimStartMs, L.left, L.right);
    const rawEnd = this._timeToX(this.trimEndMs, L.left, L.right);
    const clamp = (x) => Math.min(L.right, Math.max(L.left, x));
    return {
      rawStart,
      rawEnd,
      startX: clamp(rawStart),
      endX: clamp(rawEnd),
      startOff: rawStart < L.left || rawStart > L.right,
      endOff: rawEnd < L.left || rawEnd > L.right,
    };
  }

  _drawTrim(L) {
    const ctx = this.ctx;
    const { left, right, top, bottom } = L;
    const pos = this._trimHandlePositions(L);
    const startX = pos.startX;
    const endX = pos.endX;
    ctx.fillStyle = "rgba(0,0,0,0.60)";
    if (startX > left) ctx.fillRect(left, top, Math.min(startX, right) - left, bottom - top);
    if (endX < right) ctx.fillRect(Math.max(endX, left), top, right - Math.max(endX, left), bottom - top);

    ctx.strokeStyle = "#FFFFFF";
    ctx.lineWidth = 1.8;
    const tabH = 16;
    const tabHalf = 4;
    const drawHandle = (x, off, offLeft) => {
      if (off) {
        // Chevron hinting that the handle is just outside the visible window.
        const dir = offLeft ? -1 : 1;
        ctx.strokeStyle = "rgba(255,255,255,0.85)";
        ctx.lineWidth = 1.6;
        ctx.beginPath();
        ctx.moveTo(x + dir * 5, top - 1);
        ctx.lineTo(x, top + 5);
        ctx.lineTo(x + dir * 5, top + 11);
        ctx.stroke();
        return;
      }
      ctx.strokeStyle = "#FFFFFF";
      ctx.lineWidth = 1.8;
      ctx.beginPath();
      ctx.moveTo(x, top);
      ctx.lineTo(x, bottom);
      ctx.stroke();
      ctx.fillStyle = "#FFFFFF";
      this._roundRect(x - tabHalf, top - 12, tabHalf * 2, tabH, tabHalf);
    };
    drawHandle(startX, pos.startOff, pos.rawStart < left);
    drawHandle(endX, pos.endOff, pos.rawEnd < left);
  }

  _roundRect(x, y, w, h, r) {
    const ctx = this.ctx;
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.arcTo(x + w, y, x + w, y + h, r);
    ctx.arcTo(x + w, y + h, x, y + h, r);
    ctx.arcTo(x, y + h, x, y, r);
    ctx.arcTo(x, y, x + w, y, r);
    ctx.closePath();
    ctx.fill();
  }

  _timeToX(timeMs, left, right) {
    const span = this._viewSpan();
    const start = this._viewStart();
    const clamped = Math.max(0, Math.min(this.durationMs, timeMs));
    return left + ((right - left) * (clamped - start)) / span;
  }

  _xToTime(x, left, right) {
    if (right <= left) return 0;
    const ratio = Math.max(0, Math.min(1, (x - left) / (right - left)));
    const time = this._viewStart() + ratio * this._viewSpan();
    return Math.round(Math.max(0, Math.min(this.durationMs, time)));
  }

  _valueToY(value, top, bottom, trigger) {
    const ratio = trigger
      ? Math.max(0, Math.min(255, value)) / 255
      : (Math.max(-32768, Math.min(32767, value)) + 32768) / 65535;
    return bottom - (bottom - top) * ratio;
  }

  // ── Zoom / pan ──

  _beginPinch() {
    const points = [...this._pointers.values()].slice(0, 2);
    if (points.length < 2) return null;
    const [a, b] = points;
    const { left, right } = this._plotBounds();
    const midX = (a.x + b.x) / 2;
    const distance = Math.max(1, Math.hypot(a.x - b.x, a.y - b.y));
    const span = this._viewSpan();
    const ratio = Math.max(0, Math.min(1, (midX - left) / Math.max(1, right - left)));
    return {
      mode: "pinch",
      startDistance: distance,
      startSpan: span,
      anchorTime: this._viewStart() + ratio * span,
    };
  }

  _updatePinch() {
    const gesture = this._gesture;
    if (!gesture || gesture.mode !== "pinch") return;
    const points = [...this._pointers.values()].slice(0, 2);
    if (points.length < 2) return;
    const [a, b] = points;
    const { left, right } = this._plotBounds();
    const distance = Math.max(1, Math.hypot(a.x - b.x, a.y - b.y));
    const midX = (a.x + b.x) / 2;
    const ratio = Math.max(0, Math.min(1, (midX - left) / Math.max(1, right - left)));
    const minSpan = this.durationMs / MAX_ZOOM;
    const span = Math.min(this.durationMs, Math.max(minSpan, (gesture.startSpan * gesture.startDistance) / distance));
    this._viewSpanMs = span;
    this._viewStartMs = gesture.anchorTime - ratio * span;
    this._applyViewClamp();
  }

  _zoomAt(ratio, factor) {
    const span = this._viewSpan();
    const minSpan = this.durationMs / MAX_ZOOM;
    const nextSpan = Math.min(this.durationMs, Math.max(minSpan, span / factor));
    const anchorTime = this._viewStart() + ratio * span;
    this._viewSpanMs = nextSpan;
    this._viewStartMs = anchorTime - ratio * nextSpan;
    this._applyViewClamp();
    this.render();
  }

  // ── Trim / pan / zoom pointer interaction ──
  bind() {
    if (this._bound) return;
    this._bound = true;
    const localX = (e) => {
      const rect = this.canvas.getBoundingClientRect();
      return e.clientX - rect.left;
    };
    const localY = (e) => {
      const rect = this.canvas.getBoundingClientRect();
      return e.clientY - rect.top;
    };
    const down = (e) => {
      if (this.durationMs <= 0 || !this.events.length) return;
      this._cancelReveal();
      this._reveal = 1;
      const x = localX(e);
      const y = localY(e);
      this._pointers.set(e.pointerId, { x, y });
      try { this.canvas.setPointerCapture?.(e.pointerId); } catch {}

      if (this._pointers.size >= 2) {
        this._drag = null;
        this._gesture = this._beginPinch();
        this.render();
        if (e.cancelable) e.preventDefault();
        return;
      }

      // Double tap resets the zoom.
      const now = performance.now();
      if (this._lastTap && now - this._lastTap.time < DOUBLE_TAP_MS &&
        Math.abs(x - this._lastTap.x) < TAP_SLOP && Math.abs(y - this._lastTap.y) < TAP_SLOP) {
        this._lastTap = null;
        this.resetView();
        return;
      }

      if (this.trimEnabled) {
        const L = this._plotBounds();
        const { startX, endX, startOff, endOff } = this._trimHandlePositions(L);
        const startDistance = Math.abs(x - startX);
        const endDistance = Math.abs(x - endX);
        const threshold = 22;
        // Off-screen handles can only be grabbed from the top strip, so that
        // panning near the edge does not move the trim by accident.
        const nearTop = y <= L.top + 20;
        const startHit = startDistance <= threshold && (!startOff || nearTop);
        const endHit = endDistance <= threshold && (!endOff || nearTop);
        if (startHit && startDistance <= endDistance) this._drag = "start";
        else if (endHit) this._drag = "end";
        if (this._drag) {
          if (e.cancelable) e.preventDefault();
          this.render();
          return;
        }
      }

      this._gesture = { mode: "pan", startX: x, startY: y, startView: this._viewStart(), axis: null, moved: 0 };
    };
    const move = (e) => {
      const pointer = this._pointers.get(e.pointerId);
      if (!pointer) return;
      const x = localX(e);
      const y = localY(e);
      pointer.x = x;
      pointer.y = y;

      if (this._drag) {
        const { left, right } = this._plotBounds();
        const time = this._xToTime(x, left, right);
        const minRange = Math.min(TRIM_MIN_RANGE_MS, this.durationMs);
        if (this._drag === "start") {
          this.trimStartMs = Math.max(0, Math.min(this.trimEndMs - minRange, time));
        } else {
          this.trimEndMs = Math.max(this.trimStartMs + minRange, Math.min(this.durationMs, time));
        }
        if (e.cancelable) e.preventDefault();
        this.render();
        if (this.onTrimChanged) this.onTrimChanged(this.trimStartMs, this.trimEndMs);
        return;
      }

      const gesture = this._gesture;
      if (!gesture) return;
      if (gesture.mode === "pinch") {
        this._updatePinch();
        if (e.cancelable) e.preventDefault();
        this.render();
        return;
      }
      if (gesture.mode !== "pan") return;
      if (this._pointers.size > 1) return;

      const dx = x - gesture.startX;
      const dy = y - gesture.startY;
      gesture.moved = Math.max(gesture.moved, Math.hypot(dx, dy));
      if (!gesture.axis) {
        if (Math.abs(dx) < DRAG_THRESHOLD && Math.abs(dy) < DRAG_THRESHOLD) return;
        // Vertical movement belongs to the surrounding scroll container.
        gesture.axis = Math.abs(dx) > Math.abs(dy) * 1.15 ? "x" : "y";
        if (gesture.axis === "y") {
          this._gesture = null;
          return;
        }
      }
      if (gesture.axis !== "x") return;
      if (this._viewSpan() >= this.durationMs) {
        if (e.cancelable) e.preventDefault();
        return;
      }
      if (e.cancelable) e.preventDefault();
      const { left, right } = this._plotBounds();
      const msPerPx = this._viewSpan() / Math.max(1, right - left);
      this._viewStartMs = gesture.startView - dx * msPerPx;
      this._applyViewClamp();
      this.render();
    };
    const up = (e) => {
      this._pointers.delete(e.pointerId);
      if (this._drag) {
        this._drag = null;
        this.render();
        return;
      }
      const gesture = this._gesture;
      if (gesture && gesture.mode === "pinch" && this._pointers.size < 2) {
        // Keep panning with the finger that is still down.
        const rest = [...this._pointers.values()][0];
        this._gesture = rest
          ? { mode: "pan", startX: rest.x, startY: rest.y, startView: this._viewStart(), axis: "x", moved: 0 }
          : null;
        this.render();
        return;
      }
      if (gesture && gesture.mode === "pan" && gesture.moved < 8 && this._pointers.size === 0) {
        this._lastTap = { time: performance.now(), x: localX(e), y: localY(e) };
      }
      if (this._pointers.size === 0) this._gesture = null;
      this.render();
    };
    const wheel = (e) => {
      if (!(e.ctrlKey || e.metaKey)) return;
      if (this.durationMs <= 0) return;
      e.preventDefault();
      const { left, right } = this._plotBounds();
      const x = localX(e);
      const ratio = Math.max(0, Math.min(1, (x - left) / Math.max(1, right - left)));
      this._zoomAt(ratio, Math.exp(-e.deltaY * 0.0025));
    };
    this.canvas.addEventListener("pointerdown", down);
    this.canvas.addEventListener("pointermove", move);
    this.canvas.addEventListener("pointerup", up);
    this.canvas.addEventListener("pointercancel", up);
    this.canvas.addEventListener("lostpointercapture", up);
    this.canvas.addEventListener("wheel", wheel, { passive: false });
    if (typeof ResizeObserver !== "undefined") {
      this._resizeObserver = new ResizeObserver(() => this.render());
      this._resizeObserver.observe(this.canvas);
    }
  }
}

export { EASE_OUT_QUINT };
