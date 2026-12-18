import Foundation

extension PersistedState {
    /// One-time rewrite to the shared rule language. It must reach every place a line is kept, so that nothing
    /// (a waiting removal, an undo, a shared file) can bring an old `lock` line back with its new, weaker meaning.
    public mutating func upgradeRuleLanguage() {
        guard (ruleLanguage ?? 1) < 2 else { return }
        ruleLanguage = 2
        let up = RuleParser.upgradeLine
        if var written = rules {
            written.lines = written.lines.map(up)
            written.ghosts = written.ghosts.map(up)
            rules = written
        }
        sharedRuleLines = sharedRuleLines?.map(up)
        ruleHistory = ruleHistory?.map { entry in
            var e = entry
            e.added = e.added.map(up)
            e.removed = e.removed.map(up)
            return e
        }
        if let starts = trialStarts {
            trialStarts = Dictionary(starts.map { (up($0.key), $0.value) }, uniquingKeysWith: { first, _ in first })
        }
        if let asks = frictionAsks {
            frictionAsks = Dictionary(asks.map { (up($0.key), $0.value) }, uniquingKeysWith: { first, _ in first })
        }
        queued = queued?.map { change in
            var c = change
            switch c.action {
            case .addRuleLine(let line): c.action = .addRuleLine(up(line))
            case .removeRuleLine(let line): c.action = .removeRuleLine(up(line))
            default: break
            }
            return c
        }
    }
}
