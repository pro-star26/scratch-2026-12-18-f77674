// options.js — Focus Filter Suite settings page
//
// Owns all settings mutation logic. Tightening changes are written
// straight to chrome.storage.sync. Loosening changes are queued into
// settings.pending with a scheduled applyAt time instead — background.js
// periodically sweeps that queue and applies anything that's come due,
// and this page also sweeps on load/refresh so what you see here is
// always current.
//
// Each of the three sites (YouTube, Reddit, Web) has its OWN delay
// setting — there's no single shared delay. Only the API key is shared
// across all three.

const SITES = ["youtube", "reddit", "web", "limits", "rules", "instagram", "snapchat", "sleep"];


function cloneDefaults() {
  return {
    apiKey: "",
    delayReduction: { percent: 100, delaySeconds: 3600 },
    quietHours: { enabled: false, start: "23:00", end: "07:00", delaySeconds: 3600, blockStart: true, pauseDelays: false, exemptSleep: true },
    sites: {
      youtube: {
        blocklist: [],
        pausedBlocklist: [],
        delaySeconds: 0,
        toggles: {
          blockHomepage: true,
          blockShorts: true,
          blockSidebar: true,
          blockComments: true,
        blockPreviews: false,
          useTranscripts: true
        }
      },
      reddit: {
        blocklist: [],
        pausedBlocklist: [],
        delaySeconds: 0,
        toggles: {
          blockHomepage: true,
          blockSubredditFeed: false,
          blockSidebar: true
        }
      },
      web: {
        blocklist: [],
        pausedBlocklist: [],
        allowlist: [],
        pausedAllowlist: [],
        hostBlocklist: [],
        pausedHostBlocklist: [],
        timeLimits: [], // [{ domain, minutes }] — see limits-core.js
        pausedTimeLimits: [],
        delaySeconds: 0,
        toggles: { useContext: true }
      },
      limits: { delaySeconds: 0 },
      rules: { delaySeconds: 0, lines: [] },
      instagram: {
        delaySeconds: 0,
        toggles: {
          blockHomeFeed: true,
          blockReels: true,
          blockExplore: true,
          blockStories: true
        }
      },
      snapchat: {
        delaySeconds: 0,
        toggles: {
          blockStories: true,
          blockSpotlight: true
        }
      },
      sleep: {
        delaySeconds: 0,
        schedules: [], // "R|days|HH:MM|HH:MM" recurring, "O|startMs|endMs" one-off — see sleep-core.js
        webBlocklist: [], // extra blocked categories, only during downtime in filter mode
        webAllowlist: [], // sites that stay usable in downtime allowlist-only mode
        toggles: { blockAllSites: true, allowlistOnly: false }
      }
    },
    pending: [] // [{ id, site, list, action, value, applyAt }] — site is null only for "apiKey" pending items
  };
}

function getSettings() {
  return new Promise((resolve) => {
    chrome.storage.sync.get(cloneDefaults(), (stored) => {
      resolve(JSON.parse(JSON.stringify({ ...cloneDefaults(), ...stored })));
    });
  });
}

function setSettings(partial) {
  return new Promise((resolve) => {
    chrome.storage.sync.set(partial, resolve);
  });
}

const PAUSED_LIST_FOR = { blocklist: "pausedBlocklist", hostBlocklist: "pausedHostBlocklist", allowlist: "pausedAllowlist" };

function applyPendingItem(settings, item) {
  if (item.list === "delay") {
    settings.sites[item.site].delaySeconds = item.value;
    return;
  }
  if (item.list && item.list.startsWith("quiet:")) {
    // Quiet-hours settings are global (not per-site). Each item sets one field.
    if (!settings.quietHours) settings.quietHours = { enabled: false, start: "23:00", end: "07:00", delaySeconds: 3600, blockStart: true, pauseDelays: false, exemptSleep: true };
    const field = item.list.slice("quiet:".length);
    if (field === "window") {
      settings.quietHours.start = item.value.start;
      settings.quietHours.end = item.value.end;
    } else {
      settings.quietHours[field] = item.value;
    }
    return;
  }
  if (item.list && item.list.startsWith("reduceSite:")) {
    const st = settings.sites[item.site];
    if (!st.reduction) st.reduction = { percent: 100, delaySeconds: 3600 };
    st.reduction[item.list.slice("reduceSite:".length)] = item.value;
    return;
  }
  if (item.list && item.list.startsWith("reduce:")) {
    // "Delay reductions" settings are global: percent of a delay that lowering it takes,
    // and the delay for lowering that percentage.
    if (!settings.delayReduction) settings.delayReduction = { percent: 100, delaySeconds: 3600 };
    settings.delayReduction[item.list.slice("reduce:".length)] = item.value;
    return;
  }
  if (item.list === "timeLimit") {
    FFSLimits.applyPending(settings, item);
    return;
  }
  if (item.list === "rulesLine") {
    const r = settings.sites.rules;
    if (!Array.isArray(r.lines)) r.lines = [];
    if (item.action === "add") { if (r.lines.indexOf(item.value) === -1) r.lines.push(item.value); }
    else r.lines = r.lines.filter((l) => l !== item.value);
    return;
  }
  if (item.list === "apiKey") {
    settings.apiKey = "";
    return;
  }
  if (item.list === "aiCfg") {
    // the AI choice belongs to this device: only the one that asked for the change applies it
    chrome.storage.local.get("ffs_ai_waiting").then((o) => {
      if (o.ffs_ai_waiting === item.id) return chrome.storage.local.set({ ffs_ai_cfg: item.value }).then(() => chrome.storage.local.remove("ffs_ai_waiting"));
    }).catch(() => {});
    return;
  }
  if (item.list && item.list.startsWith("toggle:")) {
    const toggleKey = item.list.slice("toggle:".length);
    settings.sites[item.site].toggles[toggleKey] = item.value;
    return;
  }
  const arr = settings.sites[item.site][item.list];
  const idx = arr.findIndex((v) => v.toLowerCase() === String(item.value).toLowerCase());
  if (item.action === "add") {
    if (idx === -1) arr.push(item.value);
    const pk = PAUSED_LIST_FOR[item.list];
    const siteObj = settings.sites[item.site];
    if (pk && Array.isArray(siteObj[pk])) {
      siteObj[pk] = siteObj[pk].filter((v) => v.toLowerCase() !== String(item.value).toLowerCase());
    }
  } else if (idx !== -1) {
    const removed = arr.splice(idx, 1)[0];
    // Same rule as background.js: taking a category off a blocklist pauses it
    // (stops blocking, stays listed) instead of deleting it.
    const pausedKey = PAUSED_LIST_FOR[item.list];
    if (pausedKey) {
      const site = settings.sites[item.site];
      if (!Array.isArray(site[pausedKey])) site[pausedKey] = [];
      if (!site[pausedKey].some((v) => v.toLowerCase() === removed.toLowerCase())) {
        site[pausedKey].push(removed);
      }
    }
  }
}

// Defensive fallback for the same one-time migration background.js runs
// — idempotent, so running it here too (in case this page opens before
// background.js's migration has completed) is harmless.
async function runMigrationsLocally(settings) {
  let changed = false;
  ["youtube", "reddit", "web"].forEach((site) => {
    if (!Array.isArray(settings.sites[site].pausedBlocklist)) {
      settings.sites[site].pausedBlocklist = [];
      changed = true;
    }
  });
  if (!Array.isArray(settings.sites.web.hostBlocklist)) {
    settings.sites.web.hostBlocklist = [];
    changed = true;
  }
  ["pausedAllowlist", "pausedHostBlocklist"].forEach((key) => {
    if (!Array.isArray(settings.sites.web[key])) {
      settings.sites.web[key] = [];
      changed = true;
    }
  });
  if (FFSLimits.ensureShape(settings.sites.web)) changed = true;
  if (!settings.sites.limits) {
    settings.sites.limits = { delaySeconds: settings.sites.web.delaySeconds || 0 };
    changed = true;
  }
  if (!settings.sites.rules) {
    settings.sites.rules = { delaySeconds: settings.sites.web.delaySeconds || 0, lines: [] };
    changed = true;
  } else if (!Array.isArray(settings.sites.rules.lines)) {
    settings.sites.rules.lines = [];
    changed = true;
  }
  if (!settings.sites.youtube.toggles) {
    settings.sites.youtube.toggles = { blockHomepage: true, blockShorts: true, blockSidebar: true, blockComments: true, blockPreviews: false };
    changed = true;
  }
  if (settings.sites.youtube.toggles.useTranscripts === undefined) {
    settings.sites.youtube.toggles.useTranscripts = true;
    changed = true;
  }
  if (!settings.sites.web.toggles) {
    settings.sites.web.toggles = { useContext: true };
    changed = true;
  }
  if (!settings.sites.reddit.toggles) {
    settings.sites.reddit.toggles = { blockHomepage: true, blockSubredditFeed: false, blockSidebar: true };
    changed = true;
  }
  if (!settings.sites.instagram) {
    settings.sites.instagram = {
      delaySeconds: 0,
      toggles: { blockHomeFeed: true, blockReels: true, blockExplore: true, blockStories: true }
    };
    changed = true;
  }
  if (!settings.sites.snapchat) {
    settings.sites.snapchat = {
      delaySeconds: 0,
      toggles: { blockStories: true, blockSpotlight: true }
    };
    changed = true;
  }
  if (!settings.sites.sleep || !Array.isArray(settings.sites.sleep.schedules)) {
    settings.sites.sleep = {
      delaySeconds: (settings.sites.sleep && settings.sites.sleep.delaySeconds) || 0,
      schedules: []
    };
    changed = true;
  }
  {
    const sl = settings.sites.sleep;
    if (sl) {
      if (!Array.isArray(sl.webBlocklist)) { sl.webBlocklist = []; changed = true; }
      if (!Array.isArray(sl.webAllowlist)) { sl.webAllowlist = []; changed = true; }
      if (!sl.toggles) { sl.toggles = { blockAllSites: true, allowlistOnly: false }; changed = true; }
    }
    // Every site gets its own delay-reduction setting, starting from the shared one.
    const g = settings.delayReduction || { percent: 100, delaySeconds: 3600 };
    SITES.forEach((site) => {
      if (settings.sites[site] && !settings.sites[site].reduction) {
        settings.sites[site].reduction = { percent: g.percent, delaySeconds: g.delaySeconds };
        changed = true;
      }
    });
  }
  if (changed) await setSettings({ sites: settings.sites });
  return settings;
}

async function sweepAndGetSettings() {
  let settings = await getSettings();
  settings = await runMigrationsLocally(settings);

  const now = Date.now();
  const pending = settings.pending || [];
  const off = typeof FFSRulesText !== "undefined" && FFSRulesText.delaysOff(); // testing switch: nothing waits
  const partner = await FFSPartner.load();
  FFSRulesText.applyPauses(pending, settings.sites && settings.sites.rules && settings.sites.rules.lines);
  const isDueNow = (p) => FFSPartner.itemDue(p, now, partner, off);
  const due = pending.filter(isDueNow);
  if (due.length === 0) return settings;

  const remaining = pending.filter((p) => !isDueNow(p));
  due.forEach((item) => applyPendingItem(settings, item));
  await setSettings({
    sites: settings.sites,
    apiKey: settings.apiKey,
    quietHours: settings.quietHours,
    delayReduction: settings.delayReduction,
    pending: remaining
  });
  settings.pending = remaining;
  return settings;
}

function genId() {
  if (window.crypto && window.crypto.randomUUID) return window.crypto.randomUUID();
  return "id-" + Date.now() + "-" + Math.random().toString(36).slice(2);
}

function formatWhen(ts) { return FFSFormat.when(ts); }
// What a waiting row says, the same words on every app (SUITE-SPEC.md §8): "Applies in 12 m" or "Waiting for partner"
function waitWords(item, nowMs) {
  const now = nowMs || Date.now();
  try { if (typeof partnerCfg !== "undefined" && partnerCfg && FFSPartner.holdingReason(item, now, partnerCfg)) return "Waiting for partner"; } catch (e) { /* ignore */ }
  const due = effDue(item);
  return due > now ? "Applies in " + FFSFormat.left(due - now) : "Applies now";
}

const LIST_CONFIGS = [
  // `pausable`: taking an item off pauses it (stops blocking, stays listed with
  // Restore / Delete buttons) rather than deleting it. Pausing loosens, so it is
  // delayed; restoring tightens, so it is instant; deleting something that is
  // already paused changes nothing about what is blocked, so it is instant too.
  { site: "youtube", list: "blocklist", loosensOn: "remove", pausable: true },
  { site: "reddit", list: "blocklist", loosensOn: "remove", pausable: true },
  { site: "web", list: "blocklist", loosensOn: "remove", pausable: true },
  // Allowlist is the mirror image: taking a domain off it tightens (instant) and
  // pauses it; restoring it loosens, so Restore is queued for the site's delay.
  { site: "web", list: "allowlist", loosensOn: "add", pausable: true },
  { site: "web", list: "hostBlocklist", loosensOn: "remove", pausable: true },
  // Sleep schedules: adding one (or starting a one-off downtime) tightens, so
  // it's instant; removing one loosens, so it's delayed. `custom` means the
  // Sleep tab renders its own add form and chip labels (see renderSleep*).
  { site: "sleep", list: "schedules", loosensOn: "remove", custom: true },
  // Sleep "filter mode" (when "Block every website" is off): extra AI categories
  // that apply only during downtime, and an allowlist for "allow only these".
  // Adding a category tightens; adding an allowed site loosens.
  { site: "sleep", list: "webBlocklist", loosensOn: "remove" },
  { site: "sleep", list: "webAllowlist", loosensOn: "add" }
];

// Every toggle here means "block this thing" — so turning one ON always
// tightens (instant) and turning one OFF always loosens (delayed). Unlike
// LIST_CONFIGS there's no per-item loosensOn to vary; it's baked into
// what a toggle means.
const TOGGLE_CONFIGS = [
  { site: "youtube", key: "blockHomepage", label: "Block homepage feed" },
  { site: "youtube", key: "blockShorts", label: "Block Shorts" },
  { site: "youtube", key: "blockSidebar", label: "Block recommended sidebar" },
  { site: "youtube", key: "blockComments", label: "Block comments" },
  { site: "youtube", key: "blockPreviews", label: "Block thumbnail previews" },
  { site: "youtube", key: "useTranscripts", label: "Use video transcripts when filtering" },
  { site: "web", key: "useContext", label: "Include URL path and page text in checks" },
  { site: "reddit", key: "blockHomepage", label: "Block homepage feed" },
  { site: "reddit", key: "blockSubredditFeed", label: "Block subreddit feeds" },
  { site: "reddit", key: "blockSidebar", label: "Block sidebar" },
  { site: "instagram", key: "blockHomeFeed", label: "Block home feed" },
  { site: "instagram", key: "blockReels", label: "Block Reels" },
  { site: "instagram", key: "blockExplore", label: "Block search/explore" },
  { site: "instagram", key: "blockStories", label: "Block stories" },
  { site: "snapchat", key: "blockStories", label: "Block Stories" },
  { site: "snapchat", key: "blockSpotlight", label: "Block Spotlight" },
  { site: "sleep", key: "blockAllSites", label: "Block every website during downtime" },
  { site: "sleep", key: "allowlistOnly", label: "Filter mode: allow only the Sleep allowlist" }
];

let currentSettings = null;

async function refresh() {
  currentSettings = await sweepAndGetSettings();
  renderQuiet();
  renderReduction();
  SITES.forEach(renderSiteReduction);
  if (typeof renderRules === "function") renderRules();
  if (typeof renderPartner === "function") await renderPartner();
  await pruneExpiredSleepEntries();
  renderApiKey();
  SITES.forEach(renderSiteDelay);
  LIST_CONFIGS.forEach(renderListEditor);
  TOGGLE_CONFIGS.forEach(renderToggle);
  renderSleepStatus();
  if (typeof renderLimits === "function") await renderLimits();
}

// When a pending change really comes due (later than item.applyAt if quiet
// hours are pausing delays).
function effDue(item) {
  return item.applyAt;
}

// ---------- Quiet hours ----------
// Between the configured start and end times, no loosening change can be
// STARTED (queued). Changes that were queued earlier still come due as normal,
// and tightening, cancelling a pending change, and the quiet-hours settings
// themselves are always allowed. Loosening the quiet-hours settings goes
// through their own, separate delay (quietHours.delaySeconds), which can be
// started at any time of day.

// When a loosening change is refused, queuePending shows the reason and
// returns false. The caller's own "Queued..." message that follows would
// otherwise overwrite it, so flashStatus ignores messages for a moment after.
let quietRefusedAt = 0;

function minutesOf(hhmm) {
  const m = /^(\d{1,2}):(\d{2})$/.exec(String(hhmm || ""));
  if (!m) return null;
  return (Number(m[1]) % 24) * 60 + Number(m[2]);
}

// true when `min` (minutes since midnight) falls inside [start, end); windows
// may wrap past midnight (23:00 -> 07:00). start === end means no window.
function inWindow(min, start, end) {
  const s = minutesOf(start);
  const e = minutesOf(end);
  if (s === null || e === null || s === e) return false;
  return s < e ? min >= s && min < e : min >= s || min < e;
}

function quietLockedNow(now) {
  return null; // quiet hours were removed in 2.32; `lock when …` rules replace them
}
function quietLockedNowOld(now) {
  if (typeof FFSRulesText !== "undefined" && FFSRulesText.delaysOff()) return null; // testing switch: nothing waits or locks
  const q = currentSettings && currentSettings.quietHours;
  if (!q || !q.enabled || q.blockStart === false) return null;
  const d = now ? new Date(now) : new Date(Date.now());
  const min = d.getHours() * 60 + d.getMinutes();
  return inWindow(min, q.start, q.end) ? q : null;
}

function quietLockMessage(q) {
  return `Quiet hours: loosening changes can't be started between ${q.start} and ${q.end}. Try again after ${q.end}.`;
}

// ---------- Delay reductions ----------
// Lowering any delay takes `percent`% of that delay (100-1000%), so cutting a
// delay to 0 is never the quick route compared with just waiting out the old
// delay and flipping the feature itself. While the reduction waits, everything
// the delay governs still follows the OLD delay.

function clampPercent(p) {
  p = Number(p);
  return isFinite(p) ? Math.min(1000, Math.max(100, p)) : 100;
}

// With a site, that site's own percentage; without one, the shared one
// (used for the quiet-hours delay).
function reductionPercent(site) {
  return 100; // delay reductions were removed in 2.32: lowering a delay waits exactly that delay
}
function reductionPercentOld(site) {
  if (site && currentSettings && currentSettings.sites[site] && currentSettings.sites[site].reduction) {
    return clampPercent(currentSettings.sites[site].reduction.percent);
  }
  return clampPercent(currentSettings && currentSettings.delayReduction ? currentSettings.delayReduction.percent : 100);
}

function reductionWaitSeconds(oldDelaySeconds, site) {
  return Math.round((oldDelaySeconds * reductionPercent(site)) / 100);
}

async function queuePending(item, delaySeconds) {
  // "Lock everywhere" is running: no loosening can be started until it ends (like a `lock` rule).
  const lockedTo = typeof FFSSuite !== "undefined" ? FFSSuite.lockedNow() : 0;
  if (lockedTo) { flashStatus("Locked everywhere until " + FFSFormat.when(lockedTo) + ". Loosening can't be started until then.", 6000, true); return false; }
  if (typeof FFSRulesText !== "undefined" && FFSRulesText.delaysOff()) { delaySeconds = 0; item = Object.assign({}, item, { bypassQuiet: true }); }
  if (!item.bypassQuiet && !FFSQuiet.exemptsItem(currentSettings && currentSettings.quietHours, item)) {
    const q = quietLockedNow();
    if (q) {
      quietRefusedAt = Date.now();
      flashStatus(quietLockMessage(q), 6000, true);
      return false;
    }
  }
  const full = {
    id: genId(),
    site: item.site || null,
    list: item.list,
    action: item.action,
    value: item.value,
    reason: item.reason || null,
    frictionSeconds: item.frictionSeconds || 0,
    applyAt: Date.now() + delaySeconds * 1000,
    // startAt/durationMs let the delay pause while quiet hours are running.
    startAt: Date.now(),
    durationMs: delaySeconds * 1000
  };
  const pending = (currentSettings.pending || []).concat([full]);
  FFSRulesText.applyPauses(pending, currentSettings && currentSettings.sites && currentSettings.sites.rules && currentSettings.sites.rules.lines);
  await setSettings({ pending });
  currentSettings.pending = pending;
  return true;
}

async function cancelPending(id) {
  const pending = (currentSettings.pending || []).filter((p) => p.id !== id);
  await setSettings({ pending });
  await refresh();
}

// The one status bar (SUITE-SPEC.md §8): bottom of the window, one message, at most one action (Undo or Cancel).
// force = an error or a refusal (shown even right after a quiet-hours refusal, with a red dot).
function flashStatus(text, ms, force, action) {
  if (!force && Date.now() - quietRefusedAt < 1500) return;
  const el = document.getElementById("status");
  el.textContent = "";
  el.setAttribute("role", "status");
  el.classList.toggle("err", !!force);
  const t = document.createElement("span"); t.className = "ffs-status-t"; t.textContent = text; el.appendChild(t);
  if (action && action.label && typeof action.run === "function") {
    const b = document.createElement("button"); b.type = "button"; b.textContent = action.label;
    b.addEventListener("click", () => { el.textContent = ""; action.run(); });
    el.appendChild(b);
  }
  const token = {}; el._ffsTok = token;
  setTimeout(() => { if (el._ffsTok === token) el.textContent = ""; }, ms || (action ? 8000 : 2500));
}

// ---------- Quiet hours settings ----------

function quietPending(field) {
  return (currentSettings.pending || []).filter((p) => p.site === "quiet" && p.list === `quiet:${field}`);
}

function renderQuiet() {
  const q = currentSettings.quietHours;
  document.getElementById("quiet-enabled").checked = !!q.enabled;
  document.getElementById("quiet-block-start").checked = q.blockStart !== false;
  document.getElementById("quiet-pause-delays").checked = !!q.pauseDelays;
  document.getElementById("quiet-exempt-sleep").checked = q.exemptSleep !== false;
  const startEl = document.getElementById("quiet-start");
  const endEl = document.getElementById("quiet-end");
  if (document.activeElement !== startEl) startEl.value = q.start;
  if (document.activeElement !== endEl) endEl.value = q.end;
  const delayEl = document.getElementById("quiet-delay");
  if (document.activeElement !== delayEl) delayEl.value = q.delaySeconds;

  const locked = quietLockedNow();
  const parts = [];
  if (q.blockStart !== false) parts.push(`loosening changes can't be started between ${q.start} and ${q.end}`);
  if (q.pauseDelays) parts.push(`running delays are paused between ${q.start} and ${q.end}`);
  if (q.exemptSleep !== false && parts.length > 0) parts.push("Sleep (downtime) is exempt");
  const inNow = q.enabled && FFSQuiet.inWindow(new Date(Date.now()).getHours() * 60 + new Date(Date.now()).getMinutes(), q.start, q.end);
  document.getElementById("quiet-state").textContent = !q.enabled
    ? "Quiet hours are off."
    : parts.length === 0
    ? "On, but both options below are off, so it has no effect."
    : (inNow || locked ? "In effect now \u2014 " : "On \u2014 ") + parts.join("; ") + ".";

  const container = document.getElementById("quiet-pending");
  container.innerHTML = "";
  const describe = (item) =>
    item.list === "quiet:enabled" ? "Quiet hours will be turned off"
    : item.list === "quiet:blockStart" ? "The start lock will be turned off"
    : item.list === "quiet:pauseDelays" ? "Pausing of delays will be turned off"
    : item.list === "quiet:exemptSleep" ? "Sleep will become exempt from quiet hours"
    : item.list === "quiet:window" ? `Quiet hours window will change to ${item.value.start}\u2013${item.value.end}`
    : `Quiet-hours change delay will become ${item.value}s`;
  (currentSettings.pending || [])
    .filter((p) => p.site === "quiet")
    .forEach((item) => {
      const div = document.createElement("div");
      div.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent = `${describe(item)} at ${formatWhen(effDue(item))}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(item.id));
      div.appendChild(span);
      div.appendChild(btn);
      container.appendChild(div);
    });
}

// These changes are exempt from the lock itself (otherwise you could never
// loosen it) but go through their own delay, quietHours.delaySeconds.
async function queueQuiet(field, value) {
  const exists = quietPending(field).length > 0;
  if (!exists) {
    // Lowering the quiet-hours delay is a delay reduction, so it also waits the
    // reduction percentage of the current delay; other quiet changes use the delay as is.
    const base = currentSettings.quietHours.delaySeconds || 0;
    const wait = field === "delay" ? reductionWaitSeconds(base) : base;
    await queuePending(
      { site: "quiet", list: `quiet:${field}`, action: "set", value, bypassQuiet: true },
      wait
    );
  }
}

async function cancelQuiet(field) {
  const pending = (currentSettings.pending || []).filter((p) => !(p.site === "quiet" && p.list === `quiet:${field}`));
  currentSettings.pending = pending;
  await setSettings({ pending });
}

async function onQuietEnabledChange() {
  const checked = document.getElementById("quiet-enabled").checked;
  if (checked) {
    await cancelQuiet("enabled");
    currentSettings.quietHours.enabled = true;
    await setSettings({ quietHours: currentSettings.quietHours, pending: currentSettings.pending });
    flashStatus("Quiet hours turned on instantly.");
  } else {
    await queueQuiet("enabled", false);
    flashStatus("Turning quiet hours off loosens restriction \u2014 queued, using the quiet-hours delay.");
  }
  await refresh();
}

// The two quiet-hours options: switching one on is instant (tightening);
// switching one off loosens, so it goes through the quiet-hours delay.
async function onQuietOptionChange(field, boxId) {
  const checked = document.getElementById(boxId).checked;
  const q = currentSettings.quietHours;
  const current = field === "blockStart" ? q.blockStart !== false : !!q.pauseDelays;
  if (checked === current) return;
  if (checked) {
    await cancelQuiet(field);
    q[field] = true;
    await setSettings({ quietHours: q, pending: currentSettings.pending });
    flashStatus("Turned on instantly.");
  } else {
    await queueQuiet(field, false);
    flashStatus("Turning this off loosens restriction \u2014 queued, using the quiet-hours delay.");
  }
  await refresh();
}

// Exempting Sleep LOOSENS quiet hours (Sleep changes could then be made during
// the window), so switching it on waits for the quiet-hours delay; switching it
// off (Sleep follows quiet hours like everything else) is instant.
async function onExemptSleepChange() {
  const checked = document.getElementById("quiet-exempt-sleep").checked;
  const q = currentSettings.quietHours;
  const current = q.exemptSleep !== false;
  if (checked === current) { await cancelQuiet("exemptSleep"); await refresh(); return; }
  if (!checked) {
    await cancelQuiet("exemptSleep");
    q.exemptSleep = false;
    await setSettings({ quietHours: q, pending: currentSettings.pending });
    flashStatus("Sleep now follows quiet hours \u2014 instant.");
  } else {
    await queueQuiet("exemptSleep", true);
    flashStatus("Exempting Sleep loosens quiet hours \u2014 queued, using the quiet-hours delay.");
  }
  await refresh();
}

function coverage(start, end) {
  const out = new Array(1440).fill(false);
  for (let m = 0; m < 1440; m++) out[m] = inWindow(m, start, end);
  return out;
}

async function saveQuietWindow() {
  const start = document.getElementById("quiet-start").value;
  const end = document.getElementById("quiet-end").value;
  if (minutesOf(start) === null || minutesOf(end) === null) {
    flashStatus("Pick a start and end time.");
    return;
  }
  const q = currentSettings.quietHours;
  if (start === q.start && end === q.end) return;
  const oldCov = coverage(q.start, q.end);
  const newCov = coverage(start, end);
  const coversEverythingBefore = oldCov.every((covered, m) => !covered || newCov[m]);
  if (coversEverythingBefore) {
    // Same or longer window: tightening, instant.
    await cancelQuiet("window");
    q.start = start;
    q.end = end;
    await setSettings({ quietHours: q, pending: currentSettings.pending });
    flashStatus("Quiet hours window saved.");
  } else {
    await queueQuiet("window", { start, end });
    flashStatus("Shortening the window loosens restriction \u2014 queued, using the quiet-hours delay.");
  }
  await refresh();
}

async function saveQuietDelay() {
  const newVal = parseFloat(document.getElementById("quiet-delay").value);
  if (!isFinite(newVal) || newVal < 0) {
    flashStatus("Enter a valid non-negative number of seconds.");
    return;
  }
  const q = currentSettings.quietHours;
  if (newVal === q.delaySeconds) return;
  if (newVal > q.delaySeconds) {
    await cancelQuiet("delay");
    q.delaySeconds = newVal;
    await setSettings({ quietHours: q, pending: currentSettings.pending });
    flashStatus("Saved.");
  } else {
    await queueQuiet("delay", newVal);
    flashStatus("Shortening this delay loosens restriction \u2014 queued, using the current delay.");
  }
  await refresh();
}

function reductionPending(field) {
  return (currentSettings.pending || []).filter((p) => p.site === "reduce" && p.list === `reduce:${field}`);
}

function renderReduction() {
  const r = currentSettings.delayReduction;
  const pctEl = document.getElementById("reduce-percent");
  const delEl = document.getElementById("reduce-delay");
  if (document.activeElement !== pctEl) pctEl.value = reductionPercent();
  if (document.activeElement !== delEl) delEl.value = r.delaySeconds;
  const container = document.getElementById("reduce-pending");
  container.innerHTML = "";
  (currentSettings.pending || [])
    .filter((p) => p.site === "reduce")
    .forEach((item) => {
      const div = document.createElement("div");
      div.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent =
        (item.list === "reduce:percent"
          ? `Lowering a delay will wait ${item.value}% of it`
          : `Delay for lowering this wait will become ${item.value}s`) + ` at ${formatWhen(effDue(item))}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(item.id));
      div.appendChild(span);
      div.appendChild(btn);
      container.appendChild(div);
    });
}

async function cancelReduction(field) {
  const pending = (currentSettings.pending || []).filter((p) => !(p.site === "reduce" && p.list === `reduce:${field}`));
  currentSettings.pending = pending;
  await setSettings({ pending });
}

async function saveReductionPercent() {
  const v = Math.round(parseFloat(document.getElementById("reduce-percent").value));
  if (!isFinite(v) || v < 100 || v > 1000) {
    flashStatus("Enter a percentage from 100 to 1000.");
    return;
  }
  const r = currentSettings.delayReduction;
  const old = reductionPercent();
  if (v === old) return;
  if (v > old) {
    await cancelReduction("percent");
    r.percent = v;
    await setSettings({ delayReduction: r, pending: currentSettings.pending });
    flashStatus("Saved.");
  } else if (reductionPending("percent").length === 0) {
    // Lowering the percentage loosens restriction: it waits for its own delay,
    // itself stretched by the current percentage (it is a delay reduction too).
    await queuePending(
      { site: "reduce", list: "reduce:percent", action: "set", value: v },
      reductionWaitSeconds(r.delaySeconds || 0)
    );
    flashStatus("Lowering this percentage loosens restriction \u2014 queued.");
  }
  await refresh();
}

async function saveReductionDelay() {
  const v = parseFloat(document.getElementById("reduce-delay").value);
  if (!isFinite(v) || v < 0) {
    flashStatus("Enter a valid non-negative number of seconds.");
    return;
  }
  const r = currentSettings.delayReduction;
  if (v === r.delaySeconds) return;
  if (v > r.delaySeconds) {
    await cancelReduction("delay");
    r.delaySeconds = v;
    await setSettings({ delayReduction: r, pending: currentSettings.pending });
    flashStatus("Saved.");
  } else if (reductionPending("delay").length === 0) {
    await queuePending(
      { site: "reduce", list: "reduce:delay", action: "set", value: v },
      reductionWaitSeconds(r.delaySeconds || 0)
    );
    flashStatus("Shortening this delay loosens restriction \u2014 queued.");
  }
  await refresh();
}

// ---------- Per-site delay reductions ----------
// Each site has its own "lowering this delay waits N% of it" setting plus the
// delay for lowering that percentage. Same rules as the shared one: raising is
// instant, lowering is queued (using that site's reduction delay, stretched by
// that site's percentage).

function siteReductionOf(site) {
  const r = currentSettings.sites[site].reduction;
  return r || currentSettings.delayReduction || { percent: 100, delaySeconds: 3600 };
}

function siteReductionPending(site, field) {
  return (currentSettings.pending || []).filter((p) => p.site === site && p.list === `reduceSite:${field}`);
}

function renderSiteReduction(site) {
  const pctEl = document.getElementById(`${site}-reduce-percent`);
  if (!pctEl) return;
  const delEl = document.getElementById(`${site}-reduce-delay`);
  const r = siteReductionOf(site);
  if (document.activeElement !== pctEl) pctEl.value = clampPercent(r.percent);
  if (document.activeElement !== delEl) delEl.value = r.delaySeconds;
  const container = document.getElementById(`${site}-reduce-pending`);
  if (!container) return;
  container.innerHTML = "";
  (currentSettings.pending || [])
    .filter((p) => p.site === site && typeof p.list === "string" && p.list.startsWith("reduceSite:"))
    .forEach((item) => {
      const div = document.createElement("div");
      div.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent =
        (item.list === "reduceSite:percent"
          ? `${siteLabel(site)}: lowering its delay will wait ${item.value}% of it`
          : `${siteLabel(site)}: delay for lowering that wait will become ${item.value}s`) + ` at ${formatWhen(effDue(item))}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(item.id));
      div.appendChild(span);
      div.appendChild(btn);
      container.appendChild(div);
    });
}

async function saveSiteReduction(site, field) {
  const el = document.getElementById(`${site}-reduce-${field === "percent" ? "percent" : "delay"}`);
  let v = parseFloat(el.value);
  if (field === "percent") {
    v = Math.round(v);
    if (!isFinite(v) || v < 100 || v > 1000) { flashStatus("Enter a percentage from 100 to 1000."); return; }
  } else if (!isFinite(v) || v < 0) {
    flashStatus("Enter a valid non-negative number of seconds.");
    return;
  }
  const st = currentSettings.sites[site];
  if (!st.reduction) st.reduction = { ...siteReductionOf(site) };
  const old = field === "percent" ? clampPercent(st.reduction.percent) : st.reduction.delaySeconds;
  if (v === old) return;
  if (v > old) {
    const pending = (currentSettings.pending || []).filter((p) => !(p.site === site && p.list === `reduceSite:${field}`));
    currentSettings.pending = pending;
    st.reduction[field === "percent" ? "percent" : "delaySeconds"] = v;
    await setSettings({ sites: currentSettings.sites, pending });
    flashStatus("Saved.");
  } else if (siteReductionPending(site, field).length === 0) {
    await queuePending(
      { site, list: `reduceSite:${field}`, action: "set", value: v },
      reductionWaitSeconds(st.reduction.delaySeconds || 0, site)
    );
    flashStatus("Lowering this loosens restriction \u2014 queued.");
  }
  await refresh();
}

// ---------- Shared: API key only ----------

function renderApiKey() {
  document.getElementById("apiKey").value = currentSettings.apiKey || "";

  const container = document.getElementById("shared-pending");
  container.innerHTML = "";
  (currentSettings.pending || [])
    .filter((p) => p.list === "apiKey")
    .forEach((item) => {
      const div = document.createElement("div");
      div.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent = `API key will be cleared at ${formatWhen(effDue(item))}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(item.id));
      div.appendChild(span);
      div.appendChild(btn);
      container.appendChild(div);
    });
}

async function saveApiKey() {
  const newVal = document.getElementById("apiKey").value.trim();
  const oldVal = currentSettings.apiKey || "";
  if (newVal === oldVal) return;

  if (newVal === "" && oldVal !== "") {
    const alreadyPending = (currentSettings.pending || []).some((p) => p.list === "apiKey");
    if (!alreadyPending) {
      // Which site's delay protects a shared-resource change like this?
      // Use the longest of the three site delays, so clearing the key
      // can't be used to route around whichever site you set the
      // strictest delay on.
      const longestDelay = Math.max(
        ...SITES.filter((s) => s !== "sleep").map((s) => currentSettings.sites[s].delaySeconds || 0)
      );
      await queuePending({ list: "apiKey", action: "clear", value: null }, longestDelay);
    }
    flashStatus("Clearing your key is a loosening change — queued, not immediate.");
  } else {
    await setSettings({ apiKey: newVal });
    currentSettings.apiKey = newVal;
    flashStatus("Saved.");
  }
  await refresh();
}

// ---------- AI provider (this device) ----------

const AI_CFG_KEY = "ffs_ai_cfg";
async function loadAiCfg() {
  const o = await chrome.storage.local.get(AI_CFG_KEY);
  const c = (o && o[AI_CFG_KEY]) || {};
  document.getElementById("ai-provider").value = c.provider === "local" || c.provider === "localfirst" ? c.provider : "anthropic";
  document.getElementById("ai-strong").value = c.strong === "haiku" ? "haiku" : "sonnet";
  document.getElementById("ai-url").value = c.url || "http://127.0.0.1:11434/v1/chat/completions";
  document.getElementById("ai-model").value = c.model || "llama3.2:3b";
  document.getElementById("ai-local-box").hidden = !(c.provider === "local" || c.provider === "localfirst");
  const w = (await chrome.storage.local.get("ffs_ai_waiting")).ffs_ai_waiting;
  const item = w && ((await chrome.storage.sync.get({ pending: [] })).pending || []).filter((p) => p.id === w)[0];
  if (item) aiStatus("A change to " + ({ local: "the local model", localfirst: "local first" }[item.value.provider] || "Anthropic") + " is waiting until " + formatWhen(item.applyAt) + ". Save your current choice again to cancel.");
}
function readAiForm() {
  return {
    provider: ["local", "localfirst"].indexOf(document.getElementById("ai-provider").value) !== -1 ? document.getElementById("ai-provider").value : "anthropic",
    strong: document.getElementById("ai-strong").value === "haiku" ? "haiku" : "sonnet",
    url: document.getElementById("ai-url").value.trim(),
    model: document.getElementById("ai-model").value.trim()
  };
}
function aiStatus(t) { document.getElementById("ai-status").textContent = t; }
async function saveAiCfg() {
  const cfg = readAiForm();
  if (cfg.provider !== "anthropic") {
    if (!/^https?:\/\/(127\.0\.0\.1|localhost|\[::1\]|192\.168\.|10\.|172\.(1[6-9]|2\d|3[01])\.)/i.test(cfg.url)) { aiStatus("Use an address on this computer or your home network (e.g. http://127.0.0.1:11434/…)."); return; }
    if (!cfg.model) { aiStatus("Enter the model name."); return; }
  }
  const old = Object.assign({ provider: "anthropic", url: "http://127.0.0.1:11434/v1/chat/completions", model: "llama3.2:3b" }, (await chrome.storage.local.get(AI_CFG_KEY))[AI_CFG_KEY] || {});
  // Waits only when it takes checking away from Claude (or points the local judge somewhere else while it is in use).
  const rank = (p) => (p === "local" ? 0 : p === "localfirst" ? 1 : 2);
  const moved = old.provider !== "anthropic" && cfg.provider !== "anthropic" && (cfg.url !== old.url || cfg.model !== old.model);
  const waits = !!(currentSettings.apiKey || "").trim() && (rank(cfg.provider) < rank(old.provider) || moved);
  const delay = Math.max(...SITES.filter((s) => s !== "sleep").map((s) => currentSettings.sites[s].delaySeconds || 0), (currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0);
  const earlier = (currentSettings.pending || []).filter((p) => p.list === "aiCfg");
  for (const p of earlier) await cancelPending(p.id);
  await chrome.storage.local.remove("ffs_ai_waiting");
  if (waits && delay > 0 && !(typeof FFSRulesText !== "undefined" && FFSRulesText.delaysOff())) {
    const ok = await queuePending({ list: "aiCfg", site: null, action: "set", value: cfg }, delay);
    const item = (currentSettings.pending || []).filter((p) => p.list === "aiCfg").pop();
    if (ok !== false && item) {
      await chrome.storage.local.set({ ffs_ai_waiting: item.id });
      aiStatus("This moves checking away from Claude, so it waits until " + formatWhen(effDue(item)) + ". Save your current choice again to cancel.");
    } else aiStatus("Not saved: changes that loosen are locked right now.");
    return;
  }
  await chrome.storage.local.set({ [AI_CFG_KEY]: cfg });
  document.getElementById("ai-local-box").hidden = cfg.provider === "anthropic";
  aiStatus(cfg.provider === "localfirst" ? "Saved. Local model first; Anthropic when it is unsure." : cfg.provider === "local" ? "Saved. Using the local model on this device." : "Saved. Using Anthropic.");
}
async function testAi() {
  aiStatus("Testing…");
  const cfg = readAiForm();
  try {
    const r = await chrome.runtime.sendMessage({ type: "ffs-test-ai", cfg, apiKey: document.getElementById("apiKey").value.trim() });
    if (r && r.ok) aiStatus("Works. The model answered: " + String(r.reply).slice(0, 40) + (r.ranTrue ? "" : " (not the expected “true”, so a very small model may be unreliable)"));
    else aiStatus("Failed: " + ((r && r.error) || "no answer"));
  } catch (e) { aiStatus("Failed: " + ((e && e.message) || e)); }
}
document.getElementById("ai-provider").addEventListener("change", () => { document.getElementById("ai-local-box").hidden = document.getElementById("ai-provider").value === "anthropic"; });
document.getElementById("ai-save").addEventListener("click", saveAiCfg);
document.getElementById("ai-test").addEventListener("click", testAi);
loadAiCfg();

// ---------- Per-site delay ----------

function siteLabel(site) {
  if (site === "youtube") return "YouTube";
  if (site === "reddit") return "Reddit";
  if (site === "instagram") return "Instagram";
  if (site === "snapchat") return "Snapchat";
  if (site === "sleep") return "Sleep";
  if (site === "limits") return "Limits";
  if (site === "rules") return "Rules";
  return "Web";
}

function renderSiteDelay(site) {
  const input = document.getElementById(`${site}-delay`);
  if (!input) return;
  input.value = currentSettings.sites[site].delaySeconds;

  const container = document.getElementById(`${site}-delay-pending`);
  if (!container) return;
  container.innerHTML = "";
  (currentSettings.pending || [])
    .filter((p) => p.site === site && p.list === "delay")
    .forEach((item) => {
      const div = document.createElement("div");
      div.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent = `${siteLabel(site)} delay will change to ${item.value}s at ${formatWhen(effDue(item))}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(item.id));
      div.appendChild(span);
      div.appendChild(btn);
      container.appendChild(div);
    });
}

async function saveSiteDelay(site) {
  const input = document.getElementById(`${site}-delay`);
  const newVal = parseFloat(input.value);
  if (!isFinite(newVal) || newVal < 0) {
    flashStatus("Enter a valid non-negative number of seconds.");
    return;
  }
  const oldVal = currentSettings.sites[site].delaySeconds;
  if (newVal === oldVal) return;

  if (newVal < oldVal) {
    const alreadyPending = (currentSettings.pending || []).some((p) => p.site === site && p.list === "delay");
    if (!alreadyPending) {
      await queuePending({ site, list: "delay", action: "set", value: newVal }, reductionWaitSeconds(oldVal, site));
    }
    flashStatus(`Shortening ${siteLabel(site)}'s delay is itself a loosening change — queued, not immediate.`);
  } else {
    currentSettings.sites[site].delaySeconds = newVal;
    await setSettings({ sites: currentSettings.sites });
    flashStatus("Saved.");
  }
  await refresh();
}

// ---------- List editors (blocklist / allowlist / host blocklist) ----------

function labelFor(list) {
  if (list === "blocklist") return "category";
  if (list === "allowlist") return "domain";
  if (list === "hostBlocklist") return "website";
  if (list === "webBlocklist") return "category";
  if (list === "webAllowlist") return "domain";
  return "item";
}

function renderListEditor(config) {
  const container = document.getElementById(`editor-${config.site}-${config.list}`);
  if (!container) return;

  const activeItems = displayOrder(config, currentSettings.sites[config.site][config.list] || []);
  const pendingForList = (currentSettings.pending || []).filter((p) => p.site === config.site && p.list === config.list);
  const pendingAdds = pendingForList.filter((p) => p.action === "add");

  // Preserve the <h3> heading, rebuild everything after it.
  const heading = container.querySelector("h3");
  container.innerHTML = "";
  if (heading) container.appendChild(heading);

  const chipsWrap = document.createElement("div");
  chipsWrap.className = "ffs-chips";
  activeItems.forEach((value) => {
    const pendingRemoval = pendingForList.find(
      (p) => p.action === "remove" && String(p.value).toLowerCase() === value.toLowerCase()
    );
    const chip = document.createElement("span");
    chip.className = "ffs-chip" + (pendingRemoval ? " ffs-chip-pending" : "");
    const text = document.createElement("span");
    text.textContent = displayLabel(config, value);
    chip.appendChild(text);

    if (pendingRemoval) {
      const note = document.createElement("span");
      note.className = "ffs-chip-note";
      note.textContent = `(${config.pausable ? "pausing" : "removing"} ${formatWhen(effDue(pendingRemoval))})`;
      chip.appendChild(note);
      const undoBtn = document.createElement("button");
      undoBtn.type = "button";
      undoBtn.className = "ffs-chip-remove";
      undoBtn.textContent = "\u21b6";
      undoBtn.title = config.pausable ? "Cancel scheduled pause" : "Cancel scheduled removal";
      undoBtn.addEventListener("click", () => cancelPending(pendingRemoval.id));
      chip.appendChild(undoBtn);
    } else {
      const removeBtn = document.createElement("button");
      removeBtn.type = "button";
      removeBtn.className = "ffs-chip-remove";
      removeBtn.textContent = "\u00d7";
      removeBtn.title = config.pausable && config.loosensOn === "add"
        ? "Pause (stop allowing it, keep it in the list \u2014 instant)"
        : config.pausable
        ? "Pause (stops blocking, keeps it in the list — delayed, since this loosens restriction)"
        : config.loosensOn === "remove" ? "Remove (delayed — this loosens restriction)" : "Remove (instant)";
      removeBtn.addEventListener("click", () => handleRemove(config, value));
      chip.appendChild(removeBtn);
    }
    chipsWrap.appendChild(chip);
  });
  if (activeItems.length === 0) {
    const empty = document.createElement("div");
    empty.className = "ffs-hint";
    empty.style.marginTop = "0";
    empty.textContent = config.list === "schedules" ? "(no schedules yet)" : "(none yet)";
    chipsWrap.appendChild(empty);
  }
  container.appendChild(chipsWrap);

  if (config.pausable) renderPausedChips(container, config);

  if (pendingAdds.length > 0) {
    const pendingWrap = document.createElement("div");
    pendingWrap.className = "ffs-pending-list";
    pendingAdds.forEach((item) => {
      const row = document.createElement("div");
      row.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent = `Adding \u201c${item.value}\u201d at ${formatWhen(effDue(item))}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(item.id));
      row.appendChild(span);
      row.appendChild(btn);
      pendingWrap.appendChild(row);
    });
    container.appendChild(pendingWrap);
  }

  if (config.custom && config.list === "schedules") {
    buildSleepAddForm(container);
    return;
  }

  const addForm = document.createElement("div");
  addForm.className = "ffs-add-form";
  const input = document.createElement("input");
  input.type = "text";
  input.placeholder = `Add a ${labelFor(config.list)}...`;
  const addBtn = document.createElement("button");
  addBtn.type = "button";
  addBtn.textContent = config.loosensOn === "add" ? "Add (delayed)" : "Add (instant)";
  addBtn.className = config.loosensOn === "add" ? "secondary" : "";
  addBtn.addEventListener("click", () => {
    const val = input.value.trim();
    if (!val) return;
    handleAdd(config, val);
    input.value = "";
  });
  input.addEventListener("keydown", (e) => {
    if (e.key === "Enter") addBtn.click();
  });
  addForm.appendChild(input);
  addForm.appendChild(addBtn);
  container.appendChild(addForm);
}

async function handleAdd(config, value) {
  const activeItems = currentSettings.sites[config.site][config.list] || [];
  if (activeItems.some((v) => v.toLowerCase() === value.toLowerCase())) return; // already active

  const pendingAdds = (currentSettings.pending || []).filter(
    (p) => p.site === config.site && p.list === config.list && p.action === "add"
  );
  if (pendingAdds.some((p) => String(p.value).toLowerCase() === value.toLowerCase())) return; // already pending

  if (config.loosensOn === "add") {
    const delaySeconds = currentSettings.sites[config.site].delaySeconds;
    await queuePending({ site: config.site, list: config.list, action: "add", value }, delaySeconds);
    flashStatus("Queued — this loosens restriction, so it's delayed.");
  } else {
    const arr = activeItems.slice();
    arr.push(value);
    currentSettings.sites[config.site][config.list] = arr;
    let wasPaused = false;
    if (config.pausable) {
      const before = pausedItems(config);
      const after = before.filter((v) => v.toLowerCase() !== value.toLowerCase());
      wasPaused = after.length !== before.length;
      currentSettings.sites[config.site][pausedKey(config)] = after;
    }
    await setSettings({ sites: currentSettings.sites });
    flashStatus(wasPaused ? "Restored instantly." : "Added instantly.");
  }
  await refresh();
}

// ---------- Paused categories ----------
// A paused category is not blocking anything; it is only remembered. Restoring
// it tightens restriction (instant). Deleting it changes nothing about what is
// blocked (it already isn't), so that is instant as well.

function pausedKey(config) {
  return PAUSED_LIST_FOR[config.list] || "pausedBlocklist";
}

function pausedItems(config) {
  const site = currentSettings.sites[config.site];
  const k = pausedKey(config);
  return Array.isArray(site[k]) ? site[k] : [];
}

function renderPausedChips(container, config) {
  const items = pausedItems(config);
  if (items.length === 0) return;

  const wrap = document.createElement("div");
  wrap.className = "ffs-paused";
  const hint = document.createElement("div");
  hint.className = "ffs-hint";
  hint.style.marginTop = "0";
  hint.textContent = config.loosensOn === "add"
    ? "Paused \u2014 not allowed any more. Restoring loosens restriction, so it is delayed."
    : "Paused \u2014 not blocking anything. Restore is instant.";
  wrap.appendChild(hint);

  const chips = document.createElement("div");
  chips.className = "ffs-chips";
  items.forEach((value) => {
    const chip = document.createElement("span");
    chip.className = "ffs-chip ffs-chip-paused";
    const text = document.createElement("span");
    text.className = "ffs-chip-label";
    text.textContent = value;
    chip.appendChild(text);

    const restoreBtn = document.createElement("button");
    restoreBtn.type = "button";
    restoreBtn.className = "ffs-chip-restore";
    restoreBtn.textContent = "\u21bb Restore";
    restoreBtn.title = config.loosensOn === "add"
      ? "Allow this again (delayed \u2014 this loosens restriction)"
      : "Start blocking this again (instant)";
    restoreBtn.addEventListener("click", () => handleRestore(config, value));
    chip.appendChild(restoreBtn);

    const deleteBtn = document.createElement("button");
    deleteBtn.type = "button";
    deleteBtn.className = "ffs-chip-remove";
    deleteBtn.textContent = "\u00d7";
    deleteBtn.title = "Delete permanently";
    let armedTimer = null;
    deleteBtn.addEventListener("click", () => {
      if (armedTimer === null) {
        deleteBtn.textContent = "Delete?";
        armedTimer = setTimeout(() => {
          armedTimer = null;
          deleteBtn.textContent = "\u00d7";
        }, 3000);
        return;
      }
      clearTimeout(armedTimer);
      armedTimer = null;
      handleDeletePaused(config, value);
    });
    chip.appendChild(deleteBtn);

    chips.appendChild(chip);
  });
  wrap.appendChild(chips);
  container.appendChild(wrap);
}

async function handleRestore(config, value) {
  const site = currentSettings.sites[config.site];
  if (config.loosensOn === "add") {
    // Allowlist: restoring loosens restriction, so it goes through the delay and
    // stays paused until it comes due (applyPendingItem un-pauses it).
    const queued = (currentSettings.pending || []).some(
      (p) => p.site === config.site && p.list === config.list && p.action === "add" &&
        String(p.value).toLowerCase() === value.toLowerCase()
    );
    if (!queued) {
      await queuePending({ site: config.site, list: config.list, action: "add", value }, site.delaySeconds);
    }
    flashStatus("Queued \u2014 restoring loosens restriction, so it's delayed.");
    await refresh();
    return;
  }
  site[pausedKey(config)] = pausedItems(config).filter((v) => v.toLowerCase() !== value.toLowerCase());
  const active = site[config.list] || [];
  if (!active.some((v) => v.toLowerCase() === value.toLowerCase())) active.push(value);
  site[config.list] = active;
  // A pause that was still queued for this category is moot now.
  const pending = (currentSettings.pending || []).filter(
    (p) => !(p.site === config.site && p.list === config.list && String(p.value).toLowerCase() === value.toLowerCase())
  );
  await setSettings({ sites: currentSettings.sites, pending });
  currentSettings.pending = pending;
  flashStatus("Restored instantly.");
  await refresh();
}

async function handleDeletePaused(config, value) {
  const site = currentSettings.sites[config.site];
  site[pausedKey(config)] = pausedItems(config).filter((v) => v.toLowerCase() !== value.toLowerCase());
  // A queued restore for something just deleted is moot.
  const pending = (currentSettings.pending || []).filter(
    (p) => !(p.site === config.site && p.list === config.list && String(p.value).toLowerCase() === value.toLowerCase())
  );
  await setSettings({ sites: currentSettings.sites, pending });
  currentSettings.pending = pending;
  flashStatus("Deleted.");
  await refresh();
}

async function handleRemove(config, value) {
  if (config.loosensOn === "remove") {
    const delaySeconds = currentSettings.sites[config.site].delaySeconds;
    await queuePending({ site: config.site, list: config.list, action: "remove", value }, delaySeconds);
    flashStatus(config.pausable
      ? "Queued — pausing loosens restriction, so it's delayed. It will stay in the list as paused."
      : "Queued — this loosens restriction, so it's delayed.");
  } else {
    const arr = currentSettings.sites[config.site][config.list].filter((v) => v.toLowerCase() !== value.toLowerCase());
    currentSettings.sites[config.site][config.list] = arr;
    if (config.pausable) {
      const site = currentSettings.sites[config.site];
      const k = pausedKey(config);
      if (!Array.isArray(site[k])) site[k] = [];
      if (!site[k].some((v) => v.toLowerCase() === value.toLowerCase())) site[k].push(value);
    }
    await setSettings({ sites: currentSettings.sites });
    flashStatus(config.pausable ? "Paused \u2014 kept in the list so you can restore it." : "Removed instantly.");
  }
  await refresh();
}

// ---------- Toggles (block on/off switches) ----------
// Turning a toggle ON means "start blocking this" — always tightens, so
// it's instant. Turning one OFF means "stop blocking this" — always
// loosens, so it's queued and delayed using that site's own delay,
// exactly like every other loosening change.

function renderToggle(config) {
  const input = document.getElementById(`toggle-${config.site}-${config.key}`);
  if (!input) return;
  input.checked = !!currentSettings.sites[config.site].toggles[config.key];

  const container = document.getElementById(`toggle-${config.site}-${config.key}-pending`);
  if (!container) return;
  container.innerHTML = "";
  const pendingKey = `toggle:${config.key}`;
  (currentSettings.pending || [])
    .filter((p) => p.site === config.site && p.list === pendingKey)
    .forEach((item) => {
      const div = document.createElement("div");
      div.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent = `Will turn off at ${formatWhen(effDue(item))}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(item.id));
      div.appendChild(span);
      div.appendChild(btn);
      container.appendChild(div);
    });
}

async function handleToggleChange(config, newValue) {
  const current = !!currentSettings.sites[config.site].toggles[config.key];
  if (newValue === current) return;

  const pendingKey = `toggle:${config.key}`;

  if (newValue === false) {
    // Turning a block OFF loosens restriction — delayed.
    const alreadyPending = (currentSettings.pending || []).some(
      (p) => p.site === config.site && p.list === pendingKey
    );
    if (!alreadyPending) {
      const delaySeconds = currentSettings.sites[config.site].delaySeconds || 0;
      await queuePending({ site: config.site, list: pendingKey, action: "set", value: false }, delaySeconds);
    }
    flashStatus("Turning this off loosens restriction — queued, not immediate.");
  } else {
    // Turning a block ON tightens restriction — instant. Also cancel any
    // pending "turn off" for the same toggle, since it's now moot.
    const pending = (currentSettings.pending || []).filter(
      (p) => !(p.site === config.site && p.list === pendingKey)
    );
    currentSettings.sites[config.site].toggles[config.key] = true;
    await setSettings({ sites: currentSettings.sites, pending });
    currentSettings.pending = pending;
    flashStatus("Turned on instantly.");
  }
  await refresh();
}

// ---------- Sleep (downtime) ----------
// Schedules live in sites.sleep.schedules as strings (format documented in
// sleep-core.js), so they ride the exact same delay machinery as every
// other list: adding is instant (it tightens), removing is queued and
// delayed by Sleep's own delay (it loosens). There is deliberately no
// "edit in place" — editing could silently loosen a schedule (a shorter
// window, fewer days) without the delay noticing. To change one, add the
// new schedule (instant) and remove the old one (delayed).

const SLEEP_CONFIG = LIST_CONFIGS.find((c) => c.site === "sleep" && c.list === "schedules");
const sleepDraft = { days: [0, 1, 2, 3, 4, 5, 6], start: "23:00", end: "07:00" };

function sleepEntries() {
  const sleep = currentSettings && currentSettings.sites.sleep;
  return sleep && Array.isArray(sleep.schedules) ? sleep.schedules : [];
}

// Recurring schedules first, then one-offs; otherwise insertion order.
function displayOrder(config, items) {
  if (config.list !== "schedules") return items;
  const kind = (v) => {
    const e = FFSSleep.parseEntry(v);
    return e && e.kind === "O" ? 1 : 0;
  };
  return items.slice().sort((a, b) => kind(a) - kind(b));
}

function displayLabel(config, value) {
  return config.list === "schedules" ? FFSSleep.describe(value, Date.now()) : value;
}

// An expired one-off downtime does nothing, so dropping it can never loosen
// anything — no delay needed. Any queued removal aimed at it is now moot.
async function pruneExpiredSleepEntries() {
  const sleep = currentSettings.sites.sleep;
  if (!sleep || !Array.isArray(sleep.schedules)) return;
  const kept = FFSSleep.dropExpiredOneOffs(sleep.schedules, Date.now());
  if (kept.length === sleep.schedules.length) return;
  sleep.schedules = kept;
  const keptLower = new Set(kept.map((v) => v.toLowerCase()));
  const pending = (currentSettings.pending || []).filter(
    (p) => !(p.site === "sleep" && p.list === "schedules" && !keptLower.has(String(p.value).toLowerCase()))
  );
  await setSettings({ sites: currentSettings.sites, pending });
  currentSettings.pending = pending;
}

function renderSleepStatus() {
  const el = document.getElementById("sleep-status");
  if (!el || !currentSettings) return;
  const now = Date.now();
  const st = FFSSleep.status(sleepEntries(), now);
  if (st.active) {
    el.className = "ffs-sleep-status ffs-sleep-status-active";
    el.textContent = st.indefinite
      ? "Downtime is active now. Your schedules cover the whole clock, so there is no end time."
      : `Downtime is active now — every website is blocked until ${FFSSleep.formatClock(st.until, now)} (${FFSSleep.formatDuration(st.until - now)} left).`;
  } else if (st.nextStart !== null) {
    el.className = "ffs-sleep-status";
    el.textContent = `No downtime right now. The next one starts ${FFSSleep.formatClock(st.nextStart, now)}.`;
  } else {
    el.className = "ffs-sleep-status";
    el.textContent = "No downtime scheduled. Add a schedule below, or start one now.";
  }
}

function buildSleepAddForm(container) {
  const form = document.createElement("div");
  form.className = "ffs-sleep-form";

  const daysLabel = document.createElement("div");
  daysLabel.className = "ffs-sleep-sublabel";
  daysLabel.textContent = "New schedule — days (the day each downtime starts on)";
  form.appendChild(daysLabel);

  const days = document.createElement("div");
  days.className = "ffs-sleep-days";
  FFSSleep.DISPLAY_ORDER.forEach((d) => {
    const lab = document.createElement("label");
    lab.className = "ffs-sleep-day";
    const cb = document.createElement("input");
    cb.type = "checkbox";
    cb.checked = sleepDraft.days.includes(d);
    cb.addEventListener("change", () => {
      sleepDraft.days = cb.checked
        ? Array.from(new Set(sleepDraft.days.concat([d])))
        : sleepDraft.days.filter((x) => x !== d);
    });
    const span = document.createElement("span");
    span.textContent = FFSSleep.DAY_NAMES[d];
    lab.appendChild(cb);
    lab.appendChild(span);
    days.appendChild(lab);
  });
  form.appendChild(days);

  const times = document.createElement("div");
  times.className = "ffs-sleep-times";

  function timeField(labelText, key) {
    const wrap = document.createElement("label");
    wrap.className = "ffs-sleep-time";
    const span = document.createElement("span");
    span.textContent = labelText;
    const input = document.createElement("input");
    input.type = "time";
    input.value = sleepDraft[key];
    input.addEventListener("change", () => {
      sleepDraft[key] = input.value;
      updateNote();
    });
    wrap.appendChild(span);
    wrap.appendChild(input);
    return wrap;
  }
  times.appendChild(timeField("From", "start"));
  times.appendChild(timeField("To", "end"));
  form.appendChild(times);

  const note = document.createElement("div");
  note.className = "ffs-hint";
  function updateNote() {
    const s = FFSSleep.parseHM(sleepDraft.start);
    const e = FFSSleep.parseHM(sleepDraft.end);
    note.textContent =
      s !== null && e !== null && e < s
        ? "Runs overnight, into the next morning."
        : "Runs within a single day. Choose an earlier “To” time for an overnight schedule.";
  }
  updateNote();
  form.appendChild(note);

  const addBtn = document.createElement("button");
  addBtn.type = "button";
  addBtn.textContent = "Add schedule (instant)";
  addBtn.addEventListener("click", addSleepSchedule);
  form.appendChild(addBtn);

  container.appendChild(form);
}

async function addSleepSchedule() {
  if (sleepDraft.days.length === 0) {
    flashStatus("Pick at least one day.");
    return;
  }
  if (FFSSleep.parseHM(sleepDraft.start) === null || FFSSleep.parseHM(sleepDraft.end) === null) {
    flashStatus("Choose both a start and an end time.");
    return;
  }
  const raw = FFSSleep.makeRecurring(sleepDraft.days, sleepDraft.start, sleepDraft.end);
  if (!raw) {
    flashStatus("The start and end times can't be the same.");
    return;
  }
  if (sleepEntries().length >= FFSSleep.MAX_ENTRIES) {
    flashStatus(`You can have up to ${FFSSleep.MAX_ENTRIES} schedules and downtimes at once.`);
    return;
  }
  if (sleepEntries().some((v) => v.toLowerCase() === raw.toLowerCase())) {
    flashStatus("That schedule already exists.");
    return;
  }
  await handleAdd(SLEEP_CONFIG, raw);
}

async function startOneOffDowntime() {
  const amount = parseFloat(document.getElementById("sleep-oneoff-amount").value);
  const unit = document.getElementById("sleep-oneoff-unit").value;
  const raw = isFinite(amount) ? FFSSleep.makeOneOff(Date.now(), amount * (unit === "hour" ? 3600000 : 60000)) : null;
  if (!raw) {
    flashStatus("Choose a length between 1 minute and 24 hours.");
    return;
  }
  if (sleepEntries().length >= FFSSleep.MAX_ENTRIES) {
    flashStatus(`You can have up to ${FFSSleep.MAX_ENTRIES} schedules and downtimes at once.`);
    return;
  }
  await handleAdd(SLEEP_CONFIG, raw);
}

// ---------- Tabs ----------

function setupTabs() {
  document.querySelectorAll(".ffs-tab-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      document.querySelectorAll(".ffs-tab-btn").forEach((b) => b.classList.remove("active"));
      document.querySelectorAll(".ffs-tab-panel").forEach((p) => (p.hidden = true));
      btn.classList.add("active");
      document.querySelector(`.ffs-tab-panel[data-tab="${btn.dataset.tab}"]`).hidden = false;
    });
  });
}

// ---------- Export / Import ----------
// Export writes only the stable, active settings — blocklists,
// allowlist, and each site's delay — never the API key and never the
// in-flight "pending" queue (which is time-sensitive and wouldn't mean
// the same thing on a different day/device). Import is NOT a shortcut:
// it diffs the imported file against your current settings and applies
// each individual difference through the exact same instant/delayed
// logic as a manual add/remove, so it can't be used to bypass the delay
// mechanism — it just does the same thing manual edits would do, in bulk.

function buildExportPayload() {
  return {
    formatVersion: 2,
    exportedAt: new Date().toISOString(),
    sites: {
      youtube: {
        blocklist: currentSettings.sites.youtube.blocklist,
        pausedBlocklist: currentSettings.sites.youtube.pausedBlocklist || [],
        delaySeconds: currentSettings.sites.youtube.delaySeconds,
        toggles: currentSettings.sites.youtube.toggles
      },
      reddit: {
        blocklist: currentSettings.sites.reddit.blocklist,
        pausedBlocklist: currentSettings.sites.reddit.pausedBlocklist || [],
        delaySeconds: currentSettings.sites.reddit.delaySeconds,
        toggles: currentSettings.sites.reddit.toggles
      },
      web: {
        blocklist: currentSettings.sites.web.blocklist,
        pausedBlocklist: currentSettings.sites.web.pausedBlocklist || [],
        allowlist: currentSettings.sites.web.allowlist,
        pausedAllowlist: currentSettings.sites.web.pausedAllowlist || [],
        hostBlocklist: currentSettings.sites.web.hostBlocklist,
        pausedHostBlocklist: currentSettings.sites.web.pausedHostBlocklist || [],
        delaySeconds: currentSettings.sites.web.delaySeconds,
        toggles: currentSettings.sites.web.toggles
      },
      instagram: {
        delaySeconds: currentSettings.sites.instagram.delaySeconds,
        toggles: currentSettings.sites.instagram.toggles
      },
      snapchat: {
        delaySeconds: currentSettings.sites.snapchat.delaySeconds,
        toggles: currentSettings.sites.snapchat.toggles
      },
      // Only recurring schedules are exported: a one-off downtime is tied to
      // a specific moment and would mean nothing on another day or device.
      sleep: {
        delaySeconds: currentSettings.sites.sleep.delaySeconds,
        webBlocklist: currentSettings.sites.sleep.webBlocklist || [],
        webAllowlist: currentSettings.sites.sleep.webAllowlist || [],
        toggles: currentSettings.sites.sleep.toggles,
        schedules: sleepEntries().filter((v) => {
          const e = FFSSleep.parseEntry(v);
          return e && e.kind === "R";
        })
      }
    }
  };
}

function exportSettingsToFile() {
  const payload = buildExportPayload();
  const text = JSON.stringify(payload, null, 2);
  const blob = new Blob([text], { type: "text/plain" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `focus-filter-suite-settings-${new Date().toISOString().slice(0, 10)}.txt`;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 5000);
  setImportExportStatus("Exported. Your API key was not included in the file.");
}

function setImportExportStatus(text) {
  const el = document.getElementById("import-export-status");
  el.textContent = text;
}

function normalizeImportedList(list) {
  if (!Array.isArray(list)) return [];
  const seen = new Set();
  const out = [];
  list.forEach((v) => {
    const s = String(v).trim();
    const lower = s.toLowerCase();
    if (s && !seen.has(lower)) {
      seen.add(lower);
      out.push(s);
    }
  });
  return out;
}

function parseImportPayload(text) {
  let data;
  try {
    data = JSON.parse(text);
  } catch (e) {
    throw new Error("That doesn't look like a valid export file (couldn't parse it as JSON).");
  }
  if (!data || typeof data !== "object" || !data.sites || typeof data.sites !== "object") {
    throw new Error("That doesn't look like a valid export file (missing the expected \"sites\" structure).");
  }
  return data;
}

// Applies the diff between current settings and an imported payload,
// building one batch of storage writes (rather than one per changed
// item) and running through refresh() once at the end.
async function applyImportedSettings(imported) {
  const workingSites = JSON.parse(JSON.stringify(currentSettings.sites));
  const workingPending = (currentSettings.pending || []).slice();
  const summary = { instant: 0, queued: 0, unchanged: 0 };

  function alreadyPending(site, list, action, value) {
    return workingPending.some(
      (p) =>
        p.site === site &&
        p.list === list &&
        p.action === action &&
        String(p.value).toLowerCase() === String(value).toLowerCase()
    );
  }

  LIST_CONFIGS.forEach((config) => {
    const importedSite = imported.sites[config.site];
    if (!importedSite || !Array.isArray(importedSite[config.list])) return;

    let importedItems = normalizeImportedList(importedSite[config.list]);
    let currentItems = workingSites[config.site][config.list] || [];
    if (config.list === "schedules") {
      // Only well-formed recurring schedules can be imported, and one-off
      // downtimes already running are left alone (they aren't in an export,
      // so without this an import would try to cancel them).
      const isRecurring = (v) => {
        const e = FFSSleep.parseEntry(v);
        return !!e && e.kind === "R";
      };
      importedItems = importedItems.filter(isRecurring);
      currentItems = currentItems.filter(isRecurring);
    }
    const importedLower = importedItems.map((v) => v.toLowerCase());
    const currentLower = currentItems.map((v) => v.toLowerCase());
    const siteDelay = workingSites[config.site].delaySeconds || 0;

    // Additions: present in the import, missing from current.
    importedItems.forEach((value) => {
      if (currentLower.includes(value.toLowerCase())) return; // already active
      if (config.loosensOn === "add") {
        if (!alreadyPending(config.site, config.list, "add", value)) {
          workingPending.push({
            id: genId(),
            site: config.site,
            list: config.list,
            action: "add",
            value,
            applyAt: Date.now() + siteDelay * 1000
          });
          summary.queued++;
        }
      } else {
        if (config.list === "schedules" && workingSites.sleep.schedules.length >= FFSSleep.MAX_ENTRIES) return;
        workingSites[config.site][config.list].push(value);
        const pk = PAUSED_LIST_FOR[config.list];
        if (config.pausable && pk && Array.isArray(workingSites[config.site][pk])) {
          workingSites[config.site][pk] = workingSites[config.site][pk].filter(
            (v) => v.toLowerCase() !== value.toLowerCase()
          );
        }
        summary.instant++;
      }
    });

    // Removals: present in current, missing from the import.
    currentItems.forEach((value) => {
      if (importedLower.includes(value.toLowerCase())) return; // still present
      if (config.loosensOn === "remove") {
        if (!alreadyPending(config.site, config.list, "remove", value)) {
          workingPending.push({
            id: genId(),
            site: config.site,
            list: config.list,
            action: "remove",
            value,
            applyAt: Date.now() + siteDelay * 1000
          });
          summary.queued++;
        }
      } else {
        workingSites[config.site][config.list] = workingSites[config.site][config.list].filter(
          (v) => v.toLowerCase() !== value.toLowerCase()
        );
        const pk2 = PAUSED_LIST_FOR[config.list];
        if (config.pausable && pk2) {
          const w = workingSites[config.site];
          if (!Array.isArray(w[pk2])) w[pk2] = [];
          if (!w[pk2].some((v) => v.toLowerCase() === value.toLowerCase())) w[pk2].push(value);
        }
        summary.instant++;
      }
    });
  });

  // Per-site delay changes.
  SITES.forEach((site) => {
    const importedSite = imported.sites[site];
    if (!importedSite || typeof importedSite.delaySeconds !== "number") return;
    const newVal = importedSite.delaySeconds;
    const oldVal = workingSites[site].delaySeconds;
    if (!isFinite(newVal) || newVal < 0 || newVal === oldVal) {
      summary.unchanged++;
      return;
    }
    if (newVal < oldVal) {
      if (!alreadyPending(site, "delay", "set", newVal)) {
        workingPending.push({
          id: genId(),
          site,
          list: "delay",
          action: "set",
          value: newVal,
          applyAt: Date.now() + reductionWaitSeconds(oldVal, site) * 1000
        });
        summary.queued++;
      }
    } else {
      workingSites[site].delaySeconds = newVal;
      summary.instant++;
    }
  });

  // Toggle changes. Turning a toggle ON tightens (instant); turning one
  // OFF loosens (delayed, using that site's current delay).
  TOGGLE_CONFIGS.forEach((config) => {
    const importedSite = imported.sites[config.site];
    if (!importedSite || !importedSite.toggles || typeof importedSite.toggles[config.key] !== "boolean") return;
    const newVal = importedSite.toggles[config.key];
    const oldVal = !!workingSites[config.site].toggles[config.key];
    if (newVal === oldVal) {
      summary.unchanged++;
      return;
    }
    const pendingKey = `toggle:${config.key}`;
    if (newVal === false) {
      if (!alreadyPending(config.site, pendingKey, "set", false)) {
        const siteDelay = workingSites[config.site].delaySeconds || 0;
        workingPending.push({
          id: genId(),
          site: config.site,
          list: pendingKey,
          action: "set",
          value: false,
          applyAt: Date.now() + siteDelay * 1000
        });
        summary.queued++;
      }
    } else {
      workingSites[config.site].toggles[config.key] = true;
      summary.instant++;
    }
  });

  // Imported delays pause during quiet hours like any other.
  workingPending.forEach((p) => {
    if (typeof p.startAt !== "number") {
      p.startAt = Date.now();
      p.durationMs = Math.max(0, p.applyAt - p.startAt);
    }
  });

  // Quiet hours: loosening changes can't be started right now, so drop any
  // that this import just queued (tightening changes above still apply).
  const lockedQ = quietLockedNow();
  if (lockedQ) {
    const before = new Set((currentSettings.pending || []).map((p) => p.id));
    const kept = workingPending.filter((p) => before.has(p.id) || FFSQuiet.exemptsItem(currentSettings.quietHours, p));
    summary.blocked = workingPending.length - kept.length;
    summary.queued = 0;
    workingPending.length = 0;
    kept.forEach((p) => workingPending.push(p));
  }

  await setSettings({ sites: workingSites, pending: workingPending });
  await refresh();
  return summary;
}

async function importSettingsFromFile(file) {
  let text;
  try {
    text = await file.text();
  } catch (e) {
    setImportExportStatus("Couldn't read that file.");
    return;
  }

  let imported;
  try {
    imported = parseImportPayload(text);
  } catch (e) {
    setImportExportStatus(e.message);
    return;
  }

  const proceed = window.confirm(
    "This will update your lists to match the imported file. Changes that tighten restriction apply instantly; changes that loosen restriction are still queued and delayed, exactly like manual edits. Continue?"
  );
  if (!proceed) {
    setImportExportStatus("Import cancelled.");
    return;
  }

  const summary = await applyImportedSettings(imported);
  const parts = [];
  if (summary.instant) parts.push(`${summary.instant} applied instantly`);
  if (summary.queued) parts.push(`${summary.queued} queued (delayed)`);
  if (summary.blocked) parts.push(`${summary.blocked} loosening change(s) not started (quiet hours)`);
  if (!summary.instant && !summary.queued && !summary.blocked) parts.push("nothing to change");
  setImportExportStatus(`Import complete: ${parts.join(", ")}.`);
}

// ---------- Init ----------

document.getElementById("saveApiKey").addEventListener("click", saveApiKey);
document.getElementById("reduce-save-percent").addEventListener("click", saveReductionPercent);
document.getElementById("reduce-save-delay").addEventListener("click", saveReductionDelay);
document.getElementById("quiet-enabled").addEventListener("change", onQuietEnabledChange);
document.getElementById("quiet-block-start").addEventListener("change", () => onQuietOptionChange("blockStart", "quiet-block-start"));
document.getElementById("quiet-pause-delays").addEventListener("change", () => onQuietOptionChange("pauseDelays", "quiet-pause-delays"));
const rulesTestRun = document.getElementById("rules-test-run");
if (rulesTestRun) rulesTestRun.addEventListener("click", runRulesTest);
document.getElementById("rules-save").addEventListener("click", saveRules);
document.getElementById("rules-revert").addEventListener("click", () => { rulesDirty = false; refresh(); });
document.getElementById("rules-text").addEventListener("input", () => { rulesDirty = true; validateRulesText(); });
const rulesTestUrl = document.getElementById("rules-test-url");
if (rulesTestUrl) rulesTestUrl.addEventListener("keydown", (e) => { if (e.key === "Enter") runRulesTest(); });
document.getElementById("quiet-exempt-sleep").addEventListener("change", onExemptSleepChange);
document.getElementById("quiet-save-window").addEventListener("click", saveQuietWindow);
document.getElementById("quiet-save-delay").addEventListener("click", saveQuietDelay);
SITES.forEach((site) => {
  const bp = document.getElementById(`${site}-reduce-save-percent`);
  if (bp) bp.addEventListener("click", () => saveSiteReduction(site, "percent"));
  const bd = document.getElementById(`${site}-reduce-save-delay`);
  if (bd) bd.addEventListener("click", () => saveSiteReduction(site, "delay"));
  const btn = document.getElementById(`${site}-save-delay`);
  if (btn) btn.addEventListener("click", () => saveSiteDelay(site));
});
TOGGLE_CONFIGS.forEach((config) => {
  const input = document.getElementById(`toggle-${config.site}-${config.key}`);
  if (input) {
    input.addEventListener("change", (e) => handleToggleChange(config, e.target.checked));
  }
});
const oneOffBtn = document.getElementById("sleep-oneoff-start");
if (oneOffBtn) oneOffBtn.addEventListener("click", startOneOffDowntime);
// Keep the "active until / next starts" line current while the page is open
// (cheap: recomputes one status line, doesn't rebuild any editor).
setInterval(renderSleepStatus, 15000);
document.getElementById("exportSettings").addEventListener("click", exportSettingsToFile);
document.getElementById("importSettingsBtn").addEventListener("click", () => {
  document.getElementById("importFile").click();
});
document.getElementById("importFile").addEventListener("change", (e) => {
  const file = e.target.files && e.target.files[0];
  if (file) importSettingsFromFile(file);
  e.target.value = ""; // allow re-selecting the same file later
});
// Version footer, read live from the manifest so it can never drift out
// of sync with the actual installed version.
try {
  document.getElementById("ffs-version").textContent =
    "Focus Filter Suite v" + chrome.runtime.getManifest().version;
} catch (err) { /* cosmetic only — never let this break the page */ }

// Theme switch (Auto / Light / Dark); theme.js applies and remembers it.
function syncThemeButtons() {
  const pref = document.documentElement.getAttribute("data-theme-pref") || "auto";
  document.querySelectorAll("[data-theme-choice]").forEach((b) => {
    b.setAttribute("aria-pressed", b.dataset.themeChoice === pref ? "true" : "false");
  });
}
document.querySelectorAll("[data-theme-choice]").forEach((b) => {
  b.addEventListener("click", () => {
    if (window.ffsSetTheme) window.ffsSetTheme(b.dataset.themeChoice);
    // also kept with the other appearance settings, so it syncs to your other devices (Settings > Sync)
    if (window.ffsSetPref) window.ffsSetPref("theme", b.dataset.themeChoice === "auto" ? "system" : b.dataset.themeChoice);
    syncThemeButtons();
  });
});
syncThemeButtons();

setupTabs();
refresh();
