// content-reddit.js — runs on reddit.com (part of Focus Filter Suite)
//
// Homepage and sidebar blocking are now independent toggles in
// settings.sites.reddit.toggles, instead of always being on. Turning a
// toggle ON is instant; turning one OFF goes through the same delay
// mechanism as every other loosening change in this extension. Runs on
// both desktop and Android — an earlier version disabled itself entirely
// on Android, which per-feature toggles now make unnecessary. Search is
// still always hidden (not covered by a toggle in this version), and
// comments are never touched, since they're core to the platform.
//
// CSS lives in content-reddit.css again (declared normally in the
// manifest) rather than embedded in this file — that embedding was only
// needed to support the old "do nothing at all on Android" behavior.

const DEFAULT_SETTINGS = {
  apiKey: "",
  sites: {
    reddit: {
      blocklist: [],
      delaySeconds: 0,
      toggles: {
        blockHomepage: true,
        blockSubredditFeed: false,
        blockSidebar: true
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
    const eff = FFSApply.effectiveSite(ffsRawSites, "reddit", location.hostname, location.pathname);
    const changed = JSON.stringify(settings.sites && settings.sites.reddit) !== JSON.stringify(eff);
    settings.sites = Object.assign({}, ffsRawSites, { reddit: eff });
    return changed;
  } catch (e) { return false; }
}

let lastClassifiedKey = null;
let blockOverlayEl = null;

const IS_OLD_REDDIT = location.hostname === "old.reddit.com";

function applyToggleClasses() {
  const t = settings.sites.reddit.toggles;
  const html = document.documentElement;
  html.classList.toggle("rff-toggle-sidebar", !!t.blockSidebar);
  html.classList.toggle("rff-old", IS_OLD_REDDIT);
}

// ---------- Path helpers ----------

function isHomePath(pathname) {
  return pathname === "/" || /^\/(best|hot|new|top|rising)\/?$/i.test(pathname);
}

function getSubreddit(pathname) {
  const m = pathname.match(/^\/r\/([^/]+)/i);
  return m ? m[1] : null;
}

function isPostPath(pathname) {
  return /^\/r\/[^/]+\/comments\//i.test(pathname);
}

function isSubredditListingPath(pathname) {
  const sub = getSubreddit(pathname);
  if (!sub) return false;
  if (isPostPath(pathname)) return false;
  if (/^\/r\/[^/]+\/(wiki|about|w|search)\b/i.test(pathname)) return false;
  return true;
}

// ---------- Subreddit rules (block subreddit r/x / allow subreddit r/x) ----------
function subredditKey(pathname) {
  const sub = getSubreddit(pathname);
  return sub ? "r/" + sub.toLowerCase() : null;
}
function subredditAllowed(key) {
  return !!key && ((settings.sites.reddit.subredditAllow) || []).indexOf(key) !== -1;
}
function subredditBlockEntry(key) {
  const list = (settings.sites.reddit.subredditBlock) || [];
  return key ? list.find((e) => e.name === key) || list.find((e) => e.name === "r/*") || null : null;
}

// Fallback only — see getRenderedPostTitle below, which is preferred.
function getPostTitleFromPath(pathname) {
  const m = pathname.match(/^\/r\/[^/]+\/comments\/[a-z0-9]+\/([^/]*)\/?/i);
  if (!m || !m[1]) return null;
  let slug = m[1];
  try {
    slug = decodeURIComponent(slug);
  } catch (e) {
    // leave as-is if decoding fails
  }
  return slug.replace(/[_-]+/g, " ").trim();
}

// The actual rendered post title, read from the page rather than guessed
// from the URL slug (which Reddit truncates and strips punctuation from).
function getRenderedPostTitle() {
  const shredditPost = document.querySelector("shreddit-post");
  if (shredditPost) {
    const attr = shredditPost.getAttribute("post-title");
    if (attr && attr.trim()) return attr.trim();
  }
  const heading = document.querySelector(
    'h1[slot="title"], div[data-testid="post-title"] h1, div[data-testid="post-title"], h1[id^="post-title-"]'
  );
  if (heading && heading.textContent && heading.textContent.trim()) {
    return heading.textContent.trim();
  }
  const oldTitle = document.querySelector("a.title, p.title a.title");
  if (oldTitle && oldTitle.textContent && oldTitle.textContent.trim()) {
    return oldTitle.textContent.trim();
  }
  return null;
}

// Extra context for the AI check: which subreddit the post is in and the start
// of its text, so a vague title is judged with what the post actually says.
function getPostContext(pathname) {
  try {
    const bits = [];
    const sub = getSubreddit(pathname);
    if (sub) bits.push("Subreddit: r/" + sub);
    const body = document.querySelector(
      'shreddit-post [slot="text-body"], shreddit-post div[property="schema:articleBody"], div[data-post-click-location="text-body"], div.usertext-body .md, [data-testid="post-content"]'
    );
    let text = body && body.textContent ? body.textContent.replace(/\s+/g, " ").trim() : "";
    if (!text) {
      const meta = document.querySelector('meta[property="og:description"], meta[name="description"]');
      text = meta && meta.content ? meta.content.replace(/\s+/g, " ").trim() : "";
    }
    if (text) bits.push("Post text: " + text.slice(0, 800));
    return bits.join("\n") || null;
  } catch (e) {
    return null;
  }
}

// ---------- Homepage hiding (toggle: blockHomepage) ----------

function updateHomeState() {
  const t = settings.sites.reddit.toggles;
  const home = isHomePath(location.pathname) && !!t.blockHomepage;
  // The post list inside a subreddit (/r/name), not the post pages themselves.
  const subFeed = isSubredditListingPath(location.pathname) && !!t.blockSubredditFeed && !subredditAllowed(subredditKey(location.pathname));
  document.documentElement.classList.toggle("rff-home", home);
  document.documentElement.classList.toggle("rff-subfeed", subFeed);
  if (home || subFeed) {
    ensureHomeMessage(subFeed ? "Subreddit feed hidden by Focus Filter Suite." : null);
  } else {
    removeHomeMessage();
  }
}

function ensureHomeMessage(text) {
  const wanted = text || "Homepage hidden by Focus Filter Suite. Visit a specific subreddit via the address bar.";
  const existing = document.getElementById("rff-home-message");
  if (existing) {
    if (existing.textContent !== wanted) existing.textContent = wanted;
    return;
  }
  const msg = document.createElement("div");
  msg.id = "rff-home-message";
  msg.textContent = wanted;
  (document.body || document.documentElement).appendChild(msg);
}

function removeHomeMessage() {
  const el = document.getElementById("rff-home-message");
  if (el) el.remove();
}

// ---------- Block overlay (posts / subreddits) ----------

function clearBlockOverlay() {
  document.documentElement.classList.remove("rff-blocked");
  if (blockOverlayEl) {
    blockOverlayEl.remove();
    blockOverlayEl = null;
  }
}

function showBlockOverlay(message, ruleNote) {
  document.documentElement.classList.add("rff-blocked");
  if (blockOverlayEl) return;
  try { chrome.runtime.sendMessage({ type: "ffs-strike", host: location.hostname, href: location.href }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ }

  const overlay = document.createElement("div");
  overlay.id = "rff-block-overlay";
  const inner = document.createElement("div");
  inner.className = "rff-block-inner";
  const title = document.createElement("div");
  title.className = "rff-block-title";
  title.textContent = "Blocked by Focus Filter Suite";
  const sub = document.createElement("div");
  sub.className = "rff-block-sub";
  sub.textContent = message;
  const backBtn = document.createElement("button");
  backBtn.id = "rff-block-back";
  backBtn.type = "button";
  backBtn.textContent = "Go back";
  inner.append(title, sub);
  if (ruleNote) {
    const note = document.createElement("div");
    note.className = "rff-block-sub rff-block-rule";
    note.textContent = "Rule: " + ruleNote;
    inner.append(note);
  }
  inner.append(backBtn);
  overlay.appendChild(inner);
  (document.body || document.documentElement).appendChild(overlay);
  blockOverlayEl = overlay;

  overlay.querySelector("#rff-block-back").addEventListener("click", () => {
    history.back();
  });
}

// ---------- Classification ----------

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

// The check line(s) that name the matched category (nothing if unknown or from elsewhere).
function redditRuleNote(cat) {
  try {
    const notes = (settings.sites.reddit.ruleNotes || []);
    if (cat) { const hit = notes.filter((n) => String(n).toLowerCase().indexOf(String(cat).toLowerCase()) !== -1); return hit.length ? hit.join("  |  ") : null; }
    return notes.length === 1 ? notes[0] : null;
  } catch (e) { return null; }
}

function requestClassification(kind, text, callback, context) {
  const site = settings.sites.reddit;
  safeSendMessage(
    { type: "ffs-classify-reddit", kind, text, context: context || null, blocklist: site.blocklist, allowed: site.allowTopics || [], filters: site.checkFilters || null, apiKey: settings.apiKey },
    (response) => {
      const blocked = response ? response.blocked === true : false; // fail open
      callback(blocked, response && response.category ? response.category : null, response && response.why ? response.why : null);
    }
  );
}

// Tries the actual rendered title first, retrying a few times (max ~3s)
// in case it hasn't rendered yet; falls back to the URL-slug title only
// if the real one never shows up in time.
function classifyPostIfNeeded(attempt, pathname) {
  if (location.pathname !== pathname) return; // navigated elsewhere since starting

  let title = getRenderedPostTitle();
  if (!title) {
    if (attempt < 6) {
      setTimeout(() => classifyPostIfNeeded(attempt + 1, pathname), 500);
      return;
    }
    title = getPostTitleFromPath(pathname); // last resort
  }
  if (!title) {
    clearBlockOverlay();
    lastClassifiedKey = null;
    return;
  }

  const key = "post:" + title.toLowerCase();
  if (key === lastClassifiedKey) return;
  lastClassifiedKey = key;
  clearBlockOverlay();
  requestClassification("post", title, (blocked, cat, why) => {
    if (lastClassifiedKey !== key) return;
    if (blocked) {
      showBlockOverlay((cat ? "This post matched your blocked category \u201c" + cat + "\u201d." : "This post matched something on your blocked list.") + (why ? " Why: " + why + "." : ""), redditRuleNote(cat));
    }
  }, getPostContext(pathname));
}

function classifyIfNeeded(attempt) {
  if (!settingsReady) {
    if (attempt < 4) setTimeout(() => classifyIfNeeded(attempt + 1), 400);
    return;
  }

  const pathname = location.pathname;

  if (isHomePath(pathname)) {
    clearBlockOverlay();
    lastClassifiedKey = null;
    return;
  }

  // `block subreddit …` / `allow subreddit …` rules cover the community's pages and the posts inside it
  const subKey = subredditKey(pathname);
  if (subKey) {
    if (subredditAllowed(subKey)) {
      // an allowed community skips the AI checks and the other subreddit blocks
      if (lastClassifiedKey !== "allow:" + subKey) { lastClassifiedKey = "allow:" + subKey; clearBlockOverlay(); }
      return;
    }
    const entry = subredditBlockEntry(subKey);
    if (entry) {
      lastClassifiedKey = "block:" + subKey;
      showBlockOverlay(entry.message || (entry.name === "r/*" ? "Subreddits are blocked (" + subKey + ")." : subKey + " is blocked."), entry.rule);
      return;
    }
  }

  if (/^block:/.test(lastClassifiedKey || "")) { clearBlockOverlay(); lastClassifiedKey = null; } // moved off a blocked subreddit

  if (isPostPath(pathname)) {
    classifyPostIfNeeded(0, pathname);
    return;
  }

  if (isSubredditListingPath(pathname)) {
    const sub = getSubreddit(pathname);
    if (!sub) {
      clearBlockOverlay();
      lastClassifiedKey = null;
      return;
    }
    const key = "sub:" + sub.toLowerCase();
    if (key === lastClassifiedKey) return;
    lastClassifiedKey = key;
    clearBlockOverlay();
    requestClassification("subreddit", sub, (blocked, cat, why) => {
      if (lastClassifiedKey !== key) return;
      if (blocked) {
        showBlockOverlay((cat ? `r/${sub} matched your blocked category \u201c${cat}\u201d.` : `r/${sub} matched something on your blocked list.`) + (why ? ` Why: ${why}.` : ""), redditRuleNote(cat));
      }
    });
    return;
  }

  clearBlockOverlay();
  lastClassifiedKey = null;
}

function onNewPage() {
  updateHomeState();
  applyToggleClasses();
  maybeShowDebug();
  classifyIfNeeded(0);
}

// In-page navigation: nav-bridge.js reports the page's own history changes
// (a content script can't see those itself), and a cheap pathname comparison
// is the safety net for anything else.
let lastKnownPathname = location.pathname;
setInterval(() => {
  if (location.pathname !== lastKnownPathname) {
    lastKnownPathname = location.pathname;
    onNewPage();
  }
}, 300);

// ---------- Debug view ----------
// Open any Reddit page with #rff-debug on the end of the address to get a
// small report of the page's structure, so selectors can be checked against
// the real site. Screenshot it. Reads element names only, no page text.
let debugEl = null;

function debugText() {
  const counts = {};
  document.querySelectorAll("*").forEach((el) => {
    const n = el.tagName.toLowerCase();
    if (n.includes("-")) counts[n] = (counts[n] || 0) + 1;
  });
  const top = Object.entries(counts).sort((a, b) => b[1] - a[1]).slice(0, 45)
    .map(([n, c]) => n + " " + c).join("\n");
  const chain = (el) => {
    const parts = [];
    for (let e = el, i = 0; e && i < 9; e = e.parentElement, i++) {
      parts.push(e.tagName.toLowerCase() + (e.id ? "#" + e.id : ""));
    }
    return parts.join(" < ");
  };
  const post = document.querySelector("shreddit-post, article, .thing");
  return (
    "RFF debug v" + chrome.runtime.getManifest().version + "\n" +
    location.href.replace(/\?.*$/, "") + "\n" +
    "w=" + window.innerWidth + "\n" +
    "classes: " + document.documentElement.className + "\n\n" +
    "FIRST POST CHAIN:\n" + (post ? chain(post) : "(none found)") + "\n\n" +
    "ELEMENTS:\n" + top
  );
}

function maybeShowDebug() {
  if (!/rff-debug/.test(location.hash)) {
    if (debugEl) { debugEl.remove(); debugEl = null; }
    return;
  }
  if (debugEl) return;
  debugEl = document.createElement("pre");
  debugEl.id = "rff-debug";
  const refresh = () => {
    if (debugEl) debugEl.textContent = debugText() + "\n\n(tap to refresh)";
  };
  debugEl.addEventListener("click", refresh);
  (document.body || document.documentElement).appendChild(debugEl);
  refresh();
  setTimeout(refresh, 2500);
  setTimeout(refresh, 6000);
}

// Show the correct state from the first paint (everything defaults to
// blocking), then correct it once the saved settings have loaded.
applyToggleClasses();
updateHomeState();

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
    onNewPage();
  });
} catch (err) {
  // Extension context already invalid at load — nothing to do; a page
  // refresh will pick up the new script.
}

["ffs-navigate"].forEach((name) => document.addEventListener(name, onNewPage));
window.addEventListener("hashchange", onNewPage);
window.addEventListener("pageshow", onNewPage);

// Time conditions (`when 09:00-17:00`, `when weekdays`, usage…) change on their own,
// so re-check every 15 seconds and re-run the page logic only if something changed.
setInterval(() => {
  if (typeof FFSApply === "undefined") return;
  FFSApply.loadUsage(() => { if (ffsReapplyRules()) onNewPage(); });
}, 15000);
