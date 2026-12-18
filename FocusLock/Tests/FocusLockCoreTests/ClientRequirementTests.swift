#if os(macOS)
import XCTest
@testable import FocusLockCore

/// The daemon only serves the exact installed app and CLI. These use system binaries (root-owned, signed) as stand-ins.
final class ClientRequirementTests: XCTestCase {

    func testPinnedRequirementAcceptsThePinnedCodeOnly() throws {
        let ls = try XCTUnwrap(ClientRequirement.cdhash(atPath: "/bin/ls"))
        let requirement = try XCTUnwrap(ClientRequirement.pinned(cdhashes: [ls]))
        XCTAssertTrue(ClientRequirement.check(path: "/bin/ls", against: requirement))
        XCTAssertFalse(ClientRequirement.check(path: "/bin/cat", against: requirement))
    }

    func testSeveralClientsCanBePinned() throws {
        let ls = try XCTUnwrap(ClientRequirement.cdhash(atPath: "/bin/ls"))
        let cat = try XCTUnwrap(ClientRequirement.cdhash(atPath: "/bin/cat"))
        let requirement = try XCTUnwrap(ClientRequirement.pinned(cdhashes: [ls, cat]))
        XCTAssertTrue(ClientRequirement.check(path: "/bin/ls", against: requirement))
        XCTAssertTrue(ClientRequirement.check(path: "/bin/cat", against: requirement))
        XCTAssertFalse(ClientRequirement.check(path: "/bin/echo", against: requirement))
    }

    func testCurrentPinsOnlyClientsThatExist() throws {
        let (requirement, pinned) = ClientRequirement.current(paths: ["/bin/ls", "/nonexistent/focuslockctl"])
        XCTAssertEqual(pinned, ["/bin/ls"])
        XCTAssertTrue(ClientRequirement.check(path: "/bin/ls", against: try XCTUnwrap(requirement)))
    }

    func testNothingToPinGivesNoRequirement() {
        XCTAssertNil(ClientRequirement.current(paths: ["/nonexistent/a", "/nonexistent/b"]).requirement)
        XCTAssertNil(ClientRequirement.pinned(cdhashes: []))
        XCTAssertNil(ClientRequirement.pinned(cdhashes: ["not hex", "abc"]))
    }

    /// A client the user could swap out must not be pinned, or any program copied over it would be let in.
    func testUserOwnedCopyIsNotPinned() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("focuslock-req-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let copy = dir.appendingPathComponent("focuslockctl").path
        try FileManager.default.copyItem(atPath: "/bin/ls", toPath: copy)

        XCTAssertNil(ClientRequirement.cdhash(atPath: copy))
        XCTAssertEqual(ClientRequirement.cdhash(atPath: copy, requireRootOwned: false), ClientRequirement.cdhash(atPath: "/bin/ls"))
    }

    func testOwnershipRule() {
        XCTAssertTrue(ClientRequirement.isRootControlled(owner: 0, permissions: 0o755))
        XCTAssertFalse(ClientRequirement.isRootControlled(owner: 501, permissions: 0o755))
        XCTAssertFalse(ClientRequirement.isRootControlled(owner: 0, permissions: 0o775))
        XCTAssertFalse(ClientRequirement.isRootControlled(owner: 0, permissions: 0o757))
    }

    func testTeamRequirementOnlyWhenFilledIn() {
        XCTAssertNil(ClientRequirement.teamRequirement("anchor apple generic and certificate leaf[subject.OU] = \"REPLACE_TEAM_ID\""))
        XCTAssertNotNil(ClientRequirement.teamRequirement("anchor apple generic and certificate leaf[subject.OU] = \"ABCDE12345\""))
    }

    func testClientPathsCanBeOverriddenByTheDaemonsEnvironment() {
        XCTAssertEqual(ClientRequirement.clientPaths(environment: [:]), ClientRequirement.defaultClientPaths)
        XCTAssertEqual(ClientRequirement.clientPaths(environment: ["FOCUSLOCK_XPC_CLIENTS": "/a:/b"]), ["/a", "/b"])
    }

    func testCacheReusesThenRefreshes() {
        var calls = 0
        let cache = ClientRequirementCache(maxAge: 0.2) { calls += 1; return ("cdhash H\"\(calls)\"", []) }
        _ = cache.current(); _ = cache.current()
        XCTAssertEqual(calls, 1)
        Thread.sleep(forTimeInterval: 0.25)
        _ = cache.current()
        XCTAssertEqual(calls, 2)
    }
}
#endif
