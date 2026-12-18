// pixel-ui.js — Settings > Global > "Pixel app pairing" (only shown on Android: Edge or Firefox).
(async function () {
  const box = document.getElementById("pixel-box");
  if (!box) return;
  let android = false;
  try { const p = await chrome.runtime.getPlatformInfo(); android = !!(p && p.os === "android"); } catch (e) { /* ignore */ }
  if (!android) return;
  box.hidden = false;
  const inp = document.getElementById("pixel-token"), st = document.getElementById("pixel-status");
  const TOKEN = "ffs_pixel_token", STATE = "ffs_pixel_state";
  async function show() {
    const o = await chrome.storage.local.get([TOKEN, STATE]);
    const s = o[STATE] || {};
    const has = !!(o[TOKEN] || "").trim();
    inp.placeholder = has ? "Paired. Paste a new token here to replace it." : "Paste the token from the app (Protection > Browser extension)";
    const link = !has ? "Not paired yet. The app will block this browser until it is." :
      s.link === "wrong-token" ? "Problem: the Pixel pairing token is wrong." :
      s.link === "unreachable" ? "Can't reach the Pixel app right now (it keeps trying)." :
      s.link === "ok" ? "Connected" + (s.channel ? " (" + s.channel + ")" : "") + "." : "Connecting…";
    st.textContent = link + (has && s.rules ? "  " + s.rules : "");
  }
  document.getElementById("pixel-save").addEventListener("click", async () => {
    const t = inp.value.trim();
    if (t.length < 8 || /\s/.test(t)) { st.textContent = "Problem: that doesn't look like the app's token."; return; }
    await chrome.storage.local.set({ [TOKEN]: t });
    inp.value = "";
    st.textContent = "Saved. Connecting…";
    try { await chrome.runtime.sendMessage({ type: "ffs-pixel-ping" }); } catch (e) { /* ignore */ }
    setTimeout(show, 1500);
  });
  chrome.storage.onChanged.addListener((c, a) => { if (a === "local" && (c[STATE] || c[TOKEN])) show(); });
  show();
})();
