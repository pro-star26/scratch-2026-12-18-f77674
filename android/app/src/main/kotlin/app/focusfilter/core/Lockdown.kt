package app.focusfilter.core

/** What Protection needs in order to work. Missing any of them means the phone is locked down until it is back. */
enum class Need { ACCESSIBILITY, OVERLAY, USAGE }

/**
 * Decides when the phone is covered because something Protection depends on was switched off.
 * Pure logic: the Android layer supplies what is missing and which app is in front.
 */
object Lockdown {
    /** How long Settings stays reachable after the user taps a "turn it back on" button. */
    const val REPAIR_WINDOW_MS = 120_000L

    /** Never covered, so calls (including emergency calls), the notification shade and the system dialogs keep working. */
    val alwaysExempt = setOf(
        "com.android.systemui", "android",
        "com.android.server.telecom", "com.android.phone", "com.android.incallui",
        "com.google.android.dialer", "com.android.dialer", "com.samsung.android.incallui",
        "com.android.emergency"
    )

    /** With the accessibility service off, Settings stays reachable this long after you arrive there on your own. */
    const val SETTINGS_SESSION_MS = 10 * 60_000L

    /** When the repair window ends: the tapped-button window, or a Settings visit that began at [settingsSince]. */
    fun effectiveRepairUntil(fg: String?, repairUntil: Long, settingsSince: Long, repairPkgs: Set<String>): Long =
        if (fg != null && fg in repairPkgs && settingsSince > 0L) maxOf(repairUntil, settingsSince + SETTINGS_SESSION_MS) else repairUntil

    fun active(s: Settings, now: Long) = s.protection && !s.unlocked(now)

    /**
     * [fg] is the app in front, or null when it can't be known (Usage access is missing).
     * [exempt] are the apps that are never covered; [repairPkgs] are reachable while a repair window is open
     * (with an unknown app in front, the whole window is open).
     */
    fun shouldCover(
        missing: Set<Need>, fg: String?, exempt: Set<String>, repairPkgs: Set<String>,
        repairUntil: Long, now: Long, callActive: Boolean
    ): Boolean {
        if (missing.isEmpty()) return false
        if (callActive) return false
        if (fg != null && (fg in exempt || fg in alwaysExempt)) return false
        if (now < repairUntil && (fg == null || fg in repairPkgs)) return false
        return true
    }

    fun title(missing: Set<Need>): String =
        if (Need.ACCESSIBILITY in missing) "Accessibility is off" else "Permission needed"

    fun needName(n: Need) = when (n) {
        Need.ACCESSIBILITY -> "the Accessibility service"
        Need.OVERLAY -> "Display over other apps"
        Need.USAGE -> "Usage access"
    }

    fun message(missing: Set<Need>): String {
        val names = missing.sortedBy { it.ordinal }.map { needName(it) }
        val list = when (names.size) {
            1 -> names[0]
            2 -> names[0] + " and " + names[1]
            else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
        val stuck = if (Need.ACCESSIBILITY in missing) " If it already shows as on (or \"Not working\"), switch it off and on again." else ""
        return "Protection is on, so Focus Filter Suite needs $list switched on. Turn it back on to use your phone.$stuck Calls and the notification shade still work."
    }
}
