#if os(macOS)
import SwiftUI

/// Help under a control: one plain sentence, and the rest behind "More" (SUITE-SPEC.md §2).
struct HelpText: View {
    let first: String
    let rest: String
    @State private var open = false

    init(_ text: String) {
        (first, rest) = HelpText.split(text)
    }

    /// The first sentence, and everything after it. A sentence ends at ". ", "? " or "! " (not inside `code`).
    static func split(_ text: String) -> (String, String) {
        let chars = Array(text)
        var inCode = false
        var i = 0
        while i < chars.count - 1 {
            if chars[i] == "`" { inCode.toggle() }
            if !inCode, ".?!".contains(chars[i]), chars[i + 1] == " ",
               // not "e.g. " or "i.e. ", and not a number like "1. "
               !(i >= 3 && String(chars[(i - 3)...i]).lowercased().hasSuffix("e.g.")),
               !(i >= 3 && String(chars[(i - 3)...i]).lowercased().hasSuffix("i.e.")) {
                let head = String(chars[...i]).trimmingCharacters(in: .whitespaces)
                let tail = String(chars[(i + 1)...]).trimmingCharacters(in: .whitespaces)
                return (head, tail)
            }
            i += 1
        }
        return (text, "")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(.init(first))
                .font(.caption)
                .foregroundColor(Theme.muted)
                .fixedSize(horizontal: false, vertical: true)
            if !rest.isEmpty {
                if open {
                    Text(.init(rest))
                        .font(.caption)
                        .foregroundColor(Theme.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Button(open ? "Less" : "More") { open.toggle() }
                    .buttonStyle(.link)
                    .font(.caption)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Lays its children out in rows, wrapping to a new row when one is full: for rows of buttons that would otherwise be
/// squashed in a narrow window. Each child keeps its natural size.
struct FlowRow: Layout {
    var spacing: CGFloat = 8
    var lineSpacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, lineHeight: CGFloat = 0, widest: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x > 0, x + size.width > width {
                y += lineHeight + lineSpacing
                x = 0
                lineHeight = 0
            }
            x += size.width + spacing
            widest = max(widest, x - spacing)
            lineHeight = max(lineHeight, size.height)
        }
        return CGSize(width: proposal.width ?? widest, height: y + lineHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, lineHeight: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x > bounds.minX, x + size.width > bounds.maxX {
                y += lineHeight + lineSpacing
                x = bounds.minX
                lineHeight = 0
            }
            view.place(at: CGPoint(x: x, y: y), anchor: .topLeading, proposal: ProposedViewSize(size))
            x += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
    }
}
#endif
