package app.focusfilter.core

object Groups {
    const val INSTAGRAM = "instagram"
    const val SNAPCHAT = "snapchat"
    const val SLEEP = "sleep"
    const val ALLOW = "allow"
    const val FREEZE = "freeze"
    const val AI = "ai"
    const val GUARD = "guard"
    const val LIMITS = "limits"
    const val NOW = "now"
    const val RULES = "rules"
    val all = listOf(INSTAGRAM, SNAPCHAT, SLEEP, NOW, ALLOW, FREEZE, AI, RULES, GUARD)

    fun label(group: String) = when (group) {
        INSTAGRAM -> "Instagram"
        SNAPCHAT -> "Snapchat"
        SLEEP -> "Scheduled downtime"
        NOW -> "Downtime now"
        ALLOW -> "Allowed apps"
        FREEZE -> "Loosening lock"
        AI -> "App review"
        LIMITS -> "Time limits"
        RULES -> "Written rules"
        GUARD -> "Protection"
        else -> if (group in Features.blocks) Features.label(group).removePrefix("Block ") else group
    }
}

object Packages {
    const val INSTAGRAM = "com.instagram.android"
    const val SNAPCHAT = "com.snapchat.android"
    /** A separate app with a different screen layout, so its sections cannot be told apart: it is blocked whole. */
    const val INSTAGRAM_LITE = "com.instagram.lite"
}

/** Every blockable thing is a "feature" with a stable key; "on" always means "blocked". */
object Features {
    const val IG_REELS = "ig.reels"
    const val IG_EXPLORE = "ig.explore"
    const val IG_STORIES = "ig.stories"
    const val IG_HOME = "ig.home"
    const val IG_APP = "ig.app"
    const val SC_STORIES = "sc.stories"
    const val SC_SPOTLIGHT = "sc.spotlight"
    const val SC_APP = "sc.app"

    /** Covers only the public (Discover) part of the Snapchat Stories page; friends' stories stay usable. */
    const val SC_PUBLIC = "sc.public"

    /** The protection switch lives in the same toggle map so it rides the same delay engine. */
    const val GUARD = "guard.enabled"

    /** Device-owner lockdown (safe mode, factory reset, ADB, clock, force stop, new users). Only has an effect once the app is the device owner. */
    const val OWNER_LOCK = "owner.lock"

    /** Device owner only: apps that are blocked are suspended by Android, so they can't start at all. */
    const val OWNER_SUSPEND = "owner.suspend"

    /** The loosening lock switch; it rides the same delay engine, with its own delay group. */
    const val FREEZE = "freeze.enabled"

    /** Inside the lock window, waiting changes stop counting down (they are paused, not cancelled). */
    const val FREEZE_PAUSE = "freeze.pause"

    /** AI app review: new apps are checked against the person's rules and blocked if they don't fit. */
    const val AI = "ai.enabled"

    /** Older single switch for all three screen-dimming options; kept only so saved settings and exports from before still load. */
    const val DIM = "downtime.dim"

    /** During any downtime (scheduled or started): brightness to 20%, Extra dim, Night light. Each is its own switch, instant either way. */
    const val DIM_BRIGHT = "downtime.dim.brightness"
    const val DIM_EXTRA = "downtime.dim.extra"
    const val DIM_NIGHT = "downtime.dim.night"

    /** Keep stopping music and video from blocked apps (needs Notification access), not just once when a block screen goes up. */
    const val MEDIA_ENFORCE = "block.mediaenforce"

    /** Send "pause" to the media player whenever an app is covered by a block screen, so music and video stop with it. */
    const val PAUSE_MEDIA = "block.pausemedia"

    /** Black-and-white screen (colour correction: grayscale) while a scheduled downtime / a started downtime is on. */
    const val MONO_SCHEDULED = "downtime.mono.scheduled"
    const val MONO_NOW = "downtime.mono.now"

    /** Instagram opens on its Messages tab instead of the home feed (a tab tap right after it comes to the front). */
    const val IG_OPEN_DM = "igopen.messages"

    val instagram = listOf(IG_REELS, IG_EXPLORE, IG_STORIES, IG_HOME, IG_APP)
    val snapchat = listOf(SC_STORIES, SC_PUBLIC, SC_SPOTLIGHT, SC_APP)
    val blocks = instagram + snapchat
    /** Screen options that take effect (and stop) at once, with no delay and no lock: they change how the screen looks, not what is blocked. */
    val instant = setOf(DIM_BRIGHT, DIM_EXTRA, DIM_NIGHT, MONO_SCHEDULED, MONO_NOW)

    val allToggleKeys = blocks + IG_OPEN_DM + GUARD + OWNER_LOCK + OWNER_SUSPEND + FREEZE + FREEZE_PAUSE + AI + DIM + DIM_BRIGHT + DIM_EXTRA + DIM_NIGHT + MEDIA_ENFORCE + MONO_SCHEDULED + MONO_NOW + PAUSE_MEDIA

    fun group(key: String): String = when {
        key.startsWith("ig.") || key == IG_OPEN_DM -> Groups.INSTAGRAM
        key.startsWith("sc.") -> Groups.SNAPCHAT
        key == FREEZE || key == FREEZE_PAUSE -> Groups.FREEZE
        key == AI -> Groups.AI
        key == DIM || key == DIM_BRIGHT || key == DIM_EXTRA || key == DIM_NIGHT || key == MONO_SCHEDULED || key == PAUSE_MEDIA || key == MEDIA_ENFORCE -> Groups.SLEEP
        key == MONO_NOW -> Groups.NOW
        else -> Groups.GUARD
    }

    fun label(key: String) = when (key) {
        IG_REELS -> "Block Reels"
        IG_EXPLORE -> "Block search / Explore"
        IG_STORIES -> "Block Stories viewer"
        IG_HOME -> "Block home feed"
        IG_APP -> "Block the whole Instagram app"
        IG_OPEN_DM -> "Open Instagram on Messages"
        SC_STORIES -> "Block all Stories"
        SC_PUBLIC -> "Block public stories only"
        SC_SPOTLIGHT -> "Block Spotlight"
        SC_APP -> "Block the whole Snapchat app"
        GUARD -> "Protection (guard Settings pages)"
        OWNER_LOCK -> "Device owner lock (safe mode, factory reset, ADB, clock, force stop)"
        OWNER_SUSPEND -> "Suspend blocked apps (they can't start at all)"
        FREEZE -> "Lock: no loosening can be started"
        FREEZE_PAUSE -> "Pause: waiting changes stop counting"
        AI -> "App review (AI)"
        DIM -> "Dim the screen during downtime"
        DIM_BRIGHT -> "Dim the brightness during downtime"
        DIM_EXTRA -> "Extra dim during downtime"
        DIM_NIGHT -> "Night light during downtime"
        MEDIA_ENFORCE -> "Keep music and video stopped in blocked apps"
        PAUSE_MEDIA -> "Pause music and video in blocked apps"
        MONO_SCHEDULED -> "Black and white during scheduled downtime"
        MONO_NOW -> "Black and white during Start downtime now"
        else -> key
    }

    fun packageOf(key: String): String? = when {
        key.startsWith("ig.") -> Packages.INSTAGRAM
        key.startsWith("sc.") -> Packages.SNAPCHAT
        else -> null
    }
}

/**
 * One requested settings change. Kinds:
 *   toggle   key=<toggle key>  value="true"|"false"
 *   delay    key=<group>       value=<seconds>
 *   sched+   value=<schedule entry>      (start/extend downtime)
 *   sched-   value=<schedule entry>      (remove downtime)
 *   allow+   value=<package>             (let an app through during SCHEDULED downtime)
 *   allow-   value=<package>
 *   allownow+ / allownow-  value=<package>  (the same, for "Start downtime now")
 *   freezewin value="HH:MM|HH:MM"        (the loosening lock's daily window)
 *   unlock   (open the window in which protected Settings pages are reachable)
 */
data class Change(val kind: String, val key: String = "", val value: String = "") {
    companion object {
        const val TOGGLE = "toggle"
        const val DELAY = "delay"
        const val SCHED_ADD = "sched+"
        const val SCHED_REMOVE = "sched-"
        const val ALLOW_ADD = "allow+"
        const val ALLOW_REMOVE = "allow-"
        const val ALLOW_NOW_ADD = "allownow+"
        const val ALLOW_NOW_REMOVE = "allownow-"
        const val UNLOCK = "unlock"
        const val FREEZE_WINDOW = "freezewin"
        const val AI_ALLOW = "aiallow"
        /** The review now approves an app it had blocked (or a new app during the wait after a rules edit): takes effect after the delay. */
        const val AI_CLEAR = "aiclear"
        const val AI_DISALLOW = "aidisallow"
        const val AI_BLOCK = "aiblock"
        const val AI_MODEL = "aimodel"
        const val AI_LOCAL = "ailocal"
        const val AI_PROVIDER = "aiprovider"
        const val AI_KEY = "aikey"
        const val AI_RULES = "airules"
        const val LIMIT = "limit"
        const val USER_BLOCK = "ublock"
        const val USER_UNBLOCK = "uunblock"
        const val BSCHED_ADD = "bsched+"
        const val BSCHED_REMOVE = "bsched-"
        const val RULE_ADD = "rule+"
        const val RULE_REMOVE = "rule-"
        /** Turns a rule line into a `# ` comment (the way a rule is paused). Loosening, so it waits like removing the line; cancelling it leaves the line as it was. */
        const val RULE_PAUSE = "rule~"
        /** Starts a focus session declared by a `session` line. Tightening, so instant. */
        const val SESSION_START = "sess+"
        /** Ends a session early. Loosening. */
        const val SESSION_STOP = "sess-"
        /** Takes the one break a strict session allows. Handled apart from the delay engine (see Engine.request). */
        const val SESSION_BREAK = "sess~"
        /** Sets the friend-code key. The first one tightens; replacing it loosens. */
        const val FRIEND_SET = "friend+"
        /** Removes the friend-code key. Loosening. */
        const val FRIEND_CLEAR = "friend-"
        const val TAG_ADD = "tag+"
        const val TAG_REMOVE = "tag-"
        const val OPT = "opt"
        /** "Lock everywhere": a strict lock until [value] (epoch ms). Only ever extends, so it never waits. */
        const val LOCK = "lock-until"
        /** The session name a lock runs under: strict, so loosening is locked until it ends (see Engine.strictUntil). */
        const val LOCK_SESSION = "lock-everywhere"
        val kinds = setOf(OPT, AI_CLEAR, TAG_ADD, TAG_REMOVE, RULE_ADD, RULE_REMOVE, RULE_PAUSE, SESSION_START, SESSION_STOP, SESSION_BREAK, FRIEND_SET, FRIEND_CLEAR, BSCHED_ADD, BSCHED_REMOVE, USER_BLOCK, USER_UNBLOCK, AI_MODEL, AI_LOCAL, LIMIT, FREEZE_WINDOW, AI_ALLOW, AI_DISALLOW, AI_BLOCK, AI_KEY, AI_RULES, TOGGLE, DELAY, SCHED_ADD, SCHED_REMOVE, ALLOW_ADD, ALLOW_REMOVE, ALLOW_NOW_ADD, ALLOW_NOW_REMOVE, UNLOCK, LOCK)

        fun toggle(key: String, on: Boolean) = Change(TOGGLE, key, on.toString())
        fun lockUntil(untilMs: Long) = Change(LOCK, "", untilMs.toString())
        fun delay(group: String, seconds: Long) = Change(DELAY, group, seconds.toString())
        fun addSchedule(entry: String) = Change(SCHED_ADD, "", entry)
        fun removeSchedule(entry: String) = Change(SCHED_REMOVE, "", entry)
        fun addTag(entry: String) = Change(TAG_ADD, "", entry)
        fun option(key: String, value: Int) = Change(OPT, key, value.toString())
        fun removeTag(entry: String) = Change(TAG_REMOVE, "", entry)
        fun addRule(line: String) = Change(RULE_ADD, "", line)
        fun removeRule(line: String) = Change(RULE_REMOVE, "", line)
        fun pauseRule(line: String) = Change(RULE_PAUSE, "", line)
        fun sessionStart(name: String) = Change(SESSION_START, "", name)
        fun sessionStop(name: String) = Change(SESSION_STOP, "", name)
        fun sessionBreak(name: String) = Change(SESSION_BREAK, "", name)
        fun friendSet(secret: String) = Change(FRIEND_SET, "", secret)
        fun friendClear() = Change(FRIEND_CLEAR, "", "")
        fun addBlockSchedule(entry: String) = Change(BSCHED_ADD, "", entry)
        fun removeBlockSchedule(entry: String) = Change(BSCHED_REMOVE, "", entry)
        fun allow(pkg: String) = Change(ALLOW_ADD, "", pkg)
        fun disallow(pkg: String) = Change(ALLOW_REMOVE, "", pkg)
        fun allowNow(pkg: String) = Change(ALLOW_NOW_ADD, "", pkg)
        fun disallowNow(pkg: String) = Change(ALLOW_NOW_REMOVE, "", pkg)
        fun unlock() = Change(UNLOCK)
        fun freezeWindow(raw: String) = Change(FREEZE_WINDOW, "", raw)
        fun aiAllow(pkg: String) = Change(AI_ALLOW, "", pkg)
        fun aiClear(pkg: String) = Change(AI_CLEAR, "", pkg)
        fun aiDisallow(pkg: String) = Change(AI_DISALLOW, "", pkg)
        fun aiBlock(pkg: String) = Change(AI_BLOCK, "", pkg)
        fun userBlock(pkg: String) = Change(USER_BLOCK, "", pkg)
        fun userUnblock(pkg: String) = Change(USER_UNBLOCK, "", pkg)
        fun aiModel(id: String) = Change(AI_MODEL, "", id)
        /** "http://127.0.0.1:11434 model-name": a model served on this phone, used instead of the cloud. Empty = use the cloud. */
        fun aiLocal(v: String) = Change(AI_LOCAL, "", v)
        fun aiProvider(v: String) = Change(AI_PROVIDER, "", v)
        fun aiKey(key: String) = Change(AI_KEY, "", key)
        fun aiRules(text: String) = Change(AI_RULES, "", text)
        /** Daily limit in minutes for a target (see [Limits]); 0 removes it. */
        fun limit(target: String, minutes: Int) = Change(LIMIT, target, minutes.toString())
    }
}

data class Session(val endAt: Long, val strict: Boolean, val breakUntil: Long = 0L)

/** A waiting change. With [partner], it also waits for the partner's approval (a code here, or one from another device). */
data class Pending(val id: String, val change: Change, val requestedAt: Long, val applyAt: Long, val partner: Boolean = false)

data class Settings(
    val toggles: Map<String, Boolean>,
    val delays: Map<String, Long>,
    val schedules: List<String>,
    /** Sections or apps blocked on a schedule, see [BlockSchedule]. */
    val blockSchedules: List<String>,
    /** The written rules, one line each (see [RuleText]). Comments and blank-free lines; order does not matter. */
    val rules: List<String>,
    /** Corrections to the AI's category tags, see [Tags]. */
    val tags: List<String> = emptyList(),
    /** Tunable numbers, see [Options]. Missing means the default. */
    val opts: Map<String, Int> = emptyMap(),
    /** When the app review rules text was last changed (ms), 0 = never. Approvals of new apps wait out the AI delay after it. */
    val aiRulesAt: Long = 0L,
    /** Apps that stay usable during SCHEDULED (repeating) downtime. */
    val allowedPackages: List<String>,
    /** Apps that stay usable during a one-off "Start downtime now". */
    val allowedNow: List<String>,
    /** Daily window of the loosening lock, "HH:MM|HH:MM". Only matters while the lock is switched on. */
    val freezeWindow: String,
    /** The person's own API key for the AI app review (empty = none). Sent only to the AI provider. */
    val aiKey: String,
    /** What counts as appropriate, in the person's words. */
    val aiRules: String,
    /** Which model does the review (see [AppReview.models]); a stronger one is more accurate but costs more. */
    val aiModel: String,
    /** A model run on this phone (see [AppReview.validLocal]); empty = use the cloud model with [aiKey]. */
    val aiLocal: String = "",
    val aiProvider: String = AppReview.ANTHROPIC,
    /** Focus sessions running now (see the `session` command), by name. */
    val sessions: Map<String, Session> = emptyMap(),
    /** When app review was first switched on; apps installed after this are blocked until reviewed. */
    val aiSince: Long,
    /** Apps the review blocked. Allowing one waits for the App review delay. */
    val aiBlocked: List<String>,
    /** Apps the review approved. */
    val aiOk: List<String>,
    /** Apps the person approved themselves. The review never changes or overrides these. */
    val aiManual: List<String>,
    /** Apps the person blocked themselves. The review never changes these. Unblocking waits for the App review delay. */
    val userBlocked: List<String>,
    /** Daily time limits in minutes, by target (a section key or "app:<package>"). */
    val limits: Map<String, Int>,
    /** Epoch ms until which protected Settings pages may be opened (0 = locked). */
    val unlockUntil: Long,
    val pending: List<Pending>,
    val nextId: Long,
    /** Recurring sessions: the day (epoch day) each one last started by itself, so ending it doesn't restart it the same day. */
    val autoDays: Map<String, Long> = emptyMap(),
    /** The day (epoch day) each strict session's one break was last taken. */
    val breakDays: Map<String, Long> = emptyMap(),
    /** The friend's code key (base32), or empty. With one set, loosening needs a code from the friend's authenticator. */
    val friendKey: String = "",
    val friendFails: Int = 0,
    val friendLockUntil: Long = 0L,
    /** The last friend's-code time step accepted, so the same code can't be used twice. */
    val friendLastStep: Long = 0L
) {
    fun isOn(key: String) = toggles[key] == true
    val protection get() = isOn(Features.GUARD)
    /** The wait for a group, or for one block toggle: its own if it has one, else its section's. */
    fun delaySeconds(key: String): Long = when {
        key == Groups.LIMITS -> delays[Groups.RULES] ?: 0L
        // A block's own delay can't be shorter than its section's: raising the section raises it.
        key in Features.blocks -> maxOf(delays[key] ?: 0L, delays[Features.group(key)] ?: 0L)
        else -> delays[key] ?: 0L
    }
    fun unlocked(now: Long) = now < unlockUntil
}

/** Whether the AI review has something to ask: a cloud key, or a model on this phone. */
val Settings.aiReady: Boolean get() = aiKey.isNotEmpty() || aiProvider != AppReview.ANTHROPIC

/** "address model" of the model on this phone, with the same defaults as the extension. */
val Settings.localAi: String get() = aiLocal.ifEmpty { AppReview.DEFAULT_LOCAL }

object Defaults {
    /** Apps that stay usable during downtime unless the user removes them (removing is instant). */
    val ALLOWED_DURING_DOWNTIME = listOf(
        "com.google.android.dialer", "com.android.dialer",
        "com.google.android.apps.messaging", "com.android.mms",
        "com.google.android.deskclock", "com.android.deskclock",
        "com.google.android.apps.maps",
        "com.android.settings",
        "com.android.emergency",
        "com.android.incallui", "com.android.server.telecom", "com.android.phone"
    )

    /** A tighter default for "Start downtime now": calls, emergency, clock and Settings only. */
    val ALLOWED_NOW = listOf(
        "com.google.android.dialer", "com.android.dialer",
        "com.google.android.deskclock", "com.android.deskclock",
        "com.android.settings",
        "com.android.emergency",
        "com.android.incallui", "com.android.server.telecom", "com.android.phone"
    )

    fun settings() = Settings(
        toggles = mapOf(
            Features.IG_REELS to false,
            Features.IG_EXPLORE to false,
            Features.IG_STORIES to false,
            Features.IG_HOME to false,
            Features.IG_APP to false,
            Features.IG_OPEN_DM to false,
            Features.SC_STORIES to false,
            Features.SC_SPOTLIGHT to false,
            Features.SC_APP to false,
            Features.SC_PUBLIC to false,
            // Off until the user switches it on, so first-time setup (which needs the
            // Accessibility settings page) is never blocked by our own guard.
            Features.GUARD to false,
            // Off until switched on; when on, no loosening can be started inside the window.
            Features.OWNER_LOCK to false,
            Features.OWNER_SUSPEND to false,
            Features.FREEZE to false,
            Features.FREEZE_PAUSE to false,
            Features.AI to false,
            Features.DIM_BRIGHT to false,
            Features.DIM_EXTRA to false,
            Features.DIM_NIGHT to false,
            Features.MEDIA_ENFORCE to false,
            Features.MONO_SCHEDULED to false,
            Features.MONO_NOW to false,
            Features.PAUSE_MEDIA to false
        ),
        delays = Groups.all.associateWith { 0L },
        schedules = emptyList(),
        blockSchedules = emptyList(),
        rules = emptyList(),
        allowedPackages = ALLOWED_DURING_DOWNTIME,
        allowedNow = ALLOWED_NOW,
        freezeWindow = Freeze.DEFAULT,
        aiKey = "",
        aiRules = AppReview.DEFAULT_RULES,
        aiModel = AppReview.MODEL,
        aiSince = 0L,
        aiBlocked = emptyList(),
        aiOk = emptyList(),
        aiManual = emptyList(),
        userBlocked = emptyList(),
        limits = emptyMap(),
        unlockUntil = 0L,
        pending = emptyList(),
        nextId = 1L
    )
}

/** Persistence format. Anything missing or invalid falls back to a safe default. */
object SettingsCodec {
    private val pkgRegex = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    fun validPackage(p: String) = p.length <= 200 && pkgRegex.matches(p)

    fun encode(s: Settings): String {
        val m = LinkedHashMap<String, Any?>()
        m["v"] = 1L
        m["lang"] = RuleMigrate.LANG.toLong()
        m["toggles"] = s.toggles
        m["delays"] = s.delays
        m["schedules"] = s.schedules
        m["blockSchedules"] = s.blockSchedules
        m["rules"] = s.rules
        if (s.tags.isNotEmpty()) m["tags"] = s.tags
        if (s.opts.isNotEmpty()) m["opts"] = s.opts.mapValues { it.value.toLong() }
        if (s.aiRulesAt > 0L) m["aiRulesAt"] = s.aiRulesAt
        m["allowed"] = s.allowedPackages
        m["allowedNow"] = s.allowedNow
        m["freezeWindow"] = s.freezeWindow
        m["aiKey"] = s.aiKey
        m["aiRules"] = s.aiRules
        m["aiModel"] = s.aiModel
        m["aiLocal"] = s.aiLocal
        m["aiProvider"] = s.aiProvider
        if (s.sessions.isNotEmpty()) m["sessions"] = s.sessions.mapValues { mapOf("e" to it.value.endAt, "s" to it.value.strict, "b" to it.value.breakUntil) }
        if (s.autoDays.isNotEmpty()) m["autoDays"] = s.autoDays
        if (s.breakDays.isNotEmpty()) m["breakDays"] = s.breakDays
        if (s.friendKey.isNotEmpty()) m["friendKey"] = s.friendKey
        if (s.friendFails > 0) m["friendFails"] = s.friendFails
        if (s.friendLockUntil > 0L) m["friendLockUntil"] = s.friendLockUntil
        if (s.friendLastStep > 0L) m["friendLastStep"] = s.friendLastStep
        m["aiSince"] = s.aiSince
        m["aiBlocked"] = s.aiBlocked
        m["aiOk"] = s.aiOk
        m["aiManual"] = s.aiManual
        m["userBlocked"] = s.userBlocked
        m["limits"] = s.limits
        m["unlockUntil"] = s.unlockUntil
        m["nextId"] = s.nextId
        m["pending"] = s.pending.map {
            mapOf("id" to it.id, "kind" to it.change.kind, "key" to it.change.key, "value" to it.change.value,
                "requestedAt" to it.requestedAt, "applyAt" to it.applyAt) + (if (it.partner) mapOf("partner" to true) else emptyMap())
        }
        return Json.stringify(m)
    }

    fun decode(text: String?): Settings {
        val d = Defaults.settings()
        if (text.isNullOrBlank()) return d
        val root = try { Json.parse(text) } catch (e: JsonException) { return d } as? Map<*, *> ?: return d

        val toggles = LinkedHashMap(d.toggles)
        (root["toggles"] as? Map<*, *>)?.forEach { (k, v) ->
            if (k is String && k in Features.allToggleKeys && v is Boolean) toggles[k] = v
        }
        // The single "dim the screen" switch became three: carry an old "on" over to all three.
        val rawToggles = root["toggles"] as? Map<*, *>
        if (rawToggles?.get(Features.DIM) == true && listOf(Features.DIM_BRIGHT, Features.DIM_EXTRA, Features.DIM_NIGHT).none { rawToggles.containsKey(it) }) {
            toggles[Features.DIM_BRIGHT] = true; toggles[Features.DIM_EXTRA] = true; toggles[Features.DIM_NIGHT] = true
        }
        toggles.remove(Features.DIM)
        val delays = LinkedHashMap(d.delays)
        (root["delays"] as? Map<*, *>)?.forEach { (k, v) ->
            if (k is String && (k in Groups.all || k in Features.blocks) && v is Number) delays[k] = v.toLong().coerceIn(0L, if (k == Groups.NOW) Engine.MAX_NOW_DELAY_SECONDS else Engine.MAX_DELAY_SECONDS)
        }
        // Older saves had no separate delay for allowed apps; keep them as strict as the Sleep delay they used.
        // The separate delay for allowed apps was merged into the scheduled-downtime delay: keep the stricter of the two.
        (root["delays"] as? Map<*, *>)?.get(Groups.ALLOW)?.let { old -> if (old is Number) delays[Groups.SLEEP] = maxOf(delays[Groups.SLEEP] ?: 0L, old.toLong().coerceIn(0L, Engine.MAX_DELAY_SECONDS)) }
        // "Downtime now" got its own delay too; start it as strict as the scheduled one.
        if ((root["delays"] as? Map<*, *>)?.containsKey(Groups.NOW) != true) delays[Groups.NOW] = minOf(delays[Groups.SLEEP] ?: 0L, Engine.MAX_NOW_DELAY_SECONDS)
        // Likewise for time limits: raising or removing one is no easier than removing downtime was.
        // Raising or removing a limit used to have its own delay; it is the commands delay now (the longer of the two is kept).
        (root["delays"] as? Map<*, *>)?.get(Groups.LIMITS)?.let { v -> if (v is Number) delays[Groups.RULES] = maxOf(delays[Groups.RULES] ?: 0L, v.toLong()) }
        delays.remove(Groups.LIMITS)
        val limits = LinkedHashMap<String, Int>()
        (root["limits"] as? Map<*, *>)?.forEach { (k, v) ->
            if (k is String && Limits.validKey(k) && v is Number && limits.size < Limits.MAX_LIMITS) {
                val m = v.toInt()
                if (m in 1..Limits.MAX_MINUTES) limits[k] = m
            }
        }
        val schedules = (root["schedules"] as? List<*>)?.filterIsInstance<String>()
            ?.filter { SleepSchedule.parseEntry(it) != null }?.distinct()?.take(SleepSchedule.MAX_ENTRIES) ?: d.schedules
        val blockSchedules = (root["blockSchedules"] as? List<*>)?.filterIsInstance<String>()
            ?.filter { BlockSchedule.parse(it) != null }?.distinct()?.take(BlockSchedule.MAX_ENTRIES) ?: emptyList()
        val opts = LinkedHashMap<String, Int>()
        (root["opts"] as? Map<*, *>)?.forEach { (k, v) ->
            val sp = if (k is String) Options.spec(k) else null
            val n = (v as? Number)?.toInt()
            if (sp != null && n != null && n in sp.min..sp.max) opts[sp.key] = n
        }
        val tags = (root["tags"] as? List<*>)?.filterIsInstance<String>()?.filter { Tags.parse(it) != null }?.distinct()?.take(Tags.MAX_ENTRIES) ?: emptyList()
        val rules0 = (root["rules"] as? List<*>)?.filterIsInstance<String>()
            ?.map { it.trim() }?.filter { it.isNotEmpty() && it.length <= RuleText.MAX_LINE_CHARS && !it.contains('\n') }
            ?.take(RuleText.MAX_LINES) ?: emptyList()
        val allowed = if (root.containsKey("allowed"))
            (root["allowed"] as? List<*>)?.filterIsInstance<String>()?.filter { validPackage(it) }?.distinct() ?: d.allowedPackages
        else d.allowedPackages
        val allowedNow = if (root.containsKey("allowedNow"))
            (root["allowedNow"] as? List<*>)?.filterIsInstance<String>()?.filter { validPackage(it) }?.distinct() ?: d.allowedNow
        else d.allowedNow
        val freezeWindow = (root["freezeWindow"] as? String)?.takeIf { Freeze.parse(it) != null } ?: d.freezeWindow
        val aiKey = (root["aiKey"] as? String)?.takeIf { Engine.validAiKey(it) } ?: ""
        val aiRules = (root["aiRules"] as? String)?.takeIf { it.isNotBlank() && it.length <= AppReview.MAX_RULES } ?: d.aiRules
        val aiModel = (root["aiModel"] as? String)?.let { AppReview.canonical(it) }?.takeIf { AppReview.tier(it) >= 0 } ?: d.aiModel
        val sessions = LinkedHashMap<String, Session>()
        (root["sessions"] as? Map<*, *>)?.forEach { (k, v) ->
            val e = ((v as? Map<*, *>)?.get("e") as? Number)?.toLong()
            if (k is String && e != null && Regex("^[a-z][a-z0-9_-]*$").matches(k)) sessions[k] = Session(e, (v as Map<*, *>)["s"] == true, ((v["b"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L))
        }
        fun dayMap(key: String): Map<String, Long> {
            val out = LinkedHashMap<String, Long>()
            (root[key] as? Map<*, *>)?.forEach { (k, v) -> val n = (v as? Number)?.toLong(); if (k is String && n != null && Regex("^[a-z][a-z0-9_-]*$").matches(k)) out[k] = n }
            return out
        }
        val friendKey = (root["friendKey"] as? String)?.takeIf { Totp.validSecret(it) } ?: ""
        val aiLocal = (root["aiLocal"] as? String)?.takeIf { AppReview.validLocal(it) } ?: ""
        val aiSince = (root["aiSince"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
        fun pkgList(k: String) = (root[k] as? List<*>)?.filterIsInstance<String>()?.filter { validPackage(it) }?.distinct()?.take(500) ?: emptyList()
        val pending = (root["pending"] as? List<*>)?.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val id = m["id"] as? String ?: return@mapNotNull null
            val kind = m["kind"] as? String ?: return@mapNotNull null
            if (kind !in Change.kinds) return@mapNotNull null
            val applyAt = (m["applyAt"] as? Number)?.toLong() ?: return@mapNotNull null
            val requestedAt = (m["requestedAt"] as? Number)?.toLong() ?: applyAt
            val c = Change(kind, m["key"] as? String ?: "", m["value"] as? String ?: "")
            if (Engine.validateShape(c) != null) return@mapNotNull null
            Pending(id, c, requestedAt, applyAt, m["partner"] == true)
        }?.take(Engine.MAX_PENDING) ?: emptyList()
        // "Instagram opens on Messages" used to be a switch; it is the command `open instagram messages` now.
        var rules = rules0
        if (toggles[Features.IG_OPEN_DM] == true) {
            toggles[Features.IG_OPEN_DM] = false
            if (rules.none { it.lowercase().startsWith("open ") } && rules.size < RuleText.MAX_LINES) rules = rules + "open instagram messages"
        }
        // The loosening lock used to be two switches and a window; it is the command `lock 22:00-07:00 [pause]` now.
        if (toggles[Features.FREEZE] == true || toggles[Features.FREEZE_PAUSE] == true) {
            val pause = toggles[Features.FREEZE_PAUSE] == true
            toggles[Features.FREEZE] = false; toggles[Features.FREEZE_PAUSE] = false
            val w = Freeze.parse(freezeWindow)
            if (w != null && rules.none { it.lowercase().startsWith("lock ") } && rules.size < RuleText.MAX_LINES)
                rules = rules + ("lock " + SleepSchedule.fmtHM(w.startMin) + "-" + SleepSchedule.fmtHM(w.endMin) + (if (pause) " pause" else ""))
        }
        var waiting = pending
        if (((root["lang"] as? Number)?.toInt() ?: 1) < RuleMigrate.LANG && rules.isNotEmpty()) {
            val defs = RuleText.buildDefs(rules)
            waiting = waiting.map { if (it.change.kind == Change.RULE_REMOVE) it.copy(change = it.change.copy(value = RuleMigrate.keepStrict(it.change.value, defs))) else it }
            rules = RuleMigrate.migrate(rules)
        }
        return Settings(
            toggles = toggles,
            delays = delays,
            schedules = schedules,
            blockSchedules = blockSchedules,
            rules = rules,
            tags = tags,
            opts = opts,
            aiRulesAt = (root["aiRulesAt"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
            allowedPackages = allowed,
            allowedNow = allowedNow,
            freezeWindow = freezeWindow,
            aiKey = aiKey,
            aiRules = aiRules,
            aiModel = aiModel,
            aiLocal = aiLocal,
            // Saved by an older version: an address meant "use it".
            aiProvider = (root["aiProvider"] as? String)?.takeIf { p -> AppReview.providers.any { it.first == p } }
                ?: if (aiLocal.isNotEmpty()) AppReview.LOCAL else AppReview.ANTHROPIC,
            sessions = sessions,
            autoDays = dayMap("autoDays"),
            breakDays = dayMap("breakDays"),
            friendKey = friendKey,
            friendFails = ((root["friendFails"] as? Number)?.toInt() ?: 0).coerceIn(0, 1000),
            friendLockUntil = ((root["friendLockUntil"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
            friendLastStep = ((root["friendLastStep"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
            aiSince = aiSince,
            aiBlocked = pkgList("aiBlocked"),
            aiOk = pkgList("aiOk"),
            aiManual = pkgList("aiManual"),
            userBlocked = pkgList("userBlocked"),
            limits = limits,
            unlockUntil = (root["unlockUntil"] as? Number)?.toLong() ?: 0L,
            pending = waiting,
            nextId = (root["nextId"] as? Number)?.toLong()?.coerceAtLeast(1L) ?: 1L
        )
    }
}
