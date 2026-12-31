import Network
import XCTest
@testable import MeloKit

/// Les pannes trouvées en cherchant l'origine des 62 doublons de l'iPad : chacune a son test.
@MainActor
final class AuditTests: XCTestCase {

    private func folder() -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("melo-audit-\(UUID().uuidString)")
        try! FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: d) }
        return d
    }
    private func t(_ id: String, _ title: String, _ artist: String = "A", dur: Int = 200, size: Int64 = 3_000_000, file: String? = nil) -> LocalTrack {
        LocalTrack(id: id, fileName: file ?? "\(id.replacingOccurrences(of: ":", with: "")).m4a", title: title, artist: artist, durationSec: dur, sizeBytes: size, addedAt: 10)
    }
    private func e(_ id: String, at: Millis = 10) -> PlaylistEntry { PlaylistEntry(id: id, title: "Titre", artist: "A", durationSec: 200, addedAt: at) }

    // MARK: Reconnaître un morceau

    func testVersionsAreNotTheSameSong() {
        XCTAssertEqual(TextTools.version("Titre (Live at Wembley)"), "live")
        XCTAssertEqual(TextTools.version("Titre (2011 Remaster) [Official Video]"), "")
        XCTAssertEqual(TextTools.version("Titre （Instrumental）"), "instrumental")
        XCTAssertEqual(TextTools.version("Deliver Us (From \"Alive\")"), "")
        XCTAssertNotEqual(TextTools.version("Suite (Part 1)"), TextTools.version("Suite (Pt. 2)"))
        let idx = SongIndex([("Titre", "A", 200)])
        XCTAssertTrue(idx.has(title: "Titre (2011 Remaster)", artist: "A", dur: 201))
        XCTAssertFalse(idx.has(title: "Titre (Instrumental)", artist: "A", dur: 200))
        XCTAssertTrue(idx.has(title: "Titre", artist: "A, Orchestre B", dur: 200))
        XCTAssertFalse(idx.has(title: "Titre", artist: "Autre", dur: 200))
        // Titre fait seulement de parenthèses : pas confondu avec un autre
        XCTAssertFalse(SongIndex([("(Un)", "A", 200)]).has(title: "(Deux)", artist: "A", dur: 200))
    }

    func testSameFileUnderOtherNames() {
        let idx = SongIndex(tracks: [t("local:1", "Shizuku", "Miwako", dur: 258, size: 4_315_857)])
        XCTAssertTrue(idx.has(TrackInfo(t("yt", "しずく - Shizuku", "Miwako Okuda", dur: 258, size: 4_315_857))))
        XCTAssertFalse(idx.has(TrackInfo(t("yt", "しずく - Shizuku", "Miwako Okuda", dur: 258, size: 4_315_858))))
        XCTAssertFalse(idx.has(TrackInfo(t("yt", "しずく - Shizuku", "Miwako Okuda", dur: 270, size: 4_315_857))))
        // MP3 à débit constant : même taille ne veut rien dire
        let mp3 = SongIndex(tracks: [t("local:1", "Un", dur: 258, size: 4_315_857, file: "a.mp3")])
        XCTAssertFalse(mp3.has(TrackInfo(t("yt", "Deux", "B", dur: 258, size: 4_315_857, file: "b.mp3"))))
    }

    /// Le Mac avait le même titre en 3 exemplaires : l'iPad les prenait tous les trois.
    func testOnlyOneCopyIsTaken() {
        let theirs = [t("local:1", "Boléro", "André Rieu, Johann Strauss Orchestra", size: 5_000_000), t("yt", "Boléro", "André Rieu", size: 5_000_000),
                      t("local:2", "Boléro", "André Rieu", size: 5_100_000), t("autre", "Boléro (Live)", "André Rieu")].map { TrackInfo($0) }
        XCTAssertEqual(SyncWants.wanted(scope: .all, mine: [], theirs: theirs, playlists: []).map(\.id), ["yt", "autre"])
        let pl = [LocalPlaylist(id: "p", name: "p", entries: [e("local:2")])]
        XCTAssertEqual(SyncWants.wanted(scope: .all, mine: [], theirs: theirs, playlists: pl).map(\.id), ["local:2", "autre"])
    }

    func testLostTracksIgnoreCopyNumberAndUseSize() {
        let mine = [t("local:1", "x", "", dur: 100, size: 1_000_001, file: "A - Été (3).m4a"), t("local:2", "Slumber", "Y", dur: 16, size: 522_982, file: "z.m4a")]
        let theirs = [t("a", "Été", dur: 101, size: 9, file: "A - E\u{301}te\u{301}.m4a"), t("b", "まどろみ - Slumber", "Y", dur: 16, size: 522_982, file: "q.m4a")].map { TrackInfo($0) }
        XCTAssertEqual(LostTracks.match(mine: mine, theirs: theirs).mapValues(\.id), ["local:1": "a", "local:2": "b"])
    }

    func testDuplicatesNeverSuggestAnotherVersion() {
        let g = DuplicateGroup.find([t("a", "Titre", size: 5), t("b", "Titre (Instrumental)", size: 6), t("c", "Titre", size: 7)])
        XCTAssertEqual(g.count, 1)
        XCTAssertEqual(g[0].suggested, ["a"])
        XCTAssertTrue(g[0].versions)
        // Le même fichier sous deux noms, celui qui a son lien YouTube est gardé
        let h = DuplicateGroup.find([t("local:1", "Shizuku", size: 4_315_857), t("yt", "しずく - Shizuku", "B", size: 4_315_857)])
        XCTAssertEqual(h.count, 1)
        XCTAssertEqual(h[0].suggested, ["local:1"])
    }

    func testDeletedCopyIsOnlyRemovedWhenAnotherRemains() {
        let idx = DeletedIndex([DeletedTrack(id: "b", title: "", artist: "", dur: 200, at: 100), DeletedTrack(id: "c", title: "Titre", artist: "A", dur: 200, at: 100)])
        XCTAssertTrue(idx.onlyAsCopy(id: "b", title: "Autre", artist: "A", dur: 200, added: 10))
        XCTAssertFalse(idx.onlyAsCopy(id: "b", title: "Titre", artist: "A", dur: 200, added: 10))
        XCTAssertFalse(idx.onlyAsCopy(id: "c", title: "Titre", artist: "A", dur: 200, added: 10))
        XCTAssertFalse(idx.covers(id: "x", title: "Titre (Instrumental)", artist: "A", dur: 200, added: 10))
    }

    // MARK: Playlists

    /// Un identifiant remplacé ici ne revient pas de l'autre appareil à côté du nouveau.
    func testReplacedIDDoesNotComeBack() {
        for swap in [false, true] {
            let s = PlaylistStore(folder: folder())
            let p = s.create("Rock", entries: [e("x"), e("vieux"), e("y")])
            let other = s.all, order = s.all.map(\.id)
            if swap { s.swap(p.id, ["vieux": e("neuf")]) } else { s.relink("vieux", to: "neuf") }
            if !swap { XCTAssertEqual(s.all.map(\.id), order) }
            for m in [Merge.playlists(local: s.all, localTombs: [:], remote: other, remoteTombs: [:]), Merge.playlists(local: other, localTombs: [:], remote: s.all, remoteTombs: [:])] {
                XCTAssertEqual(m.playlists.first { $0.id == p.id }?.entries.map(\.id), ["x", "neuf", "y"])
            }
            XCTAssertTrue(s.removedByTrack().isEmpty)
            // Remis exprès ensuite : il revient
            s.add(p.id, [e("vieux")])
            XCTAssertEqual(s.playlist(p.id)?.entries.map(\.id), ["x", "neuf", "y", "vieux"])
        }
    }

    func testMergeWithoutChangeWritesAndNotifiesNothing() throws {
        let dir = folder()
        let s = PlaylistStore(folder: dir), h = HistoryStore(folder: dir)
        let lib = LocalLibrary(dataFolder: dir, musicFolder: dir.appendingPathComponent("m"))
        s.create("Rock", entries: [e("x")]); h.record(e("x"), at: 5_000); lib.setEdit("a.m4a", TrackEdit(title: "T"))
        Storage.flush()
        var calls = 0
        s.onChange = { calls += 1 }; h.onChange = { calls += 1 }; lib.onChange = { calls += 1 }
        let files = ["playlists.json", "history.json", "listens.tsv", "track_edits.json"].map { dir.appendingPathComponent($0) }
        func dates() -> [Date?] { files.map { (try? FileManager.default.attributesOfItem(atPath: $0.path)[.modificationDate]) as? Date } }
        let before = dates()
        XCTAssertFalse(before.contains(nil))
        XCTAssertFalse(s.replaceAll(s.all + s.trash, tombstones: s.tombstones))
        h.merge(stats: Array(h.stats.values), listens: h.listens)
        lib.replaceEdits(lib.edits)
        Storage.flush()
        XCTAssertEqual(dates(), before)
        // Et une vraie nouveauté est gardée, sans relancer de synchronisation
        XCTAssertTrue(s.replaceAll(s.all + [LocalPlaylist(id: "n", name: "Neuve")], tombstones: [:]))
        XCTAssertEqual(calls, 0)
        Storage.flush()
        XCTAssertNotNil(PlaylistStore(folder: dir).playlist("n"))
    }

    func testRestoredPlaylistSurvivesTombstoneAndRestoreWins() {
        let s = PlaylistStore(folder: folder())
        let p = s.create("Rock", entries: [e("x"), e("y")])
        let backup = PlaylistCodec.encode(s.all)
        s.remove(p.id, ids: ["y"]); s.add(p.id, [e("z")])
        let other = s.all
        s.delete(p.id); s.emptyTrash()
        let tombs = s.tombstones
        XCTAssertNotNil(tombs[p.id])
        s.importReplacing(backup)
        let m = Merge.playlists(local: other, localTombs: tombs, remote: s.all, remoteTombs: s.tombstones)
        XCTAssertEqual(m.playlists.first { $0.id == p.id }?.entries.map(\.id).prefix(2), ["x", "y"])
        s.replaceAll(m.playlists, tombstones: m.tombstones)
        XCTAssertNotNil(s.all.first { $0.id == p.id })
        // Playlist encore là, restaurée : ce qui n'est pas dans la sauvegarde ne revient pas
        let s2 = PlaylistStore(folder: folder())
        s2.replaceAll(other, tombstones: [:])
        s2.importReplacing(backup)
        let m2 = Merge.playlists(local: s2.all, localTombs: [:], remote: other, remoteTombs: [:])
        XCTAssertEqual(m2.playlists.first { $0.id == p.id }?.entries.map(\.id), ["x", "y"])
    }

    func testExpiredTrashLeavesATombstone() {
        let s = PlaylistStore(folder: folder())
        var p = LocalPlaylist(id: "p", name: "Vieille", updatedAt: 1000); p.deletedAt = 1000
        s.replaceAll([p], tombstones: [:])
        XCTAssertNil(s.playlist("p"))
        XCTAssertEqual(s.tombstones["p"], 1000)
    }

    // MARK: Fichiers illisibles

    func testUnreadableFilesAreNeverOverwritten() throws {
        let dir = folder(), music = dir.appendingPathComponent("m")
        let lib = LocalLibrary(dataFolder: dir, musicFolder: music)
        lib.add(t("yt", "Titre")); lib.update("yt") { $0.year = 2000 }
        let s = PlaylistStore(folder: dir); s.create("Rock")
        let h = HistoryStore(folder: dir); h.record(e("x"))
        Storage.flush()
        let names = ["library.json", "playlists.json", "history.json"]
        // Comme avant le premier déverrouillage de l'iPhone : le fichier est là, mais refusé
        for n in names { try FileManager.default.setAttributes([.posixPermissions: 0], ofItemAtPath: dir.appendingPathComponent(n).path) }
        let lib2 = LocalLibrary(dataFolder: dir, musicFolder: music), s2 = PlaylistStore(folder: dir), h2 = HistoryStore(folder: dir)
        XCTAssertTrue(lib2.unreadable && s2.unreadable && h2.unreadable)
        XCTAssertNil(lib2.listing())
        s2.create("Vide"); h2.record(e("z")); lib2.add(t("n", "Neuf"))
        Storage.flush()
        for n in names { try FileManager.default.setAttributes([.posixPermissions: 0o644], ofItemAtPath: dir.appendingPathComponent(n).path) }
        lib2.load(); s2.load(); h2.load()
        XCTAssertEqual(lib2.tracks.map(\.id), ["yt"])
        XCTAssertEqual(s2.all.map(\.name), ["Favoris", "Rock"])
        XCTAssertEqual(h2.listens.map(\.id), ["x"])
    }

    func testOneDamagedTrackDoesNotLoseTheList() throws {
        let dir = folder()
        let json = #"[{"id":"a","fileName":"a.m4a","title":"A","artist":"X"},{"fileName":"b.m4a"},{"id":"c","fileName":"c.m4a","title":"C","artist":"X","year":"mille","durationSec":12}]"#
        try Data(json.utf8).write(to: dir.appendingPathComponent("library.json"))
        let lib = LocalLibrary(dataFolder: dir, musicFolder: dir.appendingPathComponent("m"))
        XCTAssertEqual(lib.tracks.map(\.id), ["a", "c"])
        XCTAssertEqual(lib.tracks[1].durationSec, 12)
        // Fichier complètement abîmé : gardé de côté
        try Data("{".utf8).write(to: dir.appendingPathComponent("playlists.json"))
        let s = PlaylistStore(folder: dir)
        XCTAssertFalse(s.unreadable)
        XCTAssertTrue(FileManager.default.fileExists(atPath: dir.appendingPathComponent("playlists.json.illisible").path))
    }

    func testRenamedFileKeepsItsIdentity() throws {
        let dir = folder(), music = dir.appendingPathComponent("m")
        let lib = LocalLibrary(dataFolder: dir, musicFolder: music)
        for (n, size) in [("Ancien.m4a", 1234), ("b.m4a", 50), ("c.m4a", 50)] { try Data(repeating: 1, count: size).write(to: music.appendingPathComponent(n)) }
        lib.add(t("yt", "Titre", size: 1234, file: "Ancien.m4a")); lib.add(t("b", "B", size: 50, file: "b.m4a")); lib.add(t("c", "C", size: 50, file: "c.m4a"))
        lib.setEdit("Ancien.m4a", TrackEdit(title: "Corrigé"))
        try FileManager.default.moveItem(at: music.appendingPathComponent("Ancien.m4a"), to: music.appendingPathComponent("Été.m4a"))
        // Deux fichiers de même taille renommés : impossible de savoir lequel est lequel, on ne devine pas
        try FileManager.default.moveItem(at: music.appendingPathComponent("b.m4a"), to: music.appendingPathComponent("b2.m4a"))
        try FileManager.default.moveItem(at: music.appendingPathComponent("c.m4a"), to: music.appendingPathComponent("c2.m4a"))
        let l = try XCTUnwrap(lib.listing())
        XCTAssertEqual(l.unknown.count, 3); XCTAssertEqual(l.missing.count, 3)
        XCTAssertEqual(lib.followRenamed(unknown: l.unknown, missing: l.missing).map(\.lastPathComponent), ["Été.m4a"])
        XCTAssertEqual(lib.track("yt")?.fileName, "Été.m4a")
        XCTAssertEqual(lib.track("yt").map(lib.display)?.title, "Corrigé")
    }

    // MARK: Historique et corrections

    /// Fichier relié à YouTube sur un appareil et pas sur l'autre : les écoutes ne comptent pas double.
    func testRelinkedListensAreNotCountedTwice() {
        let l = (1...3).map { Listen(at: Millis($0 * 1000), id: "local:1", title: "Titre", artist: "A", durationSec: 200) }
        let old = [PlayStat(entry: e("local:1"), count: 3, firstPlayed: 1000, lastPlayed: 3000)]
        let new = [PlayStat(entry: e("yt"), count: 3, firstPlayed: 1000, lastPlayed: 3000)]
        let l2 = l.map { var x = $0; x.id = "yt"; return x }
        for (a, la, b, lb) in [(old, l, new, l2), (new, l2, old, l)] {
            let r = Merge.history(local: a, localListens: la, remote: b, remoteListens: lb)
            XCTAssertEqual(r.listens.map(\.id), ["yt", "yt", "yt"])
            XCTAssertEqual(r.stats.map(\.count), [3])
            // Et l'état déjà abîmé (les deux à la fois) se répare
            let twice = Merge.history(local: a + b, localListens: la + lb, remote: b, remoteListens: lb)
            XCTAssertEqual(twice.stats.map(\.count), [3]); XCTAssertEqual(twice.listens.count, 3)
        }
        // Deux morceaux différents au même instant (deux appareils) : les deux restent
        let two = Merge.history(local: [], localListens: [Listen(at: 5, id: "a", title: "Un", artist: "", durationSec: 1)],
                                remote: [], remoteListens: [Listen(at: 5, id: "b", title: "Deux", artist: "", durationSec: 1)])
        XCTAssertEqual(two.listens.count, 2)
        // Deux identifiants YouTube : celui dont le fichier existe
        let k = Merge.history(local: [], localListens: [l2[0]], remote: [], remoteListens: [Listen(at: 1000, id: "aa", title: "Titre", artist: "A", durationSec: 200)], known: ["yt"])
        XCTAssertEqual(k.listens.map(\.id), ["yt"])
    }

    func testClearedHistoryDoesNotComeBack() throws {
        let now = nowMillis(), d1 = folder(), d2 = folder()
        let a = HistoryStore(folder: d1), b = HistoryStore(folder: d2)
        for s in [a, b] { s.record(e("x"), at: now - 7_200_000); s.record(e("x"), at: now - 1000); s.record(e("y"), at: now - 500) }
        func sync() throws {
            var x = BackupData(), y = BackupData()
            x.stats = Array(a.stats.values); x.listens = a.listens; x.historyCleared = a.cleared
            y.stats = Array(b.stats.values); y.listens = b.listens; y.historyCleared = b.cleared
            let m = try BackupData.parse(try BackupData.merged(x, y).data())
            for s in [a, b] { s.merge(stats: m.stats, listens: m.listens, cleared: m.historyCleared) }
        }
        a.clear(since: now - 3_600_000)
        for _ in 0..<3 { try sync() }
        for s in [a, b] { XCTAssertEqual(s.listens.map(\.id), ["x"]); XCTAssertEqual(s.stats["x"]?.count, 1); XCTAssertNil(s.stats["y"]) }
        b.record(e("y"), at: nowMillis() + 5)
        try sync()
        XCTAssertEqual(a.listens.count, 2)
        // Tout effacer, sur les deux
        a.clear(); try sync()
        XCTAssertTrue(b.listens.allSatisfy { $0.at > now }); XCTAssertNil(b.stats["x"])
        // Import d'une sauvegarde : les écoutes effacées reviennent, et restent
        a.undoCleared()
        a.merge(stats: [PlayStat(entry: e("x"), count: 1, firstPlayed: now - 1000, lastPlayed: now - 1000)], listens: [Listen(at: now - 1000, id: "x", title: "Titre", artist: "A", durationSec: 200)])
        try sync(); try sync()
        XCTAssertEqual(b.stats["x"]?.count, 1)
        Storage.flush()
        XCTAssertEqual(HistoryStore(folder: d1).cleared, a.cleared)
        XCTAssertEqual(HistoryStore(folder: d1).listens, a.listens)
    }

    func testResetEditIsSent() {
        let dir = folder()
        let lib = LocalLibrary(dataFolder: dir, musicFolder: dir.appendingPathComponent("m"))
        lib.setEdit("a.m4a", TrackEdit(title: "Corrigé"))
        var other = lib.edits; other["a.m4a"]!.at -= 10
        lib.resetEdit("a.m4a")
        XCTAssertFalse(lib.isEdited("a.m4a"))
        let m = Merge.edits(other, EditsCodec.decode(EditsCodec.encode(lib.edits)))
        XCTAssertEqual(m["a.m4a"]?.isEmpty, true)
    }

    // MARK: Serveur

    private func send(_ port: UInt16, _ text: String) async -> String {
        await withCheckedContinuation { done in
            let c = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!, using: .tcp)
            c.start(queue: .global())
            c.send(content: Data(text.utf8), completion: .contentProcessed { _ in
                c.receive(minimumIncompleteLength: 1, maximumLength: 4096) { d, _, _, _ in
                    done.resume(returning: String(decoding: d ?? Data(), as: UTF8.self)); c.cancel()
                }
            })
        }
    }

    func testServerRefusesBadLengthsAndUnsignedBigBodies() async throws {
        let host = FakeHost(name: "Mac")
        let s = SyncService(host: host, playable: ["m4a"])
        try await s.startServer()
        for _ in 0..<50 where s.port == 0 { try await Task.sleep(nanoseconds: 50_000_000) }
        let port = s.port
        let bad = await send(port, "POST /v1/etat HTTP/1.1\r\nContent-Length: -5\r\n\r\nabc")
        XCTAssertTrue(bad.hasPrefix("HTTP/1.1 400"), bad)
        let huge = await send(port, "PUT /v1/morceaux/a HTTP/1.1\r\nContent-Length: 99999999999\r\n\r\nabc")
        XCTAssertTrue(huge.hasPrefix("HTTP/1.1 413"), huge)
        // 100 Mo annoncés par un inconnu : refusé sans attendre le corps
        let unsigned = await send(port, "PUT /v1/morceaux/a HTTP/1.1\r\nContent-Length: 100000000\r\nX-Melo-Device: inconnu\r\n\r\nabc")
        XCTAssertTrue(unsigned.hasPrefix("HTTP/1.1 401"), unsigned)
        s.stopServer()
    }

    /// Retour dans l'appli : le serveur reprend le même port, celui que les autres appareils connaissent.
    func testServerKeepsItsPort() async throws {
        let host = FakeHost(name: "Mac")
        let s = SyncService(host: host, playable: ["m4a"])
        let wanted = UInt16.random(in: 50_000...59_000)
        for _ in 0..<5 {
            try await s.startServer(port: wanted)
            for _ in 0..<60 where s.port == 0 { try await Task.sleep(nanoseconds: 50_000_000) }
            XCTAssertEqual(s.port, wanted)
            let r = await send(wanted, "GET /v1/etat HTTP/1.1\r\n\r\n")
            XCTAssertTrue(r.hasPrefix("HTTP/1.1 401"), r)
            s.stopServer()
        }
    }

    func testIncompleteManifestIsStillRead() throws {
        let l = try TrackInfo.decodeList(Data(#"[{"id":"a","name":"a.m4a"},{"name":"x"},{"id":"b","name":"b.opus","dur":3,"title":"B"}]"#.utf8))
        XCTAssertEqual(l.map(\.id), ["a", "b"]); XCTAssertEqual(l[0].ext, "m4a")
    }

    func testLongJapaneseNameFitsInAFile() throws {
        let s = Song(id: "a", title: String(repeating: "しずく", count: 60), artist: "歌手")
        let n = s.fileName(extension: "m4a")
        XCTAssertLessThan(n.utf8.count, 230)
        XCTAssertNoThrow(try Data([1]).write(to: folder().appendingPathComponent(n)))
    }

    func testFreeNameNeverReusesAName() throws {
        let dir = folder(), lib = LocalLibrary(dataFolder: dir, musicFolder: dir.appendingPathComponent("m"))
        XCTAssertEqual(lib.freeName(stem: "Été", ext: "m4a"), "Été.m4a")
        try Data([1]).write(to: lib.musicFolder.appendingPathComponent("Été.m4a"))
        XCTAssertEqual(lib.freeName(stem: "Été", ext: "m4a"), "Été (2).m4a")
        lib.add(LocalTrack(id: "x", fileName: "Été (2).m4a", title: "Été", artist: ""))
        XCTAssertEqual(lib.freeName(stem: "été", ext: "m4a"), "été (3).m4a")
    }

    func testLocalFileFindsItsYouTubeIDAgain() {
        func t(_ id: String, _ name: String, _ d: Int) -> LocalTrack { LocalTrack(id: id, fileName: name, title: "Été", artist: "Zaz", durationSec: d, addedAt: 5) }
        let mine = [t("local:2", "Zaz - Été (2).m4a", 200), t("local:1", "Zaz - Été.m4a", 200), t("local:3", "Zaz - Été (3).m4a", 260)]
        let want = PlaylistEntry(id: "yt", title: "Été", artist: "Zaz", durationSec: 201)
        XCTAssertEqual(LostTracks.match(mine: mine, entries: [want], taken: []).mapValues(\.id), ["local:1": "yt"])
        XCTAssertTrue(LostTracks.match(mine: mine, entries: [want], taken: ["yt"]).isEmpty)
        XCTAssertTrue(LostTracks.match(mine: [mine[2]], entries: [want], taken: []).isEmpty)
    }

    func testSourceKeyIgnoresShareCode() {
        let a = PlaylistImport.sourceKey("https://open.spotify.com/intl-fr/playlist/37i9dQ?si=abc")
        XCTAssertEqual(a, "https://open.spotify.com/playlist/37i9dQ")
        XCTAssertEqual(a, PlaylistImport.sourceKey(" https://open.spotify.com/playlist/37i9dQ/?si=xyz#x "))
        XCTAssertEqual(PlaylistImport.sourceKey("https://music.apple.com/fr/album/x/12?i=34&uo=4"), "https://music.apple.com/fr/album/x/12?i=34")
        XCTAssertEqual(PlaylistImport.sourceKey("texte:1"), "texte:1")
    }
}
