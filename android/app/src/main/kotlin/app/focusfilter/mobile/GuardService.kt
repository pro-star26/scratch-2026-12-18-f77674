package app.focusfilter.mobile

import app.focusfilter.core.aiReady
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import app.focusfilter.core.DefaultRules
import app.focusfilter.core.Engine
import app.focusfilter.core.Features
import app.focusfilter.core.Options
import app.focusfilter.core.Limits
import app.focusfilter.core.GuardPolicy
import app.focusfilter.core.Lockdown
import app.focusfilter.core.NodeView
import app.focusfilter.core.Need
import app.focusfilter.core.Groups
import app.focusfilter.core.Packages
import app.focusfilter.core.BlockSchedule
import app.focusfilter.core.Policy
import app.focusfilter.core.PublicStories
import app.focusfilter.core.RuleEffects
import app.focusfilter.core.RuleEngine
import app.focusfilter.core.SleepSchedule
import app.focusfilter.core.Verdict

/**
 * Watches which app and screen is in front and enforces, in this order:
 *   1. self-protection (bounces away from Settings pages that could switch this app off),
 *   2. downtime and whole-app blocks (decided from the package name alone),
 *   3. per-section rules inside Instagram / Snapchat (decided from the screen's contents).
 * "Blocking" means drawing the block screen over the app and, shortly after, sending the
 * user somewhere safe (a different tab, or the home screen).
 */
class GuardService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var overlay: BlockOverlay
    private lateinit var cover: RegionCover
    private lateinit var dim: DimOverlay
    private var dimTestUntil = 0L
    private var lastRealPkg: String? = null
    private var lastRealAt = 0L

    /**
     * Screens that belong to the app that opened them: the share sheet, the file picker, permission and Google sign-in
     * sheets. While an app that is allowed was in front a moment ago, these are allowed too, so sharing a link from an
     * allowed browser during downtime works. When that app was not allowed, they are blocked like any other app.
     */
    private var openDmUntil = 0L
    private var lastOpenDmTry = 0L

    private var consecutiveHits = 0
    private var lastActionAt = 0L
    private var pinnedPkg: String? = null
    private var lastEventPkg: String? = null
    /** The window class of the last window change (a custom tab shows up as one), and the app it belongs to. */
    private var lastWinPkg: String? = null
    private var lastWinClass: String? = null
    private var browserSet: Set<String> = emptySet()
    private var browserSetAt = 0L
    private var suppressHitsUntil = 0L
    private var wasDowntime = false
    private var mediaCheck = false
    private var lastCountAt = 0L
    private var pkgReceiver: BroadcastReceiver? = null
    private var unreadableCount = 0
    private var exemptCache: Set<String> = emptySet()
    private var exemptCachedAt = 0L

    private val evalRunnable = Runnable { evaluate() }

    companion object {
        @Volatile
        var instance: GuardService? = null
            private set

        /** When the service last finished a check (epoch ms); 0 until it has run. */
        @Volatile
        var lastEvalEpoch = 0L

        /** The same on the monotonic clock (counts sleep), for the health check; 0 until it has run. */
        @Volatile
        var lastEvalElapsed = 0L

        private const val POLL_WHILE_BLOCKED_MS = 1000L
        private const val IDLE_TICK_MS = 30_000L
        private const val WATCH_TICK_MS = 2_000L
        private const val HELPER_FOLLOW_MS = 3 * 60_000L
        private const val OPEN_DM_MS = 6_000L
        private const val OPEN_DM_TICK_MS = 400L
        private const val COVER_TICK_MS = 250L
        private const val STORY_TICK_MS = 400L
        private const val UNREADABLE_RETRY_MS = 600L
        private const val MAX_UNREADABLE_RETRIES = 25
        private const val ACTION_COOLDOWN_MS = 900L
        private const val COUNT_CAP_MS = 5_000L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Nothing here may throw: a crash while connecting is exactly what makes Android give up on the service.
        try { CrashLog.install(this) } catch (e: Throwable) { }
        try { AliveLog.up(this) } catch (e: Throwable) { noteProblem("connect", e) }
        try { ExtServer.start(this) } catch (e: Throwable) { noteProblem("connect", e) }
        try { connectInner() } catch (e: Throwable) { noteProblem("connect", e) }
        scheduleEval(0)
        handler.removeCallbacks(warnTick); handler.postDelayed(warnTick, 5_000L)
    }

    /** The 10 m and 1 m warnings (SUITE-SPEC §10), looked at every 15 seconds while the service runs. */
    private val warnTick: Runnable = object : Runnable {
        override fun run() {
            try { WarningNotifier.check(this@GuardService) } catch (e: Throwable) { noteProblem("warn", e) }
            if (instance === this@GuardService) handler.postDelayed(this, 15_000L)
        }
    }

    private fun connectInner() {
        overlay = BlockOverlay(this, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
            val leaving = blockPkg
            performGlobalAction(GLOBAL_ACTION_HOME)
            BlockLog.addWalkAway(this)
            stopBlockedProcess(leaving)
        }
        cover = RegionCover(this, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        dim = DimOverlay(this, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        try { Watchdog.ensureRepeating(this) } catch (e: Throwable) { noteProblem("connect", e) }
        try { Watchdog.clearNotification(this) } catch (e: Throwable) { }
        LockService.ensure(this)
        registerInstallWatcher()
    }

    /**
     * The screen came on, or the health check found the checks had stopped: throw away whatever look was booked
     * (it may have been lost) and look now.
     */
    fun wake() {
        handler.post {
            try {
                handler.removeCallbacks(evalRunnable)
                evalDueAt = Long.MAX_VALUE
                scheduleEval(0)
            } catch (e: Throwable) { noteProblem("wake", e) }
        }
    }

    /** Re-check evaluation soon (called when a background app review finishes). */
    fun poke() {
        handler.post { scheduleEval(0) }
    }

    /** A newly installed app is reviewed straight away, before it is ever opened. */
    private fun registerInstallWatcher() {
        if (pkgReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                if (i.action == Intent.ACTION_PACKAGE_REMOVED) {
                    try {
                        val gone = i.data?.schemeSpecificPart
                        if (gone != null) Store.pruneUninstalled(this@GuardService) { it != gone }
                    } catch (e: Throwable) { noteProblem("install", e) }
                    return
                }
                try {
                    AppReviewer.reviewAsync(this@GuardService)
                    AppReviewer.tagAsync(this@GuardService)
                } catch (e: Throwable) { noteProblem("install", e) }
            }
        }
        val f = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package") }
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
            pkgReceiver = r
        } catch (e: Exception) {
            // the periodic check still catches new apps
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try { handleEvent(event) } catch (e: Throwable) { noteProblem("event", e) }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // Remember which app the window belongs to: some apps (the Snapchat camera, for one) are
                // briefly unreadable, and the name alone is enough to enforce downtime and whole-app blocks.
                val ep = event.packageName?.toString()
                if (ep != null && ep != packageName) lastEventPkg = ep
                if (ep != null) { lastWinPkg = ep; lastWinClass = event.className?.toString() }
                scheduleEval(20)
            }
            else -> scheduleEval(60) // content changes arrive in bursts; the earliest look in a burst wins
        }
    }

    override fun onInterrupt() {
        // nothing to interrupt
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        lastEvalElapsed = 0L
        try { onUnbindInner() } catch (e: Throwable) { noteProblem("unbind", e) }
        return super.onUnbind(intent)
    }

    private fun onUnbindInner() {
        AliveLog.down(this)
        ExtServer.stop()
        pkgReceiver?.let { try { unregisterReceiver(it) } catch (e: Exception) { } }
        pkgReceiver = null
        handler.removeCallbacksAndMessages(null)
        evalDueAt = Long.MAX_VALUE
        if (::overlay.isInitialized) overlay.hide()
        if (::cover.isInitialized) cover.hide()
        if (::dim.isInitialized) dim.hide()
        Watchdog.notifyStopped(this)
        LockService.ensure(this)
    }

    /** Lets the Extra dim test show the see-through layer for [ms], whichever way Extra dim is done. */
    fun dimTest(ms: Long) {
        dimTestUntil = android.os.SystemClock.elapsedRealtime() + ms
        scheduleEval(0)
        handler.postDelayed({ scheduleEval(0) }, ms + 300L)
    }

    /** When the next look is due (uptime ms), or Long.MAX_VALUE if none is waiting. */
    private var evalDueAt = Long.MAX_VALUE

    /**
     * The earliest requested look wins. The old version restarted the wait on every event, so a playing video
     * (which never stops sending content events) pushed the look back until the next tick, and a Reels screen
     * played for a second or two before it was blocked. Now a burst of events costs at most one look per delay.
     */
    /** Looks again now (used when the extension's heartbeat arrives, so a waiting block screen lifts at once). */
    fun nudge() { handler.post { scheduleEval(0) } }

    private fun scheduleEval(delayMs: Long) {
        val nowUp = android.os.SystemClock.uptimeMillis()
        val due = nowUp + delayMs
        // A look that was due more than a couple of seconds ago and never ran (the phone slept, or its callback was lost)
        // must not block new ones, or checks could stop until the phone restarts.
        if (evalDueAt <= due && evalDueAt >= nowUp - 2_000L) return
        handler.removeCallbacks(evalRunnable)
        evalDueAt = due
        handler.postDelayed(evalRunnable, delayMs)
    }

    // ---------------------------------------------------------------- evaluation

    private fun evaluate() {
        try { GistSync.tick(this) } catch (e: Throwable) { }
        evalDueAt = Long.MAX_VALUE
        var nextIn = IDLE_TICK_MS
        try {
            nextIn = evaluateInner()
            lastEvalEpoch = Clock.now()
            lastEvalElapsed = android.os.SystemClock.elapsedRealtime()
            AliveLog.stamp(this)
            // A sign of life for the Status screen: if this time is old, the service isn't running its checks.
            val up = android.os.SystemClock.elapsedRealtime()
            if (up - lastOkNoteAt > 20_000L) { lastOkNoteAt = up; CrashLog.note(this, "svc-ok", "checking") }
        } catch (e: Throwable) {
            // Never let one odd screen crash the service, but do keep what went wrong where the Status screen can show it.
            noteProblem("eval", e)
        }
        scheduleEval(nextIn)
    }

    private var lastOkNoteAt = 0L

    private fun noteProblem(name: String, e: Throwable) {
        try { CrashLog.note(this, "svc-$name", (e.javaClass.simpleName + ": " + (e.message ?: "")).take(200)) } catch (x: Throwable) { }
    }

    /** Runs a side job (screen dimming, music control) so that if it fails it can't stop blocking from working. */
    private fun guard(name: String, f: () -> Unit) {
        try { f() } catch (e: Throwable) { noteProblem(name, e) }
    }

    /** Returns how long to wait before looking again. */
    private fun evaluateInner(): Long {
        val now = Clock.now()
        OwnerMode.sync(this)
        // A section whose blocking schedule is open counts as switched on, for everything below.
        val stored = Store.get(this)
        PlaceProbe.update(this, stored)
        val base = BlockSchedule.effective(stored, now)
        val usageNow: Map<String, Long> = try { if (stored.rules.isEmpty()) emptyMap() else UsageStore.snapshot(this, now) } catch (e: Throwable) { emptyMap() }
        // If the commands can't be applied for some reason, the switches, schedules and downtime still are.
        val s = try { RuleEffects.effective(base, now, usage = usageNow) } catch (e: Throwable) { noteProblem("rules", e); base }
        val rootInfo: AccessibilityNodeInfo? = rootInActiveWindow
        val pkg = rootInfo?.packageName?.toString()

        // Time since the last look, for daily limits (capped, so a gap while nothing was watched can't add up).
        val dt = if (lastCountAt == 0L) 0L else (now - lastCountAt).coerceIn(0L, COUNT_CAP_MS)
        lastCountAt = now

        val untilChange = SleepSchedule.msUntilNextChange(s.schedules, now)
        // Downtime dims the screen (if switched on) and puts it back afterwards.
        val schedActive = SleepSchedule.status(s.schedules.filter { !SleepSchedule.isOneOff(it) }, now).active || (try { RuleEffects.downtimeNow(s, now) } catch (e: Throwable) { noteProblem("rules", e); false })
        val nowActive = SleepSchedule.status(s.schedules.filter { SleepSchedule.isOneOff(it) }, now).active
        val downtimeNow = schedActive || nowActive
        if (downtimeNow && !wasDowntime) mediaCheck = true
        wasDowntime = downtimeNow
        // Each screen option is its own switch and follows it at once, during a scheduled or a started downtime.
        val inDowntime = schedActive || nowActive
        // Bedtime wind-down: in the minutes before a scheduled downtime starts, the screen starts to calm down.
        val wdMin = Options.value(s, Options.WD_MIN)
        val windDown = !inDowntime && wdMin > 0 && untilChange != null && untilChange <= wdMin * 60_000L
        val wdExtra = windDown && Options.value(s, Options.WD_EXTRA) == 1
        val level = Options.level(Options.value(s, if (inDowntime) Options.DT_BRIGHT else Options.WD_BRIGHT))
        guard("screen") { DisplayDim.sync(this, (inDowntime && s.isOn(Features.DIM_BRIGHT)) || windDown, (inDowntime && s.isOn(Features.DIM_EXTRA)) || wdExtra, inDowntime && s.isOn(Features.DIM_NIGHT), level) }
        // Extra dim: Android's own when this app may switch it on, otherwise a see-through layer, so the option always works.
        val wantExtra = (inDowntime && s.isOn(Features.DIM_EXTRA)) || wdExtra || android.os.SystemClock.elapsedRealtime() < dimTestUntil
        // The real Extra dim can't be read back on newer Android, so the dark layer is always drawn too: lighter when the real one has been set.
        guard("dim") { dim.set(wantExtra, if (DisplayDim.canWriteSecure(this)) 110 else 184) }
        guard("screen") { DisplayDim.syncMono(this, (s.isOn(Features.MONO_SCHEDULED) && schedActive) || (s.isOn(Features.MONO_NOW) && nowActive) || (windDown && Options.value(s, Options.WD_MONO) == 1)) }
        // Music or video already playing when a downtime or blocking schedule starts, or started again from the notification shade.
        guard("media") { MediaEnforcer.sweep(this, s, now) }
        guard("pip") { sweepPip(s, now) }
        val untilBlock = BlockSchedule.msUntilNextChange(s, now)
        val untilAny = listOfNotNull(untilChange, untilBlock).minOrNull()
        var idle = minOf(IDLE_TICK_MS, untilAny?.plus(250) ?: IDLE_TICK_MS).coerceAtLeast(500L)
        // While something is being enforced, look again every couple of seconds, so a missed event can't
        // leave an app open for half a minute.
        if (SleepSchedule.status(s.schedules, now).active || s.isOn(Features.IG_APP) || s.isOn(Features.SC_APP) || s.limits.isNotEmpty() || s.rules.isNotEmpty()) idle = minOf(idle, WATCH_TICK_MS)

        if (rootInfo == null) {
            cover.hide()
            // The screen can't be read right now (an app is still opening, or hides its contents).
            // Whole-app and downtime rules only need the app's name, so use the one from the last window event.
            val name = lastEventPkg
            unreadableCount++
            if (name != null && packageLevelBlock(name, s, now)) return POLL_WHILE_BLOCKED_MS
            if (pinnedPkg == null) overlay.hide()
            return if (unreadableCount < MAX_UNREADABLE_RETRIES) UNREADABLE_RETRY_MS else idle
        }
        unreadableCount = 0
        if (pkg == null) { cover.hide(); return if (overlay.isShown) POLL_WHILE_BLOCKED_MS else idle }
        val root = AndroidNode(rootInfo)
        blockPkg = pkg
        ExtServer.noteForeground(pkg, now)

        // Permissions Protection depends on (Display over other apps, Usage access). The accessibility service
        // itself is running here, so it is not part of this list.
        val missing = if (Lockdown.active(s, now)) LockState.missing(this) - Need.ACCESSIBILITY else emptySet()

        // 1. Self-protection: pages that uninstall or force-stop this app, change the clock, or open developer options.
        val words = SystemWords.get(this)
        val winClass = if (lastWinPkg == pkg) lastWinClass else null
        if (GuardPolicy.shouldBounce(pkg, root, s, now, getString(R.string.app_name), AdminReceiver.isActive(this), MediaEnforcer.hasAccess(this), batteryUnrestricted(), words, winClass)) {
            val wait = Engine.formatSeconds(s.delaySeconds(Groups.GUARD))
            blockAndStay(
                getString(R.string.ui_protected_page),
                getString(R.string.ui_settings_for_focus_filter_suite_are, wait)
            )
            return POLL_WHILE_BLOCKED_MS
        }

        // 1a. Apps kept installed by a `protect` command: their uninstall screens are locked.
        if (s.rules.isNotEmpty()) {
            val keep = RuleEffects.protectedPackages(s).filter { it != packageName }
            if (keep.isNotEmpty() && (pkg in GuardPolicy.protectedPackages || pkg in GuardPolicy.storePackages || pkg in GuardPolicy.dialogPackages)) {
                val hit = GuardPolicy.shouldBounceProtected(pkg, root, keep.map { appName(it) }, words, winClass)
                if (hit != null) {
                    val wait = Engine.formatSeconds(s.delaySeconds(Groups.GUARD))
                    BlockLog.add(this, pkg, "Protected: $hit", "A protect rule locks uninstalling $hit.")
                    blockAndStay(getString(R.string.ui_is_protected, hit), getString(R.string.ui_a_protect_rule_keeps_installed_so, hit, wait))
                    return POLL_WHILE_BLOCKED_MS
                }
            }
        }

        // 1b. Lockdown: a permission was switched off, so only Settings, calls, the launcher and this app work.
        if (missing.isNotEmpty() && Lockdown.shouldCover(
                missing, pkg, LockState.exemptPackages(this) + GuardPolicy.protectedPackages, emptySet(), 0L, now,
                LockState.callActive(this)
            )) {
            blockAndStay(Lockdown.title(missing), Lockdown.message(missing))
            return POLL_WHILE_BLOCKED_MS
        }

        // Downtime has just begun: stop whatever is playing unless the app in front is one that is allowed.
        if (mediaCheck) {
            mediaCheck = false
            if (s.isOn(Features.PAUSE_MEDIA) && (isSystemExempt(pkg) || Policy.forPackage(pkg, s, now, false).let { it != Verdict.Allow && !(it is Verdict.Intent && IntentSessions.active(this, pkg, now)) })) MediaGuard.pause(this)
        }

        // 2. Downtime / whole-app blocks
        if (packageLevelBlock(pkg, s, now)) return POLL_WHILE_BLOCKED_MS

        // 2-web. Web pages shown inside other apps, while `require browser …` is on.
        if (webContentBlock(pkg, root, s, now)) return POLL_WHILE_BLOCKED_MS

        // 2a. Instagram just came to the front: open it on Messages instead of the home feed (for a few seconds, until the tap lands).
        if (pkg != "com.android.systemui" && pkg != packageName) {
            if (pkg != lastRealPkg && pkg == Packages.INSTAGRAM && s.isOn(Features.IG_OPEN_DM)) openDmUntil = now + OPEN_DM_MS
            if (!app.focusfilter.core.Pickers.isPicker(pkg)) { lastRealPkg = pkg; lastRealAt = now }
        }
        if (pkg == Packages.INSTAGRAM && openDmUntil > now) {
            if (!s.isOn(Features.IG_OPEN_DM)) openDmUntil = 0L
            else {
                idle = minOf(idle, OPEN_DM_TICK_MS)
                if (now - lastOpenDmTry >= OPEN_DM_TICK_MS) {
                    lastOpenDmTry = now
                    val target = RuleEngine.find(root, DefaultRules.instagramMessagesMatchers()) as? AndroidNode
                    if (target?.raw?.clickSelfOrAncestor() == true) {
                        openDmUntil = 0L; suppressHitsUntil = now + 800L
                        CrashLog.note(this, "igdm", "Instagram opened on Messages")
                    }
                }
            }
        } else if (openDmUntil != 0L) {
            // The window ran out (or Instagram was left) without a tap landing.
            openDmUntil = 0L
            CrashLog.note(this, "igdm", "couldn't find Messages in Instagram (the tab names may have changed)")
        }

        // Instagram / Snapchat on screen: time towards "has this block stopped matching?"
        if (pkg in app.focusfilter.core.RuleHealth.featuresByPackage) RuleHealthStore.seen(this, pkg, dt, s)
        // The app is on screen and not blocked: that counts towards its daily limit, if it has one.
        if (s.limits.isNotEmpty()) {
            if (Limits.appKey(pkg) in s.limits) UsageStore.add(this, Limits.appKey(pkg), dt, now)
            // Time in an app counts towards each category the AI check has put it in (limit "games" 1h, usage "games" over 1h).
            if (s.rules.isNotEmpty()) for (tag in AppReviewer.mergedTags(this, s)[pkg].orEmpty()) {
                val k = Limits.catKey(tag)
                if (k in s.limits) UsageStore.add(this, k, dt, now)
            }
        }

        // 2b. Public part of the Snapchat Stories page: cover just that, leave the friends' row usable.
        val wantCover = pkg == Packages.SNAPCHAT && s.isOn(Features.SC_PUBLIC) && !s.isOn(Features.SC_STORIES) && !s.isOn(Features.SC_APP)
        if (wantCover) {
            // A suggested story can follow a friend's on its own with no event to react to, so keep looking.
            idle = minOf(idle, STORY_TICK_MS)
            val region = PublicStories.region(root)
            if (region != null) {
                cover.show(region.left, region.top, region.right, region.bottom, getString(R.string.ui_public_stories_are_blocked_friends_stories))
            } else cover.hide()
        } else cover.hide()

        // 3. Sections inside Instagram / Snapchat
        if (pkg in DefaultRules.watchedPackages) {
            var hit = RuleEngine.evaluate(pkg, root, { s.isOn(it) })
            if (hit == null && wantCover && PublicStories.strangerStoryOpen(root)) hit = app.focusfilter.core.Hit(Features.SC_PUBLIC, pkg)
            var limitHit = false
            if (hit == null && s.limits.isNotEmpty()) {
                // A section that has a daily limit: count the time it is on screen, block it once the limit is used up.
                val seen = RuleEngine.evaluate(pkg, root, { it in s.limits })
                if (seen != null) {
                    if (Limits.exceeded(s, UsageStore.snapshot(this, now), seen.feature)) {
                        hit = seen
                        limitHit = true
                    } else if (now >= suppressHitsUntil) {
                        UsageStore.add(this, seen.feature, dt, now)
                    }
                }
            }
            // An `intent` line for a section (intent instagram/reels): ask what you're here for before it opens.
            if (hit == null && now >= suppressHitsUntil && s.rules.any { it.trimStart().startsWith("intent", ignoreCase = true) }) {
                val zone = java.time.ZoneId.systemDefault()
                val sec = RuleEngine.evaluate(pkg, root, { f -> RuleEffects.sectionIntentRule(s, pkg, f, now, zone) != null })
                if (sec != null) {
                    val key = pkg + "/" + sec.feature
                    if (!IntentSessions.active(this, key, now)) {
                        val rule = RuleEffects.sectionIntentRule(s, pkg, sec.feature, now, zone) ?: ""
                        val label = Features.label(sec.feature).removePrefix(getString(R.string.ui_block_3))
                        pinnedPkg = pkg
                        overlay.showIntent(
                            if (IntentSessions.justEnded(this, key, now)) getString(R.string.ui_your_time_in_is_up, label) else getString(R.string.ui_before_you_open, label),
                            rule, IntentSessions.PURPOSES, IntentSessions.MINUTES
                        ) { purpose, minutes -> IntentSessions.start(this, key, purpose, minutes) }
                        return POLL_WHILE_BLOCKED_MS
                    }
                }
            }
            if (hit != null && now >= suppressHitsUntil) {
                RuleHealthStore.hit(this, hit.feature, now)
                consecutiveHits++
                pinnedPkg = pkg
                val label = if (hit.feature == Features.SC_PUBLIC) "Stories from people you haven't added" else Features.label(hit.feature).removePrefix("Block ")
                if (limitHit) {
                    overlay.show(
                        getString(R.string.ui_daily_limit_reached),
                        getString(R.string.ui_you_ve_used_your_min_of, (s.limits[hit.feature]), (Limits.sectionLabel(hit.feature) ?: label)),
                        listOf(Pair(getString(R.string.ui_continue), { continueFromBlock() }))
                    )
                } else {
                    val cause = app.focusfilter.core.Why.section(s, pkg, hit.feature, now, usage = if (s.limits.isEmpty()) emptyMap() else UsageStore.snapshot(this, now))
                    BlockLog.add(this, pkg, "$label is blocked", cause)
                    overlay.show(getString(R.string.ui_is_blocked, label), cause, listOf(Pair(getString(R.string.ui_continue), { continueFromBlock() })))
                }
                if (s.isOn(Features.PAUSE_MEDIA)) MediaGuard.pause(this)
                // Move to a safe tab behind the block screen (once). The block screen stays until you choose.
                if (consecutiveHits == 1 && now - lastActionAt >= ACTION_COOLDOWN_MS) {
                    lastActionAt = now
                    tryEscape(pkg, root, s)
                }
                return POLL_WHILE_BLOCKED_MS
            }
        }

        // Nothing to block. A section block screen stays up until you tap Continue or Go to home screen.
        consecutiveHits = 0
        if (cover.isShown) idle = minOf(idle, COVER_TICK_MS)
        if (pinnedPkg != null && pinnedPkg == pkg && overlay.isShown) return POLL_WHILE_BLOCKED_MS
        pinnedPkg = null
        overlay.hide()
        return idle
    }

    /** Downtime and whole-app blocks, decided from the app's name alone. True when the block screen was shown. */
    private var lastPipAt = 0L
    private val splitSeen = HashMap<String, Long>()
    /**
     * A blocked app can keep playing in a small picture-in-picture window (YouTube does this when you go Home
     * from a Short), which the block screen never covers. Find such windows, pause what they play and bring the
     * app back full screen so the block screen takes over.
     */
    private fun sweepPip(s: app.focusfilter.core.Settings, now: Long) {
        if (android.os.Build.VERSION.SDK_INT < 26) return
        // Every display, not just the phone's own: a blocked app moved to a connected screen (desktop mode, casting) or a
        // freeform window is otherwise never the focused window, so the normal check wouldn't see it.
        val ws = if (android.os.Build.VERSION.SDK_INT >= 30) {
            try { val all = windowsOnAllDisplays; (0 until all.size()).flatMap { all.valueAt(it) } } catch (e: Throwable) { windows }
        } else windows
        if (ws.isNullOrEmpty()) return
        // An app in the other half of a split screen isn't the focused window, so the normal check doesn't see it. It counts
        // once it has stayed there for a couple of seconds (an app that is just leaving the screen doesn't).
        val appWindows = ws.count { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode }
        val nowEl = android.os.SystemClock.elapsedRealtime()
        val activePkg = ws.firstOrNull { it.isActive }?.root?.packageName?.toString()
        val splitNow = if (appWindows < 2) emptySet() else ws.filter { !it.isInPictureInPictureMode && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && !it.isActive }
            .mapNotNull { it.root?.packageName?.toString() }.toSet()
        splitSeen.keys.retainAll(splitNow)
        for (w in ws) {
            val pip = w.isInPictureInPictureMode
            val split = !pip && appWindows >= 2 && w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && !w.isActive
            if (!pip && !split) continue
            val pkg = w.root?.packageName?.toString() ?: continue
            if (split) {
                if (pkg == activePkg) continue
                val since = splitSeen.getOrPut(pkg) { nowEl }
                if (nowEl - since < 2_000L) continue
            }
            if (isSystemExempt(pkg) || pkg == packageName) continue
            val reviewable = s.isOn(Features.AI) && AppReviewer.isReviewable(this, pkg)
            val v = Policy.forPackage(pkg, s, now, false, reviewable = reviewable,
                firstInstall = if (reviewable) AppReviewer.firstInstall(this, pkg) else 0L,
                usage = if (s.limits.isEmpty()) emptyMap() else UsageStore.snapshot(this, now),
                tags = if (s.rules.isEmpty() || RuleEffects.categories(s.rules).isEmpty()) emptyMap() else AppReviewer.mergedTags(this, s),
                blockable = pkg in s.userBlocked && AppReviewer.isReviewable(this, pkg))
            if (v == Verdict.Allow || (v is Verdict.Intent && IntentSessions.active(this, pkg, now))) continue
            MediaEnforcer.silence(this, pkg)
            MediaGuard.pause(this)
            val t = android.os.SystemClock.elapsedRealtime()
            if (t - lastPipAt < 3_000L) return
            lastPipAt = t
            BlockLog.add(this, pkg, appName(pkg) + " is blocked", (if (split) "It was open in one half of a split screen, so it was brought to the front to show the block screen." else "It was playing in a small window (picture-in-picture), so it was paused and brought back to full screen to show the block screen."))
            try {
                packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            } catch (e: Exception) {
                CrashLog.note(this, "svc-pip", "couldn't reopen $pkg: " + e.message)
            }
        }
    }

    private fun packageLevelBlock(pkg: String, s: app.focusfilter.core.Settings, now: Long): Boolean {
        // A helper screen (share sheet, file picker) follows the allowed app that opened it.
        if (app.focusfilter.core.Pickers.isPicker(pkg) && lastRealPkg != null && now - lastRealAt < HELPER_FOLLOW_MS) return false
        val blocked = packageLevelBlockInner(pkg, s, now)
        if (blocked && s.isOn(Features.PAUSE_MEDIA)) MediaGuard.pause(this)
        return blocked
    }

    /**
     * Once you have left a blocked app with the block screen's button, its process is stopped, so it can't keep running
     * in the background. Android only lets this app stop background processes, so it is tried twice, after the app has
     * left the screen. An app that is playing music through its own foreground service is not stopped by this; that is
     * what the pause in "Music and video" is for. It never closes an app under you or reopens one.
     */
    private fun stopBlockedProcess(pkg: String?) {
        if (pkg == null || pkg == packageName || isSystemExempt(pkg)) return
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        for (delay in longArrayOf(600L, 2_500L)) handler.postDelayed({
            try { am.killBackgroundProcesses(pkg) } catch (e: Throwable) { noteProblem("stop", e) }
        }, delay)
    }

    /** Apps that open web links (what Android lists for an http link), cached for a minute. */
    private fun isBrowserApp(pkg: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - browserSetAt > 60_000L || browserSet.isEmpty()) {
            browserSet = try {
                val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://www.example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
                packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.toSet() + app.focusfilter.core.ExtGuard.known.map { it.pkg }
            } catch (e: Throwable) { app.focusfilter.core.ExtGuard.known.map { it.pkg }.toSet() }
            browserSetAt = now
        }
        return pkg in browserSet
    }

    private fun allowedBrowserNames(s: app.focusfilter.core.Settings): String {
        val names = try { RuleEffects.rulesOf(s.rules).filter { it.action == "require" && it.browserOnly }.flatMap { r -> r.targets.orEmpty().map { appName(it.pkg) } }.distinct() } catch (e: Throwable) { emptyList() }
        return if (names.isEmpty()) getString(R.string.ui_the_browser_you_chose) else names.joinToString(" or ")
    }

    /**
     * Web pages shown inside another app (a web view, or a custom tab) while a `require browser` line is on: they never
     * pass through the extension, so they are blocked. Browsers themselves are handled by the package check above.
     */
    private fun webContentBlock(pkg: String, root: NodeView, s: app.focusfilter.core.Settings, now: Long): Boolean {
        if (s.rules.isEmpty() || isSystemExempt(pkg) || !s.rules.any { it.trimStart().startsWith("require browser", ignoreCase = true) }) return false
        val eff = try { RuleEffects.forApp(s, pkg, now, java.time.ZoneId.systemDefault(), emptyMap(), emptyList()) } catch (e: Throwable) { null } ?: return false
        val tab = lastWinPkg == pkg && app.focusfilter.core.ExtGuard.isWebClass(lastWinClass)
        val hit = when {
            eff.browserLock -> !isBrowserApp(pkg) && (tab || app.focusfilter.core.ExtGuard.hasWebView(root))
            eff.requireExt -> tab // a custom tab of the allowed browser doesn't run the extension
            else -> false
        }
        if (!hit) return false
        val only = allowedBrowserNames(s)
        BlockLog.add(this, pkg, "Web page inside " + appName(pkg), "A require browser line allows web pages only in $only.")
        blockAndStay(getString(R.string.ui_web_pages_open_in, only), appName(pkg) + getString(R.string.ui_is_showing_a_web_page_inside, only))
        return true
    }

    private fun packageLevelBlockInner(pkg: String, s: app.focusfilter.core.Settings, now: Long): Boolean {
        // An opened app that the AI check hasn't tagged yet gets tagged in the background.
        if (s.rules.isNotEmpty() && s.aiReady && RuleEffects.categories(s.rules).isNotEmpty() && AppReviewer.isReviewable(this, pkg) && pkg !in AppReviewer.tags(this)) {
            AppReviewer.tagAsync(this, setOf(pkg))
        }
        // `require extension …` / `require browser …`: the browser is only usable while the extension's heartbeat says it is running,
        // and with `require browser`, no other browser is usable at all.
        if (s.rules.isNotEmpty() && !isSystemExempt(pkg) && s.rules.any { it.trimStart().startsWith("require", ignoreCase = true) }) {
            val eff = try { RuleEffects.forApp(s, pkg, now, java.time.ZoneId.systemDefault(), emptyMap(), emptyList()) } catch (e: Throwable) { null }
            if (eff?.requireExt == true) ExtServer.refreshInstalled(this)
            if (eff?.requireExt == true && !ExtServer.allowedOrFixing(pkg, now)) {
                val b = ExtServer.beats[app.focusfilter.core.ExtGuard.channelFor(pkg) ?: ""]
                val chromium = app.focusfilter.core.ExtGuard.knownFor(pkg)?.chromium == true
                if (!app.focusfilter.core.ExtGuard.isProtected(pkg)) {
                    BlockLog.add(this, pkg, appName(pkg) + " can't be checked", "Only Firefox and Edge can run the extension check on this phone.")
                    blockAndStay(getString(R.string.ext_unprotected_title, appName(pkg)), getString(R.string.ext_unprotected_body, appName(pkg)))
                    return true
                }
                val twins = app.focusfilter.core.ExtGuard.sharesHeartbeatWith(pkg, ExtServer.installed)
                if (twins.isNotEmpty()) {
                    val others = twins.joinToString(" and ") { appName(it) }
                    BlockLog.add(this, pkg, appName(pkg) + " can't be told apart", "$others is installed too and its extension sounds the same.")
                    blockAndStay(getString(R.string.ext_twin_title, appName(pkg)), getString(R.string.ext_twin_body, others, appName(pkg)))
                    return true
                }
                val ageNote = if (b != null) " Last heard from it " + ((now - b.at) / 1000).coerceAtLeast(0) + " s ago." else " It has not been heard from since this app started."
                val where = if (chromium) getString(R.string.ui_extensions_in) + appName(pkg) + " settings" else getString(R.string.ui_firefox_add_ons)
                val priv = if (chromium) getString(R.string.ui_allow_it_in_private_tabs) else getString(R.string.ui_turn_on_run_in_private_windows)
                BlockLog.add(this, pkg, appName(pkg) + " needs the extension", "A require line keeps " + appName(pkg) + " blocked until the Focus Filter Suite extension is running in it." + ageNote)
                blockAndStay(
                    appName(pkg) + getString(R.string.ui_needs_the_extension),
                    if (b != null && !b.privateAllowed) "The Focus Filter Suite extension is running, but it isn't allowed in private tabs. In $where, open Focus Filter Suite and $priv.\n\nThis clears by itself a few seconds after it's fixed. Opening it again gives you a minute inside to fix it (once every 10 minutes)."
                    else getString(R.string.ui_the_focus_filter_suite_extension_isn) + appName(pkg) + getString(R.string.ui_it_may_be_turned_off_removed, where)
                )
                return true
            }
            if (eff?.browserLock == true && isBrowserApp(pkg)) {
                val only = allowedBrowserNames(s)
                BlockLog.add(this, pkg, appName(pkg) + " can't open web pages", "A require browser line allows only $only to open web pages.")
                blockAndStay(appName(pkg) + getString(R.string.ui_is_blocked_2), getString(R.string.ui_web_pages_only_open_in_to, only) + appName(pkg) + getString(R.string.ui_as_a_browser_change_the_require))
                return true
            }
        }
        val reviewable = s.isOn(Features.AI) && AppReviewer.isReviewable(this, pkg)
        val first = if (reviewable) AppReviewer.firstInstall(this, pkg) else 0L
        when (val v = Policy.forPackage(pkg, s, now, isSystemExempt(pkg), reviewable = reviewable, firstInstall = first,
            usage = if (s.limits.isEmpty()) emptyMap() else UsageStore.snapshot(this, now),
            tags = if (s.rules.isEmpty() || RuleEffects.categories(s.rules).isEmpty()) emptyMap() else AppReviewer.mergedTags(this, s),
            blockable = pkg in s.userBlocked && AppReviewer.isReviewable(this, pkg))) {
            is Verdict.AiBlock -> {
                val name = appName(pkg)
                if (v.pending) {
                    AppReviewer.reviewAsync(this, setOf(pkg))
                    blockAndStay(
                        getString(R.string.ui_checking, name),
                        if (!s.aiReady) getString(R.string.ui_is_new_add_your_api_key, name)
                        else getString(R.string.ui_focus_filter_suite_is_checking_whether, name)
                    )
                } else if (pkg in s.userBlocked) {
                    blockAndStay(getString(R.string.ui_is_blocked, name), getString(R.string.ui_you_blocked_it_yourself_to_use))
                } else {
                    val why = AppReviewer.reason(this, pkg)
                    blockAndStay("$name is blocked", (if (why != null) "$why. " else "It didn't fit your rules. ") + "To use it, ask to allow it in Focus Filter Suite; that waits for your delay.")
                }
                return true
            }
            is Verdict.RuleBlock -> {
                val name = appName(pkg)
                if (v.aiCheck) {
                    blockAndStay(getString(R.string.ui_is_blocked, name), getString(R.string.ui_your_ai_check_found_it_is, (v.why)))
                } else {
                    blockAndStay(getString(R.string.ui_is_blocked, name), getString(R.string.ui_blocked_by_your_rule, (v.why)))
                }
                return true
            }
            is Verdict.LimitReached -> {
                blockAndStay(getString(R.string.ui_daily_limit_reached), getString(R.string.ui_you_ve_used_your_min_of, (v.minutes), (appName(pkg))))
                return true
            }
            is Verdict.Downtime -> {
                val msg = when {
                    v.indefinite -> getString(R.string.ui_your_schedules_cover_the_whole_clock)
                    v.until != null -> "Everything is paused until ${SleepSchedule.formatClock(v.until, now)} (in ${SleepSchedule.formatDuration(v.until - now)})."
                    else -> getString(R.string.ui_everything_is_paused)
                }
                // The app and package are named so a page that is blocked by mistake can be reported exactly.
                val cause = app.focusfilter.core.Why.downtime(s, now, usage = if (s.limits.isEmpty()) emptyMap() else UsageStore.snapshot(this, now))
                val inHint = try { "\n\nTo use " + appName(pkg) + " during downtime, allow it under \"Allowed during scheduled downtime\" in Focus Filter Suite; that waits " + Engine.formatSeconds(Engine.delaySecondsFor(s, app.focusfilter.core.Change.allow(pkg))) + "." } catch (e: Throwable) { "" }
                blockAndStay(getString(R.string.ui_downtime), msg + (if (cause.isNotBlank()) getString(R.string.ui_because_of, cause) else "") + inHint + "\n\n" + appName(pkg) + " (" + pkg + ")", until = if (v.indefinite) null else v.until)
                return true
            }
            is Verdict.Scheduled -> {
                blockAndStay(appName(pkg) + " is blocked", (if (v.until != null) "A blocking schedule covers it until ${SleepSchedule.formatClock(v.until, now)}." else "A blocking schedule covers it.") + app.focusfilter.core.Why.scheduled(s, pkg, now).let { if (it.isBlank()) "" else "\n\n$it" }, until = v.until)
                return true
            }
            is Verdict.BlockApp -> {
                blockAndStay(appName(pkg) + getString(R.string.ui_is_blocked_2), getString(R.string.ui_you_switched_on_block_the_whole) + appName(pkg) + getString(R.string.ui_in_focus_filter_suite))
                return true
            }
            is Verdict.Intent -> {
                // An `intent` command: the app opens for a timed session once you say what it is for.
                if (IntentSessions.active(this, pkg, now)) return false
                val name = appName(pkg)
                if (v.waitSeconds > 0) {
                    // A `pause` command: wait, then the app opens for a while.
                    val head = if (IntentSessions.justEnded(this, pkg, now)) getString(R.string.ui_your_time_in_is_up, name) else getString(R.string.ui_take_a_moment_before, name)
                    pinnedPkg = null
                    overlay.showPause(head, v.why, v.waitSeconds) {
                        IntentSessions.grant(this, pkg, v.minutes.coerceAtLeast(1))
                        scheduleEval(300)
                    }
                    return true
                }
                val headline = if (IntentSessions.justEnded(this, pkg, now)) getString(R.string.ui_your_time_in_is_up, name) else getString(R.string.ui_before_you_open, name)
                BlockLog.add(this, pkg, "$name asked what for", v.why)
                pinnedPkg = null
                overlay.showIntent(headline, v.why, IntentSessions.PURPOSES, IntentSessions.MINUTES) { purpose, minutes ->
                    IntentSessions.start(this, pkg, purpose, minutes)
                    scheduleEval(300)
                }
                return true
            }
            else -> return false
        }
    }

    /** Shows the block screen and leaves it there: you tap Go to home screen when you want to leave. */
    private var blockPkg: String? = null

    /** Self-test: puts the block screen up for a moment to prove it can be drawn. Returns what happened. */
    fun selfTestOverlay(): String = try {
        overlay.show("Self-test", getString(R.string.ui_this_is_only_a_test_it))
        handler.postDelayed({ try { overlay.hide() } catch (e: Throwable) { } }, 1500L)
        "ok"
    } catch (e: Throwable) { "failed: " + (e.message ?: e.javaClass.simpleName) }

    private fun blockAndStay(title: String, message0: String, actions: List<Pair<String, () -> Unit>> = emptyList(), until: Long? = null) {
        // Anything already on its way that would let this app in is said here, with when it arrives.
        val note = try {
            val pk = blockPkg
            if (pk == null) "" else app.focusfilter.core.PendingNote.forPackage(Store.get(this), pk, Clock.now()) { appName(it) }.joinToString("\n").let { if (it.isEmpty()) "" else "\n\nWaiting for your delay:\n$it" }
        } catch (e: Throwable) { "" }
        val lockNote = try {
            val s0 = Store.get(this)
            if (app.focusfilter.core.Freeze.active(s0, Clock.now())) getString(R.string.ui_loosening_is_locked_until) + app.focusfilter.core.Freeze.endLabel(s0) + "." else ""
        } catch (e: Throwable) { "" }
        val message = message0 + note + lockNote
        BlockLog.add(this, blockPkg, title, message)
        pinnedPkg = null
        blockPkg?.let { MediaEnforcer.silence(this, it) }
        // The "why did you open this?" prompt is for blocks you can see the reason for, not for the Firefox set-up screen.
        val ask: ((String) -> Unit)? = if (actions.isNotEmpty()) null else { choice -> BlockLog.addAnswer(this, blockPkg, choice) }
        val pkgForMore = blockPkg
        // Ask for more time: opens this app on the blocked app's page, where asking to allow it waits the delay as usual.
        val more: () -> Unit = {
            try {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra("shortcut", "more").putExtra("pkg", pkgForMore ?: ""))
            } catch (e: Throwable) { noteProblem("more", e) }
        }
        overlay.show(title, message, actions, ask, iconPkg = blockPkg, until = until, askMore = more)
    }

    /** Continue: leave the blocked section for Messages (Instagram) or a safe screen, not back into the video. */
    private fun continueFromBlock() {
        val pkg = pinnedPkg
        pinnedPkg = null
        overlay.hide()
        if (pkg == null) return
        val now = Clock.now()
        var moved = false
        try {
            val rootInfo = rootInActiveWindow
            if (rootInfo != null) {
                val s = Store.get(this)
                val target = RuleEngine.find(AndroidNode(rootInfo), DefaultRules.continueMatchers(pkg) { s.isOn(it) }) as? AndroidNode
                moved = target?.raw?.clickSelfOrAncestor() == true
            }
        } catch (e: Exception) {
            moved = false
        }
        if (!moved) performGlobalAction(GLOBAL_ACTION_HOME)
        consecutiveHits = 0
        lastActionAt = now
        // Give the app a moment to change screen, so the old video doesn't bring the block screen straight back.
        if (moved) suppressHitsUntil = now + 1200L
    }

    /** Taps a safe tab (Home / Profile / Chat) instead of leaving the app. */
    private fun tryEscape(pkg: String, root: AndroidNode, s: app.focusfilter.core.Settings): Boolean {
        val matchers = DefaultRules.escapeMatchers(pkg) { s.isOn(it) }
        val target = RuleEngine.find(root, matchers) as? AndroidNode ?: return false
        return target.raw.clickSelfOrAncestor()
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun batteryUnrestricted(): Boolean = try {
        (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
    } catch (e: Exception) { false }

    /** Home screens, keyboards, system UI and this app itself are never blocked, so the phone stays usable. */
    private fun isSystemExempt(pkg: String): Boolean {
        // Monotonic, so a clock that moves (or is corrected backwards) can't stop the list from refreshing.
        val up = android.os.SystemClock.elapsedRealtime()
        if (up - exemptCachedAt !in 0 until 60_000L || exemptCache.isEmpty()) {
            // Only the launcher you are using and keyboards that came with the phone (or the one you picked) are exempt:
            // any other app that merely says it is a launcher or a keyboard is blocked like everything else.
            exemptCache = LockState.trustedHomeAndKeyboards(this) + setOf("com.android.systemui", "android")
            exemptCachedAt = up
        }
        return pkg in exemptCache
    }

    // ---------------------------------------------------------------- screen capture (debug)

    /**
     * Writes a text description of whatever is on screen [delayMs] from now, so the matching
     * rules can be corrected for the installed Instagram/Snapchat version. Visible text is
     * shortened, and password fields are masked, but it can still include names or messages:
     * only capture screens you are happy to share.
     */
    fun captureScreenIn(delayMs: Long) {
        handler.postDelayed({
            val root = rootInActiveWindow
            val text = if (root == null) "No window available." else describeScreen(root)
            Store.saveDump(this, text)
            Toast.makeText(this, getString(R.string.ui_screen_captured_open_focus_filter_suite), Toast.LENGTH_LONG).show()
        }, delayMs)
    }

    private fun describeScreen(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        sb.append("Focus Filter Suite screen capture\n")
        sb.append("package: ").append(root.packageName).append('\n')
        sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        try {
            val info = packageManager.getPackageInfo(root.packageName.toString(), 0)
            sb.append("app version: ").append(info.versionName).append('\n')
        } catch (e: Exception) {
            sb.append("app version: unknown\n")
        }
        sb.append("---\n")
        var budget = 3000
        val rect = Rect()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (budget-- <= 0 || depth > 60) return
            val flags = buildString {
                if (n.isSelected) append(" selected")
                if (n.isChecked) append(" checked")
                if (n.isClickable) append(" clickable")
                if (n.isFocused) append(" focused")
            }
            n.getBoundsInScreen(rect)
            val text = if (n.isPassword) "***" else n.text?.toString()?.replace('\n', ' ')?.take(30)
            val desc = n.contentDescription?.toString()?.replace('\n', ' ')?.take(40)
            sb.append("  ".repeat(depth))
                .append(n.className?.toString()?.substringAfterLast('.') ?: "?")
                .append(" id=").append(n.viewIdResourceName ?: "-")
                .append(" text=").append(text ?: "-")
                .append(" desc=").append(desc ?: "-")
                .append(" [").append(rect.left).append(',').append(rect.top).append(',').append(rect.right).append(',').append(rect.bottom).append(']')
                .append(flags)
                .append('\n')
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
            }
        }
        walk(root, 0)
        return sb.toString()
    }
}
