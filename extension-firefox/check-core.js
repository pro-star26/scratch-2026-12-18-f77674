// check-core.js — the pure parts of a `check` rule's page check, shared by the background (verdicts) and
// content-web.js (what a page tells the check). No browser APIs here, so tests/check-test.js runs it in jsc.
//
// Why this exists (2.82.0): a reply that named the category a little differently ("Movie" for `check "movies"`,
// "Redlib instance" or just "Redlib" for `check "redlib instances"`), which small local models do all the time, was
// read as "not about it" and then remembered as such for 30 days. And a page whose title came late was never checked.
(function (root) {
  "use strict";

  var STOP = ["a", "an", "the", "of", "and", "or", "for", "to", "in", "on", "about", "with", "site", "sites", "page", "pages"];

  function words(s) {
    return String(s || "").toLowerCase().replace(/[^a-z0-9\u00c0-\uffff]+/g, " ").trim().split(" ").filter(Boolean);
  }
  function keyWords(s) { return words(s).filter(function (w) { return STOP.indexOf(w) === -1; }); }

  // movie/movies, instance/instances, category/categories, box/boxes count as the same word
  function sameWord(a, b) {
    if (a === b) return true;
    if (a.length > b.length) { var t = a; a = b; b = t; }
    if (a.length < 3) return false;
    if (b === a + "s" || b === a + "es") return true;
    if (a.charAt(a.length - 1) === "y" && b === a.slice(0, -1) + "ies") return true;
    return false;
  }
  function hasWord(list, w) { for (var i = 0; i < list.length; i++) if (sameWord(list[i], w)) return true; return false; }

  // A reply that says "no": none, false, no, not blocked.
  function saysNo(text) { return /^\W*(none|false|no|not\b|nothing)\b/i.test(String(text || "").trim()); }
  function saysYes(text) { return /^\W*(true|yes|block|blocked)\b/i.test(String(text || "").trim()); }

  // The category from `list` that a reply names, `true` for a bare yes, or false.
  //   1. the category's words, as written or in singular/plural, all in the reply ("Movie." for movies)
  //   2. a short reply (up to 4 words) whose words all belong to one category ("Redlib" for redlib instances)
  function matchedCategory(text, list) {
    var t = String(text || "").toLowerCase().trim();
    if (!t || saysNo(t)) return false;
    var cats = (list || []).slice().sort(function (a, b) { return String(b).length - String(a).length; });
    for (var i = 0; i < cats.length; i++) {
      var c0 = String(cats[i]).toLowerCase().replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      if (c0 && new RegExp("(^|[^a-z0-9])" + c0 + "($|[^a-z0-9])").test(t)) return cats[i];
    }
    var rw = words(t);
    for (var j = 0; j < cats.length; j++) {
      var cw = keyWords(cats[j]);
      if (cw.length && cw.every(function (w) { return hasWord(rw, w); })) return cats[j];
    }
    var rk = keyWords(t);
    if (rk.length && rw.length <= 4) {
      var hits = cats.filter(function (c) { var cw = keyWords(c); return rk.every(function (w) { return hasWord(cw, w); }); });
      if (hits.length === 1) return hits[0];
    }
    return saysYes(t) || /\btrue\b/.test(t) ? true : false;
  }

  // A reply is "category" (or none), and for a block an optional line "Reason: <few words>".
  // -> { cat, why, clear }   clear: the reply plainly said yes (a category) or no. An unclear reply is not
  //    remembered, so the next visit asks again instead of trusting a guess for 30 days.
  function parseVerdict(text, list) {
    var t = String(text || "").trim();
    var first = t.split(/\n/)[0] || "";
    var wm = t.match(/reason:\s*([^\n]{3,160})/i);
    var cat = matchedCategory(first, list);
    if (!cat && !saysNo(first)) cat = matchedCategory(t.replace(/reason:[^\n]*/ig, ""), list);
    var why = cat && wm ? wm[1].trim().replace(/[.\s]+$/, "") : null;
    var clear = !!cat || saysNo(first) || /^\W*(none|false)\W*$/i.test(first) || /\bnone\b/i.test(first);
    return { cat: cat, why: why ? why.charAt(0).toUpperCase() + why.slice(1) : null, clear: clear };
  }

  // Is a local model's reply a clear answer to what was asked? (`expect`: a category list, "bool", "verdict" or nothing)
  function isConfident(out, expect) {
    var t = String(out || "").toLowerCase();
    if (!t || /\bunsure\b/.test(t)) return false;
    if (Array.isArray(expect)) return parseVerdict(t, expect).clear;
    if (expect === "bool") return /\b(true|false)\b/.test(t);
    if (expect === "verdict") return /verdict:\s*(true|false)/.test(t);
    return true;
  }

  // What a page tells the check. f: { host, path, title, ogTitle, h1s:[], meta, siteName, appName, generator, body }
  // -> { title, snippet, site }   site: the site's own name(s), sent even when page excerpts are off
  // The title falls back to the first heading, og:title, then the address, so a page with no <title> is still
  // checked. The site's own name (og:site_name, application-name, generator) goes first in the excerpt: front-ends
  // such as Redlib run on many different domains and say who they are only there.
  function pageFacts(f, maxChars) {
    f = f || {};
    maxChars = maxChars || 500;
    var clean = function (s, n) { return String(s || "").replace(/\s+/g, " ").trim().slice(0, n); };
    var h1s = (f.h1s || []).map(function (h) { return clean(h, 100); }).filter(Boolean);
    var title = clean(f.title, 300) || clean(f.ogTitle, 300) || h1s[0] || clean(String(f.host || "") + String(f.path || ""), 300);
    var names = [];
    [f.siteName, f.appName, f.generator].forEach(function (n) {
      var c = clean(n, 60);
      if (c && names.every(function (x) { return x.toLowerCase() !== c.toLowerCase(); })) names.push(c);
    });
    var bits = [];
    if (names.length) bits.push("Site: " + names.join(", "));
    if (f.meta) bits.push(clean(f.meta, 200));
    if (h1s.length) bits.push(h1s.slice(0, 3).join(" | "));
    var text = bits.join(" — ");
    if (text.length < 150 && f.body) {
      var body = clean(f.body, 300);
      if (body) text = text ? text + " — " + body : body;
    }
    return { title: title, snippet: text.slice(0, maxChars) || null, site: names.join(", ") || null };
  }

  root.FFSCheck = { matchedCategory: matchedCategory, parseVerdict: parseVerdict, isConfident: isConfident, pageFacts: pageFacts, sameWord: sameWord };
})(typeof self !== "undefined" ? self : this);
