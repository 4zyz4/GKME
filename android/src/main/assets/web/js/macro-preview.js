// GKME-Web — read-only macro preview with optional trim handles.
//
// Mirrors com.zyz4.gkme.view.MacroPreviewView:
// - analog channels (stick X/Y, trigger force) are drawn as curves, one lane each;
// - digital input is drawn as markers on a timeline (filled = press, hollow =
//   release; mouse moves are short ticks);
// - trim mode adds draggable handles on both ends and dims the excluded range;
// - curves and markers reveal from left to right with the settings animation.

import { MACRO_EVENT_TYPE, normalizeMacro } from "./macro.js";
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

const EASE_OUT_QUINT = "cubic-bezier(0.22, 1, 0.36, 1)";
const REVEAL_DURATION = 300;
const TRIM_MIN_RANGE_MS = 80;

export class MacroPreview {
  constructor(canvas) {
    this.canvas = canvas;
    this.ctx = canvas.getContext("2d");
    this.macro = null;
    this.durationMs = 0;
    this.events = [];
    this.lanes = [];
    this.trimEnabled = false;
    this.trimStartMs = 0;
    this.trimEndMs = 0;
    this.onTrimChanged = null;
    this._drag = null; // "start" | "end"
    this._reveal = 1;
    this._revealRaf = 0;
    this._bound = false;
    this._resizeObserver = null;
  }

  setMacro(macro, { trimEnabled = false, animate = true } = {}) {
    const safe = macro ? normalizeMacro(macro) : null;
    this.macro = safe;
    this.durationMs = safe ? safe.durationMs : 0;
    this.events = safe ? safe.events : [];
    this.trimEnabled = !!trimEnabled;
    this._rebuildLanes();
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

  render() {
    const { w, h } = this._prepare();
    const ctx = this.ctx;
    ctx.clearRect(0, 0, w, h);
    const padH = 14;
    const padTop = 12;
    const padBottom = 18;
    const left = padH;
    const right = w - padH;
    const top = padTop;
    const bottom = h - padBottom;
    if (right <= left || bottom <= top) return;

    const digitalVisible = this.events.some((e) => DIGITAL_TYPES.has(e.type));
    const digitalH = digitalVisible ? 34 : 0;
    const analogBottom = bottom - digitalH - (digitalVisible ? 6 : 0);
    const analogHeight = Math.max(0, analogBottom - top);

    if (this.durationMs <= 0 || !this.events.length) {
      ctx.fillStyle = "#888888";
      ctx.font = "9px " + this._font();
      ctx.textAlign = "left";
      ctx.textBaseline = "middle";
      ctx.fillText(t("macro.noEvents"), left, (top + bottom) / 2);
      return;
    }

    // Vertical grid + axes.
    ctx.strokeStyle = "rgba(255,255,255,0.10)";
    ctx.lineWidth = 1;
    for (let i = 0; i <= 4; i++) {
      const x = left + (right - left) * i / 4;
      ctx.beginPath();
      ctx.moveTo(x, top);
      ctx.lineTo(x, bottom);
      ctx.stroke();
    }
    ctx.strokeStyle = "rgba(255,255,255,0.20)";
    ctx.beginPath();
    ctx.moveTo(left, top);
    ctx.lineTo(left, bottom);
    ctx.moveTo(left, bottom);
    ctx.lineTo(right, bottom);
    ctx.stroke();

    const reveal = Math.max(0, Math.min(1, this._reveal));
    const clipped = reveal < 1;
    if (clipped) {
      ctx.save();
      ctx.beginPath();
      ctx.rect(left, top, (right - left) * reveal, bottom - top);
      ctx.clip();
    }

    this.lanes.forEach((lane, index) => {
      const laneTop = top + (analogHeight * index) / this.lanes.length;
      const laneBottom = top + (analogHeight * (index + 1)) / this.lanes.length;
      this._drawLane(lane, left, right, laneTop + 2, laneBottom - 2);
    });

    if (digitalVisible) {
      const digitalTop = bottom - digitalH;
      ctx.strokeStyle = "rgba(255,255,255,0.10)";
      ctx.beginPath();
      ctx.moveTo(left, digitalTop);
      ctx.lineTo(right, digitalTop);
      ctx.stroke();
      this._drawDigital(left, right, digitalTop, bottom);
    }

    if (clipped) ctx.restore();

    ctx.fillStyle = "#888888";
    ctx.font = "9px " + this._font();
    ctx.textAlign = "left";
    ctx.textBaseline = "alphabetic";
    ctx.fillText(formatMacroTime(0), left, bottom + 12);
    const endText = formatMacroTime(this.durationMs);
    ctx.textAlign = "right";
    ctx.fillText(endText, right, bottom + 12);

    if (this.trimEnabled) this._drawTrim(left, right, top, bottom);
  }

  _font() {
    return '"Segoe UI", Roboto, system-ui, -apple-system, "Microsoft YaHei", sans-serif';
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

    ctx.fillStyle = "#888888";
    ctx.font = "9px " + this._font();
    ctx.textAlign = "left";
    ctx.textBaseline = "top";
    ctx.fillText(lane.label, left + 2, top + 1);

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

  _drawDigital(left, right, top, bottom) {
    const ctx = this.ctx;
    const centerY = (top + bottom) / 2;
    const radius = 2.6;
    let lastMoveX = -Infinity;
    for (const event of this.events) {
      if (!DIGITAL_TYPES.has(event.type)) continue;
      const x = this._timeToX(event.timeMs, left, right);
      if (event.type === MACRO_EVENT_TYPE.MOUSE_MOVE) {
        if (x - lastMoveX < 2.5) continue;
        lastMoveX = x;
        ctx.strokeStyle = "rgba(255,255,255,0.60)";
        ctx.lineWidth = 1.2;
        ctx.beginPath();
        ctx.moveTo(x, centerY - 4);
        ctx.lineTo(x, centerY + 4);
        ctx.stroke();
      } else if (event.type === MACRO_EVENT_TYPE.TOUCHPAD) {
        const active = event.touch || event.click || event.contacts.length > 0;
        this._triangle(x, centerY, radius, active);
      } else if (event.type === MACRO_EVENT_TYPE.KEY) {
        ctx.fillStyle = event.pressed ? "rgba(255,255,255,0.90)" : "rgba(255,255,255,0.35)";
        ctx.strokeStyle = "rgba(255,255,255,0.60)";
        ctx.lineWidth = 1.2;
        if (event.pressed) ctx.fillRect(x - radius, centerY - radius, radius * 2, radius * 2);
        else ctx.strokeRect(x - radius, centerY - radius, radius * 2, radius * 2);
      } else if (event.type === MACRO_EVENT_TYPE.MOUSE_BUTTON) {
        this._diamond(x, centerY, radius, event.pressed);
      } else {
        this._dot(x, centerY, radius, event.pressed);
      }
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

  _triangle(x, y, r, filled) {
    const ctx = this.ctx;
    ctx.beginPath();
    ctx.moveTo(x, y - r);
    ctx.lineTo(x + r, y + r);
    ctx.lineTo(x - r, y + r);
    ctx.closePath();
    if (filled) {
      ctx.fillStyle = "rgba(255,255,255,0.90)";
      ctx.fill();
    } else {
      ctx.strokeStyle = "rgba(255,255,255,0.60)";
      ctx.lineWidth = 1.2;
      ctx.stroke();
    }
  }

  _diamond(x, y, r, filled) {
    const ctx = this.ctx;
    ctx.beginPath();
    ctx.moveTo(x, y - r);
    ctx.lineTo(x + r, y);
    ctx.lineTo(x, y + r);
    ctx.lineTo(x - r, y);
    ctx.closePath();
    if (filled) {
      ctx.fillStyle = "rgba(255,255,255,0.90)";
      ctx.fill();
    } else {
      ctx.strokeStyle = "rgba(255,255,255,0.60)";
      ctx.lineWidth = 1.2;
      ctx.stroke();
    }
  }

  _drawTrim(left, right, top, bottom) {
    const ctx = this.ctx;
    const startX = this._timeToX(this.trimStartMs, left, right);
    const endX = this._timeToX(this.trimEndMs, left, right);
    ctx.fillStyle = "rgba(0,0,0,0.60)";
    if (startX > left) ctx.fillRect(left, top, startX - left, bottom - top);
    if (endX < right) ctx.fillRect(endX, top, right - endX, bottom - top);

    ctx.strokeStyle = "#FFFFFF";
    ctx.lineWidth = 1.8;
    ctx.beginPath();
    ctx.moveTo(startX, top);
    ctx.lineTo(startX, bottom);
    ctx.moveTo(endX, top);
    ctx.lineTo(endX, bottom);
    ctx.stroke();

    ctx.fillStyle = "#FFFFFF";
    const tabH = 16;
    const tabHalf = 4;
    this._roundRect(startX - tabHalf, top - 12, tabHalf * 2, tabH, tabHalf);
    this._roundRect(endX - tabHalf, top - 12, tabHalf * 2, tabH, tabHalf);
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
    if (this.durationMs <= 0) return left;
    const t = Math.max(0, Math.min(this.durationMs, timeMs));
    return left + ((right - left) * t) / this.durationMs;
  }

  _xToTime(x, left, right) {
    if (right <= left) return 0;
    const ratio = Math.max(0, Math.min(1, (x - left) / (right - left)));
    return Math.round(ratio * this.durationMs);
  }

  _valueToY(value, top, bottom, trigger) {
    const ratio = trigger
      ? Math.max(0, Math.min(255, value)) / 255
      : (Math.max(-32768, Math.min(32767, value)) + 32768) / 65535;
    return bottom - (bottom - top) * ratio;
  }

  // ── Trim pointer interaction ──
  bind() {
    if (this._bound) return;
    this._bound = true;
    const localX = (e) => {
      const rect = this.canvas.getBoundingClientRect();
      return e.clientX - rect.left;
    };
    const down = (e) => {
      if (!this.trimEnabled || this.durationMs <= 0) return;
      this._cancelReveal();
      this._reveal = 1;
      const left = 14;
      const right = Math.max(15, this.canvas.offsetWidth - 14);
      const x = localX(e);
      const startX = this._timeToX(this.trimStartMs, left, right);
      const endX = this._timeToX(this.trimEndMs, left, right);
      const startDistance = Math.abs(x - startX);
      const endDistance = Math.abs(x - endX);
      const threshold = 22;
      if (startDistance <= threshold && startDistance <= endDistance) this._drag = "start";
      else if (endDistance <= threshold) this._drag = "end";
      else return;
      e.preventDefault();
      this.canvas.setPointerCapture?.(e.pointerId);
      this.render();
    };
    const move = (e) => {
      if (!this._drag) return;
      const left = 14;
      const right = Math.max(15, this.canvas.offsetWidth - 14);
      const time = this._xToTime(localX(e), left, right);
      const minRange = Math.min(TRIM_MIN_RANGE_MS, this.durationMs);
      if (this._drag === "start") {
        this.trimStartMs = Math.max(0, Math.min(this.trimEndMs - minRange, time));
      } else {
        this.trimEndMs = Math.max(this.trimStartMs + minRange, Math.min(this.durationMs, time));
      }
      this.render();
      if (this.onTrimChanged) this.onTrimChanged(this.trimStartMs, this.trimEndMs);
    };
    const up = () => {
      if (!this._drag) return;
      this._drag = null;
    };
    this.canvas.addEventListener("pointerdown", down);
    this.canvas.addEventListener("pointermove", move);
    this.canvas.addEventListener("pointerup", up);
    this.canvas.addEventListener("pointercancel", up);
    if (typeof ResizeObserver !== "undefined") {
      this._resizeObserver = new ResizeObserver(() => this.render());
      this._resizeObserver.observe(this.canvas);
    }
  }
}

export { EASE_OUT_QUINT };
