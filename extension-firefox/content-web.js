// content-web.js — runs on every site, including youtube.com/m.youtube.com/
// reddit.com/old.reddit.com (no longer excluded via the
// manifest — see isDedicatedFilterDomain below for why). Part of Focus
// Filter Suite.
//
// Same behavior as the standalone (blocklist-only) Web Focus Filter, plus
// two additions: allowlist bypasses everything; a hostBlocklist hit blocks
// instantly on the hostname alone (no title needed, no API call), and this
// now runs on YouTube/Reddit too so that check can reach them — but the
// AI title/category classification below is skipped entirely on those two
// domains, deferring to their own dedicated filters instead (which still
// run unchanged on desktop; on Android they're deliberately inert, so
// only the host blocklist reaches YouTube/Reddit there). Everything else
// has its title checked against the AI category blocklist, applied
// uniformly (including search results pages — no special-casing needed
// there). Only difference from the standalone version is where settings
// live (nested under settings.sites.web) and the message type sent to the
// background script (namespaced "ffs-classify-web").

// Everything below is wrapped in a function on purpose. In Firefox every content script of an extension
// shares one global scope per page, and YouTube, Reddit, Instagram and Snapchat pages also load their own
// dedicated script, which declares the same top-level names (DEFAULT_SETTINGS, settings, ...). Without this
// wrapper the second script dies with "Identifier ... has already been declared" and rules such as
// `block reddit.com when 23:00-07:00` are never applied on those four sites.
(function () {
// Once per frame: an extension reload can inject this again into a page that is already open.
if (window.__ffsRan && window.__ffsRan.web) return;
(window.__ffsRan = window.__ffsRan || {}).web = true;
const DEFAULT_SETTINGS = {
  apiKey: "",
  sites: {
    web: {
      blocklist: [],
      allowlist: [],
      hostBlocklist: [],
      toggles: { useContext: true }
    }
  }
};

let settings = JSON.parse(JSON.stringify(DEFAULT_SETTINGS));
let settingsReady = false;
let lastClassifiedKey = null;
let blockOverlayEl = null;
const IN_FRAME = window.top !== window; // inside an <iframe>: only the website rules apply, no AI checks

// ---------- SPA navigation detection (no MutationObserver) ----------

(function patchHistoryForNavigationEvents() {
  const fire = () => document.dispatchEvent(new Event("wff-navigate"));
  const originalPushState = history.pushState;
  const originalReplaceState = history.replaceState;
  history.pushState = function (...args) {
    const result = originalPushState.apply(this, args);
    fire();
    return result;
  };
  history.replaceState = function (...args) {
    const result = originalReplaceState.apply(this, args);
    fire();
    return result;
  };
  window.addEventListener("popstate", fire);
})();

// ---------- Allowlist ----------

function normalizeDomain(entry) {
  return entry
    .trim()
    .toLowerCase()
    .replace(/^[a-z]+:\/\//, "")
    .replace(/\/.*$/, "")
    .replace(/^www\./, "");
}

function isAllowlisted(hostname) {
  const host = hostname.toLowerCase().replace(/^www\./, "");
  return (settings.sites.web.allowlist || []).some((entry) => {
    const e = normalizeDomain(entry);
    if (!e) return false;
    return host === e || host.endsWith("." + e);
  });
}

// ---------- Host blocklist ----------
// A separate, exact-domain blocklist (not the AI category blocklist) —
// no title needed, no API call, blocks purely on hostname. Checked after
// the allowlist (which always wins if a domain is somehow in both) and
// before the AI-based title check, so a hostBlocklist hit can block
// instantly without waiting for the page to render anything.

// ---------- Written rules (rules-text.js) ----------
// Lines in sites.rules.lines, e.g. "block reddit.com when 09:00-17:00 weekdays".
// A matching block/allow decides the page before anything else here; matching
// `check` lines add categories to the page check below.
let textResult = null;
let textRulesCache = { key: null, rules: [] };

function getTextRules() {
  const r = settings.sites && settings.sites.rules;
  const lines = r && Array.isArray(r.lines) ? r.lines : [];
  const key = JSON.stringify(lines);
  if (textRulesCache.key !== key) {
    let rules = [];
    try { rules = typeof FFSRulesText !== "undefined" ? FFSRulesText.parsedRules(lines) : []; } catch (e) { rules = []; }
    textRulesCache = { key, rules };
  }
  return textRulesCache.rules;
}

// Once the written rules are the source of truth (sites.rules.migrated), the old
// Web lists are inert: categories, allowed sites and downtime all come from the rules.
function rulesOnly() {
  return !!(settings.sites && settings.sites.rules && settings.sites.rules.migrated);
}
function ffsApplyWebRules() {
  try {
    if (!rulesOnly() || !settings.sites.web) return;
    settings.sites.web = Object.assign({}, settings.sites.web, { blocklist: [], allowlist: [], timeLimits: [], hostBlocklist: [] });
  } catch (e) { /* keep legacy */ }
}

function downtimeActiveNow() {
  if (rulesOnly()) return false; // the rules' own `downtime` lines are evaluated inside evaluate()
  try {
    const sl = settings.sites && settings.sites.sleep;
    if (!sl || typeof FFSSleep === "undefined") return false;
    return !!FFSSleep.status(Array.isArray(sl.schedules) ? sl.schedules : [], Date.now()).active;
  } catch (e) { return false; }
}

// cb(result or null); reads today's usage first only when a rule needs it.
// The page's search query (q=, search_query=, …), for `block search …` rules.
const QUERY_PARAMS = ["q", "query", "search_query", "p", "text", "k", "s", "search", "keyword", "keywords", "wd", "term", "searchTerm", "searchQuery", "query_text"];
function pageSearchQuery() {
  try {
    const vals = [];
    // ?q=…  and  #q=…  (some sites keep the query after the #), plus /search/<words> style addresses
    [new URLSearchParams(location.search), new URLSearchParams(String(location.hash || "").replace(/^#!?\??/, ""))].forEach((qs) => {
      QUERY_PARAMS.forEach((k) => { const v = qs.get(k); if (v) vals.push(v); });
    });
    const pm = /\/(?:search|results?|find|s|q)\/([^/?#]+)/i.exec(location.pathname || "");
    if (pm) { try { vals.push(decodeURIComponent(pm[1]).replace(/[-_+]/g, " ")); } catch (e) { vals.push(pm[1]); } }
    return vals.join(" ").slice(0, 300);
  } catch (e) { return ""; }
}

// Pages seen through an archive / cache / translate / reader service count as the site they show.
const WRAPPED = (() => { try { return FFSLimits.unwrapProxy(location.hostname, (location.pathname || "/") + (location.search || "")); } catch (e) { return null; } })();
const EFF_HOST = WRAPPED ? WRAPPED.host : location.hostname;
const EFF_PATH = WRAPPED ? WRAPPED.path : location.pathname;

function withTextResult(hostname, cb) {
  const rules = getTextRules();
  if (rules.length === 0) { cb(null); return; }
  let strikes = () => 0;
  let aiRec = null;
  const run = (secs) => {
    let res = null;
    try {
      res = FFSRulesText.evaluate(rules, {
        host: hostname, path: EFF_PATH, now: Date.now(), sleepActive: downtimeActiveNow(),
        usageSeconds: (k) => secs[k] || 0, strikeCount: strikes, categories: [], query: pageSearchQuery(),
        aiOut: FFSLimits.aiOut(aiRec, FFSRulesText.aiBudget(rules), Date.now())
      });
    } catch (e) { res = null; }
    cb(res);
  };
  let needsUsage = false, needsStrikes = false, needsAi = false;
  try { needsUsage = FFSRulesText.usesUsage(rules); needsStrikes = FFSRulesText.usesStrikes(rules); needsAi = FFSRulesText.usesAiOut(rules); } catch (e) { needsUsage = false; }
  if (!needsUsage && !needsStrikes && !needsAi) { run({}); return; }
  try {
    chrome.storage.local.get(["ffs_usage_v1", "ffs_usage_others_v1", "ffs_strikes_v1", "ffs_ai_usage_v1"], (d) => {
      strikes = FFSLimits.strikeCounter(d && d.ffs_strikes_v1, Date.now());
      aiRec = d && d.ffs_ai_usage_v1;
      run(FFSLimits.usageMap(d && d.ffs_usage_v1, Date.now(), d && d.ffs_usage_others_v1));
    });
  } catch (e) { run({}); }
}

// ---------- Sleep "filter mode" ----------
// Downtime normally blocks every site (content-sleep.js). With
// sites.sleep.toggles.blockAllSites off, downtime instead makes THIS filter
// stricter while it's active: extra blocked categories, and optionally
// "allow only the Sleep allowlist". Returns null outside filter-mode downtime.
function sleepFilterState() {
  if (rulesOnly()) return null;
  try {
    const sl = settings.sites && settings.sites.sleep;
    if (!sl || typeof FFSSleep === "undefined") return null;
    if (!sl.toggles || sl.toggles.blockAllSites !== false) return null;
    const st = FFSSleep.status(Array.isArray(sl.schedules) ? sl.schedules : [], Date.now());
    if (!st.active) return null;
    return {
      allowlistOnly: !!sl.toggles.allowlistOnly,
      extra: Array.isArray(sl.webBlocklist) ? sl.webBlocklist : [],
      allow: Array.isArray(sl.webAllowlist) ? sl.webAllowlist : []
    };
  } catch (e) {
    return null;
  }
}

function hostInList(hostname, list) {
  const host = hostname.toLowerCase().replace(/^www\./, "");
  return (list || []).some((entry) => {
    const e = normalizeDomain(entry);
    return !!e && (host === e || host.endsWith("." + e));
  });
}

function isHostBlocked(hostname) {
  const host = hostname.toLowerCase().replace(/^www\./, "");
  return (settings.sites.web.hostBlocklist || []).some((entry) => {
    const e = normalizeDomain(entry);
    if (!e) return false;
    return host === e || host.endsWith("." + e);
  });
}

// YouTube and Reddit have their own dedicated, more capable filters
// (blocklist matching, subreddit-level checks, Shorts handling, etc.) —
// this script runs on those domains too now (it used to be excluded
// entirely via the manifest), but only so the host blocklist above can
// reach them. It deliberately does NOT run its own AI title/category
// classification on these domains, to avoid duplicating — and
// potentially conflicting with — whatever the dedicated filter is
// already doing (or, on Android, deliberately not doing — see
// content-youtube.js/content-reddit.js). If you want YouTube or Reddit
// blocked outright regardless of platform, add them to the "Blocked
// websites" list above; that still works fully, on both desktop and
// Android, since it's checked before this exclusion applies.
function isDedicatedFilterDomain(hostname) {
  const host = hostname.toLowerCase().replace(/^www\./, "");
  return (
    host === "youtube.com" ||
    host.endsWith(".youtube.com") ||
    host === "reddit.com" ||
    host.endsWith(".reddit.com")
  );
}

// ---------- Block overlay ----------

let scrollBlockActive = false; // a scroll limit was hit: other checks must not remove its block screen
function clearBlockOverlay() {
  if (scrollBlockActive) return;
  document.documentElement.classList.remove("wff-blocked");
  if (blockOverlayEl) {
    blockOverlayEl.remove();
    blockOverlayEl = null;
  }
}

// One strike each time a block screen appears for a page (once per address, so a reload counts again).
let lastStrikeHref = null;
function reportStrike() {
  if (IN_FRAME) return; // a blocked embed is not a visit: only the page you opened counts
  try {
    if (lastStrikeHref === location.href) return;
    lastStrikeHref = location.href;
    chrome.runtime.sendMessage({ type: "ffs-strike", host: EFF_HOST, href: location.href }, () => { void chrome.runtime.lastError; });
  } catch (e) { /* extension reloaded */ }
}

// `block … dry`: nothing is blocked, but each match is counted so the Report can show what the rule would have done.
let lastDryHref = null;
function reportDry(tr) {
  try {
    if (!tr || !tr.dry || !tr.dry.length || lastDryHref === location.href) return;
    lastDryHref = location.href;
    chrome.runtime.sendMessage({ type: "ffs-dry", host: EFF_HOST, rules: tr.dry.map((d) => d.rule) }, () => { void chrome.runtime.lastError; });
  } catch (e) { /* extension reloaded */ }
}

// While this phone is paired with the Pixel app, a visible page nudges the background every 5 s so the heartbeat
// can't lapse if the browser puts the background page to sleep. Pages on a computer are told "not active" once and stop.
let pixelPingOn = false;
function startPixelPing() {
  if (pixelPingOn) return;
  pixelPingOn = true;
  const ping = () => {
    if (document.hidden) return;
    try {
      chrome.runtime.sendMessage({ type: "ffs-pixel-ping" }, (r) => {
        void chrome.runtime.lastError;
        if (!r || !r.active) { clearInterval(t); pixelPingOn = false; }
      });
    } catch (e) { clearInterval(t); }
  };
  const t = setInterval(ping, 5000);
  ping();
}

// `ask SITE [pause 10s] [every 30m]`: before the page, a screen asks what you are here to do.
// The answer is kept (Report > "What you said you were here for"); after `every` minutes it asks again.
let askState = null;
function startAsk(tr) {
  try {
    const rules = tr && tr.asks ? tr.asks : [];
    if (askState) { askState.rules = rules; if (!rules.length) closeAsk(); return; }
    if (!rules.length) return;
    askState = { rules, el: null, timer: null, answer: null, until: 0, asking: false };
    askCheck(false);
    document.addEventListener("visibilitychange", () => { if (!document.hidden && askState && askState.until && Date.now() >= askState.until) askCheck(true); });
  } catch (e) { /* ignore */ }
}
function closeAsk() {
  if (!askState) return;
  if (askState.el) { try { askState.el.remove(); } catch (e) { /* ignore */ } askState.el = null; }
  document.documentElement.classList.remove("wff-asking");
  if (askState.timer) clearTimeout(askState.timer);
  askState.asking = false;
}
function askCheck(again) {
  const a = askState && askState.rules[0];
  if (!a || askState.asking) return;
  // The page stays hidden until the answer is known; a check that fails or doesn't answer asks (never lets through).
  document.documentElement.classList.add("wff-asking");
  let done = false;
  const finish = (r) => {
    if (done) return; done = true;
    clearTimeout(t);
    if (!askState) { document.documentElement.classList.remove("wff-asking"); return; }
    if (r && r.ok && r.until > Date.now()) { document.documentElement.classList.remove("wff-asking"); askState.answer = r.text || null; scheduleAsk(r.until); return; }
    showAsk(a, again, r && r.text);
  };
  const t = setTimeout(() => finish(null), 5000);
  try {
    chrome.runtime.sendMessage({ type: "ffs-ask-check", host: a.site }, (r) => {
      void chrome.runtime.lastError;
      finish(r);
    });
  } catch (e) { finish(null); }
}
function scheduleAsk(until) {
  askState.until = until;
  if (askState.timer) clearTimeout(askState.timer);
  askState.timer = setTimeout(() => { if (askState) askCheck(true); }, Math.max(1000, until - Date.now()) + 50);
}
function showAsk(a, again, previous) {
  if (!askState || askState.asking) return;
  askState.asking = true;
  document.documentElement.classList.add("wff-asking");
  pauseMedia();
  const mk = (tag, css, text) => { const n = document.createElement(tag); if (css) n.setAttribute("style", css); if (text) n.textContent = text; return n; };
  const el = mk("div", "position:fixed !important;inset:0 !important;z-index:2147483647 !important;display:flex !important;opacity:1 !important;visibility:visible !important;pointer-events:auto !important;align-items:center;justify-content:center;background:#111113 !important;color:#fff;font:16px/1.5 system-ui,sans-serif;");
  el.id = "ffs-ask-overlay";
  const box = mk("div", "max-width:460px;width:calc(100% - 40px);text-align:center;");
  box.appendChild(mk("div", "font-size:13px;color:#a4a4ab;margin-bottom:8px", a.site));
  box.appendChild(mk("div", "font-size:22px;font-weight:600;margin-bottom:6px", again ? "Still here? What are you doing now?" : "What are you here to do?"));
  if (again && previous) box.appendChild(mk("div", "font-size:14px;opacity:.75;margin-bottom:10px", "Last time you said: \u201c" + previous + "\u201d"));
  const inp = mk("input", "box-sizing:border-box;width:100%;padding:11px 12px;border-radius:10px;border:1px solid #35353a;background:#1f1f22;color:#fff;font:inherit;margin:10px 0");
  inp.type = "text"; inp.maxLength = 140; inp.placeholder = "e.g. watch the lecture on integration, check one message";
  box.appendChild(inp);
  const go = mk("button", "padding:10px 18px;border-radius:10px;border:0;background:#4a9cff;color:#000;font:inherit;cursor:pointer;margin:4px");
  const leave = mk("button", "padding:10px 18px;border-radius:10px;border:1px solid #35353a;background:transparent;color:#fff;font:inherit;cursor:pointer;margin:4px", "Actually, leave");
  const hint = mk("div", "font-size:13px;opacity:.65;margin-top:8px");
  box.appendChild(go); box.appendChild(leave); box.appendChild(hint);
  el.appendChild(box);
  askState.el = el;
  (document.documentElement || document.body).appendChild(el);
  let left = a.pause;
  const ready = () => inp.value.trim().length >= 6 && !/^(.)\1+$/.test(inp.value.trim().replace(/\s/g, ""));
  const refresh = () => {
    const ok = left <= 0 && ready();
    go.disabled = !ok; go.style.opacity = ok ? "1" : ".45";
    go.textContent = left > 0 ? "Wait " + left + "s\u2026" : "Go on";
    hint.textContent = left > 0 ? "Take a breath first." : ready() ? "" : "Say what you're here for (a few words).";
  };
  refresh();
  const tick = setInterval(() => { if (left > 0) { left--; } refresh(); if (left <= 0) clearInterval(tick); }, 1000);
  inp.addEventListener("input", refresh);
  inp.addEventListener("keydown", (ev) => { if (ev.key === "Enter" && !go.disabled) go.click(); });
  setTimeout(() => { try { inp.focus(); } catch (e) { /* ignore */ } }, 50);
  go.addEventListener("click", () => {
    if (go.disabled) return;
    const text = inp.value.trim();
    try {
      chrome.runtime.sendMessage({ type: "ffs-ask-answer", host: a.site, text, every: a.every, rule: a.rule }, (r) => {
        void chrome.runtime.lastError;
        // Not saved (background asleep or the answer refused): stay on the question, never open the page anyway.
        if (!r || !r.ok) { hint.textContent = "Couldn't save your answer. Try again."; return; }
        clearInterval(tick);
        closeAsk();
        if (askState) { askState.answer = text; scheduleAsk(r.until || Date.now() + a.every * 60000); }
      });
    } catch (e) { hint.textContent = "Couldn't save your answer. Reload the page and try again."; }
  });
  leave.addEventListener("click", () => {
    try { chrome.runtime.sendMessage({ type: "ffs-ask-leave", host: a.site, rule: a.rule }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ }
    if (history.length > 1) history.back(); else location.replace("about:blank");
    setTimeout(() => { try { location.replace("about:blank"); } catch (e) { /* ignore */ } }, 400);
  });
  // The screen can't simply be deleted from the page: put it back.
  const guard = new MutationObserver(() => {
    if (!askState || !askState.asking) { guard.disconnect(); return; }
    if (!el.isConnected || !document.documentElement.classList.contains("wff-asking")) {
      document.documentElement.classList.add("wff-asking");
      (document.documentElement || document.body).appendChild(el);
    }
  });
  guard.observe(document.documentElement, { childList: true, subtree: false, attributes: true, attributeFilter: ["class"] });
}

// `scroll SITE N screens [per visit]`: counts how far the page is scrolled down (in screen heights).
let scrollWatch = null;
function startScrollWatch(tr) {
  try {
    const rules = tr && tr.scrolls ? tr.scrolls : [];
    if (scrollWatch) { scrollWatch.rules = rules; return; }
    if (!rules.length) return;
    const w = { rules, visit: 0, pending: 0, lastY: window.scrollY, day: 0, timer: null, recheck: null };
    scrollWatch = w;
    const check = () => {
      const hit = w.rules.filter((r) => (r.per === "visit" ? w.visit : w.day + w.pending) >= r.screens)[0];
      if (hit) {
        scrollBlockActive = true;
        showBlockOverlay(hit.message || `You've scrolled ${hit.screens} screens ${hit.per === "visit" ? "on this visit" : "today"} on ${EFF_HOST}. That's your scroll limit.`, hit.rule);
      }
    };
    const flush = () => {
      w.timer = null;
      const add = w.pending; w.pending = 0;
      try {
        chrome.runtime.sendMessage({ type: "ffs-scroll", host: (w.rules[0] && w.rules[0].site) || EFF_HOST, screens: add }, (r) => { void chrome.runtime.lastError; if (r && typeof r.total === "number") { w.day = r.total; check(); } });
      } catch (e) { /* extension reloaded */ }
    };
    w.recheck = () => { if (scrollBlockActive && !blockOverlayEl) check(); };
    // capture phase: scrolling inside a page's own scroll box (feeds that don't scroll the window) counts too
    const tops = new WeakMap();
    window.addEventListener("scroll", (ev) => {
      let dy = 0;
      const t = ev.target;
      if (!t || t === document || t === document.documentElement || t === document.body) { const y = window.scrollY; dy = y - w.lastY; w.lastY = y; }
      else if (typeof t.scrollTop === "number") { const prev = tops.has(t) ? tops.get(t) : t.scrollTop; dy = t.scrollTop - prev; tops.set(t, t.scrollTop); }
      if (dy <= 0 || blockOverlayEl) return;
      const s = dy / Math.max(300, window.innerHeight);
      w.visit += s; w.pending += s;
      check();
      if (!w.timer) w.timer = setTimeout(flush, 2000);
    }, { passive: true, capture: true });
    flush(); // learn today's total right away, so a reload can't dodge the limit
  } catch (e) { /* ignore */ }
}

function pauseMedia() {
  document.querySelectorAll("video, audio").forEach((el) => {
    try { if (!el.paused) el.pause(); } catch (e) { /* ignore */ }
  });
}

// True while the block screen is really covering the page (not removed, hidden, shrunk or made see-through).
function overlayIntact() {
  try {
    const el = blockOverlayEl;
    if (!el || !el.isConnected) return false;
    if (!document.documentElement.classList.contains("wff-blocked")) return false;
    const cs = getComputedStyle(el);
    if (cs.display === "none" || cs.visibility !== "visible" || parseFloat(cs.opacity) < 0.9 || cs.position !== "fixed" || cs.pointerEvents === "none") return false;
    const r = el.getBoundingClientRect();
    return r.width >= window.innerWidth * 0.95 && r.height >= window.innerHeight * 0.95;
  } catch (e) { return true; }
}

// The block screen (SUITE-SPEC.md §8), the same on all three apps: the suite's dark background (pure black if chosen
// under Look), centred: the site's icon, "X is blocked", the reason, the time left, Go back (primary) and Why, and one
// quiet link "Ask for more time", a loosening request that waits the delay like any other (background.js).
function showBlockOverlay(message, ruleNote) {
  document.documentElement.classList.add("wff-blocked");
  pauseMedia();

  if (blockOverlayEl) return;
  reportStrike();

  const host = (typeof EFF_HOST === "string" && EFF_HOST ? EFF_HOST : location.hostname).replace(/^www\./, "");
  const overlay = document.createElement("div");
  overlay.id = "wff-block-overlay";
  overlay.setAttribute("role", "alertdialog"); // screen readers announce the block screen and its title
  overlay.setAttribute("aria-modal", "true");
  overlay.setAttribute("aria-labelledby", "wff-block-title");
  overlay.style.cssText = "position:fixed !important;inset:0 !important;z-index:2147483647 !important;display:flex !important;opacity:1 !important;visibility:visible !important;pointer-events:auto !important;background:#111113 !important;color:#f4f4f6;align-items:center;justify-content:center;text-align:center;padding:24px;box-sizing:border-box;";
  const mk = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  const inner = mk("div", "wff-block-inner");
  const icon = mk("div", "wff-block-icon", (host.charAt(0) || "?").toUpperCase());
  try {
    const img = document.createElement("img");
    img.alt = ""; img.referrerPolicy = "no-referrer";
    img.addEventListener("load", () => { if (img.naturalWidth > 1) { icon.textContent = ""; icon.appendChild(img); } });
    img.src = "https://" + host + "/favicon.ico";
  } catch (e) { /* the letter stays */ }
  const title = mk("div", "wff-block-title", host + " is blocked"); title.id = "wff-block-title";
  const sub = mk("div", "wff-block-sub", message);
  const left = mk("div", "wff-block-left");
  left.hidden = true;
  const row = mk("div", "wff-block-row");
  const backBtn = mk("button", "wff-primary", "Go back"); backBtn.id = "wff-block-back"; backBtn.type = "button";
  const whyBtn = mk("button", "wff-secondary", "Why"); whyBtn.type = "button"; whyBtn.setAttribute("aria-expanded", "false");
  row.append(backBtn, whyBtn);
  const why = mk("div", "wff-block-why"); why.hidden = true;
  if (ruleNote) {
    const note = mk("div", "wff-block-rule", "The rule: " + ruleNote);
    why.append(note);
  }
  const ask = mk("button", "wff-block-ask", "Ask for more time"); ask.type = "button";
  const askNote = mk("div", "wff-block-asknote");
  inner.append(icon, title, sub, left, row, why, ask, askNote);
  overlay.appendChild(inner);
  (document.body || document.documentElement).appendChild(overlay);
  blockOverlayEl = overlay;
  try { FFSLook.blockLook((k) => { overlay.style.setProperty("background", k.bg, "important"); overlay.style.setProperty("--ffs-accent", k.accent); overlay.style.setProperty("--ffs-on-accent", k.onAccent); }); } catch (e) { /* defaults */ }
  if (typeof ffsBlockDetails === "function") ffsBlockDetails(why, ruleNote, null, left);

  backBtn.addEventListener("click", () => { history.back(); });
  whyBtn.addEventListener("click", () => { why.hidden = !why.hidden; whyBtn.setAttribute("aria-expanded", String(!why.hidden)); });
  ask.addEventListener("click", () => {
    ask.disabled = true;
    safeSendMessage({ type: "ffs-more-time" }, (r) => {
      askNote.textContent = (r && r.msg) || "Couldn't ask. Open the settings to change your rules.";
      if (!(r && r.ok)) ask.disabled = false;
    });
  });
}

// ---------- Classification ----------

function safeSendMessage(message, callback) {
  try {
    if (!chrome || !chrome.runtime || !chrome.runtime.id) {
      callback(null);
      return;
    }
    chrome.runtime.sendMessage(message, (response) => {
      if (chrome.runtime.lastError) {
        callback(null);
        return;
      }
      callback(response);
    });
  } catch (err) {
    callback(null);
  }
}

// ---------- Extra context for the AI check (toggle: useContext) ----------
// The title alone is often vague ("Home", "Online tool"). With the toggle on
// (default), the check also gets the URL path and a short excerpt of the
// page's text, so a downloader site or a search for one is recognised even
// when the title doesn't say so.
//   * URL: the path, plus only well-known search parameters (q, query, …) —
//     never other query-string values, which can carry tokens or ids.
//   * Text: meta description + first headings, falling back to the first few
//     hundred characters of the page. Skipped entirely on pages that have a
//     password field (logins). Allowlist a domain to exempt it from
//     everything here.
const WEB_SEARCH_PARAMS = ["q", "query", "search", "search_query", "text", "keyword", "keywords", "k", "wd", "p", "s", "term", "searchTerm"];
const WEB_SNIPPET_MAX_CHARS = 500;

function contextEnabled() {
  const t = settings.sites.web.toggles;
  return !t || t.useContext !== false;
}

function pageUrlPath() {
  let out = EFF_PATH || "/";
  try {
    const qs = new URLSearchParams(WRAPPED ? "" : location.search);
    const terms = [];
    WEB_SEARCH_PARAMS.forEach((k) => {
      const v = qs.get(k);
      if (v) terms.push(k + "=" + v.slice(0, 120));
    });
    if (terms.length) out += "?" + terms.join("&");
  } catch (e) { /* ignore */ }
  return out.slice(0, 240);
}

// The page as the check sees it: title (with fallbacks) and a short excerpt (check-core.js decides the shape).
function pageFacts() {
  const q = (sel) => { try { const n = document.querySelector(sel); return n ? (n.content || "") : ""; } catch (e) { return ""; } };
  const f = { host: EFF_HOST, path: EFF_PATH, title: document.title, ogTitle: q('meta[property="og:title"]') };
  try {
    if (!document.querySelector('input[type="password"]')) { // logins: no page text at all
      f.meta = q('meta[name="description"], meta[property="og:description"]');
      f.siteName = q('meta[property="og:site_name"]');
      f.appName = q('meta[name="application-name"]');
      f.generator = q('meta[name="generator"]');
      f.h1s = Array.from(document.querySelectorAll("h1, h2")).slice(0, 3).map((h) => h.textContent || "");
      const root = document.body && (document.querySelector("main, article, [role=main]") || document.body);
      f.body = root ? (root.innerText || "") .slice(0, 2000) : "";
    }
  } catch (e) { /* title only */ }
  try { return FFSCheck.pageFacts(f, WEB_SNIPPET_MAX_CHARS); } catch (e) { return { title: String(document.title || "").trim(), snippet: null }; }
}

// Page text isn't there yet at document_start, so wait for the DOM (with a
// cap so a slow page can't stall the check indefinitely).
function whenDomReady(cb) {
  if (document.readyState !== "loading") { cb(); return; }
  let done = false;
  const go = () => { if (!done) { done = true; cb(); } };
  document.addEventListener("DOMContentLoaded", go, { once: true });
  setTimeout(go, 2500);
}

function effectiveBlocklist() {
  const base = settings.sites.web.blocklist || [];
  const sf = sleepFilterState();
  let out = base;
  if (sf && sf.extra.length) out = out.concat(sf.extra.filter((x) => out.indexOf(x) === -1));
  if (textResult && textResult.checks && textResult.checks.length) out = out.concat(textResult.checks.filter((x) => out.indexOf(x) === -1));
  return out;
}

let checkRetry = null; // a check no AI could answer is asked again a little later (a model starting up, a network blip)
function classifyPageTitle(hostname, attempt) {
  // A title can come late. Wait up to 3 s for one; after that the page is still checked, by its heading or address.
  if (!(document.title || "").trim() && attempt < 6) {
    setTimeout(() => classifyPageTitle(hostname, attempt + 1), 500);
    return;
  }

  const withContext = contextEnabled();
  const run = () => {
    const facts = pageFacts();
    const title = facts.title;
    const urlPath = withContext ? pageUrlPath() : null;
    const key = hostname.toLowerCase() + "::" + title.toLowerCase() + "::" + (urlPath || "") + "::" + effectiveBlocklist().join(",");
    if (key === lastClassifiedKey) return;
    lastClassifiedKey = key;
    clearBlockOverlay();
    if (checkRetry) { clearTimeout(checkRetry.t); checkRetry = checkRetry.key === key ? checkRetry : null; }

    safeSendMessage(
      {
        type: "ffs-classify-web",
        hostname,
        title,
        urlPath,
        snippet: withContext ? facts.snippet : (facts.site ? "Site: " + facts.site : null),
        blocklist: effectiveBlocklist(),
        allowed: (textResult && textResult.allows) || [],
        filters: (textResult && textResult.checkFilters) || null,
        apiKey: settings.apiKey
      },
      (response) => {
        if (lastClassifiedKey !== key) return;
        const blocked = response ? response.blocked === true : false;
        if (blocked) {
          checkRetry = null;
          const cat = response && response.category;
          let rules = (textResult && textResult.checkRules) || [];
          if (cat) rules = rules.filter((r) => String(r).toLowerCase().indexOf(String(cat).toLowerCase()) !== -1);
          else if (rules.length > 1) rules = []; // couldn't tell which one: say nothing rather than list them all
          showBlockOverlay((cat ? `${hostname} matched your blocked category "${cat}".` : `${hostname} matched something on your blocked list.`) + (response && response.why ? ` Why: ${response.why}.` : ""), rules.length ? rules.join("  |  ") : null);
        } else if (!response || response.unanswered) {
          // No answer (the background was asleep, the AI failed): try again at 5 s, 20 s and 60 s.
          const tries = checkRetry && checkRetry.key === key ? checkRetry.tries + 1 : 1;
          if (tries <= 3) {
            checkRetry = { key, tries, t: setTimeout(() => { if (lastClassifiedKey === key) { lastClassifiedKey = null; classifyPageTitle(hostname, 6); } }, [5000, 20000, 60000][tries - 1]) };
          }
        } else checkRetry = null;
      }
    );
  };
  if (withContext) whenDomReady(run); else run();
}

function classifyIfNeeded(attempt) {
  if (!settingsReady) {
    if (attempt < 4) setTimeout(() => classifyIfNeeded(attempt + 1), 400);
    return;
  }
  withTextResult(EFF_HOST, (tr) => {
    textResult = tr;
    if (!IN_FRAME) { reportDry(tr); startScrollWatch(tr); startAsk(tr); startPixelPing(); }
    classifyBody(attempt);
  });
}

// ---------- Named session (session-core.js): its own blocks, paused during a break ----------
let sessionSt = null;
try {
  chrome.storage.local.get(FFSSession.KEY, (o) => { sessionSt = (o && o[FFSSession.KEY]) || null; if (settingsReady) { lastClassifiedKey = null; onNewPage(); } });
  chrome.storage.onChanged.addListener((ch, area) => {
    if (area !== "local" || !ch[FFSSession.KEY]) return;
    sessionSt = ch[FFSSession.KEY].newValue || null;
    if (settingsReady) { lastClassifiedKey = null; clearBlockOverlay(); onNewPage(); }
  });
} catch (e) { /* no session here */ }
function sessionBlock() {
  try { return sessionSt ? FFSSession.blocks(sessionSt, EFF_HOST, EFF_PATH, Date.now(), FFSLimits) : null; } catch (e) { return null; }
}
function sessionSig() {
  try { const ph = FFSSession.phase(sessionSt, Date.now()); return ph.on + "|" + ph.onBreak; } catch (e) { return ""; }
}

function classifyBody(attempt) {
  const hostname = EFF_HOST;

  // A single-page site can re-render and wipe our block screen. Notice that and put it back.
  if (blockOverlayEl && !blockOverlayEl.isConnected) {
    blockOverlayEl = null;
    lastClassifiedKey = null;
    if (scrollWatch && scrollWatch.recheck) scrollWatch.recheck();
  }

  const sb = sessionBlock();
  if (sb) {
    const key = "session:" + hostname.toLowerCase() + "::" + sb.rule;
    if (key === lastClassifiedKey) return;
    lastClassifiedKey = key;
    showBlockOverlay(sb.message, sb.rule);
    return;
  }

  if (textResult && textResult.decision) {
    if (textResult.decision.type === "allow") {
      clearBlockOverlay();
      lastClassifiedKey = null;
      return;
    }
    const key = "textrule:" + hostname.toLowerCase() + "::" + textResult.decision.rule;
    if (key === lastClassifiedKey) return;
    lastClassifiedKey = key;
    showBlockOverlay(textResult.decision.message || "One of your rules covers this page.", textResult.decision.rule);
    return;
  }

  if (IN_FRAME) return; // a blocked site can't hide in a frame, but frames are never AI-checked

  const sf = sleepFilterState();

  if (sf && sf.allowlistOnly) {
    // Downtime, allowlist-only: only the Sleep allowlist may be used (the
    // normal allowlist doesn't apply), and everything else is blocked.
    if (hostInList(hostname, sf.allow)) {
      clearBlockOverlay();
      lastClassifiedKey = null;
      return;
    }
    const key = "sleepallow:" + hostname.toLowerCase();
    if (key === lastClassifiedKey) return;
    lastClassifiedKey = key;
    showBlockOverlay(`Downtime: ${hostname} isn't on your Sleep allowlist.`);
    return;
  }

  if (isAllowlisted(hostname)) {
    clearBlockOverlay();
    lastClassifiedKey = null;
    return;
  }

  if (isHostBlocked(hostname)) {
    const key = "hostblock:" + hostname.toLowerCase();
    if (key === lastClassifiedKey) return;
    lastClassifiedKey = key;
    showBlockOverlay("It is on your blocked websites list.");
    return;
  }

  if (!WRAPPED && isDedicatedFilterDomain(hostname)) {
    // Not host-blocked, and this is YouTube/Reddit's own territory —
    // leave it alone entirely and let the dedicated filter (or, on
    // Android, the deliberate absence of one) handle it.
    clearBlockOverlay();
    lastClassifiedKey = null;
    return;
  }

  classifyPageTitle(hostname, 0);
}

function onNewPage() {
  classifyIfNeeded(0);
}

// Fallback net: same reasoning as the Instagram/Reddit versions of this
// — if a site's SPA navigation (most relevant here since this script now
// also runs on YouTube/Reddit's own domains, to reach the host blocklist)
// doesn't go through pushState/replaceState/popstate, the patch above
// never fires and a stuck state (including a hostBlocklist match not
// getting caught until the next hard reload) could persist. Cheap
// pathname comparison, not a DOM scan.
let lastKnownPathname = location.pathname + location.search;
setInterval(() => {
  if (location.pathname + location.search !== lastKnownPathname) {
    lastKnownPathname = location.pathname + location.search;
    onNewPage();
  } else if (blockOverlayEl && settingsReady && (!blockOverlayEl.isConnected || !overlayIntact())) {
    // the site re-rendered, or someone removed / hid our block screen (developer tools): put it back
    try { blockOverlayEl.remove(); } catch (e) { /* ignore */ }
    blockOverlayEl = null;
    lastClassifiedKey = null;
    onNewPage();
  }
  if (blockOverlayEl) pauseMedia();
}, 500);

// Downtime starting or ending changes what this filter should do; re-check
// when that flips, without waiting for a navigation.
let lastSleepFilterOn = null;
let lastTextSig = null;
setInterval(() => {
  if (!settingsReady) return;
  const on = !!sleepFilterState() + "|" + sessionSig(); // downtime or a session (or its break) starting or ending
  if (lastSleepFilterOn !== null && on !== lastSleepFilterOn) {
    lastClassifiedKey = null;
    clearBlockOverlay();
    onNewPage();
  }
  lastSleepFilterOn = on;
  // Written rules can depend on the clock, downtime and today's usage.
  if (getTextRules().length) {
    withTextResult(EFF_HOST, (tr) => {
      const sig = JSON.stringify(tr ? [tr.decision, tr.checks] : null);
      if (lastTextSig !== null && sig !== lastTextSig) {
        lastClassifiedKey = null;
        clearBlockOverlay();
        onNewPage();
      }
      lastTextSig = sig;
    });
  }
}, 15000);

try {
  chrome.storage.sync.get(DEFAULT_SETTINGS, (stored) => {
    settings = JSON.parse(JSON.stringify({ ...DEFAULT_SETTINGS, ...stored }));
    ffsApplyWebRules();
    settingsReady = true;
    if (!IN_FRAME) safeSendMessage({ type: "ffs-sweep-nudge" }, () => {}); // once per tab, not once per embed
    onNewPage();
  });

  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== "sync") return;
    for (const key of Object.keys(changes)) {
      settings[key] = changes[key].newValue;
    }
    if (changes.sites) ffsApplyWebRules();
    lastClassifiedKey = null;
    onNewPage();
  });
} catch (err) {
  // Extension context already invalid at load — nothing to do; a page
  // refresh will pick up the new script.
}

document.addEventListener("wff-navigate", onNewPage);
})();
