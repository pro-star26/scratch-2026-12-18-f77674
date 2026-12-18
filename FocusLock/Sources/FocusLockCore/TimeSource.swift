import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

/// The engine never calls the system clock directly. Everything goes through this
/// protocol so tests can simulate sleeping, rebooting and clock tampering.
public protocol TimeSource: AnyObject {
    /// Seconds on a clock that never goes backwards, keeps counting while the Mac
    /// sleeps, and ignores the user changing the date/time. Resets to ~0 at boot.
    func monotonicNow() -> TimeInterval

    /// The system wall clock. UNTRUSTED: the user can change it at any time.
    func wallNow() -> Date

    /// An identifier that changes on every reboot.
    func bootID() -> String
}

public final class SystemTimeSource: TimeSource {
    public init() {}

    public func monotonicNow() -> TimeInterval {
        #if canImport(Darwin)
        // mach_continuous_time keeps ticking through sleep (mach_absolute_time does not),
        // and is not affected by settimeofday / System Settings date changes.
        var info = mach_timebase_info_data_t()
        mach_timebase_info(&info)
        let ticks = mach_continuous_time()
        let nanos = Double(ticks) * Double(info.numer) / Double(info.denom)
        return nanos / 1_000_000_000
        #else
        var ts = timespec()
        clock_gettime(CLOCK_BOOTTIME, &ts)
        return Double(ts.tv_sec) + Double(ts.tv_nsec) / 1_000_000_000
        #endif
    }

    public func wallNow() -> Date { Date() }

    public func bootID() -> String {
        #if canImport(Darwin)
        var size = 0
        guard sysctlbyname("kern.bootsessionuuid", nil, &size, nil, 0) == 0, size > 0 else {
            return "unknown-boot"
        }
        var buffer = [CChar](repeating: 0, count: size)
        guard sysctlbyname("kern.bootsessionuuid", &buffer, &size, nil, 0) == 0 else {
            return "unknown-boot"
        }
        return String(cString: buffer)
        #else
        let raw = (try? String(contentsOfFile: "/proc/sys/kernel/random/boot_id", encoding: .utf8)) ?? "unknown-boot"
        return raw.trimmingCharacters(in: .whitespacesAndNewlines)
        #endif
    }
}
