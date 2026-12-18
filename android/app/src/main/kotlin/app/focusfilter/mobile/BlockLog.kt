package app.focusfilter.mobile

import android.content.Context
import app.focusfilter.core.Json
import app.focusfilter.core.RuleText

/** The last blocks the person ran into and why, so "why was this blocked?" has an answer. Kept on the device only. */
object BlockLog {
    private const val PREFS = "blocklog"
    private const val MAX = 50
    private const val SAME_WITHIN_MS = 90_000L

    data class Entry(val at: Long, val pkg: String?, val title: String, val why: String)

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun entries(ctx: Context): List<Entry> = try {
        (Json.parse(p(ctx).getString("log", "[]") ?: "[]") as? List<*>)?.mapNotNull { m ->
            (m as? Map<*, *>)?.let { Entry((it["at"] as? Number)?.toLong() ?: return@let null, it["pkg"] as? String, it["title"] as? String ?: "", it["why"] as? String ?: "") }
        } ?: emptyList()
    } catch (e: Exception) { emptyList() }

    @Synchronized
    fun add(ctx: Context, pkg: String?, title: String, why: String, now: Long = Clock.now()) {
        try {
            val cur = entries(ctx)
            val last = cur.firstOrNull()
            if (last != null && last.pkg == pkg && last.title == title && last.why == why && now - last.at < SAME_WITHIN_MS) return
            val next = (listOf(Entry(now, pkg, title, why)) + cur).take(MAX)
            val e = p(ctx).edit().putString("log", Json.stringify(next.map { mapOf("at" to it.at, "pkg" to it.pkg, "title" to it.title, "why" to it.why) }))
            // Counts per day for the weekly summary, kept for 14 days.
            val day = java.time.LocalDate.now().toString()
            val ks = listOf("a:$day|${pkg ?: "?"}", "r:$day|" + reasonOf(title, why), "h:$day|" + java.time.LocalDateTime.now().hour)
            for (k in ks) e.putInt(k, p(ctx).getInt(k, 0) + 1)
            val cutoff = java.time.LocalDate.now().minusDays(14).toString()
            for (name in p(ctx).all.keys) if (name.length > 3 && name[1] == ':' && name.substring(2).substringBefore('|') < cutoff) e.remove(name)
            e.apply()
            // One strike for the app and for each category it is tagged with, for `strikes … over N` conditions.
            if (pkg != null) {
                UsageStore.add(ctx, RuleText.strikeKey(RuleText.Target(pkg, null)), 1L, now)
                for (tag in AppReviewer.tags(ctx)[pkg].orEmpty()) UsageStore.add(ctx, RuleText.strikeKey(RuleText.Target("", null, tag.lowercase())), 1L, now)
            }
        } catch (e: Exception) { /* a log must never break blocking */ }
    }

    private fun reasonOf(title: String, why: String): String {
        val first = why.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("Blocked by your rule") && !it.startsWith("Blocked by your command") } ?: title
        val rule = Regex("Blocked by your (?:rule|command):\\s*\\n?(.+)").find(why)?.groupValues?.get(1)?.trim()
        return (rule ?: first).take(70)
    }

    /** Blocks per day for the last [days] days (oldest first), and the most common apps and reasons over that time. */
    data class Summary(val perDay: List<Pair<String, Int>>, val apps: List<Pair<String, Int>>, val reasons: List<Pair<String, Int>>, val hours: IntArray = IntArray(24))

    @Synchronized
    fun summary(ctx: Context, days: Int = 7): Summary {
        val all = p(ctx).all
        val today = java.time.LocalDate.now()
        val keep = (0 until days).map { today.minusDays(it.toLong()).toString() }.reversed()
        val perDay = keep.map { d -> d to all.entries.filter { it.key.startsWith("a:$d|") }.sumOf { (it.value as? Int) ?: 0 } }
        fun top(prefix: String) = all.entries.filter { it.key.startsWith(prefix) && it.key.substring(2).substringBefore('|') in keep }
            .groupBy({ it.key.substringAfter('|') }, { (it.value as? Int) ?: 0 }).map { (k, v) -> k to v.sum() }.sortedByDescending { it.second }.take(5)
        val last7 = (0 until 7).map { today.minusDays(it.toLong()).toString() }
        val hours = IntArray(24)
        for (e in all.entries) if (e.key.startsWith("h:") && e.key.substring(2).substringBefore('|') in last7) {
            val h = e.key.substringAfter('|').toIntOrNull() ?: continue
            if (h in 0..23) hours[h] += (e.value as? Int) ?: 0
        }
        return Summary(perDay, top("a:"), top("r:"), hours)
    }

    /** What the person said when the block screen asked why they opened the app. Counted per day, shown in the weekly summary. */
    @Synchronized
    fun addAnswer(ctx: Context, pkg: String?, choice: String) {
        try {
            val day = java.time.LocalDate.now().toString()
            val k = "y:$day|$choice"
            val k2 = "z:$day|${pkg ?: "?"}|$choice"
            p(ctx).edit().putInt(k, p(ctx).getInt(k, 0) + 1).putInt(k2, p(ctx).getInt(k2, 0) + 1).apply()
        } catch (e: Exception) { }
    }

    @Synchronized
    fun answers(ctx: Context, days: Int = 7): List<Pair<String, Int>> {
        val all = p(ctx).all
        val keep = (0 until days).map { java.time.LocalDate.now().minusDays(it.toLong()).toString() }
        return all.entries.filter { it.key.startsWith("y:") && it.key.substring(2).substringBefore('|') in keep }
            .groupBy({ it.key.substringAfter('|') }, { (it.value as? Int) ?: 0 }).map { (k, v) -> k to v.sum() }.sortedByDescending { it.second }
    }

    /** Each time the block screen's "Go to home screen" is pressed: you walked away from it. */
    @Synchronized
    fun addWalkAway(ctx: Context) {
        try { val k = "g:" + java.time.LocalDate.now().toString() + "|home"; p(ctx).edit().putInt(k, p(ctx).getInt(k, 0) + 1).apply() } catch (e: Exception) { }
    }

    @Synchronized
    fun walkAways(ctx: Context, days: Int = 7): Int {
        val keep = (0 until days).map { java.time.LocalDate.now().minusDays(it.toLong()).toString() }
        return p(ctx).all.entries.filter { it.key.startsWith("g:") && it.key.substring(2).substringBefore('|') in keep }.sumOf { (it.value as? Int) ?: 0 }
    }

    @Synchronized
    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }
}
