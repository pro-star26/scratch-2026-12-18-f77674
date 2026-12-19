import Foundation

/// A heads-up shown before something starts or ends.
public struct RuleWarning: Equatable {
    public var key: String
    public var title: String
    public var message: String
}

/// SUITE-SPEC.md §10: before a lock, limit, downtime or session starts or ends, a warning at 10 m and at 1 m, worded the
/// same on every tool: "Locks in 10 m", "Downtime in 1 m", "Limit for reddit.com reached in 1 m". Each `key` is the
/// same all day for the same warning and lead, so the app shows each one once.
public enum RuleWarnings {
    /// The two lead times, in minutes, on every tool.
    public static let leads = [10, 1]

    // MARK: Words (the same on all three tools)

    static func m(_ minutes: Int) -> String { SuiteFormat.minutes(minutes) }
    public static func locks(in minutes: Int) -> String { "Locks in \(m(minutes))" }
    public static func unlocks(in minutes: Int) -> String { "Unlocks in \(m(minutes))" }
    public static func downtime(in minutes: Int) -> String { "Downtime in \(m(minutes))" }
    public static func downtimeEnds(in minutes: Int) -> String { "Downtime ends in \(m(minutes))" }
    public static func limit(_ name: String, in minutes: Int) -> String { "Limit for \(name) reached in \(m(minutes))" }
    public static func session(_ name: String, startsIn minutes: Int) -> String { "Session \(name) starts in \(m(minutes))" }
    public static func session(_ name: String, endsIn minutes: Int) -> String { "Session \(name) ends in \(m(minutes))" }
    public static func noLoosening(in minutes: Int) -> String { "No loosening in \(m(minutes))" }
    public static func blocked(_ names: String, in minutes: Int) -> String { "\(names) blocked in \(m(minutes))" }

    /// The lead a warning `minutes` away falls under: 1 at a minute or less, else 10 (nil when further than 10).
    static func bucket(_ minutes: Int) -> Int? {
        guard minutes > 0, let longest = leads.max(), minutes <= longest else { return nil }
        return leads.sorted().first { $0 >= minutes }
    }

    /// Limits about to be reached: 10 and 1 minutes before (by today's use so far).
    public static func upcoming(lines: [String], usage: (String) -> Double, now: Date, downtimeActive: Bool, lockActive: Bool,
                                calendar: Calendar = .current) -> [RuleWarning] {
        let defs = RuleParser.buildDefs(lines)
        let table = RuleParser.groupTable(lines)
        let day = WeeklyReport.dayKey(now, calendar: calendar)
        var out: [RuleWarning] = []

        for line in lines {
            guard case .rule(let rule) = RuleParser.parseLine(RuleParser.expandGroups(line, table: table), defs: defs) else { continue }
            guard rule.isLimit, let allowed = rule.limitMinutes else { continue }
            let names: [String] = (rule.targets ?? []).compactMap { if case .app(let n) = $0 { return n }; return nil }
            guard !names.isEmpty else { continue }
            // `when weekdays` and the like sit in front of the usage part
            if case .all(let parts)? = rule.when, parts.count == 2 {
                var ctx = RuleContext(target: .app(names[0]), now: now, calendar: calendar, downtimeActive: downtimeActive)
                ctx.lockActive = lockActive
                if !RuleEngine.matches(parts[0], ctx) { continue }
            }
            let used = names.reduce(0.0) { $0 + usage($1) }
            let left = Double(allowed) - used
            guard left > 0, let lead = bucket(Int(left.rounded(.up))) else { continue }
            let label = names.joined(separator: " + ")
            out.append(RuleWarning(
                key: "limit:\(day):\(line):\(lead)",
                title: limit(label, in: Int(left.rounded(.up))),
                message: "Today's limit is \(SuiteFormat.minutes(allowed)). After that \(label) is closed until tomorrow."))
        }
        return out
    }

    /// Things that start or end by the clock: lock lines, `no loosening` (quiet) lines, downtime, blocks with a time
    /// window, and the older schedules. A lock running on a timer warns before it ends (`lockEndsAt`). Usage, Wi-Fi and
    /// place conditions don't change with time, so they can't be warned about.
    public static func upcomingStarts(lines: [String], schedules: [Schedule], now: Date, leads: [Int] = RuleWarnings.leads,
                                      lockEndsAt: Date? = nil, calendar: Calendar = .current) -> [RuleWarning] {
        let sorted = Array(Set(leads.filter { $0 > 0 })).sorted()
        guard let longest = sorted.last else { return [] }
        let defs = RuleParser.buildDefs(lines)
        let table = RuleParser.groupTable(lines)
        let day = WeeklyReport.dayKey(now, calendar: calendar)
        var out: [RuleWarning] = []

        /// Whole minutes until `active` changes, and whether it starts (false = it ends); nil when not within the longest lead.
        func change(_ active: (Date) -> Bool) -> (minutes: Int, starts: Bool)? {
            let nowActive = active(now)
            for minutes in 1...longest where active(now.addingTimeInterval(TimeInterval(minutes * 60))) != nowActive {
                return (minutes, !nowActive)
            }
            return nil
        }
        func lead(_ minutes: Int) -> Int { sorted.first(where: { $0 >= minutes }) ?? longest }
        func add(_ line: String, _ change: (minutes: Int, starts: Bool), _ title: String, _ message: String) {
            out.append(RuleWarning(key: "\(change.starts ? "start" : "end"):\(day):\(line):\(lead(change.minutes))", title: title, message: message))
        }

        let allRules = RuleParser.parsedRules(lines)
        func downtimeAt(_ at: Date) -> Bool {
            var ctx = RuleContext(target: .app("downtime"), now: at, calendar: calendar)
            ctx.now = at
            return RuleEngine.downtimeActive(allRules, ctx) || schedules.contains { $0.isActive(at: at) }
        }

        for line in lines {
            guard case .rule(let rule) = RuleParser.parseLine(RuleParser.expandGroups(line, table: table), defs: defs),
                  let when = rule.when, rule.session == nil else { continue }

            if rule.isLock {
                var ctx = RuleContext(target: .app("lock"), now: now, calendar: calendar)
                if let c = change({ ctx.now = $0; ctx.downtimeActive = downtimeAt($0); return RuleEngine.matches(when, ctx) }) {
                    add(line, c, c.starts ? locks(in: c.minutes) : unlocks(in: c.minutes),
                        c.starts ? "Save your work: the Mac locks then. `\(line)`" : "`\(line)`")
                }
            } else if rule.quiet != nil {
                var ctx = RuleContext(target: .app("quiet"), now: now, calendar: calendar)
                if let c = change({ ctx.now = $0; ctx.downtimeActive = downtimeAt($0); return RuleEngine.matches(when, ctx) }), c.starts {
                    add(line, c, noLoosening(in: c.minutes), "Anything that loosens has to be started before then. `\(line)`")
                }
            } else if rule.action == .downtime {
                var ctx = RuleContext(target: .app("downtime"), now: now, calendar: calendar)
                if let c = change({ ctx.now = $0; return RuleEngine.matches(when, ctx) }) {
                    add(line, c, c.starts ? Self.downtime(in: c.minutes) : downtimeEnds(in: c.minutes),
                        c.starts ? "Apps and sites that are blocked during downtime will close. `\(line)`" : "`\(line)`")
                }
            } else if rule.action == .block, rule.cover == nil, !rule.downloads, rule.goalMinutes == nil, !rule.isProtect,
                      !rule.isLimit, let target = rule.targets?.first {
                var ctx = RuleContext(target: target, now: now, calendar: calendar)
                if let c = change({ ctx.now = $0; return RuleEngine.matches(when, ctx) }), c.starts {
                    let names = (rule.targets ?? []).map { $0.label }.joined(separator: ", ")
                    add(line, c, blocked(names, in: c.minutes), "Save your work. `\(line)`")
                }
            }
        }

        for schedule in schedules where schedule.enabled {
            if let c = change({ schedule.isActive(at: $0) }) {
                let label = schedule.name.isEmpty ? "Downtime" : schedule.name
                out.append(RuleWarning(
                    key: "schedule:\(c.starts ? "start" : "end"):\(day):\(schedule.id.uuidString):\(lead(c.minutes))",
                    title: c.starts ? Self.downtime(in: c.minutes) : downtimeEnds(in: c.minutes),
                    message: label == "Downtime" ? "Finish what you are doing and save your work." : "\(label). Finish what you are doing and save your work."))
            }
        }

        if let ends = lockEndsAt {
            let minutes = Int((ends.timeIntervalSince(now) / 60).rounded(.up))
            if minutes > 0, minutes <= longest {
                out.append(RuleWarning(key: "lockend:\(Int(ends.timeIntervalSince1970)):\(lead(minutes))", title: unlocks(in: minutes), message: "The lock ends then."))
            }
        }
        return out
    }

    /// Sessions: before one starts by itself (`start 09:00`), before a running one ends, and before a break.
    /// `running` is each running session's end; `started` when it began (for breaks).
    public static func sessions(lines: [String], running: [String: (started: Date, ends: Date)], now: Date,
                                calendar: Calendar = .current) -> [RuleWarning] {
        let day = WeeklyReport.dayKey(now, calendar: calendar)
        var out: [RuleWarning] = []
        for rule in RuleParser.parsedRules(lines) {
            guard let spec = rule.session else { continue }
            if let run = running[spec.name] {
                let minutes = Int((run.ends.timeIntervalSince(now) / 60).rounded(.up))
                if let lead = bucket(minutes) {
                    out.append(RuleWarning(key: "session-end:\(spec.name):\(Int(run.ends.timeIntervalSince1970)):\(lead)",
                                           title: session(spec.name, endsIn: minutes), message: "Its blocks lift when it ends."))
                }
                continue
            }
            guard let minute = spec.start else { continue }
            let startOfDay = calendar.startOfDay(for: now)
            for offset in [0, 1] {
                guard let base = calendar.date(byAdding: .day, value: offset, to: startOfDay) else { continue }
                let weekday = calendar.component(.weekday, from: base) - 1
                if let days = spec.startDays, !days.contains(weekday) { continue }
                let begins = base.addingTimeInterval(TimeInterval(minute * 60))
                let minutes = Int((begins.timeIntervalSince(now) / 60).rounded(.up))
                if begins > now, let lead = bucket(minutes) {
                    out.append(RuleWarning(key: "session-start:\(day):\(spec.name):\(lead)",
                                           title: session(spec.name, startsIn: minutes), message: "It starts by itself. `\(rule.text)`"))
                }
            }
        }
        return out
    }
}
