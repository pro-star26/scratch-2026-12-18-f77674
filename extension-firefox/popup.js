// The saved look (accent, text size) from the settings page; theme.js has already set light or dark.
try { FFSLook.load((p) => FFSLook.apply(p)); } catch (e) { /* defaults */ }
// popup.js — the quick panel behind the toolbar button (setting: Appearance > Toolbar button).
(async function () {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const T = FFSRulesText, L = FFSLimits;
  const fmt = (s) => FFSFormat.mins(Math.round(s / 60));
  const now = Date.now();
  $("today").textContent = new Date(now).toLocaleDateString(undefined, { weekday: "long", day: "numeric", month: "short" });

  let sync = {}, local = {};
  try { sync = await chrome.storage.sync.get(["sites", "pending", "partner"]); local = await chrome.storage.local.get(["ffs_history_v1", "ffs_intent"]); } catch (e) { /* ignore */ }
  const rules = (sync.sites && sync.sites.rules) || {};
  const lines = Array.isArray(rules.lines) ? rules.lines : [];
  const history = local.ffs_history_v1 || {};

  // numbers
  const t = L.dayTotals(history[L.dayKey(now)]);
  $("s-time").textContent = fmt(t.secs || 0);
  $("s-blocks").textContent = String(t.strikes);
  try { $("s-streak").textContent = String(L.buildLong(history, now).currentStreak); } catch (e) { $("s-streak").textContent = "–"; }

  // focus session
  const s = local.ffs_intent;
  if (s && s.until && s.until > now) { const el = $("session"); el.hidden = false; el.textContent = "Focus session: “" + s.topic + "” until " + new Date(s.until).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }); }

  // goals
  try {
    const goals = T.goalsOf(lines);
    L.goalProgress(goals, history, now).slice(0, 4).forEach((g) => {
      const d = document.createElement("div"); d.className = "meter";
      const label = g.kind === "clean" ? g.label + ": " + g.detail : g.label + ": " + fmt(g.used) + " of " + fmt(g.target);
      d.textContent = label;
      const bar = document.createElement("div"); bar.className = "bar";
      const i = document.createElement("i"); i.style.width = Math.min(100, g.pct) + "%"; if (g.state === "near") i.className = "near"; if (g.state === "over") i.className = "over";
      bar.appendChild(i); d.appendChild(bar); $("goals").appendChild(d);
    });
  } catch (e) { /* ignore */ }

  // waiting changes and warnings
  const pending = (sync.pending || []).length;
  if (pending) { $("b-waiting").hidden = false; $("b-waiting").textContent = pending + " waiting change" + (pending === 1 ? "" : "s"); }
  const bad = lines.filter((l) => { const x = String(l).trim(); if (!x || x[0] === "#") return false; try { return T.parseLine(x, {}).kind === "error"; } catch (e) { return false; } });
  if (bad.length) { const w = $("warn"); w.hidden = false; w.textContent = bad.length + " rule line" + (bad.length === 1 ? " is" : "s are") + " unreadable. Open settings to fix."; }

  // this site
  let host = "";
  try {
    const tabs = await chrome.tabs.query({ active: true, currentWindow: true });
    const u = new URL(tabs[0].url);
    if (/^https?:$/.test(u.protocol)) host = u.hostname.toLowerCase().replace(/^www\./, "");
  } catch (e) { /* no tab or no access */ }
  $("host").textContent = host || "Open a website to see its options";
  const have = (line) => lines.some((l) => String(l).trim() === line);
  async function addLine(line, note) {
    if (have(line)) { $("site-note").textContent = "Already a rule: " + line; return; }
    const p = T.parseLine(line, {});
    if (!p || p.kind !== "rule") { $("site-note").textContent = "Couldn't make a rule from that."; return; }
    const sites = (await chrome.storage.sync.get("sites")).sites || {};
    sites.rules = Object.assign({ delaySeconds: 0 }, sites.rules, { lines: (((sites.rules || {}).lines) || []).concat(line), migrated: true });
    await chrome.storage.sync.set({ sites });
    lines.push(line);
    $("site-note").textContent = note + " It applies now. Removing it later waits out your delay.";
    ["b-block", "b-limit", "b-ask"].forEach((id) => { $(id).disabled = true; });
  }
  if (host) {
    ["b-block", "b-limit", "b-ask"].forEach((id) => { $(id).disabled = false; });
    $("b-block").addEventListener("click", () => addLine("block " + host, "Blocked " + host + "."));
    $("b-limit").addEventListener("click", () => addLine("limit " + host + " 30m", host + " is limited to 30 minutes a day."));
    $("b-ask").addEventListener("click", () => addLine("ask " + host, host + " will ask what you are here to do."));
    if (have("block " + host)) { $("site-note").textContent = "This site is already blocked."; $("b-block").disabled = true; }
  }
  $("b-settings").addEventListener("click", () => { chrome.runtime.openOptionsPage(); window.close(); });
  $("b-waiting").addEventListener("click", async () => { try { await chrome.storage.local.set({ ffs_open_hash: "waiting" }); } catch (e) { /* ignore */ } chrome.runtime.openOptionsPage(); window.close(); });
})();
