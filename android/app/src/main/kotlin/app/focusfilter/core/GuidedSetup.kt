package app.focusfilter.core

/**
 * Guided setup (SUITE-SPEC §10): the same five steps on every device, in this order. The optional ones can be skipped.
 * Shown on Today until every step is done or skipped.
 */
object GuidedSetup {
    enum class Step(val title: String, val optional: Boolean) {
        NAME("Name this device", false), CHECKS("Protection checks", false), SYNC("Sync", true), RULE("First rule", false), PARTNER("Partner", true)
    }

    data class Facts(val named: Boolean, val checksOk: Boolean, val synced: Boolean, val hasRule: Boolean, val partner: Boolean, val skipped: Set<String> = emptySet())

    fun done(step: Step, f: Facts): Boolean = when (step) {
        Step.NAME -> f.named
        Step.CHECKS -> f.checksOk
        Step.SYNC -> f.synced
        Step.RULE -> f.hasRule
        Step.PARTNER -> f.partner
    } || (step.optional && step.name in f.skipped)

    /** "2 of 5 done". */
    fun progress(f: Facts): Pair<Int, Int> = Step.values().count { done(it, f) } to Step.values().size

    /** The first step not done yet, or null when setup is finished. */
    fun next(f: Facts): Step? = Step.values().firstOrNull { !done(it, f) }
}
