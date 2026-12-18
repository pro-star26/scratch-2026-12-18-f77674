// content-intent.js — focus sessions. While a session is running ("I'm studying calculus until 15:30"),
// every page you open is checked against that topic and a block screen appears for pages that are off-topic.
// The session itself lives in storage.local as ffs_intent = { topic, until, endAt }.
(function () {
  // Once per page: this file is listed once, but an extension reload can inject it again into an open page.
  if (window.__ffsRan && window.__ffsRan.intent) return;
  (window.__ffsRan = window.__ffsRan || {}).intent = true;
  if (window.top !== window) return; // the whole tab is covered from the top frame
  const KEY = "ffs_intent";
  const CHECK_TIMEOUT_MS = 10000;
  let mode = "";        // "" | "checking" | "blocked" | "failed": what the cover says
  let timeoutTimer = null;
  let sess = null;
  let lastKey = "";
  let overlay = null;
  let verdictFor = "";
  let pendingKey = "";
  let noAi = false;

  function endsAt() { return sess ? Math.min(sess.until || 0, sess.endAt || Infinity) : 0; }
  function active() { return !!sess && !!sess.topic && endsAt() > Date.now(); }
  function checkable() { return /^https?:$/.test(location.protocol); }

  function pageText() {
    const bits = [];
    try {
      const d = document.querySelector('meta[name="description"], meta[property="og:description"]');
      if (d && d.content) bits.push(d.content);
      const h = document.querySelector("h1");
      if (h && h.textContent) bits.push(h.textContent);
      const body = document.body && document.body.innerText ? document.body.innerText.replace(/\s+/g, " ").slice(0, 300) : "";
      if (body) bits.push(body);
    } catch (e) { /* ignore */ }
    return bits.join(" | ").slice(0, 500);
  }

  function clearOverlay() {
    if (overlay) { overlay.remove(); overlay = null; }
    mode = "";
    document.documentElement.style.removeProperty("overflow");
  }

  // While a page is being checked, and when the check fails, the page stays covered: a focus session never lets a
  // page through just because the check didn't answer. "failed" offers Retry.
  function showOverlay(kind) {
    kind = kind || "blocked";
    if (overlay && overlay.isConnected && mode === kind) return;
    if (overlay) { overlay.remove(); overlay = null; }
    mode = kind;
    if (kind === "blocked") { try { chrome.runtime.sendMessage({ type: "ffs-strike", host: location.hostname, href: location.href }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ } }
    const ov = document.createElement("div");
    ov.id = "ffs-intent-overlay";
    ov.style.cssText = "position:fixed;inset:0;z-index:2147483647;background:#000;color:#fff;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;padding:24px;font-family:system-ui,sans-serif;";
    const inner = document.createElement("div");
    inner.style.cssText = "max-width:440px;";
    const mk = (css, text) => { const d = document.createElement("div"); d.style.cssText = css; d.textContent = text; return d; };
    const title = kind === "checking" ? "Checking…" : kind === "failed" ? "Couldn't check this page" : "Blocked";
    const text = kind === "checking" ? "Checking this page against your focus session: “" + sess.topic + "”."
      : kind === "failed" ? "The check didn't answer, so the page stays covered during your focus session: “" + sess.topic + "”."
      : noAi ? "No AI can check pages right now, so only sites you have allowed are open during your focus session: “" + sess.topic + "”." : "This doesn't look related to your focus session: “" + sess.topic + "”.";
    inner.appendChild(mk("font-size:28px;font-weight:500;margin-bottom:10px;", title));
    inner.appendChild(mk("font-size:15px;color:rgba(255,255,255,.6);line-height:1.5;", text));
    const until = new Date(endsAt());
    inner.appendChild(mk("font-size:12px;color:rgba(255,255,255,.45);margin-top:8px;", "Rule: focus session until " + String(until.getHours()).padStart(2, "0") + ":" + String(until.getMinutes()).padStart(2, "0")));
    const back = document.createElement("button");
    back.type = "button";
    back.textContent = "Go back";
    back.style.cssText = "margin-top:22px;padding:10px 18px;border-radius:8px;border:1px solid #35353a;background:#1f1f22;color:#fff;font-size:14px;cursor:pointer;";
    back.addEventListener("click", () => { try { history.back(); } catch (e) { /* ignore */ } });
    inner.appendChild(back);
    if (kind === "failed") {
      const retry = document.createElement("button");
      retry.type = "button";
      retry.textContent = "Retry";
      retry.style.cssText = back.style.cssText + "margin-left:8px;background:#4a9cff;color:#000;border-color:#4a9cff;";
      retry.addEventListener("click", () => { lastKey = ""; pendingKey = ""; verdictFor = ""; check(); });
      inner.appendChild(retry);
    }
    ov.appendChild(inner);
    (document.body || document.documentElement).appendChild(ov);
    overlay = ov;
  }

  function check() {
    if (!checkable()) return;
    if (!active()) { clearOverlay(); lastKey = ""; verdictFor = ""; failedFor = ""; return; }
    const key = sess.topic + "|" + location.href + "|" + document.title;
    if (verdictFor === key) { if (!overlay || !overlay.isConnected) showOverlay("blocked"); return; } // already judged off-topic: keep it up
    if (failedFor === key) { if (!overlay || !overlay.isConnected) showOverlay("failed"); return; }   // stays covered until Retry works
    if (key === pendingKey) { if (!overlay || !overlay.isConnected) showOverlay("checking"); return; }
    if (key === lastKey) return;
    pendingKey = key;
    showOverlay("checking");
    const fail = () => { if (pendingKey !== key) return; pendingKey = ""; failedFor = key; showOverlay("failed"); };
    clearTimeout(timeoutTimer);
    timeoutTimer = setTimeout(fail, CHECK_TIMEOUT_MS);
    try {
      chrome.runtime.sendMessage({ type: "ffs-intent-check", host: location.hostname, path: location.pathname, title: document.title, text: pageText() }, (r) => {
        const err = chrome.runtime.lastError;
        if (pendingKey !== key) return;
        clearTimeout(timeoutTimer);
        if (err || !r || r.error || typeof r.off !== "boolean") { fail(); return; }
        pendingKey = "";
        lastKey = key;
        failedFor = "";
        if (r.off) { noAi = !!r.noAi; verdictFor = key; showOverlay("blocked"); }
        else clearOverlay();
      });
    } catch (e) { clearTimeout(timeoutTimer); fail(); }
  }
  let failedFor = "";

  function load() {
    try {
      chrome.storage.local.get(KEY, (o) => { sess = (o && o[KEY]) || null; lastKey = ""; verdictFor = ""; check(); });
      chrome.storage.onChanged.addListener((ch, area) => { if (area === "local" && ch[KEY]) { sess = ch[KEY].newValue || null; lastKey = ""; verdictFor = ""; pendingKey = ""; failedFor = ""; check(); } });
    } catch (e) { /* extension context gone */ }
  }

  load();
  // pages change title/url without reloading; give the new page a moment before judging it
  let lastSeen = "";
  setInterval(() => {
    const now = location.href + "|" + document.title;
    if (now !== lastSeen) { lastSeen = now; setTimeout(check, 1200); }
    else check();
  }, 1500);
})();
