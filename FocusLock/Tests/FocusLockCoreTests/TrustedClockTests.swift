import XCTest
@testable import FocusLockCore

final class TrustedClockTests: XCTestCase {

    private func makeClock(_ t: ManualTimeSource, verified: Bool = true) -> TrustedClock {
        let anchor = Checkpoint(bootID: t.bootID(), mono: t.mono, trustedWall: t.real, verified: verified)
        return TrustedClock(source: t, anchor: anchor)
    }

    func testNowFollowsMonotonicTimeNotTheWallClock() {
        let t = ManualTimeSource()
        let clock = makeClock(t)
        t.wallOffset = 5_000
        t.advance(60)
        XCTAssertEqual(clock.now().timeIntervalSince(t.real), 0, accuracy: 0.001)
        XCTAssertEqual(clock.wallSkew(), 5_000, accuracy: 0.001)
    }

    func testAdoptingNetworkTimeVerifiesAndReportsSkew() {
        let t = ManualTimeSource()
        let clock = makeClock(t, verified: false)
        XCTAssertFalse(clock.isVerified)

        let result = clock.adopt(networkTime: t.real.addingTimeInterval(30))
        XCTAssertEqual(result, .verified(skew: 30))
        XCTAssertTrue(clock.isVerified)
        XCTAssertEqual(clock.now().timeIntervalSince(t.real), 30, accuracy: 0.001)
    }

    func testOfflineChangesNothing() {
        let t = ManualTimeSource()
        let clock = makeClock(t, verified: false)
        XCTAssertEqual(clock.adopt(networkTime: nil), .offline)
        XCTAssertFalse(clock.isVerified)
    }

    func testImplausibleNetworkTimeIsRejected() {
        let t = ManualTimeSource()
        let clock = makeClock(t, verified: false)
        XCTAssertEqual(clock.adopt(networkTime: Date(timeIntervalSince1970: 100)), .offline)
        XCTAssertFalse(clock.isVerified)
    }

    func testCheckpointRoundTrip() {
        let t = ManualTimeSource()
        let clock = makeClock(t)
        t.advance(90)
        let cp = clock.checkpoint()
        XCTAssertEqual(cp.mono, t.mono, accuracy: 0.001)
        XCTAssertEqual(cp.trustedWall.timeIntervalSince(t.real), 0, accuracy: 0.001)
        XCTAssertTrue(cp.verified)
        XCTAssertEqual(cp.bootID, "boot-1")
    }
}
