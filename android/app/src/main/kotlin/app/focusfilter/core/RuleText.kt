package app.focusfilter.core

import java.time.Instant
import java.time.ZoneId

/**
 * The written rule language (a port of the Firefox extension's 2.31 rules, with apps and sections in place of websites).
 *
 * One rule per line:      ACTION  WHAT…  [when CONDITION]  [delay 2h]      # comment
 *
 *   allow / block / unallow / unblock   WHAT = apps and sections, or `everything` / `otherwise`
 *   limit    TARGET  DURATION [when …]   a daily time allowance, e.g.  limit instagram/reels 30m
 *   check    CATEGORY, … [on APPS] [when …]   the AI review tags apps; blocks the ones in these categories
 *   uncheck  CATEGORY, … [on APPS] [when …]   cancels a check (an exception)
 *   hide     SECTION [when …]            e.g.  hide reels when weekdays
 *   unhide   SECTION [when …]            cancels a hide (an exception)
 *   downtime CONDITION                   defines when `downtime` is true (as well as your real downtime schedules)
 *   define   NAME = CONDITION            a named condition to use after `when`
 *
 * Targets: `instagram`, `snapchat`, a package name such as `com.reddit.frontpage`, and sections
 * `instagram/reels`, `instagram/explore`, `instagram/stories`, `instagram/home`, `snapchat/stories`,
 * `snapchat/public`, `snapchat/spotlight`.
 *
 * when CONDITION: 09:00-17:00 · weekdays · weekends · mon,tue · daily · downtime · usage TARGET over 20m ·
 *   app TARGET · combined with and / or / not / ( ). Two atoms side by side mean "and".
 *
 * Which rule wins: the most specific target beats a broader one (a section beats its app; an app beats `everything`).
 * `unblock` / `unallow` cancel a `block` / `allow` of the same or broader scope. At equal specificity, block beats allow.
 *
 * Tightening is instant and loosening waits: adding a restricting line or removing a loosening one is immediate;
 * adding `allow`, `unblock`, `uncheck`, `unhide` or removing a restricting line waits for its delay.
 */
object RuleText {
    const val MAX_LINES = 200
    const val MAX_LINE_CHARS = 240

    val ACTIONS = listOf("allow", "block", "unallow", "unblock", "limit", "check", "uncheck", "hide", "unhide", "downtime", "define", "intent", "session", "pause", "mute", "require", "open", "lock", "protect", "keepalive")
    private val RESERVED = listOf(
        "when", "and", "or", "not", "over", "delay", "on", "everything", "otherwise", "weekdays", "weekends", "daily",
        "downtime", "sleep", "usage", "app", "host", "site", "url", "sun", "mon", "tue", "wed", "thu", "fri", "sat",
        "wifi", "near", "focus", "charging", "driving", "calendar", "bluetooth"
    ) + ACTIONS
    val LOOSENERS = setOf("allow", "unblock", "uncheck", "unhide")
    private val DAY_WORDS = mapOf("sun" to 0, "mon" to 1, "tue" to 2, "wed" to 3, "thu" to 4, "fri" to 5, "sat" to 6)

    /** Section names for `hide` / `unhide`, and the switch each one stands for. */
    val HIDE_FEATURES = linkedMapOf(
        "reels" to Features.IG_REELS, "explore" to Features.IG_EXPLORE, "instagram-stories" to Features.IG_STORIES,
        "instagram-home" to Features.IG_HOME, "snapchat-stories" to Features.SC_STORIES,
        "public-stories" to Features.SC_PUBLIC, "spotlight" to Features.SC_SPOTLIGHT
    )

    private val SECTION_ALIASES = linkedMapOf(
        "instagram/reels" to Features.IG_REELS, "instagram/explore" to Features.IG_EXPLORE,
        "instagram/stories" to Features.IG_STORIES, "instagram/home" to Features.IG_HOME,
        "snapchat/stories" to Features.SC_STORIES, "snapchat/public" to Features.SC_PUBLIC,
        "snapchat/spotlight" to Features.SC_SPOTLIGHT
    )
    /** The command word for a section's switch ("instagram/reels" for the Reels switch), or null. */
    fun sectionAlias(key: String): String? = SECTION_ALIASES.entries.firstOrNull { it.value == key }?.key
    private val APP_ALIASES = mapOf("instagram" to Packages.INSTAGRAM, "snapchat" to Packages.SNAPCHAT)

    val sectionFeatures: List<String> = HIDE_FEATURES.values.toList()

    // ---------------------------------------------------------------- model

    /** An app, or one section of an app. */
    data class Target(val pkg: String, val section: String?, val category: String? = null) {
        /** A category target ("games") stands for every app the AI check has tagged with that category. */
        val score: Int get() = if (category != null) 6 else if (section == null) 11 else 21
        /** The key usage and limits are counted under (see [Limits]). */
        val key: String get() = category?.let { Limits.catKey(it) } ?: section ?: Limits.appKey(pkg)
        fun matches(p: String?, sec: String?, tags: List<String> = emptyList()): Boolean =
            if (category != null) tags.any { it.equals(category, true) } else p == pkg && (section == null || section == sec)
        fun label(): String = category?.let { "\"$it\"" } ?: SECTION_ALIASES.entries.firstOrNull { it.value == section }?.key
            ?: APP_ALIASES.entries.firstOrNull { it.value == pkg }?.key ?: pkg
    }

    sealed class Cond {
        object Always : Cond()
        data class AllOf(val parts: List<Cond>) : Cond()
        data class AnyOf(val parts: List<Cond>) : Cond()
        data class Not(val c: Cond) : Cond()
        data class Time(val fromMin: Int?, val toMin: Int?, val days: Set<Int>?) : Cond()
        object Down : Cond()
        data class Usage(val target: Target, val overMin: Int, val weekly: Boolean = false) : Cond()
        data class At(val target: Target) : Cond()
        /** More than [over] times the block screen came up for the app / category (today, or in the last 7 days). */
        data class Strikes(val target: Target, val over: Int, val weekly: Boolean = false) : Cond()
        /** True until [untilMs]: how a `trial` line switches itself off. */
        data class Before(val untilMs: Long) : Cond()
        /** Connected to the Wi-Fi network with this exact name. */
        data class Wifi(val ssid: String) : Cond()
        /** Within [radiusM] metres of a point. */
        data class Near(val lat: Double, val lon: Double, val radiusM: Int) : Cond()
        /** A focus session is running (the one called [name], or any when null). */
        data class Focus(val name: String?) : Cond()
        /** The phone is on a charger. */
        object Charging : Cond()
        /** In a car: car mode, or a car kit connected over Bluetooth. */
        object Driving : Cond()
        /** A calendar event is on now (whose title contains [word], when given). */
        data class Calendar(val word: String?) : Cond()
        /** An audio device with this Bluetooth name is connected. */
        data class Bluetooth(val name: String) : Cond()
    }

    data class Rule(
        val text: String,
        val action: String,
        val targets: List<Target>?,
        val whenC: Cond?,
        val delayMin: Int?,
        val cats: List<String> = emptyList(),
        /** For hide / unhide: the switch key of the section. */
        val section: String? = null,
        val minutes: Int = 0,
        val limitTarget: Target? = null,
        /** True for a `limit … when …` line, which acts as a block once the time is used up. */
        val conditionalLimit: Boolean = false,
        /** Decides a block/allow clash before specificity does: the higher number wins (default 0). */
        val priority: Int = 0,
        /** `session`: its name. */
        val name: String = "",
        /** `pause`: seconds to wait before the app opens (`minutes` is how long it then stays open). */
        val seconds: Int = 0,
        /** `session … strict`: can't be ended early. */
        val strict: Boolean = false,
        /** Rules a `session` line stands for while it runs (what it blocks, what it still allows). */
        val synth: List<Rule> = emptyList(),
        /** `lock`: the daily window (minutes after midnight) in which nothing that loosens can be started, and whether waiting timers stop counting in it. */
        val lockStart: Int = -1,
        val lockEnd: Int = -1,
        val lockPause: Boolean = false,
        /** Part of a `session`: the allow that lets its `only` apps through the session's own block, and that block. */
        val sessionAllow: Boolean = false,
        val blanket: Boolean = false,
        /** `require browser X`: the browser(s) named are the only ones that may show web pages; [exceptPkgs] are left alone. */
        val browserOnly: Boolean = false,
        val exceptPkgs: List<String> = emptyList(),
        /** `session … start 09:00 weekdays`: when it starts by itself (minutes after midnight, -1 = by hand) and on which days (bit 0 = Monday … bit 6 = Sunday). */
        val startMin: Int = -1,
        val startDays: Int = 0,
        /** `session … break 5m`: one break of this many minutes per day inside a running session (0 = none). */
        val breakMin: Int = 0,
        /** `session … break 5m every 25m`: the break comes by itself after every this many minutes (0 = taken by hand, once a day). */
        val breakEvery: Int = 0,
        /** `session … when calendar ["word"]`: runs while a matching calendar event does. */
        val calendar: Boolean = false,
        val calendarWord: String? = null
    )

    sealed class Parsed {
        object Blank : Parsed()
        object Comment : Parsed()
        data class Error(val message: String) : Parsed()
        data class RuleLine(val rule: Rule) : Parsed()
        data class Define(val name: String, val cond: Cond, val text: String) : Parsed()
    }

    private class RuleError(msg: String) : Exception(msg)

    /** How many parts a condition may have once every name in it is written out. Stops a chain of `define`s that doubles each time from making every check take forever. */
    const val MAX_COND_NODES = 400

    private fun condSize(c: Cond, memo: java.util.IdentityHashMap<Cond, Long>): Long {
        memo[c]?.let { return it }
        val n = when (c) {
            is Cond.AllOf -> 1L + c.parts.sumOf { condSize(it, memo) }
            is Cond.AnyOf -> 1L + c.parts.sumOf { condSize(it, memo) }
            is Cond.Not -> 1L + condSize(c.c, memo)
            else -> 1L
        }.coerceAtMost(1_000_000L)
        memo[c] = n
        return n
    }

    private fun checkComplexity(c: Cond?) {
        if (c != null && condSize(c, java.util.IdentityHashMap()) > MAX_COND_NODES) throw RuleError("That condition is too complicated once every name in it is written out (more than $MAX_COND_NODES parts). Simplify the `define`s it uses.")
    }
    private fun fail(msg: String): Nothing = throw RuleError(msg)

    // ---------------------------------------------------------------- tokens

    private fun stripComment(line: String): String {
        var inQ = false
        for (i in line.indices) {
            val ch = line[i]
            if (ch == '"') inQ = !inQ else if (ch == '#' && !inQ) return line.substring(0, i)
        }
        return line
    }

    private val tokenRe = Regex("\"[^\"]*\"|[()]|[^\\s()]+")
    private fun tokenize(line: String): List<String> = tokenRe.findAll(line).map { it.value }.toList()
    private fun unquote(t: String) = if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) t.substring(1, t.length - 1) else t

    private fun parseMinutes(t: String?): Int? {
        val s = (t ?: "").lowercase()
        if (Regex("^\\d+$").matches(s)) return s.toLongOrNull()?.coerceAtMost(100_000L)?.toInt()
        val m = Regex("^(?:(\\d+)h)?(?:(\\d+)m)?$").matchEntire(s) ?: return null
        if (m.groupValues[1].isEmpty() && m.groupValues[2].isEmpty()) return null
        val h = m.groupValues[1].ifEmpty { "0" }.toLongOrNull() ?: return null
        val mm = m.groupValues[2].ifEmpty { "0" }.toLongOrNull() ?: return null
        return (h * 60 + mm).coerceAtMost(100_000L).toInt()
    }

    /** A time allowance, 1 minute to 24 hours. */
    const val MAX_WEEK_MIN = 168 * 60
    /** "weekdays", "weekends", "daily" or "mon,wed,fri" as day bits (bit 0 = Monday … bit 6 = Sunday); null when it isn't a day list. */
    private fun sessionDays(tok: String): Int? {
        val x = tok.lowercase()
        when (x) { "daily" -> return 127; "weekdays" -> return 31; "weekends" -> return 96 }
        val names = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
        var bits = 0
        for (d in x.split(",")) { val k = names.indexOf(d); if (k < 0) return null; bits = bits or (1 shl k) }
        return if (bits == 0) null else bits
    }

    private fun parseDuration(t: String?, max: Int = Limits.MAX_MINUTES): Int? = parseMinutes(t)?.takeIf { it in 1..max }

    private fun hm(x: String): Int? {
        val m = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(x) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        return if (h <= 23 && mi <= 59) h * 60 + mi else null
    }

    // ---------------------------------------------------------------- targets

    /** A quoted word is a category: every app the AI check tags with it ("games", "social media"). */
    private fun categoryTarget(name: String): Target? {
        val n = name.trim().lowercase()
        return if (n.isNotEmpty() && n.length <= 40 && !n.contains(',') && !n.contains('"')) Target("", null, n) else null
    }

    fun parseTarget(tok: String): Target? {
        if (tok.length >= 2 && tok.startsWith("\"") && tok.endsWith("\"")) return categoryTarget(tok.substring(1, tok.length - 1))
        val low = tok.lowercase()
        // `app:com.instagram.android` is the same as the bare name (the Mac writes apps this way).
        if (low.startsWith("app:") && tok.length > 4) return parseTarget(tok.substring(4))
        SECTION_ALIASES[low]?.let { return Target(Features.packageOf(it)!!, it) }
        APP_ALIASES[low]?.let { return Target(it, null) }
        return if (SettingsCodec.validPackage(tok) && tok.contains('.')) Target(tok, null) else null
    }

    private fun parseTargets(tokens: List<String>, what: String): List<Target> {
        val out = ArrayList<Target>()
        for (tok in tokens) {
            val low = tok.lowercase()
            if (low == "app" || low == "host" || low == "site" || low == "url" || low == ",") continue
            if (tok.length >= 2 && tok.startsWith("\"") && tok.endsWith("\"")) {
                // "games, shopping" is two categories
                for (c in tok.substring(1, tok.length - 1).split(",")) {
                    if (c.isBlank()) continue
                    out.add(categoryTarget(c) ?: fail("\"${c.trim()}\" isn't a usable category name (up to 40 characters)."))
                }
                continue
            }
            for (piece in tok.split(",")) {
                if (piece.isEmpty()) continue
                out.add(parseTarget(piece) ?: fail("\"$piece\" isn't an app or section. Use instagram, snapchat, a package name such as com.reddit.frontpage, a section such as instagram/reels, or a quoted category such as \"games\"."))
            }
        }
        if (out.isEmpty()) fail("$what needs at least one app or section.")
        return out
    }

    // ---------------------------------------------------------------- when

    private fun parseWhen(tokens: List<String>, defs: Map<String, List<Cond>>?): Cond {
        var pos = 0
        fun peek(): String? = tokens.getOrNull(pos)?.lowercase()
        lateinit var parseOr: () -> Cond
        fun parseAtom(): Cond {
            val raw = tokens.getOrNull(pos)
            val p = peek() ?: fail("The condition after `when` is incomplete.")
            if (p == "(") {
                pos++
                val c = parseOr()
                if (peek() != ")") fail("Missing a closing bracket in the condition.")
                pos++
                return c
            }
            if (Regex("^\\d{1,2}:\\d{2}-\\d{1,2}:\\d{2}$").matches(p)) {
                pos++
                val (a, b) = p.split("-")
                val f = hm(a); val t = hm(b)
                if (f == null || t == null) fail("\"$raw\" isn't a valid time range (use 09:00-17:00).")
                if (f == t) fail("\"$raw\" starts and ends at the same time.")
                return Cond.Time(f, t, null)
            }
            if (defs != null && defs.containsKey(p)) {
                pos++
                val l = defs.getValue(p)
                return if (l.size == 1) l[0] else Cond.AnyOf(l)
            }
            when (p) {
                "weekdays" -> { pos++; return Cond.Time(null, null, setOf(1, 2, 3, 4, 5)) }
                "weekends" -> { pos++; return Cond.Time(null, null, setOf(0, 6)) }
                "daily" -> { pos++; return Cond.Always }
                "downtime", "sleep" -> { pos++; return Cond.Down }
            }
            if (Regex("^(sun|mon|tue|wed|thu|fri|sat)(,(sun|mon|tue|wed|thu|fri|sat))*$").matches(p)) {
                pos++
                return Cond.Time(null, null, p.split(",").map { DAY_WORDS.getValue(it) }.toSet())
            }
            if (p == "usage") {
                pos++
                val siteTok = tokens.getOrNull(pos++) ?: fail("`usage` needs an app or section, e.g. usage instagram/reels over 20m.")
                val t = parseTarget(siteTok) ?: fail("\"$siteTok\" isn't an app or section.")
                if (t.section != null && t.section !in Limits.sectionKeys) fail("Time can't be counted for ${t.label()}; use one of the other sections or the whole app.")
                if (tokens.getOrNull(pos)?.lowercase() != "over") fail("`usage $siteTok` needs `over` and a time, e.g. over 20m.")
                pos++
                val weekly = tokens.getOrNull(pos + 1)?.lowercase() == "per" && tokens.getOrNull(pos + 2)?.lowercase() == "week"
                val mins = parseDuration(tokens.getOrNull(pos), if (weekly) MAX_WEEK_MIN else 1440) ?: fail("\"${tokens.getOrNull(pos) ?: ""}\" isn't a time (use 20m or 1h, up to ${if (weekly) "168h" else "24h"}).")
                pos++
                if (weekly) pos += 2 else if (tokens.getOrNull(pos)?.lowercase() == "per" && tokens.getOrNull(pos + 1)?.lowercase() == "day") pos += 2
                return Cond.Usage(t, mins, weekly)
            }
            if (p == "wifi") {
                pos++
                val tok = tokens.getOrNull(pos++) ?: fail("`wifi` needs a network name, e.g. wifi \"Home\".")
                val name = unquote(tok)
                if (name.isBlank() || name.length > 32) fail("A Wi-Fi name is 1 to 32 characters.")
                return Cond.Wifi(name)
            }
            if (p == "near") {
                pos++
                val coord = tokens.getOrNull(pos++) ?: fail("`near` needs a place and a distance, e.g. near 51.5007,-0.1246 200m.")
                val m = Regex("^(-?\\d{1,3}(?:\\.\\d+)?),(-?\\d{1,3}(?:\\.\\d+)?)$").matchEntire(coord) ?: fail("\"$coord\" isn't a place. Write latitude,longitude with no space, e.g. 51.5007,-0.1246 (long-press a spot in Google Maps to copy it).")
                val la = m.groupValues[1].toDouble(); val lo = m.groupValues[2].toDouble()
                if (la !in -90.0..90.0 || lo !in -180.0..180.0) fail("\"$coord\" is outside the map.")
                val rt = tokens.getOrNull(pos++) ?: fail("`near $coord` needs a distance, e.g. 200m or 2km.")
                val rm = Regex("^(\\d{1,5})(m|km)$").matchEntire(rt.lowercase()) ?: fail("\"$rt\" isn't a distance (use 200m or 2km).")
                val metres = rm.groupValues[1].toInt() * (if (rm.groupValues[2] == "km") 1000 else 1)
                if (metres !in 50..50_000) fail("The distance can be 50m to 50km.")
                return Cond.Near(la, lo, metres)
            }
            if (p == "charging") { pos++; return Cond.Charging }
            if (p == "driving") { pos++; return Cond.Driving }
            if (p == "calendar") {
                pos++
                val nx = tokens.getOrNull(pos)
                if (nx != null && nx.startsWith("\"")) { pos++; val w = unquote(nx); if (w.isBlank() || w.length > 40) fail("A calendar word is 1 to 40 characters."); return Cond.Calendar(w) }
                return Cond.Calendar(null)
            }
            if (p == "bluetooth") {
                pos++
                val tok = tokens.getOrNull(pos++) ?: fail("`bluetooth` needs a device name, e.g. bluetooth \"My car\".")
                val name = unquote(tok)
                if (name.isBlank() || name.length > 40) fail("A Bluetooth name is 1 to 40 characters.")
                return Cond.Bluetooth(name)
            }
            if (p == "focus") {
                pos++
                val nx = peek()
                if (nx != null && Regex("^[a-z][a-z0-9_-]*$").matches(nx) && nx !in setOf("and", "or", "not")) { pos++; return Cond.Focus(nx) }
                return Cond.Focus(null)
            }
            if (p == "strikes") {
                pos++
                val tok = tokens.getOrNull(pos++) ?: fail("`strikes` needs an app or category, e.g. strikes instagram over 5.")
                val t = parseTarget(tok) ?: fail("\"$tok\" isn't an app or category.")
                if (t.section != null) fail("Strikes are counted for a whole app or a category, not a section.")
                if (tokens.getOrNull(pos)?.lowercase() != "over") fail("`strikes $tok` needs `over` and a number, e.g. strikes $tok over 5.")
                pos++
                val n = tokens.getOrNull(pos)?.toIntOrNull()?.takeIf { it in 1..999 } ?: fail("\"${tokens.getOrNull(pos) ?: ""}\" isn't a number of strikes (1 to 999).")
                pos++
                var weekly = false
                if (tokens.getOrNull(pos)?.lowercase() == "per" && tokens.getOrNull(pos + 1)?.lowercase() in setOf("day", "week")) { weekly = tokens[pos + 1].lowercase() == "week"; pos += 2 }
                return Cond.Strikes(t, n, weekly)
            }
            if (p == "app" || p == "host" || p == "site") {
                pos++
                val s2 = tokens.getOrNull(pos++)
                val t2 = if (s2 != null) parseTarget(s2) else null
                return Cond.At(t2 ?: fail("\"${s2 ?: ""}\" isn't an app or section."))
            }
            fail("I don't understand \"$raw\" in the condition. See the manual for what `when` accepts (or define a name with: define ${raw?.replace(Regex("[^A-Za-z0-9_-]"), "")} = …).")
        }
        fun startsAtom(): Boolean { val p = peek(); return p != null && p != "or" && p != ")" }
        fun parseNot(): Cond {
            if (peek() == "not") { pos++; return Cond.Not(parseNot()) }
            return parseAtom()
        }
        fun parseAnd(): Cond {
            val parts = arrayListOf(parseNot())
            while (true) {
                if (peek() == "and") { pos++; parts.add(parseNot()); continue }
                if (startsAtom()) { parts.add(parseNot()); continue }
                break
            }
            return if (parts.size == 1) parts[0] else Cond.AllOf(parts)
        }
        parseOr = {
            val parts = arrayListOf(parseAnd())
            while (peek() == "or") { pos++; parts.add(parseAnd()) }
            if (parts.size == 1) parts[0] else Cond.AnyOf(parts)
        }
        val c = parseOr()
        if (pos < tokens.size) fail("Unexpected \"${tokens[pos]}\" in the condition.")
        return c
    }

    // ---------------------------------------------------------------- one line

    private fun parseCats(head: List<String>, what: String): Pair<List<String>, List<Target>?> {
        val onIdx = head.indexOfFirst { it.lowercase() == "on" }
        val catToks = if (onIdx == -1) head else head.subList(0, onIdx)
        val cats = ArrayList<String>()
        for (t in catToks) for (c in unquote(t).split(",")) { val x = c.trim(); if (x.isNotEmpty()) cats.add(x) }
        if (cats.isEmpty()) fail("`$what` needs at least one category, e.g. $what gambling, adult.")
        var targets: List<Target>? = null
        if (onIdx != -1) {
            targets = parseTargets(head.subList(onIdx + 1, head.size), "$what … on")
            if (targets.any { it.section != null || it.category != null }) fail("`$what … on` takes whole apps, not sections or categories.")
        }
        return cats to targets
    }

    /** [defs]: named conditions from [buildDefs], or null. */
    private val priorityRe = Regex("(?i)\\s+priority\\s+(\\S+)((?:\\s+delay\\s+\\S+|\\s+trial\\s+until\\s+\\S+|\\s+trial\\s+\\S+)*)\\s*$")

    /** A line may end with `priority N` (-99 to 99), alongside `delay` and `trial`. */
    fun parseLine(text: String, defs: Map<String, List<Cond>>? = null): Parsed {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed[0] == '#') return parseLineBase(text, defs)
        val code = stripComment(trimmed)
        val m = priorityRe.find(code) ?: return parseLineBase(text, defs)
        val n = m.groupValues[1].toIntOrNull()?.takeIf { it in -99..99 }
            ?: return Parsed.Error("\"${m.groupValues[1]}\" isn't a priority. Use a whole number from -99 to 99, e.g. priority 5 (0 is the default; higher wins).")
        val p = parseLineBase(code.substring(0, m.range.first) + m.groupValues[2] + trimmed.substring(code.length), defs)
        return if (p is Parsed.RuleLine) Parsed.RuleLine(p.rule.copy(text = trimmed, priority = n)) else p
    }

    private fun parseLineBase(text: String, defs: Map<String, List<Cond>>?): Parsed {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Parsed.Blank
        if (trimmed[0] == '#') return Parsed.Comment
        try {
            var tokens = tokenize(stripComment(trimmed))
            if (tokens.isEmpty()) return Parsed.Blank
            val action = tokens[0].lowercase()
            if (action !in ACTIONS) fail("Unknown action \"${tokens[0]}\". Start a rule with ${ACTIONS.dropLast(1).joinToString(", ")} or define.")

            if (action == "define") {
                val name = (tokens.getOrNull(1) ?: "").lowercase()
                if (!Regex("^[a-z][a-z0-9_-]*$").matches(name)) fail("Write it as: define work = 09:00-17:00 weekdays")
                if (name in RESERVED) fail("\"$name\" is already a word in the language; pick another name.")
                if (tokens.getOrNull(2) != "=") fail("Write it as: define $name = 09:00-17:00 weekdays")
                if (tokens.size < 4) fail("`define $name =` needs a condition after it.")
                if (tokens.any { it.lowercase() == "delay" }) fail("`define` lines don't take a delay.")
                val dc = parseWhen(tokens.subList(3, tokens.size), defs)
                checkComplexity(dc)
                return Parsed.Define(name, dc, trimmed)
            }

            // optional trailing "trial until 2026-12-21T17:46" (or "trial 7d", which is turned into that when the line is saved)
            var trialUntil: Long? = null
            fun stripTrial() {
                while (true) {
                    val n = tokens.size
                    if (n >= 4 && tokens[n - 3].lowercase() == "trial" && tokens[n - 2].lowercase() == "until") {
                        trialUntil = parseTrialTime(tokens[n - 1]) ?: fail("\"${tokens[n - 1]}\" isn't a trial end. It looks like 2026-12-21T17:46; or write trial 7d and it is filled in when you save.")
                        tokens = tokens.subList(0, n - 3)
                    } else if (n >= 3 && tokens[n - 2].lowercase() == "trial") {
                        if (trialMinutes(tokens[n - 1]) == null) fail("\"${tokens[n - 1]}\" isn't a trial length (use 2h, 7d or 1d12h).")
                        tokens = tokens.subList(0, n - 2) // not saved yet: no end time until it is
                    } else return
                }
            }
            stripTrial()
            // an optional trailing "delay 2h"
            var delayMin: Int? = null
            val di = tokens.size - 2
            if (di >= 1 && tokens[di].lowercase() == "delay") {
                delayMin = parseMinutes(tokens[di + 1]) ?: fail("\"${tokens[di + 1]}\" isn't a delay (use 30m, 2h or 0).")
                if (delayMin.toLong() * 60 > Engine.MAX_DELAY_SECONDS) fail("A delay can be at most ${Engine.formatSeconds(Engine.MAX_DELAY_SECONDS)}.")
                tokens = tokens.subList(0, di)
            } else if (tokens.withIndex().any { (k, t) -> k > 0 && t.lowercase() == "delay" }) {
                fail("`delay` goes at the very end of the line, e.g. block com.reddit.frontpage delay 2h.")
            }

            stripTrial()
            if (tokens.withIndex().any { (k, t) -> k > 0 && t.lowercase() == "trial" && tokens.getOrNull(k + 1)?.let { x -> x.lowercase() == "until" || trialMinutes(x) != null } == true })
                fail("`trial` goes at the end of the line, before or after `delay`, e.g. block \"games\" trial 7d.")
            // `block everything … strict`: the downtime allowed-apps list doesn't get through (only `allow` lines do).
            var strictAll = false
            if (action == "block" && tokens.size > 2 && tokens.last().lowercase() == "strict" && tokens[1].lowercase() in setOf("everything", "otherwise")) {
                strictAll = true; tokens = tokens.subList(0, tokens.size - 1)
            }
            val whenIdx = (1 until tokens.size).firstOrNull { tokens[it].lowercase() == "when" } ?: -1
            val head = tokens.subList(1, if (whenIdx == -1) tokens.size else whenIdx)
            var whenC: Cond? = null
            if (whenIdx != -1 && action != "lock") {
                val wt = tokens.subList(whenIdx + 1, tokens.size)
                if (wt.isEmpty()) fail("`when` needs a condition after it.")
                whenC = parseWhen(wt, defs)
            }
            checkComplexity(whenC)
            trialUntil?.let { end -> whenC = if (whenC != null) Cond.AllOf(listOf(whenC!!, Cond.Before(end))) else Cond.Before(end) }

            when (action) {
                "allow", "block", "unallow", "unblock" -> {
                    if (head.isEmpty()) fail("$action what? Name an app or section, or use `everything` (e.g. $action everything when downtime).")
                    val words = head.map { it.lowercase() }
                    val targets = if (words.size == 1 && (words[0] == "everything" || words[0] == "otherwise")) null else parseTargets(head, action)
                    return Parsed.RuleLine(Rule(trimmed, action, targets, whenC, delayMin, strict = strictAll))
                }
                "session" -> {
                    // `session NAME [DUR] … when calendar "Study"` (SUITE-SPEC §10) runs while a matching event does; any other
                    // `when` is refused: a session is started by hand, by `start`, or by the calendar.
                    val cal = whenC as? Cond.Calendar
                    if (whenC != null && (cal == null || trialUntil != null)) fail("A `session` is started by hand, at a time (start 09:00) or by the calendar (when calendar \"Study\"), so it takes no other `when`. Use `when focus NAME` on other lines to make them depend on it.")
                    val nm = (head.getOrNull(0) ?: "").lowercase()
                    if (!Regex("^[a-z][a-z0-9_-]*$").matches(nm) || nm in RESERVED) fail("Write it as: session study 45m   (a name, then how long; then optionally strict, block …, only …).")
                    // With the calendar, the length is optional: the event decides (at most 24 h).
                    val lenTok = head.getOrNull(1)
                    val hasLen = lenTok != null && parseMinutes(lenTok) != null
                    val mins = if (cal != null && !hasLen) 1440 else parseDuration(lenTok, 1440) ?: fail("\"${lenTok ?: ""}\" isn't a length (use 45m or 2h, up to 24h).")
                    var strict = false
                    var startMin = -1; var startDays = 0; var breakMin = 0; var breakEvery = 0
                    val blockT = ArrayList<String>(); val onlyT = ArrayList<String>()
                    var mode = ""
                    val rest = head.drop(if (cal != null && !hasLen) 1 else 2)
                    var i = 0
                    while (i < rest.size) {
                        val tk = rest[i]
                        when (tk.lowercase()) {
                            "strict" -> { strict = true; mode = "" }
                            "start" -> {
                                val tm = rest.getOrNull(i + 1) ?: fail("`start` needs a time, e.g. start 09:00 weekdays.")
                                startMin = hm(tm) ?: fail("\"$tm\" isn't a time of day (use 09:00).")
                                i++
                                val dt = rest.getOrNull(i + 1)
                                startDays = if (dt != null && sessionDays(dt) != null) { i++; sessionDays(dt)!! } else 127
                                mode = ""
                            }
                            "break" -> {
                                val bl = rest.getOrNull(i + 1) ?: fail("`break` needs a length, e.g. break 5m.")
                                breakMin = parseDuration(bl, 60) ?: fail("\"$bl\" isn't a break length (use 5m, up to 60m).")
                                i++; mode = ""
                                // `break 5m every 25m`: a break after every 25 minutes of the session, by itself.
                                if (rest.getOrNull(i + 1)?.lowercase() == "every") {
                                    val ev = rest.getOrNull(i + 2) ?: fail("`every` needs a length, e.g. break 5m every 25m.")
                                    breakEvery = parseDuration(ev, 1440) ?: fail("\"$ev\" isn't a length (use 25m).")
                                    // Same limits as the Mac (every 5 m at most often), so a synced line always loads here.
                                    if (breakEvery < 5) fail("Breaks can come every 5 minutes at most often.")
                                    i += 2
                                }
                            }
                            "block" -> mode = "block"
                            "only" -> mode = "only"
                            else -> when (mode) { "block" -> blockT.add(tk); "only" -> onlyT.add(tk); else -> fail("\"$tk\" isn't understood here. After the length use strict, start 09:00 weekdays, break 5m, block …, or only … .") }
                        }
                        i++
                    }
                    // A break taken by hand stays short (up to 15 m); breaks that come by themselves may be up to 60 m, as on the Mac.
                    if (breakMin > 15 && breakEvery == 0) fail("A break taken by hand can be up to 15m. Longer breaks need `every`, e.g. break 30m every 60m.")
                    if (breakMin > 0 && breakEvery == 0 && !strict) fail("`break` only makes sense in a strict session (an ordinary one can be ended without it).")
                    if (startMin >= 0 && cal != null) fail("A session starts at a time or by the calendar, not both.")
                    val bt = if (blockT.isEmpty()) null else parseTargets(blockT, "session … block")
                    val ot = if (onlyT.isEmpty()) null else parseTargets(onlyT, "session … only")
                    if (bt != null && ot != null) fail("Use either `block …` (these are blocked) or `only …` (everything else is blocked), not both.")
                    val f = Cond.Focus(nm)
                    val synth = ArrayList<Rule>()
                    if (bt != null) synth.add(Rule(trimmed, "block", bt, f, null))
                    if (ot != null) { synth.add(Rule(trimmed, "block", null, f, null, blanket = true)); synth.add(Rule(trimmed, "allow", ot, f, null, sessionAllow = true)) }
                    return Parsed.RuleLine(Rule(trimmed, action, null, null, delayMin, minutes = mins, name = nm, strict = strict, synth = synth, startMin = startMin, startDays = startDays, breakMin = breakMin,
                        breakEvery = breakEvery, calendar = cal != null, calendarWord = cal?.word))
                }
                "pause" -> {
                    // pause TARGETS 10s [for 15m]
                    var h = head
                    var grant = 10
                    val fi = h.indexOfFirst { it.lowercase() == "for" }
                    if (fi != -1) {
                        grant = parseDuration(h.getOrNull(fi + 1), 120) ?: fail("\"${h.getOrNull(fi + 1) ?: ""}\" isn't a time to stay open (use 15m, up to 2h).")
                        if (h.size != fi + 2) fail("Nothing can follow `for 15m` except when/delay.")
                        h = h.subList(0, fi)
                    }
                    val secTok = h.lastOrNull() ?: fail("pause what? Write it as: pause instagram 10s")
                    val sm = Regex("^(\\d{1,3})s$").matchEntire(secTok.lowercase()) ?: fail("\"$secTok\" isn't a wait (use 10s; 3 to 120 seconds).")
                    val secs = sm.groupValues[1].toInt()
                    if (secs !in 3..120) fail("The wait can be 3 to 120 seconds.")
                    val tg = h.dropLast(1)
                    if (tg.isEmpty()) fail("pause what? Name an app or a category, e.g. pause instagram 10s")
                    val words = tg.map { it.lowercase() }
                    if (words.size == 1 && (words[0] == "everything" || words[0] == "otherwise")) fail("`pause everything` would hold up calls and Settings too. Name the apps or a category.")
                    val targets = parseTargets(tg, action)
                    if (targets.any { it.section != null }) fail("`pause` works on a whole app or a category, not a section.")
                    return Parsed.RuleLine(Rule(trimmed, action, targets, whenC, delayMin, minutes = grant, seconds = secs))
                }
                "intent" -> {
                    if (head.isEmpty()) fail("intent what? Name an app or a category, e.g. intent instagram   or   intent \"games\" when weekdays")
                    val words = head.map { it.lowercase() }
                    if (words.size == 1 && (words[0] == "everything" || words[0] == "otherwise")) fail("`intent everything` would ask before calls and Settings too. Name the apps or a category.")
                    val targets = parseTargets(head, action)
                    if (targets.any { it.section != null && it.section !in Limits.sectionKeys }) fail("`intent` works on a whole app, a category, or a section that can be seen on screen (instagram/reels, snapchat/spotlight).")
                    return Parsed.RuleLine(Rule(trimmed, action, targets, whenC, delayMin))
                }
                "require" -> {
                    val kind = head.getOrNull(0)?.lowercase()
                    if (head.size < 2 || (kind != "extension" && kind != "browser")) fail("Write it as: require extension firefox-nightly   or   require browser firefox-nightly")
                    val rest = head.drop(1)
                    val exAt = rest.indexOfFirst { it.lowercase() == "except" }
                    if (exAt >= 0 && kind != "browser") fail("`except` only goes with `require browser`.")
                    val nameTok = if (exAt >= 0) rest.take(exAt) else rest
                    val exceptPkgs = if (exAt >= 0) rest.drop(exAt + 1).flatMap { it.split(",") }.map { it.trim().trim('"') }.filter { it.isNotEmpty() } else emptyList()
                    if (exAt >= 0 && exceptPkgs.isEmpty()) fail("`except` needs at least one package name, e.g. except com.example.bank")
                    if (nameTok.any { it.lowercase() == "chrome" }) fail(CHROME_NOT_HERE)
                    val named = nameTok.map { ExtGuard.aliases[it.lowercase()] ?: it }
                    if (named.isEmpty()) fail("Name the browser, e.g. require browser firefox-nightly")
                    val targets = parseTargets(named, action)
                    if (targets.any { it.section != null || it.category != null }) fail("`require $kind` takes browser apps (firefox-nightly, firefox, firefox-beta, edge, or a package name).")
                    return Parsed.RuleLine(Rule(trimmed, action, targets, whenC, delayMin, browserOnly = kind == "browser", exceptPkgs = exceptPkgs))
                }
                "mute" -> {
                    if (head.isEmpty()) fail("mute what? Name an app or a category, e.g. mute \"social media\" when focus")
                    val targets = parseTargets(head, action)
                    if (targets.any { it.section != null }) fail("`mute` works on a whole app or a category, not a section.")
                    return Parsed.RuleLine(Rule(trimmed, action, targets, whenC, delayMin))
                }
                "open" -> {
                    val w = head.joinToString(" ").lowercase().replace("/", " ")
                    if (w != "instagram messages") fail("Write it as: open instagram messages   (optionally: … when weekdays). It makes Instagram open on the Messages tab.")
                    return Parsed.RuleLine(Rule(trimmed, action, null, whenC, delayMin))
                }
                "lock" -> {
                    // `lock 22:00-07:00 [pause]`, `lock when CONDITION`, `lock until 2026-12-20`: while true, nothing that loosens can be started.
                    val usage = "Write it as: lock 22:00-07:00, lock when downtime or lock until 2026-12-20   (add pause to a clock window to also stop waiting timers: lock 22:00-07:00 pause)"
                    if (trialUntil != null) fail("`lock` takes no `trial`. $usage")
                    if (tokens.drop(2).any { it.lowercase() == "when" }) fail(usage)
                    var rest = tokens.subList(1, tokens.size).filter { it.lowercase() != "when" }
                    val pause = rest.lastOrNull()?.lowercase() == "pause"
                    if (pause) rest = rest.dropLast(1)
                    if (rest.isEmpty()) fail(usage)
                    val m = Regex("^(\\d{1,2}:\\d{2})-(\\d{1,2}:\\d{2})$").matchEntire(rest[0])
                    if (m != null && (rest.size == 1 || (rest.size == 2 && rest[1].lowercase() == "daily"))) {
                        val a = SleepSchedule.parseHM(m.groupValues[1]) ?: fail("\"${m.groupValues[1]}\" isn't a time of day.")
                        val b = SleepSchedule.parseHM(m.groupValues[2]) ?: fail("\"${m.groupValues[2]}\" isn't a time of day.")
                        if (a == b) fail("The start and end of a lock must differ.")
                        return Parsed.RuleLine(Rule(trimmed, action, null, null, delayMin, lockStart = a, lockEnd = b, lockPause = pause))
                    }
                    if (pause) fail("`pause` only goes on a plain daily window, e.g. lock 22:00-07:00 pause")
                    val cond = if (rest[0].lowercase() == "until") {
                        val end = rest.getOrNull(1)?.takeIf { rest.size == 2 }?.let { parseTrialTime(if (it.contains('T')) it else it + "T00:00") }
                            ?: fail("`lock until` needs a date, e.g. lock until 2026-12-20")
                        Cond.Before(end)
                    } else parseWhen(rest, defs)
                    checkComplexity(cond)
                    return Parsed.RuleLine(Rule(trimmed, action, null, cond, delayMin))
                }
                "protect" -> {
                    if (head.isEmpty()) fail("protect what? Name the app to keep installed, e.g. protect com.example.app")
                    if (whenC != null) fail("`protect` always applies, so it takes no `when`.")
                    val targets = parseTargets(head, action)
                    if (targets.any { it.section != null || it.category != null }) fail("`protect` takes app names or package names, not sections or categories.")
                    return Parsed.RuleLine(Rule(trimmed, action, targets, null, delayMin))
                }
                "keepalive" -> {
                    if (head.isEmpty()) fail("keepalive what? Name the app, e.g. keepalive com.termux")
                    if (whenC != null) fail("`keepalive` always applies, so it takes no `when`.")
                    val targets = parseTargets(head, action)
                    if (targets.any { it.section != null || it.category != null }) fail("`keepalive` takes app names or package names, not sections or categories.")
                    return Parsed.RuleLine(Rule(trimmed, action, targets, null, delayMin))
                }
                "limit" -> {
                    val per = if (head.size == 4 && head[2].lowercase() == "per" && head[3].lowercase() in setOf("day", "week")) head[3].lowercase() else null
                    if (head.size != 2 && per == null) fail("Write a limit as: limit instagram/reels 30m   (or 5h per week; optionally: … when weekdays)")
                    val t = parseTargets(listOf(head[0]), "limit")[0]
                    if (t.section != null && t.section !in Limits.sectionKeys) fail("${t.label()} can't have a time limit; block it instead.")
                    val weekly = per == "week"
                    val mins = parseDuration(head[1], if (weekly) MAX_WEEK_MIN else 1440) ?: fail("\"${head[1]}\" isn't a time (use 30m or 1h, up to ${if (weekly) "168h" else "24h"}).")
                    if (weekly) return Parsed.RuleLine(Rule(trimmed, "block", listOf(t), if (whenC != null) Cond.AllOf(listOf(whenC, Cond.Usage(t, mins, true))) else Cond.Usage(t, mins, true), delayMin, minutes = mins, limitTarget = t, conditionalLimit = true))
                    return if (whenC != null) {
                        // a conditional limit = block when the condition holds AND the time is used up
                        Parsed.RuleLine(Rule(trimmed, "block", listOf(t), Cond.AllOf(listOf(whenC, Cond.Usage(t, mins))), delayMin, minutes = mins, limitTarget = t, conditionalLimit = true))
                    } else {
                        Parsed.RuleLine(Rule(trimmed, "limit", listOf(t), null, delayMin, minutes = mins, limitTarget = t))
                    }
                }
                "check", "uncheck" -> {
                    val (cats, targets) = parseCats(head, action)
                    return Parsed.RuleLine(Rule(trimmed, action, targets, whenC, delayMin, cats = cats))
                }
                "hide", "unhide" -> {
                    if (head.size != 1) fail("Write it as: $action reels   (sections: ${HIDE_FEATURES.keys.joinToString(", ")})")
                    val f = HIDE_FEATURES[head[0].lowercase()] ?: fail("Unknown section \"${head[0]}\". Sections: ${HIDE_FEATURES.keys.joinToString(", ")}.")
                    return Parsed.RuleLine(Rule(trimmed, action, null, whenC, delayMin, section = f))
                }
                "downtime" -> {
                    // `downtime 23:00-07:00 daily`  (a leading `when` is allowed)
                    val dt = if (whenIdx == 0) emptyList() else if (whenIdx == 1) tokens.subList(2, tokens.size) else tokens.subList(1, tokens.size)
                    if (dt.isEmpty()) fail("`downtime` needs times, e.g. downtime 23:00-07:00 daily")
                    return Parsed.RuleLine(Rule(trimmed, action, null, parseWhen(dt, defs), delayMin))
                }
            }
            fail("Unknown action.")
        } catch (e: RuleError) {
            return Parsed.Error(e.message ?: "Couldn't read this line.")
        }
    }

    /** Named conditions from `define` lines, in order. A name defined twice means "either". */
    fun buildDefs(lines: List<String>): Map<String, List<Cond>> {
        val defs = LinkedHashMap<String, MutableList<Cond>>()
        for (line in lines) {
            val p = parseLine(line, defs)
            if (p is Parsed.Define) defs.getOrPut(p.name) { ArrayList() }.add(p.cond)
        }
        return defs
    }

    data class LineInfo(val n: Int, val line: String, val parsed: Parsed)

    /** Every line parsed, for showing errors. A `define` only sees the names defined above it. */
    fun parseAll(lines: List<String>): List<LineInfo> {
        val defs = buildDefs(lines)
        val prog = LinkedHashMap<String, MutableList<Cond>>()
        return lines.mapIndexed { i, line ->
            val isDef = Regex("^\\s*define\\b", RegexOption.IGNORE_CASE).containsMatchIn(line)
            val p = parseLine(line, if (isDef) prog else defs)
            if (p is Parsed.Define) prog.getOrPut(p.name) { ArrayList() }.add(p.cond)
            LineInfo(i + 1, line, p)
        }
    }

    fun parsedRules(lines: List<String>): List<Rule> {
        val defs = buildDefs(lines)
        return lines.mapNotNull { (parseLine(it, defs) as? Parsed.RuleLine)?.rule }.flatMap { listOf(it) + it.synth }
    }

    // ---------------------------------------------------------------- conditions

    class Ctx(
        val pkg: String?,
        val section: String?,
        val now: Long,
        val zone: ZoneId,
        val sleepActive: Boolean,
        /** The categories the AI check has tagged this app with (lower case). */
        val tags: List<String> = emptyList(),
        /** Focus sessions running now: name to the time it ends. */
        val sessions: Map<String, Long> = emptyMap(),
        /** Milliseconds used today under a usage key (see [Target.key]). */
        val usageMs: (String) -> Long
    )

    private fun dayIndex(now: Long, zone: ZoneId): Int = Instant.ofEpochMilli(now).atZone(zone).dayOfWeek.value % 7
    private fun minuteOfDay(now: Long, zone: ZoneId): Int = Instant.ofEpochMilli(now).atZone(zone).let { it.hour * 60 + it.minute }

    fun matches(c: Cond, ctx: Ctx): Boolean = when (c) {
        is Cond.Always -> true
        is Cond.AllOf -> c.parts.all { matches(it, ctx) }
        is Cond.AnyOf -> c.parts.any { matches(it, ctx) }
        is Cond.Not -> !matches(c.c, ctx)
        is Cond.Down -> ctx.sleepActive
        is Cond.Before -> ctx.now < c.untilMs
        is Cond.Wifi -> Env.wifiName() == c.ssid
        is Cond.Near -> Env.near(c.lat, c.lon, c.radiusM, ctx.now)
        is Cond.Charging -> Env.isCharging()
        is Cond.Driving -> Env.isDriving()
        is Cond.Calendar -> Env.inEvent(c.word)
        is Cond.Bluetooth -> Env.hasBluetooth(c.name)
        is Cond.Focus -> ctx.sessions.any { (n, end) -> end > ctx.now && (c.name == null || n == c.name) }
        is Cond.Strikes -> ctx.usageMs((if (c.weekly) "w:" else "") + strikeKey(c.target)) > c.over
        is Cond.At -> c.target.matches(ctx.pkg, ctx.section, ctx.tags)
        is Cond.Usage -> ctx.usageMs((if (c.weekly) "w:" else "") + c.target.key) > c.overMin * 60_000L
        is Cond.Time -> {
            val day = dayIndex(ctx.now, ctx.zone)
            if (c.days != null && day !in c.days) false
            else if (c.fromMin == null || c.toMin == null) true
            else {
                val m = minuteOfDay(ctx.now, ctx.zone)
                if (c.fromMin < c.toMin) m >= c.fromMin && m < c.toMin else m >= c.fromMin || m < c.toMin
            }
        }
    }

    /** Where strikes are counted in the usage store (see [Limits]): one per time the block screen came up. */
    fun strikeKey(t: Target): String = "k:" + t.key

    private fun whenTrue(r: Rule, ctx: Ctx) = r.whenC == null || matches(r.whenC, ctx)

    fun downtimeActive(rules: List<Rule>, ctx: Ctx): Boolean {
        val c0 = Ctx(ctx.pkg, ctx.section, ctx.now, ctx.zone, false, ctx.tags, ctx.sessions, ctx.usageMs)
        fun once() = rules.any { r -> r.action == "downtime" && r.whenC != null && (try { matches(r.whenC, c0) } catch (e: Throwable) { true }) }
        return once() || (Env.differs(ctx.now) && Env.asConfirmed { once() })
    }

    // ---------------------------------------------------------------- evaluation

    /** [spares]: a `block everything … downtime` line, which leaves the downtime allowed-apps list usable. */
    data class Decision(val type: String, val rule: String, val session: Boolean = false, val spares: Boolean = false)
    data class PauseReq(val rule: String, val seconds: Int, val minutes: Int)
    data class Result(val decision: Decision?, val checks: List<String>, val hides: List<String>, val downtime: Boolean, val intent: String? = null, val pause: PauseReq? = null, val mute: Boolean = false, val requireExt: Boolean = false, val browserLock: Boolean = false)

    private fun targetScore(r: Rule, pkg: String?, section: String?, tags: List<String> = emptyList()): Int {
        val ts = r.targets ?: return 0
        var best = -1
        for (t in ts) if (t.matches(pkg, section, tags) && t.score > best) best = t.score
        return best
    }

    /**
     * Rules that apply to [ctx]'s app (and section, if any). `block` and `allow` compete by how specific their target is;
     * `unblock` / `unallow` cancel a block / allow of the same or broader scope; at equal specificity block beats allow.
     * Checks survive unless an `uncheck` of that category is at least as specific. Hides stack unless `unhide`d.
     */
    fun evaluate(rules: List<Rule>, ctx: Ctx): Result {
        val a = evaluateOnce(rules, ctx)
        if (!Env.differs(ctx.now)) return a
        // The phone's place changed less than the commands delay ago: judge by the old place too, and keep the stricter outcome.
        return stricter(a, Env.asConfirmed { evaluateOnce(rules, ctx) })
    }

    private fun stricter(a: Result, b: Result): Result {
        val da = a.decision; val db = b.decision
        val decision = when {
            da?.type == "block" && !da.spares -> da
            db?.type == "block" && !db.spares -> db
            da?.type == "block" -> da
            db?.type == "block" -> db
            da == null || db == null -> null   // an allow that isn't certain is no allow
            else -> da
        }
        val pause = listOfNotNull(a.pause, b.pause).maxByOrNull { it.seconds }
        return Result(decision, (a.checks + b.checks).distinct(), (a.hides + b.hides).distinct(), a.downtime || b.downtime, a.intent ?: b.intent, pause, a.mute || b.mute, a.requireExt || b.requireExt, a.browserLock || b.browserLock)
    }

    private fun needsDowntime(c: Cond?): Boolean = when (c) {
        is Cond.Down -> true
        is Cond.AllOf -> c.parts.any { needsDowntime(it) }
        is Cond.AnyOf -> c.parts.any { needsDowntime(it) }
        else -> false
    }

    /** Is this a `block everything` line that goes with downtime (and so honours the downtime allowed-apps list)? */
    fun sparesAllowed(r: Rule): Boolean = r.action == "block" && r.targets == null && !r.strict && !r.sessionAllow && !r.blanket && needsDowntime(r.whenC)

    /** Is a `lock when …` condition true now? One that can't be worked out counts as true. */
    fun holds(c: Cond, rules: List<Rule>, ctx: Ctx): Boolean = try {
        matches(c, Ctx(ctx.pkg, ctx.section, ctx.now, ctx.zone, ctx.sleepActive || downtimeActive(rules, ctx), ctx.tags, ctx.sessions, ctx.usageMs))
    } catch (e: Throwable) { true }

    private fun evaluateOnce(rules: List<Rule>, ctx: Ctx): Result {
        val down = ctx.sleepActive || downtimeActive(rules, ctx)
        val cx = Ctx(ctx.pkg, ctx.section, ctx.now, ctx.zone, down, ctx.tags, ctx.sessions, ctx.usageMs)
        class Cand(val r: Rule, val score: Int, val type: String) { val pri get() = r.priority }
        val cands = ArrayList<Cand>()
        val unblocks = ArrayList<Int>(); val unallows = ArrayList<Int>()
        val checkC = ArrayList<Pair<String, Int>>(); val uncheckC = ArrayList<Pair<String, Int>>()
        val hideC = ArrayList<String>(); val unhide = HashSet<String>()
        var intentRule: String? = null
        var pauseReq: PauseReq? = null
        var muteOn = false
        var requireOn = false
        var browserLockOn = false
        for (r in rules) {
            // `require browser X`: every app that is not X (or an exception) is under the browser lock while the line's condition holds.
            if (r.action == "require" && r.browserOnly && cx.pkg != null && cx.pkg !in r.exceptPkgs && cx.pkg !in ExtGuard.webExempt && targetScore(r, cx.pkg, cx.section, cx.tags) < 0) {
                if (try { whenTrue(r, cx) } catch (e: Throwable) { true }) browserLockOn = true
                continue
            }
            if (r.action == "downtime" || r.action == "limit" || r.action == "protect" || r.action == "keepalive") continue
            val score = targetScore(r, cx.pkg, cx.section, cx.tags)
            if (score < 0) continue
            // A condition that can't be worked out counts as true for a line that restricts and false for one that loosens.
            val holds = try { whenTrue(r, cx) } catch (e: Throwable) { r.action !in LOOSENERS && !r.sessionAllow }
            if (!holds) continue
            when (r.action) {
                "block" -> cands.add(Cand(r, score, "block"))
                "allow" -> cands.add(Cand(r, score, "allow"))
                "unblock" -> unblocks.add(score)
                "unallow" -> unallows.add(score)
                "check" -> r.cats.forEach { checkC.add(it to score) }
                "uncheck" -> r.cats.forEach { uncheckC.add(it.lowercase() to score) }
                "hide" -> r.section?.let { hideC.add(it) }
                "unhide" -> r.section?.let { unhide.add(it) }
                "intent" -> if (intentRule == null) intentRule = r.text
                "mute" -> muteOn = true
                "require" -> requireOn = true
                "pause" -> pauseReq = pauseReq.let { old -> if (old == null) PauseReq(r.text, r.seconds, r.minutes) else if (r.seconds > old.seconds) PauseReq(r.text, r.seconds, minOf(old.minutes, r.minutes)) else old.copy(minutes = minOf(old.minutes, r.minutes)) }
            }
        }
        val live = cands.filter { c -> val cancels = if (c.type == "block") unblocks else unallows; cancels.none { it >= c.score } }
        fun pick(list: List<Cand>): Cand? {
            var best: Cand? = null
            for (c in list) {
                val b = best
                if (b == null || c.pri > b.pri || (c.pri == b.pri && (c.score > b.score || (c.score == b.score && c.type == "block" && b.type != "block")))) best = c
            }
            return best
        }
        // A focus session's `only` apps are let through the session's own block of everything else, and nothing more: they
        // stay blocked by every other line, and the session's allow doesn't count as an allow for downtime or the AI review.
        val sessionAllows = live.filter { it.r.sessionAllow }
        val ordinary = live.filter { !it.r.sessionAllow }
        var best = pick(ordinary)
        if (best != null && best.r.blanket && sessionAllows.isNotEmpty()) best = pick(ordinary.filter { !it.r.blanket }) ?: sessionAllows.first()
        val checks = ArrayList<String>()
        for ((cat, score) in checkC) {
            val cancelled = uncheckC.any { it.first == cat.lowercase() && it.second >= score }
            if (!cancelled && checks.none { it.equals(cat, true) }) checks.add(cat)
        }
        val hides = hideC.filter { it !in unhide }.distinct()
        // A line that spares the allowed apps never hides a stricter block behind it.
        if (best != null && sparesAllowed(best.r)) pick(ordinary.filter { !sparesAllowed(it.r) })?.takeIf { it.type == "block" }?.let { best = it }
        val b = best
        return Result(b?.let { Decision(it.type, it.r.text, it.r.sessionAllow, sparesAllowed(it.r)) }, if (b != null && b.type == "allow" && !b.r.sessionAllow) emptyList() else checks, hides, down, intentRule, pauseReq, muteOn, requireOn, browserLockOn)
    }

    // ---------------------------------------------------------------- usage targets

    private fun walkUsage(c: Cond?, out: MutableList<Target>) {
        when (c) {
            is Cond.Usage -> out.add(c.target)
            is Cond.Strikes -> out.add(c.target) // also keeps the usage counters switched on, which is where strikes are read
            is Cond.AllOf -> c.parts.forEach { walkUsage(it, out) }
            is Cond.AnyOf -> c.parts.forEach { walkUsage(it, out) }
            is Cond.Not -> walkUsage(c.c, out)
            else -> {}
        }
    }

    private fun walkCats(c: Cond?, out: MutableList<String>) {
        when (c) {
            is Cond.Usage -> c.target.category?.let { out.add(it) }
            is Cond.At -> c.target.category?.let { out.add(it) }
            is Cond.Strikes -> c.target.category?.let { out.add(it) }
            is Cond.AllOf -> c.parts.forEach { walkCats(it, out) }
            is Cond.AnyOf -> c.parts.forEach { walkCats(it, out) }
            is Cond.Not -> walkCats(c.c, out)
            else -> {}
        }
    }

    /** Every quoted category the rules use as a target or in a condition: what the AI check has to tag apps with. */
    fun categoryTargets(rules: List<Rule>): List<String> {
        val out = ArrayList<String>()
        for (r in rules) {
            r.targets?.forEach { t -> t.category?.let { out.add(it) } }
            r.limitTarget?.category?.let { out.add(it) }
            walkCats(r.whenC, out)
        }
        return out.distinct()
    }

    fun usageTargets(rules: List<Rule>): List<Target> {
        val out = ArrayList<Target>()
        rules.forEach { walkUsage(it.whenC, out) }
        return out
    }

    // ---------------------------------------------------------------- which edits wait, and how long

    /** True when adding this line (or removing its opposite) can only widen what gets through. */
    fun loosens(line: String, existing: List<String> = emptyList()): Boolean? = when (val p = parseLine(line, buildDefs(existing + line))) {
        is Parsed.RuleLine -> p.rule.action in LOOSENERS
        is Parsed.Define -> null
        else -> false
    }

    /** Names already defined by [lines]. */
    fun definedNames(lines: List<String>): Set<String> = buildDefs(lines).keys

    private fun usesDowntime(c: Cond?): Boolean = when (c) {
        is Cond.Down -> true
        is Cond.AllOf -> c.parts.any { usesDowntime(it) }
        is Cond.AnyOf -> c.parts.any { usesDowntime(it) }
        is Cond.Not -> usesDowntime(c.c)
        else -> false
    }

    /**
     * How long a line waits before it can be removed (or, for a loosening line, added): the delay of whatever it
     * touches (the longest, if several), plus the rule's own `delay`. Any `allow` also waits at least the scheduled-downtime
     * delay, because an `allow` can let an app through a downtime.
     */
    fun touchedDelaySeconds(s: Settings, r: Rule): Long {
        var d = s.delaySeconds(Groups.RULES)
        fun forTarget(t: Target) {
            d = maxOf(d, when {
                t.section != null -> s.delaySeconds(t.section)
                t.pkg == Packages.INSTAGRAM -> s.delaySeconds(Groups.INSTAGRAM)
                t.pkg == Packages.SNAPCHAT -> s.delaySeconds(Groups.SNAPCHAT)
                else -> s.delaySeconds(Groups.AI)
            })
        }
        // `require …` names browsers, not apps being limited, so it waits the written-rules delay, not the app-review delay.
        if (r.action != "require") r.targets?.forEach { forTarget(it) }
        r.synth.forEach { x -> x.targets?.forEach { forTarget(it) } }
        if (r.targets == null && r.action in setOf("allow", "block", "unallow", "unblock")) d = maxOf(d, s.delaySeconds(Groups.SLEEP))
        if (r.action == "allow" || r.action == "unallow" || r.action == "unblock") d = maxOf(d, s.delaySeconds(Groups.SLEEP))
        if (r.action == "downtime" || usesDowntime(r.whenC)) d = maxOf(d, s.delaySeconds(Groups.SLEEP))
                if (r.action == "check" || r.action == "uncheck") d = maxOf(d, s.delaySeconds(Groups.AI))
        if (r.action == "protect" || r.action == "keepalive") d = maxOf(d, s.delaySeconds(Groups.GUARD))
        if (r.action == "open") d = maxOf(d, s.delaySeconds(Groups.INSTAGRAM))
        if (r.action == "lock") d = maxOf(d, s.delaySeconds(Groups.GUARD))
        if (r.section != null) d = maxOf(d, s.delaySeconds(r.section))
        return d
    }

    /** Seconds a rule-line change waits. 0 for anything that only tightens. */
    fun changeDelaySeconds(s: Settings, c: Change, loosening: Boolean): Long {
        if (!loosening) return 0L
        val p = parseLine(c.value, buildDefs(s.rules + c.value))
        if (p !is Parsed.RuleLine) return s.delaySeconds(Groups.RULES)
        val base = touchedDelaySeconds(s, p.rule)
        val own = p.rule.delayMin?.let { it * 60L }
        return if (c.kind == Change.RULE_ADD) maxOf(base, own ?: 0L) else (own ?: base)
    }

    // ---------------------------------------------------------------- your switches, written as rules (for reading)

    /** Today's switches, lists, schedules and limits as rule lines. Shown for reference; not used for enforcement. */
    fun fromSettings(s: Settings): List<String> {
        val out = ArrayList<String>()
        fun nameOf(f: String) = HIDE_FEATURES.entries.firstOrNull { it.value == f }?.key
        val hides = sectionFeatures.filter { s.isOn(it) }.mapNotNull { nameOf(it)?.let { n -> "hide $n" } }
        if (hides.isNotEmpty()) { out.add("# Section switches"); out.addAll(hides) }
        val apps = ArrayList<String>()
        if (s.isOn(Features.IG_APP)) apps.add("block instagram")
        if (s.isOn(Features.SC_APP)) apps.add("block snapchat")
        s.userBlocked.forEach { apps.add("block $it") }
        if (apps.isNotEmpty()) { out.add("# Apps blocked"); out.addAll(apps) }
        val repeating = s.schedules.filter { !SleepSchedule.isOneOff(it) }.mapNotNull { SleepSchedule.parseEntry(it) as? SleepEntry.Recurring }
        if (repeating.isNotEmpty()) {
            out.add("# Scheduled downtime")
            repeating.forEach { out.add("downtime " + windowText(it.days, it.startMin, it.endMin)) }
            out.add("block everything when downtime")
            s.allowedPackages.forEach { out.add("allow $it when downtime") }
        }
        if (s.blockSchedules.isNotEmpty()) {
            out.add("# Blocking schedules")
            s.blockSchedules.mapNotNull { BlockSchedule.parse(it) }.forEach { e ->
                val r = SleepSchedule.parseEntry(e.rule) as? SleepEntry.Recurring ?: return@forEach
                val tgt = if (e.target in Features.blocks) {
                    SECTION_ALIASES.entries.firstOrNull { it.value == e.target }?.key
                        ?: if (e.target == Features.IG_APP) "instagram" else if (e.target == Features.SC_APP) "snapchat" else null
                } else e.target
                if (tgt != null) out.add("block $tgt when " + windowText(r.days, r.startMin, r.endMin))
            }
        }
        if (s.limits.isNotEmpty()) {
            out.add("# Daily limits")
            s.limits.forEach { (k, m) ->
                val tgt = Limits.packageOf(k)?.let { p -> APP_ALIASES.entries.firstOrNull { it.value == p }?.key ?: p }
                    ?: SECTION_ALIASES.entries.firstOrNull { it.value == k }?.key
                if (tgt != null) out.add("limit $tgt ${durStr(m)}")
            }
        }
        return out
    }

    fun durStr(m: Int): String {
        if (m <= 0) return "0m"
        val h = m / 60; val r = m % 60
        return (if (h > 0) "${h}h" else "") + (if (r > 0) "${r}m" else "")
    }

    private fun windowText(days: List<Int>, start: Int, end: Int): String {
        fun f(m: Int) = "%02d:%02d".format(m / 60, m % 60)
        val names = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
        val d = if (days.size == 7) "" else " " + days.sorted().joinToString(",") { names[it] }
        return f(start) + "-" + f(end) + d
    }

    // ---------------------------------------------------------------- editing a whole text

    data class Edit(val adds: List<String>, val removes: List<String>)

    /** Lines of an edited text: trimmed, blank lines dropped, repeats dropped. */
    fun linesOf(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /**
     * A line that was turned into a `# ` comment shows up in a [diff] as one added comment and one removed rule. Pulled
     * out here as a pause of that rule, so the comment only appears when the removal does, and cancelling the wait
     * leaves the rule exactly as it was. Returns the rest of the edit and the rules to pause.
     */
    fun splitPauses(edit: Edit): Pair<Edit, List<String>> {
        val pauses = ArrayList<String>()
        val adds = ArrayList<String>()
        val removes = ArrayList(edit.removes)
        for (a in edit.adds) {
            val inner = if (a.startsWith("#")) a.removePrefix("#").trim() else null
            if (inner != null && inner.isNotEmpty() && inner in removes && parseLine(inner, null) !is Parsed.Comment) { removes.remove(inner); pauses.add(inner) }
            else adds.add(a)
        }
        return Edit(adds, removes) to pauses
    }

    /** What turns [oldLines] into [newLines]: lines to add (in text order) and lines to remove. A changed line is one of each. */
    fun diff(oldLines: List<String>, newLines: List<String>): Edit {
        val o = oldLines.map { it.trim() }.filter { it.isNotEmpty() }
        val n = newLines.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return Edit(n.filter { it !in o }, o.filter { it !in n })
    }

    /**
     * "sat 16:00", "16:00", "mon" or "" -> a moment to test at (the next such day, or today). Null if it isn't understood.
     * Words other than a day name and a time are not allowed, so a typo isn't silently ignored.
     */
    fun parsePretend(text: String, now: Long, zone: ZoneId): Long? {
        val words = text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() && it != "now" }
        if (words.isEmpty()) return now
        var day: Int? = null
        var minutes: Int? = null
        for (w in words) {
            val d = DAY_WORDS[w]
            val m = hm(w)
            if (d != null && day == null) day = d
            else if (m != null && minutes == null) minutes = m
            else return null
        }
        val z = Instant.ofEpochMilli(now).atZone(zone)
        var date = z.toLocalDate()
        if (day != null) date = date.plusDays(((day - dayIndex(now, zone) + 7) % 7).toLong())
        val mm = minutes ?: (z.hour * 60 + z.minute)
        return date.atTime(mm / 60, mm % 60).atZone(zone).toInstant().toEpochMilli()
    }

    // ---------------------------------------------------------------- notes, preview, summary

    data class Note(val line: String, val text: String)

    private fun covers(broad: List<Target>?, narrow: List<Target>?): Boolean {
        if (broad == null) return true
        if (narrow == null) return false
        return narrow.all { n -> broad.any { b -> b.category == n.category && b.pkg == n.pkg && (b.section == null || b.section == n.section) } }
    }

    /**
     * Lines that do nothing, or that another line overrides, with a plain reason. Only clear cases are reported: a
     * missing note never means a line works, but a note always means it doesn't (as written).
     */
    fun redundancy(lines: List<String>, hasDowntime: Boolean = false): List<Note> {
        val infos = parseAll(lines)
        val rules = infos.mapNotNull { (it.parsed as? Parsed.RuleLine)?.rule?.let { r -> it.line to r } }
        val notes = ArrayList<Note>()
        val blocks = rules.filter { it.second.action == "block" }
        val hides = rules.filter { it.second.action == "hide" }
        val checks = rules.filter { it.second.action == "check" }
        val hasDown = hasDowntime || rules.any { it.second.action == "downtime" }
        for ((line, r) in rules) {
            when (r.action) {
                "unblock" -> {
                    val b = blocks.firstOrNull { covers(it.second.targets, r.targets) }
                    if (b == null) notes.add(Note(line, "Does nothing: no block line covers this."))
                    else if (b.second.targets == r.targets && b.second.whenC == r.whenC)
                        notes.add(Note(line, "Cancels `" + b.first + "`, so both do nothing."))
                }
                "unallow" -> if (rules.none { it.second.action == "allow" && covers(r.targets, it.second.targets) || it.second.action == "allow" && covers(it.second.targets, r.targets) })
                    notes.add(Note(line, "Does nothing: no allow line covers this."))
                "allow" -> if (blocks.isEmpty() && !hasDown)
                    notes.add(Note(line, "Does nothing yet: no block line or downtime for it to let this app through."))
                "uncheck" -> {
                    val missing = r.cats.filter { c -> checks.none { ch -> ch.second.cats.any { it.equals(c, true) } } }
                    if (missing.isNotEmpty()) notes.add(Note(line, "Does nothing for " + missing.joinToString(", ") + ": no check line names it."))
                }
                "unhide" -> if (hides.none { it.second.section == r.section })
                    notes.add(Note(line, "Does nothing: no hide line for this section."))
                "limit" -> {
                    val other = rules.firstOrNull { it.first != line && it.second.action == "limit" && it.second.limitTarget == r.limitTarget && it.second.whenC == r.whenC && it.second.minutes < r.minutes }
                    if (other != null) notes.add(Note(line, "The smaller limit `" + other.first + "` wins, so this one is never reached."))
                }
            }
        }
        return notes
    }

    /** Package names of every app kept installed by a `protect` line. */
    fun protectedPackages(rules: List<Rule>): Set<String> =
        rules.filter { it.action == "protect" }.flatMap { it.targets.orEmpty() }.map { it.pkg }.toSet()

    fun keepAlivePackages(rules: List<Rule>): Set<String> =
        rules.filter { it.action == "keepalive" }.flatMap { it.targets.orEmpty() }.map { it.pkg }.toSet()

    /**
     * The commands checked against each other: everything [redundancy] finds, plus lines that can never win, that repeat
     * another, or that cover each other. Only clear cases; no note means nothing was found, not that the lines are right.
     */
    fun conflicts(lines: List<String>, hasDowntime: Boolean = false): List<Note> {
        val notes = ArrayList(redundancy(lines, hasDowntime))
        val active = lines.filter { !it.trim().startsWith("#") }
        val usesIt = Regex("(?i)\\bwhen\\b.*\\b(downtime|sleep)\\b")
        if (active.none { usesIt.containsMatchIn(stripComment(it)) }) active.filter { it.trim().lowercase().startsWith("downtime ") }.forEach {
            notes.add(Note(it, "Only defines the downtime hours and blocks nothing by itself. Add: block everything when downtime"))
        }
        val rules = parseAll(lines).mapNotNull { (it.parsed as? Parsed.RuleLine)?.rule?.let { r -> it.line to r } }
        fun always(r: Rule) = r.whenC == null || r.whenC == Cond.Always
        val seen = HashSet<String>()
        fun add(line: String, text: String) { if (seen.add(line + "|" + text)) notes.add(Note(line, text)) }
        for ((line, r) in rules) {
            when (r.action) {
                "allow" -> rules.firstOrNull { it.second.action == "block" && it.second.targets == r.targets && it.second.targets != null && (always(it.second) || it.second.whenC == r.whenC) && it.second.priority >= r.priority }?.let {
                    add(line, "Never wins: at the same scope `" + it.first + "` beats `allow`. Make the allow more specific (one app inside a category) or remove one of them.")
                }
                "block" -> if (!r.conditionalLimit) {
                    val wider = rules.firstOrNull { it.first != line && it.second.action == "block" && always(it.second) && !it.second.conditionalLimit && covers(it.second.targets, r.targets) && (it.second.targets != r.targets || !always(r)) }
                    if (wider != null) add(line, "Already covered: `" + wider.first + "` blocks this all the time.")
                }
                "limit" -> rules.firstOrNull { it.second.action == "block" && always(it.second) && !it.second.conditionalLimit && covers(it.second.targets, r.targets) }?.let {
                    add(line, "Never reached: `" + it.first + "` blocks this all the time.")
                }
                "intent" -> {
                    rules.firstOrNull { it.second.action == "block" && always(it.second) && !it.second.conditionalLimit && covers(it.second.targets, r.targets) }?.let {
                        add(line, "Never shown: `" + it.first + "` blocks this all the time, so there is nothing to ask about.")
                    }
                    rules.firstOrNull { it.first != line && it.second.action == "intent" && it.second.targets == r.targets && it.second.whenC == r.whenC }?.let { add(line, "Repeats `" + it.first + "`.") }
                }
                "protect" -> rules.firstOrNull { it.first != line && it.second.action == "protect" && it.second.targets == r.targets }?.let { add(line, "Repeats `" + it.first + "`.") }
            }
        }
        // Two of the same line, spelled differently by spacing.
        val norm = HashMap<String, String>()
        for ((line, _) in rules) { val k = line.lowercase().replace(Regex("\\s+"), " "); val prev = norm.put(k, line); if (prev != null && prev != line) add(line, "Same as `$prev`.") }
        return notes
    }

    private val CRITICAL = mapOf(
        "app.focusfilter.mobile" to "this app itself",
        "com.android.settings" to "Settings",
        "com.google.android.dialer" to "the phone app",
        "com.android.dialer" to "the phone app",
        "com.android.vending" to "the Play Store",
        "com.google.android.apps.messaging" to "Messages",
        "com.android.systemui" to "the system interface"
    )

    /** `require … chrome` names the desktop browser: Chrome on Android can't run the extension (SUITE-SPEC §10). */
    const val CHROME_NOT_HERE = "Chrome on Android can't run the extension, so it can't be the checked browser here. Use firefox or edge."

    /** Plain-language warnings for lines being added that could lock the person out of something they need. */
    fun risks(adds: List<String>, all: List<String>): List<String> {
        val out = ArrayList<String>()
        val rules = parseAll(all).mapNotNull { (it.parsed as? Parsed.RuleLine)?.rule }
        val hasAllow = rules.any { it.action == "allow" }
        for (line in adds) {
            val r = (parseLine(line, buildDefs(all)) as? Parsed.RuleLine)?.rule ?: continue
            val always = r.whenC == null || r.whenC == Cond.Always
            if (r.action == "block" && r.targets == null) {
                if (always) out.add("`$line` blocks every app all the time, including calls and this app's settings.")
                else if (!hasAllow) out.add("`$line` blocks every app while it applies and nothing is allowed through. Add an `allow` line for the phone and Settings first.")
            }
            if (r.action == "block" || r.action == "limit") r.targets?.forEach { t ->
                CRITICAL[t.pkg]?.let { name -> if (t.section == null) out.add("`$line` affects $name, which you may need to fix things later.") }
            }
            if (r.action == "require") r.targets?.filter { !ExtGuard.isProtected(it.pkg) }?.forEach { t ->
                out.add("`$line`: ${t.pkg} can't be checked for the extension (only Firefox and Edge can), so it stays blocked.")
            }
            if (r.action == "limit" && r.minutes in 1..4) out.add("`$line` is only ${r.minutes} min: the app will be shut almost straight away.")
            if (r.action == "downtime" && always) out.add("`$line` has no time condition: downtime would never end.")
            if (r.action == "block" && always && r.delayMin != null && r.delayMin > 24 * 60) out.add("`$line` has a delay over a day: undoing it later will be slow.")
        }
        return out.distinct()
    }

    enum class PreviewKind { NOW, WAIT, REFUSED, SAME }
    data class PreviewItem(val line: String, val adding: Boolean, val kind: PreviewKind, val text: String)

    /** What saving [edit] would do, change by change, using the real engine on a copy: nothing is stored. */
    fun preview(s: Settings, edit: Edit, now: Long): List<PreviewItem> {
        var cur = s
        val out = ArrayList<PreviewItem>()
        fun run(line: String, adding: Boolean) {
            val c = if (adding) Change.addRule(line) else Change.removeRule(line)
            when (val o = Engine.request(cur, c, now)) {
                is Outcome.Applied -> { cur = o.settings; out.add(PreviewItem(line, adding, PreviewKind.NOW, "applies now")) }
                is Outcome.Queued -> {
                    cur = o.settings
                    val secs = ((Engine.dueAt(o.settings, o.pending) - now) / 1000).coerceAtLeast(0)
                    out.add(PreviewItem(line, adding, PreviewKind.WAIT, "waits " + Engine.formatSeconds(secs)))
                }
                is Outcome.Unchanged -> out.add(PreviewItem(line, adding, PreviewKind.SAME, "already so"))
                is Outcome.Rejected -> out.add(PreviewItem(line, adding, PreviewKind.REFUSED, "refused: " + o.message))
            }
        }
        edit.adds.forEach { run(it, true) }
        edit.removes.forEach { run(it, false) }
        return out
    }

    /** A few plain lines on what is in force right now, for the top of the screen. */
    fun nowSummary(s: Settings, now: Long, zone: ZoneId, usage: Map<String, Long>): List<String> {
        val eff = RuleEffects.effective(BlockSchedule.effective(s, now), now, zone, usage)
        val out = ArrayList<String>()
        if (RuleEffects.downtimeNow(eff, now, zone)) out.add("Downtime is on")
        val blocked = Features.blocks.filter { eff.isOn(it) }
        if (blocked.isNotEmpty()) out.add("Blocked: " + blocked.joinToString(", ") { Features.label(it).removePrefix("Block ").removePrefix("block ") })
        val lim = eff.limits.filter { it.value < 100_000 }
        if (lim.isNotEmpty()) out.add("Limits: " + lim.entries.joinToString(", ") { (k, m) -> (Limits.sectionLabel(k) ?: Limits.packageOf(k) ?: k) + " " + Limits.describeLeft(usage[k] ?: 0L, m) })
        val cats = RuleEffects.categories(s.rules)
        if (cats.isNotEmpty()) out.add("AI check: " + cats.joinToString(", "))
        val n = parseAll(s.rules).count { it.parsed is Parsed.RuleLine || it.parsed is Parsed.Define }
        if (n > 0) out.add("$n rule line" + (if (n == 1) "" else "s"))
        if (out.isEmpty()) out.add("Nothing is blocked right now")
        return out
    }

    // ---------------------------------------------------------------- tester

    /** What the rules would do for [target] at [now], in words. */
    fun explain(s: Settings, target: String, now: Long, zone: ZoneId, sleepOverride: Boolean?, usage: Map<String, Long>, tags: Map<String, List<String>> = emptyMap()): String {
        val t = parseTarget(target.trim()) ?: return "\"$target\" isn't an app or section."
        val rules = parsedRules(s.rules)
        if (rules.isEmpty()) return "You have no rules yet."
        val sleepNow = SleepSchedule.status(s.schedules, now, zone).active
        val ctx = Ctx(t.pkg, t.section, now, zone, sleepOverride ?: sleepNow, if (t.category != null) listOf(t.category) else tags[t.pkg].orEmpty()) { usage[it] ?: 0L }
        val r = evaluate(rules, ctx)
        val sb = StringBuilder()
        sb.append(t.label()).append(": ")
        val d = r.decision
        if (d == null) sb.append("no block or allow rule applies")
        else if (d.type == "block") sb.append("BLOCKED by  ").append(d.rule)
        else sb.append("allowed by  ").append(d.rule)
        if (t.section != null && t.section in r.hides) sb.append("\nHidden by a hide rule.")
        if (r.checks.isNotEmpty()) sb.append("\nAI check for: ").append(r.checks.joinToString(", "))
        sb.append("\nDowntime is ").append(if (r.downtime) "active" else "not active").append(".")
        return sb.toString()
    }

    // ---------------------------------------------------------------- trial: rules that switch themselves off

    private val trialTimeRe = Regex("^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2})$")

    private fun parseTrialTime(tok: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val m = trialTimeRe.matchEntire(tok) ?: return null
        return try {
            java.time.LocalDateTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt(), m.groupValues[5].toInt())
                .atZone(zone).toInstant().toEpochMilli()
        } catch (e: Exception) { null }
    }

    /** A trial length such as 90m, 2h, 7d or 1d12h, up to a year, in minutes. */
    fun trialMinutes(t: String?): Int? {
        val m = Regex("^(?:(\\d+)d)?(?:(\\d+)h)?(?:(\\d+)m)?$").matchEntire((t ?: "").lowercase()) ?: return null
        if (m.groupValues[1].isEmpty() && m.groupValues[2].isEmpty() && m.groupValues[3].isEmpty()) return null
        val total = (m.groupValues[1].ifEmpty { "0" }.toLongOrNull() ?: return null) * 1440 +
            (m.groupValues[2].ifEmpty { "0" }.toLongOrNull() ?: return null) * 60 + (m.groupValues[3].ifEmpty { "0" }.toLongOrNull() ?: return null)
        return if (total in 1..525_600L) total.toInt() else null
    }

    private val trialLenRe = Regex("(?i)(\\btrial\\s+)(?!until\\b)(\\S+)")
    private val trialUntilRe = Regex("(?i)\\btrial\\s+until\\s+(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2})")

    private fun codePart(line: String): String = stripComment(line)

    /** Turns `trial 7d` into `trial until 2026-12-21T17:46`, counted from [now]. Lines without a length are returned unchanged. */
    fun stampTrial(line: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val code = codePart(line)
        val m = trialLenRe.find(code) ?: return line
        val mins = trialMinutes(m.groupValues[2]) ?: return line
        val end = Instant.ofEpochMilli(now + mins * 60_000L).atZone(zone).withSecond(0).withNano(0)
        val iso = "%04d-%02d-%02dT%02d:%02d".format(end.year, end.monthValue, end.dayOfMonth, end.hour, end.minute)
        return code.substring(0, m.range.first) + m.groupValues[1] + "until " + iso + code.substring(m.range.last + 1) + line.substring(code.length)
    }

    /** When the line's trial ends, or null if it has no end time. */
    fun trialEnd(line: String, zone: ZoneId = ZoneId.systemDefault()): Long? =
        trialUntilRe.find(codePart(line))?.let { parseTrialTime(it.groupValues[1], zone) }

    /** The lines whose trial has ended by [now]. */
    fun expired(lines: List<String>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<String> =
        lines.filter { l -> val p = l.trim(); !p.startsWith("#") && (trialEnd(p, zone)?.let { it <= now } ?: false) }

    // ---------------------------------------------------------------- groups: several lines sharing one condition

    class GroupResult(val lines: List<String>, val errors: List<String>)

    private val groupHead = Regex("(?i)^group\\s+([a-z][a-z0-9_-]*)(?:\\s+when\\s+(.+?))?\\s*:\\s*$")
    private val tagRe = Regex("#\\s*\\[([a-z][a-z0-9_-]*)(?::\\s*([^\\]]*))?\\]\\s*(.*)$")
    private val clauseTail = Regex("^(.*?)((?:\\s+delay\\s+\\S+|\\s+priority\\s+\\S+|\\s+trial\\s+until\\s+\\S+|\\s+trial\\s+\\S+)*)$")

    private fun withGroup(line: String, name: String, cond: String): String? {
        val code = stripComment(line).trim()
        val comment = line.substring(stripComment(line).length).trim().removePrefix("#").trim()
        val first = code.substringBefore(' ').lowercase()
        if (cond.isNotEmpty() && first in setOf("define", "protect", "keepalive", "downtime", "lock")) return null
        val m = clauseTail.matchEntire(code) ?: return null
        val core = m.groupValues[1]
        val tail = m.groupValues[2]
        val whenAt = Regex("(?i)\\swhen\\s").find(core)
        val body = if (cond.isEmpty()) core
            else if (whenAt == null) "$core when $cond"
            else core.substring(0, whenAt.range.last + 1) + "(" + core.substring(whenAt.range.last + 1) + ") and (" + cond + ")"
        val tag = "# [" + name + (if (cond.isEmpty()) "" else ": $cond") + "]" + (if (comment.isEmpty()) "" else " $comment")
        return "$body$tail $tag"
    }

    /**
     * The editor's text with `group NAME [when COND]:` blocks (indented lines under a header) turned into ordinary
     * lines: each gets the group's condition added and a `# [NAME: COND]` tag, so [collapse] can show the block again.
     */
    fun expand(rawLines: List<String>): GroupResult {
        val out = ArrayList<String>(); val errors = ArrayList<String>()
        var name: String? = null; var cond = ""
        for (raw in rawLines) {
            val trimmed = raw.trim()
            val indented = raw.isNotEmpty() && (raw[0] == ' ' || raw[0] == '\t')
            if (trimmed.isEmpty()) { out.add(""); continue }
            val h = groupHead.matchEntire(trimmed)
            if (h != null && !indented) { name = h.groupValues[1].lowercase(); cond = h.groupValues[2].trim(); continue }
            if (trimmed.lowercase().startsWith("group ") && !indented) { errors.add("Write a group as: group exams when weekdays 09:00-17:00:   (with a colon, then the lines indented under it)"); name = null; continue }
            if (name != null && indented) {
                if (trimmed.startsWith("#") && !tagRe.containsMatchIn(trimmed)) { out.add(trimmed); continue }
                val g = withGroup(trimmed, name, cond)
                if (g == null) errors.add("\"" + trimmed.take(40) + "\" can't go in a group that has a condition (define, protect and downtime lines apply on their own).") else out.add(g)
            } else { name = null; out.add(trimmed) }
        }
        return GroupResult(out, errors)
    }

    /** The reverse of [expand]: lines tagged by a group are shown as an indented block under their `group` header. */
    fun collapse(lines: List<String>): List<String> {
        class Member(val idx: Int, val original: String)
        val groups = LinkedHashMap<Pair<String, String>, MutableList<Member>>()
        for ((i, l) in lines.withIndex()) {
            val code = stripComment(l)
            val t = tagRe.find(l.substring(code.length)) ?: continue
            val name = t.groupValues[1]; val cond = t.groupValues[2].trim()
            val note = t.groupValues[3].trim()
            val m = clauseTail.matchEntire(code.trim()) ?: continue
            var core = m.groupValues[1]; val tail = m.groupValues[2]
            if (cond.isNotEmpty()) {
                val suffix = ") and ($cond)"
                core = if (core.endsWith(suffix) && Regex("(?i)\\swhen\\s\\(").containsMatchIn(core)) {
                    val whenAt = Regex("(?i)\\swhen\\s\\(").find(core)!!
                    core.substring(0, whenAt.range.last) + core.substring(whenAt.range.last + 1, core.length - suffix.length)
                } else if (core.endsWith(" when $cond")) core.removeSuffix(" when $cond") else continue
            }
            groups.getOrPut(name to cond) { ArrayList() }.add(Member(i, core + tail + (if (note.isEmpty()) "" else " # $note")))
        }
        if (groups.isEmpty()) return lines
        val out = ArrayList<String>(); val done = HashSet<Pair<String, String>>()
        val memberOf = HashMap<Int, Pair<String, String>>()
        for ((k, ms) in groups) for (m in ms) memberOf[m.idx] = k
        for ((i, l) in lines.withIndex()) {
            val k = memberOf[i]
            if (k == null) { out.add(l); continue }
            if (done.add(k)) {
                out.add("group " + k.first + (if (k.second.isEmpty()) "" else " when " + k.second) + ":")
                for (m in groups[k]!!) out.add("    " + m.original)
            }
        }
        return out
    }
}
