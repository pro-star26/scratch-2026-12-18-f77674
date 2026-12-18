// content-sleep.js — Sleep (downtime) enforcement. Runs on every website
// (loaded after sleep-core.js, which supplies FFSSleep).
//
// While a downtime window is active (a recurring schedule, or a one-off
// "start downtime now"), this covers the whole page with an opaque block
// screen, makes the page underneath inert (no clicks, no keyboard focus),
// and keeps any audio/video paused. It reads only the applied schedule in
// sites.sleep.schedules — pending (delayed) removals have no effect until
// the background sweep actually applies them, which is what makes ending a
// downtime early subject to the same delay as every other loosening change.
//
// Wrapped in an IIFE so nothing here can collide with the top-level names
// the other content scripts declare.
//
// Honest limits: this is a commitment device, not a lock. It can't touch
// browser-internal pages (about:, edge://, the new-tab page, extension
// stores, the built-in PDF viewer), a determined user can remove the block
// screen in developer tools, and schedules follow the device clock.

(function () {
  "use strict";

  if (typeof FFSSleep === "undefined") return;
  if (window.top !== window) return; // top-level pages only; the block screen covers embedded frames visually

  let entries = [];
  let blockAll = true; // false = "filter mode": downtime tightens the Web filter instead (content-web.js)
  let settingsReady = false;
  let host = null;
  let titleEl = null;
  let subEl = null;
  let countdownEl = null;
  let footEl = null;
  let lockState = null; // "Lock everywhere" (storage.local ffs_lock_v1, see suite-core.js)
  let lockReady = false;
  const FOOT_SLEEP = "Focus Filter Suite · Sleep. Schedules are set in the extension’s settings; ending one early is delayed by your Sleep delay.";
  const FOOT_LOCK = "Focus Filter Suite · Lock everywhere. A lock can’t be ended early, from here or from any of your devices.";
  let timer = null;
  let engaged = false;
  const inertTouched = [];

  function readBlockAll(sites) {
    const sleep = sites && sites.sleep;
    return !(sleep && sleep.toggles && sleep.toggles.blockAllSites === false);
  }

  function readEntries(sites) {
    // Once the written rules are the source of truth, downtime is a rule
    // (`downtime 23:00-07:00` + `block everything when downtime`), enforced by content-web.js.
    if (sites && sites.rules && sites.rules.migrated) return [];
    const sleep = sites && sites.sleep;
    return sleep && Array.isArray(sleep.schedules) ? sleep.schedules.slice() : [];
  }

  // ---------- Block screen ----------
  // Built with DOM calls and style.cssText (CSSOM) rather than markup, so a
  // page's Content-Security-Policy can't strip the styling, and kept inside
  // a closed shadow root so the page's own CSS can't touch it.

  function el(tag, css, text) {
    const e = document.createElement(tag);
    if (css) e.style.cssText = css;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function buildOverlay() {
    host = document.createElement("div");
    host.setAttribute("data-ffs-sleep", "1");
    // Inline !important beats even a page stylesheet's !important, so a site
    // can't hide the block screen with a blanket rule like "div{display:none}".
    const hostStyle = {
      all: "initial",
      position: "fixed",
      top: "0",
      left: "0",
      right: "0",
      bottom: "0",
      width: "100vw",
      height: "100vh",
      "z-index": "2147483647",
      display: "block",
      visibility: "visible",
      opacity: "1",
      transform: "none",
      filter: "none",
      "clip-path": "none",
      "pointer-events": "auto"
    };
    Object.keys(hostStyle).forEach((prop) => host.style.setProperty(prop, hostStyle[prop], "important"));
    const root = host.attachShadow({ mode: "closed" });

    const wrap = el(
      "div",
      "position:absolute;inset:0;background:#000;color:#fff;display:flex;flex-direction:column;" +
        "align-items:center;justify-content:center;text-align:center;padding:24px;box-sizing:border-box;" +
        "font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;visibility:visible;opacity:1;"
    );
    titleEl = el("div", "font-size:28px;font-weight:500;margin-bottom:10px;", "Downtime");
    subEl = el("div", "font-size:15px;color:rgba(255,255,255,.6);line-height:1.5;max-width:420px;");
    countdownEl = el("div", "font-size:clamp(56px,14vw,96px);font-weight:200;font-variant-numeric:tabular-nums;line-height:1.1;margin-bottom:10px;");
    footEl = el(
      "div",
      "font-size:11px;color:rgba(255,255,255,.35);margin-top:28px;max-width:360px;line-height:1.5;",
      "Focus Filter Suite · Sleep. Schedules are set in the extension’s settings; ending one early is delayed by your Sleep delay."
    );
    wrap.appendChild(titleEl);
    wrap.appendChild(countdownEl);
    wrap.appendChild(subEl);
    wrap.appendChild(footEl);
    root.appendChild(wrap);
  }

  function ensureOverlay() {
    if (host && host.isConnected) return;
    // At document_start there may be no <html> yet; appending to the document
    // then would make the overlay the root element. Wait for the real root.
    if (!document.documentElement) return;
    if (!host) buildOverlay();
    document.documentElement.appendChild(host);
  }

  function clockText(ms) {
    const t = Math.max(0, Math.ceil(ms / 1000)), h = Math.floor(t / 3600), m = Math.floor(t % 3600 / 60), s = t % 60;
    const two = (n) => String(n).padStart(2, "0");
    return h >= 48 ? Math.floor(h / 24) + "d " + (h % 24) + "h" : h > 0 ? h + ":" + two(m) + ":" + two(s) : two(m) + ":" + two(s);
  }

  function updateText(st, now) {
    if (!subEl) return;
    if (titleEl) titleEl.textContent = st.lock ? "Locked" : "Downtime";
    if (footEl) footEl.textContent = st.lock ? FOOT_LOCK : FOOT_SLEEP;
    if (st.lock) {
      subEl.textContent = "Locked everywhere until " + FFSSleep.formatClock(st.until, now) + "." + (st.reason ? " " + st.reason : "");
      countdownEl.textContent = clockText(st.until - now);
    } else if (st.indefinite) {
      subEl.textContent = "Browsing is paused. Your schedules cover the clock, so there’s no end time.";
      countdownEl.textContent = "";
    } else {
      subEl.textContent = "Browsing is paused until " + FFSSleep.formatClock(st.until, now) + ".";
      countdownEl.textContent = clockText(st.until - now);
    }
  }

  // ---------- Making the page underneath unusable ----------

  let mo = null;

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
      try {
        child.inert = true;
        inertTouched.push(child);
      } catch (e) { /* ignore */ }
    }
  }

  let lastSt = null;
  function engage(st, now) {
    lastSt = st;
    ensureOverlay();
    updateText(st, now);
    makeInert();
    pauseMedia();
    if (!engaged) {
      engaged = true;
      document.addEventListener("play", onPlayCapture, true);
      // At document_start the body may not exist yet: re-apply as the page
      // finishes parsing instead of waiting for the next tick.
      if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", reapply, true);
      }
      try {
        if (!mo && typeof MutationObserver === "function") {
          mo = new MutationObserver(reapply);
          mo.observe(document, { childList: true, subtree: false });
          if (document.documentElement) { moRoot = document.documentElement; mo.observe(moRoot, { childList: true }); }
        }
      } catch (e) { /* ignore */ }
    }
  }

  let moRoot = null;
  function reapply() {
    if (!engaged) return;
    if (mo && document.documentElement && moRoot !== document.documentElement) {
      moRoot = document.documentElement;
      try { mo.observe(moRoot, { childList: true }); } catch (e) { /* ignore */ }
    }
    ensureOverlay();
    if (lastSt) updateText(lastSt, Date.now());
    makeInert();
    pauseMedia();
  }

  function release() {
    if (!engaged && !host) return;
    engaged = false;
    document.removeEventListener("play", onPlayCapture, true);
    document.removeEventListener("DOMContentLoaded", reapply, true);
    if (mo) { try { mo.disconnect(); } catch (e) { /* ignore */ } mo = null; moRoot = null; }
    while (inertTouched.length) {
      const child = inertTouched.pop();
      try { child.inert = false; } catch (e) { /* ignore */ }
    }
    if (host && host.parentNode) host.parentNode.removeChild(host);
  }

  // ---------- Evaluation loop ----------
  // Once a second while blocked (keeps the countdown live and re-applies
  // the block if the page removed it); otherwise a single timer aimed at
  // the moment the next window starts, capped at a minute.

  function evaluate() {
    clearTimeout(timer);
    const now = Date.now();
    // Lock everywhere comes first and needs no settings: it blocks every page until it ends.
    const lockUntil = lockReady && typeof FFSSuite !== "undefined" ? FFSSuite.lockedUntil(lockState, now) : 0;
    if (lockUntil) {
      engage({ lock: true, until: lockUntil, reason: (lockState && lockState.reason) || "" }, now);
      timer = setTimeout(evaluate, 1000);
      return;
    }
    if (!settingsReady) return;
    let st;
    try {
      st = FFSSleep.status(entries, now);
    } catch (err) {
      release();
      return;
    }

    let wait = 60000;
    if (st.active && !blockAll) {
      release();
      wait = 15000;
    } else if (st.active) {
      engage(st, now);
      wait = 1000;
    } else {
      release();
      if (st.nextStart !== null) wait = Math.min(wait, Math.max(st.nextStart - now + 250, 500));
    }
    timer = setTimeout(evaluate, wait);
  }

  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) evaluate();
  });

  try {
    chrome.storage.sync.get({ sites: {} }, (stored) => {
      if (chrome.runtime && chrome.runtime.lastError) return;
      entries = readEntries(stored && stored.sites);
      blockAll = readBlockAll(stored && stored.sites);
      settingsReady = true;
      evaluate();
    });

    chrome.storage.local.get("ffs_lock_v1", (o) => {
      if (chrome.runtime && chrome.runtime.lastError) return;
      lockState = (o && o.ffs_lock_v1) || null;
      lockReady = true;
      evaluate();
    });

    chrome.storage.onChanged.addListener((changes, area) => {
      if (area === "local" && changes.ffs_lock_v1) { lockState = changes.ffs_lock_v1.newValue || null; lockReady = true; evaluate(); return; }
      if (area !== "sync" || !changes.sites) return;
      entries = readEntries(changes.sites.newValue);
      blockAll = readBlockAll(changes.sites.newValue);
      evaluate();
    });
  } catch (err) {
    // Extension context already invalidated (e.g. the extension was just
    // reloaded) — a page refresh will pick up the new script.
  }
})();
