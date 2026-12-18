#if os(macOS)
import AppKit
import UserNotifications

/// Real macOS notifications (they also sit in Notification Center). Inside a proper .app this uses the system
/// notification API; when FocusLock runs as a bare executable (during development) that API would crash, so it asks
/// macOS to show the notification through a one-line AppleScript instead.
final class Notifier {
    private var asked = false
    private var bundled: Bool { Bundle.main.bundleIdentifier != nil && Bundle.main.bundleURL.pathExtension == "app" }

    func notify(title: String, message: String) {
        if bundled {
            let center = UNUserNotificationCenter.current()
            if !asked {
                asked = true
                center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
            }
            let content = UNMutableNotificationContent()
            content.title = title
            content.body = message
            content.sound = .default
            center.add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
        } else {
            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/usr/bin/osascript")
            // Title and message travel as arguments, never inside the script text.
            process.arguments = ["-e", "on run argv", "-e", "display notification (item 2 of argv) with title (item 1 of argv)",
                                 "-e", "end run", title, message]
            try? process.run()
        }
    }
}
#endif
