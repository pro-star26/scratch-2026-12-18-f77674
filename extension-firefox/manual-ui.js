// manual-ui.js — lays the manual out as topic cards (open one at a time or all), with examples you can tap to copy,
// and turns keywords in explanations elsewhere into links to their topic. The words are the manual's own, in
// options.html; only the arrangement changes.
(function () {
  "use strict";
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
  // the start of each topic's title, by group
  const GROUPS = [
    ["Basics", ["Blocking and allowing", "How addresses match", "Comments and pausing", "When a rule applies", "Everything except", "Same site"]],
    ["Time", ["Time limits", "Downtime", "Scroll limit", "Goals"]],
    ["Sites and AI", ["AI category", "Search terms", "Reddit communities", "YouTube creators", "Hiding parts", "AI budget", "Archive"]],
    ["Commitment", ["Delays and locks", "No loosening until", "Friction when", "Friction on", "Precedence", "Trying something", "Dry run", "Escalation", "Slippery", "Groups", "Ask why", "Partner lock", "Accountability"]],
    ["Using the app", ["Finding your way", "While writing", "Search, block", "Tools in", "FocusLock link", "Pixel app"]],
    ["Recipes", ["Recipes"]]
  ];
  const WORDS = { "#": "Comments and pausing", block: "Blocking and allowing", allow: "Blocking and allowing", unblock: "Blocking and allowing", unallow: "Blocking and allowing",
    when: "When a rule applies", define: "When a rule applies", except: "Everything except", limit: "Time limits", usage: "Time limits", downtime: "Downtime", scroll: "Scroll limit", goal: "Goals",
    check: "AI category", uncheck: "AI category", search: "Search terms", subreddit: "Reddit communities", creator: "YouTube creators", hide: "Hiding parts", unhide: "Hiding parts",
    fallback: "AI budget", prefilter: "AI budget", words: "AI budget", instant: "AI budget", "ai budget": "AI budget", delay: "Delays and locks", lock: "Delays and locks", "lock until": "No loosening until",
    friction: "Friction when", "friction all": "Friction on", priority: "Precedence", trial: "Trying something", dry: "Dry run", "dry run": "Dry run", strikes: "Escalation",
    group: "Groups", use: "Groups", intent: "Ask why", ask: "Ask why", "partner lock": "Partner lock" };
  const topics = [];

  function copy(text, row) {
    const done = () => { row.classList.add("copied"); setTimeout(() => row.classList.remove("copied"), 900); };
    try { navigator.clipboard.writeText(text).then(done, () => {}); } catch (e) { /* ignore */ }
  }
  function code(text, note) {
    const b = el("button", "ffs-ex"); b.type = "button"; b.title = "Copy";
    b.appendChild(el("code", "", text));
    if (note) b.appendChild(el("span", "ffs-ex-note", note));
    b.addEventListener("click", () => copy(text, b));
    return b;
  }
  // a block of examples becomes one row per line, with its comment under it; indented blocks stay whole
  function examples(pre) {
    const out = el("div", "ffs-exs");
    const text = pre.textContent.replace(/\s+$/, "");
    text.split(/\n\s*\n/).forEach((chunk) => {
      const lines = chunk.split("\n");
      if (lines.some((l) => /^\s/.test(l))) { out.appendChild(code(chunk)); return; }
      lines.forEach((l) => {
        const m = l.match(/^(.*?\S)(?:\s+#\s+|\s{3,})(.*)$/);
        if (m) out.appendChild(code(m[1], m[2])); else if (l.trim()) out.appendChild(code(l.trim()));
      });
    });
    return out;
  }
  // a long paragraph becomes short points, one per sentence
  function points(p) {
    const text = p.textContent;
    if (text.length < 170) { const c = p.cloneNode(true); c.className = "ffs-mp"; return c; }
    const ul = el("ul", "ffs-points"); let li = el("li"); ul.appendChild(li);
    [].forEach.call(p.childNodes, (n) => {
      if (n.nodeType !== 3) { li.appendChild(n.cloneNode(true)); return; }
      n.textContent.split(/(?<=[.!?])\s+(?=[A-Z“"(]|$)/).forEach((part, i) => {
        if (i > 0) { li = el("li"); ul.appendChild(li); }
        li.appendChild(document.createTextNode(part));
      });
    });
    [].forEach.call(ul.querySelectorAll("li"), (x) => { if (!x.textContent.trim()) x.remove(); });
    return ul;
  }

  window.ffsBuildManual = function (view, ref) {
    const source = ref.querySelector(".ffs-ref") || ref;
    let topic = { title: "The shape of a line", nodes: [] }; const found = [topic];
    [].forEach.call(source.children, (n) => {
      if (n.tagName === "H4") { topic = { title: n.textContent.replace(/^\s*\d+[a-z]?\.\s*/, ""), nodes: [] }; found.push(topic); }
      else topic.nodes.push(n);
    });
    ref.hidden = true;
    const search = el("input"); search.type = "search"; search.id = "help-search"; search.placeholder = "Search the manual"; search.setAttribute("aria-label", "Search the manual");
    const chips = el("div", "ffs-mchips");
    const list = el("div", "ffs-mlist");
    const none = el("p", "ffs-muted", "Nothing found."); none.hidden = true;
    view.append(search, chips, list, none);
    const groupOf = (title) => { const g = GROUPS.filter((x) => x[1].some((s) => title.indexOf(s) === 0))[0]; return g ? g[0] : "Basics"; };
    ["Basics"].concat(GROUPS.slice(1).map((g) => g[0])).forEach((name) => {
      const mine = found.filter((t) => groupOf(t.title) === name);
      if (!mine.length) return;
      const h = el("h3", "ffs-group-h", name); h.dataset.group = name; list.appendChild(h);
      mine.forEach((t) => {
        const d = el("details", "ffs-topic"); d.dataset.group = name; d.dataset.title = t.title;
        const s = el("summary");
        const parts = t.title.split(": ");
        s.appendChild(el("span", "ffs-topic-t", parts[0].replace(/\s*\(.*\)$/, "")));
        const extra = parts.slice(1).join(": ") || (t.title.match(/\((.*)\)$/) || [])[1];
        if (extra) s.appendChild(el("span", "ffs-topic-k", extra));
        d.appendChild(s);
        const body = el("div", "ffs-topic-body"); d.appendChild(body);
        t.nodes.forEach((n) => { if (n.tagName === "PRE") body.appendChild(examples(n)); else if (n.tagName === "P") body.appendChild(points(n)); else body.appendChild(n.cloneNode(true)); });
        list.appendChild(d); topics.push(d);
      });
    });
    let group = "All";
    function filter() {
      const q = search.value.trim().toLowerCase(); let shown = 0;
      topics.forEach((d) => {
        const on = (group === "All" || d.dataset.group === group) && (!q || (d.dataset.title + " " + d.textContent).toLowerCase().indexOf(q) !== -1);
        d.hidden = !on; if (on) shown++;
        if (q) d.open = on && shown <= 6;
      });
      list.querySelectorAll("h3[data-group]").forEach((h) => { h.hidden = !topics.some((d) => d.dataset.group === h.dataset.group && !d.hidden); });
      none.hidden = shown > 0;
    }
    ["All"].concat(GROUPS.map((g) => g[0])).forEach((name) => {
      const b = el("button", name === "All" ? "on" : "", name); b.type = "button";
      b.addEventListener("click", () => { group = name; [].forEach.call(chips.children, (c) => c.classList.toggle("on", c === b)); filter(); });
      chips.appendChild(b);
    });
    search.addEventListener("input", filter);
    window.ffsManualReset = () => { search.value = ""; group = "All"; [].forEach.call(chips.children, (c, i) => c.classList.toggle("on", i === 0)); filter(); };
  };

  window.ffsManual = function (word) {
    const want = WORDS[word]; if (!want || !window.ffsGoto) return;
    const d = topics.filter((t) => t.dataset.title.indexOf(want) === 0)[0]; if (!d) return;
    window.ffsGoto("settings/manual");
    if (window.ffsManualReset) window.ffsManualReset();
    d.open = true;
    setTimeout(() => { d.scrollIntoView({ block: "start" }); d.classList.add("flash"); setTimeout(() => d.classList.remove("flash"), 1600); }, 60);
  };

  // ---------- keywords in explanations
  const WHERE = "#ffs-main .hint, #ffs-main .intro, #rules-help-text, #rules-preview, .ffs-delay-note, #rules-conflicts, #rules-problems";
  const PROSE = /\b(partner lock|dry run|friction|delays?|downtime|locks?|priority|trial|intent|strikes|fallback)\b|(?<![\w&/])#(?![\w])/gi;
  function link(node, word) {
    node.classList.add("ffs-kw"); node.tabIndex = 0; node.setAttribute("role", "link"); node.dataset.kw = word; node.title = "What is " + word + "?";
  }
  function keyFor(text) {
    const t = text.trim().toLowerCase();
    if (!t) return null;
    if (t[0] === "#") return "#";
    const two = t.split(/\s+/).slice(0, 2).join(" ");
    return WORDS[two] ? two : WORDS[t.split(/\s+/)[0]] ? t.split(/\s+/)[0] : null;
  }
  function decorate(box) {
    if (box.closest('[data-view="settings/manual"], #rules-reference')) return;
    box.querySelectorAll("code:not(.ffs-kw)").forEach((c) => { if (c.closest("pre, button, a, label")) return; const k = keyFor(c.textContent); if (k) link(c, k); });
    const seen = new Set([].map.call(box.querySelectorAll(".ffs-kw"), (n) => n.dataset.kw));
    const walker = document.createTreeWalker(box, NodeFilter.SHOW_TEXT);
    const texts = []; while (walker.nextNode()) texts.push(walker.currentNode);
    texts.forEach((n) => {
      if (n.parentNode.closest("code, pre, button, a, label, textarea, select, option, .ffs-kw")) return;
      const s = n.textContent; PROSE.lastIndex = 0;
      let m, last = 0; const frag = document.createDocumentFragment();
      while ((m = PROSE.exec(s))) {
        let word = m[0].toLowerCase(); if (!WORDS[word]) word = word.replace(/s$/, "");
        if (!WORDS[word] || seen.has(word)) continue;
        seen.add(word);
        frag.appendChild(document.createTextNode(s.slice(last, m.index)));
        const span = el("span", "", m[0]); link(span, word); frag.appendChild(span);
        last = m.index + m[0].length;
      }
      if (last) { frag.appendChild(document.createTextNode(s.slice(last))); n.replaceWith(frag); }
    });
  }
  let queued = 0;
  function sweep() { queued = 0; document.querySelectorAll(WHERE).forEach(decorate); }
  const go = (e) => { const k = e.target.closest && e.target.closest(".ffs-kw"); if (!k) return; e.preventDefault(); e.stopPropagation(); window.ffsManual(k.dataset.kw); };
  document.addEventListener("click", go, true);
  document.addEventListener("keydown", (e) => { if (e.key === "Enter" && e.target.classList && e.target.classList.contains("ffs-kw")) go(e); }, true);
  function start() {
    const main = document.getElementById("ffs-main");
    if (!main) { setTimeout(start, 200); return; }
    new MutationObserver(() => { if (!queued) queued = setTimeout(sweep, 250); }).observe(main, { childList: true, subtree: true, characterData: true });
    sweep();
  }
  start();
})();
