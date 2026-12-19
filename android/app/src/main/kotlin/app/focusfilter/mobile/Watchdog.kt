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
import app.focusfilter.core.ServiceHealth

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

    /** Repeating 15-minute check, plus the Doze-proof one below; harmless to call again. */
    fun ensureRepeating(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + REPEAT_MS, REPEAT_MS, pendingTick(ctx))
        scheduleIdleTick(ctx)
    }

    private const val IDLE_MS = 10L * 60 * 1000

    /**
     * A repeating alarm is held back while the phone dozes (all night, on a desk). This one is allowed to fire during
     * Doze (Android lets it through about every 10 minutes), so a service that died at 2am is put right at 2am, not
     * when the phone is picked up. Each firing books the next. Needs no special permission.
     */
    fun scheduleIdleTick(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(ctx, 4, Intent(ctx, WatchdogReceiver::class.java).setAction(ACTION_TICK + ".idle"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + IDLE_MS, pi)
        } catch (e: Throwable) { }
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

    /** Something is set up that only the accessibility service enforces. */
    fun needsService(s: Settings): Boolean =
        s.protection || s.toggles.any { (k, v) -> v && k != app.focusfilter.core.Features.GUARD } || s.schedules.isNotEmpty() || s.rules.isNotEmpty() ||
            s.blockSchedules.isNotEmpty() || s.limits.isNotEmpty() || s.userBlocked.isNotEmpty()

    private fun tickInner(ctx: Context) {
        val s = Store.get(ctx)
        scheduleNextSweep(ctx, s)
        if (GuardService.instance != null) AliveLog.stamp(ctx)
        scheduleIdleTick(ctx)
        val needsService = needsService(s)
        // An old version's half-done revive (switched off, never back on) is finished by the health check.
        ctx.getSharedPreferences("revive", Context.MODE_PRIVATE).let { old ->
            if (old.getBoolean("pending", false)) { ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putBoolean("pending", true).apply(); old.edit().remove("pending").apply() }
        }
        val action = GuardHealth.check(ctx, "watchdog")
        if (needsService && (!isServiceEnabled(ctx) || action == app.focusfilter.core.ServiceHealth.Action.ASK_USER)) notifyStopped(ctx)
        else if (!needsService || GuardService.instance != null) clearNotification(ctx)
        try { ExtServer.ensure(ctx) } catch (e: Throwable) { }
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
        // After an update (Play installs them overnight) or a restart, Android should bind the service again on its own.
        // Keep this process up past the start-up grace and look again, in case it didn't.
        val app = context.applicationContext
        val pr = try { goAsync() } catch (e: Throwable) { null }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try { GuardHealth.check(app, "after " + (intent.action ?: "start").substringAfterLast('.').lowercase()) } catch (e: Throwable) { }
            try { pr?.finish() } catch (e: Throwable) { }
        }, ServiceHealth.PROCESS_GRACE_MS + 2_000L)
    }
}
