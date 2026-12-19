// content-timelimit.js — daily time limits per website. Runs on every site
// (after limits-core.js, which supplies FFSLimits).
//
// If the page (host + path) matches a limit in sites.web.timeLimits — a whole
// site, or a section such as instagram.com/reels — this reports the
// seconds you actually spend on it to the background page (which owns the
// counter) and covers the page with a block screen once today's allowance is
// used up. Time only counts while the tab is visible AND you're really using
// it: window focused (or media playing) and some mouse/keyboard/touch activity
// in the last two minutes (or media playing), so a forgotten open tab doesn't
// eat your allowance.
//
// Honest limits: like the Sleep block screen, this is a commitment device — it
// can't cover browser-internal pages, a determined person can remove the block
// screen in developer tools, and the count is per device. The allowance resets
// at local midnight.

(function () {
  "use strict";

  if (typeof FFSLimits === "undefined") return;
  if (window.top !== window) return; // top-level pages only

  const WRAPPED = (() => { try { return FFSLimits.unwrapProxy(location.hostname, (location.pathname || "/") + (location.search || "")); } catch (e) { return null; } })();
  const HOST = WRAPPED ? WRAPPED.host : location.hostname;
  const IDLE_MS = 120000;
  const TICK_MS = 5000;
  const BLOCKED_TICK_MS = 10000;

  let hostLimits = []; // limits for this host (any path); which ones apply depends on the current path
  let lastPath = location.pathname;
  let pathTimer = null;
  let lastInput = Date.now();
  let lastTick = Date.now();
  let timer = null;
  let engaged = false;
  let host = null;
  let subEl = null;
  let countdownEl = null;
  let titleEl = null;
  let ruleEl = null;
  let lastInfo = null;
  let mo = null;
  let moRoot = null;
  const inertTouched = [];

  // ---------- Is the person really here? ----------

  ["mousemove", "mousedown", "keydown", "scroll", "wheel", "touchstart", "touchmove", "pointerdown", "click"].forEach((ev) => {
    window.addEventListener(ev, () => { lastInput = Date.now(); }, { capture: true, passive: true });
  });

  function mediaPlaying() {
    try {
      return Array.from(document.querySelectorAll("video, audio")).some((m) => !m.paused && !m.ended && m.readyState > 2);
    } catch (e) { return false; }
  }

  function isActive() {
    if (document.visibilityState !== "visible") return false;
    const playing = mediaPlaying();
    const focused = typeof document.hasFocus === "function" ? document.hasFocus() : true;
    if (!focused && !playing) return false;
    return playing || Date.now() - lastInput < IDLE_MS;
  }

  // ---------- Block screen (closed shadow root, set with CSSOM) ----------

  function el(tag, css, text) {
    const e = document.createElement(tag);
    if (css) e.style.cssText = css;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function buildOverlay() {
    host = document.createElement("div");
    host.setAttribute("data-ffs-limit", "1");
    const hostStyle = {
      all: "initial", position: "fixed", top: "0", left: "0", right: "0", bottom: "0",
      width: "100vw", height: "100vh", "z-index": "2147483647", display: "block",
      visibility: "visible", opacity: "1", transform: "none", filter: "none",
      "clip-path": "none", "pointer-events": "auto"
    };
    Object.keys(hostStyle).forEach((p) => host.style.setProperty(p, hostStyle[p], "important"));
    const root = host.attachShadow({ mode: "closed" });
    const wrap = el(
      "div",
      "position:absolute;inset:0;background:#111113;color:#f4f4f6;display:flex;flex-direction:column;" +
        "align-items:center;justify-content:center;text-align:center;padding:24px;box-sizing:border-box;" +
        "font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;visibility:visible;opacity:1;"
    );
    titleEl = el("div", "font-size:17px;font-weight:600;margin-bottom:10px;", "Daily limit reached");
    wrap.appendChild(titleEl);
    ruleEl = el("div", "font-size:12px;color:rgba(255,255,255,.45);margin-top:8px;max-width:420px;word-break:break-word;");
    subEl = el("div", "font-size:15px;color:#a4a4ab;line-height:1.45;max-width:420px;");
    countdownEl = el("div", "font-size:28px;font-weight:600;font-variant-numeric:tabular-nums;line-height:1.2;margin-bottom:10px;");
    const back = el(
      "button",
      "margin-top:22px;min-height:40px;padding:8px 18px;border-radius:10px;border:0;background:var(--ffs-accent,#4a9cff);color:var(--ffs-on-accent,#000);font-size:15px;font-weight:600;cursor:pointer;",
      "Go back"
    );
    back.type = "button";
    back.addEventListener("click", () => { try { history.back(); } catch (e) { /* ignore */ } });
    const foot = el(
      "div",
      "font-size:11px;color:rgba(255,255,255,.35);margin-top:28px;max-width:360px;line-height:1.5;",
      "Focus Filter Suite · Time limits. Raising or removing a limit is delayed by your Limits delay."
    );
    [countdownEl, subEl, ruleEl, back, foot].forEach((n) => wrap.appendChild(n));
    root.appendChild(wrap);
    try { FFSLook.blockLook((k) => { wrap.style.background = k.bg; wrap.style.setProperty("--ffs-accent", k.accent); wrap.style.setProperty("--ffs-on-accent", k.onAccent); }); } catch (e) { /* suite dark */ }
    setInterval(() => { if (host && host.isConnected) updateText(); }, 1000); // keeps the countdown live
  }

  function ensureOverlay() {
    if (host && host.isConnected) return;
    if (!document.documentElement) return;
    if (!host) buildOverlay();
    document.documentElement.appendChild(host);
  }

  function msUntilMidnight() {
    const d = new Date(Date.now());
    d.setHours(24, 0, 0, 0);
    return d.getTime() - Date.now();
  }

  function msUntilMonday() {
    const d = new Date(Date.now());
    d.setHours(24, 0, 0, 0);
    while (d.getDay() !== 1) d.setDate(d.getDate() + 1);
    return d.getTime() - Date.now();
  }

  function formatDuration(ms) { return FFSFormat.left(ms); }
  function clockText(ms) { return FFSFormat.dur(Math.ceil(Math.max(0, ms) / 1000)); }

  function updateText() {
    if (!subEl || !lastInfo) return;
    const weekly = lastInfo.period === "week";
    const label = String(lastInfo.label || "").replace(/ \(weekly\)$/, "");
    if (titleEl) titleEl.textContent = weekly ? "Weekly limit reached" : "Daily limit reached";
    subEl.textContent = "You’ve used your " + lastInfo.minutes + " min of " + label + (weekly ? " this week." : " today.");
    countdownEl.textContent = clockText(weekly ? msUntilMonday() : msUntilMidnight());
    subEl.textContent += weekly ? " Resets Monday at midnight." : " Resets at midnight.";
    if (ruleEl) ruleEl.textContent = lastInfo.rule ? "Rule: " + lastInfo.rule : "";
  }

  function pauseMedia() {
    document.querySelectorAll("video, audio").forEach((m) => {
      try { if (!m.paused) m.pause(); } catch (e) { /* ignore */ }
    });
  }

  function onPlayCapture(e) {
    try { if (e.target && e.target.pause) e.target.pause(); } catch (err) { /* ignore */ }
  }

  function makeInert() {
    const root = document.documentElement;
    if (!root) return;
    for (const child of Array.from(root.children)) {
      if (child === host || child.inert) continue;
      try { child.inert = true; inertTouched.push(child); } catch (e) { /* ignore */ }
    }
  }

  function reapply() {
    if (!engaged) return;
    if (mo && document.documentElement && moRoot !== document.documentElement) {
      moRoot = document.documentElement;
      try { mo.observe(moRoot, { childList: true }); } catch (e) { /* ignore */ }
    }
    ensureOverlay();
    updateText();
    makeInert();
    pauseMedia();
  }

  function engage(info) {
    lastInfo = info;
    ensureOverlay();
    updateText();
    makeInert();
    pauseMedia();
    if (engaged) return;
    engaged = true;
    try { chrome.runtime.sendMessage({ type: "ffs-strike", host: HOST, href: location.href }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ }
    document.addEventListener("play", onPlayCapture, true);
    if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", reapply, true);
    try {
      if (!mo && typeof MutationObserver === "function") {
        mo = new MutationObserver(reapply);
        mo.observe(document, { childList: true });
        if (document.documentElement) { moRoot = document.documentElement; mo.observe(moRoot, { childList: true }); }
      }
    } catch (e) { /* ignore */ }
  }

  function release() {
    if (!engaged && !host) return;
    engaged = false;
    document.removeEventListener("play", onPlayCapture, true);
    document.removeEventListener("DOMContentLoaded", reapply, true);
    if (mo) { try { mo.disconnect(); } catch (e) { /* ignore */ } mo = null; moRoot = null; }
    while (inertTouched.length) {
      try { inertTouched.pop().inert = false; } catch (e) { /* ignore */ }
    }
    if (host && host.parentNode) host.parentNode.removeChild(host);
  }

  // ---------- Reporting loop ----------

  const IN_FRAME_TOAST = window.top !== window;
  function toast(text) {
    try {
      const old = document.getElementById("ffs-goal-toast");
      if (old) old.remove();
      const d = document.createElement("div");
      d.id = "ffs-goal-toast";
      d.setAttribute("role", "status");
      d.textContent = text;
      d.setAttribute("style", "all:initial;position:fixed;z-index:2147483646;right:16px;bottom:16px;max-width:320px;padding:12px 14px;border-radius:10px;background:#1f1f22;color:#fff;font:14px/1.4 system-ui,sans-serif;box-shadow:0 4px 18px rgba(0,0,0,.35);cursor:pointer");
      d.addEventListener("click", () => d.remove());
      (document.documentElement || document.body).appendChild(d);
      setTimeout(() => { try { d.remove(); } catch (e) { /* ignore */ } }, 9000);
    } catch (e) { /* ignore */ }
  }

  // Warnings from the background (SUITE-SPEC §10: "Locks in 10 m", "Downtime in 1 m"): shown on the page in front.
  try {
    chrome.storage.onChanged.addListener((ch, area) => {
      const v = area === "local" && ch.ffs_soon_v1 && ch.ffs_soon_v1.newValue;
      if (!v || !Array.isArray(v.texts) || Date.now() - (v.at || 0) > 90000 || document.visibilityState !== "visible") return;
      toast(v.texts.join(" · "));
    });
  } catch (e) { /* courtesy only */ }

  function handle(resp) {
    if (resp && resp.nudge && !IN_FRAME_TOAST) toast(resp.nudge);
    if (!resp || !resp.limited) { release(); return; }
    if (resp.blocked) engage(resp); else release();
  }

  function applies() {
    return FFSLimits.matching(HOST, location.pathname, hostLimits).length > 0;
  }

  function tick() {
    clearTimeout(timer);
    if (hostLimits.length === 0) return;
    if (!applies()) {
      // On a part of the site that has no limit (e.g. the Instagram home feed
      // while only Reels is limited): count nothing, show nothing, keep watching.
      release();
      lastTick = Date.now();
      timer = setTimeout(tick, TICK_MS);
      return;
    }
    const now = Date.now();
    let secs = 0;
    if (isActive()) secs = Math.round(Math.min((now - lastTick) / 1000, 10) * 10) / 10;
    lastTick = now;
    const wait = engaged ? BLOCKED_TICK_MS : TICK_MS;
    if (document.visibilityState !== "visible" && !engaged) {
      timer = setTimeout(tick, wait); // hidden: nothing to count, nothing to show
      return;
    }
    try {
      chrome.runtime.sendMessage({ type: "ffs-usage", host: HOST, path: WRAPPED ? WRAPPED.path : location.pathname, seconds: secs }, (resp) => {
        if (chrome.runtime.lastError) return;
        handle(resp);
      });
    } catch (e) {
      return; // extension reloaded under us; a page refresh picks up the new script
    }
    timer = setTimeout(tick, wait);
  }

  function setLimitsFrom(sites) {
    const web = sites && sites.web;
    const ruleLines = (sites && sites.rules && sites.rules.lines) || [];
    let extra = [];
    try { extra = typeof FFSRulesText !== "undefined" ? FFSRulesText.limitsFromLines(ruleLines) : []; } catch (e) { extra = []; }
    const migrated = !!(sites && sites.rules && sites.rules.migrated);
    hostLimits = ((migrated ? [] : ((web && web.timeLimits) || [])).concat(extra)).filter((l) => l && FFSLimits.hostMatches(HOST, l.domain));
    if (hostLimits.length === 0) {
      clearTimeout(timer);
      clearInterval(pathTimer);
      pathTimer = null;
      release();
      return;
    }
    lastTick = Date.now();
    // Single-page sites (Instagram, YouTube) change the path without reloading,
    // so look for that once a second and re-check straight away.
    if (!pathTimer) {
      pathTimer = setInterval(() => {
        if (location.pathname !== lastPath) {
          lastPath = location.pathname;
          lastTick = Date.now();
          tick();
        }
      }, 1000);
    }
    tick();
  }

  document.addEventListener("visibilitychange", () => {
    lastTick = Date.now(); // don't count time spent hidden
    if (document.visibilityState === "visible" && hostLimits.length) tick();
  });

  try {
    chrome.storage.sync.get({ sites: {} }, (stored) => {
      if (chrome.runtime && chrome.runtime.lastError) return;
      setLimitsFrom(stored && stored.sites);
    });
    chrome.storage.onChanged.addListener((changes, area) => {
      if (area !== "sync" || !changes.sites) return;
      setLimitsFrom(changes.sites.newValue);
    });
  } catch (err) {
    // Extension context invalidated: nothing to do until the page is refreshed.
  }
})();
