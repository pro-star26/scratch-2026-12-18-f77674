import app.focusfilter.core.*
import app.focusfilter.core.ServiceHealth.Action

/** The guard must come back by itself after a night: ServiceHealth decisions and the clock across a long offline sleep. */
fun overnightTests() {
    val base = ServiceHealth.Facts(
        needed = true, listed = true, connected = true, lastCheckAgoMs = 1_000L, processAgeMs = 8 * 3_600_000L,
        sinceBootMs = 3 * 86_400_000L, screenOnForMs = 60_000L, lastReviveAgoMs = null, canWriteSecure = true
    )
    check("health: running and checking is fine", ServiceHealth.decide(base) == Action.OK)
    check("health: nothing set up needs nothing", ServiceHealth.decide(base.copy(needed = false, listed = false, connected = false)) == Action.OK)
    check("health: switched off asks the person", ServiceHealth.decide(base.copy(listed = false, connected = false)) == Action.ASK_USER)

    // The overnight case: Settings says on, Android isn't running it.
    val dead = base.copy(connected = false, lastCheckAgoMs = null)
    check("health: on but not running is revived", ServiceHealth.decide(dead) == Action.REVIVE)
    check("health: revived with the screen off too (an alarm in the night)", ServiceHealth.decide(dead.copy(screenOnForMs = null)) == Action.REVIVE)
    check("health: without the grant, asks the person", ServiceHealth.decide(dead.copy(canWriteSecure = false)) == Action.ASK_USER)
    check("health: just after the process started, waits for Android to bind it", ServiceHealth.decide(dead.copy(processAgeMs = 5_000L)) == Action.WAIT)
    check("health: just after a restart, waits longer", ServiceHealth.decide(dead.copy(sinceBootMs = 40_000L)) == Action.WAIT)
    check("health: grace ends", ServiceHealth.decide(dead.copy(processAgeMs = ServiceHealth.PROCESS_GRACE_MS)) == Action.REVIVE)
    check("health: not toggled again straight away", ServiceHealth.decide(dead.copy(lastReviveAgoMs = 30_000L)) == Action.WAIT)
    check("health: toggled again after the gap", ServiceHealth.decide(dead.copy(lastReviveAgoMs = ServiceHealth.REVIVE_GAP_MS + 1)) == Action.REVIVE)
    check("health: a revive time from before a restart doesn't hold it back", ServiceHealth.decide(dead.copy(lastReviveAgoMs = -5L)) == Action.REVIVE)

    // Connected, but the checks stopped.
    val stale = base.copy(lastCheckAgoMs = 10 * 60_000L)
    check("health: stuck loop with the screen on is restarted", ServiceHealth.decide(stale) == Action.RESTART_LOOP)
    check("health: an old check with the screen off is normal (no checks while asleep)", ServiceHealth.decide(stale.copy(screenOnForMs = null)) == Action.OK)
    check("health: screen just came on: give the loop time", ServiceHealth.decide(stale.copy(screenOnForMs = 10_000L)) == Action.OK)
    check("health: loop that stays stuck after restarts is revived", ServiceHealth.decide(stale.copy(loopRestarts = ServiceHealth.MAX_LOOP_RESTARTS)) == Action.REVIVE)
    check("health: never checked in a long-running process counts as stuck", ServiceHealth.decide(base.copy(lastCheckAgoMs = null)) == Action.RESTART_LOOP)
    check("health: never checked in a new process is fine", ServiceHealth.decide(base.copy(lastCheckAgoMs = null, processAgeMs = 10_000L)) == Action.OK)

    check("health: dead-but-listed after grace", ServiceHealth.deadButListed(true, false, 60_000L, 3_600_000L))
    check("health: not dead while connected", !ServiceHealth.deadButListed(true, true, 60_000L, 3_600_000L))
    check("health: not dead during the grace", !ServiceHealth.deadButListed(true, false, 1_000L, 3_600_000L))
    check("health: switched off isn't 'dead but listed'", !ServiceHealth.deadButListed(false, false, 60_000L, 3_600_000L))

    check("crash policy: worker thread crashes are kept in", CrashPolicy.swallow(threadIsMain = false))
    check("crash policy: main thread crashes are passed on", !CrashPolicy.swallow(threadIsMain = true))

    // The clock across a night offline (no network time), automatic time on, Android 13+.
    val wall0 = 1_766_100_000_000L; val el0 = 3_600_000L
    val st = TrustedClock.State(wall0, el0)
    val night = 9L * 3_600_000L
    val r = TrustedClock.read(st, wall0 + night, el0 + night, autoTime = true, net = null, netCapable = true)
    check("clock: an offline night is believed (sleep counts on the monotonic clock)", r.now == wall0 + night && r.moved == 0L)
    val r2 = TrustedClock.read(st, wall0 + night + 30_000L, el0 + night, autoTime = true, net = null, netCapable = true)
    check("clock: a small overnight correction is believed", r2.now == wall0 + night + 30_000L && r2.moved == 0L)
    val r3 = TrustedClock.read(st, wall0 + night, el0 + night, autoTime = true, net = wall0 + night + 1_000L, netCapable = true)
    check("clock: network time agreeing keeps the phone's", r3.now == wall0 + night && r3.moved == 0L)
}
