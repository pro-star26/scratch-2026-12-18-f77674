// layout-ui.js — arranges the settings page the way the Pixel app and FocusLock are arranged: five tabs
// (Today, Rules, Protection, History, Settings), grouped rows, and a page of its own behind each row.
// Nothing is rebuilt: the editor, sync boxes, report and so on are the same elements as always, moved into
// place. Layout only; no rule is touched.
(function () {
  "use strict";
  const KEY = "ffs_ui_v1";
  const TABS = [["today", "Today"], ["rules", "Rules"], ["accountability", "Protection"], ["report", "History"], ["settings", "Settings"]];
  const SUBTITLES = { today: "", rules: "Tightening is instant. Loosening waits.", accountability: "What stops you undoing your rules", report: "Where your time went", settings: "" };
  const ICONS = {
    today: '<circle cx="12" cy="12" r="4"/><path d="M12 2.6v2.4M12 19v2.4M2.6 12H5M19 12h2.4M5.4 5.4l1.7 1.7M16.9 16.9l1.7 1.7M5.4 18.6l1.7-1.7M16.9 7.1l1.7-1.7"/>',
    rules: '<path d="M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01"/>',
    accountability: '<path d="M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z"/>',
    report: '<path d="M4 20V10M10 20V4M16 20v-7M22 20H2"/>',
    settings: '<path d="M4 7h10M18 7h2M4 17h2M10 17h10"/><circle cx="16" cy="7" r="2"/><circle cx="8" cy="17" r="2"/>',
    spark: '<path d="M12 3l2 7 7 2-7 2-2 7-2-7-7-2 7-2z"/>', share: '<path d="M12 3v12M8 7l4-4 4 4M5 13v7h14v-7"/>',
    web: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c3 3 3 15 0 18M12 3c-3 3-3 15 0 18"/>',
    file: '<path d="M6 3h8l4 4v14H6zM14 3v4h4"/>', box: '<path d="M4 8h16v12H4zM3 4h18v4H3zM10 12h4"/>',
    eye: '<path d="M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/>',
    help: '<circle cx="12" cy="12" r="9"/><path d="M9.5 9a2.5 2.5 0 115 0c0 2-2.5 2-2.5 4M12 17h.01"/>',
    check: '<circle cx="12" cy="12" r="9"/><path d="M8 12l3 3 5-6"/>', clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
    friend: '<circle cx="9" cy="8" r="4"/><path d="M2 21c0-4 3-6 7-6s7 2 7 6M17 8h5"/>', send: '<path d="M21 3L3 10l7 3 3 7zM10 13l5-5"/>',
    phone: '<rect x="7" y="2" width="10" height="20" rx="3"/><path d="M11 18h2"/>', wand: '<path d="M4 20L15 9M14 4v4M12 6h4M19 11v4M17 13h4"/>'
  };
  const DEFAULTS = { toolbar: "popup", density: "comfortable", colour: true, lines: true, motion: "system", accent: "blue", custom: "#7a5cff", bg: "plain", corners: "round", size: "normal", font: "system", cards: "filled", nav: "side", today: [], todayOff: [], tabs: [], order: {} };
  let prefs = Object.assign({}, DEFAULTS), active = "rules", built = false, pushed = 0;
  const rows = [];

  const $ = (id) => document.getElementById(id);
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  const icon = (name) => document.importNode(new DOMParser().parseFromString('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + ICONS[name] + "</svg>", "image/svg+xml").documentElement, true);
  const view = (id) => document.querySelector('.ffs-view[data-view="' + id + '"]');

  async function load() {
    try { prefs = Object.assign({}, DEFAULTS, (await chrome.storage.local.get(KEY))[KEY] || {}); } catch (e) { /* defaults */ }
    applyTheme();
  }
  // The theme lives in localStorage too (theme.js reads it before the page paints); a theme synced from another
  // device arrives in storage.local, so bring the two in line.
  function applyTheme() {
    try {
      if (!prefs.theme || !window.ffsSetTheme) return;
      const want = prefs.theme === "system" ? "auto" : prefs.theme;
      if ((document.documentElement.getAttribute("data-theme-pref") || "auto") !== want) window.ffsSetTheme(want);
      if (typeof syncThemeButtons === "function") syncThemeButtons();
    } catch (e) { /* cosmetic */ }
  }
  window.ffsSetPref = function (k, v) { prefs[k] = v; save(); };
  try {
    chrome.storage.onChanged.addListener((ch, area) => {
      if (area !== "local" || !ch[KEY] || !ch[KEY].newValue) return;
      const n = ch[KEY].newValue;
      if (JSON.stringify(n) === JSON.stringify(prefs)) return;
      prefs = Object.assign({}, DEFAULTS, n); applyTheme(); if (built) look();
    });
  } catch (e) { /* ignore */ }
  async function save() { try { await chrome.storage.local.set({ [KEY]: prefs }); } catch (e) { /* ignore */ } }
  function look() {
    const c = document.body.classList;
    c.toggle("ffs-compact", prefs.density === "compact");
    c.toggle("ffs-nocolour", prefs.colour === false);
    c.toggle("ffs-nolines", prefs.lines === false);
    c.toggle("ffs-reduce", prefs.motion === "reduce");
    if (window.ffsLook) window.ffsLook(prefs);
    if (window.ffsHighlight) window.ffsHighlight();
  }

  // ---------- views: a tab's own screen ("rules") or a page behind a row ("rules/import")
  function makeView(id, title, sub) {
    const tab = id.split("/")[0], isRoot = id === tab;
    const v = el("section", "ffs-view " + (isRoot ? "ffs-sec" : "ffs-page")); v.dataset.view = id; v.dataset.title = title; v.hidden = true;
    if (isRoot) v.dataset.sec = tab;
    const head = el("header", "ffs-sec-head");
    if (!isRoot) {
      const back = el("button", "ffs-back", "‹ " + TABS.filter((t) => t[0] === tab)[0][1]); back.type = "button";
      back.addEventListener("click", () => { if (pushed > 0) history.back(); else show(tab); });
      head.appendChild(back);
    }
    head.appendChild(el("h2", "ffs-sec-title", title));
    if (sub) head.appendChild(el("p", "ffs-sec-sub", sub));
    v.appendChild(head);
    $("ffs-main").appendChild(v);
    return v;
  }
  const move = (node, to) => { const n = typeof node === "string" ? $(node) : node; if (n && to) to.appendChild(n); return n; };

  // ---------- grouped rows
  function group(to, title, list) {
    if (title) to.appendChild(el("h3", "ffs-group-h", title));
    const g = el("div", "ffs-group"); to.appendChild(g);
    list.forEach((r) => {
      const b = el("button", "ffs-row"); b.type = "button"; b.dataset.go = r.go;
      const ic = el("span", "ffs-row-icon"); ic.appendChild(icon(r.icon)); b.appendChild(ic);
      const mid = el("span", "ffs-row-mid"); mid.appendChild(el("span", "ffs-row-title", r.title));
      const sub = el("span", "ffs-row-sub", r.sub || ""); mid.appendChild(sub); b.appendChild(mid);
      const val = el("span", "ffs-row-value"); b.appendChild(val);
      b.appendChild(el("span", "ffs-row-chev", "›"));
      b.addEventListener("click", () => { open(r.go); if (r.then) r.then(); });
      g.appendChild(b);
      rows.push({ row: b, sub, val, spec: r });
    });
    return g;
  }
  // a page holding existing elements; long explanations go quietly to the bottom
  function page(id, title, sub, nodes) {
    const v = makeView(id, title, sub);
    nodes.forEach((n) => move(n, v));
    const long = [].slice.call(v.querySelectorAll(".hint:not([id]), p.intro")).filter((h) => (h.textContent || "").length > 110 && !h.closest("#rules-reference") && (h.closest("[hidden]") || v) === v);
    if (long.length) {
      const how = el("div", "ffs-how"); how.appendChild(el("h3", "ffs-group-h", "How it works"));
      const body = el("div", "ffs-how-body"); how.appendChild(body);
      long.forEach((h) => body.appendChild(h));
      v.appendChild(how);
    }
    return v;
  }
  // a box's own title repeats the page title, so drop it
  const dropLabel = (boxId) => { const b = $(boxId); if (!b) return b; const l = b.querySelector(":scope > label:not([for]), :scope > h3"); if (l) l.remove(); return b; };

  function build() {
    if (built) return; built = true;
    const tabs = document.querySelector(".ffs-tabs");
    const shell = el("div", "ffs-shell"); shell.id = "ffs-shell";
    const nav = el("nav", "ffs-nav"); nav.id = "ffs-nav"; nav.setAttribute("aria-label", "Sections");
    const main = el("main", "ffs-main"); main.id = "ffs-main";
    shell.appendChild(nav); shell.appendChild(main);
    tabs.parentNode.insertBefore(shell, tabs); tabs.remove();
    nav.appendChild(el("div", "ffs-brand", "Focus Filter"));
    TABS.forEach(([id, label]) => {
      const b = el("button", "ffs-nav-btn"); b.type = "button"; b.dataset.sec = id; b.dataset.tab = id;
      b.appendChild(icon(id)); b.appendChild(el("span", "ffs-nav-label", label));
      b.addEventListener("click", () => open(id));
      nav.appendChild(b);
    });

    const rulesPanel = document.querySelector('.ffs-tab-panel[data-tab="rules"]');
    const globalPanel = document.querySelector('.ffs-tab-panel[data-tab="global"]');

    // a section is one block you can move (Appearance > order of sections)
    const block = (to, id) => { const d = el("div", "ffs-block"); d.dataset.block = id; to.appendChild(d); return d; };

    // ---- Today: the same sections, in the same order, as the Pixel app's Today (drawn by today-ui.js)
    const todayView = makeView("today", "Today", SUBTITLES.today);
    const todayBlocks = {};
    ["devices", "status", "stats", "waiting", "time", "quick", "weekly"].forEach((id) => { todayBlocks[id] = block(todayView, id); });

    // ---- Rules
    const rules = makeView("rules", "Rules", SUBTITLES.rules);
    if (window.ffsDelayCard) block(rules, "delay").appendChild(window.ffsDelayCard(() => open("rules/delay")));
    const editor = block(rules, "editor");
    const subs = document.querySelector(".ffs-subtabs"); move(subs, editor);
    const commands = document.querySelector('.ffs-sub-panel[data-sub="commands"]');
    const changes = document.querySelector('.ffs-sub-panel[data-sub="changes"]');
    move(commands, editor); move(changes, editor);
    const delayBox = $("rules-delay-box"), importBox = $("rules-import-box"), why = $("rules-why"), guide = $("ffs-guide");
    const blockedNow = el("div", "ffs-today"); blockedNow.id = "ffs-blocked-now"; block(rules, "blocked").appendChild(blockedNow);
    group(block(rules, "tools"), "Tools", [
      { go: "rules/import", icon: "box", title: "Import a blocklist", sub: "From another blocker" },
      { go: "rules/session", icon: "clock", title: "Focus session", sub: "Only pages on your topic" },
      { go: "rules/test", icon: "help", title: "Test an address", sub: "Which rule wins, and why" },
      { go: "rules/guide", icon: "wand", title: "Setup guide", sub: "Writes starter rules for you", then: () => $("guide-open").click() }
    ]);
    page("rules/session", "Focus session", "", [dropLabel("rules-session")]);
    page("rules/import", "Import a blocklist", "Nothing applies until you save your rules", [importBox]);
    page("rules/test", "Test an address", "", [why]);
    page("rules/delay", "Default delay", "For lines with no delay of their own", [delayBox]);
    dropLabel("rules-delay-box");
    page("rules/guide", "Setup guide", "", [guide]);
    const opener = $("guide-open"); opener.hidden = true; rules.appendChild(opener);
    opener.addEventListener("click", () => { if (active !== "rules/guide") open("rules/guide"); });
    new MutationObserver(() => { if (guide.hidden && active === "rules/guide") open("rules"); }).observe(guide, { attributes: true, attributeFilter: ["hidden"] });

    // ---- Protection
    const acc = makeView("accountability", "Protection", SUBTITLES.accountability);
    if (window.ffsDelayCard) block(acc, "delay").appendChild(window.ffsDelayCard(() => open("rules/delay")));
    group(block(acc, "loosen"), "Making loosening harder", [
      { go: "accountability/partner", icon: "friend", title: "Partner lock", sub: "A friend holds a code", value: () => state.partner ? "On" : "Off" },
      { go: "accountability/messages", icon: "send", title: "Messages", sub: "Tell someone when rules loosen", value: () => state.notify ? "On" : "Off" }
    ]);
    const phoneApp = block(acc, "phone"); phoneApp.id = "ffs-pixel-group";
    group(phoneApp, "This phone", [{ go: "accountability/pixel", icon: "phone", title: "Pixel app", sub: "Pairing with this browser", value: () => state.pixel }]);
    const note = $("ffs-note"); if (note) acc.appendChild(note);
    page("accountability/partner", "Partner lock", "", [dropLabel("partner-box")]);
    page("accountability/messages", "Messages", "Accountability messages", [dropLabel("notify-box")]);
    page("accountability/pixel", "Pixel app", "", [dropLabel("pixel-box")]);
    const pixel = $("pixel-box");
    const syncPixel = () => { phoneApp.hidden = !!(pixel && pixel.hidden); };
    if (pixel) new MutationObserver(syncPixel).observe(pixel, { attributes: true, attributeFilter: ["hidden"] });
    syncPixel();

    // ---- History
    const rep = makeView("report", "History", SUBTITLES.report);
    const rp = document.querySelector('.ffs-sub-panel[data-sub="report"]');
    if (rp) { rp.classList.remove("ffs-sub-panel"); rp.hidden = false; rep.appendChild(rp); }
    // what is happening now: limits, what is blocked, anything else running
    const now = $("rules-today-wrap"); if (now) rep.appendChild(now);

    // ---- Settings
    const set = makeView("settings", "Settings", SUBTITLES.settings);
    const slot = el("div"); slot.id = "ffs-search-slot"; set.appendChild(slot);
    group(block(set, "ai"), "AI", [{ go: "settings/ai", icon: "spark", title: "AI model and key", value: () => { const p = $("ai-provider"); return p ? ({ anthropic: "Anthropic", localfirst: "Local first", local: "Local" })[p.value] || "" : ""; } }]);
    group(block(set, "devices"), "Your devices", [
      { go: "settings/sync", icon: "share", title: "Sync between devices", value: () => state.sync },
      { go: "settings/follow", icon: "web", title: "Follow a web address", sub: "Receive rules, read-only", value: () => state.follow },
      { go: "settings/file", icon: "file", title: "Rules file", sub: "Share with the Mac and Pixel apps" },
      { go: "settings/backup", icon: "box", title: "Backup and restore" }
    ]);
    group(block(set, "browser"), "This browser", [{ go: "settings/look", icon: "eye", title: "Appearance", sub: "Colours, shapes, order of sections" }]);
    group(block(set, "help"), "Help", [
      { go: "settings/manual", icon: "help", title: "Manual", sub: "Every command, with examples" },
      { go: "settings/selftest", icon: "check", title: "Self-test" }
    ]);
    const ver = $("ffs-version"); if (ver) set.appendChild(ver);
    const api = $("apiKey");
    page("settings/ai", "AI model and key", "", [api && api.closest(".ffs-shared")]);
    page("settings/sync", "Sync between devices", "Two-way, on this device", [dropLabel("gist-box")]);
    page("settings/follow", "Follow a web address", "Read-only, on this device", [dropLabel("rules-url-box")]);
    page("settings/file", "Rules file", "focus-rules.json, for all three apps", [dropLabel("share-box")]);
    page("settings/backup", "Backup and restore", "Settings as a file", [dropLabel("backup-box")]);
    page("settings/selftest", "Self-test", "", [dropLabel("selftest-box")]);
    buildLook(makeView("settings/look", "Appearance", "Only this browser"));
    const ref = $("rules-reference");
    const manual = makeView("settings/manual", "Manual", "");
    move(ref, manual);
    if (window.ffsBuildManual) window.ffsBuildManual(manual, ref);

    // every screen says where its sections can be moved
    [["today", todayView], ["rules", rules], ["accountability", acc], ["report", rep], ["settings", set]].forEach(([id, v]) => {
      const b = el("button", "secondary ffs-arrange", "Arrange this page"); b.type = "button";
      b.addEventListener("click", () => { open("settings/look"); setTimeout(() => { const t = document.querySelector('[data-arrange="' + id + '"]'); if (t) t.scrollIntoView({ behavior: "smooth", block: "start" }); }, 60); });
      v.appendChild(b);
    });
    if (globalPanel) globalPanel.hidden = true;
    rulesPanel.hidden = true;
    const top = document.querySelector("body > h1"); if (top) top.hidden = true;
    const intro = document.querySelector("body > p.intro"); if (intro) intro.hidden = true;

    // the main action of a box is filled in, the rest stay quiet
    const MAIN = /^(save|add|apply|sync|save & sync|start|enable|turn on|import|convert|explain|run)\b/i;
    main.querySelectorAll("button:not(.ffs-row)").forEach((b) => { if (MAIN.test((b.textContent || "").trim()) && !b.classList.contains("secondary")) b.classList.add("ffs-primary"); });
    document.body.classList.add("ffs-ui");
    if (window.ffsToday) window.ffsToday.mount(todayBlocks, (id) => { if (!window.ffsGoto(id)) open(id); });
  }

  function duration(v) {
    const s = Number(v);
    if (!v && s !== 0) return "";
    if (!s) return "None";
    if (s % 86400 === 0) return s / 86400 + " d";
    if (s % 3600 === 0) return s / 3600 + " h";
    if (s % 60 === 0) return s / 60 + " min";
    return s + " s";
  }

  // ---------- Appearance
  function choice(label, options, get, set) {
    const d = el("div", "ffs-choice-row"); d.appendChild(el("h3", "ffs-group-h", label));
    const s = el("div", "ffs-seg"); s.setAttribute("role", "group"); s.setAttribute("aria-label", label);
    const paint = () => [].forEach.call(s.children, (b) => { const on = b.dataset.v === get(); b.classList.toggle("on", on); b.setAttribute("aria-pressed", on ? "true" : "false"); });
    options.forEach(([v, text]) => { const b = el("button", "", text); b.type = "button"; b.dataset.v = v; b.addEventListener("click", () => { set(v); paint(); }); s.appendChild(b); });
    paint(); d.appendChild(s); return d;
  }
  function buildLook(v) {
    const set = (k, val) => { prefs[k] = val; save(); look(); };
    
    const theme = document.querySelector(".ffs-theme");
    if (theme) { v.appendChild(el("h3", "ffs-group-h", "Theme")); v.appendChild(theme); }
    v.appendChild(choice("Spacing", [["comfortable", "Comfortable"], ["compact", "Compact"]], () => prefs.density, (x) => set("density", x)));
    v.appendChild(choice("Colour in the rules editor", [["on", "On"], ["off", "Off"]], () => prefs.colour === false ? "off" : "on", (x) => set("colour", x === "on")));
    v.appendChild(choice("Line numbers", [["on", "On"], ["off", "Off"]], () => prefs.lines === false ? "off" : "on", (x) => set("lines", x === "on")));
    v.appendChild(choice("Animations", [["system", "Follow device"], ["reduce", "Off"]], () => prefs.motion, (x) => set("motion", x)));
    v.appendChild(choice("Toolbar button opens", [["popup", "Quick panel"], ["settings", "These settings"]], () => prefs.toolbar, (x) => set("toolbar", x)));
    if (window.ffsLookControls) window.ffsLookControls(v, prefs, set, choice);
  }

  // ---------- every drop-down becomes buttons (short choices) or a short list; the <select> stays underneath
  function dressSelects() {
    document.querySelectorAll("#ffs-main select").forEach((s) => {
      let box = s.nextElementSibling;
      if (!box || !box.classList.contains("ffs-pick")) {
        box = el("div", "ffs-pick"); box.setAttribute("role", "radiogroup");
        const lab = s.id && document.querySelector('label[for="' + s.id + '"]');
        box.setAttribute("aria-label", s.getAttribute("aria-label") || (lab && lab.textContent) || "Choose");
        s.classList.add("ffs-gone"); s.tabIndex = -1; s.setAttribute("aria-hidden", "true");
        s.parentNode.insertBefore(box, s.nextSibling);
      }
      const opts = [].slice.call(s.options);
      const sig = opts.map((o) => o.value + "=" + o.textContent).join("|");
      if (box.dataset.sig !== sig) {
        box.dataset.sig = sig; box.textContent = "";
        const long = opts.length > 4 || opts.reduce((n, o) => n + o.textContent.length, 0) > 40;
        box.classList.toggle("ffs-seg", !long); box.classList.toggle("ffs-list", long);
        opts.forEach((o) => {
          const b = el("button", "", o.textContent); b.type = "button"; b.dataset.v = o.value; b.setAttribute("role", "radio");
          b.addEventListener("click", () => { if (s.value === o.value) return; s.value = o.value; s.dispatchEvent(new Event("change", { bubbles: true })); dressSelects(); });
          box.appendChild(b);
        });
      }
      [].forEach.call(box.children, (b) => { const on = b.dataset.v === s.value; b.classList.toggle("on", on); b.setAttribute("aria-checked", on ? "true" : "false"); });
    });
  }

  // ---------- what the rows say
  const state = { partner: false, notify: false, sync: "", follow: "", pixel: "" };
  async function readState() {
    let L = {}, S = {};
    try { L = await chrome.storage.local.get(["ffs_gist_cfg", "ffs_gist_status", "ffs_rules_url", "ffs_rules_url_status", "ffs_pixel_token", "ffs_pixel_state"]); } catch (e) { /* ignore */ }
    try { S = await chrome.storage.sync.get(["partner", "notify"]); } catch (e) { /* ignore */ }
    const g = L.ffs_gist_cfg || {}, gs = L.ffs_gist_status;
    state.sync = !g.token && !g.id ? "Off" : gs && gs.ok === false ? "Problem" : "On";
    state.follow = !L.ffs_rules_url ? "Off" : (L.ffs_rules_url_status || {}).ok === false ? "Problem" : "On";
    state.partner = !!(S.partner && S.partner.on && S.partner.hash);
    state.notify = !!(S.notify && S.notify.on && S.notify.url);
    const p = L.ffs_pixel_state || {};
    state.pixel = !L.ffs_pixel_token ? "Not paired" : p.link === "ok" ? "Connected" : "Not connected";
    paintRows();
  }
  function paintRows() {
    rows.forEach((r) => {
      if (r.spec.value) { const v = r.spec.value() || ""; r.val.textContent = v; r.val.dataset.v = v; }
      r.sub.hidden = !r.sub.textContent;
    });
    const b = $("rules-changes-badge"), n = b && !b.hidden ? (b.textContent || "").trim() : "";
    const btn = document.querySelector('#ffs-nav .ffs-nav-btn[data-sec="rules"]'); if (!btn) return;
    let tag = btn.querySelector(".ffs-nav-count");
    if (!n) { if (tag) tag.remove(); return; }
    if (!tag) { tag = el("span", "ffs-nav-count"); btn.appendChild(tag); }
    tag.textContent = n; tag.title = n + " waiting";
  }

  // ---------- moving around
  function show(id) {
    if (!view(id)) id = TABS.some((t) => t[0] === id.split("/")[0]) ? id.split("/")[0] : "today";
    active = id;
    const tab = id.split("/")[0];
    document.body.dataset.active = tab; document.body.dataset.view = id;
    document.querySelectorAll(".ffs-view").forEach((v) => { v.hidden = v.dataset.view !== id; });
    document.querySelectorAll("#ffs-nav .ffs-nav-btn").forEach((b) => { const on = b.dataset.sec === tab; b.classList.toggle("active", on); if (on) b.setAttribute("aria-current", "page"); else b.removeAttribute("aria-current"); });
    if (tab === "today" && window.ffsToday) window.ffsToday.refresh();
    if (tab === "report" && typeof renderReport === "function") { try { renderReport(); } catch (e) { /* ignore */ } try { renderToday(); } catch (e) { /* ignore */ } }
    paintRows(); dressSelects();
    window.scrollTo(0, 0);
  }
  // open a view and remember it, so the phone's Back button returns here
  function open(id) {
    if (id === active) { window.scrollTo(0, 0); return; }
    pushed++;
    history.pushState({ ffs: id }, "", "#" + id);
    show(id);
  }
  window.addEventListener("popstate", () => { pushed = Math.max(0, pushed - 1); show((location.hash || "#today").slice(1)); });

  // Go to whichever view holds an element (by element or id) or a view by name.
  window.ffsGoto = function (target) {
    if (typeof target === "string") {
      const alias = { "settings-box-help": "settings/manual", devices: "settings/sync", help: "settings/manual", "simple-panel": "rules" }[target] || target;
      if (view(alias)) { open(alias); return true; }
    }
    const n = typeof target === "string" ? $(target) : target;
    if (!n || !n.closest) return false;
    const v = n.closest(".ffs-view"); if (!v) return false;
    open(v.dataset.view);
    const p = n.closest(".ffs-sub-panel");
    if (p && typeof showRulesSub === "function") showRulesSub(p.dataset.sub);
    return true;
  };

  (async function init() {
    await load();
    build();
    look();
    const h = (location.hash || "").slice(1);
    active = "";
    show(h && view(h) ? h : "today");
    if (typeof showRulesSub === "function") showRulesSub("commands");
    try {
      const o = await chrome.storage.local.get("ffs_open_hash");
      if (o.ffs_open_hash === "waiting") { await chrome.storage.local.remove("ffs_open_hash"); open("rules"); showRulesSub("changes"); }
    } catch (e) { /* ignore */ }
    readState();
    setInterval(() => { dressSelects(); paintRows(); }, 500);
    setInterval(readState, 4000);
    document.body.classList.add("ffs-ready");
  })();
})();
