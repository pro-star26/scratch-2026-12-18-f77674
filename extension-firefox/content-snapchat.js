// content-snapchat.js — runs on www.snapchat.com and web.snapchat.com
// (part of Focus Filter Suite)
//
// Re-added in 2.9.0, revised in 2.9.1. The first version (2.9.0) tried
// the same URL-path-based approach used for Instagram's Reels/Stories/
// Explore — intercept navigation to a guessed /spotlight or /stories
// path and redirect away. That didn't work in practice: Snapchat Web
// apparently doesn't route those sections through the URL the way
// Instagram does (or uses different path segments than guessed), so the
// checks never matched anything.
//
// 2.9.1 switches to a more direct approach: find the actual sidebar
// button/tab for Spotlight and for Stories directly and hide it, rather
// than trying to detect and react to a navigation event. This is the
// "just remove the button" fix. The Spotlight matcher below is built
// against confirmed real markup (a person using this extension shared
// the actual outer HTML); the Stories matcher follows the same pattern
// but is still a best guess, since its markup hasn't been confirmed the
// same way yet — if Stories blocking doesn't work, sharing its outer
// HTML the same way (right-click the button → Inspect → copy outer
// HTML) is the fastest way to fix it precisely.
//
// This DOES mean using a MutationObserver, unlike every other content
// script in this extension (which deliberately avoid one for stability/
// performance reasons on sites whose structure is well understood). That
// trade-off is deliberate here: Snapchat Web's content loads in
// dynamically (empty page at document_start), and matching only works
// once the real button exists in the DOM — a MutationObserver is the
// straightforward way to catch it whenever it appears, including after
// later client-side re-renders.

const DEFAULT_SETTINGS = {
  apiKey: "",
  sites: {
    snapchat: {
      delaySeconds: 0,
      toggles: {
        blockStories: true,
        blockSpotlight: true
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
    const eff = FFSApply.effectiveSite(ffsRawSites, "snapchat", location.hostname, location.pathname);
    const changed = JSON.stringify(settings.sites && settings.sites.snapchat) !== JSON.stringify(eff);
    settings.sites = Object.assign({}, ffsRawSites, { snapchat: eff });
    return changed;
  } catch (e) { return false; }
}


// ---------- Label matching ----------
// Snapchat Web's actual markup (confirmed against a real build, see
// content-snapchat.js history) looks like this for the Spotlight nav
// button:
//
//   <div class="OwWqx" title="View Spotlight Stories">
//     <button class="cYbyK hw3Mb qRNqg">...icon svg...</button>
//     <div class="tAPSl"><span class="nonIntl">Spotlight</span>...</div>
//   </div>
//
// Two things that broke the original (2.9.1-early) approach:
//   1. The button itself carries no text/label at all — the label lives
//      in a SIBLING div, not inside the button, so matching text/
//      aria-label on the button (or climbing from a label match upward
//      looking for a clickable ancestor) never reaches it, since the
//      button isn't an ancestor of the label — it's a sibling.
//   2. The real signal is the `title` attribute on the OUTER wrapper
//      ("View Spotlight Stories") — which is also the element that's
//      best to hide, since hiding it takes the icon button AND the
//      label with it in one shot.
//
// `title="View Spotlight Stories"` also contains the word "Stories",
// so a naive "stories" match would wrongly also hide the Spotlight
// button when only Stories blocking is on. The stories pattern below
// excludes anything that also matches the spotlight pattern.
//
// The specific classnames (OwWqx, cYbyK hw3Mb qRNqg, tAPSl, nonIntl)
// are almost certainly build-specific hashes that will change on
// Snapchat's next deploy, so they're used only as a secondary,
// belt-and-suspenders selector — the primary match is the `title`
// wording, which is far more likely to stay stable.

const SPOTLIGHT_TITLE = /\bspotlight\b/i;
const STORIES_TITLE = /\bstories?\b/i;
const SPOTLIGHT_LABEL = /^spotlight$/i;
const STORIES_LABEL = /^(stories|my story)$/i;

// Fast-path selectors straight from confirmed markup (both Spotlight
// and Stories — a person using this extension shared the real outer
// HTML for both). Wrapped so a missing/renamed class just falls through
// to the more general title/label matching below rather than throwing.
const KNOWN_SPOTLIGHT_SELECTOR = '.OwWqx[title*="Spotlight" i]';
const KNOWN_STORIES_SELECTOR = '.OwWqx[title="View stories" i]';

function isSpotlightTarget(el) {
  const title = (el.getAttribute && el.getAttribute("title")) || "";
  return SPOTLIGHT_TITLE.test(title.trim());
}
function isStoriesTarget(el) {
  const title = (el.getAttribute && el.getAttribute("title")) || "";
  return STORIES_TITLE.test(title.trim()) && !SPOTLIGHT_TITLE.test(title.trim());
}

function labelMatches(el, pattern) {
  const aria = (el.getAttribute && el.getAttribute("aria-label")) || "";
  if (pattern.test(aria.trim())) return true;
  // Only consider an element's OWN direct text (not text belonging to
  // deeply nested children), so a big container that merely contains a
  // "Spotlight" label somewhere inside it isn't treated as the button
  // itself — that would hide far more than the intended nav item.
  const ownText = Array.from(el.childNodes)
    .filter((n) => n.nodeType === Node.TEXT_NODE)
    .map((n) => n.textContent)
    .join("")
    .trim();
  if (pattern.test(ownText)) return true;
  return false;
}

// The real hide target is whichever ancestor bundles the icon button
// and its label together (the `title`-bearing wrapper in the confirmed
// markup) — hiding just the label span, or just the inner icon button,
// would leave the other half visible. Walk up from a match looking for
// the nearest ancestor that itself carries a matching `title`, or
// failing that, the nearest ancestor that contains a real button/link
// descendant (i.e. the first ancestor that looks like "a clickable
// unit", not just a span of text) — capped at a few levels so a stray
// match deep in the page can't take out something huge.
function findHideTarget(startEl, titleTest) {
  let node = startEl;
  for (let i = 0; i < 6 && node; i++) {
    if (node.getAttribute && titleTest(node)) return node;
    if (node.querySelector && node.querySelector("button, a[href]")) return node;
    node = node.parentElement;
  }
  return startEl.parentElement || startEl;
}

// Cheap passes (known selector + a scan of only elements that carry a
// `title` attribute) run on every sweep. The expensive fallback — a
// label-text scan over every a/button/div/span/li on the page — only
// runs when `allowFallback` is true, and sweep() only allows that when
// the cheap passes found nothing AND a few seconds have passed since
// the last fallback scan. On a large chat-app DOM, running that scan
// every 800ms (plus after every class change anywhere) was needlessly
// heavy, especially on a phone.
function findNavTargets(titleTest, labelPattern, allowFallback) {
  const found = new Set();

  // Fast path: known class + title combo from confirmed markup.
  try {
    if (titleTest === isSpotlightTarget) {
      document.querySelectorAll(KNOWN_SPOTLIGHT_SELECTOR).forEach((el) => found.add(el));
    }
    if (titleTest === isStoriesTarget) {
      document.querySelectorAll(KNOWN_STORIES_SELECTOR).forEach((el) => found.add(el));
    }
  } catch (err) { /* selector unsupported/renamed — fall through */ }

  // General path: any element whose own `title` matches.
  document.querySelectorAll("[title]").forEach((el) => {
    if (titleTest(el)) found.add(el);
  });

  // Fallback path (throttled, only when nothing found above): label
  // text/aria-label match, then climb to the nearest clickable wrapper.
  if (found.size === 0 && allowFallback) {
    const all = document.querySelectorAll("a, button, [role], [aria-label], span, div, li");
    for (const el of all) {
      if (labelMatches(el, labelPattern)) {
        found.add(findHideTarget(el, titleTest));
      }
    }
  }

  return found;
}

// ---------- Hide / restore ----------

const hiddenSpotlight = new Set();
const hiddenStories = new Set();

function isFullyHidden(el) {
  return (
    el.style.getPropertyValue("display") === "none" &&
    el.style.getPropertyPriority("display") === "important" &&
    el.getAttribute("aria-hidden") === "true" &&
    el.getAttribute("tabindex") === "-1"
  );
}

function hideElement(el) {
  // Bookkeeping ("remember the original display/tabindex so restore can
  // put them back") happens once per element.
  if (el.dataset.ffsSnapHidden !== "1") {
    el.dataset.ffsSnapHidden = "1";
    el.dataset.ffsSnapPrevDisplay = el.style.display || "";
    if (el.hasAttribute("tabindex")) {
      el.dataset.ffsSnapPrevTabindex = el.getAttribute("tabindex");
    }
  }
  // Only write when something actually needs changing. If React reset
  // the style, isFullyHidden() is false and we re-hide; if it's already
  // hidden, we do nothing — and crucially generate no attribute
  // mutations, so our own writes can't re-trigger the MutationObserver
  // and start a sweep → write → sweep feedback loop.
  if (isFullyHidden(el)) return;
  el.style.setProperty("display", "none", "important");
  el.setAttribute("aria-hidden", "true");
  el.setAttribute("tabindex", "-1");
}

function restoreElement(el) {
  if (el.dataset.ffsSnapHidden !== "1") return;
  const prevDisplay = el.dataset.ffsSnapPrevDisplay || "";
  if (prevDisplay) {
    el.style.display = prevDisplay;
  } else {
    el.style.removeProperty("display");
  }
  el.removeAttribute("aria-hidden");
  if (el.dataset.ffsSnapPrevTabindex !== undefined) {
    el.setAttribute("tabindex", el.dataset.ffsSnapPrevTabindex);
    delete el.dataset.ffsSnapPrevTabindex;
  } else {
    el.removeAttribute("tabindex");
  }
  delete el.dataset.ffsSnapHidden;
  delete el.dataset.ffsSnapPrevDisplay;
}

// Belt-and-suspenders click blocker, in case something still manages to
// trigger the button (e.g. a keyboard shortcut, or a re-render that
// briefly restores display before the next sweep catches it).
document.addEventListener(
  "click",
  (e) => {
    const t = settings.sites.snapchat.toggles;
    if (!t.blockSpotlight && !t.blockStories) return;
    const target = e.target;
    if (!target || !target.closest) return;
    for (const el of hiddenSpotlight) {
      if (t.blockSpotlight && el.contains && el.contains(target)) {
        e.preventDefault();
        e.stopImmediatePropagation();
        return;
      }
    }
    for (const el of hiddenStories) {
      if (t.blockStories && el.contains && el.contains(target)) {
        e.preventDefault();
        e.stopImmediatePropagation();
        return;
      }
    }
  },
  true
);

// Drop references to elements React has since removed from the page.
// Without this the sets grew forever (every re-mount added a new node
// while the old, detached one stayed referenced) — a slow memory leak.
function pruneDetached(set) {
  for (const el of set) {
    if (!el.isConnected) set.delete(el);
  }
}

let lastFallbackScan = 0;
const FALLBACK_SCAN_INTERVAL_MS = 5000;

function sweep() {
  const t = settings.sites.snapchat.toggles;
  pruneDetached(hiddenSpotlight);
  pruneDetached(hiddenStories);

  const now = Date.now();
  const allowFallback = now - lastFallbackScan >= FALLBACK_SCAN_INTERVAL_MS;
  let usedFallback = false;

  if (t.blockSpotlight) {
    const targets = findNavTargets(isSpotlightTarget, SPOTLIGHT_LABEL, allowFallback);
    if (allowFallback && targets.size === 0) usedFallback = true;
    targets.forEach((el) => {
      hiddenSpotlight.add(el);
      hideElement(el);
    });
  } else {
    hiddenSpotlight.forEach(restoreElement);
    hiddenSpotlight.clear();
  }

  if (t.blockStories) {
    const targets = findNavTargets(isStoriesTarget, STORIES_LABEL, allowFallback);
    if (allowFallback && targets.size === 0) usedFallback = true;
    targets.forEach((el) => {
      hiddenStories.add(el);
      hideElement(el);
    });
  } else {
    hiddenStories.forEach(restoreElement);
    hiddenStories.clear();
  }

  if (usedFallback) lastFallbackScan = now;
}

// ---------- MutationObserver (see file header for why this one script
// uses one) ----------
// Debounced with a short timeout rather than sweeping on every single
// mutation — Snapchat Web's SPA is expected to re-render fairly often,
// and a bare rAF/mutation-per-sweep could get noisy on a busy page.

let sweepScheduled = false;
function scheduleSweep() {
  if (sweepScheduled) return;
  sweepScheduled = true;
  setTimeout(() => {
    sweepScheduled = false;
    sweep();
  }, 250);
}

let observer = null;
function startObserving() {
  if (observer) return;
  observer = new MutationObserver((mutations) => {
    for (const m of mutations) {
      if (m.type === "childList") {
        scheduleSweep();
        return;
      }
      // Attribute changes anywhere in the app (React toggles classes
      // constantly) are ignored unless they hit an element we've hidden
      // — that's the only case where a style/class change could have
      // un-hidden something.
      if (m.type === "attributes" && (hiddenSpotlight.has(m.target) || hiddenStories.has(m.target))) {
        scheduleSweep();
        return;
      }
    }
  });
  observer.observe(document.documentElement, {
    childList: true,
    subtree: true,
    attributes: true,
    attributeFilter: ["style", "class"]
  });
}

// Belt-and-suspenders on top of the MutationObserver: Snapchat Web is a
// React app, and React can reset an element's `style`/`class` back to
// what its own render output expects without ever adding or removing a
// DOM node (e.g. on a re-render triggered by something unrelated, like
// the avatar image finishing loading) — nothing for a childList-based
// observer to catch, and attribute-based observation can still land in
// the same tick as React's own write and lose the race. A plain
// interval that just re-runs the full sweep periodically closes that
// gap regardless of the exact mechanism: any time a previously-hidden
// element becomes visible again for any reason, the next tick catches
// it. sweep() is kept cheap for this reason: the per-tick work is two
// small querySelectorAll passes, and the heavy label scan is throttled
// (see findNavTargets / FALLBACK_SCAN_INTERVAL_MS).
setInterval(sweep, 1500);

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

// Initial sweeps at a few delays, covering the gap between document_start
// (nothing rendered yet) and the SPA's own load, before the observer
// takes over for anything after that.
[0, 300, 800, 1500, 3000].forEach((delay) => setTimeout(sweep, delay));
startObserving();

try {
  chrome.storage.sync.get(DEFAULT_SETTINGS, (stored) => {
    settings = JSON.parse(JSON.stringify({ ...DEFAULT_SETTINGS, ...stored }));
    ffsRawSites = settings.sites;
    ffsReapplyRules();
    settingsReady = true;
    safeSendMessage({ type: "ffs-sweep-nudge" }, () => {});
    sweep();
  });

  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== "sync") return;
    for (const key of Object.keys(changes)) {
      settings[key] = changes[key].newValue;
    }
    if (changes.sites) ffsRawSites = changes.sites.newValue;
    ffsReapplyRules();
    if (settingsReady) sweep();
  });
} catch (err) {
  // Extension context already invalid at load — nothing to do; a page
  // refresh will pick up the new script.
}

// Time conditions (`when 09:00-17:00`, `when weekdays`, usage…) change on their own,
// so re-check every 15 seconds and re-run the page logic only if something changed.
setInterval(() => {
  if (typeof FFSApply === "undefined") return;
  FFSApply.loadUsage(() => { if (ffsReapplyRules()) sweep(); });
}, 15000);
