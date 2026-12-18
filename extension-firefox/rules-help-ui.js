// rules-help-ui.js — under the written-rules editor: reads the line the cursor is on in plain English,
// offers chips for what comes next, and catches misspelt words. Needs rules-describe.js.
(function () {
  "use strict";
  const ta = document.getElementById("rules-text");
  const out = document.getElementById("rules-help-text");
  const chips = document.getElementById("rules-chips");
  if (!ta || !out || !chips || !window.FFSDescribe) return;

  function lineAt() {
    const pos = ta.selectionStart || 0, v = ta.value;
    const start = v.lastIndexOf("\n", pos - 1) + 1;
    let end = v.indexOf("\n", pos); if (end === -1) end = v.length;
    return { start, end, text: v.slice(start, end), before: v.slice(start, pos) };
  }
  function setLine(l, text) {
    ta.value = ta.value.slice(0, l.start) + text + ta.value.slice(l.end);
    const p = l.start + text.length; ta.setSelectionRange(p, p);
    ta.dispatchEvent(new Event("input", { bubbles: true }));
    ta.focus(); update();
  }
  function update() {
    const l = lineAt();
    let delay = 0;
    try { delay = (window.currentSettings && currentSettings.sites && currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0; } catch (e) { /* ignore */ }
    const d = FFSDescribe.describe(l.text, {}, delay);
    out.className = "hint" + (d.kind === "error" ? " err" : "");
    out.textContent = d.text || "Start a rule with a word like block, limit or hide. Pick one below.";
    chips.textContent = "";
    const list = [];
    if (d.fix) list.push({ label: "Fix: " + d.fix.trim(), apply: () => setLine(l, d.fix) });
    FFSDescribe.suggestions(l.before).forEach((s) => {
      list.push({ label: s.label, apply: () => {
        if (s.whole) setLine(l, s.insert);
        else if (s.replaceLast) setLine(l, l.text.replace(/\S+\s*$/, s.insert + " "));
        else setLine(l, l.text.replace(/\s*$/, " ") + s.insert);
      } });
    });
    list.slice(0, 8).forEach((c) => {
      const b = document.createElement("button"); b.type = "button"; b.className = "secondary"; b.textContent = c.label;
      b.addEventListener("mousedown", (e) => e.preventDefault());
      b.addEventListener("click", c.apply);
      chips.appendChild(b);
    });
  }
  ["input", "click", "keyup", "focus"].forEach((ev) => ta.addEventListener(ev, update));
  update();
})();
