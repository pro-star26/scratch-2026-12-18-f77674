import Foundation

/// A heads-up shown a few minutes before something starts or runs out.
public struct RuleWarning: Equatable {
    public var key: String
    public var title: String
    public var message: String
}

public enum RuleWarnings {
    /// Limits with 5 (or 1) minutes left today, and locks that start within 5 minutes. `key` is the same for the same
    /// warning all day, so the app can show each one once.
    public static func upcoming(lines: [String], usage: (String) -> Double, now: Date, downtimeActive: Bool, lockActive: Bool,
                                calendar: Calendar = .current) -> [RuleWarning] {
        let defs = RuleParser.buildDefs(lines)
        let table = RuleParser.groupTable(lines)
        let day = WeeklyReport.dayKey(now, calendar: calendar)
        var out: [RuleWarning] = []

        for line in lines {
            guard case .rule(let rule) = RuleParser.parseLine(RuleParser.expandGroups(line, table: table), defs: defs) else { continue }

            if rule.isLimit, let limit = rule.limitMinutes {
                let names: [String] = (rule.targets ?? []).compactMap { if case .app(let n) = $0 { return n }; return nil }
                guard !names.isEmpty else { continue }
                // `when weekdays` and the like sit in front of the usage part
                if case .all(let parts)? = rule.when, parts.count == 2 {
                    var ctx = RuleContext(target: .app(names[0]), now: now, calendar: calendar, downtimeActive: downtimeActive)
                    ctx.lockActive = lockActive
                    if !RuleEngine.matches(parts[0], ctx) { continue }
                }
                let used = names.reduce(0.0) { $0 + usage($1) }
                let left = Double(limit) - used
                guard left > 0, left <= 5 else { continue }
                let threshold = left <= 1 ? 1 : 5
                let label = names.joined(separator: " + ")
                out.append(RuleWarning(
                    key: "limit:\(day):\(line):\(threshold)",
                    title: "\(label): about \(Int(left.rounded(.up))) minute\(left <= 1 ? "" : "s") left",
                    message: "Today's limit is \(RuleParser.formatDuration(limit)). After that \(label) is closed until tomorrow."))
            }
        }
        return out
    }

    /// Heads-ups before something that restricts you STARTS: a lock, downtime, a block with a time window, and the older
    /// schedules. `leads` are minutes before the start (for example 15, 5, 1). One warning per lead per day: the key is
    /// the same all day, so the app shows each only once. Only things that start by the clock are covered (usage,
    /// Wi-Fi and place conditions don't change with time, so they can't be warned about).
    public static func upcomingStarts(lines: [String], schedules: [Schedule], now: Date, leads: [Int],
                                      calendar: Calendar = .current) -> [RuleWarning] {
        let sorted = Array(Set(leads.filter { $0 > 0 })).sorted()
        guard let longest = sorted.last else { return [] }
        let defs = RuleParser.buildDefs(lines)
        let table = RuleParser.groupTable(lines)
        let day = WeeklyReport.dayKey(now, calendar: calendar)
        var out: [RuleWarning] = []

        /// Whole minutes from now until `active` first becomes true (nil if it is true now or doesn't within the longest lead).
        func minutesUntilStart(_ active: (Date) -> Bool) -> Int? {
            if active(now) { return nil }
            for minutes in 1...longest where active(now.addingTimeInterval(TimeInterval(minutes * 60))) { return minutes }
            return nil
        }
        func bucket(_ minutes: Int) -> Int { sorted.first(where: { $0 >= minutes }) ?? longest }
        func plural(_ minutes: Int) -> String { "\(minutes) minute\(minutes == 1 ? "" : "s")" }

        let allRules = RuleParser.parsedRules(lines)

        for line in lines {
            guard case .rule(let rule) = RuleParser.parseLine(RuleParser.expandGroups(line, table: table), defs: defs),
                  let when = rule.when else { continue }

            if rule.isLock {
                var ctx = RuleContext(target: .app("lock"), now: now, calendar: calendar)
                if let minutes = minutesUntilStart({ ctx.now = $0; ctx.downtimeActive = RuleEngine.downtimeActive(allRules, ctx) || schedules.contains { $0.isActive(at: ctx.now) }; return RuleEngine.matches(when, ctx) }) {
                    out.append(RuleWarning(
                        key: "start:\(day):\(line):\(bucket(minutes))",
                        title: "The Mac locks in about \(plural(minutes))",
                        message: "Finish what you are doing and save your work. `\(line)`"))
                }
            } else if let spec = rule.quiet {
                var ctx = RuleContext(target: .app("quiet"), now: now, calendar: calendar)
                if let minutes = minutesUntilStart({ ctx.now = $0; ctx.downtimeActive = RuleEngine.downtimeActive(allRules, ctx) || schedules.contains { $0.isActive(at: ctx.now) }; return RuleEngine.matches(when, ctx) }) {
                    let what = spec.blocksLoosening ? "You won't be able to start anything that loosens Focus Filter Suite" : "Waiting changes will pause"
                    out.append(RuleWarning(
                        key: "start:\(day):\(line):\(bucket(minutes))",
                        title: "The loosening lock starts in about \(plural(minutes))",
                        message: what + " until they end. Do any loosening now. `\(line)`"))
                }
            } else if rule.action == .downtime {
                var ctx = RuleContext(target: .app("downtime"), now: now, calendar: calendar)
                if let minutes = minutesUntilStart({ ctx.now = $0; return RuleEngine.matches(when, ctx) }) {
                    out.append(RuleWarning(
                        key: "start:\(day):\(line):\(bucket(minutes))",
                        title: "Downtime starts in about \(plural(minutes))",
                        message: "Apps and sites that are blocked during downtime will close. `\(line)`"))
                }
            } else if rule.action == .block, rule.cover == nil, !rule.downloads, rule.goalMinutes == nil, !rule.isProtect,
                      !rule.isLimit, let target = rule.targets?.first {
                var ctx = RuleContext(target: target, now: now, calendar: calendar)
                if let minutes = minutesUntilStart({ ctx.now = $0; return RuleEngine.matches(when, ctx) }) {
                    let names = (rule.targets ?? []).map { $0.label }.joined(separator: ", ")
                    out.append(RuleWarning(
                        key: "start:\(day):\(line):\(bucket(minutes))",
                        title: "\(names) will be blocked in about \(plural(minutes))",
                        message: "Save your work. `\(line)`"))
                }
            }
        }

        for schedule in schedules where schedule.enabled {
            if let minutes = minutesUntilStart({ schedule.isActive(at: $0) }) {
                let label = schedule.name.isEmpty ? "Downtime" : schedule.name
                out.append(RuleWarning(
                    key: "schedule:\(day):\(schedule.id.uuidString):\(bucket(minutes))",
                    title: "\(label) starts in about \(plural(minutes))",
                    message: "Finish what you are doing and save your work."))
            }
        }
        return out
    }
}
