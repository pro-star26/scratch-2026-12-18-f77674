// browser.js — which browser this copy of the extension runs in, and the words that name it.
// extension/ is the one source. The build script (scripts/build-extensions.sh) makes the Firefox copy by laying
// extension/firefox/ over it, and that folder has its own browser.js with id "firefox". Here, in the
// Edge/Chrome build, Edge and Chrome are told apart at run time.
(function (root) {
  "use strict";
  var ua = "";
  try { ua = String((root.navigator && root.navigator.userAgent) || ""); } catch (e) { /* no navigator */ }
  var edge = /\bEdg[A]?\//.test(ua);
  var W = edge ? {
    kind: "edge",
    name: "Edge",
    android: "Edge for Android",
    private: "InPrivate windows",
    privateHow: "edge://extensions > Details > Allow in InPrivate",
    privateSteps: "Open edge://extensions, choose Details under Focus Filter Suite, then switch on Allow in InPrivate.",
    snapchat: "Edge is accepted by Snapchat on the web as it is, so nothing extra is needed to open it."
  } : {
    kind: "chrome",
    name: "Chrome",
    android: "Chrome for Android",
    private: "Incognito windows",
    privateHow: "chrome://extensions > Details > Allow in Incognito",
    privateSteps: "Open chrome://extensions, choose Details under Focus Filter Suite, then switch on Allow in Incognito.",
    snapchat: "Chrome is accepted by Snapchat on the web as it is, so nothing extra is needed to open it."
  };
  root.FFS_BROWSER = buildApi("chromium", W);

  // Shared by both copies (the Firefox one repeats it): fill every element marked data-b="key" with the
  // browser's word for it, and drop elements marked data-b-only="firefox" / "chromium" in the other browser.
  function buildApi(id, words) {
    return {
      id: id,
      words: words,
      fill: function (doc) {
        try {
          var d = doc || root.document;
          if (!d || !d.querySelectorAll) return;
          [].forEach.call(d.querySelectorAll("[data-b]"), function (n) { var w = words[n.getAttribute("data-b")]; if (typeof w === "string") n.textContent = w; });
          [].forEach.call(d.querySelectorAll("[data-b-only]"), function (n) { if (n.getAttribute("data-b-only") !== id) n.remove(); });
        } catch (e) { /* wording only */ }
      }
    };
  }
  try {
    if (root.document && root.document.addEventListener) {
      if (root.document.readyState === "loading") root.document.addEventListener("DOMContentLoaded", function () { root.FFS_BROWSER.fill(); });
      else root.FFS_BROWSER.fill();
    }
  } catch (e) { /* no page */ }
})(typeof self !== "undefined" ? self : this);
