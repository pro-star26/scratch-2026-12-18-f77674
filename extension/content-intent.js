// content-intent.js — focus sessions. While a session is running ("I'm studying calculus until 15:30"),
// every page you open is checked against that topic and a block screen appears for pages that are off-topic.
// The session itself lives in storage.local as ffs_intent = { topic, until, endAt }.
(function () {
  const KEY = "ffs_intent";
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
    document.documentElement.style.removeProperty("overflow");
  }

  function showOverlay() {
    if (overlay && overlay.isConnected) return;
    try { chrome.runtime.sendMessage({ type: "ffs-strike", host: location.hostname, href: location.href }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ }
    const ov = document.createElement("div");
    ov.id = "ffs-intent-overlay";
    ov.style.cssText = "position:fixed;inset:0;z-index:2147483647;background:#000;color:#fff;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;padding:24px;font-family:system-ui,sans-serif;";
    const inner = document.createElement("div");
    inner.style.cssText = "max-width:440px;";
    const mk = (css, text) => { const d = document.createElement("div"); d.style.cssText = css; d.textContent = text; return d; };
    inner.appendChild(mk("font-size:28px;font-weight:500;margin-bottom:10px;", "Blocked"));
    inner.appendChild(mk("font-size:15px;color:rgba(255,255,255,.6);line-height:1.5;", noAi ? "No AI can check pages right now, so only sites you have allowed are open during your focus session: “" + sess.topic + "”." : "This doesn't look related to your focus session: “" + sess.topic + "”."));
    const until = new Date(endsAt());
    inner.appendChild(mk("font-size:12px;color:rgba(255,255,255,.45);margin-top:8px;", "Rule: focus session until " + String(until.getHours()).padStart(2, "0") + ":" + String(until.getMinutes()).padStart(2, "0")));
    const back = document.createElement("button");
    back.type = "button";
    back.textContent = "Go back";
    back.style.cssText = "margin-top:22px;padding:10px 18px;border-radius:8px;border:1px solid #4b4580;background:#241f4a;color:#fff;font-size:14px;cursor:pointer;";
    back.addEventListener("click", () => { try { history.back(); } catch (e) { /* ignore */ } });
    inner.appendChild(back);
    ov.appendChild(inner);
    (document.body || document.documentElement).appendChild(ov);
    overlay = ov;
  }

  function check() {
    if (!checkable()) return;
    if (!active()) { clearOverlay(); lastKey = ""; verdictFor = ""; return; }
    const key = sess.topic + "|" + location.href + "|" + document.title;
    if (verdictFor === key) { if (!overlay || !overlay.isConnected) showOverlay(); return; } // already judged off-topic: keep it up
    if (key === lastKey || key === pendingKey) return;
    pendingKey = key;
    clearOverlay();
    try {
      chrome.runtime.sendMessage({ type: "ffs-intent-check", host: location.hostname, path: location.pathname, title: document.title, text: pageText() }, (r) => {
        void chrome.runtime.lastError;
        if (pendingKey !== key) return;
        pendingKey = "";
        lastKey = key;
        if (r && r.off) { noAi = !!r.noAi; verdictFor = key; showOverlay(); }
      });
    } catch (e) { pendingKey = ""; }
  }

  function load() {
    try {
      chrome.storage.local.get(KEY, (o) => { sess = (o && o[KEY]) || null; lastKey = ""; verdictFor = ""; check(); });
      chrome.storage.onChanged.addListener((ch, area) => { if (area === "local" && ch[KEY]) { sess = ch[KEY].newValue || null; lastKey = ""; verdictFor = ""; pendingKey = ""; check(); } });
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
