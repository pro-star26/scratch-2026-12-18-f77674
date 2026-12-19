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

// The Rules tab: written rules, downtime, apps (App review), and the screens and pickers they open.
// These are extension functions on MainActivity, split out of it with no change in behaviour.

internal fun MainActivity.askNotificationAccess() {
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_allow_notification_access))
        .setMessage(getString(R.string.ui_android_shows_which_apps_are_playing))
        .setPositiveButton("Open settings") { _, _ -> try { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (e: Exception) { toast("Couldn't open it. Look for Notification access in Settings.") } }
        .setNegativeButton(getString(R.string.ui_close), null)
        .display()
}

// ---------------------------------------------------------------- Rules: Commands
internal fun MainActivity.pageCommands(s: Settings) {
    val now = Clock.now()
    val sessions = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }
    section("sessions") {
        run {
            header(getString(R.string.ui_focus_sessions), getString(R.string.ui_new), cBlue) { newSession(s) }
            val rc = card()
            if (sessions.isEmpty()) rc.add(emptyRow(getString(R.string.ui_no_focus_sessions_yet), getString(R.string.ui_new_session)) { newSession(s) })
            for (sr in sessions) {
                val run = s.sessions[sr.name]
                if (run != null && run.endAt > now)
                    rc.add(valueRow(sr.name ?: getString(R.string.ui_session), getString(R.string.ui_until) + SleepSchedule.formatClock(run.endAt, now) + (if (run.strict) (if (run.breakUntil > now) getString(R.string.ui_on_break) else if (sr.breakMin > 0) getString(R.string.ui_strict_tap_for_a_break) else getString(R.string.ui_strict)) else getString(R.string.ui_tap_to_end_early)), cOrange) {
                        if (run.strict && sr.breakMin > 0 && run.breakUntil <= now) confirm("Take a break?", "${sr.breakMin} minutes with this session's blocks off, once a day. The strict lock on loosening stays on. Be sure: it can't be cut short.", "Take the break") { go(Change.sessionBreak(sr.name!!)) }
                        else if (run.strict) toast(getString(R.string.ui_this_session_is_strict_it_can))
                        else confirm("End \"${sr.name}\" early?", "Ending early loosens things, so it waits for the delay.", "End early") { go(Change.sessionStop(sr.name!!)) }
                    })
                else rc.add(valueRow(sr.name ?: getString(R.string.ui_session), getString(R.string.ui_start_min, (sr.minutes)) + (if (sr.strict) getString(R.string.ui_strict) else ""), cBlue) { sessionMenu(sr.name!!, sr.minutes, sr.strict, sr.text) })
            }
        }
    }

    val active = ArrayList<RuleText.LineInfo>(); val paused = ArrayList<Pair<RuleText.LineInfo, String>>()
    val defsAll = RuleText.buildDefs(s.rules)
    for (li in RuleText.parseAll(s.rules)) {
        when (li.parsed) {
            is RuleText.Parsed.RuleLine, is RuleText.Parsed.Define -> active.add(li)
            is RuleText.Parsed.Comment -> {
                val inner = li.line.trim().trimStart('#').trim()
                if (inner.isNotEmpty() && RuleText.parseLine(inner, defsAll).let { it is RuleText.Parsed.RuleLine || it is RuleText.Parsed.Define }) paused.add(li to inner)
            }
            else -> {}
        }
    }
    section("rules") {
        header(getString(R.string.ui_on_2, (active.size)), getString(R.string.ui_edit_as_text), cBlue) { editRules(s) }
        val ruleCard = card()
        if (active.isEmpty()) ruleCard.add(emptyRow(getString(R.string.ui_no_rules_yet), getString(R.string.ui_add_rule)) { showRuleBuilder() })
        for (li in active) ruleCard.add(ruleRow(li.line, li.line, false))
    }
    section("paused") {
        if (paused.isNotEmpty()) {
            header(getString(R.string.ui_paused, (paused.size)))
            val pc = card()
            for ((li, inner) in paused) pc.add(ruleRow(li.line, inner, true))
        }
    }
    // Lines from another device's rules.txt this phone can't run (SUITE-SPEC §9): kept and synced, never acted on here.
    section("foreign") {
        val other = try { GistSync.foreignLines(this) } catch (e: Throwable) { emptyList() }
        if (other.isNotEmpty()) {
            header(getString(R.string.ui_not_on_this_device, (other.size)), help = "not-here")
            val fc = card()
            for (l in other) fc.add(itemRow(l, getString(R.string.ui_not_on_this_device_2), "", cSecondary) {})
        }
    }
    footer(getString(R.string.ui_swipe_right_to_pause_left_to))
    dock(getString(R.string.ui_new_rule), { showRuleBuilder() }, getString(R.string.ui_tools)) { showTools(s) }
}

/** What a command is doing at this moment. Red is used only when it is blocking right now. */
internal fun MainActivity.commandState(s: Settings, command: String): Pair<String, Int> {
    val now = Clock.now()
    val defs = RuleText.buildDefs(s.rules)
    val parsed = RuleText.parseLine(command, defs)
    if (parsed is RuleText.Parsed.Define) return "A list" to cSecondary
    val r = (parsed as? RuleText.Parsed.RuleLine)?.rule ?: return "On" to cSecondary
    val usage = UsageStore.snapshot(this, now)
    val pkg = r.targets?.firstOrNull()?.pkg
    val holds = r.whenC == null || RuleText.matches(r.whenC, RuleEffects.ctx(s, pkg, r.section, now, java.time.ZoneId.systemDefault(), usage))
    val lt = r.limitTarget
    if (r.action == "limit" && lt != null && r.minutes > 0) {
        val left = r.minutes * 60_000L - (usage[lt.key] ?: 0L)
        return if (left <= 0L) "Blocking now" to cRed else (fmtMs(left) + " left") to cSecondary
    }
    return when (r.action) {
        "block", "hide" -> {
            val w = r.whenC
            if (holds) "Blocking now" to cRed
            else if (w is RuleText.Cond.Time && w.fromMin != null) ("From " + SleepSchedule.fmtHM(w.fromMin!!)) to cSecondary
            else if (w is RuleText.Cond.Down) "In downtime" to cSecondary
            else "Not now" to cSecondary
        }
        "pause" -> "On open" to cSecondary
        "session" -> if (s.sessions[r.name]?.let { it.endAt > now } == true) "Running" to cBlue else "Ready" to cSecondary
        "allow" -> (if (holds) getString(R.string.ui_allowing) else getString(R.string.ui_not_now)) to cSecondary
        else -> (if (holds) getString(R.string.ui_on) else getString(R.string.ui_not_now)) to cSecondary
    }
}

// ---------------------------------------------------------------- Rules: Downtime
internal fun MainActivity.downtimeSubtitle(s: Settings, now: Long): String {
    val st = SleepSchedule.status(s.schedules, now)
    if (st.active) return if (st.indefinite || st.until == null) "Downtime is on" else "Downtime is on until " + SleepSchedule.formatClock(st.until!!, now)
    val ms = SleepSchedule.msUntilNextChange(s.schedules, now) ?: return getString(R.string.ui_no_downtime_scheduled)
    return getString(R.string.ui_next_downtime) + SleepSchedule.formatClock(now + ms, now)
}

internal fun MainActivity.pageDowntime(s: Settings) {
    val now = Clock.now()
    section("schedule") {
        val weekly = s.schedules.mapNotNull { e -> if (SleepSchedule.isOneOff(e)) null else SleepSchedule.parseEntry(e)?.let { e to it } }
        header(getString(R.string.ui_schedule), getString(R.string.ui_edit), cBlue) { open("schedule") }
        if (weekly.isEmpty()) card().add(emptyRow(getString(R.string.ui_no_downtime_yet), getString(R.string.ui_add_downtime)) { open("schedule") })
        for ((raw, _) in weekly) {
            val f = raw.split("|")
            val times = f.filter { it.contains(":") }.mapNotNull { SleepSchedule.parseHM(it) }
            val c = card()
            c.add(rowShell { open("schedule") }.apply {
                orientation = LinearLayout.VERTICAL
                addView(label(SleepSchedule.describe(raw, now), 15f, cLabel, true))
                if (times.size >= 2) {
                    addView(DayBar(times[0], times[1]), LinearLayout.LayoutParams(match, dp(14)).apply { topMargin = dp(10) })
                    addView(LinearLayout(this@pageDowntime).apply {
                        addView(grow(label("00:00", 11f, cSecondary)))
                        addView(grow(label("12:00", 11f, cSecondary).apply { gravity = Gravity.CENTER }))
                        addView(grow(label("24:00", 11f, cSecondary).apply { gravity = Gravity.END }))
                    }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(4) })
                }
            })
        }
    }

    fun names(pkgs: List<String>): String = present(pkgs).mapNotNull { appLabel(it) }.sorted().let { n ->
        if (n.isEmpty()) getString(R.string.ui_nothing) else n.take(3).joinToString(", ") + (if (n.size > 3) "…" else "") }
    section("open") {
        header(getString(R.string.ui_what_stays_open))
        val st = card()
        st.add(iconRow(R.drawable.ic_r_app, getString(R.string.ui_allowed_on_schedule), names(s.allowedPackages), "${present(s.allowedPackages).size}") { open("allow_sched") })
    }

    section("while") {
        header(getString(R.string.ui_while_it_runs))
        val wc = card()
        val dims = listOf(Features.DIM_BRIGHT, Features.DIM_EXTRA, Features.DIM_NIGHT, Features.MONO_SCHEDULED).count { s.isOn(it) }
        wc.add(iconRow(R.drawable.ic_r_eye, getString(R.string.ui_screen), getString(R.string.ui_dim_night_light_black_and_white), if (dims > 0) getString(R.string.ui_on) else getString(R.string.ui_off), if (dims > 0) cGreen else cSecondary) { open("dim") })
        val wd = Options.value(s, Options.WD_MIN)
        wc.add(iconRow(R.drawable.ic_r_moon, "Wind-down", getString(R.string.ui_before_downtime_starts), if (wd > 0) "$wd m" else getString(R.string.ui_off)) { open("winddown") })
        val mediaOn = s.isOn(Features.PAUSE_MEDIA) || s.isOn(Features.MEDIA_ENFORCE)
        wc.add(iconRow(R.drawable.ic_r_music, getString(R.string.ui_music_and_video), getString(R.string.ui_pause_other_apps), if (mediaOn) getString(R.string.ui_on) else getString(R.string.ui_off), if (mediaOn) cGreen else cSecondary) { open("media") })
    }
    dock(getString(R.string.ui_downtime_schedules), { open("schedule") })
}

// ---------------------------------------------------------------- Rules: Apps
internal fun MainActivity.pageApps(s: Settings) {
    val on = s.isOn(Features.AI)
    section("review") {
        statusCard(
            if (!on) getString(R.string.ui_app_review_is_off) else if (!s.aiReady) getString(R.string.ui_app_review_needs_a_key) else getString(R.string.ui_app_review_is_on),
            if (!on) getString(R.string.ui_tap_to_turn_it_on) else if (!s.aiReady) getString(R.string.ui_new_apps_stay_blocked_until_you) else AppReviewer.status(this),
            if (on && s.aiReady) cGreen else cOrange, getString(R.string.ui_open)) { open("review") }
    }
    section("blocked") {
        header(getString(R.string.ui_blocked_2))
        val b = card()
        b.add(iconRow(R.drawable.ic_r_spark, getString(R.string.ui_by_ai), value = "${present(s.aiBlocked).size}", tint = cRed) { open("blocked_ai") })
        b.add(iconRow(R.drawable.ic_r_person, getString(R.string.ui_by_you), value = "${s.userBlocked.size}", tint = cRed) { open("blocked_you") })
    }
    section("approved") {
        header(getString(R.string.ui_approved_2))
        val a = card()
        a.add(iconRow(R.drawable.ic_r_spark, getString(R.string.ui_by_ai), value = "${s.aiOk.size}", tint = cGreen) { open("ok_ai") })
        a.add(iconRow(R.drawable.ic_r_person, getString(R.string.ui_by_you), value = "${present(s.aiManual).size}", tint = cGreen) { open("ok_you") })
    }
    section("setup") {
        header(getString(R.string.ui_set_up))
        val u = card()
        u.add(iconRow(R.drawable.ic_nav_rules, getString(R.string.ui_what_to_block), getString(R.string.ui_your_categories_in_plain_words)) { askAiRules(s) })
        u.add(iconRow(R.drawable.ic_r_key, getString(R.string.ui_ai_model_and_key), getString(R.string.ui_also_in_settings)) { open("ai") })
    }
    dock(getString(R.string.ui_check_apps_now), {
        val cats = RuleEffects.categories(s.rules).isNotEmpty()
        when {
            !s.aiReady -> toast(getString(R.string.ui_add_your_api_key_or_a))
            !on && !cats -> toast(getString(R.string.ui_switch_app_review_on_first))
            else -> {
                if (on) AppReviewer.reviewAsync(this, null, force = true)
                if (cats) AppReviewer.tagAsync(this, null, force = true)
                toast(getString(R.string.ui_checking_in_the_background))
                handlerPost(3000) { render() }; handlerPost(8000) { render() }
            }
        }
    })
}

internal fun MainActivity.screenSchedule(s: Settings) {
    val now = Clock.now()
    header(getString(R.string.ui_schedules))
    val sched = card()
    if (s.schedules.isEmpty()) sched.add(emptyRow(getString(R.string.ui_no_downtime_yet_pick_days_and)))
    for (e in s.schedules) {
        val wait = pendingFor(s, Change.SCHED_REMOVE, e)
        sched.add(itemRow(SleepSchedule.describe(e, now), wait?.let { getString(R.string.ui_removing, (dueText(s, it))) },
            if (wait != null) "Cancel" else "Remove", if (wait != null) cBlue else cRed, cOrange) {
            if (wait != null) keep(wait) else go(Change.removeSchedule(e))
        })
    }
    footer(getString(R.string.ui_during_downtime_every_app_is_blocked))

    header(getString(R.string.ui_add_a_schedule))
    val form = card()
    val names = listOf("S", "M", "T", "W", "T", "F", "S")
    val days = rowShell().apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
    for (d in 0..6) {
        val on = d in formDays
        days.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, wrap, 1f)
            addView(label(names[d], 15f, if (on) SuiteColors.ON_ACCENT else cLabel, true).apply {
                gravity = Gravity.CENTER
                background = fill(if (on) cBlue else cFill, 0, oval = true)
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                isClickable = true
                setOnClickListener { if (on) formDays.remove(d) else formDays.add(d); render() }
            })
        })
    }
    form.add(days)
    form.add(valueRow(getString(R.string.ui_starts), formStart, cBlue) { pickTime(formStart) { formStart = it; render() } })
    form.add(valueRow(getString(R.string.ui_ends), formEnd, cBlue) { pickTime(formEnd) { formEnd = it; render() } })
    form.add(actionRow(getString(R.string.ui_add_schedule), enabled = formDays.isNotEmpty()) {
        val entry = SleepSchedule.makeRecurring(formDays, formStart, formEnd)
        if (entry == null) toast("Pick at least one day, and different start and end times")
        else {
            val o = Store.request(this, Change.addSchedule(entry))
            if (o !is Outcome.Rejected) formDays.clear()
            report(o)
        }
    })
    footer(if (formDays.isEmpty()) getString(R.string.ui_tap_the_days_this_schedule_should) else getString(R.string.ui_ends_earlier_than_it_starts_means))

    val schedDelay = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
    schedDelay.add(delayRow(s, Groups.SLEEP, getString(R.string.ui_delay_for_removing_or_allowing_scheduled)))

}

internal fun MainActivity.screenAllowSchedule(s: Settings) {
    val now = Clock.now()
    header(getString(R.string.ui_allowed_during_scheduled_downtime))
    appChips(s.allowedPackages, getString(R.string.ui_allow_an_app),
        { pkg, name -> confirm("Stop allowing $name?", "It will be blocked during scheduled downtime.", "Remove") { go(Change.disallow(pkg)) } },
        { pickApp(s) })
    help("allowed-apps")
    val d = card()
    d.add(delayRow(s, Groups.SLEEP, getString(R.string.ui_delay_for_removing_or_allowing)))
}

internal fun MainActivity.screenDim(s: Settings) {
    val now = Clock.now()
    val xOk = DisplayDim.canWriteSecure(this)
    val bOk = DisplayDim.canWriteBrightness(this)
    val nOk = MediaEnforcer.hasAccess(this)
    // What is set up, at a glance; each pill opens the fix when something is missing.
    chipCard(listOf<Triple<String, Int, () -> Unit>>(
        Triple((if (bOk) "✓ " else "! ") + getString(R.string.ui_brightness), if (bOk) cGreen else cOrange, {
            if (bOk) toast("Brightness control is allowed.") else startActivity(Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:$packageName")))
        }),
        Triple((if (xOk) "✓ " else "! ") + getString(R.string.ui_extra_dim_night_light_b_w), if (xOk) cGreen else cOrange, {
            if (xOk) toast(getString(R.string.ui_already_allowed)) else AlertDialog.Builder(this, dialogTheme)
                .setTitle(getString(R.string.ui_allow_extra_dim_night_light_and))
                .setMessage(getString(R.string.ui_android_only_lets_an_app_switch, (DisplayDim.GRANT_COMMAND)))
                .setPositiveButton(getString(R.string.ui_copy_command)) { _, _ ->
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("command", DisplayDim.GRANT_COMMAND))
                    toast(getString(R.string.ui_copied_2))
                }
                .setNegativeButton(getString(R.string.ui_close), null)
                .display()
            Unit
        }),
        Triple((if (nOk) "✓ " else "! ") + getString(R.string.ui_notification_access), if (nOk) cGreen else cOrange, {
            if (nOk) toast(getString(R.string.ui_already_allowed)) else askNotificationAccess()
        })
    ))
    footer(getString(R.string.ui_means_allowed_tap_a_pill_marked))

    val dimCard = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
    dimCard.add(toggleRow(s, Features.DIM_BRIGHT, getString(R.string.ui_sets_the_brightness_to_the_level)))
    dimCard.add(optionRow(s, Options.DT_BRIGHT))
    dimCard.add(rowShell().apply {
        addView(grow(label(
            if (!bOk) getString(R.string.ui_brightness_needs_modify_system_settings_tap)
            else (DisplayDim.brightNote(this@screenDim)?.let { getString(R.string.ui_last_change, it) } ?: getString(R.string.ui_nothing_changed_yet_it_applies_when)), 14f, if (bOk) cSecondary else cOrange)))
    })
    dimCard.add(toggleRow(s, Features.DIM_EXTRA, getString(R.string.ui_pixel_s_extra_dim_at_full)))
    dimCard.add(toggleRow(s, Features.DIM_NIGHT, getString(R.string.ui_warm_low_blue_night_light)))
    dimCard.add(toggleRow(s, Features.MONO_SCHEDULED, getString(R.string.ui_grayscale_during_scheduled_downtime)))
    dimCard.add(rowShell().apply { addView(grow(label(getString(R.string.ui_right_now_2) + DisplayDim.status(this@screenDim), 14f, cSecondary))) })
    dimCard.add(actionRow(getString(R.string.ui_try_the_three_dim_options_for)) {
        if (!xOk && !bOk) toast(getString(R.string.ui_allow_brightness_or_the_one_time)) else {
            val r = DisplayDim.test(this)
            toast("Now: $r")
            handlerPost(6_500L) { render() }
        }
    })
    help("downtime-screen")

    footer(getString(R.string.ui_brightness_changes_apply_at_once_in))
}

internal fun MainActivity.screenWindDown(s: Settings) {
    val now = Clock.now()
    val wdc = card()
    wdc.add(optionRow(s, Options.WD_MIN))
    wdc.add(optionRow(s, Options.WD_BRIGHT))
    wdc.add(optionRow(s, Options.WD_EXTRA))
    wdc.add(optionRow(s, Options.WD_MONO))
    help("wind-down")
}

internal fun MainActivity.screenMedia(s: Settings) {
    val now = Clock.now()
    val media = card()
    media.add(toggleRow(s, Features.PAUSE_MEDIA, getString(R.string.ui_one_pause_when_a_block_screen)))
    media.add(toggleRow(s, Features.MEDIA_ENFORCE, getString(R.string.ui_pauses_a_blocked_app_again_whenever)))
    help("downtime-media")

}

internal fun MainActivity.screenReview(s: Settings) {
    val now = Clock.now()
    val ai = card()
    ai.add(toggleRow(s, Features.AI))
    ai.add(valueRow(getString(R.string.ui_last_review), AppReviewer.status(this), cSecondary) { showReviewLog() })
    ai.add(delayRow(s, Groups.AI, getString(R.string.ui_delay_for_allowing_blocked_apps)))
    AppReviewer.status(this).takeIf { it.startsWith("Failed") }?.let { footer(it, cRed) }
    if (s.isOn(Features.AI) && !s.aiReady) footer(getString(R.string.ui_review_is_on_but_there_is), cOrange)
            footer("Rules: " + s.aiRules)
    help("app-review")
}

internal fun MainActivity.screenBlockedAi(s: Settings) {
    val now = Clock.now()
    if (present(s.aiBlocked).isEmpty()) footer(getString(R.string.ui_nothing_has_been_blocked_by_the)) else {
        chipCard(present(s.aiBlocked).map { (appLabel(it) ?: it) to it }.sortedBy { it.first.lowercase() }.map { (name, pkg) ->
            Triple(name, cLabel, {
                confirm(getString(R.string.ui_approve_yourself, name), (AppReviewer.reason(this, pkg)?.let { "$it\n\n" } ?: "") + getString(R.string.ui_approving_waits_for_the_delay_set), getString(R.string.ui_approve)) {
                    go(Change.aiAllow(pkg))
                }
            })
        })
        footer(getString(R.string.ui_tap_an_app_to_approve_it))
    }
}

internal fun MainActivity.screenBlockedYou(s: Settings) {
    val now = Clock.now()
    appChips(s.userBlocked, getString(R.string.ui_block_an_app),
        { pkg, name ->
            val wait = pendingFor(s, Change.USER_UNBLOCK, pkg)
            if (wait != null) keep(wait)
            else confirm("Unblock $name?", "Unblocking waits for the review delay. The review can't unblock it.", "Unblock") { go(Change.userUnblock(pkg)) }
        },
        { pickUserBlockApp(s) }, keepMissing = true,
        note = { pkg -> pendingFor(s, Change.USER_UNBLOCK, pkg)?.let { "unblocking · ${dueText(s, it)}, tap to cancel" } })
    help("my-blocks")
}

internal fun MainActivity.screenOkAi(s: Settings) {
    val now = Clock.now()
    if (s.aiOk.isEmpty()) footer(getString(R.string.ui_nothing_yet)) else {
        chipCard(s.aiOk.map { (appLabel(it) ?: it) to it }.sortedBy { it.first.lowercase() }.map { (name, pkg) ->
            Triple(name, cLabel, {
                confirm(getString(R.string.ui_block, name), (AppReviewer.reason(this, pkg)?.let { getString(R.string.ui_the_review_said, it) } ?: "") + getString(R.string.ui_blocking_applies_at_once_and_stays), getString(R.string.ui_block_2)) {
                    go(Change.userBlock(pkg))
                }
            })
        })
        footer(getString(R.string.ui_tap_an_app_to_overrule_the))
    }
}

internal fun MainActivity.screenOkYou(s: Settings) {
    val now = Clock.now()
    appChips(s.aiManual, getString(R.string.ui_add_an_app),
        { pkg, name -> confirm("Take back your approval of $name?", "It will be checked by the review again if it is new.", "Take back") { go(Change.aiDisallow(pkg)) } },
        { pickAiApp(s) })
    help("never-reviewed")

}

/** The manual: sections that open and close, a search box, and examples you can copy with a tap. */
internal fun MainActivity.showManual() {
    val p = page(getString(R.string.ui_manual))
    val sections = ManualPages.parse(RuleManual.text)
    val open = HashSet<String>().apply { add(sections.first().title) }
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    var query = ""
    fun copy(text: String) {
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("command", text))
            toast(getString(R.string.ui_copied_2))
        } catch (e: Exception) { toast(getString(R.string.ui_couldn_t_copy)) }
    }
    fun codeBox(text: String): View = label(text, 13f, cLabel).apply {
        typeface = Typeface.MONOSPACE
        background = fill(cFill, 10)
        setPadding(dp(12), dp(9), dp(12), dp(9))
        isClickable = true; setOnClickListener { copy(text) }
        layoutParams = LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6) }
    }
    fun entry(e: ManualPages.Entry): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(11), dp(16), dp(11))
        when (e.kind) {
            "term" -> {
                addView(label(e.head, 14f, cBlue, true).apply { typeface = Typeface.MONOSPACE })
                addView(label(e.body, 14f, cLabel).apply { setPadding(0, dp(3), 0, 0) })
            }
            "example" -> {
                addView(label(e.head, 14f, cLabel, true))
                addView(codeBox(e.body))
                if (e.note.isNotEmpty()) addView(label(e.note, 12f, cSecondary).apply { setPadding(0, dp(5), 0, 0) })
            }
            "code" -> addView(codeBox(e.body))
            else -> addView(label(e.body, 14f, cLabel))
        }
    }
    fun render() {
        list.removeAllViews()
        val shown = ManualPages.search(sections, query)
        if (shown.isEmpty()) list.addView(label(getString(R.string.ui_nothing_found_for, query), 15f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(36), dp(22), dp(12)) })
        for (sec in shown) {
            val expanded = query.isNotBlank() || sec.title in open
            val c = list.pageCard()
            c.addView(rowShell { if (!open.remove(sec.title)) open.add(sec.title); render() }.apply {
                addView(grow(label(sec.title, 16f, cLabel, true)))
                addView(label(if (expanded) "▾" else "▸", 16f, cSecondary))
            })
            if (expanded) sec.entries.forEach { c.add(entry(it)) }
        }
    }
    p.body.addView(searchBox(getString(R.string.ui_search_the_manual)) { query = it; render() })
    p.body.addView(label(getString(R.string.ui_tap_an_example_to_copy_it), 13f, cSecondary).apply { setPadding(dp(22), dp(2), dp(22), dp(4)) })
    p.body.addView(list)
    render()
}

internal fun MainActivity.applyEdit(whole: RuleText.Edit) {
    val (edit, pauses) = RuleText.splitPauses(whole)
    val cur = Store.get(this)
    // A line replaced by the same rule with a longer (or equal) delay is tightening: it isn't held back or asked about.
    val removes = edit.removes.filter { !Engine.coveredByStricterDelay(cur, it, edit.adds) }
    gated(edit.adds.map { Change.addRule(it) } + removes.map { Change.removeRule(it) } + pauses.map { Change.pauseRule(it) }) { applyEditNow(edit, pauses) }
}

internal fun MainActivity.applyEditNow(edit: RuleText.Edit, pauses: List<String> = emptyList()) {
    var applied = 0; var queued = 0; val refused = ArrayList<String>()
    fun note(o: Outcome, l: String) {
        when (o) {
            is Outcome.Applied -> applied++
            is Outcome.Queued -> queued++
            is Outcome.Unchanged -> {}
            is Outcome.Rejected -> refused.add(l.take(40) + ": " + o.message)
        }
    }
    for (l in edit.adds) note(Store.request(this, Change.addRule(l)), l)
    for (l in edit.removes) note(Store.request(this, Change.removeRule(l)), l)
    for (l in pauses) note(Store.request(this, Change.pauseRule(l)), l)
    toast(listOfNotNull(
        if (applied > 0) "$applied applied" else null,
        if (queued > 0) getString(R.string.ui_waiting_for_the_delay, queued) else null,
        if (refused.isNotEmpty()) "refused: " + refused.joinToString("; ").take(200) else null
    ).joinToString(". ").ifEmpty { getString(R.string.ui_no_changes) })
    if (RuleEffects.categories(Store.get(this).rules).isNotEmpty()) AppReviewer.tagAsync(this)
    render()
}

/** One command per line, like the rules box in the Firefox extension. Saving compares with the current lines: new lines are added, missing ones removed, each through the delay engine. */
internal fun MainActivity.editRules(s: Settings) {
    val et = CodeEdit(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        background = null
        gutter = dp(26); numberColor = cDisabled
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        hint = getString(R.string.ui_block_games_when_sat_15_00)
        setText(RuleText.collapse(s.rules).joinToString("\n"))
        minLines = 8
        gravity = Gravity.TOP or Gravity.START
        typeface = Typeface.MONOSPACE
        textSize = 14f
        setPadding(dp(36), dp(14), dp(14), dp(14))
        setLineSpacing(dp(4).toFloat(), 1f)
    }
    val problems = label("", 13f, cRed).apply { setPadding(dp(14), dp(10), dp(14), dp(10)); background = fill(tint(cRed), 12); visibility = View.GONE }
    fun highlight() {
        val e = et.text ?: return
        for (sp in e.getSpans(0, e.length, android.text.style.ForegroundColorSpan::class.java)) e.removeSpan(sp)
        for (sp in e.getSpans(0, e.length, android.text.style.BackgroundColorSpan::class.java)) e.removeSpan(sp)
        val full = e.toString()
        val errLines = RuleHighlight.errors(full)
        var off = 0
        for ((i, ln) in full.split("\n").withIndex()) {
            for (sp in RuleHighlight.spans(ln)) {
                val c = when (sp.kind) {
                    RuleHighlight.Kind.BLOCK -> cRed
                    RuleHighlight.Kind.ALLOW -> cGreen
                    RuleHighlight.Kind.ACTION -> cBlue
                    RuleHighlight.Kind.KEYWORD -> cOrange
                    RuleHighlight.Kind.STRING -> cGreen
                    RuleHighlight.Kind.NUMBER -> cBlue
                    RuleHighlight.Kind.COMMENT -> cSecondary
                }
                e.setSpan(android.text.style.ForegroundColorSpan(c), off + sp.start, off + sp.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (errLines.containsKey(i) && ln.isNotEmpty())
                e.setSpan(android.text.style.BackgroundColorSpan((cRed and 0x00FFFFFF) or 0x33000000), off, off + ln.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            off += ln.length + 1
        }
    }
    fun refresh() {
        highlight()
        val full = et.text.toString()
        val grp = RuleText.expand(full.lines())
        val lineErrs = RuleHighlight.errors(full).map { (i, m) -> getString(R.string.ui_line, (i + 1), m) }
        val groupErrs = RuleText.parseAll(RuleText.linesOf(grp.lines.joinToString("\n"))).filter { it.parsed is RuleText.Parsed.Error && it.line.contains("# [") }
            .map { "• " + it.line.take(48) + " — " + (it.parsed as RuleText.Parsed.Error).message }
        problems.text = (grp.errors.map { "• $it" } + lineErrs + groupErrs).take(3).joinToString("\n")
        problems.visibility = if (problems.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }
    et.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) { refresh() }
        override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
    })
    refresh()
    val find = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        hint = getString(R.string.ui_find_in_rules)
        isSingleLine = true
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        setPadding(dp(22), dp(10), dp(8), dp(10))
    }
    val found = label("", 12f, cSecondary).apply { setPadding(dp(22), 0, dp(22), dp(4)) }
    fun matchCount(): Int {
        val q = find.text.toString()
        return if (q.isEmpty()) 0 else Regex(Regex.escape(q), RegexOption.IGNORE_CASE).findAll(et.text.toString()).count()
    }
    fun findNext() {
        val q = find.text.toString()
        if (q.isEmpty()) { found.text = ""; return }
        val text = et.text.toString()
        var i = text.indexOf(q, et.selectionEnd.coerceAtLeast(0), ignoreCase = true)
        if (i < 0) i = text.indexOf(q, 0, ignoreCase = true)
        val n = matchCount()
        found.text = if (i < 0) "No match" else "$n match" + (if (n == 1) "" else "es")
        if (i >= 0) { et.requestFocus(); et.setSelection(i, i + q.length) }
    }
    find.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) { val n = matchCount(); found.text = if (find.text.isNullOrEmpty()) "" else if (n == 0) "No match" else "$n match" + (if (n == 1) "" else "es") }
        override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
    })
    find.setOnEditorActionListener { _, _, _ -> findNext(); true }
    fun chip(text: String, onClick: () -> Unit): View = label(text, 14f, cBlue, true).apply {
        background = fill(cFill, 9)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = dp(8) }
    }
    val findRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(find, LinearLayout.LayoutParams(0, wrap, 1f))
        addView(chip(getString(R.string.ui_next)) { findNext() })
    }
    val toolRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun insertText(snippet: String, ownLine: Boolean) {
        val e = et.text ?: return
        val full = e.toString()
        val pos = et.selectionStart.coerceIn(0, full.length)
        val lineStart = full.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (pos == 0) 0 else it + 1 }
        if (ownLine) {
            val blankSoFar = full.substring(lineStart, pos).isBlank()
            if (blankSoFar) { e.insert(pos, snippet); et.setSelection(pos + snippet.length) }
            else {
                val lineEnd = full.indexOf('\n', pos).let { if (it < 0) full.length else it }
                e.insert(lineEnd, "\n" + snippet); et.setSelection(lineEnd + 1 + snippet.length)
            }
        } else {
            val lead = if (pos > 0 && !full[pos - 1].isWhitespace()) " " else ""
            e.insert(pos, lead + snippet); et.setSelection(pos + lead.length + snippet.length)
        }
        et.requestFocus()
    }
    val chipRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(18), dp(4), dp(8), dp(4))
        for (a in listOf("block", "allow", "limit", "check", "intent", "session", "pause", "mute", "open", "lock", "protect", "keepalive", "downtime", "define")) addView(chip(a) { insertText("$a ", true) })
        for (c in listOf("when ", getString(R.string.ui_wifi_name), getString(R.string.ui_near_51_5_0_12_200m), "focus", "charging", "driving", "calendar", getString(R.string.ui_bluetooth_car), getString(R.string.ui_start_09_00_weekdays), getString(R.string.ui_break_5m), getString(R.string.ui_delay_1h), getString(R.string.ui_trial_7d), getString(R.string.ui_priority_5), getString(R.string.ui_strikes_over_5), getString(R.string.ui_per_week))) addView(chip(c.trim()) { insertText(c, false) })
        addView(chip("group") { insertText(getString(R.string.ui_group_name_when_weekdays), true) })
    }
    val chipScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) }
    val installed = launcherApps()
    val suggestRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(18), dp(2), dp(8), dp(2)) }
    val suggestScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(suggestRow); visibility = View.GONE }
    fun updateSuggestions() {
        suggestRow.removeAllViews()
        val pos = et.selectionStart
        if (pos < 0 || et.selectionEnd != pos) { suggestScroll.visibility = View.GONE; return }
        val text = et.text.toString()
        val line = text.substring(text.lastIndexOf('\n', pos - 1) + 1, pos).trimStart()
        val cands = ArrayList<Pair<String, String>>()
        if (!line.startsWith("#")) {
            val tokens = line.split(" ")
            val last = tokens.last().lowercase()
            val first = tokens.first().lowercase()
            if (tokens.size == 1) {
                if (last.isNotEmpty()) RuleText.ACTIONS.filter { it.startsWith(last) && it != last }.forEach { cands.add(it to it) }
            } else if (tokens.size == 2 && last.isNotEmpty() && first in setOf("block", "allow", "unblock", "unallow", "limit", "mute", "intent", "pause", "protect", "keepalive", "check", "uncheck")) {
                installed.filter { it.second.lowercase().contains(last) || it.first.lowercase().contains(last) }.sortedBy { it.second.lowercase() }.take(8).forEach { cands.add(it.second to it.first) }
            } else if (tokens.size == 2 && first == "require" && last.isNotEmpty()) {
                listOf("extension", "browser").filter { it.startsWith(last) && it != last }.forEach { cands.add(it to it) }
            } else if (tokens.size >= 3 && last.isNotEmpty()) {
                listOf("when", "delay", "except").filter { it.startsWith(last) && it != last }.forEach { cands.add(it to it) }
            }
            for ((label, ins) in cands) suggestRow.addView(chip(label) {
                val e = et.text ?: return@chip
                val at = et.selectionStart.coerceIn(0, e.length)
                e.replace((at - tokens.last().length).coerceAtLeast(0), at, "$ins ")
            })
        }
        suggestScroll.visibility = if (cands.isEmpty()) View.GONE else View.VISIBLE
    }
    et.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) { updateSuggestions() }
        override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
    })
    val before = RuleText.collapse(s.rules).joinToString("\n")
    lateinit var p: Page
    fun leave() {
        if (et.text.toString() == before) p.close()
        else confirm(getString(R.string.ui_discard_your_changes), getString(R.string.ui_nothing_has_been_saved), getString(R.string.ui_discard)) { p.close() }
    }
    fun save() {
        val grp = RuleText.expand(et.text.toString().lines())
        val stampNow = Clock.now(this)
        val lines = RuleText.linesOf(grp.lines.joinToString("\n")).map { RuleText.stampTrial(it, stampNow) }.distinct()
        val errs = RuleText.parseAll(lines).filter { it.parsed is RuleText.Parsed.Error }
        if (grp.errors.isNotEmpty()) { toast(grp.errors.first()); return }
        if (errs.isNotEmpty()) { toast("Fix the marked line" + (if (errs.size == 1) "" else "s") + " first"); return }
        val edit = RuleText.diff(Store.get(this).rules, lines)
        if (edit.adds.isEmpty() && edit.removes.isEmpty()) { p.close(); toast(getString(R.string.ui_no_changes)); return }
        val risks = RuleText.risks(edit.adds, lines) + RuleText.conflicts(lines, Store.get(this).schedules.isNotEmpty()).filter { n -> n.line in edit.adds }.map { it.line + ": " + it.text }
        fun commit() {
            if (risks.isEmpty()) { p.close(); applyEdit(edit) }
            else confirm(getString(R.string.ui_risky_edit), risks.joinToString("\n\n") + getString(R.string.ui_save_anyway), getString(R.string.ui_save_anyway_2)) { p.close(); applyEdit(edit) }
        }
        val newCats = AppReviewer.categoriesToAsk(this, RuleEffects.categories(edit.adds))
        if (newCats.isNotEmpty() && Store.get(this).aiReady) previewThen(newCats) { commit() } else commit()
    }
    p = page(getString(R.string.ui_rules), left = getString(R.string.ui_cancel), right = getString(R.string.ui_save), onRight = { save() }, scrolls = false, onBack = { leave() })
    val editorCard = LinearLayout(this).apply {
        background = fill(cCard, 16); clipToOutline = true
        addView(et, LinearLayout.LayoutParams(match, match))
    }
    p.body.addView(editorCard, LinearLayout.LayoutParams(match, 0, 1f).apply { setMargins(dp(12), dp(2), dp(12), dp(6)) })
    p.body.addView(problems, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(12), 0, dp(12), dp(6)) })
    findRow.visibility = View.GONE
    found.visibility = View.GONE
    fun tool(text: String, run: () -> Unit) = label(text, 14f, cBlue, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(44)
        isClickable = true; setOnClickListener { run() }
        layoutParams = LinearLayout.LayoutParams(0, wrap, 1f)
    }
    toolRow.removeAllViews()
    toolRow.setPadding(dp(8), 0, dp(8), dp(2))
    toolRow.addView(tool(getString(R.string.ui_app_2)) { searchApps(getString(R.string.ui_insert_an_app)) { pkg -> et.text.insert(et.selectionStart.coerceAtLeast(0), pkg); et.requestFocus() } })
    toolRow.addView(tool(getString(R.string.ui_find)) {
        val show = findRow.visibility != View.VISIBLE
        findRow.visibility = if (show) View.VISIBLE else View.GONE
        found.visibility = findRow.visibility
        if (show) find.requestFocus() else et.requestFocus()
    })
    toolRow.addView(tool(getString(R.string.ui_manual)) { showManual() })
    p.body.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(cCard)
        setPadding(0, dp(4), 0, 0)
        addView(suggestScroll); addView(findRow); addView(found); addView(chipScroll); addView(toolRow)
    })
}

/** Before saving a line that names a new category: offer to show which of the installed apps the AI would put in it. Nothing is stored by the preview. */
internal fun MainActivity.previewThen(cats: List<String>, save: () -> Unit) {
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_preview_the_check))
        .setMessage(getString(R.string.ui_these_lines_name) + cats.joinToString(", ") { "\"$it\"" } + getString(R.string.ui_which_the_ai_hasn_t_sorted, (AppReview.MAX_BATCH)))
        .setPositiveButton(getString(R.string.ui_preview)) { _, _ ->
            toast(getString(R.string.ui_asking))
            AppReviewer.previewTags(this, cats) { found, err ->
                if (found == null) {
                    confirm(getString(R.string.ui_preview_failed), (err ?: "") + getString(R.string.ui_save_the_lines_anyway), getString(R.string.ui_save_anyway_2)) { save() }
                } else {
                    val text = if (found.isEmpty()) getString(R.string.ui_no_installed_app_would_be_caught)
                        else found.joinToString("\n") { it.first + "  (" + it.second.joinToString(", ") + ")" }
                    AlertDialog.Builder(this, dialogTheme)
                        .setTitle("Would catch ${found.size} app" + (if (found.size == 1) "" else "s"))
                        .setMessage(text)
                        .setPositiveButton(getString(R.string.ui_save_the_lines)) { _, _ -> save() }
                        .setNegativeButton(getString(R.string.ui_back_to_editing), null)
                        .display()
                }
            }
        }
        .setNeutralButton(getString(R.string.ui_save_without_preview)) { _, _ -> save() }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

/** Lines that clash, repeat or can never take effect, with the reason. */
internal fun MainActivity.showRuleChecks(s: Settings) {
    val notes = RuleText.conflicts(s.rules, s.schedules.isNotEmpty())
    val risks = RuleText.risks(s.rules, s.rules)
    val sb = StringBuilder()
    if (notes.isEmpty() && risks.isEmpty()) sb.append(getString(R.string.ui_no_clashes_found_among_line_s, (s.rules.size)))
    for (n in notes) sb.append(n.line).append("\n   ").append(n.text).append("\n\n")
    for (r in risks) sb.append("Careful: ").append(r.replace("`", "")).append("\n\n")
    showText(getString(R.string.ui_check_my_rules), sb.toString().trim())
}

/** "What applies to this app right now (or at a time I name)?" */
internal fun MainActivity.testRules(s: Settings) {
    val target = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        hint = getString(R.string.ui_instagram_instagram_reels_or_a_package)
        setPadding(dp(24), dp(14), dp(24), dp(6))
    }
    val at = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        hint = getString(R.string.ui_pretend_it_is_sat_16_00)
        setPadding(dp(24), dp(6), dp(24), dp(14))
    }
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(target); addView(at) }
    fun run(down: Boolean?) {
        val zone = java.time.ZoneId.systemDefault()
        val when_ = RuleText.parsePretend(at.text.toString(), Clock.now(), zone)
        if (when_ == null) { toast("Didn't understand that time. Try: sat 16:00"); return }
        val st = Store.get(this)
        showText("What applies", RuleText.explain(st, target.text.toString().trim(), when_, zone, down, UsageStore.snapshot(this, Clock.now())))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_test_an_app))
        .setView(box)
        .setPositiveButton(getString(R.string.ui_test)) { _, _ -> run(null) }
        .setNeutralButton(getString(R.string.ui_test_in_downtime)) { _, _ -> run(true) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

@Suppress("UNUSED_PARAMETER")

/** One command laid out as a row: a coloured action word over the command itself. */
internal fun MainActivity.ruleRow(rawLine: String, command: String, paused: Boolean): View {
    val s0 = Store.get(this)
    var state: Pair<String, Int> = "Paused" to cSecondary
    if (!paused) state = try { commandState(s0, command) } catch (e: Throwable) { "On" to cSecondary }
    val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    body.addView(label(command, 13f, if (paused) cSecondary else cLabel).apply { typeface = Typeface.MONOSPACE })
    try { Plain.describe(command) { appLabel(it) ?: it } } catch (e: Throwable) { null }?.let { body.addView(label(it, 12f, cSecondary)) }
    val stateView = label(state.first, 12f, state.second).apply { setPadding(dp(10), 0, 0, 0) }
    try {
        val waiting = s0.pending.firstOrNull { (it.change.kind == Change.RULE_REMOVE || it.change.kind == Change.RULE_PAUSE || it.change.kind == Change.RULE_ADD) && (it.change.value.trim() == command.trim() || it.change.value.trim() == rawLine.trim()) }
        if (waiting != null) {
            val verb = when (waiting.change.kind) { Change.RULE_REMOVE -> "removes"; Change.RULE_PAUSE -> "pauses"; else -> "starts" }
            val chipText = { "$verb in " + Engine.formatSeconds(((Engine.dueAt(s0, waiting) - Clock.now()) / 1000).coerceAtLeast(0)) }
            body.addView(label(chipText(), 12f, cOrange).apply { live.add(this to chipText) })
        }
    } catch (e: Throwable) { }
    try {
        val rl = (RuleText.parseLine(command, RuleText.buildDefs(s0.rules)) as? RuleText.Parsed.RuleLine)?.rule
        val lt = rl?.limitTarget
        if (rl != null && lt != null && rl.action == "limit" && !paused && rl.minutes > 0) {
            val used = UsageStore.snapshot(this, Clock.now())[lt.key] ?: 0L
            val frac = (used.toFloat() / (rl.minutes * 60_000f)).coerceIn(0f, 1f)
            body.addView(BarView(frac, if (frac >= 1f) cRed else if (frac >= 0.8f) cOrange else cGreen, cFill), LinearLayout.LayoutParams(match, dp(5)).apply { topMargin = dp(4) })
        }
    } catch (e: Throwable) { }
    return rowShell { ruleDialog(rawLine, command, paused) }.apply {
        addView(View(this@ruleRow).apply { background = fill(if (paused) cDisabled else state.second, 4, oval = true) },
            LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(10) })
        addView(grow(body))
        addView(stateView)
        swipeable(this,
            { applyEdit(if (paused) RuleText.Edit(listOf(command), listOf(rawLine)) else RuleText.Edit(listOf("# $rawLine"), listOf(rawLine))) },
            { confirm("Remove this rule?", command, "Remove") { applyEdit(RuleText.Edit(emptyList(), listOf(rawLine))) } })
    }
}

internal fun MainActivity.showTools(s: Settings) {
    val names = arrayOf(getString(R.string.ui_find_an_app), getString(R.string.ui_manual), getString(R.string.ui_test_an_app_or_category), getString(R.string.ui_check_my_rules))
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_rule_tools)).setItems(names) { _, i ->
        when (i) {
            0 -> searchApps(getString(R.string.ui_apps_on_this_phone)) { pkg -> appDetails(pkg) }
            1 -> showManual()
            2 -> testRules(s)
            else -> showRuleChecks(s)
        }
    }.setNegativeButton(getString(R.string.ui_close), null).display()
}

internal fun MainActivity.ruleDialog(rawLine: String, command: String, paused: Boolean) {
    val b = AlertDialog.Builder(this, dialogTheme).setTitle(command)
        .setPositiveButton(if (paused) getString(R.string.ui_bring_back) else getString(R.string.ui_pause)) { _, _ ->
            applyEdit(if (paused) RuleText.Edit(listOf(command), listOf(rawLine)) else RuleText.Edit(listOf("# $rawLine"), listOf(rawLine)))
        }
        .setNegativeButton("Remove") { _, _ -> confirm("Remove this rule?", command, "Remove") { applyEdit(RuleText.Edit(emptyList(), listOf(rawLine))) } }
        .setNeutralButton(getString(R.string.ui_edit)) { _, _ -> editRules(Store.get(this)) }
    b.display()
}

internal fun MainActivity.limitName(key: String): String =
    Limits.sectionLabel(key) ?: (Limits.packageOf(key)?.let { appLabel(it) ?: it } ?: key)

internal fun MainActivity.askLimit(key: String, name: String, current: Int) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        inputType = InputType.TYPE_CLASS_NUMBER
        hint = getString(R.string.ui_minutes_per_day)
        if (current > 0) setText(current.toString())
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    val b = AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_daily_limit, name))
        .setMessage(getString(R.string.ui_minutes_per_day_from_1_to) +
            (if (Limits.overriddenBySwitch(Store.get(this), key)) getString(R.string.ui_note_a_block_switch_is_already) else ""))
        .setView(et)
        .setPositiveButton(getString(R.string.ui_save)) { _, _ ->
            val m = et.text.toString().trim().toIntOrNull()
            if (m == null || m < 1) toast("Enter a number of minutes") else go(Change.limit(key, m))
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
    if (current > 0) b.setNeutralButton("Remove") { _, _ -> go(Change.limit(key, 0)) }
    b.display()
}

internal fun MainActivity.pickLimitSection(s: Settings) {
    val keys = Limits.sectionKeys.filter { it !in s.limits }
    if (keys.isEmpty()) { toast(getString(R.string.ui_every_section_already_has_a_limit)); return }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_limit_a_section))
        .setItems(keys.map { Limits.sectionLabel(it) ?: it }.toTypedArray()) { _, idx ->
            val key = keys[idx]
            val name = Limits.sectionLabel(key) ?: key
            if (Limits.overriddenBySwitch(s, key)) {
                AlertDialog.Builder(this, dialogTheme)
                    .setTitle(getString(R.string.ui_is_blocked_outright, name))
                    .setMessage(getString(R.string.ui_its_block_switch_is_on_so))
                    .setPositiveButton(getString(R.string.ui_turn_block_off_set_limit)) { _, _ ->
                        if (s.isOn(key)) go(Change.toggle(key, false))
                        askLimit(key, name, 0)
                    }
                    .setNeutralButton(getString(R.string.ui_set_limit_only)) { _, _ -> askLimit(key, name, 0) }
                    .setNegativeButton(getString(R.string.ui_cancel), null)
                    .display()
            } else askLimit(key, name, 0)
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.pickLimitApp(s: Settings) {
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val apps = packageManager.queryIntentActivities(i, 0)
        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
        .distinctBy { it.first }
        .filter { Limits.appKey(it.first) !in s.limits && it.first != packageName }
        .sortedBy { it.second.lowercase() }
    if (apps.isEmpty()) { toast(getString(R.string.ui_no_apps_to_add)); return }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_limit_an_app))
        .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> askLimit(Limits.appKey(apps[idx].first), apps[idx].second, 0) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.targetLabel(target: String): String =
    if (BlockSchedule.isFeature(target)) Features.label(target).removePrefix("Block ") else (appLabel(target) ?: target)

/** What a blocking schedule applies to: one of the Instagram / Snapchat switches, or any app. */
internal fun MainActivity.pickBlockTarget(s: Settings) {
    val keys = Features.blocks
    val items = keys.map { (if (it.startsWith("ig.")) "Instagram: " else "Snapchat: ") + targetLabel(it) } + "Another app…"
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_block_2))
        .setItems(items.toTypedArray()) { _, idx ->
            if (idx < keys.size) { bsTarget = keys[idx]; render() } else pickBlockApp()
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.pickBlockApp() {
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val apps = packageManager.queryIntentActivities(i, 0)
        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
        .distinctBy { it.first }
        .filter { it.first != packageName }
        .sortedBy { it.second.lowercase() }
    if (apps.isEmpty()) { toast(getString(R.string.ui_no_apps_found)); return }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_block_an_app_on_a_schedule))
        .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> bsTarget = apps[idx].first; render() }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.pickUserBlockApp(s: Settings) {
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val apps = packageManager.queryIntentActivities(i, 0)
        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
        .distinctBy { it.first }
        .filter { it.first !in s.userBlocked && it.first != packageName && it.first != Packages.INSTAGRAM && it.first != Packages.SNAPCHAT }
        .sortedBy { it.second.lowercase() }
    if (apps.isEmpty()) { toast(getString(R.string.ui_no_apps_to_add)); return }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_block_an_app))
        .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> go(Change.userBlock(apps[idx].first)) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.pickAiApp(s: Settings) {
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val apps = packageManager.queryIntentActivities(i, 0)
        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
        .distinctBy { it.first }
        .filter { it.first !in s.aiManual && it.first != packageName }
        .sortedBy { it.second.lowercase() }
    if (apps.isEmpty()) { toast(getString(R.string.ui_no_apps_to_add)); return }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_approve_an_app_yourself))
        .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> go(Change.aiAllow(apps[idx].first)) }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.pickApp(s: Settings) {
    val current = s.allowedPackages
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val apps = packageManager.queryIntentActivities(i, 0)
        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
        .distinctBy { it.first }
        .filter { it.first !in current && it.first != packageName }
        .sortedBy { it.second.lowercase() }
    if (apps.isEmpty()) { toast(getString(R.string.ui_no_apps_to_add)); return }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_allow_during_scheduled_downtime))
        .setItems(apps.map { it.second }.toTypedArray()) { _, idx ->
            val pkg = apps[idx].first
            go(Change.allow(pkg))
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

/** Picks a rule type, an app and the number it needs, then writes the command line. For the first weeks before the syntax is familiar. */
internal fun MainActivity.showRuleBuilder() {
    // The shared rule kinds (SUITE-SPEC §2) that apply to one app; Lock and No loosening are on Today and in the manual.
    val kinds = listOf(getString(R.string.ui_block_2), getString(R.string.ui_allow_during_downtime), getString(R.string.ui_limit_per_day), getString(R.string.ui_downtime_block_during_set_hours), getString(R.string.ui_ask_why_first), getString(R.string.ui_pause_before_opening), getString(R.string.ui_silence_notifications))
    AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_new_rule_2)).setItems(kinds.toTypedArray()) { _, k ->
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }.filter { it.first != packageName }.sortedBy { it.second.lowercase() }
        if (apps.isEmpty()) { toast(getString(R.string.ui_no_apps_found)); return@setItems }
        AlertDialog.Builder(this, dialogTheme).setTitle(kinds[k]).setItems(apps.map { it.second }.toTypedArray()) { _, a ->
            val pkg = apps[a].first
            fun finish(line: String) {
                val plain = Plain.describe(line) { appLabel(it) ?: it }
                confirm("Add this rule?", line + (if (plain != null) "\n\n" + plain else "") + "\n\nAdding a restriction applies instantly. Removing it later waits for your delay.", "Add") { applyEdit(RuleText.Edit(listOf(line), emptyList())) }
            }
            fun ask(title: String, hint: String, numeric: Boolean, make: (String) -> String?) {
                val et = EditText(this).apply {
                    setTextColor(cLabel); setHintTextColor(cSecondary); this.hint = hint
                    if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
                    setPadding(dp(24), dp(14), dp(24), dp(14))
                }
                AlertDialog.Builder(this, dialogTheme).setTitle(title).setView(et)
                    .setPositiveButton("Next") { _, _ -> val line = make(et.text.toString().trim()); if (line == null) toast("That doesn't look right") else finish(line) }
                    .setNegativeButton(getString(R.string.ui_cancel), null).display()
            }
            when (k) {
                0 -> finish("block $pkg")
                1 -> finish(getString(R.string.ui_allow_when_downtime, pkg))
                2 -> ask(getString(R.string.ui_minutes_per_day), "e.g. 30", true) { v -> v.toIntOrNull()?.takeIf { it in 1..1440 }?.let { getString(R.string.ui_limit_m, pkg, it) } }
                4 -> finish("intent $pkg")
                5 -> ask(getString(R.string.ui_seconds_to_wait_before_it_opens), "e.g. 15", true) { v -> v.toIntOrNull()?.takeIf { it in 1..600 }?.let { getString(R.string.ui_pause_s, pkg, it) } }
                6 -> finish("mute $pkg")
                else -> ask("Hours to block it", "e.g. 22:00-06:00", false) { v -> if (Regex("\\d{1,2}:\\d{2}-\\d{1,2}:\\d{2}").matches(v)) "block $pkg when $v" else null }
            }
        }.setNegativeButton(getString(R.string.ui_cancel), null).display()
    }.setNegativeButton(getString(R.string.ui_cancel), null).display()
}

