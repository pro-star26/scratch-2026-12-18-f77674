#if os(macOS)
import EventKit
import FocusLockCore

/// Calendar sessions (SUITE-SPEC.md §10): `session NAME when calendar "Study"`. The daemon runs as root and can't read
/// the user's calendar, so the app reads it with EventKit and reports the events running now (and starting within the
/// hour). Access is asked for only once a session line says `when calendar`.
final class CalendarWatcher {
    private let store = EKEventStore()
    private var asked = false
    private(set) var allowed = false

    static func authorized() -> Bool {
        let status = EKEventStore.authorizationStatus(for: .event)
        if #available(macOS 14.0, *) { return status == .fullAccess }
        return status == .authorized
    }

    /// Asks once (macOS shows its own prompt); later calls only report what was chosen.
    func requestAccess() {
        allowed = Self.authorized()
        guard !allowed, !asked else { return }
        asked = true
        let done: (Bool, Error?) -> Void = { [weak self] granted, _ in DispatchQueue.main.async { self?.allowed = granted } }
        if #available(macOS 14.0, *) {
            store.requestFullAccessToEvents(completion: done)
        } else {
            store.requestAccess(to: .event, completion: done)
        }
    }

    /// Events running now or starting within the hour; nil without access.
    func events(now: Date = Date()) -> [CalendarEventInfo]? {
        guard Self.authorized() else { return nil }
        let predicate = store.predicateForEvents(withStart: now.addingTimeInterval(-24 * 3600), end: now.addingTimeInterval(3600), calendars: nil)
        return store.events(matching: predicate)
            .filter { !$0.isAllDay && $0.endDate > now && $0.startDate < now.addingTimeInterval(3600) }
            .prefix(50)
            .map { CalendarEventInfo(title: $0.title ?? "", start: $0.startDate, end: $0.endDate) }
    }
}
#endif
