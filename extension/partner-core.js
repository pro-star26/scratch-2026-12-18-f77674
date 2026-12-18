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
    if (h === cfg.hash) { await chrome.storage.local.set({ [TRIES_KEY]: { n: 0, until: 0 } }); return { ok: true }; }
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

  var api = { KEY: KEY, active: active, itemDue: itemDue, holdingReason: holdingReason, load: load, check: check, enable: enable, disable: disable, setFallback: setFallback, hashCode: hashCode };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.FFSPartner = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
