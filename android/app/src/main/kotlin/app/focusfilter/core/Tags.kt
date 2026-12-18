package app.focusfilter.core

/**
 * Corrections the person makes to the AI's category tags. An entry is "package|category" (add the tag)
 * or "package|-category" (take it off). They go through the delay engine like any other setting, so
 * a wrong tag can't be wiped quickly to dodge a rule.
 */
object Tags {
    const val MAX_ENTRIES = 300

    data class Entry(val pkg: String, val category: String, val remove: Boolean)

    fun parse(v: String): Entry? {
        val i = v.indexOf('|')
        if (i <= 0) return null
        val pkg = v.substring(0, i).trim()
        var cat = v.substring(i + 1).trim().lowercase()
        val remove = cat.startsWith("-")
        if (remove) cat = cat.substring(1).trim()
        if (pkg.isEmpty() || !pkg.contains('.') || pkg.any { it.isWhitespace() }) return null
        if (cat.isEmpty() || cat.length > 40 || cat.any { it == '"' || it == '|' || it == '\n' }) return null
        return Entry(pkg, cat, remove)
    }

    fun add(pkg: String, cat: String) = pkg + "|" + cat.trim().lowercase()
    fun remove(pkg: String, cat: String) = pkg + "|-" + cat.trim().lowercase()

    /** The AI's tags with the person's corrections applied. */
    fun merge(ai: Map<String, List<String>>, entries: List<String>): Map<String, List<String>> {
        if (entries.isEmpty()) return ai
        val out = HashMap<String, MutableList<String>>()
        for ((k, v) in ai) out[k] = v.toMutableList()
        for (e in entries.mapNotNull { parse(it) }) {
            val l = out.getOrPut(e.pkg) { ArrayList() }
            if (e.remove) l.remove(e.category) else if (e.category !in l) l.add(e.category)
        }
        return out
    }
}
