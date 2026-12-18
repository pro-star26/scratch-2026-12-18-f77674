#if canImport(CryptoKit)
import XCTest
@testable import FocusLockCore

final class SignedStateStoreTests: XCTestCase {
    private var dir: URL!
    private var clock = Date(timeIntervalSince1970: 1_800_000_000)

    override func setUpWithError() throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("focuslock-store-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        clock = Date(timeIntervalSince1970: 1_800_000_000)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: dir)
    }

    private func makeStore() -> SignedStateStore {
        SignedStateStore(directory: dir, now: { self.clock })
    }

    private func state(percent: Int) -> PersistedState {
        var s = PersistedState()
        s.reductionPercent = percent
        return s
    }

    private func snapshotNames() -> [String] {
        ((try? FileManager.default.contentsOfDirectory(atPath: dir.appendingPathComponent("snapshots").path)) ?? []).sorted()
    }

    func testRoundTrip() throws {
        let store = makeStore()
        try store.save(state(percent: 300))
        let loaded = try makeStore().load()
        XCTAssertEqual(loaded?.reductionPercent, 300)
        XCTAssertEqual(loaded?.revision, 1)
    }

    func testEditedMainFileRestoresTheSnapshot() throws {
        let store = makeStore()
        try store.save(state(percent: 300))       // revision 1, also snapshotted
        clock = clock.addingTimeInterval(1)
        try store.save(state(percent: 400))       // revision 2, no new snapshot yet

        let main = dir.appendingPathComponent("state.json")
        var text = try String(contentsOf: main, encoding: .utf8)
        text = text.replacingOccurrences(of: "\"revision\":2", with: "\"revision\":9")
        try text.write(to: main, atomically: true, encoding: .utf8)
        // Also damage the backup so only the snapshot is left.
        try? FileManager.default.removeItem(at: dir.appendingPathComponent("state.json.bak"))

        let reloaded = makeStore()
        let loaded = try reloaded.load()
        XCTAssertEqual(loaded?.reductionPercent, 300)
        XCTAssertTrue(reloaded.drainNotes().contains { $0.kind == "stateRestored" })
    }

    func testRolledBackMainRestoresTheNewestSnapshot() throws {
        let store = makeStore()
        try store.save(state(percent: 200))       // rev 1, snapshot
        let oldCopy = try Data(contentsOf: dir.appendingPathComponent("state.json"))
        clock = clock.addingTimeInterval(30)
        try store.save(state(percent: 500))       // rev 2, snapshot
        try oldCopy.write(to: dir.appendingPathComponent("state.json"))      // swap the old file back
        try? FileManager.default.removeItem(at: dir.appendingPathComponent("state.json.bak"))

        let reloaded = makeStore()
        XCTAssertEqual(try reloaded.load()?.reductionPercent, 500)
        XCTAssertTrue(reloaded.drainNotes().contains { $0.kind == "stateRestored" })
    }

    func testDeletedMainIsRestored() throws {
        let store = makeStore()
        try store.save(state(percent: 250))
        try FileManager.default.removeItem(at: dir.appendingPathComponent("state.json"))
        try? FileManager.default.removeItem(at: dir.appendingPathComponent("state.json.bak"))
        XCTAssertEqual(try makeStore().load()?.reductionPercent, 250)
    }

    func testLegacyUnsignedFileIsAcceptedOnce() throws {
        let legacy = try JSONEncoder().encode(state(percent: 700))
        try legacy.write(to: dir.appendingPathComponent("state.json"))
        let store = makeStore()
        XCTAssertEqual(try store.load()?.reductionPercent, 700)
        XCTAssertTrue(store.drainNotes().contains { $0.kind == "stateSigned" })
        try store.save(state(percent: 700))
        let again = makeStore()
        XCTAssertEqual(try again.load()?.reductionPercent, 700)
        XCTAssertTrue(again.drainNotes().isEmpty)
    }

    func testReplacedKeyKeepsTheSettingsAndFlagsIt() throws {
        let store = makeStore()
        try store.save(state(percent: 350))
        try Data(repeating: 7, count: 32).write(to: dir.appendingPathComponent("state.key"))
        let reloaded = makeStore()
        XCTAssertEqual(try reloaded.load()?.reductionPercent, 350)
        XCTAssertTrue(reloaded.drainNotes().contains { $0.kind == "stateTampered" })
    }

    func testSnapshotRotationKeepsAtMostSix() throws {
        let store = makeStore()
        for i in 1...10 {
            clock = clock.addingTimeInterval(30)
            try store.save(state(percent: 100 + i))
        }
        XCTAssertEqual(snapshotNames().count, SignedStateStore.snapshotsKept)
    }

    func testSavesCloserThanTheIntervalShareASnapshot() throws {
        let store = makeStore()
        try store.save(state(percent: 101))
        clock = clock.addingTimeInterval(5)
        try store.save(state(percent: 102))
        XCTAssertEqual(snapshotNames().count, 1)
    }
}
#endif
