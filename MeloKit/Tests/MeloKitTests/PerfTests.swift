import Foundation
import XCTest
@testable import MeloKit

/// Mesures sur une copie des vraies données (dossier donné par MELO_DATA : library.json, playlists.json,
/// morceaux-supprimes.json…) : `MELO_DATA=… swift test -c release --filter PerfTests`. Ignoré sans MELO_DATA.
@MainActor
final class PerfTests: XCTestCase {

    private func folder() throws -> URL {
        guard let p = ProcessInfo.processInfo.environment["MELO_DATA"] else { throw XCTSkip("MELO_DATA absent") }
        return URL(fileURLWithPath: p)
    }

    private func ms(_ label: String, _ f: () -> Void) {
        let t = Date()
        f()
        print(String(format: "PERF %@ : %.1f ms", label, Date().timeIntervalSince(t) * 1000))
    }

    func testRealData() throws {
        let src = try folder()
        // Copie de travail : les fichiers donnés ne sont jamais réécrits
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("melo-perf-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: work) }
        for f in ["library.json", "playlists.json", "history.json", "listens.tsv"] {
            try? FileManager.default.copyItem(at: src.appendingPathComponent(f), to: work.appendingPathComponent(f))
        }
        let music = work.appendingPathComponent("music")
        var lib: LocalLibrary!
        ms("chargement bibliothèque") { lib = LocalLibrary(dataFolder: work, musicFolder: music) }
        var store: PlaylistStore!
        ms("chargement playlists") { store = PlaylistStore(folder: work) }
        let deleted = (try? JSONDecoder().decode([DeletedTrack].self, from: Data(contentsOf: src.appendingPathComponent("morceaux-supprimes.json")))) ?? []
        print("PERF \(lib.tracks.count) morceaux, \(store.all.count) playlists, \(deleted.count) supprimés")

        ms("norm × 1000") { for t in lib.tracks.prefix(1000) { _ = TextTools.norm(t.title) } }
        ms("wasDeleted pour toute la bibliothèque") {
            var n = 0
            for t in lib.tracks where deleted.contains(where: { $0.covers(id: t.id, title: t.title, artist: t.artist, dur: t.durationSec, added: 0) }) { n += 1 }
            _ = n
        }
        var idx: DeletedIndex!
        ms("index des supprimés + vérification de la bibliothèque") {
            idx = DeletedIndex(deleted)
            for t in lib.tracks { _ = idx.covers(id: t.id, title: t.title, artist: t.artist, dur: t.durationSec, added: t.addedAt) }
        }
        // Même réponse que l'ancienne recherche, morceau par morceau (dates réelles, et date 0)
        for t in lib.tracks {
            for added in [t.addedAt, 0] {
                let old = deleted.contains { $0.covers(id: t.id, title: t.title, artist: t.artist, dur: t.durationSec, added: added) }
                XCTAssertEqual(old, idx.covers(id: t.id, title: t.title, artist: t.artist, dur: t.durationSec, added: added), t.title)
            }
        }
        ms("SongIndex bibliothèque") { _ = SongIndex(lib.tracks.map { ($0.title, $0.artist, $0.durationSec) }) }
        ms("enregistrement bibliothèque (add)") { if let t = lib.tracks.first { lib.add(t) } }
        ms("enregistrement playlists") { store.add(store.favorites.id, []) }
        ms("albums (regroupement)") {
            _ = Dictionary(grouping: lib.displayTracks.filter { !$0.album.isEmpty }) { TextTools.norm($0.album) + "|" + TextTools.norm(TextTools.mainArtist($0.artist)) }
        }
        ms("songIndex (2e fois, en cache)") { _ = lib.songIndex; _ = lib.songIndex }
        ms("tri par titre") { _ = lib.displayTracks.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending } }
    }
}

final class DeletedIndexTests: XCTestCase {
    func testSameAnswersAsCovers() {
        let list = [
            DeletedTrack(id: "a", title: "Song (Remastered)", artist: "Band", dur: 200, at: 1000),
            DeletedTrack(id: "a", title: "", artist: "", dur: 0, at: 500),
            DeletedTrack(id: "b", title: "Other", artist: "Él", dur: 0, at: 2000),
            DeletedTrack(id: "c", title: "", artist: "X", dur: 100, at: 3000),
        ]
        let idx = DeletedIndex(list)
        let probes: [(String, String, String, Int, Millis)] = [
            ("a", "", "", 0, 999), ("a", "", "", 0, 1000), ("z", "song", "band", 202, 10), ("z", "Song", "Band", 205, 10),
            ("z", "song", "band", 0, 10), ("z", "other", "el", 50, 1999), ("z", "other", "el", 50, 2000), ("c", "", "", 0, 2999),
            ("c", "x", "x", 100, 3000), ("", "", "X", 100, 0), ("z", "SONG!", "band", 199, 999),
        ]
        for (id, t, a, d, added) in probes {
            let old = list.contains { $0.covers(id: id, title: t, artist: a, dur: d, added: added) }
            XCTAssertEqual(old, idx.covers(id: id, title: t, artist: a, dur: d, added: added), "\(id) \(t) \(a) \(d) \(added)")
        }
        XCTAssertFalse(DeletedIndex([]).covers(id: "a", title: "a", artist: "a", dur: 0, added: 0))
    }

    func testNormCacheGivesSameResult() {
        for s in ["Été (Live)", "Ｆｕｌｌ ｗｉｄｔｈ", "A — B [Clip]", "", "  x  "] {
            XCTAssertEqual(TextTools.norm(s), TextTools.norm(s))
        }
        XCTAssertEqual(TextTools.norm("Été (Live) !"), "ete")
    }
}
