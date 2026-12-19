// rules-text.js — the written rule language (Plucky-style), parsed into rules.
// Split into: rules-text.js (language + evaluate, this file), rules-explain.js, rules-edits.js, rules-sync.js.
// Needs limits-core.js (FFSLimits) loaded first; evaluate() also needs
// rules-core.js (FFSRules.matches) and quiet-core.js.
//
// One rule per line:      ACTION  WHAT…  [when CONDITION]      # comment
//
//   allow / block / unallow / unblock   WHAT = websites, or `everything` / `otherwise`
//   limit    SITE  DURATION             e.g.  limit instagram.com/reels 30m
//   check    CATEGORY, …  [on SITES]    e.g.  check gambling, "adult content" when downtime
//   hide     FEATURE  [when …]          e.g.  hide shorts when weekdays
//   uncheck  CATEGORY, …  [on SITES] [when …]   cancels a check (an exception)
//   unhide   FEATURE  [when …]          cancels a hide (an exception)
//   downtime CONDITION                  defines when `downtime` is true
//   define   NAME = CONDITION           a named condition to use after `when`
//   limit    SITE DURATION [when …]     a daily time allowance
//   lock     when CONDITION             while true, loosening edits can't be started
//   block …  message "Back to work"     custom text on the block screen
//   … any line may end with   delay 2h  (how long loosening that line waits)
//
// when CONDITION: on 2026-11-28 · from 2026-12-20 to 2027-01-03 · until 2026-12-31 · device phone|desktop · 09:00-17:00 · weekdays · weekends · mon,tue · downtime ·
//   usage SITE over 20m · host SITE · combined with and / or / not / ( ).
//   Two atoms side by side mean "and".
//
// Which rule wins: the MOST SPECIFIC website beats a broader one (each extra
// subdomain or path part adds specificity; a rule with no website, or
// `otherwise`, is the least specific). `unblock` / `unallow` cancel a `block` /
// `allow` of the same or broader scope. At equal specificity, block beats allow.
// Listed by several content-script entries: parsed once per page, then reused.
var FFSRulesText = (typeof FFSRulesText !== "undefined" && FFSRulesText) || (function () {
  "use strict";

  var L = (typeof FFSLimits !== "undefined" ? FFSLimits : null);
  var ACTIONS = ["allow", "block", "unallow", "unblock", "limit", "check", "uncheck", "hide", "unhide", "downtime", "define", "use", "lock", "ai", "friction", "scroll", "goal", "ask", "intent"];
  var RESERVED = ["when", "and", "or", "not", "over", "delay", "message", "on", "everything", "otherwise", "weekdays", "weekends", "daily", "downtime", "sleep", "usage", "host", "site", "url", "device", "from", "until", "to", "search", "per", "week", "weekly", "day", "strikes", "any", "friction", "words", "instant", "fallback", "except", "dry", "screens", "visit", "hour", "under", "clean", "days", "prefilter", "budget", "ai-budget-out", "phone", "desktop", "sun", "mon", "tue", "wed", "thu", "fri", "sat"].concat(ACTIONS);
  var DAY_WORDS = { sun: 0, mon: 1, tue: 2, wed: 3, thu: 4, fri: 5, sat: 6 };
  var HIDE_FEATURES = {
    shorts: "youtube.blockShorts", "youtube-home": "youtube.blockHomepage", "youtube-sidebar": "youtube.blockSidebar",
    "youtube-comments": "youtube.blockComments", "youtube-previews": "youtube.blockPreviews",
    "reddit-home": "reddit.blockHomepage", "reddit-subreddits": "reddit.blockSubredditFeed", "reddit-sidebar": "reddit.blockSidebar",
    reels: "instagram.blockReels", "instagram-home": "instagram.blockHomeFeed", explore: "instagram.blockExplore",
    "instagram-stories": "instagram.blockStories", "snapchat-stories": "snapchat.blockStories", spotlight: "snapchat.blockSpotlight"
  };

  function fail(msg) { var e = new Error(msg); e.isRuleError = true; throw e; }

  // ---------- tokens ----------

  function stripComment(line) {
    var inQ = false;
    for (var i = 0; i < line.length; i++) {
      var ch = line[i];
      if (ch === '"') inQ = !inQ;
      else if (ch === "#" && !inQ) return line.slice(0, i);
    }
    return line;
  }

  function tokenize(line) {
    var out = [];
    var re = /"[^"]*"|[()]|[^\s()]+/g, m;
    while ((m = re.exec(line))) out.push(m[0]);
    return out;
  }

  function unquote(t) { return /^".*"$/.test(t) ? t.slice(1, -1) : t; }

  // ---------- one rule language (SUITE-SPEC.md §9) ----------
  // The Pixel app's grammar is the reference. What a browser can do is done: Pixel's app words for websites
  // (instagram, snapchat, instagram/reels …) become those websites. What it can't do (app categories, package names,
  // Wi-Fi or place conditions, sessions, mute, protect …) is kept and shown as "not on this device": the line is
  // never refused, so a rules file from another device always loads, and it is never enforced here.
  var PX_APPS = { instagram: "instagram.com", snapchat: "snapchat.com" };
  var PX_SECTIONS = { "instagram/reels": "instagram.com/reels", "instagram/explore": "instagram.com/explore", "instagram/stories": "instagram.com/stories", "snapchat/spotlight": "snapchat.com/spotlight" };
  var PX_ONLY_SECTIONS = { "instagram/home": 1, "snapchat/stories": 1, "snapchat/public": 1 };
  var PX_ONLY_ACTIONS = { session: "named focus sessions", pause: "a wait before an app opens", mute: "muting an app's notifications", require: "requiring a browser", open: "opening Instagram on Messages", protect: "uninstall protection", keepalive: "keeping an app running" };
  var PX_ONLY_HIDE = { "public-stories": 1 };
  var PX_CONDS = { wifi: "Wi-Fi conditions", near: "place conditions", charging: "charging", driving: "driving", calendar: "calendar conditions", bluetooth: "Bluetooth conditions", focus: "focus-session conditions", app: "app conditions" };
  var WEB_END = /^(com|net|org|io|dev|co|uk|us|de|fr|me|tv|ai|edu|gov|info|biz|ly|gg|so|to|xyz|ca|au|in|jp|nl|es|it|ch|se|no|fi|pl|br|ru|cn|eu|be|at|nz|ie|dk|cz|pt|gr|kr|tw|hk|sg|mx|ar|za|fm|am|im|is|sh|cc|ws|la|news|blog|site|online|store|shop|page|link|club)$/;
  // com.reddit.frontpage is an Android package, not a website: it starts with a top-level domain and doesn't end in one
  function isPackageName(s) {
    var parts = String(s).toLowerCase().split(".");
    return parts.length >= 3 && /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$/.test(String(s).toLowerCase()) &&
      /^(com|org|net|io|app|de|me|tv|co|dev|uk|fr|ch|nl|se|au|br|jp|cn|ru|in|it|es|ai|us|ca|eu|info)$/.test(parts[0]) && !WEB_END.test(parts[parts.length - 1]);
  }
  var FOREIGN = null; // the "not on this device" notes of the line being read
  // FOREIGN_T: the notes that came from a target word only (an app in a list of sites), not a condition or action
  var FOREIGN_T = null;
  function foreign(note, fromTarget) { if (FOREIGN && FOREIGN.indexOf(note) === -1) { FOREIGN.push(note); if (fromTarget && FOREIGN_T) FOREIGN_T.push(note); } }
  var FOREIGN_SITE = "app.not-on-this-device.invalid";
  // `strikes 3 in 1h` (the Mac's form) names no site: it is the rule's own, put in by parseLine
  var SELF_SITE = "@self";
  function hasSelf(c) {
    if (!c || typeof c !== "object") return false;
    if (c.strikes && c.strikes.site === SELF_SITE) return true;
    return (c.all || c.any || []).some(hasSelf) || hasSelf(c.not);
  }
  function withSite(c, site) {
    if (!c || typeof c !== "object") return c;
    var o = Object.assign({}, c);
    if (c.strikes && c.strikes.site === SELF_SITE) o.strikes = Object.assign({}, c.strikes, { site: site });
    if (c.all) o.all = c.all.map(function (x) { return withSite(x, site); });
    if (c.any) o.any = c.any.map(function (x) { return withSite(x, site); });
    if (c.not) o.not = withSite(c.not, site);
    return o;
  }
  // a target word -> the website text to read (the Pixel's words mapped), or FOREIGN_SITE with a note
  function toWeb(piece) {
    var t = String(piece), low = t.toLowerCase();
    if (/^".*"$/.test(t)) { foreign("app categories (" + t + ")", true); return FOREIGN_SITE; }
    if (low.indexOf("app:") === 0 && t.length > 4) { var inner = low.slice(4); if (PX_APPS[inner]) return PX_APPS[inner]; foreign("apps (" + t + ")", true); return FOREIGN_SITE; }
    if (PX_SECTIONS[low]) return PX_SECTIONS[low];
    if (PX_APPS[low]) return PX_APPS[low];
    if (PX_ONLY_SECTIONS[low]) { foreign("the " + low + " section of the app", true); return FOREIGN_SITE; }
    if (isPackageName(low)) { foreign("apps (" + t + ")", true); return FOREIGN_SITE; }
    return t;
  }
  function normTarget(piece) { return L.normalizeTarget(toWeb(piece)); }
  // conditions this browser can't see, anywhere inside a condition (a `define` may hold one)
  function foreignIn(c) {
    if (!c || typeof c !== "object") return;
    if (c.foreign) foreign(c.foreign);
    if (c.not) foreignIn(c.not);
    ["all", "any"].forEach(function (k) { if (c[k]) c[k].forEach(foreignIn); });
  }

  // "30m" "1h" "1h30m" "90" -> minutes (null if not a duration)
  function parseDuration(t, maxMin) {
    var s = String(t || "").toLowerCase();
    var n;
    if (/^\d+$/.test(s)) n = Number(s);
    else {
      var m = /^(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m)?$/.exec(s);
      if (!m || (!m[1] && !m[2] && !m[3])) return null;
      n = Number(m[1] || 0) * 1440 + Number(m[2] || 0) * 60 + Number(m[3] || 0);
    }
    if (maxMin) return n < 1 ? L.normalizeMinutes(n) : Math.min(n, maxMin);
    return L.normalizeMinutes(n);
  }
  var WEEK_MAX_MIN = 7 * 24 * 60;

  function parseTime(t) { return /^\d{1,2}:\d{2}-\d{1,2}:\d{2}$/.test(t); }

  // ---------- websites ----------

  function parseSites(tokens, what) {
    var out = [];
    tokens.forEach(function (tok) {
      var low = tok.toLowerCase();
      if (low === "host" || low === "site" || low === "url" || low === "app" || low === ",") return;
      if (/^".*"$/.test(tok)) { out.push(L.normalizeTarget(toWeb(tok))); return; }
      tok.split(",").forEach(function (piece) {
        if (!piece) return;
        var t = normTarget(piece);
        if (!t) fail('"' + piece + '" isn\'t a website address (try reddit.com or instagram.com/reels).');
        out.push(t);
      });
    });
    if (out.length === 0) fail(what + " needs at least one website.");
    return out;
  }

  // ---------- when ----------

  function parseWhen(tokens, defs) {
    var pos = 0;
    function peek() { return tokens[pos] === undefined ? null : tokens[pos].toLowerCase(); }
    function parseOr() {
      var parts = [parseAnd()];
      while (peek() === "or") { pos++; parts.push(parseAnd()); }
      return parts.length === 1 ? parts[0] : { any: parts };
    }
    function startsAtom() {
      var p = peek();
      return p !== null && p !== "or" && p !== ")" ;
    }
    function parseAnd() {
      var parts = [parseNot()];
      for (;;) {
        if (peek() === "and") { pos++; parts.push(parseNot()); continue; }
        if (startsAtom()) { parts.push(parseNot()); continue; }
        break;
      }
      return parts.length === 1 ? parts[0] : { all: parts };
    }
    function parseNot() {
      if (peek() === "not") { pos++; return { not: parseNot() }; }
      return parseAtom();
    }
    function parseAtom() {
      var raw = tokens[pos];
      var p = peek();
      if (p === null) fail("The condition after `when` is incomplete.");
      if (p === "(") {
        pos++;
        var c = parseOr();
        if (peek() !== ")") fail("Missing a closing bracket in the condition.");
        pos++;
        return c;
      }
      if (parseTime(p)) {
        pos++;
        var a = p.split("-");
        var okHM = function (x) { var m = /^(\d{1,2}):(\d{2})$/.exec(x); return !!m && Number(m[1]) <= 23 && Number(m[2]) <= 59; };
        if (!okHM(a[0]) || !okHM(a[1])) fail('"' + raw + '" isn\'t a valid time range (use 09:00-17:00).');
        if (FFSQuiet.minutesOf(a[0]) === FFSQuiet.minutesOf(a[1])) fail('"' + raw + '" starts and ends at the same time.');
        return { time: { from: a[0], to: a[1] } };
      }
      if (defs && Object.prototype.hasOwnProperty.call(defs, p)) {
        pos++;
        defs[p].forEach(foreignIn);
        return defs[p].length === 1 ? defs[p][0] : { any: defs[p].slice() };
      }
      if (p === "weekdays") { pos++; return { time: { days: [1, 2, 3, 4, 5] } }; }
      if (p === "weekends") { pos++; return { time: { days: [0, 6] } }; }
      if (p === "daily") { pos++; return { always: true }; }
      if (/^(sun|mon|tue|wed|thu|fri|sat)(,(sun|mon|tue|wed|thu|fri|sat))*$/.test(p)) {
        pos++;
        return { time: { days: p.split(",").map(function (d) { return DAY_WORDS[d]; }) } };
      }
      if (p === "on" || p === "from" || p === "until") {
        pos++;
        var dTok = tokens[pos++];
        // `until 2026-12-20T18:00` (the Pixel's form): here the lock lasts to the end of that day, which is stricter
        if (p === "until" && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(String(dTok || ""))) dTok = String(dTok).slice(0, 10);
        var d1 = parseDateTok(dTok, p);
        if (p === "on") return { date: { from: d1, to: d1 } };
        if (p === "until") return { date: { to: d1 } };
        if ((tokens[pos] || "").toLowerCase() === "to") {
          pos++;
          var d2 = parseDateTok(tokens[pos++], "to");
          if (d2 < d1) fail("The end date " + d2 + " is before the start date " + d1 + ".");
          return { date: { from: d1, to: d2 } };
        }
        return { date: { from: d1 } };
      }
      if (p === "downtime" || p === "sleep") { pos++; return { sleep: "active" }; }
      if (p === "ai-budget-out") { pos++; return { aiOut: true }; }
      if (p === "usage") {
        pos++;
        var siteTok = tokens[pos++];
        if (!siteTok) fail("`usage` needs a website, e.g. usage instagram.com/reels over 20m.");
        var t = normTarget(siteTok);
        if (!t) fail('"' + siteTok + '" isn\'t a website address.');
        if ((tokens[pos] || "").toLowerCase() !== "over") fail("`usage " + siteTok + "` needs `over` and a time, e.g. over 20m.");
        pos++;
        var uPer = null;
        var uTok = (tokens[pos + 1] || "").toLowerCase();
        if (uTok === "weekly") uPer = "week";
        else if (uTok === "per" && ["week", "day"].indexOf((tokens[pos + 2] || "").toLowerCase()) !== -1) uPer = (tokens[pos + 2] || "").toLowerCase();
        var mins = parseDuration(tokens[pos], uPer === "week" ? WEEK_MAX_MIN : 0);
        if (mins === null) fail('"' + (tokens[pos] || "") + '" isn\'t a time (use 20m or 1h).');
        pos++;
        if (uTok === "weekly") pos++;
        else if (uTok === "per" && uPer) pos += 2;
        var uc = { site: t.domain + t.path, over: mins };
        if (uPer === "week") uc.period = "week";
        return { usage: uc };
      }
      if (p === "strikes") {
        // strikes SITE N [per week]: true once a block screen has been shown N or more times for SITE today (or this week)
        pos++;
        var sTok = tokens[pos++];
        if (!sTok) fail("`strikes` needs a website and a count, e.g. strikes reddit.com 3.");
        if (/^\d+$/.test(sTok)) {
          // the Mac's form: `strikes 3 [in 1h]` counts the rule's own site (filled in by parseLine). Here a count
          // inside one hour holds for the rest of the day, so it only ever blocks longer than the Mac's rolling hour.
          var mN = Number(sTok);
          if (mN < 1 || mN > 50) fail("`strikes` needs a number of attempts from 1 to 50, e.g. strikes 3 in 1h.");
          var mWin = 60;
          if ((tokens[pos] || "").toLowerCase() === "in") {
            pos++;
            var mw = parseDuration(tokens[pos++]);
            if (!mw || mw > 1440) fail("`strikes " + mN + " in` needs a time up to 24h, e.g. strikes " + mN + " in 1h.");
            mWin = mw;
          }
          if (mWin !== 60) { foreign("counting tries over " + (typeof FFSFormat !== "undefined" ? FFSFormat.mins(mWin) : mWin + " m")); return { foreign: "strikes" }; }
          return { strikes: { site: SELF_SITE, n: mN, period: "hour" } };
        }
        var sSite;
        if (/^(any|everything)$/i.test(sTok)) sSite = "*";
        else {
          var stt = normTarget(sTok);
          if (!stt) fail('"' + sTok + '" isn\'t a website address.');
          if (stt.path) fail("`strikes` counts a whole site, e.g. strikes " + stt.domain + " 3.");
          sSite = stt.domain;
        }
        if ((tokens[pos] || "").toLowerCase() === "over") pos++; // the Pixel writes strikes instagram over 5
        var sN = tokens[pos++];
        if (!/^\d+$/.test(sN || "") || Number(sN) < 1 || Number(sN) > 1000) fail("`strikes " + sTok + "` needs a count from 1 to 1000, e.g. strikes " + sTok + " 3.");
        var sc = { site: sSite, n: Number(sN) };
        var sT = (tokens[pos] || "").toLowerCase();
        if (sT === "weekly") { sc.period = "week"; pos++; }
        else if (sT === "per" && ["week", "day", "hour"].indexOf((tokens[pos + 1] || "").toLowerCase()) !== -1) { var spp = (tokens[pos + 1] || "").toLowerCase(); if (spp === "week" || spp === "hour") sc.period = spp; pos += 2; }
        return { strikes: sc };
      }
      if (p === "device") {
        pos++;
        var dv = (tokens[pos++] || "").toLowerCase();
        if (dv === "mobile" || dv === "android") dv = "phone";
        if (dv !== "phone" && dv !== "desktop") fail("`device` needs phone or desktop, e.g. when device phone.");
        return { device: dv };
      }
      if (p === "host" || p === "site") {
        pos++;
        var s2 = tokens[pos++];
        var t2 = s2 && normTarget(s2);
        if (!t2) fail('"' + (s2 || "") + '" isn\'t a website address.');
        return { site: t2.domain + t2.path };
      }
      if (PX_CONDS[p]) {
        // Pixel conditions this browser can't see: read them properly, then mark the line "not on this device"
        pos++;
        var nx = tokens[pos];
        if (p === "wifi" || p === "bluetooth") {
          if (!nx || !unquote(nx).trim() || unquote(nx).length > 40) fail("`" + p + "` needs a name, e.g. " + p + ' "Home".');
          pos++;
        } else if (p === "near") {
          if (!/^-?\d{1,3}(\.\d+)?,-?\d{1,3}(\.\d+)?$/.test(nx || "")) fail("`near` needs a place and a distance, e.g. near 51.5007,-0.1246 200m.");
          if (!/^\d{1,5}(m|km)$/i.test(tokens[pos + 1] || "")) fail("`near " + nx + "` needs a distance, e.g. 200m or 2km.");
          pos += 2;
        } else if (p === "calendar") {
          if (nx && /^".*"$/.test(nx)) pos++;
        } else if (p === "focus") {
          if (nx && /^[a-z][a-z0-9_-]*$/i.test(nx) && ["and", "or", "not"].indexOf(nx.toLowerCase()) === -1) pos++;
        } else if (p === "app") {
          if (!nx) fail("`app` needs an app or category, e.g. app \"games\".");
          pos++;
          normTarget(nx);
        }
        foreign(PX_CONDS[p]);
        return { foreign: PX_CONDS[p] };
      }
      fail('I don\'t understand "' + raw + '" in the condition. See the manual for what `when` accepts (or define a name with: define ' + String(raw).replace(/[^a-z0-9_-]/gi, "") + ' = …).');
    }
    var c = parseOr();
    if (pos < tokens.length) fail('Unexpected "' + tokens[pos] + '" in the condition.');
    return c;
  }

  // YYYY-MM-DD (a real calendar date) -> the same string, else fails
  function parseDateTok(t, word) {
    var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(t || ""));
    var d = m && new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
    if (!m || d.getFullYear() !== Number(m[1]) || d.getMonth() !== Number(m[2]) - 1 || d.getDate() !== Number(m[3])) {
      fail("`" + word + "` needs a date like 2026-11-28 (year-month-day)" + (t ? ', not "' + t + '".' : "."));
    }
    return m[0];
  }

  // ---------- one line ----------

  // "2h" "90m" "1h30m" "0" -> minutes, 0 allowed (null if not a duration)
  function parseDelayDuration(t) {
    var s = String(t || "").toLowerCase();
    if (/^\d+$/.test(s)) return Number(s);
    var m = /^(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m)?$/.exec(s);
    if (!m || (!m[1] && !m[2] && !m[3])) return null;
    return Number(m[1] || 0) * 1440 + Number(m[2] || 0) * 60 + Number(m[3] || 0);
  }

  function readCategories(head, what) {
    var onIdx = -1;
    for (var j = 0; j < head.length; j++) { if (head[j].toLowerCase() === "on") { onIdx = j; break; } }
    var catToks = head.slice(0, onIdx === -1 ? head.length : onIdx);
    var cats = [];
    catToks.forEach(function (t) {
      unquote(t).split(",").forEach(function (c) { c = c.trim(); if (c) cats.push(c); });
    });
    if (cats.length === 0) fail("`" + what + "` needs at least one " + (/search/.test(what) ? "word or phrase, e.g. " + what + ' football, "premier league".' : "category, e.g. " + what + " gambling, adult."));
    return { cats: cats, targets: onIdx === -1 ? null : parseSites(head.slice(onIdx + 1), what + " … on") };
  }

  // A tagged line only applies while its group is on: some `use NAME …` condition holds (no `use` = off).
  function gateWhen(when, group, defs) {
    var g = defs && defs["@group:" + group];
    var gc = g && g.length ? (g.length === 1 ? g[0] : { any: g.slice() }) : { not: { always: true } };
    return when ? { all: [gc, when] } : gc;
  }

  // defs: { name: [condition, …] } from buildDefs(), or null.
  // -> { kind:"blank"|"comment" } | { kind:"rule", rule } | { kind:"define", name, when } | { kind:"error", error }
  function parseLine(text, defs) {
    var outer = FOREIGN, outerT = FOREIGN_T;
    FOREIGN = []; FOREIGN_T = [];
    try {
      var r = parseOne(text, defs);
      if (r.kind === "rule" && hasSelf(r.rule.when)) {
        var tg = Array.isArray(r.rule.targets) ? r.rule.targets : [];
        if (tg.length === 1 && tg[0].domain && !tg[0].path) r.rule.when = withSite(r.rule.when, tg[0].domain);
        else foreign("counting tries for anything but one whole website");
      }
      if (r.kind === "rule" && r.rule.quietNote && !FOREIGN.length) r.note = r.rule.quietNote;
      if (r.kind === "rule" && r.rule.session) { if (FOREIGN.length) r.note = "Apps in this session are for your other devices: " + FOREIGN.join(", ") + "."; return r; }
      if (!FOREIGN.length || r.kind === "error") return r;
      var note = "Not on this device: " + FOREIGN.join(", ") + ".";
      if (r.kind === "define") { r.note = note; return r; }
      // `block x.com, app:com.foo`: the websites are enforced here, the apps are only noted
      if (r.kind === "rule" && FOREIGN_T.length === FOREIGN.length && Array.isArray(r.rule.targets)) {
        var web = r.rule.targets.filter(function (t) { return JSON.stringify(t).indexOf(FOREIGN_SITE) === -1; });
        if (web.length && web.length < r.rule.targets.length) { r.rule.targets = web; r.note = note; return r; }
      }
      var rl = r.rule || {};
      // kept, shown, never enforced here; it still waits like any line when it loosens (rules-edits.js)
      return { kind: "foreign", text: String(text).trim(), action: rl.originalAction || rl.action || r.kind, delayMin: rl.delayMin != null ? rl.delayMin : (r.delayMin != null ? r.delayMin : null), friction: rl.friction || 0, note: note };
    } finally { FOREIGN = outer; FOREIGN_T = outerT; }
  }
  function parseOne(text, defs) {
    var trimmed = String(text == null ? "" : text).trim();
    if (!trimmed) return { kind: "blank" };
    if (trimmed[0] === "#") return { kind: "comment" };
    try {
      var tokens = tokenize(stripComment(trimmed));
      if (tokens.length === 0) return { kind: "blank" };
      // an optional group tag in front:  [exams] block youtube.com
      var group = null;
      var gm = /^\[([a-z][a-z0-9_-]*)\]$/i.exec(tokens[0]);
      if (gm) {
        group = gm[1].toLowerCase();
        tokens = tokens.slice(1);
        if (tokens.length === 0) fail("Put a rule after [" + group + "], e.g. [" + group + "] block reddit.com");
      }
      var action = tokens[0].toLowerCase();
      // The Mac's `quiet 23:00-07:00 daily [nolock] [nopause]`: a `lock` here (loosening can't be started) that also
      // pauses waiting changes; `nolock` keeps only the pause, `nopause` only the lock. Both only ever hold things back.
      var quiet = null;
      if (action === "quiet") {
        quiet = { lock: true, pause: true };
        tokens = tokens.filter(function (t, i) {
          var lw = t.toLowerCase();
          if (i > 0 && lw === "nolock") { quiet.lock = false; return false; }
          if (i > 0 && lw === "nopause") { quiet.pause = false; return false; }
          return !(i === 1 && lw === "when");
        });
        if (tokens.length < 2) fail("`quiet` needs times, e.g. quiet 23:00-07:00 daily");
        if (!quiet.lock && !quiet.pause) fail("`nolock nopause` together would do nothing. Leave one of them out.");
        tokens[0] = "lock"; action = "lock";
      }
      if (group && (action === "define" || action === "use")) fail("`" + action + "` lines can't be put in a group.");
      if (ACTIONS.indexOf(action) === -1 && !PX_ONLY_ACTIONS[action]) fail('Unknown action "' + tokens[0] + '". Start a rule with ' + ACTIONS.slice(0, -1).join(", ") + " or define.");
      // `intent` is the name all three apps use for the "what are you here for?" prompt; `ask` still works.
      if (action === "intent") action = "ask";
      // `lock 22:00-07:00` and `lock until 2026-12-20` are short for `lock when …`
      if (action === "lock" && tokens.length > 1 && tokens[1].toLowerCase() !== "when") tokens = [tokens[0], "when"].concat(tokens.slice(1));
      var lockPause = !!(quiet && quiet.pause);

      if (action === "define") {
        var name = (tokens[1] || "").toLowerCase();
        if (!/^[a-z][a-z0-9_-]*$/.test(name)) fail("Write it as: define work = 09:00-17:00 weekdays");
        if (RESERVED.indexOf(name) !== -1) fail('"' + name + '" is already a word in the language; pick another name.');
        if (tokens[2] !== "=") fail("Write it as: define " + name + " = 09:00-17:00 weekdays");
        if (tokens.length < 4) fail("`define " + name + " =` needs a condition after it.");
        if (tokens.some(function (t) { return t.toLowerCase() === "delay"; })) fail("`define` lines don't take a delay.");
        return { kind: "define", name: name, when: parseWhen(tokens.slice(3), defs), text: trimmed };
      }

      // optional trailing clauses, in any order: delay 2h, priority 5, trial 2h (or trial until 2026-12-10T20:00)
      var delayMin = null, priority = 0, trialMin = null, expires = null, seenClause = {};
      var frictionMin = null, wordsSrc = null, prefilter = false, instantSrc = null, dryRun = false, fallback = null;
      for (;;) {
        var tn = tokens.length;
        var lastTok = tn >= 2 ? tokens[tn - 1].toLowerCase() : "";
        // bare flags at the end of the line:  friction   prefilter
        if (lastTok === "pause" && action === "lock" && !lockPause) { lockPause = true; tokens = tokens.slice(0, tn - 1); continue; }
        // `block everything … strict` (the Pixel app's word; here every block is already strict)
        if (lastTok === "strict" && action === "block" && /^(everything|otherwise)$/i.test(tokens[1] || "")) { tokens = tokens.slice(0, tn - 1); continue; }
        if (lastTok === "friction" && !seenClause.friction) { frictionMin = 5; seenClause.friction = true; tokens = tokens.slice(0, tn - 1); continue; }
        if (lastTok === "dry" && !seenClause.dry) { dryRun = true; seenClause.dry = true; tokens = tokens.slice(0, tn - 1); continue; }
        if (lastTok === "prefilter" && !seenClause.prefilter) { prefilter = true; seenClause.prefilter = true; tokens = tokens.slice(0, tn - 1); continue; }
        if (tn >= 3 && tokens[tn - 2].toLowerCase() === "words" && !seenClause.words) {
          if (!/^".*"$/.test(tokens[tn - 1])) fail('Put the words in quotes, e.g. words "arsenal|chelsea|goal".');
          wordsSrc = unquote(tokens[tn - 1]);
          seenClause.words = true; tokens = tokens.slice(0, tn - 2); continue;
        }
        // `fallback "football|arsenal" 3`: only used when no AI can answer. 3 = mentions needed in the body text.
        var fbAt = tn >= 3 && tokens[tn - 2].toLowerCase() === "fallback" ? tn - 2 : tn >= 4 && tokens[tn - 3].toLowerCase() === "fallback" && /^\d+$/.test(tokens[tn - 1]) ? tn - 3 : -1;
        if (fbAt !== -1 && !fallback) {
          if (!/^".*"$/.test(tokens[fbAt + 1])) fail('Put the words in quotes, e.g. fallback "football|premier league" 3.');
          var fbWords = unquote(tokens[fbAt + 1]).split(/[|,]/).map(function (w) { return w.trim().toLowerCase(); }).filter(Boolean);
          var fbCount = fbAt === tn - 3 ? parseInt(tokens[tn - 1], 10) : 3;
          if (!fbWords.length || fbWords.join("|").length > 300) fail('`fallback` needs some words (300 characters at most), e.g. fallback "football|premier league" 3.');
          if (fbCount < 1 || fbCount > 100) fail("The number after `fallback` words is how many mentions it takes, from 1 to 100.");
          fallback = { words: fbWords, count: fbCount };
          tokens = tokens.slice(0, fbAt); continue;
        }
        if (tn >= 3 && tokens[tn - 2].toLowerCase() === "instant" && !seenClause.instant) {
          if (!/^".*"$/.test(tokens[tn - 1])) fail('Put the words in quotes, e.g. instant "arsenal|chelsea|goal".');
          instantSrc = unquote(tokens[tn - 1]);
          seenClause.instant = true; tokens = tokens.slice(0, tn - 2); continue;
        }
        if (tn >= 4 && tokens[tn - 3].toLowerCase() === "trial" && tokens[tn - 2].toLowerCase() === "until" && !seenClause.trial) {
          var tm = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(tokens[tn - 1]);
          if (!tm) fail('"' + tokens[tn - 1] + '" isn\'t a trial end (it looks like 2026-12-10T20:00). Write e.g. trial 2h and it is filled in when you save.');
          expires = new Date(+tm[1], +tm[2] - 1, +tm[3], +tm[4], +tm[5]).getTime();
          seenClause.trial = true;
          tokens = tokens.slice(0, tn - 3);
          continue;
        }
        var kw = tn >= 3 ? tokens[tn - 2].toLowerCase() : "";
        if ((kw === "delay" || kw === "priority" || kw === "trial" || kw === "friction") && !seenClause[kw]) {
          var val = tokens[tn - 1];
          if (kw === "friction") {
            frictionMin = parseDelayDuration(val);
            if (frictionMin === null || frictionMin === 0) fail('"' + val + '" isn\'t a cooldown (use friction 5m, or just friction).');
          } else if (kw === "delay") {
            delayMin = parseDelayDuration(val);
            if (delayMin === null) fail('"' + val + '" isn\'t a delay (use 30m, 2h or 0).');
          } else if (kw === "priority") {
            if (!/^-?\d{1,2}$/.test(val)) fail('priority is a whole number from -99 to 99, e.g. priority 5 (bigger wins).');
            priority = parseInt(val, 10);
          } else {
            trialMin = parseDelayDuration(val);
            if (trialMin === null || trialMin === 0) fail('"' + val + '" isn\'t a trial length (use 30m or 2h).');
          }
          seenClause[kw] = true;
          tokens = tokens.slice(0, tn - 2);
          continue;
        }
        break;
      }
      if (tokens.some(function (t, k) { return k > 0 && t.toLowerCase() === "delay"; })) {
        fail("`delay` goes at the end of the line, e.g. block reddit.com delay 2h.");
      }

      if (wordsSrc !== null) {
        if (wordsSrc.length > 300) fail("`words` is too long (300 characters at most).");
        try { new RegExp(wordsSrc, "i"); } catch (re) { fail("`words` isn't a valid pattern: " + re.message); }
        if (!wordsSrc.trim()) fail('`words` is empty. Write e.g. words "arsenal|chelsea|goal".');
      }
      if (instantSrc !== null) {
        if (instantSrc.length > 300) fail("`instant` is too long (300 characters at most).");
        if (!instantSrc.trim()) fail('`instant` is empty. Write e.g. instant "arsenal|chelsea|goal".');
        try { new RegExp(instantSrc, "i"); } catch (re) { fail("`instant` isn't a valid pattern: " + re.message); }
        if (action !== "check") fail("`instant` only goes on `check` lines, e.g. check football instant \"arsenal|goal\".");
      }
      if (fallback && action !== "check") fail('`fallback` only goes on `check` lines, e.g. check football on youtube.com fallback "football|arsenal" 3.');
      if (dryRun && action !== "block") fail("`dry` only goes on `block` lines, e.g. block reddit.com dry (it logs what would have been blocked, without blocking).");
      if ((wordsSrc !== null || prefilter) && action !== "check") fail("`words` and `prefilter` only go on `check` lines, e.g. check football on youtube.com prefilter.");
      // an optional  message "text"  (before the delay clause)
      var message = null;
      var mi = tokens.length - 2;
      if (mi >= 1 && tokens[mi].toLowerCase() === "message") {
        if (!/^".*"$/.test(tokens[mi + 1])) fail('Put the message in quotes, e.g. message "Back to work".');
        message = unquote(tokens[mi + 1]);
        tokens = tokens.slice(0, mi);
      } else if (tokens.some(function (t, k) { return k > 0 && t.toLowerCase() === "message"; })) {
        fail('`message "text"` goes at the end of the line (before any delay), e.g. block reddit.com message "Back to work".');
      }

      var whenIdx = -1;
      for (var i = 1; i < tokens.length; i++) { if (tokens[i].toLowerCase() === "when") { whenIdx = i; break; } }
      var head = tokens.slice(1, whenIdx === -1 ? tokens.length : whenIdx);
      var when = null;
      if (whenIdx !== -1) {
        var wt = tokens.slice(whenIdx + 1);
        // `session study when calendar "Study" block reddit.com`: the Mac writes the condition before the blocks
        if (action === "session") {
          var sk = -1;
          for (var q = 1; q < wt.length; q++) { if (["block", "only", "strict", "break"].indexOf(wt[q].toLowerCase()) !== -1) { sk = q; break; } }
          if (sk !== -1) { head = head.concat(wt.slice(sk)); wt = wt.slice(0, sk); }
        }
        if (wt.length === 0) fail("`when` needs a condition after it.");
        when = parseWhen(wt, defs);
      }
      // `block youtube.com except khanacademy.org, ted.com`: the line doesn't apply to those addresses
      if (action === "block" || action === "limit" || action === "check" || action === "hide") {
        var exI = -1;
        for (var ei = 0; ei < head.length; ei++) { if (head[ei].toLowerCase() === "except") { exI = ei; break; } }
        if (exI !== -1) {
          var exToks = head.slice(exI + 1);
          if (!exToks.length) fail("`except` needs at least one website, e.g. block youtube.com except khanacademy.org");
          var exSites = [];
          exToks.forEach(function (tok) {
            tok.split(",").forEach(function (piece) {
              if (!piece) return;
              if (!L.normalizeTarget(piece)) fail('"' + piece + '" isn\'t a website address after `except` (try khanacademy.org).');
              exSites.push(piece);
            });
          });
          if (!exSites.length) fail("`except` needs at least one website.");
          head = head.slice(0, exI);
          var notEx = { not: exSites.length === 1 ? { site: exSites[0] } : { any: exSites.map(function (x) { return { site: x }; }) } };
          when = when ? { all: [when, notEx] } : notEx;
        }
      }
      if (action === "session" && !when) {
        // named sessions run here too (session-core.js); the apps they name are only noted
        var ses = pixelOnly(action, head, when);
        return { kind: "rule", rule: { text: trimmed, action: "session", targets: null, when: null, delayMin: delayMin, friction: frictionMin, session: ses } };
      }
      if (PX_ONLY_ACTIONS[action]) {
        pixelOnly(action, head, when);
        foreign(action === "session" ? "sessions started by a condition" : PX_ONLY_ACTIONS[action]);
        return { kind: "rule", rule: { text: trimmed, action: action, targets: null, when: when, delayMin: delayMin, friction: frictionMin } };
      }
      var whenRaw = when;
      if (expires !== null) when = when ? { all: [when, { expires: expires }] } : { expires: expires };
      if (action === "use") {
        // use exams [when COND]: switches the group on while the condition holds (several lines = either)
        var gname = (head[0] || "").toLowerCase();
        if (head.length !== 1 || !/^[a-z][a-z0-9_-]*$/.test(gname)) fail("Write it as: use exams when weekdays   (then tag lines with [exams])");
        if (message !== null) fail("`use` lines don't take a message.");
        if (priority) fail("`use` lines don't take a priority.");
        return { kind: "use", name: gname, when: when || { always: true }, delayMin: delayMin, friction: frictionMin, text: trimmed, trialMin: trialMin !== null && expires === null ? trialMin : null, expires: expires };
      }
      if (group) when = gateWhen(when, group, defs);
      if (message !== null && action !== "block" && action !== "limit" && action !== "scroll") fail("`message` only goes on block and limit lines.");
      var rule = { text: trimmed, action: action, targets: null, when: when, delayMin: delayMin, friction: frictionMin, words: wordsSrc, instant: instantSrc, fallback: fallback, prefilter: prefilter, dry: dryRun, message: message, priority: priority, expires: expires, trialMin: trialMin !== null && expires === null ? trialMin : null };
      if (group) rule.group = group;

      if (action === "friction") {
        // friction all        (or: friction all 10m)  -> every loosening change needs a typed reason + cooldown
        var fw = head.map(function (h) { return h.toLowerCase(); });
        if ((fw[0] !== "all" && fw[0] !== "everything") || fw.length > 2) fail("Write it as: friction all   (or friction all 10m). To put friction on one line, add `friction` to the end of that line.");
        var fmin = 5;
        if (fw.length === 2) { fmin = parseDelayDuration(fw[1]); if (fmin === null || fmin === 0) fail('"' + head[1] + '" isn\'t a cooldown (use friction all 10m).'); }
        if (when) fail("`friction all` can't have a `when`.");
        rule.frictionAll = fmin;
        rule.targets = null;
        return { kind: "rule", rule: rule };
      }
      if (action === "ai") {
        // ai budget 200 per day   (or: ai budget 1000 per week)
        var bw = head.map(function (h) { return h.toLowerCase(); });
        var bper = "day";
        if (bw[0] !== "budget" || !/^\d{1,6}$/.test(bw[1] || "") || (bw.length > 2 && ["per day", "daily", "per week", "weekly"].indexOf(bw.slice(2).join(" ")) === -1))
          fail("Write it as: ai budget 200 per day   (the most Anthropic calls to make; or per week)");
        if (bw.slice(2).join(" ") === "per week" || bw.slice(2).join(" ") === "weekly") bper = "week";
        if (when) fail("`ai budget` can't have a `when`; use `ai-budget-out` in other lines' conditions instead.");
        if (parseInt(bw[1], 10) < 1) fail("The budget must be at least 1 call.");
        rule.aiBudget = { n: parseInt(bw[1], 10), period: bper };
        rule.targets = null;
        return { kind: "rule", rule: rule };
      }
      if (action === "allow" || action === "block" || action === "unallow" || action === "unblock") {
        if (head.length === 0) fail(action + " what? Name a website, or use `everything` (e.g. " + action + " everything when downtime).");
        if (/^subreddits?$/i.test(head[0])) {
          // block subreddit r/memes, politics  /  allow subreddit learnmath  (Reddit communities, by name)
          var rsr = readCategories(head.slice(1), action + " subreddit");
          if (rsr.targets) fail("`" + action + " subreddit` is for Reddit only; leave out `on …`.");
          var subs = [];
          rsr.cats.forEach(function (c) {
            var nn = c.replace(/^\/?r\//i, "").toLowerCase();
            if (nn === "*" || nn === "all-subreddits") { if (subs.indexOf("r/*") === -1) subs.push("r/*"); return; }
            if (!/^[a-z0-9_]{2,30}$/.test(nn)) fail('"' + c + '" isn\'t a subreddit name. Write it like r/learnmath or just learnmath.');
            if (subs.indexOf("r/" + nn) === -1) subs.push("r/" + nn);
          });
          rule.creators = subs; // same machinery as creators: names, minus the ones an unblock/unallow cancels
          rule.named = "subreddit";
          rule.targets = parseSites(["reddit.com"], action);
          return { kind: "rule", rule: rule };
        }
        if (/^creators?$/i.test(head[0])) {
          // block creator @handle, @other  /  allow creator @handle  (YouTube channels, by handle)
          var rcr = readCategories(head.slice(1), action + " creator");
          if (rcr.targets) fail("`" + action + " creator` is for YouTube only; leave out `on …`.");
          var hs = [];
          rcr.cats.forEach(function (c) {
            var hh = c.replace(/^@+/, "").toLowerCase();
            if (!/^[^\s@\/]+$/.test(hh)) fail('"' + c + '" isn\'t a creator handle. Write it like @mkbhd.');
            if (hs.indexOf("@" + hh) === -1) hs.push("@" + hh);
          });
          rule.creators = hs;
          rule.named = "creator";
          rule.targets = parseSites(["youtube.com"], action);
          return { kind: "rule", rule: rule };
        }
        if ((action === "block" || action === "unblock") && head[0].toLowerCase() === "search") {
          // block search football, "premier league" [on SITES]: pages whose search query contains a term
          var rs = readCategories(head.slice(1), action + " search");
          rule.terms = rs.cats;
          rule.targets = rs.targets;
          return { kind: "rule", rule: rule };
        }
        var words = head.map(function (h) { return h.toLowerCase(); });
        if (words.length === 1 && (words[0] === "everything" || words[0] === "otherwise")) rule.targets = null;
        else rule.targets = parseSites(head, action);
      } else if (action === "scroll") {
        // scroll reddit.com, x.com 40 screens [per day | per visit]
        var nIdx = -1;
        for (var si = 0; si < head.length; si++) { if (/^\d+$/.test(head[si])) { nIdx = si; break; } }
        var sRest = nIdx === -1 ? [] : head.slice(nIdx + 1).map(function (x) { return x.toLowerCase(); }).join(" ");
        if (nIdx < 1 || ["screens", "screens per day", "screens daily", "screens per visit"].indexOf(sRest) === -1) fail("Write it as: scroll reddit.com 40 screens   (or: scroll x.com 15 screens per visit)");
        var sN2 = Number(head[nIdx]);
        if (sN2 < 1 || sN2 > 10000) fail("The number of screens must be from 1 to 10000.");
        rule.targets = parseSites(head.slice(0, nIdx), "scroll");
        rule.scroll = { screens: sN2, per: /per visit/.test(sRest) ? "visit" : "day" };
      } else if (action === "ask") {
        // ask reddit.com, youtube.com [pause 10s] [every 30m]
        var aLow = head.map(function (x) { return x.toLowerCase(); });
        var aUsage = "Write it as: ask reddit.com, youtube.com pause 10s every 30m   (pause and every are optional)";
        var iP = aLow.indexOf("pause"), iE = aLow.indexOf("every");
        var cut = [iP, iE].filter(function (x) { return x !== -1; });
        var aEnd = cut.length ? Math.min.apply(null, cut) : head.length;
        if (aEnd < 1) fail(aUsage);
        var pauseSec = 10, everyMin = 30;
        function nextTok(i) { return i !== -1 ? head[i + 1] : undefined; }
        if (iP !== -1) {
          var pm = /^(\d+)(s|m)?$/i.exec(nextTok(iP) || "");
          if (!pm) fail(aUsage);
          pauseSec = Number(pm[1]) * (String(pm[2] || "s").toLowerCase() === "m" ? 60 : 1);
          if (pauseSec < 0 || pauseSec > 120) fail("The pause can be 0 to 120 seconds.");
        }
        if (iE !== -1) {
          everyMin = parseDuration(nextTok(iE), 24 * 60);
          if (everyMin === null) fail(aUsage);
        }
        var aExpect = aEnd + (iP !== -1 ? 2 : 0) + (iE !== -1 ? 2 : 0);
        if (aExpect !== head.length) fail(aUsage);
        rule.targets = parseSites(head.slice(0, aEnd), "ask");
        rule.ask = { pause: pauseSec, every: everyMin };
      } else if (action === "goal") {
        // goal youtube.com, reddit.com under 2h [per day | per week]   |   goal clean 5 days [per week]
        if (when) fail("A goal can't have a `when`. It only measures; it never blocks.");
        var gh = head.map(function (x) { return x.toLowerCase(); });
        var gUsage = "Write a goal as: goal youtube.com, reddit.com under 2h per week   (or: goal clean 5 days per week)";
        if (gh[0] === "clean") {
          if (!(gh[2] === "days" && /^[1-7]$/.test(gh[1] || "") && (gh.length === 3 || (gh.length === 5 && gh[3] === "per" && gh[4] === "week")))) fail(gUsage);
          rule.goal = { kind: "clean", days: Number(gh[1]) };
          rule.targets = [];
        } else {
          var gi = gh.indexOf("under"), gper = "day";
          if (gi < 1 || !head[gi + 1]) fail(gUsage);
          var grest = gh.slice(gi + 2).join(" ");
          if (["", "daily", "per day", "weekly", "per week"].indexOf(grest) === -1) fail(gUsage);
          if (grest === "weekly" || grest === "per week") gper = "week";
          rule.targets = parseSites(head.slice(0, gi), "goal");
          var gmin = parseDuration(head[gi + 1], gper === "week" ? WEEK_MAX_MIN : 0);
          if (gmin === null) fail('"' + head[gi + 1] + '" isn\'t a time (use 30m or 2h).');
          rule.goal = { kind: "time", minutes: gmin, per: gper };
        }
      } else if (action === "limit") {
        var lper = "day", lrest = head.slice(2).map(function (x) { return x.toLowerCase(); }).join(" ");
        if (head.length < 2 || ["", "daily", "per day", "weekly", "per week"].indexOf(lrest) === -1) fail("Write a limit as: limit instagram.com/reels 30m   (or: limit youtube.com 5h per week; optionally … when weekdays)");
        if (lrest === "weekly" || lrest === "per week") lper = "week";
        rule.targets = parseSites([head[0]], "limit");
        if (rule.targets.length !== 1) fail("A limit covers one website at a time.");
        rule.minutes = parseDuration(head[1], lper === "week" ? WEEK_MAX_MIN : 0);
        if (rule.minutes === null) fail('"' + head[1] + '" isn\'t a time (use 30m or 1h).');
        if (lper === "week") rule.period = "week";
        if (when) {
          // a conditional limit = block when the condition holds AND the time is used up
          var t0 = rule.targets[0];
          rule.originalAction = "limit";
          rule.action = "block";
          var uc0 = { site: t0.domain + t0.path, over: rule.minutes };
          if (rule.period === "week") uc0.period = "week";
          rule.when = { all: [when, { usage: uc0 }] };
        }
      } else if (action === "check" || action === "uncheck") {
        var rc = readCategories(head, action);
        rule.cats = rc.cats;
        rule.targets = rc.targets;
      } else if (action === "hide" || action === "unhide") {
        if (head.length !== 1) fail("Write it as: " + action + " reels   (features: " + Object.keys(HIDE_FEATURES).join(", ") + ")");
        var f = head[0].toLowerCase();
        if (PX_ONLY_HIDE[f]) foreign("hiding " + f.replace("-", " "));
        else if (!HIDE_FEATURES[f]) fail('Unknown feature "' + head[0] + '". Features: ' + Object.keys(HIDE_FEATURES).join(", ") + ".");
        rule.feature = HIDE_FEATURES[f];
        rule.featureName = f;
      } else if (action === "lock") {
        if (!whenRaw || head.length) fail("Write it as: lock when 23:00-07:00   (while true, loosening changes can't be started)");
        rule.targets = null;
        if (lockPause) {
          var parts = rule.when && rule.when.all ? rule.when.all.filter(function (c) { return !c.always; }) : [rule.when];
          var tw = parts.length === 1 && parts[0] && parts[0].time;
          if (!tw || !tw.from || tw.days) {
            if (!quiet) fail("`pause` only goes on a plain daily window, e.g. lock 22:00-07:00 pause");
            rule.quietNote = "Not on this device: pausing waiting changes outside a plain daily window.";
          } else rule.pauseWindow = { start: tw.from, end: tw.to };
        }
        if (quiet) { rule.quiet = { lock: quiet.lock, pause: quiet.pause }; if (!quiet.lock) rule.noLock = true; }
        if (rule.noLock && !rule.pauseWindow) {
          // only the pause was asked for, and it can't be done here: nothing is left to enforce
          foreign("pausing waiting changes outside a plain daily window");
        }
      } else if (action === "downtime") {
        // `downtime 23:00-07:00 daily`  (a leading `when` is allowed)
        var dt = whenIdx === 0 ? [] : tokens.slice(1);
        if (whenIdx === 1) dt = tokens.slice(2);
        if (dt.length === 0) fail("`downtime` needs times, e.g. downtime 23:00-07:00 daily");
        rule.when = parseWhen(dt, defs);
        if (group) rule.when = gateWhen(rule.when, group, defs);
        rule.targets = null;
      }
      return { kind: "rule", rule: rule };
    } catch (e) {
      if (e && e.isRuleError) return { kind: "error", error: e.message };
      throw e;
    }
  }

  // The Pixel's own actions: read with its rules so a typo is still an error, though nothing here enforces them.
  function pxTargets(list, what, webOut) {
    var n = 0;
    list.forEach(function (tok) {
      var low = tok.toLowerCase();
      if (low === "app" || low === "," ) return;
      if (/^".*"$/.test(tok)) { if (!unquote(tok).trim()) fail(what + ": a category name can't be empty."); n++; return; }
      tok.split(",").forEach(function (piece) {
        if (!piece) return;
        var nt = normTarget(piece);
        if (!nt) fail('"' + piece + '" isn\'t an app, section or website.');
        if (webOut && JSON.stringify(nt).indexOf(FOREIGN_SITE) === -1) webOut.push(nt);
        n++;
      });
    });
    if (!n) fail(what + " needs at least one app, section or website.");
  }
  function pixelOnly(action, head, when) {
    var low = head.map(function (h) { return h.toLowerCase(); });
    if (action === "session") {
      // SUITE-SPEC §10: session NAME DUR [strict] [break B [every E]] [start HH:MM days] [block … | only …].
      // A session started by a condition (`when calendar "Study"`) is kept as "not on this device" here.
      if (!/^[a-z][a-z0-9_-]*$/.test(low[0] || "") || RESERVED.indexOf(low[0]) !== -1) fail("Write it as: session study 45m   (a name, then how long).");
      var len = parseDelayDuration(low[1]);
      // a session that runs while a condition holds (`when calendar "Study"`) may have no length of its own
      var from = 2;
      if (!len && when && /^(strict|block|only|break|start)$/.test(low[1] || "")) { len = null; from = 1; }
      else if (!len || len > 1440) fail('"' + (head[1] || "") + '" isn\'t a session length (use 45m or 2h, up to 24h).');
      var mode = "", bt = [], ot = [], strict = false, brk = 0, every = 0, start = null;
      for (var i = from; i < head.length; i++) {
        var w = low[i];
        if (w === "strict") { strict = true; mode = ""; }
        else if (w === "start") {
          if (!/^\d{1,2}:\d{2}$/.test(low[i + 1] || "")) fail("`start` needs a time, e.g. start 09:00 weekdays.");
          i++; start = { at: low[i], days: null };
          if (/^(weekdays|weekends|daily|(sun|mon|tue|wed|thu|fri|sat)(,(sun|mon|tue|wed|thu|fri|sat))*)$/.test(low[i + 1] || "")) { i++; start.days = low[i]; }
          mode = "";
        } else if (w === "break") {
          brk = parseDelayDuration(low[i + 1]);
          if (!brk || brk > 15) fail('"' + (head[i + 1] || "") + '" isn\'t a break length (use 5m, up to 15m).');
          i++; mode = "";
          if (low[i + 1] === "every") {
            every = parseDelayDuration(low[i + 2]);
            if (!every || every < 5 || (len && every >= len)) fail('"' + (head[i + 2] || "") + '" isn\'t how often to break (use 25m: at least 5m, shorter than the session).');
            i += 2;
          }
        } else if (w === "block" || w === "only") mode = w;
        else if (mode === "block") bt.push(head[i]);
        else if (mode === "only") ot.push(head[i]);
        else fail('"' + head[i] + '" isn\'t understood here. After the length use strict, start 09:00 weekdays, break 5m, block … or only ….');
      }
      // one break taken by hand only makes sense in a strict session (the Pixel's rule); a regular `break B every E`
      // is accepted in any session, as the Mac writes it: it just pauses the blocks
      if (brk && !every && !strict) fail("`break` only goes in a strict session (or give it a rhythm: break 5m every 25m).");
      if (bt.length && ot.length) fail("Use either `block …` or `only …`, not both.");
      var bw = [], ow = [];
      if (bt.length) pxTargets(bt, "session … block", bw);
      if (ot.length) pxTargets(ot, "session … only", ow);
      return { name: head[0], minutes: len, strict: strict, breakMin: brk, everyMin: every, start: start, block: bw, only: ow, apps: bt.length + ot.length > bw.length + ow.length };
    } else if (action === "pause") {
      var h = head.slice(), fi = low.indexOf("for");
      if (fi !== -1) {
        var g = parseDelayDuration(low[fi + 1]);
        if (!g || g > 120 || h.length !== fi + 2) fail("Write it as: pause instagram 10s for 15m   (up to 2h).");
        h = h.slice(0, fi);
      }
      var sm = /^(\d{1,3})s$/i.exec(h[h.length - 1] || "");
      if (!sm || Number(sm[1]) < 3 || Number(sm[1]) > 120) fail("Write it as: pause instagram 10s   (3 to 120 seconds).");
      pxTargets(h.slice(0, -1), "pause");
    } else if (action === "require") {
      if (head.length < 2 || (low[0] !== "extension" && low[0] !== "browser")) fail("Write it as: require extension firefox-nightly   or   require browser firefox-nightly");
      var ex = low.indexOf("except");
      if (ex !== -1 && (low[0] !== "browser" || ex < 2 || ex === head.length - 1)) fail("Write it as: require browser edge except com.example.bank");
    } else if (action === "open") {
      if (low.join(" ").replace(/\//g, " ") !== "instagram messages") fail("Write it as: open instagram messages");
    } else {
      if ((action === "protect" || action === "keepalive") && when) fail("`" + action + "` always applies, so it takes no `when`.");
      pxTargets(head, action);
    }
  }

  // Named conditions from `define` lines, in order. A name defined twice means "either".
  function buildDefs(lines) {
    var defs = {};
    (lines || []).forEach(function (line) {
      var p = parseLine(line, defs);
      if (p.kind === "define") { (defs[p.name] = defs[p.name] || []).push(p.when); }
      if (p.kind === "use") { (defs["@group:" + p.name] = defs["@group:" + p.name] || []).push(p.when); }
    });
    return defs;
  }

  // [{ n, line, kind, error?, warning? }] for every line of the text
  function parseAll(lines) {
    var defs = buildDefs(lines);
    var prog = {};
    return lines.map(function (line, i) {
      var isDef = /^\s*define\b/i.test(line);
      var p = parseLine(line, isDef ? prog : defs);
      if (p.kind === "define") { (prog[p.name] = prog[p.name] || []).push(p.when); }
      var out = { n: i + 1, line: line, kind: p.kind };
      if (p.kind === "error") out.error = p.error;
      if (p.note) out.note = p.note;
      if (p.kind === "foreign") out.action = p.action;
      if (p.kind === "rule") {
        out.rule = p.rule;
        if (p.rule.warning) out.warning = p.rule.warning;
        if (p.rule.group && !defs["@group:" + p.rule.group]) out.warning = "No `use " + p.rule.group + "` line, so group \u201c" + p.rule.group + "\u201d is off and this line does nothing.";
      }
      if (p.kind === "use") out.use = p.name;
      if (p.kind === "define") out.define = p.name;
      return out;
    });
  }

  // ---------- evaluation ----------

  function labels(domain) { return String(domain).split(".").length; }

  function targetScore(rule, host, path) {
    if (!rule.targets) return 0;
    var best = -1;
    rule.targets.forEach(function (t) {
      if (L.hostMatches(host, t.domain) && L.pathMatches(path || "/", t)) {
        var segs = t.path ? t.path.split("/").filter(Boolean).length : 0;
        var score = labels(t.domain) * 10 + segs * 10 + 1;
        if (score > best) best = score;
      }
    });
    return best;
  }

  // the first of `terms` found in the page's search query (case-insensitive, punctuation ignored), else null
  function queryHit(terms, query) {
    var norm = function (x) { return " " + String(x || "").toLowerCase().replace(/[^a-z0-9\u00c0-\uffff]+/g, " ").trim() + " "; };
    var q = norm(query);
    if (q.trim() === "") return null;
    for (var i = 0; i < terms.length; i++) {
      var t = norm(terms[i]).trim();
      if (t && q.indexOf(t) !== -1) return terms[i];
    }
    return null;
  }

  function whenTrue(rule, ctx) { return !rule.when || FFSRules.matches(rule.when, ctx); }

  function downtimeActive(rules, ctx) {
    var c0 = Object.assign({}, ctx, { sleepActive: false });
    return rules.some(function (r) { return r.action === "downtime" && FFSRules.matches(r.when, c0); });
  }

  // precedence: a higher `priority` beats a lower one first; then the more specific target. -> -1, 0, 1
  function cmp(p1, s1, p2, s2) {
    p1 = p1 || 0; p2 = p2 || 0;
    if (p1 !== p2) return p1 > p2 ? 1 : -1;
    return s1 === s2 ? 0 : (s1 > s2 ? 1 : -1);
  }

  // rules: parsed rule objects. -> { decision:null|{type,rule}, checks:[], hides:[], downtime:bool }
  // ctx: { host, path, now, sleepActive?, usageSeconds(key) }
  function evaluate(rules, ctx) {
    var down = !!ctx.sleepActive || downtimeActive(rules, ctx);
    var cx = Object.assign({}, ctx, { sleepActive: down });
    var scrollC = [], dryHits = [], askC = [];
    var creatorC = [], cands = [], unblocks = [], unallows = [], checkC = [], uncheckC = [], hideC = [], unhide = {};
    rules.forEach(function (r) {
      if (r.action === "downtime" || r.action === "lock" || r.action === "goal") return;
      var score = targetScore(r, cx.host, cx.path);
      if (score < 0 || !whenTrue(r, cx)) return;
      if (r.action === "ask") { var asT = r.targets.filter(function (t) { return L.hostMatches(cx.host, t.domain); })[0]; askC.push({ site: asT ? asT.domain : cx.host, pause: r.ask.pause, every: r.ask.every, rule: r.text }); return; }
      if (r.action === "scroll") { var scT = r.targets.filter(function (t) { return L.hostMatches(cx.host, t.domain); })[0]; scrollC.push({ site: scT ? scT.domain : cx.host, screens: r.scroll.screens, per: r.scroll.per, rule: r.text, message: r.message || null }); return; }
      var pri = r.priority || 0;
      if (r.creators) { creatorC.push({ r: r, score: score, pri: pri }); return; }
      var hitTerm = null;
      if (r.terms && r.action === "block") { hitTerm = queryHit(r.terms, cx.query); if (!hitTerm) return; }
      if (r.action === "block" && r.dry) { dryHits.push({ rule: r.text }); return; }
      if (r.action === "block") cands.push({ r: r, score: score, pri: pri, type: "block", term: hitTerm });
      else if (r.action === "allow") cands.push({ r: r, score: score, pri: pri, type: "allow" });
      else if (r.action === "unblock") unblocks.push({ s: score, pri: pri, terms: r.terms || null });
      else if (r.action === "unallow") unallows.push({ s: score, pri: pri, terms: null });
      else if (r.action === "check") r.cats.forEach(function (c) { checkC.push({ cat: c, score: score, pri: pri, text: r.text, words: r.words, instant: r.instant, fallback: r.fallback, prefilter: r.prefilter }); });
      else if (r.action === "uncheck") r.cats.forEach(function (c) { uncheckC.push({ cat: c.toLowerCase(), score: score, pri: pri }); });
      else if (r.action === "hide") hideC.push({ f: r.feature, pri: pri });
      else if (r.action === "unhide") unhide[r.feature] = Math.max(unhide[r.feature] === undefined ? -1000 : unhide[r.feature], pri);
    });
    var live = cands.filter(function (c) {
      var cancels = c.type === "block" ? unblocks : unallows;
      return !cancels.some(function (u) {
        if (cmp(u.pri, u.s, c.pri, c.score) < 0) return false;
        return u.terms ? !!(c.r.terms && shareCat(u.terms, c.r.terms)) : true;
      });
    });
    var best = null;
    live.forEach(function (c) {
      if (!best || cmp(c.pri, c.score, best.pri, best.score) > 0 || (cmp(c.pri, c.score, best.pri, best.score) === 0 && c.type === "block" && best.type !== "block")) best = c;
    });
    // a check survives unless an uncheck of that category is at least as specific
    var checks = [], checkRules = [], checkFilters = {}, liveBy = {};
    checkC.forEach(function (c) {
      var cancelled = uncheckC.some(function (u) { return u.cat === c.cat.toLowerCase() && cmp(u.pri, u.score, c.pri, c.score) >= 0; });
      if (!cancelled) { var k0 = c.cat.toLowerCase(); (liveBy[k0] = liveBy[k0] || []).push(c); }
      if (!cancelled && checks.indexOf(c.cat) === -1) checks.push(c.cat);
      if (!cancelled && checkRules.indexOf(c.text) === -1) checkRules.push(c.text);
    });
    // a category is only pre-filtered if EVERY live check line for it asks for it; their words are combined
    Object.keys(liveBy).forEach(function (k) {
      var g = liveBy[k];
      var pre = g.every(function (x) { return x.words || x.prefilter; });
      var inst = g.filter(function (x) { return x.instant; }).map(function (x) { return x.instant; });
      var fbs = g.filter(function (x) { return x.fallback; }).map(function (x) { return x.fallback; });
      if (!pre && !inst.length && !fbs.length) return;
      checkFilters[k] = { pre: pre, words: pre ? g.filter(function (x) { return x.words; }).map(function (x) { return x.words; }) : [], auto: pre && g.some(function (x) { return x.prefilter; }), instant: inst, fallback: fbs };
    });
    var hides = [];
    hideC.forEach(function (h) { if ((unhide[h.f] === undefined || unhide[h.f] < h.pri) && hides.indexOf(h.f) === -1) hides.push(h.f); });
    // An uncheck whose words aren't the name of any check is an allowed TOPIC: it is passed to the AI
    // so a page mainly about it isn't blocked even if it also fits a blocked category.
    var checkNames = checkC.map(function (c) { return c.cat.toLowerCase(); });
    var allows = [];
    uncheckC.forEach(function (u) { if (checkNames.indexOf(u.cat) === -1 && allows.indexOf(u.cat) === -1) allows.push(u.cat); });
    // creator rules: handles blocked (minus cancelled ones) and handles exempt from blocking and AI checks
    var cBlock = [], cAllow = [];
    var hasH = function (list, h) { return list.some(function (x) { return x === h; }); };
    creatorC.forEach(function (c) {
      c.r.creators.forEach(function (h) {
        var cancels = creatorC.filter(function (u) {
          return u.r.action === (c.r.action === "block" ? "unblock" : "unallow") && cmp(u.pri, u.score, c.pri, c.score) >= 0 && hasH(u.r.creators, h);
        });
        if (cancels.length) return;
        if (c.r.action === "block" && !cBlock.some(function (x) { return x.handle === h; })) cBlock.push({ handle: h, rule: c.r.text, message: c.r.message || null, pri: c.pri, score: c.score });
        if (c.r.action === "allow" && !cAllow.some(function (x) { return x.handle === h; })) cAllow.push({ handle: h, pri: c.pri, score: c.score });
      });
    });
    // a handle both blocked and allowed: the higher priority wins; a tie goes to the allow
    cBlock = cBlock.filter(function (b) {
      var a = cAllow.filter(function (x) { return x.handle === b.handle; })[0];
      return !a || cmp(b.pri, b.score, a.pri, a.score) > 0;
    });
    cAllow = cAllow.filter(function (a) {
      return !cBlock.some(function (b) { return b.handle === a.handle; });
    }).map(function (a) { return a.handle; });
    cBlock.forEach(function (b) { delete b.pri; delete b.score; });
    return {
      scrolls: scrollC,
      asks: askC,
      dry: dryHits,
      creators: { block: cBlock, allow: cAllow },
      decision: best ? { type: best.type, rule: best.r.text, message: best.r.message || (best.term ? "Searching for \u201c" + best.term + "\u201d is blocked." : null) } : null,
      checks: best && best.type === "allow" ? [] : checks,
      checkRules: best && best.type === "allow" ? [] : checkRules,
      checkFilters: best && best.type === "allow" ? {} : checkFilters,
      allows: best && best.type === "allow" ? [] : allows,
      hides: hides,
      downtime: down
    };
  }

  function lockActive(rules, ctx) {
    // "Lock everywhere" (suite-core.js) counts as a lock too: while it runs, no loosening can be started.
    try { if (typeof FFSSuite !== "undefined" && FFSSuite.lockedNow(ctx && typeof ctx.now === "number" ? ctx.now : Date.now())) return true; } catch (e) { /* no suite here */ }
    var down = !!ctx.sleepActive || downtimeActive(rules, ctx);
    var cx = Object.assign({}, ctx, { sleepActive: down });
    return rules.some(function (r) { return r.action === "lock" && !r.noLock && FFSRules.matches(r.when, cx); });
  }

  // `lock 22:00-07:00 pause`: a waiting change doesn't count down inside that window. applyAt is worked out again
  // from startAt and durationMs each time, so calling this twice changes nothing.
  function applyPauses(pending, lines) {
    var windows = parsedRules(lines || []).filter(function (r) { return r.action === "lock" && r.pauseWindow; }).map(function (r) { return r.pauseWindow; });
    (pending || []).forEach(function (p) {
      if (!p || typeof p.startAt !== "number" || typeof p.durationMs !== "number") return;
      var due = p.startAt + p.durationMs;
      windows.forEach(function (w) {
        due = Math.max(due, FFSQuiet.dueTime(p.startAt, p.durationMs, { enabled: true, pauseDelays: true, start: w.start, end: w.end }));
      });
      // only items that have been stretched before, or need stretching now, are touched
      if (due !== p.startAt + p.durationMs || p.paused) { p.paused = due !== p.startAt + p.durationMs; p.applyAt = due; }
    });
    return pending;
  }

  // ---------- helpers for the rest of the extension ----------

  function walkUsage(cond, out) {
    if (!cond || typeof cond !== "object") return;
    if (cond.usage) { var t = L.normalizeTarget(cond.usage.site); if (t) { if (cond.usage.period) t.period = cond.usage.period; out.push(t); } }
    ["all", "any"].forEach(function (k) { if (cond[k]) cond[k].forEach(function (c) { walkUsage(c, out); }); });
    if (cond.not) walkUsage(cond.not, out);
  }

  function parsedRules(lines) {
    var out = [];
    var defs = buildDefs(lines);
    (lines || []).forEach(function (line) { var p = parseLine(line, defs); if (p.kind === "rule") out.push(p.rule); });
    return out;
  }

  // Limits the rules ask for: `limit` lines without a condition, plus a never-reached
  // counter for every site named in a `usage … over …` condition (conditional limits
  // included) so its time is tracked.
  function limitsFromLines(lines) {
    var out = [];
    parsedRules(lines).forEach(function (rule) {
      if (rule.action === "limit") {
        var t = rule.targets[0];
        var e = { domain: t.domain, minutes: rule.minutes };
        if (t.path) e.path = t.path;
        if (rule.period === "week") e.period = "week";
        e.text = rule.text;
        out.push(e);
      }
      var us = [];
      walkUsage(rule.when, us);
      if (rule.action === "goal" && rule.goal.kind === "time") {
        // a goal watches its sites (so their time is counted) but never limits them
        rule.targets.forEach(function (gt) {
          var ge = { domain: gt.domain, minutes: 100000, text: rule.text };
          if (gt.path) ge.path = gt.path;
          if (rule.goal.per === "week") ge.period = "week";
          out.push(ge);
        });
      }
      us.forEach(function (t2) {
        var e2 = { domain: t2.domain, minutes: 100000 };
        if (t2.path) e2.path = t2.path;
        if (t2.period) e2.period = t2.period;
        out.push(e2);
      });
    });
    return out;
  }

  // The goals written in the rules: [{ text, kind:"time"|"clean", minutes, per, days, sites:[{domain,path}] }]
  function goalsOf(lines) {
    return parsedRules(lines).filter(function (r) { return r.action === "goal"; }).map(function (r) {
      return { text: r.text, kind: r.goal.kind, minutes: r.goal.minutes || 0, per: r.goal.per || "week", days: r.goal.days || 0, sites: (r.targets || []).map(function (t) { return { domain: t.domain, path: t.path || "" }; }) };
    });
  }

  function walkStrikes(cond) {
    if (!cond || typeof cond !== "object") return false;
    if (cond.strikes) return true;
    var hit = false;
    ["all", "any"].forEach(function (k) { if (cond[k] && cond[k].some(walkStrikes)) hit = true; });
    if (cond.not && walkStrikes(cond.not)) hit = true;
    return hit;
  }
  function usesStrikes(rules) {
    return rules.some(function (r) { return walkStrikes(r.when); });
  }

  function walkAiOut(cond) {
    if (!cond || typeof cond !== "object") return false;
    if (cond.aiOut) return true;
    if (cond.not && walkAiOut(cond.not)) return true;
    var hit = false;
    ["all", "any"].forEach(function (k) { if (cond[k] && cond[k].some(walkAiOut)) hit = true; });
    return hit;
  }
  // does any rule need to know whether the AI budget is used up?
  function usesAiOut(rules) { return rules.some(function (r) { return walkAiOut(r.when); }); }
  // the tightest `ai budget` lines: { day: N|null, week: N|null }
  function aiBudget(rules) {
    var b = { day: null, week: null };
    (rules || []).forEach(function (r) {
      if (!r.aiBudget) return;
      var k = r.aiBudget.period === "week" ? "week" : "day";
      if (b[k] === null || r.aiBudget.n < b[k]) b[k] = r.aiBudget.n;
    });
    return b.day === null && b.week === null ? null : b;
  }
  function usesUsage(rules) {
    return rules.some(function (r) { var us = []; walkUsage(r.when, us); return us.length > 0; });
  }

  function targetsOverlap(a, b) {
    if (!a || !b) return true; // universal overlaps everything
    return a.some(function (x) {
      return b.some(function (y) { return L.hostMatches(x.domain, y.domain) || L.hostMatches(y.domain, x.domain); });
    });
  }
  function shareCat(a, b) {
    var low = b.map(function (c) { return c.toLowerCase(); });
    return a.some(function (c) { return low.indexOf(c.toLowerCase()) !== -1; });
  }

  return {
    ACTIONS: ACTIONS,
    HIDE_FEATURES: HIDE_FEATURES,
    RESERVED: RESERVED,
    parseLine: parseLine,
    parseAll: parseAll,
    parseDuration: parseDuration,
    buildDefs: buildDefs,
    evaluate: evaluate,
    usesAiOut: usesAiOut,
    aiBudget: aiBudget,
    downtimeActive: downtimeActive,
    lockActive: lockActive,
    applyPauses: applyPauses,
    limitsFromLines: limitsFromLines,
    goalsOf: goalsOf,
    parsedRules: parsedRules,
    usesUsage: usesUsage,
    usesStrikes: usesStrikes,
    // internals shared with the rules-*.js files that extend this one
    _i: { RESERVED: RESERVED, buildDefs: buildDefs, cmp: cmp, downtimeActive: downtimeActive, evaluate: evaluate, parseLine: parseLine, parsedRules: parsedRules, shareCat: shareCat, targetScore: targetScore, targetsOverlap: targetsOverlap, whenTrue: whenTrue }
  };
})();
if (typeof module !== "undefined" && module.exports) module.exports = FFSRulesText;
