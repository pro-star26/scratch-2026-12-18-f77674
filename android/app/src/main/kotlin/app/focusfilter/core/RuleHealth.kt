package app.focusfilter.core

import java.time.Instant
import java.time.ZoneId

/**
 * Instagram and Snapchat change their screens now and then, and the section blocks read those screens. A block that
 * has quietly stopped matching looks the same as one that is working and never needed, so this watches for the
 * difference: time spent in the app with the block on, and not once caught.
 */
object RuleHealth {
    /** Hours in the app, with the block on, since it last caught something, before the warning appears. */
    const val OPEN_MS_WARN = 3L * 3_600_000L

    val featuresByPackage: Map<String, List<String>> = mapOf(
        Packages.INSTAGRAM to listOf(Features.IG_REELS, Features.IG_EXPLORE, Features.IG_STORIES, Features.IG_HOME),
        Packages.SNAPCHAT to listOf(Features.SC_STORIES, Features.SC_SPOTLIGHT, Features.SC_PUBLIC)
    )

    fun appName(pkg: String) = if (pkg == Packages.INSTAGRAM) "Instagram" else if (pkg == Packages.SNAPCHAT) "Snapchat" else pkg

    private fun day(ms: Long, zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()

    /** A warning line, or null when there is nothing to worry about. */
    fun warning(feature: String, pkg: String, openMs: Long, lastHitAt: Long, updatedAt: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (openMs < OPEN_MS_WARN) return null
        val hours = openMs / 3_600_000L
        val label = Features.label(feature).removePrefix("Block ")
        val since = if (lastHitAt > 0L) "since " + day(lastHitAt, zone) else "yet"
        val updated = if (updatedAt > lastHitAt && updatedAt > 0L) " ${appName(pkg)} was updated on ${day(updatedAt, zone)}, so its screens may have changed." else ""
        return "\"$label\" hasn't caught anything $since, although ${appName(pkg)} was open for about $hours hours with it on.$updated " +
            "If you did open that screen, it may no longer be recognised: use Advanced → Capture next screen on it and send the capture so the rule can be fixed."
    }
}
