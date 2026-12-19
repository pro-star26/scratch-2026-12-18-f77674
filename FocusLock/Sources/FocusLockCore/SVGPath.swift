import Foundation

/// The suite's icons (SUITE-SPEC.md §10): `design/icons/*.svg` is the one source. `scripts/make-icons.swift` copies
/// each file's view box, stroke width and path data into `SuiteIconData.swift`; the app turns them into template images.
/// This is the small part of SVG those files use: stroked paths with M L H V C S Q T A Z (upper and lower case).
public struct SuiteIcon: Equatable {
    public var viewBox: Double
    public var strokeWidth: Double
    public var paths: [String]
    public init(viewBox: Double, strokeWidth: Double, paths: [String]) {
        self.viewBox = viewBox; self.strokeWidth = strokeWidth; self.paths = paths
    }

    /// Reads one of the design files (nil if it isn't the plain kind the suite uses).
    public static func read(svg text: String) -> SuiteIcon? {
        func attribute(_ name: String, in tag: Substring) -> String? {
            guard let r = tag.range(of: " \(name)=\"") else { return nil }
            let rest = tag[r.upperBound...]
            guard let end = rest.firstIndex(of: "\"") else { return nil }
            return String(rest[..<end])
        }
        guard let open = text.range(of: "<svg"), let close = text[open.upperBound...].firstIndex(of: ">") else { return nil }
        let svgTag = text[open.lowerBound...close]
        guard let box = attribute("viewBox", in: svgTag)?.split(separator: " ").compactMap({ Double($0) }), box.count == 4, box[2] == box[3] else { return nil }
        var paths: [String] = []
        var width: Double?
        var search = text[close...]
        while let start = search.range(of: "<path") {
            guard let end = search[start.upperBound...].firstIndex(of: ">") else { break }
            let tag = search[start.lowerBound...end]
            if let d = attribute("d", in: tag) { paths.append(d) }
            if width == nil, let w = attribute("stroke-width", in: tag).flatMap(Double.init) { width = w }
            search = search[search.index(after: end)...]
        }
        guard !paths.isEmpty else { return nil }
        return SuiteIcon(viewBox: box[2], strokeWidth: width ?? 1.6, paths: paths)
    }
}

public enum SVGPath {
    public struct Point: Equatable { public var x: Double; public var y: Double
        public init(_ x: Double, _ y: Double) { self.x = x; self.y = y } }

    /// Absolute drawing steps; arcs and quadratic curves become cubic curves.
    public enum Segment: Equatable {
        case move(Point)
        case line(Point)
        case cubic(Point, Point, Point)
        case close
    }

    /// nil when the data can't be read.
    public static func parse(_ d: String) -> [Segment]? {
        var tokens: [Character] = Array(d)
        var i = 0
        func skip() { while i < tokens.count, tokens[i] == " " || tokens[i] == "," || tokens[i] == "\n" || tokens[i] == "\t" { i += 1 } }
        func number() -> Double? {
            skip()
            var s = ""
            if i < tokens.count, tokens[i] == "-" || tokens[i] == "+" { s.append(tokens[i]); i += 1 }
            var dot = false, exp = false
            while i < tokens.count {
                let c = tokens[i]
                if c.isNumber { s.append(c) }
                else if c == ".", !dot, !exp { dot = true; s.append(c) }
                else if (c == "e" || c == "E"), !exp { exp = true; s.append(c); if i + 1 < tokens.count, tokens[i + 1] == "-" || tokens[i + 1] == "+" { i += 1; s.append(tokens[i]) } }
                else { break }
                i += 1
            }
            return Double(s)
        }
        func flag() -> Bool? {
            skip()
            guard i < tokens.count, tokens[i] == "0" || tokens[i] == "1" else { return nil }
            defer { i += 1 }
            return tokens[i] == "1"
        }
        func hasNumber() -> Bool {
            skip()
            guard i < tokens.count else { return false }
            let c = tokens[i]
            return c.isNumber || c == "-" || c == "+" || c == "."
        }
        tokens.append(" ")
        var out: [Segment] = []
        var current = Point(0, 0), start = Point(0, 0)
        var lastControl: Point?           // for S
        var lastQuad: Point?              // for T
        var command: Character?
        while true {
            skip()
            if i >= tokens.count { break }
            if tokens[i].isLetter, tokens[i] != "e", tokens[i] != "E" { command = tokens[i]; i += 1 }
            else if command == nil || !hasNumber() { return nil }
            guard let cmd = command else { return nil }
            let rel = cmd.isLowercase
            func pt(_ x: Double, _ y: Double) -> Point { rel ? Point(current.x + x, current.y + y) : Point(x, y) }
            var nextControl: Point?, nextQuad: Point?
            switch cmd.uppercased() {
            case "M":
                guard let x = number(), let y = number() else { return nil }
                current = pt(x, y); start = current
                out.append(.move(current))
                command = rel ? "l" : "L"      // more pairs after M are lines
            case "L":
                guard let x = number(), let y = number() else { return nil }
                current = pt(x, y); out.append(.line(current))
            case "H":
                guard let x = number() else { return nil }
                current = Point(rel ? current.x + x : x, current.y); out.append(.line(current))
            case "V":
                guard let y = number() else { return nil }
                current = Point(current.x, rel ? current.y + y : y); out.append(.line(current))
            case "C":
                guard let a = number(), let b = number(), let c = number(), let d = number(), let e = number(), let f = number() else { return nil }
                let c1 = pt(a, b), c2 = pt(c, d), end = pt(e, f)
                out.append(.cubic(c1, c2, end)); current = end; nextControl = c2
            case "S":
                guard let c = number(), let d = number(), let e = number(), let f = number() else { return nil }
                let c1 = lastControl.map { Point(2 * current.x - $0.x, 2 * current.y - $0.y) } ?? current
                let c2 = pt(c, d), end = pt(e, f)
                out.append(.cubic(c1, c2, end)); current = end; nextControl = c2
            case "Q", "T":
                var q: Point
                if cmd.uppercased() == "Q" {
                    guard let a = number(), let b = number() else { return nil }
                    q = pt(a, b)
                } else {
                    q = lastQuad.map { Point(2 * current.x - $0.x, 2 * current.y - $0.y) } ?? current
                }
                guard let e = number(), let f = number() else { return nil }
                let end = pt(e, f)
                out.append(.cubic(Point(current.x + 2 / 3 * (q.x - current.x), current.y + 2 / 3 * (q.y - current.y)),
                                  Point(end.x + 2 / 3 * (q.x - end.x), end.y + 2 / 3 * (q.y - end.y)), end))
                current = end; nextQuad = q
            case "A":
                guard let rx = number(), let ry = number(), let rot = number(), let large = flag(), let sweep = flag(),
                      let x = number(), let y = number() else { return nil }
                let end = pt(x, y)
                out += arc(from: current, to: end, rx: rx, ry: ry, rotation: rot, large: large, sweep: sweep)
                current = end
            case "Z":
                out.append(.close); current = start
                command = nil
            default:
                return nil
            }
            lastControl = nextControl
            lastQuad = nextQuad
        }
        return out
    }

    /// An SVG arc as cubic curves (the endpoint form, SVG 1.1 appendix F.6).
    static func arc(from p0: Point, to p1: Point, rx: Double, ry: Double, rotation: Double, large: Bool, sweep: Bool) -> [Segment] {
        if p0 == p1 { return [] }
        var rx = abs(rx), ry = abs(ry)
        if rx == 0 || ry == 0 { return [.line(p1)] }
        let phi = rotation * .pi / 180, cosP = cos(phi), sinP = sin(phi)
        let dx = (p0.x - p1.x) / 2, dy = (p0.y - p1.y) / 2
        let x1 = cosP * dx + sinP * dy, y1 = -sinP * dx + cosP * dy
        let lambda = (x1 * x1) / (rx * rx) + (y1 * y1) / (ry * ry)
        if lambda > 1 { rx *= lambda.squareRoot(); ry *= lambda.squareRoot() }
        let num = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1
        let den = rx * rx * y1 * y1 + ry * ry * x1 * x1
        var coef = den == 0 ? 0 : (max(0, num) / den).squareRoot()
        if large == sweep { coef = -coef }
        let cx1 = coef * rx * y1 / ry, cy1 = -coef * ry * x1 / rx
        let cx = cosP * cx1 - sinP * cy1 + (p0.x + p1.x) / 2
        let cy = sinP * cx1 + cosP * cy1 + (p0.y + p1.y) / 2
        func angle(_ ux: Double, _ uy: Double, _ vx: Double, _ vy: Double) -> Double {
            atan2(ux * vy - uy * vx, ux * vx + uy * vy)
        }
        let theta1 = angle(1, 0, (x1 - cx1) / rx, (y1 - cy1) / ry)
        var delta = angle((x1 - cx1) / rx, (y1 - cy1) / ry, (-x1 - cx1) / rx, (-y1 - cy1) / ry)
        if !sweep && delta > 0 { delta -= 2 * .pi } else if sweep && delta < 0 { delta += 2 * .pi }
        let pieces = max(1, Int((abs(delta) / (.pi / 2)).rounded(.up)))
        let step = delta / Double(pieces)
        let k = 4.0 / 3.0 * tan(step / 4)
        func point(_ t: Double) -> Point {
            let x = rx * cos(t), y = ry * sin(t)
            return Point(cosP * x - sinP * y + cx, sinP * x + cosP * y + cy)
        }
        func derivative(_ t: Double) -> Point {
            let x = -rx * sin(t), y = ry * cos(t)
            return Point(cosP * x - sinP * y, sinP * x + cosP * y)
        }
        var out: [Segment] = []
        var t = theta1
        for n in 0..<pieces {
            let t2 = t + step
            let a = point(t), b = n == pieces - 1 ? p1 : point(t2)
            let da = derivative(t), db = derivative(t2)
            out.append(.cubic(Point(a.x + k * da.x, a.y + k * da.y), Point(b.x - k * db.x, b.y - k * db.y), b))
            t = t2
        }
        return out
    }
}

/// Which design file each tab, rule kind and device kind uses (the same names the extension and the Pixel app use).
public enum SuiteIconName {
    /// Today, Rules, Protection, History, Settings.
    public static func tab(_ title: String) -> String { "tab-" + title.lowercased() }

    /// The rule kinds of SUITE-SPEC.md §2.
    public static func ruleKind(_ kind: String) -> String {
        switch kind.lowercased() {
        case "block": return "rule-app"
        case "allow": return "rule-key"
        case "limit": return "rule-clock"
        case "downtime": return "rule-moon"
        case "lock": return "rule-lock"
        case "ask why first": return "rule-help"
        case "no loosening": return "rule-eye"
        case "session", "focus": return "rule-spark"
        default: return "rule-web"
        }
    }

    /// The kind of a parsed line, by the names of SUITE-SPEC.md §2.
    public static func ruleKind(of rule: ParsedRule) -> String {
        if rule.session != nil { return ruleKind("session") }
        if rule.quiet != nil { return ruleKind("No loosening") }
        if rule.isLock { return ruleKind("Lock") }
        if rule.isLimit { return ruleKind("Limit") }
        if rule.isIntent { return ruleKind("Ask why first") }
        if rule.action.isLoosening { return ruleKind("Allow") }
        return ruleKind("Block")
    }

    /// `kind` from a device file: mac, android, chrome, edge, firefox (anything else: a browser window).
    public static func device(_ kind: String) -> String {
        switch kind.lowercased() {
        case "mac", "android", "chrome", "edge", "firefox": return "device-" + kind.lowercased()
        case "zen": return "device-firefox"
        default: return "device-chrome"
        }
    }

    /// A browser family on Protection > Browsers.
    public static func device(_ family: HeartbeatFamily) -> String {
        switch family {
        case .firefox, .zen: return "device-firefox"
        case .edge: return "device-edge"
        case .chrome, .otherChromium: return "device-chrome"
        }
    }
}
