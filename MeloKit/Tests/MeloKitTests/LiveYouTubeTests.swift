import XCTest
@testable import MeloKit

/// Tests contre le vrai YouTube Music : lancés seulement avec MELO_LIVE=1
/// (`MELO_LIVE=1 swift test --filter Live`), pour vérifier que l'API n'a pas changé.
final class LiveYouTubeTests: XCTestCase {

    override func setUpWithError() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["MELO_LIVE"] == "1", "MELO_LIVE=1 pour les tests en ligne")
    }

    let yt = InnerTube()

    /// Clip soumis à une limite d'âge (Lloyd) : refusé tel quel, téléchargé par sa version audio.
    func testAgeLimitedClip() async throws {
        let dest = FileManager.default.temporaryDirectory.appendingPathComponent("age-\(UUID().uuidString).m4a")
        defer { try? FileManager.default.removeItem(at: dest) }
        do { _ = try await yt.player("6kLq3WMV1nU"); print("Clip lisible tel quel") } catch { print("Clip refusé :", error.localizedDescription, YouTubeStreams.isAgeRestricted(error)) }
        let o = await YouTubeStreams.oembed("6kLq3WMV1nU")
        print("oEmbed :", o as Any)
        let alt = await YouTubeStreams.audioVersion(of: "6kLq3WMV1nU", hint: nil, youtube: yt)
        print("Version audio :", alt as Any)
        XCTAssertNotNil(alt)
        let s: InnerTube.AudioStream
        // XCTest affiche la dernière erreur levée (le ménage du « defer »), pas forcément celle-ci
        do { s = try await YouTubeStreams.shared.download("6kLq3WMV1nU", to: dest) } catch { print("VRAIE ERREUR", type(of: error), error); throw error }
        let size = (try FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int) ?? 0
        print("Téléchargé :", s.song.id, size, "octets")
        XCTAssertGreaterThan(size, 1_000_000)
    }

    /// Identifiant de visiteur refusé par YouTube : remplacé tout seul, plusieurs téléchargements à la fois compris.
    func testRefusedVisitor() async throws {
        let ids = ["MIwW0q4QFro", "wU26xVT_vBU", "FGBhQbmPwH8"]
        for round in 0..<8 {
            InnerTube.shared.renewVisitor(InnerTube.shared.currentVisitor)
            try await withThrowingTaskGroup(of: Void.self) { g in
                for id in ids {
                    g.addTask {
                        let dest = FileManager.default.temporaryDirectory.appendingPathComponent("v-\(round)-\(id).m4a")
                        defer { try? FileManager.default.removeItem(at: dest) }
                        do { try await YouTubeStreams.shared.download(id, to: dest) } catch { print("VRAIE ERREUR", round, id, error); throw error }
                    }
                }
                try await g.waitForAll()
            }
        }
    }

    func testSearchSongs() async throws {
        let page = try await yt.search("daft punk one more time", filter: .songs)
        XCTAssertGreaterThan(page.items.count, 5)
        let first = try XCTUnwrap(page.items.first?.song)
        print("Premier :", first)
        XCTAssertFalse(first.artist.isEmpty)
        XCTAssertGreaterThan(first.durationSec, 60)
        XCTAssertNotNil(first.albumId)
        let more = try await yt.searchMore(try XCTUnwrap(page.continuation))
        XCTAssertGreaterThan(more.items.count, 5)
    }

    func testSearchVideosAndAll() async throws {
        let v = try await yt.search("daft punk", filter: .videos)
        XCTAssertGreaterThan(v.items.count, 5)
        XCTAssertTrue(v.items.allSatisfy { $0.song != nil })
        let all = try await yt.search("daft punk", filter: nil)
        print(all.items.prefix(6).map { "\($0.kind) \($0.title) — \($0.subtitle)" })
        XCTAssertGreaterThan(all.items.count, 3)
    }

    func testSuggestions() async throws {
        let s = try await yt.suggestions("daft pu")
        print(s)
        XCTAssertFalse(s.isEmpty)
    }

    func testAlbumArtistPlaylist() async throws {
        let album = try await yt.album("MPREb_uWQeJO6Z53u")
        print(album.title, album.subtitle, album.artistName ?? "", album.playlistId ?? "", album.songs.map(\.title))
        XCTAssertEqual(album.title, "One More Time")
        XCTAssertEqual(album.year, 2000)
        XCTAssertFalse(album.songs.isEmpty)
        XCTAssertEqual(album.songs.first?.artist, "Daft Punk")

        let artist = try await yt.artist("UCRr1xG_2WIDs18a6cIiCxeA")
        print(artist.title, artist.shelves.map { "\($0.title) (\($0.items.count))" })
        XCTAssertEqual(artist.title, "Daft Punk")
        XCTAssertGreaterThan(artist.shelves.count, 3)

        let pl = try await yt.playlist(try XCTUnwrap(album.playlistId))
        XCTAssertFalse(pl.songs.isEmpty)
    }

    func testHomeMoodsCharts() async throws {
        let home = try await yt.home()
        print(home.shelves.map { "\($0.title) (\($0.items.count))" })
        XCTAssertFalse(home.shelves.isEmpty)
        let moods = try await yt.moods()
        XCTAssertFalse(moods.shelves.isEmpty)
        let mood = try XCTUnwrap(moods.shelves.first?.items.first)
        let page = try await yt.page(mood.id, params: mood.params)
        print(mood.title, page.shelves.map { "\($0.title) (\($0.items.count))" })
        XCTAssertFalse(page.shelves.isEmpty)
        let charts = try await yt.charts()
        print(charts.shelves.map { "\($0.title) (\($0.items.count))" })
    }

    func testRadio() async throws {
        let r = try await yt.next(videoId: "wU26xVT_vBU")
        print(r.songs.prefix(5).map { "\($0.title) — \($0.artist)" }, r.lyricsId ?? "-", r.relatedId ?? "-")
        XCTAssertGreaterThan(r.songs.count, 10)
        let more = try await yt.nextMore(try XCTUnwrap(r.continuation))
        XCTAssertFalse(more.songs.isEmpty)
    }

    @MainActor
    func testPoToken() async throws {
        let start = Date()
        let g = try await PoTokenGenerator.make()
        let visitor = try await yt.visitorData()
        let streaming = try await g.mint(visitor)
        let player = try await g.mint("wU26xVT_vBU")
        print("POTOKEN en \(Date().timeIntervalSince(start)) s, visitor=\(visitor.prefix(12))… flux=\(streaming.prefix(20))… (\(streaming.count)) lecteur=\(player.count)")
        XCTAssertGreaterThan(streaming.count, 80)
    }

    @MainActor
    func testWebDownload() async throws {
        let script = try await PlayerScript.load()
        print("LECTEUR \(script.hash) sts=\(script.signatureTimestamp) n(test)=\((try? script.transformN("abcdefghijklmnop")) ?? "échec")")
        let g = try await PoTokenGenerator.make()
        let visitor = try await yt.visitorData()
        let streaming = try await g.mint(visitor), player = try await g.mint("wU26xVT_vBU")
        let stream = try await yt.webPlayer("wU26xVT_vBU", script: script, playerPoToken: player, streamingPoToken: streaming)
        print("FLUX WEB itag=\(stream.itag) \(stream.contentLength) octets")
        let comps = URLComponents(url: stream.url, resolvingAgainstBaseURL: false)!
        print("PARAMS", comps.queryItems!.map { "\($0.name)=\(($0.value ?? "").prefix(10))" }.joined(separator: " "))
        let dest = FileManager.default.temporaryDirectory.appendingPathComponent("melo-web.m4a")
        let start = Date()
        do { try await ChunkedDownload.fetch(stream, to: dest) } catch { print("ERREUR TÉLÉCHARGEMENT \(type(of: error)) \(error)"); throw error }
        withExtendedLifetime(g) {}
        let size = try FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int64
        print("WEB téléchargé en \(Date().timeIntervalSince(start)) s : \(size ?? 0) octets")
        XCTAssertEqual(size, stream.contentLength)
    }

    func testVisionOS() async throws {
        let json = try await yt.call("player", client: InnerTube.visionOS, body: ["videoId": "wU26xVT_vBU", "contentCheckOk": true, "racyCheckOk": true])
        print("VISION statut=\(json.at("playabilityStatus.status").string ?? "?") hls=\(json.at("streamingData.hlsManifestUrl").string != nil)",
              json.at("streamingData.adaptiveFormats").array.filter { ($0["mimeType"].string ?? "").hasPrefix("audio") }
                .map { "\($0["itag"].int ?? 0):\($0["url"].string != nil ? "url" : "chiffré")" })
        let stream = try InnerTube.audioStream(from: json, videoId: "wU26xVT_vBU", userAgent: InnerTube.visionOS.userAgent)
        let dest = FileManager.default.temporaryDirectory.appendingPathComponent("melo-vision.m4a")
        try await ChunkedDownload.fetch(stream, to: dest)
        print("VISION téléchargé : \((try FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int64) ?? 0) / \(stream.contentLength)")
    }

    func testDownload() async throws {
        let stream = try await yt.player("wU26xVT_vBU")
        print(stream.userAgent.prefix(30), stream.url.absoluteString.prefix(250), stream.itag, stream.mimeType, stream.contentLength, stream.loudnessDb ?? 0, stream.song)
        let dest = FileManager.default.temporaryDirectory.appendingPathComponent("melo-test.m4a")
        let start = Date()
        try await ChunkedDownload.fetch(stream, to: dest)
        let size = try FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int64
        print("Téléchargé en \(Date().timeIntervalSince(start)) s")
        XCTAssertEqual(size, stream.contentLength)
    }
}

final class LinkTests: XCTestCase {
    /// Écoute en ligne de titres précis, par le même chemin que l'appli : MELO_IDS="id1,id2" MELO_LIVE=1.
    func testStreamIDs() async throws {
        let ids = (ProcessInfo.processInfo.environment["MELO_IDS"] ?? "").split(separator: ",").map(String.init)
        try XCTSkipIf(ids.isEmpty, "MELO_IDS vide")
        for id in ids {
            let dest = FileManager.default.temporaryDirectory.appendingPathComponent("ids-\(UUID().uuidString).m4a")
            defer { try? FileManager.default.removeItem(at: dest) }
            let t = Date()
            do {
                let s = try await YouTubeStreams.shared.download(id, to: dest)
                let size = (try FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int) ?? 0
                print("OK", id, s.itag, size, "octets en", Int(Date().timeIntervalSince(t)), "s")
            } catch {
                print("ÉCHEC", id, error.localizedDescription, "en", Int(Date().timeIntervalSince(t)), "s")
            }
        }
    }

    /// Client téléviseur seul (lecteur « tv » déchiffré) : MELO_LIVE=1.
    func testTVClient() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["MELO_LIVE"] == "1")
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("tvscript-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let script = try await PlayerScript.load(cacheFolder: dir, tv: true)
        let s = try await InnerTube().tvPlayer("gYzTnsHpF9k", script: script)
        let dest = dir.appendingPathComponent("tv.m4a")
        try await ChunkedDownload.fetch(s, to: dest)
        let size = (try FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int) ?? 0
        print("TV OK", size)
        XCTAssertGreaterThan(size, 1_000_000)
    }

    func testLinks() {
        XCTAssertEqual(InnerTube.parseLink("https://music.youtube.com/watch?v=abc123&list=RDAMVM"), .video("abc123"))
        XCTAssertEqual(InnerTube.parseLink("regarde https://youtu.be/xyz?si=1"), .video("xyz"))
        XCTAssertEqual(InnerTube.parseLink("https://www.youtube.com/playlist?list=PL123"), .playlist("PL123"))
        XCTAssertEqual(InnerTube.parseLink("https://music.youtube.com/browse/MPREb_abc"), .album("MPREb_abc"))
        XCTAssertEqual(InnerTube.parseLink("https://music.youtube.com/channel/UCabc"), .artist("UCabc"))
        XCTAssertNil(InnerTube.parseLink("https://open.spotify.com/playlist/1"))
        XCTAssertEqual(parseDuration("1:02:03"), 3723)
        XCTAssertEqual(Song(id: "x", title: "One More Time", artist: "Daft Punk").fileName(extension: "m4a"), "Daft Punk - One More Time.m4a")
        XCTAssertEqual(YTParse.upscale("https://yt3.googleusercontent.com/a=w60-h60-l90-rj"), "https://yt3.googleusercontent.com/a=w544-h544-l90-rj")
    }
}
