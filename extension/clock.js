// clock.js — the extension does not simply trust the computer's clock.
// Delays, daily limits, strikes and `when 09:00-17:00` rules all depend on the time, so moving the system
// clock must not loosen them. This file (loaded first in every extension context) replaces Date.now() for
// extension code with "system time + correction":
//   * the background page asks the web what time it really is (the Date header of a Mozilla connectivity
//     check) every few minutes and stores the correction in storage.local (ffs_clock_v1);
//   * every context also notices a sudden jump of the system clock (compared with the browser's own steady
//     timer), corrects for it at once, saves that correction (marked unverified, so it holds while offline and
//     across restarts of the background) and asks the background to double-check.
// Pages themselves are not touched: this only changes the extension's own copy of Date.
(function () {
  "use strict";
  if (typeof Date === "undefined" || Date.__ffsClock) return;
  var KEY = "ffs_clock_v1";
  var realNow = Date.now.bind(Date);
  var off = 0;
  var mono = function () { try { return performance.now(); } catch (e) { return 0; } };
  var anchorWall = realNow(), anchorMono = mono();
  var api = {
    real: realNow,
    offset: function () { return off; },
    setOffset: function (v) { if (typeof v === "number" && isFinite(v) && Math.abs(v) < 3 * 366 * 86400000) off = v; },
    onJump: null
  };
  Date.__ffsClock = api;
  Date.now = function () { return realNow() + off; };

  var st = (typeof chrome !== "undefined" && chrome.storage && chrome.storage.local) ? chrome.storage.local : null;
  // The last jump correction saved by any context ({ at, jump }), so a jump that another tab already saved isn't undone twice.
  var lastJump = null;
  function adopt(rec) {
    api.setOffset(rec.off);
    if (typeof rec.jumpAt === "number" && typeof rec.jump === "number") lastJump = { at: rec.jumpAt, jump: rec.jump };
  }
  try {
    if (st && st.get) st.get(KEY, function (o) { try { if (o && o[KEY]) adopt(o[KEY]); } catch (e) { /* ignore */ } });
    if (chrome.storage.onChanged) chrome.storage.onChanged.addListener(function (ch, area) {
      try { if (area === "local" && ch && ch[KEY] && ch[KEY].newValue) adopt(ch[KEY].newValue); } catch (e) { /* ignore */ }
    });
  } catch (e) { /* no storage in this context */ }

  // A system clock that moves differently from the steady timer = someone changed it (or the computer slept).
  try {
    setInterval(function () {
      var w = realNow(), m = mono();
      var jump = w - (anchorWall + (m - anchorMono));
      anchorWall = w; anchorMono = m;
      if (Math.abs(jump) < 20000) return;
      var seen = lastJump && Math.abs(w - lastJump.at) < 30000 && Math.abs(jump - lastJump.jump) < 10000;
      if (!seen) {
        off -= jump; // undo it straight away; the background confirms against the web
        lastJump = { at: w, jump: jump };
        // Saved at once, marked unverified: otherwise the correction lived only in this context's memory, and
        // after the background worker was suspended (or on any new page) a clock changed while offline was trusted.
        // A jump that was really the computer sleeping is put right by the next online check.
        try { if (st && st.set) { var rec = {}; rec[KEY] = { off: off, at: w, jumpAt: w, jump: jump, unverified: true }; st.set(rec); } } catch (e) { /* ignore */ }
      }
      if (typeof api.onJump === "function") { try { api.onJump(); } catch (e) { /* ignore */ } }
      else { try { chrome.runtime.sendMessage({ type: "ffs-clock-check" }, function () { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ } }
    }, 5000);
  } catch (e) { /* ignore */ }
})();
