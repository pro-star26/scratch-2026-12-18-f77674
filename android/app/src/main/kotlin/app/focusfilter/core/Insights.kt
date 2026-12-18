package app.focusfilter.core

/**
 * What the weekly summary says about the numbers: block-free streaks, this week against last, and a few suggestions
 * that can be added in one tap. Pure functions of counts, so they are tested here.
 */
object Insights {
    /** [rule] is a command line to add, [change] some other setting to change; with neither it is advice only. */
    data class Suggestion(val text: String, val rule: String? = null, val change: Change? = null, val label: String? = null)

    /** Days in a row, counting back from yesterday, with no blocks at all. [perDay] is oldest first and ends with today. */
    fun streak(perDay: List<Pair<String, Int>>): Int {
        var n = 0
        for (i in perDay.size - 2 downTo 0) { if (perDay[i].second == 0) n++ else break }
        return n
    }

    /** Longest run of block-free days anywhere in [perDay], today excluded. */
    fun bestStreak(perDay: List<Pair<String, Int>>): Int {
        var best = 0; var cur = 0
        for (i in 0 until (perDay.size - 1).coerceAtLeast(0)) { if (perDay[i].second == 0) { cur++; if (cur > best) best = cur } else cur = 0 }
        return best
    }

    /** (last 7 days, the 7 before), or null when there are fewer than 14 days of counts. */
    fun trend(perDay: List<Pair<String, Int>>): Pair<Int, Int>? {
        if (perDay.size < 14) return null
        val last = perDay.takeLast(7).sumOf { it.second }
        val before = perDay.dropLast(7).takeLast(7).sumOf { it.second }
        return last to before
    }

    private fun clock(h: Int) = (if (h % 24 < 10) "0" else "") + (h % 24) + ":00"

    /**
     * [hours]: blocks by hour of day over the last 7 days. [answers]: why-did-you-open answers. [topApps]: most blocked apps, by name.
     */
    fun suggestions(perDay: List<Pair<String, Int>>, hours: IntArray, answers: List<Pair<String, Int>>, topApps: List<Pair<String, Int>>, s: Settings): List<Suggestion> {
        val week = perDay.takeLast(7).sumOf { it.second }
        if (week < 5 || hours.size != 24) return emptyList()
        val out = ArrayList<Suggestion>()
        val hourTotal = hours.sum().coerceAtLeast(1)
        // Late evening: a wind-down helps you stop before it happens.
        val night = listOf(22, 23, 0, 1, 2).sumOf { hours[it] }
        if (night * 100 / hourTotal >= 40 && Options.value(s, Options.WD_MIN) == 0)
            out.add(Suggestion("$night of your ${hourTotal} blocks this week came between 22:00 and 03:00. A bedtime wind-down dims the screen before downtime starts, which makes stopping easier.",
                change = Change.option(Options.WD_MIN, 20), label = "Turn on a 20 minute wind-down"))
        // One busy window: make it a downtime.
        var bestStart = 0; var best = -1
        for (h in 0 until 24) { val v = hours[h] + hours[(h + 1) % 24] + hours[(h + 2) % 24]; if (v > best) { best = v; bestStart = h } }
        if (hourTotal >= 8 && best * 100 / hourTotal >= 60) {
            val line = "downtime ${clock(bestStart)}-${clock(bestStart + 3)} daily"
            if (s.rules.none { it.trim().equals(line, true) })
                out.add(Suggestion("$best of your $hourTotal blocks came between ${clock(bestStart)} and ${clock(bestStart + 3)}. Making that a downtime means it isn't a daily fight.", rule = line, label = "Add: $line"))
        }
        // Why you open blocked apps.
        val answered = answers.sumOf { it.second }
        val top = answers.firstOrNull()
        if (top != null && answered >= 6 && top.second * 100 / answered >= 50 && (top.first == "Bored" || top.first == "Habit"))
            out.add(Suggestion("Most of the times you opened a blocked app (${top.second} of $answered) you said \"${top.first}\". That is usually a cue to put something else in that moment: a short walk, a glass of water, a book within reach."))
        // One app dominating.
        val first = topApps.firstOrNull()
        if (first != null && first.second >= 6 && first.second * 100 / week >= 40)
            out.add(Suggestion("${first.first} accounts for ${first.second} of your $week blocks. If you keep reaching for it, consider taking it off your phone for a week; a protect line can then keep it from coming back on a bad evening."))
        return out.take(4)
    }
}
