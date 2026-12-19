import Foundation
import CryptoKit

// MARK: - Rule history

/// One change to the rule lines: what appeared, what went. Newest last in the saved list.
public struct RuleHistoryEntry: Codable, Equatable, Identifiable {
    public var id: UUID
    public var at: Date
    public var added: [String]
    public var removed: [String]
    /// "you" (an edit), or "delay ended" (a waiting change became real).
    public var source: String
    /// Set once it has been undone, so it isn't undone twice.
    public var undone: Bool

    public init(id: UUID = UUID(), at: Date, added: [String], removed: [String], source: String, undone: Bool = false) {
        self.id = id
        self.at = at
        self.added = added
        self.removed = removed
        self.source = source
        self.undone = undone
    }

    public var summary: String {
        var parts: [String] = []
        if !added.isEmpty { parts.append("added " + added.map { "\"\($0)\"" }.joined(separator: ", ")) }
        if !removed.isEmpty { parts.append("removed " + removed.map { "\"\($0)\"" }.joined(separator: ", ")) }
        return parts.joined(separator: "; ")
    }
}

// MARK: - Partner password

public struct PartnerSettings: Codable, Equatable {
    public var salt: String
    public var hash: String
    /// Who to send the weekly report to (the app opens a draft; nothing is sent by itself).
    public var email: String?
    /// The partner code key (RFC 6238, base32), the same on every device of the user's, so a code typed on any of them
    /// approves (SUITE-SPEC.md §10). Never leaves the daemon after it is set up.
    public var codeKey: String?
    /// The last code time step accepted here (typed here, or from an approval), so no code or approval is used twice.
    public var lastStep: Int64?
    public init(salt: String, hash: String, email: String?) {
        self.salt = salt
        self.hash = hash
        self.email = email
    }
}

/// What the app may know about the partner password (never the hash).
public struct PartnerInfo: Codable, Equatable {
    public var isSet: Bool
    public var email: String?
    public var waitingForPartner: [PendingChange]
    /// A partner code key is set (codes from the partner's authenticator approve, here and from other devices).
    public var hasCode: Bool?
    /// Other devices' requests from the gist, which a code typed here can approve.
    public var otherRequests: [PartnerRequest]?
    public init(isSet: Bool, email: String?, waitingForPartner: [PendingChange]) {
        self.isSet = isSet
        self.email = email
        self.waitingForPartner = waitingForPartner
    }
}

enum PartnerHash {
    static func hash(_ password: String, salt: String) -> String {
        var data = Data((salt + password).utf8)
        for _ in 0..<20_000 { data = Data(SHA256.hash(data: data + Data(salt.utf8))) }
        return data.map { String(format: "%02x", $0) }.joined()
    }

    static func newSalt() -> String {
        (0..<16).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
    }
}

// MARK: - Local model

/// A model on this Mac (Ollama). It rides along where the API key would, as one string, so every AI check
/// (apps, `check` rules, downloads) uses it without separate plumbing.
public struct LocalAISettings: Codable, Equatable {
    public var enabled: Bool
    public var host: String
    public var model: String
    /// "Local first": Claude is also asked when the local model is not sure. Nil (older settings) means local only.
    public var first: Bool?
    public init(enabled: Bool = false, host: String = "http://localhost:11434", model: String = "llama3.2", first: Bool? = nil) {
        self.enabled = enabled
        self.host = host
        self.model = model
        self.first = first
    }
}

public struct LocalModel: Equatable {
    static let marker = "local\u{1}"
    public var host: String
    public var model: String
    /// The Claude key to fall back on when the local model is off or broken, so stopping it is no way round.
    public var fallbackKey: String?

    /// Ask Claude too when the local model is not sure.
    public var first: Bool

    public init(host: String, model: String, fallbackKey: String? = nil, first: Bool = false) {
        self.host = host
        self.model = model
        self.fallbackKey = fallbackKey
        self.first = first
    }

    public init?(credential: String) {
        guard credential.hasPrefix(Self.marker) else { return nil }
        let parts = credential.dropFirst(Self.marker.count).components(separatedBy: "\u{1}")
        guard (2...4).contains(parts.count), !parts[0].isEmpty, !parts[1].isEmpty else { return nil }
        self.host = parts[0]
        self.model = parts[1]
        self.fallbackKey = parts.count >= 3 && !parts[2].isEmpty ? parts[2] : nil
        self.first = parts.count == 4 && parts[3] == "first"
    }

    public var credential: String {
        let base = Self.marker + host + "\u{1}" + model
        if first { return base + "\u{1}" + (fallbackKey ?? "") + "\u{1}first" }
        return base + (fallbackKey.map { "\u{1}" + $0 } ?? "")
    }
}

/// How many AI checks the local model and Claude each answered in the last 7 days.
public struct AIAnswers: Codable, Equatable {
    public var local: Int
    public var claude: Int
    public var lastWho: String?
    public var lastAt: Date?
    /// Estimate, in US dollars, of what the local answers would have cost.
    public var saved: Double?
}

// MARK: - The engine side

extension LockEngine {
    static let historyCap = 200
    static let partnerForgottenWait: TimeInterval = 7 * 86_400

    // The AI credential: the local model if it is on (with the API key behind it), otherwise the API key.
    func aiCredentialLocked() -> String? {
        if let local = state.localAI, local.enabled, !local.host.isEmpty, !local.model.isEmpty {
            let spare = (state.aiKey ?? "").isEmpty ? nil : state.aiKey
            return LocalModel(host: local.host, model: local.model, fallbackKey: spare, first: local.first == true).credential
        }
        if let key = state.aiKey, !key.isEmpty { return key }
        return nil
    }

    // MARK: History

    /// Writes down what changed in the rule lines since `before`.
    func recordRuleHistoryLocked(before: [String], source: String) {
        let after = state.rules?.lines ?? []
        let added = after.filter { !before.contains($0) }
        let removed = before.filter { !after.contains($0) }
        guard !added.isEmpty || !removed.isEmpty else { return }
        var history = state.ruleHistory ?? []
        history.append(RuleHistoryEntry(at: clock.now(), added: added, removed: removed, source: source))
        if history.count > Self.historyCap { history.removeFirst(history.count - Self.historyCap) }
        state.ruleHistory = history
    }

    /// Newest first.
    public func ruleHistory() -> [RuleHistoryEntry] {
        withLock { Array((state.ruleHistory ?? []).reversed()) }
    }

    /// Puts the lines back the way they were before that change. It goes through the normal rules path, so
    /// putting back something stricter is instant and putting back something looser waits like any other edit.
    @discardableResult
    public func undoRuleChange(id: UUID) throws -> EngineStatus {
        let entry: RuleHistoryEntry = try withLock {
            guard let found = (state.ruleHistory ?? []).first(where: { $0.id == id }) else {
                throw EngineError.badRule("That change is no longer in the history.")
            }
            guard !found.undone else { throw EngineError.badRule("That change was already undone.") }
            return found
        }
        let status = try updateRules(RulesUpdate(add: entry.removed.isEmpty ? nil : entry.removed,
                                                 remove: entry.added.isEmpty ? nil : entry.added))
        withLock {
            var history = state.ruleHistory ?? []
            if let index = history.firstIndex(where: { $0.id == id }) { history[index].undone = true }
            state.ruleHistory = history
            persistLocked(force: true)
        }
        return status
    }

    // MARK: Partner password

    func partnerAttemptAllowedLocked() throws {
        if let until = partnerLockedUntil, clock.now() < until {
            throw EngineError.badRule("Too many wrong passwords. Try again in a few minutes.")
        }
    }

    func verifyPartnerLocked(_ password: String) throws {
        guard let partner = state.partner else { return }
        try partnerAttemptAllowedLocked()
        if PartnerHash.hash(password, salt: partner.salt) == partner.hash {
            partnerFailures = 0
            return
        }
        partnerFailures += 1
        if partnerFailures >= 5 {
            partnerFailures = 0
            partnerLockedUntil = clock.now().addingTimeInterval(600)
            addEventLocked("partnerLocked", "Five wrong partner passwords")
        }
        throw EngineError.badRule("That is not the partner password.")
    }

    public func partnerInfo() -> PartnerInfo {
        withLock {
            advanceLocked()
            var info = PartnerInfo(isSet: state.partner != nil, email: state.partner?.email,
                                   waitingForPartner: (state.queued ?? []).filter { $0.awaitingPartner == true })
            info.hasCode = state.partner?.codeKey != nil
            let mine = deviceIDLocked() + ":"
            let answered = Set((state.sync?.outgoingApprovals ?? []).map { $0.id })
            info.otherRequests = (state.sync?.remoteRequests ?? []).filter { !$0.id.hasPrefix(mine) && !answered.contains($0.id) }
            return info
        }
    }

    /// Sets or changes the password. Changing it needs the old one.
    public func setPartnerPassword(_ password: String, email: String?, current: String) throws {
        try withLock {
            advanceLocked()
            guard password.count >= 4 else { throw EngineError.badRule("Use at least 4 characters.") }
            try verifyPartnerLocked(current)
            let salt = PartnerHash.newSalt()
            let cleanEmail = email?.trimmingCharacters(in: .whitespacesAndNewlines)
            var next = PartnerSettings(salt: salt, hash: PartnerHash.hash(password, salt: salt),
                                       email: (cleanEmail?.isEmpty ?? true) ? nil : cleanEmail)
            next.codeKey = state.partner?.codeKey          // changing the password keeps the code key and its used steps
            next.lastStep = state.partner?.lastStep
            state.partner = next
            state.queued = (state.queued ?? []).filter { $0.action != .clearPartnerPassword }
            addEventLocked("partner", "A partner password was set")
            persistLocked(force: true)
        }
    }

    public func removePartnerPassword(current: String) throws {
        try withLock {
            advanceLocked()
            guard state.partner != nil else { return }
            try verifyPartnerLocked(current)
            state.partner = nil
            addEventLocked("partner", "The partner password was removed with the password")
            persistLocked(force: true)
        }
    }

    /// "I forgot it": the password goes away after a week.
    public func forgotPartnerPassword() throws {
        withLock {
            advanceLocked()
            guard state.partner != nil else { return }
            enqueueLocked(.clearPartnerPassword, summary: ConfigDiff.summary(for: .clearPartnerPassword, in: configLocked()),
                          minimumWait: Self.partnerForgottenWait)
            persistLocked(force: true)
        }
    }

    /// The partner says yes to a change whose delay is over.
    public func approvePending(id: UUID, password: String) throws {
        try withLock {
            advanceLocked()
            var queued = state.queued ?? []
            guard let index = queued.firstIndex(where: { $0.id == id }) else { throw EngineError.nothingPending }
            guard queued[index].remaining <= 0 else { throw EngineError.badRule("Its delay isn't over yet.") }
            try verifyPartnerLocked(password)
            let change = queued.remove(at: index)
            state.queued = queued
            let before = state.rules?.lines ?? []
            applyMaturedLocked(change)
            recordRuleHistoryLocked(before: before, source: "partner approved")
            addEventLocked("partnerApproved", change.summary)
            persistLocked(force: true)
        }
    }

    // MARK: Local model

    public func localAISettings() -> LocalAISettings {
        withLock { state.localAI ?? LocalAISettings() }
    }

    /// With a Claude key saved, moving checks away from Claude (to local first, from there to local only, or to
    /// another address or model) waits the AI delay and going back is instant. With no key, switching on is instant and switching off waits.
    public func configureLocalAI(enabled: Bool, host rawHost: String, model rawModel: String, first: Bool = false) throws {
        try withLock {
            advanceLocked()
            let host = rawHost.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            let model = rawModel.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let url = URL(string: host), ["http", "https"].contains(url.scheme ?? ""), url.host != nil else {
                throw EngineError.badRule("The address should look like http://localhost:11434")
            }
            guard !model.isEmpty, !model.contains(" ") else { throw EngineError.badRule("Name the model, for example llama3.2") }
            let hasKey = !(state.aiKey ?? "").isEmpty
            var local = state.localAI ?? LocalAISettings()
            // A new choice replaces whatever switch was still waiting.
            state.queued = (state.queued ?? []).filter {
                if case .enableLocalAI = $0.action { return false }
                return true
            }
            if enabled {
                state.queued = (state.queued ?? []).filter { $0.action != .disableLocalAI }
                let wanted = LocalAISettings(enabled: true, host: host, model: model, first: first ? true : nil)
                if wanted != local {
                    // How much Claude is asked: 2 always, 1 when the local model is unsure, 0 only when it is off.
                    let was = !local.enabled ? 2 : (local.first == true ? 1 : 0)
                    let elsewhere = local.enabled && (local.host != host || local.model != model)
                    if hasKey && ((first ? 1 : 0) < was || elsewhere) {
                        guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                        let action = PendingAction.enableLocalAI(host: host, model: model, first: first ? true : nil)
                        enqueueLocked(action, summary: ConfigDiff.summary(for: action, in: configLocked()))
                        processQueueLocked(elapsed: 0)
                    } else {
                        state.localAI = wanted
                        addEventLocked("localAI", "Using \(model) on this Mac for AI checks" + (first ? ", with Claude when it is unsure" : ""))
                    }
                }
            } else if local.enabled {
                if hasKey {
                    local.enabled = false
                    state.localAI = local
                    addEventLocked("localAI", "Back to Claude for AI checks")
                } else {
                    guard !curfewBlocksLooseningLocked() else { throw EngineError.curfewActive }
                    enqueueLocked(.disableLocalAI, summary: ConfigDiff.summary(for: .disableLocalAI, in: configLocked()))
                    processQueueLocked(elapsed: 0)
                }
            }
            persistLocked(force: true)
        }
    }

    // MARK: Who answered

    static func answerDay(_ date: Date) -> String {
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// Counts one answered check ("local" or "claude"). Only the last 7 days are kept.
    public func noteAIAnswer(_ who: String) {
        withLock {
            let now = clock.now()
            var counts = state.aiAnswers ?? [:]
            counts[Self.answerDay(now) + "." + who, default: 0] += 1
            let keep = Set((0..<7).map { Self.answerDay(now.addingTimeInterval(Double($0) * -86_400)) })
            state.aiAnswers = counts.filter { keep.contains(String($0.key.prefix(10))) }
            state.aiLastWho = who
            state.aiLastAt = now
            persistLocked(force: false)
        }
    }

    /// Adds what one Claude reply cost.
    public func noteAICost(_ usd: Double) {
        withLock {
            state.aiSpentUSD = (state.aiSpentUSD ?? 0) + usd
            state.aiPriced = (state.aiPriced ?? 0) + 1
            persistLocked(force: false)
        }
    }

    public func aiAnswers() -> AIAnswers {
        withLock {
            let now = clock.now()
            let keep = Set((0..<7).map { Self.answerDay(now.addingTimeInterval(Double($0) * -86_400)) })
            var local = 0, claude = 0
            for (key, count) in state.aiAnswers ?? [:] where keep.contains(String(key.prefix(10))) {
                if key.hasSuffix(".local") { local += count } else { claude += count }
            }
            let priced = state.aiPriced ?? 0
            let each = priced > 0 ? (state.aiSpentUSD ?? 0) / Double(priced) : 0.0005   // a typical Haiku check
            return AIAnswers(local: local, claude: claude, lastWho: state.aiLastWho, lastAt: state.aiLastAt, saved: Double(local) * each)
        }
    }
}
