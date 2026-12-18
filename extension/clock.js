// clock.js — the extension does not simply trust the computer's clock.
// Delays, daily limits, strikes and `when 09:00-17:00` rules all depend on the time, so moving the system
// clock must not loosen them. This file (loaded first in every extension context) replaces Date.now() for
// extension code with "system time + correction":
//   * the background page asks the web what time it really is (the Date header of a Mozilla connectivity
//     check) every few minutes and stores the correction in storage.local (ffs_clock_v1);
//   * every context also notices a sudden jump of the system clock (compared with the browser's own steady
//     timer), corrects for it at once and asks the background to double-check.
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
  try {
    if (st && st.get) st.get(KEY, function (o) { try { if (o && o[KEY]) api.setOffset(o[KEY].off); } catch (e) { /* ignore */ } });
    if (chrome.storage.onChanged) chrome.storage.onChanged.addListener(function (ch, area) {
      try { if (area === "local" && ch && ch[KEY] && ch[KEY].newValue) api.setOffset(ch[KEY].newValue.off); } catch (e) { /* ignore */ }
    });
  } catch (e) { /* no storage in this context */ }

  // A system clock that moves differently from the steady timer = someone changed it (or the computer slept).
  try {
    setInterval(function () {
      var w = realNow(), m = mono();
      var jump = w - (anchorWall + (m - anchorMono));
      anchorWall = w; anchorMono = m;
      if (Math.abs(jump) < 20000) return;
      off -= jump; // undo it straight away; the background confirms against the web
      if (typeof api.onJump === "function") { try { api.onJump(); } catch (e) { /* ignore */ } }
      else { try { chrome.runtime.sendMessage({ type: "ffs-clock-check" }, function () { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ } }
    }, 5000);
  } catch (e) { /* ignore */ }
})();
