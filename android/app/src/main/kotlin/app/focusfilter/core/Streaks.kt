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

    /** A day in the clean-day calendar (SUITE-SPEC §10): clean (green), loosened or not tracked (muted); today is outlined. */
    enum class Day { CLEAN, LOOSENED, NONE }
    data class Cell(val day: Int, val state: Day, val today: Boolean)

    /**
     * The month grid for [year]/[month]: weeks Monday first, null for the blanks before the 1st and after the last day.
     * A day is clean when tracking had started, it isn't in the future, and nothing was loosened on it.
     */
    fun month(loosened: Set<Long>, first: Long, today: Long, year: Int, month: Int): List<List<Cell?>> {
        val d1 = java.time.LocalDate.of(year, month, 1)
        val n = d1.lengthOfMonth()
        val lead = d1.dayOfWeek.value - 1
        val cells = ArrayList<Cell?>()
        repeat(lead) { cells.add(null) }
        for (i in 1..n) {
            val e = d1.plusDays((i - 1).toLong()).toEpochDay()
            val st = when { e < first || e > today -> Day.NONE; e in loosened -> Day.LOOSENED; else -> Day.CLEAN }
            cells.add(Cell(i, st, e == today))
        }
        while (cells.size % 7 != 0) cells.add(null)
        return cells.chunked(7)
    }

    /** What a screen reader says for the grid: "December 2026: 12 clean days of 19". */
    fun monthSummary(grid: List<List<Cell?>>, monthName: String): String {
        val all = grid.flatten().filterNotNull()
        val counted = all.count { it.state != Day.NONE }
        return "$monthName: ${all.count { it.state == Day.CLEAN }} clean day" + (if (all.count { it.state == Day.CLEAN } == 1) "" else "s") + " of $counted"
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
