// browser.js (Firefox copy) — laid over extension/browser.js by scripts/build-extensions.sh.
// Same shape as the Edge/Chrome one; only the browser id and the words differ.
(function (root) {
  "use strict";
  var W = {
    kind: "firefox",
    name: "Firefox",
    android: "Firefox for Android",
    private: "private windows",
    privateHow: "about:addons > this extension > Run in Private Windows",
    privateSteps: "Open the Add-ons page (menu, then Add-ons and themes), choose Focus Filter Suite, then set Run in Private Windows to Allow."
  };
  root.FFS_BROWSER = {
    id: "firefox",
    words: W,
    fill: function (doc) {
      try {
        var d = doc || root.document;
        if (!d || !d.querySelectorAll) return;
        [].forEach.call(d.querySelectorAll("[data-b]"), function (n) { var w = W[n.getAttribute("data-b")]; if (typeof w === "string") n.textContent = w; });
        [].forEach.call(d.querySelectorAll("[data-b-only]"), function (n) { if (n.getAttribute("data-b-only") !== "firefox") n.remove(); });
      } catch (e) { /* wording only */ }
    }
  };
  try {
    if (root.document && root.document.addEventListener) {
      if (root.document.readyState === "loading") root.document.addEventListener("DOMContentLoaded", function () { root.FFS_BROWSER.fill(); });
      else root.FFS_BROWSER.fill();
    }
  } catch (e) { /* no page */ }
})(typeof self !== "undefined" ? self : this);
