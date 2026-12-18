import Foundation
@testable import FocusLockCore

/// A fake machine clock. `real` is true time (what the network would say);
/// `wallOffset` is how far the user has moved the system date/time.
final class ManualTimeSource: TimeSource {
    private(set) var mono: TimeInterval = 1_000
    /// 2027-01-15 08:00:00 UTC, a Friday.
    var real = Date(timeIntervalSince1970: 1_800_000_000)
    var wallOffset: TimeInterval = 0
    private var bootCount = 1

    func monotonicNow() -> TimeInterval { mono }
    func wallNow() -> Date { real.addingTimeInterval(wallOffset) }
    func bootID() -> String { "boot-\(bootCount)" }

    /// Real time passes (the Mac may be asleep for part of it; continuous time counts that too).
    func advance(_ seconds: TimeInterval) {
        mono += seconds
        real = real.addingTimeInterval(seconds)
    }

    /// Mac was off for `downtime`, then booted and has been up for `uptime`.
    func reboot(downtime: TimeInterval, uptime: TimeInterval = 5) {
        bootCount += 1
        mono = uptime
        real = real.addingTimeInterval(downtime + uptime)
    }
}

final class StubNetwork: NetworkTimeProvider {
    private let time: ManualTimeSource
    var online = true

    init(time: ManualTimeSource) { self.time = time }

    func fetchTime() -> Date? { online ? time.real : nil }
}

/// A fake machine with an engine on it. `restart()` simulates the daemon starting again
/// (after a crash or a reboot) with the same saved state.
final class Rig {
    /// The delay every tab is given by default in tests (the real default is 0 = instant).
    static let delay: TimeInterval = 1800

    let time = ManualTimeSource()
    let net: StubNetwork
    let store = InMemoryStateStore()
    var engine: LockEngine

    /// `delay` is applied to every tab (raising a delay is instant). Pass 0 for the real default.
    init(online: Bool = true, delay: TimeInterval = Rig.delay) throws {
        net = StubNetwork(time: time)
        net.online = online
        engine = try LockEngine(source: time, network: net, store: store)
        if delay > 0 {
            for area in LockArea.tabs { try engine.setDelay(area, seconds: Int(delay)) }
        }
    }

    func restart() throws {
        engine = try LockEngine(source: time, network: net, store: store)
    }

    /// Verified clock, nothing locked yet.
    func prepare() throws {
        engine.resyncClock()
    }

    /// Verified clock + a running timer: the usual starting point.
    func startLockedTimer(minutes: Int = 20, mode: LockMode = .blockList) throws {
        engine.resyncClock()
        try engine.startTimer(minutes: minutes, mode: mode)
    }
}

func date(_ y: Int, _ mo: Int, _ d: Int, _ h: Int, _ mi: Int, tz: String = "UTC") -> Date {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = TimeZone(identifier: tz)!
    return cal.date(from: DateComponents(year: y, month: mo, day: d, hour: h, minute: mi))!
}
