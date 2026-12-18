package app.focusfilter.mobile

import android.content.Context

/**
 * Sessions started from an `intent` command's prompt: "I'm here for X, for N minutes". While a session runs the app
 * opens normally; when it ends the prompt comes back. Kept on the device only.
 */
object IntentSessions {
    private const val PREFS = "intentsessions"
    const val ENDED_NOTE_MS = 120_000L
    val PURPOSES = listOf("Message someone", "Look something up", "A specific task", "Just a short break")
    val MINUTES = listOf(5, 10, 15, 30)

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun until(ctx: Context, pkg: String): Long = p(ctx).getLong("until:$pkg", 0L)

    fun active(ctx: Context, pkg: String, now: Long = Clock.now()): Boolean = until(ctx, pkg) > now

    /** True when a session for [pkg] ended less than [ENDED_NOTE_MS] ago, so the prompt can say the time is up. */
    fun justEnded(ctx: Context, pkg: String, now: Long = Clock.now()): Boolean {
        val u = until(ctx, pkg)
        return u in 1..now && now - u < ENDED_NOTE_MS
    }

    fun start(ctx: Context, pkg: String, purpose: String, minutes: Int, now: Long = Clock.now()) {
        p(ctx).edit().putLong("until:$pkg", now + minutes * 60_000L).putString("purpose:$pkg", purpose).apply()
        BlockLog.addAnswer(ctx, pkg, purpose)
    }

    /** After a `pause` command's wait: the app opens normally for [minutes]. */
    fun grant(ctx: Context, pkg: String, minutes: Int, now: Long = Clock.now()) {
        p(ctx).edit().putLong("until:$pkg", now + minutes * 60_000L).apply()
    }

    fun purpose(ctx: Context, pkg: String): String? = p(ctx).getString("purpose:$pkg", null)
}
