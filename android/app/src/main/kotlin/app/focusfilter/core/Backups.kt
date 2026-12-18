package app.focusfilter.core

/**
 * Rolling backups of the saved settings, so a damaged save doesn't quietly turn into "blank slate" (everything
 * allowed). Each save carries a checksum; when it doesn't match on load, the newest backup that does is used.
 * There is deliberately no button to restore one by hand: that would be a way round the delays.
 */
object Backups {
    const val MAX = 8
    const val EVERY_MS = 30 * 60_000L

    class Slot(val at: Long, val payload: String, val sum: String)

    fun sum(payload: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun valid(payload: String?, sum: String?): Boolean = payload != null && sum != null && sum(payload) == sum

    /** The slots with a new snapshot added when the newest is older than [EVERY_MS] (newest first, at most [MAX]). */
    fun push(slots: List<Slot>, payload: String, now: Long): List<Slot> {
        val newest = slots.firstOrNull()
        if (newest != null && newest.payload == payload) return slots
        if (newest != null && now - newest.at in 0 until EVERY_MS) return slots
        return (listOf(Slot(now, payload, sum(payload))) + slots).take(MAX)
    }

    /** The newest slot whose checksum still matches, or null. */
    fun newestValid(slots: List<Slot>): Slot? = slots.firstOrNull { valid(it.payload, it.sum) }

    fun encode(slots: List<Slot>): String = Json.stringify(slots.map { linkedMapOf("at" to it.at, "p" to it.payload, "s" to it.sum) })

    fun decode(text: String?): List<Slot> {
        if (text.isNullOrEmpty()) return emptyList()
        val arr = try { Json.parse(text) } catch (e: JsonException) { return emptyList() } as? List<*> ?: return emptyList()
        return arr.mapNotNull { m ->
            val x = m as? Map<*, *> ?: return@mapNotNull null
            Slot((x["at"] as? Number)?.toLong() ?: 0L, x["p"] as? String ?: return@mapNotNull null, x["s"] as? String ?: return@mapNotNull null)
        }
    }

    /** What to do with the saved text on load: use it, or fall back to a backup. */
    fun choose(saved: String?, savedSum: String?, slots: List<Slot>): String? {
        if (saved == null) return newestValid(slots)?.payload // nothing saved at all: only a backup can bring the rules back
        if (savedSum == null || valid(saved, savedSum)) return saved
        return newestValid(slots)?.payload ?: saved
    }
}
