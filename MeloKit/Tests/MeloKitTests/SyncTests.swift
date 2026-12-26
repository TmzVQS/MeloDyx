import XCTest
@testable import MeloKit

/// Un appareil en mémoire, avec un dossier de musique temporaire.
final class FakeHost: SyncHost, @unchecked Sendable {
    let me: DeviceInfo
    var peers: [Peer] = []
    var pairingKey: Data?
    var data = BackupData()
    var tracks: [TrackInfo] = []
    let folder: URL
    var scope: TrackScope = .all
    let lock = NSLock()

    init(name: String) {
        me = DeviceInfo(id: UUID().uuidString, name: name, platform: "test")
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("melo-sync-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    func syncMe() async -> DeviceInfo { me }
    func syncPeers() async -> [Peer] { lock.withLock { peers } }
    func syncPairingKey() async -> Data? { pairingKey }
    func syncDidPair(_ peer: Peer) async { lock.withLock { peers.removeAll { $0.id == peer.id }; peers.append(peer) } }
    func syncTouch(_ peerID: String, ip: String?, port: Int?) async {}
    func syncExport() async -> BackupData { lock.withLock { data } }
    func syncApply(_ merged: BackupData) async { lock.withLock { data.playlists = merged.playlists; data.listens = merged.listens; data.stats = merged.stats } }
    func syncManifest() async -> [TrackInfo] { lock.withLock { tracks } }
    func syncFile(id: String, accept: [String]) async -> URL? {
        guard let t = lock.withLock({ tracks.first { $0.id == id } }) else { return nil }
        if !accept.isEmpty && !accept.contains(t.ext) { return nil }
        return folder.appendingPathComponent(t.name)
    }
    func syncWanted(from theirs: [TrackInfo]) async -> [TrackInfo] {
        let mine = Set(lock.withLock { tracks.map(\.id) })
        return SyncWants.wanted(scope: scope, mine: mine, theirs: theirs, playlists: lock.withLock { data.playlists })
    }
    func syncReceive(_ info: TrackInfo, file: URL) async -> Bool {
        let dest = folder.appendingPathComponent(info.name)
        try? FileManager.default.removeItem(at: dest)
        guard (try? FileManager.default.copyItem(at: file, to: dest)) != nil else { return false }
        lock.withLock { tracks.append(info) }
        return true
    }
    func syncLog(_ line: String) async {}

    func addTrack(_ id: String, bytes: Int) {
        let name = "\(id).m4a"
        try! Data(repeating: 7, count: bytes).write(to: folder.appendingPathComponent(name))
        let t = LocalTrack(id: id, fileName: name, title: "Titre \(id)", artist: "Artiste", sizeBytes: Int64(bytes))
        tracks.append(TrackInfo(t))
    }
}

final class SyncTests: XCTestCase {

    /// Réception de 1 000 morceaux : rien de perdu si l'appli est fermée n'importe quand, et très peu d'écritures.
    @MainActor func testReceivingManyTracksWritesLittleAndLosesNothing() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("melo-journal-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let index = dir.appendingPathComponent("library.json"), journal = dir.appendingPathComponent("library-ajouts.jsonl")
        func open() -> LocalLibrary { LocalLibrary(dataFolder: dir, musicFolder: dir.appendingPathComponent("m")) }
        func t(_ i: Int) -> LocalTrack { LocalTrack(id: "id\(i)", fileName: "\(i).m4a", title: "Titre \(i)", artist: "Artiste") }
        let lib = open()
        var full = 0, last: Date?
        for i in 0..<1000 {
            lib.add(t(i)); Storage.flush()
            let d = (try? FileManager.default.attributesOfItem(atPath: index.path)[.modificationDate]) as? Date
            if d != last { full += 1; last = d }
            if i == 450 { XCTAssertEqual(open().tracks.map(\.id), lib.tracks.map(\.id)) }
        }
        XCTAssertLessThanOrEqual(full, 7)
        // Fermée juste après un ajout, avec une ligne coupée en plein milieu
        lib.add(t(1000)); Storage.appendLater(journal, Data("{\"id\":\"cou".utf8)); Storage.flush()
        XCTAssertEqual(open().tracks.count, 1001)
        Storage.flush(); XCTAssertFalse(FileManager.default.fileExists(atPath: journal.path))
        // Un morceau supprimé après son ajout ne revient pas ; un ajout qui en remplace un autre non plus
        let b = open(); b.add(t(2000)); b.forget("id2000"); b.add(t(5)); Storage.flush()
        let c = open(); XCTAssertFalse(c.contains("id2000")); XCTAssertEqual(c.tracks.count, 1001)
    }

    /// Un fichier sans origine retrouve son identifiant ; ni une autre version, ni un titre déjà là.
    func testLostTracksFindTheirIdentity() {
        func t(_ id: String, _ file: String, _ title: String, _ artist: String, _ dur: Int) -> LocalTrack { LocalTrack(id: id, fileName: file, title: title, artist: artist, durationSec: dur) }
        let mine = [t("local:1", "The Groupe - Été.m4a", "Été", "Le Groupe & Co", 171), t("local:2", "x.m4a", "Nuit", "Lune", 200),
                    t("local:3", "Live.m4a", "Live", "A", 300), t("deja", "Là.m4a", "Là", "B", 100), t("local:4", "Là.m4a", "Là", "B", 100)]
        let theirs = [t("A", "The Groupe - E\u{301}te\u{301}.opus", "Été", "Le Groupe", 172), t("B", "Lune - Nuit.opus", "Nuit", "Lune", 201),
                      t("C", "Live.opus", "Live", "A", 200), t("deja", "Là.opus", "Là", "B", 100)].map { TrackInfo($0) }
        XCTAssertEqual(LostTracks.match(mine: mine, theirs: theirs).mapValues(\.id), ["local:1": "A", "local:2": "B"])
    }

    /// Sur une copie de vraies listes (MELO_IPAD, MELO_MAC, MELO_LISTE), seulement à la demande.
    func testLostTracksOnCopies() throws {
        let e = ProcessInfo.processInfo.environment
        guard let a = e["MELO_IPAD"], let b = e["MELO_MAC"], let c = e["MELO_LISTE"] else { throw XCTSkip("à la demande") }
        func load(_ p: String) throws -> [LocalTrack] { try JSONDecoder().decode([LocalTrack].self, from: Data(contentsOf: URL(fileURLWithPath: p))) }
        let mine = try load(a), t0 = Date()
        let found = LostTracks.match(mine: mine, theirs: try load(b).map { TrackInfo($0) })
        let ids = Set(mine.map { found[$0.id]?.id ?? $0.id })
        let jobs = try JSONSerialization.jsonObject(with: Data(contentsOf: URL(fileURLWithPath: c))) as! [[String: Any]]
        let left = jobs.filter { !ids.contains(($0["song"] as! [String: Any])["id"] as! String) }.count
        print("RETROUVÉS \(found.count) sur \(mine.filter { $0.id.hasPrefix("local:") }.count), encore en attente \(left) sur \(jobs.count), \(Int(Date().timeIntervalSince(t0) * 1000)) ms, identifiants uniques \(ids.count == mine.count)")
    }

    func testPairAndSyncBothWays() async throws {
        let computer = FakeHost(name: "Mac")
        let iphone = FakeHost(name: "iPhone")
        computer.data.playlists = [LocalPlaylist(id: "rock", name: "Rock", entries: [PlaylistEntry(id: "a", title: "A", artist: "X", addedAt: 10)], updatedAt: 10)]
        computer.data.listens = [Listen(at: 1_000, id: "a", title: "A", artist: "X", durationSec: 100)]
        computer.addTrack("a", bytes: 12 * 1024 * 1024) // plus gros que la limite en mémoire du serveur
        iphone.data.playlists = [LocalPlaylist(id: "chill", name: "Chill", entries: [PlaylistEntry(id: "b", title: "B", artist: "Y", addedAt: 20)], updatedAt: 20)]
        iphone.data.listens = [Listen(at: 2_000, id: "b", title: "B", artist: "Y", durationSec: 100)]
        iphone.addTrack("b", bytes: 300_000)

        let server = SyncService(host: computer, playable: ["m4a", "opus"])
        try await server.startServer()
        var port: UInt16 = 0
        for _ in 0..<50 where port == 0 { try await Task.sleep(nanoseconds: 100_000_000); port = server.port }
        XCTAssertNotEqual(port, 0)

        // Le Mac affiche un QR code ; l'iPhone le scanne
        let key = SyncProtocol.newKey()
        computer.pairingKey = key
        let link = Peer.pairingLink(me: computer.me, host: "localhost", ip: "127.0.0.1", port: Int(port), key: key)
        let scanned = try XCTUnwrap(Peer.fromPairingLink(link))
        XCTAssertEqual(scanned.id, computer.me.id)

        let client = SyncService(host: iphone, playable: ["m4a"])
        let paired = try await client.pair(with: scanned)
        XCTAssertEqual(paired.name, "Mac")
        XCTAssertEqual(computer.peers.first?.id, iphone.me.id)
        computer.pairingKey = nil

        let report = try await client.sync(with: paired)
        XCTAssertEqual(report.received, 1)
        XCTAssertEqual(report.sent, 1)
        XCTAssertEqual(report.failed, 0)

        // Les deux ont tout, rien n'est remplacé
        XCTAssertEqual(Set(iphone.data.playlists.map(\.id)), ["rock", "chill"])
        XCTAssertEqual(Set(computer.data.playlists.map(\.id)), ["rock", "chill"])
        XCTAssertEqual(iphone.data.listens.count, 2)
        XCTAssertEqual(computer.data.listens.count, 2)
        XCTAssertEqual(Set(iphone.tracks.map(\.id)), ["a", "b"])
        XCTAssertEqual(Set(computer.tracks.map(\.id)), ["a", "b"])
        let size = try FileManager.default.attributesOfItem(atPath: iphone.folder.appendingPathComponent("a.m4a").path)[.size] as? Int
        XCTAssertEqual(size, 12 * 1024 * 1024)

        // Un appareil inconnu (mauvaise clé) est refusé
        var stranger = paired
        stranger.key = SyncProtocol.newKey()
        do {
            _ = try await client.sync(with: stranger)
            XCTFail("aurait dû être refusé")
        } catch let e as SyncService.Failure {
            if case .refused(401) = e {} else { XCTFail("\(e)") }
        }
        server.stopServer()
    }

    func testWantedScopes() {
        let theirs = [TrackInfo(LocalTrack(id: "a", fileName: "a.m4a", title: "a", artist: "")),
                      TrackInfo(LocalTrack(id: "b", fileName: "b.opus", title: "b", artist: ""))]
        let pl = [LocalPlaylist(id: "p", name: "p", entries: [PlaylistEntry(id: "b", title: "b", artist: "")])]
        XCTAssertEqual(SyncWants.wanted(scope: .all, mine: [], theirs: theirs, playlists: pl).map(\.id), ["a", "b"])
        XCTAssertEqual(SyncWants.wanted(scope: .playlists, mine: [], theirs: theirs, playlists: pl).map(\.id), ["b"])
        XCTAssertEqual(SyncWants.wanted(scope: .all, mine: [], theirs: theirs, playlists: pl, canPlay: { $0 == "m4a" }).map(\.id), ["a"])
        XCTAssertTrue(SyncWants.wanted(scope: .none, mine: [], theirs: theirs, playlists: pl).isEmpty)
    }
}

final class SongIndexTests: XCTestCase {
    func testMemeSonAutreIdentifiant() {
        let idx = SongIndex([("Go the Distance (From \"Hercules\")", "Michael Bolton", 200)])
        XCTAssertTrue(idx.has(title: "Go The Distance", artist: "michael bolton", dur: 202))
        XCTAssertFalse(idx.has(title: "Go The Distance", artist: "michael bolton", dur: 260))
        XCTAssertFalse(idx.has(title: "Zero to Hero", artist: "Michael Bolton", dur: 200))
    }
}
