package app.focusfilter.mobile
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import app.focusfilter.core.ManualPages
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import app.focusfilter.core.*

// The Settings tab: look, sync, AI, data and help, plus search and arranging pages.
// These are extension functions on MainActivity, split out of it with no change in behaviour.

/** Remembers which views [block] added, so [arrange] can put whole sections in the chosen order. */
internal fun MainActivity.section(id: String, block: () -> Unit) {
    val from = root.childCount
    block()
    if (root.childCount > from) drawn.add(id to (from until root.childCount).map { root.getChildAt(it) })
}

internal fun MainActivity.orderOf(key: String): List<String> {
    val all = pageSections.getValue(key).second.map { it.first }
    val text = uiPrefs().getString("order.$key", null) ?: (if (key == "today") uiPrefs().getString("todayOrder", null) else null) ?: ""
    val saved = text.split(",").filter { it in all }.distinct()
    // A section that is new since the order was saved takes its standard place.
    val out = ArrayList(saved)
    all.forEachIndexed { i, id -> if (id !in out) out.add(minOf(i, out.size), id) }
    return out
}

internal fun MainActivity.arrange(key: String) {
    if (drawn.isNotEmpty()) {
        val start = root.indexOfChild(drawn.first().second.first())
        for ((_, views) in drawn) for (v in views) root.removeView(v)
        var at = start
        for (id in orderOf(key)) for ((sid, views) in drawn) if (sid == id) for (v in views) root.addView(v, at++)
        drawn.clear()
    }
    root.addView(label("Arrange this page", 13f, cBlue, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(16), dp(14), dp(16), dp(14)); isClickable = true
        setOnClickListener { showArrange(key) }
    }, LinearLayout.LayoutParams(match, wrap))
}

internal fun MainActivity.showArrangeList() {
    val keys = pageSections.keys.toList()
    AlertDialog.Builder(this, dialogTheme).setTitle("Arrange")
        .setItems(keys.map { pageSections.getValue(it).first }.toTypedArray()) { _, i -> showArrange(keys[i]) }
        .setNegativeButton("Close", null).display()
}

internal fun MainActivity.showArrange(key: String) {
    val (title, all) = pageSections.getValue(key)
    val seq = ArrayList(orderOf(key))
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(8), dp(8)) }
    fun draw() {
        col.removeAllViews()
        seq.forEachIndexed { i, id ->
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(grow(label(all.first { it.first == id }.second, 15f, cLabel)))
                for ((arrow, d) in listOf("↑" to -1, "↓" to 1)) addView(label(arrow, 20f, if (i + d in seq.indices) cBlue else cDisabled).apply {
                    setPadding(dp(14), dp(10), dp(14), dp(10)); isClickable = true
                    contentDescription = "Move " + all.first { it.first == id }.second + (if (d < 0) " up" else " down")
                    setOnClickListener {
                        val j = i + d
                        if (j in seq.indices) { seq[i] = seq[j]; seq[j] = id; uiPrefs().edit().putString("order.$key", seq.joinToString(",")).apply(); draw(); render() }
                    }
                })
            })
        }
    }
    draw()
    AlertDialog.Builder(this, dialogTheme).setTitle(title).setView(ScrollView(this).apply { addView(col) })
        .setPositiveButton("Done", null)
        .setNeutralButton("Reset") { _, _ -> uiPrefs().edit().remove("order.$key").remove(if (key == "today") "todayOrder" else "order.$key").apply(); render() }
        .display()
}

// ---------------------------------------------------------------- Settings
internal fun MainActivity.pageSettings(s: Settings) {
    section("look") {
        header("Look")
        val l = card()
        l.add(iconRow(R.drawable.ic_r_eye, "Appearance", "Theme, accent, black cards, row size") { open("appearance") })
        l.add(iconRow(R.drawable.ic_r_lock, "Block screen", "Style and your own note") { open("blocklook") })
        l.add(iconRow(R.drawable.ic_nav_rules, "Arrange", "Sections on every page, and the tabs") { showArrangeList() })
    }
    section("sync") {
        header("Sync")
        val on = GistSync.configured(this)
        card().add(iconRow(R.drawable.ic_r_share, "Sync through your gist", if (on) GistSync.status(this).ifEmpty { "Set up" } else "With the extension, your Mac and other phones",
            if (on) "On" else "Off", if (on) cGreen else cSecondary) { open("sync") })
    }
    section("ai") {
        header("AI")
        val a = card()
        a.add(iconRow(R.drawable.ic_r_key, "AI model and key", "For rule checks and App review",
            if (s.aiReady) "Set" else "Not set", if (s.aiReady) cGreen else cOrange) { open("ai") })
    }
    section("data") {
        header("Data")
        card().add(iconRow(R.drawable.ic_r_share, "Backup and sharing", "Export, import, focus-rules file") { open("backup") })
    }
    section("help") {
        header("Help")
        val h = card()
        h.add(iconRow(R.drawable.ic_r_search, "Search", "Find a setting, rule or app") { showSearch() })
        h.add(iconRow(R.drawable.ic_r_help, "Take the tour") { showTour() })
        h.add(iconRow(R.drawable.ic_nav_protection, "How Accessibility is used") { open("a11y") })
        h.add(iconRow(R.drawable.ic_nav_settings, "Advanced", "Screen capture, older switches") { open("advanced") })
    }
    root.addView(label("Focus Filter Suite " + versionName(), 12f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0) })
}

// ---------------------------------------------------------------- detail screens

/** Settings > Sync: the GitHub token and gist id shared with the extension (SUITE-SPEC §5). */
internal fun MainActivity.screenSync(s: Settings) {
    val on = GistSync.configured(this)
    header("Gist")
    val g = card()
    g.add(valueRow("Token and gist id", if (on) "Saved on this phone · tap to change" else "Not set", cBlue) { askGist() })
    if (on) {
        g.add(valueRow("Last sync", GistSync.status(this).ifEmpty { "Not yet" } + (GistSync.lastOk(this).takeIf { it > 0 }?.let { " · " + SleepSchedule.formatClock(it, System.currentTimeMillis()) } ?: "")))
        g.add(actionRow("Sync now") { toast("Syncing…"); GistSync.syncNow(this) { m -> toast(m); render() } })
        g.add(actionRow("Stop syncing on this phone", cRed) {
            confirm("Stop syncing?", "The token and gist id are removed from this phone. What was already applied stays.", "Stop") { GistSync.forget(this); render() }
        })
    }
    footer("Use the same GitHub token (gist permission only) and gist id as the browser extension. " +
        "This phone reads focus-rules.json, settings.json and lock.json from the gist and writes its own device file every 5 minutes. " +
        "Anything that loosens still waits for its delay here, and a lock can't be ended early through the gist. " +
        "The token is encrypted with a key kept in Android's Keystore and is only ever sent to GitHub.")
    header("This device")
    card().add(valueRow("Name", GistSync.deviceName(this), cBlue) {
        val et = EditText(this).apply { setText(GistSync.deviceName(this@screenSync)); setSingleLine(true); setPadding(dp(24), dp(14), dp(24), dp(14)) }
        AlertDialog.Builder(this, dialogTheme).setTitle("Device name").setView(et)
            .setPositiveButton("Save") { _, _ -> if (et.text.isNotBlank()) { GistSync.setDeviceName(this, et.text.toString()); render() } }
            .setNegativeButton("Cancel", null).display()
    })
}

internal fun MainActivity.askGist() {
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
    val token = EditText(this).apply {
        hint = "GitHub token (ghp_… or github_pat_…)"; setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    val id = EditText(this).apply { hint = "Gist id or link"; setSingleLine(true) }
    col.addView(token); col.addView(id)
    AlertDialog.Builder(this, dialogTheme).setTitle("Sync through your gist").setView(col)
        .setMessage("The same token and gist id as the extension's Settings > Sync.")
        .setPositiveButton("Save") { _, _ ->
            val t = token.text.toString().trim(); val g = GistSync.gistIdOf(id.text.toString())
            when {
                !GistSync.validToken(t) -> toast("That doesn't look like a GitHub token.")
                !GistSync.validGistId(g) -> toast("That doesn't look like a gist id.")
                else -> {
                    GistSync.save(this, t, g)
                    toast("Saved. Syncing…")
                    GistSync.syncNow(this) { m -> toast(m); render() }
                    render()
                }
            }
        }
        .setNegativeButton("Cancel", null).display()
}

internal fun MainActivity.screenAppearance(s: Settings) {
    fun put(change: android.content.SharedPreferences.Editor.() -> Unit) {
        uiPrefs().edit().apply(change).apply(); loadLook(); render()
    }
    header("Theme")
    val th = card()
    th.add(choiceRow("Appearance", listOf("Auto", "Light", "Dark"), themeMode) { mode ->
        themeMode = mode
        scroll.setBackgroundColor(cBg)
        applyBarStyle()
        render()
    })
    header("Accent colour", accentNames[accentI])
    val keep = accentI
    val shades = accentNames.indices.map { accentI = it; cBlue }
    accentI = keep
    val ac = card()
    ac.add(ChipFlow(this, dp(10), dp(10)).apply {
        setPadding(dp(14), dp(14), dp(14), dp(14))
        shades.forEachIndexed { i, shade ->
            addView(label(if (i == keep) "✓" else " ", 15f, SuiteColors.ON_ACCENT, true).apply {
                gravity = Gravity.CENTER
                background = fill(shade, 0, true)
                contentDescription = accentNames[i]
                width = dp(40); height = dp(40)
                isClickable = true
                setOnClickListener { put { putInt("accent2", i) } }
            })
        }
    })
    header("Layout")
    val ly = card()
    ly.add(choiceRow("Text size", listOf("Small", "Standard", "Large"), uiPrefs().getInt("textSize", 1)) { i -> put { putInt("textSize", i) } })
    ly.add(choiceRow("Corners", listOf("Square", "Standard", "Round"), cornerStyle) { i -> put { putInt("corners", i) } })
    ly.add(choiceRow("Row spacing", listOf("Compact", "Comfortable"), if (compactUi) 0 else 1) { i -> put { putBoolean("compact", i == 0) } })
    ly.add(switchRow("Icons in lists", listIcons) { on -> put { putBoolean("listIcons", on) } })
    ly.add(switchRow("Names under tab icons", tabLabels) { on -> put { putBoolean("tabLabels", on) } })
}

internal fun MainActivity.screenBlockLook(s: Settings) {
    val now = Clock.now()
    val ap = card()
    val noteNow = getSharedPreferences("ui", Context.MODE_PRIVATE).getString("note", "") ?: ""
    ap.add(valueRow("Note on the block screen", if (noteNow.isBlank()) "Not set" else "“" + noteNow.take(22) + (if (noteNow.length > 22) "…" else "") + "”", cBlue) { askNote(noteNow) })
    ap.add(valueRow("Block screen style", blockStyleNames[getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("blockStyle", 0).coerceIn(0, 2)], cBlue) {
        AlertDialog.Builder(this, dialogTheme).setTitle("Block screen style").setItems(blockStyleNames.toTypedArray()) { _, i ->
            getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putInt("blockStyle", i).apply(); render()
        }.setNegativeButton("Cancel", null).display()
    })
}

internal fun MainActivity.screenAi(s: Settings) {
    val now = Clock.now()
    header("Which AI checks your apps")
    val ai = card()
    val usesLocal = s.aiProvider != AppReview.ANTHROPIC
    ai.add(valueRow("Which AI", AppReview.providerLabel(s.aiProvider), cBlue) { askAiProvider(s) })
    ai.add(valueRow("Anthropic API key", if (s.aiKey.isEmpty()) "Not set" else "Set", if (s.aiKey.isEmpty()) cOrange else cGreen) { askAiKey(s) })
    if (usesLocal) {
        ai.add(valueRow("Local address", AppReview.localUrl(s.localAi), cSecondary) { askAiLocal(s, address = true) })
        ai.add(valueRow("Local model", AppReview.localModel(s.localAi), cSecondary) { askAiLocal(s, address = false) })
    }
    ai.add(valueRow("Anthropic model", AppReview.modelLabel(s.aiModel), cSecondary) { askAiModel(s) })
    ai.add(actionRow("Test the AI connection") { AppReviewer.testConnection(this); handlerPost(100) { render() }; handlerPost(2500) { render() }; handlerPost(8000) { render() }; handlerPost(30000) { render() } })
    AppReviewer.testStatus(this)?.let { t -> ai.add(rowShell().apply { addView(grow(label(t, 13f, if (t.startsWith("Test failed")) cRed else cSecondary))) }) }
    footer("The same choices as the Firefox extension. If the local model is off, Anthropic is asked instead, so stopping the server is no way round. That needs your API key. With no key, nothing new is reviewed while the server is off. Asking Anthropic less, or using Haiku instead of Sonnet, waits for the review delay.")
    if (usesLocal) {
        header("Morning reminder")
        val mr = card()
        mr.add(choiceRow("Tell me if it isn't running", MorningCheck.hours.map { if (it == 0) "Off" else "$it:00" }, MorningCheck.hours.indexOf(MorningCheck.hour(this)).coerceAtLeast(0)) { i -> MorningCheck.setHour(this, MorningCheck.hours[i]); render() })
        footer("A notification around this time, once a day. Tapping it opens Termux.")
    }
}

internal fun MainActivity.screenBackup(s: Settings) {
    val now = Clock.now()
    header("Settings")
    val bk = card()
    bk.add(actionRow("Export settings to a file") {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, "focus-filter-settings.json"), REQ_EXPORT)
    })
    bk.add(actionRow("Import settings from a file") {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)
    })
    bk.add(actionRow("Import focus-rules.json") {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RULES_IN)
    })
    bk.add(valueRow("focus-rules gist link", if (SharedRulesSync.url(this).isEmpty()) "Not set" else "Set · tap to change or refresh", cBlue) { askRulesGist() })
    bk.add(actionRow("Export focus-rules.json") {
        AlertDialog.Builder(this, dialogTheme).setTitle("Export focus-rules.json")
            .setMessage("Merge into an existing focus-rules.json (keeps the extension's and the Mac app's entries), or write a new file?")
            .setPositiveButton("Merge into a file…") { _, _ -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RULES_MERGE) }
            .setNeutralButton("New file") { _, _ ->
                val (out, msg) = SharedRules.export(Store.get(this), null, java.time.Instant.now().toString(), rulesGeneratedBy())
                if (out == null) toast(msg) else { pendingRulesExport = out; startRulesSave() }
            }
            .setNegativeButton("Cancel", null).display()
    })
}

internal fun MainActivity.screenAdvanced(s: Settings) {
    val now = Clock.now()
    header("Screen capture")
    val adv = card()
    for (secs in listOf(8, 20, 40)) {
        adv.add(actionRow("Capture next screen (${secs}s)") {
            val g = GuardService.instance
            if (g == null) toast("Accessibility service isn't running") else {
                g.captureScreenIn(secs * 1000L)
                toast("Open the app and the screen you want within $secs seconds…")
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
    }
    adv.add(actionRow("Share last capture") {
        val d = Store.lastDump(this)
        if (d == null) toast("No capture yet") else
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, d), "Share capture"))
    })
    adv.add(actionRow("Copy last capture") {
        val d = Store.lastDump(this)
        if (d == null) toast("No capture yet") else {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("capture", d))
            toast("Copied")
        }
    })
    footer("Records the layout of the screen you open in the next 8 seconds, so the Instagram and Snapchat rules can be tuned. It contains on-screen text, so check it before sharing.")

    val rs = card()
    val older = Features.blocks.filter { s.isOn(it) }
    if (older.isNotEmpty() || s.blockSchedules.isNotEmpty() || s.limits.isNotEmpty()) {
        rs.add(valueRow("Older switches still on", "${older.size + s.blockSchedules.size + s.limits.size}", cOrange) {
            val lines = RuleText.fromSettings(s).filter { it.startsWith("hide ") || it.startsWith("block ") || it.startsWith("limit ") } + s.blockSchedules.map { "schedule: $it" } + s.limits.map { (k, m) -> "limit ${limitName(k)} $m min a day" }
            showText("Older switches still on", lines.joinToString("\n") + "\n\nThe Instagram, Snapchat and blocking-schedule screens are gone, so write what you want as rules. These older settings still apply until you turn them off.")
        })
        rs.add(actionRow("Turn the older switches off (waits for their delays)") {
            older.forEach { Store.request(this, Change.toggle(it, false)) }
            s.blockSchedules.forEach { Store.request(this, Change.removeBlockSchedule(it)) }
            s.limits.keys.forEach { Store.request(this, Change.limit(it, 0)) }
            render()
        })
    }
}

/** Builds every screen once and reads its text, so search covers what is really there. */
internal fun MainActivity.searchIndex(): List<SearchHit> {
    val s = Store.get(this)
    val out = ArrayList<SearchHit>()
    val keepPage = page; val keepOpen = openScreen
    val keepTab = rulesTab()
    fun take(tab: String, rules: Int?, screen: String?, place: String) {
        fun walk(v: View) {
            if (v is TextView) { if (v.text.length >= 3 && v !is EditText) out.add(SearchHit(tab, rules, screen, place, v.text.toString().trim())); return }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }
    fun build(tab: String, rules: Int?, screen: String?, place: String, draw: () -> Unit) {
        root.removeAllViews(); curBody = null
        try { draw(); take(tab, rules, screen, place) } catch (e: Throwable) { }
    }
    for ((key, name) in pages) {
        if (key == "rules") {
            build(key, 0, null, "Rules · Written") { pageCommands(s) }
            build(key, 1, null, "Rules · Downtime") { pageDowntime(s) }
            build(key, 2, null, "Rules · Apps") { pageApps(s) }
        } else build(key, null, null, name) {
            page = key
            buildTab(s)
        }
    }
    for ((id, t) in screenTitles) {
        val tab = pages.first { it.first == t.first }.second
        build(t.first, null, id, "$tab · ${t.second}") {
            largeTitle(t.second, null)
            buildScreen(id, s)
        }
    }
    page = keepPage; openScreen = keepOpen
    uiPrefs().edit().putInt("rulesTab", keepTab).apply()
    render()
    return out
}

internal fun MainActivity.showSearch() {
    val index = searchIndex()
    val dlg = android.app.Dialog(this, dialogTheme)
    dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val page0 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cBg) }
    page0.setOnApplyWindowInsetsListener { v, ins -> @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins }
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        hint = "Search"
        textSize = 17f * textScale
        isSingleLine = true
        background = null
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
    }
    val clear = label("✕", 16f, cSecondary).apply {
        setPadding(dp(12), dp(12), dp(14), dp(12)); visibility = View.GONE; contentDescription = "Clear"
        isClickable = true; setOnClickListener { et.setText("") }
    }
    val bar = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(6), dp(8))
        addView(LinearLayout(this@showSearch).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = fill(cCard, 14)
            setPadding(dp(12), 0, 0, 0)
            addView(android.widget.ImageView(this@showSearch).apply { setImageResource(R.drawable.ic_r_search); setColorFilter(cSecondary) }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) })
            addView(et, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(clear)
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        addView(label("Cancel", 16f, cBlue).apply { setPadding(dp(12), dp(12), dp(10), dp(12)); isClickable = true; setOnClickListener { dlg.dismiss() } })
    }
    val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(24)) }
    page0.addView(bar)
    page0.addView(ScrollView(this).apply { addView(results) }, LinearLayout.LayoutParams(match, 0, 1f))

    fun heading(t: String) = results.addView(label(t, 13f, cSecondary, true).apply { setPadding(dp(22), dp(14), dp(22), dp(4)) })
    fun box(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = fill(cCard, 16); clipToOutline = true
        results.addView(this, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(2), dp(16), dp(2)) })
    }
    fun entry(into: LinearLayout, text: CharSequence, run: () -> Unit) {
        into.add(rowShell { dlg.dismiss(); run() }.apply {
            addView(grow(label("", 15f, cLabel).apply { this.text = text }))
            addView(label("  ›", 20f, cDisabled))
        })
    }
    fun marked(t: String, words: List<String>): CharSequence {
        val out = android.text.SpannableString(t)
        val low = t.lowercase()
        for (w in words) {
            val at = low.indexOf(w)
            if (at >= 0 && at + w.length <= out.length) out.setSpan(android.text.style.ForegroundColorSpan(cBlue), at, at + w.length, 0)
        }
        return out
    }
    fun show(q: String) {
        results.removeAllViews()
        clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
        val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) {
            heading("Go to")
            val c = box()
            for ((title, id) in listOf("Downtime schedules" to "schedule", "App review" to "review", "Delays" to "delays",
                    "Health checks" to "health", "AI model and key" to "ai", "Appearance" to "appearance", "Backup and sharing" to "backup"))
                entry(c, title) { goTab(screenTitles.getValue(id).first); open(id) }
            return
        }
        val hits = index.filter { h -> val hay = (h.place + " " + h.text).lowercase(); words.all { it in hay } }
            .distinctBy { it.place + "|" + it.text }.take(30)
        if (hits.isEmpty()) results.addView(label("Nothing found for “$q”", 15f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(40), dp(22), dp(12)) })
        for ((place, group) in hits.groupBy { it.place }) {
            heading(place)
            val c = box()
            for (h in group) entry(c, marked(h.text.lineSequence().first().take(80), words)) {
                if (h.screen != null) { goTab(h.tab); open(h.screen) } else goTab(h.tab, h.rules)
                scroll.postDelayed({
                    fun find(v: View): View? = if (v is TextView && v.text.toString().trim() == h.text) v
                        else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
                    find(root)?.let { scrollToView(it) }
                }, 200)
            }
        }
    }
    et.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(e: Editable?) { show(e?.toString().orEmpty()) }
        override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
    })
    show("")
    dlg.setContentView(page0)
    dlg.window?.apply {
        setBackgroundDrawable(GradientDrawable().apply { setColor(cBg) })
        decorView.setPadding(0, 0, 0, 0)
        setLayout(match, match)
        setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }
    dlg.show()
    et.requestFocus()
}

internal fun MainActivity.backupTicks(): Set<String> = getSharedPreferences("ui", Context.MODE_PRIVATE).getStringSet("backupTicks", emptySet()) ?: emptySet()

internal fun MainActivity.backupDone(): Boolean = backupTicks().size >= backupItems.size

/** An interactive list: tick each thing once it is saved somewhere safe. Removing an account deletes what was kept only on the phone. */
internal fun MainActivity.showBackupCheck(then: (() -> Unit)? = null) {
    val ticked = BooleanArray(backupItems.size) { backupTicks().contains(it.toString()) }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle("Save your data first")
        .setMultiChoiceItems(backupItems.toTypedArray(), ticked) { _, i, on -> ticked[i] = on }
        .setPositiveButton("Save ticks") { _, _ ->
            val set = HashSet<String>(); for (i in ticked.indices) if (ticked[i]) set.add(i.toString())
            getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putStringSet("backupTicks", set).apply()
            toast(if (set.size >= backupItems.size) "All ticked. You can remove the accounts." else "${set.size} of ${backupItems.size} ticked")
            render(); then?.invoke()
        }
        .setNeutralButton("Open Takeout") { _, _ ->
            try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://takeout.google.com"))) } catch (e: Exception) { toast("Go to takeout.google.com in a browser.") }
        }
        .setNegativeButton("Close", null)
        .display()
}

internal fun MainActivity.askAiKey(s: Settings) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        hint = "sk-ant-…"
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle("Anthropic API key")
        .setMessage("Stored only on this phone and sent only to Anthropic. Replacing it applies at once; removing it waits for the delay. Leave empty to remove.")
        .setView(et)
        .setPositiveButton("Save") { _, _ -> go(Change.aiKey(et.text.toString().trim())) }
        .setNegativeButton("Cancel", null)
        .display()
}

internal fun MainActivity.askAiProvider(s: Settings) {
    val opts = AppReview.providers
    AlertDialog.Builder(this, dialogTheme)
        .setTitle("Which AI checks your apps")
        .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), opts.indexOfFirst { it.first == s.aiProvider }.coerceAtLeast(0)) { d, idx ->
            d.dismiss()
            go(Change.aiProvider(opts[idx].first))
        }
        .setNegativeButton("Cancel", null)
        .display()
}

internal fun MainActivity.askAiLocal(s: Settings, address: Boolean) {
    val url = AppReview.localUrl(s.localAi)
    val model = AppReview.localModel(s.localAi)
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        inputType = InputType.TYPE_CLASS_TEXT
        hint = if (address) AppReview.DEFAULT_LOCAL_URL else AppReview.DEFAULT_LOCAL_MODEL
        setText(if (address) url else model)
        setPadding(dp(22), dp(12), dp(22), dp(12))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(if (address) "Local address" else "Local model")
        .setMessage(if (address) "The chat server on this phone, such as Ollama in Termux. Only this phone's own address works." else "The model's name, as the server knows it.")
        .setView(et)
        .setPositiveButton("Save") { _, _ ->
            val v = et.text.toString().trim()
            val next = if (address) v.ifEmpty { AppReview.DEFAULT_LOCAL_URL } + " " + model else url + " " + v.ifEmpty { AppReview.DEFAULT_LOCAL_MODEL }
            go(Change.aiLocal(next))
        }
        .setNegativeButton("Cancel", null)
        .display()
}

internal fun MainActivity.askAiModel(s: Settings) {
    val opts = AppReview.models
    AlertDialog.Builder(this, dialogTheme)
        .setTitle("Anthropic model")
        .setSingleChoiceItems(opts.map { it.name + "\n" + it.blurb }.toTypedArray(), AppReview.tier(s.aiModel).coerceAtLeast(0)) { d, idx ->
            d.dismiss()
            go(Change.aiModel(opts[idx].id))
        }
        .setNegativeButton("Cancel", null)
        .display()
}

internal fun MainActivity.askAiRules(s: Settings) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setText(s.aiRules)
        minLines = 5
        gravity = Gravity.TOP
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle("What counts as appropriate")
        .setMessage("Written in your own words. Changing it waits for the delay.")
        .setView(et)
        .setPositiveButton("Save") { _, _ -> go(Change.aiRules(et.text.toString().trim())) }
        .setNeutralButton("Reset") { _, _ -> go(Change.aiRules(AppReview.DEFAULT_RULES)) }
        .setNegativeButton("Cancel", null)
        .display()
}

// ---------------------------------------------------------------- focus-rules file
internal fun MainActivity.rulesGeneratedBy(): String = "focus-filter-android " + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" })

internal fun MainActivity.startRulesSave() {
    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, "focus-rules.json"), REQ_RULES_OUT)
}

/** Shows what reading a focus-rules file would do, then does it. Tightening is instant; loosening waits the normal delay. */
internal fun MainActivity.showRulesPlan(plan: SharedRules.Plan) {
    if (plan.error != null) { toast(plan.error); return }
    val s = Store.get(this)
    val prevText = getSharedPreferences("focus_rules_sync", Context.MODE_PRIVATE).getString("imported", "") ?: ""
    val cs = SharedRules.changes(s, plan, prevText.split('\n').filter { it.isNotBlank() }.toSet())
    val adds = cs.filter { it.kind == Change.RULE_ADD }; val rems = cs.filter { it.kind == Change.RULE_REMOVE }
    val sb = StringBuilder()
    if (cs.isEmpty()) sb.append("Nothing to change: everything usable in this file is already here.")
    else {
        sb.append("Adds ${adds.size} line" + (if (adds.size == 1) "" else "s") + " (instant):\n").append(adds.joinToString("\n") { "  " + it.value })
        if (rems.isNotEmpty()) sb.append("\n\nRemoves ${rems.size} line" + (if (rems.size == 1) "" else "s") + " an earlier import added and the file no longer has (each waits the normal delay):\n").append(rems.joinToString("\n") { "  " + it.value })
    }
    if (plan.skipped.isNotEmpty()) sb.append("\n\nSkipped ${plan.skipped.size}:\n").append(plan.skipped.take(8).joinToString("\n") { "  " + it }).append(if (plan.skipped.size > 8) "\n  …and ${plan.skipped.size - 8} more" else "")
    val b = AlertDialog.Builder(this, dialogTheme).setTitle("Read focus-rules").setMessage(sb.toString()).setNegativeButton("Cancel", null)
    if (cs.isNotEmpty()) b.setPositiveButton("Apply") { _, _ ->
        gated(cs) {
            val r = SharedRulesSync.apply(this, plan)
            toast("${r.applied} applied, ${r.queued} waiting" + (if (r.refused > 0) ", ${r.refused} refused" else ""))
            render()
        }
    }
    b.display()
}

internal fun MainActivity.askRulesGist() {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary); hint = "https://gist.githubusercontent.com/…/raw/focus-rules.json"
        setText(SharedRulesSync.url(this@askRulesGist)); setSingleLine(true)
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme).setTitle("focus-rules gist link")
        .setMessage("Paste the raw link of focus-rules.json from your gist. It is re-read every few hours; anything it would loosen waits the usual delay. Only https links to gist.githubusercontent.com or raw.githubusercontent.com are accepted.")
        .setView(et)
        .setPositiveButton("Save and read now") { _, _ ->
            val u = et.text.toString().trim()
            if (u.isEmpty()) { SharedRulesSync.setUrl(this, ""); render(); return@setPositiveButton }
            if (!SharedRulesSync.validUrl(u)) { toast("That isn't a raw gist link."); return@setPositiveButton }
            SharedRulesSync.setUrl(this, u)
            toast("Fetching…")
            SharedRulesSync.fetch(u) { text, err -> handler.post { if (text == null) toast(err ?: "Failed") else showRulesPlan(SharedRules.parse(text)) } }
        }
        .setNegativeButton("Cancel", null).display()
}

internal class SearchHit(val tab: String, val rules: Int?, val screen: String?, val place: String, val text: String)
