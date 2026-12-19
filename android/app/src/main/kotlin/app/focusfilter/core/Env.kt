package app.focusfilter.core

/**
 * What the phone reports about where it is: the Wi-Fi network it is on and its last known position. The Android side
 * fills this in; the rules (`wifi "name"`, `near lat,lon 200m`) read it. Nothing known means a condition is false, so a
 * rule that needs a place doesn't fire until the phone has said where it is.
 *
 * A place can be faked (a hotspot with the same name, a mock position), and a place can also vanish (location switched
 * off), so a change of place is not believed straight away in the direction that loosens. The rules are judged twice
 * when the two differ: with where the phone is now, and with where it has been for the whole commands delay. Whichever
 * is stricter wins. Arriving somewhere restricts at once; leaving only loosens after the delay, like any other loosening.
 */
object Env {
    const val LOC_MAX_AGE_MS = 45 * 60_000L
    /** A position that moved less than this since the last confirmed one is the same place (GPS jitter). */
    const val SLOP_M = 150.0

    @Volatile var wifi: String? = null
    @Volatile var lat: Double? = null
    @Volatile var lon: Double? = null
    @Volatile var locAt: Long = 0L
    /** Names of the Bluetooth audio devices connected, in lower case. */
    @Volatile var bluetooth: Set<String> = emptySet()
    @Volatile var charging: Boolean = false
    @Volatile var driving: Boolean = false
    /** Titles (lower case) of the calendar events on now. */
    @Volatile var events: Set<String> = emptySet()
    /** When each of those events ends (epoch ms), by lower-case title; the latest when two share a title. */
    @Volatile var eventEnds: Map<String, Long> = emptyMap()

    /** The latest end among the events on now that match [word] (any, when null), or null. Read for extending only. */
    fun eventEnd(word: String?): Long? = eventEnds.filterKeys { word == null || it.contains(word.lowercase()) }.values.maxOrNull()

    /** The place that has held for the whole delay: what the rules are also judged against. */
    data class Confirmed(val wifi: String? = null, val known: Boolean = false, val lat: Double = 0.0, val lon: Double = 0.0,
                         val bluetooth: Set<String> = emptySet(), val charging: Boolean = false, val driving: Boolean = false, val events: Set<String> = emptySet())

    @Volatile var confirmed: Confirmed? = null; private set
    private var pending: Confirmed? = null
    private var pendingSince = 0L

    private val useConfirmed = ThreadLocal.withInitial { false }

    fun reset() { wifi = null; lat = null; lon = null; locAt = 0L; bluetooth = emptySet(); charging = false; driving = false; events = emptySet(); eventEnds = emptyMap(); confirmed = null; pending = null; pendingSince = 0L }

    /** Brings back the confirmed place saved before a restart (so a restart can't be used to accept a new place at once). */
    fun restore(c: Confirmed?) { confirmed = c; pending = null }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2)
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(a)))
    }

    private fun currentPlace(now: Long): Confirmed {
        val la = lat; val lo = lon
        val known = la != null && lo != null && locAt > 0L && now - locAt <= LOC_MAX_AGE_MS
        return Confirmed(wifi, known, if (known) la!! else 0.0, if (known) lo!! else 0.0, bluetooth, charging, driving, events)
    }

    private fun same(a: Confirmed, b: Confirmed): Boolean {
        if (a.wifi != b.wifi || a.known != b.known || a.bluetooth != b.bluetooth || a.charging != b.charging || a.driving != b.driving || a.events != b.events) return false
        return !a.known || distanceM(a.lat, a.lon, b.lat, b.lon) <= SLOP_M
    }

    /**
     * Called whenever the phone's place has been read. A new place becomes the confirmed one once it has held for
     * [holdMs] (the delay for commands); with no delay it is believed at once. The first ever reading is taken as it is.
     */
    @Synchronized fun observe(now: Long, holdMs: Long) {
        val cur = currentPlace(now)
        val conf = confirmed
        if (conf == null || holdMs <= 0L) { confirmed = cur; pending = null; return }
        if (same(cur, conf)) { pending = null; return }
        val p = pending
        if (p == null || !same(cur, p)) { pending = cur; pendingSince = now; return }
        if (now - pendingSince >= holdMs) { confirmed = cur; pending = null }
    }

    /** True when the place the phone reports now isn't the confirmed one yet. */
    fun differs(now: Long): Boolean {
        val c = confirmed ?: return false
        return !same(currentPlace(now), c)
    }

    /** Runs [block] reading the confirmed place instead of the current one. */
    fun <T> asConfirmed(block: () -> T): T {
        val before = useConfirmed.get()
        useConfirmed.set(true)
        try { return block() } finally { useConfirmed.set(before) }
    }

    fun wifiName(): String? = if (useConfirmed.get()) confirmed?.wifi else wifi
    fun isCharging(): Boolean = if (useConfirmed.get()) confirmed?.charging == true else charging
    fun isDriving(): Boolean = if (useConfirmed.get()) confirmed?.driving == true else driving
    fun hasBluetooth(name: String): Boolean = (if (useConfirmed.get()) confirmed?.bluetooth ?: emptySet() else bluetooth).contains(name.lowercase())
    fun inEvent(word: String?): Boolean {
        val ev = if (useConfirmed.get()) confirmed?.events ?: emptySet() else events
        return if (word == null) ev.isNotEmpty() else ev.any { it.contains(word.lowercase()) }
    }

    /** True when the position is recent enough and within [radiusM] metres of the point. */
    fun near(lat: Double, lon: Double, radiusM: Int, now: Long): Boolean {
        if (useConfirmed.get()) {
            val c = confirmed ?: return false
            return c.known && distanceM(c.lat, c.lon, lat, lon) <= radiusM
        }
        val la = this.lat; val lo = this.lon
        if (la == null || lo == null || locAt <= 0L || now - locAt > LOC_MAX_AGE_MS) return false
        return distanceM(la, lo, lat, lon) <= radiusM
    }
}
