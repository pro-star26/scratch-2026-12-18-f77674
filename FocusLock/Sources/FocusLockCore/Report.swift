import Foundation

/// The last seven days at a glance: where the time went, what you tried to loosen (and why), what got blocked.
public struct WeeklyReport: Codable, Equatable {
    public struct AppTotal: Codable, Equatable {
        public var name: String
        public var minutes: Double
        public var previous: Double
        public init(name: String, minutes: Double, previous: Double) {
            self.name = name
            self.minutes = minutes
            self.previous = previous
        }
    }

    public struct DayTotal: Codable, Equatable {
        public var day: String
        public var minutes: Double
        public init(day: String, minutes: Double) {
            self.day = day
            self.minutes = minutes
        }
    }

    public struct GoalSpec: Equatable {
        public var label: String
        public var apps: [String]
        public var minutes: Int
        public init(label: String, apps: [String], minutes: Int) {
            self.label = label
            self.apps = apps
            self.minutes = minutes
        }
    }

    public struct GoalResult: Codable, Equatable {
        public var label: String
        public var limitMinutes: Int
        public var usedMinutes: Double
        public var met: Bool { usedMinutes <= Double(limitMinutes) }
        public init(label: String, limitMinutes: Int, usedMinutes: Double) {
            self.label = label
            self.limitMinutes = limitMinutes
            self.usedMinutes = usedMinutes
        }
    }

    /// What opening an `intent` app was for: how often, and how much time you gave yourself.
    public struct IntentStat: Codable, Equatable {
        public var app: String
        public var sessions: Int
        public var minutes: Int
        public var purposes: [String: Int]
        public init(app: String, sessions: Int, minutes: Int, purposes: [String: Int]) {
            self.app = app
            self.sessions = sessions
            self.minutes = minutes
            self.purposes = purposes
        }
    }

    public var from: Date
    public var to: Date
    /// Oldest first, seven entries (a day with nothing recorded is 0).
    public var days: [DayTotal]
    /// Biggest first.
    public var apps: [AppTotal]
    public var totalMinutes: Double
    public var previousMinutes: Double
    /// How many of the seven days have anything recorded.
    public var trackedDays: Int
    /// Loosening requests in the week, with the reasons given for them.
    public var requests: [TamperEvent]
    public var appliedCount: Int
    public var cancelledCount: Int
    public var reasons: [TamperEvent]
    public var filterBlocks: Int
    public var tamper: [TamperEvent]
    public var goals: [GoalResult]
    public var intents: [IntentStat]

    public init(from: Date, to: Date, days: [DayTotal], apps: [AppTotal], totalMinutes: Double, previousMinutes: Double,
                trackedDays: Int, requests: [TamperEvent], appliedCount: Int, cancelledCount: Int,
                reasons: [TamperEvent], filterBlocks: Int, tamper: [TamperEvent], goals: [GoalResult] = [], intents: [IntentStat] = []) {
        self.from = from
        self.to = to
        self.days = days
        self.apps = apps
        self.totalMinutes = totalMinutes
        self.previousMinutes = previousMinutes
        self.trackedDays = trackedDays
        self.requests = requests
        self.appliedCount = appliedCount
        self.cancelledCount = cancelledCount
        self.reasons = reasons
        self.filterBlocks = filterBlocks
        self.tamper = tamper
        self.goals = goals
        self.intents = intents
    }

    /// An "intent" event is written "App|purpose|minutes".
    static func intentStats(_ events: [TamperEvent]) -> [IntentStat] {
        var byApp: [String: IntentStat] = [:]
        for event in events where event.kind == "intent" {
            let parts = event.detail.components(separatedBy: "|")
            guard parts.count == 3, let minutes = Int(parts[2]) else { continue }
            var stat = byApp[parts[0]] ?? IntentStat(app: parts[0], sessions: 0, minutes: 0, purposes: [:])
            stat.sessions += 1
            stat.minutes += minutes
            stat.purposes[parts[1], default: 0] += 1
            byApp[parts[0]] = stat
        }
        return byApp.values.sorted { $0.minutes > $1.minutes }
    }

    public static func dayKey(_ date: Date, calendar: Calendar = .current) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// FocusLock's own window doesn't count as time spent.
    private static func counts(_ key: String, _ entry: UsageEntry) -> Bool {
        !key.contains("focuslock") && entry.name.lowercased() != "focuslock"
    }

    public static func build(now: Date, usageToday: [String: UsageEntry], history: [String: [String: UsageEntry]],
                             events: [TamperEvent], goals: [GoalSpec] = [], calendar: Calendar = .current) -> WeeklyReport {
        let todayKey = dayKey(now, calendar: calendar)
        func usage(daysAgo: Int) -> (key: String, date: Date, entries: [String: UsageEntry]) {
            let date = calendar.date(byAdding: .day, value: -daysAgo, to: now) ?? now
            let key = dayKey(date, calendar: calendar)
            return (key, date, key == todayKey ? usageToday : (history[key] ?? [:]))
        }

        var thisWeek: [String: (name: String, minutes: Double)] = [:]
        var lastWeek: [String: Double] = [:]
        var days: [DayTotal] = []
        var tracked = 0
        var total = 0.0
        var previousTotal = 0.0

        for ago in 0..<7 {
            let day = usage(daysAgo: ago)
            var minutes = 0.0
            for (key, entry) in day.entries where counts(key, entry) {
                let m = entry.seconds / 60
                minutes += m
                var current = thisWeek[key] ?? (name: entry.name, minutes: 0.0)
                current.minutes += m
                if ago == 0 || current.name.isEmpty { current.name = entry.name }
                thisWeek[key] = current
            }
            if !day.entries.isEmpty { tracked += 1 }
            total += minutes
            days.append(DayTotal(day: day.key, minutes: minutes))
        }
        for ago in 7..<14 {
            for (key, entry) in usage(daysAgo: ago).entries where counts(key, entry) {
                lastWeek[key, default: 0] += entry.seconds / 60
                previousTotal += entry.seconds / 60
            }
        }
        days.reverse()

        let apps = thisWeek
            .map { AppTotal(name: $0.value.name, minutes: $0.value.minutes, previous: lastWeek[$0.key] ?? 0) }
            .sorted { $0.minutes > $1.minutes }

        var goalResults: [GoalResult] = []
        for goal in goals {
            var used = 0.0
            for ago in 0..<7 {
                for (key, entry) in usage(daysAgo: ago).entries where counts(key, entry) {
                    if goal.apps.contains(where: { LockEngine.spec($0, matches: key, name: entry.name) }) { used += entry.seconds / 60 }
                }
            }
            goalResults.append(GoalResult(label: goal.label, limitMinutes: goal.minutes, usedMinutes: used))
        }

        let weekStart = now.addingTimeInterval(-7 * 86_400)
        let recent = events.filter { $0.at >= weekStart }
        let tamperKinds: Set<String> = ["wallClockChanged", "uninstallDeferred"]
        return WeeklyReport(
            from: weekStart, to: now, days: days, apps: Array(apps.prefix(10)),
            totalMinutes: total, previousMinutes: previousTotal, trackedDays: tracked,
            requests: recent.filter { $0.kind == "requested" },
            appliedCount: recent.filter { $0.kind == "loosened" }.count,
            cancelledCount: recent.filter { $0.kind == "cancelled" }.count,
            reasons: recent.filter { $0.kind == "reason" },
            filterBlocks: recent.filter { $0.kind == "aiBlocked" || $0.kind == "ruleCheckBlocked" }.count,
            tamper: recent.filter { tamperKinds.contains($0.kind) },
            goals: goalResults,
            intents: intentStats(recent)
        )
    }

    // MARK: - Reading it

    public static func duration(_ minutes: Double) -> String {
        let m = Int(minutes.rounded())
        if m < 1 { return minutes > 0 ? "<1m" : "0m" }
        if m < 60 { return "\(m)m" }
        return m % 60 == 0 ? "\(m / 60)h" : "\(m / 60)h \(m % 60)m"
    }

    /// Plain text, for the window and for `focuslockctl report`.
    public func text(calendar: Calendar = .current) -> String {
        var out: [String] = []
        let dayFormat = DateFormatter()
        dayFormat.calendar = calendar
        dayFormat.dateFormat = "EEE d MMM"
        let timeFormat = DateFormatter()
        timeFormat.calendar = calendar
        timeFormat.dateFormat = "EEE HH:mm"

        out.append("The last 7 days (to \(dayFormat.string(from: to)))")
        if trackedDays < 7 { out.append("Only \(trackedDays) day\(trackedDays == 1 ? "" : "s") recorded so far, so totals will look low.") }
        out.append("")

        var headline = "Time on screen (apps in front): \(Self.duration(totalMinutes))"
        if previousMinutes > 0 {
            let change = Int(((totalMinutes - previousMinutes) / previousMinutes * 100).rounded())
            headline += "  (the week before: \(Self.duration(previousMinutes)), \(change >= 0 ? "+" : "")\(change)%)"
        }
        out.append(headline)

        let parsed = DateFormatter()
        parsed.calendar = calendar
        parsed.dateFormat = "yyyy-MM-dd"
        for day in days {
            let label = parsed.date(from: day.day).map { dayFormat.string(from: $0) } ?? day.day
            let bar = String(repeating: "#", count: min(30, Int(day.minutes / 20)))
            out.append("  \(label.padding(toLength: 11, withPad: " ", startingAt: 0)) \(Self.duration(day.minutes).padding(toLength: 7, withPad: " ", startingAt: 0)) \(bar)")
        }

        if !apps.isEmpty {
            out.append("")
            out.append("Where it went:")
            for app in apps {
                var line = "  \(app.name): \(Self.duration(app.minutes))"
                if app.previous > 0 {
                    let change = Int(((app.minutes - app.previous) / app.previous * 100).rounded())
                    line += " (\(change >= 0 ? "+" : "")\(change)% on the week before)"
                }
                out.append(line)
            }
        }

        if !goals.isEmpty {
            out.append("")
            out.append("Goals for the week:")
            for goal in goals {
                let left = Double(goal.limitMinutes) - goal.usedMinutes
                let verdict = goal.met ? "met, \(Self.duration(left)) to spare" : "missed by \(Self.duration(-left))"
                out.append("  \(goal.met ? "[x]" : "[ ]") \(goal.label): \(Self.duration(goal.usedMinutes)) of \(Self.duration(Double(goal.limitMinutes))) - \(verdict)")
            }
        }

        if !intents.isEmpty {
            out.append("")
            out.append("What you opened things for (intent sessions):")
            for stat in intents {
                let why = stat.purposes.sorted { $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value }
                    .map { "\($0.key) x\($0.value)" }.joined(separator: ", ")
                out.append("  \(stat.app): \(stat.sessions) session\(stat.sessions == 1 ? "" : "s"), \(stat.minutes) min asked for (\(why))")
            }
        }

        out.append("")
        if requests.isEmpty && appliedCount == 0 {
            out.append("Loosening: you didn't ask to loosen anything.")
        } else {
            out.append("Loosening: \(requests.count) request\(requests.count == 1 ? "" : "s"), \(appliedCount) went through, \(cancelledCount) cancelled before they did.")
            for request in requests.suffix(10) { out.append("  \(timeFormat.string(from: request.at))  \(request.detail)") }
        }
        if !reasons.isEmpty {
            out.append("Reasons you gave:")
            for reason in reasons.suffix(10) { out.append("  \(timeFormat.string(from: reason.at))  \(reason.detail)") }
        }

        if filterBlocks > 0 { out.append("\nThe AI filter and `check` rules blocked \(filterBlocks) app\(filterBlocks == 1 ? "" : "s").") }
        if !tamper.isEmpty {
            out.append("\nThings that looked like tampering:")
            for event in tamper.suffix(8) { out.append("  \(timeFormat.string(from: event.at))  \(event.detail)") }
        }
        return out.joined(separator: "\n")
    }
}
