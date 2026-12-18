package app.focusfilter.core

/** The next thing that will change by itself: a waiting change applying, downtime starting or ending, or a session ending. */
object NextUp {
    fun text(s: Settings, now: Long): String {
        val st = SleepSchedule.status(s.schedules, now)
        val cand = ArrayList<Pair<Long, String>>()
        s.pending.forEach { pc -> cand.add(Engine.dueAt(s, pc) to "a change applies") }
        val until = st.until
        val nextStart = st.nextStart
        if (st.active && until != null) cand.add(until to "downtime ends") else if (nextStart != null) cand.add(nextStart to "downtime starts")
        s.sessions.values.filter { it.endAt > now }.forEach { cand.add(it.endAt to "a focus session ends") }
        val n = cand.filter { it.first > now }.minByOrNull { it.first } ?: return ""
        return "Next: " + n.second + " " + SleepSchedule.formatClock(n.first, now) + " (in " + SleepSchedule.formatDuration(n.first - now) + ")"
    }
}
