import Foundation

public enum LockMode: String, Codable, Equatable {
    /// Blocked apps are killed and blocked sites are unreachable; the rest of the Mac works.
    case blockList
    /// Full-screen overlay on every display (the "frozen" mode).
    case fullLock

    var strength: Int { self == .fullLock ? 2 : 1 }
}

public struct BlockedApp: Codable, Equatable, Hashable {
    public var bundleID: String?
    /// Fallback match against the executable / .app name (case-insensitive, min 3 chars).
    public var nameContains: String?
    /// A script / command rule, for things that are not apps (yt-dlp, a Homebrew tool, a Python script).
    /// Matches a process whose program name or first command-line words contain this text.
    public var scriptContains: String?
    public var displayName: String

    public init(bundleID: String? = nil, nameContains: String? = nil, scriptContains: String? = nil, displayName: String) {
        self.bundleID = bundleID
        self.nameContains = nameContains
        self.scriptContains = scriptContains
        self.displayName = displayName
    }
}

public struct TimerLock: Codable, Equatable {
    public var id: UUID
    public var mode: LockMode
    public var totalDuration: TimeInterval
    /// Counted down using the monotonic clock only; never derived from the wall clock.
    public var remaining: TimeInterval
    public var startedTrustedWall: Date

    public init(id: UUID, mode: LockMode, totalDuration: TimeInterval, remaining: TimeInterval, startedTrustedWall: Date) {
        self.id = id
        self.mode = mode
        self.totalDuration = totalDuration
        self.remaining = remaining
        self.startedTrustedWall = startedTrustedWall
    }
}

/// The tabs that have a delay. Each has its OWN delay (seconds, 0 = no delay): a looser change in a
/// tab waits that tab's delay; stricter changes are always instant. A running lock cannot be ended
/// early at all, so the Lock tab has no delay (`lock` only exists so older saved files still load).
public enum LockArea: String, Codable, CaseIterable {
    case lock   // legacy, unused
    case schedules, apps, websites, extensions, curfew, ai, downloads, rules

    /// The areas that really have a delay.
    public static let tabs: [LockArea] = [.schedules, .apps, .websites, .extensions, .curfew, .ai, .downloads, .rules]

    public var title: String {
        switch self {
        case .lock: return "Lock"
        case .schedules: return "Schedules"
        case .apps: return "Apps"
        case .websites: return "Websites"
        case .extensions: return "Extensions"
        case .curfew: return "Curfew"
        case .ai: return "AI"
        case .downloads: return "Downloads"
        case .rules: return "Rules"
        }
    }
}

/// Curfew: a daily window (like 22:00-06:00) during which NO looser change can be started
/// (removing things, loosening schedules, shortening delays, uninstalling). Turning it on or
/// widening it is stricter, so instant; turning it off or narrowing it is looser, so it waits the
/// Curfew tab's own delay. That one can be started at any time, even inside the window.
public struct CurfewSettings: Codable, Equatable {
    public var enabled: Bool
    public var startMinute: Int
    public var endMinute: Int
    public var timeZoneID: String
    /// During the curfew hours, nothing that loosens FocusLock can be started.
    public var blocksLoosening: Bool
    /// During the curfew hours, waiting (delayed) changes do not count down. They are paused, not voided.
    public var pausesDelays: Bool

    public init(enabled: Bool = false, startMinute: Int = 22 * 60, endMinute: Int = 6 * 60,
                timeZoneID: String = TimeZone.current.identifier,
                blocksLoosening: Bool = true, pausesDelays: Bool = true) {
        self.enabled = enabled
        self.startMinute = startMinute
        self.endMinute = endMinute
        self.timeZoneID = timeZoneID
        self.blocksLoosening = blocksLoosening
        self.pausesDelays = pausesDelays
    }

    // Older saved curfews have no toggles: both count as on.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        enabled = try c.decode(Bool.self, forKey: .enabled)
        startMinute = try c.decode(Int.self, forKey: .startMinute)
        endMinute = try c.decode(Int.self, forKey: .endMinute)
        timeZoneID = try c.decode(String.self, forKey: .timeZoneID)
        blocksLoosening = try c.decodeIfPresent(Bool.self, forKey: .blocksLoosening) ?? true
        pausesDelays = try c.decodeIfPresent(Bool.self, forKey: .pausesDelays) ?? true
    }

    private var asSchedule: Schedule {
        Schedule(name: "Curfew", weekdays: Set(1...7), startMinute: startMinute, endMinute: endMinute,
                 timeZoneID: timeZoneID, enabled: enabled)
    }

    /// Seconds until the curfew ends, or nil when it is off or not in its window at `date`.
    public func secondsUntilEnd(at date: Date) -> TimeInterval? {
        asSchedule.secondsUntilEnd(at: date)
    }

    /// How many seconds of the span from `from` to `to` fall inside the curfew hours (0 when it is off).
    public func secondsInside(from: Date, to: Date) -> TimeInterval {
        guard enabled, to > from, startMinute != endMinute,
              let zone = TimeZone(identifier: timeZoneID) else { return 0 }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        let start = max(from, to.addingTimeInterval(-400 * 86_400))     // cap the work after a very long sleep
        func moment(_ minute: Int, on day: Date) -> Date? {
            calendar.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: day)
        }
        var day = calendar.startOfDay(for: start.addingTimeInterval(-86_400))
        let lastDay = calendar.startOfDay(for: to)
        var total: TimeInterval = 0
        while day <= lastDay {
            let nextDay = calendar.date(byAdding: .day, value: 1, to: day) ?? day.addingTimeInterval(86_400)
            if let windowStart = moment(startMinute, on: day),
               let windowEnd = moment(endMinute, on: endMinute > startMinute ? day : nextDay) {
                total += max(0, min(windowEnd, to).timeIntervalSince(max(windowStart, start)))
            }
            day = nextDay
        }
        return total
    }

    /// Stricter or equal: hours at least as wide, and (once there is a curfew) no protection switched off.
    public func isAtLeastAsStrict(as other: CurfewSettings) -> Bool {
        guard asSchedule.isAtLeastAsStrict(as: other.asSchedule) else { return false }
        guard other.enabled else { return true }
        return (blocksLoosening || !other.blocksLoosening) && (pausesDelays || !other.pausesDelays)
    }
}

/// Something that makes FocusLock *less* restrictive. These never happen at once: they are queued
/// and only take effect after the loosening delay has passed. (Anything that makes FocusLock
/// stricter takes effect immediately.)
public enum PendingAction: Codable, Equatable {
    case unlock(minutes: Int)   // legacy: unlocking no longer exists; kept so old saved files decode
    case removeSchedule(UUID)
    case replaceSchedule(Schedule)
    case removeApp(BlockedApp)
    case removeDomain(String)
    case removeExtension(String)
    // An app / website / extension's own time windows
    case addItemWindow(ItemWindow)        // only queued when it loosens (first window of an extension)
    case removeItemWindow(ItemWindow)
    case replaceItemWindow(ItemWindow)
    case setDelay(area: LockArea, seconds: Int)
    case setCurfew(CurfewSettings)
    // Delay reductions (lowering the percentage, or the delay that guards it)
    case setReductionPercent(Int)
    case setReductionDelay(Int)
    // AI tab: each of these loosens the AI filter
    case approveApp(String)        // allow an app the AI blocked (key = lower-cased bundle ID)
    case setAICriteria(String)     // replace the criteria with something that isn't just an addition
    case disableAI
    case clearAIKey
    // Download guard: the looser changes (they wait the Downloads delay)
    case removeDownloadRule(String)
    case disableDownloadGuard
    case setDownloadWindows([Schedule])
    // Written rules: the looser edits (they wait the Rules delay, or the line's own `delay` if longer)
    case addRuleLine(String)       // a rule that loosens (allow / unblock / uncheck) or widens a named condition
    case removeRuleLine(String)    // removing a rule that restricts; it stays listed as a paused (ghost) rule
    case endDowntime               // end the downtime (schedule lock) that is running now
    case endSession(String)        // end a (non-strict) focus session before its time is up
    case disableSync               // stop syncing through the gist (it could deliver a "lock everywhere")
    case disableLocalAI            // stop using the local model for AI checks
    case enableLocalAI(host: String, model: String, first: Bool?)   // move AI checks from Claude to a model on this Mac
    case clearPartnerPassword      // the "I forgot it" route: waits a week
    case disableHeartbeatGuard     // stop closing Firefox when the extension's heartbeat stops
    case disableProtection         // turn off the always-on lock-down of FocusLock's own files
    case uninstall

    public var isUnlock: Bool {
        if case .unlock = self { return true }
        return false
    }

    public var isSetDelay: Bool {
        if case .setDelay = self { return true }
        return false
    }

    /// Which tab's delay applies. nil for uninstall, which uses the longest delay of all tabs.
    public var area: LockArea? {
        switch self {
        case .unlock: return .lock
        case .removeSchedule, .replaceSchedule: return .schedules
        case .removeApp: return .apps
        case .removeDomain: return .websites
        case .removeExtension: return .extensions
        case .addItemWindow(let w), .removeItemWindow(let w), .replaceItemWindow(let w): return w.kind.area
        case .setDelay(let area, _): return area
        case .setCurfew: return .curfew
        case .approveApp, .setAICriteria, .disableAI, .clearAIKey, .disableLocalAI, .enableLocalAI: return .ai
        case .disableHeartbeatGuard: return .extensions
        case .endDowntime: return .schedules
        case .endSession: return .rules
        case .removeDownloadRule, .disableDownloadGuard, .setDownloadWindows: return .downloads
        case .addRuleLine, .removeRuleLine: return .rules
        case .disableSync: return nil
        case .uninstall, .disableProtection, .setReductionPercent, .setReductionDelay, .clearPartnerPassword: return nil
        }
    }
}

public struct PendingChange: Codable, Equatable, Identifiable {
    public var id: UUID
    public var action: PendingAction
    /// Plain-language description shown in the app ("Stop blocking reddit.com").
    public var summary: String
    /// Counted down on the monotonic clock, like a timer: the date and time cannot speed it up.
    public var remaining: TimeInterval
    /// The delay is over but a partner password is set: it waits for the partner to approve it.
    public var awaitingPartner: Bool?
    /// The partner typed the password for this one.
    public var partnerApproved: Bool?

    public init(id: UUID = UUID(), action: PendingAction, summary: String, remaining: TimeInterval) {
        self.id = id
        self.action = action
        self.summary = summary
        self.remaining = remaining
    }
}

/// A moment on the trusted timeline, saved so we can work out what happened across a
/// crash or reboot.
public struct Checkpoint: Codable, Equatable {
    public var bootID: String
    public var mono: TimeInterval
    public var trustedWall: Date
    /// True when `trustedWall` was confirmed against network time (not just the system clock).
    public var verified: Bool

    public init(bootID: String, mono: TimeInterval, trustedWall: Date, verified: Bool) {
        self.bootID = bootID
        self.mono = mono
        self.trustedWall = trustedWall
        self.verified = verified
    }
}

/// Set after a reboot until network time lets us work out how long the Mac was off.
public struct PendingReboot: Codable, Equatable {
    public var checkpointWall: Date
    public var checkpointVerified: Bool

    public init(checkpointWall: Date, checkpointVerified: Bool) {
        self.checkpointWall = checkpointWall
        self.checkpointVerified = checkpointVerified
    }
}

/// One time FocusLock stopped an app, and why.
public struct BlockRecord: Codable, Equatable, Identifiable {
    public var at: Date
    public var name: String
    /// In plain words.
    public var why: String
    /// The rule line behind it, when a rule was.
    public var rule: String?
    /// False when a `strikes` rule made the stop, so it doesn't feed the count it came from.
    public var countsAsStrike: Bool
    public var id: String { name + "@" + String(at.timeIntervalSince1970) }

    public init(at: Date, name: String, why: String, rule: String? = nil, countsAsStrike: Bool = true) {
        self.at = at
        self.name = name
        self.why = why
        self.rule = rule
        self.countsAsStrike = countsAsStrike
    }
}

/// Something that is blocked at this moment, and the rule that says so.
public struct BlockReason: Codable, Equatable, Identifiable {
    public var name: String
    public var why: String
    public var rule: String?
    public var id: String { name }
    public init(name: String, why: String, rule: String? = nil) {
        self.name = name
        self.why = why
        self.rule = rule
    }
}

public struct BlockLogView: Codable, Equatable {
    /// Blocked right now.
    public var now: [BlockReason]
    /// Newest first.
    public var recent: [BlockRecord]
    public init(now: [BlockReason], recent: [BlockRecord]) {
        self.now = now
        self.recent = recent
    }

    public func text(calendar: Calendar = .current) -> String {
        let format = DateFormatter()
        format.calendar = calendar
        format.dateFormat = "EEE HH:mm"
        var out: [String] = []
        out.append("Blocked right now:")
        if now.isEmpty { out.append("  nothing") }
        for item in now {
            out.append("  \(item.name): \(item.why)")
            if let rule = item.rule { out.append("      \(rule)") }
        }
        out.append("")
        out.append("Last \(recent.count) time\(recent.count == 1 ? "" : "s") something was stopped (apps; a website blocked in the hosts file leaves no record):")
        if recent.isEmpty { out.append("  nothing yet") }
        for item in recent {
            out.append("  \(format.string(from: item.at))  \(item.name): \(item.why)")
            if let rule = item.rule { out.append("      \(rule)") }
        }
        return out.joined(separator: "\n")
    }
}

/// An `intent` app that was just closed and is waiting to be told what it is for.
public struct IntentPrompt: Codable, Equatable, Identifiable {
    /// The app as the rule writes it (a name or bundle ID).
    public var spec: String
    public var at: Date
    /// True when this is the end of a session ("your time is up") rather than a first opening.
    public var expired: Bool
    public var id: String { spec.lowercased() }
    public init(spec: String, at: Date, expired: Bool) {
        self.spec = spec
        self.at = at
        self.expired = expired
    }
}

public struct IntentSession: Codable, Equatable, Identifiable {
    public var spec: String
    public var endsAt: Date
    public var id: String { spec.lowercased() }
    public init(spec: String, endsAt: Date) {
        self.spec = spec
        self.endsAt = endsAt
    }
}

public struct IntentView: Codable, Equatable {
    public var prompts: [IntentPrompt]
    public var sessions: [IntentSession]
    public init(prompts: [IntentPrompt] = [], sessions: [IntentSession] = []) {
        self.prompts = prompts
        self.sessions = sessions
    }
}

public enum IntentChoices {
    public static let purposes = ["Message someone", "Look something up", "A specific task", "Just a short break"]
    public static let minutes = [5, 10, 15, 30]
}

public struct EnvironmentReport: Codable, Equatable {
    public var wifi: String?
    public var lat: Double?
    public var lon: Double?
    /// Calendar events running now or starting within the next hour (only sent when a session says `when calendar`;
    /// nil = the app can't read the calendar).
    public var events: [CalendarEventInfo]?
    /// Set by the daemon when it receives the report.
    public var at: Date

    public init(wifi: String? = nil, lat: Double? = nil, lon: Double? = nil, events: [CalendarEventInfo]? = nil, at: Date = Date()) {
        self.wifi = wifi
        self.lat = lat
        self.lon = lon
        self.events = events
        self.at = at
    }
}

/// One calendar event, as EventKit gives it to the app.
public struct CalendarEventInfo: Codable, Equatable {
    public var title: String
    public var start: Date
    public var end: Date
    public init(title: String, start: Date, end: Date) { self.title = title; self.start = start; self.end = end }
    /// Same event: same title and start.
    public var key: String { title + "@" + String(Int(start.timeIntervalSince1970)) }
}

public struct TamperEvent: Codable, Equatable {
    public var at: Date
    public var kind: String
    public var detail: String

    public init(at: Date, kind: String, detail: String) {
        self.at = at
        self.kind = kind
        self.detail = detail
    }
}

/// A Firefox add-on that must stay installed. `source` is where Firefox can fetch it from:
/// an https:// address of a signed .xpi, or the path of a signed .xpi on this Mac.
public struct ProtectedExtension: Codable, Equatable, Hashable, Identifiable {
    /// The add-on ID from its manifest, like "focus-filter@example.com" or "{uuid}".
    public var id: String
    public var name: String
    public var source: String

    public init(id: String, name: String, source: String) {
        self.id = id
        self.name = name
        self.source = source
    }
}

/// The user-editable part of the state (what gets blocked and when).
public struct Config: Codable, Equatable {
    public var schedules: [Schedule]
    public var blockedApps: [BlockedApp]
    public var blockedDomains: [String]
    public var protectedExtensions: [ProtectedExtension]
    /// Removed (after their delay) but still listed, like the Focus Filter Suite's "paused" items.
    /// Nothing here is enforced. Restoring (putting it back in the active list) is stricter, so
    /// instant; deleting it from here for good changes nothing that is enforced, so it is instant too.
    public var pausedApps: [BlockedApp]
    public var pausedDomains: [String]
    public var pausedExtensions: [ProtectedExtension]
    /// Each app / website / extension's own time windows (see ItemWindow).
    public var windows: [ItemWindow]

    public init(
        schedules: [Schedule] = [], blockedApps: [BlockedApp] = [], blockedDomains: [String] = [],
        protectedExtensions: [ProtectedExtension] = [],
        pausedApps: [BlockedApp] = [], pausedDomains: [String] = [], pausedExtensions: [ProtectedExtension] = [],
        windows: [ItemWindow] = []
    ) {
        self.schedules = schedules
        self.blockedApps = blockedApps
        self.blockedDomains = blockedDomains
        self.protectedExtensions = protectedExtensions
        self.pausedApps = pausedApps
        self.pausedDomains = pausedDomains
        self.pausedExtensions = pausedExtensions
        self.windows = windows
    }

    enum CodingKeys: String, CodingKey {
        case schedules, blockedApps, blockedDomains, protectedExtensions
        case pausedApps, pausedDomains, pausedExtensions, windows
    }

    /// Older clients and saved files have no `protectedExtensions`; treat that as empty.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        schedules = try c.decode([Schedule].self, forKey: .schedules)
        blockedApps = try c.decode([BlockedApp].self, forKey: .blockedApps)
        blockedDomains = try c.decode([String].self, forKey: .blockedDomains)
        protectedExtensions = try c.decodeIfPresent([ProtectedExtension].self, forKey: .protectedExtensions) ?? []
        pausedApps = try c.decodeIfPresent([BlockedApp].self, forKey: .pausedApps) ?? []
        pausedDomains = try c.decodeIfPresent([String].self, forKey: .pausedDomains) ?? []
        pausedExtensions = try c.decodeIfPresent([ProtectedExtension].self, forKey: .pausedExtensions) ?? []
        windows = try c.decodeIfPresent([ItemWindow].self, forKey: .windows) ?? []
    }
}

public struct PersistedState: Codable, Equatable {
    public var version: Int = 2
    public var timer: TimerLock?
    public var schedules: [Schedule] = []
    public var blockedApps: [BlockedApp] = []
    public var blockedDomains: [String] = []
    /// The next four are optional so state files written by older versions still load.
    public var protectedExtensions: [ProtectedExtension]?
    public var pausedApps: [BlockedApp]?
    public var pausedDomains: [String]?
    public var pausedExtensions: [ProtectedExtension]?
    /// Per-item time windows (optional so older files load).
    public var itemWindows: [ItemWindow]?
    /// Loosening changes waiting for their delay to pass.
    public var queued: [PendingChange]?
    /// Delay per tab in seconds, keyed by LockArea.rawValue. Missing means 0 (no delay).
    public var delays: [String: TimeInterval]?
    /// Set when a requested uninstall has waited out its delay; the daemon then removes FocusLock.
    public var uninstallApproved: Bool?
    /// Keep FocusLock's own files locked down all the time (nil means yes). Turning it off is looser.
    public var protectionOn: Bool?
    /// The download guard (yt-dlp): its own categories and schedule.
    public var downloadGuard: DownloadGuardSettings?
    /// Written rules and the day's app usage (all optional so older files load).
    public var rules: RulesSettings?
    /// Which version of the rule language the saved lines are written in (nil = before 2, when `lock` locked the Mac).
    public var ruleLanguage: Int?
    public var usage: [String: UsageEntry]?
    public var usageDay: String?
    /// Earlier days' app time (day -> app -> time) and a longer log of what the weekly report needs. Optional so older files load.
    public var usageHistory: [String: [String: UsageEntry]]?
    public var history: [TamperEvent]?
    /// Rules with `friction` that were asked about once (line -> when), waiting for the second, confirming ask.
    public var frictionAsks: [String: Date]?
    /// Where the Mac is, as last reported by the app (for `when wifi ...` and `when near ...`).
    public var environment: EnvironmentReport?
    /// When each `trial` line was first seen (line text -> moment), so it can end by itself.
    public var trialStarts: [String: Date]?
    /// The last stops (apps only), newest last. Feeds `strikes` and the "Why was this blocked?" window.
    public var blockLog: [BlockRecord]?
    /// Open (or just ended) `intent` sessions, and the apps waiting for an answer.
    public var intentSessions: [IntentSession]?
    public var intentPrompts: [IntentPrompt]?
    /// App bundles the daemon has made immutable for `protect` lines.
    public var protectedPaths: [String]?
    /// The time zone rules, limits and day counters use. It follows the Mac's setting only after the Mac has kept
    /// the new zone for a full day (see LockEngine+Time.swift).
    public var pinnedTimeZone: String?
    public var pendingTimeZone: String?
    public var pendingTimeZoneSince: Date?
    /// Every change to the rule lines, newest last (see LockEngine+Extras.swift).
    public var ruleHistory: [RuleHistoryEntry]?
    /// A password somebody else holds: loosening needs it as well as the delay.
    public var partner: PartnerSettings?
    /// Use a model running on this Mac (Ollama) for AI checks instead of an API key.
    public var localAI: LocalAISettings?
    /// Answered AI checks per day ("2026-12-17.local"), and who answered last.
    public var aiAnswers: [String: Int]?
    public var aiLastWho: String?
    public var aiLastAt: Date?
    /// What Claude's replies have cost, and how many were priced.
    public var aiSpentUSD: Double?
    public var aiPriced: Int?
    /// Rule lines that came from a shared focus-rules file (so only those are ever taken out when the file drops them).
    public var sharedRuleLines: [String]?
    /// `generatedAt` of the newest shared file imported (an older file is refused).
    public var sharedRulesAt: String?
    public var ruleVerdicts: [String: RuleVerdict]?
    public var ruleCheckSeen: [String: Date]?
    /// Apps installed on the Mac, as last reported to the rules (used by `check ...` with no app named).
    public var ruleInstalled: [InstalledApp]?
    /// Close Firefox when the Focus Filter Suite heartbeat stops (nil = on).
    public var heartbeatGuardOn: Bool?
    /// Written by the signed state store: counts saves so an older copy swapped back in can be noticed.
    public var revision: Int?
    /// Focus sessions running now (`session` lines started by hand).
    public var focusRuns: [FocusSessionRun]?
    /// Finished focus sessions, for the weekly report and History (newest last, capped).
    public var focusLog: [FocusSessionRun]?
    /// Streaks: the local days ("2026-12-18") on which a loosening went through, and the first day counted.
    public var loosenedDays: [String]?
    public var streakSince: String?
    /// How many times something was blocked, per local day ("2026-12-19"), for the device file's `days` (last 14 kept).
    public var blockedDays: [String: Int]?
    /// `session … start 09:00`: the day (of its start) each session last started by itself.
    public var sessionAutoStarts: [String: String]?
    /// Gist sync (SUITE-SPEC.md §5). The token and gist id are kept in the Keychain, not here.
    public var sync: SyncState?
    /// Delay reductions: lowering a delay waits this percent (100...1000, nil = 100) of that delay, and
    /// lowering the percentage (or this delay) waits `reductionDelay` seconds (nil = 3600) stretched by it.
    public var reductionPercent: Int?
    public var reductionDelay: Int?
    public var curfew: CurfewSettings?
    /// AI filter (all optional so older files load). The API key lives only here, in the root-only state file.
    public var ai: AISettings?
    public var aiKey: String?
    public var aiApps: [String: AIAppRecord]?
    public var aiApproved: [String]?
    /// After an unlock, schedules are suppressed for this long.
    public var bypassRemaining: TimeInterval = 0
    public var checkpoint: Checkpoint?
    public var pendingReboot: PendingReboot?
    public var events: [TamperEvent] = []

    public init() {}
}
