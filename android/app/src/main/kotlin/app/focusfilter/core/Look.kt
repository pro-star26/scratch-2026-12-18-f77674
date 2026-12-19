package app.focusfilter.core

/**
 * Look, part 2 (SUITE-SPEC §8): the accents you can pick, the type scale and the corner radii, the same on all three
 * apps. Red, orange and green mean blocked, waiting and fine, so they are never accent choices.
 */
object Look {
    class Accent(val id: String, val name: String, val light: Int, val dark: Int)

    val accents = listOf(
        Accent("blue", "Blue", 0xFF0062CC.toInt(), 0xFF4A9CFF.toInt()),
        Accent("indigo", "Indigo", 0xFF4B49C8.toInt(), 0xFF8583FF.toInt()),
        Accent("purple", "Purple", 0xFF8A3FC7.toInt(), 0xFFC38BFF.toInt()),
        Accent("teal", "Teal", 0xFF00788A.toInt(), 0xFF3CC8D9.toInt()),
        Accent("graphite", "Graphite", 0xFF4A4A50.toInt(), 0xFFB8B8BF.toInt())
    )

    fun accentColor(i: Int, dark: Boolean): Int = accents[i.coerceIn(0, accents.size - 1)].let { if (dark) it.dark else it.light }

    /** The accent for a name in settings.json ("blue", "Teal"); anything else, a custom "#rrggbb" included, is Blue. */
    fun accentIndex(id: String?): Int = accents.indexOfFirst { it.id.equals(id?.trim(), ignoreCase = true) }.coerceAtLeast(0)

    /**
     * The saved accent. Earlier versions saved "accent2" (Blue, Green, Orange, Red) or "accent" (nine colours); green,
     * orange and red now mean state only, so every old choice becomes Blue. Only "accent3" is the new list.
     */
    @Suppress("UNUSED_PARAMETER")
    fun savedAccent(accent3: Int?, accent2: Int?, old: Int?): Int = (accent3 ?: 0).coerceIn(0, accents.size - 1)

    val themes = listOf("System", "Light", "Dark")
    val textSizes = listOf("Small", "Default", "Large")
    val textScales = listOf(0.9f, 1f, 1.14f)

    /** Type scale, sp. */
    const val TITLE = 28f
    const val HEADLINE = 17f
    const val BODY = 15f
    const val CAPTION = 13f
    const val MONO = 13f

    /** Corner radii, dp. Chips are fully round. */
    const val CARD_RADIUS = 14
    const val CONTROL_RADIUS = 10
}

/** The one duration and time formatter (SUITE-SPEC §8): `45 s`, `12 m`, `1 h 5 m`, `2 d 3 h`; times `21:30`. */
object Durations {
    /**
     * SUITE-SPEC §10, the same on all three tools: under a minute in seconds (a part second counts as one);
     * otherwise rounded UP to whole minutes (12 m 5 s is `13 m`), then the largest two of d, h, m with a zero second
     * unit left out. Negative counts as 0.
     */
    fun format(ms: Long): String {
        val s = (ms.coerceAtLeast(0L) + 999L) / 1000L
        if (s < 60) return "$s s"
        val m = (s + 59L) / 60L
        if (m < 60) return "$m m"
        val h = m / 60
        if (h < 24) return "$h h" + (m % 60).let { if (it == 0L) "" else " $it m" }
        return "${h / 24} d" + (h % 24).let { if (it == 0L) "" else " $it h" }
    }

    fun seconds(s: Long): String = format(s * 1000L)

    /** 24-hour time of day. */
    fun clock(ms: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val t = java.time.Instant.ofEpochMilli(ms).atZone(zone)
        return "%02d:%02d".format(t.hour, t.minute)
    }
}
