package app.focusfilter.mobile

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings as AndroidSettings
import android.telecom.TelecomManager
import app.focusfilter.core.Lockdown
import app.focusfilter.core.Need

/** What Protection depends on, read from the system. The decisions themselves live in the core's [Lockdown]. */
object LockState {
    /** When the user last tapped a "turn it back on" button; Settings is reachable until then + the repair window. */
    @Volatile
    var repairUntil = 0L

    fun openRepairWindow() {
        repairUntil = Clock.now() + Lockdown.REPAIR_WINDOW_MS
    }

    fun overlayGranted(ctx: Context): Boolean = AndroidSettings.canDrawOverlays(ctx)

    fun usageGranted(ctx: Context): Boolean = try {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else
            @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        mode == AppOpsManager.MODE_ALLOWED
    } catch (e: Exception) {
        false
    }

    fun missing(ctx: Context): Set<Need> {
        val m = LinkedHashSet<Need>()
        // Switched off, or switched on but not running (Android says "Not working"): either way nothing is blocked.
        if (!Watchdog.isServiceEnabled(ctx) || GuardHealth.deadButListed(ctx)) m.add(Need.ACCESSIBILITY)
        if (!overlayGranted(ctx)) m.add(Need.OVERLAY)
        if (!usageGranted(ctx)) m.add(Need.USAGE)
        return m
    }

    /** The Settings page where [need] is switched back on. */
    fun settingsIntent(ctx: Context, need: Need): Intent = when (need) {
        // Opens this service's own page (with the On/Off switch) where Android supports it.
        Need.ACCESSIBILITY -> Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra("android.intent.extra.COMPONENT_NAME", ComponentName(ctx, GuardService::class.java).flattenToString())
        Need.OVERLAY -> Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))
        Need.USAGE -> Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens the page and keeps Settings reachable for the repair window. */
    fun openSettings(ctx: Context, need: Need) {
        openRepairWindow()
        try {
            ctx.startActivity(settingsIntent(ctx, need))
        } catch (e: Exception) {
            try {
                val fallback = if (need == Need.ACCESSIBILITY) AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS else AndroidSettings.ACTION_SETTINGS
                ctx.startActivity(Intent(fallback).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e2: Exception) {
                // nothing more to try
            }
        }
    }

    /** True while the phone is ringing or in a call, so the call screen is never covered. */
    fun callActive(ctx: Context): Boolean = try {
        val mode = (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).mode
        mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    } catch (e: Exception) {
        false
    }

    /** Apps that are never covered besides the core's fixed list: this app, the launcher in use, the phone's own
     *  keyboards (and the chosen one) and the chosen dialer. Any other app that merely says it is a launcher or a
     *  keyboard is covered like everything else (before, every one was exempt, so installing a second launcher or a
     *  keyboard app was a way past the lock). */
    @Synchronized
    fun exemptPackages(ctx: Context): Set<String> {
        val up = android.os.SystemClock.elapsedRealtime()
        if (up - exemptAt in 0 until 60_000L && exemptCache.isNotEmpty()) return exemptCache
        val set = HashSet(trustedHomeAndKeyboards(ctx))
        try {
            (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).defaultDialerPackage?.let { set.add(it) }
        } catch (e: Exception) {
            // no dialer info
        }
        exemptCache = set
        exemptAt = up
        return set
    }

    private var exemptCache: Set<String> = emptySet()
    private var exemptAt = 0L

    /**
     * This app, the launcher in use and the keyboards that came with the phone (or the one picked in Settings).
     * Shared by the accessibility service and the lock service so the two can't drift apart. When no default launcher
     * is chosen (Android would show a chooser), only launchers that came with the phone count.
     */
    fun trustedHomeAndKeyboards(ctx: Context): Set<String> {
        val set = HashSet<String>()
        set.add(ctx.packageName)
        val pm = ctx.packageManager
        fun isSystemApp(p: String): Boolean = try {
            pm.getApplicationInfo(p, 0).flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        } catch (e: Exception) { false }
        // A chosen launcher or keyboard that didn't come with the phone counts only once it has been chosen for the
        // Protection delay (GuardPolicy.chosenExempt); when it was first seen as the chosen one is kept here.
        val s = try { Store.get(ctx) } catch (e: Exception) { null }
        val seen = ctx.getSharedPreferences("lockstate_chosen", Context.MODE_PRIVATE)
        val now = Clock.now(ctx)
        fun opensWeb(p: String): Boolean = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), 0).any { it.activityInfo.packageName == p }
        } catch (e: Exception) { true }
        fun chosenOk(p: String): Boolean {
            val sys = isSystemApp(p)
            if (!sys && !seen.contains(p)) seen.edit().putLong(p, now).apply()
            return app.focusfilter.core.GuardPolicy.chosenExempt(sys, !sys && opensWeb(p), seen.getLong(p, now), now,
                s?.protection ?: false, (s?.delaySeconds(app.focusfilter.core.Groups.GUARD) ?: 0L) * 1000L)
        }
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val chosen = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            if (chosen != null && chosen != "android" && chosenOk(chosen)) set.add(chosen)
            // Launchers that came with the phone always stay usable, so pressing Home never leads to a blocked screen loop.
            pm.queryIntentActivities(home, 0).forEach { ri -> ri.activityInfo.packageName.let { if (isSystemApp(it)) set.add(it) } }
        } catch (e: Exception) {
            // keep what we have
        }
        try {
            val chosenIme = AndroidSettings.Secure.getString(ctx.contentResolver, AndroidSettings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
            if (!chosenIme.isNullOrEmpty() && chosenOk(chosenIme)) set.add(chosenIme)
            pm.queryIntentServices(Intent("android.view.InputMethod"), 0).forEach { ri ->
                ri.serviceInfo.packageName.let { if (isSystemApp(it)) set.add(it) }
            }
        } catch (e: Exception) {
            // keep what we have
        }
        return set
    }

    // ---- foreground app, from Usage access (works while the accessibility service is off)
    private var lastFg: String? = null
    private var lastScan = 0L

    /** The app that most recently came to the front, or null when Usage access is missing or nothing is known yet. */
    @Synchronized
    fun foreground(ctx: Context): String? {
        if (!usageGranted(ctx)) { lastFg = null; lastScan = 0L; return null }
        // Android stamps usage events with the phone's own clock, so the query must use that clock too, not the
        // trusted Clock.now(): with the phone set ahead, a trusted "now" would end the window before every recent event
        // and the app in front would never be seen. If the phone clock moved since the last scan (back, or far ahead),
        // look at the last five minutes again.
        val now = System.currentTimeMillis()
        val from = if (lastScan == 0L || lastScan > now || now - lastScan > 10 * 60_000L) now - 5 * 60_000L else lastScan - 2_000L
        try {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val events = usm.queryEvents(from, now)
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) lastFg = e.packageName
            }
            lastScan = now
        } catch (ex: Exception) {
            // keep the last known value
        }
        return lastFg
    }
}
