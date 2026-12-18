import XCTest
@testable import FocusLockCore

final class FirefoxHeartbeatTests: XCTestCase {
    private let start = Date(timeIntervalSince1970: 1_800_000_000)

    func testNoBeatYetIsFineDuringTheStartupGraceThenOverdue() {
        XCTAssertFalse(FirefoxHeartbeat.isOverdue(lastBeat: nil, firefoxStarted: start, now: start.addingTimeInterval(59)))
        XCTAssertTrue(FirefoxHeartbeat.isOverdue(lastBeat: nil, firefoxStarted: start, now: start.addingTimeInterval(61)))
    }

    func testABeatFromAnEarlierRunDoesntCount() {
        let old = start.addingTimeInterval(-30)
        XCTAssertTrue(FirefoxHeartbeat.isOverdue(lastBeat: old, firefoxStarted: start, now: start.addingTimeInterval(61)))
    }

    func testRegularBeatsKeepFirefoxAlive() {
        let beat = start.addingTimeInterval(300)
        XCTAssertFalse(FirefoxHeartbeat.isOverdue(lastBeat: beat, firefoxStarted: start, now: beat.addingTimeInterval(60)))
        XCTAssertFalse(FirefoxHeartbeat.isOverdue(lastBeat: beat, firefoxStarted: start, now: beat.addingTimeInterval(90)))
        XCTAssertTrue(FirefoxHeartbeat.isOverdue(lastBeat: beat, firefoxStarted: start, now: beat.addingTimeInterval(91)))
    }

    func testRequestsNeedTheSecret() {
        let secret = "abc123"
        XCTAssertTrue(FirefoxHeartbeat.isValidBeat(request: "GET /beat?s=abc123 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", secret: secret))
        XCTAssertTrue(FirefoxHeartbeat.isValidBeat(request: "POST /beat HTTP/1.1\r\nX-FocusLock-Secret: abc123\r\n\r\n", secret: secret))
        XCTAssertFalse(FirefoxHeartbeat.isValidBeat(request: "GET /beat?s=wrong HTTP/1.1\r\n\r\n", secret: secret))
        XCTAssertFalse(FirefoxHeartbeat.isValidBeat(request: "GET /beat HTTP/1.1\r\n\r\n", secret: secret))
        XCTAssertFalse(FirefoxHeartbeat.isValidBeat(request: "GET /other?s=abc123 HTTP/1.1\r\n\r\n", secret: secret))
        XCTAssertFalse(FirefoxHeartbeat.isValidBeat(request: "DELETE /beat?s=abc123 HTTP/1.1\r\n\r\n", secret: secret))
        XCTAssertFalse(FirefoxHeartbeat.isValidBeat(request: "GET /beat?s= HTTP/1.1\r\n\r\n", secret: ""))
    }

    func testSecretsAreLongAndDifferent() {
        XCTAssertEqual(FirefoxHeartbeat.makeSecret().count, 32)
        XCTAssertNotEqual(FirefoxHeartbeat.makeSecret(), FirefoxHeartbeat.makeSecret())
        XCTAssertTrue((49_200...64_900).contains(FirefoxHeartbeat.randomPort()))
    }

    func testPolicyCarriesThePortAndSecretAndCleansUpAfterItself() {
        let item = ProtectedExtension(id: "a@b.com", name: "A", source: "https://x.com/a.xpi")
        let storage = ["a@b.com": FirefoxHeartbeat.managedStorage(port: 50000, secret: "s")]
        let merged = FirefoxPolicy.merge(existing: ["3rdparty": ["Extensions": ["other@x.com": ["k": 1]]]],
                                         managed: [item], previous: [], managedStorage: storage)
        let extensions = (merged["3rdparty"] as? [String: Any])?["Extensions"] as? [String: Any]
        XCTAssertNotNil(extensions?["other@x.com"])
        let beat = (extensions?["a@b.com"] as? [String: Any])?["heartbeat"] as? [String: Any]
        XCTAssertEqual(beat?["port"] as? Int, 50000)
        XCTAssertEqual(beat?["secret"] as? String, "s")

        let cleaned = FirefoxPolicy.merge(existing: merged, managed: [], previous: ["a@b.com"])
        let left = (cleaned["3rdparty"] as? [String: Any])?["Extensions"] as? [String: Any]
        XCTAssertNil(left?["a@b.com"])
        XCTAssertNotNil(left?["other@x.com"])
    }

    // The guard switch follows the usual rules.
    func testTurningTheGuardOffWaitsTheExtensionsDelayAndOnIsInstant() throws {
        let r = try Rig(delay: 0)
        r.engine.resyncClock()
        try r.engine.setDelay(.extensions, seconds: 600)
        XCTAssertTrue(r.engine.status().heartbeatGuardOn)

        var s = try r.engine.setHeartbeatGuard(false)
        XCTAssertTrue(s.heartbeatGuardOn)                       // not yet
        XCTAssertEqual(s.pending.count, 1)
        XCTAssertEqual(s.pending[0].remaining, 600, accuracy: 2)

        s = try r.engine.setHeartbeatGuard(true)                // changing your mind cancels it, instantly
        XCTAssertTrue(s.pending.isEmpty)

        _ = try r.engine.setHeartbeatGuard(false)
        r.time.advance(601)
        r.engine.resyncClock()
        XCTAssertFalse(r.engine.status().heartbeatGuardOn)
        s = try r.engine.setHeartbeatGuard(true)
        XCTAssertTrue(s.heartbeatGuardOn)
    }

    /// A huge Content-Length used to overflow when added to the header size and crash the root daemon.
    func testUnusableContentLengthIsRefusedNotCrashed() {
        for bad in ["9223372036854775807", "99999999999999999999", "-5", "12abc", "", "\(LocalAPI.maxRequest + 1)"] {
            let head = Data("PUT /state HTTP/1.1\r\nContent-Length: \(bad)\r\n\r\n".utf8)
            XCTAssertNil(LocalAPI.expectedLength(head), bad)
            XCTAssertTrue(LocalAPI.declaresTooLarge(head), bad)
        }
        let fine = Data("PUT /state HTTP/1.1\r\nContent-Length: \(LocalAPI.maxRequest)\r\n\r\n".utf8)
        XCTAssertFalse(LocalAPI.declaresTooLarge(fine))
        XCTAssertFalse(LocalAPI.declaresTooLarge(Data("GET /beat HTTP/1.1\r\n\r\n".utf8)))
        XCTAssertFalse(LocalAPI.declaresTooLarge(Data("PUT /state HTTP/1.1\r\nContent-Len".utf8)))   // header not complete yet
    }

    func testARequestInPiecesIsReadOnceItsBodyHasArrived() throws {
        let body = "{\"a\":1}"
        let head = "PUT /state HTTP/1.1\r\nHost: 127.0.0.1\r\nX-FocusLock-Secret: abc\r\nContent-Length: \(body.utf8.count)\r\n\r\n"
        let whole = Data((head + body).utf8)
        XCTAssertNil(LocalAPI.expectedLength(Data("PUT /state HTTP/1.1\r\nContent-Len".utf8)))
        XCTAssertEqual(LocalAPI.expectedLength(Data(head.utf8)), whole.count)
        let request = try XCTUnwrap(LocalAPI.parse(whole))
        XCTAssertEqual(request.method, "PUT")
        XCTAssertEqual(request.path, "/state")
        XCTAssertEqual(String(decoding: request.body, as: UTF8.self), body)
        XCTAssertTrue(LocalAPI.isAuthorized(request, secret: "abc"))
        XCTAssertFalse(LocalAPI.isAuthorized(request, secret: "abd"))
        XCTAssertFalse(LocalAPI.isAuthorized(request, secret: ""))
        let viaQuery = try XCTUnwrap(LocalAPI.parse(Data("GET /rules?s=abc HTTP/1.1\r\n\r\n".utf8)))
        XCTAssertTrue(LocalAPI.isAuthorized(viaQuery, secret: "abc"))
        XCTAssertEqual(viaQuery.path, "/rules")
    }

    func testOnlyAReasonableJSONObjectIsKeptAsTheExtensionsState() {
        XCTAssertTrue(LocalAPI.isAcceptableState(Data("{\"rules\":[\"x\"]}".utf8)))
        XCTAssertFalse(LocalAPI.isAcceptableState(Data("[1,2]".utf8)))
        XCTAssertFalse(LocalAPI.isAcceptableState(Data("nonsense".utf8)))
        XCTAssertFalse(LocalAPI.isAcceptableState(Data()))
        XCTAssertFalse(LocalAPI.isAcceptableState(Data(count: LocalAPI.maxState + 1)))
    }
}
