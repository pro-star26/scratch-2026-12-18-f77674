#if os(macOS)
import AppKit

/// Small blocking dialogs, used by both the menu-bar menu and the settings window.
enum Dialogs {
    static func prompt(title: String, message: String, secure: Bool, placeholder: String = "") -> String? {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = message
        alert.addButton(withTitle: "OK")
        alert.addButton(withTitle: "Cancel")
        let frame = NSRect(x: 0, y: 0, width: 260, height: 24)
        let field: NSTextField = secure ? NSSecureTextField(frame: frame) : NSTextField(frame: frame)
        field.placeholderString = placeholder
        alert.accessoryView = field
        alert.window.initialFirstResponder = field
        return alert.runModal() == .alertFirstButtonReturn ? field.stringValue : nil
    }

    /// For rules that end in `friction`: a typed reason, asked again until it is long enough. nil = cancelled.
    static func askReason(for lines: [String], minLength: Int) -> String? {
        var note = ""
        while true {
            let list = lines.prefix(4).map { "- " + $0 }.joined(separator: "\n")
            let message = (note.isEmpty ? "" : note + "\n\n")
                + "These rules have friction:\n\(list)\n\nSay why you want to loosen them (at least \(minLength) characters). It is kept in your weekly report. After this you wait 60 seconds and confirm once more."
            guard let answer = prompt(title: "Why loosen this?", message: message, secure: false, placeholder: "My reason") else { return nil }
            let text = answer.trimmingCharacters(in: .whitespacesAndNewlines)
            if text.count >= minLength { return text }
            note = "That was too short."
        }
    }

    /// A dialog whose first button only works after `seconds` have counted down.
    static func countdownConfirm(title: String, message: String, seconds: Int, go: String, stop: String) -> Bool {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = message
        let goButton = alert.addButton(withTitle: "\(go) (\(seconds)s)")
        alert.addButton(withTitle: stop)
        goButton.isEnabled = false
        var left = seconds
        let timer = Timer(timeInterval: 1, repeats: true) { timer in
            left -= 1
            if left <= 0 {
                goButton.title = go
                goButton.isEnabled = true
                timer.invalidate()
            } else {
                goButton.title = "\(go) (\(left)s)"
            }
        }
        RunLoop.main.add(timer, forMode: .common)
        let response = alert.runModal()
        timer.invalidate()
        return response == .alertFirstButtonReturn
    }

    static func confirm(title: String, message: String, yes: String, no: String) -> Bool {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = message
        alert.addButton(withTitle: yes)
        alert.addButton(withTitle: no)
        return alert.runModal() == .alertFirstButtonReturn
    }

    static func alert(_ message: String) {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = message
        alert.runModal()
    }
}
#endif
