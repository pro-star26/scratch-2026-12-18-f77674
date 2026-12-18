package app.focusfilter.core

/**
 * Daily time limits. A limit target is either a section ("ig.reels", "sc.spotlight", ...) or a whole app ("app:<package>").
 * Settings only hold the limits (minutes per day); the time used today lives apart from Settings, because it
 * changes every few seconds and is not something the delay rules apply to.
 */
object Limits {
    const val MAX_MINUTES = 1440
    const val MAX_LIMITS = 40

    val sectionKeys = listOf(
        Features.IG_REELS, Features.IG_EXPLORE, Features.IG_STORIES, Features.IG_HOME,
        Features.SC_STORIES, Features.SC_SPOTLIGHT
    )

    fun appKey(pkg: String) = "app:$pkg"
    /** The counter for an AI category such as "games" (written rules only). */
    fun catKey(category: String) = "cat:" + category.trim().lowercase()
    fun categoryOf(key: String): String? = if (key.startsWith("cat:")) key.removePrefix("cat:") else null
    fun packageOf(key: String): String? = if (key.startsWith("app:")) key.removePrefix("app:") else null

    fun validKey(key: String) =
        key in sectionKeys || (key.startsWith("app:") && SettingsCodec.validPackage(key.removePrefix("app:")))

    fun sectionLabel(key: String): String? = when (key) {
        Features.IG_REELS -> "Instagram Reels"
        Features.IG_EXPLORE -> "Instagram search / Explore"
        Features.IG_STORIES -> "Instagram Stories"
        Features.IG_HOME -> "Instagram home feed"
        Features.SC_STORIES -> "Snapchat Stories"
        Features.SC_SPOTLIGHT -> "Snapchat Spotlight"
        else -> categoryOf(key)?.let { "\"$it\"" }
    }

    /** "2026-10-17" in the person's time zone: usage resets when this changes. */
    fun dayKey(now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()

    fun exceeded(s: Settings, usage: Map<String, Long>, key: String): Boolean {
        val minutes = s.limits[key] ?: return false
        return (usage[key] ?: 0L) >= minutes * 60_000L
    }

    /** Adds the "w:<key>" weekly totals (this day plus the six before it) to a map of per-day usage. */
    fun withWeekly(days: Map<String, Map<String, Long>>, today: String): Map<String, Long> {
        val out = HashMap<String, Long>()
        val t = java.time.LocalDate.parse(today)
        for ((day, m) in days) {
            val d = try { java.time.LocalDate.parse(day) } catch (e: Exception) { continue }
            val age = java.time.temporal.ChronoUnit.DAYS.between(d, t)
            if (age < 0 || age > 6) continue
            for ((k, v) in m) out["w:$k"] = (out["w:$k"] ?: 0L) + v
            if (age == 0L) out.putAll(m)
        }
        return out
    }

    fun usedMinutes(ms: Long) = ms / 60_000L

    /**
     * True when a block switch already covers this target, so its time limit can never count anything:
     * the section's own switch, or the "block the whole app" switch for its app.
     */
    fun overriddenBySwitch(s: Settings, key: String): Boolean {
        val pkg = packageOf(key) ?: Features.packageOf(key)
        val appSwitch = when (pkg) {
            Packages.INSTAGRAM -> s.isOn(Features.IG_APP)
            Packages.SNAPCHAT -> s.isOn(Features.SC_APP)
            else -> false
        }
        return appSwitch || (key in sectionKeys && s.isOn(key))
    }

    /** "18 min left", "less than a minute left" or "limit reached". */
    fun describeLeft(usedMs: Long, minutes: Int): String {
        val left = minutes * 60_000L - usedMs
        return when {
            left <= 0L -> "limit reached"
            left < 60_000L -> "under a minute left"
            else -> "${(left + 59_999L) / 60_000L} min left"
        }
    }

    fun describeUsed(ms: Long, minutes: Int) = "${usedMinutes(ms)} of $minutes min used today"
}
