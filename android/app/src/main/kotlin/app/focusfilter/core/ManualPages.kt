package app.focusfilter.core

/** Splits the plain-text manual into sections and entries, so the screen can lay it out. */
object ManualPages {
    /** [kind] is "term" (a command and what it does), "example" (what you want, the line, a note), "code" or "text". */
    data class Entry(val kind: String, val head: String = "", val body: String = "", val note: String = "")
    data class Section(val title: String, val entries: List<Entry>)

    private val gap = Regex("\\s{2,}")

    private fun titleCase(s: String): String = s.lowercase().replaceFirstChar { it.uppercase() }.replace(Regex("\\bai\\b"), "AI")

    fun parse(text: String): List<Section> {
        val out = ArrayList<Section>()
        var title = "About written rules"
        var entries = ArrayList<Entry>()
        fun close() { if (entries.isNotEmpty()) out.add(Section(title, entries)); entries = ArrayList() }
        fun code(line: String) {
            val last = entries.lastOrNull()
            if (last?.kind == "code") entries[entries.size - 1] = last.copy(body = last.body + "\n" + line)
            else entries.add(Entry("code", body = line))
        }
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val indent = raw.length - raw.trimStart().length
            if (indent == 0 && line == line.uppercase() && line.any { it.isLetter() }) {
                close()
                title = if (line == "WRITTEN RULES") "About written rules" else titleCase(line)
                continue
            }
            val parts = line.split(gap, 2)
            when {
                indent >= 6 || title == "Shape" -> code(line)
                indent == 0 -> entries.add(Entry("text", body = line))
                title == "Examples" && parts.size == 2 -> {
                    val rest = parts[1].split(gap, 2)
                    entries.add(Entry("example", parts[0].removeSuffix(":"), rest[0], rest.getOrElse(1) { "" }.trim().removeSurrounding("(", ")")))
                }
                title != "Examples" && parts.size == 2 -> entries.add(Entry("term", parts[0], parts[1]))
                else -> entries.add(Entry("text", body = line))
            }
        }
        close()
        return out
    }

    /** The sections and entries that mention every word of [query]; all of them when it is blank. */
    fun search(sections: List<Section>, query: String): List<Section> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return sections
        return sections.mapNotNull { s ->
            val hit = s.entries.filter { e -> val hay = (s.title + " " + e.head + " " + e.body + " " + e.note).lowercase(); words.all { it in hay } }
            if (hit.isEmpty()) null else Section(s.title, hit)
        }
    }
}
