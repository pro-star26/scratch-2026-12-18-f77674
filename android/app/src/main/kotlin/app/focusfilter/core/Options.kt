package app.focusfilter.core

/**
 * Numeric options the person can tune: downtime brightness, the bedtime wind-down, the cool-off before loosening.
 * Each has a range and a direction. Moving a value the stricter way applies at once; moving it the looser way waits
 * for the delay of the group it belongs to, like every other loosening.
 */
object Options {
    const val DT_BRIGHT = "dt.bright"
    const val WD_MIN = "wd.min"
    const val WD_BRIGHT = "wd.bright"
    const val WD_MONO = "wd.mono"
    const val WD_EXTRA = "wd.extra"
    const val COOL_S = "cool.s"

    /** [higherLoosens]: a bigger number means fewer restrictions (brightness), so raising it waits. */
    data class Spec(val key: String, val label: String, val def: Int, val min: Int, val max: Int, val higherLoosens: Boolean, val unit: String, val group: String)

    val all = listOf(
        Spec(DT_BRIGHT, "Downtime brightness", 20, 1, 100, true, "%", Groups.SLEEP),
        Spec(WD_MIN, "Wind-down starts before downtime", 0, 0, 120, false, " min", Groups.SLEEP),
        Spec(WD_BRIGHT, "Wind-down brightness", 50, 1, 100, true, "%", Groups.SLEEP),
        Spec(WD_MONO, "Wind-down: black and white", 0, 0, 1, false, "", Groups.SLEEP),
        Spec(WD_EXTRA, "Wind-down: extra dim", 0, 0, 1, false, "", Groups.SLEEP),
        Spec(COOL_S, "Cool-off before loosening", 0, 0, 600, false, " s", Groups.GUARD)
    )

    fun spec(key: String): Spec? = all.firstOrNull { it.key == key }
    fun def(key: String): Int = spec(key)?.def ?: 0
    fun group(key: String): String = spec(key)?.group ?: Groups.GUARD
    fun value(s: Settings, key: String): Int = s.opts[key] ?: def(key)

    /** Brightness can be changed from the notification shade anyway, so changing it here never waits. */
    private val alwaysInstant = setOf(DT_BRIGHT, WD_BRIGHT)

    fun loosens(s: Settings, key: String, newValue: Int): Boolean {
        if (key in alwaysInstant) return false
        val sp = spec(key) ?: return true
        val cur = value(s, key)
        return if (sp.higherLoosens) newValue > cur else newValue < cur
    }

    /** 0 to 255 for Android's brightness setting. */
    fun level(percent: Int): Int = (percent.coerceIn(1, 100) * 255 / 100).coerceIn(1, 255)

    /** A yes/no option shows as On / Off. */
    fun show(sp: Spec, v: Int): String = if (sp.max == 1) (if (v == 1) "On" else "Off") else if (sp.key == WD_MIN && v == 0) "Off" else if (sp.key == COOL_S && v == 0) "Off" else v.toString() + sp.unit
}
