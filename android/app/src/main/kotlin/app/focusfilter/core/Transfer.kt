package app.focusfilter.core

/**
 * Export and import of settings. Import never writes settings directly: it turns the differences into ordinary
 * changes, so every delay and the loosening lock still apply. Tightening lands at once, loosening waits.
 * The API key, waiting changes and the unlock window are never exported.
 */
object Transfer {
    const val MARKER = "focus-filter-settings"

    fun export(s: Settings): String {
        val clean = s.copy(aiKey = "", pending = emptyList(), unlockUntil = 0L)
        val body = SettingsCodec.encode(clean)
        // Put a marker in front so a random JSON file is not accepted.
        return "{\"app\":\"$MARKER\"," + body.removePrefix("{")
    }

    /** The settings in an exported file, or null if it isn't one. */
    fun read(text: String): Settings? {
        val root = try { Json.parse(text) } catch (e: JsonException) { return null } as? Map<*, *> ?: return null
        if (root["app"] != MARKER || root["toggles"] !is Map<*, *> || root["delays"] !is Map<*, *>) return null
        return SettingsCodec.decode(text)
    }

    /**
     * Changes that would turn [cur] into [want]. Everything except delays comes first, so it is judged
     * against the delays that are in force now; delays come last.
     */
    fun changes(cur: Settings, want: Settings): List<Change> {
        val out = ArrayList<Change>()
        for (k in Features.allToggleKeys) if (cur.isOn(k) != want.isOn(k)) out.add(Change.toggle(k, want.isOn(k)))
        fun lists(a: List<String>, b: List<String>, add: (String) -> Change, rem: (String) -> Change) {
            b.filter { it !in a }.forEach { out.add(add(it)) }
            a.filter { it !in b }.forEach { out.add(rem(it)) }
        }
        fun repeating(l: List<String>) = l.filter { !SleepSchedule.isOneOff(it) }
        lists(repeating(cur.schedules), repeating(want.schedules), Change::addSchedule, Change::removeSchedule)
        lists(cur.blockSchedules, want.blockSchedules, Change::addBlockSchedule, Change::removeBlockSchedule)
        lists(cur.rules, want.rules, Change::addRule, Change::removeRule)
        lists(cur.tags, want.tags, Change::addTag, Change::removeTag)
        for (sp in Options.all) if (Options.value(cur, sp.key) != Options.value(want, sp.key)) out.add(Change.option(sp.key, Options.value(want, sp.key)))
        lists(cur.allowedPackages, want.allowedPackages, Change::allow, Change::disallow)
        lists(cur.allowedNow, want.allowedNow, Change::allowNow, Change::disallowNow)
        if (cur.freezeWindow != want.freezeWindow) out.add(Change.freezeWindow(want.freezeWindow))
        if (cur.aiRules != want.aiRules) out.add(Change.aiRules(want.aiRules))
        if (cur.aiModel != want.aiModel) out.add(Change.aiModel(want.aiModel))
        if (cur.aiProvider != want.aiProvider) out.add(Change.aiProvider(want.aiProvider))
        lists(cur.aiManual, want.aiManual, Change::aiAllow, Change::aiDisallow)
        lists(cur.userBlocked, want.userBlocked, Change::userBlock, Change::userUnblock)
        for ((k, m) in want.limits) if (cur.limits[k] != m) out.add(Change.limit(k, m))
        for (k in cur.limits.keys) if (k !in want.limits) out.add(Change.limit(k, 0))
        for (g in Groups.all) if (cur.delaySeconds(g) != want.delaySeconds(g)) out.add(Change.delay(g, want.delaySeconds(g)))
        // A toggle's own delay is only carried over if the file sets one (the rest follow their section).
        for (f in Features.blocks) want.delays[f]?.let { w -> if (cur.delays[f] != w && cur.delaySeconds(f) != w) out.add(Change.delay(f, w)) }
        return out
    }
}
