#if os(macOS)
import AppKit
import FocusLockCore

final class OverlayWindow: NSWindow {
    // Borderless windows refuse key status by default, which would stop the button working.
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { true }
}

/// Where the block screen's look is chosen (Settings > Look).
enum BlockScreenStyle {
    static let blackKey = "blockScreenPureBlack"
    /// The suite's dark background #111113, or pure black when chosen under Look.
    static var background: NSColor {
        UserDefaults.standard.bool(forKey: blackKey) ? .black : Theme.hex(0x111113)
    }
}

/// The block screen for a full lock (SUITE-SPEC.md §8), on every display; the controls are on the first screen.
/// Centred: icon, "This Mac is blocked", the reason, time left in title size with tabular digits, then Why, and one
/// quiet link "Ask for more time" when the lock is downtime (a loosening request that waits the delay as usual).
/// A running timer lock can't be ended early, so it has no link. There is no "Go back": with the whole Mac locked
/// there is nothing to go back to.
final class OverlayController: NSObject {
    private var windows: [OverlayWindow] = []
    private let iconView = NSImageView()
    private let titleLabel = NSTextField(labelWithString: "This Mac is blocked")
    private let countdownLabel = NSTextField(labelWithString: "")
    private let reasonLabel = NSTextField(wrappingLabelWithString: "")
    private let whyLabel = NSTextField(wrappingLabelWithString: "")
    private let errorLabel = NSTextField(labelWithString: "")
    private let whyButton = NSButton(title: "Why", target: nil, action: nil)
    private let endButton = NSButton(title: "Ask for more time", target: nil, action: nil)
    private let cancelEndButton = NSButton(title: "Cancel", target: nil, action: nil)
    private let endLabel = NSTextField(labelWithString: "")
    private var why = ""

    /// Set by the app: ask the daemon to end the downtime / cancel that request.
    var onEndDowntime: (() -> Void)?
    var onCancelEnd: (() -> Void)?

    var isVisible: Bool { !windows.isEmpty }

    private static let white = Theme.hex(0xF4F4F6)
    private static let muted = Theme.hex(0xA4A4AB)

    override init() {
        super.init()
        iconView.image = NSImage(named: NSImage.applicationIconName)
        iconView.imageScaling = .scaleProportionallyUpOrDown
        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.widthAnchor.constraint(equalToConstant: 64).isActive = true
        iconView.heightAnchor.constraint(equalToConstant: 64).isActive = true
        titleLabel.font = .systemFont(ofSize: 17, weight: .semibold)      // headline
        titleLabel.textColor = Self.white
        reasonLabel.font = .systemFont(ofSize: 15)                         // body, muted
        reasonLabel.textColor = Self.muted
        reasonLabel.alignment = .center
        reasonLabel.preferredMaxLayoutWidth = 420
        countdownLabel.font = .monospacedDigitSystemFont(ofSize: 28, weight: .semibold)   // title, tabular digits
        countdownLabel.textColor = Self.white
        whyLabel.font = .systemFont(ofSize: 13)
        whyLabel.textColor = Self.muted
        whyLabel.alignment = .center
        whyLabel.preferredMaxLayoutWidth = 420
        whyLabel.isHidden = true
        errorLabel.font = .systemFont(ofSize: 13)
        errorLabel.textColor = Theme.hex(0xFF6961)
        endLabel.font = .monospacedDigitSystemFont(ofSize: 13, weight: .regular)
        endLabel.textColor = Theme.hex(0xFFA53D)                           // waiting: orange
        whyButton.bezelStyle = .rounded
        whyButton.target = self
        whyButton.action = #selector(whyTapped)
        endButton.isBordered = false
        endButton.attributedTitle = NSAttributedString(string: "Ask for more time", attributes: [
            .foregroundColor: Self.muted, .font: NSFont.systemFont(ofSize: 13), .underlineStyle: NSUnderlineStyle.single.rawValue,
        ])
        endButton.target = self
        endButton.action = #selector(endTapped)
        cancelEndButton.bezelStyle = .rounded
        cancelEndButton.target = self
        cancelEndButton.action = #selector(cancelTapped)
        endButton.isHidden = true
        cancelEndButton.isHidden = true
        endLabel.isHidden = true
    }

    @objc private func whyTapped() {
        whyLabel.stringValue = why
        whyLabel.isHidden.toggle()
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
        countdownLabel.stringValue = remaining.map { SuiteFormat.duration($0) + " left" } ?? ""
        reasonLabel.stringValue = Self.plainReason(reason)
        why = canEnd
            ? "Downtime from your schedule. Asking for more time is a loosening, so it waits your delay like any other."
            : "A lock that was started on purpose. It can't be ended early, on this Mac or through sync."
        let waiting = endWaiting != nil
        endButton.isHidden = !(canEnd && !waiting)
        cancelEndButton.isHidden = !waiting
        endLabel.isHidden = !waiting
        if let left = endWaiting {
            endLabel.stringValue = SuiteFormat.appliesIn(left)
        }
    }

    func showError(_ message: String) {
        errorLabel.textColor = Theme.ns.red
        errorLabel.stringValue = message
    }

    static func format(_ seconds: TimeInterval) -> String { SuiteFormat.duration(seconds) }

    /// The engine's reason without its internal prefixes ("rule: ...").
    static func plainReason(_ reason: String) -> String {
        var text = reason
        if text.hasPrefix("rule:") { text = "Rule: " + text.dropFirst(5).trimmingCharacters(in: .whitespaces) }
        return text.isEmpty ? "Everything is blocked until the time below." : text
    }

    // MARK: - Private

    private func rebuildWindows() {
        windows.forEach { $0.orderOut(nil) }
        windows.removeAll()

        for (index, screen) in NSScreen.screens.enumerated() {
            let window = OverlayWindow(contentRect: screen.frame, styleMask: .borderless, backing: .buffered, defer: false)
            window.level = .screenSaver
            window.backgroundColor = BlockScreenStyle.background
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
        let stack = NSStackView(views: [iconView, titleLabel, reasonLabel, countdownLabel, whyButton, whyLabel, endButton, endLabel, cancelEndButton, errorLabel])
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 12
        stack.setCustomSpacing(20, after: countdownLabel)
        stack.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: container.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: container.centerYAnchor),
        ])
    }
}
#endif
