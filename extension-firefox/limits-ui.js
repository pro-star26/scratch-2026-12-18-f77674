// limits-ui.js — the "Time limits" editor on the Limits tab. Loaded BEFORE
// options.js (which calls renderLimits from refresh) and uses its globals (currentSettings, setSettings, queuePending,
// cancelPending, refresh, flashStatus, formatWhen, effDue) plus FFSLimits.
//
// Rules (same commitment device as everything else):
//   add a limit / lower one / restore a paused one / delete a paused one -> instant
//   raise a limit / pause one (stop limiting) -> queued for the Limits delay (sites.limits)

async function readLimitUsage() {
  try {
    const o = await chrome.storage.local.get(["ffs_usage_v1", "ffs_usage_others_v1"]);
    const m = FFSLimits.usageMap(o.ffs_usage_v1, Date.now(), o.ffs_usage_others_v1);
    return m;
  } catch (e) {
    return {};
  }
}

function limitsWeb() {
  const web = currentSettings.sites.web;
  FFSLimits.ensureShape(web);
  return web;
}

function limitsDelay() {
  const l = currentSettings.sites.limits;
  return l && typeof l.delaySeconds === "number" ? l.delaySeconds : 0;
}

// (Pending items queued by 2.26 carry site "web"; match on the list name only.)
function limitPending(key) {
  return (currentSettings.pending || []).filter(
    (p) => p.list === "timeLimit" && p.value && FFSLimits.keyOf(p.value) === key.toLowerCase()
  );
}

async function dropLimitPending(key, actions) {
  const keep = (currentSettings.pending || []).filter(
    (p) => !(p.list === "timeLimit" && p.value &&
      FFSLimits.keyOf(p.value) === key.toLowerCase() && (!actions || actions.indexOf(p.action) !== -1))
  );
  currentSettings.pending = keep;
  return keep;
}

async function handleLimitAdd(domainRaw, minutesRaw) {
  const target = FFSLimits.normalizeTarget(domainRaw);
  const minutes = FFSLimits.normalizeMinutes(minutesRaw);
  if (!target) { flashStatus("That doesn’t look like a website (try reddit.com or instagram.com/reels).", 4000, true); return; }
  if (minutes === null) { flashStatus("Enter the minutes per day (1 or more).", 4000, true); return; }
  const web = limitsWeb();
  const key = FFSLimits.keyOf(target);
  if (FFSLimits.find(web.timeLimits, key) || FFSLimits.find(web.pausedTimeLimits, key)) {
    flashStatus(FFSLimits.labelOf(target) + " already has a limit — change or restore it in the list below.", 5000, true);
    return;
  }
  const entry = { domain: target.domain, minutes };
  if (target.path) entry.path = target.path;
  web.timeLimits.push(entry);
  await setSettings({ sites: currentSettings.sites });
  flashStatus("Limit added instantly.");
  await refresh();
}

async function handleLimitSave(key, minutesRaw) {
  const minutes = FFSLimits.normalizeMinutes(minutesRaw);
  const web = limitsWeb();
  const cur = FFSLimits.find(web.timeLimits, key);
  if (!cur) return;
  if (minutes === null) { flashStatus("Enter the minutes per day (1 or more).", 4000, true); await refresh(); return; }
  if (minutes === cur.minutes) { await refresh(); return; }
  if (minutes < cur.minutes) {
    // Tightening: instant. Any queued raise for this site is moot now.
    cur.minutes = minutes;
    const pending = await dropLimitPending(key, ["set"]);
    await setSettings({ sites: currentSettings.sites, pending });
    flashStatus("Limit lowered instantly.");
  } else {
    // Loosening: wait out the Limits delay. Replace any earlier queued raise.
    const pending = await dropLimitPending(key, ["set"]);
    await setSettings({ pending });
    const ok = await queuePending(
      { site: "limits", list: "timeLimit", action: "set", value: { domain: cur.domain, path: cur.path || "", minutes } },
      limitsDelay()
    );
    if (ok) flashStatus("Queued — raising a limit loosens restriction, so it’s delayed.");
  }
  await refresh();
}

async function handleLimitPause(key) {
  const web = limitsWeb();
  const cur = FFSLimits.find(web.timeLimits, key);
  if (!cur) return;
  if (limitPending(key).some((p) => p.action === "pause")) return;
  const ok = await queuePending({ site: "limits", list: "timeLimit", action: "pause", value: { domain: cur.domain, path: cur.path || "" } }, limitsDelay());
  if (ok) flashStatus("Queued — pausing a limit loosens restriction, so it’s delayed. It stays in the list as paused.");
  await refresh();
}

async function handleLimitRestore(key) {
  const web = limitsWeb();
  const entry = FFSLimits.find(web.pausedTimeLimits, key);
  if (!entry) return;
  web.pausedTimeLimits = web.pausedTimeLimits.filter((l) => l !== entry);
  if (!FFSLimits.find(web.timeLimits, key)) web.timeLimits.push(entry);
  const pending = await dropLimitPending(key);
  await setSettings({ sites: currentSettings.sites, pending });
  flashStatus("Limit restored instantly.");
  await refresh();
}

async function handleLimitDelete(key) {
  const web = limitsWeb();
  web.pausedTimeLimits = web.pausedTimeLimits.filter((l) => FFSLimits.keyOf(l) !== key.toLowerCase());
  const pending = await dropLimitPending(key);
  await setSettings({ sites: currentSettings.sites, pending });
  flashStatus("Deleted.");
  await refresh();
}

function limitButton(text, title, onClick, cls) {
  const b = document.createElement("button");
  b.type = "button";
  b.textContent = text;
  if (title) b.title = title;
  if (cls) b.className = cls;
  b.addEventListener("click", onClick);
  return b;
}

async function renderLimits() {
  const container = document.getElementById("editor-limits");
  if (!container) return;
  const web = limitsWeb();
  const usage = await readLimitUsage();

  const heading = container.querySelector("h3");
  container.innerHTML = "";
  if (heading) container.appendChild(heading);

  const intro = document.createElement("div");
  intro.className = "hint";
  intro.textContent =
    "Cap how long you can spend each day on a whole site (reddit.com for 30 minutes) or on one part of it (instagram.com/reels for 30 minutes). " +
    "Reels, Shorts, Explore, Stories and Spotlight are recognised; for anything else type the address, e.g. bbc.co.uk/news. Time spent in a section also counts toward a limit on the whole site, so you can set both. " +
    "Time only counts while the tab is open in front of you and you’re actually using it. The allowance resets at midnight; time used is kept on this device. " +
    "Adding a limit or lowering one is instant; raising one or pausing one waits out the Limits delay above. " +
    "Reels shown inside the Instagram home feed aren’t a separate page, so they count as the feed (a whole-site limit), not as Reels.";
  container.appendChild(intro);

  const list = document.createElement("div");
  list.className = "ffs-limit-list";
  web.timeLimits.forEach((l) => {
    const row = document.createElement("div");
    row.className = "ffs-limit-row";
    row.style.cssText = "display:flex;flex-wrap:wrap;align-items:center;gap:6px;margin-top:8px;";
    const key = FFSLimits.keyOf(l);
    const name = document.createElement("strong");
    name.textContent = FFSLimits.labelOf(l);
    name.style.minWidth = "9em";
    const input = document.createElement("input");
    input.type = "number";
    input.min = "1";
    input.max = String(FFSLimits.MAX_MINUTES);
    input.value = String(l.minutes);
    input.style.width = "5em";
    input.setAttribute("aria-label", "Minutes per day for " + FFSLimits.labelOf(l));
    const unit = document.createElement("span");
    unit.textContent = "min/day";
    row.appendChild(name);
    row.appendChild(input);
    row.appendChild(unit);
    row.appendChild(limitButton("Save", "Lower = instant. Raise = delayed.", () => handleLimitSave(key, input.value)));
    const pend = limitPending(key);
    const pausing = pend.find((p) => p.action === "pause");
    if (!pausing) {
      row.appendChild(limitButton("Pause", "Stop limiting this site, keep it in the list — delayed (loosens restriction)", () => handleLimitPause(key), "secondary"));
    }
    const used = Math.floor((usage[key] || 0) / 60);
    const usedEl = document.createElement("span");
    usedEl.className = "ffs-hint";
    usedEl.style.margin = "0";
    usedEl.textContent = used + " of " + l.minutes + " min used today";
    row.appendChild(usedEl);
    list.appendChild(row);

    pend.forEach((p) => {
      const pr = document.createElement("div");
      pr.className = "ffs-pending-item";
      const span = document.createElement("span");
      span.textContent = p.action === "pause"
        ? "Pausing " + FFSLimits.labelOf(l) + " at " + formatWhen(effDue(p))
        : "Raising " + FFSLimits.labelOf(l) + " to " + p.value.minutes + " min at " + formatWhen(effDue(p));
      const btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = "Cancel";
      btn.addEventListener("click", () => cancelPending(p.id));
      pr.appendChild(span);
      pr.appendChild(btn);
      list.appendChild(pr);
    });
  });
  if (web.timeLimits.length === 0) {
    const empty = document.createElement("div");
    empty.className = "ffs-hint";
    empty.style.marginTop = "0";
    empty.textContent = "(no limits yet)";
    list.appendChild(empty);
  }
  container.appendChild(list);

  if (web.pausedTimeLimits.length > 0) {
    const wrap = document.createElement("div");
    wrap.className = "ffs-paused";
    const hint = document.createElement("div");
    hint.className = "ffs-hint";
    hint.style.marginTop = "0";
    hint.textContent = "Paused — not limiting anything. Restore is instant.";
    wrap.appendChild(hint);
    const chips = document.createElement("div");
    chips.className = "ffs-chips";
    web.pausedTimeLimits.forEach((l) => {
      const chip = document.createElement("span");
      chip.className = "ffs-chip ffs-chip-paused";
      const text = document.createElement("span");
      text.className = "ffs-chip-label";
      text.textContent = FFSLimits.labelOf(l) + " — " + l.minutes + " min/day";
      chip.appendChild(text);
      const restore = document.createElement("button");
      restore.type = "button";
      restore.className = "ffs-chip-restore";
      restore.textContent = "↻ Restore";
      restore.title = "Start limiting this site again (instant)";
      restore.addEventListener("click", () => handleLimitRestore(FFSLimits.keyOf(l)));
      chip.appendChild(restore);
      const del = document.createElement("button");
      del.type = "button";
      del.className = "ffs-chip-remove";
      del.textContent = "×";
      del.title = "Delete permanently";
      let armed = null;
      del.addEventListener("click", () => {
        if (armed === null) {
          del.textContent = "Delete?";
          armed = setTimeout(() => { armed = null; del.textContent = "×"; }, 3000);
          return;
        }
        clearTimeout(armed);
        armed = null;
        handleLimitDelete(FFSLimits.keyOf(l));
      });
      chip.appendChild(del);
      chips.appendChild(chip);
    });
    wrap.appendChild(chips);
    container.appendChild(wrap);
  }

  const form = document.createElement("div");
  form.className = "ffs-add-form";
  const dom = document.createElement("input");
  dom.type = "text";
  dom.id = "limit-add-domain";
  dom.placeholder = "Site or section, e.g. reddit.com or instagram.com/reels";
  const mins = document.createElement("input");
  mins.type = "number";
  mins.id = "limit-add-minutes";
  mins.min = "1";
  mins.max = String(FFSLimits.MAX_MINUTES);
  mins.placeholder = "Minutes per day";
  mins.style.maxWidth = "9em";
  const add = limitButton("Add limit (instant)", "", () => {
    handleLimitAdd(dom.value, mins.value);
  });
  add.id = "limit-add-button";
  [dom, mins].forEach((i) => i.addEventListener("keydown", (e) => { if (e.key === "Enter") add.click(); }));
  form.appendChild(dom);
  form.appendChild(mins);
  form.appendChild(add);
  container.appendChild(form);

  const quick = document.createElement("div");
  quick.className = "ffs-chips";
  [["Instagram Reels", "instagram.com/reels"], ["Instagram Explore", "instagram.com/explore"],
   ["Instagram Stories", "instagram.com/stories"], ["YouTube Shorts", "youtube.com/shorts"],
   ["Snapchat Spotlight", "snapchat.com/spotlight"], ["Reddit", "reddit.com"]].forEach((q) => {
    quick.appendChild(limitButton(q[0], "Fill in " + q[1], () => { dom.value = q[1]; mins.focus(); }, "secondary"));
  });
  container.appendChild(quick);
}
