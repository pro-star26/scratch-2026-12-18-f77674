// suite-ui.js — Settings > Sync: this device's name (as the other devices list it) and how the shared settings,
// devices and "Lock everywhere" last synced. The sync itself runs in the background (suite-sync.js).
(function () {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const NAME_KEY = "ffs_device_name";
  async function paint() {
    let L = {};
    try { L = await chrome.storage.local.get([NAME_KEY, "ffs_suite_status_v1", "ffs_suite_wait_v1"]); } catch (e) { return; }
    const name = $("device-name");
    if (name && document.activeElement !== name) name.value = L[NAME_KEY] || "";
    if (name && !name.placeholder) name.placeholder = ((window.FFS_BROWSER && FFS_BROWSER.words.name) || "Browser") + " on this computer";
    const out = $("suite-status");
    if (!out) return;
    const st = L.ffs_suite_status_v1;
    const waits = (L.ffs_suite_wait_v1 || []).map((w) => w.key + " (applies " + new Date(w.applyAt).toLocaleString() + ")");
    out.textContent = (st ? st.msg + " (" + new Date(st.at).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }) + ")" : "") + (waits.length ? " Waiting: " + waits.join(", ") + "." : "");
  }
  function init() {
    const save = $("device-name-save"), name = $("device-name");
    if (save && name) save.addEventListener("click", async () => {
      const v = name.value.trim().slice(0, 60);
      try { if (v) await chrome.storage.local.set({ [NAME_KEY]: v }); else await chrome.storage.local.remove(NAME_KEY); } catch (e) { /* ignore */ }
      try { chrome.runtime.sendMessage({ type: "ffs-suite-sync" }, () => { void chrome.runtime.lastError; }); } catch (e) { /* ignore */ }
      paint();
    });
    paint();
    try { chrome.storage.onChanged.addListener((ch, area) => { if (area === "local" && (ch.ffs_suite_status_v1 || ch.ffs_suite_wait_v1)) paint(); }); } catch (e) { /* ignore */ }
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init); else init();
})();
