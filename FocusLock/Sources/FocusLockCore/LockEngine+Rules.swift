import Foundation

// MARK: - Data

/// The written rules. `lines` are the active ones; `ghosts` are restricting rules that were removed (after the
/// Rules delay). They stay listed, paused, so they can be switched back on instantly or deleted for good.
public struct RulesSettings: Codable, Equatable {
    public var lines: [String]
    public var ghosts: [String]
    public init(lines: [String] = [], ghosts: [String] = []) {
        self.lines = lines
        self.ghosts = ghosts
    }
}

/// A change to the rules that only says what it touches (so a waiting change elsewhere is left alone).
public struct RulesUpdate: Codable, Equatable {
    /// Lines to add. A restricting line (block, limit, check...) applies at once; a loosening one (allow, unblock,
    /// uncheck) waits. A paused (ghost) rule added again is switched back on at once.
    public var add: [String]?
    /// Lines to remove. A loosening line goes at once; a restricting line waits, then stays as a ghost.
    public var remove: [String]?
    /// Paused rules to delete for good (nothing is enforced, so this is instant).
    public var deleteGhosts: [String]?
    /// Why, for each line (exact text) that has `friction` and is being loosened. Kept in the weekly report.
    public var reasons: [String: String]?

    public init(add: [String]? = nil, remove: [String]? = nil, deleteGhosts: [String]? = nil, reasons: [String: String]? = nil) {
        self.add = add
        self.remove = remove
        self.deleteGhosts = deleteGhosts
        self.reasons = reasons
    }
}

public struct UsageEntry: Codable, Equatable {
    public var name: String
    public var seconds: Double
    public init(name: String, seconds: Double) {
        self.name = name
        self.seconds = seconds
    }
}

public struct AppUsage: Codable, Equatable, Identifiable {
    public var key: String
    public var name: String
    public var minutes: Double
    public var id: String { key }
    public init(key: String, name: String, minutes: Double) {
        self.key = key
        self.name = name
        self.minutes = minutes
    }
}

public struct RuleVerdict: Codable, Equatable {
    public var blocked: Bool
    public var reason: String
    public var at: Date
    public init(blocked: Bool, reason: String, at: Date) {
        self.blocked = blocked
        self.reason = reason
        self.at = at
    }
}

/// An app the AI has to judge against a rule's categories.
public struct RuleCheckJob: Equatable {
    public var key: String
    public var spec: String
    public var categories: [String]
    public var criteria: String
    public var apiKey: String
}

// MARK: - The engine's half

extension LockEngine {
    public static let maxRuleLines = 200
    /// An app named by a `check` rule that the AI hasn't answered about in this long is blocked until it does.
    public static let ruleCheckGraceSeconds: TimeInterval = 90

    // MARK: Usage

    func usageDayKey(_ date: Date) -> String {
        let parts = pinnedCalendarLocked().dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// The app tells the daemon which Wi-Fi network and place the Mac is at (rules can say `when wifi "Home"`).
    public func reportEnvironment(_ report: EnvironmentReport) {
        withLock {
            var stored = report
            stored.at = clock.now()
            state.environment = stored
            persistLocked(force: false)
        }
    }

    /// Fills in where the Mac is, if the app reported it in the last 10 minutes (older than that counts as unknown).
    func applyEnvironmentLocked(_ ctx: inout RuleContext) {
        guard let env = state.environment, clock.now().timeIntervalSince(env.at) <= 600 else { return }
        ctx.wifi = env.wifi
        if let lat = env.lat, let lon = env.lon { ctx.coordinate = (lat, lon) }
    }

    /// The last seven days (see Report.swift).
    public func weeklyReport() -> WeeklyReport {
        withLock {
            advanceLocked()
            rollUsageLocked()
            let goals: [WeeklyReport.GoalSpec] = RuleParser.parsedRules(liveRuleLinesLocked()).compactMap { rule in
                guard let minutes = rule.goalMinutes else { return nil }
                let apps: [String] = (rule.targets ?? []).compactMap { if case .app(let name) = $0 { return name }; return nil }
                return WeeklyReport.GoalSpec(label: apps.joined(separator: " + "), apps: apps, minutes: minutes)
            }
            return WeeklyReport.build(now: clock.now(), usageToday: state.usage ?? [:],
                                      history: state.usageHistory ?? [:], events: state.history ?? [], goals: goals,
                                      calendar: pinnedCalendarLocked())
        }
    }

    /// A new (local) day starts everyone's time from zero.
    func rollUsageLocked() {
        let today = usageDayKey(clock.now())
        if state.usageDay != today {
            if let old = state.usageDay, let usage = state.usage, !usage.isEmpty {
                var archive = state.usageHistory ?? [:]
                archive[old] = usage
                for key in archive.keys.sorted().dropLast(21) { archive.removeValue(forKey: key) }
                state.usageHistory = archive
            }
            state.usageDay = today
            state.usage = [:]
        }
    }

    /// The app in front for `seconds` more (reported by the FocusLock app every few seconds).
    public func recordUsage(bundleID: String?, name: String, seconds: Double) {
        withLock {
            advanceLocked()
            lastUsageReport = clock.now()                   // a report with no time in it is the app saying "I'm alive"
            rollUsageLocked()
            let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
            let key = (bundleID?.isEmpty == false ? bundleID! : cleanName).lowercased()
            guard !key.isEmpty, seconds > 0 else { return }
            var usage = state.usage ?? [:]
            var entry = usage[key] ?? UsageEntry(name: cleanName.isEmpty ? key : cleanName, seconds: 0)
            entry.seconds += min(seconds, 60)       // one report can't claim more than a minute
            usage[key] = entry
            state.usage = usage
            persistLocked(force: false)
        }
    }

    /// Does a name or bundle ID written in a rule mean this entry?
    static func spec(_ spec: String, matches key: String, name: String) -> Bool {
        let wanted = spec.lowercased()
        if wanted == key || wanted == name.lowercased() { return true }
        return wanted.count >= 3 && !wanted.contains(".") && name.lowercased().contains(wanted)
    }

    func usageMinutesLocked(for spec: String) -> Double {
        rollUsageLocked()
        var seconds = 0.0
        for (key, entry) in state.usage ?? [:] where Self.spec(spec, matches: key, name: entry.name) {
            seconds += entry.seconds
        }
        return seconds / 60
    }

    func usageViewsLocked() -> [AppUsage] {
        rollUsageLocked()
        return (state.usage ?? [:]).map { AppUsage(key: $0.key, name: $0.value.name, minutes: $0.value.seconds / 60) }
            .filter { $0.minutes >= 0.1 }
            .sorted { $0.minutes > $1.minutes }
    }

    // MARK: What the rules block

    struct RuleEnforcement {
        var apps: [BlockedApp] = []
        var domains: [String] = []
        /// Apps that still need the AI: (what the rule calls it, categories).
        var needs: [(spec: String, categories: [String])] = []
        var names: [String] = []
        /// Why each of those is blocked, in plain words.
        var reasons: [BlockReason] = []
    }

    func ruleCheckKey(_ spec: String, _ categories: [String]) -> String {
        let cats = categories.map { $0.lowercased() }.sorted().joined(separator: "\n")
        return spec.lowercased() + "|" + AIPrompt.fingerprint(cats)
    }

    /// An app named in a rule, matched by its bundle ID as well as its name when it can be found on this Mac, so a
    /// renamed copy of the app is still the same app.
    func ruleBlockedAppLocked(_ spec: String) -> BlockedApp? {
        guard var app = Self.ruleBlockedApp(spec) else { return nil }
        if app.bundleID == nil, let id = bundleIDLocked(forName: spec) { app.bundleID = id }
        return app
    }

    func bundleIDLocked(forName name: String) -> String? {
        let key = name.lowercased()
        let now = clock.now()
        if let cached = bundleIDCache[key], now.timeIntervalSince(cached.at) < 300 { return cached.id }
        var id: String?
        if let path = AppLocator.find(name) {
            id = NSDictionary(contentsOfFile: path + "/Contents/Info.plist")?["CFBundleIdentifier"] as? String
        }
        bundleIDCache[key] = (id, now)
        return id
    }

    /// The apps that limits, usage conditions and goals count, so the daemon can count them itself while the app is down.
    func usageWatchedLocked() -> [BlockedApp] {
        let rules = RuleParser.parsedRules(liveRuleLinesLocked())
        var specs: [String] = []
        for rule in rules {
            var names = rule.when?.usageApps ?? []
            if rule.goalMinutes != nil {
                names += (rule.targets ?? []).compactMap { if case .app(let name) = $0 { return name }; return nil }
            }
            for name in names where !specs.contains(where: { $0.caseInsensitiveCompare(name) == .orderedSame }) { specs.append(name) }
        }
        return specs.compactMap { ruleBlockedAppLocked($0) }
    }

    static func ruleBlockedApp(_ spec: String) -> BlockedApp? {
        if spec.contains("."), !spec.contains(" ") { return BlockedApp(bundleID: spec, displayName: spec) }
        guard spec.count >= 3 else { return nil }
        return BlockedApp(nameContains: spec, displayName: spec)
    }

    /// Looks at every app and website the rules name and works out which are blocked at this moment.
    /// Does not change anything, so it is safe to call from `computeStatus`.
    func ruleEnforcementLocked(status: EngineStatus? = nil, scheduleRunning: Bool? = nil) -> RuleEnforcement {
        var result = RuleEnforcement()
        let lines = liveRuleLinesLocked()
        guard !lines.isEmpty else { return result }
        let rules = RuleParser.parsedRules(lines)
        guard !rules.isEmpty else { return result }

        let running: Bool
        if let scheduleRunning = scheduleRunning { running = scheduleRunning }
        else if let status = status { running = status.scheduleEndsIn != nil }
        else { running = computeStatus().scheduleEndsIn != nil }

        let now = clock.now()
        let verdicts = state.ruleVerdicts ?? [:]
        let seen = state.ruleCheckSeen ?? [:]
        // `check gaming` with no app named covers every installed app the rules were told about.
        var targets: [(target: RuleTarget, aliases: [String], noGrace: Bool)] =
            RuleEngine.mentionedTargets(rules).map { ($0, [], false) }
        if rules.contains(where: { $0.action == .check && $0.targets == nil && !$0.downloads }) {
            for app in state.ruleInstalled ?? [] {
                let already = targets.contains { if case .app(let s) = $0.target { return s.lowercased() == app.bundleID.lowercased() }; return false }
                if !already { targets.append((.app(app.bundleID), [app.name], true)) }
            }
        }
        // A `check` with no app named only holds unjudged apps while the AI can't be asked (no key or local
        // model, or it isn't answering). macOS's own apps and Ollama stay open so the AI can be brought back.
        let aiGone = ruleAIDown || aiCredentialLocked() == nil
        let holdable = Set((state.ruleInstalled ?? []).filter { Self.mayHoldUnchecked($0) }.map { $0.bundleID.lowercased() })
        for entry in targets {
            let target = entry.target
            let ctx = ruleContextLocked(target: target, aliases: entry.aliases, running: running)
            let outcome = RuleEngine.evaluate(rules, ctx)
            var blocked = outcome.decision == .block
            var why = outcome.decidingRule.map { Self.plainRule($0) } ?? "A rule blocks it."
            var ruleText = outcome.decidingRule
            if !blocked, outcome.decision != .allow, !outcome.checks.isEmpty, case .app(let spec) = target {
                result.needs.append((spec, outcome.checks))
                let key = ruleCheckKey(spec, outcome.checks)
                if let verdict = verdicts[key] {
                    blocked = verdict.blocked
                    why = "The AI judged it to be about \(outcome.checks.joined(separator: ", ")): \(verdict.reason)"
                } else if !entry.noGrace || (aiGone && holdable.contains(spec.lowercased())),
                          let first = seen[key], now.timeIntervalSince(first) > Self.ruleCheckGraceSeconds {
                    blocked = true      // the AI couldn't be reached in time: blocked until it answers
                    why = "The AI couldn't be reached in time to judge it, so it stays blocked until it answers."
                }
                if blocked { ruleText = "check " + outcome.checks.joined(separator: ", ") }
            }
            if blocked { result.reasons.append(BlockReason(name: Self.targetName(target), why: why, rule: ruleText)) }
            guard blocked else { continue }
            switch target {
            case .app(let spec):
                if let app = ruleBlockedAppLocked(spec) { result.apps.append(app); result.names.append(spec) }
            case .script(let text):
                result.apps.append(BlockedApp(scriptContains: text, displayName: text + " (command)"))
                result.names.append("script " + text)
            case .site(let domain):
                result.domains.append(domain)
                result.names.append(domain)
            }
        }
        return result
    }

    func ruleBlockedNamesLocked(scheduleRunning: Bool) -> [String] {
        ruleEnforcementLocked(scheduleRunning: scheduleRunning).names
    }

    /// Whether a `lock ...` rule is holding the Mac locked right now, and for how much longer.
    func ruleLockLocked() -> (active: Bool, remaining: TimeInterval, names: [String]) {
        let all = RuleParser.parsedRules(liveRuleLinesLocked())
        let rules = all.filter { $0.isLock }
        guard !rules.isEmpty, state.bypassRemaining <= 0 else { return (false, 0, []) }
        let now = clock.now()
        var remaining: TimeInterval = 0
        var names: [String] = []
        let base = floor(now.timeIntervalSince1970 / 60) * 60
        for rule in rules {
            guard let when = rule.when else { continue }
            var ctx = RuleContext(target: .app("lock"), now: now, calendar: pinnedCalendarLocked())
            guard lockMatchesLocked(when, ctx, all) else { continue }
            var ends: TimeInterval = 7 * 24 * 3600
            for step in 1...(7 * 24 * 60) {
                ctx.now = Date(timeIntervalSince1970: base + Double(step) * 60)
                if !lockMatchesLocked(when, ctx, all) { ends = base + Double(step) * 60 - now.timeIntervalSince1970; break }
            }
            remaining = max(remaining, ends)
            names.append(rule.text)
        }
        return (!names.isEmpty, remaining, names)
    }

    /// A lock's condition, with `downtime` worked out for the moment being asked about.
    private func lockMatchesLocked(_ when: RuleCondition, _ ctx: RuleContext, _ all: [ParsedRule]) -> Bool {
        var context = ctx
        context.downtimeActive = RuleEngine.downtimeActive(all, ctx) || state.schedules.contains { $0.isActive(at: ctx.now) }
        return RuleEngine.matches(when, context)
    }

    /// Quiet hours (`quiet 23:00-07:00 daily` lines): are any in effect right now, what do they do, and for how long.
    /// A line is only looked at if it is on the live list, so a removal that is still waiting changes nothing yet.
    func quietHoursLocked() -> (active: Bool, blocksLoosening: Bool, pausesDelays: Bool, remaining: TimeInterval) {
        let lines = liveRuleLinesLocked()
        guard lines.contains(where: { let l = $0.trimmingCharacters(in: .whitespaces).lowercased(); return l.hasPrefix("quiet") || l.hasPrefix("lock") }) else {
            return (false, false, false, 0)
        }
        let all = RuleParser.parsedRules(lines)
        let rules = all.filter { $0.quiet != nil }
        guard !rules.isEmpty else { return (false, false, false, 0) }
        let now = clock.now()
        let calendar = pinnedCalendarLocked()
        let base = floor(now.timeIntervalSince1970 / 60) * 60
        var active = false, blocks = false, pauses = false
        var remaining: TimeInterval = 0
        for rule in rules {
            guard let when = rule.when, let spec = rule.quiet else { continue }
            var ctx = RuleContext(target: .app("quiet"), now: now, calendar: calendar)
            guard lockMatchesLocked(when, ctx, all) else { continue }
            active = true
            blocks = blocks || spec.blocksLoosening
            pauses = pauses || spec.pausesDelays
            var ends: TimeInterval = 7 * 24 * 3600
            for step in 1...(7 * 24 * 60) {
                ctx.now = Date(timeIntervalSince1970: base + Double(step) * 60)
                if !lockMatchesLocked(when, ctx, all) { ends = base + Double(step) * 60 - now.timeIntervalSince1970; break }
            }
            remaining = max(remaining, ends)
        }
        return (active, blocks, pauses, remaining)
    }

    /// For the status the app shows: are there quiet-hours lines at all, and what do they do.
    func quietSettingsLocked() -> CurfewSettings {
        let rules = RuleParser.parsedRules(liveRuleLinesLocked()).filter { $0.quiet != nil }
        guard !rules.isEmpty else { return CurfewSettings() }
        var settings = CurfewSettings(enabled: true)
        settings.blocksLoosening = rules.contains { $0.quiet?.blocksLoosening == true }
        settings.pausesDelays = rules.contains { $0.quiet?.pausesDelays == true }
        return settings
    }

    /// Drops timed lines (`... when until 2026-12-10T20:30`) once they have run out, and `trial` lines once their
    /// trial is over (a restricting trial line stays on the list, paused, so it can be switched back on).
    func pruneExpiredRulesLocked() {
        guard var settings = state.rules, !settings.lines.isEmpty else { return }
        let lowered = settings.lines.map { $0.lowercased() }
        let hasUntil = lowered.contains { $0.contains("until") }
        let hasTrial = lowered.contains { $0.contains("trial") } || !(state.trialStarts ?? [:]).isEmpty
        guard hasUntil || hasTrial else { return }
        let now = clock.now()
        let defs = RuleParser.buildDefs(settings.lines)
        let groups = RuleParser.groupTable(settings.lines)

        var starts = state.trialStarts ?? [:]
        let startsBefore = starts
        for line in settings.lines where starts[line] == nil && RuleParser.trialMinutes(ofLine: line) != nil {
            starts[line] = now                      // the trial begins the first time the line is seen
        }
        var endedTrials: [String] = []
        let kept = settings.lines.filter { line in
            if let minutes = RuleParser.trialMinutes(ofLine: line), let start = starts[line],
               now >= start.addingTimeInterval(TimeInterval(minutes * 60)) {
                endedTrials.append(line)
                return false
            }
            guard case .rule(let rule) = RuleParser.parseLine(RuleParser.expandGroups(line, table: groups), defs: defs),
                  let when = rule.when else { return true }
            return !RuleParser.isExpired(when, now: now)
        }
        let keptSet = Set(kept)
        starts = starts.filter { keptSet.contains($0.key) }
        var changed = starts != startsBefore
        if kept.count != settings.lines.count {
            for line in endedTrials {
                if case .restricting = RuleChange.kind(of: RuleParser.expandGroups(line, table: groups), defs: defs).0,
                   !settings.ghosts.contains(line) {
                    settings.ghosts.append(line)
                }
                addEventLocked("trialEnded", line)
            }
            settings.lines = kept
            state.rules = settings
            changed = true
        }
        if changed {
            state.trialStarts = starts.isEmpty ? nil : starts
            persistLocked(force: false)
        }
    }

    /// The rule lines that count right now: `trial` lines whose trial is over are left out.
    func liveRuleLinesLocked() -> [String] {
        let lines = state.rules?.lines ?? []
        guard let starts = state.trialStarts, !starts.isEmpty else { return lines }
        let now = clock.now()
        return lines.filter { line in
            guard let start = starts[line], let minutes = RuleParser.trialMinutes(ofLine: line) else { return true }
            return now < start.addingTimeInterval(TimeInterval(minutes * 60))
        }
    }

    /// A timer or a schedule is running (the same as `isLocked`, without building a status, so it is safe inside one).
    func lockRunningLocked() -> Bool {
        if state.timer != nil { return true }
        if ruleLockLocked().active { return true }
        guard state.bypassRemaining <= 0 else { return false }
        let now = clock.now()
        return state.schedules.contains { $0.secondsUntilEnd(at: now) != nil }
    }

    /// The categories the `... on downloads` rules ask the download guard to watch for right now.
    func downloadCategoriesFromRulesLocked(running: Bool) -> [String] {
        let rules = RuleParser.parsedRules(liveRuleLinesLocked()).filter { $0.downloads }
        guard !rules.isEmpty else { return [] }
        var ctx = RuleContext(target: .app("downloads"), now: clock.now(), calendar: pinnedCalendarLocked(), downtimeActive: running)
        ctx.lockActive = lockRunningLocked()
        ctx.focusSessions = runningSessionsLocked()
            applyEnvironmentLocked(&ctx)
        func applies(_ rule: ParsedRule) -> Bool { rule.when.map { RuleEngine.matches($0, ctx) } ?? true }
        let excused = Set(rules.filter { $0.action == .uncheck && applies($0) }.flatMap { $0.categories.map { $0.lowercased() } })
        var result: [String] = []
        for rule in rules where rule.action == .check && applies(rule) {
            for category in rule.categories where !excused.contains(category.lowercased())
                && !result.contains(where: { $0.lowercased() == category.lowercased() }) {
                result.append(category)
            }
        }
        return result
    }

    /// Is there a `check` line that names no app (so the daemon has to know what is installed)?
    public func ruleWantsInventory() -> Bool {
        withLock {
            RuleParser.parsedRules(liveRuleLinesLocked()).contains { $0.action == .check && $0.targets == nil && !$0.downloads }
        }
    }

    public func ruleRegisterInstalled(_ apps: [InstalledApp]) {
        withLock {
            guard !apps.isEmpty, state.ruleInstalled != apps else { return }
            state.ruleInstalled = apps
            persistLocked(force: false)
        }
    }

    // MARK: AI checks (worker side)

    /// Apps that still need the AI's opinion on a rule's categories. The grace window starts the first time one is asked for.
    public func ruleCheckJobs(limit: Int) -> [RuleCheckJob] {
        withLock {
            advanceLocked()
            let credential = aiCredentialLocked()
            let enforcement = ruleEnforcementLocked()
            var jobs: [RuleCheckJob] = []
            var seen = state.ruleCheckSeen ?? [:]
            let verdicts = state.ruleVerdicts ?? [:]
            for need in enforcement.needs {
                let checkKey = ruleCheckKey(need.spec, need.categories)
                if seen[checkKey] == nil { seen[checkKey] = clock.now() }
                // the grace window starts even with no AI set up, so removing the key doesn't stop the check
                guard let key = credential, verdicts[checkKey] == nil else { continue }
                let list = need.categories.joined(separator: "; ")
                let criteria = "Block this app only if it is mainly about, or mainly used for, any of these: \(list). Allow it otherwise."
                jobs.append(RuleCheckJob(key: checkKey, spec: need.spec, categories: need.categories, criteria: criteria, apiKey: key))
                if jobs.count >= limit { continue }
            }
            state.ruleCheckSeen = seen
            return jobs
        }
    }

    /// The worker says whether the AI answered. While it doesn't, unjudged apps are held (see above).
    public func ruleAI(reachable: Bool) {
        withLock { ruleAIDown = !reachable }
    }

    static func mayHoldUnchecked(_ app: InstalledApp) -> Bool {
        let id = app.bundleID.lowercased()
        return !app.isSystem && !BlockMatcher.protectedBundleIDs.contains(id)
            && !id.contains("ollama") && !app.name.lowercased().contains("ollama")
    }

    public func ruleRecord(key: String, blocked: Bool, reason: String) {
        withLock {
            var verdicts = state.ruleVerdicts ?? [:]
            verdicts[key] = RuleVerdict(blocked: blocked, reason: reason, at: clock.now())
            if verdicts.count > 400 {
                let oldest = verdicts.sorted { $0.value.at < $1.value.at }.prefix(verdicts.count - 400)
                for (k, _) in oldest { verdicts[k] = nil }
            }
            state.ruleVerdicts = verdicts
            if blocked { addEventLocked("ruleCheckBlocked", reason) }
            persistLocked(force: false)
        }
    }

    // MARK: Changing the rules

    /// Add / remove rule lines. Stricter edits are instant; looser ones wait the Rules delay (or the line's own
    /// longer `delay`) and can't be started during curfew.
    @discardableResult
    public func updateRules(_ update: RulesUpdate) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            rollUsageLocked()
            var rules = state.rules ?? RulesSettings()
            var queued = state.queued ?? []
            var toQueue: [(PendingAction, TimeInterval)] = []
            func clean(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

            let adds = (update.add ?? []).map(clean).filter { !$0.isEmpty }
            let removes = (update.remove ?? []).map(clean).filter { !$0.isEmpty }
            let deletes = (update.deleteGhosts ?? []).map(clean)

            // Check every new line reads properly before anything changes.
            let defs = RuleParser.buildDefs(rules.lines + adds)
            let groups = RuleParser.groupTable(rules.lines + adds)
            for line in adds {
                if case .invalid(let message) = RuleChange.kind(of: RuleParser.expandGroups(line, table: groups), defs: defs).0 { throw EngineError.badRule(message) }
            }
            if rules.lines.count + adds.count > Self.maxRuleLines { throw EngineError.badRule("That is too many rules (the limit is \(Self.maxRuleLines)).") }

            // Lines with `friction` need a reason before they can be loosened.
            let neededReasons = RuleChange.reasonsNeeded(add: adds, remove: removes, existing: rules.lines, ghosts: rules.ghosts)
            var givenReasons: [String: String] = [:]
            for line in neededReasons {
                let reason = (update.reasons?[line] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                if reason.count < RuleChange.minReasonLength {
                    throw EngineError.badRule("\"\(line)\" has friction: say why you want to loosen it (at least \(RuleChange.minReasonLength) characters).")
                }
                givenReasons[line] = reason
            }
            // The first ask only starts the cool-off; the second, 60 seconds or more later, goes through.
            if !neededReasons.isEmpty {
                let now = clock.now()
                var asks = (state.frictionAsks ?? [:]).filter { now.timeIntervalSince($0.value) <= RuleChange.frictionWindow }
                var wait: TimeInterval = 0
                for line in neededReasons {
                    if let asked = asks[line] {
                        wait = max(wait, RuleChange.frictionCooldown - now.timeIntervalSince(asked))
                    } else {
                        asks[line] = now
                        wait = RuleChange.frictionCooldown
                    }
                }
                if wait > 0 {
                    state.frictionAsks = asks
                    persistLocked(force: true)
                    throw EngineError.frictionWait(Int(wait.rounded(.up)))
                }
                for line in neededReasons { asks.removeValue(forKey: line) }
                state.frictionAsks = asks
            }

            // Removals are judged against the rules as they are now.
            let before = rules.lines
            for line in adds {
                if rules.lines.contains(line) {
                    // Already there: putting it back cancels its waiting removal.
                    queued.removeAll { if case .removeRuleLine(let text) = $0.action { return text == line }; return false }
                    continue
                }
                if let ghost = rules.ghosts.firstIndex(of: line) {
                    rules.ghosts.remove(at: ghost)
                    rules.lines.append(line)            // switching a paused rule back on only restricts
                    continue
                }
                if RuleChange.addWaits(line, existing: rules.lines) {
                    if curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
                    toQueue.append((.addRuleLine(line), RuleChange.ownDelay(line, existing: before)))
                } else {
                    rules.lines.append(line)
                }
            }
            for line in removes {
                guard let index = rules.lines.firstIndex(of: line) else { continue }
                if RuleChange.removeWaits(line, existing: before) {
                    if curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
                    toQueue.append((.removeRuleLine(line), RuleChange.ownDelay(line, existing: before)))
                } else {
                    rules.lines.remove(at: index)
                }
            }
            for line in deletes { rules.ghosts.removeAll { $0 == line } }

            state.rules = rules
            state.queued = queued
            recordRuleHistoryLocked(before: before, source: "you")
            for (action, own) in toQueue {
                enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()), minimumWait: own)
            }
            for (line, reason) in givenReasons.sorted(by: { $0.key < $1.key }) {
                addEventLocked("reason", "\(reason)  [\(line)]")
            }
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }
}

extension AppUsage {
    /// Minutes today for the app a rule calls `spec` (a bundle ID, or a name that matches).
    public static func minutes(for spec: String, in usage: [AppUsage]) -> Double {
        usage.filter { LockEngine.spec(spec, matches: $0.key, name: $0.name) }.reduce(0) { $0 + $1.minutes }
    }
}


// MARK: - Covers

/// One barrier the app should draw right now.
public struct CoverView: Codable, Equatable {
    public var app: String           // bundle ID or name, as written in the rule
    public var spec: CoverSpec

    public init(app: String, spec: CoverSpec) {
        self.app = app
        self.spec = spec
    }
}

extension LockEngine {
    /// The covers whose `when` is true right now. (Adding one is stricter and instant; removing one waits the Rules delay.)
    func coversLocked(running: Bool) -> [CoverView] {
        let rules = RuleParser.parsedRules(liveRuleLinesLocked()).filter { $0.cover != nil }
        guard !rules.isEmpty else { return [] }
        let now = clock.now()
        var result: [CoverView] = []
        for rule in rules {
            guard case .app(let app)? = rule.targets?.first, let spec = rule.cover else { continue }
            var ctx = RuleContext(target: .app(app), now: now, calendar: pinnedCalendarLocked(), downtimeActive: running)
            ctx.lockActive = lockRunningLocked()
            ctx.focusSessions = runningSessionsLocked()
            applyEnvironmentLocked(&ctx)
            if let when = rule.when, !RuleEngine.matches(when, ctx) { continue }
            let view = CoverView(app: app, spec: spec)
            if !result.contains(view) { result.append(view) }
        }
        return result
    }
}


// MARK: - Context, the block log, strikes

extension LockEngine {
    static let blockLogCap = 1000
    /// The same app isn't written to the log twice within this many seconds.
    static let blockLogGap: TimeInterval = 20

    /// Everything a rule may ask about one app or website right now.
    func ruleContextLocked(target: RuleTarget, aliases: [String] = [], running: Bool) -> RuleContext {
        var ctx = RuleContext(target: target, now: clock.now(), calendar: pinnedCalendarLocked(), downtimeActive: running,
                              usageMinutes: { [unowned self] in self.usageMinutesLocked(for: $0) })
        ctx.aliases = aliases
        ctx.lockActive = lockRunningLocked()
        ctx.focusSessions = runningSessionsLocked()
        applyEnvironmentLocked(&ctx)
        if case .app(let spec) = target {
            let key = spec.lowercased()
            if (state.intentSessions ?? []).contains(where: { $0.spec.lowercased() == key && $0.endsAt > ctx.now }) { ctx.intentOpen = true }
            ctx.strikeCount = { [unowned self] minutes in self.strikesLocked(for: spec, withinMinutes: minutes) }
        }
        return ctx
    }

    func strikesLocked(for name: String, withinMinutes minutes: Int) -> Int {
        let since = clock.now().addingTimeInterval(-TimeInterval(minutes * 60))
        let key = name.lowercased()
        return (state.blockLog ?? []).filter { $0.countsAsStrike && $0.at >= since && $0.name.lowercased() == key }.count
    }

    static func targetName(_ target: RuleTarget) -> String {
        switch target {
        case .app(let name): return name
        case .site(let domain): return domain
        case .script(let text): return text + " (command)"
        }
    }

    /// A rule line in plain words (or the line itself if it can't be read).
    static func plainRule(_ text: String) -> String {
        if case .rule(let rule) = RuleParser.parseLine(text) { return RuleText.describe(rule) }
        return text
    }

    struct BlockExplanation {
        var why: String
        var rule: String?
        var countsAsStrike = true
        var intent = false
    }

    /// Why an app that was just stopped was stopped. `name` is what the enforcer calls it.
    func explainBlockLocked(name: String) -> BlockExplanation {
        let target: RuleTarget = name.hasSuffix(" (command)") ? .script(String(name.dropLast(10))) : .app(name)
        let rules = RuleParser.parsedRules(liveRuleLinesLocked())
        let running = computeStatus().scheduleEndsIn != nil
        let ctx = ruleContextLocked(target: target, running: running)
        let outcome = RuleEngine.evaluate(rules, ctx)
        if outcome.decision == .block, let text = outcome.decidingRule {
            var result = BlockExplanation(why: Self.plainRule(text), rule: text)
            if case .rule(let parsed) = RuleParser.parseLine(text), let when = parsed.when, when.usesStrikes { result.countsAsStrike = false }
            result.intent = outcome.intent
            return result
        }
        if outcome.decision != .allow, !outcome.checks.isEmpty, case .app(let spec) = target {
            let verdict = state.ruleVerdicts?[ruleCheckKey(spec, outcome.checks)]
            return BlockExplanation(why: verdict.map { "The AI judged it to be about \(outcome.checks.joined(separator: ", ")): \($0.reason)" }
                                        ?? "The AI hasn't been able to judge it yet, so it stays blocked until it answers.",
                                    rule: "check " + outcome.checks.joined(separator: ", "))
        }
        if state.blockedApps.contains(where: { $0.displayName.caseInsensitiveCompare(name) == .orderedSame }) {
            return BlockExplanation(why: "It is on your block list, and a lock is running (or its own time window is open).")
        }
        if let record = state.aiApps?.values.first(where: { $0.app.name.caseInsensitiveCompare(name) == .orderedSame || $0.app.bundleID.caseInsensitiveCompare(name) == .orderedSame }),
           let verdict = record.verdict, verdict.blocked {
            return BlockExplanation(why: "The AI app filter blocked it: \(verdict.reason)")
        }
        return BlockExplanation(why: "Focus Filter Suite blocked it.")
    }

    /// The enforcer calls this when it closes something. Writes the "why" log and feeds `strikes`; for an `intent`
    /// app it also queues the "what are you here for?" question.
    public func recordBlockAttempt(name: String) {
        withLock {
            advanceLocked()
            let now = clock.now()
            let explanation = explainBlockLocked(name: name)

            if explanation.intent {
                let key = name.lowercased()
                var sessions = state.intentSessions ?? []
                let expired = sessions.contains { $0.spec.lowercased() == key && $0.endsAt <= now }
                sessions.removeAll { $0.spec.lowercased() == key && $0.endsAt <= now }
                state.intentSessions = sessions
                var prompts = state.intentPrompts ?? []
                if let index = prompts.firstIndex(where: { $0.spec.lowercased() == key }) {
                    prompts[index].at = now
                    prompts[index].expired = prompts[index].expired || expired
                } else {
                    prompts.append(IntentPrompt(spec: name, at: now, expired: expired))
                }
                state.intentPrompts = prompts
            }

            var log = state.blockLog ?? []
            if let last = log.last(where: { $0.name.caseInsensitiveCompare(name) == .orderedSame }),
               now.timeIntervalSince(last.at) < Self.blockLogGap {
                persistLocked(force: false)
                return
            }
            var counts = state.blockedDays ?? [:]
            counts[usageDayKey(now), default: 0] += 1
            for key in counts.keys.sorted().dropLast(14) { counts.removeValue(forKey: key) }
            state.blockedDays = counts
            log.append(BlockRecord(at: now, name: name, why: explanation.why, rule: explanation.rule,
                                   countsAsStrike: explanation.countsAsStrike))
            let oldest = now.addingTimeInterval(-26 * 3600)            // `strikes` looks back at most 24 hours
            log.removeAll { $0.at < oldest }
            if log.count > Self.blockLogCap { log.removeFirst(log.count - Self.blockLogCap) }
            state.blockLog = log
            persistLocked(force: false)
        }
    }

    /// What is blocked now and the last 50 stops.
    public func blockLogView() -> BlockLogView {
        withLock {
            advanceLocked()
            let status = computeStatus()
            var now = ruleEnforcementLocked(status: status).reasons
            let listed = ItemSchedules.appsToBlock(state.blockedApps, windows: state.itemWindows ?? [], locked: status.isLocked, at: clock.now())
            for app in listed where !now.contains(where: { $0.name.caseInsensitiveCompare(app.displayName) == .orderedSame }) {
                now.append(BlockReason(name: app.displayName,
                                       why: status.isLocked ? "It is on your block list, and a lock is running." : "Its own time window on the block list is open."))
            }
            return BlockLogView(now: now, recent: Array((state.blockLog ?? []).suffix(50).reversed()))
        }
    }

    // MARK: Intent sessions

    /// Apps waiting to be asked about, and the sessions that are open.
    public func intentView() -> IntentView {
        withLock {
            advanceLocked()
            let now = clock.now()
            let prompts = (state.intentPrompts ?? []).filter { now.timeIntervalSince($0.at) < 120 }
            if prompts.count != (state.intentPrompts ?? []).count { state.intentPrompts = prompts }
            return IntentView(prompts: prompts, sessions: (state.intentSessions ?? []).filter { $0.endsAt > now })
        }
    }

    /// The answer to "what are you here for?": opens a session for the app. Needs an `intent` rule that names it.
    public func startIntent(spec: String, purpose: String, minutes: Int) throws {
        try withLock {
            advanceLocked()
            guard (1...120).contains(minutes) else { throw EngineError.badRule("A session is between 1 and 120 minutes.") }
            let key = spec.lowercased()
            let rules = RuleParser.parsedRules(liveRuleLinesLocked())
            let named = rules.contains { rule in
                rule.isIntent && (rule.targets ?? []).contains { if case .app(let name) = $0 { return name.lowercased() == key }; return false }
            }
            guard named else { throw EngineError.badRule("There is no `intent` rule for \(spec).") }
            let now = clock.now()
            // Only an answer to a question FocusLock asked (it asks when it has just closed the app).
            guard (state.intentPrompts ?? []).contains(where: { $0.spec.lowercased() == key && now.timeIntervalSince($0.at) < 120 }) else {
                throw EngineError.badRule("Open \(spec) first: Focus Filter Suite asks what it is for when it closes it.")
            }
            var sessions = (state.intentSessions ?? []).filter { $0.spec.lowercased() != key && $0.endsAt > now }
            sessions.append(IntentSession(spec: spec, endsAt: now.addingTimeInterval(TimeInterval(minutes * 60))))
            state.intentSessions = sessions
            state.intentPrompts = (state.intentPrompts ?? []).filter { $0.spec.lowercased() != key }
            let reason = IntentChoices.purposes.contains(purpose) ? purpose : "Something else"
            addEventLocked("intent", "\(spec.replacingOccurrences(of: "|", with: "/"))|\(reason)|\(minutes)")
            persistLocked(force: true)
        }
    }

    // MARK: Protect

    /// The apps named by `protect` lines that are on right now.
    func protectedSpecsLocked() -> [String] {
        RuleEngine.protectedSpecs(RuleParser.parsedRules(liveRuleLinesLocked()))
    }

    /// The daemon says which app bundles it has made immutable, so it can undo them if the line goes away.
    public func recordProtectedPaths(_ paths: [String]) {
        withLock {
            let sorted = paths.sorted()
            guard (state.protectedPaths ?? []) != sorted else { return }
            state.protectedPaths = sorted.isEmpty ? nil : sorted
            persistLocked(force: false)
        }
    }
}
