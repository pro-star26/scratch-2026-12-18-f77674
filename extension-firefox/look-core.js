// look-core.js — Settings > Look for every page of the extension (settings, quick panel, block screens):
// theme, accent and text size (SUITE-SPEC.md §8). Appearance only: nothing here touches a rule.
// Saved per browser in storage.local "ffs_ui_v1" (the theme also in localStorage, so theme.js paints it at once).
var FFSLook = (typeof FFSLook !== "undefined" && FFSLook) || (function () {
  "use strict";
  var KEY = "ffs_ui_v1";
  // [light, dark]. Red, orange and green mean blocked, waiting and fine, so they are never accents.
  var ACCENTS = {
    blue: ["#0062cc", "#4a9cff"], indigo: ["#4b49c8", "#8583ff"], purple: ["#8a3fc7", "#c38bff"],
    teal: ["#00788a", "#3cc8d9"], graphite: ["#4a4a50", "#b8b8bf"]
  };
  var NAMES = { blue: "Blue", indigo: "Indigo", purple: "Purple", teal: "Teal", graphite: "Graphite" };
  // the light colours of accents earlier versions offered, so a saved one moves to the nearest choice
  var OLD = { pink: "#b8246a", red: "#b3261e", orange: "#a54b00", green: "#1c7a3c" };
  var SIZES = { small: 0.9, "default": 1, large: 1.15 };
  var DEFAULTS = { theme: "system", accent: "blue", text: "default", blackBlock: false };

  function rgb(hex) { var n = parseInt(String(hex).slice(1), 16); return [n >> 16, (n >> 8) & 255, n & 255]; }
  // hue (degrees) and saturation (0..1) of a colour
  function hs(hex) {
    var c = rgb(hex).map(function (v) { return v / 255; }), mx = Math.max.apply(null, c), mn = Math.min.apply(null, c), d = mx - mn;
    var l = (mx + mn) / 2, s = d === 0 ? 0 : d / (1 - Math.abs(2 * l - 1)), h = 0;
    if (d) h = mx === c[0] ? ((c[1] - c[2]) / d) % 6 : mx === c[1] ? (c[2] - c[0]) / d + 2 : (c[0] - c[1]) / d + 4;
    return { h: (h * 60 + 360) % 360, s: s };
  }
  // the nearest choice by hue (a greyish colour goes to Graphite, a colourful one never does)
  function dist(a, b) {
    var x = hs(a), y = hs(b);
    if (x.s < 0.2 || y.s < 0.2) return x.s < 0.2 && y.s < 0.2 ? 0 : 1000;
    var dh = Math.abs(x.h - y.h);
    return Math.min(dh, 360 - dh);
  }
  // any saved accent (a name, an old name or a "#rrggbb" of your own) -> one of the five names
  function nearestAccent(v, custom) {
    var s = String(v == null ? "" : v).toLowerCase();
    if (ACCENTS[s]) return s;
    var hex = /^#[0-9a-f]{6}$/.test(s) ? s : s === "custom" && /^#[0-9a-f]{6}$/i.test(String(custom || "")) ? String(custom).toLowerCase() : OLD[s];
    if (!hex) return "blue";
    var best = "blue", bd = Infinity;
    Object.keys(ACCENTS).forEach(function (k) { var d = dist(hex, ACCENTS[k][0]); if (d < bd) { bd = d; best = k; } });
    return best;
  }
  // saved prefs -> exactly the Look settings, old keys (custom colour, corners, density, toolbar …) dropped
  function normalize(p) {
    p = p || {};
    return {
      theme: p.theme === "light" || p.theme === "dark" ? p.theme : "system",
      accent: nearestAccent(p.accent, p.custom),
      text: SIZES[p.text] ? p.text : "default",
      blackBlock: p.blackBlock === true
    };
  }
  function readable(hex) { var c = rgb(hex); return (0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2]) > 150 ? "#000000" : "#ffffff"; }
  // the accent and text size on this page (the theme itself is theme.js's job)
  function apply(prefs, doc) {
    doc = doc || (typeof document !== "undefined" ? document : null);
    if (!doc) return;
    var p = normalize(prefs), a = ACCENTS[p.accent];
    doc.documentElement.setAttribute("data-text", p.text);
    var tag = doc.getElementById("ffs-look-style");
    if (!tag) { tag = doc.createElement("style"); tag.id = "ffs-look-style"; (doc.head || doc.documentElement).appendChild(tag); }
    tag.textContent = "html[data-theme]{--accent:" + a[0] + ";--on-accent:" + readable(a[0]) + "}" +
      'html[data-theme="dark"]{--accent:' + a[1] + ";--on-accent:" + readable(a[1]) + "}";
  }
  function load(cb) {
    try { chrome.storage.local.get(KEY, function (o) { cb(normalize(o && o[KEY])); }); } catch (e) { cb(normalize(null)); }
  }
  // Block screens (SUITE-SPEC.md §8): the suite's dark background (pure black if chosen under Look) and the dark accent
  function blockLook(cb) {
    load(function (p) { var a = ACCENTS[p.accent][1]; cb({ bg: p.blackBlock ? "#000000" : "#111113", accent: a, onAccent: readable(a), muted: "#a4a4ab", line: "#35353a", surface: "#1f1f22" }); });
  }
  var api = { blockLook: blockLook, KEY: KEY, ACCENTS: ACCENTS, NAMES: NAMES, SIZES: SIZES, DEFAULTS: DEFAULTS, nearestAccent: nearestAccent, normalize: normalize, apply: apply, load: load, readable: readable };
  try { if (typeof self !== "undefined") self.FFSLook = api; } catch (e) { /* ignore */ }
  return api;
})();
