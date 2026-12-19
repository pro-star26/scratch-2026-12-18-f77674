#if os(macOS)
import SwiftUI
import AppKit

/// The suite's colours (SUITE-SPEC.md §3), the same on every app. Each one switches between its light and dark value
/// with the window's appearance. Use these instead of system colours (`.orange`, `.green`, `.red`, `.accentColor`).
enum Theme {
    /// Selection, primary buttons, links: the accent chosen under Settings > Look (SUITE-SPEC.md §8).
    static var accent: Color { Color(nsColor: ns.accent) }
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
        /// Follows the saved accent and the appearance it is drawn in.
        static let accent = NSColor(name: nil) { appearance in
            let choice = AccentChoice.saved
            return hex(appearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? choice.dark : choice.light)
        }
        static let red = pair(0xC4231A, 0xFF6961)
        static let orange = pair(0x9A5200, 0xFFA53D)
        static let green = pair(0x1E7A34, 0x4CD471)
        static let background = pair(0xF2F2F7, 0x111113)
        static let surface = pair(0xFFFFFF, 0x1F1F22)
        static let line = pair(0xE3E3E8, 0x35353A)
        static let text = pair(0x111113, 0xF4F4F6)
        static let muted = pair(0x5F5F64, 0xA4A4AB)
    }

    // MARK: Type scale (SUITE-SPEC.md §8), times the Text size chosen under Look.

    static var scale: CGFloat { TextSizeChoice.saved.scale }
    /// 28 semibold: page titles and the time left on the block screen.
    static var title: Font { .system(size: 28 * scale, weight: .semibold) }
    /// 17 semibold: card titles.
    static var headline: Font { .system(size: 17 * scale, weight: .semibold) }
    /// 15: everything else.
    static var body: Font { .system(size: 15 * scale) }
    /// 13: help, section headers, small print.
    static var caption: Font { .system(size: 13 * scale) }
    /// 13 monospaced with tabular digits: times, countdowns, rule text.
    static var mono: Font { .system(size: 13 * scale, design: .monospaced).monospacedDigit() }

    // MARK: Radii (SUITE-SPEC.md §8): cards 14, controls 10, chips fully round.
    static let cardRadius: CGFloat = 14
    static let controlRadius: CGFloat = 10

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
/// The accent choices, the same on all three apps (SUITE-SPEC.md §8). Red, orange and green only ever mean blocked,
/// waiting and fine, so they are never offered. No custom colour.
enum AccentChoice: String, CaseIterable, Identifiable {
    case blue, indigo, purple, teal, graphite
    var id: String { rawValue }
    var title: String { rawValue.prefix(1).uppercased() + rawValue.dropFirst() }
    var light: UInt32 {
        switch self {
        case .blue: return 0x0062CC
        case .indigo: return 0x4B49C8
        case .purple: return 0x8A3FC7
        case .teal: return 0x00788A
        case .graphite: return 0x4A4A50
        }
    }
    var dark: UInt32 {
        switch self {
        case .blue: return 0x4A9CFF
        case .indigo: return 0x8583FF
        case .purple: return 0xC38BFF
        case .teal: return 0x3CC8D9
        case .graphite: return 0xB8B8BF
        }
    }
    static let key = "accent"
    static var saved: AccentChoice { AccentChoice(rawValue: UserDefaults.standard.string(forKey: key) ?? "") ?? .blue }
}

/// Text size under Look: Small, Default, Large.
enum TextSizeChoice: String, CaseIterable, Identifiable {
    case small, standard = "default", large
    var id: String { rawValue }
    var title: String { self == .small ? "Small" : self == .large ? "Large" : "Default" }
    var scale: CGFloat { self == .small ? 0.87 : self == .large ? 1.15 : 1 }
    static let key = "textSize"
    static var saved: TextSizeChoice { TextSizeChoice(rawValue: UserDefaults.standard.string(forKey: key) ?? "") ?? .standard }
}
#endif
