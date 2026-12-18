// report-export.js — the weekly report as files (a readable page and a spreadsheet-friendly CSV).
(function (root) {
  "use strict";
  var AIKEYS = { anthropic: "AI checks (Anthropic)", local: "AI checks (local model)", cache: "answered from memory", prefilter: "skipped by prefilter", budget: "stopped by AI budget" };

  function dur(s) { s = Math.round(s || 0); var h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60); return h ? h + "h " + m + "m" : m ? m + "m" : s + "s"; }
  function esc(t) { return String(t).replace(/[&<>"]/g, function (c) { return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]; }); }
  function csvCell(v) { var s = String(v === undefined || v === null ? "" : v); if (/^[=+\-@]/.test(s)) s = "'" + s; return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s; }

  function toCsv(rep) {
    var rows = [["section", "name", "value", "extra"]];
    rep.days.forEach(function (d) { if (!d.future) rows.push(["day", d.date + " " + d.label, d.strikes, d.secs]); });
    rows.push(["totals", "block screens", rep.totalStrikes, ""]);
    rows.push(["totals", "seconds on watched sites", rep.totalSecs, ""]);
    rows.push(["totals", "days with no block screen", rep.cleanDays, "of " + rep.elapsedDays]);
    rep.secsBySite.forEach(function (x) { rows.push(["site_seconds", x.site, x.n, ""]); });
    rep.strikesBySite.forEach(function (x) { rows.push(["site_block_screens", x.site, x.n, ""]); });
    rep.hours.forEach(function (n, h) { rows.push(["hour_block_screens", (h < 10 ? "0" : "") + h + ":00", n, ""]); });
    Object.keys(rep.ai || {}).forEach(function (k) { rows.push(["ai", AIKEYS[k] || k, rep.ai[k], ""]); });
    return rows.map(function (r) { return r.map(csvCell).join(","); }).join("\r\n") + "\r\n";
  }

  function toHtml(rep, meta) {
    var title = "Focus report: week of " + rep.start;
    var max = Math.max(1, Math.max.apply(null, rep.days.map(function (d) { return d.strikes; })));
    var h = [];
    h.push("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>" + esc(title) + "</title><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">");
    h.push("<style>body{font:16px/1.5 system-ui,sans-serif;max-width:720px;margin:24px auto;padding:0 16px;color:#1c1c1e}h1{font-size:1.5rem}h2{font-size:1.1rem;margin-top:1.6em}table{border-collapse:collapse;width:100%}td,th{padding:4px 8px;border-bottom:1px solid #ddd;text-align:left}.bar{display:inline-block;height:10px;background:#c0392b;border-radius:3px;vertical-align:middle}.muted{color:#666}.cards{display:flex;gap:12px;flex-wrap:wrap}.card{flex:1;min-width:150px;border:1px solid #ddd;border-radius:8px;padding:10px}.card b{font-size:1.5rem;display:block}</style></head><body>");
    h.push("<h1>" + esc(title) + "</h1><p class=\"muted\">" + esc((meta && meta.by) || "Focus Filter Suite") + " &middot; made " + esc(new Date(Date.now()).toLocaleString()) + "</p>");
    h.push("<div class=\"cards\"><div class=\"card\"><b>" + rep.totalStrikes + "</b>block screens shown</div><div class=\"card\"><b>" + esc(dur(rep.totalSecs)) + "</b>on watched sites</div><div class=\"card\"><b>" + rep.cleanDays + " of " + rep.elapsedDays + "</b>days with no block screen</div></div>");
    h.push("<h2>Day by day</h2><table><tr><th>Day</th><th>Block screens</th><th></th><th>Time</th></tr>");
    rep.days.forEach(function (d) { if (d.future) return; h.push("<tr><td>" + esc(d.label + " " + d.date) + "</td><td>" + d.strikes + "</td><td><span class=\"bar\" style=\"width:" + Math.round(d.strikes / max * 120) + "px\"></span></td><td>" + esc(dur(d.secs)) + "</td></tr>"); });
    h.push("</table>");
    function list(name, items, fmt) { if (!items.length) return; h.push("<h2>" + esc(name) + "</h2><table>"); items.slice(0, 10).forEach(function (x) { h.push("<tr><td>" + esc(x.site) + "</td><td>" + esc(fmt(x.n)) + "</td></tr>"); }); h.push("</table>"); }
    list("Most time", rep.secsBySite, dur);
    list("Most block screens", rep.strikesBySite, String);
    var ai = Object.keys(rep.ai || {}).filter(function (k) { return rep.ai[k]; });
    if (ai.length) { h.push("<h2>AI use</h2><table>"); ai.forEach(function (k) { h.push("<tr><td>" + esc(AIKEYS[k] || k) + "</td><td>" + rep.ai[k] + "</td></tr>"); }); h.push("</table>"); }
    h.push("</body></html>");
    return h.join("");
  }

  var api = { toCsv: toCsv, toHtml: toHtml };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.FFSReportExport = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
