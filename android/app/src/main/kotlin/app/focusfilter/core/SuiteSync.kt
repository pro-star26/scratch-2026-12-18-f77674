package app.focusfilter.core

/**
 * The suite's shared gist files (SUITE-SPEC §5), as pure text handling so it is tested here:
 *   settings.json          delays (stricter wins) and other settings, written by the other apps
 *   device-<id>.json       one per device: who is locked, in downtime, protected, last seen
 *   lock.json              "lock everywhere": every app locks until `until` (tightening, so at once)
 * The network side is mobile/GistSync. Every time here is compared with the trusted clock the caller passes in.
 */
object SuiteSync {
    const val SETTINGS_FILE = "settings.json"
    const val LOCK_FILE = "lock.json"
    const val RULES_FILE = "focus-rules.json"
    const val DEVICE_PREFIX = "device-"
    const val DEVICE_SUFFIX = ".json"
    /** A device not seen for this long is shown as "not seen for X". */
    const val STALE_MS = 15 * 60_000L
    /** How often this device writes its own file, besides on every change. */
    const val WRITE_EVERY_MS = 5 * 60_000L
    /** The longest lock this phone starts at once; a longer one is renewed by the next sync while `until` is ahead. */
    const val MAX_LOCK_CHUNK_MS = SleepSchedule.MAX_ONE_OFF_MS
    private const val MAX_FILE = 64_000
    val KINDS = setOf("mac", "android", "firefox", "edge", "chrome")

    fun deviceFile(id: String) = DEVICE_PREFIX + id + DEVICE_SUFFIX
    fun isDeviceFile(name: String) = name.startsWith(DEVICE_PREFIX) && name.endsWith(DEVICE_SUFFIX) && name.length in 13..120
    /** Device ids are made by each app (a UUID here); only safe characters are accepted in a file name. */
    fun validId(id: String) = id.length in 4..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    // ---------------------------------------------------------------- times

    fun iso(ms: Long): String = java.time.Instant.ofEpochMilli(ms).toString()
    fun parseIso(s: Any?): Long? = (s as? String)?.let { try { java.time.Instant.parse(it).toEpochMilli() } catch (e: Exception) { null } }

    // ---------------------------------------------------------------- device-<id>.json

    data class Device(
        val id: String, val name: String, val kind: String, val app: String, val at: Long,
        val locked: Boolean, val lockUntil: Long?, val reason: String, val downtime: Boolean,
        val protection: String, val focusSession: Long?,
        /** The last 7 days (local dates, "2026-12-19") for History's "This week, all devices" (SUITE-SPEC §9). */
        val days: Map<String, Day> = emptyMap()
    ) {
        fun stale(now: Long) = now - at > STALE_MS
        /** "locked", "downtime" or "fine", for the colour on Today. */
        fun state(now: Long): String = when {
            locked && (lockUntil == null || lockUntil > now) -> "locked"
            downtime -> "downtime"
            else -> "fine"
        }
    }

    fun deviceJson(d: Device): String = Json.stringify(linkedMapOf<String, Any?>(
        "format" to "ffs-device", "version" to 1, "id" to d.id, "name" to d.name.take(60), "kind" to d.kind, "app" to d.app.take(60),
        "at" to iso(d.at), "locked" to d.locked, "lockUntil" to d.lockUntil?.let { iso(it) }, "reason" to d.reason.take(200),
        "downtime" to d.downtime, "protection" to d.protection, "focusSession" to d.focusSession?.let { iso(it) },
        "days" to d.days.toSortedMap().mapValues { (_, v) -> linkedMapOf("focusMinutes" to v.focusMinutes, "blocked" to v.blocked, "limitedMinutes" to v.limitedMinutes) }
    ))

    fun parseDevice(text: String): Device? {
        if (text.length > MAX_FILE) return null
        val m = try { Json.parse(text) as? Map<*, *> } catch (e: Exception) { null } ?: return null
        if (m["format"] != "ffs-device") return null
        val id = (m["id"] as? String)?.takeIf { validId(it) } ?: return null
        val at = parseIso(m["at"]) ?: return null
        val kind = (m["kind"] as? String)?.takeIf { it in KINDS } ?: "unknown"
        val prot = (m["protection"] as? String)?.takeIf { it in setOf("ok", "warn", "off") } ?: "warn"
        return Device(
            id = id, name = clean(m["name"] as? String ?: id, 60), kind = kind, app = clean(m["app"] as? String ?: "", 60), at = at,
            locked = m["locked"] == true, lockUntil = parseIso(m["lockUntil"]), reason = clean(m["reason"] as? String ?: "", 200),
            downtime = m["downtime"] == true, protection = prot, focusSession = parseIso(m["focusSession"]),
            days = parseDays(m["days"])
        )
    }

    // ---------------------------------------------------------------- days (weekly report)

    data class Day(val focusMinutes: Int, val blocked: Int, val limitedMinutes: Int) {
        operator fun plus(o: Day) = Day(focusMinutes + o.focusMinutes, blocked + o.blocked, limitedMinutes + o.limitedMinutes)
    }
    val NO_DAY = Day(0, 0, 0)
    private val dateRe = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    /** A device's `days`: bad keys dropped, numbers clamped to 0..1440 minutes and 0..100000 blocks, at most 14 entries. */
    fun parseDays(v: Any?): Map<String, Day> {
        val m = v as? Map<*, *> ?: return emptyMap()
        fun n(x: Any?, max: Int) = ((x as? Number)?.toDouble() ?: 0.0).let { if (it.isNaN()) 0 else it.coerceIn(0.0, max.toDouble()).toInt() }
        val out = java.util.TreeMap<String, Day>()
        for ((k, d) in m) {
            val key = k as? String ?: continue
            if (!dateRe.matches(key)) continue
            val o = d as? Map<*, *> ?: continue
            out[key] = Day(n(o["focusMinutes"], 1440), n(o["blocked"], 100_000), n(o["limitedMinutes"], 1440))
        }
        return out.entries.toList().takeLast(14).associate { it.key to it.value }
    }

    /** The 7 local dates ending [today] ("2026-12-19"), oldest first. */
    fun lastWeek(today: String): List<String> = (6 downTo 0).map { java.time.LocalDate.parse(today).minusDays(it.toLong()).toString() }

    /** One device's total over the 7 days ending [today] (only those dates count). */
    fun weekOf(d: Device, today: String): Day = lastWeek(today).fold(NO_DAY) { acc, k -> acc + (d.days[k] ?: NO_DAY) }

    /** Every device that sends `days`, with its week, and the sum. */
    fun week(devices: List<Device>, today: String): Pair<Day, List<Pair<Device, Day>>> {
        val rows = devices.filter { it.days.isNotEmpty() }.map { it to weekOf(it, today) }
        return rows.fold(NO_DAY) { a, r -> a + r.second } to rows
    }

    /** Every device file in a gist's files (name to content), newest first; broken ones are left out. */
    fun devices(files: Map<String, String>): List<Device> =
        files.filterKeys { isDeviceFile(it) }.values.mapNotNull { parseDevice(it) }.sortedByDescending { it.at }

    /** "just now", "4 min ago", "not seen for 3 h". */
    fun lastSeen(d: Device, now: Long): String {
        val ago = (now - d.at).coerceAtLeast(0L)
        val txt = when {
            ago < 60_000L -> "just now"
            ago < 3600_000L -> "${ago / 60_000L} min"
            ago < 48 * 3600_000L -> "${ago / 3600_000L} h"
            else -> "${ago / 86_400_000L} days"
        }
        return if (ago < 60_000L) "Seen just now" else if (d.stale(now)) "Not seen for $txt" else "Seen $txt ago"
    }

    private fun clean(s: String, max: Int) = s.replace(Regex("[\\u0000-\\u001f]"), " ").trim().take(max)

    // ---------------------------------------------------------------- lock.json

    /** lock.json's optional `session` (SUITE-SPEC §9): a device that knows a session by this name starts it. */
    data class LockSession(val name: String, val minutes: Int?, val strict: Boolean)

    data class Lock(val id: String, val from: String, val until: Long, val reason: String, val session: LockSession? = null)

    fun lockJson(l: Lock): String = Json.stringify(linkedMapOf<String, Any?>(
        "format" to "ffs-lock", "version" to 1, "id" to l.id, "from" to l.from, "until" to iso(l.until), "reason" to l.reason.take(200)
    ).also { m -> l.session?.let { m["session"] = linkedMapOf("name" to it.name, "minutes" to it.minutes, "strict" to it.strict) } })

    private fun parseLockSession(v: Any?): LockSession? {
        val m = v as? Map<*, *> ?: return null
        val name = clean(m["name"] as? String ?: return null, 40).takeIf { it.isNotEmpty() } ?: return null
        val mins = (m["minutes"] as? Number)?.toInt()?.takeIf { it in 1..1440 }
        return LockSession(name, mins, m["strict"] == true)
    }

    /**
     * The session line on this phone that [lock]'s session names (case and spaces ignored), or null. Starting it is
     * tightening, so it is instant; a name this phone doesn't know is applied as a plain lock with the name as reason.
     */
    fun knownSession(lock: Lock?, sessionNames: List<String>): String? {
        val want = lock?.session?.name?.let { norm(it) } ?: return null
        return sessionNames.firstOrNull { norm(it) == want }
    }
    private fun norm(s: String) = s.lowercase().replace(Regex("[\\s_-]+"), "")

    fun parseLock(text: String): Lock? {
        if (text.length > MAX_FILE) return null
        val m = try { Json.parse(text) as? Map<*, *> } catch (e: Exception) { null } ?: return null
        if (m["format"] != "ffs-lock") return null
        val id = (m["id"] as? String)?.takeIf { it.length in 1..80 } ?: return null
        val until = parseIso(m["until"]) ?: return null
        return Lock(id, clean(m["from"] as? String ?: "", 80), until, clean(m["reason"] as? String ?: "", 200), parseLockSession(m["session"]))
    }

    /**
     * How long a downtime to start now for [lock], or null for none. A lock applies while `until` is ahead of the trusted
     * clock; once started it runs to its end (nothing in the gist can end it early, and a deleted file changes nothing).
     * [coveredUntil] is when the downtime this phone already started for it ends: a lock longer than one downtime
     * (24 hours) is renewed when that one is over.
     */
    fun lockDurationToStart(lock: Lock?, now: Long, coveredUntil: Long): Long? {
        if (lock == null || lock.until <= now) return null
        if (coveredUntil > now + 60_000L) return null
        val left = lock.until - now
        if (left < 60_000L) return null
        return minOf(left, MAX_LOCK_CHUNK_MS)
    }

    // ---------------------------------------------------------------- settings.json

    /**
     * The suite's delay groups and the delays on this phone they stand for. Groups with nothing like them here
     * (websites, extensions, downloads) are left out.
     */
    val groupMap: Map<String, List<String>> = mapOf(
        "schedules" to listOf(Groups.SLEEP),
        "curfew" to listOf(Groups.SLEEP),
        "apps" to listOf(Groups.ALLOW),
        "ai" to listOf(Groups.AI),
        "rules" to listOf(Groups.RULES),
        "protection" to listOf(Groups.GUARD)
    )

    /** settings.json's delays, as seconds for this phone's groups (the stricter of two suite groups that share one). */
    fun parseDelays(text: String): Map<String, Long>? {
        if (text.length > MAX_FILE) return null
        val m = try { Json.parse(text) as? Map<*, *> } catch (e: Exception) { null } ?: return null
        if (m["format"] != "ffs-settings") return null
        val d = m["delays"] as? Map<*, *> ?: return emptyMap()
        val out = HashMap<String, Long>()
        for ((k, v) in d) {
            val mins = (v as? Number)?.toDouble() ?: continue
            if (mins.isNaN() || mins < 0) continue
            val secs = (mins * 60).toLong().coerceIn(0L, Engine.MAX_DELAY_SECONDS)
            for (g in groupMap[k as? String] ?: continue) out[g] = maxOf(out[g] ?: 0L, secs)
        }
        return out
    }

    /**
     * The delay changes to request so this phone matches settings.json. Each goes through the normal engine: a longer
     * delay applies at once, a shorter one waits out the current delay like any loosening. One already waiting with the
     * same value isn't asked again (asking again would restart its wait).
     */
    fun delayChanges(s: Settings, remote: Map<String, Long>): List<Change> =
        remote.mapNotNull { (g, secs) ->
            if (s.delaySeconds(g) == secs) return@mapNotNull null
            val c = Change.delay(g, secs)
            if (s.pending.any { it.change == c }) null else c
        }
}
