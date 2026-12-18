#if os(macOS)
import AppKit
import ApplicationServices
import FocusLockCore

/// What the person clicked.
struct PickedElement {
    var bundleID: String
    var appName: String
    var role: String?
    var title: String?
    var identifier: String?
    var frame: CGRect          // top-left screen coordinates
    var window: CGRect
    /// Text inside a part that has no name of its own, to find it again by.
    var textInside: String? = nil
    /// The element's whole size, even where part of it was scrolled out of sight.
    var fullSize: CGSize? = nil

    /// Whether the cover can follow this part around, or can only sit in one place.
    var canFollow: Bool { role != nil && (title != nil || textInside != nil || !(identifier ?? "").isEmpty) }

    /// The saved description: the element when it has something stable to find it by, and always the region.
    var spec: CoverSpec {
        var spec = CoverSpec()
        spec.role = role
        // Both when there are both: list rows often share one identifier and differ only by name.
        if let identifier = identifier, !identifier.isEmpty { spec.identifier = identifier }
        spec.title = title ?? textInside.map { "has:" + $0 }
        if role != nil, let size = fullSize { spec.size = [Double(size.width), Double(size.height)] }
        if window.width > 0, window.height > 0 {
            let x = max(0, (frame.minX - window.minX) / window.width)
            let y = max(0, (frame.minY - window.minY) / window.height)
            let w = min(1 - x, frame.width / window.width)
            let h = min(1 - y, frame.height / window.height)
            if w > 0.005, h > 0.005 { spec.region = [x, y, w, h] }
        }
        spec.label = (title ?? textInside).map { "Covered: " + $0 } ?? "Covered by Focus Filter Suite"
        return spec
    }
}

private final class PickerPanel: NSPanel {
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { false }
}

private final class PickerView: NSView {
    var onMove: ((NSPoint) -> Void)?
    var onClick: ((NSPoint) -> Void)?
    var onDrag: ((NSPoint, NSPoint) -> Void)?
    var onDragEnd: ((NSPoint, NSPoint) -> Void)?
    private var dragStart: NSPoint?
    var onScroll: ((CGFloat) -> Void)?
    var onCancel: (() -> Void)?

    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: bounds, options: [.mouseMoved, .activeAlways, .inVisibleRect], owner: self, userInfo: nil))
    }
    override func resetCursorRects() { addCursorRect(bounds, cursor: .crosshair) }
    override func mouseMoved(with event: NSEvent) { onMove?(NSEvent.mouseLocation) }
    override func mouseDown(with event: NSEvent) { dragStart = NSEvent.mouseLocation }
    override func mouseDragged(with event: NSEvent) {
        if let start = dragStart { onDrag?(start, NSEvent.mouseLocation) }
    }
    override func mouseUp(with event: NSEvent) {
        guard let start = dragStart else { return }
        dragStart = nil
        let end = NSEvent.mouseLocation
        if hypot(end.x - start.x, end.y - start.y) < 8 { onClick?(end) } else { onDragEnd?(start, end) }
    }
    override func scrollWheel(with event: NSEvent) { onScroll?(event.scrollingDeltaY) }
    override func keyDown(with event: NSEvent) { if event.keyCode == 53 { onCancel?() } }
}

/// Lets you point at any part of any app. Move to highlight, scroll up/down to pick a bigger/smaller piece,
/// click to choose, Esc to cancel.
final class ElementPicker {
    private var cover: PickerPanel?
    private var highlight: NSPanel?
    private var current: PickedElement?
    private var currentElement: AXUIElement?
    private var lastLookup = Date.distantPast
    private var completion: ((PickedElement?) -> Void)?

    var isRunning: Bool { cover != nil }

    func start(completion: @escaping (PickedElement?) -> Void) {
        guard cover == nil else { return }
        guard AX.trusted else {
            completion(nil)
            return
        }
        self.completion = completion
        let union = NSScreen.screens.reduce(NSRect.null) { $0.union($1.frame) }
        let panel = PickerPanel(contentRect: union, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        panel.level = NSWindow.Level(rawValue: NSWindow.Level.screenSaver.rawValue - 1)
        panel.isOpaque = false
        panel.backgroundColor = NSColor.black.withAlphaComponent(0.04)
        panel.hasShadow = false
        panel.hidesOnDeactivate = false
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        let view = PickerView(frame: NSRect(origin: .zero, size: union.size))
        view.onMove = { [weak self] point in self?.hover(at: point) }
        view.onClick = { [weak self] _ in self?.finish(choose: true) }
        view.onScroll = { [weak self] delta in self?.scroll(delta) }
        view.onDrag = { [weak self] a, b in self?.drawRegion(a, b) }
        view.onDragEnd = { [weak self] a, b in self?.chooseRegion(a, b) }
        view.onCancel = { [weak self] in self?.finish(choose: false) }
        panel.contentView = view
        panel.makeKeyAndOrderFront(nil)
        panel.makeFirstResponder(view)
        cover = panel

        let box = NSPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        box.level = NSWindow.Level(rawValue: NSWindow.Level.screenSaver.rawValue)
        box.isOpaque = false
        box.backgroundColor = NSColor.systemRed.withAlphaComponent(0.18)
        box.hasShadow = false
        box.ignoresMouseEvents = true
        box.hidesOnDeactivate = false
        box.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        let border = NSView()
        border.wantsLayer = true
        border.layer?.borderColor = NSColor.systemRed.cgColor
        border.layer?.borderWidth = 2
        box.contentView = border
        highlight = box
        NSCursor.crosshair.push()
        hover(at: NSEvent.mouseLocation)
    }

    private func hover(at mouse: NSPoint) {
        guard Date().timeIntervalSince(lastLookup) > 0.08 else { return }
        lastLookup = Date()
        let point = Screens.topLeft(mouse)
        guard let window = WindowList.normalWindows().first(where: { $0.bounds.contains(point) }),
              let app = NSRunningApplication(processIdentifier: window.pid) else { return hideHighlight() }
        AX.wake(pid: window.pid)
        var ref: AXUIElement?
        let appElement = AXUIElementCreateApplication(window.pid)
        guard AXUIElementCopyElementAtPosition(appElement, Float(point.x), Float(point.y), &ref) == .success, let element = ref else {
            return hideHighlight()
        }
        select(element, app: app, window: window.bounds)
    }

    private func select(_ element: AXUIElement, app: NSRunningApplication, window: CGRect) {
        guard let frame = AX.frame(element), frame.width > 2, frame.height > 2 else { return hideHighlight() }
        currentElement = element
        current = PickedElement(
            bundleID: app.bundleIdentifier ?? (app.localizedName ?? ""),
            appName: app.localizedName ?? app.bundleIdentifier ?? "App",
            role: AX.string(element, kAXRoleAttribute as String),
            title: AX.label(of: element),
            identifier: AX.string(element, "AXIdentifier"),
            frame: frame.intersection(window),
            window: window)
        highlight?.setFrame(Screens.appKit(frame.intersection(window)), display: true)
        highlight?.orderFrontRegardless()
    }

    /// Scroll up = the piece around it; scroll down = back to where you were.
    private var path: [AXUIElement] = []
    private func scroll(_ delta: CGFloat) {
        guard let element = currentElement, let picked = current,
              let app = NSRunningApplication.runningApplications(withBundleIdentifier: picked.bundleID).first else { return }
        if delta > 0, let parent = AX.element(element, kAXParentAttribute as String), AX.frame(parent) != nil {
            path.append(element)
            select(parent, app: app, window: picked.window)
        } else if delta < 0, let child = path.popLast() {
            select(child, app: app, window: picked.window)
        }
    }

    /// Dragging draws any rectangle, for apps (Obsidian, other Electron apps) that don't show their parts to macOS.
    private func appKitRect(_ a: NSPoint, _ b: NSPoint) -> NSRect {
        NSRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(a.x - b.x), height: abs(a.y - b.y))
    }

    private func drawRegion(_ a: NSPoint, _ b: NSPoint) {
        highlight?.setFrame(appKitRect(a, b), display: true)
        highlight?.orderFrontRegardless()
    }

    private func chooseRegion(_ a: NSPoint, _ b: NSPoint) {
        let start = Screens.topLeft(a)
        let end = Screens.topLeft(b)
        let rect = CGRect(x: min(start.x, end.x), y: min(start.y, end.y), width: abs(start.x - end.x), height: abs(start.y - end.y))
        guard let window = WindowList.normalWindows().first(where: { $0.bounds.contains(start) }),
              let app = NSRunningApplication(processIdentifier: window.pid) else { return finish(choose: false) }
        current = PickedElement(
            bundleID: app.bundleIdentifier ?? (app.localizedName ?? ""),
            appName: app.localizedName ?? app.bundleIdentifier ?? "App",
            role: nil, title: nil, identifier: nil,
            frame: rect.intersection(window.bounds),
            window: window.bounds)
        currentElement = nil   // a drawn box is only a box; it takes nothing from whatever was under the pointer
        finish(choose: true)
    }

    private func hideHighlight() {
        current = nil
        currentElement = nil
        highlight?.orderOut(nil)
    }

    private func finish(choose: Bool) {
        var result = choose ? current : nil
        if let element = currentElement, result?.title == nil { result?.textInside = AX.textInside(element) }
        if let element = currentElement { result?.fullSize = AX.frame(element)?.size }
        NSCursor.pop()
        highlight?.orderOut(nil)
        cover?.orderOut(nil)
        highlight = nil
        cover = nil
        current = nil
        currentElement = nil
        path = []
        let done = completion
        completion = nil
        done?(result)
    }
}
#endif
