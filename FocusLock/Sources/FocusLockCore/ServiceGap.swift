import Foundation

/// A small note the daemon saves every ten seconds, so the next start can tell how long it was away and why.
public struct AliveStamp: Codable, Equatable {
    public var bootID: String
    /// Seconds the Mac had been awake since it started (sleep does not count).
    public var uptime: TimeInterval
    public var wall: Date
    /// A lock, quiet hours or downtime was in force.
    public var lockActive: Bool

    public init(bootID: String, uptime: TimeInterval, wall: Date, lockActive: Bool) {
        self.bootID = bootID
        self.uptime = uptime
        self.wall = wall
        self.lockActive = lockActive
    }
}

public enum GapFinding: Equatable {
    case none
    /// The service was not running for this long while the Mac stayed awake and on (it was killed or stopped).
    case stopped(seconds: Int)
    /// A normal restart of the Mac.
    case restarted(whileLocked: Bool)
    /// The Mac started this many times without FocusLock running (Safe Mode, or the service failed to start).
    case unseenBoots(count: Int)
}

public enum ServiceGap {
    /// launchd restarts a killed service after about 10 s and the watchdog checks every 5 s, so anything longer than
    /// this means the repair itself was held off.
    public static let tolerance: TimeInterval = 45

    /// `bootsSincePrevious` is how many times the Mac started since the previous stamp, this start included
    /// (nil when that can't be worked out).
    public static func evaluate(previous: AliveStamp?, bootID: String, uptime: TimeInterval, bootsSincePrevious: Int?) -> GapFinding {
        guard let previous = previous else { return .none }
        if previous.bootID == bootID {
            let gap = uptime - previous.uptime
            return gap > tolerance ? .stopped(seconds: Int(gap.rounded())) : .none
        }
        if let boots = bootsSincePrevious, boots >= 2 { return .unseenBoots(count: boots - 1) }
        return .restarted(whileLocked: previous.lockActive)
    }
}

public enum LastReboot {
    /// Counts the "reboot" lines of `last reboot` that are newer than `since`. The lines have no year
    /// ("reboot ~ Tue Dec 15 08:00"), so the current year is assumed (or the one before, if that would be in the future).
    /// Returns nil when no line could be read, so a Mac whose `last` prints nothing never causes a false alarm.
    public static func count(output: String, since: Date, now: Date, calendar: Calendar = .current) -> Int? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = calendar.timeZone
        formatter.dateFormat = "yyyy EEE MMM d HH:mm"
        let year = calendar.component(.year, from: now)
        var read = 0
        var newer = 0
        for line in output.split(separator: "\n") {
            let words = line.split(separator: " ", omittingEmptySubsequences: true).map(String.init)
            guard words.first == "reboot", let tilde = words.firstIndex(of: "~"), words.count >= tilde + 5 else { continue }
            let when = words[(tilde + 1)...(tilde + 4)].joined(separator: " ")
            var date = formatter.date(from: "\(year) \(when)")
            if let candidate = date, candidate > now.addingTimeInterval(86_400) { date = formatter.date(from: "\(year - 1) \(when)") }
            guard let moment = date else { continue }
            read += 1
            if moment > since { newer += 1 }
        }
        return read == 0 ? nil : newer
    }
}
