package app.focusfilter.core

/**
 * The shared "focus-rules" v1 file (one rule file for the browser extension, the Mac app and this app).
 *
 * Reading: every entry is validated and turned into this app's own command lines, or skipped with a reason. This app can't
 * see web pages, so a site becomes a rule only where it is a known app's website (instagram.com → Instagram, and so on).
 * Nothing in a file loosens by itself: new lines tighten at once; a line that an earlier import made and the file no longer
 * has is removed through the normal delay (see [changes]).
 *
 * Writing: [export] merges into an existing file, keeping what other programs wrote.
 */
object SharedRules {
    const val FORMAT = "focus-rules"
    const val VERSION = 1L
    const val MAX_ENTRIES = 200

    data class Plan(val lines: List<String>, val skipped: List<String>, val error: String? = null)

    /** Known websites and the app that is the same service. Subdomains match. */
    private val SITE_APPS = linkedMapOf(
        "instagram.com" to "com.instagram.android", "snapchat.com" to "com.snapchat.android", "reddit.com" to "com.reddit.frontpage",
        "youtube.com" to "com.google.android.youtube", "youtu.be" to "com.google.android.youtube", "tiktok.com" to "com.zhiliaoapp.musically",
        "twitter.com" to "com.twitter.android", "x.com" to "com.twitter.android", "facebook.com" to "com.facebook.katana",
        "netflix.com" to "com.netflix.mediaclient", "twitch.tv" to "tv.twitch.android.app", "pinterest.com" to "com.pinterest",
        "linkedin.com" to "com.linkedin.android", "discord.com" to "com.discord"
    )
    /** A site path that is one section of an app here. */
    private val PATH_SECTIONS = mapOf(
        "instagram.com" to mapOf("/reels" to "instagram/reels", "/explore" to "instagram/explore", "/stories" to "instagram/stories"),
        "snapchat.com" to mapOf("/spotlight" to "snapchat/spotlight")
    )
    private val hostRe = Regex("^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
    private val timeRe = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$")

    /** A host as the file means it: lower-case, no scheme, no `www.`. Null if it isn't a bare host name. */
    fun cleanHost(h: String): String? {
        val x = h.trim().lowercase().removePrefix("www.")
        return if (hostRe.matches(x)) x else null
    }

    /** A path prefix as the file defines it: decoded, `//` collapsed, `.`/`..` resolved, lower-case, starting with `/`. Null if invalid. */
    fun cleanPath(p: String): String? {
        if (!p.startsWith("/") || p.length > 200) return null
        val dec = try { java.net.URLDecoder.decode(p.replace("+", "%2B"), "UTF-8") } catch (e: Exception) { return null }.lowercase()
        if (dec.any { it.code < 32 }) return null
        val out = ArrayList<String>()
        for (seg in dec.split('/')) when (seg) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1); else -> out.add(seg) }
        return "/" + out.joinToString("/")
    }

    private fun appFor(host: String): Pair<String, String>? =
        SITE_APPS.entries.firstOrNull { host == it.key || host.endsWith("." + it.key) }?.let { it.key to it.value }

    /** The command target for a site entry: a section (instagram/reels) or an app package, or a reason it can't be one. */
    private fun target(site: String, path: String?): Pair<String?, String?> {
        val host = cleanHost(site) ?: return null to "\"$site\" isn't a bare host name"
        val (domain, pkg) = appFor(host) ?: return null to "$host isn't a site this app can block (it has no browser blocking)"
        val p = path?.let { cleanPath(it) ?: return null to "path \"$it\" is invalid" }
        if (p == null || p == "/") return pkg to null
        val sec = PATH_SECTIONS[domain]?.get(p.trimEnd('/'))
        return if (sec != null) sec to null else null to "$host$p: no matching section in the app"
    }

    private fun mapOrNull(v: Any?): Map<*, *>? = v as? Map<*, *>
    private fun listOf(v: Any?): List<Any?> = (v as? List<*>) ?: emptyList<Any?>()

    fun parse(text: String): Plan {
        val root = try { Json.parse(text) } catch (e: JsonException) { return Plan(emptyList(), emptyList(), "That isn't valid JSON.") } as? Map<*, *>
            ?: return Plan(emptyList(), emptyList(), "That isn't a focus-rules file.")
        if (root["format"] != FORMAT) return Plan(emptyList(), emptyList(), "That isn't a focus-rules file.")
        val ver = (root["version"] as? Number)?.toLong()
        if (ver == null || ver < 1) return Plan(emptyList(), emptyList(), "The file has no usable version.")
        if (ver > VERSION) return Plan(emptyList(), emptyList(), "This file is version $ver; this app only knows version $VERSION. Update the app.")
        val lines = LinkedHashSet<String>(); val skipped = ArrayList<String>()
        fun add(l: String, what: String) {
            if (RuleText.parseLine(l) is RuleText.Parsed.RuleLine) lines.add(l) else skipped.add("$what: not a valid rule here")
        }
        for (e in listOf(root["block"]).take(MAX_ENTRIES)) {
            val m = mapOrNull(e) ?: run { skipped.add("a block entry that isn't an object"); null } ?: continue
            val (t, why) = target(m["site"] as? String ?: "", m["path"] as? String)
            if (t == null) skipped.add(why ?: "a block entry") else add("block $t", "block $t")
        }
        for (e in listOf(root["limit"]).take(MAX_ENTRIES)) {
            val m = mapOrNull(e) ?: run { skipped.add("a limit entry that isn't an object"); null } ?: continue
            val mins = (m["minutes"] as? Number)?.toDouble()?.takeIf { it == Math.floor(it) && it > 0 }?.toInt()
            val per = m["per"] as? String
            if (mins == null || per !in setOf("day", "week")) { skipped.add("a limit with bad minutes or per"); continue }
            val (t, why) = target(m["site"] as? String ?: "", m["path"] as? String)
            if (t == null) { skipped.add(why ?: "a limit entry"); continue }
            limitLine(t, mins, per!!)?.let { add(it, "limit $t") } ?: skipped.add("limit $t: $mins minutes per $per is out of range")
        }
        for (e in listOf(root["downtime"]).take(MAX_ENTRIES)) {
            val m = mapOrNull(e) ?: run { skipped.add("a downtime entry that isn't an object"); null } ?: continue
            val a = m["from"] as? String; val b = m["to"] as? String
            if (a == null || b == null || !timeRe.matches(a) || !timeRe.matches(b) || a == b) { skipped.add("a downtime window that isn't HH:MM to HH:MM"); continue }
            add("downtime $a-$b daily", "downtime $a-$b")
            add("block everything when downtime", "block everything in downtime")
        }
        val android = mapOrNull(root["apps"])?.get("android")
        for (e in listOf(android).take(MAX_ENTRIES)) {
            val m = mapOrNull(e) ?: continue
            val pkg = m["package"] as? String
            if (pkg == null || !SettingsCodec.validPackage(pkg)) { skipped.add("an android entry with a bad package name"); continue }
            when (m["action"]) {
                "block" -> add("block $pkg", "block $pkg")
                "limit" -> {
                    val mins = (m["minutes"] as? Number)?.toDouble()?.takeIf { it == Math.floor(it) && it > 0 }?.toInt()
                    val per = m["per"] as? String ?: "day"
                    val l = if (mins != null && per in setOf("day", "week")) limitLine(pkg, mins, per) else null
                    if (l != null) add(l, "limit $pkg") else skipped.add("limit $pkg: bad minutes")
                }
                else -> skipped.add("$pkg: action ${m["action"]} isn't understood")
            }
        }
        return Plan(lines.toList(), skipped)
    }

    private fun limitLine(target: String, mins: Int, per: String): String? {
        val max = if (per == "week") RuleText.MAX_WEEK_MIN else 1440
        if (mins !in 1..max) return null
        val dur = if (mins % 60 == 0) "${mins / 60}h" else "${mins}m"
        return "limit $target $dur" + (if (per == "week") " per week" else "")
    }

    /**
     * What to do to this phone's settings: add every line not already there (tightening, so instant), and remove lines a
     * previous import added that the file no longer has (loosening, so each waits the normal delay). [previous] is the set of
     * lines earlier imports added; lines the person wrote themselves are never removed by a file.
     */
    fun changes(cur: Settings, plan: Plan, previous: Set<String>): List<Change> {
        val out = ArrayList<Change>()
        for (l in plan.lines) if (l !in cur.rules && "# $l" !in cur.rules) out.add(Change.addRule(l))
        for (l in previous) if (l !in plan.lines && l in cur.rules) out.add(Change.removeRule(l))
        return out
    }

    private val blockRe = Regex("^block\\s+(\\S+)$")
    private val limitRe = Regex("^limit\\s+(\\S+)\\s+(\\d+)([mh])(?:\\s+per\\s+(day|week))?$")
    private val downRe = Regex("^downtime\\s+(\\d{1,2}):(\\d{2})-(\\d{1,2}):(\\d{2})\\s+daily$")

    private fun siteFor(section: String): Pair<String, String>? {
        for ((d, m) in PATH_SECTIONS) for ((p, s) in m) if (s == section) return d to p
        return null
    }

    /** Merges this app's blocks, limits and downtime into [existing] (a focus-rules file, or null to start fresh). Null result + message on refusal. */
    fun export(s: Settings, existing: String?, nowIso: String, generatedBy: String): Pair<String?, String> {
        val root = LinkedHashMap<String, Any?>()
        if (existing != null && existing.isNotBlank()) {
            val old = try { Json.parse(existing) } catch (e: JsonException) { return null to "The file to merge into isn't valid JSON." } as? Map<*, *>
                ?: return null to "The file to merge into isn't a focus-rules file."
            if (old["format"] != FORMAT) return null to "The file to merge into isn't a focus-rules file."
            val v = (old["version"] as? Number)?.toLong() ?: 0L
            if (v > VERSION) return null to "That file is version $v; this app only writes version $VERSION."
            for ((k, x) in old) if (k is String) root[k] = x
        }
        root["format"] = FORMAT; root["version"] = VERSION; root["generatedAt"] = nowIso; root["generatedBy"] = generatedBy
        val block = ArrayList<Any?>(listOf(root["block"])); val limit = ArrayList<Any?>(listOf(root["limit"])); val down = ArrayList<Any?>(listOf(root["downtime"]))
        val mine = ArrayList<Any?>()
        fun addUnique(l: ArrayList<Any?>, e: Map<String, Any?>) { if (l.none { Json.stringify(it) == Json.stringify(e) }) l.add(e) }
        for (raw in s.rules) {
            val line = raw.trim().replace(Regex("\\s+"), " ")
            blockRe.matchEntire(line)?.let { m ->
                val t = m.groupValues[1]
                val site = siteFor(t)
                if (site != null) addUnique(block, linkedMapOf("site" to site.first, "path" to site.second))
                else if (SettingsCodec.validPackage(t)) mine.add(linkedMapOf("package" to t, "action" to "block"))
            }
            limitRe.matchEntire(line)?.let { m ->
                val t = m.groupValues[1]
                val mins = m.groupValues[2].toIntOrNull()?.let { if (m.groupValues[3] == "h") it * 60 else it } ?: return@let
                val per = m.groupValues[4].ifEmpty { "day" }
                val site = siteFor(t)
                if (site != null) addUnique(limit, linkedMapOf("site" to site.first, "path" to site.second, "minutes" to mins, "per" to per))
                else if (SettingsCodec.validPackage(t)) mine.add(linkedMapOf("package" to t, "action" to "limit", "minutes" to mins, "per" to per))
            }
            downRe.matchEntire(line)?.let { m ->
                fun f(h: String, mi: String) = h.padStart(2, '0') + ":" + mi
                addUnique(down, linkedMapOf("from" to f(m.groupValues[1], m.groupValues[2]), "to" to f(m.groupValues[3], m.groupValues[4])))
            }
        }
        root["block"] = block; root["limit"] = limit; root["downtime"] = down
        val apps = LinkedHashMap<String, Any?>()
        (root["apps"] as? Map<*, *>)?.forEach { (k, x) -> if (k is String) apps[k] = x }
        apps["android"] = mine
        root["apps"] = apps
        if (root["skipped"] == null) root["skipped"] = 0L
        return Json.stringify(root) to "ok"
    }

    // ---------------------------------------------------------------- the copy kept for reinstalls

    /** The committed copy of the extension's file, and a looser one waiting out the delay. */
    data class Snapshot(val committed: String?, val pending: String?, val due: Long)

    private class Norm(val blocks: Set<String>, val limits: Map<String, Int>, val covered: BooleanArray)

    private fun norm(text: String): Norm? {
        val root = try { Json.parse(text) } catch (e: JsonException) { return null } as? Map<*, *> ?: return null
        val blocks = HashSet<String>(); val limits = HashMap<String, Int>(); val cov = BooleanArray(1440)
        fun site(m: Map<*, *>): String? {
            val h = cleanHost(m["site"] as? String ?: return null) ?: return null
            val p = (m["path"] as? String)?.let { cleanPath(it) ?: return null }?.trimEnd('/') ?: ""
            return "$h|$p"
        }
        for (e in listOf(root["block"])) (e as? Map<*, *>)?.let { m -> site(m)?.let { blocks.add("s:$it") } }
        for (e in listOf(root["limit"])) (e as? Map<*, *>)?.let { m ->
            val k = site(m); val mins = (m["minutes"] as? Number)?.toInt(); val per = m["per"] as? String
            if (k != null && mins != null && per != null) limits["s:$k|$per"] = minOf(limits["s:$k|$per"] ?: Int.MAX_VALUE, mins)
        }
        for (e in listOf(root["downtime"])) (e as? Map<*, *>)?.let { m ->
            val a = m["from"] as? String; val b = m["to"] as? String
            if (a != null && b != null && timeRe.matches(a) && timeRe.matches(b)) {
                val f = a.substring(0, 2).toInt() * 60 + a.substring(3).toInt(); val to = b.substring(0, 2).toInt() * 60 + b.substring(3).toInt()
                var x = f; while (x != to) { cov[x] = true; x = (x + 1) % 1440 }
            }
        }
        for (e in listOf((root["apps"] as? Map<*, *>)?.get("android"))) (e as? Map<*, *>)?.let { m ->
            val pkg = m["package"] as? String
            if (pkg != null && SettingsCodec.validPackage(pkg)) when (m["action"]) {
                "block" -> blocks.add("p:$pkg")
                "limit" -> { val mins = (m["minutes"] as? Number)?.toInt(); val per = m["per"] as? String ?: "day"; if (mins != null) limits["p:$pkg|$per"] = minOf(limits["p:$pkg|$per"] ?: Int.MAX_VALUE, mins) }
            }
        }
        return Norm(blocks, limits, cov)
    }

    /** Whether [new] restricts less than [old]: a block gone, a limit raised or gone, or downtime hours uncovered. */
    fun loosens(old: String?, new: String): Boolean {
        if (old == null) return false
        val a = norm(old) ?: return false
        val b = norm(new) ?: return true
        if (a.blocks.any { it !in b.blocks }) return true
        if (a.limits.any { (k, v) -> (b.limits[k] ?: Int.MAX_VALUE) > v }) return true
        for (i in 0 until 1440) if (a.covered[i] && !b.covered[i]) return true
        return false
    }

    /**
     * A file arrives from the extension. Anything that restricts as much as the committed copy replaces it; anything looser
     * waits [delaySec] (and must arrive again unchanged after it) before it replaces it. Deleting the extension and
     * reinstalling it therefore gets the committed copy back, never an empty one.
     */
    fun onPut(st: Snapshot, new: String, now: Long, delaySec: Long): Snapshot {
        if (!loosens(st.committed, new)) return Snapshot(new, null, 0L)
        if (delaySec <= 0L) return Snapshot(new, null, 0L)
        if (st.pending != null && sameFile(st.pending, new)) return if (now >= st.due) Snapshot(new, null, 0L) else st
        return Snapshot(st.committed, new, now + delaySec * 1000L)
    }

    private fun sameFile(a: String, b: String): Boolean {
        val x = norm(a); val y = norm(b)
        return x != null && y != null && x.blocks == y.blocks && x.limits == y.limits && x.covered.contentEquals(y.covered)
    }
}
