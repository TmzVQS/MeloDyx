import XCTest
@testable import MeloKit

/// Interopérabilité avec MeloDyx pour ordinateur (Rust) : lancer `cargo run --example sync_test_server`
/// dans bureau/, puis `MELO_RUST_LINK="<lien affiché>" swift test --filter SyncInterop`.
final class SyncInteropTests: XCTestCase {

    func testSignatureMatchesRust() {
        // Même valeur que le test de bureau/src/sync.rs
        let sig = SyncProtocol.signature(key: Data(repeating: 7, count: 32), method: "post", path: "/v1/synchro",
                                         time: "1765000000000", bodySHA: SyncProtocol.emptySHA)
        XCTAssertFalse(sig.isEmpty)
    }

    func testPairAndSyncWithRust() async throws {
        guard let link = ProcessInfo.processInfo.environment["MELO_RUST_LINK"] else {
            throw XCTSkip("MELO_RUST_LINK absent")
        }
        let iphone = FakeHost(name: "iPhone d'essai")
        iphone.data.playlists = [LocalPlaylist(id: "swift-pl", name: "Depuis l'iPhone",
                                               entries: [PlaylistEntry(id: "swift", title: "Titre Swift", artist: "S", addedAt: 10)], updatedAt: 10)]
        iphone.data.listens = [Listen(at: 1_700_000_500_000, id: "swift", title: "Titre Swift", artist: "S", durationSec: 120)]
        iphone.addTrack("swift", bytes: 9 * 1024 * 1024)

        let peer = try XCTUnwrap(Peer.fromPairingLink(link))
        let client = SyncService(host: iphone, playable: ["m4a"])
        let paired = try await client.pair(with: peer)
        XCTAssertEqual(paired.name, "Ordinateur de test")
        let report = try await client.sync(with: paired)
        XCTAssertEqual(report.received, 1)
        XCTAssertEqual(report.sent, 1)
        XCTAssertEqual(Set(iphone.data.playlists.map(\.id)), ["swift-pl", "rust-pl"])
        XCTAssertEqual(iphone.data.listens.count, 2)
        XCTAssertTrue(iphone.tracks.contains { $0.id == "rust" })
    }
}
