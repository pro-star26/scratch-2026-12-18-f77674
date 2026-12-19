// delay-ui.js — the default delay, shown at the top of Rules and Protection. It only fills in the same box and presses
// the same Save button as before, so raising applies at once and lowering waits exactly as it always has.
(function () {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  const PRESETS = [0, 600, 3600, 21600, 86400, 604800].map((s) => [s, s ? FFSFormat.dur(s) : "None"]);
  const UNITS = [[60, "minutes"], [3600, "hours"], [86400, "days"]];
  const cards = [];
  function words(s) {
    s = Number(s) || 0;
    if (!s) return "No delay";
    return FFSFormat.dur(s);
  }
  const current = () => { const i = $("rules-delay"); return i && i.dataset.saved !== undefined ? Number(i.dataset.saved) : Number(i && i.value) || 0; };
  async function stored() {
    try { const o = await chrome.storage.sync.get("sites"); const r = o.sites && o.sites.rules; return r ? Number(r.delaySeconds) || 0 : current(); } catch (e) { return current(); }
  }

  window.ffsDelayCard = function (more) {
    const card = el("div", "ffs-card ffs-delay");
    const head = el("div", "ffs-delay-head");
    const left = el("div"); left.appendChild(el("div", "ffs-delay-k", "Loosening waits"));
    const value = el("div", "ffs-delay-v", "…"); left.appendChild(value); head.appendChild(left);
    const change = el("button", "secondary", "Change"); change.type = "button"; change.setAttribute("aria-expanded", "false"); head.appendChild(change);
    card.appendChild(head);
    const pending = el("button", "ffs-delay-pending", ""); pending.type = "button"; pending.hidden = true; pending.addEventListener("click", more); card.appendChild(pending);
    const panel = el("div", "ffs-delay-panel"); panel.hidden = true; card.appendChild(panel);
    const chips = el("div", "ffs-delay-chips"); panel.appendChild(chips);
    const custom = el("div", "ffs-delay-custom");
    const num = el("input"); num.type = "number"; num.min = "1"; num.placeholder = "Other"; num.setAttribute("aria-label", "Another length of time");
    custom.appendChild(num);
    const units = el("div", "ffs-seg"); let unit = 3600;
    UNITS.forEach(([v, t]) => { const b = el("button", v === unit ? "on" : "", t); b.type = "button"; b.addEventListener("click", () => { unit = v; [].forEach.call(units.children, (c) => c.classList.toggle("on", c === b)); if (num.value) pick(Number(num.value) * unit); }); units.appendChild(b); });
    custom.appendChild(units); panel.appendChild(custom);
    const note = el("p", "ffs-delay-note", "Used by every rule without its own delay. Raising it applies at once. Lowering it waits.");
    panel.appendChild(note);
    const apply = el("button", "ffs-primary", "Apply"); apply.type = "button"; apply.disabled = true; panel.appendChild(apply);
    let chosen = null, now = 0;
    function pick(seconds) {
      chosen = seconds;
      [].forEach.call(chips.children, (c) => c.classList.toggle("on", Number(c.dataset.v) === seconds));
      apply.disabled = seconds === now;
      // say what it costs before it happens: a long delay is slow to undo
      note.textContent = seconds > now ? "Sets the wait to " + words(seconds).toLowerCase() + " at once. Lowering it again will take " + words(seconds).toLowerCase() + "."
        : seconds < now ? "Lowering it takes " + words(now).toLowerCase() + " before it applies." : "That is the delay you have now.";
      apply.textContent = seconds === now ? "Apply" : "Set to " + words(seconds).toLowerCase();
    }
    PRESETS.forEach(([v, t]) => { const b = el("button", "", t); b.type = "button"; b.dataset.v = v; b.addEventListener("click", () => { num.value = ""; pick(v); }); chips.appendChild(b); });
    num.addEventListener("input", () => { const n = Math.round(Number(num.value)); if (n > 0) pick(n * unit); });
    change.addEventListener("click", () => { panel.hidden = !panel.hidden; change.textContent = panel.hidden ? "Change" : "Close"; change.setAttribute("aria-expanded", String(!panel.hidden)); });
    apply.addEventListener("click", () => {
      const input = $("rules-delay"), save = $("rules-save-delay");
      if (chosen === null || !input || !save) return;
      input.value = String(chosen); save.click();
      panel.hidden = true; change.textContent = "Change"; apply.disabled = true;
      setTimeout(refresh, 500);
    });
    cards.push({ card, value, pending, chips, set: (v) => { now = v; [].forEach.call(chips.children, (c) => c.classList.toggle("on", Number(c.dataset.v) === v)); } });
    setTimeout(refresh, 300);
    return card;
  };
  async function refresh() {
    const v = await stored();
    const p = $("rules-delay-pending"), waiting = p && p.textContent.trim();
    cards.forEach((c) => {
      if (c.value.textContent !== words(v)) { c.value.textContent = words(v); c.set(v); }
      c.pending.hidden = !waiting; if (waiting) c.pending.textContent = "A change to this is waiting. See it ›";
    });
  }
  setInterval(refresh, 3000);
})();
