#if os(macOS)
import Foundation
import Darwin
import FocusLockCore

/// Notices when FocusLock was not running while it should have been, and answers it.
///
/// - Every 10 s the daemon saves a small stamp (boot, time awake, whether a lock was on).
/// - At start it compares: the same boot but a gap of more than 45 s awake means the service was held down (killed, or
///   stopped along with its watchdog); a different boot with more than one start in between means the Mac started
///   without FocusLock (Safe Mode loads no third-party services, or the service failed to start).
/// - Either is recorded, and answered with a 30-minute full lock. An ordinary restart of the Mac is only noted.
/// Nothing here can stop Safe Mode; it makes using it cost something, and it leaves a record.
enum AliveWatch {
    static let penaltyMinutes = 30

    private static func path(_ supportDir: String) -> String { supportDir + "/alive.json" }

    static func writeStamp(supportDir: String, lockActive: Bool) {
        let stamp = AliveStamp(bootID: bootSession(), uptime: ProcessInfo.processInfo.systemUptime, wall: Date(), lockActive: lockActive)
        guard let data = try? JSONEncoder().encode(stamp) else { return }
        try? data.write(to: URL(fileURLWithPath: path(supportDir)), options: .atomic)
    }

    static func checkAtStart(engine: LockEngine, kit: GuardKit, supportDir: String) {
        defer { writeStamp(supportDir: supportDir, lockActive: false) }
        let previous = (try? Data(contentsOf: URL(fileURLWithPath: path(supportDir)))).flatMap { try? JSONDecoder().decode(AliveStamp.self, from: $0) }
        guard let previous = previous else { return }

        let boot = bootSession()
        var boots: Int?
        if previous.bootID != boot {
            let output = SystemLaunchControl.run("/usr/bin/last", ["reboot"]).output
            boots = LastReboot.count(output: output, since: previous.wall, now: Date())
        }
        let finding = ServiceGap.evaluate(previous: previous, bootID: boot, uptime: ProcessInfo.processInfo.systemUptime, bootsSincePrevious: boots)

        switch finding {
        case .none:
            return
        case .restarted(let whileLocked):
            if whileLocked { engine.recordEvent("restartedWhileLocked", "The Mac restarted while a lock was on; the lock carried on.") }
        case .stopped(let seconds):
            guard !kit.isStandingDown else { return }       // an install or an uninstall on purpose
            engine.recordEvent("serviceGap", "Focus Filter Suite was not running for about \(seconds) seconds while the Mac was awake.")
            respond(engine, "Focus Filter Suite was stopped")
        case .unseenBoots(let count):
            guard !kit.isStandingDown else { return }
            engine.recordEvent("unseenBoot", "The Mac started \(count) time(s) without Focus Filter Suite running (Safe Mode, or the service failed to start).")
            respond(engine, "The Mac started without Focus Filter Suite")
        }
    }

    private static func respond(_ engine: LockEngine, _ why: String) {
        do {
            _ = try engine.startTimer(minutes: penaltyMinutes, mode: .fullLock)
            engine.recordEvent("tamperLock", "\(why), so the Mac is locked for \(penaltyMinutes) minutes.")
        } catch {
            // A longer lock is already running: nothing to add.
        }
    }

    /// The id of this boot (it changes at every start of the Mac).
    private static func bootSession() -> String {
        var size = 0
        guard sysctlbyname("kern.bootsessionuuid", nil, &size, nil, 0) == 0, size > 0 else { return "unknown" }
        var buffer = [CChar](repeating: 0, count: size)
        guard sysctlbyname("kern.bootsessionuuid", &buffer, &size, nil, 0) == 0 else { return "unknown" }
        return String(cString: buffer)
    }
}
#endif
