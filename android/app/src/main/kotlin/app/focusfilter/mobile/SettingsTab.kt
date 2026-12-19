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
    // SUITE-SPEC §8: no section or tab-order setting any more; an order saved by an older version is ignored.
    val saved = emptyList<String>()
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
}

// ---------------------------------------------------------------- Settings
internal fun MainActivity.pageSettings(s: Settings) {
    section("look") {
        header(getString(R.string.ui_look))
        val l = card()
        l.add(iconRow(R.drawable.ic_r_eye, getString(R.string.ui_look), getString(R.string.ui_theme_accent_text_size_block_screen)) { open("appearance") })
    }
    section("sync") {
        header(getString(R.string.ui_sync))
        val on = GistSync.configured(this)
        card().add(iconRow(R.drawable.ic_r_share, getString(R.string.ui_sync_through_your_gist), if (on) GistSync.status(this).ifEmpty { getString(R.string.ui_set_up) } else getString(R.string.ui_with_the_extension_your_mac_and),
            if (on) getString(R.string.ui_on) else getString(R.string.ui_off), if (on) cGreen else cSecondary) { open("sync") })
    }
    section("ai") {
        header(getString(R.string.ui_ai))
        val a = card()
        a.add(iconRow(R.drawable.ic_r_key, getString(R.string.ui_ai_model_and_key), getString(R.string.ui_for_rule_checks_and_app_review),
            if (s.aiReady) getString(R.string.ui_set) else getString(R.string.ui_not_set), if (s.aiReady) cGreen else cOrange) { open("ai") })
    }
    section("data") {
        header(getString(R.string.ui_data))
        card().add(iconRow(R.drawable.ic_r_share, getString(R.string.ui_backup_and_sharing), getString(R.string.ui_export_import_focus_rules_file)) { open("backup") })
    }
    section("help") {
        header(getString(R.string.ui_help))
        val h = card()
        h.add(iconRow(R.drawable.ic_r_search, getString(R.string.ui_search), getString(R.string.ui_find_a_setting_rule_or_app)) { showSearch() })
        h.add(iconRow(R.drawable.ic_r_help, getString(R.string.ui_take_the_tour)) { showTour() })
        h.add(iconRow(R.drawable.ic_nav_protection, getString(R.string.ui_how_accessibility_is_used)) { open("a11y") })
        h.add(iconRow(R.drawable.ic_nav_settings, getString(R.string.ui_advanced), getString(R.string.ui_screen_capture_older_switches)) { open("advanced") })
    }
    root.addView(label(getString(R.string.ui_focus_filter_suite) + versionName(), 12f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0) })
}

// ---------------------------------------------------------------- detail screens

/** Settings > Sync: the GitHub token and gist id shared with the extension (SUITE-SPEC §5). */
internal fun MainActivity.screenSync(s: Settings) {
    val on = GistSync.configured(this)
    header(getString(R.string.ui_gist))
    val g = card()
    g.add(valueRow(getString(R.string.ui_token_and_gist_id), if (on) getString(R.string.ui_saved_on_this_phone_tap_to) else getString(R.string.ui_not_set), cBlue) { askGist() })
    if (on) {
        g.add(valueRow(getString(R.string.ui_last_sync), GistSync.status(this).ifEmpty { getString(R.string.ui_not_yet) } + (GistSync.lastOk(this).takeIf { it > 0 }?.let { " · " + SleepSchedule.formatClock(it, System.currentTimeMillis()) } ?: "")))
        g.add(actionRow(getString(R.string.ui_sync_now)) { toast(getString(R.string.ui_syncing)); GistSync.syncNow(this) { m -> toast(m); render() } })
        g.add(actionRow(getString(R.string.ui_stop_syncing_on_this_phone), cRed) {
            confirm(getString(R.string.ui_stop_syncing), getString(R.string.ui_the_token_and_gist_id_are), getString(R.string.ui_stop)) { GistSync.forget(this); render() }
        })
    }
    help("sync")
    header(getString(R.string.ui_this_device))
    card().add(valueRow(getString(R.string.ui_name), GistSync.deviceName(this), cBlue) {
        val et = EditText(this).apply { setText(GistSync.deviceName(this@screenSync)); setSingleLine(true); setPadding(dp(24), dp(14), dp(24), dp(14)) }
        AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_device_name)).setView(et)
            .setPositiveButton(getString(R.string.ui_save)) { _, _ -> if (et.text.isNotBlank()) { GistSync.setDeviceName(this, et.text.toString()); render() } }
            .setNegativeButton(getString(R.string.ui_cancel), null).display()
    })
}

internal fun MainActivity.askGist() {
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
    val token = EditText(this).apply {
        hint = getString(R.string.ui_github_token_ghp_or_github_pat); setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    val id = EditText(this).apply { hint = getString(R.string.ui_gist_id_or_link); setSingleLine(true) }
    col.addView(token); col.addView(id)
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_sync_through_your_gist)).setView(col)
        .setMessage(getString(R.string.ui_the_same_token_and_gist_id))
        .setPositiveButton(getString(R.string.ui_save)) { _, _ ->
            val t = token.text.toString().trim(); val g = GistSync.gistIdOf(id.text.toString())
            when {
                !GistSync.validToken(t) -> toast(getString(R.string.ui_that_doesn_t_look_like_a))
                !GistSync.validGistId(g) -> toast(getString(R.string.ui_that_doesn_t_look_like_a_2))
                else -> {
                    GistSync.save(this, t, g)
                    toast(getString(R.string.ui_saved_syncing))
                    GistSync.syncNow(this) { m -> toast(m); render() }
                    render()
                }
            }
        }
        .setNegativeButton(getString(R.string.ui_cancel), null).display()
}

/** Settings > Look (SUITE-SPEC §8): Theme, Accent, Text size, and a pure-black block screen. Nothing else. */
internal fun MainActivity.screenAppearance(s: Settings) {
    fun put(change: android.content.SharedPreferences.Editor.() -> Unit) {
        uiPrefs().edit().apply(change).apply(); loadLook(); render(); GistSync.changed(this)
    }
    header(getString(R.string.ui_theme))
    card().add(choiceRow(getString(R.string.ui_theme), Look.themes, themeMode) { mode ->
        themeMode = mode
        scroll.setBackgroundColor(cBg)
        applyBarStyle()
        render()
        GistSync.changed(this)
    })
    header(getString(R.string.ui_accent), accentNames[accentI])
    val keep = accentI
    val ac = card()
    ac.add(ChipFlow(this, dp(10), dp(10)).apply {
        setPadding(dp(14), dp(14), dp(14), dp(14))
        Look.accents.forEachIndexed { i, a ->
            addView(label(if (i == keep) "✓" else " ", 15f, SuiteColors.ON_ACCENT, true).apply {
                gravity = Gravity.CENTER
                background = fill(if (dark) a.dark else a.light, 0, true)
                contentDescription = a.name + if (i == keep) ", selected" else ""
                width = dp(40); height = dp(40)
                isClickable = true
                setOnClickListener { put { putInt("accent3", i) } }
            })
        }
    })
    header(getString(R.string.ui_text_size))
    card().add(choiceRow("Text size", Look.textSizes, uiPrefs().getInt("textSize", 1).coerceIn(0, 2)) { i -> put { putInt("textSize", i) } })
    header(getString(R.string.ui_block_screen))
    card().add(switchRow("Pure black background", uiPrefs().getBoolean("pureBlack", false), "Instead of the suite's dark grey") { on -> put { putBoolean("pureBlack", on) } })
}

internal fun MainActivity.screenAi(s: Settings) {
    val now = Clock.now()
    header(getString(R.string.ui_which_ai_checks_your_apps))
    val ai = card()
    val usesLocal = s.aiProvider != AppReview.ANTHROPIC
    ai.add(valueRow(getString(R.string.ui_which_ai), AppReview.providerLabel(s.aiProvider), cBlue) { askAiProvider(s) })
    ai.add(valueRow(getString(R.string.ui_anthropic_api_key), if (s.aiKey.isEmpty()) getString(R.string.ui_not_set) else getString(R.string.ui_set), if (s.aiKey.isEmpty()) cOrange else cGreen) { askAiKey(s) })
    if (usesLocal) {
        ai.add(valueRow(getString(R.string.ui_local_address), AppReview.localUrl(s.localAi), cSecondary) { askAiLocal(s, address = true) })
        ai.add(valueRow(getString(R.string.ui_local_model), AppReview.localModel(s.localAi), cSecondary) { askAiLocal(s, address = false) })
    }
    ai.add(valueRow(getString(R.string.ui_anthropic_model), AppReview.modelLabel(s.aiModel), cSecondary) { askAiModel(s) })
    ai.add(actionRow(getString(R.string.ui_test_the_ai_connection)) { AppReviewer.testConnection(this); handlerPost(100) { render() }; handlerPost(2500) { render() }; handlerPost(8000) { render() }; handlerPost(30000) { render() } })
    AppReviewer.testStatus(this)?.let { t -> ai.add(rowShell().apply { addView(grow(label(t, 13f, if (t.startsWith("Test failed")) cRed else cSecondary))) }) }
    help("ai-choice")
    if (usesLocal) {
        header(getString(R.string.ui_morning_reminder))
        val mr = card()
        mr.add(choiceRow("Tell me if it isn't running", MorningCheck.hours.map { if (it == 0) "Off" else "$it:00" }, MorningCheck.hours.indexOf(MorningCheck.hour(this)).coerceAtLeast(0)) { i -> MorningCheck.setHour(this, MorningCheck.hours[i]); render() })
        footer(getString(R.string.ui_a_notification_around_this_time_once))
    }
}

internal fun MainActivity.screenBackup(s: Settings) {
    val now = Clock.now()
    header(getString(R.string.ui_settings))
    val bk = card()
    bk.add(actionRow(getString(R.string.ui_export_settings_to_a_file)) {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, "focus-filter-settings.json"), REQ_EXPORT)
    })
    bk.add(actionRow(getString(R.string.ui_import_settings_from_a_file)) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)
    })
    bk.add(actionRow(getString(R.string.ui_import_focus_rules_json)) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RULES_IN)
    })
    bk.add(valueRow(getString(R.string.ui_focus_rules_gist_link), if (SharedRulesSync.url(this).isEmpty()) getString(R.string.ui_not_set) else getString(R.string.ui_set_tap_to_change_or_refresh), cBlue) { askRulesGist() })
    bk.add(actionRow(getString(R.string.ui_export_focus_rules_json)) {
        AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_export_focus_rules_json))
            .setMessage(getString(R.string.ui_merge_into_an_existing_focus_rules))
            .setPositiveButton("Merge into a file…") { _, _ -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RULES_MERGE) }
            .setNeutralButton(getString(R.string.ui_new_file)) { _, _ ->
                val (out, msg) = SharedRules.export(Store.get(this), null, java.time.Instant.now().toString(), rulesGeneratedBy())
                if (out == null) toast(msg) else { pendingRulesExport = out; startRulesSave() }
            }
            .setNegativeButton(getString(R.string.ui_cancel), null).display()
    })
}

internal fun MainActivity.screenAdvanced(s: Settings) {
    val now = Clock.now()
    header(getString(R.string.ui_screen_capture))
    val adv = card()
    for (secs in listOf(8, 20, 40)) {
        adv.add(actionRow(getString(R.string.ui_capture_next_screen_s, secs)) {
            val g = GuardService.instance
            if (g == null) toast("Accessibility service isn't running") else {
                g.captureScreenIn(secs * 1000L)
                toast(getString(R.string.ui_open_the_app_and_the_screen, secs))
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
    }
    adv.add(actionRow(getString(R.string.ui_share_last_capture)) {
        val d = Store.lastDump(this)
        if (d == null) toast("No capture yet") else
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, d), "Share capture"))
    })
    adv.add(actionRow(getString(R.string.ui_copy_last_capture)) {
        val d = Store.lastDump(this)
        if (d == null) toast("No capture yet") else {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("capture", d))
            toast(getString(R.string.ui_copied_2))
        }
    })
    help("capture")

    val rs = card()
    val older = Features.blocks.filter { s.isOn(it) }
    if (older.isNotEmpty() || s.blockSchedules.isNotEmpty() || s.limits.isNotEmpty()) {
        rs.add(valueRow(getString(R.string.ui_older_switches_still_on), "${older.size + s.blockSchedules.size + s.limits.size}", cOrange) {
            val lines = RuleText.fromSettings(s).filter { it.startsWith("hide ") || it.startsWith("block ") || it.startsWith("limit ") } + s.blockSchedules.map { "schedule: $it" } + s.limits.map { (k, m) -> "limit ${limitName(k)} $m min a day" }
            showText(getString(R.string.ui_older_switches_still_on), lines.joinToString("\n") + getString(R.string.ui_the_instagram_snapchat_and_blocking_schedule))
        })
        rs.add(actionRow(getString(R.string.ui_turn_the_older_switches_off_waits)) {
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
            build(key, 0, null, getString(R.string.ui_rules_written)) { pageCommands(s) }
            build(key, 1, null, getString(R.string.ui_rules_downtime)) { pageDowntime(s) }
            build(key, 2, null, getString(R.string.ui_rules_apps)) { pageApps(s) }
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
        hint = getString(R.string.ui_search)
        textSize = 17f * textScale
        isSingleLine = true
        background = null
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
    }
    val clear = label("✕", 16f, cSecondary).apply {
        setPadding(dp(12), dp(12), dp(14), dp(12)); visibility = View.GONE; contentDescription = getString(R.string.ui_clear)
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
        addView(label(getString(R.string.ui_cancel), 16f, cBlue).apply { setPadding(dp(12), dp(12), dp(10), dp(12)); isClickable = true; setOnClickListener { dlg.dismiss() } })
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
            heading(getString(R.string.ui_go_to))
            val c = box()
            for ((title, id) in listOf("Downtime schedules" to "schedule", "App review" to "review", "Delays" to "delays",
                    "Health checks" to "health", "AI model and key" to "ai", "Look" to "appearance", "Backup and sharing" to "backup"))
                entry(c, title) { goTab(screenTitles.getValue(id).first); open(id) }
            return
        }
        val hits = index.filter { h -> val hay = (h.place + " " + h.text).lowercase(); words.all { it in hay } }
            .distinctBy { it.place + "|" + it.text }.take(30)
        if (hits.isEmpty()) results.addView(label(getString(R.string.ui_nothing_found_for, q), 15f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(40), dp(22), dp(12)) })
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
        .setTitle(getString(R.string.ui_save_your_data_first))
        .setMultiChoiceItems(backupItems.toTypedArray(), ticked) { _, i, on -> ticked[i] = on }
        .setPositiveButton(getString(R.string.ui_save_ticks)) { _, _ ->
            val set = HashSet<String>(); for (i in ticked.indices) if (ticked[i]) set.add(i.toString())
            getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putStringSet("backupTicks", set).apply()
            toast(if (set.size >= backupItems.size) getString(R.string.ui_all_ticked_you_can_remove_the) else getString(R.string.ui_of_ticked, (set.size), (backupItems.size)))
            render(); then?.invoke()
        }
        .setNeutralButton(getString(R.string.ui_open_takeout)) { _, _ ->
            try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://takeout.google.com"))) } catch (e: Exception) { toast("Go to takeout.google.com in a browser.") }
        }
        .setNegativeButton(getString(R.string.ui_close), null)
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
        .setTitle(getString(R.string.ui_anthropic_api_key))
        .setMessage(getString(R.string.ui_stored_only_on_this_phone_and))
        .setView(et)
        .setPositiveButton("Save") { _, _ -> go(Change.aiKey(et.text.toString().trim())) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.askAiProvider(s: Settings) {
    val opts = AppReview.providers
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_which_ai_checks_your_apps))
        .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), opts.indexOfFirst { it.first == s.aiProvider }.coerceAtLeast(0)) { d, idx ->
            d.dismiss()
            go(Change.aiProvider(opts[idx].first))
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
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
        .setTitle(if (address) getString(R.string.ui_local_address) else getString(R.string.ui_local_model))
        .setMessage(if (address) getString(R.string.ui_the_chat_server_on_this_phone) else getString(R.string.ui_the_model_s_name_as_the))
        .setView(et)
        .setPositiveButton(getString(R.string.ui_save)) { _, _ ->
            val v = et.text.toString().trim()
            val next = if (address) v.ifEmpty { AppReview.DEFAULT_LOCAL_URL } + " " + model else url + " " + v.ifEmpty { AppReview.DEFAULT_LOCAL_MODEL }
            go(Change.aiLocal(next))
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.askAiModel(s: Settings) {
    val opts = AppReview.models
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_anthropic_model))
        .setSingleChoiceItems(opts.map { it.name + "\n" + it.blurb }.toTypedArray(), AppReview.tier(s.aiModel).coerceAtLeast(0)) { d, idx ->
            d.dismiss()
            go(Change.aiModel(opts[idx].id))
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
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
        .setTitle(getString(R.string.ui_what_counts_as_appropriate))
        .setMessage(getString(R.string.ui_written_in_your_own_words_changing))
        .setView(et)
        .setPositiveButton("Save") { _, _ -> go(Change.aiRules(et.text.toString().trim())) }
        .setNeutralButton("Reset") { _, _ -> go(Change.aiRules(AppReview.DEFAULT_RULES)) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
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
    if (cs.isEmpty()) sb.append(getString(R.string.ui_nothing_to_change_everything_usable_in))
    else {
        sb.append("Adds ${adds.size} line" + (if (adds.size == 1) "" else "s") + " (instant):\n").append(adds.joinToString("\n") { "  " + it.value })
        if (rems.isNotEmpty()) sb.append("\n\nRemoves ${rems.size} line" + (if (rems.size == 1) "" else "s") + " an earlier import added and the file no longer has (each waits the normal delay):\n").append(rems.joinToString("\n") { "  " + it.value })
    }
    if (plan.skipped.isNotEmpty()) sb.append(getString(R.string.ui_skipped, (plan.skipped.size))).append(plan.skipped.take(8).joinToString("\n") { "  " + it }).append(if (plan.skipped.size > 8) getString(R.string.ui_and_more, (plan.skipped.size - 8)) else "")
    val b = AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_read_focus_rules)).setMessage(sb.toString()).setNegativeButton(getString(R.string.ui_cancel), null)
    if (cs.isNotEmpty()) b.setPositiveButton(getString(R.string.ui_apply)) { _, _ ->
        gated(cs) {
            val r = SharedRulesSync.apply(this, plan)
            toast(getString(R.string.ui_applied_waiting, (r.applied), (r.queued)) + (if (r.refused > 0) getString(R.string.ui_refused, (r.refused)) else ""))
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
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_focus_rules_gist_link))
        .setMessage(getString(R.string.ui_paste_the_raw_link_of_focus))
        .setView(et)
        .setPositiveButton(getString(R.string.ui_save_and_read_now)) { _, _ ->
            val u = et.text.toString().trim()
            if (u.isEmpty()) { SharedRulesSync.setUrl(this, ""); render(); return@setPositiveButton }
            if (!SharedRulesSync.validUrl(u)) { toast(getString(R.string.ui_that_isn_t_a_raw_gist)); return@setPositiveButton }
            SharedRulesSync.setUrl(this, u)
            toast(getString(R.string.ui_fetching))
            SharedRulesSync.fetch(u) { text, err -> handler.post { if (text == null) toast(err ?: "Failed") else showRulesPlan(SharedRules.parse(text)) } }
        }
        .setNegativeButton(getString(R.string.ui_cancel), null).display()
}

internal class SearchHit(val tab: String, val rules: Int?, val screen: String?, val place: String, val text: String)
