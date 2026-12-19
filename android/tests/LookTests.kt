import app.focusfilter.core.*

/** SUITE-SPEC §8: the formatter's exact strings, the accents, type scale and radii. */
fun lookTests() {
    val D = Durations
    check("durations: 45 s", D.format(45_000L) == "45 s")
    check("durations: 12 m", D.format(12 * 60_000L) == "12 m")
    check("durations: 1 h 5 m", D.format(65 * 60_000L) == "1 h 5 m")
    check("durations: 2 d 3 h", D.format((51 * 60 + 20) * 60_000L) == "2 d 3 h")
    check("durations: largest two units only", D.format((3600 + 61) * 1000L) == "1 h 1 m")
    check("durations: a zero second unit is left out", D.format(3 * 3600_000L) == "3 h" && D.format(2 * 86_400_000L) == "2 d")
    check("durations: zero and negative", D.format(0L) == "0 s" && D.format(-5_000L) == "0 s")
    check("durations: part of a second counts as one (never shows 0 s while time is left)", D.format(1L) == "1 s")
    check("durations: 59 s then 1 m", D.format(59_000L) == "59 s" && D.format(60_000L) == "1 m")
    check("durations: delays read the same way", Engine.formatSeconds(0L) == "none" && Engine.formatSeconds(1800L) == "30 m" && Engine.formatSeconds(3900L) == "1 h 5 m")
    val utc = java.time.ZoneId.of("UTC")
    check("times: 24-hour", D.clock(java.time.ZonedDateTime.of(2026, 12, 19, 21, 30, 0, 0, utc).toInstant().toEpochMilli(), utc) == "21:30")
    check("times: leading zero", D.clock(java.time.ZonedDateTime.of(2026, 12, 19, 7, 5, 0, 0, utc).toInstant().toEpochMilli(), utc) == "07:05")

    check("accents: five, in order", Look.accents.map { it.name } == listOf("Blue", "Indigo", "Purple", "Teal", "Graphite"))
    check("accents: light values", Look.accents.map { SuiteColors.hex(it.light) } == listOf("#0062CC", "#4B49C8", "#8A3FC7", "#00788A", "#4A4A50"))
    check("accents: dark values", Look.accents.map { SuiteColors.hex(it.dark) } == listOf("#4A9CFF", "#8583FF", "#C38BFF", "#3CC8D9", "#B8B8BF"))
    val state = listOf(SuiteColors.LIGHT, SuiteColors.DARK).flatMap { listOf(it.red, it.orange, it.green) }.toSet()
    check("accents: red, orange and green are never accents", Look.accents.none { it.light in state || it.dark in state })
    check("accents: default is Blue, the suite accent", Look.accentColor(0, false) == SuiteColors.LIGHT.accent && Look.accentColor(0, true) == SuiteColors.DARK.accent)
    check("accents: sync names", Look.accentIndex("teal") == 3 && Look.accentIndex("Graphite") == 4 && Look.accentIndex("#ff0000") == 0 && Look.accentIndex(null) == 0)
    check("accents: old saved choices become Blue, new ones are kept", Look.savedAccent(null, 2, null) == 0 && Look.savedAccent(2, 3, 6) == 2 && Look.savedAccent(9, null, null) == 4)
    check("look: theme and text size words", Look.themes == listOf("System", "Light", "Dark") && Look.textSizes == listOf("Small", "Default", "Large"))
    check("look: type scale", Look.TITLE == 28f && Look.HEADLINE == 17f && Look.BODY == 15f && Look.CAPTION == 13f && Look.MONO == 13f)
    check("look: radii", Look.CARD_RADIUS == 14 && Look.CONTROL_RADIUS == 10)
}
