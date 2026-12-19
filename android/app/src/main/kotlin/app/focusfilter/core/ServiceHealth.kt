package app.focusfilter.core

/**
 * Is the guard really running, and if not, what should be done? Plain facts in, one action out, so it can be tested.
 *
 * Android can leave the accessibility service switched on in Settings but not running: after the app's process
 * crashes (Settings then says "Not working"), after an update replaced the app overnight, or when the process was
 * killed and Android gave up restarting it. Nothing is blocked in that state and, left alone, it lasts until the phone
 * restarts. The fix is to switch the service off and on again in the setting, which makes Android bind it afresh.
 * That needs the one-time WRITE_SECURE_SETTINGS grant; without it the only thing left is to ask the person.
 *
 * A service that is connected but has stopped finishing its checks (its loop was lost) is restarted in place.
 */
object ServiceHealth {
    /** After this process starts, Android may still be binding the service: don't call it dead yet. */
    const val PROCESS_GRACE_MS = 20_000L
    /** After the phone starts, the same, but Android is slower. */
    const val BOOT_GRACE_MS = 90_000L
    /** With the screen on this long, a connected service that hasn't finished a check for this long is stuck. */
    const val STALE_MS = 40_000L
    /** The setting is switched off and on at most once in this long, so a service that keeps dying can't loop it. */
    const val REVIVE_GAP_MS = 120_000L
    /** After this many restarts of a loop that stays stuck, the service is switched off and on instead. */
    const val MAX_LOOP_RESTARTS = 2

    enum class Action {
        /** Running, or nothing needs it. */
        OK,
        /** Too early to say. */
        WAIT,
        /** Connected but its checks stopped: start its loop again. */
        RESTART_LOOP,
        /** Switch the service off and on in Android's setting. */
        REVIVE,
        /** Only the person can fix it (no grant, or the service is switched off): notify, and cover the screen if Protection is on. */
        ASK_USER
    }

    data class Facts(
        /** Something is set up that only the service enforces. */
        val needed: Boolean,
        /** The service is switched on in Android's accessibility settings. */
        val listed: Boolean,
        /** Android has connected the service in this process. */
        val connected: Boolean,
        /** Time since the service last finished a check (monotonic, includes sleep); null if it never has in this process. */
        val lastCheckAgoMs: Long?,
        /** Time since this process started. */
        val processAgeMs: Long,
        /** Time since the phone started. */
        val sinceBootMs: Long,
        /** How long the screen has been on; null when it is off. */
        val screenOnForMs: Long?,
        /** Time since the setting was last switched off and on by this app; null if never. */
        val lastReviveAgoMs: Long?,
        /** This app may write the accessibility setting (WRITE_SECURE_SETTINGS). */
        val canWriteSecure: Boolean,
        /** Loop restarts already tried while it stayed stuck. */
        val loopRestarts: Int = 0
    )

    fun decide(f: Facts): Action {
        if (!f.needed) return Action.OK
        if (!f.listed) return Action.ASK_USER
        if (f.connected) {
            val on = f.screenOnForMs ?: return Action.OK
            if (on < STALE_MS) return Action.OK
            val ago = f.lastCheckAgoMs ?: f.processAgeMs
            if (ago <= STALE_MS) return Action.OK
            if (f.loopRestarts < MAX_LOOP_RESTARTS) return Action.RESTART_LOOP
            return revive(f)
        }
        if (f.processAgeMs < PROCESS_GRACE_MS || f.sinceBootMs < BOOT_GRACE_MS) return Action.WAIT
        return revive(f)
    }

    private fun revive(f: Facts): Action {
        if (!f.canWriteSecure) return Action.ASK_USER
        if (f.lastReviveAgoMs != null && f.lastReviveAgoMs in 0 until REVIVE_GAP_MS) return Action.WAIT
        return Action.REVIVE
    }

    /** Listed but not connected, past the grace: blocking is down even though Settings says the service is on. */
    fun deadButListed(listed: Boolean, connected: Boolean, processAgeMs: Long, sinceBootMs: Long): Boolean =
        listed && !connected && processAgeMs >= PROCESS_GRACE_MS && sinceBootMs >= BOOT_GRACE_MS
}

/**
 * Background-thread crashes. Android marks an app whose process crashes twice within a minute as "bad": it then
 * stops restarting its services (the accessibility service included) and drops its broadcasts and alarms until the
 * phone restarts. A worker thread failing (a sync, a web request, an AI call) must never take the guard down with it,
 * so its exception is recorded and the thread is let go. The main thread's are passed on: the app can't carry on
 * without it.
 */
object CrashPolicy {
    fun swallow(threadIsMain: Boolean): Boolean = !threadIsMain
}
