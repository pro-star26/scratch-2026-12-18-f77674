// content-snapchat-spoof.js — runs in the page's own JS context (MAIN
// world), at document_start, on www.snapchat.com and web.snapchat.com.
//
// Added in 2.9.7. background.js's webRequest-based fix (2.9.6) only
// rewrites the User-Agent on the wire, i.e. what Snapchat's SERVER
// sees. It does nothing about what Snapchat's own page JavaScript sees
// when it calls navigator.userAgent directly — which is how most
// "unsupported browser" walls actually check client-side, and is the
// far more likely reason the wall was still showing even with the
// network-level fix in place (confirmed Firefox for Android does
// support blocking webRequest, so that fix should have been taking
// effect — it just wasn't addressing the right layer).
//
// This runs BEFORE Snapchat's own bundle does (document_start, MAIN
// world = the actual page context, not the extension's isolated
// sandbox), and overrides the navigator properties a browser-detection
// check would read, so by the time Snapchat's own script asks
// "what browser is this?" it already sees a Chrome-shaped answer.
//
// A MAIN-world content script has NO access to chrome.*/browser.* APIs
// (storage, messaging, etc.) — this is why it's a separate file from
// content-snapchat.js rather than one script doing everything. This
// file's only job is the navigator spoof; content-snapchat.js (running
// in the isolated world, same as always) still owns settings, storage,
// and the actual Spotlight/Stories hiding.
//
// Not gated behind a toggle: getting past the wall at all is a
// prerequisite for the page loading, not a "block more content"
// preference, so it always applies on a matched Snapchat page.

(function () {
  try {
    const SPOOFED_UA =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36";

    const overrides = {
      userAgent: SPOOFED_UA,
      appVersion: SPOOFED_UA.replace(/^Mozilla\//, ""),
      vendor: "Google Inc.",
      platform: "MacIntel"
    };

    for (const key of Object.keys(overrides)) {
      const value = overrides[key];
      // Redefine on both Navigator.prototype (how these are actually
      // implemented in a real browser — shared getters, not per-
      // instance own properties) AND directly on the navigator
      // instance. Belt-and-suspenders: whichever one the page actually
      // reads from, this covers it, and attempting both is harmless —
      // if one throws (e.g. non-configurable in some environment), the
      // other still gets a chance.
      try {
        Object.defineProperty(Navigator.prototype, key, {
          get() { return value; },
          configurable: true
        });
      } catch (errProto) { /* try the instance below regardless */ }
      try {
        Object.defineProperty(navigator, key, {
          get() { return value; },
          configurable: true
        });
      } catch (errInstance) { /* prototype attempt above may have covered it */ }
    }

    // Modern Chromium also exposes navigator.userAgentData (the Client
    // Hints API). Firefox has no such property at all, and its total
    // absence is itself a tell. The stand-in below mirrors real Chrome's
    // shape closely, because a page that sees "Chrome" will happily call
    // things like getHighEntropyValues([...]) and then use fields such as
    // fullVersionList — a sloppy stub that returns undefined for those
    // makes the page's own code throw, which surfaces as the app's
    // generic "Oops! Something went wrong" crash screen rather than the
    // browser wall. So: honour the requested hints (like Chrome does),
    // include fullVersionList, provide toJSON, and return the SAME object
    // on every access (real navigator.userAgentData is a stable object).
    try {
      const BRANDS = [
        { brand: "Not)A;Brand", version: "99" },
        { brand: "Google Chrome", version: "129" },
        { brand: "Chromium", version: "129" }
      ];
      const FULL_VERSION_LIST = [
        { brand: "Not)A;Brand", version: "99.0.0.0" },
        { brand: "Google Chrome", version: "129.0.0.0" },
        { brand: "Chromium", version: "129.0.0.0" }
      ];
      const HIGH_ENTROPY = {
        architecture: "x86",
        bitness: "64",
        fullVersionList: FULL_VERSION_LIST,
        model: "",
        platformVersion: "15.0.0",
        uaFullVersion: "129.0.0.0",
        wow64: false,
        formFactors: ["Desktop"]
      };
      const uaData = {
        brands: BRANDS,
        mobile: false,
        platform: "macOS",
        getHighEntropyValues(hints) {
          // Chrome always includes the low-entropy fields, plus only
          // the high-entropy ones actually requested.
          const out = { brands: BRANDS, mobile: false, platform: "macOS" };
          if (Array.isArray(hints)) {
            for (const h of hints) {
              if (Object.prototype.hasOwnProperty.call(HIGH_ENTROPY, h)) out[h] = HIGH_ENTROPY[h];
            }
          }
          return Promise.resolve(out);
        },
        toJSON() {
          return { brands: BRANDS, mobile: false, platform: "macOS" };
        }
      };
      const uaDataDescriptor = {
        get() { return uaData; },
        configurable: true
      };
      try {
        Object.defineProperty(Navigator.prototype, "userAgentData", uaDataDescriptor);
      } catch (errProto) { /* try the instance below regardless */ }
      try {
        Object.defineProperty(navigator, "userAgentData", uaDataDescriptor);
      } catch (errInstance) { /* prototype attempt above may have covered it */ }
    } catch (err) {
      // Not critical if this one specifically fails — the plain
      // navigator.userAgent override above is the one that matters most.
    }
  } catch (err) {
    // Best-effort only. If this entire block fails for some reason,
    // background.js's network-level header spoof is still in place as
    // a fallback layer for any server-side check.
  }
})();
