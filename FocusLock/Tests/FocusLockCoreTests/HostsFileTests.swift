import XCTest
@testable import FocusLockCore

final class HostsFileTests: XCTestCase {
    private let original = "127.0.0.1\tlocalhost\n255.255.255.255\tbroadcasthost\n::1 localhost\n"

    func testNormalize() {
        XCTAssertEqual(HostsFile.normalize("https://www.Reddit.com/r/swift?x=1"), "reddit.com")
        XCTAssertEqual(HostsFile.normalize("  YouTube.com  "), "youtube.com")
        XCTAssertEqual(HostsFile.normalize("news.ycombinator.com:443/item"), "news.ycombinator.com")
    }

    func testNormalizeRejectsAnythingThatIsNotAPlainHostname() {
        XCTAssertEqual(HostsFile.normalize("bad domain.com"), "")
        XCTAssertEqual(HostsFile.normalize("evil.com\n1.2.3.4 bank.com"), "")
        XCTAssertEqual(HostsFile.normalize("localhost"), "")
        XCTAssertEqual(HostsFile.normalize(""), "")
        XCTAssertEqual(HostsFile.normalize(".com"), "")
    }

    func testRenderAddsAManagedBlockAndKeepsTheRest() {
        let out = HostsFile.render(existing: original, domains: ["Reddit.com", "https://x.com/home"])
        XCTAssertTrue(out.hasPrefix(original))
        XCTAssertTrue(out.contains("0.0.0.0 reddit.com"))
        XCTAssertTrue(out.contains("0.0.0.0 www.reddit.com"))
        XCTAssertTrue(out.contains("::1 x.com"))
        XCTAssertTrue(out.contains(HostsFile.beginMarker))
        XCTAssertTrue(out.contains(HostsFile.endMarker))
    }

    func testStripRestoresTheOriginal() {
        let out = HostsFile.render(existing: original, domains: ["reddit.com"])
        XCTAssertEqual(HostsFile.strip(out), original)
    }

    func testRenderIsIdempotent() {
        let once = HostsFile.render(existing: original, domains: ["reddit.com", "x.com"])
        let twice = HostsFile.render(existing: once, domains: ["x.com", "reddit.com"])
        XCTAssertEqual(once, twice)
    }

    func testEmptyDomainListRemovesTheBlock() {
        let blocked = HostsFile.render(existing: original, domains: ["reddit.com"])
        XCTAssertEqual(HostsFile.render(existing: blocked, domains: []), original)
    }

    func testInvalidDomainsAreDroppedNotWritten() {
        let out = HostsFile.render(existing: original, domains: ["ok.com", "evil.com\n6.6.6.6 bank.com"])
        XCTAssertTrue(out.contains("0.0.0.0 ok.com"))
        XCTAssertFalse(out.contains("6.6.6.6"))
    }
}
