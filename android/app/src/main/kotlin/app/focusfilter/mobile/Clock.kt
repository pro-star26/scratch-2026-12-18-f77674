package app.focusfilter.mobile

import android.content.Context
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import app.focusfilter.core.TrustedClock

/** The time the rules use (see [TrustedClock]). Call [now] anywhere that used System.currentTimeMillis() for a rule. */
object Clock {
    private const val PREFS = "focus_filter_clock"
    private var ctxRef: Context? = null
    private var state = TrustedClock.State()
    private var loaded = false
    private var persistedAt = -1L
    private var netChecked = -1L
    private var netWall = 0L
    private var netEl = 0L
    @Volatile var lastMoved = 0L; private set
    @Volatile var lastMovedAt = 0L; private set

    fun init(ctx: Context) { if (ctxRef == null) ctxRef = ctx.applicationContext }

    fun now(ctx: Context): Long { init(ctx); return now() }

    @Synchronized
    fun now(): Long {
        val ctx = ctxRef ?: return System.currentTimeMillis()
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!loaded) { state = TrustedClock.State(p.getLong("wall", 0L), p.getLong("elapsed", 0L)); loaded = true }
        val auto = try { AndroidSettings.Global.getInt(ctx.contentResolver, AndroidSettings.Global.AUTO_TIME, 1) == 1 } catch (e: Exception) { true }
        val el = SystemClock.elapsedRealtime()
        // Android's own network time ignores the clock setting; ask for it now and then and carry it forward with the monotonic clock.
        if (android.os.Build.VERSION.SDK_INT >= 33 && (netChecked < 0L || el < netChecked || el - netChecked > 60_000L)) {
            netChecked = el
            try { netWall = SystemClock.currentNetworkTimeClock().millis(); netEl = el } catch (e: Throwable) { }
        }
        val net = if (netEl > 0L && el >= netEl) netWall + (el - netEl) else null
        val r = TrustedClock.read(state, System.currentTimeMillis(), el, auto, net, netCapable = android.os.Build.VERSION.SDK_INT >= 33)
        state = r.state
        if (r.moved != 0L) { lastMoved = r.moved; lastMovedAt = r.now }
        if (r.moved != 0L || persistedAt < 0L || el < persistedAt || el - persistedAt > 60_000L) {
            p.edit().putLong("wall", state.wall).putLong("elapsed", state.elapsed).apply()
            persistedAt = el
        }
        return r.now
    }
}
