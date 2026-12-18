// ffs-why.js — what a block screen says about why and until when. The content scripts load it first.

// ---- when does a block end? Looks forward minute by minute (up to 8 days) with the same rule engine that
// blocked the page. Returns { at, left } or null when it can't say (no time condition, or it depends on
// usage / strikes / AI checks, which can't be predicted).
function ffsFmtLeft(ms) {
  const mins = Math.max(1, Math.round(ms / 60000));
  const d = Math.floor(mins / 1440), h = Math.floor((mins % 1440) / 60), m = mins % 60;
  return d > 0 ? d + "d " + h + "h" : h > 0 ? h + "h " + m + "m" : m + "m";
}
function ffsFmtAt(at, now) {
  const d = new Date(at), n = new Date(now);
  const time = ("0" + d.getHours()).slice(-2) + ":" + ("0" + d.getMinutes()).slice(-2);
  if (d.toDateString() === n.toDateString()) return time;
  return d.toLocaleDateString(undefined, { weekday: "short", day: "numeric", month: "short" }) + " " + time;
}
function ffsFirstOff(isOn, now, horizonMs, stepMs) {
  let t = Math.floor(now / stepMs) * stepMs + stepMs;
  for (; t <= now + horizonMs; t += stepMs) if (!isOn(t)) return t;
  return null;
}
function ffsBlockEnds(note, lines, now, host, path) {
  try {
    if (typeof FFSRulesText === "undefined" || !FFSRulesText._i || !note || !Array.isArray(lines)) return null;
    const I = FFSRulesText._i;
    const clean = String(note).split("  |  ")[0].trim();
    const p = I.parseLine(clean, I.buildDefs(lines));
    if (p.kind !== "rule" || !p.rule || p.rule.action !== "block" || !p.rule.when) return null;
    const all = I.parsedRules(lines);
    const dep = JSON.stringify(p.rule.when) + JSON.stringify(all.filter((r) => r.action === "downtime").map((r) => r.when));
    if (/"(usage|strikes|aiOut|category)"\s*:/.test(dep)) return null;
    const isOn = (t) => {
      const ctx = { now: t, host: host, path: path || "/" };
      ctx.sleepActive = I.downtimeActive(all, ctx);
      return I.whenTrue(p.rule, ctx);
    };
    if (!isOn(now)) return null;
    const at = ffsFirstOff(isOn, now, 8 * 86400000, 60000);
    return at ? { at: at, left: ffsFmtLeft(at - now), when: ffsFmtAt(at, now) } : { at: null, left: null, when: null };
  } catch (e) { return null; }
}
// While a `lock when …` / `lock until …` line is true, loosening can't be started. When does that stop?
function ffsLockEnds(lines, now) {
  try {
    if (typeof FFSRulesText === "undefined" || !FFSRulesText._i || !Array.isArray(lines)) return null;
    const I = FFSRulesText._i;
    const locks = I.parsedRules(lines).filter((r) => r.action === "lock" && r.when);
    if (!locks.length) return null;
    if (/"(usage|strikes|aiOut|category)"\s*:/.test(JSON.stringify(locks.map((r) => r.when)))) return null;
    const all = I.parsedRules(lines);
    const isOn = (t) => {
      const ctx = { now: t, host: "", path: "/" };
      ctx.sleepActive = I.downtimeActive(all, ctx);
      return locks.some((r) => I.whenTrue(r, ctx));
    };
    if (!isOn(now)) return null;
    const at = ffsFirstOff(isOn, now, 90 * 86400000, 900000);
    return at ? { at: at, left: ffsFmtLeft(at - now), when: ffsFmtAt(at, now) } : { at: null, left: null, when: null };
  } catch (e) { return null; }
}

// "What happens next" on a block screen: which rule did it, how long loosening it would wait, whether
// a removal is already counting down, and a way to open the settings. Read-only; never changes a rule.
async function ffsBlockDetails(inner, ruleNote, beforeEl) {
  try {
    if (!inner || inner.querySelector(".ffs-next-box")) return;
    const st = await chrome.storage.sync.get(["sites", "pending", "partner"]);
    const rules = (st.sites && st.sites.rules) || {};
    let secs = Number(rules.delaySeconds) || 0;
    const note = String(ruleNote || "");
    const dm = /\bdelay\s+(\d+)\s*(s|m|h)\b/i.exec(note);
    if (dm) secs = Number(dm[1]) * ({ s: 1, m: 60, h: 3600 })[dm[2].toLowerCase()];
    const fmt = (s) => s >= 3600 ? Math.round(s / 360) / 10 + " hours" : s >= 60 ? Math.round(s / 60) + " minutes" : s + " seconds";
    const lines = [];
    if (note) {
      const clean = note.split("  |  ")[0];
      const mine = (st.pending || []).filter((p) => p && p.list === "rulesLine" && String(p.value || "").trim() === clean.trim() && p.action === "remove");
      if (mine.length && mine[0].applyAt) {
        const left = Math.max(0, Math.round((mine[0].applyAt - Date.now()) / 60000));
        lines.push("You asked to take this rule out. It goes in " + (left > 0 ? left + " minute" + (left === 1 ? "" : "s") : "a moment") + ".");
      } else lines.push(secs > 0 ? "To get in, the rule has to be taken out, and that waits " + fmt(secs) + ". Adding a rule is instant." : "Your delay is 0, so the rule can be taken out straight away in settings.");
    }
    const rl = Array.isArray(rules.lines) ? rules.lines : [];
    const now = Date.now();
    const ends = ffsBlockEnds(note, rl, now, location.hostname, location.pathname);
    if (ends) lines.unshift(ends.when ? "This block ends at " + ends.when + " (in " + ends.left + ")." : "This block has no end in the next 8 days.");
    const lk = ffsLockEnds(rl, now);
    if (lk) lines.push(lk.when ? "A lock is on, so a loosening can't even be started until " + lk.when + " (in " + lk.left + ")." : "A lock is on and has no end in the next 90 days, so a loosening can't be started.");
    const pt = st.partner;
    if (pt && pt.on && pt.hash && pt.salt) lines.push("A partner lock is on, so loosening also needs your partner's code.");
    if (!lines.length) return;
    const box = document.createElement("div");
    box.className = "ffs-next-box";
    box.style.cssText = "margin:0 auto 14px;max-width:420px;text-align:left;font-size:13px;line-height:1.45;color:rgba(255,255,255,.75);border-left:3px solid #0a84ff;padding:2px 0 2px 10px;";
    lines.forEach((t) => { const d = document.createElement("div"); d.textContent = t; box.appendChild(d); });
    const a = document.createElement("button");
    a.type = "button"; a.textContent = "Open settings";
    a.style.cssText = "margin-top:6px;background:none;border:none;color:#64adff;text-decoration:underline;font-size:13px;cursor:pointer;padding:0;";
    a.addEventListener("click", () => { try { chrome.runtime.sendMessage({ type: "ffs-open-settings" }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ } });
    box.appendChild(a);
    if (beforeEl && beforeEl.parentNode === inner) inner.insertBefore(box, beforeEl); else inner.appendChild(box);
  } catch (e) { /* never break a block screen */ }
}
