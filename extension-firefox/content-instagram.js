// content-instagram.js — runs on instagram.com / www.instagram.com (part
// of Focus Filter Suite)
//
// Four independent toggles, no AI classification involved anywhere here
// (unlike YouTube/Reddit) — purely structural blocking based on URL path
// and, as a best-effort layer, some CSS hiding of nav entries:
//   - blockHomeFeed: the main feed at "/" is covered with a message,
//     the same way Reddit's homepage is — there's no better place to
//     redirect a blocked home feed TO, so it's hidden in place instead.
//   - blockReels / blockStories: both host autoplaying video, so like
//     YouTube Shorts, these are handled by intercepting clicks to their
//     routes and, if reached anyway (typed URL, deep link), immediately
//     muting/pausing any media and redirecting to the Instagram home
//     page (which will itself show the blocked message if blockHomeFeed
//     is also on — a perfectly fine outcome).
//   - blockExplore: same redirect treatment as Reels/Stories, since
//     Explore can autoplay video previews too.
//
// Turning a toggle ON is instant; turning one OFF goes through the same
// delay mechanism as every other loosening change in this extension.
//
// Honest caveat: Instagram's web app uses heavily obfuscated, frequently
// -changing CSS class names (deliberately, to resist exactly this kind
// of tooling) — much more so than Reddit or YouTube. The URL-path-based
// blocking above doesn't depend on any of that and should hold up well;
// the CSS-based nav-icon hiding in content-instagram.css is best-effort
// and more likely to need updating as Instagram's markup changes.

const DEFAULT_SETTINGS = {
  apiKey: "",
  sites: {
    instagram: {
      delaySeconds: 0,
      toggles: {
        blockHomeFeed: true,
        blockReels: true,
        blockExplore: true,
        blockStories: true
      }
    }
  }
};

let settings = JSON.parse(JSON.stringify(DEFAULT_SETTINGS));
let settingsReady = false;

// Written rules (rules-apply.js): once migrated, the rules alone decide which
// switches are on and which AI categories apply, and re-evaluate over time.
let ffsRawSites = null;
function ffsReapplyRules() {
  try {
    if (typeof FFSApply === "undefined" || !ffsRawSites) return false;
    const eff = FFSApply.effectiveSite(ffsRawSites, "instagram", location.hostname, location.pathname);
    const changed = JSON.stringify(settings.sites && settings.sites.instagram) !== JSON.stringify(eff);
    settings.sites = Object.assign({}, ffsRawSites, { instagram: eff });
    return changed;
  } catch (e) { return false; }
}


// ---------- SPA navigation detection (no MutationObserver) ----------

(function patchHistoryForNavigationEvents() {
  const fire = () => document.dispatchEvent(new Event("ig-navigate"));
  const originalPushState = history.pushState;
  const originalReplaceState = history.replaceState;
  history.pushState = function (...args) {
    const result = originalPushState.apply(this, args);
    fire();
    return result;
  };
  history.replaceState = function (...args) {
    const result = originalReplaceState.apply(this, args);
    fire();
    return result;
  };
  window.addEventListener("popstate", fire);
})();

// ---------- Path helpers ----------

function isHomePath(pathname) {
  return pathname === "/" || pathname === "";
}
function isReelsPath(pathname) {
  return /^\/reels\/?($|\/)/.test(pathname) || /^\/reel\//.test(pathname);
}
function isStoriesPath(pathname) {
  return /^\/stories\//.test(pathname);
}
function isExplorePath(pathname) {
  return /^\/explore(\/|$)/.test(pathname);
}

// ---------- Toggle-gated CSS classes (nav icons — best-effort) ----------

function applyToggleClasses() {
  const t = settings.sites.instagram.toggles;
  const html = document.documentElement;
  html.classList.toggle("ig-toggle-reels-nav", !!t.blockReels);
  html.classList.toggle("ig-toggle-explore-nav", !!t.blockExplore);
  html.classList.toggle("ig-toggle-stories-tray", !!t.blockStories);
}

// ---------- Click interception for Reels/Stories/Explore links ----------

document.addEventListener(
  "click",
  (e) => {
    const t = settings.sites.instagram.toggles;
    const link = e.target && e.target.closest && e.target.closest("a[href]");
    if (!link) return;
    const href = link.getAttribute("href") || "";
    if (
      (t.blockReels && isReelsPath(href)) ||
      (t.blockStories && isStoriesPath(href)) ||
      (t.blockExplore && isExplorePath(href))
    ) {
      e.preventDefault();
      e.stopImmediatePropagation();
    }
  },
  true
);

// ---------- Reels / Stories / Explore: kill media + redirect ----------

function killMediaAndRedirectHome() {
  document.querySelectorAll("video, audio").forEach((el) => {
    try {
      el.pause();
      el.muted = true;
      el.currentTime = 0;
    } catch (err) { /* ignore */ }
  });
  location.replace(location.origin + "/");
}

function checkRouteBlocks() {
  const t = settings.sites.instagram.toggles;
  const path = location.pathname;

  if (t.blockReels && isReelsPath(path)) {
    killMediaAndRedirectHome();
    return true;
  }
  if (t.blockStories && isStoriesPath(path)) {
    killMediaAndRedirectHome();
    return true;
  }
  if (t.blockExplore && isExplorePath(path)) {
    killMediaAndRedirectHome();
    return true;
  }
  return false;
}

// ---------- Home feed: covered in place (toggle: blockHomeFeed) ----------

function updateHomeState() {
  const shouldBlock = isHomePath(location.pathname) && settings.sites.instagram.toggles.blockHomeFeed;
  document.documentElement.classList.toggle("ig-home-blocked", shouldBlock);
  if (shouldBlock) {
    ensureHomeMessage();
  } else {
    removeHomeMessage();
  }
}

function ensureHomeMessage() {
  if (document.getElementById("ig-home-message")) return;
  const msg = document.createElement("div");
  msg.id = "ig-home-message";
  msg.textContent = "Home feed hidden by Focus Filter Suite.";
  (document.body || document.documentElement).appendChild(msg);
}

function removeHomeMessage() {
  const el = document.getElementById("ig-home-message");
  if (el) el.remove();
}

// ---------- Navigation handling ----------

function safeSendMessage(message, callback) {
  try {
    if (!chrome || !chrome.runtime || !chrome.runtime.id) {
      callback(null);
      return;
    }
    chrome.runtime.sendMessage(message, (response) => {
      if (chrome.runtime.lastError) {
        callback(null);
        return;
      }
      callback(response);
    });
  } catch (err) {
    callback(null);
  }
}

function onNewPage() {
  applyToggleClasses();
  if (checkRouteBlocks()) return; // already redirecting away
  updateHomeState();
}

// Fallback net: if Instagram switches between views (e.g. opening
// Messages or Profile) via something other than pushState/replaceState/
// popstate — a modal-based UI, or the newer Navigation API instead of
// the classic History API — the patch above never fires and a stuck
// block state (e.g. the home-feed message) could persist on pages it
// shouldn't. This is a cheap pathname comparison, not a DOM scan, so
// polling it is a fair trade for correctness: a stuck "blocked" message
// on your inbox/profile is a much worse failure than a periodic string
// comparison.
let lastKnownPathname = location.pathname;
setInterval(() => {
  if (location.pathname !== lastKnownPathname) {
    lastKnownPathname = location.pathname;
    onNewPage();
  }
}, 500);

// Run route blocks immediately at load too (covers a Reels/Stories/
// Explore URL opened directly), plus a couple of bounded retries in case
// the very first check ran before the browser had fully committed to
// the URL.
checkRouteBlocks();
[50, 200, 500].forEach((delay) => setTimeout(checkRouteBlocks, delay));

try {
  chrome.storage.sync.get(DEFAULT_SETTINGS, (stored) => {
    settings = JSON.parse(JSON.stringify({ ...DEFAULT_SETTINGS, ...stored }));
    ffsRawSites = settings.sites;
    ffsReapplyRules();
    settingsReady = true;
    safeSendMessage({ type: "ffs-sweep-nudge" }, () => {});
    onNewPage();
  });

  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== "sync") return;
    for (const key of Object.keys(changes)) {
      settings[key] = changes[key].newValue;
    }
    if (changes.sites) ffsRawSites = changes.sites.newValue;
    ffsReapplyRules();
    if (settingsReady) onNewPage();
  });
} catch (err) {
  // Extension context already invalid at load — nothing to do; a page
  // refresh will pick up the new script.
}

document.addEventListener("ig-navigate", onNewPage);

// Time conditions (`when 09:00-17:00`, `when weekdays`, usage…) change on their own,
// so re-check every 15 seconds and re-run the page logic only if something changed.
setInterval(() => {
  if (typeof FFSApply === "undefined") return;
  FFSApply.loadUsage(() => { if (ffsReapplyRules()) onNewPage(); });
}, 15000);
