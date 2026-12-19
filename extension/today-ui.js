// today-ui.js — the Today page, laid out the way the Pixel app's Today is: a status card, next downtime and blocks today,
// changes waiting out their delay, time on sites, three quick actions and (on Sundays) the weekly report.
// It only reads: nothing here changes a rule, except Cancel on a waiting change, which tightens things.
(function () {
  "use strict";
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  const SVG_NS = "http://www.w3.org/2000/svg";
  const ICONS = {
    shield: '<path d="M12 3l7.2 2.8v5.6c0 4.6-3 7.9-7.2 9.6-4.2-1.7-7.2-5-7.2-9.6V5.8z"/><path d="M8.6 11.8l2.4 2.4 4.3-4.6"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
    search: '<circle cx="11" cy="11" r="7"/><path d="M16 16l5 5"/>',
    help: '<circle cx="12" cy="12" r="9"/><path d="M9.5 9a2.5 2.5 0 115 0c0 2-2.5 2-2.5 4M12 17h.01"/>',
    list: '<path d="M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01"/>',
    chart: '<path d="M5 20V10M12 20V4M19 20v-7"/>',
    laptop: '<rect x="4" y="5" width="16" height="11" rx="1.5"/><path d="M2 19h20"/>',
    phone: '<rect x="7" y="2" width="10" height="20" rx="3"/><path d="M11 18h2"/>',
    globe: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c3 3 3 15 0 18M12 3c-3 3-3 15 0 18"/>',
    gear: '<circle cx="12" cy="12" r="3"/><path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1"/>'
  };
  // design/icons (suite-icons.js) is the one source; these names map onto it. The old drawings stay only as a fallback.
  const SUITE = { shield: "tab-protection", clock: "rule-clock", search: "rule-search", help: "rule-help", list: "tab-rules", chart: "tab-history",
    laptop: "device-mac", phone: "device-android", globe: "rule-web", gear: "tab-settings" };
  const icon = (name) => {
    const sn = SUITE[name] || name;
    if (window.FFSIcons && FFSIcons.has(sn)) return FFSIcons.svg(sn);
    const s = document.createElementNS(SVG_NS, "svg");
    s.setAttribute("viewBox", "0 0 24 24"); s.setAttribute("fill", "none"); s.setAttribute("stroke", "currentColor");
    s.setAttribute("stroke-width", "1.8"); s.setAttribute("stroke-linecap", "round"); s.setAttribute("stroke-linejoin", "round"); s.setAttribute("aria-hidden", "true");
    s.innerHTML = ICONS[name];
    return s;
  };
  const L = () => window.FFSLimits, T = () => window.FFSRulesText;

  let slots = null, goto = () => {}, rendering = false, again = false;
  let localUp = null, probedAt = 0, probing = false;
  let downKey = "", downVal = null;
  let showPrivHelp = false;

  // Whether this browser lets the extension run in private windows (null when it can't be told).
  async function privateAllowed() {
    try {
      const f = chrome.extension && chrome.extension.isAllowedIncognitoAccess;
      if (!f) return null;
      return await new Promise((res) => { let p; try { p = chrome.extension.isAllowedIncognitoAccess(res); } catch (e) { res(null); return; } if (p && p.then) p.then(res, () => res(null)); });
    } catch (e) { return null; }
  }
  const isEdge = () => /edg\//i.test(navigator.userAgent);

  // ---------- small helpers
  // durations and times: the one formatter (FFSFormat in clock.js, SUITE-SPEC.md §8)
  function money(secs) { return FFSFormat.dur(secs); }
  function when(ms, now) {
    const d = new Date(ms), n = new Date(now);
    const days = Math.round((new Date(d.getFullYear(), d.getMonth(), d.getDate()) - new Date(n.getFullYear(), n.getMonth(), n.getDate())) / 86400000);
    if (days === 1) return "Tomorrow " + FFSFormat.time(ms);
    return FFSFormat.when(ms, now);
  }
  function span(ms) { return FFSFormat.left(ms); }
  function head(text, action, onAction, value) {
    const h = el("div", "ffs-td-head");
    h.appendChild(el("span", "ffs-td-head-t", text));
    if (value) h.appendChild(el("span", "ffs-td-head-v", value));
    if (action) { const b = el("button", "ffs-td-link", action); b.type = "button"; b.addEventListener("click", onAction); h.appendChild(b); }
    return h;
  }
  function card() { return el("div", "ffs-td-card"); }
  function row(onClick) {
    const r = el(onClick ? "button" : "div", "ffs-td-row");
    if (onClick) { r.type = "button"; r.addEventListener("click", onClick); }
    return r;
  }

  // ---------- data
  function lines() { try { return typeof activeRuleLines === "function" ? activeRuleLines() : []; } catch (e) { return []; } }
  function waitingList() { try { return (currentSettings.pending || []).slice(); } catch (e) { return []; } }
  async function store() {
    let l = {};
    try { l = await chrome.storage.local.get(["ffs_history_v1", "ffs_intent", "ffs_ai_cfg", "ffs_ai_usage_v1", "ffs_pixel_token", "ffs_pixel_state", "ffs_quick_v1", "ffs_welcome_v1", "ffs_devices_v1", "ffs_lock_v1", "ffs_gist_cfg", "ffs_suite_status_v1"]); } catch (e) { /* ignore */ }
    return l;
  }

  // The next time downtime switches on or off, found by looking ahead (every 15 minutes, then every minute).
  function nextDowntime(rules, now) {
    if (!rules.some((r) => r.action === "downtime")) return null;
    const key = Math.floor(now / 60000) + "|" + rules.length + "|" + lines().join("\n");
    if (key === downKey) return downVal;
    const ctx = (t) => ({ host: "", path: "/", now: t, sleepActive: false, usageSeconds: () => 0, aiOut: false });
    const on = (t) => { try { return T().downtimeActive(rules, ctx(t)); } catch (e) { return false; } };
    const cur = on(now);
    let out = { active: cur, at: null };
    for (let i = 1; i <= 8 * 96; i++) {
      const u = now + i * 900000;
      if (on(u) === cur) continue;
      out = { active: cur, at: u };
      for (let m = 1; m <= 15; m++) { const v = u - 900000 + m * 60000; if (on(v) !== cur) { out.at = v; break; } }
      break;
    }
    downKey = key; downVal = out;
    return out;
  }

  // Is the local model answering? Looked at once in a while; only matters when the AI model is a local one.
  function probeLocal(cfg) {
    if (probing || Date.now() - probedAt < 30000) return;
    probing = true;
    const ctl = typeof AbortController === "function" ? new AbortController() : null;
    const timer = setTimeout(() => { try { if (ctl) ctl.abort(); } catch (e) { /* ignore */ } }, 2500);
    let origin = "";
    try { origin = new URL(cfg.url).origin; } catch (e) { probing = false; return; }
    fetch(origin + "/api/tags", { mode: "no-cors", cache: "no-store", signal: ctl ? ctl.signal : undefined })
      .then(() => true, () => false)
      .then((up) => { clearTimeout(timer); probing = false; probedAt = Date.now(); if (up !== localUp) { localUp = up; render(); } else localUp = up; });
  }

  // ---------- sections
  // The hero (SUITE-SPEC.md §8): status word in its colour (Free / Locked / Waiting), time left, and one primary
  // button: Start focus when free, Lock everywhere otherwise. The toolbar badge shows the same state.
  function hero(into, ctx) {
    const S = window.FFSSuite; if (!S) return;
    const held = (p) => { try { return typeof partnerCfg !== "undefined" && partnerCfg && !!FFSPartner.holdingReason(p, ctx.now, partnerCfg); } catch (e) { return false; } };
    const g = S.glanceHere(T(), ctx.ls.filter((l) => !/^\s*#/.test(l)), ctx.st.ffs_lock_v1, ctx.st.ffs_intent, waitingList(), held, ctx.now);
    const c = el("div", "ffs-hero2 " + g.tone);
    const mid = el("div", "ffs-hero2-mid");
    mid.appendChild(el("div", "ffs-hero2-word", g.word));
    if (g.left !== null) mid.appendChild(el("div", "ffs-hero-left", FFSFormat.left(g.left)));
    mid.appendChild(el("div", "ffs-hero2-sub", g.state === "free" ? "Nothing is locked or waiting." : g.state === "waiting" ? (g.left !== null ? "Until the next change applies." : "Waiting for partner.") : g.until ? "Until " + when(g.until, ctx.now) + "." : "No end in the next day."));
    c.appendChild(mid);
    const b = el("button", "ffs-primary", g.state === "free" ? "Start focus" : "Lock everywhere"); b.type = "button";
    b.addEventListener("click", () => { if (g.state === "free") goto("rules/session"); else lockDialog(into, !!(ctx.st.ffs_gist_cfg && ctx.st.ffs_gist_cfg.token && ctx.st.ffs_gist_cfg.id)); });
    c.appendChild(b);
    into.appendChild(c);
  }

  function status(into, ctx) {
    const { now, rules, ls, st } = ctx;
    const issues = [];
    const bad = ls.filter((l) => { const x = String(l).trim(); if (!x || x[0] === "#") return false; try { return T().parseLine(x, {}).kind === "error"; } catch (e) { return false; } });
    if (bad.length) issues.push({ text: bad.length + " rule line" + (bad.length === 1 ? " is" : "s are") + " unreadable, so " + (bad.length === 1 ? "it does" : "they do") + " nothing", tone: "orange", fix: () => goto("rules") });
    const cfg = st.ffs_ai_cfg || {};
    if (cfg.provider === "local" || cfg.provider === "localfirst") {
      probeLocal(Object.assign({ url: "http://127.0.0.1:11434/v1/chat/completions" }, cfg));
      let key = ""; try { key = currentSettings.apiKey || ""; } catch (e) { /* ignore */ }
      if (localUp === false) issues.push({ text: key ? "The local model isn't running, so AI checks are going to Claude, which costs money" : "The local model isn't running and there's no API key, so AI checks are off", tone: "orange", fix: () => goto("settings/ai") });
    }
    if (st.ffs_pixel_token && (st.ffs_pixel_state || {}).link && st.ffs_pixel_state.link !== "ok" && /android/i.test(navigator.userAgent)) {
      issues.push({ text: "This browser can't reach the Pixel app, so the app can't see that the extension is running", tone: "orange", fix: () => goto("accountability/device") });
    }
    try {
      const budget = T().aiBudget(rules);
      if (budget && L().aiOut(st.ffs_ai_usage_v1 || null, budget, now)) issues.push({ text: "The AI budget is used up, so AI checks are paused", tone: "orange" });
    } catch (e) { /* ignore */ }
    if (ctx.priv === false) issues.push({ text: "Not allowed in private windows, so they are a way round every rule", tone: "orange", fix: () => { showPrivHelp = !showPrivHelp; render(); } });
    const tone = issues.some((i) => i.tone === "red") ? "red" : issues.length ? "orange" : "green";
    const commands = ls.filter((l) => String(l).trim() && String(l).trim()[0] !== "#").length;

    const c = el("div", "ffs-td-card ffs-td-status " + tone);
    const top = row();
    const mark = el("span", "ffs-td-mark"); mark.appendChild(icon("shield")); top.appendChild(mark);
    const mid = el("div", "ffs-td-mid");
    mid.appendChild(el("div", "ffs-td-title", issues.length === 0 ? "Protected" : issues.length === 1 ? "1 thing needs attention" : issues.length + " things need attention"));
    mid.appendChild(el("div", "ffs-td-sub", issues.length === 0 ? "All checks pass · " + commands + " command" + (commands === 1 ? "" : "s") + " on" : issues.some((i) => i.fix) ? "Tap a line with › to fix it" : "Details below"));
    top.appendChild(mid); c.appendChild(top);
    issues.forEach((i) => {
      const r = row(i.fix); r.classList.add("ffs-td-issue", i.tone);
      r.appendChild(el("span", "ffs-td-grow", i.text));
      if (i.fix) r.appendChild(el("span", "ffs-td-chev", "›"));
      c.appendChild(r);
    });
    if (ctx.priv === false && showPrivHelp) {
      const h = row(); h.classList.add("ffs-td-issue");
      h.appendChild(el("span", "ffs-td-grow", FFS_BROWSER.words.privateSteps));
      c.appendChild(h);
    }
    try {
      if (rules.some((r) => r.action === "lock" && !r.noLock) && T().lockActive(rules, { host: "", path: "/", now: now, sleepActive: false, usageSeconds: () => 0, aiOut: false })) {
        const r = row(); r.classList.add("ffs-td-issue", "orange"); r.appendChild(el("span", "ffs-td-grow", "Loosening is locked right now")); c.appendChild(r);
      }
    } catch (e) { /* ignore */ }
    const s = st.ffs_intent;
    if (s && s.until && s.until > now) {
      const r = row(() => goto("rules/session")); r.classList.add("ffs-td-issue", "blue");
      r.appendChild(el("span", "ffs-td-grow", "Focus session \u201c" + s.topic + "\u201d until " + when(s.until, now)));
      r.appendChild(el("span", "ffs-td-chev", "›")); c.appendChild(r);
    }
    into.appendChild(c);
    welcome(into, ctx, commands);
    if (!lines().some((l) => String(l).trim() && String(l).trim()[0] !== "#") && window.ffsEmptyCard) {
      into.appendChild(window.ffsEmptyCard("No rules yet, so nothing is blocked.", ["Add rule", () => { goto("rules"); if (window.ffsStartSimple) window.ffsStartSimple(); }]));
    }
  }

  // A short interactive checklist for the first days. It ticks itself and goes away once all three are done, or when hidden.
  function welcome(into, ctx, commands) {
    const w = ctx.st.ffs_welcome_v1 || {};
    if (w.hidden) return;
    const steps = [
      ["Add your first rule", "One line, such as block instagram.com", commands > 0, () => { goto("rules"); if (window.ffsStartSimple) window.ffsStartSimple(); }],
      ["Allow private windows", ctx.priv === false ? "Without this they are a way round every rule. Tap for how" : "Checked", ctx.priv !== false, () => { showPrivHelp = true; render(); }],
      ["Test an address", "See what your rules would do with a site, before it matters", !!w.tested, () => { try { chrome.storage.local.set({ ffs_welcome_v1: Object.assign({}, w, { tested: true }) }); } catch (e) { /* ignore */ } goto("rules/test"); }]
    ];
    if (steps.every((x) => x[2])) return;
    into.appendChild(head("Getting started", "Hide", () => { try { chrome.storage.local.set({ ffs_welcome_v1: Object.assign({}, w, { hidden: true }) }); } catch (e) { /* ignore */ } }, steps.filter((x) => x[2]).length + " of 3"));
    const c = card();
    steps.forEach(([title, sub, done, fn], i) => {
      const r = row(fn);
      r.appendChild(el("span", "ffs-td-step" + (done ? " done" : ""), done ? "\u2713" : String(i + 1)));
      const mid = el("div", "ffs-td-mid"); mid.appendChild(el("div", "ffs-td-title2", title)); mid.appendChild(el("div", "ffs-td-sub", sub)); r.appendChild(mid);
      r.appendChild(el("span", "ffs-td-chev", "\u203A")); c.appendChild(r);
    });
    into.appendChild(c);
    into.appendChild(el("p", "ffs-td-foot", "A blocked page replaces the tab, so save what you're typing first."));
  }

  function stats(into, ctx) {
    const { now, rules, hist } = ctx;
    const nd = nextDowntime(rules, now);
    let a;
    if (!nd) a = ["Next downtime", "None", "not scheduled"];
    else if (nd.active) a = ["Downtime", "On now", nd.at ? "until " + when(nd.at, now) : "no end set"];
    else a = ["Next downtime", nd.at ? when(nd.at, now) : "None", nd.at ? "in " + span(nd.at - now) : "not scheduled"];
    const today = L().dayKey(now), yest = L().dayKey(now - 86400000);
    const t = L().dayTotals(hist[today]).strikes, y = L().dayTotals(hist[yest]).strikes;
    const grid = el("div", "ffs-td-stats");
    [a, ["Blocks today", String(t), "yesterday " + y]].forEach((x) => {
      const c = el("div", "ffs-td-stat");
      c.appendChild(el("div", "ffs-td-stat-l", x[0])); c.appendChild(el("div", "ffs-td-stat-v", x[1])); c.appendChild(el("div", "ffs-td-stat-s", x[2]));
      grid.appendChild(c);
    });
    into.appendChild(grid);
  }

  function waiting(into, ctx) {
    const list = waitingList();
    if (!list.length) return;
    into.appendChild(head("Waiting to apply", null, null, list.length + " change" + (list.length === 1 ? "" : "s")));
    const c = card();
    list.forEach((p) => {
      const r = row();
      const mid = el("div", "ffs-td-mid");
      let title = p.list === "rulesLine" ? (p.action === "add" ? "Add: " : "Remove: ") + p.value : p.list === "apiKey" ? "Remove the AI key" : "Change " + (p.site ? p.site + " " : "") + p.list;
      mid.appendChild(el("div", "ffs-td-title2", title));
      let sub = "";
      try { sub = waitWords(p, ctx.now); } catch (e) { sub = "Applies in " + span(Math.max(0, (p.applyAt || 0) - ctx.now)); }
      mid.appendChild(el("div", "ffs-td-sub ffs-wait-when", sub));
      r.appendChild(mid);
      const b = el("button", "ffs-td-link big", "Cancel"); b.type = "button";
      b.addEventListener("click", async () => { try { await cancelPending(p.id); } catch (e) { /* ignore */ } render(); });
      r.appendChild(b); c.appendChild(r);
    });
    into.appendChild(c);
  }
  const now0 = () => Date.now();

  function time(into, ctx) {
    const rec = ctx.hist[L().dayKey(ctx.now)];
    const secs = (rec && rec.secs) || {};
    const all = Object.keys(secs).filter((k) => k.indexOf("@") === -1 && secs[k] > 0).map((k) => [k, secs[k]]).sort((a, b) => b[1] - a[1]);
    const total = all.reduce((n, x) => n + x[1], 0);
    into.appendChild(head("Time on sites today", null, null, total ? money(total) : ""));
    const c = card();
    if (!all.length) {
      const r = row(); r.classList.add("ffs-td-empty");
      r.appendChild(el("div", "ffs-td-empty-i", "\u23F1")); r.appendChild(el("div", "ffs-td-title2", "No time tracked yet today")); r.appendChild(el("div", "ffs-td-sub", "The sites you use will appear here."));
      c.appendChild(r);
    } else all.slice(0, 4).forEach((x) => {
      const r = row(() => goto("report"));
      const tile = el("span", "ffs-td-fav", x[0].replace(/^www\./, "").charAt(0).toUpperCase()); r.appendChild(tile);
      const mid = el("div", "ffs-td-mid");
      mid.appendChild(el("div", "ffs-td-title2", x[0]));
      const bar = el("div", "ffs-td-bar"); const fill = el("i"); fill.style.width = Math.max(3, Math.round(100 * x[1] / all[0][1])) + "%"; bar.appendChild(fill); mid.appendChild(bar);
      r.appendChild(mid); r.appendChild(el("span", "ffs-td-val", money(x[1]))); c.appendChild(r);
    });
    into.appendChild(c);
  }

  // What Quick actions can hold. The person picks which show; the order here is the order shown.
  const ACTIONS = [
    ["test", "help", "Test an address", () => goto("rules/test")],
    ["session", "clock", "Focus session", () => goto("rules/session")],
    ["search", "search", "Search", () => { goto("settings"); setTimeout(() => { const s = document.getElementById("ffs-search"); if (s) s.focus(); }, 60); }],
    ["rules", "list", "Rules", () => goto("rules")],
    ["protection", "shield", "Protection", () => goto("accountability")],
    ["history", "chart", "History", () => goto("report")],
    ["settings", "gear", "Settings", () => goto("settings")]
  ];
  const DEFAULT_QUICK = ["test", "session", "search"];
  let editingQuick = false;

  function quick(into, ctx) {
    const chosen = Array.isArray(ctx.st.ffs_quick_v1) ? ctx.st.ffs_quick_v1 : DEFAULT_QUICK;
    into.appendChild(head("Quick actions", editingQuick ? "Done" : "Edit", () => { editingQuick = !editingQuick; render(); }));
    if (editingQuick) {
      const c = card();
      ACTIONS.forEach(([id, ic, text]) => {
        const on = chosen.indexOf(id) !== -1;
        const r = row(async () => {
          const next = ACTIONS.map((a) => a[0]).filter((x) => (x === id ? !on : chosen.indexOf(x) !== -1));
          try { await chrome.storage.local.set({ ffs_quick_v1: next }); } catch (e) { /* ignore */ }
          render();
        });
        r.appendChild(icon(ic)); r.appendChild(el("span", "ffs-td-grow", text));
        r.appendChild(el("span", "ffs-td-val" + (on ? " on" : ""), on ? "Shown" : "Hidden"));
        c.appendChild(r);
      });
      into.appendChild(c);
      into.appendChild(el("div", "ffs-td-foot", "Tap a line to show or hide it."));
      return;
    }
    const shown = ACTIONS.filter((a) => chosen.indexOf(a[0]) !== -1);
    if (!shown.length) { into.appendChild(el("div", "ffs-td-foot", "Nothing shown. Tap Edit to pick quick actions.")); return; }
    const g = el("div", "ffs-td-quick");
    shown.forEach(([, ic, text, fn]) => {
      const b = el("button", "ffs-td-tile"); b.type = "button"; b.appendChild(icon(ic)); b.appendChild(el("span", "", text)); b.addEventListener("click", fn); g.appendChild(b);
    });
    into.appendChild(g);
  }

  function weekly(into, ctx) {
    if (new Date(ctx.now).getDay() !== 0) return;
    let r;
    try { r = L().buildReport(ctx.hist, ctx.now, 0); } catch (e) { return; }
    into.appendChild(head("Weekly report"));
    const c = card();
    const line = (k, v) => { const x = row(); x.appendChild(el("span", "ffs-td-grow", k)); x.appendChild(el("span", "ffs-td-val", v)); c.appendChild(x); };
    line("Time on sites", money(r.totalSecs));
    line("Block screens", String(r.totalStrikes) + (r.prev ? " (last week " + r.prev.totalStrikes + ")" : ""));
    line("Clean days", r.cleanDays + " of " + r.elapsedDays);
    if (r.secsBySite && r.secsBySite[0]) line("Most time on", r.secsBySite[0].site + " · " + money(r.secsBySite[0].n));
    const a = row(() => { try { ffsDownload("focus-report-" + r.start + ".html", FFSReportExport.toHtml(r, { by: "Focus Filter Suite " + chrome.runtime.getManifest().version }), "text/html"); } catch (e) { /* ignore */ } });
    a.classList.add("ffs-td-action"); a.appendChild(el("span", "ffs-td-grow", "Download this week")); c.appendChild(a);
    into.appendChild(c);
  }

  // ---------- all devices (SUITE-SPEC.md §6): one row per device from the gist's device-*.json files
  const KIND_ICON = { mac: "device-mac", android: "device-android", firefox: "device-firefox", edge: "device-edge", chrome: "device-chrome", other: "globe" };
  const KIND_NAME = { mac: "Mac", android: "Android", firefox: "Firefox", edge: "Edge", chrome: "Chrome", other: "Device" };
  function devices(into, ctx) {
    const S = window.FFSSuite; if (!S) return;
    const now = ctx.now, st = ctx.st;
    const data = st.ffs_devices_v1 || { list: [] };
    const syncOn = !!(st.ffs_gist_cfg && st.ffs_gist_cfg.token && st.ffs_gist_cfg.id);
    const until = S.lockedUntil(st.ffs_lock_v1, now);
    into.appendChild(head("All devices", until ? null : "Lock everywhere", () => lockDialog(into, syncOn)));
    const c = card();
    let list = (data.list || []).slice();
    if (!list.length) list = [{ id: "self", name: "This browser", kind: (window.FFS_BROWSER && FFS_BROWSER.words.kind) || "chrome", at: now, locked: !!until, lockUntil: until || null, downtime: false, protection: "ok" }];
    list.forEach((d) => {
      // this browser's own row always shows its live lock, not the last copy written to the gist
      if (d.id === data.self || d.id === "self") { d = Object.assign({}, d, { at: now, locked: !!until, lockUntil: until || null }); }
      const v = S.deviceRow(d, now, data.self);
      const r = row(); r.classList.add("ffs-td-dev", "is-" + v.state);
      const mark = el("span", "ffs-td-dev-mark"); mark.appendChild(icon(KIND_ICON[v.kind] || "globe")); r.appendChild(mark);
      const mid = el("span", "ffs-td-mid");
      mid.appendChild(el("div", "ffs-td-title2", v.name));
      mid.appendChild(el("div", "ffs-td-sub", (KIND_NAME[v.kind] || "Device") + " · " + v.seen));
      r.appendChild(mid);
      r.appendChild(el("span", "ffs-td-dev-state", v.stale ? "Not seen" : v.status));
      c.appendChild(r);
    });
    into.appendChild(c);
    const ss = st.ffs_suite_status_v1;
    const foot = !syncOn ? "Set up Sync (Settings > Sync) to see your other devices and lock them too." : ss && ss.ok === false ? ss.msg : until ? "Locked everywhere until " + when(until, now) + ". A lock can't be ended early." : "";
    if (foot) into.appendChild(el("div", "ffs-td-foot" + (until ? " red" : ""), foot));
  }
  // Lock everywhere: how long, and why. A lock can't be ended early, so the dialog says so before it starts.
  function lockDialog(into, syncOn) {
    if (into.querySelector(".ffs-lock-ask")) return;
    const box = el("div", "ffs-td-card ffs-lock-ask");
    const r1 = row(); r1.appendChild(el("span", "ffs-td-grow", (syncOn ? "Block every site on this browser and on all your devices" : "Block every site on this browser") + " until the time is up. It can't be ended early."));
    box.appendChild(r1);
    const r2 = row();
    const pick = el("select"); pick.setAttribute("aria-label", "How long");
    [[30, "30 minutes"], [60, "1 hour"], [120, "2 hours"], [240, "4 hours"], [480, "8 hours"], [1440, "24 hours"]].forEach(([m, t]) => { const o = el("option", "", t); o.value = String(m); pick.appendChild(o); });
    pick.value = "60";
    const why = el("input"); why.type = "text"; why.maxLength = 200; why.placeholder = "Reason (optional)"; why.setAttribute("aria-label", "Reason"); why.className = "ffs-td-grow";
    r2.appendChild(pick); r2.appendChild(why); box.appendChild(r2);
    const r3 = row();
    const go = el("button", "ffs-primary", "Lock now"); go.type = "button";
    const no = el("button", "secondary", "Cancel"); no.type = "button";
    const msg = el("span", "ffs-td-sub ffs-td-grow");
    r3.appendChild(go); r3.appendChild(no); r3.appendChild(msg); box.appendChild(r3);
    no.addEventListener("click", () => box.remove());
    go.addEventListener("click", () => {
      go.disabled = true; msg.textContent = "Locking…";
      try {
        chrome.runtime.sendMessage({ type: "ffs-lock-everywhere", minutes: Number(pick.value), reason: why.value.trim() }, (r) => {
          void chrome.runtime.lastError;
          msg.textContent = (r && r.msg) || "Couldn't reach the background. Try again.";
          if (r && r.ok) setTimeout(() => { box.remove(); render(); }, 2500); else go.disabled = false;
        });
      } catch (e) { msg.textContent = "Couldn't reach the background. Try again."; go.disabled = false; }
    });
    into.appendChild(box);
  }

  // ---------- drawing
  async function render() {
    if (!slots) return;
    if (rendering) { again = true; return; }
    rendering = true;
    try {
      const st = await store();
      const now = Date.now();
      const ls = lines();
      let rules = [];
      try { rules = T().parsedRules(ls.filter((l) => !/^\s*#/.test(l))); } catch (e) { rules = []; }
      const ctx = { now, rules, ls, st, hist: st.ffs_history_v1 || {}, priv: await privateAllowed() };
      const parts = { hero, devices, status, stats, waiting, time, quick, weekly };
      Object.keys(parts).forEach((id) => {
        if (!slots[id]) return;
        // don't redraw a section while its dialog is open (the user is typing a reason)
        if (slots[id].querySelector(".ffs-lock-ask")) return;
        const box = el("div");
        try { parts[id](box, ctx); } catch (e) { /* one section failing never blanks the page */ }
        slots[id].replaceChildren(...box.childNodes);
      });
    } finally { rendering = false; if (again) { again = false; render(); } }
  }

  window.ffsToday = {
    mount: function (blocks, go) {
      slots = blocks; goto = go;
      render();
      setInterval(() => { if (document.body.dataset.active === "today" && !document.hidden) render(); }, 3000);
      try { chrome.storage.onChanged.addListener(() => { if (document.body.dataset.active === "today") render(); }); } catch (e) { /* ignore */ }
    },
    refresh: render
  };
})();
