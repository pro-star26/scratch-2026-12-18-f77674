#if os(macOS)
import AppKit

/// The menu-bar padlock. A template image (black + alpha, `isTemplate`) tinted with the suite's three states
/// (SUITE-SPEC.md §8): free muted, locked red, waiting orange. 18 pt square and drawn as vectors, so it is sharp at
/// 1x and @2x (and any scale).
enum MenuBarIcon {
    enum State: Equatable {
        /// Nothing locked, nothing waiting: an open padlock.
        case unlocked
        /// A lock is running: a closed, filled padlock.
        case locked
        /// Nothing locked, but a looser change is waiting out its delay: an open padlock with a small clock.
        case waiting
    }

    static let size = NSSize(width: 18, height: 18)

    static func state(isLocked: Bool, waitingCount: Int) -> State {
        if isLocked { return .locked }
        return waitingCount > 0 ? .waiting : .unlocked
    }

    static func image(_ state: State) -> NSImage {
        let image = NSImage(size: size, flipped: false) { _ in
            NSColor.black.setFill()
            NSColor.black.setStroke()
            draw(state)
            return true
        }
        image.isTemplate = true
        image.accessibilityDescription = description(state)
        return image
    }

    /// free (muted), locked (red), waiting (orange): the same three states on every app.
    static func tint(_ state: State) -> NSColor {
        switch state {
        case .unlocked: return Theme.ns.muted
        case .locked: return Theme.ns.red
        case .waiting: return Theme.ns.orange
        }
    }

    static func description(_ state: State) -> String {
        switch state {
        case .unlocked: return "Focus Filter Suite: free"
        case .locked: return "Focus Filter Suite: locked"
        case .waiting: return "Focus Filter Suite: waiting"
        }
    }

    private static func draw(_ state: State) {
        // Body: 12 x 8.5 pt, rounded, sitting on the baseline area of the 18 pt box.
        let body = NSRect(x: 3, y: 2, width: 12, height: 8.5)
        let bodyPath = NSBezierPath(roundedRect: body, xRadius: 2, yRadius: 2)

        // Shackle: closed sits in both sides of the body; open lifts the right leg free.
        let shackle = NSBezierPath()
        shackle.lineWidth = 1.8
        shackle.lineCapStyle = .butt
        let left: CGFloat = 5.9, right: CGFloat = 12.1, radius = (right - left) / 2
        let top: CGFloat = state == .locked ? 13.6 : 12.8
        if state == .locked {
            shackle.move(to: NSPoint(x: left, y: body.maxY))
            shackle.line(to: NSPoint(x: left, y: top))
            shackle.appendArc(withCenter: NSPoint(x: left + radius, y: top), radius: radius, startAngle: 180, endAngle: 0, clockwise: true)
            shackle.line(to: NSPoint(x: right, y: body.maxY))
        } else {
            // Open: the shackle swung up and the right leg stops short of the body.
            let lift: CGFloat = 0.6
            shackle.move(to: NSPoint(x: left, y: body.maxY))
            shackle.line(to: NSPoint(x: left, y: top + lift))
            shackle.appendArc(withCenter: NSPoint(x: left + radius, y: top + lift), radius: radius, startAngle: 180, endAngle: 0, clockwise: true)
            shackle.line(to: NSPoint(x: right, y: top + lift - 1.4))
        }
        shackle.stroke()

        switch state {
        case .locked:
            bodyPath.fill()
            // Keyhole cut out of the filled body.
            NSGraphicsContext.current?.compositingOperation = .clear
            NSBezierPath(ovalIn: NSRect(x: 8.0, y: 5.4, width: 2, height: 2)).fill()
            NSBezierPath(rect: NSRect(x: 8.5, y: 3.8, width: 1, height: 2)).fill()
            NSGraphicsContext.current?.compositingOperation = .sourceOver
        case .unlocked:
            bodyPath.lineWidth = 1.5
            let inset = NSBezierPath(roundedRect: body.insetBy(dx: 0.75, dy: 0.75), xRadius: 1.4, yRadius: 1.4)
            inset.lineWidth = 1.5
            inset.stroke()
            NSBezierPath(ovalIn: NSRect(x: 8.1, y: 5.3, width: 1.8, height: 1.8)).fill()
        case .waiting:
            let inset = NSBezierPath(roundedRect: body.insetBy(dx: 0.75, dy: 0.75), xRadius: 1.4, yRadius: 1.4)
            inset.lineWidth = 1.5
            inset.stroke()
            // A small clock face where the keyhole would be: something is counting down.
            let face = NSBezierPath(ovalIn: NSRect(x: 6.9, y: 4.15, width: 4.2, height: 4.2))
            face.lineWidth = 0.9
            face.stroke()
            let hands = NSBezierPath()
            hands.lineWidth = 0.8
            hands.lineCapStyle = .round
            hands.move(to: NSPoint(x: 9, y: 7.3))
            hands.line(to: NSPoint(x: 9, y: 6.25))
            hands.line(to: NSPoint(x: 9.9, y: 6.25))
            hands.stroke()
        }
    }
}
#endif
