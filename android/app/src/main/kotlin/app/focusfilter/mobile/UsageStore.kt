package app.focusfilter.mobile

import android.content.Context
import app.focusfilter.core.Limits

/**
 * Time used per limit target (a section key, "app:<package>" or "cat:<name>"), in milliseconds, kept per day
 * for the last week so that "per week" allowances can be summed. Today's values are under their plain key,
 * the last seven days together under "w:<key>". Kept apart from the settings: it changes every few seconds
 * and the delay rules don't apply to it. A new local date starts a new day.
 */
object UsageStore {
    private const val PREFS = "usage"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun snapshot(ctx: Context, now: Long): Map<String, Long> {
        val p = prefs(ctx)
        val today = Limits.dayKey(now)
        val days = HashMap<String, HashMap<String, Long>>()
        val old = ArrayList<String>()
        for ((k, v) in p.all) {
            if (v !is Long || !k.startsWith("d:")) { if (k == "day" || k.startsWith("u:")) old.add(k); continue }
            val rest = k.removePrefix("d:")
            val day = rest.substringBefore('|'); val key = rest.substringAfter('|')
            days.getOrPut(day) { HashMap() }[key] = v
        }
        if (old.isNotEmpty()) { val e = p.edit(); old.forEach { e.remove(it) }; e.apply() }
        return Limits.withWeekly(days, today)
    }

    /** Minutes per local date on apps that have a limit (app keys only, so time isn't counted twice through a category). */
    @Synchronized
    fun appMinutesByDay(ctx: Context): Map<String, Int> {
        val out = HashMap<String, Long>()
        for ((k, v) in prefs(ctx).all) {
            if (v !is Long || !k.startsWith("d:")) continue
            val rest = k.removePrefix("d:")
            if (!rest.substringAfter('|').startsWith("app:")) continue
            val day = rest.substringBefore('|')
            out[day] = (out[day] ?: 0L) + v
        }
        return out.mapValues { (it.value / 60_000L).toInt() }
    }

    @Synchronized
    fun add(ctx: Context, key: String, ms: Long, now: Long) {
        if (ms <= 0L) return
        val p = prefs(ctx)
        val today = Limits.dayKey(now)
        val k = "d:$today|$key"
        val e = p.edit().putLong(k, p.getLong(k, 0L) + ms)
        val cutoff = java.time.LocalDate.parse(today).minusDays(8).toString()
        for (name in p.all.keys) if (name.startsWith("d:") && name.removePrefix("d:").substringBefore('|') < cutoff) e.remove(name)
        e.apply()
    }
}
