import Foundation

public enum ClockResync: Equatable {
    case offline
    case verified(skew: TimeInterval)
}

/// A clock the user cannot move by changing the date and time.
///
/// It is anchored to a point (trusted wall time + monotonic reading) and from then on
/// reports `anchor.trustedWall + (monotonicNow - anchor.mono)`. The system wall clock is
/// only used to *detect* tampering, never to measure time.
public final class TrustedClock {
    private let source: TimeSource
    private var anchor: Checkpoint

    /// Network answers earlier than this are rejected as nonsense (2025-01-01).
    private static let earliestPlausible = Date(timeIntervalSince1970: 1_735_689_600)

    public init(source: TimeSource, anchor: Checkpoint) {
        self.source = source
        self.anchor = anchor
    }

    public var isVerified: Bool { anchor.verified }

    public func now() -> Date {
        anchor.trustedWall.addingTimeInterval(source.monotonicNow() - anchor.mono)
    }

    /// A snapshot suitable for persisting.
    public func checkpoint() -> Checkpoint {
        Checkpoint(bootID: anchor.bootID, mono: source.monotonicNow(), trustedWall: now(), verified: anchor.verified)
    }

    /// How far the system wall clock is from trusted time (positive = clock set ahead).
    public func wallSkew() -> TimeInterval {
        source.wallNow().timeIntervalSince(now())
    }

    /// Re-anchors to a network time reading. Passing nil (offline) changes nothing.
    @discardableResult
    public func adopt(networkTime: Date?) -> ClockResync {
        guard let network = networkTime, network > Self.earliestPlausible else { return .offline }
        let skew = network.timeIntervalSince(now())
        anchor = Checkpoint(bootID: anchor.bootID, mono: source.monotonicNow(), trustedWall: network, verified: true)
        return .verified(skew: skew)
    }
}
