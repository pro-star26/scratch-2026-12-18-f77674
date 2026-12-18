package app.focusfilter.mobile

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
        if (!Watchdog.isServiceEnabled(ctx)) m.add(Need.ACCESSIBILITY)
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

    /** Apps that are never covered besides the core's fixed list: this app, launchers, keyboards and the chosen dialer. */
    @Synchronized
    fun exemptPackages(ctx: Context): Set<String> {
        val nowMs = Clock.now()
        if (nowMs - exemptAt < 60_000L && exemptCache.isNotEmpty()) return exemptCache
        val set = HashSet<String>()
        set.add(ctx.packageName)
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            ctx.packageManager.queryIntentActivities(home, 0).forEach { set.add(it.activityInfo.packageName) }
            ctx.packageManager.queryIntentServices(Intent("android.view.InputMethod"), 0).forEach { set.add(it.serviceInfo.packageName) }
        } catch (e: Exception) {
            // keep what we have
        }
        try {
            (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).defaultDialerPackage?.let { set.add(it) }
        } catch (e: Exception) {
            // no dialer info
        }
        exemptCache = set
        exemptAt = nowMs
        return set
    }

    private var exemptCache: Set<String> = emptySet()
    private var exemptAt = 0L

    // ---- foreground app, from Usage access (works while the accessibility service is off)
    private var lastFg: String? = null
    private var lastScan = 0L

    /** The app that most recently came to the front, or null when Usage access is missing or nothing is known yet. */
    @Synchronized
    fun foreground(ctx: Context): String? {
        if (!usageGranted(ctx)) { lastFg = null; lastScan = 0L; return null }
        val now = Clock.now()
        val from = if (lastScan == 0L) now - 5 * 60_000L else lastScan - 2_000L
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
