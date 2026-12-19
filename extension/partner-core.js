// partner-core.js — partner lock. When it is on, a loosening change that has waited out its delay still needs
// the partner's code. Only a salted hash of the code is stored (storage.sync key "partner"), never the code.
// Shared by the background page (which applies due changes) and the settings page.
(function (root) {
  "use strict";
  var KEY = "partner";
  var TRIES_KEY = "ffs_partner_tries_v1";
  var ITER = 120000;
  var MAX_TRIES = 5, LOCK_MS = 15 * 60000;

  function hex(buf) { return Array.prototype.map.call(new Uint8Array(buf), function (b) { return (b < 16 ? "0" : "") + b.toString(16); }).join(""); }
  function randomSalt() { var a = new Uint8Array(16); crypto.getRandomValues(a); return hex(a); }
  function fromHex(h) { var a = new Uint8Array(h.length / 2); for (var i = 0; i < a.length; i++) a[i] = parseInt(h.substr(i * 2, 2), 16); return a; }
  async function hashCode(code, saltHex, iter) {
    var enc = new TextEncoder();
    var key = await crypto.subtle.importKey("raw", enc.encode(String(code)), "PBKDF2", false, ["deriveBits"]);
    var bits = await crypto.subtle.deriveBits({ name: "PBKDF2", salt: fromHex(saltHex), iterations: iter || ITER, hash: "SHA-256" }, key, 256);
    return hex(bits);
  }

  function active(p) { return !!(p && p.on && p.hash && p.salt); }

  // Is this waiting change allowed to apply now? (time is up, and the partner said yes or the fallback passed)
  function itemDue(item, now, partner, delaysOff) {
    if (!(delaysOff || now >= item.applyAt)) return false;
    if (!active(partner)) return true;
    if (item.approved) return true;
    var fb = Number(partner.fallbackDays) || 0;
    return fb > 0 && now >= item.applyAt + fb * 86400000;
  }

  // "waiting" (needs the code), or "" when nothing is holding it
  function holdingReason(item, now, partner) {
    if (!active(partner) || item.approved || now < item.applyAt) return "";
    var fb = Number(partner.fallbackDays) || 0;
    return fb > 0 ? "waiting for your partner's code (applies by itself after " + fb + " more days)" : "waiting for your partner's code";
  }

  async function load() {
    try { return (await chrome.storage.sync.get(KEY))[KEY] || null; } catch (e) { return null; }
  }

  async function check(code, p) {
    var cfg = p || (await load());
    if (!active(cfg)) return { ok: false, reason: "off" };
    var now = Date.now();
    var t = ((await chrome.storage.local.get(TRIES_KEY))[TRIES_KEY]) || { n: 0, until: 0 };
    if (t.until && now < t.until) return { ok: false, reason: "locked", waitMs: t.until - now };
    var h = await hashCode(code, cfg.salt, cfg.iter);
    if (h === cfg.hash) {
      await chrome.storage.local.set({ [TRIES_KEY]: { n: 0, until: 0 } });
      if (!(await localPub(cfg))) await rememberKey(code, cfg); // so approvals from other devices can be checked here
      return { ok: true };
    }
    t.n = (t.n || 0) + 1;
    if (t.n >= MAX_TRIES) { t.until = now + LOCK_MS; t.n = 0; }
    await chrome.storage.local.set({ [TRIES_KEY]: t });
    return { ok: false, reason: t.until && now < t.until ? "locked" : "wrong", waitMs: t.until ? t.until - now : 0 };
  }

  async function enable(code, fallbackDays) {
    code = String(code || "");
    if (code.length < 6) throw new Error("The partner code needs at least 6 characters.");
    var salt = randomSalt();
    var cfg = { on: true, salt: salt, iter: ITER, hash: await hashCode(code, salt, ITER), fallbackDays: Math.max(0, Math.min(365, Math.floor(Number(fallbackDays) || 0))), since: Date.now() };
    await chrome.storage.sync.set({ [KEY]: cfg });
    await rememberKey(code, cfg);
    return cfg;
  }
  async function disable(code) {
    var r = await check(code);
    if (!r.ok) return r;
    await chrome.storage.sync.remove(KEY);
    return r;
  }
  async function setFallback(code, days) {
    var cfg = await load();
    var r = await check(code, cfg);
    if (!r.ok) return r;
    cfg.fallbackDays = Math.max(0, Math.min(365, Math.floor(Number(days) || 0)));
    await chrome.storage.sync.set({ [KEY]: cfg });
    return r;
  }

  // ---------- approval from any device (SUITE-SPEC §10): requests.json and approvals.json in the gist ----------
  // A waiting change held for the partner is listed in requests.json as { id: "<device>:<pending id>", from, change, at }.
  // The partner types the code on ANY of the user's devices; that device writes { id, by, at, step, proof } to
  // approvals.json. The code is never written: proof is an Ed25519 signature of "ffs-approval|1|ID|STEP" with a key
  // made from the code (PBKDF2), and each device checks it against the public key it worked out itself the last time
  // the code was typed there (never one read from the gist, so editing the gist can't forge an approval). The device
  // that asked accepts an approval only for one of its own waiting changes, with a time step (30 s) later than any it
  // has used, not from the future and not older than 7 days: an approval can't be used twice or for another change.
  // The Pixel's approvals (TOTP and HMAC, 64-character proofs) are a different key; the two are told apart by length.
  var REQUESTS = "requests.json", APPROVALS = "approvals.json";
  var PUB_KEY = "ffs_partner_pub_v1", STEP_KEY = "ffs_partner_step_v1";
  var STEP_MS = 30000, MAX_AGE_MS = 7 * 86400000, MAX_ITEMS = 200;
  var PKCS8_ED25519 = "302e020100300506032b657004220420";
  function stepOf(ms) { return Math.floor(ms / STEP_MS); }
  function b64uToHex(s) { var b = atob(String(s).replace(/-/g, "+").replace(/_/g, "/")); var h = ""; for (var i = 0; i < b.length; i++) h += (b.charCodeAt(i) < 16 ? "0" : "") + b.charCodeAt(i).toString(16); return h; }
  async function keysFromCode(code, cfg) {
    var enc = new TextEncoder();
    var base = await crypto.subtle.importKey("raw", enc.encode(String(code)), "PBKDF2", false, ["deriveBits"]);
    var seed = new Uint8Array(await crypto.subtle.deriveBits({ name: "PBKDF2", salt: enc.encode("ffs-approval-key|" + cfg.salt), iterations: cfg.iter || ITER, hash: "SHA-256" }, base, 256));
    var der = fromHex(PKCS8_ED25519 + hex(seed));
    var priv = await crypto.subtle.importKey("pkcs8", der, { name: "Ed25519" }, true, ["sign"]);
    var jwk = await crypto.subtle.exportKey("jwk", priv);
    return { priv: priv, pub: b64uToHex(jwk.x) };
  }
  function message(id, step) { return new TextEncoder().encode("ffs-approval|1|" + id + "|" + step); }
  // After a correct code here: remember the public key that goes with it (for checking approvals from other devices).
  async function rememberKey(code, cfg) {
    try { var k = await keysFromCode(code, cfg); await chrome.storage.local.set({ [PUB_KEY]: { hash: cfg.hash, pub: k.pub } }); return k; } catch (e) { return null; }
  }
  async function localPub(cfg) {
    try { var r = (await chrome.storage.local.get(PUB_KEY))[PUB_KEY]; return r && cfg && r.hash === cfg.hash ? r.pub : null; } catch (e) { return null; }
  }
  // The partner typed `code` here to approve request `id` (another device's): -> { approval } or { error }
  async function approveRemote(code, id, by, nowMs) {
    var cfg = await load();
    var r = await check(code, cfg);
    if (!r.ok) return { error: r.reason, waitMs: r.waitMs };
    var k = await rememberKey(code, cfg);
    if (!k) return { error: "This browser can't make the approval (it needs Ed25519 signatures)." };
    var step = stepOf(nowMs);
    var sig = await crypto.subtle.sign({ name: "Ed25519" }, k.priv, message(id, step));
    return { approval: { id: String(id), by: String(by || "").slice(0, 80), at: nowMs, step: step, proof: hex(sig) } };
  }
  // Pure part of accepting: the right request, an unused step, not stale, a proof of the right shape. -> bool
  function approvalFits(a, mine, lastStep, nowMs) {
    if (!a || mine.indexOf(a.id) === -1) return false;
    var cur = stepOf(nowMs);
    if (!(a.step > (lastStep || 0)) || a.step > cur + 1) return false;
    if ((cur - a.step) * STEP_MS > MAX_AGE_MS) return false;
    return /^[0-9a-f]{128}$/.test(String(a.proof || ""));
  }
  async function verify(pubHex, a) {
    try {
      var key = await crypto.subtle.importKey("raw", fromHex(pubHex), { name: "Ed25519" }, false, ["verify"]);
      return await crypto.subtle.verify({ name: "Ed25519" }, key, fromHex(a.proof), message(a.id, a.step));
    } catch (e) { return false; }
  }
  // On the device that asked: which of `approvals` approve its own waiting requests `mine`? -> [{ id, step }], in step order
  async function acceptApprovals(approvals, mine, cfg, nowMs) {
    var pub = await localPub(cfg);
    if (!pub) return [];
    var last = Number((await chrome.storage.local.get(STEP_KEY))[STEP_KEY]) || 0;
    var out = [];
    var list = (approvals || []).slice().sort(function (x, y) { return x.step - y.step; });
    for (var i = 0; i < list.length; i++) {
      var a = list[i];
      if (!approvalFits(a, mine, last, nowMs) || out.some(function (o) { return o.id === a.id; })) continue;
      if (!(await verify(pub, a))) continue;
      last = a.step;
      out.push({ id: a.id, step: a.step });
    }
    if (out.length) await chrome.storage.local.set({ [STEP_KEY]: last });
    return out;
  }
  // ---- the two files (the same shapes the Pixel reads and writes)
  function iso(ms) { try { return new Date(ms).toISOString(); } catch (e) { return null; } }
  function time(v) { if (typeof v === "number") return v; var t = Date.parse(v); return isNaN(t) ? 0 : t; }
  function list(text, k) {
    var v; try { v = JSON.parse(text || "[]"); } catch (e) { return []; }
    if (v && !Array.isArray(v) && typeof v === "object") v = Array.isArray(v[k]) ? v[k] : [v];
    return Array.isArray(v) ? v.filter(function (x) { return x && typeof x === "object"; }).slice(0, MAX_ITEMS) : [];
  }
  function okId(id) { return typeof id === "string" && id.length >= 1 && id.length <= 120; }
  function parseRequests(text) {
    return list(text, "requests").filter(function (m) { return okId(m.id); }).map(function (m) { return { id: m.id, from: String(m.from || "").slice(0, 80), change: String(m.change || "").slice(0, 300), at: time(m.at) }; });
  }
  function parseApprovals(text) {
    return list(text, "approvals").map(function (m) {
      var step = typeof m.step === "number" ? m.step : parseInt(m.step, 10);
      var proof = String(m.proof || "").toLowerCase();
      if (!okId(m.id) || !isFinite(step) || !/^[0-9a-f]{64}([0-9a-f]{64})?$/.test(proof)) return null;
      return { id: m.id, by: String(m.by || "").slice(0, 80), at: time(m.at), step: step, proof: proof };
    }).filter(Boolean);
  }
  function requestsJson(l) { return JSON.stringify(l.map(function (r) { return { id: r.id, from: r.from, change: r.change, at: iso(r.at) }; }), null, 2) + "\n"; }
  function approvalsJson(l) { return JSON.stringify(l.map(function (a) { return { id: a.id, by: a.by, at: iso(a.at), step: a.step, proof: a.proof }; }), null, 2) + "\n"; }
  function mergeRequests(remote, deviceId, mine) {
    var seen = {}, out = [];
    remote.filter(function (r) { return r.id.indexOf(deviceId + ":") !== 0; }).concat(mine).forEach(function (r) { if (!seen[r.id]) { seen[r.id] = 1; out.push(r); } });
    return out.slice(0, MAX_ITEMS);
  }
  function pruneApprovals(l, requestIds, nowMs) {
    var seen = {};
    return l.filter(function (a) { return requestIds.indexOf(a.id) !== -1 || nowMs - a.at < 86400000; })
      .filter(function (a) { var k = a.id + "|" + a.step; if (seen[k]) return false; seen[k] = 1; return true; }).slice(-MAX_ITEMS);
  }

  var api = { KEY: KEY, active: active, itemDue: itemDue, holdingReason: holdingReason, load: load, check: check, enable: enable, disable: disable, setFallback: setFallback, hashCode: hashCode,
    REQUESTS: REQUESTS, APPROVALS: APPROVALS, stepOf: stepOf, rememberKey: rememberKey, approveRemote: approveRemote, approvalFits: approvalFits,
    acceptApprovals: acceptApprovals, parseRequests: parseRequests, parseApprovals: parseApprovals, requestsJson: requestsJson, approvalsJson: approvalsJson,
    mergeRequests: mergeRequests, pruneApprovals: pruneApprovals };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.FFSPartner = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
