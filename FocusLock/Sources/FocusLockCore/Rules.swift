import Foundation

// MARK: - Written rules
//
// The Mac version of the Focus Filter Suite's written rule language. One rule per line:
//
//   ACTION  WHAT...  [when CONDITION]  [delay 2h]     # comment
//
//   block / allow / unblock / unallow   app:Steam, reddit.com, app "Visual Studio Code"
//   limit    app:Steam 1h30m  [when weekdays]         minutes of use per day (apps only)
//   check    gaming, "celebrity gossip"  on app:Steam   the AI judges the app against these categories
//   uncheck  gaming  [on app:Steam]                   an exception to a check
//   downtime 23:00-07:00 daily                        defines when `downtime` is true
//   define   work = 09:00-17:00 weekdays              a named condition
//
// when: 09:00-17:00 | weekdays | weekends | mon,tue | daily | downtime | usage app:Steam over 20m
//       combined with and / or / not / ( ). Two atoms side by side mean "and".
//
// Websites are blocked system-wide (a whole domain, no paths); apps are matched by bundle ID or name.
// Time is only counted for apps. The most specific target wins; unblock/unallow cancel a block/allow of the
// same or broader scope; at equal specificity block beats allow.

public struct RuleError: Error, Equatable {
    public var message: String
    public init(_ message: String) { self.message = message }
}

public enum RuleTarget: Equatable, Hashable {
    case app(String)     // a bundle ID or a name, as written
    case site(String)    // a domain: lower case, no "www."
    case script(String)  // a command-line tool or script, matched by any part of its command (like yt-dlp)

    public var label: String {
        switch self {
        case .app(let name): return name
        case .site(let domain): return domain
        case .script(let text): return "script " + text
        }
    }
    public var isApp: Bool { if case .app = self { return true }; return false }
}

public indirect enum RuleCondition: Equatable {
    case always
    case all([RuleCondition])
    case any([RuleCondition])
    case not(RuleCondition)
    /// Minutes after midnight (nil = no limit on that side); days 0 = Sunday ... 6 = Saturday (nil = every day).
    case time(from: Int?, to: Int?, days: [Int]?)
    case downtime
    /// Any lock is running: a timer, or a schedule.
    case locked
    /// Until a moment in time (written `until 2026-12-10T20:30`, local time). Used by timed blocks.
    case until(Date)
    case usage(app: String, overMinutes: Int)
    /// Several apps counted together (a group's shared limit).
    case usageTotal(apps: [String], overMinutes: Int)
    /// Connected to this Wi-Fi network (written `wifi "Name"`). Unknown counts as not matching.
    case wifi(String)
    /// Within `meters` of a place (written `near 51.5072 -0.1276 200m`). Unknown counts as not matching.
    case near(lat: Double, lon: Double, meters: Double)
    /// This app or site was stopped `count` times or more in the last `withinMinutes` (written `strikes 3 in 1h`).
    case strikes(count: Int, withinMinutes: Int)
    /// A focus session is running: the one with this name, or any when nil (written `focus` or `focus deep`).
    case focus(String?)

    /// The apps whose use the condition counts (`usage app:Steam over 1h`).
    public var usageApps: [String] {
        switch self {
        case .usage(let app, _): return [app]
        case .usageTotal(let apps, _): return apps
        case .all(let parts), .any(let parts): return parts.flatMap { $0.usageApps }
        case .not(let inner): return inner.usageApps
        default: return []
        }
    }

    /// Does the condition mention strikes anywhere? (Blocks made by such a rule don't add more strikes.)
    public var usesStrikes: Bool {
        switch self {
        case .strikes: return true
        case .all(let parts), .any(let parts): return parts.contains { $0.usesStrikes }
        case .not(let inner): return inner.usesStrikes
        default: return false
        }
    }
}

/// A cover: a barrier drawn over part of an app's window, so you can't see or click what is under it.
/// The part is found by `element` (an Accessibility element: role, title, identifier) and/or `region`
/// (x, y, width, height as fractions of the window). If the element can't be found, the region is used.
public struct CoverSpec: Codable, Equatable {
    public var label: String
    public var role: String?
    public var title: String?
    public var identifier: String?
    public var region: [Double]?
    /// Width and height of the picked element in points.
    public var size: [Double]?

    public init(label: String = "Covered by Focus Filter Suite", role: String? = nil, title: String? = nil,
                identifier: String? = nil, region: [Double]? = nil) {
        self.label = label
        self.role = role
        self.title = title
        self.identifier = identifier
        self.region = region
    }

    /// The rule line for it, as the picker writes it.
    public static func line(app: String, _ spec: CoverSpec, when: String? = nil) -> String {
        func q(_ s: String) -> String { "\"" + s.replacingOccurrences(of: "\"", with: "'") + "\"" }
        var parts = ["cover", app.contains(" ") ? "app " + q(app) : "app:" + app, "label", q(spec.label)]
        if spec.role != nil || spec.title != nil || spec.identifier != nil {
            let element = [spec.role ?? "", spec.title ?? "", spec.identifier ?? ""].joined(separator: "|")
            parts += ["element", q(element)]
        }
        if let r = spec.region, r.count == 4 {
            parts += ["region", q(r.map { String(format: "%.3f", $0) }.joined(separator: ","))]
        }
        if let size = spec.size, size.count == 2 {
            parts += ["size", q(size.map { String(format: "%.0f", $0) }.joined(separator: ","))]
        }
        if let when = when, !when.isEmpty { parts += ["when", when] }
        return parts.joined(separator: " ")
    }
}

public struct QuietSpec: Equatable {
    public var blocksLoosening: Bool
    public var pausesDelays: Bool
    public init(blocksLoosening: Bool = true, pausesDelays: Bool = true) {
        self.blocksLoosening = blocksLoosening
        self.pausesDelays = pausesDelays
    }
}

public enum RuleAction: String, Equatable {
    case allow, block, unallow, unblock, limit, check, uncheck, downtime

    /// Allowing more is looser. Everything else only restricts (or cancels a restriction's exception).
    public var isLoosening: Bool { self == .allow || self == .unblock || self == .uncheck }
}

public struct ParsedRule: Equatable {
    public var text: String
    public var action: RuleAction
    /// nil = every target (only `uncheck` and `downtime` may leave it out).
    public var targets: [RuleTarget]?
    public var when: RuleCondition?
    /// A trailing `delay 2h`: how long loosening THIS line waits at least.
    public var delayMinutes: Int?
    /// A time limit is stored as `block when <usage> over <minutes>`.
    public var isLimit = false
    public var limitMinutes: Int?
    public var categories: [String] = []
    /// `check gaming on downloads`: about yt-dlp downloads, not apps.
    public var downloads = false
    /// `cover app:X ...`: a barrier over part of an app (the action is `block`, which only decides how delays treat the line).
    public var cover: CoverSpec?
    /// `lock 22:00-07:00 daily`: a full-screen lock whenever the (time-only) condition holds.
    public var isLock = false
    /// `quiet 23:00-07:00 daily`: quiet hours. While the (time-only) condition holds, nothing that loosens can be started
    /// and, unless `nopause` is written, waiting changes stop counting down. `nolock` turns the first part off.
    public var quiet: QuietSpec?
    /// A trailing `friction`: loosening this line needs a typed reason and a short wait of its own.
    public var friction = false
    /// `goal app:Steam under 5h`: a weekly target for the report. It blocks nothing.
    public var goalMinutes: Int?
    /// A trailing `priority 5`: among block and allow lines, the higher number wins before anything else is compared.
    public var priority = 0
    /// A trailing `trial 7d`: the line ends by itself this long after it was added.
    public var trialMinutes: Int?
    /// `intent app:Discord`: the app is closed until you say what it is for and for how long.
    public var isIntent = false
    /// `protect app:Firefox`: the app can't be deleted or moved while the line exists.
    public var isProtect = false
    /// `session deep 50m strict block app:Steam, reddit.com`: a focus session you start by hand. While it runs it blocks
    /// what it names (the line is stored as `block … when focus deep`). Same words as the Pixel app.
    public var session: SessionSpec?

    public init(text: String, action: RuleAction, targets: [RuleTarget]? = nil, when: RuleCondition? = nil,
                delayMinutes: Int? = nil) {
        self.text = text
        self.action = action
        self.targets = targets
        self.when = when
        self.delayMinutes = delayMinutes
    }
}

/// A `session` line: its name, how long it runs once started, and whether it can be ended early.
public struct SessionSpec: Hashable, Codable {
    public var name: String
    /// How long it runs. A calendar session written without a length runs while its event does, up to 24 h.
    public var minutes: Int
    /// `strict`: can't be ended early, and while it runs nothing that loosens can be started (like a `lock` line).
    public var strict: Bool
    /// `start 09:00 weekdays`: the session starts by itself at this minute of the day (days nil = every day).
    public var start: Int?
    public var startDays: [Int]?
    /// `break 5m`: with `breakEvery`, the session's blocks pause this long after every `breakEvery` minutes. Without it,
    /// the Pixel's one break a day, which the Mac doesn't take (it keeps the session running: stricter, never looser).
    public var breakMinutes: Int?
    public var breakEvery: Int?
    /// `when calendar "Study"`: runs while a calendar event with that word in its title runs.
    public var calendar: CalendarMatch?
    /// False for `session study when calendar "Study"` (no length written); nil when a length is written.
    public var lengthGiven: Bool?
    public init(name: String, minutes: Int, strict: Bool, start: Int? = nil, startDays: [Int]? = nil, breakMinutes: Int? = nil,
                breakEvery: Int? = nil, calendar: CalendarMatch? = nil, lengthGiven: Bool? = nil) {
        self.name = name; self.minutes = minutes; self.strict = strict
        self.start = start; self.startDays = startDays; self.breakMinutes = breakMinutes
        self.breakEvery = breakEvery; self.calendar = calendar; self.lengthGiven = lengthGiven
    }

    /// Is a run that started at `started` on a break at `now`? (Only for `break B every E`.)
    public func onBreak(started: Date, now: Date) -> Bool { breakEnds(started: started, now: now) != nil }

    /// When the current break ends, or nil when not on one.
    public func breakEnds(started: Date, now: Date) -> Date? {
        guard let b = breakMinutes, let e = breakEvery, b > 0, e > 0 else { return nil }
        let elapsed = now.timeIntervalSince(started)
        guard elapsed >= 0 else { return nil }
        let cycle = TimeInterval((e + b) * 60)
        let phase = elapsed.truncatingRemainder(dividingBy: cycle)
        guard phase >= TimeInterval(e * 60) else { return nil }
        return now.addingTimeInterval(cycle - phase)
    }

    /// When the next break starts (nil without `every`).
    public func nextBreak(started: Date, now: Date) -> Date? {
        guard let b = breakMinutes, let e = breakEvery, b > 0, e > 0 else { return nil }
        let elapsed = max(0, now.timeIntervalSince(started))
        let cycle = TimeInterval((e + b) * 60)
        let phase = elapsed.truncatingRemainder(dividingBy: cycle)
        if phase < TimeInterval(e * 60) { return now.addingTimeInterval(TimeInterval(e * 60) - phase) }
        return now.addingTimeInterval(cycle - phase + TimeInterval(e * 60))
    }
}

/// `calendar "word"` in a session: an event whose title contains the word (any case); no word = any event.
public struct CalendarMatch: Hashable, Codable {
    public var word: String?
    public init(word: String?) { self.word = word }
    public func matches(_ title: String) -> Bool {
        guard let word = word else { return true }
        return title.range(of: word, options: [.caseInsensitive, .diacriticInsensitive]) != nil
    }
}

public enum RuleLine: Equatable {
    case blank
    case comment
    case rule(ParsedRule)
    case define(name: String, when: RuleCondition)
    /// Correct in the suite's language but not something this Mac can do: kept and shown as "not on this device".
    case elsewhere(ElsewhereLine)
    case error(String)
}

public typealias RuleDefs = [String: [RuleCondition]]

// MARK: - Parser

public enum RuleParser {
    public static let actionWords = ["allow", "block", "unallow", "unblock", "limit", "check", "uncheck", "downtime", "cover", "lock", "quiet", "group", "goal", "intent", "protect", "session", "define"]
    static let reserved: Set<String> = Set([
        "when", "and", "or", "not", "over", "delay", "on", "everything", "otherwise", "weekdays", "weekends", "daily",
        "downtime", "sleep", "locked", "lock", "until", "usage", "host", "site", "url", "app", "sun", "mon", "tue", "wed", "thu", "fri", "sat",
        "wifi", "near", "under", "priority", "trial", "strikes", "intent", "protect", "in", "focus", "session", "strict", "only",
    ] + actionWords)
    static let dayWords: [String: Int] = ["sun": 0, "mon": 1, "tue": 2, "wed": 3, "thu": 4, "fri": 5, "sat": 6]

    public static let maxLimitMinutes = 1440
    public static let maxDelayMinutes = 7 * 24 * 60

    // MARK: tokens

    static func stripComment(_ line: String) -> String {
        var inQuote = false
        var out = ""
        for ch in line {
            if ch == "\"" { inQuote.toggle() }
            if ch == "#" && !inQuote { break }
            out.append(ch)
        }
        return out
    }

    static func tokenize(_ line: String) -> [String] {
        var tokens: [String] = []
        var current = ""
        var inQuote = false
        func flush() { if !current.isEmpty { tokens.append(current); current = "" } }
        for ch in line {
            if inQuote {
                current.append(ch)
                if ch == "\"" { inQuote = false }
            } else if ch == "\"" {
                current.append(ch)
                inQuote = true
            } else if ch == "(" || ch == ")" {
                flush()
                tokens.append(String(ch))
            } else if ch == " " || ch == "\t" {
                flush()
            } else {
                current.append(ch)
            }
        }
        flush()
        return tokens
    }

    static func unquote(_ token: String) -> String {
        var t = token
        if t.count >= 2, t.hasPrefix("\""), t.hasSuffix("\"") { t = String(t.dropFirst().dropLast()) }
        return t.trimmingCharacters(in: .whitespaces)
    }

    /// "30m" "1h" "1h30m" "90" -> minutes.
    public static func parseDuration(_ token: String, allowZero: Bool = false, max: Int = RuleParser.maxLimitMinutes) -> Int? {
        let s = token.lowercased()
        if let n = Int(s) { return n >= (allowZero ? 0 : 1) ? min(n, max) : nil }
        var hours = 0, minutes = 0, digits = ""
        var sawHour = false, sawMinute = false
        for ch in s {
            if ch.isASCII && ch.isNumber {
                digits.append(ch)
            } else if ch == "h", !sawHour, !sawMinute, let n = Int(digits) {
                hours = n; sawHour = true; digits = ""
            } else if ch == "m", !sawMinute, let n = Int(digits) {
                minutes = n; sawMinute = true; digits = ""
            } else {
                return nil
            }
        }
        guard digits.isEmpty, sawHour || sawMinute else { return nil }
        let total = hours * 60 + minutes
        return total >= (allowZero ? 0 : 1) ? min(total, max) : nil
    }

    /// `200m`, `200`, `1.5km` -> meters.
    public static func parseDistance(_ token: String) -> Double? {
        let s = token.lowercased()
        let number: String
        let factor: Double
        if s.hasSuffix("km") { number = String(s.dropLast(2)); factor = 1000 }
        else if s.hasSuffix("m") { number = String(s.dropLast(1)); factor = 1 }
        else { number = s; factor = 1 }
        guard let value = Double(number), value >= 10, value * factor <= 50_000 else { return nil }
        return value * factor
    }

    public static func distanceMeters(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let r = 6_371_000.0
        let p1 = lat1 * .pi / 180, p2 = lat2 * .pi / 180
        let dp = (lat2 - lat1) * .pi / 180, dl = (lon2 - lon1) * .pi / 180
        let a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /// 90 -> "1h30m", 4320 -> "3d".
    public static func formatSpan(_ minutes: Int) -> String {
        if minutes >= 1440 {
            let days = minutes / 1440, rest = minutes % 1440
            return rest == 0 ? "\(days)d" : "\(days)d" + formatDuration(rest)
        }
        return formatDuration(minutes)
    }

    public static func formatDuration(_ minutes: Int) -> String {
        if minutes % 60 == 0 { return "\(minutes / 60)h" }
        if minutes > 60 { return "\(minutes / 60)h\(minutes % 60)m" }
        return "\(minutes)m"
    }

    static func minutesOfDay(_ text: String) -> Int? {
        let parts = text.split(separator: ":")
        guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]), (0...23).contains(h), (0...59).contains(m) else { return nil }
        return h * 60 + m
    }

    /// "09:00-17:00"
    static func parseTimeRange(_ token: String) -> (Int, Int)? {
        let halves = token.split(separator: "-")
        guard halves.count == 2, let a = minutesOfDay(String(halves[0])), let b = minutesOfDay(String(halves[1])) else { return nil }
        return (a, b)
    }

    // MARK: targets

    /// "https://www.Reddit.com/r/x" -> "reddit.com". Paths are refused: the system can only block a whole domain.
    static func normalizeSite(_ piece: String) throws -> String {
        var s = piece.lowercased().trimmingCharacters(in: .whitespaces)
        if let range = s.range(of: "://") { s = String(s[range.upperBound...]) }
        if let at = s.firstIndex(of: "@") { s = String(s[s.index(after: at)...]) }
        var rest = ""
        if let cut = s.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) {
            rest = String(s[cut...])
            s = String(s[..<cut])
        }
        if !rest.isEmpty && rest != "/" {
            throw RuleError("\"\(piece)\" has a path. Websites are blocked as a whole (try \(s.isEmpty ? "reddit.com" : s)); blocking one section needs the browser extension.")
        }
        if let colon = s.lastIndex(of: ":"), s[s.index(after: colon)...].allSatisfy({ $0.isNumber }) { s = String(s[..<colon]) }
        if s.hasPrefix("www.") { s = String(s.dropFirst(4)) }
        while s.hasSuffix(".") { s.removeLast() }
        let labels = s.split(separator: ".", omittingEmptySubsequences: false)
        let ok = labels.count >= 2 && labels.allSatisfy { !$0.isEmpty && $0.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") } }
        guard ok else { throw RuleError("\"\(piece)\" isn't a website address (try reddit.com) or an app (try app:Steam).") }
        return s
    }

    static func scriptName(_ text: String) throws -> String {
        guard text.count >= 3 else { throw RuleError("`script:` needs at least 3 letters, like script:yt-dlp.") }
        guard !text.lowercased().contains("focuslock"), !text.lowercased().contains("focus filter suite") else { throw RuleError("A script rule can't name Focus Filter Suite itself.") }
        return text
    }

    /// Reads targets out of the words of a rule: `app:Steam`, `app "Visual Studio Code"`, `reddit.com`, comma separated.
    static func parseTargets(_ tokens: [String], what: String) throws -> [RuleTarget] {
        var out: [RuleTarget] = []
        var index = 0
        while index < tokens.count {
            let token = tokens[index]
            index += 1
            let lower = token.lowercased()
            if lower == "host" || lower == "site" || lower == "url" || lower == "," { continue }
            if lower == "script" {
                guard index < tokens.count else { throw RuleError("`script` needs a name, like script:yt-dlp.") }
                out.append(.script(try scriptName(unquote(tokens[index]))))
                index += 1
                continue
            }
            if lower == "app" {
                guard index < tokens.count else { throw RuleError("`app` needs a name, like app:Steam or app \"Visual Studio Code\".") }
                let name = unquote(tokens[index])
                index += 1
                guard !name.isEmpty else { throw RuleError("`app` needs a name.") }
                out.append(.app(name))
                continue
            }
            let pieces = token.contains("\"") ? [token] : token.split(separator: ",").map(String.init)
            for raw in pieces where !raw.isEmpty {
                // `"app:Visual Studio Code",` -> app:Visual Studio Code
                let piece = raw.contains("\"") ? unquote(raw.trimmingCharacters(in: CharacterSet(charactersIn: ","))) : raw
                if piece.isEmpty { continue }
                if piece.lowercased().hasPrefix("script:") {
                    out.append(.script(try scriptName(unquote(String(piece.dropFirst(7))))))
                } else if piece.lowercased().hasPrefix("app:") {
                    let name = unquote(String(piece.dropFirst(4)))
                    guard !name.isEmpty else { throw RuleError("`app:` needs a name, like app:Steam.") }
                    out.append(.app(name))
                } else {
                    out.append(.site(try normalizeSite(piece)))
                }
            }
        }
        guard !out.isEmpty else { throw RuleError("\(what) needs an app (app:Steam) or a website (reddit.com).") }
        return out
    }

    // MARK: conditions

    private final class ConditionReader {
        let tokens: [String]
        let defs: RuleDefs
        var pos = 0
        init(tokens: [String], defs: RuleDefs) { self.tokens = tokens; self.defs = defs }

        func peek() -> String? { pos < tokens.count ? tokens[pos].lowercased() : nil }

        func parseOr() throws -> RuleCondition {
            var parts = [try parseAnd()]
            while peek() == "or" { pos += 1; parts.append(try parseAnd()) }
            return parts.count == 1 ? parts[0] : .any(parts)
        }

        func startsAtom() -> Bool {
            guard let p = peek() else { return false }
            return p != "or" && p != ")"
        }

        func parseAnd() throws -> RuleCondition {
            var parts = [try parseNot()]
            while true {
                if peek() == "and" { pos += 1; parts.append(try parseNot()); continue }
                if startsAtom() { parts.append(try parseNot()); continue }
                break
            }
            return parts.count == 1 ? parts[0] : .all(parts)
        }

        func parseNot() throws -> RuleCondition {
            if peek() == "not" { pos += 1; return .not(try parseNot()) }
            return try parseAtom()
        }

        func parseAtom() throws -> RuleCondition {
            guard pos < tokens.count, let p = peek() else { throw RuleError("The condition after `when` is incomplete.") }
            let raw = tokens[pos]
            if p == "(" {
                pos += 1
                let inner = try parseOr()
                guard peek() == ")" else { throw RuleError("Missing a closing bracket in the condition.") }
                pos += 1
                return inner
            }
            if let (from, to) = RuleParser.parseTimeRange(p) {
                pos += 1
                guard from != to else { throw RuleError("\"\(raw)\" starts and ends at the same time.") }
                return .time(from: from, to: to, days: nil)
            }
            if p.contains(":"), p.contains("-"), p.first?.isNumber == true {
                throw RuleError("\"\(raw)\" isn't a valid time range (use 09:00-17:00).")
            }
            if let named = defs[p] {
                pos += 1
                return named.count == 1 ? named[0] : .any(named)
            }
            if p == "weekdays" { pos += 1; return .time(from: nil, to: nil, days: [1, 2, 3, 4, 5]) }
            if p == "weekends" { pos += 1; return .time(from: nil, to: nil, days: [0, 6]) }
            if p == "daily" { pos += 1; return .always }
            let dayList = p.split(separator: ",").map(String.init)
            if !dayList.isEmpty, dayList.allSatisfy({ RuleParser.dayWords[$0] != nil }) {
                pos += 1
                return .time(from: nil, to: nil, days: dayList.compactMap { RuleParser.dayWords[$0] })
            }
            if p == "downtime" || p == "sleep" { pos += 1; return .downtime }
            if p == "focus" {
                pos += 1
                // `focus` alone = any session; `focus deep` = that one (a name that isn't a word of the language).
                if let next = peek(), RuleParser.isSessionName(next), !RuleParser.reserved.contains(next), defs[next] == nil {
                    pos += 1
                    return .focus(next)
                }
                return .focus(nil)
            }
            if p == "locked" || p == "lock" { pos += 1; return .locked }
            if p == "until" {
                pos += 1
                guard pos < tokens.count, let date = RuleParser.untilFormatter.date(from: tokens[pos]) else {
                    throw RuleError("`until` needs a date and time like until 2026-12-10T20:30.")
                }
                pos += 1
                return .until(date)
            }
            if p == "wifi" || p.hasPrefix("wifi:") {
                var name: String
                if p == "wifi" {
                    pos += 1
                    guard pos < tokens.count else { throw RuleError("`wifi` needs a network name, e.g. wifi \"Home\".") }
                    name = RuleParser.unquote(tokens[pos])
                } else {
                    name = RuleParser.unquote(String(tokens[pos].dropFirst(5)))
                }
                pos += 1
                guard !name.isEmpty else { throw RuleError("`wifi` needs a network name, e.g. wifi \"Home\".") }
                return .wifi(name)
            }
            if p == "near" {
                pos += 1
                guard pos + 2 < tokens.count, let lat = Double(tokens[pos]), let lon = Double(tokens[pos + 1]),
                      abs(lat) <= 90, abs(lon) <= 180, let meters = RuleParser.parseDistance(tokens[pos + 2]) else {
                    throw RuleError("`near` needs a latitude, a longitude and a distance, e.g. near 51.5072 -0.1276 200m.")
                }
                pos += 3
                return .near(lat: lat, lon: lon, meters: meters)
            }
            if p == "strikes" {
                pos += 1
                guard pos < tokens.count, let count = Int(tokens[pos]), (1...50).contains(count) else {
                    throw RuleError("`strikes` needs a number of attempts, e.g. strikes 3 in 1h.")
                }
                pos += 1
                var window = 60
                if pos < tokens.count, tokens[pos].lowercased() == "in" {
                    pos += 1
                    guard pos < tokens.count, let minutes = RuleParser.parseDuration(tokens[pos]) else {
                        throw RuleError("`strikes \(count) in` needs a time up to 24h, e.g. strikes \(count) in 1h.")
                    }
                    window = minutes
                    pos += 1
                }
                return .strikes(count: count, withinMinutes: window)
            }
            if p == "usage" {
                pos += 1
                guard pos < tokens.count else { throw RuleError("`usage` needs an app, e.g. usage app:Steam over 20m.") }
                var appName: String?
                if tokens[pos].lowercased() == "app" {
                    pos += 1
                    if pos < tokens.count { appName = RuleParser.unquote(tokens[pos]); pos += 1 }
                } else if tokens[pos].lowercased().hasPrefix("app:") {
                    appName = RuleParser.unquote(String(tokens[pos].dropFirst(4)))
                    pos += 1
                } else {
                    throw RuleError("Minutes can only be counted for apps, e.g. usage app:Steam over 20m.")
                }
                guard let name = appName, !name.isEmpty else { throw RuleError("`usage app:` needs an app name.") }
                guard pos < tokens.count, tokens[pos].lowercased() == "over" else {
                    throw RuleError("`usage app:\(name)` needs `over` and a time, e.g. over 20m.")
                }
                pos += 1
                guard pos < tokens.count, let minutes = RuleParser.parseDuration(tokens[pos]) else {
                    throw RuleError("\"\(pos < tokens.count ? tokens[pos] : "")\" isn't a time (use 20m or 1h).")
                }
                pos += 1
                return .usage(app: name, overMinutes: minutes)
            }
            if p == "host" || p == "site" {
                throw RuleError("`\(raw)` conditions are for the browser extension. Here, name the app or website the rule is about.")
            }
            throw RuleError("I don't understand \"\(raw)\" in the condition. Use a time (09:00-17:00), weekdays, weekends, a day (mon,tue), downtime, usage app:X over 20m, strikes 3 in 1h, or a name from `define`.")
        }
    }

    static func parseWhen(_ tokens: [String], defs: RuleDefs) throws -> RuleCondition {
        let reader = ConditionReader(tokens: tokens, defs: defs)
        let condition = try reader.parseOr()
        if reader.pos < tokens.count { throw RuleError("Unexpected \"\(tokens[reader.pos])\" in the condition.") }
        return condition
    }

    // MARK: lines

    static func readCategories(_ head: [String], word: String) throws -> (categories: [String], targets: [RuleTarget]?) {
        let onIndex = head.firstIndex { $0.lowercased() == "on" }
        let categoryTokens = Array(head[..<(onIndex ?? head.count)])
        var categories: [String] = []
        for token in categoryTokens {
            for piece in unquote(token).split(separator: ",") {
                let c = piece.trimmingCharacters(in: .whitespaces)
                if !c.isEmpty { categories.append(c) }
            }
        }
        guard !categories.isEmpty else { throw RuleError("`\(word)` needs at least one category, e.g. \(word) gaming, \"celebrity gossip\" on app:Steam.") }
        var targets: [RuleTarget]?
        if let onIndex = onIndex {
            let parsed = try parseTargets(Array(head[(onIndex + 1)...]), what: "\(word) ... on")
            if parsed.contains(where: { !$0.isApp }) { throw RuleError("The AI judges apps. A website can't be checked here.") }
            targets = parsed
        }
        return (categories, targets)
    }

    /// Reads and writes `until 2026-12-10T20:30` in the zone in use now (the daemon sets it to the pinned zone).
    public static var untilFormatter: DateFormatter {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = NSTimeZone.default
        f.dateFormat = "yyyy-MM-dd'T'HH:mm"
        return f
    }

    /// A condition that can never be true again (a timed block that has run out).
    public static func isExpired(_ condition: RuleCondition, now: Date) -> Bool {
        switch condition {
        case .until(let date): return now >= date
        case .all(let parts): return parts.contains { isExpired($0, now: now) }
        case .any(let parts): return !parts.isEmpty && parts.allSatisfy { isExpired($0, now: now) }
        default: return false
        }
    }

    /// `group games = app:Steam, app:Discord` makes `group:games` stand for that list in other rules.
    public static func groupTable(_ lines: [String]) -> [String: String] {
        var table: [String: String] = [:]
        for line in lines {
            let t = tokenize(stripComment(line.trimmingCharacters(in: .whitespacesAndNewlines)))
            guard t.count > 3, t[0].lowercased() == "group", t[2] == "=" else { continue }
            let members = t[3...].joined(separator: " ")
            let key = t[1].lowercased()
            if let existing = table[key] { table[key] = existing + ", " + members } else { table[key] = members }
        }
        return table
    }

    public static func expandGroups(_ line: String, table: [String: String]) -> String {
        guard !table.isEmpty, line.lowercased().contains("group:") else { return line }
        var out = line
        for (name, members) in table.sorted(by: { $0.key.count > $1.key.count }) {
            out = out.replacingOccurrences(of: "group:" + name, with: members, options: .caseInsensitive)
        }
        return out
    }

    static func isTimeOnly(_ condition: RuleCondition) -> Bool {
        switch condition {
        case .always, .time, .until: return true
        case .all(let parts), .any(let parts): return parts.allSatisfy(isTimeOnly)
        case .not(let inner): return isTimeOnly(inner)
        case .downtime, .locked, .usage, .usageTotal, .wifi, .near, .strikes, .focus: return false
        }
    }

    static func isClockOrDowntime(_ condition: RuleCondition) -> Bool {
        switch condition {
        case .always, .time, .until, .downtime: return true
        case .all(let parts), .any(let parts): return parts.allSatisfy(isClockOrDowntime)
        case .not(let inner): return isClockOrDowntime(inner)
        case .locked, .usage, .usageTotal, .wifi, .near, .strikes, .focus: return false
        }
    }

    /// Before the shared rule language, `lock 22:00-07:00` meant "lock the whole Mac". Such saved lines (paused
    /// ones too) become `block everything when 22:00-07:00`, which does the same thing.
    public static func upgradeLine(_ line: String) -> String {
        guard let found = line.range(of: "^[\\s#]*lock(\\s+when)?(?=\\s)", options: [.regularExpression, .caseInsensitive]) else { return line }
        let prefix = line[found]
        let marks = prefix.prefix { $0 == "#" || $0.isWhitespace }
        return String(marks) + "block everything when" + String(line[found.upperBound...])
    }

    static func parseCover(_ head: [String], text: String, when: RuleCondition?, delayMinutes: Int?) throws -> ParsedRule {
        let keywords: Set<String> = ["label", "element", "region", "size"]
        let example = "cover app:Obsidian label \"Web viewer\" region 0.30,0.10,0.70,0.80"
        let firstKeyword = head.firstIndex { keywords.contains($0.lowercased()) } ?? head.count
        guard firstKeyword > 0 else { throw RuleError("Write a cover as: \(example)") }
        let targets = try parseTargets(Array(head[..<firstKeyword]), what: "cover")
        guard targets.count == 1, targets[0].isApp else {
            throw RuleError("A cover goes over part of one app's window. Name one app, e.g. \(example)")
        }
        var spec = CoverSpec()
        var i = firstKeyword
        while i < head.count {
            let key = head[i].lowercased()
            guard keywords.contains(key), i + 1 < head.count else {
                throw RuleError("`\(head[i])` needs a value after it. Write a cover as: \(example)")
            }
            let value = unquote(head[i + 1])
            i += 2
            switch key {
            case "size":
                let numbers = value.split(separator: ",").compactMap { Double($0.trimmingCharacters(in: .whitespaces)) }
                guard numbers.count == 2, numbers[0] > 0, numbers[1] > 0 else { throw RuleError("`size` is the width and height in points, e.g. size 240,36") }
                spec.size = numbers
            case "label":
                if !value.isEmpty { spec.label = String(value.prefix(60)) }
            case "element":
                let parts = value.components(separatedBy: "|")
                func part(_ k: Int) -> String? { k < parts.count && !parts[k].isEmpty ? parts[k] : nil }
                spec.role = part(0)
                spec.title = part(1)
                spec.identifier = part(2)
                if spec.role == nil && spec.title == nil && spec.identifier == nil {
                    throw RuleError("`element` is written \"Role|Title|Identifier\", e.g. element \"AXWebArea||\".")
                }
            default:
                let numbers = value.split(separator: ",").compactMap { Double($0.trimmingCharacters(in: .whitespaces)) }
                guard numbers.count == 4, numbers[0] >= 0, numbers[1] >= 0, numbers[2] > 0, numbers[3] > 0,
                      numbers[0] + numbers[2] <= 1.001, numbers[1] + numbers[3] <= 1.001 else {
                    throw RuleError("`region` is four numbers between 0 and 1: left, top, width, height of the window, e.g. region 0.3,0.1,0.7,0.8")
                }
                spec.region = numbers
            }
        }
        guard spec.region != nil || spec.role != nil || spec.title != nil || spec.identifier != nil else {
            throw RuleError("A cover needs `element` or `region` to say which part. Write it as: \(example)")
        }
        var rule = ParsedRule(text: text, action: .block, targets: targets, when: when, delayMinutes: delayMinutes)
        rule.cover = spec
        return rule
    }

    public static func parseLine(_ text: String, defs: RuleDefs = [:]) -> RuleLine {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return .blank }
        if trimmed.hasPrefix("#") { return .comment }
        do {
            return try parseLineThrowing(trimmed, defs: defs)
        } catch let error as RuleError {
            if let other = SuiteGrammar.elsewhere(trimmed, defs: defs) { return .elsewhere(other) }
            return .error(error.message)
        } catch {
            return .error("That line can't be read.")
        }
    }

    /// The words a rule may end with, in any order: `friction`, `delay 2h`, `priority 5`, `trial 7d`.
    struct Tail {
        var friction = false
        var delay: Int?
        var priority: Int?
        var trial: Int?
    }

    /// "7d" "12h" "1d12h" "90m" "30" (minutes) -> minutes. For `trial`, up to 90 days.
    public static func parseSpan(_ token: String, max: Int = 90 * 24 * 60) -> Int? {
        let s = token.lowercased()
        if let n = Int(s) { return (1...max).contains(n) ? n : nil }
        var total = 0, digits = ""
        var seen = Set<Character>()
        for ch in s {
            if ch.isASCII && ch.isNumber {
                digits.append(ch)
            } else if "dhm".contains(ch), !seen.contains(ch), let n = Int(digits) {
                seen.insert(ch)
                total += n * (ch == "d" ? 1440 : ch == "h" ? 60 : 1)
                digits = ""
            } else {
                return nil
            }
        }
        guard digits.isEmpty, !seen.isEmpty, (1...max).contains(total) else { return nil }
        return total
    }

    /// Takes the trailing clauses off `tokens` and reports them. Only an error for a clause that is written wrongly.
    static func peelTail(_ tokens: inout [String]) throws -> Tail {
        var tail = Tail()
        while tokens.count >= 3 {
            let last = tokens[tokens.count - 1]
            let previous = tokens[tokens.count - 2].lowercased()
            if last.lowercased() == "friction" {
                tail.friction = true
                tokens.removeLast()
            } else if previous == "delay" {
                guard tail.delay == nil else { throw RuleError("A line can only have one `delay`.") }
                guard let minutes = parseDuration(last, allowZero: true, max: maxDelayMinutes) else {
                    throw RuleError("\"\(last)\" isn't a delay (use 30m, 2h or 0).")
                }
                tail.delay = minutes
                tokens.removeLast(2)
            } else if previous == "priority" {
                guard tail.priority == nil else { throw RuleError("A line can only have one `priority`.") }
                guard let n = Int(last), (-100...100).contains(n) else {
                    throw RuleError("\"\(last)\" isn't a priority (use a whole number from -100 to 100, e.g. priority 5).")
                }
                tail.priority = n
                tokens.removeLast(2)
            } else if previous == "trial" {
                guard tail.trial == nil else { throw RuleError("A line can only have one `trial`.") }
                guard let minutes = parseSpan(last) else {
                    throw RuleError("\"\(last)\" isn't a trial length (use 3d, 12h or 90m, up to 90 days).")
                }
                tail.trial = minutes
                tokens.removeLast(2)
            } else {
                break
            }
        }
        return tail
    }

    /// The `trial` length written on a line, if any (no checking beyond that).
    public static func trialMinutes(ofLine line: String) -> Int? {
        var tokens = tokenize(stripComment(line.trimmingCharacters(in: .whitespacesAndNewlines)))
        guard let tail = try? peelTail(&tokens) else { return nil }
        return tail.trial
    }

    static func parseLineThrowing(_ trimmed: String, defs: RuleDefs) throws -> RuleLine {
        let result = try parseLineCore(trimmed, defs: defs)
        guard case .rule(var rule) = result else { return result }
        var tokens = tokenize(stripComment(trimmed))
        if let tail = try? peelTail(&tokens) {
            rule.friction = tail.friction
            rule.priority = tail.priority ?? 0
            rule.trialMinutes = tail.trial
        }
        return .rule(rule)
    }

    static func parseLineCore(_ trimmed: String, defs: RuleDefs) throws -> RuleLine {
        var tokens = tokenize(stripComment(trimmed))
        guard !tokens.isEmpty else { return .blank }
        let word = tokens[0].lowercased()
        if word == "hide" || word == "unhide" {
            throw RuleError("`\(tokens[0])` hides parts of a web page, which only the browser extension can do.")
        }
        guard actionWords.contains(word) else {
            throw RuleError("Unknown action \"\(tokens[0])\". Start a rule with \(actionWords.dropLast().joined(separator: ", ")) or define.")
        }

        if word == "group" {
            let name = tokens.count > 1 ? tokens[1].lowercased() : ""
            let valid = !name.isEmpty && name.first!.isLetter && name.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_" || $0 == "-") }
            guard valid, tokens.count > 3, tokens[2] == "=" else { throw RuleError("Write it as: group games = app:Steam, app:Discord") }
            if tokens.contains(where: { $0.lowercased() == "delay" || $0.lowercased() == "when" }) { throw RuleError("`group` lines are just a list of apps or websites.") }
            _ = try parseTargets(Array(tokens[3...]), what: "group")
            return .define(name: "group:" + name, when: .always)
        }

        if word == "define" {
            let name = tokens.count > 1 ? tokens[1].lowercased() : ""
            let valid = !name.isEmpty && name.first!.isLetter && name.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_" || $0 == "-") }
            guard valid else { throw RuleError("Write it as: define work = 09:00-17:00 weekdays") }
            guard !reserved.contains(name) else { throw RuleError("\"\(name)\" is already a word in the language; pick another name.") }
            guard tokens.count > 2, tokens[2] == "=" else { throw RuleError("Write it as: define \(name) = 09:00-17:00 weekdays") }
            guard tokens.count > 3 else { throw RuleError("`define \(name) =` needs a condition after it.") }
            if tokens.contains(where: { $0.lowercased() == "delay" }) { throw RuleError("`define` lines don't take a delay.") }
            return .define(name: name, when: try parseWhen(Array(tokens[3...]), defs: defs))
        }

        // trailing clauses, in any order: friction, delay 2h, priority 5, trial 7d
        let tail = try peelTail(&tokens)
        let delayMinutes = tail.delay
        // `block everything … strict` is the Pixel app's way of saying allow lines only; on the Mac it is always so.
        if word == "block", tokens.count > 2, tokens.last?.lowercased() == "strict", ["everything", "otherwise"].contains(tokens[1].lowercased()) {
            tokens.removeLast()
        }
        for word in ["delay", "priority", "trial"] where tokens.enumerated().contains(where: { $0.offset > 0 && $0.element.lowercased() == word }) {
            throw RuleError("`\(word)` goes at the very end of the line, e.g. block reddit.com \(word) \(word == "delay" ? "2h" : word == "priority" ? "5" : "7d").")
        }

        if word == "session" {
            return .rule(try parseSession(tokens, text: trimmed, delayMinutes: delayMinutes))
        }

        let whenIndex = tokens.indices.dropFirst().first { tokens[$0].lowercased() == "when" }
        let head = Array(tokens[1..<(whenIndex ?? tokens.count)])
        var when: RuleCondition?
        if let whenIndex = whenIndex, word != "lock" {
            let rest = Array(tokens[(whenIndex + 1)...])
            guard !rest.isEmpty else { throw RuleError("`when` needs a condition after it.") }
            when = try parseWhen(rest, defs: defs)
        }
        if word == "lock" {
            // The same meaning as in the extension and the Pixel app: while true, nothing that loosens can be started.
            let usage = "Write it as: lock 22:00-07:00, lock when downtime or lock until 2026-12-20   (add pause to a clock window to also stop waiting changes counting down)"
            var rest = Array(tokens.dropFirst())
            if rest.first?.lowercased() == "when" { rest.removeFirst() }
            if rest.contains(where: { $0.lowercased() == "when" }) { throw RuleError(usage) }
            var pause = false
            if rest.last?.lowercased() == "pause" { pause = true; rest.removeLast() }
            guard !rest.isEmpty else { throw RuleError(usage) }
            let window: RuleCondition
            if rest.count == 2, rest[0].lowercased() == "until" {
                guard let date = RuleParser.untilFormatter.date(from: rest[1].contains("T") ? rest[1] : rest[1] + "T00:00") else {
                    throw RuleError("`lock until` needs a date, e.g. lock until 2026-12-20")
                }
                window = .until(date)
            } else {
                window = try parseWhen(rest, defs: defs)
            }
            guard window != .always else { throw RuleError("That would never let you loosen anything again. Give the lock hours, days or an end date.") }
            guard isClockOrDowntime(window) else {
                throw RuleError("A lock can follow the clock, dates and downtime. Not usage, places or locked.")
            }
            if pause && !isTimeOnly(window) { throw RuleError("`pause` only goes with a clock window, e.g. lock 22:00-07:00 pause") }
            var lockRule = ParsedRule(text: trimmed, action: .block, when: window, delayMinutes: delayMinutes)
            lockRule.quiet = QuietSpec(blocksLoosening: true, pausesDelays: pause)
            return .rule(lockRule)
        }
        if word == "quiet" {
            var spec = QuietSpec()
            var rest: [String] = []
            for token in tokens.dropFirst() where token.lowercased() != "when" {
                switch token.lowercased() {
                case "nopause": spec.pausesDelays = false
                case "nolock": spec.blocksLoosening = false
                default: rest.append(token)
                }
            }
            guard !rest.isEmpty else { throw RuleError("`quiet` needs times, e.g. quiet 23:00-07:00 daily") }
            guard spec.blocksLoosening || spec.pausesDelays else { throw RuleError("`nolock nopause` together would do nothing. Leave one of them out.") }
            let window = try parseWhen(rest, defs: defs)
            guard isTimeOnly(window) else {
                throw RuleError("Quiet hours can only follow the clock: times, days, weekdays or a name from `define`.")
            }
            var quietRule = ParsedRule(text: trimmed, action: .block, when: window, delayMinutes: delayMinutes)
            quietRule.quiet = spec
            return .rule(quietRule)
        }
        if word == "cover" {
            return .rule(try parseCover(head, text: trimmed, when: when, delayMinutes: delayMinutes))
        }
        if word == "goal" {
            let example = "Write a goal as: goal app:Steam under 5h   (a week's total, shown in the weekly report)"
            guard head.count >= 3, head[head.count - 2].lowercased() == "under" else { throw RuleError(example) }
            let targets = try parseTargets(Array(head.dropLast(2)), what: "goal")
            guard targets.allSatisfy({ $0.isApp }) else { throw RuleError("Goals count time in apps, not websites.") }
            guard let minutes = parseDuration(head[head.count - 1], max: 7 * 24 * 60) else {
                throw RuleError("\"\(head[head.count - 1])\" isn't a time (use 5h or 90m).")
            }
            var goal = ParsedRule(text: trimmed, action: .block, targets: targets, delayMinutes: delayMinutes)
            goal.goalMinutes = minutes
            return .rule(goal)
        }
        if word == "intent" {
            guard !head.isEmpty else { throw RuleError("Write it as: intent app:Discord   (optionally: ... when 20:00-23:00)") }
            let targets = try parseTargets(head, what: "intent")
            guard targets.allSatisfy({ $0.isApp }) else { throw RuleError("An intent prompt can only be shown for apps, not websites.") }
            var intent = ParsedRule(text: trimmed, action: .block, targets: targets, when: when, delayMinutes: delayMinutes)
            intent.isIntent = true
            return .rule(intent)
        }
        if word == "protect" {
            guard when == nil else { throw RuleError("`protect` has no `when`: the app is protected for as long as the line is there.") }
            guard !head.isEmpty else { throw RuleError("Write it as: protect app:Firefox") }
            let targets = try parseTargets(head, what: "protect")
            guard targets.allSatisfy({ $0.isApp }) else { throw RuleError("`protect` is for apps (the program in /Applications), not websites.") }
            for case .app(let name) in targets where name.lowercased().contains("focuslock") || name.lowercased().contains("focus filter suite") {
                throw RuleError("`protect` can't name Focus Filter Suite itself; it already guards its own files.")
            }
            var guarded = ParsedRule(text: trimmed, action: .block, targets: targets, delayMinutes: delayMinutes)
            guarded.isProtect = true
            return .rule(guarded)
        }
        guard let action = RuleAction(rawValue: word) else { throw RuleError("Unknown action.") }
        var rule = ParsedRule(text: trimmed, action: action, when: when, delayMinutes: delayMinutes)

        switch action {
        case .allow, .block, .unallow, .unblock:
            guard !head.isEmpty else { throw RuleError("\(word) what? Name an app (app:Steam) or a website (reddit.com).") }
            let lowered = head.map { $0.lowercased() }
            if lowered == ["everything"] || lowered == ["otherwise"] {
                // The whole Mac, full screen. `allow` lines don't get through it.
                guard action == .block else { throw RuleError("`everything` only goes with block, e.g. block everything when downtime") }
                guard let condition = when else { throw RuleError("Say when, e.g. block everything when downtime or block everything when 22:00-07:00") }
                guard isClockOrDowntime(condition) else {
                    throw RuleError("Blocking the whole Mac can follow the clock, dates and downtime. Not usage, places or locked.")
                }
                rule.isLock = true
                rule.targets = nil
                return .rule(rule)
            }
            rule.targets = try parseTargets(head, what: word)
        case .limit:
            guard head.count >= 2 else { throw RuleError("Write a limit as: limit app:Steam 1h   (optionally: ... when weekdays)") }
            let targets = try parseTargets(Array(head.dropLast()), what: "limit")
            let appNames: [String] = targets.compactMap { if case .app(let n) = $0 { return n }; return nil }
            guard appNames.count == targets.count else {
                throw RuleError("Time limits count minutes in apps. A website can't be timed on the Mac, so use block (maybe with `when`) for it.")
            }
            guard let minutes = parseDuration(head[head.count - 1]) else {
                throw RuleError("\"\(head[head.count - 1])\" isn't a time (use 30m or 1h).")
            }
            rule.targets = targets
            rule.isLimit = true
            rule.limitMinutes = minutes
            rule.action = .block
            let used: RuleCondition = appNames.count == 1
                ? .usage(app: appNames[0], overMinutes: minutes)
                : .usageTotal(apps: appNames, overMinutes: minutes)
            if let when = when { rule.when = .all([when, used]) } else { rule.when = used }
        case .check, .uncheck:
            let lowerHead = head.map { $0.lowercased() }
            if let onAt = lowerHead.firstIndex(of: "on"), Array(lowerHead[(onAt + 1)...]) == ["downloads"] {
                let read = try readCategories(Array(head[..<onAt]), word: word)
                rule.categories = read.categories
                rule.downloads = true
                rule.targets = nil
                return .rule(rule)
            }
            let read = try readCategories(head, word: word)
            rule.categories = read.categories
            rule.targets = read.targets
        case .downtime:
            let condition = Array(tokens[1...]).filter { $0.lowercased() != "when" }
            guard !condition.isEmpty else { throw RuleError("`downtime` needs times, e.g. downtime 23:00-07:00 daily") }
            rule.when = try parseWhen(condition, defs: defs)
            rule.targets = nil
        }
        return .rule(rule)
    }

    static func isSessionName(_ name: String) -> Bool {
        guard let first = name.first, first.isLetter, first.isASCII else { return false }
        return name.allSatisfy { $0.isASCII && ($0.isLowercase || $0.isNumber || $0 == "_" || $0 == "-") }
    }

    /// `session NAME DURATION [strict] [block TARGETS]`, the Pixel app's focus sessions. Started by hand (Today, or
    /// `focuslockctl session start NAME`); while it runs it blocks its targets, and `when focus NAME` on any other line
    /// is true. Ending a session early is a loosening (it waits the Rules delay); a strict one can't be ended early.
    /// SUITE-SPEC.md §10 adds `break 5m every 25m` (the session's blocks pause for 5 m after every 25 m) and
    /// `when calendar "Study"` (it runs while a calendar event whose title has that word runs; the length is optional).
    static func parseSession(_ tokens: [String], text: String, delayMinutes: Int?) throws -> ParsedRule {
        let usage = "Write it as: session deep 50m   (a name, then how long; then optionally strict, and block app:Steam, reddit.com)"
        guard tokens.count >= 3 else { throw RuleError(usage) }
        let name = tokens[1].lowercased()
        guard isSessionName(name), !reserved.contains(name) else { throw RuleError(usage) }
        var minutes: Int?
        var rest = Array(tokens[2...])
        // `when calendar "word"` may also come last, after `block …` (the Pixel app writes it there).
        var calendar: CalendarMatch?
        if let at = rest.indices.last(where: { rest[$0].lowercased() == "when" }), at + 1 < rest.count,
           rest[at + 1].lowercased() == "calendar", rest.count - at <= 3, rest.first?.lowercased() != "when" {
            let tail = Array(rest[(at + 2)...])
            if tail.isEmpty || tail[0].hasPrefix("\"") {
                var word: String?
                if let quoted = tail.first {
                    let w = unquote(quoted).trimmingCharacters(in: .whitespaces)
                    guard !w.isEmpty, w.count <= 40 else { throw RuleError("A calendar word is 1 to 40 characters.") }
                    word = w
                }
                calendar = CalendarMatch(word: word)
                rest.removeSubrange(at...)
            }
        }
        // Same range as the Pixel app: 1 minute to 24 hours, and a longer length is refused rather than cut down.
        if let first = rest.first, !["strict", "start", "break", "when", "only", "block"].contains(first.lowercased()) {
            guard let m = parseDuration(first, max: 24 * 60 + 1), (1...(24 * 60)).contains(m) else {
                throw RuleError("\"\(first)\" isn't a length (use 45m or 2h, up to 24h).")
            }
            minutes = m
            rest.removeFirst()
        }
        var strict = false, start: Int?, startDays: [Int]?, breakMinutes: Int?, breakEvery: Int?
        // Options in any order before `block`: strict, start 09:00 [days], break 5m [every 25m], when calendar "word".
        optionLoop: while let option = rest.first?.lowercased() {
            switch option {
            case "strict":
                strict = true; rest.removeFirst()
            case "start":
                guard rest.count >= 2, let minute = minutesOfDay(rest[1]) else { throw RuleError("Write it as: session \(name) 50m start 09:00 weekdays") }
                start = minute
                rest.removeFirst(2)
                if let days = rest.first.flatMap({ sessionDays($0) }) { startDays = days.isEmpty ? nil : days; rest.removeFirst() }
            case "break":
                if rest.count >= 4, rest[2].lowercased() == "every" {
                    guard let b = parseDuration(rest[1]), (1...60).contains(b) else { throw RuleError("A break is 1 to 60 minutes, e.g. break 5m every 25m") }
                    guard let e = parseDuration(rest[3], max: 24 * 60), e >= 5 else { throw RuleError("Breaks come every 5 minutes or more, e.g. break 5m every 25m") }
                    breakMinutes = b; breakEvery = e
                    rest.removeFirst(4)
                } else {
                    guard rest.count >= 2, let m = parseDuration(rest[1]), m <= 15 else { throw RuleError("A break is up to 15m, e.g. session \(name) 50m strict break 5m (or break 5m every 25m)") }
                    breakMinutes = m
                    rest.removeFirst(2)
                }
            case "when":
                guard rest.count >= 2, rest[1].lowercased() == "calendar", calendar == nil else {
                    throw RuleError("A `session` is started by hand, with `start 09:00` or with `when calendar \"Study\"`. Use `when focus \(name)` on other lines to make them depend on it.")
                }
                rest.removeFirst(2)
                var word: String?
                if let next = rest.first, next.hasPrefix("\"") {
                    let w = unquote(next).trimmingCharacters(in: .whitespaces)
                    guard !w.isEmpty, w.count <= 40 else { throw RuleError("A calendar word is 1 to 40 characters.") }
                    word = w
                    rest.removeFirst()
                }
                calendar = CalendarMatch(word: word)
            case "only":
                throw RuleError("`only` in a session works on the Pixel app only.")
            default:
                break optionLoop
            }
        }
        guard minutes != nil || calendar != nil else { throw RuleError("\"\(tokens.count > 2 ? tokens[2] : "")\" isn't a length (use 45m or 2h, up to 24h).") }
        // The Pixel's one break a day needs strict (an ordinary session can be ended without it); a break every so often doesn't.
        if breakMinutes != nil && breakEvery == nil && !strict { throw RuleError("A break only goes in a strict session, e.g. session \(name) 50m strict break 5m") }
        var targets: [RuleTarget] = []
        if !rest.isEmpty {
            guard rest.first?.lowercased() == "block", rest.count > 1 else { throw RuleError(usage) }
            targets = try parseTargets(Array(rest.dropFirst()), what: "session … block")
        }
        var rule = ParsedRule(text: text, action: .block, targets: targets, when: .focus(name), delayMinutes: delayMinutes)
        rule.session = SessionSpec(name: name, minutes: minutes ?? 24 * 60, strict: strict, start: start, startDays: startDays,
                                   breakMinutes: breakMinutes, breakEvery: breakEvery, calendar: calendar, lengthGiven: minutes != nil ? nil : false)
        return rule
    }

    /// weekdays, weekends, daily (empty = every day) or mon,wed,fri; nil when the token isn't days.
    static func sessionDays(_ token: String) -> [Int]? {
        switch token.lowercased() {
        case "daily": return []
        case "weekdays": return [1, 2, 3, 4, 5]
        case "weekends": return [0, 6]
        default:
            let days = token.lowercased().split(separator: ",").map { dayWords[String($0)] }
            guard !days.isEmpty, days.allSatisfy({ $0 != nil }) else { return nil }
            return days.compactMap { $0 }
        }
    }

    /// Named conditions from `define` lines, in order. A name defined twice means "either".
    public static func buildDefs(_ lines: [String]) -> RuleDefs {
        var defs: RuleDefs = [:]
        for line in lines { noteDefine(parseLine(line, defs: defs), into: &defs) }
        return defs
    }

    /// A `define` the Mac can't evaluate (e.g. `define x = charging`) is kept for another device; its name is noted
    /// under `foreignPrefix` + name, so `when x` lines are kept as "not on this device" too instead of refused.
    public static let foreignPrefix = "~"

    static func noteDefine(_ parsed: RuleLine, into defs: inout RuleDefs) {
        switch parsed {
        case .define(let name, let when): defs[name, default: []].append(when)
        case .elsewhere(let other) where other.word == "define":
            let tokens = tokenize(stripComment(other.text))
            if tokens.count > 1 { defs[foreignPrefix + tokens[1].lowercased(), default: []] = [] }
        default: break
        }
    }

    /// Every line, parsed in place (a `define` only sees the names above it).
    public static func parseAll(_ lines: [String]) -> [RuleLine] {
        let allDefs = buildDefs(lines)
        let groups = groupTable(lines)
        var progressive: RuleDefs = [:]
        return lines.map { line in
            let isDefine = line.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("define")
            let parsed = parseLine(expandGroups(line, table: groups), defs: isDefine ? progressive : allDefs)
            noteDefine(parsed, into: &progressive)
            return parsed
        }
    }

    public static func parsedRules(_ lines: [String]) -> [ParsedRule] {
        parseAll(lines).compactMap { if case .rule(let rule) = $0 { return rule }; return nil }
    }
}

// MARK: - Evaluating

public struct RuleContext {
    public var target: RuleTarget
    public var now: Date
    public var calendar: Calendar
    /// A downtime schedule is running.
    public var downtimeActive: Bool
    /// Minutes of use today for an app, as written in a rule.
    public var usageMinutes: (String) -> Double
    /// Other names the target app goes by (bundle ID and display name), so `app:Zen` and `app:app.zen-browser.zen` both match.
    public var aliases: [String] = []
    /// A lock is running (timer or schedule), as opposed to `downtimeActive`, which is only a running schedule.
    public var lockActive = false
    /// Where the Mac is, as last reported by the app (nil = unknown).
    public var wifi: String?
    public var coordinate: (lat: Double, lon: Double)?
    /// An intent session is open for this app right now (so `intent` rules let it through).
    public var intentOpen = false
    /// How many times this target was stopped in the last N minutes (for `strikes`).
    public var strikeCount: (Int) -> Int = { _ in 0 }
    /// Focus sessions running now: name to the time it ends.
    public var focusSessions: [String: Date] = [:]

    public init(target: RuleTarget, now: Date, calendar: Calendar = .current, downtimeActive: Bool = false,
                usageMinutes: @escaping (String) -> Double = { _ in 0 }) {
        self.target = target
        self.now = now
        self.calendar = calendar
        self.downtimeActive = downtimeActive
        self.usageMinutes = usageMinutes
    }
}

public struct RuleOutcome: Equatable {
    public enum Kind: Equatable { case block, allow }
    public var decision: Kind?
    public var decidingRule: String?
    /// Categories the AI must judge this app against.
    public var checks: [String]
    public var downtime: Bool
    /// The block comes from an `intent` rule: the app should ask what it is for instead of just closing.
    public var intent = false
}

public enum RuleEngine {
    public static func inWindow(_ minute: Int, from: Int, to: Int) -> Bool {
        from < to ? (minute >= from && minute < to) : (minute >= from || minute < to)    // from > to runs past midnight
    }

    public static func matches(_ condition: RuleCondition, _ ctx: RuleContext) -> Bool {
        switch condition {
        case .always: return true
        case .all(let parts): return parts.allSatisfy { matches($0, ctx) }
        case .any(let parts): return parts.contains { matches($0, ctx) }
        case .not(let inner): return !matches(inner, ctx)
        case .downtime: return ctx.downtimeActive
        case .locked: return ctx.lockActive
        case .until(let date): return ctx.now < date
        case .time(let from, let to, let days):
            let parts = ctx.calendar.dateComponents([.weekday, .hour, .minute], from: ctx.now)
            if let days = days, !days.isEmpty, !days.contains((parts.weekday ?? 1) - 1) { return false }
            guard let from = from, let to = to else { return true }
            return inWindow((parts.hour ?? 0) * 60 + (parts.minute ?? 0), from: from, to: to)
        case .usage(let app, let over):
            return ctx.usageMinutes(app) > Double(over)
        case .usageTotal(let apps, let over):
            return apps.reduce(0.0) { $0 + ctx.usageMinutes($1) } > Double(over)
        case .wifi(let name):
            return ctx.wifi?.lowercased() == name.lowercased()
        case .near(let lat, let lon, let meters):
            guard let here = ctx.coordinate else { return false }
            return RuleParser.distanceMeters(lat, lon, here.lat, here.lon) <= meters
        case .strikes(let count, let window):
            return ctx.strikeCount(window) >= count
        case .focus(let name):
            return ctx.focusSessions.contains { $0.value > ctx.now && (name == nil || $0.key == name) }
        }
    }

    static func labels(_ domain: String) -> Int { domain.split(separator: ".").count }

    public static func siteMatches(host: String, domain: String) -> Bool {
        host == domain || host.hasSuffix("." + domain)
    }

    /// How specifically a rule names the thing being judged: -1 = not at all, 0 = no target (matches everything).
    static func score(_ rule: ParsedRule, _ target: RuleTarget, aliases: [String] = []) -> Int {
        guard let targets = rule.targets else { return 0 }
        var best = -1
        for t in targets {
            switch (t, target) {
            case (.app(let a), .app(let b)):
                let wanted = a.lowercased()
                if wanted == b.lowercased() || aliases.contains(where: { $0.lowercased() == wanted }) { best = max(best, 100) }
            case (.script(let a), .script(let b)):
                if a.lowercased() == b.lowercased() { best = max(best, 100) }
            case (.site(let d), .site(let host)):
                if siteMatches(host: host, domain: d) { best = max(best, labels(d) * 10 + 1) }
            default:
                break
            }
        }
        return best
    }

    public static func downtimeActive(_ rules: [ParsedRule], _ ctx: RuleContext) -> Bool {
        var base = ctx
        base.downtimeActive = false
        return rules.contains { $0.action == .downtime && ($0.when.map { matches($0, base) } ?? false) }
    }

    public static func evaluate(_ rules: [ParsedRule], _ ctx: RuleContext) -> RuleOutcome {
        var context = ctx
        let down = ctx.downtimeActive || downtimeActive(rules, ctx)
        context.downtimeActive = down

        struct Candidate { var rule: ParsedRule; var score: Int; var block: Bool }
        var candidates: [Candidate] = []
        var unblocks: [Int] = [], unallows: [Int] = []
        var checks: [(String, Int)] = [], unchecks: [(String, Int)] = []

        for rule in rules where rule.action != .downtime && !rule.downloads && rule.cover == nil && !rule.isLock && rule.quiet == nil && rule.goalMinutes == nil && !rule.isProtect {
            let s = score(rule, context.target, aliases: context.aliases)
            guard s >= 0 else { continue }
            if rule.isIntent && context.intentOpen { continue }       // a session is open: the app is allowed in
            if let when = rule.when, !matches(when, context) { continue }
            switch rule.action {
            case .block: candidates.append(Candidate(rule: rule, score: s, block: true))
            case .allow: candidates.append(Candidate(rule: rule, score: s, block: false))
            case .unblock: unblocks.append(s)
            case .unallow: unallows.append(s)
            case .check: rule.categories.forEach { checks.append(($0, s)) }
            case .uncheck: rule.categories.forEach { unchecks.append(($0.lowercased(), s)) }
            case .limit, .downtime: break
            }
        }

        let live = candidates.filter { c in
            let cancels = c.block ? unblocks : unallows
            return !cancels.contains { $0 >= c.score }
        }
        var best: Candidate?
        for c in live {
            guard let current = best else { best = c; continue }
            if c.rule.priority != current.rule.priority {
                if c.rule.priority > current.rule.priority { best = c }
            } else if c.score != current.score {
                if c.score > current.score { best = c }
            } else if c.block && !current.block {
                best = c
            } else if c.block && current.block && current.rule.isIntent && !c.rule.isIntent {
                best = c          // a plain block is firmer than a prompt
            }
        }

        var surviving: [String] = []
        for (category, s) in checks {
            let cancelled = unchecks.contains { $0.0 == category.lowercased() && $0.1 >= s }
            if !cancelled && !surviving.contains(where: { $0.lowercased() == category.lowercased() }) { surviving.append(category) }
        }
        let allowed = best.map { !$0.block } ?? false
        return RuleOutcome(
            decision: best.map { $0.block ? RuleOutcome.Kind.block : RuleOutcome.Kind.allow },
            decidingRule: best?.rule.text,
            checks: allowed ? [] : surviving,
            downtime: down,
            intent: best.map { $0.block && $0.rule.isIntent } ?? false)
    }

    // MARK: what a set of rules talks about

    /// Every app and website named by a rule that can block (so the daemon knows what to judge).
    public static func mentionedTargets(_ rules: [ParsedRule]) -> [RuleTarget] {
        var seen: [RuleTarget] = []
        for rule in rules where rule.action != .downtime && rule.cover == nil && !rule.isLock && rule.quiet == nil && rule.goalMinutes == nil && !rule.isProtect {
            for t in rule.targets ?? [] where !seen.contains(t) { seen.append(t) }
        }
        return seen
    }

    /// The apps named by `protect` lines (a name or a bundle ID, as written).
    public static func protectedSpecs(_ rules: [ParsedRule]) -> [String] {
        var out: [String] = []
        for rule in rules where rule.isProtect {
            for case .app(let name) in rule.targets ?? [] where !out.contains(name) { out.append(name) }
        }
        return out
    }
}

// MARK: - Plain language

public enum RuleText {
    private static func quotedIfNeeded(_ text: String) -> String {
        text.contains(" ") || text.contains(",") ? "\"\(text)\"" : text
    }

    /// An old Apps-tab entry written as rules: blocked during any lock, plus one line for each of its own windows.
    public static func lines(for app: BlockedApp, windows: [Schedule]) -> [String] {
        let target: String
        if let script = app.scriptContains, !script.isEmpty { target = "script:" + quotedIfNeeded(script) }
        else if let id = app.bundleID, !id.isEmpty { target = "app:" + id }
        else { target = "app:" + quotedIfNeeded(app.nameContains ?? app.displayName) }
        var out = ["block \(target) when locked"]
        let dayNames = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"]
        for window in windows where window.enabled && !window.weekdays.isEmpty {
            let days = window.weekdays.sorted().filter { (1...7).contains($0) }.map { dayNames[$0 - 1] }.joined(separator: ",")
            let from = String(format: "%02d:%02d", window.startMinute / 60, window.startMinute % 60)
            let to = String(format: "%02d:%02d", window.endMinute / 60, window.endMinute % 60)
            out.append("block \(target) when \(from)-\(to) \(days)")
        }
        return out
    }

    public static func describeCondition(_ c: RuleCondition) -> String {
        switch c {
        case .always: return "always"
        case .all(let parts): return parts.map(describeCondition).joined(separator: " and ")
        case .any(let parts): return "(" + parts.map(describeCondition).joined(separator: " or ") + ")"
        case .not(let inner):
            if inner == .downtime { return "downtime is not active" }
            if inner == .locked { return "no lock is running" }
            return "not (" + describeCondition(inner) + ")"
        case .downtime: return "downtime is active"
        case .locked: return "a lock is running"
        case .until(let date): return "it is before " + RuleParser.untilFormatter.string(from: date).replacingOccurrences(of: "T", with: " ")
        case .usage(let app, let over): return "\(app) has been used for more than \(RuleParser.formatDuration(over)) today"
        case .usageTotal(let apps, let over): return "\(apps.joined(separator: " and ")) together have been used for more than \(RuleParser.formatDuration(over)) today"
        case .wifi(let name): return "connected to the Wi-Fi \"\(name)\""
        case .near(_, _, let meters): return "within \(Int(meters)) m of a saved place"
        case .strikes(let count, let window): return "it has been stopped \(count) or more times in the last \(RuleParser.formatDuration(window))"
        case .focus(let name): return name.map { "focus session \"\($0)\" is running" } ?? "a focus session is running"
        case .time(let from, let to, let days):
            var parts: [String] = []
            if let days = days, !days.isEmpty {
                let names = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]
                if Set(days) == Set([1, 2, 3, 4, 5]) { parts.append("on weekdays") }
                else if Set(days) == Set([0, 6]) { parts.append("on weekends") }
                else { parts.append("on " + days.sorted().map { names[$0 % 7] }.joined(separator: ", ")) }
            }
            if let from = from, let to = to { parts.append("between \(clock(from)) and \(clock(to))") }
            return parts.isEmpty ? "always" : parts.joined(separator: " ")
        }
    }

    static func clock(_ minutes: Int) -> String { String(format: "%02d:%02d", minutes / 60, minutes % 60) }

    public static func describe(_ rule: ParsedRule) -> String {
        var text = describeCore(rule)
        if rule.priority != 0 { text += " (priority \(rule.priority))" }
        if let trial = rule.trialMinutes { text += " (a trial: ends by itself \(RuleParser.formatSpan(trial)) after it was added)" }
        if rule.friction { text += " (loosening it asks for a reason, a 60 second wait and a second confirmation)" }
        return text
    }

    static func describeCore(_ rule: ParsedRule) -> String {
        let names = (rule.targets ?? []).map { $0.label }.joined(separator: ", ")
        if let session = rule.session {
            let blocks = names.isEmpty ? "blocks nothing by itself (use `when focus \(session.name)` on other lines)" : "blocks \(names)"
            let starts = session.start.map { minute in
                let days = session.startDays.map { d in d == [1, 2, 3, 4, 5] ? " on weekdays" : d == [0, 6] ? " at weekends" : " on " + d.map { ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"][$0] }.joined(separator: ", ") } ?? " every day"
                return "starts by itself at \(SuiteFormat.time(minuteOfDay: minute))\(days)"
            } ?? "once you start it"
            let length = session.lengthGiven == false ? "while the event runs" : RuleParser.formatDuration(session.minutes)
            let begins = session.calendar.map { c in "starts with a calendar event" + (c.word.map { " titled with \"\($0)\"" } ?? "") } ?? starts
            var breaks = ""
            if let b = session.breakMinutes {
                breaks = session.breakEvery.map { "; a \(RuleParser.formatDuration(b)) break after every \(RuleParser.formatDuration($0)), when its blocks pause" }
                    ?? " (its one break a day is on Android only; the Mac keeps it running)"
            }
            return "Focus session \"\(session.name)\": \(length) \(begins), \(blocks)"
                + (session.strict ? "; strict, so it can't be ended early" : "") + breaks
        }
        if rule.isProtect { return "Protect \(names) from being deleted or moved, and from updating itself, while this line exists" }
        if rule.isIntent {
            return "Ask what you are here for, and for how long, before opening \(names)" + (rule.when.map { " when " + describeCondition($0) } ?? "")
        }
        if let goal = rule.goalMinutes { return "Goal: \(names) under \(RuleParser.formatDuration(goal)) in a week (shown in the weekly report; blocks nothing)" }
        var base: String
        if rule.isLimit, let minutes = rule.limitMinutes {
            base = "Block \(names) after \(RuleParser.formatDuration(minutes)) of \((rule.targets?.count ?? 1) > 1 ? "combined " : "")use a day"
            if case .all(let parts)? = rule.when, parts.count == 2 { base += " when " + describeCondition(parts[0]) }
            return base
        }
        switch rule.action {
        case .block where rule.quiet != nil:
            let spec = rule.quiet ?? QuietSpec()
            let what = spec.blocksLoosening && spec.pausesDelays ? "nothing that loosens can be started, and waiting changes pause"
                : (spec.blocksLoosening ? "nothing that loosens can be started" : "waiting changes pause")
            return "Loosening lock" + (rule.when.map { " when " + describeCondition($0) } ?? "") + ": " + what
        case .block where rule.isLock:
            return "Lock the whole Mac (full screen)" + (rule.when.map { " when " + describeCondition($0) } ?? "")
        case .block where rule.cover != nil:
            base = "Cover \"" + (rule.cover?.label ?? "") + "\" in \(names) with a barrier"
        case .block: base = "Block \(names)"
        case .allow: base = "Allow \(names)"
        case .unblock: base = "Don't block \(names)"
        case .unallow: base = "Cancel allowing \(names)"
        case .check where rule.downloads:
            base = "Ask the AI about each yt-dlp download, and stop it if the video is about " + rule.categories.joined(separator: ", ")
        case .uncheck where rule.downloads:
            base = "Don't stop yt-dlp downloads about " + rule.categories.joined(separator: ", ")
        case .check:
            base = (names.isEmpty ? "Ask the AI about every installed app, and block it if it is about " : "Ask the AI whether \(names) is about ")
                + rule.categories.joined(separator: ", ") + (names.isEmpty ? "" : ", and block it if so")
        case .uncheck: base = "Don't check " + rule.categories.joined(separator: ", ") + (names.isEmpty ? "" : " for \(names)")
        case .downtime: return "Downtime is " + (rule.when.map(describeCondition) ?? "never")
        case .limit: base = "Limit \(names)"
        }
        if let when = rule.when { base += " when " + describeCondition(when) }
        return base
    }

    /// `limit app:"Visual Studio Code" 1h30m`
    public static func limitLine(app: String, minutes: Int) -> String {
        let name = app.contains(" ") || app.contains(",") ? "\"\(app)\"" : app
        return "limit app:\(name) \(RuleParser.formatDuration(minutes))"
    }
}

// MARK: - Which edits wait

public enum RuleChange {
    public enum Kind: Equatable {
        case blank
        case define(String)
        /// Adding it restricts more (or nothing yet); removing it loosens (or nothing).
        case restricting
        /// Adding it loosens; removing it restricts more.
        case loosening
        case invalid(String)
    }

    public static func kind(of line: String, defs: RuleDefs) -> (Kind, ParsedRule?) {
        switch RuleParser.parseLine(line, defs: defs) {
        case .blank, .comment: return (.blank, nil)
        case .define(let name, _): return (.define(name), nil)
        case .elsewhere(let other):
            // A `define` kept for another device still names a condition: it waits like one (below).
            if other.word == "define" {
                let tokens = RuleParser.tokenize(RuleParser.stripComment(other.text))
                if tokens.count > 1 { return (.define(tokens[1].lowercased()), nil) }
            }
            return (other.loosening ? .loosening : .restricting, nil)
        case .error(let message): return (.invalid(message), nil)
        case .rule(let rule):
            if rule.goalMinutes != nil { return (.blank, rule) }      // a goal blocks nothing, so it is instant both ways
            return (rule.action.isLoosening ? .loosening : .restricting, rule)
        }
    }

    /// Does adding this line need to wait? (Loosening lines, and widening an existing named condition.)
    public static func addWaits(_ line: String, existing: [String]) -> Bool {
        let after = existing + [line]
        let expanded = RuleParser.expandGroups(line, table: RuleParser.groupTable(after))
        let (kind, _) = Self.kind(of: expanded, defs: RuleParser.buildDefs(after))
        switch kind {
        case .blank, .restricting, .invalid: return false
        case .loosening: return true
        case .define(let name):
            // Widening a name already in use waits, whichever device it was written for: a Mac define for a name
            // kept for another device would switch its `when` lines on here, and the reverse widens them there.
            let defs = RuleParser.buildDefs(existing)
            return defs[name] != nil || defs[RuleParser.foreignPrefix + name] != nil
        }
    }

    /// Does removing this line need to wait? (Restricting lines, and any `define`.)
    public static func removeWaits(_ line: String, existing: [String]) -> Bool {
        let expanded = RuleParser.expandGroups(line, table: RuleParser.groupTable(existing))
        let (kind, _) = Self.kind(of: expanded, defs: RuleParser.buildDefs(existing))
        switch kind {
        case .blank, .loosening, .invalid: return false
        case .restricting, .define: return true
        }
    }

    /// Does the line carry `friction`?
    public static func hasFriction(_ line: String, existing: [String]) -> Bool {
        let expanded = RuleParser.expandGroups(line, table: RuleParser.groupTable(existing + [line]))
        if case .rule(let rule) = RuleParser.parseLine(expanded, defs: RuleParser.buildDefs(existing + [line])) { return rule.friction }
        return false
    }

    /// Friction: a reason of at least this many characters, then a second ask once the cool-off has passed
    /// (and before the first ask goes stale).
    public static let minReasonLength = 10
    public static let frictionCooldown: TimeInterval = 60
    public static let frictionWindow: TimeInterval = 600

    /// The lines in an update that loosen something and carry `friction`, so need a reason first.
    public static func reasonsNeeded(add: [String], remove: [String], existing: [String], ghosts: [String]) -> [String] {
        var needed: [String] = []
        for line in add where !existing.contains(line) && !ghosts.contains(line) {
            if addWaits(line, existing: existing), hasFriction(line, existing: existing) { needed.append(line) }
        }
        for line in remove where existing.contains(line) {
            if removeWaits(line, existing: existing), hasFriction(line, existing: existing) { needed.append(line) }
        }
        return needed
    }

    /// The line's own `delay`, which can only lengthen the wait.
    public static func ownDelay(_ line: String, existing: [String]) -> TimeInterval {
        let expanded = RuleParser.expandGroups(line, table: RuleParser.groupTable(existing + [line]))
        if case .rule(let rule) = RuleParser.parseLine(expanded, defs: RuleParser.buildDefs(existing + [line])),
           let minutes = rule.delayMinutes {
            return TimeInterval(minutes * 60)
        }
        return 0
    }
}
