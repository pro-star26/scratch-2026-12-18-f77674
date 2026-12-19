import Foundation

/// The suite's one way to write durations and clock times (SUITE-SPEC.md §8): `45 s`, `12 m`, `1 h 5 m`, `2 d 3 h`
/// (the largest two units, a zero second unit left out) and 24-hour `21:30`. Every screen on the Mac uses these.
public enum SuiteFormat {
    /// A length of time, the same way as the Pixel app and the extension: under a minute in seconds; otherwise rounded
    /// UP to whole minutes (so 12 m 5 s is `13 m` and a countdown never shows less time than is left), then the
    /// largest two of d, h, m with a zero second unit left out.
    public static func duration(_ seconds: TimeInterval) -> String {
        let total = max(0, Int(seconds.rounded(.up)))
        if total < 60 { return "\(total) s" }
        let minutes = (total + 59) / 60
        let units: [(Int, String)] = [(1440, "d"), (60, "h"), (1, "m")]
        let first = units.firstIndex { minutes >= $0.0 }!
        let (size, name) = units[first]
        var text = "\(minutes / size) \(name)"
        if first + 1 < units.count {
            let (nextSize, nextName) = units[first + 1]
            let rest = (minutes % size) / nextSize
            if rest > 0 { text += " \(rest) \(nextName)" }
        }
        return text
    }

    /// Whole minutes, the same way (`90` -> `1 h 30 m`).
    public static func minutes(_ minutes: Int) -> String { duration(TimeInterval(minutes * 60)) }

    /// A clock time, 24-hour: `09:05`, `21:30`.
    public static func time(_ date: Date, calendar: Calendar = .current) -> String {
        let parts = calendar.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0)
    }

    /// Minutes after midnight as a clock time (`1290` -> `21:30`).
    public static func time(minuteOfDay: Int) -> String {
        let m = ((minuteOfDay % 1440) + 1440) % 1440
        return String(format: "%02d:%02d", m / 60, m % 60)
    }

    /// "Applies in 12 m": a waiting change's row (SUITE-SPEC.md §8, the same words everywhere).
    public static func appliesIn(_ seconds: TimeInterval) -> String { "Applies in " + duration(seconds) }
    public static let waitingForPartner = "Waiting for partner"
}
