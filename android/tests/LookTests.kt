import app.focusfilter.core.*

/** SUITE-SPEC §8: the formatter's exact strings, the accents, type scale and radii. */
fun lookTests() {
    val D = Durations
    check("durations: 45 s", D.format(45_000L) == "45 s")
    check("durations: 12 m", D.format(12 * 60_000L) == "12 m")
    check("durations: 1 h 5 m", D.format(65 * 60_000L) == "1 h 5 m")
    check("durations: 2 d 3 h", D.format((51 * 60 + 20) * 60_000L) == "2 d 3 h")
    check("durations: largest two units only", D.format((3600 + 60) * 1000L) == "1 h 1 m")
    check("durations: a part minute counts as a whole one (12 m 5 s is 13 m)", D.format((12 * 60 + 5) * 1000L) == "13 m")
    check("durations: 59 m 1 s is 1 h", D.format((59 * 60 + 1) * 1000L) == "1 h")
    check("durations: 1 h 0 m 1 s is 1 h 1 m", D.format((3600 + 1) * 1000L) == "1 h 1 m")
    check("durations: 60 s exactly is 1 m, 61 s is 2 m", D.format(60_000L) == "1 m" && D.format(61_000L) == "2 m")
    check("durations: under a minute shows seconds", D.format(30_000L) == "30 s" && D.format(58_400L) == "59 s" && D.format(59_400L) == "1 m")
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

fun glanceTests() {
    val now = 1_766_100_000_000L
    val utc = java.time.ZoneId.of("UTC")
    val free = Defaults.settings()
    check("glance: nothing on is free", Glance.of(free, now, utc).state == Glance.State.FREE)
    val sess = free.copy(sessions = mapOf("study" to Session(now + 50 * 60_000L, true)))
    val g = Glance.of(sess, now, utc)
    check("glance: a running session is locked, until its end", g.state == Glance.State.LOCKED && g.until == now + 50 * 60_000L && g.reason == "Focus: study")
    check("glance: an ended session is not", Glance.of(free.copy(sessions = mapOf("study" to Session(now - 1, false))), now, utc).state == Glance.State.FREE)
    val lock = free.copy(sessions = mapOf(Change.LOCK_SESSION to Session(now + 3_600_000L, true)))
    check("glance: lock everywhere is locked", Glance.of(lock, now, utc).let { it.state == Glance.State.LOCKED && it.reason == "Locked" })
    val wait = free.copy(pending = listOf(Pending("a", Change.toggle(Features.IG_REELS, false), now - 1000, now + 12 * 60_000L), Pending("b", Change.toggle(Features.SC_APP, false), now, now + 3_600_000L)))
    val w = Glance.of(wait, now, utc)
    check("glance: a waiting change is waiting, until the first applies", w.state == Glance.State.WAITING && w.until == now + 12 * 60_000L && w.reason == "2 changes waiting")
    check("glance: locked beats waiting", Glance.of(sess.copy(pending = wait.pending), now, utc).state == Glance.State.LOCKED)
    val down = free.copy(schedules = listOf(SleepSchedule.makeOneOff(now - 60_000L, 30 * 60_000L)!!))
    check("glance: downtime is locked", Glance.of(down, now, utc).state == Glance.State.LOCKED)
    check("glance: colours are the state colours", Glance.color(Glance.State.FREE, SuiteColors.LIGHT) == SuiteColors.LIGHT.muted &&
        Glance.color(Glance.State.LOCKED, SuiteColors.DARK) == SuiteColors.DARK.red && Glance.color(Glance.State.WAITING, SuiteColors.LIGHT) == SuiteColors.LIGHT.orange)
    check("glance: words", Glance.State.values().map { it.word } == listOf("Free", "Locked", "Waiting"))
    check("waiting rows: Applies in 12 m", Glance.appliesIn(now + 12 * 60_000L, now) == "Applies in 12 m")
    check("waiting rows: partner words", Glance.WAITING_FOR_PARTNER == "Waiting for partner")
}

/** SUITE-SPEC §10: muted text is at least 4.5:1 on cards, in both themes (WCAG contrast). */
fun contrastTests() {
    fun lum(c: Int): Double {
        fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((c shr 16) and 255) + 0.7152 * ch((c shr 8) and 255) + 0.0722 * ch(c and 255)
    }
    fun ratio(a: Int, b: Int): Double { val la = lum(a); val lb = lum(b); return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05) }
    for ((name, p) in listOf("light" to SuiteColors.LIGHT, "dark" to SuiteColors.DARK)) {
        check("contrast: muted text on cards, $name (${"%.2f".format(ratio(p.muted, p.surface))}:1)", ratio(p.muted, p.surface) >= 4.5)
        check("contrast: muted text on the page, $name", ratio(p.muted, p.background) >= 4.5)
        check("contrast: body text on cards, $name", ratio(p.text, p.surface) >= 7.0)
        check("contrast: state colours on cards, $name", listOf(p.red, p.orange, p.green, p.accent).all { ratio(it, p.surface) >= 4.5 })
    }
}
