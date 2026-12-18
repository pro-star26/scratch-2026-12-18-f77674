// nav-bridge.js — runs in the page's own JS world (world: MAIN) on
// YouTube and Reddit, at document_start.
//
// Content scripts live in an isolated world, so wrapping history.pushState
// there never sees the page's own calls. This tiny script wraps them where
// the page can actually be observed, and tells the content scripts through a
// DOM event (events cross the world boundary; functions and objects don't).
// It has no access to extension APIs and reads no page data.
(function () {
  if (window.__ffsNavBridge) return;
  window.__ffsNavBridge = true;

  const fire = () => {
    try {
      document.dispatchEvent(new Event("ffs-navigate"));
    } catch (e) { /* ignore */ }
  };

  ["pushState", "replaceState"].forEach((name) => {
    const original = history[name];
    if (typeof original !== "function") return;
    history[name] = function () {
      const result = original.apply(this, arguments);
      fire();
      return result;
    };
  });

  window.addEventListener("popstate", fire);
  window.addEventListener("hashchange", fire);
})();
