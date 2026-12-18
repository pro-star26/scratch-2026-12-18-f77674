// content-youtube.js — runs on youtube.com / m.youtube.com (part of
// Focus Filter Suite)
//
// Every structural block (homepage, comments, sidebar, Shorts) is now an
// independent toggle in settings.sites.youtube.toggles, instead of always
// being on. Turning a toggle ON (start blocking) is instant; turning one
// OFF (stop blocking) goes through the same delay mechanism as every
// other loosening change in this extension. This runs on both desktop
// and Android — an earlier version disabled itself entirely on Android
// because filtering wasn't holding up reliably there, but per-feature
// toggles let you turn off specifically whatever doesn't work well on
// your device instead of losing everything.
//
// CSS lives in content-youtube.css again (declared normally in the
// manifest) rather than embedded in this file — that embedding was only
// needed to support the old "do nothing at all on Android" behavior,
// which no longer exists. Each block is gated behind an html class
// (yff-toggle-home, yff-toggle-shorts, yff-toggle-sidebar,
// yff-toggle-comments) that this script toggles based on settings.

const DEFAULT_SETTINGS = {
  apiKey: "",
  sites: {
    youtube: {
      blocklist: [],
      delaySeconds: 0,
      toggles: {
        blockHomepage: true,
        blockShorts: true,
        blockSidebar: true,
        blockComments: true,
        blockPreviews: false,
        useTranscripts: true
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
    const eff = FFSApply.effectiveSite(ffsRawSites, "youtube", location.hostname, location.pathname);
    const changed = JSON.stringify(settings.sites && settings.sites.youtube) !== JSON.stringify(eff);
    settings.sites = Object.assign({}, ffsRawSites, { youtube: eff });
    return changed;
  } catch (e) { return false; }
}

let lastClassifiedTitle = null;
let watchOverlayEl = null;
let lastNonShortsUrl = null;

// m.youtube.com is a separate app from www.youtube.com: its pages use
// ytm-* elements where the desktop site uses ytd-*, and it announces
// in-page navigation differently. Everything below is written to work on
// both, and also on the desktop site when it is forced onto a phone.
const IS_MOBILE_HOST = location.hostname === "m.youtube.com";

function isShortsPath(pathname) {
  return (
    pathname === "/shorts" ||
    pathname.startsWith("/shorts/") ||
    /^\/(@[^/]+|channel\/[^/]+|c\/[^/]+|user\/[^/]+)\/shorts\/?$/.test(pathname)
  );
}

function applyToggleClasses() {
  const t = settings.sites.youtube.toggles;
  const html = document.documentElement;
  html.classList.toggle("yff-toggle-home", !!t.blockHomepage);
  html.classList.toggle("yff-toggle-shorts", !!t.blockShorts);
  html.classList.toggle("yff-toggle-sidebar", !!t.blockSidebar);
  html.classList.toggle("yff-toggle-comments", !!t.blockComments);
  html.classList.toggle("yff-toggle-previews", !!t.blockPreviews);
  html.classList.toggle("yff-mobile", IS_MOBILE_HOST || window.innerWidth <= 900);
  updateHomeState();
}

// ---------- Homepage (toggle: blockHomepage) ----------
// The homepage is path "/" on both sites. A class on <html> hides the feed
// (see the CSS), and the notice is a fixed-position element rather than
// something inserted into YouTube's layout, so it can't disturb it.

function updateHomeState() {
  const home = !!settings.sites.youtube.toggles.blockHomepage && location.pathname === "/";
  document.documentElement.classList.toggle("yff-home", home);
  let msg = document.getElementById("yff-home-message");
  if (home && !msg) {
    msg = document.createElement("div");
    msg.id = "yff-home-message";
    msg.textContent = "Homepage hidden by Focus Filter Suite. Use search to find something specific.";
    (document.body || document.documentElement).appendChild(msg);
  } else if (!home && msg) {
    msg.remove();
  }
}

// ---------- Thumbnail previews (toggle: blockPreviews) ----------
// YouTube starts a muted preview video when you hover a thumbnail (or hold it
// on a phone). Pointer events that start on a thumbnail are stopped before
// YouTube's own listeners see them, so the preview is never requested, and
// anything that still appears is hidden by CSS and paused here.
const THUMB_SELECTOR = [
  "ytd-thumbnail", "yt-thumbnail-view-model", "ytm-thumbnail", "a#thumbnail",
  "ytd-rich-grid-media", "ytd-rich-item-renderer", "ytd-video-renderer",
  "ytd-compact-video-renderer", "ytd-grid-video-renderer", "yt-lockup-view-model",
  "ytm-media-item", "ytm-rich-item-renderer", "ytm-video-with-context-renderer",
  "ytm-compact-video-renderer"
].join(",");
// Hover (desktop) and press-and-hold (phone: contextmenu/long-press) start the
// preview. Plain taps and clicks are left alone so videos still open.
const PREVIEW_EVENTS = ["mouseenter", "mouseover", "pointerenter", "pointerover", "contextmenu"];

function previewsBlocked() {
  return !!settings.sites.youtube.toggles.blockPreviews;
}

PREVIEW_EVENTS.forEach((type) => {
  document.addEventListener(
    type,
    (e) => {
      if (!previewsBlocked()) return;
      const t = e.target && e.target.closest && e.target.closest(THUMB_SELECTOR);
      if (t) e.stopImmediatePropagation();
    },
    true
  );
});

const PREVIEW_PLAYER_SELECTOR = [
  "ytd-video-preview", "ytd-moving-thumbnail-renderer", "#inline-preview-player",
  "ytm-inline-preview-player", "ytm-moving-thumbnail-renderer", "yt-inline-preview-player-view-model",
  "[class*='inline-preview']", "[class*='moving-thumbnail']"
].join(",");

function sweepPreviews() {
  if (!previewsBlocked() || document.hidden) return;
  document.querySelectorAll(PREVIEW_PLAYER_SELECTOR).forEach((box) => {
    box.querySelectorAll("video").forEach((v) => {
      try { v.pause(); v.removeAttribute("src"); v.load(); } catch (err) { /* ignore */ }
    });
  });
}
setInterval(sweepPreviews, 700);

// ---------- Shorts blocking (only when the toggle is on) ----------

document.addEventListener(
  "click",
  (e) => {
    if (!settings.sites.youtube.toggles.blockShorts) return;
    const link = e.target && e.target.closest && e.target.closest('a[href*="/shorts/"]');
    if (link) {
      e.preventDefault();
      e.stopImmediatePropagation();
    }
  },
  true
);

function leaveShortsIfPresent() {
  if (!settings.sites.youtube.toggles.blockShorts) return false;
  if (!isShortsPath(location.pathname)) return false;

  document.querySelectorAll("video, audio").forEach((el) => {
    try {
      el.pause();
      el.muted = true;
      el.currentTime = 0;
    } catch (err) { /* ignore */ }
  });

  let dest = lastNonShortsUrl;
  if (!dest) {
    try {
      const ref = document.referrer ? new URL(document.referrer) : null;
      if (ref && ref.origin === location.origin && !isShortsPath(ref.pathname)) dest = ref.href;
    } catch (e) { /* ignore */ }
  }
  if (!dest) dest = location.origin + "/"; // stay on whichever YouTube domain we're actually on
  location.replace(dest);
  return true;
}

leaveShortsIfPresent();
[50, 200, 500, 1200].forEach((delay) => setTimeout(leaveShortsIfPresent, delay));

// Shorts that appear inside normal pages (home feed, search results,
// subscriptions, a channel's video list): hide the item that holds the link.
// Whole shelves are handled by CSS; this catches individual items and the
// "Shorts" tab/chip/bottom-bar entry without depending on one site layout.
const SHORTS_ITEM_SELECTOR = [
  "ytm-shorts-lockup-view-model", "ytm-shorts-lockup-view-model-v2", "ytm-reel-item-renderer",
  "ytm-rich-item-renderer", "ytm-video-with-context-renderer", "ytm-compact-video-renderer",
  "ytm-media-item", "ytm-grid-video-renderer",
  "ytd-shorts-lockup-view-model", "ytd-reel-item-renderer", "ytd-rich-item-renderer",
  "ytd-video-renderer", "ytd-compact-video-renderer", "ytd-grid-video-renderer",
  "yt-lockup-view-model"
].join(",");
const SHORTS_LABEL_SELECTOR = [
  "ytm-pivot-bar-item-renderer", "ytm-chip-cloud-chip-renderer", "yt-chip-cloud-chip-renderer",
  "yt-tab-shape", "ytd-guide-entry-renderer", "ytd-mini-guide-entry-renderer",
  "tp-yt-paper-tab", "chip-shape"
].join(",");

function sweepShorts() {
  if (!settings.sites.youtube.toggles.blockShorts) return;
  if (document.hidden) return;

  document.querySelectorAll('a[href*="/shorts/"]:not([data-yff-seen])').forEach((a) => {
    a.setAttribute("data-yff-seen", "1");
    const item = a.closest(SHORTS_ITEM_SELECTOR);
    if (item) item.setAttribute("data-yff-hide", "1");
    const tab = a.closest(SHORTS_LABEL_SELECTOR);
    if (tab) tab.setAttribute("data-yff-hide", "1");
  });

  document.querySelectorAll(SHORTS_LABEL_SELECTOR).forEach((el) => {
    if (el.hasAttribute("data-yff-label-checked")) return;
    const text = (el.textContent || "").trim();
    if (!text) return;
    el.setAttribute("data-yff-label-checked", "1");
    if (/^shorts$/i.test(text)) el.setAttribute("data-yff-hide", "1");
  });
}
setInterval(sweepShorts, 1000);

// ---------- Debug view ----------
// Open any YouTube page with #yff-debug on the end of the address to get a
// small report of the page's structure, so selectors can be checked against
// the real site. Screenshot it. Reads element names only, no page text.
let debugEl = null;

let aiDebug = null; // what the filter last saw/decided (shown in #yff-debug)

function debugText() {
  const counts = {};
  document.querySelectorAll("*").forEach((el) => {
    const n = el.tagName.toLowerCase();
    if (n.includes("-")) counts[n] = (counts[n] || 0) + 1;
  });
  const top = Object.entries(counts).sort((a, b) => b[1] - a[1]).slice(0, 45)
    .map(([n, c]) => n + " " + c).join("\n");
  const chains = [];
  document.querySelectorAll('a[href*="/shorts/"]').forEach((a) => {
    if (chains.length >= 4) return;
    const parts = [];
    for (let el = a, i = 0; el && i < 9; el = el.parentElement, i++) {
      let s = el.tagName.toLowerCase();
      const sid = el.getAttribute && el.getAttribute("section-identifier");
      if (sid) s += "[" + sid + "]";
      parts.push(s);
    }
    chains.push(parts.join(" < "));
  });
  const pivot = Array.from(document.querySelectorAll("ytm-pivot-bar-item-renderer"))
    .map((e) => e.tagName.toLowerCase() + "." + (e.firstElementChild ? e.firstElementChild.className : "")).slice(0, 6);
  return (
    "FFS debug v" + chrome.runtime.getManifest().version + "\n" +
    location.href.replace(/\?.*$/, "") + "\n" +
    "w=" + window.innerWidth + " mobileHost=" + IS_MOBILE_HOST + "\n" +
    "classes: " + document.documentElement.className + "\n" +
    "hidden items: " + document.querySelectorAll("[data-yff-hide]").length + "\n\n" +
    "FILTER:\n" + (aiDebug ? Object.entries(aiDebug).map(([k, v]) => "  " + k + ": " + v).join("\n") : "  (no watch page classified yet)") + "\n\n" +
    "SHORTS LINK CHAINS:\n" + (chains.join("\n") || "(none found)") + "\n\n" +
    "PIVOT:\n" + (pivot.join("\n") || "(none)") + "\n\n" +
    "ELEMENTS:\n" + top
  );
}

function maybeShowDebug() {
  if (!/yff-debug/.test(location.hash)) {
    if (debugEl) { debugEl.remove(); debugEl = null; }
    return;
  }
  if (debugEl) return;
  debugEl = document.createElement("pre");
  debugEl.id = "yff-debug";
  const refresh = () => {
    if (debugEl) debugEl.textContent = debugText() + "\n\n(tap to refresh)";
  };
  debugEl.addEventListener("click", refresh);
  (document.body || document.documentElement).appendChild(debugEl);
  refresh();
  setTimeout(refresh, 2500);
  setTimeout(refresh, 6000);
}

// Guards against "Extension context invalidated" errors (extension
// reloaded/updated while this tab was already open). Fails open instead
// of throwing, so playback just isn't blocked rather than the page
// breaking; a tab refresh picks up the new script.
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

function getWatchTitle() {
  const raw = document.title || "";
  return raw.replace(/ - YouTube$/, "").trim();
}

// Best-effort only — read once alongside the title, no separate wait/retry
// loop of its own.
function getChannelName() {
  const el = document.querySelector(
    "ytd-channel-name yt-formatted-string a, #channel-name a, ytd-video-owner-renderer a, #upload-info ytd-channel-name a, " +
      "ytm-slim-owner-renderer a, ytm-slim-owner-renderer .yt-core-attributed-string, .slim-owner-icon-and-title a"
  );
  const text = el && el.textContent ? el.textContent.trim() : "";
  return text || null;
}

// Best-effort, same as getChannelName: read once alongside the title, no
// separate wait/retry loop. Two sources, in order of preference:
//   1. <meta name="description"> — YouTube sets this from the real video
//      description for SEO, and it's present in the page's initial HTML
//      (no waiting on the watch-page renderer to hydrate), so it's both
//      the most reliable source and the cheapest to read. It's truncated
//      to roughly the first couple of sentences, which is also exactly
//      the right amount of description for classification purposes —
//      more than that just adds tokens without adding signal.
//   2. The on-page description renderer (#description-inline-expander,
//      older layouts' #description), as a fallback if the meta tag is
//      ever missing or empty.
// Either way, truncated to a bounded length before it's ever sent
// anywhere — this is context for a yes/no classification, not content to
// reproduce, and keeping prompts short keeps classification cheap.
const DESCRIPTION_MAX_CHARS = 1000;

function getVideoDescription() {
  const metaEl = document.querySelector('meta[name="description"]');
  const metaText = metaEl && metaEl.content ? metaEl.content.trim() : "";
  if (metaText) return metaText.slice(0, DESCRIPTION_MAX_CHARS);

  const domEl = document.querySelector(
    "ytd-text-inline-expander#description-inline-expander, #description yt-formatted-string, #description-inline-expander"
  );
  const domText = domEl && domEl.textContent ? domEl.textContent.trim() : "";
  return domText ? domText.slice(0, DESCRIPTION_MAX_CHARS) : null;
}

function clearWatchBlock() {
  document.documentElement.classList.remove("yff-watch-blocked");
  if (watchOverlayEl) {
    watchOverlayEl.remove();
    watchOverlayEl = null;
  }
}

// ---------- Creators (block creator @handle / allow creator @handle) ----------
function normHandle(h) {
  let t = String(h || "");
  try { t = decodeURIComponent(t); } catch (e) { /* keep raw */ }
  t = t.replace(/^\/+/, "").replace(/^@+/, "").trim().toLowerCase();
  return t ? "@" + t : null;
}
function creatorAllowed(handle) {
  const h = normHandle(handle);
  return !!h && ((settings.sites.youtube.creatorAllow) || []).indexOf(h) !== -1;
}
function creatorBlockEntry(handle) {
  const h = normHandle(handle);
  if (!h) return null;
  return ((settings.sites.youtube.creatorBlock) || []).find((e) => e.handle === h) || null;
}
// The channel handle of the video on screen, read from the page (fallback when the watch-page fetch has none).
function getChannelHandle() {
  const a = document.querySelector(
    "ytd-video-owner-renderer a[href*='/@'], #owner a[href*='/@'], #upload-info a[href*='/@'], ytd-channel-name a[href*='/@'], " +
      "ytm-slim-owner-renderer a[href*='/@'], .slim-owner-icon-and-title a[href*='/@']"
  );
  const m = a && /\/(@[^/?#]+)/.exec(a.getAttribute("href") || "");
  return m ? normHandle(m[1]) : null;
}

function showWatchBlockOverlay(category, opts) {
  document.documentElement.classList.add("yff-watch-blocked");

  const video = document.querySelector("video");
  if (video) {
    try { video.pause(); } catch (e) { /* ignore */ }
  }

  if (watchOverlayEl) return;
  try { chrome.runtime.sendMessage({ type: "ffs-strike", host: location.hostname, href: location.href }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ }

  // On the desktop watch page the overlay covers just the player. Anywhere
  // else (the mobile site has no such container) it is a full-screen fixed
  // layer, and nothing about the page's own layout is touched.
  const playerBox =
    document.querySelector("#player-container.ytd-watch-flexy") ||
    document.querySelector("#player.ytd-watch-flexy");
  const useFixed = !playerBox || document.documentElement.classList.contains("yff-mobile");
  const container = useFixed ? (document.body || document.documentElement) : playerBox;

  const overlay = document.createElement("div");
  overlay.className = "yff-watch-overlay" + (useFixed ? " yff-watch-overlay-fixed" : "");
  overlay.innerHTML =
    '<div class="yff-watch-overlay-inner">' +
    '<div class="yff-watch-overlay-title">Blocked by Focus Filter Suite</div>' +
    '<div class="yff-watch-overlay-sub" id="yff-watch-msg">This video matched something on your blocked list.</div>' +
    '<div class="yff-watch-overlay-sub" id="yff-watch-rule"></div>' +
    '<button id="yff-watch-back" type="button">Go back</button>' +
    "</div>";

  try {
    if (opts && opts.creator) {
      const c = opts.creator;
      overlay.querySelector("#yff-watch-msg").textContent = c.message ||
        (opts.page ? "The channel " + c.handle + " is blocked." : "This video is by " + c.handle + ", a creator you blocked.");
      overlay.querySelector("#yff-watch-rule").textContent = "Rule: " + c.rule;
      throw new Error("done"); // skip the category notes below
    }
    let notes = settings.sites.youtube.ruleNotes || [];
    if (category) {
      overlay.querySelector("#yff-watch-msg").textContent = "This video matched your blocked category \"" + category + "\"." + (opts && opts.why ? " Why: " + opts.why + "." : "");
      const hit = notes.filter((n) => String(n).toLowerCase().indexOf(String(category).toLowerCase()) !== -1);
      notes = hit; // only the line(s) naming it; none if it came from elsewhere
    } else if (notes.length > 1) {
      notes = []; // couldn't tell which one
    }
    const slot = overlay.querySelector("#yff-watch-rule");
    if (notes.length) slot.textContent = "Rule: " + notes.join("  |  "); else slot.remove();
  } catch (e) { /* no note */ }

  if (!useFixed && window.getComputedStyle(container).position === "static") {
    container.style.position = "relative";
  }
  container.appendChild(overlay);
  watchOverlayEl = overlay;

  overlay.querySelector("#yff-watch-back").addEventListener("click", () => {
    history.back();
  });
}

// ---------- Transcripts ----------
// Fetches the video's transcript (captions) so the classifier can judge what
// the video actually says, not just its title/channel/description. Runs
// same-origin from this content script with the page's own cookies.
//   1. Preferred: YouTube's own "Show transcript" endpoint (youtubei
//      get_transcript), using the parameters embedded in the watch page.
//   2. Fallback: the caption track's timedtext URL (YouTube sometimes
//      returns an empty body for this one without a proof-of-origin token).
// Everything is best-effort: if neither works (no captions, blocked,
// layout changed) the video is simply classified without a transcript.
const TRANSCRIPT_MAX_CHARS = 12000;
const TRANSCRIPT_CHUNKS = 8;
const transcriptCache = new Map(); // videoId -> string | null

function currentVideoId() {
  try { return new URLSearchParams(location.search).get("v"); } catch (e) { return null; }
}

function tidyTranscript(text) {
  return text
    .replace(/\[(music|applause|laughter|cheering|silence)\]/gi, " ")
    .replace(/&amp;#39;|&#39;/g, "'")
    .replace(/&amp;/g, "&")
    .replace(/&quot;/g, '"')
    .replace(/\s+/g, " ")
    .trim();
}

// Long videos: keep the start, the middle and the end rather than only the
// opening minutes, so a video that turns into something else is still seen.
function sampleTranscript(text) {
  if (text.length <= TRANSCRIPT_MAX_CHARS) return text;
  // Evenly spread chunks across the whole video (first one starts at 0, last
  // one ends at the end) so a video that changes subject partway is still seen.
  const n = TRANSCRIPT_CHUNKS;
  const size = Math.floor(TRANSCRIPT_MAX_CHARS / n);
  const parts = [];
  for (let i = 0; i < n; i++) {
    const start = Math.round(((text.length - size) * i) / (n - 1));
    parts.push(text.slice(start, start + size));
  }
  return parts.join(" … ");
}

function collectSnippets(node, out) {
  if (!node || typeof node !== "object") return;
  if (Array.isArray(node)) { node.forEach((n) => collectSnippets(n, out)); return; }
  if (node.transcriptSegmentRenderer) {
    const sn = node.transcriptSegmentRenderer.snippet;
    if (sn) out.push(sn.simpleText || (sn.runs || []).map((r) => r.text || "").join(""));
    return;
  }
  for (const k of Object.keys(node)) collectSnippets(node[k], out);
}

// ---------- Per-video info from the watch page itself ----------
// YouTube navigates between videos without reloading, so the live page's
// <title>, owner link and <meta name="description"> can still describe the
// PREVIOUS video for a while (the meta tag is only set on a full load). So the
// title, channel and description are read from the watch page of this exact
// video id (the same request the transcript needs), which can never belong to
// a different video. The live DOM is only a fallback if this fetch fails.
const watchInfoCache = new Map(); // videoId -> Promise<{html,title,channel,description}|null>

function decodeJsonString(s) {
  try { return JSON.parse('"' + s + '"'); } catch (e) { return null; }
}

function getWatchInfo(videoId) {
  if (!videoId) return Promise.resolve(null);
  if (watchInfoCache.has(videoId)) return watchInfoCache.get(videoId);
  const p = (async () => {
    try {
      const res = await fetch("/watch?v=" + encodeURIComponent(videoId), { credentials: "same-origin" });
      if (!res.ok) return null;
      const html = await res.text();
      const at = html.indexOf('"videoDetails":{');
      const seg = at >= 0 ? html.slice(at, at + 40000) : "";
      const mine = seg.indexOf('"videoId":"' + videoId + '"') >= 0;
      const pick = (re) => { const m = mine ? seg.match(re) : null; return m ? decodeJsonString(m[1]) : null; };
      return {
        html,
        title: pick(/"title":"((?:[^"\\]|\\.)*)"/),
        channel: pick(/"author":"((?:[^"\\]|\\.)*)"/),
        handle: (() => { const m = html.match(/"ownerProfileUrl":"https?:\\?\/\\?\/(?:www\.|m\.)?youtube\.com\\?\/(@[^"\\]+)"/); return m ? normHandle(m[1]) : null; })(),
        description: pick(/"shortDescription":"((?:[^"\\]|\\.)*)"/)
      };
    } catch (e) { return null; }
  })();
  watchInfoCache.set(videoId, p);
  if (watchInfoCache.size > 6) watchInfoCache.delete(watchInfoCache.keys().next().value);
  return p;
}

async function transcriptViaInnertube(html, tr) {
  const params = (html.match(/"getTranscriptEndpoint":\{"params":"([^"]+)"/) || [])[1];
  const key = (html.match(/"INNERTUBE_API_KEY":"([^"]+)"/) || [])[1];
  const version = (html.match(/"INNERTUBE_CONTEXT_CLIENT_VERSION":"([^"]+)"/) || [])[1];
  tr.push("A: params " + (params ? "found" : "MISSING") + ", key " + (key ? "ok" : "MISSING") + ", version " + (version || "MISSING"));
  if (!params || !key || !version) return null;
  // Prefer the page's own full client context (what YouTube's own page sends).
  let context = { client: { clientName: "WEB", clientVersion: version } };
  try {
    const m = html.match(/"INNERTUBE_CONTEXT":(\{.*?\}),"INNERTUBE_CONTEXT_CLIENT_NAME"/);
    if (m) { const full = JSON.parse(m[1]); if (full && full.client) context = full; }
  } catch (e) { /* keep the minimal context */ }
  const res = await fetch("/youtubei/v1/get_transcript?prettyPrint=false&key=" + encodeURIComponent(key), {
    method: "POST",
    credentials: "same-origin",
    headers: {
      "content-type": "application/json",
      "x-youtube-client-name": "1",
      "x-youtube-client-version": version
    },
    body: JSON.stringify({ context, params })
  });
  tr.push("A: HTTP " + res.status);
  if (!res.ok) return null;
  const parts = [];
  collectSnippets(await res.json(), parts);
  tr.push("A: " + parts.length + " segments");
  return parts.length ? parts.join(" ") : null;
}

async function transcriptViaTimedtext(html, tr) {
  const m = html.match(/"captionTracks":(\[.*?\])(?=,"audioTracks"|,"translationLanguages"|,"defaultAudioTrackIndex")/);
  if (!m) { tr.push("B: no captionTracks in page"); return null; }
  let tracks;
  try { tracks = JSON.parse(m[1]); } catch (e) { tr.push("B: captionTracks unparseable"); return null; }
  if (!Array.isArray(tracks) || !tracks.length) { tr.push("B: 0 caption tracks"); return null; }
  const track = tracks.find((t) => /^en/i.test(t.languageCode || "") && t.kind !== "asr") ||
    tracks.find((t) => /^en/i.test(t.languageCode || "")) || tracks[0];
  if (!track || !track.baseUrl) { tr.push("B: track has no url"); return null; }
  const url = new URL(track.baseUrl, location.origin);
  if (url.hostname !== location.hostname) { tr.push("B: track url off-site, skipped"); return null; }
  url.searchParams.set("fmt", "json3");
  const res = await fetch(url.href, { credentials: "same-origin" });
  tr.push("B: " + tracks.length + " tracks, HTTP " + res.status);
  if (!res.ok) return null;
  const body = await res.text();
  tr.push("B: " + body.length + " bytes");
  if (!body) return null;
  let data;
  try { data = JSON.parse(body); } catch (e) { return null; }
  const parts = [];
  (data.events || []).forEach((ev) => (ev.segs || []).forEach((sg) => { if (sg.utf8) parts.push(sg.utf8); }));
  return parts.length ? parts.join(" ") : null;
}

// Strategy C (last resort): let YouTube's own page do the signed request by
// opening its "Show transcript" panel, read the rendered lines, then close it.
// The panel is made invisible while this happens.
const TRANSCRIPT_PANEL = 'ytd-engagement-panel-section-list-renderer[target-id="engagement-panel-searchable-transcript"]';
const SEGMENT_SELECTOR = "ytd-transcript-segment-renderer, transcript-segment-view-model";

function readPanelSegments() {
  const out = [];
  document.querySelectorAll(SEGMENT_SELECTOR).forEach((el) => {
    const t = el.querySelector(".segment-text, span.yt-core-attributed-string");
    const text = (t || el).textContent || "";
    if (text.trim()) out.push(text.trim());
  });
  return out;
}

function findTranscriptButton() {
  const direct = document.querySelector(
    "ytd-video-description-transcript-section-renderer button, button[aria-label='Show transcript'], yt-button-shape button[aria-label*='ranscript']"
  );
  if (direct) return direct;
  return Array.from(document.querySelectorAll("#description button, ytd-structured-description-content-renderer button, ytd-watch-metadata button"))
    .find((b) => /show transcript/i.test(b.textContent || "") || /show transcript/i.test(b.getAttribute("aria-label") || "")) || null;
}

let panelReadBusy = false;
async function transcriptViaPanel(videoId, tr) {
  if (panelReadBusy) { tr.push("C: busy"); return null; }
  if (document.visibilityState !== "visible") { tr.push("C: tab hidden, skipped"); return null; }
  if (currentVideoId() !== videoId) return null;
  const btn = findTranscriptButton();
  tr.push("C: show-transcript button " + (btn ? "found" : "MISSING"));
  if (!btn) return null;
  panelReadBusy = true;
  let style = document.getElementById("yff-transcript-hide");
  if (!style) {
    style = document.createElement("style");
    style.id = "yff-transcript-hide";
    style.textContent = "html.yff-reading-transcript " + TRANSCRIPT_PANEL +
      "{opacity:0!important;pointer-events:none!important;}";
    (document.head || document.documentElement).appendChild(style);
  }
  const wasOpen = !!document.querySelector(TRANSCRIPT_PANEL + '[visibility="ENGAGEMENT_PANEL_VISIBILITY_EXPANDED"]');
  document.documentElement.classList.add("yff-reading-transcript");
  let lines = [];
  try {
    if (!wasOpen) btn.click();
    for (let i = 0; i < 24 && currentVideoId() === videoId; i++) {
      await new Promise((r) => setTimeout(r, 250));
      lines = readPanelSegments();
      if (lines.length >= 5) { await new Promise((r) => setTimeout(r, 400)); lines = readPanelSegments(); break; }
    }
  } finally {
    if (!wasOpen) {
      const close = document.querySelector(TRANSCRIPT_PANEL + " ytd-engagement-panel-title-header-renderer #visibility-button button, " +
        TRANSCRIPT_PANEL + " button[aria-label='Close transcript'], " + TRANSCRIPT_PANEL + " #visibility-button button");
      if (close) { try { close.click(); } catch (e) { /* ignore */ } }
    }
    document.documentElement.classList.remove("yff-reading-transcript");
    panelReadBusy = false;
  }
  tr.push("C: " + lines.length + " lines read");
  return lines.length ? lines.join(" ") : null;
}

async function getTranscript(videoId) {
  if (!videoId) return null;
  if (transcriptCache.has(videoId)) return transcriptCache.get(videoId);
  const tr = [];
  let result = null;
  try {
    const info = await getWatchInfo(videoId);
    const html = info && info.html;
    tr.push("page: " + (html ? html.length + " bytes" : "NOT FETCHED"));
    let raw = null;
    if (html) {
      try { raw = await transcriptViaInnertube(html, tr); } catch (e) { tr.push("A: error " + (e && e.message)); raw = null; }
      if (!raw) { try { raw = await transcriptViaTimedtext(html, tr); } catch (e) { tr.push("B: error " + (e && e.message)); raw = null; } }
    }
    if (!raw) { try { raw = await transcriptViaPanel(videoId, tr); } catch (e) { tr.push("C: error " + (e && e.message)); raw = null; } }
    if (raw) {
      const cleaned = tidyTranscript(raw);
      tr.push("cleaned " + cleaned.length + " chars");
      if (cleaned.length >= 40) result = sampleTranscript(cleaned);
    }
  } catch (e) { tr.push("error " + (e && e.message)); result = null; }
  if (aiDebug && aiDebug["video id"] === videoId) aiDebug["transcript trace"] = tr.join(" | ");
  if (result) {
    transcriptCache.set(videoId, result);
    if (transcriptCache.size > 30) transcriptCache.delete(transcriptCache.keys().next().value);
  }
  return result;
}

function transcriptsEnabled() {
  const t = settings.sites.youtube.toggles;
  return !t || t.useTranscripts !== false;
}

let localAiOn = false;
try { chrome.storage.local.get("ffs_ai_cfg", (o) => { localAiOn = !!(o && o.ffs_ai_cfg && (o.ffs_ai_cfg.provider === "local" || o.ffs_ai_cfg.provider === "localfirst")); }); } catch (e) { /* ignore */ }
let lastClassifiedVideoId = null;

function classifyIfNeeded(attempt) {
  if (!settingsReady) {
    if (attempt < 6) setTimeout(() => classifyIfNeeded(attempt + 1), 500);
    return;
  }
  if (!location.pathname.startsWith("/watch")) {
    // a blocked creator's channel page
    const cm = /^\/(@[^/]+)/.exec(location.pathname);
    const ch = cm ? normHandle(cm[1]) : null;
    const hit = ch && !creatorAllowed(ch) ? creatorBlockEntry(ch) : null;
    if (hit) {
      if (lastClassifiedVideoId !== "ch:" + ch) { lastClassifiedVideoId = "ch:" + ch; clearWatchBlock(); }
      showWatchBlockOverlay(null, { creator: hit, page: true });
      return;
    }
    lastClassifiedVideoId = null;
    clearWatchBlock();
    return;
  }
  const videoId = currentVideoId();
  if (!videoId) {
    if (attempt < 6) setTimeout(() => classifyIfNeeded(attempt + 1), 500);
    return;
  }
  if (videoId === lastClassifiedVideoId) return;

  lastClassifiedVideoId = videoId;
  clearWatchBlock();

  const site = settings.sites.youtube;
  const stillHere = () => location.pathname.startsWith("/watch") && currentVideoId() === videoId;
  aiDebug = {
    "video id": videoId,
    "api key": settings.apiKey ? "set" : (localAiOn ? "not needed (local model)" : "MISSING"),
    categories: (site.blocklist || []).length,
    "transcripts on": transcriptsEnabled(),
    "info source": "fetching…",
    "pass 1 (title/desc)": "waiting…",
    transcript: "not fetched yet",
    "pass 2 (transcript)": "not run"
  };

  getWatchInfo(videoId).then((info) => {
    if (!stillHere()) return;
    let title = info && info.title, channel = info && info.channel, description = info && info.description;
    let source = "this video's watch page";
    if (!title) {
      // Fallback: the live page (may lag right after in-page navigation).
      title = getWatchTitle();
      if (!title || title === "YouTube") {
        if (attempt < 6) { lastClassifiedVideoId = null; setTimeout(() => classifyIfNeeded(attempt + 1), 500); }
        return;
      }
      channel = getChannelName();
      description = getVideoDescription();
      source = "live page (fallback)";
    }
    description = description ? description.slice(0, DESCRIPTION_MAX_CHARS) : null;
    const handle = (info && info.handle) || getChannelHandle();
    aiDebug.handle = handle || "(none found)";
    if (handle && creatorAllowed(handle)) { aiDebug["pass 1 (title/desc)"] = "skipped: allowed creator " + handle; return; }
    const cHit = handle ? creatorBlockEntry(handle) : null;
    if (cHit) { showWatchBlockOverlay(null, { creator: cHit }); return; }
    aiDebug.title = String(title).slice(0, 80);
    aiDebug.channel = channel || "(none found)";
    aiDebug["description chars"] = description ? description.length : 0;
    aiDebug["info source"] = source;

    safeSendMessage(
      {
        type: "ffs-classify-youtube",
        title,
        channel,
        description,
        transcript: null,
        blocklist: site.blocklist,
        allowed: site.allowTopics || [],
        filters: site.checkFilters || null,
        handle: handle || null,
        apiKey: settings.apiKey
      },
      (response) => {
        if (!stillHere()) return;
        aiDebug["pass 1 (title/desc)"] = response
          ? (response.blocked === true ? "BLOCKED" : "not blocked" + (response.error ? " — API ERROR: " + response.error : ""))
          : "no response (check API key / extension reload)";
        aiDebug["pass 1 reply"] = (response && response.reply) || "(cached or none)";
        if (response && response.blocked === true) {
          showWatchBlockOverlay(response.category, { why: response.why });
          return;
        }
        // Not blocked on title/channel/description alone: take a second look
        // at what the video actually says. The first check is instant; this
        // one waits on the transcript, so a clear title match is never delayed.
        if (!transcriptsEnabled() || !(settings.apiKey || localAiOn || Object.values(site.checkFilters || {}).some((f) => f.fallback && f.fallback.length)) || !(site.blocklist || []).length) return;
        getTranscript(videoId).then((transcript) => {
          aiDebug.transcript = transcript ? transcript.length + " chars sent" : "NONE (no captions or fetch failed)";
          aiDebug["pass 2 (transcript)"] = transcript ? "waiting…" : "skipped";
          if (!transcript) return;
          if (!stillHere()) return;
          safeSendMessage(
            {
              type: "ffs-classify-youtube",
              title,
              channel,
              description,
              transcript,
              blocklist: site.blocklist,
              allowed: site.allowTopics || [],
              filters: site.checkFilters || null,
              handle: handle || null,
              apiKey: settings.apiKey
            },
            (second) => {
              if (!stillHere()) return;
              aiDebug["pass 2 (transcript)"] = second
                ? (second.blocked === true ? "BLOCKED" : "not blocked" + (second.error ? " — API ERROR: " + second.error : ""))
                : "no response";
              aiDebug["pass 2 reply"] = (second && second.reply) || "(cached or none)";
              if (second && second.blocked === true) showWatchBlockOverlay(second.category, { why: second.why });
            }
          );
        });
      }
    );
  });
}

function onNewPage() {
  if (!isShortsPath(location.pathname)) lastNonShortsUrl = location.href;
  applyToggleClasses();
  maybeShowDebug();
  if (leaveShortsIfPresent()) return;
  sweepShorts();
  classifyIfNeeded(0);
}

// Show the correct state from the very first paint (everything defaults to
// blocking), then correct it once the saved settings have loaded.
applyToggleClasses();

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
    if (area === "local" && changes.ffs_ai_cfg) {
      localAiOn = !!(changes.ffs_ai_cfg.newValue && (changes.ffs_ai_cfg.newValue.provider === "local" || changes.ffs_ai_cfg.newValue.provider === "localfirst"));
      lastClassifiedVideoId = null;
      onNewPage();
      return;
    }
    if (area !== "sync") return;
    for (const key of Object.keys(changes)) {
      settings[key] = changes[key].newValue;
    }
    if (changes.sites) ffsRawSites = changes.sites.newValue;
    ffsReapplyRules();
    if (changes.sites || changes.apiKey) lastClassifiedVideoId = null; // re-check the current video (cached verdicts are free)
    onNewPage();
  });
} catch (err) {
  // Extension context already invalid at load — nothing to do; a page
  // refresh will pick up the new script.
}

// In-page navigation. The desktop site announces it with yt-navigate-finish
// and the mobile site with state-navigateend; nav-bridge.js reports history
// changes from the page itself; and a cheap URL comparison is the safety net
// for anything that slips past all three.
["yt-navigate-finish", "state-navigateend", "ffs-navigate"].forEach((name) => {
  document.addEventListener(name, onNewPage);
});
window.addEventListener("hashchange", onNewPage);
window.addEventListener("pageshow", onNewPage);

let lastKnownHref = location.href;
setInterval(() => {
  if (location.href !== lastKnownHref) {
    lastKnownHref = location.href;
    onNewPage();
  }
}, 300);

// Time conditions (`when 09:00-17:00`, `when weekdays`, usage…) change on their own,
// so re-check every 15 seconds and re-run the page logic only if something changed.
setInterval(() => {
  if (typeof FFSApply === "undefined") return;
  FFSApply.loadUsage(() => { if (ffsReapplyRules()) onNewPage(); });
}, 15000);
