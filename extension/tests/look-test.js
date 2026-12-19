// Look and words (SUITE-SPEC.md §8): the duration and time formatter, the five accents, and help text length.
var self = this, window = this, globalThis = this;
var d = arguments[0];
load(d + "/clock.js"); load(d + "/look-core.js");
var F = FFSFormat, K = FFSLook, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }

// ---- durations: the spec's exact strings, the largest two units
eq("45 s", F.dur(45), "45 s");
eq("12 m", F.dur(12 * 60), "12 m");
eq("1 h 5 m", F.dur(3900), "1 h 5 m");
eq("2 d 3 h", F.dur(2 * 86400 + 3 * 3600), "2 d 3 h");
eq("largest two units only", F.dur(2 * 86400 + 3 * 3600 + 58 * 60), "2 d 3 h");
eq("a zero second unit is left out", [F.dur(3600), F.dur(86400 + 60)], ["1 h", "1 d"]);
eq("zero", F.dur(0), "0 s");
// SUITE-SPEC §10: a part minute counts as a whole one; under a minute shows seconds
eq("12 m 5 s is 13 m", F.dur(12 * 60 + 5), "13 m");
eq("59.2 s is 60 s -> 1 m", [F.dur(59), F.dur(59.2), F.dur(60)], ["59 s", "1 m", "1 m"]);
eq("1 h 4 m 1 s is 1 h 5 m", F.dur(3600 + 4 * 60 + 1), "1 h 5 m");
eq("59 m 30 s is 1 h", F.dur(59 * 60 + 30), "1 h");
eq("days: the hours are whole hours", F.dur(2 * 86400 + 3 * 3600 + 10 * 60), "2 d 3 h");
eq("mins rounds a part minute up", [F.mins(0.5), F.mins(12.1), F.mins(90)], ["30 s", "13 m", "1 h 30 m"]);
eq("negative is 0 s", F.dur(-5), "0 s");
eq("minutes", [F.mins(65), F.mins(0.4), F.mins(1440)], ["1 h 5 m", "24 s", "1 d"]);
eq("time left rounds up to the minute", [F.left(30000), F.left(61000), F.left(3600000)], ["30 s", "2 m", "1 h"]);
eq("24-hour time", [F.time(new Date(2026, 11, 19, 21, 30).getTime()), F.time(new Date(2026, 11, 19, 7, 5).getTime())], ["21:30", "07:05"]);
eq("another day", F.when(new Date(2026, 11, 20, 9, 0).getTime(), new Date(2026, 11, 19, 21, 0).getTime()), "Sun 20 Dec 09:00");
eq("today", F.when(new Date(2026, 11, 19, 22, 0).getTime(), new Date(2026, 11, 19, 21, 0).getTime()), "22:00");

// ---- accents: five, no custom colour; old choices move to the nearest
eq("the five", Object.keys(K.ACCENTS), ["blue", "indigo", "purple", "teal", "graphite"]);
eq("spec values", [K.ACCENTS.blue, K.ACCENTS.indigo, K.ACCENTS.purple, K.ACCENTS.teal, K.ACCENTS.graphite], [["#0062cc", "#4a9cff"], ["#4b49c8", "#8583ff"], ["#8a3fc7", "#c38bff"], ["#00788a", "#3cc8d9"], ["#4a4a50", "#b8b8bf"]]);
var state = ["#c4231a", "#ff6961", "#9a5200", "#ffa53d", "#1e7a34", "#4cd471"];
eq("no accent is a state colour", Object.keys(K.ACCENTS).some(function (k) { return state.indexOf(K.ACCENTS[k][0]) !== -1 || state.indexOf(K.ACCENTS[k][1]) !== -1; }), false);
eq("names kept", ["blue", "teal", "GRAPHITE"].map(function (x) { return K.nearestAccent(x); }), ["blue", "teal", "graphite"]);
eq("old names move", ["pink", "green", "red", "orange"].map(function (x) { return K.nearestAccent(x); }), ["purple", "teal", "purple", "purple"]);
eq("own colours move", [K.nearestAccent("custom", "#7a5cff"), K.nearestAccent("#00ffee"), K.nearestAccent("#0000ff"), K.nearestAccent("custom", "nonsense"), K.nearestAccent(undefined)], ["indigo", "teal", "indigo", "blue", "blue"]);
eq("a grey goes to graphite", K.nearestAccent("#777777"), "graphite");
eq("prefs normalised", K.normalize({ theme: "dark", accent: "custom", custom: "#00788a", text: "huge", toolbar: "settings", corners: 3 }), { theme: "dark", accent: "teal", text: "default", blackBlock: false });
eq("text sizes", Object.keys(K.SIZES), ["small", "default", "large"]);

// ---- help text: one sentence (140 characters at most), then More. Every hint in options.html is checked, as the
// page shows it: layout-ui.js keeps the first sentence and puts the rest behind "More".
var html = readFile(d + "/options.html");
var re = /<(p|div|span|small)\b[^>]*class="[^"]*\b(hint|intro)\b[^"]*"[^>]*>([\s\S]*?)<\/\1>/g, m, long = [];
while ((m = re.exec(html))) {
  var text = m[3].replace(/<[^>]+>/g, "").replace(/&[a-z]+;/g, "x").replace(/\s+/g, " ").trim();
  if (!text) continue;
  var first = /^(.{20,}?[.!?])(\s+\S|$)/.exec(text);
  var shown = first ? first[1] : text;
  if (shown.length > 140) long.push(shown.slice(0, 80) + "… (" + shown.length + ")");
}
eq("every help text's first sentence is 140 characters or less", long, []);
var ui = ["today-ui.js", "layout-ui.js", "rules-ui.js", "extras-ui.js", "delay-ui.js", "limits-ui.js", "partner-ui.js", "notify-ui.js", "suite-ui.js", "tools-ui.js", "guide-ui.js"].map(function (f) { return readFile(d + "/" + f); }).join("\n");
var hre = /el\("(?:p|div)", "(?:hint|ffs-td-foot)[^"]*", "([^"]+)"\)/g, hl = [];
while ((m = hre.exec(ui))) { var t = m[1], f1 = /^(.{20,}?[.!?])(\s+\S|$)/.exec(t); var s1 = f1 ? f1[1] : t; if (s1.length > 140 || (f1 && t.length > 140)) hl.push(t.slice(0, 80) + "… (" + t.length + ")"); }
eq("help written by the scripts: one short sentence (longer ones go behind More)", hl, []);

// ---- clean-day calendar (SUITE-SPEC §10)
if (typeof FFSLimits === "undefined") load(d + "/limits-core.js");
var hist = { "2026-12-15": { s: 100, k: 0 }, "2026-12-16": { s: 50, k: 3 }, "2026-12-17": { s: 0, k: 0 } };
var gm = FFSLimits.monthGrid(hist, 2026, 11, new Date(2026, 11, 18, 15).getTime());
eq("calendar title", gm.title, "December 2026");
eq("1 December 2026 is a Tuesday: one empty cell first", [gm.weeks[0][0], gm.weeks[0][1].day], [null, 1]);
var cell = function (dd) { var out = null; gm.weeks.forEach(function (w) { w.forEach(function (c) { if (c && c.day === dd) out = c; }); }); return out; };
eq("states", [14, 15, 16, 17, 18, 19].map(function (x) { return cell(x).state; }), ["untracked", "clean", "blocked", "clean", "clean", "future"]);
eq("today outlined", [cell(18).today, cell(17).today], [true, false]);
eq("counts", [gm.clean, gm.tracked], [3, 4]);
eq("whole weeks", gm.weeks.every(function (w) { return w.length === 7; }), true);
// ---- accessibility: muted text at least 4.5:1 on cards in both themes
var css = readFile(d + "/ui-family.css");
function lum(h) { var c = [1, 3, 5].map(function (i) { var v = parseInt(h.substr(i, 2), 16) / 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); }); return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]; }
function ratio(a, b) { var x = lum(a), y = lum(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); }
[/html\[data-theme\] \{([^}]*)\}/, /html\[data-theme="dark"\] \{([^}]*)\}/].forEach(function (re, i) {
  var v = {}, m = re.exec(css)[1];
  m.replace(/--([a-z0-9]+):(#[0-9a-f]{6})/g, function (_, k, c) { v[k] = c; });
  eq((i ? "dark" : "light") + ": muted on cards is 4.5:1 or more", ratio(v.muted, v.surface) >= 4.5 && ratio(v.muted, v.surface2) >= 4.5, true);
  eq((i ? "dark" : "light") + ": a clean day's number is readable", ratio(i ? "#111113" : "#ffffff", v.green) >= 4.5, true);
});
print(n + " checks, " + fails + " failed");
