// One rule language (SUITE-SPEC.md §9): every case file in suite-tests/rules/ must read the same here.
// Run through tests/run.sh, which passes the extension folder and then every suite-tests/rules/*.json.
var self = this, window = this, globalThis = this;
var d = arguments[0];
["limits-core.js", "quiet-core.js", "sleep-core.js", "rules-core.js", "rules-text.js", "rules-explain.js", "rules-edits.js"].forEach(function (f) { load(d + "/" + f); });
var T = FFSRulesText, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }

// ---- every shared case file: ok lines load (as a rule, a define, a comment or "not on this device"), others are refused.
// Lines in one file are read together, as a rules file is, so a `define` there names a condition for the others.
var files = Array.prototype.slice.call(arguments, 1);
if (!files.length) { fails++; print("FAIL no suite-tests/rules/*.json files were given"); }
files.forEach(function (f) {
  var cases = JSON.parse(readFile(f));
  var defs = T.buildDefs(cases.filter(function (c) { return c.ok; }).map(function (c) { return c.line; }));
  cases.forEach(function (c) {
    var p = T.parseLine(c.line, defs);
    eq(f.split("/").pop() + ": " + c.line + " (" + c.means + ")", p.kind === "error" ? false : true, !!c.ok);
  });
});

// ---- what the browser does with the Pixel's words
var kind = function (l) { return T.parseLine(l, {}).kind; };
var site = function (l) { var p = T.parseLine(l, {}); return p.rule && p.rule.targets ? p.rule.targets.map(function (t) { return t.domain + t.path; }) : null; };
eq("instagram is instagram.com", site("block instagram"), ["instagram.com"]);
eq("instagram/reels is its Reels page", site("limit instagram/reels 30m"), ["instagram.com/reels"]);
eq("snapchat/spotlight", site("intent snapchat/spotlight"), ["snapchat.com/spotlight"]);
eq("app:instagram", site("block app:instagram"), ["instagram.com"]);
eq("usage of a Pixel section", T.parseLine("block instagram when usage instagram/reels over 20m", {}).rule.when.usage.site, "instagram.com/reels");
eq("strikes … over N", T.parseLine("block instagram when strikes instagram over 5", {}).rule.when.strikes, { site: "instagram.com", n: 5 });
eq("trial in days", T.parseLine("block reddit.com trial 7d", {}).rule.trialMin, 7 * 1440);
eq("lock until a time: the whole day here", T.parseLine("lock until 2026-12-20T18:00", {}).rule.when, { date: { to: "2026-12-20" } });
eq("a package is an app, not a website", [kind("block com.reddit.frontpage"), kind("block app.slack.com"), kind("block de.wikipedia.org")], ["foreign", "rule", "rule"]);
var mixed = T.parseLine("block x.com, app:com.foo.bar", {});
eq("a site with an app: the site is blocked here, the app noted", [mixed.kind, mixed.rule.targets.length, !!mixed.note], ["rule", 1, true]);
var ctx0 = { host: "", path: "/", now: new Date(2026, 11, 19, 23, 30).getTime(), sleepActive: false, usageSeconds: function () { return 0; } };
eq("quiet hours lock loosening, nolock only pauses", [T.lockActive(T.parsedRules(["quiet 23:00-07:00 daily"]), ctx0), T.lockActive(T.parsedRules(["quiet 23:00-07:00 daily nolock"]), ctx0), !!T.parsedRules(["quiet 23:00-07:00 daily nolock"])[0].pauseWindow], [true, false, true]);
eq("taking quiet hours out waits", T.diffLines(["quiet 23:00-07:00 daily nolock"], [], 600).removes[0].instant, false);
eq("strikes 3 in 1h counts the rule's own site", T.parseLine("block reddit.com when strikes 3 in 1h", {}).rule.when.strikes, { site: "reddit.com", n: 3, period: "hour" });
eq("strikes over another window is kept", kind("block reddit.com when strikes 3 in 30m"), "foreign");
eq("named sessions run here (SUITE-SPEC §10)", [kind("session deep 50m"), kind("session deep 50m strict break 5m every 25m block reddit.com")], ["rule", "rule"]);
eq("a session's break plan", T.parseLine("session deep 50m strict break 5m every 25m block reddit.com, instagram", {}).rule.session, { name: "deep", minutes: 50, strict: true, breakMin: 5, everyMin: 25, start: null, block: [{ domain: "reddit.com", path: "" }, { domain: "instagram.com", path: "" }], only: [], apps: false });
eq("a calendar session is kept, not refused", kind("session study 50m when calendar \"Study\""), "foreign");
eq("calendar sessions load, condition before or after the blocks", ['session study when calendar "Study" block reddit.com', 'session study strict block reddit.com when calendar "Study"', 'session exam strict only app:Calculator when calendar "Exam"'].map(kind), ["foreign", "foreign", "foreign"]);
eq("the Mac's break every E without strict runs here", T.parseLine("session deep 50m break 5m every 25m block reddit.com", {}).rule.session.everyMin, 25);
eq("one break by hand still needs strict (the Pixel's rule)", kind("session deep 50m break 5m"), "error");
eq("taking a calendar session out still waits", T.diffLines(['session study when calendar "Study" block reddit.com'], [], 600).removes[0].instant, false);
eq("break every must be shorter than the session", kind("session deep 50m strict break 5m every 50m"), "error");
eq("categories, Pixel actions and conditions are kept", ["block \"games\"", "session deep 50m when charging", "mute instagram", "block reddit.com when charging", "hide public-stories", "block instagram/home"].map(kind), ["foreign", "foreign", "foreign", "foreign", "foreign", "foreign"]);
eq("the note says why", T.parseLine("block reddit.com when wifi \"Home\"", {}).note, "Not on this device: Wi-Fi conditions.");
eq("a define with a Pixel condition marks the lines that use it", (function () {
  var ls = ["define home = wifi \"Home\"", "block reddit.com when home"];
  return T.parseAll(ls).map(function (p) { return p.kind; });
})(), ["define", "foreign"]);
eq("not on this device is never enforced", T.parsedRules(["block \"games\"", "block reddit.com when charging", "block x.com"]).map(function (r) { return r.text; }), ["block x.com"]);
eq("Pixel words used wrongly are still errors", ["block instagram/nonsense", "block reddit.com when focus and", "session deep 99h"].map(kind), ["error", "error", "error"]);

// ---- loosening still waits for lines that do nothing here (sync can't use them to loosen another device early)
var diff = T.diffLines(["block \"games\"", "block x.com"], ["block x.com", "allow \"games\" when weekends"], 3600);
eq("adding a Pixel-only allow waits", diff.adds.map(function (x) { return [x.line, x.instant, x.delaySeconds]; }), [["allow \"games\" when weekends", false, 3600]]);
eq("removing a Pixel-only block waits", diff.removes.map(function (x) { return [x.line, x.instant, x.delaySeconds]; }), [["block \"games\"", false, 3600]]);
diff = T.diffLines(["block com.example.app delay 6h"], [], 60);
eq("its own delay counts", diff.removes[0].delaySeconds, 21600);
diff = T.diffLines([], ["session deep 50m strict", "mute instagram when driving"], 3600);
eq("adding restricting Pixel lines is instant", diff.adds.map(function (x) { return x.instant; }), [true, true]);

print(n + " checks, " + fails + " failed");
