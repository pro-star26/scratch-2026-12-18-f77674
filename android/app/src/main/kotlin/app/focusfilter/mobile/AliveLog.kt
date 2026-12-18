package app.focusfilter.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import java.text.DateFormat
import java.util.Date

/**
 * Remembers stretches when Focus Filter wasn't enforcing anything: the accessibility service switched off, the phone
 * restarted (including into safe mode, where the service can't run), or the app being stopped. Noted when the service
 * comes back, with the time window, and kept for a week.
 */
object AliveLog {
    private const val PREFS = "focus_alive"
    private const val CHANNEL = "alive"
    private const val MIN_GAP_MS = 5 * 60_000L
    private const val KEEP_MS = 7L * 24 * 3600_000L
    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    @Volatile private var lastStamp = 0L

    class Gap(val start: Long, val end: Long, val reason: String)

    /** A sign of life (cheap; written at most once a minute). */
    fun stamp(ctx: Context) {
        val e = SystemClock.elapsedRealtime()
        if (e - lastStamp < 60_000L) return
        lastStamp = e
        p(ctx).edit().putLong("alive", Clock.now()).apply()
    }

    /** The service was switched off or unbound: a clean stop. */
    fun down(ctx: Context) {
        p(ctx).edit().putLong("down", Clock.now()).apply()
    }

    /** The service connected. Records the gap since it last ran, if there was one. */
    fun up(ctx: Context) {
        val pr = p(ctx)
        val now = Clock.now()
        val down = pr.getLong("down", 0L)
        val alive = pr.getLong("alive", 0L)
        val clean = down > 0L
        val start = if (clean) down else alive
        pr.edit().remove("down").putLong("alive", now).apply()
        lastStamp = SystemClock.elapsedRealtime()
        if (start <= 0L || now - start < MIN_GAP_MS) return
        val bootAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val reason = when {
            bootAt > start - 60_000L -> "the phone restarted (a restart into safe mode looks like this too)"
            clean -> "the accessibility service was switched off"
            else -> "the app was stopped"
        }
        val g = Gap(start, now, reason)
        val list = (all(ctx) + g).filter { now - it.end < KEEP_MS }.takeLast(30)
        pr.edit().putString("gaps", list.joinToString("\n") { "${it.start}|${it.end}|${it.reason}" }).apply()
        notify(ctx, g, !clean)
    }

    fun all(ctx: Context): List<Gap> = (p(ctx).getString("gaps", "") ?: "").lines().mapNotNull {
        val a = it.split('|', limit = 3)
        val s = a.getOrNull(0)?.toLongOrNull(); val e = a.getOrNull(1)?.toLongOrNull()
        if (s == null || e == null) null else Gap(s, e, a.getOrElse(2) { "" })
    }

    fun recent(ctx: Context, withinMs: Long): List<Gap> { val now = Clock.now(); return all(ctx).filter { now - it.end < withinMs } }

    fun describe(g: Gap): String {
        val tf = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        return tf.format(Date(g.start)) + " to " + tf.format(Date(g.end)) + " (" + app.focusfilter.core.Engine.formatSeconds((g.end - g.start) / 1000) + "): " + g.reason
    }

    private fun notify(ctx: Context, g: Gap, unclean: Boolean) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Gaps in blocking", NotificationManager.IMPORTANCE_DEFAULT))
            val text = "Nothing was blocked " + describe(g).substringBefore(": ") + (if (unclean) ". The start is the last time it was seen running, so the real stop may be later." else ".") + "\n" + g.reason.replaceFirstChar { it.uppercase() } + "."
            val open = android.app.PendingIntent.getActivity(ctx, 6, android.content.Intent(ctx, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("Focus Filter Suite wasn't running")
                .setContentText(text.lineSequence().first()).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build()
            nm.notify(7003, n)
        } catch (e: Throwable) { }
    }
}
