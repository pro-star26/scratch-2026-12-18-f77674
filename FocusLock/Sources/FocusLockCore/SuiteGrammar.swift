import Foundation

// MARK: - One rule language (SUITE-SPEC.md §9)
//
// The Pixel app's grammar (android/.../core/RuleManual.kt) is the reference. A line the Mac can't enforce but that is
// written correctly for another device is kept and shown as "not on this device": never refused, never dropped, so a
// rules file from another device always loads. A line that is wrong everywhere (a typo) is still an error.

/// A correct suite line that this Mac keeps but doesn't enforce.
public struct ElsewhereLine: Equatable {
    public var text: String
    /// The action word (`block`, `mute`, `require`...).
    public var word: String
    /// Adding it loosens (allow, unblock, uncheck, unhide), so adding waits and removing is instant. Every other
    /// line restricts on the device that runs it, so removing it waits here too: a line can't be dropped through the
    /// Mac faster than on the device it is for.
    public var loosening: Bool
    /// Why the Mac can't do it, in a few plain words.
    public var why: String

    /// How the rules list shows it.
    public var label: String { "Not on this device. " + why }
}

public enum SuiteGrammar {
    static let looseningWords: Set<String> = ["allow", "unblock", "uncheck", "unhide"]
    static let targetActions: Set<String> = ["block", "allow", "unblock", "unallow", "intent", "protect", "keepalive", "mute", "hide", "unhide"]
    static let conditionWords: Set<String> = ["weekdays", "weekends", "daily", "downtime", "charging", "driving", "sleep", "locked", "otherwise"]
    static let dayWords: Set<String> = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"]
    static let joinWords: Set<String> = ["and", "or", "not", "(", ")"]

    /// The line as a suite line kept for another device, or nil when it isn't correct anywhere.
    public static func elsewhere(_ trimmed: String, defs: RuleDefs) -> ElsewhereLine? {
        var tokens = RuleParser.tokenize(RuleParser.stripComment(trimmed))
        guard let first = tokens.first?.lowercased() else { return nil }
        guard peelTail(&tokens) else { return nil }
        let foreign = Set(defs.keys.filter { $0.hasPrefix(RuleParser.foreignPrefix) }.map { String($0.dropFirst(RuleParser.foreignPrefix.count)) })
        let names = Set(defs.keys).union(foreign)
        guard let why = check(first, tokens, names: names, foreign: foreign) else { return nil }
        return ElsewhereLine(text: trimmed, word: first, loosening: looseningWords.contains(first), why: why)
    }

    /// Takes off `delay 2h`, `priority 5`, `trial 7d` / `trial until DATE`, `friction` and a final `strict`.
    static func peelTail(_ tokens: inout [String]) -> Bool {
        var seen = Set<String>()
        while tokens.count >= 3 {
            let clause = tokens[tokens.count - 2].lowercased()
            if ["delay", "priority", "trial", "until"].contains(clause) {
                let key = clause == "until" ? "trial" : clause
                if seen.contains(key) { return false }
                seen.insert(key)
            }
            let last = tokens[tokens.count - 1].lowercased(), previous = tokens[tokens.count - 2].lowercased()
            if last == "friction" { tokens.removeLast(); continue }
            if previous == "delay" { guard RuleParser.parseDuration(last, allowZero: true, max: RuleParser.maxDelayMinutes) != nil else { return false }; tokens.removeLast(2); continue }
            if previous == "priority" { guard let n = Int(last), (-100...100).contains(n) else { return false }; tokens.removeLast(2); continue }
            if previous == "trial" { guard RuleParser.parseSpan(last) != nil else { return false }; tokens.removeLast(2); continue }
            if tokens.count >= 4, tokens[tokens.count - 3].lowercased() == "trial", previous == "until" {
                guard isDate(last) else { return false }; tokens.removeLast(3); continue
            }
            break
        }
        return true
    }

    /// nil = not a correct line; otherwise why the Mac doesn't run it.
    static func check(_ word: String, _ tokens: [String], names: Set<String>, foreign: Set<String> = []) -> String? {
        let whenIndex = tokens.indices.dropFirst().first { tokens[$0].lowercased() == "when" }
        let head = Array(tokens[1..<(whenIndex ?? tokens.count)])
        let condition = whenIndex.map { Array(tokens[($0 + 1)...]) }
        if let condition = condition, !isCondition(condition, names: names) { return nil }
        let why = condition.flatMap { conditionWhy($0) ?? foreignWhy($0, foreign: foreign) }

        switch word {
        case "block", "allow", "unblock", "unallow", "intent", "protect", "keepalive", "mute":
            // The extension's `block search WORDS…`: searches for those words.
            if (word == "block" || word == "unblock"), head.first?.lowercased() == "search" {
                guard head.count >= 2 else { return nil }
                return "Blocking searches is for the browser extension."
            }
            // The extension's `block youtube.com except khanacademy.org`.
            var head = head
            var except = false
            if let e = head.firstIndex(where: { $0.lowercased() == "except" }), word == "block" || word == "allow" || word == "unblock" {
                guard e > 0, e + 1 < head.count, head[(e + 1)...].allSatisfy(isWhat) else { return nil }
                head = Array(head[..<e])
                except = true
            }
            guard !head.isEmpty, head.allSatisfy(isWhat) else { return nil }
            if except { return "Exceptions written with except are for the browser extension." }
            if (word == "protect" || word == "keepalive") && condition != nil { return nil }
            if word == "keepalive" { return "Keeping an app running is for Android." }
            if word == "mute" { return "Muting notifications is for Android." }
            return why ?? whatWhy(head) ?? "Written for another device."
        case "hide", "unhide":
            guard !head.isEmpty, head.allSatisfy({ hideNames.contains($0.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: ","))) }) else { return nil }
            return "Hiding part of an app or page is for Android and the browser extension."
        case "limit":
            // limit TARGET 30m [per week|per day]
            var rest = head
            if rest.count >= 2, rest[rest.count - 2].lowercased() == "per", ["week", "day"].contains(rest.last!.lowercased()) { rest.removeLast(2) }
            guard rest.count >= 2, RuleParser.parseDuration(rest.last!, max: 7 * 1440) != nil, rest.dropLast().allSatisfy(isWhat) else { return nil }
            if head.contains(where: { $0.lowercased() == "week" }) { return "Weekly limits work on Android." }
            return why ?? whatWhy(Array(rest.dropLast())) ?? "Written for another device."
        case "ask":
            // The extension's `ask reddit.com, youtube.com [pause 10s] [every 30m]`.
            var rest = head
            var i = rest.count - 2
            while i >= 1 {
                let w = rest[i].lowercased()
                if w == "pause" { guard isSecondsUpTo120(rest[i + 1]) else { return nil }; rest.removeSubrange(i...(i + 1)) }
                else if w == "every" { guard RuleParser.parseDuration(rest[i + 1]) != nil else { return nil }; rest.removeSubrange(i...(i + 1)) }
                i -= 1
            }
            guard !rest.isEmpty, rest.allSatisfy(isWhat) else { return nil }
            return "Asking first on websites is for the browser extension."
        case "pause":
            // pause TARGET 10s [for 10m]
            var rest = head
            if rest.count >= 3, rest[rest.count - 2].lowercased() == "for" {
                guard RuleParser.parseDuration(rest.last!) != nil else { return nil }
                rest.removeLast(2)
            }
            guard rest.count >= 2, isSeconds(rest.last!), rest.dropLast().allSatisfy(isWhat) else { return nil }
            return "A wait before an app opens is for Android."
        case "check", "uncheck":
            guard !head.isEmpty else { return nil }
            if let on = head.firstIndex(where: { $0.lowercased() == "on" }) {
                guard on > 0, on + 1 < head.count, head[(on + 1)...].allSatisfy(isWhat) else { return nil }
            }
            return why ?? "Checks on apps from another device."
        case "downtime":
            guard condition == nil, head.count >= 1, isCondition(head, names: names) else { return nil }
            return conditionWhy(head) ?? foreignWhy(head, foreign: foreign) ?? "Written for another device."
        case "lock":
            if head.isEmpty { return condition == nil ? nil : (why ?? "Written for another device.") }
            if head.first?.lowercased() == "until" { return head.count == 2 && isDate(head[1]) ? "Written for another device." : nil }
            var rest = head
            if rest.last?.lowercased() == "pause" { rest.removeLast() }
            if let range = rest.first.flatMap({ RuleParser.parseTimeRange($0) }), range.0 == range.1 { return nil }   // never ends
            guard !rest.isEmpty, isCondition(rest, names: names) else { return nil }
            return conditionWhy(rest) ?? foreignWhy(rest, foreign: foreign) ?? "Written for another device."
        case "define":
            guard tokens.count > 3, tokens[2] == "=", isName(tokens[1].lowercased()), isCondition(Array(tokens[3...]), names: names) else { return nil }
            return conditionWhy(Array(tokens[3...])) ?? foreignWhy(Array(tokens[3...]), foreign: foreign) ?? "Written for another device."
        case "open":
            guard head.map({ $0.lowercased() }).joined(separator: " ").replacingOccurrences(of: "/", with: " ") == "instagram messages" else { return nil }
            return "Opening an app on one page is for Android."
        case "require":
            guard head.count >= 2, ["extension", "browser"].contains(head[0].lowercased()), isName(head[1].lowercased()) else { return nil }
            if head.count > 2 { guard head[2].lowercased() == "except", head.count > 3, head[3...].allSatisfy(isWhat) else { return nil } }
            return "Browser requirements are for Android."
        case "session":
            return sessionWhy(tokens)
        case "group":
            // The Pixel's `group NAME when COND:` heading (lines under it are indented).
            guard tokens.count >= 4, isName(tokens[1].lowercased()), tokens[2].lowercased() == "when", tokens.last!.hasSuffix(":") else { return nil }
            var cond = Array(tokens[3...])
            cond[cond.count - 1] = String(cond[cond.count - 1].dropLast())
            if cond.last!.isEmpty { cond.removeLast() }
            guard !cond.isEmpty, isCondition(cond, names: names) else { return nil }
            return "Groups with a shared condition are for Android."
        default:
            return nil
        }
    }

    /// `session NAME [DUR] [strict] [start HH:MM DAYS] [break DUR [every DUR]] [when calendar "word"] [only|block TARGETS]`:
    /// the only form the Mac doesn't run is `only` (block everything except some apps).
    static func sessionWhy(_ tokens: [String]) -> String? {
        guard tokens.count >= 3, RuleParser.isSessionName(tokens[1].lowercased()) else { return nil }
        var rest = Array(tokens[2...])
        var hasLength = false
        if let first = rest.first?.lowercased(), !["strict", "start", "break", "when", "only", "block"].contains(first) {
            guard let minutes = RuleParser.parseDuration(first, max: 24 * 60 + 1), (1...(24 * 60)).contains(minutes) else { return nil }
            hasLength = true
            rest.removeFirst()
        }
        var hasOnly = false, hasCalendar = false
        var strict = false, hasBreak = false, hasEvery = false
        // `when calendar "word"` may also come last, after `only …` / `block …`.
        if let at = rest.indices.last(where: { rest[$0].lowercased() == "when" }), at > 0, at + 1 < rest.count,
           rest[at + 1].lowercased() == "calendar", rest.count - at <= 3 {
            let tail = Array(rest[(at + 2)...])
            if tail.isEmpty || (tail[0].count >= 3 && tail[0].hasPrefix("\"") && tail[0].hasSuffix("\"")) {
                hasCalendar = true
                rest.removeSubrange(at...)
            }
        }
        while let next = rest.first?.lowercased() {
            switch next {
            case "strict": strict = true; rest.removeFirst()
            case "start":
                guard rest.count >= 2, RuleParser.minutesOfDay(rest[1]) != nil else { return nil }
                rest.removeFirst(2)
                if let days = rest.first?.lowercased(), isDays(days) { rest.removeFirst() }
            case "break":
                if rest.count >= 4, rest[2].lowercased() == "every" {
                    guard let b = RuleParser.parseDuration(rest[1]), (1...60).contains(b),
                          let e = RuleParser.parseDuration(rest[3], max: 24 * 60), e >= 5 else { return nil }
                    hasEvery = true
                    rest.removeFirst(4)
                } else {
                    guard rest.count >= 2, let m = RuleParser.parseDuration(rest[1]), m <= 15 else { return nil }
                    rest.removeFirst(2)
                }
                hasBreak = true
            case "when":
                guard rest.count >= 2, rest[1].lowercased() == "calendar", !hasCalendar else { return nil }
                rest.removeFirst(2)
                if let w = rest.first, w.hasPrefix("\"") { guard w.count >= 3, w.hasSuffix("\"") else { return nil }; rest.removeFirst() }
                hasCalendar = true
            case "only", "block":
                hasOnly = next == "only"
                if rest.last?.lowercased() == "strict" { strict = true; rest.removeLast() }
                guard rest.count >= 2, rest.dropFirst().allSatisfy(isWhat) else { return nil }
                rest = []
            default:
                return nil
            }
        }
        guard hasLength || hasCalendar else { return nil }
        if hasBreak && !hasEvery && !strict { return nil }      // the one break a day only goes in a strict session
        return hasOnly ? "A session that allows only some apps is for Android." : "Written for another device."
    }

    // MARK: pieces

    static func unquote(_ token: String) -> String { RuleParser.unquote(token) }

    static func isName(_ text: String) -> Bool {
        guard let first = text.first, first.isLetter else { return false }
        return text.allSatisfy { $0.isLetter || $0.isNumber || "_-.:/".contains($0) }
    }

    /// The Pixel app's names for apps and their sections (`instagram`, `instagram/reels`).
    static let aliases: Set<String> = ["instagram", "snapchat"]
    static let sections: Set<String> = ["reels", "explore", "stories", "home", "public", "spotlight", "messages"]
    /// Pixel sections and the extension's page features (`hide shorts`).
    static let hideNames: Set<String> = ["reels", "explore", "instagram-stories", "instagram-home", "snapchat-stories", "public-stories", "spotlight",
                                         "shorts", "youtube-home", "youtube-sidebar", "youtube-comments", "youtube-previews",
                                         "reddit-home", "reddit-subreddits", "reddit-sidebar"]

    /// An app, package, site, section (instagram/reels), quoted category, app:X or everything.
    static func isWhat(_ token: String) -> Bool {
        if token == "," { return true }
        let t = token.trimmingCharacters(in: CharacterSet(charactersIn: ","))
        if t.hasPrefix("\"") { return t.count >= 3 && t.hasSuffix("\"") }
        let lower = t.lowercased()
        if lower == "everything" || lower == "otherwise" { return true }
        if lower.hasPrefix("app:") { return lower.count > 4 }
        return lower.split(separator: ",").allSatisfy { piece in
            let parts = piece.split(separator: "/").map(String.init)
            if parts.count == 2, aliases.contains(parts[0]) { return sections.contains(parts[1]) }
            // A website with a path, like reddit.com/r/learnmath (the extension blocks parts of sites).
            if parts.count >= 2, parts[0].contains("."), isName(parts[0]) { return parts.dropFirst().allSatisfy { !$0.isEmpty } }
            return parts.count == 1 && (aliases.contains(parts[0]) || (parts[0].contains(".") && isName(parts[0])))
        }
    }

    /// The Pixel's `pause` wait: 3 to 120 seconds.
    static func isSeconds(_ token: String) -> Bool {
        let s = token.lowercased()
        guard s.hasSuffix("s"), let n = Int(s.dropLast()) else { return false }
        return (3...120).contains(n)
    }

    /// The extension's `ask … pause 10s`: 0 to 120 seconds (or `2m`).
    static func isSecondsUpTo120(_ token: String) -> Bool {
        let s = token.lowercased()
        if s.hasSuffix("m"), let n = Int(s.dropLast()) { return (0...2).contains(n) }
        guard let n = Int(s.hasSuffix("s") ? String(s.dropLast()) : s) else { return false }
        return (0...120).contains(n)
    }

    static func isDate(_ token: String) -> Bool {
        let t = token.uppercased()
        let date = t.split(separator: "T").first.map(String.init) ?? t
        let parts = date.split(separator: "-")
        return parts.count == 3 && parts[0].count == 4 && parts.allSatisfy { Int($0) != nil }
    }

    static func isDays(_ token: String) -> Bool {
        let t = token.lowercased()
        if ["weekdays", "weekends", "daily"].contains(t) { return true }
        return t.split(separator: ",").allSatisfy { dayWords.contains(String($0)) }
    }

    /// Does this read as a `when` condition in the suite language?
    static func isCondition(_ tokens: [String], names: Set<String>) -> Bool {
        var i = 0
        var atoms = 0
        func next() -> String? { i < tokens.count ? tokens[i] : nil }
        while i < tokens.count {
            let raw = tokens[i], t = raw.lowercased()
            i += 1
            if joinWords.contains(t) { continue }
            atoms += 1
            if conditionWords.contains(t) || isDays(t) || RuleParser.parseTimeRange(t) != nil || names.contains(t) { continue }
            if t.hasPrefix("group:") { continue }
            switch t {
            case "focus":
                if let n = next(), RuleParser.isSessionName(n.lowercased()), !joinWords.contains(n.lowercased()), !conditionWords.contains(n.lowercased()) { i += 1 }
            case "calendar":
                if let n = next(), n.hasPrefix("\"") { i += 1 }
            case "bluetooth", "wifi":
                guard let n = next(), n.hasPrefix("\"") || isName(n) else { return false }
                i += 1
            case "near":
                // near 51.5,-0.12 200m  or  near 51.5 -0.12 200m
                guard let a = next() else { return false }
                if a.contains(",") {
                    let p = a.split(separator: ",")
                    guard p.count == 2, let lat = Double(p[0]), let lon = Double(p[1]), abs(lat) <= 90, abs(lon) <= 180 else { return false }
                    i += 1
                } else {
                    guard let lat = Double(a), i + 1 < tokens.count, let lon = Double(tokens[i + 1]), abs(lat) <= 90, abs(lon) <= 180 else { return false }
                    i += 2
                }
                guard let d = next(), RuleParser.parseDistance(d) != nil else { return false }
                i += 1
            case "usage", "strikes":
                // usage TARGET over 20m [per week|per day]; strikes TARGET over 5 [per week]; strikes 3 in 1h
                guard let target = next() else { return false }
                i += 1
                if t == "strikes", Int(target) != nil {
                    guard next()?.lowercased() == "in", i + 1 < tokens.count, RuleParser.parseDuration(tokens[i + 1]) != nil else { return false }
                    i += 2
                    continue
                }
                guard isWhat(target) else { return false }
                if t == "strikes", let n = next().flatMap({ Int($0) }) {
                    // The extension's `strikes x.com 3`.
                    guard (1...1000).contains(n) else { return false }
                    i += 1
                } else {
                    guard next()?.lowercased() == "over", i + 1 < tokens.count else { return false }
                    let amount = tokens[i + 1]
                    guard t == "strikes" ? Int(amount) != nil : RuleParser.parseDuration(amount, max: 7 * 1440) != nil else { return false }
                    i += 2
                }
                if next()?.lowercased() == "per", i + 1 < tokens.count, ["week", "day"].contains(tokens[i + 1].lowercased()) { i += 2 }
            case "app":
                guard let target = next(), isWhat(target) else { return false }
                i += 1
            case "until":
                guard let d = next(), isDate(d) else { return false }
                i += 1
            default:
                return false
            }
        }
        return atoms > 0
    }

    /// The part of a condition the Mac can't see, in plain words.
    static func conditionWhy(_ tokens: [String]) -> String? {
        let words = tokens.map { $0.lowercased() }
        if words.contains("charging") { return "The Mac doesn't check charging." }
        if words.contains("driving") { return "Driving is only known on Android." }
        if words.contains("calendar") { return "Calendar conditions are for Android." }
        if words.contains("bluetooth") { return "Bluetooth conditions are for Android." }
        if words.contains("app") { return "App categories in a condition are for Android." }
        if let i = words.firstIndex(of: "usage"), i + 1 < tokens.count, !tokens[i + 1].lowercased().hasPrefix("app:") {
            return "Counting time on a section or category is for Android."
        }
        if words.contains("per") { return "Weekly counts are for Android." }
        if let i = words.firstIndex(of: "strikes"), i + 1 < tokens.count, Int(tokens[i + 1]) == nil { return "Counting tries per app is for Android." }
        return nil
    }

    /// A condition that uses a name defined for another device (`define x = charging`, then `when x`).
    static func foreignWhy(_ tokens: [String], foreign: Set<String>) -> String? {
        guard let name = tokens.map({ $0.lowercased() }).first(where: { foreign.contains($0) }) else { return nil }
        return "It uses \(name), which is defined for another device."
    }

    static func whatWhy(_ head: [String]) -> String? {
        for token in head {
            let t = token.trimmingCharacters(in: CharacterSet(charactersIn: ","))
            if t.hasPrefix("\"") { return "Categories like \(t) are for Android." }
            if t.contains("/") { return "Parts of an app like \(t) are for Android." }
            if aliases.contains(t.lowercased()) { return "\(t) means the Android app; on the Mac write \(t.lowercased()).com." }
        }
        return nil
    }
}
