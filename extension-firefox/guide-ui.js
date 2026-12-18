// guide-ui.js — first-run setup guide: pick what pulls you away, how firm to be, review, add the rules.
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
const guideState = { picked: {}, dry: true, delay: "3600" };

function guideLines() {
  const out = [];
  GUIDE_CHOICES.forEach((c) => {
    if (!guideState.picked[c.id]) return;
    c.lines.forEach((l) => out.push(guideState.dry && c.dry && /^block /.test(l) ? l + " dry" : l));
  });
  return out;
}

function guideEl(tag, text, cls) { const e = document.createElement(tag); if (text) e.textContent = text; if (cls) e.className = cls; return e; }

function renderGuide() {
  const box = document.getElementById("ffs-guide");
  if (!box) return;
  box.innerHTML = "";
  box.appendChild(guideEl("h3", "Setup guide: step " + (guideStep + 1) + " of 3"));
  const nav = guideEl("div"); nav.style.cssText = "display:flex;gap:6px;flex-wrap:wrap;margin-top:10px";
  const back = guideEl("button", "Back", "secondary"); back.type = "button"; back.hidden = guideStep === 0;
  back.addEventListener("click", () => { guideStep--; renderGuide(); });
  const skip = guideEl("button", "Skip the guide", "secondary"); skip.type = "button";
  skip.addEventListener("click", () => closeGuide());
  if (guideStep === 0) {
    box.appendChild(guideEl("p", "What pulls you away? Tick anything that fits. You can change everything later: it all becomes plain lines you can read and edit.", "hint"));
    GUIDE_CHOICES.forEach((c) => {
      const l = guideEl("label", "", "ffs-toggle-label"); l.style.display = "block";
      const cb = document.createElement("input"); cb.type = "checkbox"; cb.checked = !!guideState.picked[c.id];
      cb.addEventListener("change", () => { guideState.picked[c.id] = cb.checked; });
      l.appendChild(cb); l.appendChild(guideEl("span", " " + c.label));
      box.appendChild(l);
    });
    const next = guideEl("button", "Next"); next.type = "button";
    next.addEventListener("click", () => { guideStep = 1; renderGuide(); });
    nav.appendChild(next);
  } else if (guideStep === 1) {
    box.appendChild(guideEl("p", "How firm should it be? Making a rule stricter is always instant. Loosening one (removing a block, raising a limit) waits, so a weak moment can't undo your plan.", "hint"));
    const lab = guideEl("label", "How long should loosening a rule wait?"); lab.htmlFor = "guide-delay"; box.appendChild(lab);
    const sel = document.createElement("select"); sel.id = "guide-delay";
    GUIDE_DELAYS.forEach((d) => { const o = document.createElement("option"); o.value = d.v; o.textContent = d.label; if (d.v === guideState.delay) o.selected = true; sel.appendChild(o); });
    sel.addEventListener("change", () => { guideState.delay = sel.value; });
    box.appendChild(sel);
    const l = guideEl("label", "", "ffs-toggle-label"); l.style.display = "block"; l.style.marginTop = "10px";
    const cb = document.createElement("input"); cb.type = "checkbox"; cb.id = "guide-dry"; cb.checked = guideState.dry;
    cb.addEventListener("change", () => { guideState.dry = cb.checked; });
    l.appendChild(cb); l.appendChild(guideEl("span", " Practice first: blocking rules start as a dry run for a week (they only count what they would block, then offer a one-tap “Make it real” under Rules > Changes)."));
    box.appendChild(l);
    const next = guideEl("button", "Next"); next.type = "button";
    next.addEventListener("click", () => { guideStep = 2; renderGuide(); });
    nav.appendChild(back); nav.appendChild(next);
  } else {
    const lines = guideLines();
    box.appendChild(guideEl("p", lines.length ? "These lines will go into your rules:" : "You didn't pick anything, so no rules will be added. You can write your own in the editor below.", "hint"));
    if (lines.length) { const pre = guideEl("pre", lines.join("\n")); pre.style.whiteSpace = "pre-wrap"; box.appendChild(pre); }
    const more = guideEl("p", "Two optional extras, a partner lock under Protection (loosening also needs a code only a friend knows) and, under Settings, an Anthropic key if you want the AI to judge pages with check rules.", "hint");
    box.appendChild(more);
    const add = guideEl("button", lines.length ? "Add these rules and save" : "Finish"); add.type = "button";
    add.addEventListener("click", async () => {
      const sec = Number(guideState.delay) || 0;
      const cur = Number((currentSettings.sites.rules && currentSettings.sites.rules.delaySeconds) || 0);
      if (sec > cur) { document.getElementById("rules-delay").value = String(sec); document.getElementById("rules-save-delay").click(); await new Promise((r) => setTimeout(r, 200)); }
      if (lines.length) { ffsAppendToEditor(lines); document.getElementById("rules-save").click(); }
      closeGuide();
    });
    nav.appendChild(back); nav.appendChild(add);
  }
  nav.appendChild(skip);
  box.appendChild(nav);
  box.hidden = false;
}

async function closeGuide() {
  const box = document.getElementById("ffs-guide");
  if (box) { box.hidden = true; box.innerHTML = ""; }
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
