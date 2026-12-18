#if os(macOS)
import SwiftUI
import AppKit

/// The suite's colours (SUITE-SPEC.md §3), the same on every app. Each one switches between its light and dark value
/// with the window's appearance. Use these instead of system colours (`.orange`, `.green`, `.red`, `.accentColor`).
enum Theme {
    /// Selection, primary buttons, links.
    static let accent = Color(nsColor: ns.accent)
    /// Blocked, errors.
    static let red = Color(nsColor: ns.red)
    /// Waiting, a delay running, warnings.
    static let orange = Color(nsColor: ns.orange)
    /// Fine, on.
    static let green = Color(nsColor: ns.green)
    static let background = Color(nsColor: ns.background)
    /// Cards.
    static let surface = Color(nsColor: ns.surface)
    static let line = Color(nsColor: ns.line)
    static let text = Color(nsColor: ns.text)
    static let muted = Color(nsColor: ns.muted)

    /// The same colours for AppKit code.
    enum ns {
        static let accent = pair(0x0062CC, 0x4A9CFF)
        static let red = pair(0xC4231A, 0xFF6961)
        static let orange = pair(0x9A5200, 0xFFA53D)
        static let green = pair(0x1E7A34, 0x4CD471)
        static let background = pair(0xF2F2F7, 0x111113)
        static let surface = pair(0xFFFFFF, 0x1F1F22)
        static let line = pair(0xE3E3E8, 0x35353A)
        static let text = pair(0x111113, 0xF4F4F6)
        static let muted = pair(0x5F5F64, 0xA4A4AB)
    }

    static func hex(_ value: UInt32) -> NSColor {
        NSColor(srgbRed: CGFloat((value >> 16) & 0xFF) / 255, green: CGFloat((value >> 8) & 0xFF) / 255,
                blue: CGFloat(value & 0xFF) / 255, alpha: 1)
    }

    /// A colour that follows the appearance it is drawn in (light, or dark).
    static func pair(_ light: UInt32, _ dark: UInt32) -> NSColor {
        let l = hex(light), d = hex(dark)
        return NSColor(name: nil) { appearance in
            appearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? d : l
        }
    }
}
#endif
