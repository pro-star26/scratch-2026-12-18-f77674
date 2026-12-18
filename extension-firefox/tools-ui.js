// tools-ui.js — settings-page controls: blocklist import, the shared rules file, and report download.
function ffsDownload(name, text, type) {
  const blob = new Blob([text], { type: type || "text/plain" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url; a.download = name; document.body.appendChild(a); a.click();
  setTimeout(() => { a.remove(); URL.revokeObjectURL(url); }, 1000);
}

function ffsAppendToEditor(lines) {
  const ta = document.getElementById("rules-text");
  const cur = ta.value.replace(/\s+$/, "");
  const have = new Set(cur.split(/\r?\n/).map((l) => l.trim()));
  const add = lines.filter((l) => !have.has(l));
  ta.value = (cur ? cur + "\n" : "") + add.join("\n") + "\n";
  if (typeof rulesDirty !== "undefined") rulesDirty = true;
  if (typeof validateRulesText === "function") validateRulesText();
  if (typeof renderChanges === "function") renderChanges();
  return add.length;
}

(function wireImport() {
  const conv = document.getElementById("import-convert");
  if (!conv) return;
  let result = null;
  const out = document.getElementById("import-out"), addBtn = document.getElementById("import-add");
  document.getElementById("import-file").addEventListener("change", async (e) => {
    const f = e.target.files && e.target.files[0];
    if (!f) return;
    try { document.getElementById("import-text").value = (await f.text()).slice(0, 2000000); } catch (err) { out.textContent = "Problem: couldn't read that file."; }
  });
  conv.addEventListener("click", () => {
    result = FFSImport.convert(document.getElementById("import-text").value, FFSRulesText);
    out.innerHTML = "";
    addBtn.disabled = !result.lines.length;
    const p = document.createElement("div");
    p.textContent = result.lines.length
      ? "Found a " + result.format + ": " + result.sites + " site(s) to block" + (result.allows ? ", " + result.allows + " to allow" : "") + "."
      : "Nothing usable found in that " + result.format + ".";
    out.appendChild(p);
    if (result.lines.length) { const pre = document.createElement("pre"); pre.textContent = result.lines.join("\n"); pre.style.maxHeight = "160px"; pre.style.overflow = "auto"; out.appendChild(pre); }
    if (result.skipped.length) { const d = document.createElement("details"); const s = document.createElement("summary"); s.textContent = result.skipped.length + " item(s) left out"; d.appendChild(s); const pre = document.createElement("pre"); pre.textContent = result.skipped.join("\n"); d.appendChild(pre); out.appendChild(d); }
  });
  addBtn.addEventListener("click", () => {
    if (!result || !result.lines.length) return;
    const n = ffsAppendToEditor(result.lines);
    out.textContent = n + " line(s) added to the editor. Press Save rules to use them.";
    addBtn.disabled = true;
  });
})();

(function wireShare() {
  const exp = document.getElementById("share-export");
  if (!exp) return;
  const out = document.getElementById("share-out"), imp = document.getElementById("share-import");
  let pending = null;
  exp.addEventListener("click", () => {
    const lines = (currentSettings.sites.rules && currentSettings.sites.rules.lines) || [];
    const shared = FFSShare.toShared(lines, FFSRulesText, { by: "focus-filter-suite " + chrome.runtime.getManifest().version });
    ffsDownload("focus-rules.json", JSON.stringify(shared, null, 2) + "\n", "application/json");
    out.textContent = "Saved: " + shared.block.length + " blocked site(s), " + shared.limit.length + " limit(s), " + shared.downtime.length + " downtime window(s). " + shared.skipped + " line(s) use features the shared file can't express and stay in the extension.";
  });
  document.getElementById("share-file").addEventListener("change", async (e) => {
    const f = e.target.files && e.target.files[0];
    imp.disabled = true; pending = null;
    if (!f) return;
    try {
      const r = FFSShare.fromShared(JSON.parse(await f.text()));
      if (r.error) { out.textContent = "Problem: " + r.error; return; }
      pending = r;
      imp.disabled = !r.lines.length;
      out.textContent = r.lines.length + " line(s) ready" + (r.ignored ? " (" + r.ignored + " skipped: entries for the other apps, or malformed)" : "") + ".";
    } catch (err) { out.textContent = "Problem: that file isn't valid JSON."; }
  });
  imp.addEventListener("click", () => {
    if (!pending) return;
    const n = ffsAppendToEditor(pending.lines);
    out.textContent = n + " line(s) added to the editor. Press Save rules to use them.";
    imp.disabled = true;
  });
})();

(function wireReportExport() {
  const h = document.getElementById("report-html");
  if (!h) return;
  const meta = () => ({ by: "Focus Filter Suite " + chrome.runtime.getManifest().version });
  const latest = () => (typeof reportLast !== "undefined" ? reportLast : null);
  h.addEventListener("click", () => { const r = latest(); if (r) { ffsDownload("focus-report-" + r.start + ".html", FFSReportExport.toHtml(r, meta()), "text/html"); markExported(r.start); } });
  document.getElementById("report-csv").addEventListener("click", () => { const r = latest(); if (r) { ffsDownload("focus-report-" + r.start + ".csv", FFSReportExport.toCsv(r), "text/csv"); markExported(r.start); } });
  async function markExported(start) { try { await chrome.storage.local.set({ ffs_report_exported_v1: start }); showReady(); } catch (e) { /* ignore */ } }
  // a finished week that hasn't been downloaded yet
  async function showReady() {
    const el = document.getElementById("report-ready");
    if (!el) return;
    try {
      const o = await chrome.storage.local.get(["ffs_history_v1", "ffs_report_exported_v1"]);
      const prev = FFSLimits.buildReport(o.ffs_history_v1 || {}, Date.now(), 1);
      const has = prev.totalSecs > 0 || prev.totalStrikes > 0;
      el.hidden = !(has && o.ffs_report_exported_v1 !== prev.start);
      if (!el.hidden) {
        el.textContent = "Last week's report (week of " + prev.start + ") is ready. ";
        const b = document.createElement("button"); b.type = "button"; b.className = "secondary"; b.textContent = "Download it";
        b.addEventListener("click", async () => { ffsDownload("focus-report-" + prev.start + ".html", FFSReportExport.toHtml(prev, meta()), "text/html"); await markExported(prev.start); });
        el.appendChild(b);
      }
    } catch (e) { /* ignore */ }
  }
  showReady();
  setInterval(showReady, 60000);
})();
