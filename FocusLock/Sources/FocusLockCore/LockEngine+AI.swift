import Foundation

/// The AI filter's half of the engine. Rules, in the same spirit as everything else:
///  - turning it on, adding to the criteria, saving a key, blocking an app again: stricter, instant
///  - turning it off, rewriting the criteria, removing the key, allowing a blocked app: looser,
///    waits the AI tab's delay, and can't be started during curfew
///  - an app that has not been judged yet is blocked once its grace window is over (the AI could not
///    be reached in time) and is judged again as soon as the AI answers
extension LockEngine {
    /// How long a new, unjudged app is left alone while we ask the AI.
    public static let aiGraceSeconds: TimeInterval = 90

    // MARK: - Helpers (lock held)

    func aiPresentRecords() -> [AIAppRecord] {
        (state.aiApps ?? [:]).values.filter { $0.present }
    }

    func aiStatusLocked(_ record: AIAppRecord, now: Date, approved: Set<String>) -> AIAppView.Status {
        if let verdict = record.verdict {
            if !verdict.blocked { return .allowed }
            return approved.contains(record.app.key) ? .approved : .blocked
        }
        if approved.contains(record.app.key) { return .approved }
        if record.app.isSystem { return .exempt }
        return now.timeIntervalSince(record.firstSeen) > Self.aiGraceSeconds ? .blockedUnchecked : .checking
    }

    func aiBlockedAppsLocked() -> [BlockedApp] {
        guard let ai = state.ai, ai.enabled else { return [] }
        let approved = Set(state.aiApproved ?? [])
        let now = clock.now()
        var result: [BlockedApp] = []
        for record in aiPresentRecords() {
            switch aiStatusLocked(record, now: now, approved: approved) {
            case .blocked, .blockedUnchecked:
                result.append(BlockedApp(bundleID: record.app.bundleID, displayName: record.app.name))
            case .checking, .allowed, .approved, .exempt:
                break
            }
        }
        return result.sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
    }

    // MARK: - What the UI shows

    public func aiAppViews() -> [AIAppView] {
        withLock {
            advanceLocked()
            let approved = Set(state.aiApproved ?? [])
            let now = clock.now()
            let waiting = Set((state.queued ?? []).compactMap { change -> String? in
                if case .approveApp(let key) = change.action { return key }
                return nil
            })
            let views = aiPresentRecords().map { record -> AIAppView in
                let status = aiStatusLocked(record, now: now, approved: approved)
                var reason = record.verdict?.reason ?? ""
                if status == .blockedUnchecked { reason = "Blocked until the AI can check it" }
                if status == .checking { reason = "Asking the AI..." }
                if status == .exempt { reason = "System app, left alone until it is checked" }
                return AIAppView(key: record.app.key, name: record.app.name, category: record.app.category,
                                 status: status, reason: reason, approvalWaiting: waiting.contains(record.app.key))
            }
            func rank(_ status: AIAppView.Status) -> Int {
                switch status {
                case .blocked, .blockedUnchecked: return 0
                case .approved: return 1
                case .checking: return 2
                case .allowed, .exempt: return 3
                }
            }
            return views.sorted {
                rank($0.status) != rank($1.status)
                    ? rank($0.status) < rank($1.status)
                    : $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending
            }
        }
    }

    // MARK: - Worker side

    /// Tells the engine what is installed. Unknown apps start their grace window now.
    public func aiRegister(_ apps: [InstalledApp]) {
        withLock {
            guard state.ai?.enabled == true, !apps.isEmpty else { return }
            let now = clock.now()
            var records = state.aiApps ?? [:]
            let seen = Set(apps.map { $0.key })
            for app in apps {
                if var existing = records[app.key] {
                    existing.app = app
                    existing.present = true
                    records[app.key] = existing
                } else {
                    records[app.key] = AIAppRecord(app: app, firstSeen: now)
                }
            }
            for (key, record) in records where record.present && !seen.contains(key) {
                var gone = record
                gone.present = false
                records[key] = gone
            }
            state.aiApps = records
            persistLocked(force: false)
        }
    }

    /// Apps that still need a verdict (or a new one because the criteria changed), oldest wish first.
    public func aiJobs(limit: Int) -> [AIJob] {
        withLock {
            guard let ai = state.ai, ai.enabled, let key = aiCredentialLocked() else { return [] }
            let fingerprint = AIPrompt.fingerprint(ai.criteria)
            let todo = aiPresentRecords().filter { $0.verdict == nil || $0.verdict?.criteriaFingerprint != fingerprint }
            let ordered = todo.sorted { a, b in
                if (a.verdict == nil) != (b.verdict == nil) { return a.verdict == nil }
                return a.firstSeen < b.firstSeen
            }
            return ordered.prefix(limit).map { AIJob(app: $0.app, criteria: ai.criteria, apiKey: key) }
        }
    }

    public func aiRecord(key: String, blocked: Bool, reason: String, criteria: String) {
        withLock {
            guard var record = state.aiApps?[key] else { return }
            let wasBlocked = record.verdict?.blocked ?? false
            record.verdict = AIVerdict(blocked: blocked, reason: reason,
                                       criteriaFingerprint: AIPrompt.fingerprint(criteria), at: clock.now())
            state.aiApps?[key] = record
            if blocked && !wasBlocked {
                addEventLocked("aiBlocked", "\(record.app.name): \(reason)")
            }
            persistLocked(force: false)
        }
    }

    public func aiNote(problem: String?) {
        withLock {
            if aiProblem != problem, let problem = problem {
                addEventLocked("aiProblem", problem)
            }
            aiProblem = problem
        }
    }

    // MARK: - Commands

    /// A key is stricter (instant). Sending an empty string asks to remove it, which waits the AI delay.
    @discardableResult
    public func aiSetAPIKey(_ raw: String) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let key = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if key.isEmpty {
                guard !(state.aiKey ?? "").isEmpty else { return computeStatus() }
                guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                enqueueLocked(.clearAIKey, summary: ConfigDiff.summary(for: .clearAIKey, in: configLocked()))
                processQueueLocked(elapsed: 0)
            } else {
                guard key.count >= 20, !key.contains(" ") else { throw EngineError.invalidKey }
                state.aiKey = key
                state.queued = (state.queued ?? []).filter { $0.action != .clearAIKey }
                aiProblem = nil
                addEventLocked("aiKey", "API key saved")
            }
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Turns the filter on/off and sets what it blocks.
    @discardableResult
    public func aiConfigure(enabled: Bool, criteria rawCriteria: String) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let text = rawCriteria.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty else { throw EngineError.invalidCriteria }
            var ai = state.ai ?? AISettings()
            let hasKey = aiCredentialLocked() != nil
            if enabled && !hasKey { throw EngineError.aiNeedsKey }

            let rewriting = text != ai.criteria && ai.enabled && !text.hasPrefix(ai.criteria)
            let turningOff = !enabled && ai.enabled
            if (rewriting || turningOff) && curfewBlocksLooseningLocked() { throw EngineError.curfewActive }

            var waiting = state.queued ?? []
            waiting.removeAll { change in
                if case .setAICriteria = change.action { return true }
                return enabled && change.action == .disableAI
            }
            state.queued = waiting

            var toQueue: [PendingAction] = []
            if text != ai.criteria {
                if rewriting { toQueue.append(.setAICriteria(text)) } else { ai.criteria = text }
            }
            if enabled && !ai.enabled {
                ai.enabled = true
                // Start the grace window fresh, so old unjudged records aren't blocked the moment you switch it on.
                let now = clock.now()
                if var records = state.aiApps {
                    for (key, var record) in records where record.verdict == nil {
                        record.firstSeen = now
                        records[key] = record
                    }
                    state.aiApps = records
                }
                addEventLocked("aiOn", "AI filter turned on")
            }
            if turningOff { toQueue.append(.disableAI) }
            state.ai = ai
            for action in toQueue {
                enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
            }
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Allowing an app the AI blocked is looser: it waits the AI delay.
    @discardableResult
    public func aiApprove(key rawKey: String) throws -> EngineStatus {
        try withLock {
            advanceLocked()
            let key = rawKey.lowercased()
            guard let record = state.aiApps?[key] else { throw EngineError.unknownApp }
            if (state.aiApproved ?? []).contains(key) { return computeStatus() }
            guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
            enqueueLocked(.approveApp(key), summary: "Allow \(record.app.name), which the AI blocked")
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    /// Blocking an app again (or dropping a waiting approval) is stricter, so instant.
    @discardableResult
    public func aiUnapprove(key rawKey: String) throws -> EngineStatus {
        withLock {
            advanceLocked()
            let key = rawKey.lowercased()
            state.aiApproved = (state.aiApproved ?? []).filter { $0 != key }
            state.queued = (state.queued ?? []).filter { $0.action != .approveApp(key) }
            addEventLocked("aiReblocked", key)
            persistLocked(force: true)
            return computeStatus()
        }
    }
}
