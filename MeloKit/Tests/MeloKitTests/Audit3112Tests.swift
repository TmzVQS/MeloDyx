import XCTest
@testable import MeloKit

/// Bugs trouvés à l'audit du 31 décembre 2026 : chacun a son test, qui échouait avant la correction.
final class Audit3112Tests: XCTestCase {
    func dir() -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("audit-\(UUID().uuidString)")
        try! FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: d) }
        return d
    }
    func song(_ id: String, _ t: String = "T", _ a: String = "A", _ d: Int = 200) -> Song { Song(id: id, title: t, artist: a, durationSec: d) }
    @MainActor func sync(_ a: PlaylistStore, _ b: PlaylistStore) {
        func pack(_ s: PlaylistStore) -> BackupData { var x = BackupData(); x.playlists = s.all + s.trash; x.tombstones = s.tombstones; return try! BackupData.parse(try! x.data()) }
        let m = BackupData.merged(pack(b), pack(a)); b.replaceAll(m.playlists, tombstones: m.tombstones)
        let n = BackupData.merged(pack(a), m); a.replaceAll(n.playlists, tombstones: n.tombstones)
    }

    func testEchecsEspaces() {
        let g = DownloadGuard(folder: dir()), h: Millis = 3_600_000
        g.noteFailure("a", now: 0)
        XCTAssertEqual(g.resting(now: h - 1), ["a"])
        XCTAssertEqual(g.resting(now: h), [], "une heure après : de nouveau essayé")
        for _ in 0..<9 { g.noteFailure("a", now: h) }
        XCTAssertEqual(g.resting(now: 24 * h), ["a"])
        XCTAssertEqual(g.resting(now: 25 * h), [], "une fois par jour au plus")
        g.noteFailure("a", now: 30 * h); g.noteDone("a", now: 30 * h)
        XCTAssertEqual(g.resting(now: 30 * h + 1), [], "réussi : oublié")
    }

    @MainActor func testPlaylistSupprimeeAilleursNeRevientPas() async throws {
        let a = PlaylistStore(folder: dir()), b = PlaylistStore(folder: dir())
        let (p, _) = a.saveImported(name: "Top", sourceKey: "yt:PL1", songs: [song("s1")]); sync(a, b)
        try await Task.sleep(nanoseconds: 20_000_000)
        a.delete(p.id)
        try await Task.sleep(nanoseconds: 20_000_000)
        b.saveImported(name: "Top", sourceKey: "yt:PL1", songs: [song("s1"), song("s2")], refresh: true)
        sync(b, a)
        XCTAssertFalse(a.all.contains { $0.name == "Top" }); XCTAssertFalse(b.all.contains { $0.name == "Top" })
    }

    @MainActor func testRestaurerAvecUneJumelle() {
        let a = PlaylistStore(folder: dir()), b = PlaylistStore(folder: dir())
        let (p1, _) = a.saveImported(name: "L", sourceKey: "yt:PL1", songs: [song("s1"), song("s2")]); a.delete(p1.id)
        let (p2, _) = a.saveImported(name: "L", sourceKey: "yt:PL1", songs: [song("s1"), song("s2")])
        a.remove(p2.id, ids: ["s2"]); sync(a, b)
        a.restoreDeleted(p1.id)
        XCTAssertEqual(Set(a.playlist(p2.id)!.entries.map(\.id)), ["s1", "s2"]); sync(a, b)
        XCTAssertEqual(Set(a.playlist(p2.id)!.entries.map(\.id)), ["s1", "s2"], "toujours là après une synchronisation")
    }

    @MainActor func testCorbeilleVideePrevient() {
        let a = PlaylistStore(folder: dir()); var n = 0
        let p = a.create("P"), q = a.create("Q"); a.delete(p.id); a.delete(q.id)
        a.onChange = { n += 1 }
        a.deleteForever(p.id); XCTAssertEqual(n, 1)
        a.emptyTrash(); XCTAssertEqual(n, 2)
    }

    @MainActor func testFavorisSuivis() {
        let d = dir(), a = PlaylistStore(folder: d)
        a.add(LocalPlaylist.favoritesID, [PlaylistEntry(song("x"))])
        XCTAssertTrue(a.isFavorite("x")); XCTAssertFalse(a.isFavorite("y"))
        Storage.flush()
        XCTAssertTrue(PlaylistStore(folder: d).isFavorite("x"), "relus à l'ouverture")
        a.remove(LocalPlaylist.favoritesID, ids: ["x"]); XCTAssertFalse(a.isFavorite("x"))
    }

    @MainActor func testEcoutesReunies() {
        let h = HistoryStore(folder: dir())
        for (i, id) in ["l1", "l2", "y1", "l1"].enumerated() { h.record(PlaylistEntry(song(id)), at: 1_700_000_000_000 + Int64(i) * 1000) }
        h.relink(["l1": "y1", "l2": "y2"])
        XCTAssertEqual(h.stats.mapValues(\.count), ["y1": 3, "y2": 1])
        XCTAssertEqual(h.listens.map(\.id).sorted(), ["y1", "y1", "y1", "y2"])
    }

    /// Effacé à l'ouverture comme copie, puis redemandé à la synchronisation : une boucle sans fin.
    func testCopieEffaceePasRedemandee() {
        func t(_ id: String, _ title: String, album: String = "") -> LocalTrack { LocalTrack(id: id, fileName: "\(id).m4a", title: title, artist: "A", album: album, durationSec: 200, sizeBytes: 3_000_000 + Int64(id.count)) }
        let mac = [t("aaaaaaaaaaa", "Titre (Live)"), t("bbbbbbbbbbbb", "Titre - Live")].map { TrackInfo($0) }
        var ipad = [t("aaaaaaaaaaa", "Titre (Live)")], known: [String: String] = [:], recus = 0
        for _ in 0..<5 {
            for x in SyncWants.wanted(scope: .all, mine: Set(ipad.map(\.id)), songs: SongIndex(tracks: ipad), theirs: mac.filter { known[$0.id] == nil }, playlists: []) {
                ipad.append(x.localTrack(fileName: "\(x.id).m4a", size: x.size)); recus += 1
            }
            let drop = DuplicateGroup.unusedCopies(ipad, used: [], playing: nil)
            known.merge(drop) { $1 }
            ipad.removeAll { drop[$0.id] != nil }
        }
        XCTAssertEqual(ipad.count, 1); XCTAssertEqual(recus, 1, "reçu une seule fois")
        XCTAssertTrue(DuplicateGroup.unusedCopies([t("a1", "Intro", album: "X"), t("b1", "Intro", album: "Y")], used: [], playing: nil).isEmpty)
        let trois = DuplicateGroup.unusedCopies([t("a1", "T"), t("b1", "T"), t("c1", "T")], used: [], playing: nil)
        XCTAssertEqual(trois.count, 2); XCTAssertTrue(trois.values.allSatisfy { trois[$0] == nil }, "toujours une copie gardée")
    }

    func testSuppressionsGardeesUnAn() {
        XCTAssertEqual(DeletedTrack.keepDays, 365)
        XCTAssertNotEqual(TextTools.titleKey("Prélude (Op. 28 No. 4)"), TextTools.titleKey("Prélude (Op. 28 No. 7)"))
    }

    func testRobotPasLimiteDAge() throws {
        func refus(_ r: String) throws -> InnerTube.Failure { .refusal(try JSON(data: Data(#"{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"\#(r)"}}"#.utf8))) }
        for r in ["Connectez-vous pour confirmer que vous n'êtes pas un robot", "Sign in to confirm you\u{2019}re not a bot"] {
            guard case .robot = try refus(r) else { return XCTFail(r) }
            XCTAssertFalse(YouTubeStreams.isAgeRestricted(try refus(r)))
        }
        XCTAssertTrue(YouTubeStreams.isAgeRestricted(try refus("Sign in to confirm your age")))
    }

    /// Un très gros historique (plus de 8 Mo) arrive dans un fichier, plus en mémoire.
    func testGrosHistorique() async throws {
        let mac = FakeHost(name: "Mac"), phone = FakeHost(name: "iPhone")
        let key = SyncProtocol.newKey()
        let sPhone = SyncService(host: phone, playable: ["m4a"]), sMac = SyncService(host: mac, playable: ["m4a"])
        try await sPhone.startServer()
        defer { sPhone.stopServer() }
        for _ in 0..<50 where sPhone.port == 0 { try await Task.sleep(nanoseconds: 50_000_000) }
        phone.peers = [Peer(id: mac.me.id, name: "Mac", platform: "macOS", key: key)]
        mac.data.listens = (0..<120_000).map { Listen(at: 1_700_000_000_000 + Int64($0) * 1000, id: "abcdefghijk", title: "Un titre de longueur moyenne", artist: "Un artiste connu", durationSec: 200) }
        XCTAssertGreaterThan(try mac.data.data().count, 8 << 20)
        _ = try await sMac.sync(with: Peer(id: phone.me.id, name: "iPhone", platform: "iOS", key: key, ip: "127.0.0.1", port: Int(sPhone.port)))
        XCTAssertEqual(phone.data.listens.count, 120_000)
    }

    static let good = """
    var _yt_player={};(function(g){var window=this;/* x */
    var U;U=function(a){this.u=a;this.p={}};U.prototype.set=function(k,v){this.p[k]=v};U.prototype.get=function(k){return this.p[k]};U.prototype.clone=function(){return this};
    U.prototype.go=function(){if(this.p.n)this.p.n=this.p.n.split("").reverse().join("")};
    var AP;AP=function(a,b,c){a=new U(a,!0);a.set("alr","yes");c&&(c=decodeURIComponent(c),a.set(b,encodeURIComponent(c.slice(3))));return a};
    var cfg={signatureTimestamp:20802001};
    })(_yt_player);
    """

    func session() -> URLSession { let c = URLSessionConfiguration.ephemeral; c.protocolClasses = [FauxYouTube.self]; return URLSession(configuration: c) }

    func testLecteurChargeUneSeuleFois() async throws {
        FauxYouTube.start(Self.good)
        let s = session(), f = dir()
        try await withThrowingTaskGroup(of: Void.self) { g in
            for _ in 0..<6 { g.addTask { _ = try await PlayerScript.load(cacheFolder: f, session: s) } }
            try await g.waitForAll()
        }
        _ = try await PlayerScript.load(cacheFolder: f, session: s)
        XCTAssertEqual(FauxYouTube.hits, ["base.js": 1, "/iframe_api": 1])
        FauxYouTube.start("var a=1;")
        for _ in 0..<5 { _ = try? await PlayerScript.load(cacheFolder: f, session: s, tv: true) }
        XCTAssertEqual(FauxYouTube.hits["base.js"], 1, "un lecteur illisible n'est pas retéléchargé à chaque titre")
    }
}

/// Aucun réseau : les requêtes sont servies ici.
final class FauxYouTube: URLProtocol {
    nonisolated(unsafe) static var hits: [String: Int] = [:]
    nonisolated(unsafe) static var js = ""
    static let lock = NSLock()
    static func start(_ code: String) { lock.withLock { hits = [:]; js = code } }
    override class func canInit(with r: URLRequest) -> Bool { true }
    override class func canonicalRequest(for r: URLRequest) -> URLRequest { r }
    override func startLoading() {
        let u = request.url!, base = u.path.contains("base.js")
        let code = Self.lock.withLock { Self.hits[base ? "base.js" : u.path, default: 0] += 1; return Self.js }
        let body = base ? code : #"var s='https:\/\/www.youtube.com\/s\/player\/abcdefgh\/www-widgetapi.vflset';"#
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: u, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
