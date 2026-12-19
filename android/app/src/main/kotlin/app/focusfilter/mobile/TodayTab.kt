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

// The Today tab: status, what is waiting, quick actions, focus sessions and the tour.
// These are extension functions on MainActivity, split out of it with no change in behaviour.

/** A full-screen view of the running focus session: big countdown, what it blocks, and how to end it. */
internal fun MainActivity.showSessionScreen(name: String) {
    val s0 = Store.get(this)
    if (s0.sessions[name] == null) { toast("That session isn't running"); return }
    val total = RuleEffects.rulesOf(s0.rules).firstOrNull { it.action == "session" && it.name == name }?.let { it.minutes * 60_000L } ?: 0L
    val dlg = android.app.Dialog(this, if (dark) android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen else android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen)
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(cBg); setPadding(dp(24), dp(48), dp(24), dp(32))
    }
    col.addView(label("Focus: $name", 22f, cLabel, true).apply { gravity = Gravity.CENTER })
    val ring = CountdownView(accentOf("status"), cFill, cLabel, cSecondary)
    col.addView(ring, LinearLayout.LayoutParams(dp(260), dp(260)).apply { topMargin = dp(24); gravity = Gravity.CENTER_HORIZONTAL })
    val status = label("", 14f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0) }
    col.addView(status)
    val mine = s0.rules.filter { l -> val x = l.lowercase(); !x.startsWith("#") && (x.contains("focus") || x.contains(name.lowercase())) }.take(6)
    if (mine.isNotEmpty()) {
        col.addView(label(getString(R.string.ui_what_it_blocks), Look.CAPTION, cSecondary).apply { setPadding(0, dp(22), 0, dp(4)) })
        col.addView(label(mine.joinToString("\n"), 12f, cLabel).apply { typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER })
    }
    val strict = s0.sessions[name]?.strict == true
    if (strict) col.addView(label(getString(R.string.ui_this_session_is_strict_it_can), 13f, cOrange).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0) })
    else col.addView(pill("End early", false) { confirm("End \"$name\" early?", "Ending early loosens things, so it waits for the delay.", "End early") { go(Change.sessionStop(name)) } })
    col.addView(pill(getString(R.string.ui_close)) { dlg.dismiss() })
    dlg.setContentView(android.widget.ScrollView(this).apply { setBackgroundColor(cBg); addView(col) })
    val tick = object : Runnable {
        override fun run() {
            if (!dlg.isShowing) return
            val run0 = Store.get(this@showSessionScreen).sessions[name]
            val now = Clock.now()
            if (run0 == null || run0.endAt <= now) { ring.frac = 1f; ring.big = "Done"; ring.small = ""; status.text = "The session has finished."; ring.invalidate(); return }
            val left = run0.endAt - now
            val sec = left / 1000
            ring.big = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60) else "%02d:%02d".format(sec / 60, sec % 60)
            ring.small = "until " + SleepSchedule.formatClock(run0.endAt, now)
            ring.frac = if (total > 0L) 1f - (left.toFloat() / total).coerceIn(0f, 1f) else 0f
            status.text = if (run0.breakUntil > now) getString(R.string.ui_on_a_break_until) + SleepSchedule.formatClock(run0.breakUntil, now) else getString(R.string.ui_stay_with_it)
            ring.invalidate()
            handler.postDelayed(this, 1000)
        }
    }
    dlg.show()
    tick.run()
}

internal fun MainActivity.weeklyReportLines(): List<Pair<String, String>> {
    val sm = BlockLog.summary(this, 14)
    val thisWeek = sm.perDay.takeLast(7)
    val lastWeek = sm.perDay.dropLast(7).takeLast(7)
    val a = thisWeek.sumOf { it.second }; val b = lastWeek.sumOf { it.second }
    val best = thisWeek.minByOrNull { it.second }
    val dayName = { d: String -> try { java.time.LocalDate.parse(d).dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) } catch (e: Throwable) { d } }
    val topApp = BlockLog.summary(this, 7).apps.firstOrNull()
    val out = ArrayList<Pair<String, String>>()
    out.add("Blocks this week" to getString(R.string.ui_last_week, a, b))
    if (best != null) out.add("Best day" to (dayName(best.first) + " · " + best.second + " blocks"))
    if (topApp != null) out.add("Most blocked" to ((appLabel(topApp.first) ?: topApp.first) + " · " + topApp.second))
    out.add("Block-free days in a row" to Insights.streak(sm.perDay).toString())
    return out
}

internal fun MainActivity.shareReport() {
    val text = getString(R.string.ui_my_week_on_focus_filter_suite) + weeklyReportLines().joinToString("\n") { it.first + ": " + it.second }
    try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share this week")) } catch (e: Throwable) { toast("Couldn't open the share sheet") }
}

internal fun MainActivity.quickDefs(): List<Triple<String, String, () -> Unit>> = listOf<Triple<String, String, () -> Unit>>(
    Triple("why", "Why blocked?", { showBlockLog() }),
    Triple("session", "Focus session", {
        val s = Store.get(this)
        val running = s.sessions.entries.firstOrNull { it.value.endAt > Clock.now() }
        val declared = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "session" && it.name != null }
        if (running != null) showSessionScreen(running.key)
        else if (declared != null) startSessionDialog(declared.name!!, declared.minutes, declared.strict)
        else toast("Add a session in Rules first")
    }),
    Triple("search", "Search", { showSearch() }),
    Triple("screen", "Screen time", {
        val launch = launcherApps().map { it.first }.toSet()
        val rows = screenTimeToday().entries.filter { it.key in launch }.sortedByDescending { it.value }.take(12)
        showText("Screen time today", if (rows.isEmpty()) "Nothing yet, or Usage access is off." else rows.joinToString("\n") { (appLabel(it.key) ?: it.key) + ": " + fmtMs(it.value) })
    }),
    Triple("report", "Weekly report", { showText("Your week", weeklyReportLines().joinToString("\n") { it.first + ": " + it.second }) }),
    Triple("tour", "Tour", { showTour() })
)

internal fun MainActivity.customizeQuick() {
    val defs = quickDefs()
    val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
    val chosen = (ui.getString("quick", "why,session,search") ?: "").split(",").filter { it.isNotEmpty() }
    val on = BooleanArray(defs.size) { defs[it].first in chosen }
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_quick_actions_up_to_4))
        .setMultiChoiceItems(defs.map { it.second }.toTypedArray(), on) { dlg, i, checked ->
            if (checked && on.count { it } >= 4 && !on[i]) { (dlg as AlertDialog).listView.setItemChecked(i, false); toast(getString(R.string.ui_four_at_most)); return@setMultiChoiceItems }
            on[i] = checked
        }
        .setPositiveButton("Save") { _, _ -> ui.edit().putString("quick", defs.indices.filter { on[it] }.joinToString(",") { defs[it].first }).apply(); render() }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.askNote(current: String) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        hint = getString(R.string.ui_e_g_revision_first_then_scroll)
        setText(current)
        filters = arrayOf(android.text.InputFilter.LengthFilter(140))
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_note_on_the_block_screen))
        .setMessage(getString(R.string.ui_one_line_in_your_own_words))
        .setView(et)
        .setPositiveButton("Save") { _, _ -> getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("note", et.text.toString().trim()).apply(); render() }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.showTour(i: Int = 0) {
    val s = Store.get(this)
    val firstRule = s.rules.firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }
    val ruleBit = if (firstRule == null) "\n\nYou have no rules yet: try ＋ New rule, or add a template under Tools."
        else "\n\nYour first one is  $firstRule" + ((try { Plain.describe(firstRule) { appLabel(it) ?: it } } catch (e: Throwable) { null })?.let { "\nin plain words: $it" } ?: "") + "\nYou have ${s.rules.count { it.isNotBlank() && !it.trim().startsWith("#") }} in all."
    val now0 = Clock.now()
    val downBit = if (s.schedules.isEmpty()) getString(R.string.ui_you_have_no_downtime_yet_pick)
        else getString(R.string.ui_your_downtime) + SleepSchedule.describe(s.schedules.first(), now0) + (if (s.schedules.size > 1) getString(R.string.ui_and_more_2, (s.schedules.size - 1)) else "") + "."
    val sessNames = RuleEffects.rulesOf(s.rules).filter { it.action == "session" && it.name != null }.map { it.name!! }
    val sessBit = if (sessNames.isEmpty()) getString(R.string.ui_no_focus_sessions_yet_make_one) else getString(R.string.ui_your_sessions) + sessNames.joinToString(", ") + getString(R.string.ui_start_one_from_quick_actions_or)
    val steps = listOf(
        "Five pages" to getString(R.string.ui_the_bar_at_the_bottom_switches),
        "Rules" to getString(R.string.ui_rules_has_three_parts_written_downtime, ruleBit),
        "Downtime and sessions" to "$downBit\n\n$sessBit",
        "Find things" to getString(R.string.ui_search_finds_any_setting_rule_or),
        "When something is blocked" to getString(R.string.ui_the_block_screen_says_which_rule)
    )
    val (title, body) = steps[i]
    val b = AlertDialog.Builder(this, dialogTheme).setTitle("${i + 1}/${steps.size}  $title").setMessage(body)
    if (i < steps.size - 1) b.setPositiveButton(getString(R.string.ui_next)) { _, _ -> showTour(i + 1) } else b.setPositiveButton(getString(R.string.ui_done), null)
    if (i > 0) b.setNegativeButton(getString(R.string.ui_back)) { _, _ -> showTour(i - 1) } else b.setNegativeButton(getString(R.string.ui_skip), null)
    b.display()
}

internal fun MainActivity.maybeTour() {
    val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
    if (firstRunShown || ui.getInt("tour", 0) >= 1) return
    ui.edit().putInt("tour", 1).apply()
    showTour()
}

internal fun MainActivity.nextText(s: Settings, now: Long): String = NextUp.text(s, now)

internal fun MainActivity.setupFacts(s: Settings): GuidedSetup.Facts {
    val skipped = (uiPrefs().getString("setupSkipped", "") ?: "").split(",").filter { it.isNotEmpty() }.toSet()
    val checks = try { Reliability.checks(reliabilityFacts(s)).all { it.ok } } catch (e: Throwable) { false }
    return GuidedSetup.Facts(GistSync.named(this), checks, GistSync.configured(this), s.rules.any { it.isNotBlank() && !it.trim().startsWith("#") }, s.friendKey.isNotEmpty(), skipped)
}

/** Guided setup (SUITE-SPEC §10): the five steps, each opening where it is done. Gone once all are done or skipped. */
internal fun MainActivity.guidedSetupCard(s: Settings) {
    val f = setupFacts(s)
    if (GuidedSetup.next(f) == null) return
    val (n, total) = GuidedSetup.progress(f)
    header(getString(R.string.setup_title), getString(R.string.setup_progress, n, total))
    val c = card()
    GuidedSetup.Step.values().forEachIndexed { i, step ->
        val done = GuidedSetup.done(step, f)
        val title = "${i + 1}. " + step.title + if (step.optional) " " + getString(R.string.setup_optional) else ""
        val row = valueRow(title, if (done) getString(R.string.setup_done) else getString(R.string.setup_do), if (done) cGreen else cBlue) {
            when (step) {
                GuidedSetup.Step.NAME -> renameDevice()
                GuidedSetup.Step.CHECKS -> open("health")
                GuidedSetup.Step.SYNC -> open("sync")
                GuidedSetup.Step.RULE -> goTab("rules", 0)
                GuidedSetup.Step.PARTNER -> open("friend")
            }
        }
        row.contentDescription = title + ", " + (if (done) getString(R.string.setup_done) else getString(R.string.setup_not_done))
        c.add(row)
        if (step.optional && !done) c.add(actionRow(getString(R.string.setup_skip, step.title), cSecondary) {
            val cur = (uiPrefs().getString("setupSkipped", "") ?: "").split(",").filter { it.isNotEmpty() }.toSet()
            uiPrefs().edit().putString("setupSkipped", (cur + step.name).joinToString(",")).apply(); render()
        })
    }
}

/** Name this device (setup step 1; also Settings > Sync). */
internal fun MainActivity.renameDevice() {
    val et = android.widget.EditText(this).apply {
        setText(GistSync.deviceName(this@renameDevice)); setSingleLine(true); setPadding(dp(24), dp(14), dp(24), dp(14))
        contentDescription = getString(R.string.setup_name_hint)
    }
    AlertDialog.Builder(this, dialogTheme).setTitle(R.string.setup_name_title).setMessage(R.string.setup_name_body).setView(et)
        .setPositiveButton(R.string.setup_save) { _, _ -> if (et.text.isNotBlank()) { GistSync.setDeviceName(this, et.text.toString()); render() } }
        .setNegativeButton(getString(R.string.ui_cancel), null).display()
}

/**
 * All devices (SUITE-SPEC §6): one row per device file in the gist, this phone first, coloured by its state, with
 * "last seen" (grey and "not seen for X" after 15 minutes), and Lock everywhere.
 */
internal fun MainActivity.devicesCard() {
    val now = Clock.now()
    header(getString(R.string.ui_all_devices))
    val c = card()
    if (!GistSync.configured(this)) {
        c.add(iconRow(R.drawable.ic_r_share, getString(R.string.ui_see_your_other_devices), getString(R.string.ui_set_up_sync_with_the_extension), null, cSecondary) { open("sync") })
        return
    }
    val me = GistSync.deviceState(this)
    val list = listOf(me) + GistSync.devices(this).filter { it.id != me.id }
    for (d in list) {
        val stale = d.id != me.id && d.stale(now)
        val (word, color) = when (d.state(now)) {
            "locked" -> (if (d.lockUntil != null) "Locked until " + SleepSchedule.formatClock(d.lockUntil, now) else "Locked") to cRed
            "downtime" -> "Downtime" to cOrange
            else -> "Fine" to cGreen
        }
        val icon = when (d.kind) { "android" -> R.drawable.ic_d_android; "mac" -> R.drawable.ic_d_mac; "chrome" -> R.drawable.ic_d_chrome; "edge" -> R.drawable.ic_d_edge; "firefox" -> R.drawable.ic_d_firefox; else -> R.drawable.ic_r_web }
        val seen = if (d.id == me.id) "This phone" else SuiteSync.lastSeen(d, now)
        // Each device's protection health, from its device file (SUITE-SPEC §10).
        val health = when (d.protection) { "off" -> getString(R.string.health_off); "warn" -> getString(R.string.health_warn); else -> getString(R.string.health_ok) }
        val sub = "$seen · $health"
        c.add(iconRow(icon, d.name, sub, word, if (stale) cSecondary else color, if (stale) cSecondary else color).apply {
            contentDescription = d.name + ", " + seen + ", " + health + ", " + word
        })
    }
    c.add(actionRow(getString(R.string.ui_lock_everywhere), cRed) { askLockEverywhere() })
}

/**
 * The Today hero (SUITE-SPEC §8): the status word in its colour (Free, Locked, Waiting), time left, and one primary
 * button: Start focus when free, Lock everywhere otherwise.
 */
internal fun MainActivity.heroCard(s: Settings) {
    val now = Clock.now()
    val g = Glance.of(s, now)
    val color = Glance.color(g.state, pal)
    val c = card()
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(8))
        addView(label(g.state.word, Look.TITLE, color, true))
        addView(label(g.reason, Look.BODY, cSecondary))
        if (g.until != null) addView(label((if (g.state == Glance.State.WAITING) "Next applies in " else "") + Durations.format(g.until - now) +
            (if (g.state == Glance.State.LOCKED) " left" else ""), Look.HEADLINE, cLabel, true).apply { fontFeatureSettings = "tnum"; setPadding(0, dp(8), 0, 0) })
    })
    c.addView(pill(if (g.state == Glance.State.FREE) "Start focus" else "Lock everywhere") {
        if (g.state == Glance.State.FREE) startFocus(Store.get(this)) else askLockEverywhere()
    })
}

/** Start focus: the first session you have written, or, with none, the editor for a new one (no presets). */
internal fun MainActivity.startFocus(s: Settings) {
    val first = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "session" && it.name.isNotEmpty() }
    if (first == null) { newSession(s); return }
    startSessionDialog(first.name, first.minutes, first.strict)
}

internal fun MainActivity.askLockEverywhere() {
    val names = listOf(getString(R.string.ui_30_minutes), getString(R.string.ui_1_hour), getString(R.string.ui_2_hours), getString(R.string.ui_4_hours), getString(R.string.ui_8_hours))
    val mins = listOf(30, 60, 120, 240, 480)
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_lock_every_device_for)).setItems(names.toTypedArray()) { _, i ->
        val until = Clock.now() + mins[i] * 60_000L
        confirm(getString(R.string.ui_lock_everywhere_until) + SleepSchedule.formatClock(until, Clock.now()) + "?",
            getString(R.string.ui_every_device_that_syncs_with_your), getString(R.string.ui_lock)) {
            GistSync.lockEverywhere(this, until, getString(R.string.ui_lock_everywhere)) { m -> toast(m); render() }
        }
    }.setNegativeButton(getString(R.string.ui_cancel), null).display()
}

internal fun MainActivity.pageToday(s: Settings) {
    val now = Clock.now()
    val svc = Watchdog.isServiceEnabled(this)
    val st = SleepSchedule.status(s.schedules, now)

    // What's new, once per version
    val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Throwable) { "" }
    if (ver.isNotEmpty() && uiPrefs().getString("seenVersion", null) != ver) {
        header(getString(R.string.ui_what_s_new_in, ver))
        val wn = card()
        wn.add(rowShell().apply { addView(label(WHATS_NEW, 14f, cSecondary)) })
        wn.add(actionRow(getString(R.string.ui_take_a_quick_tour)) { showTour() })
        wn.add(actionRow("Got it") { uiPrefs().edit().putString("seenVersion", ver).apply(); render() })
    }

    section("hero") { heroCard(s) }
    section("devices") { devicesCard() }

    val issues = ArrayList<Triple<String, Int, (() -> Unit)?>>()
    if (!svc) issues.add(Triple<String, Int, (() -> Unit)?>("Accessibility service is off, so nothing is being blocked", cRed, { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) }))
    else if (GuardHealth.deadButListed(this)) issues.add(Triple<String, Int, (() -> Unit)?>(getString(R.string.ui_android_stopped_the_accessibility_service_so), cRed, { LockState.openSettings(this, app.focusfilter.core.Need.ACCESSIBILITY) }))
    if (!s.protection) issues.add(Triple(getString(R.string.ui_protection_is_off), cOrange, null))
    if (Watchdog.debuggingOn(this)) issues.add(Triple<String, Int, (() -> Unit)?>("USB debugging is on, so a computer can remove this app", cOrange, { try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Developer options in Settings") } }))
    if (Clock.lastMovedAt > 0L) {
        val h = Math.abs(Clock.lastMoved) / 60_000L
        issues.add(Triple("The phone's clock was changed by hand (${if (h >= 120) "${h / 60} hours" else "$h minutes"} ${if (Clock.lastMoved > 0) "ahead" else "behind"}). It is being ignored.", cOrange, null))
    }
    PlaceProbe.missing(this, s)?.let { why -> issues.add(Triple<String, Int, (() -> Unit)?>(why, cOrange, { PlaceProbe.fix(this, s) })) }
    if (s.aiReady && s.aiProvider != AppReview.ANTHROPIC) {
        AppReviewer.probeLocal(s) { if (!isFinishing) { lastSig = null; render() } }
        if (AppReviewer.localUp == false) {
            val why = if (s.aiKey.isNotEmpty()) getString(R.string.ui_the_local_model_isn_t_running) else getString(R.string.ui_the_local_model_isn_t_running_2)
            issues.add(Triple<String, Int, (() -> Unit)?>(why, cOrange, { showText(getString(R.string.ui_start_the_local_model), getString(R.string.ui_open_termux_and_run_ollama_serve)) }))
        }
    }
    for (w in RuleHealthStore.warnings(this, s)) issues.add(Triple<String, Int, (() -> Unit)?>(w, cOrange, { showText(getString(R.string.ui_rule_check), w) }))
    val problems = listOf("eval", "rules", "screen", "dim", "media", "pip", "close").mapNotNull { k -> CrashLog.noteOf(this, "svc-$k")?.let { "$k: $it" } }
    if (problems.isNotEmpty()) issues.add(Triple<String, Int, (() -> Unit)?>(getString(R.string.ui_the_service_hit_a_problem_tap, (problems.size)), cOrange, { showText(getString(R.string.ui_problems_the_service_hit), problems.joinToString("\n\n") + getString(R.string.ui_blocking_keeps_working_when_one_part)) }))
    section("status") {
        val commands = s.rules.count { it.isNotBlank() && !it.trim().startsWith("#") }
        val dash = statusCard(
            if (issues.isEmpty()) "Protected" else if (issues.size == 1) "1 thing needs attention" else "${issues.size} things need attention",
            if (issues.isEmpty()) "All checks pass · $commands rule" + (if (commands == 1) "" else "s") + " on" else if (issues.any { it.third != null }) "Tap a line with › to fix it" else "Details below",
            if (issues.isEmpty()) cGreen else if (issues.any { it.second == cRed }) cRed else cOrange)
        for ((text, color, fix) in issues) dash.add(rowShell(fix).apply {
            addView(grow(label(text, 14f, color)))
            if (fix != null) addView(label("  ›", 20f, cDisabled))
        })
        if (Freeze.active(s, now) || Freeze.pausedNow(s, now)) dash.add(rowShell().apply {
            addView(grow(label((if (Freeze.active(s, now)) getString(R.string.ui_loosening_is_locked) else getString(R.string.ui_waiting_timers_are_paused)) + " until " + Freeze.endLabel(s), 14f, cOrange)))
        })
        // A stretch when blocking was off, already over. Shown once until dismissed; Health checks keeps the week's list.
        val past = AliveLog.recent(this, 24 * 3600_000L).filter { it.end > uiPrefs().getLong("gapSeen", 0L) }
        if (svc && past.isNotEmpty()) {
            header(getString(R.string.ui_earlier_today_or_yesterday))
            val pg = card()
            pg.add(rowShell { showText("Not running", past.joinToString("\n\n") { AliveLog.describe(it) }) }.apply {
                addView(grow(LinearLayout(this@pageToday).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(if (past.size == 1) "Blocking was off for a while" else "Blocking was off ${past.size} times", 15f, cLabel, true))
                    addView(label(AliveLog.describe(past.last()).substringBefore(" (") + " · it is running again", 13f, cSecondary))
                }))
                addView(label("  ›", 20f, cDisabled))
            })
            pg.add(actionRow("Dismiss") { uiPrefs().edit().putLong("gapSeen", past.maxOf { it.end }).apply(); render() })
        }
        for ((nm, run) in s.sessions.filter { it.value.endAt > now }) dash.add(rowShell { showSessionScreen(nm) }.apply {
            addView(grow(label(getString(R.string.ui_focus_session_until, nm) + SleepSchedule.formatClock(run.endAt, now) + (if (run.strict) " (strict)" else "") + (if (run.breakUntil > now) getString(R.string.ui_on_break_until) + SleepSchedule.formatClock(run.breakUntil, now) else ""), 14f, cBlue)))
        })
        val nothingSet = s.rules.isEmpty() && s.schedules.isEmpty() && s.limits.isEmpty() && s.blockSchedules.isEmpty() &&
            s.userBlocked.isEmpty() && !s.isOn(Features.AI) && Features.blocks.none { s.isOn(it) }
        if (svc && nothingSet) footer(getString(R.string.ui_nothing_is_set_up_yet_so), cOrange)
    }

    for (block in orderOf("today")) section(block) { when (block) {
        "stats" -> {
            val next: Triple<String, String, String> = if (st.active)
                Triple("Downtime", "On now", if (st.indefinite || st.until == null) "no end set" else "until " + SleepSchedule.formatClock(st.until!!, now))
            else {
                val ms = SleepSchedule.msUntilNextChange(s.schedules, now)
                if (ms == null) Triple("Next downtime", "None", "not scheduled")
                else Triple(getString(R.string.ui_next_downtime_2), SleepSchedule.formatClock(now + ms, now), "in " + fmtMs(ms))
            }
            val two = try { BlockLog.summary(this, 2).perDay } catch (e: Throwable) { emptyList() }
            val today = two.lastOrNull()?.second ?: 0
            val before = if (two.size > 1) two[two.size - 2].second else 0
            statCards(next to cLabel, Triple(getString(R.string.ui_blocks_today), today.toString(), "yesterday $before") to cLabel)
        }
        "setup" -> guidedSetupCard(s)
        "waiting" -> if (s.pending.isNotEmpty()) {
            header("Waiting to apply", "${s.pending.size} change" + (if (s.pending.size == 1) "" else "s"))
            val c = card()
            val paused = Freeze.pausedNow(s, now)
            for (p in s.pending) {
                val left = ((Engine.dueAt(s, p) - now) / 1000).coerceAtLeast(0)
                if (p.partner) {
                    val what = Engine.describe(p.change, now)
                    c.add(itemRow(what, Glance.WAITING_FOR_PARTNER + " · " + Glance.appliesIn(maxOf(now, Engine.dueAt(s, p)), now).replaceFirstChar { it.lowercase() } + " " + getString(R.string.partner_after_approval), getString(R.string.partner_approve), cBlue, cOrange) {
                        AlertDialog.Builder(this, dialogTheme).setTitle(what)
                            .setItems(arrayOf(getString(R.string.partner_type_code), getString(R.string.partner_cancel_change))) { _, i ->
                                if (i == 0) askPartnerApproval(what, p.id, null) else { Store.cancel(this, p.id); render() }
                            }.display()
                    })
                    continue
                }
                c.add(itemRow(Engine.describe(p.change, now), (if (paused) getString(R.string.ui_paused_until) + Freeze.endLabel(s) + getString(R.string.ui_then_applies_in) else getString(R.string.ui_applies_in)) + Engine.formatSeconds(left), getString(R.string.ui_cancel), cBlue, cOrange) {
                    Store.cancel(this, p.id); render()
                })
            }
        }
        "partner" -> {
            // Other devices' changes waiting for the partner: their code typed here approves them (SUITE-SPEC §10).
            val others = try { GistSync.otherRequests(this) } catch (e: Throwable) { emptyList() }
            if (others.isNotEmpty()) {
                header(getString(R.string.partner_other_header))
                val c = card()
                val names = GistSync.devices(this).associate { it.id to it.name }
                for (r in others) c.add(itemRow(r.change, (names[r.from] ?: r.from) + " · " + Durations.clock(r.at), getString(R.string.partner_approve), cBlue) {
                    askPartnerApproval(r.change, null, r.id)
                })
            }
        }
        "screen" -> {
            val granted = LockState.usageGranted(this)
            val launch = if (granted) launcherApps().map { it.first }.toSet() else emptySet()
            val all = if (granted) screenTimeToday().entries.filter { it.key in launch }.sortedByDescending { it.value } else emptyList()
            header(getString(R.string.ui_screen_time_today), if (all.isEmpty()) null else fmtMs(all.sumOf { it.value }))
            val stc = card()
            if (!granted) stc.add(valueRow("Turn on usage access", "to see screen time", cBlue) { try { startActivity(Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (e: Throwable) { } })
            else if (all.isEmpty()) stc.add(emptyRow(getString(R.string.ui_no_screen_time_yet_today)))
            else for ((pkg, ms) in all.take(4)) stc.add(usageRow(pkg, ms, all.first().value))
        }
        "quick" -> quickTiles()
    } }

    if (java.time.LocalDate.now().dayOfWeek == java.time.DayOfWeek.SUNDAY) section("weekly") {
        header(getString(R.string.ui_weekly_report))
        val wr = card()
        for ((k, v) in weeklyReportLines()) wr.add(valueRow(k, v, cSecondary))
        wr.add(actionRow(getString(R.string.ui_share_this_week)) { shareReport() })
    }
}

internal fun MainActivity.quickTiles() {
    val chosen = (uiPrefs().getString("quick", "why,session,search") ?: "").split(",").filter { it.isNotEmpty() }
    val defs = quickDefs().filter { it.first in chosen }
    header(getString(R.string.ui_quick_actions), getString(R.string.ui_edit), cBlue) { customizeQuick() }
    val icons = mapOf("why" to R.drawable.ic_r_help, "search" to R.drawable.ic_r_search, "downtime" to R.drawable.ic_r_moon,
        "session" to R.drawable.ic_r_clock, "screen" to R.drawable.ic_r_phone, "report" to R.drawable.ic_r_share, "tour" to R.drawable.ic_r_help)
    root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        defs.forEachIndexed { i, d ->
            addView(LinearLayout(this@quickTiles).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = fill(cCard, 16); minimumHeight = dp(68)
                setPadding(dp(4), dp(10), dp(4), dp(10))
                isClickable = true; setOnClickListener { d.third() }
                addView(android.widget.ImageView(this@quickTiles).apply { setImageResource(icons[d.first] ?: R.drawable.ic_r_help); setColorFilter(cBlue) },
                    LinearLayout.LayoutParams(dp(22), dp(22)))
                addView(label(d.second, 12f, cLabel).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
    }, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) })
}

/** Tap on a session that isn't running: start it, or (for an `only` session) change which apps it lets through. */
internal fun MainActivity.sessionMenu(name: String, minutes: Int, strict: Boolean, line: String) {
    val b = AlertDialog.Builder(this, dialogTheme).setTitle(name)
        .setMessage("$minutes minutes." + (if (strict) getString(R.string.ui_strict_once_started_it_can_t) else getString(R.string.ui_ending_it_early_waits_for_the)))
        .setPositiveButton("Start") { _, _ -> go(Change.sessionStart(name)) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
    val words = line.trim().split(Regex("\\s+"))
    val from = words.indexOfFirst { it.equals("only", true) }
    if (from >= 0) b.setNeutralButton(getString(R.string.ui_allowed_apps)) { _, _ ->
        // Only plain app names after `only` can be edited with taps; anything else is edited as text.
        val tail = words.drop(from + 1)
        val apps = tail.takeWhile { '.' in it }
        if (apps.size != tail.size) editRules(Store.get(this))
        else pickSessionApps(apps.toSet()) { picked ->
            if (picked.isEmpty()) toast(getString(R.string.ui_keep_at_least_one_app))
            else applyEdit(RuleText.Edit(listOf((words.take(from + 1) + picked).joinToString(" ")), listOf(line)))
        }
    }
    b.display()
}

internal fun MainActivity.pickSessionApps(chosen: Set<String>, done: (List<String>) -> Unit) {
    val apps = (launcherApps().filter { it.first != packageName } + chosen.map { it to (appLabel(it) ?: it) })
        .distinctBy { it.first }.sortedWith(compareBy({ it.first !in chosen }, { it.second.lowercase() }))
    val on = BooleanArray(apps.size) { apps[it].first in chosen }
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_apps_allowed_during_the_session))
        .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), on) { _, i, v -> on[i] = v }
        .setPositiveButton(getString(R.string.ui_done)) { _, _ -> done(apps.indices.filter { on[it] }.map { apps[it].first }) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.newSession(s: Settings) {
    val taken = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }.mapNotNull { it.name }.toSet()
    val lengths = listOf(25, 45, 60, 90, 120)
    var minutes = 45
    var apps = emptyList<String>()
    val name = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary); isSingleLine = true
        hint = getString(R.string.ui_name_e_g_study)
        setText(if ("study" in taken) "" else "study")
    }
    val strict = Switch(this).apply { text = getString(R.string.ui_strict_can_t_be_ended_early); setTextColor(cLabel); setPadding(0, dp(12), 0, dp(12)) }
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0) }
    fun draw() {
        box.removeAllViews()
        box.addView(name)
        box.addView(choiceRow(getString(R.string.ui_length_in_minutes), lengths.map { it.toString() }, lengths.indexOf(minutes)) { minutes = lengths[it]; draw() }.apply { setPadding(0, dp(12), 0, 0) })
        box.addView(strict)
        box.addView(label(if (apps.isEmpty()) getString(R.string.ui_choose_allowed_apps) else "Allowed: " + apps.joinToString(", ") { appLabel(it) ?: it } + "  ›", 16f, cBlue, true).apply {
            setPadding(0, dp(8), 0, dp(12)); isClickable = true
            setOnClickListener { pickSessionApps(apps.toSet()) { apps = it; draw() } }
        })
    }
    draw()
    val dlg = AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_new_focus_session)).setView(box)
        .setPositiveButton(getString(R.string.ui_create), null).setNegativeButton(getString(R.string.ui_cancel), null).create()
    dlg.setOnShowListener {
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = name.text.toString().trim().lowercase().replace(' ', '-')
            if (!Regex("^[a-z][a-z0-9_-]*$").matches(n)) { toast("Give it a one-word name, starting with a letter"); return@setOnClickListener }
            if (n in taken) { toast(getString(R.string.ui_there_is_already_a_session_called, n)); return@setOnClickListener }
            if (apps.isEmpty()) { toast(getString(R.string.ui_choose_at_least_one_allowed_app)); return@setOnClickListener }
            val line = getString(R.string.ui_session_m, n, minutes) + (if (strict.isChecked) " strict" else "") + " only " + apps.joinToString(" ")
            val bad = RuleText.parseLine(line, RuleText.buildDefs(s.rules)) as? RuleText.Parsed.Error
            if (bad != null) { toast(bad.message); return@setOnClickListener }
            dlg.dismiss()
            applyEdit(RuleText.Edit(listOf(line), emptyList()))
        }
    }
    dlg.display()
}

internal fun MainActivity.startSessionDialog(name: String, minutes: Int, strict: Boolean) {
    confirm("Start \"$name\"?", "$minutes minutes." + (if (strict) " It is strict: once started it can't be ended early." else " Ending it early waits for the delay."), "Start") { go(Change.sessionStart(name)) }
}

/** No starter templates any more (SUITE-SPEC §8): an empty Rules page says "No rules yet." with one button. */
internal fun MainActivity.maybeFirstRun() {
    firstRunShown = true
}

internal fun MainActivity.bits_streak(c: LinearLayout) {
    c.add(valueRow("Block-free days in a row", Insights.streak(BlockLog.summary(this, 14).perDay).toString(), cSecondary))
}
