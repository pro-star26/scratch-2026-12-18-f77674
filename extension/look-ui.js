// look-ui.js — how the settings look: colour, background, corners, text, and the order of things. Appearance only:
// nothing here touches a rule, and hiding a card from History changes nothing about what is blocked.
(function () {
  "use strict";
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  // [light, dark]
  const ACCENTS = { blue: ["#0062cc", "#4a9cff"], indigo: ["#4b45c6", "#8e8aff"], purple: ["#8032b8", "#c58cff"], pink: ["#b8246a", "#ff7ab5"],
    red: ["#b3261e", "#ff7a70"], orange: ["#a54b00", "#ffa24d"], green: ["#1c7a3c", "#4fd07a"], teal: ["#00717a", "#3fd0da"], graphite: ["#4a4a52", "#c7c7d1"] };
  const BGS = { plain: null, warm: [["#f6f1e8", "#fffdf8", "#efe8da"], ["#17130f", "#241f19", "#322b23"]], cool: [["#eaf0f8", "#ffffff", "#e8eef7"], ["#0d121b", "#171f2c", "#222c3d"]],
    mint: [["#ebf5ee", "#ffffff", "#e6f1e9"], ["#0d1510", "#17221a", "#213026"]], black: [["#ffffff", "#f4f4f6", "#e9e9ee"], ["#000000", "#0e0e10", "#1a1a1e"]] };
  const TODAY = [["time", "Time spent and records"], ["limits", "Limits"], ["ai", "Who checked"], ["more", "Also running"]];
  const PAGES = {
    today: ["Today page", [["status", "Status"], ["stats", "Next downtime and blocks"], ["waiting", "Waiting to apply"], ["time", "Time on sites today"], ["quick", "Quick actions"], ["weekly", "Weekly report (Sundays)"]]],
    rules: ["Rules page", [["delay", "Default delay"], ["editor", "Your rules"], ["blocked", "Blocked right now"], ["tools", "Tools"]]],
    accountability: ["Protection page", [["delay", "Default delay"], ["loosen", "Making loosening harder"], ["phone", "This phone (Android only)"]]],
    settings: ["Settings page", [["ai", "AI"], ["devices", "Your devices"], ["browser", "This browser"], ["help", "Help"]]]
  };
  const TABS = [["today", "Today"], ["rules", "Rules"], ["accountability", "Protection"], ["report", "History"], ["settings", "Settings"]];
  const ordered = (all, saved) => (saved || []).filter((id) => all.some((a) => a[0] === id)).concat(all.map((a) => a[0]).filter((id) => (saved || []).indexOf(id) === -1));
  const readable = (hex) => { const n = parseInt(hex.slice(1), 16); return (0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) > 150 ? "#000000" : "#ffffff"; };

  window.ffsLook = function (p) {
    let tag = document.getElementById("ffs-look-style");
    if (!tag) { tag = el("style"); tag.id = "ffs-look-style"; document.head.appendChild(tag); }
    const a = p.accent === "custom" && /^#[0-9a-f]{6}$/i.test(p.custom) ? [p.custom, p.custom] : ACCENTS[p.accent] || ACCENTS.blue;
    const bg = BGS[p.bg];
    const light = "html[data-theme] body.ffs-ui", dark = 'html[data-theme="dark"] body.ffs-ui';
    let css = light + "{--accent:" + a[0] + ";--on-accent:" + readable(a[0]) + (bg ? ";--bg:" + bg[0][0] + ";--surface:" + bg[0][1] + ";--surface2:" + bg[0][2] : "") + "}";
    css += dark + "{--accent:" + a[1] + ";--on-accent:" + readable(a[1]) + (bg ? ";--bg:" + bg[1][0] + ";--surface:" + bg[1][1] + ";--surface2:" + bg[1][2] : "") + "}";
    ordered(TODAY, p.today).forEach((id, i) => { css += light + ' .ffs-view[data-view="report"] ' + (id === "time" ? '> [data-sub="report"]' : '[data-card="' + id + '"]') + "{order:" + (i + 1) + (p.todayOff.indexOf(id) !== -1 ? ";display:none !important" : "") + "}"; });
    Object.keys(PAGES).forEach((page) => {
      const v = document.querySelector('.ffs-view[data-view="' + page + '"]'); if (!v) return;
      const blocks = [].filter.call(v.children, (n) => n.classList.contains("ffs-block")); if (!blocks.length) return;
      const want = ordered(PAGES[page][1], (p.order || {})[page]);
      if (want.join() === blocks.map((b) => b.dataset.block).join()) return;
      const mark = document.createComment(""); v.insertBefore(mark, blocks[0]);
      want.forEach((id) => { const b = blocks.filter((x) => x.dataset.block === id)[0]; if (b) v.insertBefore(b, mark); });
      mark.remove();
    });
    tag.textContent = css;
    const c = document.body.classList;
    ["square", "soft", "round"].forEach((v) => c.toggle("ffs-r-" + v, p.corners === v));
    ["small", "large", "xlarge"].forEach((v) => c.toggle("ffs-t-" + v, p.size === v));
    ["serif", "mono", "rounded"].forEach((v) => c.toggle("ffs-f-" + v, p.font === v));
    ["outline", "shadow"].forEach((v) => c.toggle("ffs-c-" + v, p.cards === v));
    c.toggle("ffs-nav-top", p.nav === "top");
    const nav = document.getElementById("ffs-nav");
    if (nav) {
      // a tab added since the order was saved takes its standard place (Today is first), not the end
      const saved = (p.tabs || []).slice(); if (saved.length && saved.indexOf("today") === -1) saved.unshift("today");
      const want = ordered(TABS, saved);
      const have = [].map.call(nav.querySelectorAll(".ffs-nav-btn"), (b) => b.dataset.sec);
      if (want.join() !== have.join()) want.forEach((id) => { const b = nav.querySelector('.ffs-nav-btn[data-sec="' + id + '"]'); if (b) nav.appendChild(b); });
    }
  };

  // a list you can drag, or move with the arrows; optionally each entry can be switched off
  function sorter(title, all, get, put, off) {
    const wrap = el("div"); wrap.appendChild(el("h3", "ffs-group-h", title));
    const box = el("div", "ffs-group ffs-sort"); wrap.appendChild(box);
    let dragged = null;
    function paint() {
      box.textContent = "";
      const ids = ordered(all, get());
      ids.forEach((id, i) => {
        const name = all.filter((a) => a[0] === id)[0][1];
        const row = el("div", "ffs-sort-row"); row.draggable = true;
        row.appendChild(el("span", "ffs-grip", "⋮⋮"));
        row.appendChild(el("span", "ffs-sort-name", name));
        const move = (to) => { if (to < 0 || to >= ids.length) return; const next = ids.slice(); next.splice(i, 1); next.splice(to, 0, id); put(next); paint(); };
        [["↑", i - 1, "up"], ["↓", i + 1, "down"]].forEach(([t, to, d]) => { const b = el("button", "secondary", t); b.type = "button"; b.disabled = to < 0 || to >= ids.length; b.setAttribute("aria-label", "Move " + name + " " + d); b.addEventListener("click", () => move(to)); row.appendChild(b); });
        if (off) { const sw = el("input"); sw.type = "checkbox"; sw.checked = !off.has(id); sw.setAttribute("aria-label", "Show " + name); sw.addEventListener("change", () => { off.set(id, !sw.checked); paint(); }); row.appendChild(sw); row.classList.toggle("off", off.has(id)); }
        row.addEventListener("dragstart", (e) => { dragged = id; e.dataTransfer.setData("text/plain", id); });
        row.addEventListener("dragover", (e) => e.preventDefault());
        row.addEventListener("drop", (e) => { e.preventDefault(); if (!dragged || dragged === id) return; const next = ids.filter((x) => x !== dragged); next.splice(ids.indexOf(id), 0, dragged); dragged = null; put(next); paint(); });
        box.appendChild(row);
      });
    }
    paint(); return wrap;
  }

  window.ffsLookControls = function (v, prefs, set, choice) {
    v.appendChild(el("h3", "ffs-group-h", "Accent colour"));
    const sw = el("div", "ffs-group ffs-swatches"); v.appendChild(sw);
    const paint = () => [].forEach.call(sw.querySelectorAll("[data-a]"), (b) => { const on = b.dataset.a === prefs.accent; b.classList.toggle("on", on); b.setAttribute("aria-pressed", String(on)); });
    Object.keys(ACCENTS).forEach((k) => { const b = el("button", "ffs-sw"); b.type = "button"; b.dataset.a = k; b.title = k; b.setAttribute("aria-label", k); b.style.setProperty("--sw", ACCENTS[k][0]); b.addEventListener("click", () => { set("accent", k); paint(); }); sw.appendChild(b); });
    const own = el("label", "ffs-sw ffs-sw-own"); own.dataset.a = "custom"; own.title = "Your own colour";
    const pick = el("input"); pick.type = "color"; pick.value = prefs.custom; pick.setAttribute("aria-label", "Your own colour");
    pick.addEventListener("input", () => { prefs.custom = pick.value; set("accent", "custom"); paint(); });
    own.appendChild(pick); sw.appendChild(own); paint();
    v.appendChild(choice("Background", [["plain", "Plain"], ["warm", "Warm"], ["cool", "Cool"], ["mint", "Mint"], ["black", "Black"]], () => prefs.bg, (x) => set("bg", x)));
    v.appendChild(choice("Cards", [["filled", "Filled"], ["outline", "Outlined"], ["shadow", "Raised"]], () => prefs.cards, (x) => set("cards", x)));
    v.appendChild(choice("Corners", [["square", "Square"], ["soft", "Soft"], ["round", "Round"]], () => prefs.corners, (x) => set("corners", x)));
    v.appendChild(choice("Text size", [["small", "Small"], ["normal", "Normal"], ["large", "Large"], ["xlarge", "Larger"]], () => prefs.size, (x) => set("size", x)));
    v.appendChild(choice("Font", [["system", "System"], ["rounded", "Rounded"], ["serif", "Serif"], ["mono", "Mono"]], () => prefs.font, (x) => set("font", x)));
    v.appendChild(choice("Tabs on a wide screen", [["side", "At the side"], ["top", "Along the top"]], () => prefs.nav, (x) => set("nav", x)));
    Object.keys(PAGES).forEach((page) => {
      const s = sorter(PAGES[page][0] + ": order of sections", PAGES[page][1], () => (prefs.order || {})[page], (x) => set("order", Object.assign({}, prefs.order, { [page]: x })));
      s.dataset.arrange = page; v.appendChild(s);
    });
    const h = sorter("History page: order of sections, and what shows", TODAY, () => prefs.today, (x) => set("today", x),
      { has: (id) => prefs.todayOff.indexOf(id) !== -1, set: (id, hide) => set("todayOff", hide ? prefs.todayOff.concat(id) : prefs.todayOff.filter((x) => x !== id)) });
    h.dataset.arrange = "report"; v.appendChild(h);
    v.appendChild(sorter("Order of the tabs", TABS, () => prefs.tabs, (x) => set("tabs", x)));
    const reset = el("button", "secondary ffs-reset", "Reset appearance"); reset.type = "button";
    reset.addEventListener("click", () => {
      [["accent", "blue"], ["bg", "plain"], ["cards", "filled"], ["corners", "round"], ["size", "normal"], ["font", "system"], ["nav", "side"], ["today", []], ["todayOff", []], ["tabs", []], ["order", {}]].forEach(([k, val]) => set(k, val));
      location.reload();
    });
    v.appendChild(reset);
  };
})();
