import Foundation

// MARK: - The engine side of gist sync (see GistSync.swift). Every change the gist asks for goes through the engine's
// ordinary commands, so the delays, quiet hours and the partner password apply exactly as they do to a click.

extension LockEngine {
    /// How often this Mac's device file is written even when nothing changed.
    public static let deviceWriteInterval: TimeInterval = 5 * 60

    public var syncEnabled: Bool { withLock { state.sync?.enabled ?? false } }

    /// This Mac's id in the gist (made once, kept in the signed state).
    public func syncDeviceID() -> String {
        withLock { deviceIDLocked() }
    }

    func deviceIDLocked() -> String {
        if let id = state.sync?.deviceID { return id }
        var sync = state.sync ?? SyncState()
        let id = "mac-" + UUID().uuidString.lowercased().prefix(8)
        sync.deviceID = String(id)
        state.sync = sync
        persistLocked(force: true)
        return String(id)
    }

    /// Switching sync on is tightening (it can only bring locks and longer delays), so it is instant.
    public func enableSync() {
        withLock {
            advanceLocked()
            var sync = state.sync ?? SyncState()
            sync.enabled = true
            sync.lastError = nil
            state.sync = sync
            state.queued = state.queued?.filter { $0.action != .disableSync }
            _ = deviceIDLocked()
            addEventLocked("sync", "Sync with your other devices switched on")
            persistLocked(force: true)
        }
    }

    /// Switching it off would stop a "lock everywhere" from reaching this Mac, so it waits the longest delay.
    @discardableResult
    public func requestDisableSync() throws -> EngineStatus {
        try withLock {
            advanceLocked()
            guard state.sync?.enabled == true else { return computeStatus() }
            guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
            enqueueLocked(.disableSync, summary: ConfigDiff.summary(for: .disableSync, in: configLocked()))
            processQueueLocked(elapsed: 0)
            persistLocked(force: true)
            return computeStatus()
        }
    }

    public func syncInfo(hasCredentials: Bool, gistID: String?) -> SyncInfo {
        withLock {
            advanceLocked()
            let sync = state.sync ?? SyncState()
            return SyncInfo(enabled: sync.enabled, hasCredentials: hasCredentials, gistID: gistID, deviceID: sync.deviceID,
                            lastSync: sync.lastSync, lastError: sync.lastError, devices: sync.devices ?? [], now: clock.now(),
                            disablePending: (state.queued ?? []).contains { $0.action == .disableSync })
        }
    }

    public func recordSyncError(_ message: String?) {
        withLock {
            var sync = state.sync ?? SyncState()
            guard sync.lastError != message else { return }
            sync.lastError = message
            state.sync = sync
            if let message = message { addEventLocked("syncError", message) }
            persistLocked(force: false)
        }
    }

    /// This Mac's device file as it would be written now.
    public func deviceRecord(name: String, protection: String) -> DeviceRecord {
        withLock {
            advanceLocked()
            return deviceRecordLocked(name: name, protection: protection)
        }
    }

    func deviceRecordLocked(name: String, protection: String) -> DeviceRecord {
        let now = clock.now()
        let status = computeStatus()
        let remaining = [status.timerRemaining, status.scheduleEndsIn].compactMap { $0 }.max()
        let rules = RuleParser.parsedRules(liveRuleLinesLocked())
        let ctx = RuleContext(target: .app("downtime"), now: now, calendar: pinnedCalendarLocked())
        let downtime = status.scheduleEndsIn != nil || RuleEngine.downtimeActive(rules, ctx)
        var reason = ""
        if status.isLocked {
            if status.timerRemaining != nil { reason = "Lock" }
            else if status.reason.contains("rule:") { reason = "Lock rule" }
            else { reason = "Downtime" }
        } else if downtime {
            reason = "Downtime"
        } else if let session = runningSessionsLocked().first {
            reason = "Focus session \"\(session.key)\""
        }
        return DeviceRecord(id: deviceIDLocked(), name: name, kind: "mac", app: "\(SuiteInfo.appName) \(SuiteInfo.version)",
                            at: SuiteTime.string(now), locked: status.isLocked,
                            lockUntil: status.isLocked ? remaining.map { SuiteTime.string(now.addingTimeInterval($0)) } : nil,
                            reason: reason, downtime: downtime, protection: protection,
                            focusSession: runningSessionsLocked().values.max().map(SuiteTime.string))
    }

    /// Takes in what was read from the gist and returns the files this Mac should write back.
    /// - focus-rules.json: through `importSharedRules` (tightening at once, removals wait the Rules delay).
    /// - settings.json: each delay the file changed goes through `setDelay` (longer: at once; shorter: waits).
    /// - lock.json: a lock not applied yet, ending in the future by the trusted clock, starts a timer lock.
    /// - device files: kept for Today.
    public func applyGist(_ files: [String: String], deviceName: String, protection: String, force: Bool = false) -> [String: String] {
        guard syncEnabled else { return [:] }
        var problems: [String] = []

        if let rules = files["focus-rules.json"] {
            do { try importSharedRules(Data(rules.utf8)) }
            catch let error as EngineError {
                // An older file than last time is normal when another device hasn't caught up.
                if case .badRule(let text) = error, text.contains("older") {} else { problems.append("focus-rules.json: \(error.description)") }
            } catch { problems.append("focus-rules.json: \(error)") }
        }

        let settings = files["settings.json"].flatMap(GistMerge.parseSettings)
        if let settings = settings {
            let seen = withLock { state.sync?.seenDelays ?? [:] }
            let changed = GistMerge.changedDelays(gist: settings.delays, seen: seen)
            for (group, minutes) in changed {
                if let area = LockArea(rawValue: group), area != .lock {
                    do { try setDelay(area, seconds: minutes * 60) }
                    catch { problems.append("settings.json \(group): \(error)") ; continue }
                }
                withLock {
                    var sync = state.sync ?? SyncState()
                    var seenNow = sync.seenDelays ?? [:]
                    seenNow[group] = minutes
                    sync.seenDelays = seenNow
                    state.sync = sync
                }
            }
        }

        if let text = files[LockRecord.fileName], let lock = try? JSONDecoder().decode(LockRecord.self, from: Data(text.utf8)) {
            let (now, applied) = withLock { (clock.now(), state.sync?.appliedLocks ?? []) }
            if let minutes = GistMerge.lockMinutes(lock, now: now, applied: applied) {
                do { try startTimer(minutes: minutes, mode: .fullLock) }
                catch EngineError.alreadyLocked { /* a longer lock is already running */ }
                catch { problems.append("lock.json: \(error)") }
                withLock {
                    addEventLocked("lockEverywhere", "Lock from \(lock.from == state.sync?.deviceID ? "this Mac" : "another device") until \(lock.until)" + (lock.reason.isEmpty ? "" : ": \(lock.reason)"))
                }
            }
            if !applied.contains(lock.id) {
                withLock {
                    var sync = state.sync ?? SyncState()
                    sync.appliedLocks = Array(((sync.appliedLocks ?? []) + [lock.id]).suffix(50))
                    state.sync = sync
                }
            }
        }

        return withLock {
            advanceLocked()
            var sync = state.sync ?? SyncState()
            let now = clock.now()
            var out: [String: String] = [:]

            // This Mac's delays, when they changed since last written (a raise here, or a shorter one that has gone through).
            let local = Dictionary(uniqueKeysWithValues: LockArea.tabs.map { ($0.rawValue, Int((state.delays?[$0.rawValue] ?? 0) / 60)) })
            if local != (sync.writtenDelays ?? [:]) {
                var changed: [String: Int] = [:]
                for (group, minutes) in local where sync.writtenDelays?[group] != minutes { changed[group] = minutes }
                out["settings.json"] = GistMerge.settingsFile(existing: settings?.root, delays: changed, now: now)
                sync.writtenDelays = local
                var seen = sync.seenDelays ?? [:]
                for (group, minutes) in changed { seen[group] = minutes }   // our own write isn't news next time
                sync.seenDelays = seen
            }

            let record = deviceRecordLocked(name: deviceName, protection: protection)
            let others = GistMerge.devices(in: files).filter { $0.id != record.id }
            sync.devices = [record] + others
            let due = sync.lastDeviceWrite.map { now.timeIntervalSince($0) >= Self.deviceWriteInterval || $0 > now } ?? true
            if force || due || sync.lastDevice != record.withoutTime {
                out[DeviceRecord.fileName(record.id)] = Self.json(record)
                sync.lastDevice = record.withoutTime
                sync.lastDeviceWrite = now
            }
            sync.lastSync = now
            sync.lastError = problems.isEmpty ? nil : problems.joined(separator: " ")
            state.sync = sync
            persistLocked(force: true)
            return out
        }
    }

    /// Has this Mac's state changed since its device file was last written (so it is worth syncing now)?
    public func deviceChanged(name: String, protection: String) -> Bool {
        withLock {
            advanceLocked()
            guard let sync = state.sync, sync.enabled else { return false }
            let record = deviceRecordLocked(name: name, protection: protection)
            if let last = sync.lastDeviceWrite, clock.now().timeIntervalSince(last) >= Self.deviceWriteInterval { return true }
            return sync.lastDevice != record.withoutTime
        }
    }

    /// "Lock everywhere": locks this Mac at once (the normal lock path) and returns the lock.json to write.
    public func lockEverywhere(minutes: Int, reason: String) throws -> LockRecord {
        guard (1...Self.maxTimerMinutes).contains(minutes) else { throw EngineError.invalidDuration }
        do { try startTimer(minutes: minutes, mode: .fullLock) } catch EngineError.alreadyLocked { /* already locked for longer */ }
        return withLock {
            let now = clock.now()
            let record = LockRecord(id: UUID().uuidString.lowercased(), from: deviceIDLocked(),
                                    until: SuiteTime.string(now.addingTimeInterval(TimeInterval(minutes * 60))),
                                    reason: String(reason.prefix(200)))
            var sync = state.sync ?? SyncState()
            sync.appliedLocks = Array(((sync.appliedLocks ?? []) + [record.id]).suffix(50))
            state.sync = sync
            addEventLocked("lockEverywhere", "Locked every device for \(RuleParser.formatDuration(minutes))")
            persistLocked(force: true)
            return record
        }
    }

    static func json<T: Encodable>(_ value: T) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return String(decoding: (try? encoder.encode(value)) ?? Data("{}".utf8), as: UTF8.self)
    }
}
