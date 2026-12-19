// rules-highlight-ui.js — colours the written-rules box: a see-through copy of the text sits behind the real
// text box and colours the action word, sites, numbers, quoted words and notes. The text box stays the only
// thing you type into; with Appearance > "Colour in the rules editor" off, none of this is shown.
(function () {
  "use strict";
  const ta = document.getElementById("rules-text");
  if (!ta || !window.FFSRulesText) return;
  const ACTIONS = (window.FFSDescribe && FFSDescribe.ACTIONS) || ["allow", "block", "unallow", "unblock", "limit", "check", "uncheck", "hide", "unhide", "downtime", "define", "use", "lock", "ai", "friction", "scroll", "goal", "ask", "intent"];
  const KW = ["when", "delay", "priority", "message", "except", "instant", "dry", "words", "fallback", "friction", "prefilter", "trial", "on", "and", "or", "not", "until", "from", "to", "under", "per", "every", "pause", "daily", "weekdays", "weekends", "weekly", "week", "day", "screens", "visit", "clean", "days", "downtime", "sleep", "usage", "device", "phone", "desktop", "everything", "otherwise", "sun", "mon", "tue", "wed", "thu", "fri", "sat", "strikes", "any", "host", "site", "url", "search"];
  const wrap = document.createElement("div"); wrap.className = "ffs-editor";
  const gut = document.createElement("div"); gut.className = "ffs-gutter"; gut.setAttribute("aria-hidden", "true");
  const gin = document.createElement("div"); gin.className = "ffs-gin"; gut.appendChild(gin);
  const stack = document.createElement("div"); stack.className = "ffs-stack";
  const hl = document.createElement("pre"); hl.className = "ffs-hl"; hl.setAttribute("aria-hidden", "true");
  ta.parentNode.insertBefore(wrap, ta); wrap.appendChild(gut); wrap.appendChild(stack); stack.appendChild(ta); stack.appendChild(hl);
  ta.style.display = "block";
  let probs = {}; // line index -> { bad, text } for the gutter markers

  const span = (cls, text) => { const s = document.createElement("span"); if (cls) s.className = cls; s.textContent = text; return s; };
  function paintLine(line, out0, idx) {
    const out = document.createElement("span"); out.className = "ln" + (probs[idx] && probs[idx].bad ? " ln-bad" : "");
    out0.appendChild(out);
    if (!line.trim()) out.appendChild(document.createTextNode("\u200b"));
    paintLine2(line, out);
  }
  function paintLine2(line, out) {
    const trimmed = line.trim();
    if (!trimmed) { out.appendChild(document.createTextNode(line)); return; }
    if (trimmed[0] === "#") { out.appendChild(span("t-com", line)); return; }
    let bad = false;
    try { const p = FFSRulesText.parseLine(line, {}); bad = p.kind === "error" && /^Unknown (action|feature)/.test(p.error); } catch (e) { /* ignore */ }
    const parts = line.match(/"[^"]*"?|\s+|\S+/g) || [];
    let seenAction = false, rest = false;
    parts.forEach((tok) => {
      if (rest) { out.appendChild(span("t-com", tok)); return; }
      if (/^\s+$/.test(tok)) { out.appendChild(document.createTextNode(tok)); return; }
      if (tok[0] === "#") { rest = true; out.appendChild(span("t-com", tok)); return; }
      if (tok[0] === '"') { out.appendChild(span("t-str", tok)); return; }
      if (/^\[[^\]]*\]$/.test(tok) && !seenAction) { out.appendChild(span("t-kw", tok)); return; }
      const w = tok.replace(/[,]+$/, "").toLowerCase();
      if (!seenAction) {
        seenAction = true;
        out.appendChild(span(ACTIONS.indexOf(w) !== -1 ? "t-act-" + w : "t-bad", tok));
        return;
      }
      if (KW.indexOf(w) !== -1) out.appendChild(span("t-kw", tok));
      else if (/^[\d:.\-–]+[a-z]*$/i.test(w) && /\d/.test(w)) out.appendChild(span("t-num", tok));
      else if (/[./]/.test(w) || /^app:/.test(w) || /^\*/.test(w)) out.appendChild(span(bad ? "t-bad" : "t-site", tok));
      else out.appendChild(document.createTextNode(tok));
    });
  }
  function sync() {
    const cs = getComputedStyle(ta);
    ["fontFamily", "fontSize", "fontWeight", "lineHeight", "letterSpacing", "tabSize", "paddingTop", "paddingLeft", "borderTopWidth", "borderLeftWidth"].forEach((k) => { hl.style[k] = cs[k]; });
    const sb = Math.max(0, ta.offsetWidth - ta.clientWidth - (parseFloat(cs.borderLeftWidth) || 0) - (parseFloat(cs.borderRightWidth) || 0));
    hl.style.paddingRight = (parseFloat(cs.paddingRight) + sb) + "px";
    hl.style.paddingBottom = cs.paddingBottom;
    hl.style.borderRadius = cs.borderRadius;
    hl.scrollTop = ta.scrollTop; hl.scrollLeft = ta.scrollLeft;
    ["fontFamily", "fontSize", "lineHeight"].forEach((k) => { gin.style[k] = cs[k]; });
    gin.style.transform = "translateY(" + (-ta.scrollTop) + "px)";
  }
  // line numbers: one per written line, placed where that line starts (wrapped lines keep one number)
  function layoutGutter() {
    const spans = hl.querySelectorAll(".ln");
    const bt = parseFloat(getComputedStyle(hl).borderTopWidth) || 0;
    const pt = 0;
    gin.textContent = "";
    const digits = String(Math.max(1, spans.length)).length;
    gut.style.minWidth = (digits + 2.4) + "ch";
    spans.forEach((sp, i) => {
      const d = document.createElement("div");
      d.className = "ffs-gn" + (probs[i] ? (probs[i].bad ? " bad" : " warn") : "");
      d.style.top = (sp.offsetTop + bt + pt) + "px";
      d.textContent = String(i + 1);
      if (probs[i]) {
        d.title = probs[i].text;
        d.dataset.line = String(i);
        d.addEventListener("click", () => selectLine(i));
      }
      gin.appendChild(d);
    });
    gin.style.height = hl.scrollHeight + "px";
  }
  function selectLine(i) {
    const lines = ta.value.split("\n");
    const start = lines.slice(0, i).join("\n").length + (i ? 1 : 0);
    ta.focus(); ta.setSelectionRange(start, start + lines[i].length);
    const sp = hl.querySelectorAll(".ln")[i];
    if (sp) ta.scrollTop = Math.max(0, sp.offsetTop - ta.clientHeight / 2);
  }
  function findProblems(v) {
    probs = {};
    try {
      FFSRulesText.parseAll(v.split("\n")).forEach((p, i) => {
        if (p.error) probs[i] = { bad: true, text: "Line " + (i + 1) + ": " + p.error };
        else if (p.warning || p.note) probs[i] = { bad: false, text: "Line " + (i + 1) + ": " + (p.warning || p.note) };
      });
    } catch (e) { probs = {}; }
  }
  // the box is as tall as its lines, so Save stays in reach; a long list scrolls inside it
  function fit() {
    if (!ta.clientWidth) return;
    const keep = ta.scrollTop;
    ta.rows = 3; ta.style.height = "auto";
    const want = Math.min(ta.scrollHeight + 4, Math.max(200, Math.round(window.innerHeight * 0.55)));
    ta.style.height = want + "px"; ta.scrollTop = keep;
  }
  let lastW = 0;
  let last = null;
  function paint() {
    const v = ta.value;
    if (v !== last) {
      last = v; hl.textContent = ""; findProblems(v);
      v.split("\n").forEach((l, i, a) => { paintLine(l, hl, i); if (i < a.length - 1) hl.appendChild(document.createTextNode("\n")); });
      hl.appendChild(document.createTextNode("\n "));
      fit(); sync(); layoutGutter(); lastW = ta.clientWidth;
      return;
    }
    const short = ta.scrollHeight > ta.clientHeight + 1 && ta.offsetHeight < Math.max(200, Math.round(window.innerHeight * 0.55)) - 2; // the font or the page settled after the last fit
    if (ta.clientWidth !== lastW || short) { lastW = ta.clientWidth; fit(); layoutGutter(); }
    sync();
  }
  // programmatic changes to the text (revert, presets, the guide) also repaint
  try {
    const d = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value");
    Object.defineProperty(ta, "value", { configurable: true, get() { return d.get.call(this); }, set(v) { d.set.call(this, v); paint(); } });
  } catch (e) { /* ignore */ }
  ["input", "keyup", "scroll", "focus", "ffs-rules-set"].forEach((ev) => ta.addEventListener(ev, paint));
  try { new ResizeObserver(() => { sync(); if (ta.clientWidth !== lastW) { lastW = ta.clientWidth; layoutGutter(); } }).observe(ta); } catch (e) { /* ignore */ }
  window.addEventListener("resize", sync);
  window.ffsHighlight = function () { last = null; paint(); };
  window.ffsSelectLine = selectLine;
  window.ffsLineProblems = function () { return JSON.parse(JSON.stringify(probs)); };
  paint();
  setInterval(paint, 1500); // catches the textarea being resized or shown for the first time
})();
