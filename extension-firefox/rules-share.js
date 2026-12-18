// rules-share.js — one portable rule file for the extension, the Mac app and the Pixel app ("focus-rules" v1).
// The extension's own rule language is much richer than other apps need, so the shared file carries only the
// part every piece can honour: blocked sites, daily/weekly limits and downtime windows, plus a place for each
// app's own entries (apps). Anything the file can't express stays in the extension (counted as `skipped`).
// See SHARED-RULES-FORMAT.md.
(function (root) {
  "use strict";
  var VERSION = 1;

  function addr(t) { return t.domain + (t.path || ""); }

  // lines: rule text lines; T: FFSRulesText
  function toShared(lines, T, meta) {
    var out = { format: "focus-rules", version: VERSION, generatedAt: new Date(Date.now()).toISOString(), generatedBy: (meta && meta.by) || "focus-filter-suite", block: [], limit: [], downtime: [], apps: (meta && meta.apps) || {}, skipped: 0 };
    var seen = {};
    (T.parseAll(lines || []) || []).forEach(function (p) {
      if (p.kind !== "rule") return;
      var r = p.rule;
      var plain = !r.when && !r.delayMin && !r.friction && !r.words && !r.instant && !r.fallback && !r.dry && !r.terms && !r.creators && !r.frictionAll && !r.expires && !r.trialMin && !r.scroll && !r.except;
      if (r.action === "block" && plain && r.targets && r.targets.length) {
        r.targets.forEach(function (t) { var k = "b:" + addr(t); if (!seen[k]) { seen[k] = 1; out.block.push(t.path ? { site: t.domain, path: t.path } : { site: t.domain }); } });
      } else if (r.action === "limit" && plain && r.targets && r.targets.length && r.minutes) {
        r.targets.forEach(function (t) {
          var per = r.period === "week" ? "week" : "day", k = "l:" + addr(t) + per;
          if (!seen[k]) { seen[k] = 1; var e = { site: t.domain, minutes: r.minutes, per: per }; if (t.path) e.path = t.path; out.limit.push(e); }
        });
      } else if (r.action === "downtime" && r.when && r.when.time && Object.keys(r.when).length === 1) {
        out.downtime.push({ from: r.when.time.from, to: r.when.time.to });
      } else out.skipped++;
    });
    return out;
  }

  var TIME = /^([01]\d|2[0-3]):[0-5]\d$/;
  function mins(m) { m = Math.round(Number(m)); if (!(m > 0)) return ""; var h = Math.floor(m / 60), r = m % 60; return (h ? h + "h" : "") + (r ? r + "m" : ""); }
  function cleanSite(s) { s = String(s || "").trim().toLowerCase().replace(/^https?:\/\//, "").replace(/^www\./, "").replace(/\/.*$/, ""); return /^[a-z0-9]([a-z0-9.-]*[a-z0-9])?(\.[a-z]{2,}|\.[a-z0-9-]+)$/.test(s) ? s : ""; }

  // obj: parsed JSON -> { lines, ignored (app entries and malformed items), error }
  function fromShared(obj) {
    if (!obj || obj.format !== "focus-rules") return { lines: [], ignored: 0, error: "That isn't a focus-rules file." };
    if (Number(obj.version) > VERSION) return { lines: [], ignored: 0, error: "That file is from a newer version (" + obj.version + "). Update the extension first." };
    var lines = [], ignored = 0;
    (obj.block || []).forEach(function (b) {
      var d = cleanSite(b && b.site); var p = b && typeof b.path === "string" && /^\/[A-Za-z0-9/_\-.]*$/.test(b.path) ? b.path.toLowerCase() : "";
      if (!d) { ignored++; return; } lines.push("block " + d + p);
    });
    (obj.limit || []).forEach(function (l) {
      var d = cleanSite(l && l.site), m = mins(l && l.minutes);
      var p = l && typeof l.path === "string" && /^\/[A-Za-z0-9/_\-.]*$/.test(l.path) ? l.path.toLowerCase() : "";
      if (!d || !m) { ignored++; return; }
      lines.push("limit " + d + p + " " + m + (l.per === "week" ? " per week" : ""));
    });
    (obj.downtime || []).forEach(function (w) {
      if (w && TIME.test(w.from) && TIME.test(w.to)) lines.push("downtime " + w.from + "-" + w.to); else ignored++;
    });
    Object.keys(obj.apps || {}).forEach(function (k) { ignored += Array.isArray(obj.apps[k]) ? obj.apps[k].length : 0; });
    return { lines: lines, ignored: ignored, error: "" };
  }

  var api = { VERSION: VERSION, toShared: toShared, fromShared: fromShared };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.FFSShare = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
