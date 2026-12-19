var self = this;
load(arguments[0] + "/clock.js");
load(arguments[0] + "/suite-core.js");
var S = self.FFSSuite, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }

// ---- delays: stricter wins
var own = function (m) { return { rules: m, websites: m }; };
var r = S.mergeDelays(null, own(60), {});
eq("first device writes its own", r, { delays: own(60), raise: null, lower: null });
r = S.mergeDelays(null, own(60), { rules: 120, websites: 30, apps: 240 });
eq("no base: larger wins, other groups kept, raised at once", r, { delays: { rules: 120, websites: 120, apps: 240 }, raise: 120, lower: null });
r = S.mergeDelays(own(60), own(60), { rules: 120, websites: 60 });
eq("remote raised: apply now", [r.raise, r.lower, r.delays.rules, r.delays.websites], [120, null, 120, 120]);
r = S.mergeDelays(own(60), own(60), { rules: 10, websites: 10 });
eq("remote lowered: queued, file says remote", [r.raise, r.lower, r.delays.rules], [null, 10, 10]);
r = S.mergeDelays(own(60), own(10), own(60));
eq("local lowered (already waited): file takes local", [r.raise, r.lower, r.delays.rules], [null, null, 10]);
r = S.mergeDelays(own(60), own(90), { rules: 30, websites: 60 });
eq("both changed: stricter (local raise) wins", [r.raise, r.lower, r.delays.rules], [null, null, 90]);
r = S.mergeDelays(own(60), own(30), { rules: 90, websites: 60 });
eq("both changed: stricter (remote raise) wins", [r.raise, r.lower, r.delays.rules], [90, null, 90]);
r = S.mergeDelays(own(60), own(60), { rules: 10, websites: 60 });
eq("only one group lowered: device keeps the strictest, nothing queued", [r.raise, r.lower], [null, null]);
r = S.mergeDelays(own(60), own(60), { rules: 120, websites: 60, schedules: 5 });
eq("other groups untouched", r.delays.schedules, 5);

// ---- settings file
var f = S.parseSettingsFile(S.settingsFile({ rules: 60 }, { theme: "dark" }, Date.UTC(2026, 11, 18)));
eq("settings file round trip", [f.delays, f.settings, f.updatedAt], [{ rules: 60 }, { theme: "dark" }, Date.UTC(2026, 11, 18)]);
eq("newer version refused", !!S.parseSettingsFile('{"format":"ffs-settings","version":2}').error, true);
eq("bad delays dropped", S.parseSettingsFile('{"format":"ffs-settings","version":1,"delays":{"rules":-5,"websites":"x","apps":true,"ai":1e9,"curfew":15}}').delays, { ai: 43200, curfew: 15 });

// ---- settings: last writer wins, protection waits, partner only tightens
var R = S.SETTING_RULES, now = 1000000;
var m = S.mergeSettings(null, { theme: "light" }, { theme: "dark" }, R, {}, now - 5, now);
eq("first sync, untouched here: take the gist's", [m.now, m.settings.theme], [{ theme: "dark" }, "dark"]);
m = S.mergeSettings(null, { theme: "light" }, { theme: "dark" }, R, { theme: now - 1 }, now - 5, now);
eq("first sync, changed here later: keep local", [m.now, m.settings.theme], [{}, "light"]);
m = S.mergeSettings({ theme: "light" }, { theme: "light" }, { theme: "dark" }, R, {}, now - 5, now);
eq("only remote changed", m.now, { theme: "dark" });
m = S.mergeSettings({ theme: "system" }, { theme: "light" }, { theme: "dark" }, R, { theme: now - 10 }, now - 5, now);
eq("both changed: newer remote wins", m.now, { theme: "dark" });
m = S.mergeSettings({ theme: "system" }, { theme: "light" }, { theme: "dark" }, R, { theme: now - 1 }, now - 5, now);
eq("both changed: newer local wins", [m.now, m.settings.theme], [{}, "light"]);
var on = { on: true, kind: "ntfy", url: "https://ntfy.sh/a", weekly: false }, off = { on: false, kind: "ntfy", url: "", weekly: false };
m = S.mergeSettings({ notify: on }, { notify: on }, { notify: off }, R, {}, now, now);
eq("notify off from another device waits", [m.now, m.later], [{}, { notify: off }]);
m = S.mergeSettings({ notify: on }, { notify: on }, { notify: Object.assign({}, on, { url: "https://ntfy.sh/b" }) }, R, {}, now, now);
eq("notify redirected waits", Object.keys(m.later), ["notify"]);
m = S.mergeSettings({ notify: off }, { notify: off }, { notify: on }, R, {}, now, now);
eq("notify on applies now", [m.now, m.later], [{ notify: on }, {}]);
var pOn = { on: true, hash: "aa", salt: "bb", fallbackDays: 0 }, pOff = { on: false, hash: "aa", salt: "bb", fallbackDays: 0 };
m = S.mergeSettings({ partner: pOn }, { partner: pOn }, { partner: pOff }, R, {}, now, now);
eq("partner never switched off by sync", [m.now, m.later, m.settings.partner], [{}, {}, pOn]);
m = S.mergeSettings({ partner: pOn }, { partner: pOn }, { partner: { on: true, hash: "cc", salt: "dd", fallbackDays: 0 } }, R, {}, now, now);
eq("partner code never swapped by sync", m.settings.partner, pOn);
m = S.mergeSettings(null, {}, { partner: pOn }, R, {}, now, now);
eq("partner switched on from another device", m.now, { partner: pOn });
m = S.mergeSettings({ partner: pOn }, { partner: pOn }, { partner: Object.assign({}, pOn, { fallbackDays: 3 }) }, R, {}, now, now);
eq("partner fallback added by sync = weaker, refused", m.settings.partner, pOn);
m = S.mergeSettings(null, { theme: "dark" }, { theme: "dark", future: { x: 1 } }, R, {}, now, now);
eq("unknown settings from other apps kept", m.settings.future, { x: 1 });

// ---- lock
var T0 = Date.UTC(2026, 11, 18, 20, 0);
var L1 = S.parseLock(S.lockFile({ id: "L1", from: "abc", until: T0 + 3600000, reason: "exam" }));
eq("lock round trip", [L1.id, L1.until, L1.reason], ["L1", T0 + 3600000, "exam"]);
var st = S.applyLock(null, L1, T0);
eq("new lock applies at once", [st.until, st.applied], [T0 + 3600000, ["L1"]]);
eq("same lock twice: nothing", S.applyLock(st, L1, T0 + 1000), null);
eq("ended lock ignored", S.applyLock(null, L1, T0 + 3600001), null);
var L2 = { id: "L2", from: "x", until: T0 + 600000, reason: "" };
var st2 = S.applyLock(st, L2, T0);
eq("shorter lock never shortens", st2.until, T0 + 3600000);
var L3 = { id: "L3", from: "x", until: T0 + 30 * 86400000, reason: "" };
eq("far lock cut to 7 days", S.applyLock(null, L3, T0).until, T0 + 7 * 86400000);
eq("lockedUntil", [S.lockedUntil(st, T0 + 10), S.lockedUntil(st, T0 + 3600000)], [T0 + 3600000, 0]);
eq("deleting lock.json unlocks nothing", S.applyLock(st, null, T0), null);
eq("bad lock files", [S.parseLock("{}"), S.parseLock('{"format":"ffs-lock","version":1,"id":"a","until":"soon"}'), S.parseLock('{"format":"ffs-lock","version":2,"id":"a","until":"2026-01-01T00:00:00Z"}')], [null, null, null]);
var nl = S.newLock("dev", T0, 60, "x", function () { return 7; });
eq("newLock", [nl.until - T0, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(nl.id)], [3600000, true]);
S._setCachedLock(st);
eq("lockedNow from cache", S.lockedNow(T0 + 5), T0 + 3600000);

// ---- devices
var dev = { id: "ab12", name: "Edge on Mac", kind: "edge", app: "Focus Filter Suite 2.80.0", locked: false, lockUntil: null, downtime: true, protection: "ok", focusSession: null };
var pd = S.parseDevice(S.deviceFile(dev, T0));
eq("device round trip", [pd.id, pd.kind, pd.downtime, pd.at], ["ab12", "edge", true, T0]);
eq("device file name", S.deviceFileName("ab/../12"), "device-ab12.json");
eq("row downtime", S.deviceRow(pd, T0 + 60000, "zz").state, "downtime");
eq("row stale after 15 min", [S.deviceRow(pd, T0 + 16 * 60000, "zz").state, S.deviceRow(pd, T0 + 16 * 60000, "zz").seen], ["stale", "not seen for 16 m"]);
eq("row self", S.deviceRow(pd, T0, "ab12").name, "Edge on Mac (this browser)");
var lk = S.parseDevice(S.deviceFile(Object.assign({}, dev, { locked: true, lockUntil: T0 + 600000 }), T0));
eq("row locked", S.deviceRow(lk, T0 + 1000, "").state, "locked");
eq("row lock ended", S.deviceRow(lk, T0 + 700000, "").state, "downtime");
eq("bad device", S.parseDevice('{"format":"ffs-device","version":1}'), null);
eq("unknown kind", S.parseDevice('{"format":"ffs-device","version":1,"id":"q","kind":"toaster"}').kind, "other");


// ---- lock.json session (SUITE-SPEC.md §9): kept through a round trip; here it becomes a lock named after it
var LS = S.parseLock(S.lockFile({ id: "S1", from: "px", until: T0 + 3000000, reason: "", session: { name: "Deep work", minutes: 50, strict: true } }));
eq("session round trip", LS.session, { name: "Deep work", minutes: 50, strict: true });
var stS = S.applyLock(null, LS, T0);
eq("an unknown session applies as a lock with its name as the reason", [stS.until, stS.reason], [T0 + 3000000, "Deep work"]);
eq("a bad session is left out, the lock still applies", S.parseLock('{"format":"ffs-lock","version":1,"id":"z","until":"2030-01-01T00:00:00Z","session":{"minutes":5}}').session, undefined);
eq("a session can't shorten a running lock", S.applyLock(st, { id: "S2", from: "x", until: T0 + 60000, reason: "", session: { name: "Short", minutes: 1, strict: false } }, T0).until, T0 + 3600000);
eq("newLock with a session", S.newLock("dev", T0, 50, "", function () { return 1; }, { name: "Deep work", minutes: 50, strict: true }).session.name, "Deep work");
eq("plain locks write no session", JSON.parse(S.lockFile({ id: "a", from: "b", until: T0, reason: "" })).session, undefined);

// ---- days in the device file, and History's "This week, all devices"
var N = new Date(2026, 11, 19, 15, 0).getTime(), k0 = S.dayKeyOf(N), k1 = S.dayKeyOf(N - 86400000);
var hist = {}; hist[k0] = { secs: { "a.com": 1800, "b.com@week": 999 }, strikes: { "a.com": 3, "b.com": 2 } }; hist[k1] = { s: 600, k: 1 };
var md = S.myDays(hist, [{ s: N - 3600000, e: N - 600000 }, { s: N - 86400000 - 1200000, e: N - 86400000 }], N);
eq("my days: 7 of them", Object.keys(md).length, 7);
eq("my days today", md[k0], { focusMinutes: 50, blocked: 5, limitedMinutes: 30 });
eq("my days yesterday (old record shape)", md[k1], { focusMinutes: 20, blocked: 1, limitedMinutes: 10 });
var dd = S.parseDevice(S.deviceFile(Object.assign({}, dev, { days: md }), N));
eq("days round trip", dd.days[k0], { focusMinutes: 50, blocked: 5, limitedMinutes: 30 });
eq("bad days dropped", S.cleanDays({ "x": { blocked: 1 }, "2026-12-19": { blocked: -4, focusMinutes: "7", limitedMinutes: 1e9 } }), { "2026-12-19": { focusMinutes: 7, blocked: 0, limitedMinutes: 0 } });
var other = { id: "px", name: "Pixel", kind: "android", days: {} }; other.days[k0] = { focusMinutes: 10, blocked: 2, limitedMinutes: 5 }; other.days["2026-11-01"] = { focusMinutes: 999, blocked: 999, limitedMinutes: 999 };
var wk = S.weekAll([dd, other, { id: "q", name: "Old", kind: "mac" }], N);
eq("week all devices: total", wk.total, { focusMinutes: 80, blocked: 8, limitedMinutes: 45 });
eq("week all devices: rows (devices without days left out)", wk.rows.map(function (r) { return [r.name, r.blocked]; }), [["Edge on Mac", 6], ["Pixel", 2]]);

// ---- the focus log behind `days`
var F0 = 1766000000000;
var lg = S.logFocus([], null, { topic: "x", started: F0, until: F0 + 3600000, endAt: null }, F0);
eq("focus log: a session starts", lg, [{ s: F0, e: F0 + 3600000 }]);
lg = S.logFocus(lg, { topic: "x", started: F0, until: F0 + 3600000 }, { topic: "x", started: F0, until: F0 + 3600000, endAt: F0 + 1800000 }, F0 + 60000);
eq("focus log: ending early moves the end", lg, [{ s: F0, e: F0 + 1800000 }]);
lg = S.logFocus(lg, { topic: "x", started: F0, until: F0 + 3600000, endAt: F0 + 1800000 }, undefined, F0 + 600000);
eq("focus log: removed early stops now", lg, [{ s: F0, e: F0 + 600000 }]);
eq("focus log: old entries dropped", S.logFocus([{ s: F0 - 20 * 86400000, e: F0 - 20 * 86400000 + 60000 }], null, null, F0), []);

// ---- status at a glance (SUITE-SPEC.md §8)
eq("free", S.glance({}, T0), { state: "free", word: "Free", tone: "muted", until: null, left: null });
eq("locked by lock everywhere", S.glance({ lockUntil: T0 + 600000, waitingUntil: T0 + 60000 }, T0).state, "locked");
eq("locked: time to the latest end", S.glance({ lockUntil: T0 + 600000, downtimeUntil: T0 + 900000 }, T0).left, 900000);
eq("locked with no known end", S.glance({ ruleLockUntil: Infinity }, T0).left, null);
eq("waiting", S.glance({ waitingUntil: T0 + 120000 }, T0), { state: "waiting", word: "Waiting", tone: "orange", until: T0 + 120000, left: 120000 });
eq("waiting for a partner (no time)", S.glance({ waiting: true }, T0).state, "waiting");
eq("ended things are free", S.glance({ lockUntil: T0 - 1, sessionUntil: T0 }, T0).state, "free");
var TT = { parsedRules: function (ls) { return ls.map(function (l) { return { action: l }; }); }, downtimeActive: function (rules, c) { return rules.some(function (r) { return r.action === "downtime"; }) && c.now < T0 + 1800000; } };
self.FFSRules = { matches: function () { return false; } };
eq("glance here: downtime ends in 30 m", (function () { var g = S.glanceHere(TT, ["downtime"], null, null, [], null, T0); return [g.state, g.left]; })(), ["locked", 1800000]);
eq("glance here: a focus session", S.glanceHere(TT, [], null, { until: T0 + 600000, endAt: null }, [], null, T0).left, 600000);
eq("glance here: waiting, a held change has no time", [S.glanceHere(TT, [], null, null, [{ applyAt: T0 + 60000 }, { applyAt: T0 + 5000 }], function (p) { return p.applyAt === T0 + 5000; }, T0).left, S.glanceHere(TT, [], null, null, [{ applyAt: T0 - 5 }], null, T0).left], [60000, null]);
eq("firstOff", [S.firstOff(function (t) { return t < T0 + 150000; }, T0, 3600000, 60000), S.firstOff(function () { return false; }, T0, 1, 1), S.firstOff(function () { return true; }, T0, 120000, 60000)], [T0 + 180000, 0, Infinity]);

// protection health on Today (SUITE-SPEC §10): shown even while a device is locked
var nowR = Date.now();
eq("locked and needs attention", S.deviceRow({ id: "a", name: "Mac", kind: "mac", at: nowR, locked: true, lockUntil: null, downtime: false, protection: "warn" }, nowR, "b").status, "Locked · needs attention");
eq("downtime and protection off", S.deviceRow({ id: "a", name: "Pixel", kind: "android", at: nowR, locked: false, downtime: true, protection: "off" }, nowR, "b").status, "Downtime · protection off");
eq("fine is fine", S.deviceRow({ id: "a", name: "Pixel", kind: "android", at: nowR, locked: false, downtime: false, protection: "ok" }, nowR, "b").status, "Fine");
print(n + " checks, " + fails + " failed");
