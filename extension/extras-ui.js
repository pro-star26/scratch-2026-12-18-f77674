// extras-ui.js (2.62) — things that make the settings tell you what is going on:
//   The first-run card, keyboard shortcuts and the "revert" bar.
// Read-only: nothing here changes a rule. Needs layout-ui.js, rules-text.js, rules-ui.js.
(function () {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  const sec = (id) => document.querySelector('.ffs-sec[data-sec="' + id + '"]');

  // An empty state (SUITE-SPEC.md §8): one sentence and one button that opens the matching editor. No suggestions.
  window.ffsEmptyCard = function (text, action) {
    const d = el("div", "ffs-empty"); d.appendChild(el("div", "", text));
    const a = Array.isArray(action) && Array.isArray(action[0]) ? action[0] : action;
    if (a && a[0]) { const r = el("div", "ffs-empty-row"); const b = el("button", "ffs-primary", a[0]); b.type = "button"; b.addEventListener("click", a[1]); r.appendChild(b); d.appendChild(r); }
    return d;
  };
  // "add a rule" buttons elsewhere lead to the written rules
  window.ffsStartSimple = function () {
    if (window.ffsGoto) ffsGoto("rules-text");
    const t = $("rules-text"); if (t) t.focus();
  };

  // ---------- no rules yet: one sentence and one button at the top of Rules (SUITE-SPEC.md §8)
  async function firstRun() {
    let lines = [];
    try { lines = typeof activeRuleLines === "function" ? activeRuleLines() : []; } catch (e) { /* ignore */ }
    const fresh = !lines.some((l) => String(l).trim() && String(l).trim()[0] !== "#");
    const home = sec("rules");
    let card = $("first-run");
    if (!fresh) { if (card) card.hidden = true; return; }
    if (!home) return;
    if (!card) {
      card = window.ffsEmptyCard("No rules yet.", ["Add rule", () => window.ffsStartSimple()]); card.id = "first-run";
      const head = home.querySelector(".ffs-sec-head"); home.insertBefore(card, head ? head.nextSibling : home.firstChild);
    }
    card.hidden = false;
  }

  // ---------- keyboard: "/" search, 1-9 sections, "?" help
  function typing(t) { return t && (/^(input|textarea|select)$/i.test(t.tagName) || t.isContentEditable); }
  document.addEventListener("keydown", (e) => {
    if (e.ctrlKey || e.metaKey || e.altKey || typing(e.target)) return;
    if (e.key === "/") {
      e.preventDefault();
      const ss = $("ffs-search"); if (ss) { if (window.ffsGoto) ffsGoto("settings"); ss.focus(); ss.select(); return; }
      const rs = $("rules-search");
      if (rs && rs.offsetParent !== null) { rs.focus(); return; }
      if (window.ffsGoto) ffsGoto("settings-box-help");
      const hs = $("help-search"); if (hs) hs.focus();
    } else if (e.key === "?") {
      if (window.ffsGoto) ffsGoto("settings-box-help");
    } else if (/^[1-9]$/.test(e.key)) {
      const btns = [].slice.call(document.querySelectorAll("#ffs-nav .ffs-nav-btn"));
      const b = btns[Number(e.key) - 1]; if (b) b.click();
    }
  });

  // ---------- the old revert bar: now the status bar's Undo after a save (rules-ui.js)
  function revertBar() { const bar = $("rules-undo-bar"); if (bar) bar.remove(); }
  window.ffsRevertBar = revertBar;

  function refreshAll() { try { if (typeof renderToday === "function") renderToday(); } catch (e) { /* ignore */ } firstRun(); revertBar(); }
  function start() {
    if (!sec("rules")) { setTimeout(start, 150); return; }
    refreshAll();
    try { const t = $("rules-text"); if (t) t.dispatchEvent(new Event("ffs-rules-set")); } catch (e) { /* ignore */ } // repaint the editor colouring
    setInterval(refreshAll, 20000);
    try { chrome.storage.onChanged.addListener(() => { clearTimeout(window.__ffsExtraT); window.__ffsExtraT = setTimeout(refreshAll, 400); }); } catch (e) { /* ignore */ }
  }
  start();
})();
