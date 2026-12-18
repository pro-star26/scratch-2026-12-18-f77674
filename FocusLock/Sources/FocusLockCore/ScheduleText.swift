import Foundation

/// Human-readable text for schedules, shared by the settings window and the tests.
public enum ScheduleText {
    /// Display order for weekday buttons: Monday first. Values are Calendar weekday numbers (1 = Sunday).
    public static let weekdayOrder = [2, 3, 4, 5, 6, 7, 1]

    public static let shortNames: [Int: String] = [
        1: "Sun", 2: "Mon", 3: "Tue", 4: "Wed", 5: "Thu", 6: "Fri", 7: "Sat",
    ]

    public static func days(_ weekdays: Set<Int>) -> String {
        if weekdays.isEmpty { return "No days" }
        if weekdays.count == 7 { return "Every day" }
        if weekdays == Set([2, 3, 4, 5, 6]) { return "Weekdays" }
        if weekdays == Set([1, 7]) { return "Weekends" }
        return weekdayOrder
            .filter { weekdays.contains($0) }
            .compactMap { shortNames[$0] }
            .joined(separator: " ")
    }

    /// 0...1439 minutes after midnight -> "07:05".
    public static func time(_ minuteOfDay: Int) -> String {
        let clamped = max(0, min(minuteOfDay, 24 * 60 - 1))
        return String(format: "%02d:%02d", clamped / 60, clamped % 60)
    }

    /// "22:00 - 07:00 (next day)".
    public static func window(start: Int, end: Int) -> String {
        let base = time(start) + " - " + time(end)
        return end <= start ? base + " (next day)" : base
    }

    /// 90 -> "1 h 30 min", 20 -> "20 min", 120 -> "2 h".
    public static func duration(minutes: Int) -> String {
        let h = minutes / 60
        let m = minutes % 60
        if h == 0 { return "\(m) min" }
        if m == 0 { return "\(h) h" }
        return "\(h) h \(m) min"
    }
}
