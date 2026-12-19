package app.focusfilter.core

/**
 * Two-way sync of rules.txt and settings.json (SUITE-SPEC §9), the same merge as the extension's
 * (extension/rules-sync.js mergeLines, extension/suite-core.js mergeDelays), as pure functions so they are tested here.
 *
 * Nothing in here changes this phone. The caller turns a [RulesPlan] and a [DelayPlan] into ordinary requests
 * through the delay engine, so a line or delay from another device tightens at once and loosens only after the delay,
 * exactly as if it had been typed here. Syncing can never loosen anything faster.
 */
object RulesMerge {
    const val FILE = "rules.txt"
    /** Words that start a line in the suite's rule language on some device. Used to keep lines from other devices. */
    val SUITE_VERBS = setOf(
        "block", "unblock", "allow", "limit", "ask", "hide", "unhide", "open", "lock", "session", "define", "use",
        "quiet", "check", "uncheck", "intent", "protect", "goal", "downtime", "pause", "notify", "redirect", "group"
    )

    enum class Kind { HERE, FOREIGN, BAD }

    /**
     * What this phone does with [line] from a rules file, read with the other lines [all] (for `define`s):
     * HERE runs on this phone; FOREIGN is suite language this phone can't run, kept and shown as "Not on this device";
     * BAD isn't a rule anywhere (the editor refuses it).
     */
    fun kind(line: String, all: List<String> = listOf(line)): Kind {
        val t = line.trim()
        if (t.isEmpty()) return Kind.BAD
        val parsed = try { RuleText.parseAll(all.map { it.trim() }.filter { it.isNotEmpty() && it != t } + t).last().parsed } catch (e: Exception) { RuleText.Parsed.Error("") }
        if (parsed !is RuleText.Parsed.Error) return Kind.HERE
        if (parsed.message == RuleText.CHROME_NOT_HERE) return Kind.FOREIGN   // a Mac's `require browser chrome`
        return if (foreignShape(t)) Kind.FOREIGN else Kind.BAD
    }

    /** A line written in the suite language by another device: a known first word (after an optional `[group]`) and something after it. */
    fun foreignShape(t: String): Boolean {
        if (t.length > RuleText.MAX_LINE_CHARS) return false
        val body = Regex("^\\[[a-z][a-z0-9_-]*]\\s+", RegexOption.IGNORE_CASE).replace(t, "")
        val words = body.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.size >= 2 && words[0].lowercase() in SUITE_VERBS
    }

    class Merged(val lines: List<String>, val notes: List<String>, val fromRemote: Int, val fromLocal: Int)

    /**
     * Three-way merge of two devices' rule lines. [base] = the lines both agreed on at the last sync (null the first
     * time). A line survives if either device has it, unless one device removed it since base. Two limits on the same
     * thing at the same times keep the smaller (stricter) one.
     */
    fun merge(base: List<String>?, local: List<String>, remote: List<String>): Merged {
        fun clean(a: List<String>) = a.map { it.trim() }.filter { it.isNotEmpty() }
        val b = base?.let { clean(it).toSet() }
        val l = clean(local); val r = clean(remote)
        val inL = l.toSet(); val inR = r.toSet()
        fun keep(x: String): Boolean {
            if (x !in inL && x !in inR) return false
            if (b != null && x in b && (x !in inL || x !in inR)) return false
            return true
        }
        val out = ArrayList<String>(); val seen = HashSet<String>()
        for (x in l) if (keep(x) && seen.add(x)) out.add(x)
        var prev: String? = null
        for (x in r) {
            if (keep(x) && seen.add(x)) {
                val at = if (prev != null) out.indexOf(prev) else -1
                if (at == -1) out.add(x) else out.add(at + 1, x)
            }
            prev = x
        }
        val notes = ArrayList<String>()
        val parsed = try { RuleText.parseAll(out).map { it.parsed } } catch (e: Exception) { out.map { RuleText.Parsed.Error("") } }
        val groups = LinkedHashMap<String, MutableList<Pair<Int, Int>>>()
        parsed.forEachIndexed { i, p ->
            val rule = (p as? RuleText.Parsed.RuleLine)?.rule ?: return@forEachIndexed
            if (rule.action != "limit" || rule.minutes <= 0) return@forEachIndexed
            val what = (rule.limitTarget?.let { listOf(it) } ?: rule.targets.orEmpty()).joinToString(",") { it.label() }
            val key = what + "|" + rule.whenC.toString() + "|" + rule.conditionalLimit
            groups.getOrPut(key) { ArrayList() }.add(i to rule.minutes)
        }
        val drop = HashSet<Int>()
        for (g in groups.values) if (g.size > 1) {
            val sorted = g.sortedBy { it.second }
            for (x in sorted.drop(1)) { drop.add(x.first); notes.add("kept the stricter limit: " + out[sorted[0].first] + " (dropped " + out[x.first] + ")") }
        }
        val lines = out.filterIndexed { i, _ -> i !in drop }
        return Merged(lines, notes, lines.count { it !in inL }, lines.count { it !in inR })
    }

    class RulesPlan(val adds: List<String>, val removes: List<String>, val foreign: List<String>)

    /**
     * What to ask the engine for so this phone matches [merged]. [effective] = this phone's lines with the changes
     * still waiting applied (what it will have); lines this phone can't run go to [RulesPlan.foreign] instead (they do
     * nothing here, so keeping or dropping them is neither tightening nor loosening on this phone).
     */
    fun plan(effective: List<String>, merged: List<String>): RulesPlan {
        val have = effective.map { it.trim() }.toSet()
        val want = merged.map { it.trim() }.filter { it.isNotEmpty() }
        val here = ArrayList<String>(); val foreign = ArrayList<String>()
        val parsed = try { RuleText.parseAll(want).map { it.parsed } } catch (e: Exception) { want.map { RuleText.Parsed.Error("") } }
        want.forEachIndexed { i, x ->
            if (parsed.getOrNull(i) !is RuleText.Parsed.Error) here.add(x) else if (foreignShape(x)) foreign.add(x)
        }
        val hereSet = here.toSet()
        return RulesPlan(here.filter { it !in have }, have.filter { it !in hereSet }, foreign)
    }

    /** The lines this phone will have once everything waiting applies: [rules] plus waiting adds, minus waiting removes and pauses. */
    fun effective(rules: List<String>, pending: List<Pending>): List<String> {
        val out = rules.map { it.trim() }.toMutableList()
        for (p in pending) when (p.change.kind) {
            Change.RULE_ADD -> if (p.change.value.trim() !in out) out.add(p.change.value.trim())
            Change.RULE_REMOVE -> out.remove(p.change.value.trim())
            Change.RULE_PAUSE -> { val i = out.indexOf(p.change.value.trim()); if (i >= 0) out[i] = "# " + out[i] }
        }
        return out
    }

    fun text(lines: List<String>) = lines.joinToString("\n") + "\n"
    fun lines(text: String) = text.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }
}

/** settings.json both ways: `delays` (minutes per suite group) and the cosmetic `settings` keys the Pixel shares. */
object SettingsMerge {
    class File(val delays: Map<String, Double>, val settings: Map<String, Any?>)

    fun parse(text: String): File? {
        if (text.length > 64_000) return null
        val m = try { Json.parse(text) as? Map<*, *> } catch (e: Exception) { null } ?: return null
        if (m["format"] != "ffs-settings") return null
        if (((m["version"] as? Number)?.toInt() ?: 1) > 1) return null
        val d = LinkedHashMap<String, Double>()
        (m["delays"] as? Map<*, *>)?.forEach { (k, v) ->
            val g = k as? String ?: return@forEach
            val n = (v as? Number)?.toDouble() ?: return@forEach
            if (n.isNaN() || n < 0 || !Regex("^[a-z][a-z0-9_-]{0,31}$").matches(g)) return@forEach
            d[g] = minOf(n, Engine.MAX_DELAY_SECONDS / 60.0)
        }
        val s = LinkedHashMap<String, Any?>()
        (m["settings"] as? Map<*, *>)?.forEach { (k, v) -> if (k is String) s[k] = v }
        return File(d, s)
    }

    fun write(delays: Map<String, Double>, settings: Map<String, Any?>, now: Long): String = Json.stringify(linkedMapOf<String, Any?>(
        "format" to "ffs-settings", "version" to 1, "updatedAt" to SuiteSync.iso(now),
        "delays" to delays.mapValues { (_, v) -> if (v == Math.floor(v)) v.toLong() else v }, "settings" to settings
    ))

    /** This phone's delays as suite groups, in minutes: [delaySeconds] gives the delay for one of this phone's groups. */
    fun localDelays(delaySeconds: (String) -> Long): Map<String, Double> =
        SuiteSync.groupMap.mapValues { (_, groups) -> groups.maxOf { delaySeconds(it) } / 60.0 }

    /**
     * Three-way per group against [base] (what this phone and the gist agreed last time): a group only one side changed
     * takes that side; both changed (or no base) takes the larger. Groups this phone doesn't have are kept as the gist has them.
     */
    fun mergeDelays(base: Map<String, Double>?, local: Map<String, Double>, remote: Map<String, Double>): Map<String, Double> {
        val out = LinkedHashMap(remote)
        for ((g, l) in local) {
            val r = remote[g]
            val b = base?.get(g)
            out[g] = when {
                r == null -> l
                b != null && same(l, b) -> r
                b != null && same(r, b) -> l
                else -> maxOf(l, r)
            }
        }
        return out
    }

    /** The delay changes that bring this phone to [merged]: the stricter of the suite groups that share a phone group. */
    fun delayChanges(s: Settings, merged: Map<String, Double>): List<Change> {
        val want = HashMap<String, Long>()
        for ((g, groups) in SuiteSync.groupMap) {
            val m = merged[g] ?: continue
            val secs = Math.round(m * 60).coerceIn(0L, Engine.MAX_DELAY_SECONDS)
            for (pg in groups) want[pg] = maxOf(want[pg] ?: 0L, secs)
        }
        return want.mapNotNull { (pg, secs) ->
            if (willBe(s, pg) == secs) return@mapNotNull null
            val c = Change.delay(pg, secs)
            if (s.pending.any { it.change == c }) null else c
        }
    }

    /** This phone's delay for [group] once a waiting change to it applies. */
    fun willBe(s: Settings, group: String): Long =
        s.pending.lastOrNull { it.change.kind == Change.DELAY && it.change.key == group }?.change?.value?.toLongOrNull() ?: s.delaySeconds(group)

    /** The shared look keys: theme ("system"|"light"|"dark") and accent (one of [Look.accents]' ids). Cosmetic only. */
    val LOOK_KEYS = listOf("theme", "accent")

    /**
     * Per key: only one side changed since [base] -> that side; no base -> the gist's (a new device joins the others);
     * both changed -> this phone's. Every other key in the gist's settings is kept as it is.
     */
    fun mergeSettings(base: Map<String, Any?>?, local: Map<String, Any?>, remote: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap(remote)
        for ((k, l) in local) {
            val r = remote[k]
            out[k] = when {
                r == null || r == l -> l
                base == null -> r
                base[k] == l -> r
                else -> l
            }
        }
        return out
    }

    fun themeName(i: Int) = when (i) { 1 -> "light"; 2 -> "dark"; else -> "system" }
    fun themeIndex(v: Any?) = when ((v as? String)?.lowercase()) { "light" -> 1; "dark" -> 2; else -> 0 }

    private fun same(a: Double, b: Double) = Math.abs(a - b) < 1e-6
}
