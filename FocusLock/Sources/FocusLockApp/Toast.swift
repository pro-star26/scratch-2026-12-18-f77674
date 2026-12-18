#if os(macOS)
import AppKit

/// A small message in the top-right corner that fades after a few seconds: no permission needed, never steals focus.
final class Toast {
    private var panel: NSPanel?
    private var queue: [(String, String)] = []
    private var showing = false

    func show(title: String, message: String) {
        queue.append((title, message))
        if !showing { next() }
    }

    private func next() {
        guard !queue.isEmpty, let screen = NSScreen.main else { showing = false; return }
        showing = true
        let (title, message) = queue.removeFirst()

        let width: CGFloat = 340, height: CGFloat = 78
        let area = screen.visibleFrame
        let frame = NSRect(x: area.maxX - width - 16, y: area.maxY - height - 16, width: width, height: height)
        let panel = NSPanel(contentRect: frame, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        panel.level = .statusBar
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.ignoresMouseEvents = true
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]

        let box = NSVisualEffectView(frame: NSRect(origin: .zero, size: frame.size))
        box.material = .hudWindow
        box.state = .active
        box.wantsLayer = true
        box.layer?.cornerRadius = 12

        let titleLabel = NSTextField(labelWithString: title)
        titleLabel.font = NSFont.boldSystemFont(ofSize: 13)
        titleLabel.frame = NSRect(x: 14, y: height - 30, width: width - 28, height: 18)
        let body = NSTextField(wrappingLabelWithString: message)
        body.font = NSFont.systemFont(ofSize: 11)
        body.textColor = .secondaryLabelColor
        body.frame = NSRect(x: 14, y: 8, width: width - 28, height: height - 42)
        box.addSubview(titleLabel)
        box.addSubview(body)
        panel.contentView = box
        panel.orderFrontRegardless()
        self.panel = panel

        DispatchQueue.main.asyncAfter(deadline: .now() + 7) { [weak self] in
            self?.panel?.orderOut(nil)
            self?.panel = nil
            self?.next()
        }
    }
}
#endif
