// look-ui.js — Settings > Look: the accent colour (SUITE-SPEC.md §4 keeps theme, accent colour and reduced motion,
// which follows the system). Appearance only: nothing here touches a rule. Older saved choices (background, corners,
// font, cards, text size, density, line numbers, tab position, order of sections) are ignored.
(function () {
  "use strict";
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  // [light, dark]; blue is the suite's accent (SUITE-SPEC.md §3)
  const ACCENTS = { blue: ["#0062cc", "#4a9cff"], indigo: ["#4b45c6", "#8e8aff"], purple: ["#8032b8", "#c58cff"], pink: ["#b8246a", "#ff7ab5"],
    red: ["#b3261e", "#ff7a70"], orange: ["#a54b00", "#ffa24d"], green: ["#1c7a3c", "#4fd07a"], teal: ["#00717a", "#3fd0da"], graphite: ["#4a4a52", "#c7c7d1"] };
  const readable = (hex) => { const n = parseInt(hex.slice(1), 16); return (0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) > 150 ? "#000000" : "#ffffff"; };

  window.ffsLook = function (p) {
    let tag = document.getElementById("ffs-look-style");
    if (!tag) { tag = el("style"); tag.id = "ffs-look-style"; document.head.appendChild(tag); }
    const a = p.accent === "custom" && /^#[0-9a-f]{6}$/i.test(p.custom) ? [p.custom, p.custom] : ACCENTS[p.accent] || ACCENTS.blue;
    if (a === ACCENTS.blue) { tag.textContent = ""; return; } // the spec's own colours, straight from ui-family.css
    const light = "html[data-theme] body.ffs-ui", dark = 'html[data-theme="dark"] body.ffs-ui';
    tag.textContent = light + "{--accent:" + a[0] + ";--on-accent:" + readable(a[0]) + "}" + dark + "{--accent:" + a[1] + ";--on-accent:" + readable(a[1]) + "}";
  };

  window.ffsLookControls = function (v, prefs, set) {
    v.appendChild(el("h3", "ffs-group-h", "Accent colour"));
    const sw = el("div", "ffs-group ffs-swatches"); v.appendChild(sw);
    const paint = () => [].forEach.call(sw.querySelectorAll("[data-a]"), (b) => { const on = b.dataset.a === prefs.accent; b.classList.toggle("on", on); b.setAttribute("aria-pressed", String(on)); });
    Object.keys(ACCENTS).forEach((k) => { const b = el("button", "ffs-sw"); b.type = "button"; b.dataset.a = k; b.title = k; b.setAttribute("aria-label", k); b.style.setProperty("--sw", ACCENTS[k][0]); b.addEventListener("click", () => { set("accent", k); paint(); }); sw.appendChild(b); });
    const own = el("label", "ffs-sw ffs-sw-own"); own.dataset.a = "custom"; own.title = "Your own colour";
    const pick = el("input"); pick.type = "color"; pick.value = prefs.custom; pick.setAttribute("aria-label", "Your own colour");
    pick.addEventListener("input", () => { prefs.custom = pick.value; set("accent", "custom"); paint(); });
    own.appendChild(pick); sw.appendChild(own); paint();
    const reset = el("button", "secondary ffs-reset", "Back to the standard blue"); reset.type = "button";
    reset.addEventListener("click", () => { set("accent", "blue"); paint(); });
    v.appendChild(reset);
  };
})();
