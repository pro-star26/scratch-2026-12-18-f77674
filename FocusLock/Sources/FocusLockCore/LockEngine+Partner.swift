import Foundation

// MARK: - Partner codes and approval from any device (SUITE-SPEC.md §10)
//
// The partner password stays as it was. On top of it the user can set a partner code key: the same RFC 6238 key the
// partner keeps in their authenticator, entered on every device. Then a code approves a change waiting for the partner,
// here or (through the gist's requests.json and approvals.json) on any other device. Codes are never written; an
// approval carries a proof only the key can make, names one request, and its time step is used up once accepted.

/// What the app is told once, right after a key is set up here, to pass to the partner.
public struct PartnerCodeSetup: Codable, Equatable {
    public var key: String
    public var link: String
}

extension LockEngine {
    /// Sets the partner code key (a new random one when `key` is empty), with the partner password. Setting one when
    /// none was set is a tightening; replacing one also needs the password, like changing the password.
    public func setPartnerCodeKey(_ key: String, password: String) throws -> PartnerCodeSetup {
        try withLock {
            advanceLocked()
            guard var partner = state.partner else { throw EngineError.badRule("Set a partner password first.") }
            try verifyPartnerLocked(password)
            let clean = key.uppercased().filter { !" =-".contains($0) }
            let chosen = clean.isEmpty ? PartnerTOTP.newSecret() : clean
            guard PartnerTOTP.validSecret(chosen) else {
                throw EngineError.badRule("That isn't a partner key. It is 16 to 64 letters A to Z and digits 2 to 7, as shown on the other device.")
            }
            partner.codeKey = chosen
            state.partner = partner
            addEventLocked("partner", "A partner code key was set")
            persistLocked(force: true)
            return PartnerCodeSetup(key: chosen, link: PartnerTOTP.uri(secret: chosen))
        }
    }

    /// Takes the code key away (codes stop working here; the password still approves). Needs the partner password.
    public func removePartnerCodeKey(password: String) throws {
        try withLock {
            advanceLocked()
            guard var partner = state.partner, partner.codeKey != nil else { return }
            try verifyPartnerLocked(password)
            partner.codeKey = nil
            state.partner = partner
            addEventLocked("partner", "The partner code key was removed with the password")
            persistLocked(force: true)
        }
    }

    /// A code checked against the key, once: wrong codes count towards the same lockout as wrong passwords.
    func acceptCodeLocked(_ code: String) throws -> Int64 {
        guard let partner = state.partner, let key = partner.codeKey else { throw EngineError.badRule("No partner code is set on this Mac.") }
        try partnerAttemptAllowedLocked()
        if let step = PartnerTOTP.acceptStep(secret: key, entered: code, now: clock.now(), lastStep: partner.lastStep ?? 0) {
            partnerFailures = 0
            state.partner?.lastStep = step
            return step
        }
        partnerFailures += 1
        if partnerFailures >= 5 {
            partnerFailures = 0
            partnerLockedUntil = clock.now().addingTimeInterval(600)
            addEventLocked("partnerLocked", "Five wrong partner codes")
        }
        throw EngineError.badRule("That code isn't right, or it was used already.")
    }

    /// The partner approves a change waiting here with a code from their authenticator.
    public func approvePending(id: UUID, code: String) throws {
        try withLock {
            advanceLocked()
            guard let change = (state.queued ?? []).first(where: { $0.id == id }) else { throw EngineError.nothingPending }
            guard change.remaining <= 0 else { throw EngineError.badRule("Its delay isn't over yet.") }
            _ = try acceptCodeLocked(code)
            applyPartnerApprovalLocked(id: id, source: "partner approved with a code")
            persistLocked(force: true)
        }
    }

    /// The partner approves another device's request (from requests.json) with a code typed here. The approval goes
    /// to approvals.json at the next sync; the device that asked checks it with its own key.
    public func approveRemoteRequest(_ requestID: String, code: String) throws {
        try withLock {
            advanceLocked()
            guard var sync = state.sync, sync.enabled else { throw EngineError.badRule("Sync is off, so other devices' requests can't be seen.") }
            guard let request = (sync.remoteRequests ?? []).first(where: { $0.id == requestID }),
                  !request.id.hasPrefix(deviceIDLocked() + ":") else { throw EngineError.badRule("That request is no longer waiting.") }
            let step = try acceptCodeLocked(code)
            guard let key = state.partner?.codeKey, let proof = PartnerApprovals.proof(secret: key, id: request.id, step: step) else {
                throw EngineError.badRule("No partner code is set on this Mac.")
            }
            let approval = PartnerApproval(id: request.id, by: deviceIDLocked(), at: SuiteTime.string(clock.now()), step: step, proof: proof)
            sync.outgoingApprovals = Array(((sync.outgoingApprovals ?? []) + [approval]).suffix(50))
            state.sync = sync
            addEventLocked("partnerApproved", "Approved on this Mac for another device: \(request.change)")
            persistLocked(force: true)
        }
    }

    /// Lets a change through as approved by the partner: applied now if its delay is over.
    func applyPartnerApprovalLocked(id: UUID, source: String) {
        var queued = state.queued ?? []
        guard let index = queued.firstIndex(where: { $0.id == id }) else { return }
        if queued[index].remaining > 0 {
            queued[index].partnerApproved = true      // still counting down; it goes through when the delay ends
            state.queued = queued
            return
        }
        let change = queued.remove(at: index)
        state.queued = queued
        let before = state.rules?.lines ?? []
        applyMaturedLocked(change)
        recordRuleHistoryLocked(before: before, source: source)
        addEventLocked("partnerApproved", change.summary)
    }

    /// This Mac's waiting-for-partner changes as requests.json entries.
    func myPartnerRequestsLocked() -> [PartnerRequest] {
        let device = deviceIDLocked()
        return (state.queued ?? []).filter { $0.awaitingPartner == true }.map { change in
            PartnerRequest(id: PartnerApprovals.requestID(device: device, pending: change.id), from: device,
                           change: String(change.summary.prefix(300)), at: SuiteTime.string(clock.now()))
        }
    }

    /// Reads requests.json and approvals.json from the gist and returns the files to write back (if anything changed).
    func partnerGistLocked(_ files: [String: String]) -> [String: String] {
        guard var sync = state.sync else { return [:] }
        let now = clock.now()
        let device = deviceIDLocked()
        let remoteRequests = PartnerApprovals.parseRequests(files[PartnerApprovals.requestsFile])
        let remoteApprovals = PartnerApprovals.parseApprovals(files[PartnerApprovals.approvalsFile])

        // Approvals for this Mac's own waiting changes.
        if let key = state.partner?.codeKey {
            let waiting = (state.queued ?? []).filter { $0.awaitingPartner == true }
            let byRequest = Dictionary(uniqueKeysWithValues: waiting.map { (PartnerApprovals.requestID(device: device, pending: $0.id), $0.id) })
            for approval in remoteApprovals.sorted(by: { $0.step < $1.step }) {
                guard let pending = byRequest[approval.id],
                      let step = PartnerApprovals.accept(secret: key, approval, mine: Set(byRequest.keys),
                                                         lastStep: state.partner?.lastStep ?? 0, now: now) else { continue }
                state.partner?.lastStep = step
                applyPartnerApprovalLocked(id: pending, source: "partner approved on another device")
            }
        }

        var out: [String: String] = [:]
        // requests.json: everyone else's as they were, plus this Mac's waiting ones now.
        let mine = myPartnerRequestsLocked()
        let mineIDs = mine.map { $0.id }
        let remoteMine = remoteRequests.filter { $0.id.hasPrefix(device + ":") }.map { $0.id }
        let merged = PartnerApprovals.mergeRequests(remote: remoteRequests, device: device, mine: mine)
        if Set(mineIDs) != Set(sync.writtenRequests ?? []) || Set(mineIDs) != Set(remoteMine) {
            if !(mine.isEmpty && remoteMine.isEmpty && files[PartnerApprovals.requestsFile] == nil) {
                out[PartnerApprovals.requestsFile] = PartnerApprovals.encode(merged)
            }
            sync.writtenRequests = mineIDs
        }
        sync.remoteRequests = remoteRequests.filter { !$0.id.hasPrefix(device + ":") }

        // approvals.json: add the approvals typed here that aren't in the file yet.
        let present = Set(remoteApprovals.map { $0.id + "|" + String($0.step) })
        let pending = (sync.outgoingApprovals ?? []).filter { !present.contains($0.id + "|" + String($0.step)) }
        if !pending.isEmpty {
            let requestIDs = Set(merged.map { $0.id })
            out[PartnerApprovals.approvalsFile] = PartnerApprovals.encode(PartnerApprovals.pruneApprovals(remoteApprovals + pending, requestIDs: requestIDs, now: now))
        }
        // Drop the ones the file already has, and any older than a day.
        sync.outgoingApprovals = (sync.outgoingApprovals ?? []).filter { a in
            !present.contains(a.id + "|" + String(a.step)) && (SuiteTime.date(a.at).map { now.timeIntervalSince($0) < 86_400 } ?? false)
        }
        state.sync = sync
        return out
    }
}
