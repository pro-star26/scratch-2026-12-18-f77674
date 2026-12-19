package app.focusfilter.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import app.focusfilter.core.Streaks
import java.time.Instant
import java.time.ZoneId

/**
 * Keeps the little history behind streaks and the weekly report: which days something was loosened, and the focus sessions
 * that ran. Only counts and day numbers are stored.
 */
object ReportStore {
    private const val PREFS = "focus_report"
    private const val CHANNEL = "report"
    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun day(now: Long): Long = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    /** The first day tracked (set the first time it is asked). */
    @Synchronized fun first(ctx: Context, now: Long = Clock.now()): Long {
        val pr = p(ctx)
        val f = pr.getLong("first", 0L)
        if (f > 0L) return f
        val d = day(now); pr.edit().putLong("first", d).apply(); return d
    }

    @Synchronized fun noteLoosening(ctx: Context, now: Long = Clock.now()) {
        first(ctx, now)
        val set = loosened(ctx).toMutableSet(); set.add(day(now))
        p(ctx).edit().putString("loose", set.sorted().takeLast(400).joinToString(",")).apply()
    }

    fun loosened(ctx: Context): Set<Long> = (p(ctx).getString("loose", "") ?: "").split(',').mapNotNull { it.toLongOrNull() }.toSet()

    @Synchronized fun noteSession(ctx: Context, minutes: Int, now: Long = Clock.now()) {
        first(ctx, now)
        val d = day(now)
        val list = (p(ctx).getString("sess", "") ?: "").split(',').filter { it.contains(':') }.toMutableList()
        list.add("$d:$minutes")
        p(ctx).edit().putString("sess", list.takeLast(200).joinToString(",")).apply()
    }

    /** Focus minutes started per local date ("2026-12-19"), for the device file's `days`. */
    fun minutesByDay(ctx: Context): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (e in (p(ctx).getString("sess", "") ?: "").split(',')) {
            val a = e.substringBefore(':').toLongOrNull() ?: continue
            val b = e.substringAfter(':', "").toIntOrNull() ?: continue
            val k = java.time.LocalDate.ofEpochDay(a).toString()
            out[k] = (out[k] ?: 0) + b.coerceAtLeast(0)
        }
        return out
    }

    /** Sessions started and minutes planned over the last [days] days. */
    fun sessions(ctx: Context, days: Int = 7, now: Long = Clock.now()): Pair<Int, Int> {
        val from = day(now) - days + 1
        var n = 0; var m = 0
        for (e in (p(ctx).getString("sess", "") ?: "").split(',')) {
            val a = e.substringBefore(':').toLongOrNull() ?: continue
            val b = e.substringAfter(':', "").toIntOrNull() ?: continue
            if (a >= from) { n++; m += b }
        }
        return n to m
    }

    fun lines(ctx: Context, now: Long = Clock.now()): List<String> {
        val (n, m) = sessions(ctx, 7, now)
        val blocks = try { BlockLog.summary(ctx, 7).perDay.sumOf { it.second } } catch (e: Throwable) { 0 }
        return Streaks.report(loosened(ctx), first(ctx, now), day(now), n, m, blocks)
    }

    /** Sunday evening, once a week: posts the report as a notification. */
    fun maybeNotifyWeekly(ctx: Context, now: Long = Clock.now()) {
        val z = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        if (z.dayOfWeek != java.time.DayOfWeek.SUNDAY || z.hour < 18) return
        val d = z.toLocalDate().toEpochDay()
        if (p(ctx).getLong("lastReport", 0L) >= d) return
        p(ctx).edit().putLong("lastReport", d).apply()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Weekly report", NotificationManager.IMPORTANCE_DEFAULT))
        val text = lines(ctx, now).joinToString("\n")
        val open = android.app.PendingIntent.getActivity(ctx, 5, android.content.Intent(ctx, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Your week with Focus Filter Suite")
            .setContentText(text.lineSequence().firstOrNull() ?: "").setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build()
        try { nm.notify(7001, n) } catch (e: SecurityException) { }
    }

    /** A notification when a session starts by itself. */
    fun notifySessionStarted(ctx: Context, name: String, strict: Boolean) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Weekly report", NotificationManager.IMPORTANCE_DEFAULT))
        val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Focus session \"$name\" started").setContentText(if (strict) "Strict: it can't be ended early." else "Ending it early waits for the delay.").setAutoCancel(true).build()
        try { nm.notify(7002, n) } catch (e: SecurityException) { }
    }
}
