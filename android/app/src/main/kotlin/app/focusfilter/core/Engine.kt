package app.focusfilter.core

/**
 * The delay engine, same rule as the browser extension:
 *   - a change that makes things STRICTER takes effect immediately;
 *   - a change that LOOSENS something is queued and only takes effect after
 *     the relevant group's delay. Pending changes can be cancelled any time.
 *
 * Pure functions over [Settings]; the caller supplies "now" and persists the result.
 */
sealed class Outcome {
    abstract val settings: Settings

    /** Took effect immediately. */
    data class Applied(override val settings: Settings, val message: String) : Outcome()

    /** Loosening: queued until [Pending.applyAt]. */
    data class Queued(override val settings: Settings, val pending: Pending) : Outcome()

    /** Already in that state (or already pending). */
    data class Unchanged(override val settings: Settings, val message: String) : Outcome()

    data class Rejected(override val settings: Settings, val message: String) : Outcome()
}

object Engine {
    const val MAX_DELAY_SECONDS = 30L * 24 * 3600
    const val MAX_PENDING = 40

    /** A started downtime lasts at most this long, so a longer wait for ending it early would never matter. */
    const val MAX_NOW_DELAY_SECONDS = SleepSchedule.MAX_ONE_OFF_MS / 1000
    const val UNLOCK_WINDOW_MS = 10L * 60 * 1000

    fun validAiKey(k: String) = k.length <= AppReview.MAX_KEY && k.all { it.code in 33..126 }

    /** Shape-only validation (no reference to current state). */
    fun validateShape(c: Change): String? = when (c.kind) {
        Change.TOGGLE -> when {
            c.key !in Features.allToggleKeys -> "Unknown setting."
            c.value != "true" && c.value != "false" -> "Bad value."
            else -> null
        }
        Change.DELAY -> {
            val secs = c.value.toLongOrNull()
            when {
                c.key !in Groups.all && c.key !in Features.blocks -> "Unknown group."
                secs == null || secs < 0 || secs > MAX_DELAY_SECONDS -> "Delay must be between 0 and ${MAX_DELAY_SECONDS} seconds."
                c.key == Groups.NOW && secs > MAX_NOW_DELAY_SECONDS -> "The delay for Start downtime now can be at most 24 hours: that is the longest a downtime can last, so more would never matter."
                else -> null
            }
        }
        Change.OPT -> { val sp = Options.spec(c.key); val v = c.value.toIntOrNull(); if (sp == null || v == null || v !in sp.min..sp.max) "That value isn't allowed for this option." else null }
        Change.TAG_ADD, Change.TAG_REMOVE -> if (Tags.parse(c.value) == null) "That isn't a valid category tag (an app package, then a short category)." else null
        Change.RULE_ADD, Change.RULE_REMOVE, Change.RULE_PAUSE -> when {
            c.value.isBlank() -> "A rule can't be empty."
            c.value.length > RuleText.MAX_LINE_CHARS -> "A rule can be at most ${RuleText.MAX_LINE_CHARS} characters."
            c.value.contains('\n') -> "One rule per line."
            else -> null
        }
        Change.SESSION_START, Change.SESSION_STOP, Change.SESSION_BREAK -> if (Regex("^[a-z][a-z0-9_-]*$").matches(c.value)) null else "That isn't a session name."
        Change.FRIEND_SET -> if (Totp.validSecret(c.value)) null else "That isn't a valid friend key."
        Change.FRIEND_CLEAR -> null
        Change.BSCHED_ADD, Change.BSCHED_REMOVE -> if (BlockSchedule.parse(c.value) == null) "That schedule isn't valid." else null
        Change.SCHED_ADD, Change.SCHED_REMOVE ->
            if (SleepSchedule.parseEntry(c.value) == null) "That schedule isn't valid." else null
        Change.ALLOW_ADD, Change.ALLOW_REMOVE, Change.ALLOW_NOW_ADD, Change.ALLOW_NOW_REMOVE ->
            if (!SettingsCodec.validPackage(c.value)) "That isn't a valid app package name." else null
        Change.FREEZE_WINDOW -> if (Freeze.parse(c.value) == null) "That isn't a valid lock window." else null
        Change.AI_ALLOW, Change.AI_CLEAR, Change.AI_DISALLOW, Change.AI_BLOCK, Change.USER_BLOCK, Change.USER_UNBLOCK -> if (!SettingsCodec.validPackage(c.value)) "That isn't a valid app package name." else null
        Change.AI_LOCAL -> if (c.value.isNotEmpty() && !AppReview.validLocal(c.value)) "Write it as: http://127.0.0.1:11434 model-name (the address must be on this phone)." else null
        Change.AI_PROVIDER -> if (AppReview.providers.none { it.first == c.value }) "That isn't one of the AI choices." else null
        Change.AI_MODEL -> if (AppReview.tier(c.value) < 0) "That isn't a model the review can use." else null
        Change.AI_KEY -> if (!validAiKey(c.value)) "That doesn't look like an API key." else null
        Change.AI_RULES -> if (c.value.isBlank() || c.value.length > AppReview.MAX_RULES) "Rules must be between 1 and ${AppReview.MAX_RULES} characters." else null
        Change.LIMIT -> {
            val m = c.value.toIntOrNull()
            when {
                !Limits.validKey(c.key) -> "That can't have a time limit."
                m == null || m < 0 || m > Limits.MAX_MINUTES -> "Minutes must be between 0 and ${Limits.MAX_MINUTES} (0 removes the limit)."
                else -> null
            }
        }
        Change.UNLOCK -> null
        Change.LOCK -> if ((c.value.toLongOrNull() ?: 0L) <= 0L) "That isn't a time." else null
        else -> "Unknown change."
    }

    /** Full validation against current state. */
    fun validate(s: Settings, c: Change): String? {
        validateShape(c)?.let { return it }
        if (c.kind == Change.SCHED_ADD && c.value !in s.schedules && s.schedules.size >= SleepSchedule.MAX_ENTRIES)
            return "At most ${SleepSchedule.MAX_ENTRIES} schedules."
        if (c.kind == Change.TAG_ADD && c.value !in s.tags && s.tags.size >= Tags.MAX_ENTRIES) return "At most ${Tags.MAX_ENTRIES} tag corrections."
        if (c.kind == Change.SESSION_START && RuleEffects.rulesOf(s.rules).none { it.action == "session" && it.name == c.value })
            return "No `session ${c.value} …` line is written yet. Add one in Rules first."
        if (c.kind == Change.SESSION_STOP && s.sessions[c.value]?.strict == true) return "That session is strict: it can't be ended early."
        if (c.kind == Change.RULE_ADD && c.value !in s.rules) {
            if (s.rules.size >= RuleText.MAX_LINES) return "At most ${RuleText.MAX_LINES} rule lines."
            if (c.value.trim().lowercase().let { it.startsWith("lock ") && Regex("\\spause(\\s|$)").containsMatchIn(it) } && RuleEffects.rulesOf(s.rules).any { it.action == "lock" && it.lockPause })
                return "There is already a `lock … pause` line. Only one window can pause waiting timers."
            (RuleText.parseLine(c.value, RuleText.buildDefs(s.rules + c.value)) as? RuleText.Parsed.Error)?.let { return it.message }
        }
        if (c.kind == Change.BSCHED_ADD && c.value !in s.blockSchedules && s.blockSchedules.size >= BlockSchedule.MAX_ENTRIES)
            return "At most ${BlockSchedule.MAX_ENTRIES} blocking schedules."
        if (c.kind == Change.LIMIT && c.key !in s.limits && c.value.toInt() > 0 && s.limits.size >= Limits.MAX_LIMITS)
            return "At most ${Limits.MAX_LIMITS} time limits."
        return null
    }

    fun groupOf(c: Change): String = when (c.kind) {
        Change.TOGGLE -> Features.group(c.key)
        Change.DELAY -> c.key
        // A one-off "Start downtime now" and the apps allowed during it have their own delay.
        Change.SCHED_ADD, Change.SCHED_REMOVE -> if (SleepSchedule.isOneOff(c.value)) Groups.NOW else Groups.SLEEP
        // Blocking schedules share the scheduled-downtime delay.
        Change.BSCHED_ADD, Change.BSCHED_REMOVE -> Groups.SLEEP
        Change.RULE_ADD, Change.RULE_REMOVE, Change.RULE_PAUSE, Change.SESSION_START, Change.SESSION_STOP, Change.SESSION_BREAK, Change.FRIEND_SET, Change.FRIEND_CLEAR -> Groups.RULES
        Change.TAG_ADD, Change.TAG_REMOVE -> Groups.AI
        Change.OPT -> Options.group(c.key)
        // Allowing apps during scheduled downtime shares the scheduled-downtime delay.
        Change.ALLOW_ADD, Change.ALLOW_REMOVE -> Groups.SLEEP
        Change.ALLOW_NOW_ADD, Change.ALLOW_NOW_REMOVE -> Groups.NOW
        Change.FREEZE_WINDOW -> Groups.FREEZE
        Change.AI_ALLOW, Change.AI_CLEAR, Change.AI_DISALLOW, Change.AI_BLOCK, Change.USER_BLOCK, Change.USER_UNBLOCK, Change.AI_KEY, Change.AI_RULES, Change.AI_MODEL, Change.AI_LOCAL, Change.AI_PROVIDER -> Groups.AI
        Change.LIMIT -> Groups.LIMITS
        else -> Groups.GUARD
    }

    /**
     * Only the screen options (dimming, brightness, black and white) sit outside the loosening lock: they change how the
     * screen looks, not what is blocked, and apply at once both ways. Everything else follows the lock and a strict
     * session, including ending downtime, allowing apps during it, and the app review.
     */
    fun lockExempt(c: Change): Boolean = c.kind == Change.TOGGLE && c.key in Features.instant

    /** True while nothing that loosens can be started: inside the lock window, or while a strict session runs. */
    fun looseningLocked(s: Settings, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Boolean =
        Freeze.active(s, now, zone) || strictUntil(s, now) > 0L

    /** Which delay a change waits for: a block toggle has its own (falling back to its section's), everything else its group's. */
    fun delayKeyOf(c: Change): String = if (c.kind == Change.TOGGLE && c.key in Features.blocks) c.key else groupOf(c)

    /** Two changes with the same key compete for the same setting. */
    private fun conflictKey(c: Change): String = when (c.kind) {
        Change.TOGGLE -> "t:" + c.key
        Change.DELAY -> "d:" + c.key
        Change.SCHED_ADD, Change.SCHED_REMOVE -> "s:" + c.value
        Change.BSCHED_ADD, Change.BSCHED_REMOVE -> "bs:" + c.value
        Change.OPT -> "o:" + c.key
        Change.TAG_ADD, Change.TAG_REMOVE -> "t:" + (Tags.parse(c.value)?.let { it.pkg + "|" + it.category } ?: c.value)
        Change.RULE_ADD, Change.RULE_REMOVE, Change.RULE_PAUSE -> "r:" + c.value
        Change.SESSION_START, Change.SESSION_STOP, Change.SESSION_BREAK -> "ss:" + c.value
        Change.FRIEND_SET, Change.FRIEND_CLEAR -> "friend"
        Change.ALLOW_ADD, Change.ALLOW_REMOVE -> "a:" + c.value
        Change.ALLOW_NOW_ADD, Change.ALLOW_NOW_REMOVE -> "n:" + c.value
        Change.FREEZE_WINDOW -> "w"
        Change.AI_ALLOW, Change.AI_CLEAR, Change.AI_DISALLOW, Change.AI_BLOCK, Change.USER_BLOCK, Change.USER_UNBLOCK -> "ai:" + c.value
        Change.AI_KEY -> "aik"
        Change.AI_MODEL -> "aim"
        Change.AI_LOCAL -> "ail"
        Change.AI_PROVIDER -> "aip"
        Change.AI_RULES -> "air"
        Change.LIMIT -> "lim:" + c.key
        Change.LOCK -> "lock"
        else -> "u"
    }

    fun isNoop(s: Settings, c: Change): Boolean = when (c.kind) {
        Change.TOGGLE -> s.isOn(c.key) == (c.value == "true")
        Change.DELAY -> s.delaySeconds(c.key) == c.value.toLong()
        Change.SCHED_ADD -> c.value in s.schedules
        Change.BSCHED_ADD -> c.value in s.blockSchedules
        Change.OPT -> c.value.toIntOrNull() == Options.value(s, c.key)
        Change.TAG_ADD -> c.value in s.tags
        Change.TAG_REMOVE -> c.value !in s.tags
        Change.RULE_ADD -> c.value in s.rules
        Change.RULE_REMOVE -> c.value !in s.rules
        Change.RULE_PAUSE -> c.value !in s.rules
        Change.SESSION_START -> s.sessions.containsKey(c.value)
        Change.SESSION_STOP -> s.sessions[c.value] == null
        Change.SESSION_BREAK -> false
        Change.FRIEND_SET -> c.value == s.friendKey
        Change.FRIEND_CLEAR -> s.friendKey.isEmpty()
        Change.BSCHED_REMOVE -> c.value !in s.blockSchedules
        Change.SCHED_REMOVE -> c.value !in s.schedules
        Change.ALLOW_ADD -> c.value in s.allowedPackages
        Change.ALLOW_REMOVE -> c.value !in s.allowedPackages
        Change.FREEZE_WINDOW -> c.value == s.freezeWindow
        Change.AI_CLEAR -> c.value in s.aiOk && c.value !in s.aiBlocked
        Change.AI_ALLOW -> c.value in s.aiManual && c.value !in s.aiBlocked && c.value !in s.userBlocked
        Change.AI_DISALLOW -> c.value !in s.aiManual
        Change.AI_BLOCK -> c.value in s.aiBlocked && c.value !in s.aiOk && c.value !in s.aiManual
        Change.USER_BLOCK -> c.value in s.userBlocked
        Change.USER_UNBLOCK -> c.value !in s.userBlocked
        Change.AI_KEY -> c.value == s.aiKey
        Change.AI_MODEL -> c.value == s.aiModel
        Change.AI_LOCAL -> c.value == s.aiLocal
        Change.AI_PROVIDER -> c.value == s.aiProvider
        Change.AI_RULES -> c.value == s.aiRules
        Change.LIMIT -> (s.limits[c.key] ?: 0) == c.value.toInt()
        Change.ALLOW_NOW_ADD -> c.value in s.allowedNow
        Change.ALLOW_NOW_REMOVE -> c.value !in s.allowedNow
        Change.LOCK -> (s.sessions[Change.LOCK_SESSION]?.endAt ?: 0L) >= (c.value.toLongOrNull() ?: 0L)
        else -> false
    }

    /**
     * A second `session` line with a name already in use would add its allowed apps to the first one, running or not,
     * so it waits like any other loosening.
     */
    private fun addsSecondSession(s: Settings, line: String): Boolean {
        fun sessionName(t: String) = t.trim().split(Regex("\\s+")).takeIf { it.size > 1 && it[0].equals("session", true) }?.get(1)?.lowercase()
        val n = sessionName(line) ?: return false
        // A line naming a session that is running now (the lock everywhere included) could give it breaks: that waits too.
        return n == Change.LOCK_SESSION || s.sessions.keys.any { it.lowercase() == n } || s.rules.any { it != line && sessionName(it) == n }
    }

    fun isLoosening(s: Settings, c: Change): Boolean = when (c.kind) {
        // Screen options (dimming, black and white) change how the screen looks, not what is blocked, so they are instant both ways.
        Change.TOGGLE -> c.value == "false" && c.key !in Features.instant
        Change.DELAY -> c.value.toLong() < s.delaySeconds(c.key)
        Change.SCHED_REMOVE, Change.BSCHED_REMOVE -> true
        // Adding allow / unblock / uncheck / unhide, or a define that extends a name already in use, loosens.
        // Removing a restricting line or any define loosens. Comments and loosening lines going away tighten (or change nothing).
        // Under app suspension, `keepalive` lets an app off being suspended, so then it waits.
        Change.RULE_ADD -> (c.value.trim().startsWith("keepalive ", true) && s.isOn(Features.OWNER_SUSPEND)) || addsSecondSession(s, c.value) || RuleText.loosens(c.value, s.rules).let { l -> l ?: (c.value.split(Regex("\\s+")).getOrNull(1)?.lowercase() in RuleText.definedNames(s.rules)) }
        Change.SESSION_START -> false
        Change.SESSION_STOP -> true
        Change.SESSION_BREAK, Change.FRIEND_CLEAR -> true
        Change.FRIEND_SET -> s.friendKey.isNotEmpty()
        Change.RULE_REMOVE, Change.RULE_PAUSE -> !coveredByStricterDelay(s, c.value) && RuleText.loosens(c.value, s.rules).let { l -> l == null || l == false && RuleText.parseLine(c.value, RuleText.buildDefs(s.rules)) is RuleText.Parsed.RuleLine }
        // A tag can put an app into or out of a category a rule allows or blocks, so every correction waits.
        Change.OPT -> Options.loosens(s, c.key, c.value.toIntOrNull() ?: 0)
        Change.TAG_ADD, Change.TAG_REMOVE -> true
        Change.ALLOW_ADD, Change.ALLOW_NOW_ADD -> true
        // A new window is a loosening unless it covers everything the old one did.
        Change.FREEZE_WINDOW -> !Freeze.covers(c.value, s.freezeWindow)
        // Editing the review rules applies at once: what it lets through is held back per app (see AppReview.applyGuarded).
        Change.AI_ALLOW, Change.AI_CLEAR, Change.USER_UNBLOCK -> true
        // A shorter wait is the loosening; a longer one is stricter.
        Change.AI_KEY -> c.value.isEmpty()
        // Moving to a weaker model could let more through, so only that direction waits.
        Change.AI_MODEL -> AppReview.tier(c.value) < AppReview.tier(s.aiModel)
        // A different local server could answer "allow" to everything, so only going back to the cloud model is instant.
        // While a local model is asked, pointing it elsewhere could approve anything, so it waits.
        Change.AI_LOCAL -> s.aiProvider != AppReview.ANTHROPIC && c.value.isNotEmpty() && c.value != AppReview.DEFAULT_LOCAL
        // Only moving checks away from Claude waits, and only when there is a key, so Claude was there to lose.
        Change.AI_PROVIDER -> s.aiKey.isNotEmpty() && AppReview.providerRank(c.value) < AppReview.providerRank(s.aiProvider)
        // Adding a limit or lowering one is stricter; raising or removing one is a loosening.
        Change.LIMIT -> s.limits[c.key]?.let { cur -> c.value.toInt().let { n -> n == 0 || n > cur } } ?: false
        Change.UNLOCK -> true
        else -> false // sched+, allow-
    }

    /** State transform for a change that is allowed to happen now. [at] is when it took effect. */
    fun apply(s: Settings, c: Change, at: Long): Settings = when (c.kind) {
        Change.TOGGLE -> {
            val n = s.copy(toggles = s.toggles + (c.key to (c.value == "true")))
            // The first time app review is switched on, remember when: apps installed after that are blocked until reviewed.
            if (c.key == Features.AI && c.value == "true" && n.aiSince == 0L) n.copy(aiSince = at) else n
        }
        Change.DELAY -> s.copy(delays = s.delays + (c.key to c.value.toLong()))
        Change.OPT -> s.copy(opts = s.opts + (c.key to (c.value.toIntOrNull() ?: Options.def(c.key))))
        Change.TAG_ADD -> if (c.value in s.tags) s else s.copy(tags = (s.tags + c.value).take(Tags.MAX_ENTRIES))
        Change.TAG_REMOVE -> s.copy(tags = s.tags.filter { it != c.value })
        Change.RULE_ADD -> if (c.value in s.rules) s else s.copy(rules = (s.rules + c.value).take(RuleText.MAX_LINES))
        Change.RULE_REMOVE -> s.copy(rules = s.rules.toMutableList().also { it.remove(c.value) })
        Change.SESSION_START -> {
            val r = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "session" && it.name == c.value }
            if (r == null) s else s.copy(sessions = s.sessions + (c.value to Session(at + r.minutes * 60_000L, r.strict)))
        }
        Change.SESSION_STOP -> s.copy(sessions = s.sessions - c.value)
        Change.SESSION_BREAK -> s
        Change.FRIEND_SET -> s.copy(friendKey = c.value, friendFails = 0, friendLockUntil = 0L)
        Change.FRIEND_CLEAR -> s.copy(friendKey = "", friendFails = 0, friendLockUntil = 0L)
        Change.RULE_PAUSE -> {
            val paused = "# " + c.value
            val i = s.rules.indexOf(c.value)
            if (i < 0) s
            else s.copy(rules = s.rules.toMutableList().also { if (paused in it) it.removeAt(i) else it[i] = paused })
        }
        Change.BSCHED_ADD -> if (c.value in s.blockSchedules) s else s.copy(blockSchedules = (s.blockSchedules + c.value).take(BlockSchedule.MAX_ENTRIES))
        Change.BSCHED_REMOVE -> s.copy(blockSchedules = s.blockSchedules - c.value)
        Change.SCHED_ADD -> if (c.value in s.schedules) s else s.copy(schedules = (s.schedules + c.value).take(SleepSchedule.MAX_ENTRIES))
        Change.SCHED_REMOVE -> s.copy(schedules = s.schedules - c.value)
        Change.ALLOW_ADD -> if (c.value in s.allowedPackages) s else s.copy(allowedPackages = s.allowedPackages + c.value)
        Change.ALLOW_REMOVE -> s.copy(allowedPackages = s.allowedPackages - c.value)
        Change.ALLOW_NOW_ADD -> if (c.value in s.allowedNow) s else s.copy(allowedNow = s.allowedNow + c.value)
        Change.ALLOW_NOW_REMOVE -> s.copy(allowedNow = s.allowedNow - c.value)
        Change.UNLOCK -> s.copy(unlockUntil = at + UNLOCK_WINDOW_MS)
        Change.FREEZE_WINDOW -> s.copy(freezeWindow = c.value)
        Change.AI_DISALLOW -> s.copy(aiManual = s.aiManual - c.value)
        Change.USER_BLOCK -> s.copy(userBlocked = if (c.value in s.userBlocked) s.userBlocked else s.userBlocked + c.value, aiOk = s.aiOk - c.value, aiManual = s.aiManual - c.value)
        Change.USER_UNBLOCK -> s.copy(userBlocked = s.userBlocked - c.value)
        Change.AI_ALLOW -> s.copy(userBlocked = s.userBlocked - c.value, aiBlocked = s.aiBlocked - c.value, aiOk = s.aiOk - c.value, aiManual = if (c.value in s.aiManual) s.aiManual else s.aiManual + c.value)
        Change.AI_BLOCK -> s.copy(aiBlocked = if (c.value in s.aiBlocked) s.aiBlocked else s.aiBlocked + c.value, aiOk = s.aiOk - c.value, aiManual = s.aiManual - c.value)
        Change.AI_KEY -> s.copy(aiKey = c.value)
        Change.AI_MODEL -> s.copy(aiModel = c.value)
        Change.AI_LOCAL -> s.copy(aiLocal = c.value)
        Change.AI_PROVIDER -> s.copy(aiProvider = c.value)
        Change.AI_RULES -> s.copy(aiRules = c.value, aiRulesAt = at)
        Change.AI_CLEAR -> s.copy(aiBlocked = s.aiBlocked - c.value, aiOk = if (c.value in s.aiOk || c.value in s.aiManual || c.value in s.userBlocked) s.aiOk else s.aiOk + c.value)
        Change.LIMIT -> s.copy(limits = if (c.value.toInt() == 0) s.limits - c.key else s.limits + (c.key to c.value.toInt()))
        Change.LOCK -> {
            val until = minOf(c.value.toLong(), at + MAX_DELAY_SECONDS * 1000L)
            val cur = s.sessions[Change.LOCK_SESSION]?.endAt ?: 0L
            if (until <= at || until <= cur) s else s.copy(sessions = s.sessions + (Change.LOCK_SESSION to Session(until, strict = true)))
        }
        else -> s
    }

    private fun dropConflicting(s: Settings, c: Change): Settings {
        val k = conflictKey(c)
        return s.copy(pending = s.pending.filter { conflictKey(it.change) != k })
    }

    fun request(s0: Settings, c: Change, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), code: String? = null): Outcome {
        val s = sweep(s0, now, zone)
        validate(s, c)?.let { return Outcome.Rejected(s, it) }

        if (s.pending.any { it.change == c }) return Outcome.Unchanged(s, "That change is already waiting.")

        if (c.kind != Change.UNLOCK && isNoop(s, c)) {
            // Re-asserting the current state also cancels any pending change that would undo it.
            val cleaned = dropConflicting(s, c)
            return Outcome.Unchanged(cleaned, "Already set.")
        }

        if (!isLoosening(s, c)) {
            val next = apply(dropConflicting(s, c), c, now)
            return Outcome.Applied(next, "Applied instantly.")
        }

        // With a friend code set, anything that loosens needs a fresh code from the friend's authenticator, on top of any wait.
        var s1 = s
        if (s.friendKey.isNotEmpty()) {
            if (s.friendLockUntil > now) return Outcome.Rejected(s, "Too many wrong codes. Try again in ${formatSeconds((s.friendLockUntil - now + 999) / 1000)}.")
            if (code == null) return Outcome.Rejected(s, NEEDS_CODE)
            val step = Totp.acceptStep(s.friendKey, code, now, s.friendLastStep)
            if (step == null) {
                val fails = s.friendFails + 1
                val locked = if (fails >= 5) s.copy(friendFails = 0, friendLockUntil = now + 30 * 60_000L) else s.copy(friendFails = fails)
                return Outcome.Rejected(locked, if (fails >= 5) "Wrong code. No more tries for 30 minutes." else "That code isn't right.")
            }
            s1 = s.copy(friendFails = 0, friendLastStep = step)
        }
        if (s1 !== s) return requestChecked(s1, c, now, zone)
        return requestChecked(s, c, now, zone)
    }

    const val NEEDS_CODE = "Needs the friend's code."

    /**
     * A loosening that waits for the partner instead of taking a code now (SUITE-SPEC §10): it waits its delay as usual and,
     * on top, applies only once the partner approves it ([approve], from a code typed here or on another device). Every
     * other check (strict session, the loosening lock) is the same as [request]. Without a partner set, it is [request].
     */
    fun requestForPartner(s0: Settings, c: Change, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Outcome {
        val s = sweep(s0, now, zone)
        if (s.friendKey.isEmpty()) return request(s, c, now, zone)
        validate(s, c)?.let { return Outcome.Rejected(s, it) }
        if (s.pending.any { it.change == c }) return Outcome.Unchanged(s, "That change is already waiting.")
        if (c.kind != Change.UNLOCK && isNoop(s, c)) return Outcome.Unchanged(dropConflicting(s, c), "Already set.")
        if (!isLoosening(s, c)) return Outcome.Applied(apply(dropConflicting(s, c), c, now), "Applied instantly.")
        return requestChecked(s, c, now, zone, partner = true)
    }

    /** The partner approved waiting change [id] with a code of time step [step]: it now only waits its delay. */
    fun approve(s: Settings, id: String, step: Long): Settings? {
        val p = s.pending.firstOrNull { it.id == id && it.partner } ?: return null
        if (step <= s.friendLastStep) return null
        return s.copy(pending = s.pending.map { if (it.id == p.id) it.copy(partner = false) else it }, friendLastStep = step, friendFails = 0)
    }

    /** The partner's code typed on this phone for waiting change [id]; wrong codes count towards the 30-minute lockout. */
    fun approveWithCode(s: Settings, id: String, code: String, now: Long): Outcome {
        if (s.pending.none { it.id == id && it.partner }) return Outcome.Unchanged(s, "That change isn't waiting for the partner.")
        if (s.friendLockUntil > now) return Outcome.Rejected(s, "Too many wrong codes. Try again in ${formatSeconds((s.friendLockUntil - now + 999) / 1000)}.")
        val step = Totp.acceptStep(s.friendKey, code, now, s.friendLastStep)
        if (step == null) {
            val fails = s.friendFails + 1
            val locked = if (fails >= 5) s.copy(friendFails = 0, friendLockUntil = now + 30 * 60_000L) else s.copy(friendFails = fails)
            return Outcome.Rejected(locked, if (fails >= 5) "Wrong code. No more tries for 30 minutes." else "That code isn't right.")
        }
        val next = approve(s, id, step) ?: return Outcome.Rejected(s, "That code was already used.")
        return Outcome.Applied(next, "Approved. It applies when its wait is over.")
    }

    private fun requestChecked(s: Settings, c: Change, now: Long, zone: java.time.ZoneId, partner: Boolean = false): Outcome {
        if (c.kind == Change.SESSION_BREAK) {
            val cur = s.sessions[c.value] ?: return Outcome.Rejected(s, "That session isn't running.")
            val r = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "session" && it.name == c.value }
            if (r == null || r.breakMin <= 0) return Outcome.Rejected(s, "That session has no break. Write it as: session ${c.value} 50m strict break 5m")
            if (cur.breakUntil > now) return Outcome.Rejected(s, "The break is already on.")
            val day = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
            if (s.breakDays[c.value] == day) return Outcome.Rejected(s, "The break for this session is used up for today.")
            val until = minOf(now + r.breakMin * 60_000L, cur.endAt)
            val next = s.copy(sessions = s.sessions + (c.value to cur.copy(breakUntil = until)), breakDays = s.breakDays + (c.value to day))
            return Outcome.Applied(next, "Break on until ${SleepSchedule.formatClock(until, now, zone)}. The strict lock stays.")
        }

        // A strict focus session is a lock for as long as it runs: nothing that loosens can be started, and nothing that was
        // already waiting lands before it ends (see dueAt).
        if (!lockExempt(c)) {
            val until = strictUntil(s, now)
            if (until > 0L) return Outcome.Rejected(s, "A strict focus session is running until ${SleepSchedule.formatClock(until, now, zone)}. Loosening is locked until it ends. Tightening still works.")
        }

        // The loosening lock: inside its window no loosening can even be started. Changes to the lock itself
        // are exempt (they have their own delay), so it can always be switched off, just not instantly.
        if (groupOf(c) != Groups.FREEZE && !lockExempt(c) && Freeze.active(s, now, zone)) {
            return Outcome.Rejected(s, "Loosening is locked until ${Freeze.endLabel(s)}. Tightening still works.")
        }

        var delayMs = if (c.kind == Change.RULE_ADD || c.kind == Change.RULE_REMOVE || c.kind == Change.RULE_PAUSE)
            RuleText.changeDelaySeconds(s, c, true).coerceAtMost(MAX_DELAY_SECONDS) * 1000L
        else delaySecondsFor(s, c) * 1000L
        if (delayMs == 0L && !partner) {
            val next = apply(dropConflicting(s, c), c, now)
            return Outcome.Applied(next, "Applied (no delay is set for ${Groups.label(groupOf(c))}).")
        }

        val base = dropConflicting(s, c)
        if (base.pending.size >= MAX_PENDING) return Outcome.Rejected(s, "Too many pending changes; cancel some first.")
        val p = Pending("p${base.nextId}", c, now, now + delayMs, partner)
        return Outcome.Queued(base.copy(pending = base.pending + p, nextId = base.nextId + 1), p)
    }

    fun cancel(s: Settings, id: String): Settings = s.copy(pending = s.pending.filter { it.id != id })

    /** Applies everything that has come due, and drops expired one-off downtimes (inert, so never a loosening). */
    fun sweep(s0: Settings, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Settings {
        var s = s0
        // A rule with a trial that has ended switches itself off: that was chosen when it was added, so it doesn't wait.
        val ended = RuleText.expired(s.rules, now, zone)
        if (ended.isNotEmpty()) s = s.copy(rules = s.rules.filter { it !in ended })
        if (s.sessions.any { it.value.endAt <= now }) s = s.copy(sessions = s.sessions.filter { it.value.endAt > now })
        s = autoStart(s, now, zone)
        val pruned = SleepSchedule.dropExpiredOneOffs(s.schedules, now)
        if (pruned.size != s.schedules.size) s = s.copy(schedules = pruned)
        // One at a time, earliest first: applying a change (say, turning the pause off) can move the others' due times.
        var guard = 0
        while (guard++ < 200) {
            val next = s.pending.filter { !it.partner }.map { it to dueAt(s, it, zone) }.minByOrNull { it.second } ?: break
            if (next.second > now) break
            s = apply(s, next.first.change, next.second)
            s = s.copy(pending = s.pending.filter { it.id != next.first.id })
        }
        return s
    }

    /**
     * When a waiting change will really apply. Normally its [Pending.applyAt]; with the pause option on, time inside
     * the lock window does not count towards the wait, so it lands later by however much of the wait fell in the window.
     */
    fun dueAt(s: Settings, p: Pending, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long {
        var due = p.applyAt
        val w = if (Freeze.pausing(s) && !lockExempt(p.change)) Freeze.pauseWindow(s) else null
        if (w != null) due = Freeze.advance(w, p.requestedAt, (p.applyAt - p.requestedAt).coerceAtLeast(0L), zone)
        if (!lockExempt(p.change)) due = maxOf(due, strictEnd(s))
        return due
    }

    private fun stripDelay(l: String) = l.trim().replace(Regex("\\s+delay\\s+\\S+$", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").lowercase()

    /**
     * Whether [line] can go at once because another active line is the same rule with a delay at least as long (or [extra]
     * lines about to be added are): changing `hide reels delay 2h` to `delay 24h` is tightening, so the old line needn't wait.
     * Nothing is enforced any less, and removing the rule altogether still waits for the longer delay.
     */
    /** How long [c] would wait if it loosens (what the person is told before and after asking). */
    fun delaySecondsFor(s: Settings, c: Change): Long =
        if (c.kind == Change.RULE_ADD || c.kind == Change.RULE_REMOVE || c.kind == Change.RULE_PAUSE) RuleText.changeDelaySeconds(s, c, true).coerceAtMost(MAX_DELAY_SECONDS)
        else s.delaySeconds(delayKeyOf(c))

    fun coveredByStricterDelay(s: Settings, line: String, extra: List<String> = emptyList()): Boolean {
        val l = line.trim()
        if (l.startsWith("#")) return false
        val defs = RuleText.buildDefs(s.rules + extra)
        val a = RuleText.parseLine(l, defs) as? RuleText.Parsed.RuleLine ?: return false
        if (a.rule.action in RuleText.LOOSENERS || a.rule.action == "define") return false
        val key = stripDelay(l)
        val dA = RuleText.changeDelaySeconds(s, Change.removeRule(l), true)
        return (s.rules + extra).any { o ->
            val ot = o.trim()
            ot != l && !ot.startsWith("#") && stripDelay(ot) == key &&
                RuleText.parseLine(ot, defs) is RuleText.Parsed.RuleLine &&
                RuleText.changeDelaySeconds(s, Change.removeRule(ot), true) >= dA
        }
    }

    /** Epoch ms of a recurring session's start on [day] (epoch day), or null when it doesn't run that day. */
    private fun startOn(r: RuleText.Rule, day: Long, zone: java.time.ZoneId): Long? {
        if (r.startMin < 0) return null
        val d = java.time.LocalDate.ofEpochDay(day)
        if ((r.startDays shr (d.dayOfWeek.value - 1)) and 1 == 0) return null
        return d.atStartOfDay(zone).plusMinutes(r.startMin.toLong()).toInstant().toEpochMilli()
    }

    /** The [Settings.autoDays] key that marks a session the calendar started (cleared once its event is over). */
    fun calendarKey(name: String) = "cal-$name"

    /**
     * Calendar sessions (SUITE-SPEC §10): `session NAME … when calendar "Study"` starts while a matching event is on (starting
     * is tightening, so at once) and ends when it isn't. Whether an event is on is read the way every condition is: the
     * place now OR the place that has held for the commands delay, so deleting or shortening the event ends the session
     * only after that delay, like any loosening. A longer event makes the session longer at once. Stopped by hand while
     * the event runs, it doesn't start again until the event is over.
     */
    fun calendarSessions(s0: Settings, now: Long): Settings {
        var s = s0
        for (r in RuleEffects.rulesOf(s.rules)) {
            if (r.action != "session" || !r.calendar || r.name.isEmpty()) continue
            val key = calendarKey(r.name)
            val on = Env.inEvent(r.calendarWord) || Env.asConfirmed { Env.inEvent(r.calendarWord) }
            val run = s.sessions[r.name]
            val cap = now + r.minutes * 60_000L
            val end = Env.eventEnd(r.calendarWord)?.let { minOf(it, cap) }
            if (on) {
                if (run == null && key !in s.autoDays) s = s.copy(sessions = s.sessions + (r.name to Session(end?.takeIf { it > now } ?: cap, r.strict)), autoDays = s.autoDays + (key to now))
                else if (run != null && key in s.autoDays && end != null && end > run.endAt) s = s.copy(sessions = s.sessions + (r.name to run.copy(endAt = end)))
            } else if (key in s.autoDays) {
                // The event is over (for the whole delay, when it was deleted or cut short): the session it started ends.
                s = s.copy(autoDays = s.autoDays - key, sessions = if (run != null) s.sessions - r.name else s.sessions)
            }
        }
        return s
    }

    /**
     * `break 5m every 25m`: after every 25 minutes of a running session, its blocks pause for 5 minutes, by themselves
     * (SUITE-SPEC §10). The strict lock on loosening stays on through the break.
     */
    fun autoBreaks(s0: Settings, now: Long): Settings {
        var s = s0
        for (r in RuleEffects.rulesOf(s.rules)) {
            if (r.action != "session" || r.breakEvery <= 0 || r.breakMin <= 0 || r.name == Change.LOCK_SESSION) continue
            val run = s.sessions[r.name] ?: continue
            if (run.endAt <= now || run.breakUntil > now) continue
            val started = if (r.calendar) s.autoDays[calendarKey(r.name)] ?: now else run.endAt - r.minutes * 60_000L
            val anchor = if (run.breakUntil > 0L) run.breakUntil else started
            if (now - anchor >= r.breakEvery * 60_000L) s = s.copy(sessions = s.sessions + (r.name to run.copy(breakUntil = minOf(now + r.breakMin * 60_000L, run.endAt))))
        }
        return s
    }

    /** Starts the recurring sessions whose time has come (once per scheduled start). Starting is tightening, so never waits. */
    fun autoStart(s0: Settings, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Settings {
        if (s0.rules.isEmpty()) return s0
        var s = calendarSessions(autoBreaks(s0, now), now)
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        for (r in RuleEffects.rulesOf(s.rules)) {
            if (r.action != "session" || r.startMin < 0) continue
            val name = r.name ?: continue
            for (day in longArrayOf(today - 1, today)) {
                val st = startOn(r, day, zone) ?: continue
                val end = st + r.minutes * 60_000L
                if (now < st || now >= end) continue
                if ((s.autoDays[name] ?: Long.MIN_VALUE) >= day) continue
                if (s.sessions.containsKey(name)) { s = s.copy(autoDays = s.autoDays + (name to day)); continue }
                s = s.copy(sessions = s.sessions + (name to Session(end, r.strict)), autoDays = s.autoDays + (name to day))
            }
        }
        return s
    }

    /** The next moment a recurring session will start by itself after [now], or null. */
    fun nextAutoStart(s: Settings, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? {
        if (s.rules.isEmpty()) return null
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        var best: Long? = null
        for (r in RuleEffects.rulesOf(s.rules)) {
            if (r.action != "session" || r.startMin < 0) continue
            for (day in today..today + 7) { val st = startOn(r, day, zone) ?: continue; if (st > now) { if (best == null || st < best) best = st; break } }
        }
        return best
    }

    /** When the last strict focus session still in [Settings.sessions] ends (0 when none is). */
    private fun strictEnd(s: Settings): Long = s.sessions.values.filter { it.strict }.maxOfOrNull { it.endAt } ?: 0L

    private fun strictUntil(s: Settings, now: Long): Long = strictEnd(s).let { if (it > now) it else 0L }

    fun nextDueAt(s: Settings, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? = s.pending.minOfOrNull { dueAt(s, it, zone) }

    fun describe(c: Change, nowMs: Long): String = when (c.kind) {
        Change.TOGGLE -> Features.label(c.key) + ": turn " + (if (c.value == "true") "on" else "off")
        Change.DELAY -> Groups.label(c.key) + " delay → " + formatSeconds(c.value.toLong())
        Change.OPT -> (Options.spec(c.key)?.let { sp -> sp.label + " → " + Options.show(sp, c.value.toIntOrNull() ?: 0) } ?: c.key)
        Change.TAG_ADD -> "Tag app: " + (Tags.parse(c.value)?.let { it.pkg + " as \"" + it.category + "\"" } ?: c.value)
        Change.TAG_REMOVE -> "Remove tag correction: " + c.value
        Change.RULE_ADD -> "Add rule: " + c.value
        Change.RULE_REMOVE -> "Remove rule: " + c.value
        Change.RULE_PAUSE -> "Pause rule: " + c.value
        Change.SESSION_START -> "Start focus session: " + c.value
        Change.SESSION_STOP -> "End focus session early: " + c.value
        Change.SESSION_BREAK -> "Take the break in session: " + c.value
        Change.FRIEND_SET -> "Set the friend code"
        Change.FRIEND_CLEAR -> "Remove the friend code"
        Change.BSCHED_ADD -> "Add blocking schedule: " + BlockSchedule.describe(c.value) { t -> Groups.label(t) }
        Change.BSCHED_REMOVE -> "Remove blocking schedule: " + BlockSchedule.describe(c.value) { t -> Groups.label(t) }
        Change.SCHED_ADD -> "Add downtime: " + SleepSchedule.describe(c.value, nowMs)
        Change.SCHED_REMOVE -> "Remove downtime: " + SleepSchedule.describe(c.value, nowMs)
        Change.ALLOW_ADD -> "Allow during scheduled downtime: " + c.value
        Change.ALLOW_REMOVE -> "Stop allowing during scheduled downtime: " + c.value
        Change.ALLOW_NOW_ADD -> "Allow during Start downtime now: " + c.value
        Change.ALLOW_NOW_REMOVE -> "Stop allowing during Start downtime now: " + c.value
        Change.FREEZE_WINDOW -> "Loosening lock window → " + Freeze.describe(c.value)
        Change.AI_CLEAR -> "Let the review approve: " + c.value
        Change.AI_ALLOW -> "Approve this app yourself: " + c.value
        Change.AI_DISALLOW -> "Take back your approval of: " + c.value
        Change.AI_BLOCK -> "Block this app: " + c.value
        Change.USER_BLOCK -> "Block this app yourself: " + c.value
        Change.USER_UNBLOCK -> "Unblock this app: " + c.value
        Change.AI_KEY -> if (c.value.isEmpty()) "Remove the AI key" else "Change the AI key"
        Change.AI_LOCAL -> if (c.value.isEmpty()) "Local model: back to the usual address" else "Local model → " + c.value
        Change.AI_PROVIDER -> "Which AI → " + AppReview.providerLabel(c.value)
        Change.AI_MODEL -> "Review model → " + AppReview.modelLabel(c.value)
        Change.AI_RULES -> "Change the app review rules"
        Change.LIMIT -> {
            val name = Limits.sectionLabel(c.key) ?: Limits.packageOf(c.key) ?: c.key
            if (c.value.toInt() == 0) "Remove the daily limit for $name" else "Daily limit for $name → ${c.value} min"
        }
        Change.UNLOCK -> "Open a ${UNLOCK_WINDOW_MS / 60000}-minute window to reach protected Settings pages"
        Change.LOCK -> "Lock until " + SleepSchedule.formatClock(c.value.toLong(), nowMs)
        else -> c.kind
    }

    /** A delay: "none", or the suite's duration words (Durations). */
    fun formatSeconds(secs: Long): String = if (secs == 0L) "none" else Durations.seconds(secs)
}
