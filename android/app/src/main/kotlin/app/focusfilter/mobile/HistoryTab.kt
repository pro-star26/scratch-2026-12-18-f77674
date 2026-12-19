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

// The History tab: blocks, weekly summary, self-test and per-app details.
// These are extension functions on MainActivity, split out of it with no change in behaviour.

// ---------------------------------------------------------------- History
internal fun MainActivity.pageHistory(s: Settings) {
    val now = Clock.now()
    val two = try { BlockLog.summary(this, 2).perDay } catch (e: Throwable) { emptyList() }
    val st = Streaks.compute(ReportStore.loosened(this), ReportStore.first(this, now), java.time.LocalDate.now().toEpochDay())
    section("numbers") {
        statCards(
            Triple(getString(R.string.ui_blocks_today), (two.lastOrNull()?.second ?: 0).toString(), "yesterday " + (if (two.size > 1) two[two.size - 2].second else 0)) to cLabel,
            Triple(getString(R.string.ui_days_without_loosening), st.current.toString(), "best ${st.best}") to (if (st.current > 0) cGreen else cLabel))
    }

    // SUITE-SPEC §10: the clean-day calendar for this month.
    section("calendar") {
        val today = java.time.LocalDate.now()
        val grid = Streaks.month(ReportStore.loosened(this), ReportStore.first(this, now), today.toEpochDay(), today.year, today.monthValue)
        val monthName = today.month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, java.util.Locale.getDefault()) + " " + today.year
        header(getString(R.string.history_clean_days), monthName)
        val cc = card()
        cc.addView(MonthGridView(grid, Streaks.monthSummary(grid, monthName)))
        cc.add(rowShell().apply { addView(label(getString(R.string.history_clean_days_key), Look.CAPTION, cSecondary)) })
    }

    // SUITE-SPEC §9: every device's `days` added up, shown once two or more devices send them.
    section("alldevices") {
        val now = Clock.now()
        val today = app.focusfilter.core.Limits.dayKey(now)
        val devs = try { GistSync.devices(this).filter { it.id != GistSync.deviceId(this) } + GistSync.deviceState(this) } catch (e: Throwable) { emptyList() }
        val (total, rows) = SuiteSync.week(devs, today)
        if (rows.size >= 2) {
            header(getString(R.string.ui_this_week_all_devices))
            val c = card()
            fun line(d: SuiteSync.Day) = Durations.format(d.focusMinutes * 60_000L) + getString(R.string.ui_focus) + d.blocked + getString(R.string.ui_blocked) + Durations.format(d.limitedMinutes * 60_000L) + getString(R.string.ui_on_limited_apps)
            c.add(itemRow(getString(R.string.ui_all_devices), line(total), "", cSecondary) {})
            for ((d, w) in rows.sortedByDescending { it.second.focusMinutes }) c.add(itemRow(d.name, line(w), "", cSecondary) {})
        }
    }

    section("week") {
        header(getString(R.string.ui_last_7_days), getString(R.string.ui_30_days), cBlue) { open("month") }
        val week = try { BlockLog.summary(this, 7) } catch (e: Throwable) { null }
        val wc = card()
        if (week != null && week.perDay.any { it.second > 0 }) wc.add(BarsView(week.perDay, cBlue, cSecondary))
        else wc.add(emptyRow(getString(R.string.ui_nothing_blocked_yet), getString(R.string.ui_add_rule)) { goTab("rules", 0) })
    }

    section("recent") {
        val recent = try { BlockLog.entries(this).sortedByDescending { it.at } } catch (e: Throwable) { emptyList() }
        if (recent.isNotEmpty()) {
            header(getString(R.string.ui_recent_blocks), getString(R.string.ui_see_all), cBlue) { showBlockLog() }
            val rc = card()
            for (e in recent.take(5)) rc.add(rowShell { showText(e.title, e.why) }.apply {
                val ic = appIconFor(e.pkg, 30)
                if (ic != null) addView(android.widget.ImageView(this@pageHistory).apply { setImageDrawable(ic) }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(12) })
                else addView(tintedIcon(R.drawable.ic_r_web, cRed))
                addView(grow(LinearLayout(this@pageHistory).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(e.title, 15f, cLabel))
                    addView(label(e.why.take(60) + (if (e.why.length > 60) "…" else ""), 13f, cSecondary))
                }))
                addView(label(SleepSchedule.formatClock(e.at, now), 13f, cSecondary).apply { setPadding(dp(8), 0, 0, 0) })
            })
        }
    }
    section("checked") {
        val (local, claude) = AppReviewer.counts(this)
        if (local + claude > 0) {
            header(getString(R.string.ui_who_checked), getString(R.string.ui_last_7_days_2))
            statCards(Triple(getString(R.string.ui_local_model), local.toString(), "free") to cLabel, Triple(getString(R.string.ui_claude), claude.toString(), getString(R.string.ui_costs_money)) to cLabel)
            val (saved, spent) = AppReviewer.money(this, s)
            if (local > 0 || spent > 0) footer(getString(R.string.ui_estimate_in_us_dollars_the_local) + AppReview.money(saved) + (if (spent > 0) getString(R.string.ui_and_claude_cost_about) + AppReview.money(spent) else "") + ".")
            AppReviewer.lastChecker(this)?.let { (who, at) -> footer(getString(R.string.ui_last_ai_check) + who + " at " + SleepSchedule.formatClock(at, now) + ".") }
        }
    }
    section("more") {
        header(getString(R.string.ui_more))
        val m = card()
        m.add(iconRow(R.drawable.ic_r_share, getString(R.string.ui_weekly_report), getString(R.string.ui_share_or_read_your_week)) {
            AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_your_week))
                .setMessage(weeklyReportLines().joinToString("\n") { it.first + ": " + it.second } + "\n\n" + ReportStore.lines(this).joinToString("\n\n"))
                .setPositiveButton(getString(R.string.ui_share)) { _, _ -> shareReport() }.setNeutralButton(getString(R.string.ui_summary)) { _, _ -> showWeeklySummary() }
                .setNegativeButton(getString(R.string.ui_close), null).display()
        })
        m.add(iconRow(R.drawable.ic_r_app, getString(R.string.ui_every_app), getString(R.string.ui_what_happens_to_each_app_and)) { showAllVerdicts() })
    }
}

internal fun MainActivity.screenMonth(s: Settings) {
    val month = try { BlockLog.summary(this, 30) } catch (e: Throwable) { null }
    val c = card()
    if (month != null && month.perDay.any { it.second > 0 }) {
        c.add(HeatView(month.perDay, cBlue, cFill))
        footer(getString(R.string.ui_one_square_per_day_darker_means))
    } else c.add(emptyRow(getString(R.string.ui_nothing_blocked_yet), getString(R.string.ui_add_rule)) { goTab("rules", 0) })
    try { bits_streak(card()) } catch (e: Throwable) { }
}

/** Every app with a launcher icon, searchable by name, package or the AI's category; picking one hands back its package name. */
internal fun MainActivity.searchApps(title: String, onPick: (String) -> Unit) {
    val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val tags = AppReviewer.mergedTags(this)
    val rows: List<Pair<String, String>> = packageManager.queryIntentActivities(launch, 0)
        .map { it.activityInfo.packageName }.distinct()
        .map { it to (appLabel(it) ?: it) }.sortedBy { it.second.lowercase() }
    var shown: List<Pair<String, String>> = rows
    val search = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        hint = getString(R.string.ui_search_by_name_package_or_category)
        isSingleLine = true
        setPadding(dp(22), dp(10), dp(22), dp(10))
    }
    val adapter = object : android.widget.ArrayAdapter<String>(this@searchApps, android.R.layout.simple_list_item_1, ArrayList<String>()) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = super.getView(position, convertView, parent) as TextView
            v.setTextColor(cLabel); v.textSize = 15f
            return v
        }
    }
    fun refresh() {
        val q = search.text.toString().trim().lowercase()
        shown = rows.filter { (pkg, name) -> q.isEmpty() || name.lowercase().contains(q) || pkg.lowercase().contains(q) || tags[pkg].orEmpty().any { it.lowercase().contains(q) } }
        adapter.clear()
        adapter.addAll(shown.map { (pkg, name) -> name + "\n" + pkg + (tags[pkg]?.takeIf { it.isNotEmpty() }?.let { "   · " + it.joinToString(", ") } ?: "") })
        adapter.notifyDataSetChanged()
    }
    search.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) { refresh() }
        override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
    })
    val list = android.widget.ListView(this)
    list.adapter = adapter
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(search)
        addView(list, LinearLayout.LayoutParams(match, dp(380)))
    }
    val dlg = AlertDialog.Builder(this, dialogTheme).setTitle(title).setView(box).setNegativeButton(getString(R.string.ui_close), null).create()
    list.setOnItemClickListener { _, _, pos, _ ->
        shown.getOrNull(pos)?.let { dlg.dismiss(); onPick(it.first) }
    }
    refresh()
    dlg.display()
}

/** What is known about one app, with a way to copy its package name or block it with one command. */
internal fun MainActivity.appDetails(pkg: String) {
    val s = Store.get(this)
    val tags = AppReviewer.mergedTags(this)[pkg].orEmpty()
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), dp(8)) }
    col.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        appIconFor(pkg, 48)?.let { ic -> addView(android.widget.ImageView(this@appDetails).apply { setImageDrawable(ic) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(14) }) }
        addView(LinearLayout(this@appDetails).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(appLabel(pkg) ?: pkg, 18f, cLabel, true))
            addView(label(pkg, 12f, cSecondary))
        })
    })
    val used = screenTimeToday()[pkg]
    col.addView(label("Screen time today: " + (if (used != null) fmtMs(used) else if (LockState.usageGranted(this)) "none" else "turn on usage access to see this"), 14f, cLabel).apply { setPadding(0, dp(14), 0, 0) })
    col.addView(label("Categories: " + (if (tags.isEmpty()) getString(R.string.ui_none_known_press_check_my_apps) else tags.joinToString(", ")), 14f, cSecondary).apply { setPadding(0, dp(6), 0, 0) })
    val mine = RuleText.parseAll(s.rules).filter { li -> (li.parsed as? RuleText.Parsed.RuleLine)?.rule?.targets?.any { it.pkg == pkg } == true }.map { it.line }
    col.addView(label(getString(R.string.ui_rules_that_name_it), Look.CAPTION, cSecondary).apply { setPadding(0, dp(16), 0, dp(2)) })
    col.addView(label(if (mine.isEmpty()) getString(R.string.ui_none) else mine.joinToString("\n"), 13f, if (mine.isEmpty()) cSecondary else cLabel).apply { if (mine.isNotEmpty()) typeface = Typeface.MONOSPACE })
    col.addView(label(getString(R.string.ui_right_now), Look.CAPTION, cSecondary).apply { setPadding(0, dp(16), 0, dp(2)) })
    col.addView(label(diagnose(pkg), 14f, cLabel))
    col.addView(label(getString(R.string.ui_in_a_rule_block_when_22, pkg), 12f, cSecondary).apply { setPadding(0, dp(14), 0, 0) })
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_app))
        .setView(android.widget.ScrollView(this).apply { addView(col) })
        .setPositiveButton(getString(R.string.ui_copy_package_name)) { _, _ ->
            try {
                (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("package", pkg))
                toast(getString(R.string.ui_copied, pkg))
            } catch (e: Exception) { toast(getString(R.string.ui_couldn_t_copy)) }
        }
        .setNeutralButton("Block it") { _, _ -> applyEdit(RuleText.Edit(listOf("block $pkg"), emptyList())) }
        .setNegativeButton(getString(R.string.ui_categories)) { _, _ -> editTags(pkg) }
        .display()
}

/** Why an app is or isn't being blocked right now, from the same rules the service uses. */
/** Every app with an icon, with whether it is open or blocked right now and the reason, so no block is a mystery. */
internal fun MainActivity.showAllVerdicts() {
    try {
        val now = Clock.now()
        val st = BlockSchedule.effective(Store.get(this), now)
        val usage = UsageStore.snapshot(this, now)
        val tags = AppReviewer.mergedTags(this, st)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .filter { it.first != packageName }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
        val blocked = ArrayList<Triple<String, String, String>>(); val open = ArrayList<Pair<String, String>>(); val never = ArrayList<Pair<String, String>>()
        for ((pkg, name) in apps) {
            val canReview = AppReviewer.isReviewable(this, pkg)
            val reviewable = st.isOn(Features.AI) && canReview
            val v = Policy.forPackage(pkg, st, now, false, reviewable = reviewable,
                firstInstall = if (reviewable) AppReviewer.firstInstall(this, pkg) else 0L,
                usage = usage, tags = tags, blockable = pkg in st.userBlocked && canReview)
            if (!canReview && v != Verdict.Allow) { never.add(pkg to name); continue }
            val why = when (v) {
                is Verdict.Allow -> null
                is Verdict.AiBlock -> if (v.pending) getString(R.string.ui_being_checked_by_app_review) else if (pkg in st.userBlocked) getString(R.string.ui_you_blocked_it) else getString(R.string.ui_app_review) + (AppReviewer.reason(this, pkg) ?: getString(R.string.ui_it_didn_t_fit_your_rules))
                is Verdict.RuleBlock -> "rule: " + v.why + (if (v.aiCheck) getString(R.string.ui_ai_category) else "")
                is Verdict.Downtime -> "downtime" + (v.until?.let { " until " + SleepSchedule.formatClock(it, now) } ?: "")
                is Verdict.Scheduled -> getString(R.string.ui_blocking_schedule) + (v.until?.let { " until " + SleepSchedule.formatClock(it, now) } ?: "")
                is Verdict.BlockApp -> getString(R.string.ui_the_whole_app_block_switch)
                is Verdict.LimitReached -> getString(R.string.ui_daily_limit_of_min_used, (v.minutes))
                is Verdict.Intent -> if (IntentSessions.active(this, pkg)) null else getString(R.string.ui_asks_what_you_are_here_for)
                else -> v.toString()
            }
            if (why == null) open.add(pkg to name) else blocked.add(Triple(pkg, name, why.replaceFirstChar { it.uppercase() }))
        }
        val p = page(getString(R.string.ui_every_app))
        if (!Watchdog.isServiceEnabled(this)) p.body.pageText(getString(R.string.ui_the_accessibility_service_is_off_so), cRed)
        val downtime = SleepSchedule.status(st.schedules, now).active
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun render(q: String) {
            list.removeAllViews()
            fun match(n: String, pkg: String) = q.isBlank() || n.contains(q.trim(), true) || pkg.contains(q.trim(), true)
            fun group(title: String, rows: List<Triple<String, String, String?>>, trailing: String, color: Int) {
                if (rows.isEmpty()) return
                list.pageHeading("$title · ${rows.size}")
                val c = list.pageCard()
                rows.forEach { (pkg, name, why) -> c.add(appRow(pkg, name, why, trailing, color) { appDetails(pkg) }) }
            }
            group(getString(R.string.ui_blocked_now), blocked.filter { match(it.second, it.first) }, getString(R.string.ui_blocked_2), cRed)
            group(getString(R.string.ui_open_now), open.filter { match(it.second, it.first) }.map { Triple(it.first, it.second, null) }, getString(R.string.ui_open), cGreen)
            group(getString(R.string.ui_system_apps_a_rule_can_t), never.filter { match(it.second, it.first) }.map { Triple(it.first, it.second, null) }, getString(R.string.ui_system), cSecondary)
        }
        p.body.pageText(if (downtime) getString(R.string.ui_downtime_is_on_tap_an_app) else getString(R.string.ui_tap_an_app_for_more), cSecondary, 13f)
        p.body.addView(searchBox(getString(R.string.ui_search_apps)) { render(it) })
        p.body.addView(list)
        render("")
    } catch (e: Throwable) { showText(getString(R.string.ui_every_app), getString(R.string.ui_couldn_t_list_the_apps) + e.message) }
}

internal fun MainActivity.diagnose(pkg: String): String {
    return try {
        val now = Clock.now()
        val st = BlockSchedule.effective(Store.get(this), now)
        val canReview = AppReviewer.isReviewable(this, pkg)
        val reviewable = st.isOn(Features.AI) && canReview
        val v = Policy.forPackage(pkg, st, now, false, reviewable = reviewable,
            firstInstall = if (reviewable) AppReviewer.firstInstall(this, pkg) else 0L,
            usage = UsageStore.snapshot(this, now),
            tags = AppReviewer.mergedTags(this, st),
            blockable = pkg in st.userBlocked && canReview)
        val lines = ArrayList<String>()
        lines.add(getString(R.string.ui_right_now_2) + when (v) {
            is Verdict.Allow -> getString(R.string.ui_not_blocked)
            is Verdict.AiBlock -> getString(R.string.ui_blocked_app_review_or_by_you)
            is Verdict.RuleBlock -> getString(R.string.ui_blocked_by_a_rule)
            is Verdict.Downtime -> getString(R.string.ui_blocked_by_downtime)
            is Verdict.Scheduled -> getString(R.string.ui_blocked_by_a_blocking_schedule)
            is Verdict.BlockApp -> getString(R.string.ui_blocked_whole_app)
            is Verdict.LimitReached -> getString(R.string.ui_blocked_time_limit_reached)
            is Verdict.Intent -> if (IntentSessions.active(this, pkg)) getString(R.string.ui_open_an_intent_session_is_running) else getString(R.string.ui_asks_what_you_are_here_for)
            else -> v.toString()
        })
        lines.add(getString(R.string.ui_can_focus_filter_suite_block_it) + (if (canReview) "yes" else getString(R.string.ui_no_system_essential_or_no_launcher)))
        lines.add(getString(R.string.ui_app_review_switch) + (if (st.isOn(Features.AI)) "on" else getString(R.string.ui_off_so_review_blocks_aren_t)))
        lines.add(getString(R.string.ui_on_your_blocked_list) + (if (pkg in st.userBlocked) "yes" else "no") + getString(R.string.ui_review_blocked) + (if (pkg in st.aiBlocked) "yes" else "no") + getString(R.string.ui_approved) + (if (pkg in st.aiOk || pkg in st.aiManual) "yes" else "no"))
        val last = CrashLog.noteOf(this, "svc-ok")
        lines.add(getString(R.string.ui_service_last_checked) + (last?.removeSuffix(" checking") ?: getString(R.string.ui_never_is_the_accessibility_service_on)))
        lines.joinToString("\n")
    } catch (e: Throwable) { getString(R.string.ui_couldn_t_work_out_why) + e.message }
}

/** Correct the AI's categories for one app. Changes go through the delay for AI settings, like any loosening. */
internal fun MainActivity.editTags(pkg: String) {
    val s = Store.get(this)
    val current = AppReviewer.mergedTags(this, s)[pkg].orEmpty()
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        hint = getString(R.string.ui_add_a_category_e_g_games)
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    val b = AlertDialog.Builder(this, dialogTheme)
        .setTitle((appLabel(pkg) ?: pkg) + getString(R.string.ui_categories_2))
        .setMessage(if (current.isEmpty()) getString(R.string.ui_no_categories_yet) else "Now: " + current.joinToString(", ") + getString(R.string.ui_changes_wait_for_the_ai_delay))
        .setView(et)
        .setPositiveButton(getString(R.string.ui_add)) { _, _ ->
            val c = et.text.toString().trim().lowercase()
            if (c.isEmpty()) return@setPositiveButton
            // Putting back a tag you had taken off just removes that correction.
            val undo = Tags.remove(pkg, c)
            go(if (undo in s.tags) Change.removeTag(undo) else Change.addTag(Tags.add(pkg, c)))
            render()
        }
        .setNegativeButton(getString(R.string.ui_close), null)
    if (current.isNotEmpty()) b.setNeutralButton(getString(R.string.ui_remove_one)) { _, _ ->
        AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_remove_which))
            .setItems(current.toTypedArray()) { _, i ->
                val c = current[i]
                val mine = Tags.add(pkg, c)
                go(if (mine in s.tags) Change.removeTag(mine) else Change.addTag(Tags.remove(pkg, c)))
                render()
            }.setNegativeButton(getString(R.string.ui_cancel), null).display()
    }
    b.display()
}

internal fun MainActivity.runSelfTest() {
    val lines = ArrayList<String>()
    fun line(ok: Boolean?, text: String) { lines.add((when (ok) { true -> "✓ "; false -> "✗ "; null -> "– " }) + text) }
    val now = Clock.now()
    val s = Store.get(this)
    val enabled = Watchdog.isServiceEnabled(this)
    val running = GuardService.instance != null
    line(enabled, getString(R.string.ui_accessibility_service_switched_on))
    line(running, getString(R.string.ui_accessibility_service_running) + if (enabled && !running) getString(R.string.ui_switched_on_but_not_running_restart) else "")
    val last = GuardService.lastEvalEpoch
    val age = if (last == 0L) null else (now - last) / 1000
    line(age != null && age < 120, "Service checking recently" + (if (age == null) " (no check yet since the app started)" else " (last check ${age}s ago)"))
    line(LockState.overlayGranted(this), getString(R.string.ui_display_over_other_apps))
    line(LockState.usageGranted(this), getString(R.string.ui_usage_access))
    line(DisplayDim.canWriteBrightness(this), getString(R.string.ui_modify_system_settings_brightness))
    val secure = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED
    line(secure, getString(R.string.ui_one_time_grant_for_extra_dim) + if (secure) "" else " (${DisplayDim.GRANT_COMMAND})")
    line(MediaEnforcer.hasAccess(this), getString(R.string.ui_notification_access_stops_music_and_video))
    val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
    line(pm.isIgnoringBatteryOptimizations(packageName), getString(R.string.ui_battery_set_to_unrestricted) + if (pm.isIgnoringBatteryOptimizations(packageName)) "" else getString(R.string.ui_android_may_put_the_service_to))
    line(if (!s.aiReady) null else true, if (!s.aiReady) getString(R.string.ui_ai_key_not_set_only_needed) else getString(R.string.ui_ai_key_set_use_test_the))
    // The rule engine: a throwaway rule must produce a block.
    val verdict = try {
        Policy.forPackage("com.example.selftest", s.copy(rules = listOf("block com.example.selftest")), now, false,
            reviewable = false, firstInstall = 0L, usage = emptyMap(), tags = emptyMap(), blockable = false)
    } catch (e: Throwable) { null }
    line(verdict is Verdict.RuleBlock, getString(R.string.ui_rule_engine_blocks_a_test_rule) + if (verdict is Verdict.RuleBlock) "" else getString(R.string.ui_got, verdict))
    val problems = listOf("eval", "rules", "screen", "dim", "media", "pip", "close", "event", "install").mapNotNull { k -> CrashLog.noteOf(this, "svc-$k")?.let { "$k: $it" } }
    line(problems.isEmpty(), if (problems.isEmpty()) getString(R.string.ui_no_problems_recorded_by_the_service) else getString(R.string.ui_problems_recorded_see_status) + problems.joinToString("; ").take(160))
    line(CrashLog.last(this) == null, if (CrashLog.last(this) == null) "No crash recorded" else "A crash was recorded: " + CrashLog.last(this)!!.lines().first())
    val overlayResult = GuardService.instance?.selfTestOverlay()
    line(if (overlayResult == null) null else overlayResult == "ok", if (overlayResult == null) "Block screen test skipped (service not running)" else if (overlayResult == "ok") "Block screen drew (it closes by itself)" else "Block screen $overlayResult")
    showText("Self-test", lines.joinToString("\n\n") + getString(R.string.ui_fine_needs_fixing_optional_or_skipped))
}

internal fun MainActivity.showWeeklySummary() {
    val sm14 = BlockLog.summary(this, 14)
    val sm = sm14.copy(perDay = sm14.perDay.takeLast(7))
    val total = sm.perDay.sumOf { it.second }
    val fmt = java.time.format.DateTimeFormatter.ofPattern(getString(R.string.ui_eee_d))
    val max = (sm.perDay.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
    val ans = BlockLog.answers(this)
    val s = Store.get(this)
    val p = page(getString(R.string.ui_weekly_report))
    val tiles = LinearLayout(this).apply { setPadding(dp(12), dp(4), dp(12), dp(4)) }
    fun tile(value: String, what: String) = tiles.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        background = fill(cCard, 16)
        setPadding(dp(8), dp(14), dp(8), dp(14))
        addView(label(value, 26f, cLabel, true).apply { gravity = Gravity.CENTER })
        addView(label(what, 12f, cSecondary).apply { gravity = Gravity.CENTER })
    }, LinearLayout.LayoutParams(0, match, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
    tile("$total", getString(R.string.ui_blocks_in_7_days))
    tile("${Insights.streak(sm14.perDay)}", getString(R.string.ui_block_free_days_in_a_row))
    tile("${BlockLog.walkAways(this)}", "times you walked away")
    p.body.addView(tiles)
    val trend = Insights.trend(sm14.perDay)?.let { (now7, before7) -> getString(R.string.ui_this_week_blocks_the_week_before, now7, before7) }.orEmpty()
    p.body.addView(label(trend + getString(R.string.ui_best_run_in_14_days, (Insights.bestStreak(sm14.perDay))), 13f, cSecondary).apply { setPadding(dp(22), dp(6), dp(22), 0) })

    fun barRow(name: String, frac: Float, value: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(9), dp(16), dp(9))
        addView(label(name, 13f, cSecondary), LinearLayout.LayoutParams(dp(64), wrap))
        addView(BarView(frac, cBlue, cFill), LinearLayout.LayoutParams(0, dp(8), 1f))
        addView(label(value, 13f, cLabel, true).apply { gravity = Gravity.END; minWidth = dp(40) })
    }
    p.body.pageHeading(getString(R.string.ui_blocks_each_day))
    val days = p.body.pageCard()
    for ((d, n) in sm.perDay) days.addView(barRow(java.time.LocalDate.parse(d).format(fmt), n.toFloat() / max, "$n"))

    if (sm.apps.isNotEmpty()) {
        p.body.pageHeading(getString(R.string.ui_most_blocked_apps))
        val c = p.body.pageCard()
        for ((k, n) in sm.apps) c.add(appRow(k.takeIf { it != "?" }, if (k == "?") "Unknown" else (appLabel(k) ?: k), null, "$n"))
    }
    fun counted(title: String, rows: List<Pair<String, String>>) {
        if (rows.isEmpty()) return
        p.body.pageHeading(title)
        val c = p.body.pageCard()
        rows.forEach { (what, n) -> c.add(rowShell().apply { addView(grow(label(what, 14f))); addView(label(n, 14f, cSecondary, true).apply { setPadding(dp(10), 0, 0, 0) }) }) }
    }
    counted(getString(R.string.ui_why_you_opened_blocked_apps), ans.map { (k, n) -> k.toString() to n.toString() })
    counted(getString(R.string.ui_most_common_reasons), sm.reasons.map { (k, n) -> k.toString() to n.toString() })
    val used = UsageStore.snapshot(this, Clock.now()).filter { it.key.startsWith("w:") && it.value >= 60_000L }.entries.sortedByDescending { it.value }.take(5)
    counted(getString(R.string.ui_time_in_limited_apps_and_sections), used.map { (k, ms) -> limitName(k.removePrefix("w:")) to fmtMs(ms) })
    val warn = RuleHealthStore.warnings(this, s)
    if (warn.isNotEmpty()) {
        p.body.pageHeading(getString(R.string.ui_worth_checking))
        warn.forEach { p.body.pageText(it.toString(), cOrange, 14f) }
    }
    val sug = Insights.suggestions(sm.perDay, sm.hours, ans, sm.apps.map { (k, n) -> (if (k == "?") "An unknown app" else (appLabel(k) ?: k)) to n }, s)
    if (sug.isNotEmpty()) {
        p.body.pageHeading(getString(R.string.ui_suggestions))
        for (x in sug) {
            val c = p.body.pageCard()
            c.add(label(x.text, 14f).apply { setPadding(dp(16), dp(14), dp(16), dp(14)) })
            if (x.rule != null || x.change != null) c.add(actionRow(x.label ?: "Add") {
                p.close()
                if (x.rule != null) { go(Change.addRule(x.rule)); if (x.rule.startsWith("downtime ")) go(Change.addRule("block everything when downtime")) } else x.change?.let { go(it) }
            })
        }
    }
}

/** The last blocks and the reason the block screen gave. */
internal fun MainActivity.showBlockLog() {
    val fmt = java.text.SimpleDateFormat(getString(R.string.ui_eee_d_mmm_hh_mm), java.util.Locale.getDefault())
    val list = BlockLog.entries(this)
    lateinit var p: Page
    p = page("Recent blocks", right = if (list.isEmpty()) null else "Clear", onRight = { confirm("Clear this list?", null, "Clear") { BlockLog.clear(this); p.close() } })
    if (list.isEmpty()) p.body.pageText(getString(R.string.ui_nothing_has_been_blocked_yet_when), cSecondary)
    for (e in list) {
        val c = p.body.pageCard()
        c.add(appRow(e.pkg, e.pkg?.let { appLabel(it) ?: it } ?: getString(R.string.ui_unknown), fmt.format(java.util.Date(e.at))))
        c.add(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(12))
            addView(label(e.title, 14f, cLabel, true))
            addView(label(e.why, 13f, cSecondary).apply { setPadding(0, dp(3), 0, 0) })
        })
    }
}

/** What the review decided for each app, so a wrong call is easy to spot. */
internal fun MainActivity.showReviewLog() {
    val d = AppReviewer.decisions(this)
    val p = page(getString(R.string.ui_review_decisions))
    if (d.isEmpty()) { p.body.pageText(getString(R.string.ui_no_decisions_yet_press_review_installed), cSecondary); return }
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun render(q: String) {
        list.removeAllViews()
        val shown = d.filter { (pkg, _, _) -> q.isBlank() || (appLabel(pkg) ?: pkg).contains(q.trim(), true) }
        for (allowed in listOf(false, true)) {
            val part = shown.filter { it.second == allowed }
            if (part.isEmpty()) continue
            list.pageHeading((if (allowed) getString(R.string.ui_approved_2) else getString(R.string.ui_blocked_2)) + " · " + part.size)
            val c = list.pageCard()
            part.forEach { (pkg, ok, why) -> c.add(appRow(pkg, appLabel(pkg) ?: pkg, why, if (ok) "✓" else "✕", if (ok) cGreen else cRed) { appDetails(pkg) }) }
        }
    }
    p.body.addView(searchBox(getString(R.string.ui_search_apps)) { render(it) })
    p.body.addView(list)
    render("")
}
