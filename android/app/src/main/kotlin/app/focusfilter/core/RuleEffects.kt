package app.focusfilter.core

import java.time.ZoneId

/**
 * What the written rules (see [RuleText]) do to the rest of the app. Rules only ever add to your switches: they can turn a
 * section on, set a tighter time limit, block an app, or (with `allow`) let an app through a downtime or a rule block.
 * They can never switch one of your own switches off.
 */
object RuleEffects {
    private var cachedLines: List<String>? = null
    private var cachedRules: List<RuleText.Rule> = emptyList()

    @Synchronized
    fun rulesOf(lines: List<String>): List<RuleText.Rule> {
        if (lines.isEmpty()) return emptyList()
        if (cachedLines != lines) {
            cachedRules = RuleText.parsedRules(lines)
            cachedLines = lines
        }
        return cachedRules
    }

    internal fun ctx(s: Settings, pkg: String?, section: String?, now: Long, zone: ZoneId, usage: Map<String, Long>, tags: List<String> = emptyList()) =
        RuleText.Ctx(pkg, section, now, zone, SleepSchedule.status(s.schedules, now, zone).active, tags, s.sessions.filter { it.value.endAt > now && it.value.breakUntil <= now }.mapValues { it.value.endAt }) { usage[it] ?: 0L }

    /** Apps kept installed by `protect` lines. */
    fun protectedPackages(s: Settings): Set<String> = if (s.rules.isEmpty()) emptySet() else RuleText.protectedPackages(rulesOf(s.rules))

    /** True while a real downtime is running or a `downtime` line is true. */
    fun downtimeNow(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val rules = rulesOf(s.rules)
        val c = ctx(s, null, null, now, zone, emptyMap())
        return c.sleepActive || RuleText.downtimeActive(rules, c)
    }

    /** True while a `downtime` line is true (not counting real schedules). */
    fun ruleDowntimeActive(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault(), usage: Map<String, Long> = emptyMap()): Boolean {
        if (s.rules.isEmpty()) return false
        val rules = rulesOf(s.rules)
        if (rules.none { it.action == "downtime" }) return false
        return RuleText.downtimeActive(rules, ctx(s, null, null, now, zone, usage))
    }

    /** Is this section blocked by the rules right now? A block (or a hide) on it, and no allow or unhide that beats it. */
    fun sectionBlocked(rules: List<RuleText.Rule>, s: Settings, feature: String, now: Long, zone: ZoneId, usage: Map<String, Long>): Boolean {
        val pkg = Features.packageOf(feature) ?: return false
        val r = RuleText.evaluate(rules, ctx(s, pkg, feature, now, zone, usage))
        val d = r.decision
        return (d?.type == "block" && !(d.spares && pkg in s.allowedPackages)) || feature in r.hides
    }

    /**
     * [s] as it should be enforced right now with the rules applied: sections the rules block have their switch on, rule time
     * limits are added (the smaller of two wins), and every `usage … over …` target gets a counter so its time is tracked.
     */
    fun effective(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault(), usage: Map<String, Long> = emptyMap()): Settings {
        val r = effective0(s, now, zone, usage)
        val open = opensMessages(r, now, zone, usage)
        return if (r.isOn(Features.IG_OPEN_DM) == open) r else r.copy(toggles = r.toggles + (Features.IG_OPEN_DM to open))
    }

    private fun effective0(s: Settings, now: Long, zone: ZoneId, usage: Map<String, Long>): Settings {
        if (s.rules.isEmpty()) return s
        val rules = rulesOf(s.rules)
        if (rules.isEmpty()) return s
        val on = RuleText.sectionFeatures.filter { !s.isOn(it) && sectionBlocked(rules, s, it, now, zone, usage) }
        val limits = LinkedHashMap(s.limits)
        for (r in rules) {
            if (r.action != "limit") continue
            val t = r.limitTarget ?: continue
            limits[t.key] = minOf(limits[t.key] ?: Int.MAX_VALUE, r.minutes)
        }
        // A counter that is never reached, so the time is still counted for `usage` conditions.
        for (t in RuleText.usageTargets(rules)) if (t.key !in limits) limits[t.key] = 100_000
        val toggles = if (on.isEmpty()) s.toggles else s.toggles + on.associateWith { true }
        return if (on.isEmpty() && limits == s.limits) s else s.copy(toggles = toggles, limits = limits)
    }

    /** Is an `open instagram messages` command true right now? (Replaces the old switch: only commands decide.) */
    fun opensMessages(s: Settings, now: Long, zone: ZoneId = ZoneId.systemDefault(), usage: Map<String, Long> = emptyMap()): Boolean {
        if (s.rules.isEmpty()) return false
        val rules = rulesOf(s.rules).filter { it.action == "open" }
        if (rules.isEmpty()) return false
        val c = ctx(s, Packages.INSTAGRAM, null, now, zone, usage)
        fun once() = rules.any { it.whenC == null || RuleText.matches(it.whenC, c) }
        return once() || (Env.differs(now) && Env.asConfirmed { once() })
    }

    /** The app-level outcome of the rules for [pkg]: a block or allow decision, and the AI-check categories that apply to it. */
    fun forApp(s: Settings, pkg: String, now: Long, zone: ZoneId, usage: Map<String, Long>, tags: List<String> = emptyList()): RuleText.Result? {
        val rules = rulesOf(s.rules)
        if (rules.isEmpty()) return null
        return RuleText.evaluate(rules, ctx(s, pkg, null, now, zone, usage, tags))
    }

    /** The prompt rule for one section ("intent instagram/reels") whose condition holds, or null. App-wide intent lines are not included. */
    fun sectionIntentRule(s: Settings, pkg: String, section: String, now: Long, zone: ZoneId): String? {
        val rs = rulesOf(s.rules).filter { it.action == "intent" && it.targets?.any { t -> t.pkg == pkg && t.section == section } == true }
        if (rs.isEmpty()) return null
        return RuleText.evaluate(rs, ctx(s, pkg, section, now, zone, emptyMap(), emptyList())).intent
    }

    /** The browser a `require browser` line names (its first target), or null when there is none. */
    fun keepAlivePackages(s: Settings): Set<String> = if (s.rules.isEmpty()) emptySet() else RuleText.keepAlivePackages(rulesOf(s.rules))

    fun lockedBrowser(s: Settings): String? = rulesOf(s.rules).firstOrNull { it.action == "require" && it.browserOnly }?.targets?.firstOrNull()?.pkg

    /** The first category the AI review tagged [pkg] with that a check asks for, or null. */
    fun checkHit(checks: List<String>, tags: List<String>?): String? {
        if (checks.isEmpty() || tags.isNullOrEmpty()) return null
        return tags.firstOrNull { t -> checks.any { it.equals(t, true) } }
    }

    /** Every category any `check` line names: what the AI review has to tag apps with. */
    fun categories(lines: List<String>): List<String> {
        val rules = rulesOf(lines)
        return (rules.filter { it.action == "check" }.flatMap { it.cats } + RuleText.categoryTargets(rules)).distinctBy { it.lowercase() }
    }
}
