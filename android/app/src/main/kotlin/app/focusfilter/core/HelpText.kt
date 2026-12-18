package app.focusfilter.core

/**
 * Help text across the suite is one plain sentence, then "More" for the rest (SUITE-SPEC §2).
 * [split] finds that first sentence in a longer explanation.
 */
object HelpText {
    private val END = Regex("""(?<=[.!?])\s+(?=[A-Z0-9"“(])|\n""")

    /** The first sentence and everything after it (empty when the text is one sentence). */
    fun split(text: String): Pair<String, String> {
        val t = text.trim()
        val m = END.find(t) ?: return t to ""
        val first = t.substring(0, m.range.first).trim()
        val rest = t.substring(m.range.last + 1).trim()
        return if (first.isEmpty()) t to "" else first to rest
    }
}
