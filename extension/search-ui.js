// search-ui.js — one search box for every setting. It looks at the headings, box titles and field labels on
// this page and jumps to the one you pick. Read-only; press / to start typing.
(function () {
  "use strict";
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  let index = null;
  function build() {
    const out = [], seen = {};
    document.querySelectorAll(".ffs-view").forEach((s) => {
      const secName = (s.dataset.title || "").trim();
      const add = (node, text, kind) => {
        text = String(text || "").replace(/\s+/g, " ").trim();
        if (text.length < 3 || text.length > 90) return;
        const key = secName + "|" + text.toLowerCase(); if (seen[key]) return; seen[key] = 1;
        out.push({ node, text, sec: secName, kind, hay: (text + " " + secName).toLowerCase() });
      };
      add(s, secName, "section");
      s.querySelectorAll("h3, h4, summary, label, button.ffs-choice-btn").forEach((n) => { if (n.closest("#ffs-nav")) return; add(n, n.textContent, "setting"); });
    });
    return out;
  }
  function init() {
    const bar = document.getElementById("ffs-search-slot");
    if (!bar) { setTimeout(init, 200); return; }
    const wrap = el("div", "ffs-search");
    const input = el("input"); input.type = "search"; input.id = "ffs-search"; input.placeholder = "Search settings, or type a rule"; input.autocomplete = "off"; input.setAttribute("aria-label", "Search settings");
    const box = el("div", "ffs-search-results"); box.hidden = true;
    wrap.appendChild(input); wrap.appendChild(box);
    bar.appendChild(wrap);
    let sel = 0, shown = [];
    function render() {
      const q = input.value.trim().toLowerCase();
      box.textContent = "";
      if (!q) { box.hidden = true; return; }
      if (!index) index = build();
      const words = q.split(/\s+/);
      shown = index.filter((e) => words.every((w) => e.hay.indexOf(w) !== -1)).sort((a, b) => (a.kind === "section" ? -1 : 0) - (b.kind === "section" ? -1 : 0) || a.text.length - b.text.length).slice(0, 8);
      // typing a rule or an address offers to act on it
      const act = commands(input.value.trim());
      shown = act.concat(shown);
      if (!shown.length) { const d = el("div", "hint", "Nothing matches. Try a shorter word, or search the Manual."); d.style.padding = "10px 12px"; box.appendChild(d); box.hidden = false; return; }
      sel = Math.min(sel, shown.length - 1);
      shown.forEach((e, i) => {
        const b = el("button", i === sel ? "sel" : "", e.text); b.type = "button";
        b.appendChild(el("small", "", e.kind === "section" ? "section" : e.kind === "action" ? "action" : e.sec));
        b.addEventListener("mousedown", (ev) => ev.preventDefault());
        b.addEventListener("click", () => pick(e));
        box.appendChild(b);
      });
      box.hidden = false;
    }
    function commands(q) {
      const out = [];
      if (!q || !window.FFSRulesText) return out;
      let p = null; try { p = FFSRulesText.parseLine(q, {}); } catch (er) { p = null; }
      if (p && p.kind === "rule") out.push({ kind: "action", text: "Add this rule (then press Save rules): " + q, run: () => addRule(q) });
      if (/^[a-z0-9-]+(\.[a-z0-9-]+)+(\/\S*)?$/i.test(q)) out.push({ kind: "action", text: "What happens on " + q + "?", run: () => tryAddress(q) });
      return out;
    }
    function addRule(line) {
      const ta = document.getElementById("rules-text"); if (!ta) return;
      const a = ta.value.split("\n").filter((l, i, arr) => l.trim() || i < arr.length - 1);
      if (a.some((l) => l.trim() === line)) { if (window.ffsGoto) ffsGoto("rules-text"); return; }
      a.push(line); ta.value = a.join("\n").replace(/\n+$/, "") + "\n";
      if (typeof rulesDirty !== "undefined") rulesDirty = true;
      if (typeof validateRulesText === "function") validateRulesText();
      if (typeof renderChanges === "function") renderChanges();
      if (typeof showRulesSub === "function") showRulesSub("commands");
      if (window.ffsGoto) ffsGoto("rules-text");
      // staged only: the person presses Save rules, which runs the normal review, delay and partner checks
      const sv = document.getElementById("rules-save");
      if (sv) { setTimeout(() => { try { sv.scrollIntoView({ block: "center" }); sv.focus(); sv.classList.add("ffs-flash"); setTimeout(() => sv.classList.remove("ffs-flash"), 1600); } catch (er) { /* ignore */ } }, 50); }
    }
    function tryAddress(addr) {
      const w = document.getElementById("rules-why"), u = document.getElementById("rules-why-url"); if (!w || !u) return;
      u.value = addr; if (window.ffsGoto) ffsGoto("rules-why");
      const go = document.getElementById("rules-why-go"); if (go) go.click();
    }
    function pick(e) {
      box.hidden = true; input.value = ""; input.blur();
      if (e.kind === "action") { e.run(); return; }
      if (window.ffsGoto) ffsGoto(e.node);
      try { e.node.scrollIntoView({ block: "center" }); e.node.classList.add("ffs-flash"); setTimeout(() => e.node.classList.remove("ffs-flash"), 1600); } catch (er) { /* ignore */ }
    }
    input.addEventListener("input", () => { sel = 0; index = null; render(); });
    input.addEventListener("focus", () => { index = null; render(); });
    input.addEventListener("blur", () => { setTimeout(() => { box.hidden = true; }, 150); });
    input.addEventListener("keydown", (ev) => {
      if (ev.key === "ArrowDown") { ev.preventDefault(); sel = Math.min(shown.length - 1, sel + 1); render(); }
      else if (ev.key === "ArrowUp") { ev.preventDefault(); sel = Math.max(0, sel - 1); render(); }
      else if (ev.key === "Enter") { ev.preventDefault(); if (shown[sel]) pick(shown[sel]); }
      else if (ev.key === "Escape") { input.value = ""; box.hidden = true; input.blur(); }
      ev.stopPropagation();
    });
  }
  document.addEventListener("keydown", (ev) => {
    if ((ev.ctrlKey || ev.metaKey) && ev.key.toLowerCase() === "k") {
      const s = document.getElementById("ffs-search"); if (!s) return;
      ev.preventDefault();
      if (window.ffsGoto) ffsGoto("settings"); s.focus();
    }
  });
  init();
})();
