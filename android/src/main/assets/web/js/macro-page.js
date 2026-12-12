// GKME-Web — macro settings page, detail overlay, save dialog and picker.
//
// Mirrors MainActivityMacros.kt (setupMacrosPage / buildMacroRow / detail page)
// and the macro parts of FloatingEditorPanel.

import { el, button } from "./dom.js";
import { showConfirm, showInput } from "./dialog.js";
import { t } from "./i18n.js";
import { BIT, bitName } from "./controls.js";
import {
  MACRO_EVENT_TYPE, MACRO_MIN_DURATION_MS, macroToJson, trimMacro,
} from "./macro.js";
import { MacroPreview, formatMacroDuration, formatMacroTime } from "./macro-preview.js";

function safeFileName(name) {
  return String(name || "macro").replace(/[\\/:*?"<>|]/g, "_") || "macro";
}

function downloadJson(filename, text) {
  const blob = new Blob([text], { type: "application/json" });
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

// ── Settings page ──

export function buildMacrosPage(app, root) {
  const build = () => {
    root.innerHTML = "";
    root.appendChild(
      el("p", { class: "hint", text: t("macro.hint") })
    );
    root.appendChild(
      el("div", { class: "btnrow" }, [
        button(t("macro.record"), () => app.startMacroRecordingFlow()),
        el("label", { class: "filebtn" }, [
          t("macro.import"),
          el("input", {
            type: "file",
            accept: ".json,application/json",
            onchange: async (e) => {
              const file = e.target.files && e.target.files[0];
              if (!file) return;
              try {
                const text = await file.text();
                const macro = app.macroRepository.importMacro(text);
                app.refreshMacros();
                build();
                app._toast(t("macro.imported", macro.name));
              } catch (err) {
                app._toast(t("macro.importFailed", err && err.message ? err.message : ""));
              }
              e.target.value = "";
            },
          }),
        ]),
      ])
    );

    const list = el("div", { class: "macrolist" });
    const macros = app.macros;
    if (!macros.length) {
      list.appendChild(el("div", { class: "macroempty", text: t("macro.none") }));
    }
    for (const macro of macros) {
      list.appendChild(buildMacroRow(app, macro, build));
    }
    root.appendChild(list);
  };
  build();
}

function buildMacroRow(app, macro, refresh) {
  const row = el("div", { class: "macrocard" }, [
    el("div", { class: "macrocarname", text: macro.name }),
    el("div", { class: "macrocardinfo", text: t("macro.durationEvents", formatMacroDuration(macro.durationMs), macro.events.length) }),
  ]);
  const actions = el("div", { class: "macrocaractions" });
  const action = (label, fn) => {
    const b = el("button", { class: "macroaction", type: "button", text: label });
    b.addEventListener("click", (e) => { e.stopPropagation(); fn(); });
    actions.appendChild(b);
  };
  action(t("macro.preview"), () => openMacroDetail(app, macro, refresh));
  action(t("macro.rename"), async () => {
    const name = await showInput(t("macro.renameTitle"), { prefill: macro.name });
    if (name && name !== macro.name) {
      app.renameMacro(macro.id, name);
      refresh();
    }
  });
  action(t("macro.export"), () => {
    downloadJson(safeFileName(macro.name) + ".json", macroToJson(macro));
    app._toast(t("macro.exported"));
  });
  action(t("macro.delete"), async () => {
    if (!(await showConfirm(t("macro.deleteTitle"), t("macro.deleteConfirm", macro.name), { positiveText: t("macro.delete") }))) return;
    app.deleteMacro(macro.id);
    refresh();
  });
  row.appendChild(actions);
  row.addEventListener("click", () => openMacroDetail(app, macro, refresh));
  return row;
}

// ── Detail overlay (preview / trim) ──

export function openMacroDetail(app, macro, onSaved) {
  let draft = macro ? JSON.parse(JSON.stringify(macro)) : null;
  if (!draft) return null;
  let page = 0;
  let contentEl = null;
  let preview = null;
  let rangeEl = null;

  const overlay = el("div", { class: "macrodetailov" });
  const shell = el("div", { class: "macrodetailshell" });
  const sidebar = el("aside", { class: "macrodetailside" });
  const back = el("button", { class: "sideback macrodetailback", type: "button" });
  back.innerHTML = '<svg class="sideback-icon" viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path fill="#CCCCCC" d="M20,11H7.8l5.6,-5.6L12,4l-8,8 8,8 1.4,-1.4L7.8,13H20v-2z"/></svg>';
  back.appendChild(el("span", { text: t("common.back") }));
  sidebar.appendChild(back);
  sidebar.appendChild(el("div", { class: "sidebar-divider" }));

  const chips = [];
  const chipLabels = [t("macro.pagePreview"), t("macro.pageTrim")];
  chipLabels.forEach((label, index) => {
    const chip = el("button", { class: "navitem", type: "button", text: label });
    chip.addEventListener("click", () => {
      if (page === index) return;
      page = index;
      refresh(true);
    });
    sidebar.appendChild(chip);
    chips.push(chip);
  });

  const main = el("main", { class: "macrodetailmain" });
  const title = el("div", { class: "macrodetailtitle" });
  const divider = el("div", { class: "macrodetaildivider" });
  const scroll = el("div", { class: "macrodetailscroll" });
  const host = el("div", { class: "macrodetailhost" });
  scroll.appendChild(host);
  main.append(title, divider, scroll);
  shell.append(sidebar, main);
  overlay.appendChild(shell);
  document.body.appendChild(overlay);

  const close = () => {
    if (preview) preview.destroy();
    if (draft) {
      app.saveMacro(draft);
      app.refreshMacros();
      if (onSaved) onSaved();
    }
    overlay.classList.remove("show");
    shell.classList.remove("show");
    setTimeout(() => overlay.remove(), 170);
  };
  back.addEventListener("click", close);
  overlay.addEventListener("click", (e) => { if (e.target === overlay) close(); });

  const card = (titleText) => {
    const c = el("div", { class: "macrodetailcard" }, [
      el("div", { class: "macrodetailcardtitle", text: titleText }),
    ]);
    return c;
  };

  const summaryRows = () => {
    const analog = [];
    const digital = new Map();
    const addAnalog = (type, code, label) => {
      const count = draft.events.filter((e) => e.type === type && e.code === code).length;
      if (count) analog.push([label, count]);
    };
    addAnalog(MACRO_EVENT_TYPE.STICK, 0, t("macroLane.leftStickLong"));
    addAnalog(MACRO_EVENT_TYPE.STICK, 1, t("macroLane.rightStickLong"));
    addAnalog(MACRO_EVENT_TYPE.TRIGGER, 0, t("macroLane.leftTriggerLong"));
    addAnalog(MACRO_EVENT_TYPE.TRIGGER, 1, t("macroLane.rightTriggerLong"));
    const mouseToGamepad = { 1: BIT.MOUSE_LMB, 2: BIT.MOUSE_RMB, 4: BIT.MOUSE_MMB, 8: BIT.MOUSE_BACK, 16: BIT.MOUSE_FORWARD };
    for (const event of draft.events) {
      let label = null;
      if (event.type === MACRO_EVENT_TYPE.BUTTON) label = bitName(event.code);
      else if (event.type === MACRO_EVENT_TYPE.KEY) label = bitName(-event.code);
      else if (event.type === MACRO_EVENT_TYPE.MOUSE_BUTTON) label = bitName(mouseToGamepad[event.code] || 0);
      else if (event.type === MACRO_EVENT_TYPE.MOUSE_MOVE) label = t("macro.mouseMoveShort");
      else if (event.type === MACRO_EVENT_TYPE.TOUCHPAD) label = t("control.touchpad");
      if (!label) continue;
      digital.set(label, (digital.get(label) || 0) + 1);
    }
    return { analog, digital: [...digital.entries()] };
  };

  const summaryRow = (label, value) => el("div", { class: "macrosummaryrow" }, [
    el("span", { class: "macrosummarylabel", text: label }),
    el("span", { class: "macrosummaryvalue", text: value }),
  ]);

  const buildPreview = () => {
    const c = card(t("macro.pagePreview"));
    const canvas = el("canvas", { class: "macropreviewcanvas" });
    c.appendChild(canvas);
    c.appendChild(el("div", { class: "macrohint", text: t("macro.legendCurve") }));
    c.appendChild(el("div", { class: "macrohint", text: t("macro.legendPoint") }));
    c.appendChild(el("div", { class: "macrohint", text: t("macro.viewHint") }));
    const summary = card(t("macro.contents"));
    const { analog, digital } = summaryRows();
    if (!analog.length && !digital.length) {
      summary.appendChild(el("div", { class: "macrohint", text: t("macro.noEvents") }));
    } else {
      if (analog.length) {
        summary.appendChild(el("div", { class: "macrohint", text: t("macro.analogChannels") }));
        for (const [label, count] of analog) summary.appendChild(summaryRow(label, t("macro.frames", count)));
      }
      if (digital.length) {
        summary.appendChild(el("div", { class: "macrohint", text: t("macro.digitalChannels") }));
        for (const [label, count] of digital) summary.appendChild(summaryRow(label, t("macro.occurrences", count)));
      }
    }
    const wrap = el("div", {});
    wrap.append(c, summary);
    return { wrap, canvas };
  };

  const buildTrim = () => {
    const c = card(t("macro.pageTrim"));
    c.appendChild(el("div", { class: "macrohint", text: t("macro.trimHint") }));
    const canvas = el("canvas", { class: "macropreviewcanvas macropreviewtrim" });
    c.appendChild(canvas);
    c.appendChild(el("div", { class: "macrohint", text: t("macro.viewHint") }));
    rangeEl = el("div", { class: "macrotrimrange" });
    c.appendChild(rangeEl);
    const actions = el("div", { class: "macrotrimactions" });
    const reset = el("button", { class: "macroaction", type: "button", text: t("macro.trimReset") });
    const apply = el("button", { class: "macroaction primary", type: "button", text: t("macro.trimApply") });
    actions.append(reset, apply);
    c.appendChild(actions);
    c.appendChild(el("div", { class: "macrohint", text: t("macro.trimNote") }));
    return { wrap: c, canvas, apply, reset };
  };

  const updateRange = (start, end) => {
    if (rangeEl) {
      rangeEl.textContent = t("macro.trimRange", formatMacroTime(start), formatMacroTime(end), formatMacroDuration(end - start));
    }
  };

  const refresh = (animate) => {
    title.textContent = t("macro.detailTitle", draft.name, formatMacroDuration(draft.durationMs));
    chips.forEach((chip, i) => {
      chip.classList.toggle("active", i === page);
    });

    const built = page === 0 ? buildPreview() : buildTrim();
    const fresh = built.wrap;

    // Old content slides up and fades out, new content rises from below.
    const old = contentEl;
    contentEl = fresh;
    if (!animate || !old || old.parentElement !== host) {
      host.innerHTML = "";
      host.appendChild(fresh);
    } else {
      old.style.transform = "";
      old.style.opacity = "";
      host.appendChild(fresh);
      old.animate(
        [{ transform: "translateY(0)", opacity: 1 }, { transform: "translateY(-24px)", opacity: 0 }],
        { duration: 150, easing: "cubic-bezier(0.22, 1, 0.36, 1)", fill: "forwards" }
      ).onfinish = () => old.remove();
      fresh.animate(
        [{ transform: "translateY(24px)", opacity: 0 }, { transform: "translateY(0)", opacity: 1 }],
        { duration: 150, easing: "cubic-bezier(0.22, 1, 0.36, 1)" }
      );
    }

    if (preview) { preview.destroy(); preview = null; }
    preview = new MacroPreview(built.canvas);
    preview.bind();
    if (page === 0) {
      preview.setMacro(draft, { trimEnabled: false, animate: false });
      if (animate !== false) requestAnimationFrame(() => preview && preview.playReveal());
    } else {
      preview.setMacro(draft, { trimEnabled: true, animate: false });
      preview.onTrimChanged = (start, end) => updateRange(start, end);
      updateRange(preview.trimStartMs, preview.trimEndMs);
      built.reset.addEventListener("click", () => preview.resetTrim());
      built.apply.addEventListener("click", () => {
        const start = preview.trimStartMs;
        const end = preview.trimEndMs;
        const minDuration = Math.min(MACRO_MIN_DURATION_MS, Math.max(1, draft.durationMs));
        if (end - start < minDuration) {
          app._toast(t("macro.tooShort"));
          return;
        }
        draft = trimMacro(draft, start, end);
        refresh(false);
        app._toast(t("macro.trimApplied", formatMacroDuration(draft.durationMs)));
      });
    }
  };

  // Entrance: background fades in while sidebar + content slide up slightly.
  requestAnimationFrame(() => {
    overlay.classList.add("show");
    shell.classList.add("show");
    refresh(true);
  });
  return { close, overlay };
}

// ── Save dialog (name / re-record / discard) ──

export function showMacroSaveDialog(app, draft, { onSaved } = {}) {
  const overlay = el("div", { class: "dlgov" });
  const box = el("div", { class: "dlgbox macrosavedlg" });
  box.appendChild(el("div", { class: "dlgtitle", text: t("macro.saveTitle") }));
  box.appendChild(el("div", { class: "dlgmsg", text: t("macro.saveHint") }));

  const defaultName = app.macroRepository.uniqueName(t("macro.defaultName", app.macros.length + 1));
  const input = el("input", { class: "dlginput", type: "text" });
  input.value = defaultName;
  box.appendChild(input);

  const row = el("div", { class: "dlgbtnrow macroadlgbtnrow" });
  const mk = (label, fn, primary) => {
    const b = el("button", { class: `dlgbtn${primary ? " primary" : ""}`, type: "button", text: label });
    b.addEventListener("click", fn);
    row.appendChild(b);
    return b;
  };
  const close = () => overlay.remove();
  mk(t("macro.reRecord"), () => {
    close();
    app.startMacroRecordingFlow();
  }, false);
  mk(t("macro.discard"), () => {
    close();
    app.refreshMacroListIfVisible();
  }, false);
  mk(t("macro.save"), () => {
    const name = app.macroRepository.uniqueName(input.value.trim() || defaultName);
    app.saveMacro({ ...draft, name });
    close();
    app.refreshMacroListIfVisible();
    app._toast(t("macro.saved", name));
    if (onSaved) onSaved(name);
  }, true);
  box.appendChild(row);
  overlay.appendChild(box);
  document.body.appendChild(overlay);
  setTimeout(() => { input.focus(); input.select(); }, 0);
  input.addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      e.preventDefault();
      const name = app.macroRepository.uniqueName(input.value.trim() || defaultName);
      app.saveMacro({ ...draft, name });
      close();
      app.refreshMacroListIfVisible();
      app._toast(t("macro.saved", name));
      if (onSaved) onSaved(name);
    }
  });
}

// ── Macro picker (layout editor) ──

export function showMacroPicker(app, currentMacroId, onResult) {
  const overlay = el("div", { class: "modal" });
  const box = el("div", { class: "modalbox macropickerbox" });
  box.appendChild(el("div", { class: "modaltitle", text: t("macro.selectTitle") }));
  const list = el("div", { class: "macropickerlist" });
  const addChoice = (label, id) => {
    const item = el("button", {
      class: "macropickeritem" + (id === currentMacroId ? " on" : ""),
      type: "button",
      text: label,
    });
    item.addEventListener("click", () => {
      onResult(id);
      overlay.remove();
    });
    list.appendChild(item);
  };
  addChoice(t("macro.noneSelected"), null);
  for (const macro of app.macros) {
    addChoice(macro.name + " " + formatMacroDuration(macro.durationMs), macro.id);
  }
  box.appendChild(list);
  const close = el("button", { class: "modalclose", type: "button", text: t("common.cancel") });
  close.addEventListener("click", () => overlay.remove());
  box.appendChild(close);
  overlay.appendChild(box);
  overlay.addEventListener("click", (e) => { if (e.target === overlay) overlay.remove(); });
  document.body.appendChild(overlay);
}
