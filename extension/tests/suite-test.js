var self = this;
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
eq("row stale after 15 min", [S.deviceRow(pd, T0 + 16 * 60000, "zz").state, S.deviceRow(pd, T0 + 16 * 60000, "zz").seen], ["stale", "not seen for 16 min"]);
eq("row self", S.deviceRow(pd, T0, "ab12").name, "Edge on Mac (this browser)");
var lk = S.parseDevice(S.deviceFile(Object.assign({}, dev, { locked: true, lockUntil: T0 + 600000 }), T0));
eq("row locked", S.deviceRow(lk, T0 + 1000, "").state, "locked");
eq("row lock ended", S.deviceRow(lk, T0 + 700000, "").state, "downtime");
eq("bad device", S.parseDevice('{"format":"ffs-device","version":1}'), null);
eq("unknown kind", S.parseDevice('{"format":"ffs-device","version":1,"id":"q","kind":"toaster"}').kind, "other");

print(n + " checks, " + fails + " failed");
