import XCTest
@testable import FocusLockCore

/// SNTP can be redirected (a hosts-file entry and a fake time server), so a big jump forward must be confirmed.
final class NetworkTimeConfirmTests: XCTestCase {

    /// SNTP answers `real + sntpOffset`; the HTTPS check answers `real + confirmOffset`, or nil when unreachable.
    final class SpoofableNetwork: NetworkTimeProvider {
        let time: ManualTimeSource
        var sntpOffset: TimeInterval = 0
        var confirmOffset: TimeInterval? = 0
        private(set) var confirmCalls = 0
        init(time: ManualTimeSource) { self.time = time }
        func fetchTime() -> Date? { time.real.addingTimeInterval(sntpOffset) }
        func confirmTime() -> Date? {
            confirmCalls += 1
            return confirmOffset.map { time.real.addingTimeInterval($0) }
        }
    }

    private func lockedEngine(_ time: ManualTimeSource, _ net: SpoofableNetwork, minutes: Int = 20) throws -> LockEngine {
        let engine = try LockEngine(source: time, network: net, store: InMemoryStateStore())
        engine.resyncClock()
        try engine.startTimer(minutes: minutes, mode: .blockList)
        return engine
    }

    func testSpoofedForwardJumpWithoutHTTPSIsIgnored() throws {
        let time = ManualTimeSource()
        let net = SpoofableNetwork(time: time)
        let engine = try lockedEngine(time, net)

        net.sntpOffset = 3 * 3600             // fake time server says it's 3 hours later
        net.confirmOffset = nil               // HTTPS blocked
        engine.resyncClock()
        XCTAssertEqual(engine.status().timerRemaining ?? -1, 1200, accuracy: 1)
        XCTAssertTrue(engine.status().isLocked)
        XCTAssertTrue(engine.recentEvents().contains { $0.kind == "clockResyncRefused" })
    }

    func testSpoofedForwardJumpThatHTTPSContradictsIsIgnored() throws {
        let time = ManualTimeSource()
        let net = SpoofableNetwork(time: time)
        let engine = try lockedEngine(time, net)

        net.sntpOffset = 3 * 3600
        net.confirmOffset = 0                 // HTTPS tells the truth
        engine.resyncClock()
        XCTAssertEqual(engine.status().timerRemaining ?? -1, 1200, accuracy: 1)
    }

    func testRefusalIsLoggedOnlyOncePerHour() throws {
        let time = ManualTimeSource()
        let net = SpoofableNetwork(time: time)
        let engine = try lockedEngine(time, net, minutes: 600)

        net.sntpOffset = 3 * 3600
        net.confirmOffset = nil
        for _ in 0..<5 { engine.resyncClock(); time.advance(30) }
        XCTAssertEqual(engine.recentEvents().filter { $0.kind == "clockResyncRefused" }.count, 1)
    }

    func testSmallCorrectionsNeedNoConfirmation() throws {
        let time = ManualTimeSource()
        let net = SpoofableNetwork(time: time)
        let engine = try lockedEngine(time, net)
        let callsBefore = net.confirmCalls

        net.sntpOffset = 60                   // ordinary drift
        engine.resyncClock()
        XCTAssertEqual(net.confirmCalls, callsBefore)
        XCTAssertFalse(engine.recentEvents().contains { $0.kind == "clockResyncRefused" })
    }

    func testBackwardCorrectionsNeedNoConfirmation() throws {
        let time = ManualTimeSource()
        let net = SpoofableNetwork(time: time)
        let engine = try lockedEngine(time, net)
        let callsBefore = net.confirmCalls

        net.sntpOffset = -3600                // stricter: believed straight away
        net.confirmOffset = nil
        engine.resyncClock()
        XCTAssertEqual(net.confirmCalls, callsBefore)
        XCTAssertTrue(engine.status().isLocked)
    }

    func testRebootCreditNeedsConfirmation() throws {
        let time = ManualTimeSource()
        let net = SpoofableNetwork(time: time)
        let store = InMemoryStateStore()
        var engine = try LockEngine(source: time, network: net, store: store)
        engine.resyncClock()
        try engine.startTimer(minutes: 20, mode: .blockList)
        time.advance(300)
        engine.enforcementSnapshot()

        time.reboot(downtime: 600)
        engine = try LockEngine(source: time, network: net, store: store)

        net.confirmOffset = nil               // can't confirm the 10 minutes off yet
        engine.resyncClock()
        XCTAssertEqual(engine.status().timerRemaining ?? -1, 895, accuracy: 1)

        net.confirmOffset = 2                 // HTTPS agrees (within tolerance): credit it
        engine.resyncClock()
        XCTAssertEqual(engine.status().timerRemaining ?? -1, 295, accuracy: 1)
    }

    func testHTTPDateParsing() {
        let d = HTTPSDate.parse("Fri, 18 Dec 2026 10:00:00 GMT")
        XCTAssertEqual(d, date(2026, 12, 18, 10, 0))
        XCTAssertNil(HTTPSDate.parse("not a date"))
    }
}
