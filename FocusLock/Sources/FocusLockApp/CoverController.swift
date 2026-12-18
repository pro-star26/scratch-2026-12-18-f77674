#if os(macOS)
import AppKit
import ApplicationServices
import FocusLockCore

// MARK: - Accessibility and window helpers (shared by the covers and the picker)

enum AX {
    static var trusted: Bool { AXIsProcessTrusted() }

    /// Asks macOS for the Accessibility permission (shows the system prompt once).
    @discardableResult
    static func requestTrust() -> Bool {
        AXIsProcessTrustedWithOptions(["AXTrustedCheckOptionPrompt": true] as CFDictionary)
    }

    /// Puts FocusLock in the Accessibility list and opens that page of System Settings.
    static func openSettings() {
        requestTrust()
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
    }

    static func string(_ element: AXUIElement, _ attribute: String) -> String? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &ref) == .success else { return nil }
        return ref as? String
    }

    static func element(_ element: AXUIElement, _ attribute: String) -> AXUIElement? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &ref) == .success,
              let value = ref, CFGetTypeID(value) == AXUIElementGetTypeID() else { return nil }
        return (value as! AXUIElement)
    }

    static func children(_ element: AXUIElement) -> [AXUIElement] {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, kAXChildrenAttribute as CFString, &ref) == .success else { return [] }
        return (ref as? [AXUIElement]) ?? []
    }

    /// Frame in screen coordinates with the origin at the top-left of the main display.
    static func frame(_ element: AXUIElement) -> CGRect? {
        var positionRef: CFTypeRef?
        var sizeRef: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, kAXPositionAttribute as CFString, &positionRef) == .success,
              AXUIElementCopyAttributeValue(element, kAXSizeAttribute as CFString, &sizeRef) == .success,
              let positionValue = positionRef, let sizeValue = sizeRef else { return nil }
        var point = CGPoint.zero
        var size = CGSize.zero
        guard AXValueGetValue(positionValue as! AXValue, .cgPoint, &point),
              AXValueGetValue(sizeValue as! AXValue, .cgSize, &size) else { return nil }
        return CGRect(origin: point, size: size)
    }

    /// Chromium/Electron apps only build their accessibility tree for web content when asked.
    static func wake(pid: pid_t) {
        let app = AXUIElementCreateApplication(pid)
        AXUIElementSetAttributeValue(app, "AXManualAccessibility" as CFString, kCFBooleanTrue)
        AXUIElementSetAttributeValue(app, "AXEnhancedUserInterface" as CFString, kCFBooleanTrue)
    }

    static func label(of element: AXUIElement) -> String? {
        for attribute in [kAXTitleAttribute, kAXDescriptionAttribute, kAXValueAttribute] {
            if let text = string(element, attribute as String) {
                let tidy = clean(text)
                if !tidy.isEmpty { return tidy }
            }
        }
        return nil
    }

    /// A name that fits in one rule line: no line breaks, and none of the characters the line uses itself.
    static func clean(_ text: String) -> String {
        let oneLine = text.components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ")
        return String(oneLine.replacingOccurrences(of: "|", with: "/").replacingOccurrences(of: "\"", with: "'").prefix(80))
    }

    /// The first piece of text inside an element that has no name of its own.
    static func textInside(_ element: AXUIElement) -> String? {
        var queue = children(element)
        var index = 0
        while index < queue.count, index < 60 {
            let node = queue[index]
            index += 1
            if string(node, kAXRoleAttribute as String) == (kAXStaticTextRole as String), let text = label(of: node) { return text }
            queue.append(contentsOf: children(node))
        }
        return nil
    }

    private static func hasText(_ wanted: String, inside element: AXUIElement) -> Bool {
        var queue = children(element)
        var index = 0
        while index < queue.count, index < 60 {
            let node = queue[index]
            index += 1
            if (label(of: node) ?? "").lowercased() == wanted { return true }
            queue.append(contentsOf: children(node))
        }
        return false
    }

    /// The part of an element's frame that can be seen: inside its window and any scrolling area around it.
    static func visibleFrame(_ element: AXUIElement, window: CGRect) -> CGRect? {
        guard var rect = frame(element) else { return nil }
        rect = rect.intersection(window)
        var node = element
        for _ in 0..<30 {
            guard let parent = AX.element(node, kAXParentAttribute as String) else { break }
            if string(parent, kAXRoleAttribute as String) == (kAXScrollAreaRole as String), let area = frame(parent) {
                rect = rect.intersection(area)
            }
            node = parent
        }
        guard !rect.isNull, rect.width > 4, rect.height > 4 else { return nil }
        return rect
    }

    /// Whether the element is what is actually showing there. Apps keep hidden pages and tabs in the tree with their
    /// old frames, so a frame alone says nothing. Asking the app what is at a few points inside it does.
    /// (Asking the app, not the system, means our own cover is not in the way.)
    static func isShowing(_ element: AXUIElement, in rect: CGRect, app: AXUIElement) -> Bool {
        let spots: [(CGFloat, CGFloat)] = [(0.5, 0.5), (0.2, 0.2), (0.8, 0.2), (0.2, 0.8), (0.8, 0.8)]
        var answered = false
        for (x, y) in spots {
            var ref: AXUIElement?
            let px = Float(rect.minX + rect.width * x), py = Float(rect.minY + rect.height * y)
            guard AXUIElementCopyElementAtPosition(app, px, py, &ref) == .success, var node = ref else { continue }
            answered = true
            for _ in 0..<40 {
                if CFEqual(node, element) { return true }
                guard let parent = AX.element(node, kAXParentAttribute as String) else { break }
                node = parent
            }
        }
        return !answered   // an app that can't answer keeps its cover
    }

    /// Breadth-first search below `root` for an element that matches the spec.
    /// With several matches (an app can have many web areas) the one closest to `near`, where it was picked, wins.
    static func find(_ spec: CoverSpec, below root: AXUIElement, near: CGRect? = nil,
                     accept: (AXUIElement) -> Bool = { _ in true }) -> AXUIElement? {
        var queue: [(AXUIElement, Int)] = [(root, 0)]
        var index = 0
        var best: (AXUIElement, CGFloat)?
        while index < queue.count, index < 3000 {
            let (node, depth) = queue[index]
            index += 1
            if matches(spec, node), accept(node) {
                guard let near = near, let frame = frame(node) else { return node }
                let distance = abs(frame.minX - near.minX) + abs(frame.minY - near.minY)
                    + abs(frame.maxX - near.maxX) + abs(frame.maxY - near.maxY)
                if best == nil || distance < best!.1 { best = (node, distance) }
            }
            if depth < 16 { for child in children(node) { queue.append((child, depth + 1)) } }
        }
        return best?.0
    }

    static func matches(_ spec: CoverSpec, _ node: AXUIElement) -> Bool {
        if let role = spec.role, string(node, kAXRoleAttribute as String) != role { return false }
        if let id = spec.identifier, string(node, "AXIdentifier") != id { return false }
        if let title = spec.title {
            if title.hasPrefix("has:") {
                if !hasText(String(title.dropFirst(4)).lowercased(), inside: node) { return false }
            } else {
                // A picked cover (it records a size) wants that exact name; a hand-written one may give part of it.
                let name = (label(of: node) ?? "").lowercased(), wanted = title.lowercased()
                if spec.size == nil ? !name.contains(wanted) : name != wanted { return false }
            }
        }
        return spec.role != nil || spec.identifier != nil || spec.title != nil
    }
}

enum Screens {
    /// Flips between the top-left origin of the main display (AX, CGWindow) and the bottom-left origin of AppKit.
    static var mainHeight: CGFloat { NSScreen.screens.first?.frame.height ?? 0 }
    static func appKit(_ rect: CGRect) -> NSRect {
        NSRect(x: rect.minX, y: mainHeight - rect.maxY, width: rect.width, height: rect.height)
    }
    static func topLeft(_ point: NSPoint) -> CGPoint { CGPoint(x: point.x, y: mainHeight - point.y) }
}

struct OnScreenWindow {
    var pid: pid_t
    var bounds: CGRect
}

enum WindowList {
    /// Normal windows, front to back, skipping this app's own.
    static func normalWindows() -> [OnScreenWindow] {
        guard let info = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]] else { return [] }
        let mine = ProcessInfo.processInfo.processIdentifier
        var result: [OnScreenWindow] = []
        for entry in info {
            guard let pid = entry[kCGWindowOwnerPID as String] as? pid_t, pid != mine,
                  (entry[kCGWindowLayer as String] as? Int) == 0,
                  let boundsDict = entry[kCGWindowBounds as String] as? NSDictionary,
                  let bounds = CGRect(dictionaryRepresentation: boundsDict as CFDictionary),
                  bounds.width > 80, bounds.height > 60 else { continue }
            result.append(OnScreenWindow(pid: pid, bounds: bounds))
        }
        return result
    }
}

// MARK: - The barriers

/// A borderless panel that swallows clicks and does not take focus from the app under it.
private final class BarrierPanel: NSPanel {
    override var canBecomeKey: Bool { false }
    override var canBecomeMain: Bool { false }
}

/// Draws the barriers the rules ask for, over the right part of the right app's window, while that app is in front.
final class CoverController {
    private var panels: [Int: BarrierPanel] = [:]
    private var labels: [Int: NSTextField] = [:]
    private var cache: [Int: AXUIElement] = [:]
    private var lastSearch: [Int: Date] = [:]
    private var awake = Set<pid_t>()
    private var covers: [CoverView] = []
    private var timer: Timer?
    private var askedForTrust = false
    private var scrollMonitor: Any?
    private var lastTick = Date.distantPast

    func update(_ covers: [CoverView]) {
        // Panels and found elements are kept by position in this list, so a changed list starts again.
        if covers != self.covers {
            hideAll()
            panels.removeAll()
            labels.removeAll()
            lastSearch.removeAll()
        }
        self.covers = covers
        if covers.isEmpty {
            timer?.invalidate()
            timer = nil
            if let monitor = scrollMonitor { NSEvent.removeMonitor(monitor); scrollMonitor = nil }
            hideAll()
            return
        }
        if timer == nil {
            let t = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in self?.tick() }
            RunLoop.main.add(t, forMode: .common)
            timer = t
        }
        if scrollMonitor == nil {
            // Follow straight away while scrolling rather than on the next tick.
            scrollMonitor = NSEvent.addGlobalMonitorForEvents(matching: .scrollWheel) { [weak self] _ in
                guard let self = self, Date().timeIntervalSince(self.lastTick) > 0.04 else { return }
                self.tick()
            }
        }
        if !AX.trusted && !askedForTrust {
            askedForTrust = true
            AX.requestTrust()
        }
        tick()
    }

    private func runningApp(for spec: String) -> NSRunningApplication? {
        let wanted = spec.lowercased()
        return NSWorkspace.shared.runningApplications.first {
            $0.bundleIdentifier?.lowercased() == wanted || $0.localizedName?.lowercased() == wanted
        }
    }

    private func tick() {
        lastTick = Date()
        let front = NSWorkspace.shared.frontmostApplication?.processIdentifier
        let windows = WindowList.normalWindows()
        var visible = Set<Int>()
        for (index, cover) in covers.enumerated() {
            guard let app = runningApp(for: cover.app), app.processIdentifier == front,
                  let window = windows.first(where: { $0.pid == app.processIdentifier }) else { continue }
            if let rect = isBlanked(cover.spec, app: app) ? window.bounds
                : rect(for: cover.spec, index: index, pid: app.processIdentifier, window: window.bounds) {
                let label = isBlanked(cover.spec, app: app)
                    ? "Turn Accessibility back on for Focus Filter Suite to use this app" : cover.spec.label
                show(index: index, label: label, rect: rect)
                visible.insert(index)
            }
        }
        for index in panels.keys where !visible.contains(index) { panels[index]?.orderOut(nil) }
    }

    /// A cover that follows a part of an app can't do that without the Accessibility permission. So that switching the
    /// permission off never uncovers anything, the app's whole window is covered until it is back on.
    /// System Settings is left out: it is where the permission is switched back on.
    private func isBlanked(_ spec: CoverSpec, app: NSRunningApplication) -> Bool {
        let followsElement = spec.role != nil || spec.title != nil || spec.identifier != nil
        return followsElement && !AX.trusted && app.bundleIdentifier != "com.apple.systempreferences"
    }

    /// The element's frame when it can be found, otherwise the saved part of the window.
    private func rect(for spec: CoverSpec, index: Int, pid: pid_t, window: CGRect) -> CGRect? {
        if AX.trusted, spec.role != nil || spec.title != nil || spec.identifier != nil {
            if !awake.contains(pid) { awake.insert(pid); AX.wake(pid: pid) }
            let app = AXUIElementCreateApplication(pid)
            // Checked every time: still the thing that was picked (rows get reused), and still what is showing.
            func shownRect(_ element: AXUIElement) -> CGRect? {
                guard AX.matches(spec, element), let rect = AX.visibleFrame(element, window: window),
                      AX.isShowing(element, in: rect, app: app) else { return nil }
                return rect
            }
            if let cached = cache[index], let rect = shownRect(cached) { return rect }
            cache[index] = nil
            guard Date().timeIntervalSince(lastSearch[index] ?? .distantPast) > 0.6 else { return nil }
            lastSearch[index] = Date()
            let root = AX.element(app, kAXFocusedWindowAttribute as String) ?? app
            let saved = savedRect(spec, window: window)
            let named = spec.title != nil || spec.identifier != nil
            let found = AX.find(spec, below: root, near: saved) { element in
                guard let rect = shownRect(element) else { return false }
                // Not something merely similar: about the picked size, either in points (a sidebar stays put when the
                // window is resized) or as a share of the window (a main area grows with it).
                if let size = spec.size, size.count == 2, let full = AX.frame(element) {
                    func near(_ a: CGFloat, _ b: Double) -> Bool { b > 0 && Double(a) > b * 0.7 && Double(a) < b * 1.4 }
                    let points = near(full.width, size[0]) && near(full.height, size[1])
                    let share = saved.map { near(rect.width, Double($0.width)) && near(rect.height, Double($0.height)) } ?? false
                    if !points && !share { return false }
                }
                // With no name to go by, at least the size has to be about what was picked.
                guard !named, let saved = saved else { return true }
                return rect.width < saved.width * 1.3 && rect.width > saved.width * 0.7 && rect.height < saved.height * 1.3
            }
            cache[index] = found
            return found.flatMap(shownRect)   // nil: the part isn't on screen, so there is nothing to cover
        }
        if let r = spec.region, r.count == 4 {
            return CGRect(x: window.minX + r[0] * window.width, y: window.minY + r[1] * window.height,
                          width: r[2] * window.width, height: r[3] * window.height)
        }
        return nil
    }

    /// Where the part was when it was picked, as a rectangle on screen.
    private func savedRect(_ spec: CoverSpec, window: CGRect) -> CGRect? {
        guard let r = spec.region, r.count == 4 else { return nil }
        return CGRect(x: window.minX + r[0] * window.width, y: window.minY + r[1] * window.height,
                      width: r[2] * window.width, height: r[3] * window.height)
    }

    private func show(index: Int, label: String, rect: CGRect) {
        let panel: BarrierPanel
        if let existing = panels[index] {
            panel = existing
        } else {
            panel = BarrierPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
            panel.isFloatingPanel = true
            panel.level = .floating
            panel.hidesOnDeactivate = false
            panel.hasShadow = false
            panel.isOpaque = true
            panel.backgroundColor = NSColor(calibratedWhite: 0.09, alpha: 1)
            panel.ignoresMouseEvents = false
            panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .transient]
            let text = NSTextField(labelWithString: label)
            text.textColor = NSColor(calibratedWhite: 0.7, alpha: 1)
            text.font = .systemFont(ofSize: 13, weight: .medium)
            text.alignment = .center
            text.lineBreakMode = .byTruncatingTail
            panel.contentView = NSView()
            panel.contentView?.addSubview(text)
            panels[index] = panel
            labels[index] = text
        }
        let frame = Screens.appKit(rect)
        if panel.frame != frame { panel.setFrame(frame, display: true) }
        if let text = labels[index] {
            text.stringValue = label
            text.frame = NSRect(x: 8, y: max(0, frame.height / 2 - 10), width: max(0, frame.width - 16), height: 20)
        }
        if !panel.isVisible { panel.orderFrontRegardless() }
    }

    private func hideAll() {
        for panel in panels.values { panel.orderOut(nil) }
        cache.removeAll()
    }
}
#endif
