// Named sessions, breaks and warnings (SUITE-SPEC.md §10): session-core.js.
var self = this, window = this, globalThis = this;
var d = arguments[0];
["clock.js", "limits-core.js", "quiet-core.js", "sleep-core.js", "rules-core.js", "rules-text.js", "session-core.js"].forEach(function (f) { load(d + "/" + f); });
var S = FFSSession, T = FFSRulesText, F = FFSFormat, L = FFSLimits, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }
var M = 60000, t0 = new Date(2026, 11, 19, 9, 0, 0).getTime();
var specs = S.specs(T, ["session Deep-work 50m strict break 5m every 25m block reddit.com, instagram", "session study 45m strict break 10m only wikipedia.org", "session read 30m", "block x.com"]);
eq("specs from lines", specs.map(function (s) { return s.name; }), ["Deep-work", "study", "read"]);
eq("found by name, ignoring case, spaces, - and _", S.find(specs, "deep work").name, "Deep-work");
var st = S.start(S.find(specs, "deep work"), t0);
eq("ends after its length", st.until - t0, 50 * M);
// every: work 25, break 5, work 20 (the session ends at 50)
eq("working at 10 m", S.phase(st, t0 + 10 * M).onBreak, false);
eq("next break at 25 m", (S.phase(st, t0 + 10 * M).nextBreak - t0) / M, 25);
eq("on a break at 27 m", S.phase(st, t0 + 27 * M).onBreak, true);
eq("break ends at 30 m", (S.phase(st, t0 + 27 * M).breakEnds - t0) / M, 30);
eq("working again at 31 m", S.phase(st, t0 + 31 * M).onBreak, false);
eq("no break past the end", S.phase(st, t0 + 49 * M).nextBreak, null);
eq("over at 50 m", S.phase(st, t0 + 50 * M).on, false);
// blocks pause during a break
eq("blocks reddit while working", !!S.blocks(st, "www.reddit.com", "/r/x", t0 + 5 * M, L), true);
eq("blocks instagram (the Pixel's word)", !!S.blocks(st, "instagram.com", "/", t0 + 5 * M, L), true);
eq("leaves other sites", S.blocks(st, "wikipedia.org", "/", t0 + 5 * M, L), null);
eq("paused during the break", S.blocks(st, "reddit.com", "/", t0 + 27 * M, L), null);
eq("nothing after the end", S.blocks(st, "reddit.com", "/", t0 + 51 * M, L), null);
// strict: can't end early, even on a break
eq("strict can't end early", !!S.endEarly(st, t0 + 27 * M, 0).error, true);
// only + one break taken by hand
var st2 = S.start(S.find(specs, "study"), t0);
eq("only: other sites blocked", !!S.blocks(st2, "news.com", "/", t0 + M, L), true);
eq("only: the named site open", S.blocks(st2, "en.wikipedia.org", "/wiki/x", t0 + M, L), null);
eq("one break can be taken", S.phase(st2, t0 + M).canBreak, true);
var b = S.takeBreak(st2, t0 + 5 * M).st;
eq("on that break", S.phase(b, t0 + 10 * M).onBreak, true);
eq("only-list paused on the break", S.blocks(b, "news.com", "/", t0 + 10 * M, L), null);
eq("back after it", !!S.blocks(b, "news.com", "/", t0 + 16 * M, L), true);
eq("not twice", !!S.takeBreak(b, t0 + 20 * M).error, true);
// not strict: ending early waits the delay
var st3 = S.start(S.find(specs, "read"), t0);
eq("ending waits the delay", (S.endEarly(st3, t0 + M, 600).st.endAt - t0) / M, 11);
eq("no break in a session without one", !!S.takeBreak(st3, t0).error, true);
// start HH:MM days
var sp = S.specs(T, ["session am 30m start 09:00 weekdays"])[0];
var fri = new Date(2026, 11, 18, 9, 1).getTime(), sat = new Date(2026, 11, 19, 9, 1).getTime();
eq("due on a weekday", S.dueStart(sp, fri, null), true);
eq("not on Saturday", S.dueStart(sp, sat, null), false);
eq("not twice", S.dueStart(sp, fri, fri - 30000), false);

// warnings: the spec's words, at 10 m and 1 m
var shown = {};
var ev = [{ kind: "lock", at: t0 + 10 * M }, { kind: "downtime", at: t0 + 45000 }, { kind: "limit", at: t0 + 9.5 * M, what: "reddit.com" }, { kind: "sessionEnd", at: t0 + 30 * M, what: "Deep work" }];
var w = S.due(ev, t0, shown, F);
eq("words", w.map(function (x) { return x.text; }), ["Locks in 10 m", "Downtime in 1 m", "Limit for reddit.com reached in 10 m"]);
w.forEach(function (x) { x.keys.forEach(function (k) { shown[k] = true; }); });
eq("each once", S.due(ev, t0 + 20000, shown, F).length, 0);
eq("then the 1 m one", S.due(ev, t0 + 9 * M + 5000, shown, F).map(function (x) { return x.text; }), ["Locks in 1 m", "Limit for reddit.com reached in 1 m"]);
eq("session end words", S.due([{ kind: "sessionEnd", at: t0 + M, what: "Deep work" }, { kind: "breakEnd", at: t0 + 10 * M }], t0, {}, F).map(function (x) { return x.text; }), ["Session Deep work ends in 1 m", "Break ends in 10 m"]);
eq("nothing far off", S.due([{ kind: "lock", at: t0 + 30 * M }], t0, {}, F).length, 0);
// rule events: downtime starting in 8 minutes
var dr = T.parsedRules(["downtime when 09:08-10:00"]);
var re = S.ruleEvents(T, dr, t0);
eq("downtime start found", re.length === 1 && re[0].kind === "downtime" && (re[0].at - t0) / M <= 8 && (re[0].at - t0) / M > 7, true);
eq("downtime end found", S.ruleEvents(T, dr, new Date(2026, 11, 19, 9, 55).getTime())[0].kind, "downtimeEnd");
eq("session events", S.sessionEvents(st, specs, t0 + 10 * M).map(function (e) { return e.kind; }), ["sessionEnd", "breakStart"]);
print(n + " checks, " + fails + " failed");
