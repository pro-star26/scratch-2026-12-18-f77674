// partner-ui.js — settings-page controls for the partner lock (see partner-core.js).
let partnerCfg = null;

function partnerWaitText(waitMs) { return "Locked for " + Math.ceil(waitMs / 60000) + " more minute(s) after too many wrong tries."; }

async function renderPartner() {
  const offEl = document.getElementById("partner-off");
  if (!offEl) return;
  partnerCfg = await FFSPartner.load();
  const on = FFSPartner.active(partnerCfg);
  offEl.hidden = on;
  document.getElementById("partner-on-box").hidden = !on;
  if (!on) return;
  renderPartnerRemote();
  const fb = Number(partnerCfg.fallbackDays) || 0;
  document.getElementById("partner-fb-text").textContent = fb ? "A change the partner never answers applies by itself " + fb + " days after its delay." : "A change the partner never answers never applies.";
  const now = Date.now();
  const held = (currentSettings.pending || []).filter((p) => FFSPartner.holdingReason(p, now, partnerCfg));
  const wrap = document.getElementById("partner-waiting");
  wrap.innerHTML = "";
  if (!held.length) { wrap.textContent = "No changes are waiting for the partner."; return; }
  held.forEach((p) => {
    const d = document.createElement("div");
    d.className = "ffs-hint";
    d.style.marginTop = "0";
    d.textContent = "• " + String(p.value === undefined ? p.list : (typeof p.value === "string" ? p.value : JSON.stringify(p.value))).slice(0, 120) + (p.reason ? "   (reason: " + p.reason + ")" : "");
    wrap.appendChild(d);
  });
}

// Other devices' requests (requests.json, read at the last sync): approve one with the partner's code.
async function renderPartnerRemote() {
  const box = document.getElementById("partner-remote");
  if (!box) return;
  const reqs = (await chrome.storage.local.get("ffs_partner_requests_v1")).ffs_partner_requests_v1 || [];
  box.textContent = "";
  if (!reqs.length) { box.textContent = "Nothing is waiting on your other devices."; return; }
  reqs.forEach((r) => {
    const row = document.createElement("div"); row.setAttribute("role", "listitem");
    row.style.cssText = "display:flex;gap:6px;flex-wrap:wrap;align-items:center;margin-top:4px";
    const t = document.createElement("span"); t.style.flex = "1"; t.textContent = (r.from || "Another device") + ": " + r.change; row.appendChild(t);
    const code = document.createElement("input"); code.type = "password"; code.autocomplete = "off"; code.placeholder = "Partner's code"; code.setAttribute("aria-label", "Partner's code to approve: " + r.change);
    const b = document.createElement("button"); b.type = "button"; b.textContent = "Approve"; b.setAttribute("aria-label", "Approve on " + (r.from || "another device") + ": " + r.change);
    b.addEventListener("click", () => {
      b.disabled = true;
      chrome.runtime.sendMessage({ type: "ffs-partner-approve-remote", id: r.id, code: code.value }, (res) => {
        void chrome.runtime.lastError; code.value = ""; b.disabled = false;
        partnerSay((res && res.msg) || "Couldn't reach the extension.");
        renderPartnerRemote();
      });
    });
    row.appendChild(code); row.appendChild(b); box.appendChild(row);
  });
}

function partnerSay(t) { const s = document.getElementById("partner-status"); if (s) s.textContent = t; }

(function initPartner() {
  const on = document.getElementById("partner-on");
  if (!on) return;
  on.addEventListener("click", async () => {
    const a = document.getElementById("partner-code1").value, b = document.getElementById("partner-code2").value;
    if (a !== b) { partnerSay("Problem: the two codes differ."); return; }
    try {
      await FFSPartner.enable(a, document.getElementById("partner-fallback").value);
      document.getElementById("partner-code1").value = ""; document.getElementById("partner-code2").value = "";
      partnerSay("Partner lock is on. The partner must remember the code: nobody can read it back.");
      await renderPartner();
    } catch (e) { partnerSay("Problem: " + (e && e.message ? e.message : "couldn't turn it on.")); }
  });
  document.getElementById("partner-approve").addEventListener("click", async () => {
    const code = document.getElementById("partner-code").value;
    const r = await FFSPartner.check(code);
    document.getElementById("partner-code").value = "";
    if (!r.ok) { partnerSay(r.reason === "locked" ? partnerWaitText(r.waitMs || 0) : "Problem: that isn't the partner's code."); return; }
    const now = Date.now();
    const pending = (currentSettings.pending || []).map((p) => (now >= p.applyAt && !p.approved ? Object.assign({}, p, { approved: true }) : p));
    await setSettings({ pending });
    currentSettings.pending = pending;
    partnerSay("Approved. The changes apply now.");
    await refresh();
  });
  document.getElementById("partner-off-btn").addEventListener("click", async () => {
    const r = await FFSPartner.disable(document.getElementById("partner-code").value);
    document.getElementById("partner-code").value = "";
    if (!r.ok) { partnerSay(r.reason === "locked" ? partnerWaitText(r.waitMs || 0) : "Problem: turning the lock off needs the partner's code."); return; }
    partnerSay("Partner lock is off.");
    await renderPartner();
  });
})();
