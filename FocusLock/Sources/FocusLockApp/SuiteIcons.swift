#if os(macOS)
import SwiftUI
import AppKit
import FocusLockCore

/// The suite's icons (design/icons, through `SuiteIconData`) as template images: drawn in black and tinted by AppKit
/// and SwiftUI like SF Symbols, so they follow the text colour, the accent and both themes.
enum SuiteIcons {
    private static var cache: [String: NSImage] = [:]

    /// A template image `size` points square (nil if the name isn't in design/icons).
    static func image(_ name: String, size: CGFloat = 16) -> NSImage? {
        let key = "\(name)@\(size)"
        if let hit = cache[key] { return hit }
        guard let text = SuiteIconData.svg[name], let icon = SuiteIcon.read(svg: text) else { return nil }
        let paths = icon.paths.compactMap { SVGPath.parse($0) }
        let image = NSImage(size: NSSize(width: size, height: size), flipped: true) { rect in
            let scale = rect.width / CGFloat(icon.viewBox)
            let path = NSBezierPath()
            func p(_ point: SVGPath.Point) -> NSPoint { NSPoint(x: CGFloat(point.x) * scale, y: CGFloat(point.y) * scale) }
            for segments in paths {
                for segment in segments {
                    switch segment {
                    case .move(let a): path.move(to: p(a))
                    case .line(let a): path.line(to: p(a))
                    case .cubic(let c1, let c2, let a): path.curve(to: p(a), controlPoint1: p(c1), controlPoint2: p(c2))
                    case .close: path.close()
                    }
                }
            }
            path.lineWidth = CGFloat(icon.strokeWidth) * scale
            path.lineCapStyle = .round
            path.lineJoinStyle = .round
            NSColor.black.setStroke()
            path.stroke()
            return true
        }
        image.isTemplate = true
        image.accessibilityDescription = name
        cache[key] = image
        return image
    }
}

/// One suite icon in SwiftUI, tinted with the foreground colour. Decorative unless given a label.
struct SuiteIconView: View {
    let name: String
    var size: CGFloat = 16
    var label: String? = nil

    var body: some View {
        Group {
            if let image = SuiteIcons.image(name, size: size * Theme.scale) {
                Image(nsImage: image).renderingMode(.template)
            } else {
                Color.clear.frame(width: size, height: size)
            }
        }
        .accessibilityHidden(label == nil)
        .accessibilityLabel(label ?? "")
    }
}
#endif
