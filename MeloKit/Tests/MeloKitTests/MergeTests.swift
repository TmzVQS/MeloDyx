import XCTest
@testable import MeloKit

final class MergeTests: XCTestCase {

    func entry(_ id: String, at: Millis = 0) -> PlaylistEntry { PlaylistEntry(id: id, title: id, artist: "A", addedAt: at) }

    func testDisjointAdditionsAreKept() {
        var a = LocalPlaylist(id: "p", name: "Rock", entries: [entry("1", at: 10), entry("2", at: 20)], updatedAt: 20)
        var b = a
        a.entries.append(entry("3", at: 30)); a.updatedAt = 30
        b.entries.append(entry("4", at: 40)); b.updatedAt = 40
        let m = Merge.playlist(a, b)
        XCTAssertEqual(m.entries.map(\.id), ["1", "2", "4", "3"])
    }

    func testRemovalWinsOverOlderAdd() {
        let base = LocalPlaylist(id: "p", name: "Rock", entries: [entry("1", at: 10), entry("2", at: 10)], updatedAt: 10)
        var a = base
        a.entries.removeAll { $0.id == "2" }; a.removed = ["2"]; a.removedAt = ["2": 50]; a.updatedAt = 50
        let m = Merge.playlist(a, base)
        XCTAssertEqual(m.entries.map(\.id), ["1"])
        XCTAssertEqual(m.removed, ["2"])
    }

    func testReAddAfterRemovalWins() {
        let base = LocalPlaylist(id: "p", name: "Rock", entries: [entry("1", at: 10)], updatedAt: 10)
        var a = base
        a.entries = []; a.removed = ["1"]; a.removedAt = ["1": 50]; a.updatedAt = 50
        var b = base
        b.entries = [entry("1", at: 60)]; b.updatedAt = 60
        XCTAssertEqual(Merge.playlist(a, b).entries.map(\.id), ["1"])
        XCTAssertEqual(Merge.playlist(b, a).entries.map(\.id), ["1"])
    }

    func testOldAndroidRemovalWithoutDates() {
        // Android 1.4 : pas de date d'ajout ni de retrait
        let old = LocalPlaylist(id: "p", name: "Rock", entries: [entry("1"), entry("2")], updatedAt: 10)
        var android = old
        android.entries = [entry("1")]; android.removed = ["2"]; android.updatedAt = 20
        XCTAssertEqual(Merge.playlist(old, android).entries.map(\.id), ["1"])
    }

    func testRenameNewestWinsAndTombstone() {
        var a = LocalPlaylist(id: "p", name: "Ancien", updatedAt: 10)
        var b = a; b.name = "Nouveau"; b.updatedAt = 20
        XCTAssertEqual(Merge.playlist(a, b).name, "Nouveau")
        a.updatedAt = 5
        let r = Merge.playlists(local: [a], localTombs: [:], remote: [b, LocalPlaylist(id: "gone", name: "x", updatedAt: 3)],
                                remoteTombs: ["gone": 4])
        XCTAssertEqual(r.playlists.map(\.id), ["p"])
        XCTAssertEqual(r.tombstones["gone"], 4)
    }

    func testHistoryUnionCountsEachListenOnce() {
        let e = PlaylistEntry(id: "x", title: "T", artist: "A")
        let shared = Listen(at: 100, id: "x", title: "T", artist: "A", durationSec: 200)
        let phone = Listen(at: 200, id: "x", title: "T", artist: "A", durationSec: 200)
        let iphone = Listen(at: 300, id: "x", title: "T", artist: "A", durationSec: 200)
        let r = Merge.history(local: [PlayStat(entry: e, count: 2, firstPlayed: 100, lastPlayed: 200)], localListens: [shared, phone],
                              remote: [PlayStat(entry: e, count: 2, firstPlayed: 100, lastPlayed: 300)], remoteListens: [shared, iphone])
        XCTAssertEqual(r.listens.count, 3)
        XCTAssertEqual(r.stats.first?.count, 3)
        XCTAssertEqual(r.stats.first?.lastPlayed, 300)
    }

    func testBackupRoundTripAndAndroidCompat() throws {
        // Morceau d'une vraie sauvegarde Android (format 1.4)
        let android = """
        {"format":"melodyx-backup","version":1,"created":1765000000000,"prefs":{"format":"OPUS","crossfade":0},
         "playlists":[{"id":"favorites","name":"Favoris","source":"","updated":5,"removed":[],"folder":"","autoSync":false,
           "autoDownload":false,"lastSync":0,"deletedAt":0,"removedEntries":[],"entries":[{"id":"abc","title":"T","artist":"A","dur":200,"thumb":""}]},
          {"id":"u1","name":"Rock","source":"","updated":6,"removed":["zzz"],"folder":"Dossier","smart":{"artist":"","album":"","title":"",
           "fav":true,"minPlays":2,"addedDays":0,"notPlayedDays":0,"yearFrom":0,"yearTo":0,"format":"","sort":"MOST_PLAYED","limit":10},
           "autoSync":false,"autoDownload":false,"lastSync":0,"deletedAt":0,"removedEntries":[],"entries":[]}],
         "history":[{"id":"abc","title":"T","artist":"A","dur":200,"thumb":"","n":3,"first":1,"last":9}],
         "listens":[[1765000000000,"abc","T","A",200]],
         "edits":{"A - T.opus":{"title":"Titre corrigé","year":1999}},
         "downloads":[{"id":"abc","name":"A - T.opus"}],"playlistCovers":{},"trackCovers":{}}
        """
        let b = try BackupData.parse(Data(android.utf8))
        XCTAssertEqual(b.playlists.count, 2)
        XCTAssertEqual(b.playlists[1].smart?.sort, .MOST_PLAYED)
        XCTAssertEqual(b.playlists[1].folder, "Dossier")
        XCTAssertEqual(b.stats.first?.count, 3)
        XCTAssertEqual(b.listens.count, 1)
        XCTAssertEqual(b.edits["A - T.opus"]?.title, "Titre corrigé")
        XCTAssertEqual(b.downloads.first?.name, "A - T.opus")

        let again = try BackupData.parse(try b.data())
        XCTAssertEqual(again.playlists, b.playlists)
        XCTAssertEqual(again.listens, b.listens)

        var iphone = BackupData()
        iphone.listens = [Listen(at: 1765000100000, id: "def", title: "U", artist: "B", durationSec: 100)]
        let m = BackupData.merged(b, iphone)
        XCTAssertEqual(m.listens.count, 2)
        XCTAssertEqual(m.playlists.count, 2)
    }
}

final class DeletedTracksTests: XCTestCase {
    func testMergeExpiryAndCover() throws {
        let now = nowMillis()
        let d = { (id: String, at: Millis) in DeletedTrack(id: id, title: "Sh-Boom", artist: "The Chords", dur: 147, at: at) }
        let m = DeletedTrack.merge([d("a", now - 10), d("b", now - (DeletedTrack.keepDays + 1) * 86_400_000)], [d("a", now)], now: now)
        XCTAssertEqual(m.count, 1)
        XCTAssertEqual(m[0].at, now)
        XCTAssertTrue(m[0].covers(id: "x", title: "Sh-Boom (Remastered)", artist: "the chords", dur: 149, added: now - 1000))
        XCTAssertFalse(m[0].covers(id: "x", title: "Sh-Boom", artist: "The Chords", dur: 147, added: now + 1000))
        var b = BackupData(); b.deletedTracks = m
        XCTAssertEqual(try BackupData.parse(try b.data()).deletedTracks, m)
        // Format écrit par l'ordinateur (Rust)
        let rust = #"{"format":"melodyx-backup","version":1,"created":1,"deletedTracks":[{"id":"z","title":"T","artist":"A","dur":10,"at":5}]}"#
        XCTAssertEqual(try BackupData.parse(Data(rust.utf8)).deletedTracks.first?.id, "z")
    }

    func testOtherVersion() {
        func same(_ t: String, _ a: String, _ u: String, _ b: String) -> Bool {
            let n = TextTools.norm
            return TextTools.otherVersion(title: n(t), artist: n(a), title: n(u), artist: n(b))
        }
        XCTAssertTrue(same("No Milk Today", "Herman's Hermits", "No Milk Today", "Herman' s Hermits, Graham Gouldman"))
        XCTAssertTrue(same("Rockin' Robin (2022 Remastered)", "Bobby Day", "Rockin' Robin", "Bobby Day"))
        XCTAssertTrue(same("Fiesta", "The Pogues", "Fiesta (with Joe Strummer) [Live]", "The Pogues, Joe Strummer"))
        XCTAssertFalse(same("Africa", "Rose Laurens", "Africa", "Toto"))
        XCTAssertFalse(same("Moskau", "", "Moskau", "Dschinghis Khan"))
    }

    func testDuplicateGroups() {
        func t(_ id: String, _ title: String, _ dur: Int, _ size: Int64, _ artist: String = "Toto") -> LocalTrack {
            LocalTrack(id: id, fileName: id + ".m4a", title: title, artist: artist, durationSec: dur, sizeBytes: size)
        }
        let groups = DuplicateGroup.find([t("court", "Rosanna (Single Version)", 243, 5), t("long", "Rosanna", 331, 9),
                                          t("a", "Africa", 295, 5), t("b", "Africa", 297, 9), t("autre", "Africa", 216, 5, "Rose Laurens")])
        XCTAssertEqual(groups.count, 2)
        let africa = groups[0], rosanna = groups[1]
        XCTAssertEqual(africa.best.id, "b"); XCTAssertEqual(africa.suggested, ["a"]); XCTAssertFalse(africa.versions)
        XCTAssertTrue(rosanna.suggested.isEmpty); XCTAssertTrue(rosanna.versions)
        XCTAssertEqual(africa.replacement(for: africa.best, deleting: ["b"])?.id, "a")
    }
}
