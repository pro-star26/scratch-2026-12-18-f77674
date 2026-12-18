package app.focusfilter.mobile

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings as AndroidSettings
import app.focusfilter.core.Engine
import app.focusfilter.core.Settings

/**
 * Housekeeping that has to happen even when no screen event arrives:
 *  - applying delayed changes when they come due;
 *  - warning (by notification) when the accessibility service has been switched off
 *    while something depends on it.
 */
object Watchdog {
    private const val CHANNEL = "protection"
    private const val ACTION_TICK = "app.focusfilter.mobile.TICK"
    private const val REPEAT_MS = 15L * 60 * 1000
    private const val NOTIF_ID = 1

    fun isServiceEnabled(ctx: Context): Boolean {
        val enabled = AndroidSettings.Secure.getString(ctx.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val cn = ComponentName(ctx, GuardService::class.java)
        val full = cn.flattenToString()
        val short = cn.flattenToShortString()
        return enabled.split(':').any { it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true) }
    }

    private fun pendingTick(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0,
        Intent(ctx, WatchdogReceiver::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Repeating 15-minute check; harmless to call again. */
    fun ensureRepeating(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + REPEAT_MS, REPEAT_MS, pendingTick(ctx))
    }

    /** One-shot wake-up for the next delayed change, so it applies on time even with the app closed. */
    fun scheduleNextSweep(ctx: Context, s: Settings) {
        val due = listOfNotNull(Engine.nextDueAt(s), Engine.nextAutoStart(s, Clock.now(ctx))).minOrNull() ?: return
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val at = maxOf(due, System.currentTimeMillis() + 1000)
        try {
            am.set(AlarmManager.RTC_WAKEUP, at, pendingOneShot(ctx))
        } catch (e: SecurityException) {
            // Inexact alarms need no special permission; ignore if the OS refuses anyway.
        }
    }

    private fun pendingOneShot(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 1,
        Intent(ctx, WatchdogReceiver::class.java).setAction(ACTION_TICK + ".due"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun channel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Protection status", NotificationManager.IMPORTANCE_HIGH))
    }

    /** Applies due changes, re-arms alarms, and warns if protection has been switched off. */
    fun tick(ctx: Context) {
        try { CrashLog.install(ctx) } catch (e: Throwable) { }
        try { tickInner(ctx) } catch (e: Throwable) { try { CrashLog.record(ctx, e) } catch (x: Throwable) { } }
    }

    private const val REVIVE_PREFS = "revive"

    private fun canWriteSecure(ctx: Context) =
        ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * The accessibility service can end up enabled in Settings but not running (Android lists it as "crashed" and leaves it
     * off until the phone restarts). Switching it off and on again in the setting makes Android start it. This needs the
     * WRITE_SECURE_SETTINGS grant; without it, only a notification is possible.
     */
    private fun reviveIfDead(ctx: Context, needsService: Boolean) {
        val prefs = ctx.getSharedPreferences(REVIVE_PREFS, Context.MODE_PRIVATE)
        val cn = ComponentName(ctx, GuardService::class.java).flattenToString()
        val cr = ctx.contentResolver
        val list = (AndroidSettings.Secure.getString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').filter { it.isNotBlank() }
        val listed = list.any { it.equals(cn, true) || it.equals(ComponentName(ctx, GuardService::class.java).flattenToShortString(), true) }
        // A previous attempt switched it off and never got to switch it back on: finish that first.
        if (prefs.getBoolean("pending", false) && !listed && canWriteSecure(ctx)) {
            AndroidSettings.Secure.putString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list + cn).joinToString(":"))
            AndroidSettings.Secure.putInt(cr, AndroidSettings.Secure.ACCESSIBILITY_ENABLED, 1)
            prefs.edit().putBoolean("pending", false).apply()
            CrashLog.note(ctx, "svc-revive", "switched the service back on")
            return
        }
        if (!needsService || !listed || GuardService.instance != null) return
        if (!canWriteSecure(ctx)) { notifyStopped(ctx); return }
        prefs.edit().putBoolean("pending", true).apply()
        AndroidSettings.Secure.putString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.filter { !it.equals(cn, true) && !it.equals(ComponentName(ctx, GuardService::class.java).flattenToShortString(), true) }.joinToString(":"))
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try {
                val now = (AndroidSettings.Secure.getString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").split(':').filter { it.isNotBlank() }
                if (now.none { it.equals(cn, true) }) AndroidSettings.Secure.putString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (now + cn).joinToString(":"))
                AndroidSettings.Secure.putInt(cr, AndroidSettings.Secure.ACCESSIBILITY_ENABLED, 1)
                prefs.edit().putBoolean("pending", false).apply()
                CrashLog.note(ctx, "svc-revive", "the service wasn't running; restarted it")
            } catch (e: Throwable) { CrashLog.record(ctx, e) }
        }, 1500L)
    }

    private fun tickInner(ctx: Context) {
        val s = Store.get(ctx)
        scheduleNextSweep(ctx, s)
        if (GuardService.instance != null) AliveLog.stamp(ctx)
        val needsService = s.protection || s.toggles.any { (k, v) -> v && k != app.focusfilter.core.Features.GUARD } || s.schedules.isNotEmpty() || s.rules.isNotEmpty() || s.blockSchedules.isNotEmpty() || s.limits.isNotEmpty() || s.userBlocked.isNotEmpty()
        try { reviveIfDead(ctx, needsService) } catch (e: Throwable) { CrashLog.record(ctx, e) }
        if (needsService && !isServiceEnabled(ctx)) notifyStopped(ctx) else if (!needsService || GuardService.instance != null) clearNotification(ctx)
        if (s.protection && debuggingOn(ctx)) notifyDebugging(ctx) else clearDebugging(ctx)
        val lacking = if (app.focusfilter.core.Lockdown.active(s, Clock.now(ctx)))
            LockState.missing(ctx) - app.focusfilter.core.Need.ACCESSIBILITY else emptySet()
        if (lacking.isNotEmpty()) notifyMissing(ctx, lacking) else clearMissing(ctx)
        LockService.ensure(ctx)
        try { ReportStore.maybeNotifyWeekly(ctx) } catch (e: Throwable) { }
        try { MorningCheck.maybeRun(ctx, s) } catch (e: Throwable) { }
        try { SharedRulesSync.maybeAuto(ctx) } catch (e: Throwable) { }
        try { GistSync.tick(ctx) } catch (e: Throwable) { }
        try { FocusWidget.refresh(ctx) } catch (e: Throwable) { }
        AppReviewer.reviewAsync(ctx)
    }

    /** A permission Protection relies on (not the accessibility service) is off; tapping opens the page that fixes it. */
    fun notifyMissing(ctx: Context, missing: Set<app.focusfilter.core.Need>) {
        val first = missing.first()
        channel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 3, LockState.settingsIntent(ctx, first),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("A permission is switched off")
            .setContentText("Switch on " + app.focusfilter.core.Lockdown.needName(first) + " to use your apps again. Tap to open it.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID + 2, n)
        } catch (e: SecurityException) {
            // Notification permission not granted; nothing more to do.
        }
    }

    fun clearMissing(ctx: Context) {
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID + 2)
    }

    /** USB or wireless debugging lets a connected computer remove this app, so Protection can't cover it. */
    fun debuggingOn(ctx: Context): Boolean = try {
        val cr = ctx.contentResolver
        AndroidSettings.Global.getInt(cr, AndroidSettings.Global.ADB_ENABLED, 0) == 1 ||
            AndroidSettings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1
    } catch (e: Exception) {
        false
    }

    fun notifyDebugging(ctx: Context) {
        channel(ctx)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Debugging is on")
            .setContentText("A connected computer could remove this app. Switch debugging off in Developer options.")
            .setOngoing(true)
            .build()
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID + 1, n)
        } catch (e: SecurityException) {
            // Notification permission not granted; nothing more to do.
        }
    }

    fun clearDebugging(ctx: Context) {
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID + 1)
    }

    fun notifyStopped(ctx: Context) {
        val s = Store.get(ctx)
        if (s.toggles.none { it.value } && s.schedules.isEmpty()) return
        channel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 2, Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("The accessibility service is off")
            .setContentText("Blocking and downtime are not being enforced. Tap to switch it back on.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, n)
        } catch (e: SecurityException) {
            // Notification permission not granted; nothing more to do.
        }
    }

    fun clearNotification(ctx: Context) {
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
    }
}

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try { Watchdog.tick(context) } catch (e: Throwable) { }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try { Watchdog.ensureRepeating(context); Watchdog.tick(context) } catch (e: Throwable) { }
    }
}
