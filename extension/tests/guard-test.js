var self = this, window = this, globalThis = this;
var d = arguments[0];
["limits-core.js", "quiet-core.js", "sleep-core.js", "rules-core.js", "rules-text.js", "rules-explain.js", "rules-edits.js", "suite-core.js"].forEach(function (f) { load(d + "/" + f); });
var S = FFSSuite, T = FFSRulesText, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }
var now = Date.UTC(2026, 11, 18, 12, 0);
var sites = function (lines, delay) { return { rules: { lines: lines, delaySeconds: delay, cleanSlate: 1, migrated: true } }; };
var due = function (p) { return p.applyAt <= now; };
var g;

g = S.guardRules(T, sites(["block reddit.com"], 3600), sites(["block reddit.com", "block x.com"], 3600), [], now, due);
eq("adding a block is fine", g, null);
g = S.guardRules(T, sites(["block reddit.com", "block x.com"], 3600), sites(["block reddit.com"], 3600), [], now, due);
eq("removing a block without waiting is undone", [g && g.lines, g && g.undone], [["block reddit.com", "block x.com"], ["removed block x.com"]]);
g = S.guardRules(T, sites(["block reddit.com", "block x.com"], 3600), sites(["block reddit.com"], 3600), [{ list: "rulesLine", action: "remove", value: "block x.com", applyAt: now - 1 }], now, due);
eq("removing after its wait is fine", g, null);
g = S.guardRules(T, sites(["block reddit.com", "block x.com"], 3600), sites(["block reddit.com"], 3600), [{ list: "rulesLine", action: "remove", value: "block x.com", applyAt: now + 600000 }], now, due);
eq("removing before the wait ends is undone", g && g.undone, ["removed block x.com"]);
g = S.guardRules(T, sites(["block reddit.com"], 3600), sites(["block reddit.com", "allow reddit.com/r/learnmath"], 3600), [], now, due);
eq("adding an allow without waiting is undone", [g && g.lines, g && g.undone], [["block reddit.com"], ["added allow reddit.com/r/learnmath"]]);
g = S.guardRules(T, sites(["block reddit.com", "block x.com"], 0), sites(["block reddit.com"], 0), [], now, due);
eq("delay 0: removing is instant", g, null);
g = S.guardRules(T, sites(["block reddit.com"], 3600), sites(["block reddit.com"], 60), [], now, due);
eq("lowering the delay without waiting is undone", [g && g.delaySeconds, g && g.undone], [3600, ["delay lowered to 60 s"]]);
g = S.guardRules(T, sites(["block reddit.com"], 3600), sites(["block reddit.com"], 60), [{ site: "rules", list: "delay", value: 60, applyAt: now - 5 }], now, due);
eq("lowering the delay after its wait is fine", g, null);
g = S.guardRules(T, sites(["block reddit.com"], 60), sites(["block reddit.com"], 7200), [], now, due);
eq("raising the delay is fine", g, null);
g = S.guardRules(T, sites(["block x.com trial until 2026-12-18T11:00"], 3600), sites([], 3600), [], now, due);
eq("a finished trial line may go", g, null);
g = S.guardRules(T, sites(["block x.com trial until 2026-12-18T13:00"], 3600), sites([], 3600), [], now, due);
eq("an unfinished trial line may not", g && g.undone, ["removed block x.com trial until 2026-12-18T13:00"]);
g = S.guardRules(T, { rules: { lines: ["block a.com"], delaySeconds: 3600 } }, sites([], 3600), [], now, due);
eq("the one-time clean slate is not guarded", g, null);
g = S.guardRules(T, sites(["block reddit.com"], 3600), sites(["block reddit.com", "# a note"], 3600), [], now, due);
eq("adding a comment is fine", g, null);
g = S.guardRules(T, sites(["block reddit.com", "block x.com"], 3600), sites(["block reddit.com"], 3600), [{ list: "rulesLine", action: "remove", value: "block x.com", applyAt: now - 1 }], now, function () { return false; });
eq("partner hasn't approved: undone", g && g.undone, ["removed block x.com"]);

// the old testing switch can no longer turn delays off
T.setDelaysOff(true);
eq("setDelaysOff is inert", T.delaysOff(), false);

print(n + " checks, " + fails + " failed");
