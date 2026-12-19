// rules-ui.js — the Rules tab: the rules editor (written rules, see rules-text.js),
// the page tester, and a read-only view of the other settings as rules.
// Loaded before options.js; uses currentSettings, setSettings, queuePending,
// cancelPending, refresh, flashStatus, formatWhen, effDue from it.

let rulesDirty = false;
const RULES_MAX_SYNC_CHARS = 7600; // chrome.storage.sync allows 8192 bytes per item; `sites` is one item

function activeRuleLines() {
  const r = currentSettings.sites.rules;
  return r && Array.isArray(r.lines) ? r.lines : [];
}

// The editor's text as stored lines: group blocks expanded (`group x:` + indented lines -> `use x` + `[x] …`).
let rulesUsageOthers = null; // time on the user's other devices (added to the counters)
function rulesTextRaw() {
  return document.getElementById("rules-text").value.split(/\r?\n/);
}
function rulesTextLines() {
  return FFSRulesText.expandGroups(rulesTextRaw()).lines.map((l) => l.trim());
}

function validateRulesText() {
  const box = document.getElementById("rules-problems");
  const exp = FFSRulesText.expandGroups(rulesTextRaw());
  const parsed = FFSRulesText.parseAll(exp.lines.map((l) => l.trim()));
  const errors = parsed.filter((p) => p.kind === "error");
  exp.errors.forEach((e) => errors.push({ n: e.n, error: e.error, kind: "error", fromGroup: true }));
  const warns = parsed.filter((p) => p.warning || p.note);
  box.innerHTML = "";
  if (errors.length === 0 && warns.length === 0) {
    const n = parsed.filter((p) => p.kind === "rule").length;
    box.textContent = n === 0 ? "No rules yet." : n + (n === 1 ? " rule" : " rules") + ", no problems.";
    renderConflicts(exp.lines.map((l) => l.trim()));
    return parsed;
  }
  errors.forEach((p) => {
    const d = document.createElement("div");
    d.className = "ffs-err";
    d.textContent = "Line " + p.n + ": " + p.error;
    box.appendChild(d);
  });
  warns.forEach((p) => {
    const d = document.createElement("div");
    d.textContent = "Line " + p.n + (p.note && !p.warning ? ": " + p.note : " (note): " + p.warning);
    box.appendChild(d);
  });
  renderConflicts([]);
  return parsed;
}

// Contradictions and lines that can never matter (works on the typed text, so you see them before saving).
function renderConflicts(lines) {
  const box = document.getElementById("rules-conflicts");
  if (!box) return;
  box.innerHTML = "";
  let found = [];
  try { found = FFSRulesText.findConflicts(lines); } catch (e) { found = []; }
  found.sort((a, b) => (a.level === b.level ? 0 : a.level === "warn" ? -1 : 1)).slice(0, 12).forEach((c) => {
    const d = document.createElement("div");
    d.className = "ffs-conflict " + c.level;
    const t = document.createElement("div");
    t.textContent = (c.level === "warn" ? "Conflict: " : "Note: ") + c.msg.replace(/[Ll]ines? \d+( and \d+)?/g, (m) => m);
    d.appendChild(t);
    c.lines.forEach((n) => { const code = document.createElement("code"); code.textContent = n + ": " + (lines[n - 1] || ""); d.appendChild(code); });
    box.appendChild(d);
  });
}

function renderRulesEditor() {
  const ta = document.getElementById("rules-text");
  if (!ta) return;
  if (!rulesDirty && document.activeElement !== ta) { ta.value = FFSRulesText.collapseGroups(activeRuleLines()).join("\n"); ta.dispatchEvent(new Event("ffs-rules-set")); }
  validateRulesText();

  renderChanges();
}

function changeRow(tag, cls, text, extra) {
  const d = document.createElement("div");
  d.className = "ffs-change-row";
  const t = document.createElement("span");
  t.className = "tag " + cls;
  t.textContent = tag;
  const s = document.createElement("span");
  s.textContent = text;
  d.appendChild(t);
  d.appendChild(s);
  if (extra) d.appendChild(extra);
  return d;
}

function emptyNote(el, text) {
  const d = document.createElement("div");
  d.className = "hint";
  d.textContent = text;
  el.appendChild(d);
}

// The "Changes" sub-tab: unsaved edits, changes waiting out a delay, paused (commented-out) rules and notes.
function renderChanges() {
  const draftEl = document.getElementById("rules-draft");
  if (!draftEl) return;
  const saved = activeRuleLines();
  const waiting = (currentSettings.pending || []).filter((p) => p.list === "rulesLine");

  // unsaved edits
  draftEl.innerHTML = "";
  const ta = document.getElementById("rules-text");
  let draftCount = 0;
  if (ta) {
    const delaySec = (currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0;
    const diff = FFSRulesText.diffLines(saved, rulesTextLines(), delaySec);
    const mark = (x) => (x.instant || !x.delaySeconds ? "applies instantly" : "waits " + formatDuration(x.delaySeconds));
    diff.removes.forEach((x) => { draftCount++; draftEl.appendChild(changeRow("remove", "remove", x.line + "   (" + mark(x) + ")")); });
    diff.adds.forEach((x) => { draftCount++; draftEl.appendChild(changeRow("add", "add", x.line + "   (" + mark(x) + ")")); });
  }
  if (!draftCount) emptyNote(draftEl, "No unsaved edits.");

  // waiting for a delay
  const container = document.getElementById("rules-pending");
  container.innerHTML = "";
  waiting.forEach((item) => {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.textContent = "Cancel";
    btn.addEventListener("click", () => cancelPending(item.id));
    const row = changeRow(item.action === "add" ? "will add" : "will remove", item.action === "add" ? "add" : "remove",
      item.value + (item.reason ? "   (reason: " + item.reason + ")" : ""), btn);
    const w = document.createElement("span"); w.className = "ffs-wait-when"; w.textContent = waitWords(item);
    row.insertBefore(w, btn);
    container.appendChild(row);
  });
  if (!waiting.length) emptyNote(container, "Nothing is waiting.");

  // dry-run rules: a weekly look at what they would have blocked
  const dryEl = document.getElementById("rules-dry-review");
  if (dryEl) {
    dryEl.innerHTML = "";
    try {
      chrome.storage.local.get("ffs_dry_v1", (o) => {
        dryEl.innerHTML = "";
        const dry = (o && o.ffs_dry_v1) || {};
        const lines = rulesTextLines();
        const dryLines = lines.filter((l) => /^block\s/i.test(l.trim()) && /\sdry(\s|$)/.test(l));
        if (!dryLines.length) { emptyNote(dryEl, "No dry-run rules. Add the word dry to the end of a block line to try it out."); return; }
        dryLines.forEach((l) => {
          const key = l.trim();
          const e = dry[key] || { n: 0, hosts: {}, first: 0 };
          const first = e.first || 0;
          const ageDays = first ? (Date.now() - first) / 86400000 : 0;
          const due = ageDays >= 7;
          const top = Object.keys(e.hosts || {}).sort((a, b) => e.hosts[b] - e.hosts[a]).slice(0, 3).join(", ");
          const msg = key + "   \u2014 would have blocked " + e.n + (e.n === 1 ? " page" : " pages") + (top ? " (mostly " + top + ")" : "") +
            (!first ? ". Nothing matched yet." : due ? " in " + Math.floor(ageDays) + " days. Ready to review." : ". Review in " + Math.max(1, Math.ceil(7 - ageDays)) + " days.");
          const wrap = document.createElement("span");
          const real = document.createElement("button");
          real.type = "button"; real.textContent = "Make it real";
          real.addEventListener("click", () => {
            const ta2 = document.getElementById("rules-text");
            const arr = ta2.value.split("\n");
            const i = arr.findIndex((x) => x.trim() === key);
            if (i === -1) { flashStatus("That line has changed in the editor.", 4000); return; }
            const at = arr[i].lastIndexOf(" dry");
            if (at === -1 || arr[i].slice(at).indexOf('"') !== -1) { flashStatus("Couldn't find the word dry to remove.", 4000); return; }
            arr[i] = arr[i].slice(0, at) + arr[i].slice(at + 4);
            ta2.value = arr.join("\n");
            rulesDirty = true; validateRulesText(); renderChanges(); showRulesSub("commands");
            flashStatus("The word dry is removed in the editor. Press Save rules to start blocking.", 6000);
          });
          wrap.appendChild(real);
          dryEl.appendChild(changeRow(due ? "review" : "testing", due ? "add" : "remove", msg, wrap));
        });
      });
    } catch (e) { /* ignore */ }
  }

  // channels the AI has judged the same way several times
  const sugEl = document.getElementById("rules-suggest");
  if (sugEl) {
    sugEl.innerHTML = "";
    try {
      chrome.storage.local.get("ffs_channel_stats_v1", (o) => {
        sugEl.innerHTML = "";
        const stats = (o && o.ffs_channel_stats_v1) || {};
        const have = rulesTextLines().join("\n").toLowerCase();
        const sugs = [];
        Object.keys(stats).forEach((h) => {
          const r = stats[h];
          const total = r.blocked + r.ok;
          const top = Object.keys(r.cats || {}).sort((a, b) => r.cats[b] - r.cats[a])[0];
          if (h.indexOf("site:") === 0) { // a website (not a channel): trust list
            const host = h.slice(5);
            if (!host || have.indexOf(host) !== -1) return;
            if (r.blocked === 0 && r.ok >= 8) sugs.push({ line: "allow " + host, why: "passed the AI check " + r.ok + " times and was never blocked; allowing it stops the AI being asked (and paid) about it", score: r.ok });
            else if (r.blocked >= 5 && r.blocked / total >= 0.9) sugs.push({ line: "block " + host, why: "blocked " + r.blocked + " of " + total + " times (mostly " + (top || "your categories") + "); blocking it by name saves the check", score: r.blocked });
            return;
          }
          if (have.indexOf(h) !== -1) return;
          if (r.blocked >= 3 && r.blocked / total >= 0.75) sugs.push({ line: "block creator " + h, why: r.blocked + " of " + total + " videos were blocked" + (top ? " (mostly " + top + ")" : ""), score: r.blocked });
          else if (r.blocked === 0 && r.ok >= 6) sugs.push({ line: "allow creator " + h, why: "all " + r.ok + " videos passed the AI check; this skips the check next time", score: r.ok });
        });
        chrome.storage.local.get("ffs_history_v1", (ho) => {
        sugs.sort((a, b) => b.score - a.score);
        if (!sugs.length) { emptyNote(sugEl, "No suggestions yet. They appear after the AI has judged a channel or site several times."); return; }
        sugs.slice(0, 8).forEach((sg) => {
          const btn = document.createElement("button");
          btn.type = "button";
          btn.textContent = "Add to editor";
          btn.addEventListener("click", () => {
            const ta2 = document.getElementById("rules-text");
            ta2.value = (ta2.value.replace(/\s+$/, "") + "\n" + sg.line).replace(/^\n/, "");
            rulesDirty = true;
            validateRulesText();
            renderChanges();
            showRulesSub("commands");
            flashStatus("Added to the editor. Press Save rules to apply it.", 5000);
          });
          sugEl.appendChild(changeRow("suggest", sg.line.indexOf("block") === 0 ? "remove" : "add", sg.line + "   — " + sg.why, btn));
        });
        });
      });
    } catch (e) { /* ignore */ }
  }

  // log of loosening changes, with the reasons given
  renderRulesHistory();
  const logEl = document.getElementById("rules-log");
  if (logEl) {
    logEl.innerHTML = "";
    try {
      chrome.storage.local.get("ffs_change_log", (o) => {
        const log = ((o && o.ffs_change_log) || []).slice(-30).reverse();
        logEl.innerHTML = "";
        if (!log.length) { emptyNote(logEl, "Nothing logged yet."); return; }
        log.forEach((e) => logEl.appendChild(changeRow(e.action === "add" ? "added" : "removed", e.action === "add" ? "add" : "remove", formatWhen(e.t) + "   " + e.line + (e.reason ? "   — " + e.reason : ""))));
      });
    } catch (e) { /* ignore */ }
  }

  // paused and notes (from the saved lines)
  const pausedEl = document.getElementById("rules-paused");
  const notesEl = document.getElementById("rules-notes");
  pausedEl.innerHTML = "";
  notesEl.innerHTML = "";
  let paused = 0, notes = 0;
  saved.forEach((l) => {
    const t = String(l).trim();
    if (t[0] !== "#") return;
    const inner = t.replace(/^#+\s*/, "");
    const p = inner ? FFSRulesText.parseAll([inner])[0] : null;
    if (p && (p.kind === "rule" || p.kind === "define" || p.kind === "foreign")) {
      paused++;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Switch back on";
      btn.addEventListener("click", () => {
        const ta2 = document.getElementById("rules-text");
        const ls = rulesTextLines();
        const i = ls.indexOf(t);
        if (i !== -1) ls[i] = inner;
        ta2.value = FFSRulesText.collapseGroups(ls).join("\n");
        rulesDirty = true;
        validateRulesText();
        renderChanges();
        showRulesSub("commands");
        flashStatus("Line switched on in the editor. Press Save rules to apply it.", 5000);
      });
      pausedEl.appendChild(changeRow("paused", "", inner, btn));
    } else if (inner) {
      notes++;
      notesEl.appendChild(changeRow("note", "", inner));
    }
  });
  if (!paused) emptyNote(pausedEl, "No paused rules. Put a # in front of a line to pause it.");
  if (!notes) emptyNote(notesEl, "No notes.");

  const badge = document.getElementById("rules-changes-badge");
  if (badge) {
    const n = draftCount + waiting.length;
    badge.hidden = n === 0;
    badge.textContent = String(n);
  }
}

// durations and times: the one formatter (FFSFormat in clock.js, SUITE-SPEC.md §8)
function formatDuration(sec) { return FFSFormat.dur(sec); }

// ---------- Report (history of the last weeks) ----------
let reportOffset = 0;
let reportLast = null;

function fmtDur(sec) { return FFSFormat.dur(sec); }
function fmtHour(h) { return (h < 10 ? "0" : "") + h + ":00"; }

function statCard(value, label, delta, worseWhenUp) {
  const d = document.createElement("div");
  d.className = "ffs-stat";
  const b = document.createElement("b");
  b.textContent = value;
  const sp = document.createElement("span");
  sp.textContent = label;
  d.append(b, sp);
  if (delta) {
    const dl = document.createElement("span");
    dl.style.display = "block";
    dl.className = delta.cls;
    dl.textContent = delta.text;
    d.appendChild(dl);
  }
  return d;
}
function deltaOf(cur, prev, fmt, worseWhenUp) {
  if (prev === 0 && cur === 0) return null;
  const diff = cur - prev;
  if (diff === 0) return { cls: "", text: "same as the week before" };
  const up = diff > 0;
  return { cls: (up === worseWhenUp) ? "up" : "down", text: (up ? "▲ " : "▼ ") + fmt(Math.abs(diff)) + " vs the week before" };
}

// "This week, all devices" (SUITE-SPEC.md §9): every device's last 7 days from its device file, this browser's own
// worked out now. Shown only when the suite folder has another device that sends `days`.
async function weekAllInto(body, history) {
  if (typeof FFSSuite === "undefined" || !FFSSuite.weekAll) return;
  const now = Date.now();
  const st = await chrome.storage.local.get(["ffs_devices_v1", FFSSuite.FOCUS_LOG_KEY]);
  const data = st.ffs_devices_v1 || { list: [] };
  const mine = FFSSuite.myDays(history, st[FFSSuite.FOCUS_LOG_KEY] || [], now);
  const list = (data.list || []).map((d) => d.id === data.self ? Object.assign({}, d, { days: mine }) : d);
  if (!list.some((d) => d.id === data.self)) list.unshift({ id: "self", name: "This browser", days: mine });
  const w = FFSSuite.weekAll(list, now);
  if (w.rows.length < 2) return;
  const card = document.createElement("div");
  card.className = "ffs-weekall";
  const h = document.createElement("div");
  h.className = "ffs-today-h"; h.style.marginTop = "14px"; h.textContent = "This week, all devices";
  const grid = document.createElement("div");
  grid.className = "ffs-td-stats";
  const stat = (l, v) => { const c = document.createElement("div"); c.className = "ffs-td-stat"; const a = document.createElement("div"); a.className = "ffs-td-stat-l"; a.textContent = l; const b = document.createElement("div"); b.className = "ffs-td-stat-v"; b.textContent = v; c.append(a, b); return c; };
  grid.append(stat("Focus", FFSFormat.mins(w.total.focusMinutes)), stat("Blocked", String(w.total.blocked)), stat("Limited", FFSFormat.mins(w.total.limitedMinutes)));
  const rows = document.createElement("div");
  rows.className = "ffs-td-card"; rows.style.marginTop = "10px";
  w.rows.forEach((r) => {
    const d = document.createElement("div"); d.className = "ffs-td-row";
    const n = document.createElement("span"); n.style.flex = "1"; n.textContent = r.id === data.self || r.id === "self" ? r.name + " (this browser)" : r.name;
    const v = document.createElement("span"); v.className = "ffs-td-stat-s"; v.style.fontVariantNumeric = "tabular-nums";
    v.textContent = "Focus " + FFSFormat.mins(r.focusMinutes) + " · Blocked " + r.blocked + " · Limited " + FFSFormat.mins(r.limitedMinutes);
    d.append(n, v); rows.appendChild(d);
  });
  card.append(h, grid, rows);
  body.appendChild(card);
}

async function renderReport() {
  const body = document.getElementById("report-body");
  if (!body) return;
  let history = {};
  try { history = (await chrome.storage.local.get("ffs_history_v1")).ffs_history_v1 || {}; } catch (e) { /* ignore */ }
  const rep = FFSLimits.buildReport(history, Date.now(), reportOffset);
  reportLast = rep;
  document.getElementById("report-this").classList.toggle("active", reportOffset === 0);
  document.getElementById("report-last").classList.toggle("active", reportOffset === 1);
  body.innerHTML = "";
  let hadLog = false; try { hadLog = ((await chrome.storage.local.get("ffs_change_log")).ffs_change_log || []).length > 0; } catch (e) { /* ignore */ }
  if (!Object.keys(history).length && !hadLog && window.ffsEmptyCard) {
    body.appendChild(ffsEmptyCard("Nothing recorded yet.", ["Add rule", () => ffsStartSimple("block")]));
    return;
  }

  const grid = document.createElement("div");
  grid.className = "ffs-stat-grid";
  grid.appendChild(statCard(String(rep.totalStrikes), "block screens shown", deltaOf(rep.totalStrikes, rep.prev.totalStrikes, String, true)));
  grid.appendChild(statCard(fmtDur(rep.totalSecs), "time on watched sites", deltaOf(rep.totalSecs, rep.prev.totalSecs, fmtDur, true)));
  grid.appendChild(statCard(rep.cleanDays + " of " + rep.elapsedDays, "days with no block screen", null));
  if (rep.busiest) grid.appendChild(statCard(rep.busiest.label, "busiest day (" + rep.busiest.strikes + " blocks)", null));
  body.appendChild(grid);
  addStreakCards(grid);
  body.appendChild(cleanCalendar(history));

  // days
  const h1 = document.createElement("div");
  h1.className = "ffs-today-h";
  h1.style.marginTop = "14px";
  h1.textContent = "Block screens per day (time on watched sites underneath)";
  body.appendChild(h1);
  const maxS = Math.max(1, ...rep.days.map((d) => d.strikes));
  const row = document.createElement("div");
  row.className = "ffs-days";
  rep.days.forEach((d) => {
    const c = document.createElement("div");
    c.className = "ffs-day" + (d.strikes ? "" : " empty") + (d.future ? " future" : "") + (d.today ? " today" : "");
    const n = document.createElement("span");
    n.textContent = d.future ? "" : String(d.strikes);
    const bar = document.createElement("i");
    bar.style.height = Math.max(2, Math.round((d.strikes / maxS) * 80)) + "px";
    const lab = document.createElement("b");
    lab.textContent = d.label;
    lab.style.fontWeight = d.today ? "700" : "500";
    const t = document.createElement("span");
    t.textContent = d.future ? "" : fmtDur(d.secs);
    c.append(n, bar, lab, t);
    row.appendChild(c);
  });
  body.appendChild(row);
  if (reportOffset === 0) { try { await weekAllInto(body, history); } catch (e) { /* the other cards still show */ } }
  try {
    goalsInto(body, (typeof activeRuleLines === "function" ? activeRuleLines() : []), history, Date.now());
    longViewInto(body, history, Date.now());
    whyInto(body, Date.now());
  } catch (e) { /* ignore */ }

  // sites
  const listSection = (title, items, fmt) => {
    if (!items.length) return;
    const sec = todaySection(body, title);
    const max = items[0].n || 1;
    items.slice(0, 8).forEach((it) => todayMeter(sec, it.site, it.n, max, fmt(it.n)));
  };
  if (rep.ai && (rep.ai.anthropic || rep.ai.local || rep.ai.cache || rep.ai.prefilter || rep.ai.budget)) {
    const sec = todaySection(body, "AI checks this week");
    const g = document.createElement("div");
    g.className = "ffs-stat-grid";
    g.appendChild(statCard(String(rep.ai.anthropic), "Anthropic calls (these cost credits)", deltaOf(rep.ai.anthropic, rep.prev.ai ? rep.prev.ai.anthropic : 0, String, true)));
    g.appendChild(statCard(String(rep.ai.local), "local model calls (free)", null));
    g.appendChild(statCard(String(rep.ai.cache), "answered from memory", null));
    g.appendChild(statCard(String(rep.ai.prefilter), "skipped by a words filter", null));
    if (rep.ai.budget) g.appendChild(statCard(String(rep.ai.budget), "refused: AI budget used up", null));
    sec.appendChild(g);
    addSpendCards(g);
  }
  try {
    const dry = (await chrome.storage.local.get("ffs_dry_v1")).ffs_dry_v1 || {};
    const dk = Object.keys(dry).sort((a, b) => (dry[b].n || 0) - (dry[a].n || 0));
    if (dk.length) {
      const sec = todaySection(body, "Dry-run rules (nothing blocked yet)");
      dk.slice(0, 6).forEach((k) => {
        const e = dry[k];
        const top = Object.keys(e.hosts || {}).sort((a, b) => e.hosts[b] - e.hosts[a]).slice(0, 2).join(", ");
        const p = document.createElement("p");
        p.className = "ffs-sub";
        p.textContent = k + ": would have blocked " + e.n + (e.n === 1 ? " page" : " pages") + (top ? " (mostly " + top + ")" : "") + ".";
        sec.appendChild(p);
      });
    }
  } catch (e) { /* ignore */ }
  listSection("Most time (watched sites)", rep.secsBySite, fmtDur);
  listSection("Most block screens", rep.strikesBySite, (n) => n + (n === 1 ? " block" : " blocks"));

  // hours
  if (rep.totalStrikes > 0) {
    const sec = todaySection(body, "When the block screens appeared" + (rep.peakHour >= 0 ? " (most at " + fmtHour(rep.peakHour) + ")" : ""));
    const strip = document.createElement("div");
    strip.className = "ffs-hours";
    const maxH = Math.max(1, ...rep.hours);
    rep.hours.forEach((n, hh) => {
      const i = document.createElement("i");
      i.className = n ? "" : "zero";
      i.style.height = Math.max(2, Math.round((n / maxH) * 44)) + "px";
      i.title = fmtHour(hh) + ": " + n;
      strip.appendChild(i);
    });
    sec.appendChild(strip);
    const lg = document.createElement("div");
    lg.className = "ffs-hours-legend";
    ["00", "06", "12", "18", "23"].forEach((x) => { const sp = document.createElement("span"); sp.textContent = x; lg.appendChild(sp); });
    sec.appendChild(lg);
  }
  if (rep.totalStrikes === 0 && rep.totalSecs === 0) {
    const d = document.createElement("div");
    d.className = "hint";
    d.style.marginTop = "12px";
    d.textContent = reportOffset === 0 ? "Nothing recorded yet this week." : "Nothing was recorded last week.";
    body.appendChild(d);
  }
  document.getElementById("report-note").textContent = (rep.collectingSince ? "Recording since " + rep.collectingSince + ". " : "Nothing recorded yet. ") +
    "Time is counted only on sites that a limit or usage rule watches, and block screens are counted wherever one appeared. Kept on this device for about 10 weeks, never synced.";
}

function reportAsText() {
  const r = reportLast;
  if (!r) return "";
  const out = [];
  out.push("Focus Filter Suite, week of " + r.start);
  out.push("Block screens: " + r.totalStrikes + " (week before: " + r.prev.totalStrikes + ")");
  out.push("Time on watched sites: " + fmtDur(r.totalSecs) + " (week before: " + fmtDur(r.prev.totalSecs) + ")");
  out.push("Days with no block screen: " + r.cleanDays + " of " + r.elapsedDays);
  out.push("");
  r.days.filter((d) => !d.future).forEach((d) => out.push(d.label + ": " + d.strikes + " blocks, " + fmtDur(d.secs)));
  if (r.strikesBySite.length) { out.push(""); out.push("Most blocks: " + r.strikesBySite.slice(0, 5).map((x) => x.site + " " + x.n).join(", ")); }
  if (r.secsBySite.length) out.push("Most time: " + r.secsBySite.slice(0, 5).map((x) => x.site + " " + fmtDur(x.n)).join(", "));
  if (r.peakHour >= 0 && r.totalStrikes) out.push("Busiest hour: " + fmtHour(r.peakHour));
  if (r.ai && (r.ai.anthropic || r.ai.local || r.ai.cache || r.ai.prefilter)) out.push("AI: " + r.ai.anthropic + " Anthropic calls, " + r.ai.local + " local, " + r.ai.cache + " from memory, " + r.ai.prefilter + " skipped by words filter");
  return out.join("\n");
}

(function wireReport() {
  const a = document.getElementById("report-this");
  if (!a) return;
  a.addEventListener("click", () => { reportOffset = 0; renderReport(); });
  document.getElementById("report-last").addEventListener("click", () => { reportOffset = 1; renderReport(); });
  ["report-this", "report-last"].forEach((id) => document.getElementById(id).addEventListener("click", () => ["report-this", "report-last"].forEach((x) => document.getElementById(x).classList.toggle("active", x === id))));
  document.getElementById("report-copy").addEventListener("click", async () => {
    try { await navigator.clipboard.writeText(reportAsText()); flashStatus("Report copied.", 2500); } catch (e) { flashStatus("Couldn't copy. Select the numbers by hand.", 4000, true); }
  });
  setInterval(() => { const p = document.querySelector('[data-sub="report"]'); if (p && !p.hidden && p.offsetParent !== null) renderReport(); }, 30000);
})();

function showRulesSub(name) {
  document.querySelectorAll(".ffs-subtab-btn").forEach((b) => b.classList.toggle("active", b.dataset.sub === name));
  document.querySelectorAll(".ffs-sub-panel").forEach((p) => { p.hidden = p.dataset.sub !== name; });
  if (name === "changes") renderChanges();
  if (name === "report") renderReport();
}

(function wireRulesSubtabs() {
  document.querySelectorAll(".ffs-subtab-btn").forEach((b) => b.addEventListener("click", () => showRulesSub(b.dataset.sub)));
  const ta = document.getElementById("rules-text");
  if (ta) ta.addEventListener("input", () => { try { renderChanges(); } catch (e) {} });
})();

async function saveRules() {
  const plan = planRulesSave();
  if (!plan) return;
  if (plan.empty) { rulesDirty = false; flashStatus("No changes."); await refresh(); hideRulesPreview(); return; }
  if (needsPreview(plan.diff)) { showRulesPreview(plan); return; }
  await commitRulesSave(plan);
}

// Works out what a save would do; returns null (after saying why) if it can't go ahead.
function planRulesSave() {
  const exp = FFSRulesText.expandGroups(rulesTextRaw());
  if (exp.errors.length) {
    flashStatus("Line " + exp.errors[0].n + ": " + exp.errors[0].error, 5000, true);
    return null;
  }
  // `trial 2h` becomes `trial until <time>`: the clock starts now
  const newLines = FFSRulesText.stampTrials(exp.lines.map((l) => l.trim()), Date.now());
  const parsed = FFSRulesText.parseAll(newLines);
  const bad = parsed.filter((p) => p.kind === "error");
  if (bad.length) {
    flashStatus("Fix the " + bad.length + (bad.length === 1 ? " problem" : " problems") + " first (line " + bad[0].n + ").", 5000, true);
    return null;
  }
  const oldLines = activeRuleLines();
  const diff = FFSRulesText.diffLines(oldLines, newLines, (currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0);
  // `lock when …` rules: while one is active, loosening edits can't be started
  diff.adds.concat(diff.removes).forEach((x) => { x.loosens = !x.instant; });
  if (diff.adds.concat(diff.removes).some((x) => x.loosens)) {
    let locked = false;
    try {
      const rl = FFSRulesText.parsedRules(oldLines);
      locked = FFSRulesText.lockActive(rl, { host: "", path: "/", now: Date.now(), sleepActive: false, usageSeconds: () => 0 });
    } catch (e) { locked = false; }
    if (locked) { flashStatus("A lock rule is active right now, so loosening changes can't be started. Tightening edits are still fine.", 6000, true); return null; }
  }
  // a zero delay means nothing to wait for: apply it now
  diff.adds.concat(diff.removes).forEach((x) => { if (!x.instant && !x.delaySeconds) x.instant = true; });
  // too big for the synced settings? say so before showing a preview
  {
    const probe = oldLines.slice();
    diff.removes.filter((x) => x.instant).forEach((x) => { const i = probe.indexOf(x.line); if (i !== -1) probe.splice(i, 1); });
    diff.adds.filter((x) => x.instant).forEach((x) => probe.push(x.line));
    const rules = currentSettings.sites.rules, before = rules.lines;
    rules.lines = probe;
    const tooBig = JSON.stringify(currentSettings.sites).length > RULES_MAX_SYNC_CHARS;
    rules.lines = before;
    if (tooBig) { flashStatus("That's more rules than the synced settings can hold. Remove some lines or shorten them.", 6000, true); return null; }
  }
  return { diff, oldLines, newLines, empty: diff.adds.length === 0 && diff.removes.length === 0 };
}


async function commitRulesSave(plan, reason) {
  const diff = plan.diff, oldLines = plan.oldLines;
  hideRulesPreview();
  try { await chrome.storage.local.set({ ffs_prev_save_v1: { lines: oldLines.slice(), at: Date.now() } }); } catch (e) { /* ignore */ }
  // Apply the instant (tightening) edits to the stored lines.
  let lines = oldLines.slice();
  diff.removes.filter((x) => x.instant).forEach((x) => { const i = lines.indexOf(x.line); if (i !== -1) lines.splice(i, 1); });
  diff.adds.filter((x) => x.instant).forEach((x) => { lines.push(x.line); });
  const rules = currentSettings.sites.rules;
  const before = rules.lines;
  rules.lines = lines;
  if (JSON.stringify(currentSettings.sites).length > RULES_MAX_SYNC_CHARS) {
    rules.lines = before;
    flashStatus("That's more rules than the synced settings can hold. Remove some lines or shorten them.", 6000, true);
    return;
  }
  await setSettings({ sites: currentSettings.sites });
  await recordRulesVersion(rulesTextLines());

  // Queue the loosening edits (unless the same one is already waiting).
  const waiting = (currentSettings.pending || []).filter((p) => p.list === "rulesLine");
  let queued = 0, refused = false;
  for (const x of diff.adds.filter((y) => !y.instant).concat(diff.removes.filter((y) => !y.instant))) {
    const action = diff.adds.indexOf(x) !== -1 ? "add" : "remove";
    if (waiting.some((p) => p.action === action && p.value === x.line)) continue;
    const ok = await queuePending({ site: "rules", list: "rulesLine", action, value: x.line, reason: reason || null, frictionSeconds: x.frictionSeconds || 0 }, x.delaySeconds || 0);
    if (!ok) { refused = true; break; }
    queued++;
    await logLoosening(action, x, reason);
  }
  rulesDirty = false;
  const instant = diff.adds.filter((x) => x.instant).length + diff.removes.filter((x) => x.instant).length;
  // Undo loads the version before as an unsaved edit: saving it goes through the same delays
  if (!refused) flashStatus("Saved." + (instant ? " " + instant + " instant." : "") + (queued ? " " + queued + " waiting for the delay." : ""), 8000, false, { label: "Undo", run: revertLastSave });
  await refresh();
}


// A record of every loosening change you started, with the reason you typed (this device).
async function logLoosening(action, x, reason) {
  try {
    const o = await chrome.storage.local.get("ffs_change_log");
    const log = o.ffs_change_log || [];
    log.push({ t: Date.now(), action, line: x.line, reason: reason || null, waitSeconds: x.delaySeconds || 0, frictionSeconds: x.frictionSeconds || 0 });
    await chrome.storage.local.set({ ffs_change_log: log.slice(-200) });
  } catch (e) { /* ignore */ }
}

// ---------- Preview before save ----------
// Small tightening edits save straight away. Anything that removes, pauses, waits or is large shows what will happen first.
function needsPreview(diff) {
  const all = diff.adds.concat(diff.removes);
  return diff.removes.length > 0 || all.some((x) => !x.instant) || all.length > 5;
}
function waitNote(x) {
  return waitText(x.delaySeconds) + (x.frictionSeconds ? " (includes a " + waitText(x.frictionSeconds) + " cooldown before the delay starts)" : "");
}
function waitText(sec) { return FFSFormat.dur(sec); }
// "Go back to the version before the last save": puts those lines in the editor as an UNSAVED edit.
// Saving it is an ordinary save, so anything that loosens still waits out its delay (this is not a way round it).
async function revertLastSave() {
  let p = null;
  try { p = (await chrome.storage.local.get("ffs_prev_save_v1")).ffs_prev_save_v1; } catch (e) { /* ignore */ }
  if (!p || !p.lines) return;
  const ta = document.getElementById("rules-text");
  ta.value = FFSRulesText.collapseGroups(p.lines).join("\n");
  rulesDirty = true; validateRulesText(); renderChanges();
  if (window.ffsGoto) ffsGoto("rules-text");
  showRulesSub("commands");
  flashStatus("Loaded the earlier version as an unsaved edit. Press Save rules to apply it. Anything that loosens still waits out its delay.", 6000);
}
function hideRulesPreview() {
  const el = document.getElementById("rules-preview");
  if (el) { el.hidden = true; el.innerHTML = ""; }
}
function showRulesPreview(plan) {
  const el = document.getElementById("rules-preview");
  if (!el) { commitRulesSave(plan); return; }
  const diff = plan.diff;
  const paused = [], resumed = [];
  const adds = diff.adds.slice(), removes = diff.removes.slice();
  // `block x` -> `# block x` is a pause; the reverse is switching back on
  adds.slice().forEach((a) => {
    const t = a.line.replace(/^#\s*/, "");
    if (/^#/.test(a.line)) { const r = removes.find((x) => x.line === t); if (r) { paused.push(r); adds.splice(adds.indexOf(a), 1); removes.splice(removes.indexOf(r), 1); } }
    else { const r = removes.find((x) => /^#/.test(x.line) && x.line.replace(/^#\s*/, "") === a.line); if (r) { resumed.push(a); adds.splice(adds.indexOf(a), 1); removes.splice(removes.indexOf(r), 1); } }
  });
  const sections = [];
  const sec = (title, cls, items) => { if (items.length) sections.push({ title, cls, items }); };
  sec("Applies right now", "ok", adds.filter((x) => x.instant).map((x) => ["+ " + x.line, ""]).concat(resumed.map((x) => ["+ " + x.line, "switched back on"]), removes.filter((x) => x.instant).map((x) => ["− " + x.line, ""])));
  sec("Waits for the delay", "warn", adds.filter((x) => !x.instant).map((x) => ["+ " + x.line, "in " + waitNote(x)]).concat(removes.filter((x) => !x.instant).map((x) => ["− " + x.line, "gone in " + waitNote(x)])));
  sec("Pausing", "warn", paused.map((x) => ["# " + x.line, x.instant ? "paused now" : "paused in " + waitNote(x)]));
  el.innerHTML = "";
  const h = document.createElement("div"); h.className = "ffs-preview-title"; h.textContent = "Review before saving"; el.appendChild(h);
  {
    const nowN = adds.filter((x) => x.instant).length + removes.filter((x) => x.instant).length + resumed.length, waitList = adds.filter((x) => !x.instant).concat(removes.filter((x) => !x.instant)), longest = waitList.reduce((m, x) => Math.max(m, x.delaySeconds || 0), 0);
    const bits = [];
    if (nowN) bits.push(nowN + (nowN === 1 ? " change applies" : " changes apply") + " now");
    if (waitList.length) bits.push(waitList.length + (waitList.length === 1 ? " waits" : " wait") + " for the delay (longest: " + waitText(longest) + ")");
    if (paused.length) bits.push(paused.length + " paused");
    const sum = document.createElement("div"); sum.className = "ffs-preview-sum"; sum.textContent = bits.length ? "If you confirm: " + bits.join("; ") + "." : "Nothing would change."; el.appendChild(sum);
  }
  sections.forEach((s) => {
    const d = document.createElement("div"); d.className = "ffs-preview-sec " + s.cls;
    const t = document.createElement("div"); t.className = "ffs-preview-h"; t.textContent = s.title + " (" + s.items.length + ")"; d.appendChild(t);
    s.items.forEach((it) => { const r = document.createElement("div"); r.className = "ffs-preview-line"; const c = document.createElement("code"); c.textContent = it[0]; r.appendChild(c); if (it[1]) { const n = document.createElement("span"); n.className = "ffs-muted"; n.textContent = "  " + it[1]; r.appendChild(n); } d.appendChild(r); });
    el.appendChild(d);
  });
  const needsReason = diff.adds.concat(diff.removes).some((x) => x.needsReason);
  let reasonEl = null;
  if (needsReason) {
    const lab = document.createElement("div"); lab.className = "ffs-preview-h"; lab.style.marginTop = "8px";
    lab.textContent = "These lines have friction. Why are you loosening them? (at least 8 characters; it is kept in the log)";
    reasonEl = document.createElement("textarea"); reasonEl.id = "rules-preview-reason"; reasonEl.rows = 2; reasonEl.maxLength = 300; reasonEl.style.width = "100%";
    el.appendChild(lab); el.appendChild(reasonEl);
    replayReasons(el, diff.adds.concat(diff.removes).filter((x) => x.needsReason).map((x) => x.line));
  }
  const row = document.createElement("div"); row.className = "row"; row.style.marginTop = "8px";
  const ok = document.createElement("button"); ok.type = "button"; ok.id = "rules-preview-ok"; ok.textContent = "Confirm save";
  if (reasonEl) { ok.disabled = true; reasonEl.addEventListener("input", () => { ok.disabled = reasonEl.value.trim().length < 8; }); }
  const no = document.createElement("button"); no.type = "button"; no.id = "rules-preview-cancel"; no.className = "secondary"; no.textContent = "Keep editing";
  // friction lines: a second, separate confirmation after the reason (editing the reason starts over)
  let armed = false;
  const sure = document.createElement("div"); sure.id = "rules-preview-sure"; sure.className = "ffs-preview-h"; sure.style.marginTop = "6px"; sure.hidden = true;
  sure.textContent = "Are you sure? This loosens a line you put friction on. Press the button again to go ahead.";
  if (reasonEl) {
    reasonEl.addEventListener("input", () => { armed = false; sure.hidden = true; ok.textContent = "Confirm save"; });
    el.appendChild(sure);
  }
  ok.addEventListener("click", () => {
    if (reasonEl && !armed) { armed = true; sure.hidden = false; ok.textContent = "Yes, really loosen it"; return; }
    ok.disabled = true; commitRulesSave(plan, reasonEl ? reasonEl.value.trim() : null);
  });
  no.addEventListener("click", hideRulesPreview);
  row.appendChild(ok); row.appendChild(no); el.appendChild(row);
  el.hidden = false;
  try { el.scrollIntoView({ block: "nearest" }); } catch (e) { /* ignore */ }
}

async function renderRules() {
  // finished trial lines remove themselves
  try {
    const pr = FFSRulesText.pruneExpired(activeRuleLines(), Date.now());
    if (pr.removed && currentSettings.sites.rules) {
      currentSettings.sites.rules.lines = pr.lines;
      await setSettings({ sites: currentSettings.sites });
    }
  } catch (e) { /* try again next time */ }
  renderRulesEditor();
  runRulesSearch();
  renderToday();
}

async function runRulesTest() {
  const out = document.getElementById("rules-test-result");
  const raw = document.getElementById("rules-test-url").value.trim();
  let url;
  try { url = new URL(/^[a-z]+:\/\//i.test(raw) ? raw : "https://" + raw); } catch (e) { out.textContent = "That doesn't look like a web address."; return; }
  const cats = document.getElementById("rules-test-cats").value.split(",").map((x) => x.trim()).filter(Boolean);
  const downtime = document.getElementById("rules-test-sleep").value;
  const timeVal = document.getElementById("rules-test-time").value;
  const at = timeVal ? new Date(timeVal).getTime() : Date.now();
  let usage = {};
  try { const _o = await chrome.storage.local.get(["ffs_usage_v1", "ffs_usage_others_v1"]); usage = _o.ffs_usage_v1 || {}; rulesUsageOthers = _o.ffs_usage_others_v1 || null; } catch (e) { /* ignore */ }
  const secs = FFSLimits.usageMap(usage, Date.now(), rulesUsageOthers);
  const ctx = {
    host: url.hostname,
    path: url.pathname,
    now: isNaN(at) ? Date.now() : at,
    sleepActive: downtime === "on",
    usageSeconds: (k) => secs[k] || 0,
    categories: cats
  };
  const rules = FFSRulesText.parsedRules(activeRuleLines());
  const mine = FFSRulesText.evaluate(rules, ctx);
  const parts = [];
  parts.push(mine.decision
    ? (mine.decision.type === "block" ? "BLOCKED by “" + mine.decision.rule + "”" : "ALLOWED by “" + mine.decision.rule + "”")
    : "No rule blocks this page");
  parts.push("downtime is " + (mine.downtime ? "on" : "off"));
  if (mine.checks.length) parts.push("AI page check looks for: " + mine.checks.join(", ") + (cats.some((c) => mine.checks.map((x) => x.toLowerCase()).indexOf(c.toLowerCase()) !== -1) ? " (matched → blocked)" : ""));
  else parts.push("no AI categories apply here");
  const names = FFSRulesText.HIDE_FEATURES;
  const hidden = Object.keys(names).filter((n) => mine.hides.indexOf(names[n]) !== -1);
  parts.push(hidden.length ? "hidden: " + hidden.join(", ") : "nothing hidden");
  const limits = FFSLimits.matching(url.hostname, url.pathname, FFSRulesText.limitsFromLines(activeRuleLines()).filter((l) => l.minutes < 100000));
  if (limits.length) parts.push("daily limits: " + limits.map((l) => FFSLimits.labelOf(l) + " " + l.minutes + " min").join(", "));
  out.textContent = parts.join(" · ");
}


// ---------- Search through the rules ----------
function runRulesSearch() {
  const box = document.getElementById("rules-search");
  const out = document.getElementById("rules-search-results");
  if (!box || !out) return;
  const q = box.value.trim().toLowerCase();
  out.innerHTML = "";
  if (!q) return;
  const lines = rulesTextLines();
  const hits = [];
  lines.forEach((l, i) => { if (l && l.toLowerCase().indexOf(q) !== -1) hits.push(i); });
  if (hits.length === 0) { out.textContent = "No lines match."; return; }
  out.textContent = hits.length + (hits.length === 1 ? " line matches:" : " lines match:");
  hits.slice(0, 40).forEach((i) => {
    const b = document.createElement("button");
    b.type = "button";
    b.className = "secondary";
    b.style.cssText = "display:block;width:100%;text-align:left;margin-top:4px;font-family:ui-monospace,Menlo,Consolas,monospace;font-size:12px;";
    b.textContent = (i + 1) + ": " + lines[i];
    b.addEventListener("click", () => {
      const ta = document.getElementById("rules-text");
      const before = lines.slice(0, i).join("\n").length + (i ? 1 : 0);
      ta.focus();
      ta.setSelectionRange(before, before + lines[i].length);
      const lh = parseFloat(getComputedStyle(ta).lineHeight) || 18;
      ta.scrollTop = Math.max(0, i * lh - ta.clientHeight / 2);
    });
    out.appendChild(b);
  });
  if (hits.length > 40) { const m = document.createElement("div"); m.textContent = "…and " + (hits.length - 40) + " more. Narrow the search."; out.appendChild(m); }
}
(function () {
  const box = document.getElementById("rules-search");
  if (box) { box.addEventListener("input", runRulesSearch); }
})();

// ---------- Today ----------
function todayChip(text, cls) {
  const c = document.createElement("span");
  c.className = "ffs-chip" + (cls ? " " + cls : "");
  if (cls === "on" || cls === "bad" || cls === "warn") { const d = document.createElement("span"); d.className = "dot"; c.appendChild(d); }
  c.appendChild(document.createTextNode(text));
  return c;
}
function todaySection(root, title) {
  const sec = document.createElement("div");
  sec.className = "ffs-today-sec";
  const h = document.createElement("div");
  h.className = "ffs-today-h";
  h.textContent = title;
  sec.appendChild(h);
  root.appendChild(sec);
  return sec;
}
function todayChips(root, title, chips) {
  if (!chips.length) return;
  const sec = todaySection(root, title);
  const box = document.createElement("div");
  box.className = "ffs-chips";
  chips.forEach((c) => box.appendChild(c));
  sec.appendChild(box);
}
function todayMeter(sec, label, used, max, text) {
  const row = document.createElement("div");
  row.className = "ffs-meter-row";
  const l = document.createElement("span");
  l.textContent = label;
  const m = document.createElement("div");
  const ratio = max > 0 ? used / max : 0;
  m.className = "ffs-meter" + (ratio >= 1 ? " bad" : ratio >= 0.75 ? " warn" : "");
  const i = document.createElement("i");
  i.style.width = Math.min(100, Math.round(ratio * 100)) + "%";
  m.appendChild(i);
  const r = document.createElement("span");
  r.textContent = text;
  row.append(l, m, r);
  sec.appendChild(row);
}
// Goals (written as `goal …` lines): one meter each, in plain words. `history` is the stored report history.
function goalsInto(parent, lines, history, now) {
  const goals = FFSRulesText.goalsOf(lines);
  if (!goals.length) return 0;
  const sec = todaySection(parent, "Your goals");
  FFSLimits.goalProgress(goals, history, now).forEach((g) => {
    if (g.kind === "clean") {
      todayMeter(sec, g.label, g.used, g.target, g.detail + (g.state === "met" ? " ✓" : ""));
    } else {
      todayMeter(sec, g.label, g.used, g.target, FFSFormat.dur(g.used) + " of " + FFSFormat.dur(g.target) + (g.state === "over" ? " (over)" : g.state === "near" ? " (nearly there)" : ""));
    }
  });
  return goals.length;
}

// Months, best streak and how long you have been going: motivation from the longer history.
function longViewInto(parent, history, now) {
  const lv = FFSLimits.buildLong(history, now);
  if (!lv.months.length || lv.trackedDays < 8) return;
  const sec = todaySection(parent, "The long view");
  const g = document.createElement("div");
  g.className = "ffs-stat-grid";
  g.appendChild(statCard(lv.currentStreak + (lv.currentStreak === 1 ? " day" : " days"), "current run with no block screen", null));
  g.appendChild(statCard(lv.bestStreak + (lv.bestStreak === 1 ? " day" : " days"), "best run so far", null));
  g.appendChild(statCard(String(lv.trackedDays), "days tracked", null));
  sec.appendChild(g);
  const maxS = Math.max(1, ...lv.months.map((m) => m.secs));
  lv.months.slice(0, 12).forEach((m) => {
    const label = new Date(m.month + "-15T12:00:00").toLocaleString(undefined, { month: "short", year: "numeric" });
    todayMeter(sec, label, m.secs, maxS, fmtDur(m.secs) + " · " + m.strikes + (m.strikes === 1 ? " block" : " blocks") + " · " + m.cleanDays + "/" + m.days + " clean days");
  });
}
// "What you said you were here for": the answers given to `ask` screens.
async function whyInto(parent, now) {
  const log = (await chrome.storage.local.get("ffs_why_v1")).ffs_why_v1 || [];
  if (!log.length) return;
  const weekAgo = now - 7 * 86400000;
  const week = log.filter((x) => x.t >= weekAgo);
  const answered = week.filter((x) => x.text).length, left = week.length - answered;
  const sec = todaySection(parent, "What you said you were here for");
  const sum = document.createElement("div");
  sum.className = "hint";
  sum.textContent = "Last 7 days: you answered " + answered + (answered === 1 ? " time" : " times") + " and walked away " + left + (left === 1 ? " time" : " times") + ".";
  sec.appendChild(sum);
  log.filter((x) => x.text).slice(-10).reverse().forEach((x) => {
    const d = document.createElement("div");
    d.className = "ffs-today-row";
    d.textContent = new Date(x.t).toLocaleString(undefined, { weekday: "short", hour: "2-digit", minute: "2-digit" }) + "  " + x.host + ": " + x.text;
    sec.appendChild(d);
  });
}
function formatLeft(ms) { return ms > 400 * 86400000 ? "over a year" : FFSFormat.left(ms); }

async function renderToday() {
  const out = document.getElementById("rules-today");
  const sumEl = document.getElementById("rules-today-summary");
  if (!out) return;
  let usage = {};
  try { const _o = await chrome.storage.local.get(["ffs_usage_v1", "ffs_usage_others_v1"]); usage = _o.ffs_usage_v1 || {}; rulesUsageOthers = _o.ffs_usage_others_v1 || null; } catch (e) { /* ignore */ }
  const now = Date.now();
  const secs = FFSLimits.usageMap(usage, now, rulesUsageOthers);
  const lines = activeRuleLines();
  const rules = FFSRulesText.parsedRules(lines);
  let aiRec = null;
  try { aiRec = (await chrome.storage.local.get("ffs_ai_usage_v1")).ffs_ai_usage_v1 || null; } catch (e) { /* ignore */ }
  const aiBudget = FFSRulesText.aiBudget(FFSRulesText.parsedRules(activeRuleLines()));
  const ctx = { host: "", path: "/", now: now, sleepActive: false, usageSeconds: (k) => secs[k] || 0, aiOut: FFSLimits.aiOut(aiRec, aiBudget, now) };
  // gathered first and put on screen in one go, so a refresh never flickers or doubles up
  const root = document.createDocumentFragment();
  if (sumEl) sumEl.innerHTML = "";
  if (rules.length === 0) { out.replaceChildren(); const b = document.getElementById("ffs-blocked-now"); if (b) b.replaceChildren(); return; }
  const safe = (fn, dflt) => { try { return fn(); } catch (e) { return dflt; } };
  const summary = [];

  // state: downtime and lock
  const stateChips = [];
  if (aiBudget) {
    const rec = FFSLimits.aiRecord(aiRec ? JSON.parse(JSON.stringify(aiRec)) : null, now);
    const parts = [];
    if (aiBudget.day !== null) parts.push((rec.d.anthropic || 0) + " of " + aiBudget.day + " today");
    if (aiBudget.week !== null) parts.push((rec.w.anthropic || 0) + " of " + aiBudget.week + " this week");
    const out2 = FFSLimits.aiOut(aiRec, aiBudget, now);
    stateChips.push(todayChip("AI budget: " + parts.join(", "), out2 ? "bad" : "off"));
    if (out2) summary.push(todayChip("AI budget used up", "bad"));
  }
  if (rules.some((r) => r.action === "downtime")) {
    const down = FFSRulesText.downtimeActive(rules, ctx);
    stateChips.push(todayChip(down ? "Downtime on" : "Downtime off", down ? "bad" : "off"));
    if (down) summary.push(todayChip("Downtime", "bad"));
  }
  if (rules.some((r) => r.action === "lock" && !r.noLock)) {
    const lk = FFSRulesText.lockActive(rules, ctx);
    stateChips.push(todayChip(lk ? "Lock on: loosening edits can't be started" : "Lock off", lk ? "warn" : "off"));
    if (lk) summary.push(todayChip("Locked", "warn"));
  }
  const aiCard = todayCard("ai", "Who checked"), limitsCard = todayCard("limits", "Limits"), blockedCard = todayCard("blocked", "Blocked right now"), moreCard = todayCard("more", "Also running");

  try {
    const hist = (await chrome.storage.local.get("ffs_history_v1")).ffs_history_v1 || {};
    const gn = goalsInto(limitsCard, lines, hist, now);
    if (gn) summary.push(todayChip(gn + (gn === 1 ? " goal" : " goals"), ""));
  } catch (e) { /* ignore */ }

  // limits and usage trackers
  const seen = {};
  const meters = [];
  let reached = 0;
  rules.forEach((r) => {
    if (r.action === "limit" || r.originalAction === "limit") {
      const t = r.targets[0];
      const weekly = r.period === "week";
      const key = t.domain + (t.path || "") + (weekly ? "@week" : "");
      const used = Math.floor((secs[key] || 0) / 60);
      const label = t.domain + (t.path || "") + (weekly ? " (weekly)" : "") + (r.when && r.originalAction === "limit" ? " (conditional)" : "");
      if (!seen[label]) {
        seen[label] = 1;
        if (used >= r.minutes) reached++;
        meters.push([label, used, r.minutes, FFSFormat.dur(secs[key] || 0) + " of " + FFSFormat.mins(r.minutes) + " used" + (used >= r.minutes ? " (reached)" : "")]);
      }
    }
  });
  FFSRulesText.limitsFromLines(lines).filter((l) => l.minutes >= 100000 && !/^\s*goal\b/i.test(l.text || "")).forEach((l) => {
    const key = FFSLimits.keyOf(l);
    const label = FFSLimits.labelOf(l);
    if (!seen[label]) { seen[label] = 1; meters.push([label + " (time tracked)", 0, 0, FFSFormat.dur(secs[key] || 0) + " " + (l.period === "week" ? "this week" : "today")]); }
  });
  if (meters.length) {
    meters.forEach((m) => limitsCard.appendChild(todayLimitRow(m[0], m[1], m[2], m[3])));
    const others = rulesUsageOthers && (Object.keys(rulesUsageOthers.secs || {}).length + Object.keys(rulesUsageOthers.wsecs || {}).length);
    if (others) { const n = document.createElement("div"); n.className = "ffs-muted"; n.textContent = "Includes time you spent on your other devices."; limitsCard.appendChild(n); }
    summary.push(todayChip(meters.length + (meters.length === 1 ? " limit" : " limits") + (reached ? ", " + reached + " reached" : ""), reached ? "bad" : ""));
  }

  // groups
  const gchips = [];
  safe(() => {
    const gdefs = FFSRulesText.buildDefs(lines);
    Object.keys(gdefs).filter((k) => k.indexOf("@group:") === 0).forEach((k) => {
      const on = gdefs[k].some((c) => FFSRules.matches(c, ctx));
      gchips.push(todayChip(k.slice(7) + (on ? " on" : " off"), on ? "on" : "off"));
    });
  });
  todayChips(moreCard, "Groups", gchips);
  const gOn = gchips.filter((c) => c.classList.contains("on")).length;
  if (gOn) summary.push(todayChip(gOn + (gOn === 1 ? " group on" : " groups on"), "on"));

  // strikes
  const schips = [];
  try {
    let sk = {};
    try { sk = (await chrome.storage.local.get("ffs_strikes_v1")).ffs_strikes_v1 || {}; } catch (e) { /* ignore */ }
    const counter = FFSLimits.strikeCounter(sk, now);
    const seenS = {};
    const walkS = (c) => {
      if (!c || typeof c !== "object") return;
      if (c.strikes) {
        const per = c.strikes.period === "week" ? "week" : "day";
        const k = c.strikes.site + "|" + per;
        if (!seenS[k]) { seenS[k] = 1; schips.push(todayChip((c.strikes.site === "*" ? "any site" : c.strikes.site) + ": " + counter(c.strikes.site, per) + (per === "week" ? " this week" : " today"), "")); }
      }
      ["all", "any"].forEach((q) => { if (c[q]) c[q].forEach(walkS); });
      if (c.not) walkS(c.not);
    };
    rules.forEach((r) => walkS(r.when));
  } catch (e) { /* ignore */ }
  todayChips(moreCard, "Block screens shown", schips);

  // blocks that are switched on right now (before any allow rule is considered)
  const bchips = [];
  const bseen = {};
  rules.forEach((r) => {
    if (r.action !== "block" || r.originalAction || r.creators || r.terms) return;
    const on = !r.when || safe(() => FFSRules.matches(r.when, ctx), false);
    if (!on) return;
    const names = r.targets ? r.targets.map((t) => t.domain + (t.path || "")) : ["everything"];
    names.forEach((n) => { if (!bseen[n]) { bseen[n] = 1; bchips.push(todayChip(n, "bad")); } });
  });
  const yres = safe(() => FFSRulesText.evaluate(rules, Object.assign({}, ctx, { host: "www.youtube.com", path: "/watch" })), null);
  if (yres && yres.creators) yres.creators.block.forEach((c) => bchips.push(todayChip("creator " + c.handle, "bad")));
  const rres = safe(() => FFSRulesText.evaluate(rules, Object.assign({}, ctx, { host: "www.reddit.com", path: "/" })), null);
  if (rres && rres.creators) rres.creators.block.forEach((c) => bchips.push(todayChip(c.handle, "bad")));
  rules.forEach((r) => {
    if (r.action === "block" && r.terms && (!r.when || safe(() => FFSRules.matches(r.when, ctx), false))) bchips.push(todayChip("search: " + r.terms.join(", "), "bad"));
  });
  todayChips(blockedCard, "Sites and searches", bchips);
  if (bchips.length) summary.push(todayChip(bchips.length + " blocked", "bad"));

  // hidden and AI categories
  const res = safe(() => FFSRulesText.evaluate(rules, ctx), { hides: [] });
  const names = FFSRulesText.HIDE_FEATURES;
  todayChips(blockedCard, "Hidden parts", Object.keys(names).filter((n) => res.hides.indexOf(names[n]) !== -1).map((n) => todayChip(n, "")));
  const checkNow = [];
  rules.forEach((r) => { if (r.action === "check") r.cats.forEach((c) => { if (checkNow.indexOf(c) === -1) checkNow.push(c); }); });
  todayChips(blockedCard, "AI is checking for", checkNow.map((c) => todayChip(c, "")));

  // trials still running
  const trials = lines.map((l) => ({ l, end: FFSRulesText.trialEnd(l) })).filter((x) => x.end && x.end > now && !/^\s*#/.test(x.l));
  if (trials.length) {
    const sec = todaySection(moreCard, "Trials running");
    trials.forEach((x) => {
      const d = document.createElement("div");
      d.className = "ffs-today-row";
      d.textContent = x.l.replace(/\s+trial until \S+/i, "") + "  —  ends in " + formatLeft(x.end - now);
      sec.appendChild(d);
    });
    summary.push(todayChip(trials.length + (trials.length === 1 ? " trial" : " trials"), "warn"));
  }

  todayChips(moreCard, "Right now", stateChips);
  await whoChecked(aiCard, rules, now);
  // what is blocked sits with the rules that block it; History keeps what happened
  const blockedAt = document.getElementById("ffs-blocked-now");
  if (blockedAt) blockedAt.replaceChildren(...(blockedCard.children.length > 1 ? [blockedCard] : []));
  [limitsCard, aiCard, moreCard].forEach((c) => { if (c.children.length > 1) root.appendChild(c); });
  out.replaceChildren(root);
  if (sumEl) summary.forEach((c) => sumEl.appendChild(c));
}
// how many AI checks the local model and Claude each answered over the last 7 days, and which answered last
async function whoChecked(card, rules, now) {
  let hist = {}, last = null, spend = null;
  try { const o = await chrome.storage.local.get(["ffs_history_v1", "ffs_ai_last", "ffs_ai_spend_v1"]); hist = o.ffs_history_v1 || {}; last = o.ffs_ai_last || null; spend = o.ffs_ai_spend_v1 || null; } catch (e) { return; }
  let local = 0, claude = 0;
  for (let i = 0; i < 7; i++) {
    const day = hist[FFSLimits.dayKey(now - i * 86400000)];
    if (day && day.ai) { local += day.ai.local || 0; claude += day.ai.anthropic || 0; }
  }
  if (!local && !claude) return;
  const tiles = document.createElement("div"); tiles.className = "ffs-tiles";
  [[local, "local model (free)"], [claude, "Claude (costs money)"]].forEach(([n, what]) => {
    const t = document.createElement("div"); t.className = "ffs-tile";
    const b = document.createElement("b"); b.textContent = String(n); const s = document.createElement("span"); s.textContent = what; t.append(b, s); tiles.appendChild(t);
  });
  const note = document.createElement("div"); note.className = "ffs-muted";
  note.textContent = "Last 7 days, this device." + (last ? " Last check: " + (last.who === "local" ? "local model" : "Claude") + " at " + FFSFormat.time(last.at) + "." : "");
  // what the local answers would have cost: this device's average Claude check, or a typical Haiku one
  let usd = 0, calls = 0;
  Object.values((spend && spend.days) || {}).forEach((d) => { usd += d.usd || 0; calls += d.calls || 0; });
  const saved = document.createElement("div"); saved.className = "ffs-muted";
  saved.textContent = (local ? "Local saved about " + fmtMoney(local * (calls ? usd / calls : 0.0007)) + ". " : "") + (calls && claude ? "Claude cost about " + fmtMoney(claude * usd / calls) + "." : "");
  card.append(tiles);
  if (saved.textContent) card.append(saved);
  card.append(note);
}
function todayCard(id, title) {
  const c = document.createElement("div"); c.className = "ffs-card"; c.dataset.card = id;
  if (title) { const h = document.createElement("h3"); h.textContent = title; c.appendChild(h); }
  return c;
}
// one limit: a ring for how much is used, what it is, and what is left
function todayLimitRow(label, used, max, text) {
  const row = document.createElement("div"); row.className = "ffs-limit";
  const ratio = max > 0 ? Math.min(1, used / max) : 0;
  const ring = document.createElement("span"); ring.className = "ffs-ring" + (max > 0 && used >= max ? " bad" : ratio >= 0.75 ? " warn" : "") + (max > 0 ? "" : " none");
  ring.style.setProperty("--p", String(Math.round(ratio * 100)));
  const inner = document.createElement("i"); inner.textContent = max > 0 ? Math.round(ratio * 100) + "%" : "∞"; ring.appendChild(inner);
  const mid = document.createElement("div"); mid.className = "ffs-limit-mid";
  const n = document.createElement("div"); n.className = "ffs-limit-name"; n.textContent = label.replace(" (time tracked)", "");
  const s = document.createElement("div"); s.className = "ffs-limit-sub"; s.textContent = max > 0 ? used + " of " + max + " min used" : text + " (time only)";
  mid.append(n, s);
  const left = document.createElement("span"); left.className = "ffs-limit-left";
  left.textContent = max > 0 ? (used >= max ? "Used up" : (max - used) + " min left") : "";
  row.append(ring, mid, left);
  return row;
}
(function wireToday() {
  const det = document.getElementById("rules-today-wrap");
  if (!det) return;
  try { if (localStorage.getItem("ffs_today_open") === "0") det.open = false; } catch (e) { /* ignore */ }
  det.addEventListener("toggle", () => { try { localStorage.setItem("ffs_today_open", det.open ? "1" : "0"); } catch (e) { /* ignore */ } });
})();
setInterval(() => { try { renderToday(); } catch (e) { /* ignore */ } }, 30000);


// ---------- Follow rules from a web address ----------
async function renderRulesUrl() {
  const input = document.getElementById("rules-url");
  const out = document.getElementById("rules-url-status");
  if (!input || !out) return;
  let st = {};
  try { st = await chrome.storage.local.get(["ffs_rules_url", "ffs_rules_url_status"]); } catch (e) { /* ignore */ }
  if (document.activeElement !== input) input.value = st.ffs_rules_url || "";
  const s = st.ffs_rules_url_status;
  out.textContent = !st.ffs_rules_url ? "Not following any address." : s ? (s.ok ? "" : "Problem: ") + s.msg + " (" + new Date(s.at).toLocaleString() + ")" : "Not synced yet.";
}

async function saveRulesUrl() {
  const input = document.getElementById("rules-url");
  const out = document.getElementById("rules-url-status");
  const url = input.value.trim();
  if (!/^https:\/\//i.test(url)) { out.textContent = "Problem: the address must start with https://"; return; }
  await chrome.storage.local.set({ ffs_rules_url: url });
  out.textContent = "Syncing…";
  let r;
  try { r = await chrome.runtime.sendMessage({ type: "ffs-pull-rules" }); } catch (e) { r = { ok: false, msg: String(e && e.message || e) }; }
  await renderRulesUrl();
  try { await refresh(); } catch (e) { /* ignore */ }
}

async function clearRulesUrl() {
  await chrome.storage.local.remove(["ffs_rules_url", "ffs_rules_url_status"]);
  document.getElementById("rules-url").value = "";
  await renderRulesUrl();
}

async function copyRules() {
  const out = document.getElementById("rules-copy-status");
  const text = (activeRuleLines() || []).join("\n");
  try { await navigator.clipboard.writeText(text); out.textContent = "Copied " + text.split("\n").length + " lines."; }
  catch (e) { out.textContent = "Couldn't copy; select the rules in the editor instead."; }
}

(function wireRulesUrl() {
  const b = document.getElementById("rules-url-save");
  if (!b) return;
  b.addEventListener("click", saveRulesUrl);
  document.getElementById("rules-url-clear").addEventListener("click", clearRulesUrl);
  document.getElementById("rules-copy").addEventListener("click", copyRules);
  renderRulesUrl();
  setInterval(renderRulesUrl, 15000);
})();


// ---------- Publish rules to a gist ----------
async function renderGist() {
  const out = document.getElementById("gist-status");
  if (!out) return;
  let st = {};
  try { st = await chrome.storage.local.get(["ffs_gist_cfg", "ffs_gist_status"]); } catch (e) { /* ignore */ }
  const cfg = st.ffs_gist_cfg || {};
  const stat = st.ffs_gist_status;
  const tokenBox = document.getElementById("gist-token");
  if (document.activeElement !== tokenBox) tokenBox.value = "";
  tokenBox.placeholder = cfg.token ? "Token saved (hidden). Paste a new one to replace it." : "GitHub token (ghp_…)";
  const idBox = document.getElementById("gist-id");
  if (document.activeElement !== idBox) idBox.value = "";
  idBox.placeholder = cfg.id ? "Gist id saved. Paste another to switch." : "Gist id or address (other devices only)";
  document.getElementById("gist-auto").checked = cfg.token ? cfg.auto !== false : true;
  out.textContent = !cfg.token ? "Not syncing." : stat ? (stat.ok ? "" : "Problem: ") + stat.msg + " (" + new Date(stat.at).toLocaleString() + ")" : "Token saved.";
  const row = document.getElementById("gist-url-row");
  row.hidden = !cfg.id;
  if (cfg.id) document.getElementById("gist-url").value = cfg.id;
}

// "https://gist.github.com/user/abc123", ".../raw/rules.txt" or just "abc123" -> "abc123"
function parseGistId(text) {
  const t = String(text || "").trim();
  if (/^ffs1\./.test(t)) return t; // a sync code (token + id); handled by saveGist
  if (!t) return "";
  const m = /gist(?:\.githubusercontent)?\.github(?:usercontent)?\.com\/(?:[^/]+\/)?([0-9a-f]{8,})/i.exec(t) || /^([0-9a-f]{8,})$/i.exec(t);
  return m ? m[1] : null;
}

async function saveGist() {
  const out = document.getElementById("gist-status");
  const tokenBox = document.getElementById("gist-token");
  const prev = ((await chrome.storage.local.get("ffs_gist_cfg")).ffs_gist_cfg) || {};
  const token = tokenBox.value.trim() || prev.token || "";
  let typedId = parseGistId(document.getElementById("gist-id").value);
  let tokenIn = token;
  if (typedId && /^ffs1\./.test(typedId)) {
    try {
      const o = JSON.parse(atob(typedId.slice(5)));
      if (!o || typeof o.t !== "string" || !/^[0-9a-f]{8,}$/i.test(o.i || "")) throw new Error("bad");
      tokenIn = o.t; typedId = o.i;
    } catch (e) { out.textContent = "Problem: that sync code isn't valid. Copy it again from the first device."; return; }
  }
  if (!tokenIn) { out.textContent = "Problem: paste a GitHub token (or a sync code) first."; return; }
  if (typedId === null) { out.textContent = "Problem: that doesn't look like a gist id or address."; return; }
  const changedToken = tokenIn !== prev.token;
  let id = typedId || (changedToken ? "" : prev.id) || "";
  const joining = !!id && id !== prev.id;
  const cfg = { token: tokenIn, auto: document.getElementById("gist-auto").checked, id, url: id };
  const extra = {};
  const toRemove = [];
  if (joining || changedToken) toRemove.push("ffs_sync_base", "ffs_sync_etag");
  if (joining) toRemove.push("ffs_rules_url", "ffs_rules_url_status"); // this device now syncs both ways instead of following read-only
  await chrome.storage.local.set(Object.assign({ ffs_gist_cfg: cfg }, extra));
  if (toRemove.length) await chrome.storage.local.remove(toRemove);
  out.textContent = "Syncing…";
  try { await chrome.runtime.sendMessage({ type: "ffs-sync-now" }); } catch (e) { /* status shown below */ }
  tokenBox.value = "";
  document.getElementById("gist-id").value = "";
  await renderGist();
  try { if (typeof renderRulesUrl === "function") await renderRulesUrl(); } catch (e) { /* ignore */ }
}

async function syncNow() {
  const out = document.getElementById("gist-status");
  out.textContent = "Syncing…";
  try { await chrome.runtime.sendMessage({ type: "ffs-sync-now" }); } catch (e) { /* status shown below */ }
  await renderGist();
}

async function clearGist() {
  await chrome.storage.local.remove(["ffs_gist_cfg", "ffs_gist_status", "ffs_sync_base", "ffs_sync_etag"]);
  document.getElementById("gist-token").value = "";
  await renderGist();
}

(function wireGist() {
  const b = document.getElementById("gist-save");
  if (!b) return;
  b.addEventListener("click", saveGist);
  document.getElementById("gist-clear").addEventListener("click", clearGist);
  document.getElementById("gist-now").addEventListener("click", syncNow);
  document.getElementById("gist-code-copy").addEventListener("click", async () => {
    const out = document.getElementById("gist-status");
    const cfg = ((await chrome.storage.local.get("ffs_gist_cfg")).ffs_gist_cfg) || {};
    if (!cfg.token || !cfg.id) { out.textContent = "Problem: sync on this device first (Save & sync), then copy the code."; return; }
    const code = "ffs1." + btoa(JSON.stringify({ t: cfg.token, i: cfg.id }));
    try { await navigator.clipboard.writeText(code); out.textContent = "Sync code copied. It contains your token, so paste it only into your own devices."; }
    catch (e) { window.prompt("Copy this sync code (it contains your token):", code); }
  });
  document.getElementById("gist-auto").addEventListener("change", async () => {
    const cfg = ((await chrome.storage.local.get("ffs_gist_cfg")).ffs_gist_cfg) || null;
    if (cfg && cfg.token) { cfg.auto = document.getElementById("gist-auto").checked; await chrome.storage.local.set({ ffs_gist_cfg: cfg }); }
  });
  renderGist();
  setInterval(renderGist, 15000);
})();


// ---------- Why was this blocked? ----------
async function runWhy() {
  const out = document.getElementById("rules-why-out");
  const raw = document.getElementById("rules-why-url").value.trim();
  out.innerHTML = "";
  let url;
  try { url = new URL(/^[a-z]+:\/\//i.test(raw) ? raw : "https://" + raw); } catch (e) { out.textContent = "That doesn't look like a web address."; return; }
  let usage = {};
  try { const _o = await chrome.storage.local.get(["ffs_usage_v1", "ffs_usage_others_v1"]); usage = _o.ffs_usage_v1 || {}; rulesUsageOthers = _o.ffs_usage_others_v1 || null; } catch (e) { /* ignore */ }
  const secs = FFSLimits.usageMap(usage, Date.now(), rulesUsageOthers);
  let when = Date.now();
  const tv = (document.getElementById("rules-why-time") || {}).value;
  if (tv && /^\d\d:\d\d$/.test(tv)) { const d = new Date(when); d.setHours(parseInt(tv.slice(0, 2), 10), parseInt(tv.slice(3), 10), 0, 0); when = d.getTime(); }
  const typedQ = ((document.getElementById("rules-why-query") || {}).value || "").trim();
  const useDraft = !!(document.getElementById("rules-why-draft") || {}).checked;
  const testLines = useDraft ? rulesTextLines().filter(Boolean) : activeRuleLines();
  const ctx = { host: url.hostname, path: url.pathname, query: typedQ || url.searchParams.get("q") || url.searchParams.get("search_query") || "", now: when, sleepActive: false, usageSeconds: (k) => secs[k] || 0, categories: [] };
  const ex = FFSRulesText.explain(FFSRulesText.parsedRules(testLines), ctx);
  const v = document.createElement("div");
  v.className = "ffs-why-verdict";
  v.textContent = ex.verdict
    ? (ex.verdict.type === "block" ? "Blocked by: " : "Allowed by: ") + ex.verdict.rule
    : "No line blocks this address right now." + (ex.checks.length ? " The AI will still look for: " + ex.checks.join(", ") + "." : "");
  out.appendChild(v);
  if (!ex.rows.length) { const d = document.createElement("div"); d.className = "ffs-muted"; d.textContent = "None of your lines cover this address."; out.appendChild(d); }
  ex.rows.forEach((r) => {
    const d = document.createElement("div");
    d.className = "ffs-why-row " + r.state;
    const c = document.createElement("code"); c.textContent = r.line; d.appendChild(c);
    if (r.why) { const w = document.createElement("div"); w.className = "ffs-muted"; w.textContent = ({ wins: "Applies: ", lost: "Lost: ", cancelled: "Cancelled: ", inactive: "Off right now: " }[r.state] || "") + r.why; d.appendChild(w); }
    out.appendChild(d);
  });
  if (ex.hides.length) { const d = document.createElement("div"); d.className = "ffs-muted"; d.style.marginTop = "6px"; d.textContent = "Hidden on this address: " + ex.hides.join(", "); out.appendChild(d); }
}
(function wireWhy() {
  const b = document.getElementById("rules-why-go");
  if (!b) return;
  b.addEventListener("click", runWhy);
  document.getElementById("rules-why-url").addEventListener("keydown", (e) => { if (e.key === "Enter") runWhy(); });
})();


// ---------- Focus session ----------
const INTENT_KEY = "ffs_intent";
function hhmm(ms) { return FFSFormat.time(ms); }
async function getIntent() { try { return (await chrome.storage.local.get(INTENT_KEY))[INTENT_KEY] || null; } catch (e) { return null; } }
async function renderIntent() {
  const form = document.getElementById("session-form");
  if (!form) return;
  let s = await getIntent();
  const now = Date.now();
  const end = s ? Math.min(s.until || 0, s.endAt || Infinity) : 0;
  if (s && end <= now) { try { await chrome.storage.local.remove(INTENT_KEY); } catch (e) { /* ignore */ } s = null; }
  const live = document.getElementById("session-live");
  form.hidden = !!s;
  live.hidden = !s;
  document.getElementById("session-chip").textContent = s ? "· running: " + s.topic : "";
  if (s) {
    document.getElementById("session-text").textContent = "Focusing on \u201c" + s.topic + "\u201d until " + hhmm(s.until) + (s.endAt && s.endAt < s.until ? ". Ending early at " + hhmm(s.endAt) + "." : ".");
    document.getElementById("session-end").hidden = !!(s.endAt && s.endAt < s.until);
    document.getElementById("session-cancel-end").hidden = !(s.endAt && s.endAt < s.until);
  }
}
async function startIntent() {
  const out = document.getElementById("session-status");
  const topic = document.getElementById("session-topic").value.trim().slice(0, 120);
  const mins = Math.max(5, Math.min(480, parseInt(document.getElementById("session-mins").value, 10) || 45));
  if (!topic) { out.textContent = "Say what you're working on first."; return; }
  const cfg = ((await chrome.storage.local.get("ffs_ai_cfg")).ffs_ai_cfg) || {};
  if (cfg.provider !== "local" && cfg.provider !== "localfirst" && !currentSettings.apiKey) { out.textContent = "A focus session needs an AI: save an Anthropic key or set a local model (Settings > AI model and key)."; return; }
  await chrome.storage.local.set({ [INTENT_KEY]: { topic, started: Date.now(), until: Date.now() + mins * 60000, endAt: null } });
  out.textContent = "Started. New pages are checked from now on.";
  document.getElementById("session-topic").value = "";
  await renderIntent();
}
async function extendIntent() {
  const s = await getIntent(); if (!s) return;
  s.until += 15 * 60000; // more time is the strict direction: instant
  await chrome.storage.local.set({ [INTENT_KEY]: s });
  await renderIntent();
}
async function endIntent() {
  const s = await getIntent(); if (!s) return;
  const delay = (currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0;
  const out = document.getElementById("session-status");
  if (!delay) { await chrome.storage.local.remove(INTENT_KEY); out.textContent = "Session ended."; }
  else { s.endAt = Date.now() + delay * 1000; await chrome.storage.local.set({ [INTENT_KEY]: s }); out.textContent = "Ending early waits out your delay: the session stops at " + hhmm(s.endAt) + "."; }
  await renderIntent();
}
async function keepIntent() {
  const s = await getIntent(); if (!s) return;
  s.endAt = null;
  await chrome.storage.local.set({ [INTENT_KEY]: s });
  document.getElementById("session-status").textContent = "";
  await renderIntent();
}
(function wireIntent() {
  const b = document.getElementById("session-start");
  if (!b) return;
  b.addEventListener("click", startIntent);
  document.getElementById("session-extend").addEventListener("click", extendIntent);
  document.getElementById("session-end").addEventListener("click", endIntent);
  document.getElementById("session-cancel-end").addEventListener("click", keepIntent);
  renderIntent();
  setInterval(renderIntent, 15000);
})();


// ---------- Named sessions (session-core.js; started by the background) ----------
async function renderNamed() {
  const box = document.getElementById("named-sessions");
  if (!box) return;
  const specs = FFSSession.specs(FFSRulesText, activeRuleLines());
  const st = (await chrome.storage.local.get(FFSSession.KEY))[FFSSession.KEY] || null;
  const now = Date.now(), ph = FFSSession.phase(st, now);
  box.textContent = "";
  if (!specs.length) { box.appendChild(Object.assign(document.createElement("div"), { className: "ffs-muted", textContent: "No session lines yet." })); return; }
  const send = (type, name) => new Promise((res) => chrome.runtime.sendMessage({ type, name }, (r) => { void chrome.runtime.lastError; res(r || { ok: false, msg: "Couldn't reach the extension." }); }));
  const say = (r) => { document.getElementById("named-status").textContent = r.msg || ""; renderNamed(); };
  specs.forEach((sp) => {
    const running = ph.on && FFSSession.find([st], sp.name);
    const row = document.createElement("div"); row.className = "row"; row.setAttribute("role", "listitem"); row.style.alignItems = "center";
    const label = document.createElement("span"); label.className = "ffs-td-grow";
    label.textContent = sp.name + " \u00b7 " + FFSFormat.mins(sp.minutes) + (sp.strict ? " \u00b7 strict" : "") + (sp.breakMin ? " \u00b7 break " + FFSFormat.mins(sp.breakMin) + (sp.everyMin ? " every " + FFSFormat.mins(sp.everyMin) : "") : "") +
      (running ? " \u00b7 " + (ph.onBreak ? "on a break until " + FFSFormat.time(ph.breakEnds) : "running until " + FFSFormat.time(ph.ends)) : "");
    row.appendChild(label);
    const btn = (text, aria, fn, secondary) => { const b = document.createElement("button"); b.type = "button"; b.textContent = text; b.setAttribute("aria-label", aria); if (secondary) b.className = "secondary"; b.addEventListener("click", fn); row.appendChild(b); };
    if (!running) btn("Start", "Start session " + sp.name, async () => say(await send("ffs-session-start", sp.name)), ph.on);
    else {
      if (ph.canBreak) btn("Take the break", "Take the break in " + sp.name, async () => say(await send("ffs-session-break")), true);
      if (!st.strict && !st.endAt) btn("End early", "End " + sp.name + " early (waits your delay)", async () => say(await send("ffs-session-end")), true);
    }
    box.appendChild(row);
  });
}
(function wireNamed() {
  if (!document.getElementById("named-sessions")) return;
  const safe = () => { try { renderNamed().catch(() => {}); } catch (e) { /* settings not loaded yet */ } };
  setTimeout(safe, 600); // after options.js has read the settings
  setInterval(safe, 15000);
  try { chrome.storage.onChanged.addListener((ch, area) => { if ((area === "local" && ch[FFSSession.KEY]) || (area === "sync" && ch.sites)) setTimeout(safe, 100); }); } catch (e) { /* ignore */ }
})();

// ---------- Clean-day calendar (SUITE-SPEC §10): a month grid, clean days green, others muted, today outlined ----------
let calMonth = null; // [year, month] shown; null = this month
function cleanCalendar(history) {
  const now = new Date();
  const [y, m] = calMonth || [now.getFullYear(), now.getMonth()];
  const g = FFSLimits.monthGrid(history, y, m, Date.now());
  const box = document.createElement("section"); box.className = "ffs-cal"; box.setAttribute("aria-labelledby", "ffs-cal-h");
  const head = document.createElement("div"); head.className = "ffs-cal-head";
  const nav = (text, label, dy) => { const b = document.createElement("button"); b.type = "button"; b.className = "secondary"; b.textContent = text; b.setAttribute("aria-label", label);
    b.addEventListener("click", () => { const d = new Date(y, m + dy, 1); calMonth = [d.getFullYear(), d.getMonth()]; box.replaceWith(cleanCalendar(history)); }); return b; };
  const h = document.createElement("h3"); h.id = "ffs-cal-h"; h.textContent = g.title + ": " + g.clean + " clean " + (g.clean === 1 ? "day" : "days");
  head.append(nav("\u2039", "Previous month", -1), h);
  if (y < now.getFullYear() || (y === now.getFullYear() && m < now.getMonth())) head.append(nav("\u203a", "Next month", 1));
  box.appendChild(head);
  const t = document.createElement("table"); t.className = "ffs-cal-grid"; t.setAttribute("aria-labelledby", "ffs-cal-h");
  const hr = document.createElement("tr");
  ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"].forEach((d) => { const th = document.createElement("th"); th.scope = "col"; th.textContent = d; hr.appendChild(th); });
  t.appendChild(hr);
  const WORD = { clean: "clean", blocked: "had a block screen", untracked: "not tracked", future: "to come" };
  g.weeks.forEach((wk) => {
    const tr = document.createElement("tr");
    wk.forEach((c) => {
      const td = document.createElement("td");
      if (c) { td.textContent = String(c.day); td.className = "is-" + c.state + (c.today ? " is-today" : ""); td.setAttribute("aria-label", c.day + " " + g.title.split(" ")[0] + ": " + WORD[c.state] + (c.today ? ", today" : "")); if (c.today) td.setAttribute("aria-current", "date"); }
      tr.appendChild(td);
    });
    t.appendChild(tr);
  });
  box.appendChild(t);
  return box;
}

// ---------- Streaks (days since a loosening was started) ----------
function streakFromLog(log, now) {
  const DAY = 86400000;
  const startOf = (t) => { const d = new Date(t); d.setHours(0, 0, 0, 0); return d.getTime(); };
  const ts = (log || []).map((e) => e.t).filter((t) => typeof t === "number").sort((a, b) => a - b);
  if (!ts.length) return null;
  const days = (a, b) => Math.max(0, Math.round((startOf(b) - startOf(a)) / DAY));
  const current = days(ts[ts.length - 1], now);
  let best = current;
  for (let i = 1; i < ts.length; i++) best = Math.max(best, days(ts[i - 1], ts[i]));
  return { current, best };
}
function addStreakCards(grid) {
  try {
    chrome.storage.local.get("ffs_change_log", (o) => {
      const st = streakFromLog((o && o.ffs_change_log) || [], Date.now());
      if (!st) return;
      grid.appendChild(statCard(st.current + (st.current === 1 ? " day" : " days"), "since you last started loosening something", null));
      if (st.best > st.current) grid.appendChild(statCard(st.best + " days", "longest stretch without loosening (of the last 200 changes)", null));
    });
  } catch (e) { /* ignore */ }
}

// ---------- Reason replay: what you said last time you loosened the same line ----------
function replayReasons(el, lines) {
  try {
    chrome.storage.local.get("ffs_change_log", (o) => {
      const log = (o && o.ffs_change_log) || [];
      const seen = [];
      lines.forEach((ln) => {
        log.filter((e) => e.line === ln && e.reason).slice(-2).reverse().forEach((e) => seen.push({ line: ln, reason: e.reason, t: e.t }));
      });
      if (!seen.length) return;
      const box = document.createElement("div"); box.id = "rules-preview-replay"; box.className = "ffs-muted"; box.style.margin = "4px 0";
      const head = document.createElement("div"); head.textContent = "Last time you loosened this you said:"; box.appendChild(head);
      seen.slice(0, 4).forEach((x) => { const r = document.createElement("div"); r.textContent = "\u201c" + x.reason + "\u201d  (" + formatWhen(x.t) + ")"; box.appendChild(r); });
      const anchor = el.querySelector("#rules-preview-reason");
      if (anchor) el.insertBefore(box, anchor);
    });
  } catch (e) { /* ignore */ }
}

// ---------- Self-test ----------
async function runSelfTest() {
  const out = document.getElementById("selftest-out");
  out.innerHTML = "";
  const add = (state, text) => { const d = document.createElement("div"); d.className = "ffs-preview-line"; d.textContent = (state === "ok" ? "\u2713 " : state === "warn" ? "! " : "\u2717 ") + text; d.style.color = state === "ok" ? "" : state === "warn" ? "var(--orange, #9a5200)" : "var(--red, #c4231a)"; out.appendChild(d); };
  const lines = activeRuleLines();
  // 1. rules parse
  try {
    const parsed = FFSRulesText.parseAll(lines);
    const errs = parsed.filter((p) => p.kind === "error");
    if (errs.length) add("bad", errs.length + " rule line" + (errs.length > 1 ? "s" : "") + " don't parse (first: " + errs[0].error + ")"); else add("ok", "Rules parse (" + parsed.filter((p) => p.kind === "rule" || p.kind === "use").length + " active lines)");
  } catch (e) { add("bad", "Rules failed to parse: " + e.message); }
  // 2. dummy block fires, and the new matching helpers work
  try {
    const rl = FFSRulesText.parsedRules(["block selftest.invalid except ok.selftest.invalid"]);
    const ev = (h) => FFSRulesText.evaluate(rl, { host: h, path: "/", now: Date.now(), sleepActive: false, usageSeconds: () => 0, categories: [] });
    const a = ev("www.selftest.invalid"), b = ev("ok.selftest.invalid");
    add(a.decision && a.decision.type === "block" && !(b.decision && b.decision.type === "block") ? "ok" : "bad", "A dummy block rule fires, and its except clause lets the excepted address through");
  } catch (e) { add("bad", "Rule engine error: " + e.message); }
  // 2b. archive / cache / translate copies
  try {
    const U = FFSLimits.unwrapProxy;
    const okWrap = [["web.archive.org", "/web/20200101000000/https://reddit.com/r/x"], ["translate.google.com", "/translate?u=https%3A%2F%2Freddit.com%2F"], ["reddit-com.translate.goog", "/r/x?_x_tr_sl=en"], ["12ft.io", "/https://reddit.com/x"]].every((p) => { const u = U(p[0], p[1]); return u && u.host === "reddit.com"; });
    add(okWrap ? "ok" : "bad", "Wayback, translate, 12ft and similar copies are read as the site they show");
    const rl = FFSRulesText.parsedRules(lines);
    const hasBlocks = rl.some((r) => r.action === "block");
    const evh = (h) => FFSRulesText.evaluate(rl, { host: h, path: "/abc123", now: Date.now(), sleepActive: false, usageSeconds: () => 0, categories: [] });
    const open = ["archive.ph", "archive.today", "12ft.io"].filter((h) => { const d = evh(h).decision; return !(d && d.type === "block"); });
    if (hasBlocks) add(open.length ? "warn" : "ok", open.length ? "Archive services whose links don't contain the real address (" + open.join(", ") + ") aren't blocked, so a blocked page can still be read through them. Presets > Close the archive loophole adds them." : "Archive and cache services are blocked");
  } catch (e) { add("warn", "Couldn't check the archive loophole"); }
  // 3. sync room
  try {
    const size = JSON.stringify(currentSettings.sites || {}).length;
    add(size < 7000 ? "ok" : size < 7600 ? "warn" : "bad", "Synced settings are " + size + " of 7600 characters" + (size >= 7000 ? " (nearly full)" : ""));
  } catch (e) { add("warn", "Couldn't measure sync size"); }
  // 4. delay
  try {
    const d = (currentSettings.sites && currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0;
    add(d > 0 ? "ok" : "warn", d > 0 ? "Loosening delay is " + waitText(d) : "No delay is set, so loosening changes are instant");
  } catch (e) { /* ignore */ }
  // 5. private windows (InPrivate in Edge, Incognito in Chrome)
  try {
    const allowed = await (chrome.extension.isAllowedIncognitoAccess ? chrome.extension.isAllowedIncognitoAccess() : Promise.resolve(null));
    add(allowed === true ? "ok" : allowed === false ? "warn" : "warn", allowed === true ? "Allowed in " + FFS_BROWSER.words.private : allowed === false ? "Not allowed in " + FFS_BROWSER.words.private + ", so they are a way round every rule (" + FFS_BROWSER.words.privateHow + ")" : "Couldn't check private-window access");
  } catch (e) { add("warn", "Couldn't check private-window access"); }
  // 6. AI
  try {
    const cfg = (await chrome.storage.local.get("ffs_ai_cfg")).ffs_ai_cfg || { provider: "anthropic" };
    const key = (currentSettings.apiKey || "").trim();
    if (cfg.provider === "anthropic") add(key ? "ok" : "warn", key ? "Anthropic key saved (use Test in the AI section to spend a call on it)" : "No Anthropic key saved, so AI checks are off");
    else {
      const r = await chrome.runtime.sendMessage({ type: "ffs-test-ai", cfg: Object.assign({}, cfg, { provider: "local" }), apiKey: key });
      add(r && r.ok ? "ok" : (cfg.provider === "localfirst" && key ? "warn" : "bad"), r && r.ok ? "Local model answered" : "Local model didn't answer (" + ((r && r.error) || "no reply") + ")" + (key ? "; checks fall back to Anthropic" : "; with no Anthropic key, AI checks are off"));
    }
  } catch (e) { add("warn", "Couldn't test the AI: " + e.message); }
  // 7. gist sync
  try {
    const o = await chrome.storage.local.get(["ffs_gist_cfg", "ffs_gist_status"]);
    if (!o.ffs_gist_cfg || !o.ffs_gist_cfg.token) add("ok", "Gist sync isn't set up (fine if you use one device)");
    else { const st = o.ffs_gist_status || {}; add(st.ok === false ? "bad" : "ok", "Gist sync: " + (st.msg || "set up")); }
  } catch (e) { /* ignore */ }
  add("ok", "Version " + chrome.runtime.getManifest().version);
}
document.getElementById("selftest-run") && document.getElementById("selftest-run").addEventListener("click", () => { runSelfTest(); });


// ---------- Estimated AI spend (money) ----------
function fmtMoney(usd) {
  if (usd < 0.005) return usd === 0 ? "$0.00" : "<$0.01";
  return "$" + (usd < 1 ? usd.toFixed(3).replace(/0$/, "") : usd.toFixed(2));
}
function spendTotals(rec, now) {
  const days = (rec && rec.days) || {};
  const sum = (n) => { let t = 0; for (let i = 0; i < n; i++) { const k = FFSLimits.dayKey(now - i * 86400000); if (days[k]) t += days[k].usd; } return t; };
  return { today: sum(1), week: sum(7), month: sum(30) };
}
function addSpendCards(grid) {
  try {
    chrome.storage.local.get("ffs_ai_spend_v1", (o) => {
      const rec = o && o.ffs_ai_spend_v1;
      if (!rec || !rec.days) return;
      const t = spendTotals(rec, Date.now());
      grid.appendChild(statCard("\u2248 " + fmtMoney(t.today), "estimated Anthropic spend today", null));
      grid.appendChild(statCard("\u2248 " + fmtMoney(t.week), "last 7 days (" + fmtMoney(t.month) + " over 30 days)", null));
    });
  } catch (e) { /* ignore */ }
}


// ---------- Saved versions (command history) ----------
async function recordRulesVersion(lines) {
  try {
    const o = await chrome.storage.local.get("ffs_rules_history");
    const h = o.ffs_rules_history || [];
    const text = (lines || []).join("\n").replace(/\s+$/, "");
    if (h.length && h[h.length - 1].text === text) return;
    h.push({ t: Date.now(), text });
    await chrome.storage.local.set({ ffs_rules_history: h.slice(-20) });
  } catch (e) { /* ignore */ }
}
function renderRulesHistory() {
  const el = document.getElementById("rules-history");
  if (!el) return;
  chrome.storage.local.get("ffs_rules_history", (o) => {
    el.innerHTML = "";
    const h = ((o && o.ffs_rules_history) || []).slice().reverse();
    if (!h.length) { emptyNote(el, "Nothing yet. A version is kept each time you save rules."); return; }
    h.forEach((v) => {
      const lines = v.text ? v.text.split(/\n/) : [];
      const det = document.createElement("div"); det.className = "ffs-version-row";
      const sum = document.createElement("strong");
      sum.textContent = formatWhen(v.t) + " \u2014 " + lines.filter((l) => l.trim() && !/^\s*#/.test(l)).length + " active lines";
      det.appendChild(sum);
      const pre = document.createElement("pre"); pre.className = "ffs-muted"; pre.style.whiteSpace = "pre-wrap"; pre.textContent = v.text || "(empty)";
      det.appendChild(pre);
      const b = document.createElement("button"); b.type = "button"; b.className = "secondary"; b.textContent = "Restore into editor";
      b.addEventListener("click", () => {
        const ta = document.getElementById("rules-text");
        ta.value = v.text;
        rulesDirty = true; validateRulesText(); renderChanges(); showRulesSub("commands");
        flashStatus("Version put in the editor. Press Save rules to apply it (looser parts wait out the delay).", 7000);
      });
      det.appendChild(b);
      el.appendChild(det);
    });
  });
}
