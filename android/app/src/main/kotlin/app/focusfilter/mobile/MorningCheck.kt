package app.focusfilter.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.focusfilter.core.AppReview
import app.focusfilter.core.Settings
import app.focusfilter.core.aiReady
import app.focusfilter.core.localAi
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId

/** Once a morning, says so if the local model isn't running, without the app having to be opened. */
object MorningCheck {
    private const val CHANNEL = "localmodel"
    val hours = listOf(0, 7, 8, 9, 10)

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)
    fun hour(ctx: Context): Int = p(ctx).getInt("morningHour", 8)
    fun setHour(ctx: Context, hour: Int) { p(ctx).edit().putInt("morningHour", hour).apply() }

    /** Called from the 15-minute tick. */
    fun maybeRun(ctx: Context, s: Settings) {
        if (!s.aiReady || s.aiProvider == AppReview.ANTHROPIC) return
        val app = ctx.applicationContext
        val z = Instant.ofEpochMilli(Clock.now(app)).atZone(ZoneId.systemDefault())
        val today = z.toLocalDate().toEpochDay()
        if (!AppReview.morningDue(hour(app), z.hour, p(app).getLong("morningDay", 0L), today)) return
        p(app).edit().putLong("morningDay", today).apply()
        val address = AppReview.localUrl(s.localAi)
        val hasKey = s.aiKey.isNotEmpty()
        Thread {
            val up = try {
                val base = URL(address)
                val c = URL(base.protocol, base.host, base.port, "/").openConnection() as HttpURLConnection
                c.connectTimeout = 1500; c.readTimeout = 3000
                try { c.responseCode > 0 } finally { c.disconnect() }
            } catch (e: java.net.SocketTimeoutException) {
                true // something is there, just busy
            } catch (e: Exception) { false }
            if (!up) post(app, hasKey)
        }.start()
    }

    /** Tapping opens Termux, where the model is started; this app if Termux isn't there. */
    private fun post(ctx: Context, hasKey: Boolean) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Local model", NotificationManager.IMPORTANCE_DEFAULT))
        val open = ctx.packageManager.getLaunchIntentForPackage("com.termux") ?: Intent(ctx, MainActivity::class.java)
        val tap = PendingIntent.getActivity(ctx, 6, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = if (hasKey) "AI checks are going to Claude, which costs money. Tap to start it." else "AI checks are off until you start it. Tap to start it."
        val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("The local model isn't running").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(tap).setAutoCancel(true).build()
        try { nm.notify(7003, n) } catch (e: SecurityException) { }
    }
}
