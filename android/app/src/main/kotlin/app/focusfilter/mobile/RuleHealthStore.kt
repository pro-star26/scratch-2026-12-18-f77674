package app.focusfilter.mobile

import android.content.Context
import app.focusfilter.core.RuleHealth
import app.focusfilter.core.Settings

/** What RuleHealth needs from the phone: when each Instagram / Snapchat block last caught something, and time spent in the app since. */
object RuleHealthStore {
    private const val PREFS = "rulehealth"
    private const val FLUSH_MS = 30_000L
    private val pending = HashMap<String, Long>()
    private var lastFlush = 0L

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun hit(ctx: Context, feature: String, now: Long) {
        try {
            pending.remove("open:$feature")
            p(ctx).edit().putLong("hit:$feature", now).putLong("open:$feature", 0L).apply()
        } catch (e: Exception) { }
    }

    /** Time in the app counts towards each of its blocks that is switched on. Written out every 30 seconds, not on every look. */
    @Synchronized
    fun seen(ctx: Context, pkg: String, dtMs: Long, s: Settings) {
        val fs = RuleHealth.featuresByPackage[pkg] ?: return
        if (dtMs <= 0L) return
        for (f in fs) if (s.isOn(f)) pending["open:$f"] = (pending["open:$f"] ?: 0L) + dtMs
        val t = android.os.SystemClock.elapsedRealtime()
        if (t - lastFlush < FLUSH_MS) return
        lastFlush = t
        try {
            val sp = p(ctx)
            val e = sp.edit()
            for ((k, v) in pending) e.putLong(k, sp.getLong(k, 0L) + v)
            e.apply()
            pending.clear()
        } catch (x: Exception) { }
    }

    private fun updatedAt(ctx: Context, pkg: String): Long = try { ctx.packageManager.getPackageInfo(pkg, 0).lastUpdateTime } catch (e: Exception) { 0L }

    @Synchronized
    fun warnings(ctx: Context, s: Settings): List<String> {
        val out = ArrayList<String>()
        try {
            val sp = p(ctx)
            for ((pkg, fs) in RuleHealth.featuresByPackage) for (f in fs) {
                if (!s.isOn(f)) continue
                val open = sp.getLong("open:$f", 0L) + (pending["open:$f"] ?: 0L)
                RuleHealth.warning(f, pkg, open, sp.getLong("hit:$f", 0L), updatedAt(ctx, pkg))?.let { out.add(it) }
            }
        } catch (e: Exception) { }
        return out
    }
}
