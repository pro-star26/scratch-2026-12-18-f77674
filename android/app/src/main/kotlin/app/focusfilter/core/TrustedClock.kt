package app.focusfilter.core

/**
 * The time every delay, downtime window and trial is judged by. The phone's own clock can be set by hand (once
 * "Set time automatically" is off), so it is not taken on trust: the monotonic clock, which nobody can set, is
 * used to work out what the time ought to be, and a wall clock that disagrees is ignored while automatic time
 * is off. With automatic time on the network sets the clock, so a jump is believed.
 *
 * After a restart the monotonic clock starts again, so the check is weaker: the time can't go back past the last
 * time seen (plus the time since boot), but a jump forward across a restart can't be told from a long sleep.
 */
object TrustedClock {
    const val TOLERANCE_MS = 120_000L

    /** The last trusted time and the monotonic reading it was taken at. */
    data class State(val wall: Long = 0L, val elapsed: Long = 0L)

    /** [now] is the time to use; [moved] is how far the phone's clock was off from it (0 when it wasn't). */
    data class Reading(val now: Long, val state: State, val moved: Long)

    /**
     * [net] is the time the network says it is right now, when the phone has it (Android keeps its own network time that
     * setting the clock by hand doesn't touch). It beats everything else: a clock that disagrees with it is wrong, whether
     * automatic time is on, the phone restarted, or neither.
     */
    fun read(st: State, nowWall: Long, nowElapsed: Long, autoTime: Boolean, net: Long? = null, netCapable: Boolean = false): Reading {
        // A phone that can tell us the network time (Android 13+) has none yet: automatic time being on proves nothing
        // (it can be switched on offline, after the clock was set by hand), so a jump waits for the network to confirm it.
        val believeAuto = autoTime && !netCapable
        if (net != null) {
            val diff = nowWall - net
            return if (kotlin.math.abs(diff) <= TOLERANCE_MS) Reading(nowWall, State(nowWall, nowElapsed), 0L) else Reading(net, State(net, nowElapsed), diff)
        }
        if (st.wall <= 0L) return Reading(nowWall, State(nowWall, nowElapsed), 0L)
        if (nowElapsed >= st.elapsed) {
            val expected = st.wall + (nowElapsed - st.elapsed)
            val diff = nowWall - expected
            return if (kotlin.math.abs(diff) <= TOLERANCE_MS || believeAuto) Reading(nowWall, State(nowWall, nowElapsed), 0L)
            else Reading(expected, State(expected, nowElapsed), diff)
        }
        // restarted since the last reading
        val floor = st.wall + nowElapsed
        if (believeAuto) return Reading(nowWall, State(nowWall, nowElapsed), 0L)
        // Automatic time is off and nothing online has confirmed the time yet: a jump forward across a restart can't be told
        // from a long sleep, so it isn't believed until the network confirms it (the cost is only that waits don't count the time the phone was off).
        return if (kotlin.math.abs(nowWall - floor) <= TOLERANCE_MS) Reading(nowWall, State(nowWall, nowElapsed), 0L)
        else Reading(floor, State(floor, nowElapsed), nowWall - floor)
    }
}
