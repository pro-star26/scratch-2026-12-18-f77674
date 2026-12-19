package app.focusfilter.core

/**
 * Status at a glance (SUITE-SPEC §8), the same three states on every app: free (muted), locked (red), waiting
 * (orange). The Today hero, the quick tile and the widget all use this.
 *  - Locked: a focus session, a lock or a downtime is running now.
 *  - Waiting: nothing is locked, but a change is waiting out its delay.
 *  - Free: neither.
 */
object Glance {
    enum class State(val word: String) { FREE("Free"), LOCKED("Locked"), WAITING("Waiting") }

    /** [until] is when the state is next due to change (the lock ends, the first waiting change applies), if known. */
    data class Now(val state: State, val until: Long?, val reason: String)

    fun of(s: Settings, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Now {
        val running = s.sessions.filter { it.value.endAt > now }
        val down = try { SleepSchedule.status(s.schedules, now, zone) } catch (e: Throwable) { null }
        if (running.isNotEmpty() || down?.active == true) {
            val ends = running.values.map { it.endAt } + listOfNotNull(if (down?.active == true && !down.indefinite) down.until else null)
            val forever = down?.active == true && (down.indefinite || down.until == null)
            val reason = when {
                running.keys.any { it == Change.LOCK_SESSION } -> "Locked"
                running.isNotEmpty() -> "Focus: " + running.keys.first()
                else -> "Downtime"
            }
            return Now(State.LOCKED, if (forever) null else ends.maxOrNull(), reason)
        }
        if (s.pending.isNotEmpty()) {
            val n = s.pending.size
            val timed = s.pending.filter { !it.partner }
            val reason = if (timed.isEmpty()) WAITING_FOR_PARTNER else "$n change" + (if (n == 1) "" else "s") + " waiting"
            return Now(State.WAITING, timed.minOfOrNull { it.applyAt }, reason)
        }
        return Now(State.FREE, null, "Nothing is locked")
    }

    /** The colour role for a state: free is muted, locked red, waiting orange. */
    fun color(state: State, p: SuiteColors.Palette): Int = when (state) {
        State.FREE -> p.muted
        State.LOCKED -> p.red
        State.WAITING -> p.orange
    }

    /** "Applies in 12 m": the waiting-row words, the same on every app (SUITE-SPEC §8). */
    fun appliesIn(applyAt: Long, now: Long): String = "Applies in " + Durations.format(applyAt - now)

    const val WAITING_FOR_PARTNER = "Waiting for partner"
}
