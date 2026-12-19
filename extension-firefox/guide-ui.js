// guide-ui.js — the guided setup (SUITE-SPEC §10): Name this device, Protection checks, Sync (optional), First rule,
// Partner (optional). The same five steps on the Mac and the Pixel.
const GUIDE_KEY = "ffs_guide_done";
const GUIDE_CHOICES = [
  { id: "social", label: "Social media sites", lines: ["block reddit.com, x.com, instagram.com, facebook.com, tiktok.com, snapchat.com"], dry: true },
  { id: "shortvideo", label: "Short-form video (YouTube Shorts, Instagram Reels)", lines: ["hide shorts", "hide reels"] },
  { id: "feeds", label: "Endless feeds: stop me after a lot of scrolling", lines: ["scroll reddit.com, x.com, instagram.com, facebook.com 40 screens"] },
  { id: "youtube", label: "Too much YouTube: cap it at 45 minutes a day", lines: ["limit youtube.com 45m"] },
  { id: "gaming", label: "Streaming and game sites", lines: ["block twitch.tv, store.steampowered.com"], dry: true },
  { id: "night", label: "Wind down at night (23:00 to 07:00)", lines: ["block reddit.com, x.com, instagram.com, youtube.com, tiktok.com when 23:00-07:00"], dry: true }
];
const GUIDE_DELAYS = [
  { v: "0", label: "No wait", sec: 0 },
  { v: "600", label: "10 minutes", sec: 600 },
  { v: "3600", label: "1 hour (recommended)", sec: 3600 },
  { v: "86400", label: "1 day", sec: 86400 }
];
let guideStep = 0;
const guideState = { picked: {}, dry: true, delay: "3600", name: null };
// SUITE-SPEC §10: the same five steps on all three tools.
const GUIDE_STEPS = ["Name this device", "Protection checks", "Sync (optional)", "First rule", "Partner (optional)"];

function guideLines() {
  const out = [];
  GUIDE_CHOICES.forEach((c) => {
    if (!guideState.picked[c.id]) return;
    c.lines.forEach((l) => out.push(guideState.dry && c.dry && /^block /.test(l) ? l + " dry" : l));
  });
  return out;
}

function guideEl(tag, text, cls) { const e = document.createElement(tag); if (text) e.textContent = text; if (cls) e.className = cls; return e; }
function guideBtn(text, fn, secondary) { const b = guideEl("button", text, secondary ? "secondary" : ""); b.type = "button"; b.addEventListener("click", fn); return b; }

// Step 2: what this browser's protection looks like now (the same problems Today and the device file show)
async function guideChecks(box) {
  const list = guideEl("ul"); list.setAttribute("aria-live", "polite"); box.appendChild(list);
  const line = (ok, text) => { const li = guideEl("li", (ok ? "\u2713 " : "! ") + text); if (!ok) li.style.color = "var(--orange, #9a5200)"; list.appendChild(li); };
  const W = (window.FFS_BROWSER && FFS_BROWSER.words) || {};
  try {
    const priv = await new Promise((res) => { try { const p = chrome.extension.isAllowedIncognitoAccess(res); if (p && p.then) p.then(res, () => res(true)); } catch (e) { res(true); } });
    line(priv !== false, priv !== false ? "Runs in " + (W.private || "private windows") + "." : "Not allowed in " + (W.private || "private windows") + ". " + (W.privateSteps || ""));
  } catch (e) { /* skip */ }
  try {
    if (chrome.permissions && chrome.permissions.contains) {
      const all = await chrome.permissions.contains({ origins: ["<all_urls>"] });
      line(all !== false, all !== false ? "Can see every website." : "Can't see websites: allow \u201cAccess your data for all websites\u201d in the extension's permissions.");
    }
  } catch (e) { /* skip */ }
  try {
    const pr = (await chrome.storage.local.get("ffs_protection_v1")).ffs_protection_v1;
    ((pr && pr.problems) || []).filter((p) => !/private|can't see websites/.test(p)).forEach((p) => line(false, p.charAt(0).toUpperCase() + p.slice(1) + "."));
  } catch (e) { /* skip */ }
}

function renderGuide() {
  const box = document.getElementById("ffs-guide");
  if (!box) return;
  box.textContent = "";
  box.setAttribute("role", "region");
  box.setAttribute("aria-label", "Setup guide");
  const h = guideEl("h3", "Setup " + (guideStep + 1) + " of " + GUIDE_STEPS.length + ": " + GUIDE_STEPS[guideStep]);
  h.tabIndex = -1; box.appendChild(h);
  const nav = guideEl("div"); nav.style.cssText = "display:flex;gap:6px;flex-wrap:wrap;margin-top:10px";
  const go = (n) => () => { guideStep = n; renderGuide(); };
  const back = guideBtn("Back", go(guideStep - 1), true); back.hidden = guideStep === 0;
  const next = guideBtn("Next", go(guideStep + 1));
  if (guideStep === 0) {
    box.appendChild(guideEl("p", "The name your other devices see for this browser, on Today and in the gist.", "hint"));
    const lab = guideEl("label", "Device name"); lab.htmlFor = "guide-name"; box.appendChild(lab);
    const inp = document.createElement("input"); inp.type = "text"; inp.id = "guide-name"; inp.maxLength = 40;
    inp.placeholder = ((window.FFS_BROWSER && FFS_BROWSER.words.name) || "Browser") + " on this computer";
    chrome.storage.local.get("ffs_device_name", (o) => { inp.value = guideState.name !== null ? guideState.name : (o && o.ffs_device_name) || ""; });
    inp.addEventListener("input", () => { guideState.name = inp.value; });
    box.appendChild(inp);
    next.addEventListener("click", () => { const v = (guideState.name || "").trim().slice(0, 40); if (v) chrome.storage.local.set({ ffs_device_name: v }); }, { capture: true });
    nav.appendChild(next);
  } else if (guideStep === 1) {
    box.appendChild(guideEl("p", "What could let a page past your rules in this browser. Fix what is marked, then check again.", "hint"));
    guideChecks(box);
    nav.appendChild(back); nav.appendChild(guideBtn("Check again", () => renderGuide(), true)); nav.appendChild(next);
  } else if (guideStep === 2) {
    box.appendChild(guideEl("p", "Sync keeps your rules, delays and locks the same on your Mac, Pixel and browsers, through a private GitHub gist you own. You can set it up later under Settings > Sync.", "hint"));
    nav.appendChild(back); nav.appendChild(guideBtn("Open Sync settings", () => { if (window.ffsGoto) ffsGoto("settings/sync"); }, true)); nav.appendChild(next);
  } else if (guideStep === 3) {
    box.appendChild(guideEl("p", "What pulls you away? Tick anything that fits. It all becomes plain lines you can read and edit.", "hint"));
    const fs = guideEl("fieldset"); fs.appendChild(guideEl("legend", "Your first rules"));
    GUIDE_CHOICES.forEach((c) => {
      const l = guideEl("label", "", "ffs-toggle-label"); l.style.display = "block";
      const cb = document.createElement("input"); cb.type = "checkbox"; cb.checked = !!guideState.picked[c.id];
      cb.addEventListener("change", () => { guideState.picked[c.id] = cb.checked; });
      l.appendChild(cb); l.appendChild(guideEl("span", " " + c.label));
      fs.appendChild(l);
    });
    box.appendChild(fs);
    const lab = guideEl("label", "How long should loosening a rule wait? Making a rule stricter is always instant."); lab.htmlFor = "guide-delay"; box.appendChild(lab);
    const sel = document.createElement("select"); sel.id = "guide-delay";
    GUIDE_DELAYS.forEach((d) => { const o = document.createElement("option"); o.value = d.v; o.textContent = d.label; if (d.v === guideState.delay) o.selected = true; sel.appendChild(o); });
    sel.addEventListener("change", () => { guideState.delay = sel.value; });
    box.appendChild(sel);
    const l = guideEl("label", "", "ffs-toggle-label"); l.style.display = "block"; l.style.marginTop = "10px";
    const cb = document.createElement("input"); cb.type = "checkbox"; cb.id = "guide-dry"; cb.checked = guideState.dry;
    cb.addEventListener("change", () => { guideState.dry = cb.checked; });
    l.appendChild(cb); l.appendChild(guideEl("span", " Practice first: blocking rules start as a dry run (they only count what they would block, then offer \u201cMake it real\u201d under Rules > Changes)."));
    box.appendChild(l);
    nav.appendChild(back); nav.appendChild(next);
  } else {
    box.appendChild(guideEl("p", "A partner is a friend who holds a code. With one set, loosening a rule also needs that code, typed on any of your devices. Set it up under Protection > Partner, now or later.", "hint"));
    const lines = guideLines();
    box.appendChild(guideEl("p", lines.length ? "Finishing adds these lines to your rules:" : "You didn't pick a first rule, so none will be added.", "hint"));
    if (lines.length) { const pre = guideEl("pre", lines.join("\n")); pre.style.whiteSpace = "pre-wrap"; box.appendChild(pre); }
    const finish = async () => {
      const sec = Number(guideState.delay) || 0;
      const cur = Number((currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0);
      if (sec > cur) { document.getElementById("rules-delay").value = String(sec); document.getElementById("rules-save-delay").click(); await new Promise((r) => setTimeout(r, 200)); }
      if (lines.length) { ffsAppendToEditor(lines); document.getElementById("rules-save").click(); }
      closeGuide();
    };
    nav.appendChild(back);
    nav.appendChild(guideBtn("Set up a partner", async () => { await finish(); if (window.ffsGoto) ffsGoto("accountability/partner"); }, true));
    nav.appendChild(guideBtn(lines.length ? "Add the rules and finish" : "Finish", finish));
  }
  nav.appendChild(guideBtn("Skip the guide", () => closeGuide(), true));
  box.appendChild(nav);
  box.hidden = false;
  try { h.focus({ preventScroll: true }); } catch (e) { /* ignore */ }
}

async function closeGuide() {
  const box = document.getElementById("ffs-guide");
  if (box) { box.hidden = true; box.textContent = ""; }
  try { await chrome.storage.local.set({ [GUIDE_KEY]: Date.now() }); } catch (e) { /* ignore */ }
}

(async function initGuide() {
  const open = document.getElementById("guide-open");
  if (!open) return;
  open.addEventListener("click", () => { guideStep = 0; renderGuide(); document.getElementById("ffs-guide").scrollIntoView({ block: "nearest" }); });
  for (let i = 0; i < 40 && !currentSettings; i++) await new Promise((r) => setTimeout(r, 100));
  try {
    const done = (await chrome.storage.local.get(GUIDE_KEY))[GUIDE_KEY];
    const lines = (currentSettings && currentSettings.sites && currentSettings.sites.rules && currentSettings.sites.rules.lines) || [];
    // the first-run card on Home (extras-ui.js) offers this now; it no longer opens by itself
  } catch (e) { /* ignore */ }
})();
