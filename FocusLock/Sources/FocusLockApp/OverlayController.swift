#if os(macOS)
import AppKit

final class OverlayWindow: NSWindow {
    // Borderless windows refuse key status by default, which would stop the button working.
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { true }
}

/// Full-screen black cover on every display, shown for "full lock". The controls live on the
/// first screen only. There is no unlock button: a running lock cannot be ended early.
final class OverlayController: NSObject {
    private var windows: [OverlayWindow] = []
    private let titleLabel = NSTextField(labelWithString: "Locked")
    private let countdownLabel = NSTextField(labelWithString: "--:--")
    private let reasonLabel = NSTextField(labelWithString: "")
    private let errorLabel = NSTextField(labelWithString: "")
    private let endButton = NSButton(title: "End downtime early...", target: nil, action: nil)
    private let cancelEndButton = NSButton(title: "Cancel", target: nil, action: nil)
    private let endLabel = NSTextField(labelWithString: "")

    /// Set by the app: ask the daemon to end the downtime / cancel that request.
    var onEndDowntime: (() -> Void)?
    var onCancelEnd: (() -> Void)?

    var isVisible: Bool { !windows.isEmpty }

    override init() {
        super.init()
        titleLabel.font = .systemFont(ofSize: 28, weight: .medium)
        titleLabel.textColor = .white
        countdownLabel.font = .monospacedDigitSystemFont(ofSize: 96, weight: .ultraLight)
        countdownLabel.textColor = .white
        reasonLabel.font = .systemFont(ofSize: 15)
        reasonLabel.textColor = NSColor.white.withAlphaComponent(0.6)
        errorLabel.font = .systemFont(ofSize: 13)
        errorLabel.textColor = NSColor.systemRed
        endLabel.font = .systemFont(ofSize: 15)
        endLabel.textColor = NSColor.white.withAlphaComponent(0.8)
        endButton.bezelStyle = .rounded
        endButton.target = self
        endButton.action = #selector(endTapped)
        cancelEndButton.bezelStyle = .rounded
        cancelEndButton.target = self
        cancelEndButton.action = #selector(cancelTapped)
        endButton.isHidden = true
        cancelEndButton.isHidden = true
        endLabel.isHidden = true
    }

    @objc private func endTapped() { onEndDowntime?() }
    @objc private func cancelTapped() { onCancelEnd?() }

    func show() {
        guard !isVisible else { return }
        rebuildWindows()
        // Hides Dock and menu bar, blocks Cmd-Tab, Force Quit and logout while we are frontmost.
        NSApp.presentationOptions = [
            .hideDock, .hideMenuBar, .disableProcessSwitching,
            .disableForceQuit, .disableSessionTermination, .disableHideApplication,
        ]
        NSApp.activate(ignoringOtherApps: true)
    }

    func hide() {
        windows.forEach { $0.orderOut(nil) }
        windows.removeAll()
        errorLabel.stringValue = ""
        NSApp.presentationOptions = []
    }

    /// Screens were plugged in or out: rebuild so every display stays covered.
    func rebuildIfVisible() {
        guard isVisible else { return }
        rebuildWindows()
    }

    /// Called every second so the overlay keeps the front even if something steals focus.
    func reassert() {
        guard isVisible else { return }
        NSApp.activate(ignoringOtherApps: true)
        windows.forEach { $0.orderFrontRegardless() }
        if let first = windows.first, !first.isKeyWindow {
            first.makeKeyAndOrderFront(nil)
        }
    }

    /// `canEnd`: only downtime (a schedule) is running, so it can be asked to end early.
    /// `endWaiting`: seconds left of the delay of a request that has been made, if any.
    func update(remaining: TimeInterval?, reason: String, canEnd: Bool = false, endWaiting: TimeInterval? = nil) {
        countdownLabel.stringValue = remaining.map(Self.format) ?? "--:--"
        reasonLabel.stringValue = reason
        let waiting = endWaiting != nil
        endButton.isHidden = !(canEnd && !waiting)
        cancelEndButton.isHidden = !waiting
        endLabel.isHidden = !waiting
        if let left = endWaiting {
            endLabel.stringValue = "Downtime ends early in \(Self.format(left))"
        }
    }

    func showError(_ message: String) {
        errorLabel.textColor = NSColor.systemRed
        errorLabel.stringValue = message
    }

    static func format(_ seconds: TimeInterval) -> String {
        let total = max(0, Int(seconds.rounded(.up)))
        let h = total / 3600
        let m = (total % 3600) / 60
        let s = total % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%02d:%02d", m, s)
    }

    // MARK: - Private

    private func rebuildWindows() {
        windows.forEach { $0.orderOut(nil) }
        windows.removeAll()

        for (index, screen) in NSScreen.screens.enumerated() {
            let window = OverlayWindow(contentRect: screen.frame, styleMask: .borderless, backing: .buffered, defer: false)
            window.level = .screenSaver
            window.backgroundColor = .black
            window.isOpaque = true
            window.hasShadow = false
            window.isReleasedWhenClosed = false
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary, .ignoresCycle]
            window.setFrame(screen.frame, display: true)

            let container = NSView(frame: NSRect(origin: .zero, size: screen.frame.size))
            if index == 0 { install(controlsIn: container) }
            window.contentView = container
            window.orderFrontRegardless()
            windows.append(window)
        }
        windows.first?.makeKeyAndOrderFront(nil)
    }

    private func install(controlsIn container: NSView) {
        let stack = NSStackView(views: [titleLabel, countdownLabel, reasonLabel, endButton, endLabel, cancelEndButton, errorLabel])
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: container.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: container.centerYAnchor),
        ])
    }
}
#endif
