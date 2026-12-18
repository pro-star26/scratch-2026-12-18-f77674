import Foundation

/// A recurring downtime window, e.g. weekdays 22:00 -> 07:00.
///
/// The window is evaluated in the time zone it was created in (`timeZoneID`), NOT the
/// Mac's current zone, so switching the system time zone does not move the window.
public struct Schedule: Codable, Equatable, Identifiable {
    public var id: UUID
    public var name: String
    /// Calendar weekday numbers: 1 = Sunday ... 7 = Saturday. For an overnight window
    /// the weekday is the day the window STARTS on.
    public var weekdays: Set<Int>
    public var startMinute: Int   // minutes after midnight, 0...1439
    public var endMinute: Int     // if <= startMinute the window runs past midnight
    public var mode: LockMode
    public var timeZoneID: String
    public var enabled: Bool

    public init(
        id: UUID = UUID(),
        name: String,
        weekdays: Set<Int>,
        startMinute: Int,
        endMinute: Int,
        mode: LockMode = .blockList,
        timeZoneID: String = TimeZone.current.identifier,
        enabled: Bool = true
    ) {
        self.id = id
        self.name = name
        self.weekdays = weekdays
        self.startMinute = startMinute
        self.endMinute = endMinute
        self.mode = mode
        self.timeZoneID = timeZoneID
        self.enabled = enabled
    }

    public func isActive(at date: Date) -> Bool {
        secondsUntilEnd(at: date) != nil
    }

    /// Seconds until the current window closes, or nil if the schedule is not active at `date`.
    public func secondsUntilEnd(at date: Date) -> TimeInterval? {
        guard enabled, startMinute != endMinute, let tz = TimeZone(identifier: timeZoneID) else { return nil }

        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = tz
        let c = cal.dateComponents([.weekday, .hour, .minute, .second], from: date)
        guard let weekday = c.weekday, let hour = c.hour, let minute = c.minute, let second = c.second else {
            return nil
        }
        let now = hour * 60 + minute

        let minutesLeft: Int
        if startMinute < endMinute {
            // Same-day window.
            guard weekdays.contains(weekday), now >= startMinute, now < endMinute else { return nil }
            minutesLeft = endMinute - now
        } else if now >= startMinute {
            // Overnight window, evening part: belongs to today's weekday.
            guard weekdays.contains(weekday) else { return nil }
            minutesLeft = (24 * 60 - now) + endMinute
        } else if now < endMinute {
            // Overnight window, morning part: belongs to yesterday's weekday.
            let previous = weekday == 1 ? 7 : weekday - 1
            guard weekdays.contains(previous) else { return nil }
            minutesLeft = endMinute - now
        } else {
            return nil
        }
        return TimeInterval(minutesLeft * 60 - second)
    }
}
