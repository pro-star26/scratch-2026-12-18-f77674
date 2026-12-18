// quiet-core.js — pure helpers shared by the background script and the settings
// page for "quiet hours" (the curfew window). No extension APIs in here.
//
// When quietHours.enabled and quietHours.pauseDelays are both on, a pending
// change's delay does not run down while the clock is inside the window: the
// delay is not cancelled, it just waits and carries on afterwards.
(function (root) {
  if (root.FFSQuiet) return; // listed by several content-script entries: once per page is enough
  "use strict";

  function minutesOf(hhmm) {
    const m = /^(\d{1,2}):(\d{2})$/.exec(String(hhmm || ""));
    if (!m) return null;
    return (Number(m[1]) % 24) * 60 + Number(m[2]);
  }

  // [start, end) in minutes since midnight; windows may wrap past midnight.
  // start === end means no window.
  function inWindow(min, start, end) {
    const s = minutesOf(start);
    const e = minutesOf(end);
    if (s === null || e === null || s === e) return false;
    return s < e ? min >= s && min < e : min >= s || min < e;
  }

  // The next local time strictly after t at which the clock reads hhmm.
  function nextAt(t, hhmm) {
    const mins = minutesOf(hhmm);
    const d = new Date(t);
    d.setHours(Math.floor(mins / 60), mins % 60, 0, 0);
    if (d.getTime() <= t) {
      d.setDate(d.getDate() + 1);
      d.setHours(Math.floor(mins / 60), mins % 60, 0, 0);
    }
    return d.getTime();
  }

  function pausesDelays(q) {
    return !!(q && q.enabled && q.pauseDelays && minutesOf(q.start) !== null &&
      minutesOf(q.end) !== null && minutesOf(q.start) !== minutesOf(q.end));
  }

  // When does a delay of durationMs that started at startMs finish, if the
  // clock only runs outside the window?
  function dueTime(startMs, durationMs, q) {
    if (!pausesDelays(q)) return startMs + durationMs;
    let t = startMs;
    let remaining = durationMs;
    for (let i = 0; i < 5000; i++) {
      const d = new Date(t);
      const min = d.getHours() * 60 + d.getMinutes();
      if (inWindow(min, q.start, q.end)) {
        t = nextAt(t, q.end); // paused: skip to the end of the window
      } else {
        const windowStart = nextAt(t, q.start);
        const span = windowStart - t;
        if (remaining <= span) return t + remaining;
        remaining -= span;
        t = windowStart;
      }
    }
    return t + remaining;
  }

  // Sleep (downtime) is an exception to quiet hours: unless quietHours.exemptSleep
  // is switched off, Sleep changes can be started during the window and their
  // delays keep running through it. Undefined counts as on.
  function exemptsItem(q, item) {
    return !!(item && item.site === "sleep" && q && q.exemptSleep !== false);
  }

  // Items queued before this feature have no startAt/durationMs and keep
  // their original applyAt.
  function effectiveApplyAt(item, q) {
    if (item && typeof item.startAt === "number" && typeof item.durationMs === "number") {
      if (exemptsItem(q, item)) return item.startAt + item.durationMs;
      return dueTime(item.startAt, item.durationMs, q);
    }
    return item.applyAt;
  }

  function isDue(item, q, now) {
    return effectiveApplyAt(item, q) <= now;
  }

  const api = { minutesOf, inWindow, dueTime, effectiveApplyAt, isDue, pausesDelays, exemptsItem };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.FFSQuiet = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
