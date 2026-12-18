// notify-ui.js — settings-page controls for accountability messages (see notify-core.js).
async function renderNotify() {
  const box = document.getElementById("notify-box");
  if (!box) return;
  const cfg = await FFSNotify.load();
  const on = FFSNotify.active(cfg);
  document.getElementById("notify-kind").value = cfg.kind === "webhook" ? "webhook" : "ntfy";
  document.getElementById("notify-url").value = cfg.url || "";
  document.getElementById("notify-weekly").checked = cfg.weekly !== false;
  document.getElementById("notify-off").hidden = !on;
  let needCode = false;
  try { needCode = FFSPartner.active(await FFSPartner.load()) && on; } catch (e) { /* ignore */ }
  document.getElementById("notify-code").hidden = !needCode;
  const q = await FFSNotify.getQ();
  notifySay(on ? "On. Messages go to " + (cfg.url || "").replace(/^(https:\/\/[^/]+\/).*$/, "$1…") + (q.length ? "   (" + q.length + " waiting to be sent: will retry)" : "") : "Off.");
}
function notifySay(t) { const s = document.getElementById("notify-status"); if (s) s.textContent = t; }
// When the partner lock is on, changing or switching off needs the partner's code.
async function notifyGate() {
  const cur = await FFSNotify.load();
  const p = await FFSPartner.load();
  if (!(FFSNotify.active(cur) && FFSPartner.active(p))) return true;
  const code = document.getElementById("notify-code").value;
  document.getElementById("notify-code").value = "";
  const r = await FFSPartner.check(code, p);
  if (r.ok) return true;
  notifySay(r.reason === "locked" ? partnerWaitText(r.waitMs || 0) : "Problem: changing this needs the partner's code.");
  return false;
}
(function initNotify() {
  const save = document.getElementById("notify-save");
  if (!save) return;
  document.getElementById("notify-random").addEventListener("click", () => {
    document.getElementById("notify-kind").value = "ntfy";
    document.getElementById("notify-url").value = "https://ntfy.sh/" + FFSNotify.randomTopic();
    notifySay("Subscribe to this topic in the ntfy app on your partner's phone, then press Save and send a test.");
  });
  save.addEventListener("click", async () => {
    let url = document.getElementById("notify-url").value.trim();
    const kind = document.getElementById("notify-kind").value;
    if (kind === "ntfy" && url && !/^https?:\/\//i.test(url)) url = "https://ntfy.sh/" + url.replace(/^\/+/, "");
    if (!FFSNotify.validUrl(url)) { notifySay("Problem: that needs to be an https address."); return; }
    if (!(await notifyGate())) return;
    const cfg = { on: true, kind, url, weekly: document.getElementById("notify-weekly").checked, since: Date.now() };
    await chrome.storage.sync.set({ notify: cfg });
    const r = await FFSNotify.notify("test", "Test message", "Accountability messages are now switched on for this device.", cfg);
    await renderNotify();
    notifySay(r && r.sent ? "Saved. The test message was sent: check the phone." : "Saved, but the test message didn't go through (it will retry). Check the address.");
  });
  document.getElementById("notify-off").addEventListener("click", async () => {
    if (!(await notifyGate())) return;
    const cur = await FFSNotify.load();
    await chrome.storage.sync.set({ notify: Object.assign({}, cur, { on: false }) });
    await renderNotify();
    notifySay("Off. (Your partner was told it was switched off.)");
  });
  renderNotify();
})();
