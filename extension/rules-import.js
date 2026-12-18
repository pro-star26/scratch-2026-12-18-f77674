// rules-import.js — turns another blocker's list (plain list, hosts file, Adblock-style, LeechBlock, JSON
// exports) into rule lines. Nothing is applied: the lines are added to the editor and saved the normal way.
(function (root) {
  "use strict";
  var HOST = /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*\.[a-z]{2,}$/;
  var KEYS = /site|url|domain|host|block|web|page|pattern|entr|list/i;
  var SKIP_KEYS = /^(name|id|title|description|schedule|time|day|password|lock|created|modified|version|color|icon)s?$/i;

  // One token -> { site, path } | { allow: site } | { skip: why }
  function one(raw) {
    var t = String(raw || "").trim();
    if (!t) return null;
    var allow = false;
    if (/^@@/.test(t)) { allow = true; t = t.slice(2); }
    if (/^\+/.test(t)) { allow = true; t = t.slice(1); }
    t = t.replace(/\$.*$/, "");                     // adblock options
    t = t.replace(/^\|\|/, "").replace(/\^.*$/, ""); // ||domain^
    if (/[\\\[\](){}|]/.test(t) || /^\/.*\/$/.test(t)) return { skip: "regular expression (" + raw + ")" };
    t = t.replace(/^[a-z][a-z0-9+.-]*:\/\//i, "");   // protocol
    t = t.replace(/^[^/@]*@/, "");                   // user@
    t = t.replace(/[?#].*$/, "");
    t = t.replace(/^\*\./, "").replace(/^\.+/, "").replace(/^www\./i, "");
    var slash = t.indexOf("/");
    var host = (slash === -1 ? t : t.slice(0, slash)).replace(/:\d+$/, "").replace(/\.+$/, "").toLowerCase();
    var path = slash === -1 ? "" : t.slice(slash).replace(/\*+$/, "").replace(/\/+$/, "").toLowerCase();
    if (host.indexOf("*") !== -1) return { skip: "wildcard in the middle (" + raw + ")" };
    if (!HOST.test(host)) return { skip: /^[a-z0-9 _-]+$/i.test(host) ? "a keyword, not a site (" + raw + ")" : "not a website address (" + raw + ")" };
    if (path && !/^\/[a-z0-9/_\-.%~]*$/.test(path)) path = "";
    return allow ? { allow: host + path } : { site: host + path };
  }

  function collectJson(v, key, out, loose) {
    if (typeof v === "string") { if (loose || !key || (KEYS.test(key) && !SKIP_KEYS.test(key))) out.push(v); return; }
    if (Array.isArray(v)) { v.forEach(function (x) { collectJson(x, key, out, loose); }); return; }
    if (v && typeof v === "object") Object.keys(v).forEach(function (k) { if (!SKIP_KEYS.test(k)) collectJson(v[k], k, out, loose); });
  }

  function tokens(text) {
    var t = String(text || "").trim();
    var raw = [], fmt = "plain list";
    if (/^[\[{]/.test(t)) {
      try {
        var j = JSON.parse(t); fmt = "JSON export";
        collectJson(j, "", raw, false);
        if (!raw.length) collectJson(j, "", raw, true);
        return { raw: raw, fmt: fmt };
      } catch (e) { /* not JSON: treat as text */ }
    }
    if (/\|\|[^\s]+\^/.test(t)) fmt = "Adblock-style list";
    else if (/^\s*(0\.0\.0\.0|127\.0\.0\.1|::1?)\s+\S/m.test(t)) fmt = "hosts file";
    t.split(/\r?\n/).forEach(function (line) {
      line = line.replace(/\s+(#|\/\/).*$/, "").trim();
      if (!line || /^(#|!|\/\/|;|\[)/.test(line)) return;
      var m = /^(0\.0\.0\.0|127\.0\.0\.1|::1?)\s+(.+)$/.exec(line);
      if (m) { if (!/^(localhost|localhost\.localdomain|local|broadcasthost|ip6-\S+)$/i.test(m[2].trim())) raw.push(m[2].trim().split(/\s+/)[0]); return; }
      line.split(/[\s,;]+/).forEach(function (x) { if (x) raw.push(x); });
    });
    return { raw: raw, fmt: fmt };
  }

  // T: FFSRulesText (used to check every produced line parses)
  function convert(text, T) {
    var tk = tokens(text);
    var sites = [], allows = [], skipped = [], seen = {};
    tk.raw.forEach(function (r) {
      var x = one(r);
      if (!x) return;
      if (x.skip) { if (skipped.length < 200) skipped.push(x.skip); return; }
      var key = (x.allow ? "a:" + x.allow : "b:" + x.site);
      if (seen[key]) return; seen[key] = 1;
      (x.allow ? allows : sites).push(x.allow || x.site);
    });
    var lines = [];
    for (var i = 0; i < sites.length; i += 12) lines.push("block " + sites.slice(i, i + 12).join(", "));
    for (var j = 0; j < allows.length; j += 12) lines.push("allow " + allows.slice(j, j + 12).join(", "));
    var bad = [];
    if (T) {
      var parsed = T.parseAll(lines);
      lines = lines.filter(function (l, k) { if (parsed[k] && parsed[k].kind === "error") { bad.push(l); return false; } return true; });
    }
    return { lines: lines, sites: sites.length, allows: allows.length, skipped: skipped, rejected: bad, format: tk.fmt };
  }

  var api = { convert: convert, one: one };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.FFSImport = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
