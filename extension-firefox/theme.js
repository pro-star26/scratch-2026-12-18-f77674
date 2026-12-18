// theme.js — light/dark/auto for the settings page. Loaded in <head> (before
// the page paints) so there's no flash of the wrong theme. The choice is
// remembered per device in localStorage; "auto" follows the system setting.
(function () {
  "use strict";
  var KEY = "ffs_theme";
  var mq = window.matchMedia ? window.matchMedia("(prefers-color-scheme: dark)") : null;

  function stored() {
    try {
      var v = localStorage.getItem(KEY);
      return v === "light" || v === "dark" ? v : "auto";
    } catch (e) { return "auto"; }
  }

  function apply() {
    var pref = stored();
    var dark = pref === "dark" || (pref === "auto" && mq && mq.matches);
    document.documentElement.setAttribute("data-theme", dark ? "dark" : "light");
    document.documentElement.setAttribute("data-theme-pref", pref);
  }

  window.ffsSetTheme = function (pref) {
    try {
      if (pref === "auto") localStorage.removeItem(KEY); else localStorage.setItem(KEY, pref);
    } catch (e) { /* storage blocked: still apply for this page view */ }
    if (pref === "light" || pref === "dark") document.documentElement.setAttribute("data-theme-pref", pref);
    apply();
  };

  if (mq) {
    var onChange = function () { if (stored() === "auto") apply(); };
    if (mq.addEventListener) mq.addEventListener("change", onChange);
    else if (mq.addListener) mq.addListener(onChange);
  }
  apply();
})();
