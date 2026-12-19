// look-ui.js — the controls on Settings > Look after Theme: Accent, Text size and the block screen's background
// (SUITE-SPEC.md §8). The colours and sizes themselves live in look-core.js. Appearance only: no rule is touched.
(function () {
  "use strict";
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };

  window.ffsLookControls = function (v, prefs, set, choice) {
    const A = FFSLook.ACCENTS;
    v.appendChild(el("h3", "ffs-group-h", "Accent"));
    const sw = el("div", "ffs-group ffs-swatches"); sw.setAttribute("role", "radiogroup"); sw.setAttribute("aria-label", "Accent"); v.appendChild(sw);
    const paint = () => [].forEach.call(sw.querySelectorAll("[data-a]"), (b) => { const on = b.dataset.a === prefs.accent; b.classList.toggle("on", on); b.setAttribute("aria-checked", String(on)); });
    Object.keys(A).forEach((k) => {
      const b = el("button", "ffs-sw-pick"); b.type = "button"; b.dataset.a = k; b.setAttribute("role", "radio");
      const dot = el("span", "ffs-sw"); dot.style.setProperty("--swl", A[k][0]); dot.style.setProperty("--swd", A[k][1]);
      b.appendChild(dot); b.appendChild(el("span", "ffs-sw-name", FFSLook.NAMES[k]));
      b.addEventListener("click", () => { set("accent", k); paint(); });
      sw.appendChild(b);
    });
    paint();
    v.appendChild(choice("Text size", [["small", "Small"], ["default", "Default"], ["large", "Large"]], () => prefs.text || "default", (x) => set("text", x)));
    v.appendChild(choice("Block screen", [["suite", "Dark"], ["black", "Pure black"]], () => prefs.blackBlock ? "black" : "suite", (x) => set("blackBlock", x === "black")));
  };
})();
