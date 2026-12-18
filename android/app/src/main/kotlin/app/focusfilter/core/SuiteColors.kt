package app.focusfilter.core

/**
 * The Focus Filter Suite colours (SUITE-SPEC §3), the same on the Mac app and the extension.
 * Every colour the Android app draws with comes from here; nothing else hard-codes a colour.
 */
object SuiteColors {
    class Palette(
        val accent: Int, val red: Int, val orange: Int, val green: Int,
        val background: Int, val surface: Int, val line: Int, val text: Int, val muted: Int
    ) {
        /** Chips, segmented controls and other filled controls: the line colour. */
        val fill get() = line
        /** Text and arrows that can't be used right now: half way from muted text to the background. */
        val disabled get() = mix(muted, background, 0.45f)
        /** The bar along the bottom: half way from the background to the line colour. */
        val panel get() = mix(background, line, 0.35f)
    }

    val LIGHT = Palette(
        accent = 0xFF0062CC.toInt(), red = 0xFFC4231A.toInt(), orange = 0xFF9A5200.toInt(), green = 0xFF1E7A34.toInt(),
        background = 0xFFF2F2F7.toInt(), surface = 0xFFFFFFFF.toInt(), line = 0xFFE3E3E8.toInt(),
        text = 0xFF111113.toInt(), muted = 0xFF5F5F64.toInt()
    )
    val DARK = Palette(
        accent = 0xFF4A9CFF.toInt(), red = 0xFFFF6961.toInt(), orange = 0xFFFFA53D.toInt(), green = 0xFF4CD471.toInt(),
        background = 0xFF111113.toInt(), surface = 0xFF1F1F22.toInt(), line = 0xFF35353A.toInt(),
        text = 0xFFF4F4F6.toInt(), muted = 0xFFA4A4AB.toInt()
    )

    fun of(dark: Boolean): Palette = if (dark) DARK else LIGHT

    /** Text and ticks on an accent-coloured fill. */
    const val ON_ACCENT = 0xFFFFFFFF.toInt()
    /** The "Minimal" block screen style: plain black, by choice. */
    const val BLACK = 0xFF000000.toInt()
    /** The app icon: a white padlock on this navy gradient, top to bottom. */
    const val ICON_TOP = 0xFF2F4680.toInt()
    const val ICON_BOTTOM = 0xFF1C2547.toInt()

    /** The accent colours you can pick (Settings > Look): the suite's accent, then its green, orange and red. */
    val accentNames = listOf("Blue", "Green", "Orange", "Red")
    fun accent(p: Palette, i: Int): Int = when (i) { 1 -> p.green; 2 -> p.orange; 3 -> p.red; else -> p.accent }
    /** Saved choices from the old nine-colour list: green, orange and red keep their meaning; the rest become Blue. */
    fun accentFromOld(old: Int): Int = when (old) { 6 -> 1; 5 -> 2; 4 -> 3; else -> 0 }

    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(sh: Int) = (((a shr sh) and 255) * (1f - t) + ((b shr sh) and 255) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** "#RRGGBB" for logs and tests. */
    fun hex(c: Int): String = "#%06X".format(c and 0xFFFFFF)
}
