#if os(macOS)
import AppKit
import FocusLockCore

/// Asks "what are you here for?" when an `intent` app has just been closed, and opens a short session when you
/// answer. Also gives a heads-up a minute before a session ends.
final class IntentPrompter {
    private let client: DaemonClient
    private let toast: Toast
    private var asking = false
    /// The newest attempt we were told "not now" about, per app.
    private var dismissedAt: [String: Date] = [:]
    private var warned = Set<String>()

    init(client: DaemonClient, toast: Toast) {
        self.client = client
        self.toast = toast
    }

    /// Called every couple of seconds.
    func check() {
        guard !asking else { return }
        client.intentView { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self, !self.asking, case .success(let view) = result else { return }
                self.warnAboutEndings(view.sessions)
                if let prompt = view.prompts.first(where: { $0.at > (self.dismissedAt[$0.id] ?? .distantPast) }) { self.ask(prompt) }
            }
        }
    }

    private func warnAboutEndings(_ sessions: [IntentSession]) {
        let now = Date()
        for session in sessions {
            let left = session.endsAt.timeIntervalSince(now)
            let key = session.id + "@" + String(Int(session.endsAt.timeIntervalSince1970))
            guard left > 0, left <= 60, !warned.contains(key) else { continue }
            warned.insert(key)
            toast.show(title: "\(session.spec) closes in about a minute", message: "Save your work. After that it asks again what you are here for.")
        }
        if warned.count > 200 { warned.removeAll() }
    }

    private func ask(_ prompt: IntentPrompt) {
        asking = true
        defer { asking = false }
        NSApp.activate(ignoringOtherApps: true)

        let alert = NSAlert()
        alert.messageText = prompt.expired ? "Your time in \(prompt.spec) is up" : "What are you opening \(prompt.spec) for?"
        alert.informativeText = prompt.expired
            ? "Do you need more? Say what for, and for how long."
            : "It stays closed until you say what it is for and how long you need. Then it opens for that long."

        let purposes = NSPopUpButton(frame: NSRect(x: 0, y: 32, width: 260, height: 26), pullsDown: false)
        purposes.addItems(withTitles: IntentChoices.purposes)
        let minutes = NSPopUpButton(frame: NSRect(x: 0, y: 0, width: 260, height: 26), pullsDown: false)
        minutes.addItems(withTitles: IntentChoices.minutes.map { "\($0) minutes" })
        let box = NSView(frame: NSRect(x: 0, y: 0, width: 260, height: 60))
        box.addSubview(purposes)
        box.addSubview(minutes)
        alert.accessoryView = box
        alert.addButton(withTitle: prompt.expired ? "Another session" : "Open \(prompt.spec)")
        alert.addButton(withTitle: "Not now")

        guard alert.runModal() == .alertFirstButtonReturn else {
            dismissedAt[prompt.id] = prompt.at
            return
        }
        let purpose = purposes.titleOfSelectedItem ?? IntentChoices.purposes[0]
        let chosen = IntentChoices.minutes[max(0, min(minutes.indexOfSelectedItem, IntentChoices.minutes.count - 1))]
        client.startIntent(spec: prompt.spec, purpose: purpose, minutes: chosen) { [weak self] result in
            DispatchQueue.main.async {
                switch result {
                case .success: self?.open(prompt.spec)
                case .failure(let error): self?.toast.show(title: "Couldn't start the session", message: String(describing: error))
                }
            }
        }
    }

    /// Opens the app again once its session has started.
    private func open(_ spec: String) {
        let workspace = NSWorkspace.shared
        var url: URL?
        if spec.contains("."), !spec.contains(" ") { url = workspace.urlForApplication(withBundleIdentifier: spec) }
        if url == nil, let path = AppLocator.find(spec) { url = URL(fileURLWithPath: path) }
        guard let found = url else {
            toast.show(title: "\(spec) is allowed now", message: "Open it yourself: Focus Filter Suite couldn't find where it is installed.")
            return
        }
        workspace.openApplication(at: found, configuration: NSWorkspace.OpenConfiguration()) { _, _ in }
    }
}
#endif
