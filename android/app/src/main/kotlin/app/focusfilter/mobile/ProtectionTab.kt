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

// The Protection tab: checks, this device, browsers, partner (friend code) and making loosening harder.
// These are extension functions on MainActivity, split out of it with no change in behaviour.

internal fun MainActivity.developerOptionsOn(): Boolean = try {
    AndroidSettings.Global.getInt(contentResolver, AndroidSettings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
} catch (e: Exception) { false }

internal fun MainActivity.multipleUsersOn(): Boolean = try {
    AndroidSettings.Global.getInt(contentResolver, "user_switcher_enabled", 0) == 1
} catch (e: Exception) { false }

// ---------------------------------------------------------------- Protection
internal fun MainActivity.healthItems(s: Settings) = Health.check(HealthInput(
    protectionOn = s.protection, accessibilityOn = Watchdog.isServiceEnabled(this), overlayGranted = LockState.overlayGranted(this),
    usageGranted = LockState.usageGranted(this), adminActive = AdminReceiver.isActive(this), debuggingOn = Watchdog.debuggingOn(this),
    developerOptionsOn = developerOptionsOn(), multipleUsers = multipleUsersOn(),
    freezeLockOn = Freeze.configured(s), protectionDelaySeconds = s.delaySeconds(Groups.GUARD)
))

internal fun MainActivity.pageProtection(s: Settings) {
    val now = Clock.now()
    val svc = Watchdog.isServiceEnabled(this)
    val overlayOk = LockState.overlayGranted(this)
    val usageOk = LockState.usageGranted(this)
    val adminOn = AdminReceiver.isActive(this)
    val bad = healthItems(s).count { !it.ok && !it.optional }
    val stops = try { AliveLog.recent(this, 7 * 24 * 3600_000L).size } catch (e: Throwable) { 0 }
    section("state") {
        header(getString(R.string.ui_checks))
        statusCard(if (bad == 0) "All checks pass" else "$bad open " + (if (bad == 1) "gap" else "gaps"),
            "Stopped $stops time" + (if (stops == 1) "" else "s") + " this week", if (bad == 0) cGreen else cOrange, "Details") { open("health") }
        if (s.protection && (!overlayOk || !usageOk)) footer(getString(R.string.ui_turn_on_the_items_under_permissions), cRed)
        if (s.protection && s.delaySeconds(Groups.GUARD) == 0L) footer("The Protection delay is none, so an unlock is instant and the guard is easy to get round. Set one under Delays.", cOrange)
        if (Watchdog.debuggingOn(this) && s.protection) footer(getString(R.string.ui_usb_or_wireless_debugging_is_on), cOrange)
    }

    section("phone") {
        header(getString(R.string.ui_this_device))
        val c = card()
        c.add(toggleRow(s, Features.GUARD))
        val granted = listOf(svc, overlayOk, usageOk).count { it }
        c.add(iconRow(R.drawable.ic_nav_protection, getString(R.string.ui_permissions), getString(R.string.ui_accessibility_overlay_usage_admin_is_optiona),
            if (granted == 3) "All on" else "$granted of 3", if (granted == 3) cGreen else cOrange, if (granted == 3) cGreen else cOrange) { open("permissions") })
        val owner = OwnerMode.isOwner(this)
        c.add(iconRow(R.drawable.ic_r_phone, getString(R.string.ui_device_owner), getString(R.string.ui_blocks_safe_mode_and_factory_reset), if (owner) getString(R.string.ui_on) else getString(R.string.ui_off), if (owner) cGreen else cSecondary, if (owner) cGreen else cBlue) { open("owner") })
        val unlocked = s.unlocked(now)
        c.add(iconRow(R.drawable.ic_r_key, getString(R.string.ui_unlock_for_10_minutes), getString(R.string.ui_to_change_app_settings),
            if (unlocked) Engine.formatSeconds((s.unlockUntil - now) / 1000) + " left" else null, cOrange) {
            if (unlocked) toast("Settings is unlocked.") else go(Change.unlock())
        })
    }

    section("browser") {
        header(getString(R.string.ui_browsers))
        val b = card()
        val beat = ExtServer.beats.values.maxByOrNull { it.at }
        val age = beat?.let { (Clock.now() - it.at) / 1000 }
        b.add(iconRow(R.drawable.ic_r_web, getString(R.string.ui_browser_extension),
            if (age == null) "Not heard from yet" else if (age <= 20) "Connected" else "Heard from " + Engine.formatSeconds(age) + " ago",
            if (age == null) "Pair" else "Paired", if (age == null) cBlue else cGreen, if (age == null) cBlue else cGreen) { open("ext") })
        val cur = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "require" && it.browserOnly }
        val curName = cur?.targets?.firstOrNull()?.pkg?.let { ExtGuard.knownFor(it)?.label ?: it }
        b.add(iconRow(R.drawable.ic_r_lock, "Only browser", if (curName != null) "Other browsers are blocked" else "Block every other browser", curName ?: "Choose") { showBrowserPicker() })
    }

    section("harder") {
        header(getString(R.string.ui_making_loosening_harder))
        val m = card()
        m.add(iconRow(R.drawable.ic_r_clock, getString(R.string.ui_delays), getString(R.string.ui_set_for_each_group_of_settings)) { open("delays") })
    }

    section("partner") {
        header(getString(R.string.ui_partner))
        val friend = s.friendKey.isNotEmpty()
        card().add(iconRow(R.drawable.ic_r_person, getString(R.string.ui_friend_code), getString(R.string.ui_a_friend_holds_the_code), if (friend) getString(R.string.ui_on) else getString(R.string.ui_off), if (friend) cGreen else cSecondary) { open("friend") })
    }
}

internal fun MainActivity.screenDelays(s: Settings) {
    val now = Clock.now()
    header(getString(R.string.ui_how_long_loosening_waits), help = "delays")
    val c = card()
    c.add(delayRow(s, Groups.RULES, getString(R.string.ui_rules_including_limits)))
    c.add(delayRow(s, Groups.GUARD, getString(R.string.ui_protection)))
    c.add(delayRow(s, Groups.SLEEP, getString(R.string.ui_scheduled_downtime)))
    c.add(delayRow(s, Groups.AI, getString(R.string.ui_allowing_blocked_apps)))
    c.add(optionRow(s, Options.COOL_S))
}

internal fun MainActivity.screenHealth(s: Settings) {
    val now = Clock.now()
    val svc = Watchdog.isServiceEnabled(this)
    header(getString(R.string.ui_reliability))
    val rel = Reliability.sorted(Reliability.checks(reliabilityFacts(s)))
    val relCard = card()
    relCard.add(rowShell {
        getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("relAll", !relAll()).apply(); render()
    }.apply {
        val okN = rel.count { it.ok }
        addView(RingView(okN, rel.size, if (rel.all { it.ok }) cGreen else cOrange, cFill, "$okN/${rel.size}", cLabel), LinearLayout.LayoutParams(dp(64), dp(64)).apply { rightMargin = dp(14) })
        addView(grow(label(Reliability.summary(rel), 17f, if (rel.all { it.ok }) cGreen else cOrange)))
        addView(label(if (relAll()) getString(R.string.ui_hide_ok) else getString(R.string.ui_show_all), 14f, cBlue))
    })
    for (ck in rel.filter { relAll() || !it.ok }) relCard.add(valueRow((if (ck.ok) "✓ " else "✗ ") + ck.name, ck.detail, if (ck.ok) cSecondary else cOrange) { if (ck.name == "Battery" && !ck.ok) requestBatteryUnrestricted() else if (ck.fixHint.isNotEmpty()) showText(ck.name, ck.detail + "\n\n" + ck.fixHint) })
    run {
        val gaps = AliveLog.recent(this, 7 * 24 * 3600_000L)
        relCard.add(valueRow(getString(R.string.ui_times_it_wasn_t_running_7), if (gaps.isEmpty()) getString(R.string.ui_none) else getString(R.string.ui_tap_for_the_times, (gaps.size)), if (gaps.isEmpty()) cSecondary else cOrange) {
            showText("Not running", if (gaps.isEmpty()) "Focus Filter Suite has been running the whole time since it was last switched on." else gaps.reversed().joinToString("\n\n") { AliveLog.describe(it) })
        })
    }
    val streakCard = card()
    run {
        val st2 = Streaks.compute(ReportStore.loosened(this), ReportStore.first(this, now), java.time.LocalDate.now().toEpochDay())
        streakCard.add(valueRow(getString(R.string.ui_days_without_loosening), getString(R.string.ui_best, (st2.current), (st2.best)), if (st2.current > 0) cGreen else cSecondary))
        streakCard.add(valueRow(getString(R.string.ui_weekly_report), getString(R.string.ui_open), cBlue) { showText(getString(R.string.ui_your_week), ReportStore.lines(this).joinToString("\n\n")) })
    }
    header(getString(R.string.ui_ways_around_protection), help = "ways-around")
    val health = healthItems(s)
    val hc = card()
    for (h in health) hc.add(valueRow(h.label, if (h.ok) getString(R.string.ui_ok) else if (h.optional) getString(R.string.ui_optional) else getString(R.string.ui_fix), if (h.ok) cGreen else if (h.optional) cSecondary else cOrange) {
        toast(if (h.ok) getString(R.string.ui_fine, (h.label)) else h.advice)
    })
    header(getString(R.string.ui_service))
    val status = card()
    status.add(valueRow("Accessibility service", if (svc) "On" else "Off", if (svc) cGreen else cRed) { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
    CrashLog.noteOf(this, "svc-ok")?.let { status.add(valueRow("Last check by the service", it.removeSuffix(" checking"), cSecondary)) }
    status.add(actionRow(getString(R.string.ui_run_the_self_test)) { runSelfTest() })
}

internal fun MainActivity.screenFriend(s: Settings) {
    val now = Clock.now()
    val fc = card()
    if (s.friendKey.isEmpty()) fc.add(valueRow(getString(R.string.ui_friend_code), getString(R.string.ui_off_set_up), cBlue) { startFriendSetup() })
    else fc.add(valueRow(getString(R.string.ui_friend_code), getString(R.string.ui_on_loosening_needs_a_code_from), cGreen) {
        confirm("Remove the friend code?", "Removing it needs a code from your friend, and then waits for the delay.", "Remove") { go(Change.friendClear()) }
    })
    help("friend-code")

}

internal fun MainActivity.screenExt(s: Settings) {
    val now = Clock.now()
    val extCard = card()
    extCard.add(valueRow(getString(R.string.ui_pairing_token), getString(R.string.ui_tap_to_copy_then_paste_it), cBlue) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Focus Filter Suite pairing token", ExtServer.token(this)))
        toast(getString(R.string.ui_copied_paste_it_into_the_extension))
    })
    run {
        val nowE = Clock.now()
        if (ExtServer.beats.isEmpty()) extCard.add(valueRow("Heartbeat", if (ExtServer.port == 0) "Server not running (turn the accessibility service on)" else "None yet (port ${ExtServer.port})", cSecondary))
        for ((ch, b) in ExtServer.beats) {
            val age = (nowE - b.at) / 1000
            extCard.add(valueRow(when (ch) { "nightly" -> getString(R.string.ui_firefox_nightly); "beta" -> getString(R.string.ui_firefox_beta); "release" -> getString(R.string.ui_firefox); "edge" -> getString(R.string.ui_microsoft_edge); else -> getString(R.string.ui_chromium_browser) }, (if (age <= 20) "connected" else getString(R.string.ui_last_seen) + Engine.formatSeconds(age) + " ago") + (if (!b.privateAllowed) getString(R.string.ui_not_allowed_in_private_windows) else "") + (if (b.extVersion.isNotEmpty()) " · v" + b.extVersion else ""), if (age <= 20 && b.privateAllowed) cGreen else cOrange))
        }
        val ca = ExtServer.committedAt(this)
        extCard.add(valueRow("Extension rules kept for reinstalls", if (ca == 0L) "None yet" else "Saved " + SleepSchedule.formatClock(ca, nowE) + (if (ExtServer.hasPending(this)) " · a looser copy is waiting out the delay" else ""), cSecondary))
    }
    run {
        val cur = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "require" && it.browserOnly }
        val curName = cur?.targets?.firstOrNull()?.pkg?.let { ExtGuard.knownFor(it)?.label ?: it }
        extCard.add(valueRow("Only browser", if (curName != null) "$curName: every other browser, and web pages inside other apps, are blocked" else "None chosen: tap to pick one", if (curName != null) cGreen else cBlue) { showBrowserPicker() })
    }
    help("browsers")

}

internal fun MainActivity.screenPermissions(s: Settings) {
    val now = Clock.now()
    val svc = Watchdog.isServiceEnabled(this)
    val prot = card()
    prot.add(valueRow("Accessibility service", if (svc) "On" else "Off", if (svc) cGreen else cRed) { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
    val overlayOk = LockState.overlayGranted(this)
    val usageOk = LockState.usageGranted(this)
    prot.add(valueRow(getString(R.string.ui_display_over_other_apps), if (overlayOk) getString(R.string.ui_on) else getString(R.string.ui_needed), if (overlayOk) cGreen else cRed) {
        if (overlayOk) toast(getString(R.string.ui_already_on_it_can_t_be)) else LockState.openSettings(this, Need.OVERLAY)
    })
    prot.add(valueRow(getString(R.string.ui_usage_access), if (usageOk) getString(R.string.ui_on) else getString(R.string.ui_needed), if (usageOk) cGreen else cRed) {
        if (usageOk) toast(getString(R.string.ui_already_on_it_can_t_be)) else LockState.openSettings(this, Need.USAGE)
    })
    val adminOn = AdminReceiver.isActive(this)
    prot.add(valueRow(getString(R.string.ui_device_administrator_optional), if (adminOn) getString(R.string.ui_on) else getString(R.string.ui_off), if (adminOn) cGreen else cSecondary) {
        if (adminOn) toast(getString(R.string.ui_already_on_deactivating_it_is_a)) else startActivity(AdminReceiver.activateIntent(this))
    })
    help("protected-pages")
    if (!svc) footer(getString(R.string.ui_on_android_13_the_accessibility_switch), cRed)
}

internal fun MainActivity.screenOwner(s: Settings) {
    val now = Clock.now()
    val ownerCard = card()
    val isOwner = OwnerMode.isOwner(this)
    ownerCard.add(valueRow(getString(R.string.ui_device_owner), if (isOwner) getString(R.string.ui_yes) else getString(R.string.ui_no), if (isOwner) cGreen else cSecondary) {
        if (isOwner) toast(getString(R.string.ui_the_app_is_the_device_owner)) else showOwnerSetup()
    })
    if (isOwner && Watchdog.debuggingOn(this)) ownerCard.add(valueRow(getString(R.string.ui_usb_debugging_is_still_on), getString(R.string.ui_turn_it_off_now_that_device), cOrange) {
        try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Settings → System → Developer options.") }
    })
    if (isOwner) {
        ownerCard.add(toggleRow(s, Features.OWNER_LOCK, getString(R.string.ui_android_itself_refuses_safe_mode_factory)))
        ownerCard.add(toggleRow(s, Features.OWNER_SUSPEND, getString(R.string.ui_blocked_apps_are_suspended_by_android)))
        val canGive = !s.isOn(Features.OWNER_LOCK) && !s.isOn(Features.OWNER_SUSPEND)
        ownerCard.add(actionRow(if (canGive) getString(R.string.ui_give_up_device_owner) else getString(R.string.ui_give_up_device_owner_switch_both)) {
            if (!canGive) toast(getString(R.string.ui_turn_both_switches_off_first_turning))
            else confirm(getString(R.string.ui_give_up_device_owner_2), getString(R.string.ui_android_s_locks_come_off_and), getString(R.string.ui_give_up)) {
                toast(if (OwnerMode.giveUp(this)) getString(R.string.ui_done) else getString(R.string.ui_couldn_t_give_it_up))
                render()
            }
        })
    } else {
        // A live checklist for the one-time computer step. The app can't see accounts, so that step is by hand.
        val unlockedNow = !s.protection || s.unlocked(now)
        ownerCard.add(valueRow(getString(R.string.ui_1_unlock_settings), if (!s.protection) getString(R.string.ui_protection_is_off_nothing_to_unlock) else if (unlockedNow) getString(R.string.ui_unlocked_for) + Engine.formatSeconds((s.unlockUntil - now) / 1000) else getString(R.string.ui_locked_tap_to_request_waits_for), if (unlockedNow) cGreen else cOrange) {
            if (!unlockedNow) go(Change.unlock()) else toast("Settings is unlocked. Do steps 2 to 5 before the window ends.")
        })
        val dbg = Watchdog.debuggingOn(this)
        ownerCard.add(valueRow(getString(R.string.ui_2_usb_debugging), if (dbg) getString(R.string.ui_on) else getString(R.string.ui_off_tap_to_open_developer_options), if (dbg) cGreen else cOrange) {
            if (!unlockedNow) toast(getString(R.string.ui_settings_is_locked_request_the_unlock))
            else try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Settings → System → Developer options (turn them on by tapping Build number 7 times).") }
        })
        val ticks = backupTicks().size
        ownerCard.add(valueRow(getString(R.string.ui_3_save_your_data), if (backupDone()) getString(R.string.ui_all_ticked) else getString(R.string.ui_of_ticked_removing_an_account_deletes, ticks, (backupItems.size)), if (backupDone()) cGreen else cOrange) { showBackupCheck() })
        val multi = multipleUsersOn()
        ownerCard.add(valueRow(getString(R.string.ui_4_accounts_and_other_users), if (multi) getString(R.string.ui_other_users_exist_remove_them) else getString(R.string.ui_remove_your_google_account_the_app), if (multi) cOrange else cSecondary) {
            val openAccounts = { try { startActivity(Intent(AndroidSettings.ACTION_SYNC_SETTINGS)) } catch (e: Exception) { toast("Open Settings → Passwords & accounts.") } }
            if (backupDone()) openAccounts()
            else confirm(getString(R.string.ui_data_not_saved_yet), getString(R.string.ui_you_haven_t_ticked_everything_on), getString(R.string.ui_open_accounts_anyway)) { openAccounts() }
        })
        val cmdLine = OwnerMode.setupCommand(this)
        ownerCard.add(valueRow(getString(R.string.ui_5_run_on_a_computer), getString(R.string.ui_tap_to_copy_the_command_plug), cBlue) {
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("command", cmdLine))
            toast("Copied: $cmdLine")
        })
        ownerCard.add(actionRow(getString(R.string.ui_send_the_command_to_my_computer)) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, cmdLine), "Send the command"))
        })
        ownerCard.add(valueRow(getString(R.string.ui_6_check), getString(R.string.ui_this_card_turns_to_yes_when), cSecondary))
        ownerCard.add(actionRow(getString(R.string.ui_full_instructions)) { showOwnerSetup() })
    }
    footer(getString(R.string.ui_device_owner_is_what_apps_like), cOrange)

}

/** The Accessibility disclosure, laid out in parts. The words are the ones in [ACCESSIBILITY_TEXT]. */
internal fun MainActivity.accessibilityCards() {
    fun words(t: String) = label(t, 15f).apply { setPadding(dp(16), dp(14), dp(16), dp(14)); setLineSpacing(dp(3).toFloat(), 1f) }
    val parts = ACCESSIBILITY_TEXT.split("\n\n")
    card().add(words(parts.first()))
    for (part in parts.drop(1)) {
        val lines = part.split("\n")
        if (lines.first().startsWith("It uses this")) {
            header(lines.first().removeSuffix(":"))
            val c = card()
            lines.drop(1).forEach { l ->
                c.add(rowShell().apply {
                    addView(label("•", 18f, cBlue, true).apply { setPadding(0, 0, dp(12), 0) })
                    addView(grow(label(l.removePrefix("•").trim().replaceFirstChar { it.uppercase() }, 14f)))
                })
            }
        } else {
            when {
                part.startsWith("What the Accessibility") -> header("Your privacy")
                part.startsWith("When it finds") -> header("What happens")
                part.startsWith("The service stays") -> header("Off until you turn it on")
            }
            card().add(words(part))
        }
    }
}

internal fun MainActivity.showOwnerSetup() {
    val cmd = OwnerMode.setupCommand(this)
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_make_this_app_the_device_owner))
        .setMessage(getString(R.string.ui_0_save_your_data_first_removing) +
            getString(R.string.ui_1_remove_your_google_and_any) +
            getString(R.string.ui_2_turn_on_developer_options_and) +
            getString(R.string.ui_3_run, cmd) +
            getString(R.string.ui_4_come_back_here_this_row) +
            getString(R.string.ui_once_the_lock_is_on_usb))
        .setPositiveButton(getString(R.string.ui_copy_command)) { _, _ ->
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("command", cmd))
            toast(getString(R.string.ui_copied_2))
        }
        .setNeutralButton(getString(R.string.ui_save_list)) { _, _ -> showBackupCheck() }
        .setNegativeButton(getString(R.string.ui_close), null)
        .display()
}

/** Browsers on the supported list that are installed right now. */
internal fun MainActivity.installedKnownBrowsers(): List<ExtGuard.Known> {
    val have: Set<String> = try {
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://www.example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.toSet()
    } catch (e: Exception) { emptySet() }
    return ExtGuard.known.filter { it.pkg in have }
}

/** Choose the one browser that may open web pages. Changing it from another one waits for the commands delay, like any loosening. */
internal fun MainActivity.showBrowserPicker() {
    val options = installedKnownBrowsers()
    if (options.isEmpty()) {
        AlertDialog.Builder(this, dialogTheme).setTitle(getString(R.string.ui_no_supported_browser_installed))
            .setMessage(getString(R.string.ui_install_one_that_can_run_the))
            .setPositiveButton(getString(R.string.ui_ok), null).display()
        return
    }
    val s = Store.get(this)
    val current = RuleEffects.rulesOf(s.rules).filter { it.action == "require" && it.browserOnly }
    val currentPkg = current.firstOrNull()?.targets?.firstOrNull()?.pkg
    var picked = options.indexOfFirst { it.pkg == currentPkg }.coerceAtLeast(0)
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_only_browser))
        .setSingleChoiceItems(options.map { it.label + if (it.chromium) "  (Chromium)" else "" }.toTypedArray(), picked) { _, i -> picked = i }
        .setPositiveButton(getString(R.string.ui_use_this_browser)) { _, _ ->
            val k = options[picked]
            val line = getString(R.string.ui_require_browser) + k.alias
            val removes = current.map { it.text }.filter { it != line }
            if (currentPkg == k.pkg && removes.isEmpty()) { toast("Already set"); return@setPositiveButton }
            applyEdit(RuleText.Edit(listOf(line), removes))
            if (!OwnerMode.isOwner(this)) toast(getString(R.string.ui_links_opened_from_other_apps_may) + k.label + getString(R.string.ui_the_forced_default))
        }
        .setNeutralButton(getString(R.string.ui_remove)) { _, _ ->
            if (current.isEmpty()) toast("Nothing to remove") else applyEdit(RuleText.Edit(emptyList(), current.map { it.text }))
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.askFriendCode(partner: (() -> Unit)? = null, then: () -> Unit) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary); hint = getString(R.string.ui_6_digit_code)
        inputType = InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(android.text.InputFilter.LengthFilter(6))
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_friend_code))
        .setMessage(getString(R.string.ui_this_loosens_something_ask_your_friend))
        .setView(et)
        .setPositiveButton(getString(R.string.ui_continue)) { _, _ -> Store.setCode(et.text.toString().trim()); then() }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .apply { if (partner != null) setNeutralButton(R.string.partner_ask_later) { _, _ -> partner() } }
        .display()
}

/** The partner's code for a change waiting for them: on this phone ([pendingId]) or another device's request ([requestId]). */
internal fun MainActivity.askPartnerApproval(title: String, pendingId: String?, requestId: String?) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary); hint = getString(R.string.partner_code_hint)
        inputType = InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(android.text.InputFilter.LengthFilter(6))
        setPadding(dp(24), dp(14), dp(24), dp(14))
        contentDescription = getString(R.string.partner_code_hint)
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(R.string.partner_approve_title)
        .setMessage(getString(R.string.partner_approve_body, title))
        .setView(et)
        .setPositiveButton(R.string.partner_approve) { _, _ ->
            val code = et.text.toString().trim()
            if (pendingId != null) report(Store.approveWithCode(this, pendingId, code))
            else if (requestId != null) toast(GistSync.approveOther(this, requestId, code))
            render()
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.startFriendSetup() {
    val secret = Totp.newSecret()
    val text = getString(R.string.ui_focus_filter_suite_friend_code_key, secret, (Totp.uri(secret)))
    val dlg = AlertDialog.Builder(this, dialogTheme)
        .setTitle(getString(R.string.ui_set_up_a_friend_code))
        .setMessage(getString(R.string.ui_1_send_this_key_to_your) + secret.chunked(4).joinToString(" "))
        .setPositiveButton("Turn on") { _, _ -> go(Change.friendSet(secret)) }
        .setNeutralButton(getString(R.string.ui_share), null)
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .create()
    dlg.display()
    dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send the key to your friend"))
    }
}

internal fun MainActivity.reliabilityFacts(s: Settings): Reliability.Facts {
    val now = Clock.now()
    val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
    fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    val last = GuardService.lastEvalEpoch
    val locOk = has(Manifest.permission.ACCESS_FINE_LOCATION) && (Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
    val needsNotif = s.rules.any { it.trimStart().startsWith("mute", ignoreCase = true) } || s.isOn(Features.PAUSE_MEDIA)
    val backup = Store.lastBackupAt(this)
    val extPkgs = try { RuleEffects.rulesOf(s.rules).filter { it.action == "require" }.flatMap { r -> r.targets.orEmpty().map { it.pkg } } } catch (e: Throwable) { emptyList() }
    return Reliability.Facts(
        accessibilityOn = Watchdog.isServiceEnabled(this) && GuardService.instance != null,
        overlayAllowed = LockState.overlayGranted(this),
        batteryUnrestricted = pm.isIgnoringBatteryOptimizations(packageName),
        notificationAccess = MediaEnforcer.hasAccess(this), needsNotificationAccess = needsNotif,
        locationNeeded = PlaceProbe.placeNeeded(s), locationOk = locOk,
        calendarNeeded = PlaceProbe.calendarNeeded(s), calendarOk = has(Manifest.permission.READ_CALENDAR),
        bluetoothNeeded = PlaceProbe.bluetoothNeeded(s), bluetoothOk = Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT),
        lastTickAgeMs = if (last == 0L) -1L else now - last,
        crashesRecent = if (CrashLog.last(this) == null) 0 else 1,
        clockTrusted = Clock.lastMovedAt == 0L,
        deviceOwner = OwnerMode.isOwner(this),
        lastBackupAgeMs = if (backup == 0L) -1L else now - backup,
        selfTestPassed = null,
        extRequired = extPkgs.isNotEmpty(),
        extOk = extPkgs.all { ExtServer.refreshInstalled(this); ExtGuard.ok(ExtServer.beats, it, now, now, ExtServer.installed) }
    )
}

/** Asks for "Unrestricted" battery with Android's own prompt, so it works even when the App info page is locked by `protect`. */
internal fun MainActivity.requestBatteryUnrestricted() {
    try {
        startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
    } catch (e: Exception) {
        try { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) { toast("Couldn't open the battery settings") }
    }
}
