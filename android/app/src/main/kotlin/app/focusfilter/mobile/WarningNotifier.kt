package app.focusfilter.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import app.focusfilter.core.Limits
import app.focusfilter.core.RuleEffects
import app.focusfilter.core.Warnings

/**
 * Posts the 10 m and 1 m warnings (SUITE-SPEC §10). Asked every 15 seconds by the accessibility service; each warning is
 * posted once (the keys are kept for two days). Reads only, never changes a setting.
 */
object WarningNotifier {
    private const val CHANNEL = "warnings"
    private const val PREFS = "focus_warnings"
    private const val ID = 7100

    fun check(ctx: Context) {
        val app = ctx.applicationContext
        val s = Store.get(app)
        val now = Clock.now(app)
        val zone = java.time.ZoneId.systemDefault()
        val usage = if (s.limits.isEmpty() && s.rules.isEmpty()) emptyMap() else UsageStore.snapshot(app, now)
        val limits = try { RuleEffects.effective(s, now, zone, usage).limits } catch (e: Throwable) { s.limits }
        val events = Warnings.events(s, now, zone) + Warnings.limitEvents(limits, usage, now) { k -> label(app, k) }
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val fired = p.all.keys
        val due = Warnings.due(events, now, fired, Limits.dayKey(now))
        if (due.isEmpty()) { prune(p, now); return }
        val e = p.edit()
        for (w in due) { post(app, w.text); e.putLong(w.key, now) }
        e.apply()
    }

    private fun label(ctx: Context, key: String): String =
        Limits.sectionLabel(key) ?: Limits.packageOf(key)?.let { pkg ->
            try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }
        } ?: key

    private fun prune(p: android.content.SharedPreferences, now: Long) {
        val old = p.all.filter { (it.value as? Long ?: 0L) < now - 2 * 86_400_000L }.keys
        if (old.isNotEmpty()) { val e = p.edit(); old.forEach { e.remove(it) }; e.apply() }
    }

    private fun post(ctx: Context, text: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.warnings_channel), NotificationManager.IMPORTANCE_HIGH))
        val open = android.app.PendingIntent.getActivity(ctx, 0, android.content.Intent(ctx, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(text).setContentIntent(open).setAutoCancel(true).setTimeoutAfter(11 * 60_000L).build()
        try { nm.notify(ID, n) } catch (e: SecurityException) { }
    }
}
