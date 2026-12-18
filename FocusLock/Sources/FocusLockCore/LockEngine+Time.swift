import Foundation

/// Where the Mac says it is, read from /etc/localtime so nothing cached in this process can hide a change.
public enum SystemTimeZone {
    public static func identifier() -> String? {
        if let target = try? FileManager.default.destinationOfSymbolicLink(atPath: "/etc/localtime"),
           let range = target.range(of: "zoneinfo/") {
            let id = String(target[range.upperBound...])
            if TimeZone(identifier: id) != nil { return id }
        }
        return TimeZone.autoupdatingCurrent.identifier
    }
}

extension LockEngine {
    /// A new time zone on the Mac only starts to count after it has been the Mac's zone for this long. Until then
    /// every rule, limit and day counter keeps using the zone it had, so changing the zone can't move a window or
    /// start a fresh day. (Travelling is fine: you are on the new time after a day.)
    public static let timeZoneSettleSeconds: TimeInterval = 24 * 3600

    func pinnedZoneLocked() -> TimeZone {
        state.pinnedTimeZone.flatMap { TimeZone(identifier: $0) } ?? TimeZone.current
    }

    /// The calendar rules and day counters use (always the pinned zone, always Gregorian).
    func pinnedCalendarLocked() -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = pinnedZoneLocked()
        return calendar
    }

    /// The zone in use now (for the app and for tests).
    public func pinnedTimeZoneID() -> String {
        withLock { pinnedZoneLocked().identifier }
    }

    /// The daemon calls this once at start so the rest of the process (date parsing, formatting) uses the pinned zone too.
    public func applyPinnedTimeZone() {
        withLock {
            lastZoneCheck = .distantPast
            reconcileTimeZoneLocked()
        }
    }

    /// Read the Mac's zone (at most every 10 seconds) and decide which zone counts.
    func reconcileTimeZoneLocked() {
        let now = clock.now()
        guard now.timeIntervalSince(lastZoneCheck) >= 10 else { return }
        lastZoneCheck = now
        let system = systemZoneID().flatMap { TimeZone(identifier: $0) != nil ? $0 : nil }
        var changed = false
        if let pinned = state.pinnedTimeZone {
            if let system = system, system != pinned {
                if state.pendingTimeZone != system {
                    state.pendingTimeZone = system
                    state.pendingTimeZoneSince = now
                    addEventLocked("timeZoneChanged", "The Mac moved from \(pinned) to \(system); rules keep using \(pinned) for 24 hours")
                    changed = true
                } else if let since = state.pendingTimeZoneSince, now.timeIntervalSince(since) >= Self.timeZoneSettleSeconds {
                    addEventLocked("timeZoneChanged", "Rules now use \(system)")
                    state.pinnedTimeZone = system
                    state.pendingTimeZone = nil
                    state.pendingTimeZoneSince = nil
                    changed = true
                }
            } else if state.pendingTimeZone != nil {
                state.pendingTimeZone = nil                      // back in the pinned zone: the change is forgotten
                state.pendingTimeZoneSince = nil
                changed = true
            }
        } else {
            state.pinnedTimeZone = system ?? TimeZone.current.identifier
            changed = true
        }
        let zone = pinnedZoneLocked()
        if NSTimeZone.default.identifier != zone.identifier { NSTimeZone.default = zone }
        if changed { persistLocked(force: true) }
    }
}
