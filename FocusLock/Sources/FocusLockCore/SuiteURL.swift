import Foundation

/// The Mac's URL scheme (SUITE-SPEC.md §10): `focusfiltersuite://session?name=deep` starts the session written as
/// `session deep …`, and `focusfiltersuite://today` opens Today.
///
/// Any app or web page can open a link like this, so it can only do things that are always allowed at once:
/// start a session the user wrote themself (starting is tightening) or open a page. There is deliberately no way to
/// end a session, pause, unlock, approve or change rules through a link; anything else is ignored.
public enum SuiteURL: Equatable {
    case startSession(String)
    case open(String)   // a tab: today, rules, protection, history, settings

    public static let scheme = "focusfiltersuite"
    static let tabs: Set<String> = ["today", "rules", "protection", "history", "settings"]

    public static func parse(_ url: URL) -> SuiteURL? {
        guard url.scheme?.lowercased() == scheme,
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        // focusfiltersuite://session?name=x has host "session"; focusfiltersuite:session?name=x has path "session".
        // Exactly one word: a host with no path, or a path with no host (so session/end is refused).
        let host = parts.host ?? "", path = parts.path
        guard host.isEmpty != path.isEmpty, !path.dropFirst().contains("/"), parts.fragment == nil, parts.user == nil else { return nil }
        let target = (host.isEmpty ? path : host).lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let items = parts.queryItems ?? []
        if target == "session" {
            let names = items.filter { $0.name.lowercased() == "name" }
            guard names.count == 1, items.count == 1,   // nothing else may ride along
                  let raw = names[0].value else { return nil }
            let name = raw.lowercased().trimmingCharacters(in: .whitespaces)
            guard (1...40).contains(name.count), RuleParser.isSessionName(name) else { return nil }
            return .startSession(name)
        }
        if tabs.contains(target), items.isEmpty { return .open(target) }
        return nil
    }
}
