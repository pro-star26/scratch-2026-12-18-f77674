import Foundation

/// The download guard's half of the engine.
///  - switching it on, adding a category, widening when it applies: stricter, instant
///  - switching it off, removing a category, narrowing when it applies: looser, waits the Downloads delay and
///    can't be started during curfew
extension LockEngine {
    /// Saves a new version of the settings. The stricter parts apply at once; the looser parts are queued.
    /// Switching it on needs an API key (the AI is what judges the videos).
    @discardableResult
    public func updateDownloadGuard(_ proposed: DownloadGuardSettings) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let current = state.downloadGuard ?? DownloadGuardSettings()
            let rules = DownloadGuardRules.normalize(proposed.rules)
            let windows = proposed.windows
            if proposed.enabled && !current.enabled && (aiCredentialLocked() ?? "").isEmpty { throw EngineError.aiNeedsKey }

            func isRuleRemoval(_ c: PendingChange) -> Bool { if case .removeDownloadRule = c.action { return true }; return false }
            func isWindowChange(_ c: PendingChange) -> Bool { if case .setDownloadWindows = c.action { return true }; return false }

            var next = current
            var toQueue: [PendingAction] = []
            var queued = state.queued ?? []

            // On / off.
            if proposed.enabled {
                queued.removeAll { $0.action == .disableDownloadGuard }
                if !current.enabled {
                    next.enabled = true
                    addEventLocked("downloadGuardOn", "Download guard turned on")
                }
            } else if current.enabled {
                if curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
                toQueue.append(.disableDownloadGuard)
            }

            // Categories: new ones now, removed ones later. Putting one back cancels its waiting removal.
            let lowered = Set(rules.map { $0.lowercased() })
            let existing = Set(current.rules.map { $0.lowercased() })
            for rule in rules where !existing.contains(rule.lowercased()) {
                next.rules.append(rule)
                next.ghosts.removeAll { $0.lowercased() == rule.lowercased() }     // a ghost put back
            }
            let removed = current.rules.filter { !lowered.contains($0.lowercased()) }
            if !removed.isEmpty && curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
            queued.removeAll { change in
                if case .removeDownloadRule(let text) = change.action { return lowered.contains(text.lowercased()) }
                return false
            }
            for rule in removed { toQueue.append(.removeDownloadRule(rule)) }

            // When it applies: wider now, narrower later. A new window list replaces a waiting one.
            if windows != current.windows {
                queued.removeAll(where: isWindowChange)
                if DownloadGuardRules.windowsAtLeastAsStrict(windows, than: current.windows) {
                    next.windows = windows
                } else {
                    if curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
                    toQueue.append(.setDownloadWindows(windows))
                }
            } else {
                queued.removeAll(where: isWindowChange)    // changed back: nothing left to wait for
            }

            if next.rules.count > DownloadGuardSettings.maxRules { next.rules = Array(next.rules.prefix(DownloadGuardSettings.maxRules)) }
            state.downloadGuard = next
            state.queued = queued
            for action in toQueue {
                enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
            }
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// What the daemon needs to check a yt-dlp run right now; nil when the guard does not apply at this moment.
    public func downloadGuardJob() -> (rules: [String], apiKey: String?)? {
        withLock {
            advanceLocked()
            let status = computeStatus()
            var categories: [String] = []
            if let settings = state.downloadGuard,
               DownloadGuardRules.isActive(settings, locked: status.isLocked, at: clock.now()) {
                categories = settings.rules
            }
            for category in downloadCategoriesFromRulesLocked(running: status.scheduleEndsIn != nil)
            where !categories.contains(where: { $0.lowercased() == category.lowercased() }) {
                categories.append(category)
            }
            guard !categories.isEmpty else { return nil }
            return (categories, aiCredentialLocked())
        }
    }

    /// Category-by-category and part-by-part changes (what the app's buttons send). Anything nil is left alone.
    ///  - add / bring back a category: instant (and cancels a waiting deactivation of it)
    ///  - deactivate a category: waits the Downloads delay, then it stays listed as a ghost
    ///  - delete a ghost: instant
    ///  - on / wider schedule: instant; off / narrower schedule: waits
    @discardableResult
    public func updateDownloadGuard(_ update: DownloadGuardUpdate) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let current = state.downloadGuard ?? DownloadGuardSettings()
            var next = current
            var queued = state.queued ?? []
            var toQueue: [PendingAction] = []

            func isWindowChange(_ c: PendingChange) -> Bool { if case .setDownloadWindows = c.action { return true }; return false }
            func same(_ a: String, _ b: String) -> Bool { a.lowercased() == b.lowercased() }

            if let enabled = update.enabled {
                if enabled && !current.enabled && (aiCredentialLocked() ?? "").isEmpty { throw EngineError.aiNeedsKey }
                if enabled {
                    queued.removeAll { $0.action == .disableDownloadGuard }
                    if !current.enabled {
                        next.enabled = true
                        addEventLocked("downloadGuardOn", "Download guard turned on")
                    }
                } else if current.enabled {
                    if curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
                    toQueue.append(.disableDownloadGuard)
                }
            }

            for rule in DownloadGuardRules.normalize(update.addRules ?? []) {
                next.ghosts.removeAll { same($0, rule) }
                queued.removeAll { change in
                    if case .removeDownloadRule(let text) = change.action { return same(text, rule) }
                    return false
                }
                if !next.rules.contains(where: { same($0, rule) }) { next.rules.append(rule) }
            }

            for raw in update.deactivateRules ?? [] {
                guard let actual = current.rules.first(where: { same($0, raw) }) else { continue }
                if curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
                toQueue.append(.removeDownloadRule(actual))
            }

            for raw in update.deleteGhosts ?? [] {
                next.ghosts.removeAll { same($0, raw) && !next.rules.contains(where: { same($0, raw) }) }
            }

            if let windows = update.windows, windows != current.windows {
                queued.removeAll(where: isWindowChange)
                if DownloadGuardRules.windowsAtLeastAsStrict(windows, than: current.windows) {
                    next.windows = windows
                } else {
                    if curfewBlocksLooseningLocked() { throw EngineError.curfewActive }
                    toQueue.append(.setDownloadWindows(windows))
                }
            }

            if next.rules.count > DownloadGuardSettings.maxRules { next.rules = Array(next.rules.prefix(DownloadGuardSettings.maxRules)) }
            if next.ghosts.count > DownloadGuardSettings.maxRules { next.ghosts = Array(next.ghosts.suffix(DownloadGuardSettings.maxRules)) }
            state.downloadGuard = next
            state.queued = queued
            for action in toQueue {
                enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
            }
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }
}
