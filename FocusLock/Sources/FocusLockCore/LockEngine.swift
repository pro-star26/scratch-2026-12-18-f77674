import Foundation

public enum EngineError: Error, Equatable, CustomStringConvertible {
    case alreadyLocked
    case invalidDuration
    case invalidDelay
    case notLocked
    case alreadyPending
    case nothingPending
    case lockActive
    case curfewActive
    case invalidCurfew
    case aiNeedsKey
    case invalidKey
    case invalidCriteria
    case unknownApp
    case invalidPercent
    case noDowntime
    case badRule(String)
    /// A line with `friction`: the first ask is recorded, the second (after the wait) goes through.
    case frictionWait(Int)

    /// Starts every friction message, so the app can tell it from other refusals.
    public static let frictionPrefix = "Friction:"

    public var description: String {
        switch self {
        case .alreadyLocked: return "A lock is already running. It can be extended or strengthened, never shortened."
        case .invalidDuration: return "Duration must be between 1 minute and 7 days."
        case .invalidDelay: return "The delay must be between 0 seconds and 7 days."
        case .notLocked: return "Nothing is locked right now, so there is nothing to unlock."
        case .alreadyPending: return "That is already waiting. Cancel it first if you want to ask again."
        case .nothingPending: return "That change is no longer waiting."
        case .curfewActive: return "Quiet hours are on right now, so nothing that loosens Focus Filter Suite can be started. Stricter changes still work."
        case .aiNeedsKey: return "Save an API key first."
        case .invalidKey: return "That doesn't look like an API key."
        case .invalidCriteria: return "Write what the AI should block."
        case .unknownApp: return "Focus Filter Suite doesn't know that app."
        case .badRule(let message): return message
        case .frictionWait(let seconds):
            return "\(Self.frictionPrefix) this loosens a rule with friction. Wait \(seconds) more second\(seconds == 1 ? "" : "s"), then ask again and confirm."
        case .noDowntime: return "There is no downtime running that can be ended. A timer lock can't be ended early."
        case .invalidPercent: return "The percentage must be between 100 and 1000."
        case .invalidCurfew: return "The curfew needs different start and end times."
        case .lockActive: return "Focus Filter Suite can't be uninstalled while a lock is running. Wait for it to end."
        }
    }
}

public struct EngineStatus: Codable, Equatable {
    public var isLocked: Bool
    /// Effective mode when locked: fullLock wins over blockList.
    public var mode: LockMode?
    public var reason: String
    public var timerRemaining: TimeInterval?
    public var scheduleEndsIn: TimeInterval?
    public var bypassRemaining: TimeInterval
    public var clockVerified: Bool
    public var tamperSuspected: Bool
    /// Looser changes waiting for their delay to pass.
    public var pending: [PendingChange]
    /// Delay per tab in seconds (keyed by LockArea.rawValue); 0 means looser changes there are instant.
    public var delays: [String: TimeInterval]
    public var curfew: CurfewSettings
    /// Seconds until the curfew ends; nil when it is off or outside its window.
    public var curfewEndsIn: TimeInterval?
    /// AI filter state. The API key itself never leaves the daemon.
    public var ai: AISettings
    public var aiHasKey: Bool
    public var aiTotal: Int
    public var aiJudged: Int
    public var aiBlockedCount: Int
    public var aiProblem: String?
    /// FocusLock's own files are locked down all the time (not only during a lock).
    public var protectionOn: Bool
    /// Firefox is closed when the Focus Filter Suite heartbeat stops.
    public var heartbeatGuardOn: Bool
    /// The download guard's categories, schedule and on/off state.
    public var downloadGuard: DownloadGuardSettings
    /// Written rules, today's app usage, and what the rules block right now.
    public var rules: RulesSettings
    public var usageToday: [AppUsage]
    public var ruleBlocked: [String]
    /// Barriers the app draws over parts of other apps right now (nil from an older service).
    public var covers: [CoverView]?
    /// Focus sessions written as `session` lines, and whether each is running (nil from an older daemon).
    public var focusSessions: [FocusSessionView]?
    /// Days in a row without loosening (nil from an older daemon).
    public var streak: StreakView?
    /// The daemon's trusted time when this status was made (nil from an older daemon).
    public var now: Date?
    /// Shortening a delay waits this percent (100...1000) of that delay.
    public var reductionPercent: Int
    /// Lowering the percentage (or this delay) waits this many seconds, stretched by the percentage.
    public var reductionDelay: Int

    public var isCurfewActive: Bool { curfewEndsIn != nil }

    public init(
        isLocked: Bool, mode: LockMode?, reason: String,
        timerRemaining: TimeInterval?, scheduleEndsIn: TimeInterval?,
        bypassRemaining: TimeInterval,
        clockVerified: Bool, tamperSuspected: Bool,
        pending: [PendingChange] = [], delays: [String: TimeInterval] = [:],
        curfew: CurfewSettings = CurfewSettings(), curfewEndsIn: TimeInterval? = nil,
        ai: AISettings = AISettings(), aiHasKey: Bool = false, aiTotal: Int = 0, aiJudged: Int = 0,
        aiBlockedCount: Int = 0, aiProblem: String? = nil, protectionOn: Bool = true, heartbeatGuardOn: Bool = true, downloadGuard: DownloadGuardSettings = DownloadGuardSettings(),
        reductionPercent: Int = 100, reductionDelay: Int = 3600,
        rules: RulesSettings = RulesSettings(), usageToday: [AppUsage] = [], ruleBlocked: [String] = [], covers: [CoverView]? = nil,
        focusSessions: [FocusSessionView]? = nil, streak: StreakView? = nil, now: Date? = nil
    ) {
        self.focusSessions = focusSessions
        self.streak = streak
        self.now = now
        self.isLocked = isLocked
        self.mode = mode
        self.reason = reason
        self.timerRemaining = timerRemaining
        self.scheduleEndsIn = scheduleEndsIn
        self.bypassRemaining = bypassRemaining
        self.clockVerified = clockVerified
        self.tamperSuspected = tamperSuspected
        self.pending = pending
        self.delays = delays
        self.curfew = curfew
        self.curfewEndsIn = curfewEndsIn
        self.ai = ai
        self.aiHasKey = aiHasKey
        self.aiTotal = aiTotal
        self.aiJudged = aiJudged
        self.aiBlockedCount = aiBlockedCount
        self.aiProblem = aiProblem
        self.protectionOn = protectionOn
        self.heartbeatGuardOn = heartbeatGuardOn
        self.downloadGuard = downloadGuard
        self.rules = rules
        self.usageToday = usageToday
        self.ruleBlocked = ruleBlocked
        self.covers = covers
        self.reductionPercent = reductionPercent
        self.reductionDelay = reductionDelay
    }

    public func delay(for area: LockArea) -> TimeInterval {
        delays[area.rawValue] ?? 0
    }

    /// Uninstalling is protected by the longest delay of all tabs, so it can't be used to route
    /// around whichever tab you made strictest.
    public var longestDelay: TimeInterval {
        LockArea.tabs.map { delay(for: $0) }.max() ?? 0
    }

    public var pendingUninstall: PendingChange? {
        pending.first { $0.action == .uninstall }
    }
}

public struct EnforcementSnapshot {
    public var status: EngineStatus
    public var blockedApps: [BlockedApp]
    public var blockedDomains: [String]
    /// The extensions that must be protected RIGHT NOW: those with no windows of their own, those whose
    /// window is open, and all of them while a lock runs.
    public var protectedExtensions: [ProtectedExtension]
    /// What to block right now: everything on the list during a lock, otherwise only the apps and
    /// websites whose own time window is open.
    public var appsNow: [BlockedApp]
    public var domainsNow: [String]
    /// Apps the AI filter blocks. Unlike `blockedApps` these are enforced all the time, not only during a lock.
    public var aiBlockedApps: [BlockedApp]
    /// What the written rules block right now (apps all the time, websites through the hosts file).
    public var ruleBlockedApps: [BlockedApp]
    public var ruleBlockedDomains: [String]
    /// Apps named by `protect` lines (a name or bundle ID each), and the bundles made immutable so far.
    public var protectedSpecs: [String]
    public var protectedPaths: [String]
    /// The FocusLock app has said it is alive in the last half minute. If it hasn't, the daemon restarts it and, until
    /// it is back, counts apps that limits watch as in use while they are running.
    public var usageReporterAlive: Bool
    public var usageWatched: [BlockedApp]
    /// True while a lock is running: the daemon then makes its own files immutable and the
    /// watchdog is expected to be alive.
    public var protectionWanted: Bool
    /// An uninstall was requested and its delay has passed.
    public var uninstallApproved: Bool
}

/// The state machine. It owns the timer, the schedules, the waiting (delayed) changes and the trusted clock.
/// It does no UI and no killing; the daemon asks it "what should be blocked right now?".
///
/// Delay rule (same as the Focus Filter Suite extension): anything that makes FocusLock stricter
/// happens at once; anything that makes it looser (removing a schedule/app/site/extension,
/// shortening a delay, uninstalling) is queued and takes effect after the delay of the tab it
/// belongs to. Every tab has its own delay, default 0 (instant). Queued items count down on the
/// monotonic clock exactly like timers.
///
/// Time rules:
/// - Timers count down by monotonic-clock deltas only, so changing the date/time, the time
///   zone, or sleeping the Mac cannot shorten (or lengthen) them.
/// - Schedules use the trusted clock (network-anchored, then advanced monotonically).
/// - After a reboot only *uptime* is credited at once. The time the Mac was off is credited
///   later, and only if network time confirms it. Offline reboot => the lock gets longer,
///   never shorter.
public final class LockEngine {
    public static let maxTimerMinutes = 7 * 24 * 60
    public static let maxDelaySeconds = 7 * 24 * 3600
    public static let maxReductionPercent = 1000
    public static let defaultReductionDelay = 3600

    private static let persistInterval: TimeInterval = 15
    private static let tamperThreshold: TimeInterval = 120
    /// A network reading further ahead of trusted time than this needs `NetworkTimeProvider.confirmTime`.
    static let unconfirmedJumpLimit: TimeInterval = 120
    /// How close the confirming reading must be (HTTP dates have one-second resolution, plus request time).
    static let confirmTolerance: TimeInterval = 30
    private static let maxEvents = 50
    /// Kinds of event the weekly report keeps for longer than the short audit log does.
    static let reportKinds: Set<String> = ["requested", "loosened", "cancelled", "reason", "aiBlocked", "ruleCheckBlocked",
                                           "wallClockChanged", "uninstallDeferred", "intent", "timeZoneChanged"]

    private let source: TimeSource
    private let network: NetworkTimeProvider
    private let store: StateStore
    let lock = NSLock()

    var state: PersistedState
    var clock: TrustedClock
    private var lastMono: TimeInterval
    private var lastPersistMono: TimeInterval = -.infinity
    private var tamperSuspected = false
    /// When a refused jump was last logged, so a blocked resync every 30 s doesn't flood the event log.
    private var lastRefusedJumpEvent: Date?
    /// Why the AI filter can't judge apps right now (not saved; the daemon refreshes it).
    var aiProblem: String?
    var ruleAIDown = false
    public private(set) var lastStoreError: String?
    /// Not saved: when the FocusLock app last said it was alive (it does every few seconds).
    var lastUsageReport = Date.distantPast
    /// Not saved: when the Mac's time zone was last read.
    var lastZoneCheck = Date.distantPast
    var partnerFailures = 0
    var partnerLockedUntil: Date?
    /// Where the Mac says it is (tests replace this).
    public var systemZoneID: () -> String? = { SystemTimeZone.identifier() }
    /// Not saved: bundle IDs found for apps that rules name by their name.
    var bundleIDCache: [String: (id: String?, at: Date)] = [:]

    public init(
        source: TimeSource,
        network: NetworkTimeProvider,
        store: StateStore
    ) throws {
        self.source = source
        self.network = network
        self.store = store

        var loaded = try store.load() ?? PersistedState()
        loaded.upgradeRuleLanguage()
        // Older versions could queue an unlock or a Lock-tab delay change; neither exists any more.
        loaded.queued = loaded.queued?.filter { !$0.action.isUnlock && $0.action.area != .lock }
        let nowMono = source.monotonicNow()
        let boot = source.bootID()
        var elapsed: TimeInterval = 0

        if let cp = loaded.checkpoint, cp.bootID == boot, cp.mono <= nowMono {
            // Same boot (daemon restarted or crashed): monotonic time tells us exactly what we missed.
            clock = TrustedClock(source: source, anchor: cp)
            elapsed = nowMono - cp.mono
        } else if let cp = loaded.checkpoint {
            // Rebooted. Credit uptime now; credit time-spent-off later, once network time confirms it.
            elapsed = nowMono
            let anchor = Checkpoint(
                bootID: boot, mono: nowMono,
                trustedWall: cp.trustedWall.addingTimeInterval(nowMono),
                verified: false
            )
            clock = TrustedClock(source: source, anchor: anchor)
            loaded.pendingReboot = PendingReboot(checkpointWall: cp.trustedWall, checkpointVerified: cp.verified)
        } else {
            // First ever run.
            let anchor = Checkpoint(bootID: boot, mono: nowMono, trustedWall: source.wallNow(), verified: false)
            clock = TrustedClock(source: source, anchor: anchor)
        }

        self.state = loaded
        self.lastMono = nowMono
        self.lastUsageReport = clock.now()
        if elapsed > 0 { applyElapsed(elapsed) }
        persistLocked(force: true)
    }

    // MARK: - Queries

    public func status() -> EngineStatus {
        withLock {
            advanceLocked()
            return computeStatus()
        }
    }

    public func config() -> Config {
        withLock {
            advanceLocked()
            return configLocked()
        }
    }

    /// Called about once a second by the daemon: advances time, saves periodically,
    /// checks for clock tampering, and returns everything needed to enforce.
    @discardableResult
    public func enforcementSnapshot() -> EnforcementSnapshot {
        withLock {
            advanceLocked()

            let skew = clock.wallSkew()
            let suspicious = clock.isVerified && abs(skew) > Self.tamperThreshold
            if suspicious && !tamperSuspected {
                addEventLocked("wallClockChanged", "System clock differs from trusted time by \(Int(skew))s")
            }
            tamperSuspected = suspicious

            persistLocked(force: false)
            let status = computeStatus()
            let now = clock.now()
            let windows = state.itemWindows ?? []
            rollUsageLocked()
            pruneExpiredRulesLocked()
            let ruleResult = ruleEnforcementLocked(status: status)
            return EnforcementSnapshot(
                status: status,
                blockedApps: state.blockedApps,
                blockedDomains: state.blockedDomains,
                protectedExtensions: ItemSchedules.extensionsToProtect(
                    state.protectedExtensions ?? [], windows: windows, locked: status.isLocked, at: now),
                appsNow: ItemSchedules.appsToBlock(state.blockedApps, windows: windows, locked: status.isLocked, at: now),
                domainsNow: ItemSchedules.domainsToBlock(state.blockedDomains, windows: windows, locked: status.isLocked, at: now),
                aiBlockedApps: aiBlockedAppsLocked(),
                ruleBlockedApps: ruleResult.apps,
                ruleBlockedDomains: ruleResult.domains,
                protectedSpecs: protectedSpecsLocked(),
                protectedPaths: state.protectedPaths ?? [],
                usageReporterAlive: clock.now().timeIntervalSince(lastUsageReport) < 30,
                usageWatched: usageWatchedLocked(),
                protectionWanted: (state.protectionOn ?? true) || state.timer != nil || status.isLocked,
                uninstallApproved: state.uninstallApproved ?? false
            )
        }
    }

    /// Recent tamper / audit events, oldest first.
    public func recentEvents() -> [TamperEvent] {
        withLock { state.events }
    }

    /// Lets the daemon log things it noticed (a file restored, a service revived).
    public func recordEvent(_ kind: String, _ detail: String) {
        withLock {
            addEventLocked(kind, detail)
            persistLocked(force: true)
        }
    }

    // MARK: - Network time (call from a background queue)

    /// Fetches network time (outside the lock, it can block) and re-anchors the trusted clock.
    /// Also credits time the Mac spent powered off, if a reboot is waiting to be reconciled.
    public func resyncClock() {
        let reading = network.fetchTime()
        guard let networkNow = reading else { return }

        // A jump forward ends delays and locks early, so a big one must be confirmed by a second, harder-to-fake
        // source (HTTPS for the real provider). Moving back, or by a little, is believed as before.
        let forward = withLock { networkNow.timeIntervalSince(clock.now()) }
        if forward > Self.unconfirmedJumpLimit {
            let confirmed = network.confirmTime()
            guard let confirmed = confirmed, abs(confirmed.timeIntervalSince(networkNow)) <= Self.confirmTolerance else {
                withLock {
                    let now = clock.now()
                    if lastRefusedJumpEvent.map({ now.timeIntervalSince($0) >= 3600 || now < $0 }) ?? true {
                        lastRefusedJumpEvent = now
                        let why = confirmed == nil ? "could not be confirmed over HTTPS" : "disagrees with HTTPS time"
                        addEventLocked("clockResyncRefused", "Network time is \(Int(forward))s ahead of trusted time and \(why); ignored")
                        persistLocked(force: true)
                    }
                }
                return
            }
        }

        withLock {
            advanceLocked()
            let nowMono = source.monotonicNow()

            if let pending = state.pendingReboot {
                if pending.checkpointVerified {
                    // Real time since the last checkpoint, minus what we already credited (all uptime).
                    let sinceCheckpoint = networkNow.timeIntervalSince(pending.checkpointWall)
                    let extra = sinceCheckpoint - nowMono
                    if extra > 0 {
                        applyElapsed(extra)
                        addEventLocked("rebootCredit", "Credited \(Int(extra))s of power-off time after network check")
                    }
                }
                state.pendingReboot = nil
            }

            if case .verified(let skew) = clock.adopt(networkTime: networkNow), abs(skew) > Self.tamperThreshold {
                addEventLocked("clockResync", "Trusted clock corrected by \(Int(skew))s")
            }
            persistLocked(force: true)
        }
    }

    // MARK: - Commands

    @discardableResult
    public func startTimer(minutes: Int, mode: LockMode) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            guard (1...Self.maxTimerMinutes).contains(minutes) else { throw EngineError.invalidDuration }

            let duration = TimeInterval(minutes * 60)
            if let current = state.timer {
                // A running lock can be extended or upgraded, never shortened or downgraded.
                guard duration >= current.remaining, mode.strength >= current.mode.strength else {
                    throw EngineError.alreadyLocked
                }
            }
            state.timer = TimerLock(
                id: UUID(), mode: mode, totalDuration: duration,
                remaining: duration, startedTrustedWall: clock.now()
            )
            state.bypassRemaining = 0
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Asks to uninstall FocusLock. Refused while locked; it happens after the loosening delay.
    @discardableResult
    public func requestUninstall() throws -> EngineStatus {
        try withLock {
            advanceLocked()
            guard !computeStatus().isLocked else { throw EngineError.lockActive }
            guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
            if (state.queued ?? []).contains(where: { $0.action == .uninstall }) { throw EngineError.alreadyPending }
            enqueueLocked(.uninstall, summary: ConfigDiff.summary(for: .uninstall, in: configLocked()))
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Always-on protection (the files of FocusLock can't be deleted or changed, even by an administrator).
    /// Turning it on is stricter, so instant; turning it off waits the longest delay of all tabs, like uninstalling,
    /// and can't be started during curfew. A running lock keeps the protection on whatever this says.
    @discardableResult
    public func setProtection(_ on: Bool) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let isOn = state.protectionOn ?? true
            if on {
                let waiting = (state.queued ?? []).contains { $0.action == .disableProtection }
                state.queued = (state.queued ?? []).filter { $0.action != .disableProtection }
                if !isOn {
                    state.protectionOn = true
                    addEventLocked("protectionOn", "Self-protection turned on")
                } else if waiting {
                    addEventLocked("cancelled", "Cancelled: turning off self-protection")
                }
            } else if isOn {
                guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                enqueueLocked(.disableProtection, summary: ConfigDiff.summary(for: .disableProtection, in: configLocked()))
                processQueueLocked(elapsed: 0)
            }
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Ask to end the downtime (schedule lock) that is running. It is a looser change, so it waits the Schedules
    /// delay and can't be started during curfew. Only downtime can be ended this way: a timer lock still can't.
    /// Reachable from the downtime screen, because the settings window is covered while it runs.
    @discardableResult
    public func requestEndDowntime() throws -> EngineStatus {
        try withLock {
            advanceLocked()
            guard state.timer == nil, scheduleEndsInLocked() != nil || ruleLockLocked().active else { throw EngineError.noDowntime }
            guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
            if (state.queued ?? []).contains(where: { $0.action == .endDowntime }) { throw EngineError.alreadyPending }
            enqueueLocked(.endDowntime, summary: ConfigDiff.summary(for: .endDowntime, in: configLocked()))
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// "Firefox must run the Focus Filter Suite extension": while on, Firefox is closed when the extension's
    /// heartbeat stops. Turning it on is stricter, so instant; turning it off waits the Extensions tab's delay
    /// and can't be started during curfew.
    @discardableResult
    public func setHeartbeatGuard(_ on: Bool) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let isOn = state.heartbeatGuardOn ?? true
            if on {
                let waiting = (state.queued ?? []).contains { $0.action == .disableHeartbeatGuard }
                state.queued = (state.queued ?? []).filter { $0.action != .disableHeartbeatGuard }
                if !isOn {
                    state.heartbeatGuardOn = true
                    addEventLocked("heartbeatGuardOn", "Firefox heartbeat guard turned on")
                } else if waiting {
                    addEventLocked("cancelled", "Cancelled: turning off the Firefox heartbeat guard")
                }
            } else if isOn {
                guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                enqueueLocked(.disableHeartbeatGuard, summary: ConfigDiff.summary(for: .disableHeartbeatGuard, in: configLocked()))
                processQueueLocked(elapsed: 0)
            }
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Changing your mind is stricter, so cancelling a waiting change is instant.
    @discardableResult
    public func cancelPending(id: UUID) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            var queued = state.queued ?? []
            guard let index = queued.firstIndex(where: { $0.id == id }) else { throw EngineError.nothingPending }
            let removed = queued.remove(at: index)
            state.queued = queued
            addEventLocked("cancelled", "Cancelled: \(removed.summary)")
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Sets one tab's delay (seconds, 0 = none). Making it longer is stricter, so it is instant.
    /// Making it shorter is looser, so it waits for that tab's CURRENT delay.
    @discardableResult
    public func setDelay(_ area: LockArea, seconds: Int) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            guard area != .lock, (0...Self.maxDelaySeconds).contains(seconds) else { throw EngineError.invalidDelay }
            let wanted = TimeInterval(seconds)
            let current = delayLocked(area)
            func isThisAreasSetDelay(_ change: PendingChange) -> Bool {
                if case .setDelay(let other, _) = change.action { return other == area }
                return false
            }
            if wanted > current {
                state.delays = (state.delays ?? [:]).merging([area.rawValue: wanted]) { _, new in new }
                // A waiting "shorten" is now pointless (and could undo this).
                state.queued = (state.queued ?? []).filter { !isThisAreasSetDelay($0) }
                addEventLocked("delayLonger", "\(area.title) delay raised to \(delayText(seconds: seconds))")
            } else if wanted < current {
                guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                let action = PendingAction.setDelay(area: area, seconds: seconds)
                state.queued = (state.queued ?? []).filter { !isThisAreasSetDelay($0) }
                enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
                processQueueLocked(elapsed: 0)
            }
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Delay reductions. `percent` (100...1000): how long a shortening waits compared with the delay it
    /// shortens. `delaySeconds`: how long LOWERING the percentage (or this delay) waits (before the percentage
    /// stretches it). Raising either is instant; lowering either waits, and can't be started during curfew.
    /// nil leaves a value alone. The percentage is applied first.
    @discardableResult
    public func setDelayReduction(percent: Int?, delaySeconds: Int?) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            if let percent = percent, !(100...Self.maxReductionPercent).contains(percent) { throw EngineError.invalidPercent }
            if let seconds = delaySeconds, !(0...Self.maxDelaySeconds).contains(seconds) { throw EngineError.invalidDelay }

            if let percent = percent {
                let current = state.reductionPercent ?? 100
                state.queued = (state.queued ?? []).filter { if case .setReductionPercent = $0.action { return false }; return true }
                if percent > current {
                    state.reductionPercent = percent
                    addEventLocked("reductionStricter", "Delay reductions raised to \(percent)%")
                } else if percent < current {
                    guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                    let action = PendingAction.setReductionPercent(percent)
                    enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
                }
            }
            if let seconds = delaySeconds {
                let current = state.reductionDelay ?? Self.defaultReductionDelay
                state.queued = (state.queued ?? []).filter { if case .setReductionDelay = $0.action { return false }; return true }
                if seconds > current {
                    state.reductionDelay = seconds
                    addEventLocked("reductionStricter", "Delay for lowering the reduction raised to \(delayText(seconds: seconds))")
                } else if seconds < current {
                    guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                    let action = PendingAction.setReductionDelay(seconds)
                    enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
                }
            }
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Saves schedules / block list / protected extensions. Stricter parts apply at once;
    /// looser parts (removals, weaker schedules) are queued behind the delay.
    /// Returns false when part of it was refused because curfew is on (the stricter parts are still saved).
    @discardableResult
    public func updateConfig(_ proposed: Config) -> Bool {
        withLock {
            var accepted = true
            advanceLocked()
            var cleaned = proposed
            cleaned.blockedDomains = proposed.blockedDomains
                .map { HostsFile.normalize($0) }
                .filter { !$0.isEmpty }
            cleaned.protectedExtensions = FirefoxPolicy.sanitize(proposed.protectedExtensions)
            cleaned.pausedDomains = proposed.pausedDomains
                .map { HostsFile.normalize($0) }
                .filter { !$0.isEmpty }
            cleaned.windows = ItemSchedules.normalize(proposed.windows)

            let current = configLocked()
            // Items the user put back cancel their waiting removal.
            state.queued = (state.queued ?? []).filter {
                !ConfigDiff.isCancelled($0.action, current: current, proposed: cleaned)
            }

            let result = ConfigDiff.apply(current: current, proposed: cleaned)
            state.schedules = result.merged.schedules
            state.blockedApps = result.merged.blockedApps
            state.blockedDomains = result.merged.blockedDomains
            state.protectedExtensions = result.merged.protectedExtensions
            state.pausedApps = result.merged.pausedApps
            state.pausedDomains = result.merged.pausedDomains
            state.pausedExtensions = result.merged.pausedExtensions
            state.itemWindows = result.merged.windows
            if !result.loosening.isEmpty {
                if curfewBlocksLooseningLocked() {
                    accepted = false
                    addEventLocked("curfewBlocked", "Refused \(result.loosening.count) looser change(s) during curfew")
                } else {
                    for action in result.loosening {
                        enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: current))
                    }
                }
            }
            processQueueLocked(elapsed: 0)      // tabs with no delay apply their looser changes now
            persistLocked(force: true)
            return accepted
        }
    }

    /// Sets the curfew. Turning it on or widening it is instant. Turning it off or narrowing it waits
    /// the Curfew tab's delay, and (unlike every other looser change) can be requested during curfew.
    @discardableResult
    public func setCurfew(_ proposed: CurfewSettings) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            guard (0..<1440).contains(proposed.startMinute), (0..<1440).contains(proposed.endMinute),
                  proposed.startMinute != proposed.endMinute,
                  TimeZone(identifier: proposed.timeZoneID) != nil else { throw EngineError.invalidCurfew }
            let current = state.curfew ?? CurfewSettings()
            func isCurfewChange(_ change: PendingChange) -> Bool {
                if case .setCurfew = change.action { return true }
                return false
            }
            state.queued = (state.queued ?? []).filter { !isCurfewChange($0) }
            if proposed == current {
                // Nothing to change (this also cancels a waiting loosening).
            } else if proposed.isAtLeastAsStrict(as: current) {
                state.curfew = proposed
                addEventLocked("curfewStricter", proposed.enabled ? "Curfew set" : "Curfew settings saved (off)")
            } else {
                let action = PendingAction.setCurfew(proposed)
                enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
                processQueueLocked(elapsed: 0)
            }
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// The daemon calls this once it has started (or failed to start) the uninstall.
    public func consumeUninstallApproval() {
        withLock {
            state.uninstallApproved = false
            persistLocked(force: true)
        }
    }

    #if DEBUG
    /// Development escape hatch. Compiled out of release builds.
    public func devReset() {
        withLock {
            state.timer = nil
            state.queued = []
            state.curfew = nil
            if var ai = state.ai { ai.enabled = false; state.ai = ai }
            state.uninstallApproved = false
            state.protectionOn = false      // the escape hatch also frees the files
            state.delays = Dictionary(uniqueKeysWithValues: LockArea.tabs.map { ($0.rawValue, 60.0) })   // short delays so you can try the feature quickly
            state.bypassRemaining = 0
            state.reductionPercent = 100
            state.reductionDelay = 0
            addEventLocked("devReset", "Cleared by development kill switch")
            persistLocked(force: true)
        }
    }
    #endif

    // MARK: - Internals (all called with the lock held)

    func withLock<T>(_ body: () throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try body()
    }

    func advanceLocked() {
        let nowMono = source.monotonicNow()
        let elapsed = nowMono - lastMono
        lastMono = nowMono
        if elapsed > 0 { applyElapsed(elapsed) }
        reconcileTimeZoneLocked()
        expireSessionsLocked()
        autoStartSessionsLocked()
        calendarSessionsLocked()
    }

    private func applyElapsed(_ elapsed: TimeInterval) {
        guard elapsed > 0 else { return }
        if var timer = state.timer {
            timer.remaining -= elapsed
            state.timer = timer.remaining > 0 ? timer : nil
        }
        state.bypassRemaining = max(0, state.bypassRemaining - elapsed)

        processQueueLocked(elapsed: elapsed)
    }

    /// Counts the waiting changes down by `elapsed` and applies the ones that are due.
    /// `elapsed == 0` just applies anything whose delay is zero.
    func processQueueLocked(elapsed: TimeInterval) {
        guard let queued = state.queued, !queued.isEmpty else { return }
        // Quiet hours that pause waits: the countdown stands still (nothing is cancelled).
        let quiet = quietHoursLocked()
        let counted = (quiet.active && quiet.pausesDelays) ? 0 : elapsed
        var waiting: [PendingChange] = []
        var matured: [PendingChange] = []
        let linesBefore = state.rules?.lines ?? []
        let partnerSet = state.partner != nil
        for var change in queued {
            change.remaining -= counted
            if change.remaining > 0 {
                waiting.append(change)
            } else if partnerSet, change.action != .clearPartnerPassword, change.partnerApproved != true {
                change.remaining = 0                      // the delay is over; the partner still has to say yes
                change.awaitingPartner = true
                waiting.append(change)
            } else {
                matured.append(change)
            }
        }
        state.queued = waiting
        for change in matured { applyMaturedLocked(change) }
        recordRuleHistoryLocked(before: linesBefore, source: "delay ended")
    }

    /// The delay has passed: make the looser change real.
    func applyMaturedLocked(_ change: PendingChange) {
        switch change.action {
        case .unlock:
            return      // legacy, never queued any more
        case .removeSchedule(let id):
            state.schedules.removeAll { $0.id == id }
        case .replaceSchedule(let item):
            if let index = state.schedules.firstIndex(where: { $0.id == item.id }) {
                state.schedules[index] = item
            }
        case .removeApp(let app):
            state.blockedApps.removeAll { $0 == app }
            var paused = state.pausedApps ?? []
            if !paused.contains(app) { paused.append(app) }
            state.pausedApps = paused
        case .removeDomain(let domain):
            state.blockedDomains.removeAll { $0 == domain }
            var paused = state.pausedDomains ?? []
            if !paused.contains(domain) { paused.append(domain) }
            state.pausedDomains = paused
        case .removeExtension(let id):
            let all = state.protectedExtensions ?? []
            state.protectedExtensions = all.filter { $0.id != id }
            var paused = state.pausedExtensions ?? []
            if let gone = all.first(where: { $0.id == id }), !paused.contains(where: { $0.id == id }) {
                paused.append(gone)
            }
            state.pausedExtensions = paused
        case .addItemWindow(let window):
            var all = state.itemWindows ?? []
            all.removeAll { $0.id == window.id }
            all.append(window)
            state.itemWindows = all
        case .removeItemWindow(let window):
            state.itemWindows = (state.itemWindows ?? []).filter { $0.id != window.id }
        case .replaceItemWindow(let window):
            var all = state.itemWindows ?? []
            if let index = all.firstIndex(where: { $0.id == window.id }) { all[index] = window }
            state.itemWindows = all
        case .setDelay(let area, let seconds):
            state.delays = (state.delays ?? [:]).merging([area.rawValue: TimeInterval(seconds)]) { _, new in new }
        case .setCurfew(let settings):
            state.curfew = settings
        case .setReductionPercent(let percent):
            state.reductionPercent = percent
        case .setReductionDelay(let seconds):
            state.reductionDelay = seconds
        case .approveApp(let key):
            var approved = state.aiApproved ?? []
            if !approved.contains(key) { approved.append(key) }
            state.aiApproved = approved
        case .setAICriteria(let text):
            var ai = state.ai ?? AISettings()
            ai.criteria = text
            state.ai = ai
        case .disableAI:
            var ai = state.ai ?? AISettings()
            ai.enabled = false
            state.ai = ai
        case .clearAIKey:
            state.aiKey = nil
            var ai = state.ai ?? AISettings()
            ai.enabled = false
            state.ai = ai
        case .disableProtection:
            state.protectionOn = false
        case .enableLocalAI(let host, let model, let first):
            state.localAI = LocalAISettings(enabled: true, host: host, model: model, first: first)
        case .disableLocalAI:
            var local = state.localAI ?? LocalAISettings()
            local.enabled = false
            state.localAI = local
            if (state.aiKey ?? "").isEmpty {
                var ai = state.ai ?? AISettings()
                ai.enabled = false
                state.ai = ai
            }
        case .clearPartnerPassword:
            state.partner = nil
        case .disableHeartbeatGuard:
            state.heartbeatGuardOn = false
        case .removeDownloadRule(let text):
            var guardSettings = state.downloadGuard ?? DownloadGuardSettings()
            let kept = guardSettings.rules.first { $0.lowercased() == text.lowercased() }
            guardSettings.rules.removeAll { $0.lowercased() == text.lowercased() }
            // It stays in the list, greyed out, so it can be switched back on.
            if let kept = kept, !guardSettings.ghosts.contains(where: { $0.lowercased() == kept.lowercased() }) {
                guardSettings.ghosts.append(kept)
            }
            state.downloadGuard = guardSettings
        case .addRuleLine(let line):
            var rules = state.rules ?? RulesSettings()
            if !rules.lines.contains(line) { rules.lines.append(line) }
            rules.ghosts.removeAll { $0 == line }
            state.rules = rules
        case .removeRuleLine(let line):
            var rules = state.rules ?? RulesSettings()
            if let index = rules.lines.firstIndex(of: line) {
                let expanded = RuleParser.expandGroups(line, table: RuleParser.groupTable(rules.lines))
                let (kind, _) = RuleChange.kind(of: expanded, defs: RuleParser.buildDefs(rules.lines))
                rules.lines.remove(at: index)
                // A rule that restricted stays listed, paused, so it can be switched back on.
                if kind == .restricting, !rules.ghosts.contains(line) { rules.ghosts.append(line) }
                if rules.ghosts.count > 100 { rules.ghosts.removeFirst(rules.ghosts.count - 100) }
            }
            state.rules = rules
        case .disableDownloadGuard:
            var guardSettings = state.downloadGuard ?? DownloadGuardSettings()
            guardSettings.enabled = false
            state.downloadGuard = guardSettings
        case .setDownloadWindows(let windows):
            var guardSettings = state.downloadGuard ?? DownloadGuardSettings()
            guardSettings.windows = windows
            state.downloadGuard = guardSettings
        case .endDowntime:
            // Schedules stay paused until the windows that are open now would have ended; the next day's
            // downtime (or the next window) starts as usual. A running timer lock is not touched.
            let ruleLock = ruleLockLocked()
            state.bypassRemaining = max(state.bypassRemaining, scheduleEndsInLocked() ?? 0, ruleLock.active ? ruleLock.remaining : 0)
        case .disableSync:
            var sync = state.sync ?? SyncState()
            sync.enabled = false
            state.sync = sync
        case .endSession(let name):
            let now = clock.now()
            var log = state.focusLog ?? []
            for var run in (state.focusRuns ?? []) where run.name == name {
                run.endsAt = min(run.endsAt, now)
                log.append(run)
            }
            state.focusLog = Array(log.suffix(Self.focusLogCap))
            state.focusRuns = (state.focusRuns ?? []).filter { $0.name != name }
        case .uninstall:
            if computeStatus().isLocked {
                addEventLocked("uninstallDeferred", "Uninstall was ready but a lock is running, so it was dropped")
                return
            }
            state.uninstallApproved = true
        }
        addEventLocked("loosened", change.summary)
    }

    /// Seconds until the schedule locks open right now end (nil when no schedule is locking).
    func scheduleEndsInLocked() -> TimeInterval? {
        guard state.bypassRemaining <= 0 else { return nil }
        let now = clock.now()
        return state.schedules.compactMap { $0.secondsUntilEnd(at: now) }.max()
    }

    /// Curfew hours are on AND the curfew is set to refuse looser changes.
    func curfewBlocksLooseningLocked() -> Bool {
        let quiet = quietHoursLocked()
        // A strict focus session is a lock for as long as it runs: nothing that loosens can be started.
        return (quiet.active && quiet.blocksLoosening) || strictSessionEndsLocked() != nil
    }

    func curfewActiveLocked() -> Bool {
        quietHoursLocked().active
    }

    private func delayLocked(_ area: LockArea) -> TimeInterval {
        state.delays?[area.rawValue] ?? 0
    }

    func reductionFactorLocked() -> Double {
        1   // delay reductions were removed: shortening a delay waits that delay
    }

    func delayLocked(for action: PendingAction) -> TimeInterval {
        switch action {
        case .setDelay(let area, _):
            // Shortening a delay waits percent/100 of that delay's own current length.
            return delayLocked(area) * reductionFactorLocked()
        case .setReductionPercent, .setReductionDelay:
            return TimeInterval(state.reductionDelay ?? Self.defaultReductionDelay) * reductionFactorLocked()
        default:
            break
        }
        if let area = action.area { return delayLocked(area) }
        return LockArea.tabs.map { delayLocked($0) }.max() ?? 0
    }

    func configLocked() -> Config {
        Config(
            schedules: state.schedules, blockedApps: state.blockedApps,
            blockedDomains: state.blockedDomains,
            protectedExtensions: state.protectedExtensions ?? [],
            pausedApps: state.pausedApps ?? [],
            pausedDomains: state.pausedDomains ?? [],
            pausedExtensions: state.pausedExtensions ?? [],
            windows: state.itemWindows ?? []
        )
    }

    /// Adds a looser change to the queue with a fresh delay. The same change twice is ignored
    /// (it keeps its original countdown); a newer edit of the same schedule replaces the older one.
    func enqueueLocked(_ action: PendingAction, summary: String, minimumWait: TimeInterval = 0) {
        var queued = state.queued ?? []
        if queued.contains(where: { $0.action == action }) { return }
        if case .replaceSchedule(let item) = action {
            queued.removeAll { change in
                if case .replaceSchedule(let other) = change.action { return other.id == item.id }
                return false
            }
        }
        if case .replaceItemWindow(let window) = action {
            queued.removeAll { change in
                if case .replaceItemWindow(let other) = change.action { return other.id == window.id }
                return false
            }
        }
        let wait = max(delayLocked(for: action), minimumWait)
        queued.append(PendingChange(action: action, summary: summary, remaining: wait))
        state.queued = queued
        addEventLocked("requested", "\(summary) (\(wait > 0 ? "after " + delayText(seconds: Int(wait)) : "no delay"))")
    }

    func computeStatus() -> EngineStatus {
        let now = clock.now()
        var modes: [LockMode] = []
        var reasons: [String] = []
        var scheduleEnds: TimeInterval?
        let quietNow = quietHoursLocked()

        if let timer = state.timer {
            modes.append(timer.mode)
            reasons.append("timer")
        }
        if state.bypassRemaining <= 0 {
            for schedule in state.schedules {
                if let ends = schedule.secondsUntilEnd(at: now) {
                    modes.append(schedule.mode)
                    reasons.append("schedule: \(schedule.name)")
                    scheduleEnds = max(scheduleEnds ?? 0, ends)
                }
            }
        }

        let ruleLock = ruleLockLocked()
        if ruleLock.active {
            modes.append(.fullLock)
            reasons.append("rule: " + (ruleLock.names.first ?? "lock"))
            scheduleEnds = max(scheduleEnds ?? 0, ruleLock.remaining)
        }

        // There is only one kind of lock now (full lock). Older "block list" schedules and timers count as full locks too.
        let effective: LockMode? = modes.isEmpty ? nil : .fullLock
        return EngineStatus(
            isLocked: effective != nil,
            mode: effective,
            reason: reasons.joined(separator: ", "),
            timerRemaining: state.timer?.remaining,
            scheduleEndsIn: scheduleEnds,
            bypassRemaining: state.bypassRemaining,
            clockVerified: clock.isVerified,
            tamperSuspected: tamperSuspected,
            pending: state.queued ?? [],
            delays: Dictionary(uniqueKeysWithValues: LockArea.tabs.map { ($0.rawValue, delayLocked($0)) }),
            curfew: quietSettingsLocked(),
            curfewEndsIn: quietNow.active ? quietNow.remaining : nil,
            ai: state.ai ?? AISettings(),
            aiHasKey: aiCredentialLocked() != nil,
            aiTotal: aiPresentRecords().count,
            aiJudged: aiPresentRecords().filter { $0.verdict != nil }.count,
            aiBlockedCount: aiBlockedAppsLocked().count,
            aiProblem: aiProblem,
            protectionOn: state.protectionOn ?? true,
            heartbeatGuardOn: state.heartbeatGuardOn ?? true,
            downloadGuard: state.downloadGuard ?? DownloadGuardSettings(),
            reductionPercent: 100,
            reductionDelay: state.reductionDelay ?? Self.defaultReductionDelay,
            rules: state.rules ?? RulesSettings(),
            usageToday: usageViewsLocked(),
            ruleBlocked: ruleBlockedNamesLocked(scheduleRunning: scheduleEnds != nil),
            covers: coversLocked(running: scheduleEnds != nil),
            focusSessions: focusSessionViewsLocked(),
            streak: streakLocked(),
            now: now
        )
    }

    func addEventLocked(_ kind: String, _ detail: String) {
        if kind == "loosened" { noteLooseningLocked() }
        state.events.append(TamperEvent(at: clock.now(), kind: kind, detail: detail))
        if Self.reportKinds.contains(kind) {
            var log = state.history ?? []
            log.append(TamperEvent(at: clock.now(), kind: kind, detail: detail))
            if log.count > 600 { log.removeFirst(log.count - 600) }
            state.history = log
        }
        if state.events.count > Self.maxEvents {
            state.events.removeFirst(state.events.count - Self.maxEvents)
        }
    }

    func persistLocked(force: Bool) {
        let nowMono = source.monotonicNow()
        if !force && nowMono - lastPersistMono < Self.persistInterval { return }
        state.checkpoint = clock.checkpoint()
        do {
            try store.save(state)
            lastStoreError = nil
            lastPersistMono = nowMono
        } catch {
            lastStoreError = String(describing: error)
        }
    }
}
