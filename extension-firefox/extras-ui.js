// extras-ui.js (2.62) — things that make the settings tell you what is going on:
//   The first-run card, keyboard shortcuts and the "revert" bar.
// Read-only: nothing here changes a rule. Needs layout-ui.js, rules-text.js, rules-ui.js.
(function () {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  const hhmm = (ms) => new Date(ms).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  const sec = (id) => document.querySelector('.ffs-sec[data-sec="' + id + '"]');

  // a small "nothing here yet, try this" card: actions = [[label, fn], ...]
  window.ffsEmptyCard = function (text, actions) {
    const d = el("div", "ffs-empty"); d.appendChild(el("div", "", text));
    if (actions && actions.length) { const r = el("div", "ffs-empty-row"); actions.forEach((a) => { const b = el("button", "secondary", a[0]); b.type = "button"; b.addEventListener("click", a[1]); r.appendChild(b); }); d.appendChild(r); }
    return d;
  };
  // "add a rule" buttons elsewhere lead to the written rules
  window.ffsStartSimple = function () {
    if (window.ffsGoto) ffsGoto("rules-text");
    const t = $("rules-text"); if (t) t.focus();
  };

  // ---------- first run: one card at the top of Rules
  async function firstRun() {
    let done = null, lines = [];
    try { done = (await chrome.storage.local.get("ffs_guide_done")).ffs_guide_done; } catch (e) { /* ignore */ }
    try { lines = typeof activeRuleLines === "function" ? activeRuleLines() : []; } catch (e) { /* ignore */ }
    const fresh = !done && !lines.some((l) => String(l).trim() && String(l).trim()[0] !== "#");
    const home = sec("rules");
    let card = $("first-run");
    if (!fresh) { if (card) card.hidden = true; return; }
    if (!home) return;
    if (!card) {
      card = el("div", "ffs-firstrun"); card.id = "first-run";
      card.appendChild(el("h3", "", "Set up in three quick steps"));
      card.appendChild(el("div", "ffs-now-s", "Pick what pulls you away, how long loosening should wait, and whether to practise first. It writes the rules for you, and you can read and change every line."));
      const row = el("div", "ffs-empty-row"); row.style.justifyContent = "flex-start"; row.style.marginTop = "10px";
      const go = el("button", "ffs-primary", "Start the setup"); go.type = "button";
      go.addEventListener("click", () => { const g = $("guide-open"); if (g) g.click(); });
      const skip = el("button", "secondary", "Not now"); skip.type = "button";
      skip.addEventListener("click", async () => { try { await chrome.storage.local.set({ ffs_guide_done: Date.now() }); } catch (e) { /* ignore */ } card.hidden = true; });
      row.appendChild(go); row.appendChild(skip); card.appendChild(row);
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

  // ---------- revert bar (see revertLastSave in rules-ui.js)
  async function revertBar() {
    const rules = sec("rules"); if (!rules) return;
    let o = {}; try { o = await chrome.storage.local.get("ffs_prev_save_v1"); } catch (e) { /* ignore */ }
    const p = o.ffs_prev_save_v1;
    let bar = $("rules-undo-bar");
    if (!p || !p.lines || Date.now() - p.at > 86400000) { if (bar) bar.hidden = true; return; }
    if (!bar) { bar = el("div", "ffs-revert"); bar.id = "rules-undo-bar"; bar.setAttribute("role", "status"); const ed = $("rules-editor-wrap"); if (ed) ed.after(bar); else rules.appendChild(bar); }
    bar.hidden = false; bar.textContent = "";
    bar.appendChild(el("span", "", "Saved at " + hhmm(p.at)));
    const b = el("button", "secondary", "Go back to the version before"); b.type = "button";
    b.addEventListener("click", () => { if (typeof revertLastSave === "function") revertLastSave(); });
    bar.appendChild(b);
    const x = el("button", "secondary ffs-x", "✕"); x.type = "button"; x.setAttribute("aria-label", "Dismiss");
    x.addEventListener("click", async () => { try { await chrome.storage.local.remove("ffs_prev_save_v1"); } catch (e) { /* ignore */ } bar.hidden = true; });
    bar.appendChild(x);
  }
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
