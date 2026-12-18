package app.focusfilter.core

/** What to colour in the commands editor, and which lines to mark as wrong. Pure, so it is tested like the rest of the rules. */
object RuleHighlight {
    enum class Kind { BLOCK, ALLOW, ACTION, KEYWORD, STRING, NUMBER, COMMENT }
    data class Span(val start: Int, val end: Int, val kind: Kind)

    private val keywords = setOf(
        "when", "delay", "trial", "until", "priority", "over", "per", "and", "or", "not", "off", "group", "usage", "strikes",
        "weekdays", "weekends", "mon", "tue", "wed", "thu", "fri", "sat", "sun", "day", "week", "downtime", "app", "host", "site", "wifi", "near", "focus", "extension", "browser", "except", "charging", "driving", "calendar", "bluetooth", "start", "break", "strict", "until", "only", "for", "messages"
    )
    private val tokenRe = Regex("\"[^\"]*\"?|#.*|[^\\s\"#]+")
    private val numberRe = Regex("^(\\d{1,2}:\\d{2}(-\\d{1,2}:\\d{2})?|\\d+[dhm]+(\\d+[hm])*|-?\\d+|\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2})$")

    fun spans(line: String): List<Span> {
        val out = ArrayList<Span>()
        var first = true
        for (m in tokenRe.findAll(line)) {
            val t = m.value
            val kind: Kind? = when {
                t.startsWith("\"") -> Kind.STRING
                t.startsWith("#") -> Kind.COMMENT
                first -> when (t.lowercase().trimEnd(':')) {
                    "block" -> Kind.BLOCK
                    "allow" -> Kind.ALLOW
                    "group" -> Kind.KEYWORD
                    else -> if (t.lowercase().trimEnd(':') in RuleText.ACTIONS) Kind.ACTION else null
                }
                t.lowercase() in keywords -> Kind.KEYWORD
                numberRe.matches(t) -> Kind.NUMBER
                else -> null
            }
            if (!t.startsWith("#")) first = false else first = false
            if (kind != null) out.add(Span(m.range.first, m.range.last + 1, kind))
        }
        return out
    }

    /** Line number (from 0) to what is wrong with that line. Lines inside a `group` block are checked when saving, not here. */
    fun errors(text: String): Map<Int, String> {
        val lines = text.lines()
        val plain = ArrayList<String>()
        val plainIdx = ArrayList<Int>()
        var inGroup = false
        for ((i, l) in lines.withIndex()) {
            val t = l.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val indented = l[0] == ' ' || l[0] == '\t'
            if (!indented) inGroup = false
            if (!indented && t.lowercase().startsWith("group ")) { inGroup = true; continue }
            if (inGroup && indented) continue
            plain.add(t); plainIdx.add(i)
        }
        val defs = try { RuleText.buildDefs(plain) } catch (e: Exception) { null }
        val out = LinkedHashMap<Int, String>()
        for ((k, t) in plain.withIndex()) {
            val p = try { RuleText.parseLine(t, defs) } catch (e: Exception) { null }
            if (p is RuleText.Parsed.Error) out[plainIdx[k]] = p.message
        }
        return out
    }
}
