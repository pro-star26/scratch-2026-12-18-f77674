package app.focusfilter.core

/**
 * Streaks: a day counts as clean when nothing was loosened on it. [loosened] holds the epoch days on which a loosening
 * landed (applied); [first] is the day tracking started, so days before it never count.
 */
object Streaks {
    data class Result(val current: Int, val best: Int, val cleanDays: Int, val totalDays: Int)

    fun compute(loosened: Set<Long>, first: Long, today: Long): Result {
        if (today < first) return Result(0, 0, 0, 0)
        var best = 0; var run = 0; var clean = 0
        for (d in first..today) {
            if (d in loosened) run = 0 else { run++; clean++; if (run > best) best = run }
        }
        // today isn't over, so a loosening today ends the run but a quiet today doesn't have to count against it
        return Result(run, best, clean, (today - first + 1).toInt())
    }

    /** One-line summary for the weekly report. */
    fun report(loosened: Set<Long>, first: Long, today: Long, sessions: Int, sessionMinutes: Int, blocks: Int): List<String> {
        val r = compute(loosened, first, today)
        val weekAgo = today - 6
        val looseWeek = loosened.count { it in maxOf(weekAgo, first)..today }
        val lines = ArrayList<String>()
        lines.add("Streak: ${r.current} day${if (r.current == 1) "" else "s"} without loosening (best ${r.best}).")
        lines.add(if (looseWeek == 0) "No loosening this week." else "$looseWeek day${if (looseWeek == 1) "" else "s"} this week had a loosening.")
        if (sessions > 0) lines.add("$sessions focus session${if (sessions == 1) "" else "s"}, ${sessionMinutes / 60}h ${sessionMinutes % 60}m in total.")
        if (blocks > 0) lines.add("$blocks time${if (blocks == 1) "" else "s"} something was blocked.")
        return lines
    }
}
