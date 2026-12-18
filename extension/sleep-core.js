// sleep-core.js — schedule parsing and time maths for the Sleep (downtime)
// feature. Shared, unchanged, by the settings page (options.html loads it
// before options.js) and by content-sleep.js (listed before it in the
// manifest), so what the settings page shows as "downtime is active" is
// computed by exactly the same code that decides whether a page gets
// blocked.
//
// Entries are stored as plain strings in sites.sleep.schedules so the
// extension's existing delay engine (add/remove lists, pending queue,
// import/export) can handle them with no special cases:
//
//   Recurring:  "R|<days>|<HH:MM start>|<HH:MM end>"
//               days = comma-separated weekday numbers, 0=Sunday .. 6=Saturday
//               e.g. "R|0,1,2,3,4,5,6|23:00|07:00"
//               If end is earlier than start the window runs overnight, and
//               the listed days are the days it STARTS on (a Friday
//               23:00 -> 07:00 window ends Saturday morning).
//   One-off:    "O|<start epoch ms>|<end epoch ms>"   ("start downtime now")
//
// All times are the device's local time zone. Start is inclusive, end is
// exclusive.

(function (root) {
  if (root.FFSSleep) return; // listed by several content-script entries: once per page is enough
  "use strict";

  const MAX_ENTRIES = 12;                    // keeps the synced settings object comfortably small
  const MAX_ONE_OFF_MS = 24 * 60 * 60 * 1000; // a single "start now" downtime can't exceed 24h
  const HORIZON_DAYS = 8;                    // how far ahead windows are generated

  const DAY_NAMES = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
  const DISPLAY_ORDER = [1, 2, 3, 4, 5, 6, 0]; // Monday first

  function pad2(n) { return n < 10 ? "0" + n : String(n); }

  function parseHM(str) {
    const m = /^(\d{1,2}):(\d{2})$/.exec(String(str).trim());
    if (!m) return null;
    const h = Number(m[1]);
    const mi = Number(m[2]);
    if (h > 23 || mi > 59) return null;
    return h * 60 + mi;
  }

  function fmtHM(mins) {
    return pad2(Math.floor(mins / 60)) + ":" + pad2(mins % 60);
  }

  // Returns null for anything malformed, so a corrupt or hand-edited entry
  // is simply ignored rather than ever throwing inside a page.
  function parseEntry(raw) {
    if (typeof raw !== "string") return null;
    const parts = raw.split("|");

    if (parts[0] === "R" && parts.length === 4) {
      const dayTokens = parts[1].split(",").filter((t) => t !== "");
      if (dayTokens.length === 0 || dayTokens.some((t) => !/^[0-6]$/.test(t))) return null;
      const days = Array.from(new Set(dayTokens.map(Number))).sort((a, b) => a - b);
      const startMin = parseHM(parts[2]);
      const endMin = parseHM(parts[3]);
      if (startMin === null || endMin === null || startMin === endMin) return null;
      return { kind: "R", raw, days, startMin, endMin };
    }

    if (parts[0] === "O" && parts.length === 3) {
      if (!/^\d{10,15}$/.test(parts[1]) || !/^\d{10,15}$/.test(parts[2])) return null;
      const startMs = Number(parts[1]);
      const endMs = Number(parts[2]);
      if (!(endMs > startMs)) return null;
      return { kind: "O", raw, startMs, endMs };
    }

    return null;
  }

  // Builds the canonical stored string, or null if the inputs are invalid
  // (no days, unparsable times, or start == end, which would be ambiguous).
  function makeRecurring(days, startStr, endStr) {
    const s = parseHM(startStr);
    const e = parseHM(endStr);
    if (s === null || e === null || s === e) return null;
    const uniq = Array.from(new Set((days || []).map(Number))).filter((d) => Number.isInteger(d) && d >= 0 && d <= 6);
    if (uniq.length === 0) return null;
    uniq.sort((a, b) => a - b);
    const raw = "R|" + uniq.join(",") + "|" + fmtHM(s) + "|" + fmtHM(e);
    return parseEntry(raw) ? raw : null;
  }

  function makeOneOff(startMs, durationMs) {
    if (!Number.isFinite(startMs) || !Number.isFinite(durationMs)) return null;
    if (durationMs < 60 * 1000 || durationMs > MAX_ONE_OFF_MS) return null;
    const s = Math.floor(startMs);
    const raw = "O|" + s + "|" + (s + Math.floor(durationMs));
    return parseEntry(raw) ? raw : null;
  }

  function sameDays(a, b) {
    return a.length === b.length && a.every((v, i) => v === b[i]);
  }

  function describeDays(days) {
    if (days.length === 7) return "Every day";
    if (sameDays(days, [1, 2, 3, 4, 5])) return "Weekdays";
    if (sameDays(days, [0, 6])) return "Weekends";
    return DISPLAY_ORDER.filter((d) => days.includes(d)).map((d) => DAY_NAMES[d]).join(", ");
  }

  // "07:00" if it's today, "tomorrow 07:00", otherwise "Fri 07:00".
  function formatClock(ms, nowMs) {
    const d = new Date(ms);
    const now = new Date(nowMs);
    const time = pad2(d.getHours()) + ":" + pad2(d.getMinutes());
    const dayDiff = Math.round(
      (new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime() -
        new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()) / 86400000
    );
    if (dayDiff === 0) return time;
    if (dayDiff === 1) return "tomorrow " + time;
    return DAY_NAMES[d.getDay()] + " " + time;
  }

  function describe(raw, nowMs) {
    const e = typeof raw === "string" ? parseEntry(raw) : raw;
    if (!e) return String(raw);
    if (e.kind === "R") {
      const overnight = e.endMin < e.startMin;
      return describeDays(e.days) + " · " + fmtHM(e.startMin) + " → " + fmtHM(e.endMin) + (overnight ? " (overnight)" : "");
    }
    const now = nowMs === undefined ? Date.now() : nowMs;
    return "One-off · until " + formatClock(e.endMs, now);
  }

  // Absolute [start, end) windows around "now", merged so back-to-back or
  // overlapping entries read as one continuous block. Local-time Date
  // arithmetic (rather than adding 24h of milliseconds) keeps windows
  // correct across daylight-saving changes.
  function buildIntervals(parsed, nowMs, horizonDays) {
    const now = new Date(nowMs);
    const y = now.getFullYear();
    const mo = now.getMonth();
    const d = now.getDate();
    const out = [];

    parsed.forEach((e) => {
      if (e.kind === "O") {
        out.push([e.startMs, e.endMs]);
        return;
      }
      const overnight = e.endMin < e.startMin;
      for (let off = -1; off <= horizonDays; off++) {
        const day = new Date(y, mo, d + off);
        if (e.days.indexOf(day.getDay()) === -1) continue;
        const start = new Date(y, mo, d + off, Math.floor(e.startMin / 60), e.startMin % 60).getTime();
        const end = new Date(y, mo, d + off + (overnight ? 1 : 0), Math.floor(e.endMin / 60), e.endMin % 60).getTime();
        out.push([start, end]);
      }
    });

    out.sort((a, b) => a[0] - b[0]);
    const merged = [];
    out.forEach((iv) => {
      const last = merged[merged.length - 1];
      if (last && iv[0] <= last[1]) {
        if (iv[1] > last[1]) last[1] = iv[1];
      } else {
        merged.push([iv[0], iv[1]]);
      }
    });
    return merged;
  }

  // { active, until, indefinite, nextStart }
  //   active     - is a downtime window covering "now"?
  //   until      - when the continuous block ends (ms), if active
  //   indefinite - the block runs past the look-ahead window (e.g. entries
  //                that chain together around the clock)
  //   nextStart  - when the next block begins (ms), if any
  function status(rawEntries, nowMs) {
    const parsed = (rawEntries || []).map(parseEntry).filter(Boolean);
    const merged = buildIntervals(parsed, nowMs, HORIZON_DAYS);
    const now = new Date(nowMs);
    const horizonEnd = new Date(now.getFullYear(), now.getMonth(), now.getDate() + HORIZON_DAYS + 1).getTime();

    let active = null;
    let nextStart = null;
    merged.forEach((iv) => {
      if (iv[0] <= nowMs && nowMs < iv[1]) active = iv;
      else if (iv[0] > nowMs && nextStart === null) nextStart = iv[0];
    });

    return {
      active: active !== null,
      until: active ? active[1] : null,
      indefinite: active ? active[1] >= horizonEnd : false,
      nextStart
    };
  }

  // Milliseconds until the state next flips (block starts or ends), or null.
  function msUntilNextChange(rawEntries, nowMs) {
    const st = status(rawEntries, nowMs);
    if (st.active) return st.indefinite ? null : st.until - nowMs;
    return st.nextStart === null ? null : st.nextStart - nowMs;
  }

  // One-off entries whose time has fully passed are inert, so dropping them
  // can never loosen anything. Recurring entries are never touched here.
  function dropExpiredOneOffs(rawEntries, nowMs) {
    return (rawEntries || []).filter((raw) => {
      const e = parseEntry(raw);
      return !(e && e.kind === "O" && e.endMs <= nowMs);
    });
  }

  function formatDuration(ms) {
    const totalMin = Math.max(0, Math.ceil(ms / 60000));
    const h = Math.floor(totalMin / 60);
    const m = totalMin % 60;
    if (h >= 24) {
      const dd = Math.floor(h / 24);
      return dd + "d " + (h % 24) + "h";
    }
    if (h > 0) return h + "h " + pad2(m) + "m";
    return m + "m";
  }

  const api = {
    MAX_ENTRIES, MAX_ONE_OFF_MS, HORIZON_DAYS, DAY_NAMES, DISPLAY_ORDER,
    parseHM, fmtHM, parseEntry, makeRecurring, makeOneOff,
    describe, describeDays, formatClock, formatDuration,
    status, msUntilNextChange, dropExpiredOneOffs
  };

  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.FFSSleep = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
