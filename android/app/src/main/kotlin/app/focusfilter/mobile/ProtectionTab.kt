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
        header("Checks")
        statusCard(if (bad == 0) "All checks pass" else "$bad open " + (if (bad == 1) "gap" else "gaps"),
            "Stopped $stops time" + (if (stops == 1) "" else "s") + " this week", if (bad == 0) cGreen else cOrange, "Details") { open("health") }
        if (s.protection && (!overlayOk || !usageOk)) footer("Turn on the items under Permissions. Until then your apps are covered.", cRed)
        if (s.protection && s.delaySeconds(Groups.GUARD) == 0L) footer("The Protection delay is none, so an unlock is instant and the guard is easy to get round. Set one under Delays.", cOrange)
        if (Watchdog.debuggingOn(this) && s.protection) footer("USB or wireless debugging is on, so a connected computer can remove this app. Turn it off in Developer options.", cOrange)
    }

    section("phone") {
        header("This device")
        val c = card()
        c.add(toggleRow(s, Features.GUARD))
        val granted = listOf(svc, overlayOk, usageOk).count { it }
        c.add(iconRow(R.drawable.ic_nav_protection, "Permissions", "Accessibility, overlay, usage (admin is optional)",
            if (granted == 3) "All on" else "$granted of 3", if (granted == 3) cGreen else cOrange, if (granted == 3) cGreen else cOrange) { open("permissions") })
        val owner = OwnerMode.isOwner(this)
        c.add(iconRow(R.drawable.ic_r_phone, "Device owner", "Blocks safe mode and factory reset", if (owner) "On" else "Off", if (owner) cGreen else cSecondary, if (owner) cGreen else cBlue) { open("owner") })
        val unlocked = s.unlocked(now)
        c.add(iconRow(R.drawable.ic_r_key, "Unlock for 10 minutes", "To change app settings",
            if (unlocked) Engine.formatSeconds((s.unlockUntil - now) / 1000) + " left" else null, cOrange) {
            if (unlocked) toast("Settings is unlocked.") else go(Change.unlock())
        })
    }

    section("browser") {
        header("Browsers")
        val b = card()
        val beat = ExtServer.beats.values.maxByOrNull { it.at }
        val age = beat?.let { (Clock.now() - it.at) / 1000 }
        b.add(iconRow(R.drawable.ic_r_web, "Browser extension",
            if (age == null) "Not heard from yet" else if (age <= 20) "Connected" else "Heard from " + Engine.formatSeconds(age) + " ago",
            if (age == null) "Pair" else "Paired", if (age == null) cBlue else cGreen, if (age == null) cBlue else cGreen) { open("ext") })
        val cur = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "require" && it.browserOnly }
        val curName = cur?.targets?.firstOrNull()?.pkg?.let { ExtGuard.knownFor(it)?.label ?: it }
        b.add(iconRow(R.drawable.ic_r_lock, "Only browser", if (curName != null) "Other browsers are blocked" else "Block every other browser", curName ?: "Choose") { showBrowserPicker() })
    }

    section("harder") {
        header("Making loosening harder")
        val m = card()
        m.add(iconRow(R.drawable.ic_r_clock, "Delays", "Set for each group of settings") { open("delays") })
    }

    section("partner") {
        header("Partner")
        val friend = s.friendKey.isNotEmpty()
        card().add(iconRow(R.drawable.ic_r_person, "Friend code", "A friend holds the code", if (friend) "On" else "Off", if (friend) cGreen else cSecondary) { open("friend") })
    }
}

internal fun MainActivity.screenDelays(s: Settings) {
    val now = Clock.now()
    header("How long loosening waits", help = "delays")
    val c = card()
    c.add(delayRow(s, Groups.RULES, "Rules (including limits)"))
    c.add(delayRow(s, Groups.GUARD, "Protection"))
    c.add(delayRow(s, Groups.SLEEP, "Scheduled downtime"))
    c.add(delayRow(s, Groups.AI, "Allowing blocked apps"))
    c.add(optionRow(s, Options.COOL_S))
}

internal fun MainActivity.screenHealth(s: Settings) {
    val now = Clock.now()
    val svc = Watchdog.isServiceEnabled(this)
    header("Reliability")
    val rel = Reliability.sorted(Reliability.checks(reliabilityFacts(s)))
    val relCard = card()
    relCard.add(rowShell {
        getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("relAll", !relAll()).apply(); render()
    }.apply {
        val okN = rel.count { it.ok }
        addView(RingView(okN, rel.size, if (rel.all { it.ok }) cGreen else cOrange, cFill, "$okN/${rel.size}", cLabel), LinearLayout.LayoutParams(dp(64), dp(64)).apply { rightMargin = dp(14) })
        addView(grow(label(Reliability.summary(rel), 17f, if (rel.all { it.ok }) cGreen else cOrange)))
        addView(label(if (relAll()) "Hide ok" else "Show all", 14f, cBlue))
    })
    for (ck in rel.filter { relAll() || !it.ok }) relCard.add(valueRow((if (ck.ok) "✓ " else "✗ ") + ck.name, ck.detail, if (ck.ok) cSecondary else cOrange) { if (ck.name == "Battery" && !ck.ok) requestBatteryUnrestricted() else if (ck.fixHint.isNotEmpty()) showText(ck.name, ck.detail + "\n\n" + ck.fixHint) })
    run {
        val gaps = AliveLog.recent(this, 7 * 24 * 3600_000L)
        relCard.add(valueRow("Times it wasn't running (7 days)", if (gaps.isEmpty()) "None" else "${gaps.size}: tap for the times", if (gaps.isEmpty()) cSecondary else cOrange) {
            showText("Not running", if (gaps.isEmpty()) "Focus Filter Suite has been running the whole time since it was last switched on." else gaps.reversed().joinToString("\n\n") { AliveLog.describe(it) })
        })
    }
    val streakCard = card()
    run {
        val st2 = Streaks.compute(ReportStore.loosened(this), ReportStore.first(this, now), java.time.LocalDate.now().toEpochDay())
        streakCard.add(valueRow("Days without loosening", "${st2.current} (best ${st2.best})", if (st2.current > 0) cGreen else cSecondary))
        streakCard.add(valueRow("Weekly report", "Open", cBlue) { showText("Your week", ReportStore.lines(this).joinToString("\n\n")) })
    }
    header("Ways around protection", help = "ways-around")
    val health = healthItems(s)
    val hc = card()
    for (h in health) hc.add(valueRow(h.label, if (h.ok) "OK" else if (h.optional) "Optional" else "Fix", if (h.ok) cGreen else if (h.optional) cSecondary else cOrange) {
        toast(if (h.ok) "${h.label}: fine" else h.advice)
    })
    header("Service")
    val status = card()
    status.add(valueRow("Accessibility service", if (svc) "On" else "Off", if (svc) cGreen else cRed) { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
    CrashLog.noteOf(this, "svc-ok")?.let { status.add(valueRow("Last check by the service", it.removeSuffix(" checking"), cSecondary)) }
    status.add(actionRow("Run the self-test") { runSelfTest() })
}

internal fun MainActivity.screenFriend(s: Settings) {
    val now = Clock.now()
    val fc = card()
    if (s.friendKey.isEmpty()) fc.add(valueRow("Friend code", "Off · set up", cBlue) { startFriendSetup() })
    else fc.add(valueRow("Friend code", "On: loosening needs a code from your friend", cGreen) {
        confirm("Remove the friend code?", "Removing it needs a code from your friend, and then waits for the delay.", "Remove") { go(Change.friendClear()) }
    })
    help("friend-code")

}

internal fun MainActivity.screenExt(s: Settings) {
    val now = Clock.now()
    val extCard = card()
    extCard.add(valueRow("Pairing token", "Tap to copy, then paste it into the extension", cBlue) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Focus Filter Suite pairing token", ExtServer.token(this)))
        toast("Copied. Paste it into the extension's Pixel pairing box.")
    })
    run {
        val nowE = Clock.now()
        if (ExtServer.beats.isEmpty()) extCard.add(valueRow("Heartbeat", if (ExtServer.port == 0) "Server not running (turn the accessibility service on)" else "None yet (port ${ExtServer.port})", cSecondary))
        for ((ch, b) in ExtServer.beats) {
            val age = (nowE - b.at) / 1000
            extCard.add(valueRow(when (ch) { "nightly" -> "Firefox Nightly"; "beta" -> "Firefox Beta"; "release" -> "Firefox"; "edge" -> "Microsoft Edge"; else -> "Chromium browser" }, (if (age <= 20) "connected" else "last seen " + Engine.formatSeconds(age) + " ago") + (if (!b.privateAllowed) " · NOT allowed in private windows" else "") + (if (b.extVersion.isNotEmpty()) " · v" + b.extVersion else ""), if (age <= 20 && b.privateAllowed) cGreen else cOrange))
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
    prot.add(valueRow("Display over other apps", if (overlayOk) "On" else "Needed", if (overlayOk) cGreen else cRed) {
        if (overlayOk) toast("Already on. It can't be switched off while Protection is on.") else LockState.openSettings(this, Need.OVERLAY)
    })
    prot.add(valueRow("Usage access", if (usageOk) "On" else "Needed", if (usageOk) cGreen else cRed) {
        if (usageOk) toast("Already on. It can't be switched off while Protection is on.") else LockState.openSettings(this, Need.USAGE)
    })
    val adminOn = AdminReceiver.isActive(this)
    prot.add(valueRow("Device administrator (optional)", if (adminOn) "On" else "Off", if (adminOn) cGreen else cSecondary) {
        if (adminOn) toast("Already on. Deactivating it is a protected page.") else startActivity(AdminReceiver.activateIntent(this))
    })
    help("protected-pages")
    if (!svc) footer("On Android 13+ the Accessibility switch can be greyed out: open this app's App info, tap ⋮, then Allow restricted settings.", cRed)
}

internal fun MainActivity.screenOwner(s: Settings) {
    val now = Clock.now()
    val ownerCard = card()
    val isOwner = OwnerMode.isOwner(this)
    ownerCard.add(valueRow("Device owner", if (isOwner) "Yes" else "No", if (isOwner) cGreen else cSecondary) {
        if (isOwner) toast("The app is the device owner.") else showOwnerSetup()
    })
    if (isOwner && Watchdog.debuggingOn(this)) ownerCard.add(valueRow("USB debugging is still on", "Turn it off now that device owner is set (tap to open Developer options)", cOrange) {
        try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Settings → System → Developer options.") }
    })
    if (isOwner) {
        ownerCard.add(toggleRow(s, Features.OWNER_LOCK, "Android itself refuses: safe mode, factory reset, USB debugging, changing the date, time or time zone, Force stop / Clear data (this app included), new users, switching users, work, clone and private profiles, changing default apps (launcher, keyboard, browser), unknown-source installs, and removing apps named by protect lines."))
        ownerCard.add(toggleRow(s, Features.OWNER_SUSPEND, "Blocked apps are suspended by Android and can't start, so there is no screen to get round. You see Android's \"app paused\" box instead of the block screen. System and essential apps are never suspended."))
        val canGive = !s.isOn(Features.OWNER_LOCK) && !s.isOn(Features.OWNER_SUSPEND)
        ownerCard.add(actionRow(if (canGive) "Give up device owner" else "Give up device owner (switch both off first; that waits for the Protection delay)") {
            if (!canGive) toast("Turn both switches off first. Turning them off waits for the delay.")
            else confirm("Give up device owner?", "Android's locks come off and the app is an ordinary app again. Getting it back needs the computer command again.", "Give up") {
                toast(if (OwnerMode.giveUp(this)) "Done" else "Couldn't give it up")
                render()
            }
        })
    } else {
        // A live checklist for the one-time computer step. The app can't see accounts, so that step is by hand.
        val unlockedNow = !s.protection || s.unlocked(now)
        ownerCard.add(valueRow("1. Unlock Settings", if (!s.protection) "Protection is off: nothing to unlock" else if (unlockedNow) "Unlocked for " + Engine.formatSeconds((s.unlockUntil - now) / 1000) else "Locked: tap to request (waits for the Protection delay, then 10 minutes)", if (unlockedNow) cGreen else cOrange) {
            if (!unlockedNow) go(Change.unlock()) else toast("Settings is unlocked. Do steps 2 to 5 before the window ends.")
        })
        val dbg = Watchdog.debuggingOn(this)
        ownerCard.add(valueRow("2. USB debugging", if (dbg) "On" else "Off: tap to open Developer options", if (dbg) cGreen else cOrange) {
            if (!unlockedNow) toast("Settings is locked. Request the unlock in step 1 first.")
            else try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Settings → System → Developer options (turn them on by tapping Build number 7 times).") }
        })
        val ticks = backupTicks().size
        ownerCard.add(valueRow("3. Save your data", if (backupDone()) "All ticked" else "$ticks of ${backupItems.size} ticked. Removing an account deletes data kept only on the phone (Google Fit history, chats). Tap to tick them off", if (backupDone()) cGreen else cOrange) { showBackupCheck() })
        val multi = multipleUsersOn()
        ownerCard.add(valueRow("4. Accounts and other users", if (multi) "Other users exist: remove them" else "Remove your Google account (the app can't check this). Tap to open accounts", if (multi) cOrange else cSecondary) {
            val openAccounts = { try { startActivity(Intent(AndroidSettings.ACTION_SYNC_SETTINGS)) } catch (e: Exception) { toast("Open Settings → Passwords & accounts.") } }
            if (backupDone()) openAccounts()
            else confirm("Data not saved yet", "You haven't ticked everything on the save list. Removing an account can delete health history, chats and other data kept only on this phone, and it can't be undone.", "Open accounts anyway") { openAccounts() }
        })
        val cmdLine = OwnerMode.setupCommand(this)
        ownerCard.add(valueRow("5. Run on a computer", "Tap to copy the command; plug in, allow debugging, paste it", cBlue) {
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("command", cmdLine))
            toast("Copied: $cmdLine")
        })
        ownerCard.add(actionRow("Send the command to my computer") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, cmdLine), "Send the command"))
        })
        ownerCard.add(valueRow("6. Check", "This card turns to Yes when it worked. Then add your accounts back and switch the lock on", cSecondary))
        ownerCard.add(actionRow("Full instructions") { showOwnerSetup() })
    }
    footer("Device owner is what apps like Andoff use to block safe mode, factory reset and uninstalling. It can only be set from a computer, and Android usually insists no accounts are on the phone at that moment. Two things to know first: with the lock on, factory reset and USB debugging are refused until you switch the lock off, which waits for the Protection delay; and only one app can be device owner, so this can't be used together with Andoff. This has not been tried on a real phone.", cOrange)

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
        .setTitle("Make this app the device owner")
        .setMessage("0. Save your data first. Removing an account deletes what is kept only on the phone, such as Google Fit history or chat backups that never finished. Use the Save your data list on this screen.\n" +
            "1. Remove your Google (and any other) accounts from the phone for now: Android refuses otherwise. You add them back afterwards.\n" +
            "2. Turn on Developer options and USB debugging, and plug the phone into a computer with adb.\n" +
            "3. Run:\n\n$cmd\n\n" +
            "4. Come back here: this row should say Yes. Add your accounts back, then switch the lock on.\n\n" +
            "Once the lock is on, USB debugging is refused until the lock is switched off (which waits for the delay), so finish everything you need adb for first. If Android says the device is already set up or has accounts, it will not work on this phone without a factory reset. I could not test this on Android 17.")
        .setPositiveButton("Copy command") { _, _ ->
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("command", cmd))
            toast("Copied")
        }
        .setNeutralButton("Save list") { _, _ -> showBackupCheck() }
        .setNegativeButton("Close", null)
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
        AlertDialog.Builder(this, dialogTheme).setTitle("No supported browser installed")
            .setMessage("Install one that can run the Focus Filter Suite extension: Firefox Nightly, Firefox, Firefox Beta or Microsoft Edge (Chrome on Android can't run extensions). Then come back here.")
            .setPositiveButton("OK", null).display()
        return
    }
    val s = Store.get(this)
    val current = RuleEffects.rulesOf(s.rules).filter { it.action == "require" && it.browserOnly }
    val currentPkg = current.firstOrNull()?.targets?.firstOrNull()?.pkg
    var picked = options.indexOfFirst { it.pkg == currentPkg }.coerceAtLeast(0)
    AlertDialog.Builder(this, dialogTheme)
        .setTitle("Only browser")
        .setSingleChoiceItems(options.map { it.label + if (it.chromium) "  (Chromium)" else "" }.toTypedArray(), picked) { _, i -> picked = i }
        .setPositiveButton("Use this browser") { _, _ ->
            val k = options[picked]
            val line = "require browser " + k.alias
            val removes = current.map { it.text }.filter { it != line }
            if (currentPkg == k.pkg && removes.isEmpty()) { toast("Already set"); return@setPositiveButton }
            applyEdit(RuleText.Edit(listOf(line), removes))
            if (!OwnerMode.isOwner(this)) toast("Links opened from other apps may still try another browser; they are blocked, not redirected. Device owner mode can make " + k.label + " the forced default.")
        }
        .setNeutralButton("Remove") { _, _ ->
            if (current.isEmpty()) toast("Nothing to remove") else applyEdit(RuleText.Edit(emptyList(), current.map { it.text }))
        }
        .setNegativeButton("Cancel", null)
        .display()
}

internal fun MainActivity.askFriendCode(partner: (() -> Unit)? = null, then: () -> Unit) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary); hint = "6-digit code"
        inputType = InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(android.text.InputFilter.LengthFilter(6))
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle("Friend code")
        .setMessage("This loosens something. Ask your friend for the 6-digit code from their authenticator app.")
        .setView(et)
        .setPositiveButton("Continue") { _, _ -> Store.setCode(et.text.toString().trim()); then() }
        .setNegativeButton("Cancel", null)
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
        .setNegativeButton("Cancel", null)
        .display()
}

internal fun MainActivity.startFriendSetup() {
    val secret = Totp.newSecret()
    val text = "Focus Filter Suite friend code key: $secret\n\nAdd it to an authenticator app (Google Authenticator, Aegis, 2FA…): choose 'enter a setup key', type 'time based'.\n(Or open this link on a phone with one: ${Totp.uri(secret)})"
    val dlg = AlertDialog.Builder(this, dialogTheme)
        .setTitle("Set up a friend code")
        .setMessage("1. Send this key to your friend now (Share), then do NOT add it to your own authenticator: this phone can't stop you, only you can.\n\n2. Tap Turn on. From then on, anything that loosens needs a code from your friend, as well as its delay.\n\n" + secret.chunked(4).joinToString(" "))
        .setPositiveButton("Turn on") { _, _ -> go(Change.friendSet(secret)) }
        .setNeutralButton("Share", null)
        .setNegativeButton("Cancel", null)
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
