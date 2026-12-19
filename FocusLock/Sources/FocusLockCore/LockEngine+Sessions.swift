import Foundation

// MARK: - Focus sessions and streaks (SUITE-SPEC.md §7), with the Pixel app's names and rules.
//
// Focus session: a `session NAME DURATION [strict] [block TARGETS]` line, started by hand. Starting one tightens, so it
// is instant. While it runs it blocks its targets, and `when focus NAME` is true on every other line. Ending it early is a
// loosening: it waits the Rules delay (a waiting change you can cancel). A `strict` session can't be ended early, and
// while it runs nothing that loosens can be started, like a `lock` line.
//
// Streak: a day counts as clean when no loosening went through on it. The current streak is the run of clean days up to
// today; today isn't over, so a quiet today still counts.

/// A focus session that was started (running, or finished, in the log).
public struct FocusSessionRun: Codable, Equatable {
    public var name: String
    public var startedAt: Date
    public var endsAt: Date
    public var strict: Bool
    public init(name: String, startedAt: Date, endsAt: Date, strict: Bool) {
        self.name = name; self.startedAt = startedAt; self.endsAt = endsAt; self.strict = strict
    }
}

/// One `session` line, as the app shows it.
public struct FocusSessionView: Codable, Equatable, Identifiable {
    public var name: String
    public var minutes: Int
    public var strict: Bool
    /// What it blocks, in plain words ("" = nothing by itself).
    public var blocks: String
    /// When it ends, if it is running.
    public var endsAt: Date?
    /// Ending it early is waiting out the delay.
    public var endingEarly: Bool
    public var id: String { name }
}

public struct StreakView: Codable, Equatable {
    public var current: Int
    public var best: Int
    public var cleanDays: Int
    public var totalDays: Int
    /// Focus sessions finished in the last 7 days, and their minutes.
    public var sessionsThisWeek: Int
    public var sessionMinutesThisWeek: Int
}

public enum Streaks {
    /// Same as the Pixel app's `Streaks.compute`: days are numbered (days since 1970), `first` is the first day counted.
    public static func compute(loosened: Set<Int>, first: Int, today: Int) -> (current: Int, best: Int, clean: Int, total: Int) {
        guard today >= first else { return (0, 0, 0, 0) }
        var best = 0, run = 0, clean = 0
        for day in first...today {
            if loosened.contains(day) { run = 0 } else { run += 1; clean += 1; best = max(best, run) }
        }
        return (run, best, clean, today - first + 1)
    }

    /// "2026-12-18" to a day number (days since 1970-01-01); nil if it isn't a date.
    public static func dayNumber(_ key: String) -> Int? {
        let parts = key.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        guard let date = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])) else { return nil }
        return Int((date.timeIntervalSince1970 / 86_400).rounded(.down))
    }
}

extension LockEngine {
    static let focusLogCap = 200

    /// Running sessions, name to end (for rule conditions).
    func runningSessionsLocked() -> [String: Date] {
        let now = clock.now()
        var out: [String: Date] = [:]
        for run in state.focusRuns ?? [] where run.endsAt > now { out[run.name] = max(out[run.name] ?? run.endsAt, run.endsAt) }
        return out
    }

    /// When the last strict session that is running ends (nil when none is).
    func strictSessionEndsLocked() -> Date? {
        let now = clock.now()
        return (state.focusRuns ?? []).filter { $0.strict && $0.endsAt > now }.map { $0.endsAt }.max()
    }

    /// Sessions whose time is up move to the log.
    func expireSessionsLocked() {
        guard let runs = state.focusRuns, !runs.isEmpty else { return }
        let now = clock.now()
        let done = runs.filter { $0.endsAt <= now }
        guard !done.isEmpty else { return }
        state.focusRuns = runs.filter { $0.endsAt > now }
        var log = state.focusLog ?? []
        log.append(contentsOf: done)
        if log.count > Self.focusLogCap { log.removeFirst(log.count - Self.focusLogCap) }
        state.focusLog = log
        // A session ended early by a waiting change that is now pointless.
        state.queued = state.queued?.filter { change in
            if case .endSession(let name) = change.action { return state.focusRuns?.contains { $0.name == name } ?? false }
            return true
        }
    }

    /// Runs a session from now (or keeps a longer run going).
    func startSessionLocked(_ spec: SessionSpec, from start: Date? = nil) {
        let now = clock.now()
        let key = spec.name
        let ends = (start ?? now).addingTimeInterval(TimeInterval(spec.minutes * 60))
        var runs = state.focusRuns ?? []
        if let index = runs.firstIndex(where: { $0.name == key }) {
            runs[index].endsAt = max(runs[index].endsAt, ends)
            runs[index].strict = runs[index].strict || spec.strict
        } else {
            runs.append(FocusSessionRun(name: key, startedAt: now, endsAt: ends, strict: spec.strict))
        }
        state.focusRuns = runs
        // Starting it again also forgets a waiting "end early".
        state.queued = state.queued?.filter { $0.action != .endSession(key) }
    }

    /// `session NAME DUR start 09:00 weekdays`: starts by itself once a day, for the rest of its length if the Mac
    /// was off at the start time. Starting only tightens, so it needs no wait.
    func autoStartSessionsLocked() {
        // Cheap check first: this runs on every tick.
        guard (state.rules?.lines ?? []).contains(where: { $0.lowercased().hasPrefix("session") && $0.lowercased().contains(" start ") }) else { return }
        let now = clock.now()
        let calendar = pinnedCalendarLocked()
        var started = state.sessionAutoStarts ?? [:]
        var changed = false
        for spec in sessionRulesLocked().keys {
            guard let minute = spec.start else { continue }
            // Today's start, or yesterday's if it runs over midnight.
            for dayOffset in [0, -1] {
                guard let day = calendar.date(byAdding: .day, value: dayOffset, to: calendar.startOfDay(for: now)) else { continue }
                let weekday = calendar.component(.weekday, from: day) - 1
                if let days = spec.startDays, !days.contains(weekday) { continue }
                let begins = day.addingTimeInterval(TimeInterval(minute * 60))
                let ends = begins.addingTimeInterval(TimeInterval(spec.minutes * 60))
                let key = usageDayKey(day)
                guard now >= begins, now < ends, started[spec.name] != key else { continue }
                startSessionLocked(spec, from: begins)
                started[spec.name] = key
                changed = true
                addEventLocked("focusSession", "Focus session \"\(spec.name)\" started by itself at \(SuiteFormat.time(minuteOfDay: minute))")
            }
        }
        if changed { state.sessionAutoStarts = started }
    }

    func sessionRulesLocked() -> [SessionSpec: ParsedRule] {
        var out: [SessionSpec: ParsedRule] = [:]
        for rule in RuleParser.parsedRules(liveRuleLinesLocked()) {
            if let spec = rule.session, out.keys.allSatisfy({ $0.name != spec.name }) { out[spec] = rule }
        }
        return out
    }

    func focusSessionViewsLocked() -> [FocusSessionView] {
        let running = runningSessionsLocked()
        let ending = Set((state.queued ?? []).compactMap { change -> String? in
            if case .endSession(let name) = change.action { return name }
            return nil
        })
        return sessionRulesLocked().map { spec, rule in
            FocusSessionView(name: spec.name, minutes: spec.minutes,
                             strict: (state.focusRuns ?? []).first { $0.name == spec.name && $0.endsAt > clock.now() }?.strict ?? spec.strict,
                             blocks: (rule.targets ?? []).map { $0.label }.joined(separator: ", "),
                             endsAt: running[spec.name], endingEarly: ending.contains(spec.name))
        }.sorted { $0.name < $1.name }
    }

    /// Starts the session written as `session NAME …`. Tightening, so instant. Starting one that is already running
    /// gives it its full length again from now if that is later (never shorter).
    @discardableResult
    public func startFocusSession(_ name: String) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let key = name.lowercased().trimmingCharacters(in: .whitespaces)
            guard let spec = sessionRulesLocked().keys.first(where: { $0.name == key }) else {
                throw EngineError.badRule("There is no `session \(key) …` line. Write one under Rules first, e.g. session \(key.isEmpty ? "deep" : key) 50m")
            }
            startSessionLocked(spec)
            addEventLocked("focusSession", "Started focus session \"\(key)\" for \(RuleParser.formatDuration(spec.minutes))")
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Ends a running session before its time: a loosening, so it waits the Rules delay. Refused for a strict one.
    @discardableResult
    public func endFocusSession(_ name: String) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let key = name.lowercased().trimmingCharacters(in: .whitespaces)
            guard let run = (state.focusRuns ?? []).first(where: { $0.name == key && $0.endsAt > clock.now() }) else {
                throw EngineError.badRule("Focus session \"\(key)\" isn't running.")
            }
            guard !run.strict else {
                throw EngineError.badRule("\"\(key)\" is a strict session, so it can't be ended early. It ends by itself at the time shown.")
            }
            guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
            enqueueLocked(.endSession(key), summary: ConfigDiff.summary(for: .endSession(key), in: configLocked()))
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// A loosening went through: today is no longer a clean day.
    func noteLooseningLocked() {
        let today = usageDayKey(clock.now())
        if state.streakSince == nil { state.streakSince = streakStartLocked() }
        var days = state.loosenedDays ?? []
        if days.last != today && !days.contains(today) { days.append(today) }
        if days.count > 400 { days.removeFirst(days.count - 400) }
        state.loosenedDays = days
    }

    /// The first day counted: when streaks started, or the earliest day in the history for installs from before.
    private func streakStartLocked() -> String {
        if let since = state.streakSince { return since }
        let earliest = (state.history ?? []).map { $0.at }.min() ?? clock.now()
        return usageDayKey(earliest)
    }

    func streakLocked() -> StreakView {
        let now = clock.now()
        let todayKey = usageDayKey(now)
        let first = Streaks.dayNumber(streakStartLocked()) ?? 0
        let today = Streaks.dayNumber(todayKey) ?? first
        let loosened = Set((state.loosenedDays ?? []).compactMap(Streaks.dayNumber))
        let result = Streaks.compute(loosened: loosened, first: min(first, today), today: today)
        let weekAgo = now.addingTimeInterval(-7 * 86_400)
        let recent = (state.focusLog ?? []).filter { $0.endsAt > weekAgo }
        let minutes = recent.reduce(0) { $0 + Int($1.endsAt.timeIntervalSince($1.startedAt) / 60) }
        return StreakView(current: result.current, best: result.best, cleanDays: result.clean, totalDays: result.total,
                          sessionsThisWeek: recent.count, sessionMinutesThisWeek: minutes)
    }
}
