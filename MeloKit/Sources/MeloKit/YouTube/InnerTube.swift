import Foundation

/// Accès à YouTube Music par son API interne (InnerTube), comme NewPipe sur Android.
/// On n'ouvre jamais le lecteur de YouTube : les pubs ne sont jamais chargées.
/// Aucun identifiant n'est envoyé ; l'appli se présente comme un client ordinaire.
public final class InnerTube: @unchecked Sendable {

    public enum Failure: LocalizedError {
        static func refusal(_ json: JSON) -> Failure {
            let status = json.at("playabilityStatus.status").string ?? ""
            let reason = json.at("playabilityStatus.reason").string ?? ""
            // « Confirme que tu n'es pas un robot » : même statut que la limite d'âge, seule la raison change
            let why = reason.lowercased()
            if ["bot", "robot", "ロボット", "로봇", "机器人", "機器人", "робот"].contains(where: why.contains) { return .robot }
            if status == "LOGIN_REQUIRED" || status.hasPrefix("AGE_") || status == "CONTENT_CHECK_REQUIRED" {
                return .restricted(status: status, reason: reason)
            }
            return .unplayable(reason.isEmpty ? status : reason)
        }

        case http(Int), unplayable(String), noAudio, badResponse
        /// YouTube bloque cette connexion pour un moment.
        case robot
        /// Refus qui demande un compte (limite d'âge, connexion) : statut de YouTube, qui ne dépend pas de la langue.
        case restricted(status: String, reason: String)

        public var errorDescription: String? {
            switch self {
            case .http(let c): return "YouTube a répondu \(c)."
            case .unplayable(let why): return why.isEmpty ? "Ce titre n'est pas disponible." : why
            case .restricted(_, let why): return why.isEmpty ? "Ce titre demande une connexion (limite d'âge)." : why
            case .robot: return "YouTube demande de confirmer que tu n'es pas un robot. Ça passe d'habitude tout seul au bout d'un moment."
            case .noAudio: return "Aucun flux audio pour ce titre."
            case .badResponse: return "Réponse de YouTube illisible."
            }
        }
    }

    public static let shared = InnerTube()

    let session: URLSession
    public var language = "fr"
    public var region = "FR"
    private var visitorData: String?
    /// Identifiants de visiteur dont YouTube refuse le son.
    private var refusedVisitors: Set<String> = []
    private let lock = NSLock()

    public init(session: URLSession? = nil) {
        if let session { self.session = session } else {
            let c = URLSessionConfiguration.default
            c.timeoutIntervalForRequest = 25
            c.httpCookieStorage = nil
            c.httpShouldSetCookies = false
            self.session = URLSession(configuration: c)
        }
        if let l = Locale.current.language.languageCode?.identifier { language = l }
        if let r = Locale.current.region?.identifier { region = r }
    }

    // MARK: - Clients

    struct Client {
        let name: String
        let version: String
        let id: String
        let userAgent: String
        let host: String
        var extra: [String: Any] = [:]
        /// Envoie l'identifiant de visiteur de la session (sinon YouTube demande de prouver qu'on n'est pas un robot).
        var sendsVisitor = false
    }

    static let webRemix = Client(
        name: "WEB_REMIX", version: "1.20251201.01.00", id: "67",
        userAgent: "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
        host: "https://music.youtube.com")

    /// Client de l'appli iOS de YouTube : adresses de flux directes, sans déchiffrement.
    static let ios = Client(
        name: "IOS", version: "20.10.4", id: "5",
        userAgent: "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        host: "https://www.youtube.com",
        extra: ["deviceMake": "Apple", "deviceModel": "iPhone16,2", "osName": "iPhone", "osVersion": "18.3.2.22D82"])

    /// Client visionOS (comme yt-dlp) : adresses directes, sans lecteur JavaScript.
    static let visionOS = Client(
        name: "VISIONOS", version: "1.02", id: "101",
        userAgent: "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        host: "https://www.youtube.com",
        extra: ["deviceMake": "Apple", "deviceModel": "RealityDevice17,1", "osName": "visionOS", "osVersion": "26.5.23O471"], sendsVisitor: true)

    /// Client téléviseur (comme yt-dlp) : adresses à déchiffrer avec le lecteur « tcl ».
    static let tv = Client(
        name: "TVHTML5", version: "5.20260707", id: "7",
        userAgent: "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
        host: "https://www.youtube.com", sendsVisitor: true)

    static let androidVR = Client(
        name: "ANDROID_VR", version: "1.65.10", id: "28",
        userAgent: "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        host: "https://www.youtube.com",
        extra: ["deviceMake": "Oculus", "deviceModel": "Quest 3", "osName": "Android", "osVersion": "12L", "androidSdkVersion": 32])

    // MARK: - Requêtes

    func call(_ endpoint: String, client: Client = InnerTube.webRemix, body: [String: Any]) async throws -> JSON {
        var clientContext: [String: Any] = ["clientName": client.name, "clientVersion": client.version, "hl": language, "gl": region]
        for (k, v) in client.extra { clientContext[k] = v }
        // L'identifiant de visiteur ne sert qu'au client web (il ne vaut pas pour les clients mobiles)
        if client.sendsVisitor && lock.withLock({ visitorData }) == nil { _ = try? await visitorData() }
        let visitor = (client.host.contains("music.") || client.sendsVisitor) ? lock.withLock { visitorData } : nil
        if let visitor { clientContext["visitorData"] = visitor }
        var payload = body
        payload["context"] = ["client": clientContext]

        var req = URLRequest(url: URL(string: "\(client.host)/youtubei/v1/\(endpoint)?prettyPrint=false")!)
        req.httpMethod = "POST"
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(client.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue(client.id, forHTTPHeaderField: "X-Youtube-Client-Name")
        req.setValue(client.version, forHTTPHeaderField: "X-Youtube-Client-Version")
        if client.host.contains("music.") {
            req.setValue(client.host, forHTTPHeaderField: "Origin")
            req.setValue(client.host + "/", forHTTPHeaderField: "Referer")
        }
        if let visitor { req.setValue(visitor, forHTTPHeaderField: "X-Goog-Visitor-Id") }

        // YouTube répond parfois 5xx/429 ou coupe la connexion un instant : deux nouvelles tentatives
        var attempt = 0
        var data = Data()
        while true {
            do {
                let (d, resp) = try await session.data(for: req)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                if code == 200 { data = d; break }
                guard (code >= 500 || code == 429) && attempt < 2 else { throw Failure.http(code) }
            } catch let e as URLError where attempt < 2 && [.timedOut, .networkConnectionLost, .cannotConnectToHost, .dnsLookupFailed].contains(e.code) {
                // nouvelle tentative ci-dessous
            }
            attempt += 1
            try await Task.sleep(nanoseconds: UInt64(attempt) * 600_000_000)
        }
        let json = try JSON(data: data)
        if let v = json.at("responseContext.visitorData").string { lock.withLock { if visitorData == nil && !refusedVisitors.contains(v) { visitorData = v } } }
        return json
    }

    /// Identifiant de visiteur de cette session (pour les jetons poToken).
    public func visitorData() async throws -> String {
        if let v = lock.withLock({ visitorData }) { return v }
        _ = try await call("music/get_search_suggestions", body: ["input": "a"])
        guard let v = lock.withLock({ visitorData }) else { throw Failure.badResponse }
        return v
    }

    var currentVisitor: String? { lock.withLock { visitorData } }

    /// YouTube refuse le son (403) à certains identifiants de visiteur, environ un sur quatre, et pour tous les titres. Gardé
    /// jusqu'à la fermeture de l'appli, un mauvais faisait échouer tous les téléchargements : on en demande un autre.
    /// `used` : celui qui vient d'être refusé (un autre téléchargement l'a peut-être déjà remplacé).
    func renewVisitor(_ used: String?) {
        lock.withLock {
            guard let used, visitorData == used else { return }
            refusedVisitors.insert(used)
            visitorData = nil
            streamCache.removeAll()
        }
    }

    // MARK: - Recherche

    /// Filtres de YouTube Music : titres, vidéos, albums, artistes, playlists de la communauté.
    public enum Filter: String, Sendable {
        case songs = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
        case videos = "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"
        case albums = "EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D"
        case artists = "EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"
        case playlists = "EgeKAQQoAEABagoQAxAEEAoQCRAF"
    }

    public func search(_ query: String, filter: Filter? = .songs) async throws -> SearchPage {
        var body: [String: Any] = ["query": query]
        if let filter { body["params"] = filter.rawValue.removingPercentEncoding ?? filter.rawValue }
        return YTParse.search(try await call("search", body: body))
    }

    public func searchMore(_ continuation: String) async throws -> SearchPage {
        YTParse.searchContinuation(try await call("search", body: ["continuation": continuation]))
    }

    public func suggestions(_ input: String) async throws -> [String] {
        guard !input.trimmingCharacters(in: .whitespaces).isEmpty else { return [] }
        return Array(YTParse.suggestions(try await call("music/get_search_suggestions", body: ["input": input])).prefix(8))
    }

    // MARK: - Pages

    public func browse(_ browseId: String, params: String? = nil) async throws -> JSON {
        var body: [String: Any] = ["browseId": browseId]
        if let params { body["params"] = params }
        return try await call("browse", body: body)
    }

    public func album(_ browseId: String) async throws -> OnlinePage { try await allSongs(YTParse.collection(try await browse(browseId))) }

    /// Playlist YouTube (identifiant « PL… », « OLAK… », « RD… » ou « VL… »), avec toutes ses pages.
    public func playlist(_ id: String, maxSongs: Int = 5000) async throws -> OnlinePage {
        let browseId = id.hasPrefix("VL") ? id : "VL" + id
        var page = try await allSongs(YTParse.collection(try await browse(browseId)), max: maxSongs)
        if page.playlistId == nil { page.playlistId = String(browseId.dropFirst(2)) }
        var seen = Set<String>()
        page.songs = page.songs.filter { seen.insert($0.id).inserted }
        return page
    }

    /// Suit les pages suivantes d'une longue liste.
    private func allSongs(_ first: OnlinePage, max maxSongs: Int = 5000) async throws -> OnlinePage {
        var page = first
        var token = page.continuation
        var guardCount = 0
        while let t = token, page.songs.count < maxSongs, guardCount < 200 {
            guardCount += 1
            let (more, next) = YTParse.collectionContinuation(try await call("browse", body: ["continuation": t]))
            if more.isEmpty { break }
            page.songs += more
            token = next
        }
        page.continuation = nil
        return page
    }

    public func artist(_ browseId: String) async throws -> OnlinePage { YTParse.artist(try await browse(browseId)) }

    public func home() async throws -> OnlinePage { YTParse.browse(try await browse("FEmusic_home")) }
    public func moods() async throws -> OnlinePage { YTParse.browse(try await browse("FEmusic_moods_and_genres")) }
    public func charts() async throws -> OnlinePage { YTParse.browse(try await browse("FEmusic_charts")) }
    public func page(_ browseId: String, params: String?) async throws -> OnlinePage {
        YTParse.browse(try await browse(browseId, params: params))
    }

    // MARK: - Radio, « À suivre »

    public struct NextResult: Sendable {
        public var songs: [Song]
        public var continuation: String?
        public var lyricsId: String?
        public var relatedId: String?
    }

    /// Radio d'un morceau (« Dans le même esprit ») ou contenu d'une playlist à lire.
    public func next(videoId: String?, playlistId: String? = nil, params: String? = nil) async throws -> NextResult {
        var body: [String: Any] = ["isAudioOnly": true, "enablePersistentPlaylistPanel": true, "tunerSettingValue": "AUTOMIX_SETTING_NORMAL"]
        if let videoId { body["videoId"] = videoId }
        body["playlistId"] = playlistId ?? videoId.map { "RDAMVM" + $0 }
        if let params { body["params"] = params }
        let r = YTParse.next(try await call("next", body: body))
        return NextResult(songs: r.songs, continuation: r.continuation, lyricsId: r.lyricsId, relatedId: r.relatedId)
    }

    public func nextMore(_ continuation: String) async throws -> NextResult {
        let r = YTParse.next(try await call("next", body: ["continuation": continuation, "isAudioOnly": true]))
        return NextResult(songs: r.songs, continuation: r.continuation, lyricsId: nil, relatedId: nil)
    }

    /// Infos d'un seul morceau (lien collé).
    public func song(_ videoId: String) async throws -> Song {
        let r = try await next(videoId: videoId)
        if let s = r.songs.first(where: { $0.id == videoId }) { return s }
        let info = try await player(videoId)
        return info.song
    }

    // MARK: - Flux audio

    public struct AudioStream: Sendable {
        public let url: URL
        public let contentLength: Int64
        public let mimeType: String
        public let bitrate: Int
        public let itag: Int
        /// Écart de volume annoncé par YouTube (dB), pour l'égaliseur de volume.
        public let loudnessDb: Double?
        public let expiresAt: Date
        public let song: Song
        public let userAgent: String

        public var fileExtension: String { mimeType.contains("webm") ? "webm" : "m4a" }
    }

    private var streamCache: [String: AudioStream] = [:]

    /// Adresse du meilleur flux audio M4A (lu partout sur iPhone et Mac).
    public func player(_ videoId: String) async throws -> AudioStream {
        if let cached = lock.withLock({ streamCache[videoId] }), cached.expiresAt.timeIntervalSinceNow > 600 { return cached }
        var lastError: Error = Failure.noAudio
        for client in [InnerTube.visionOS, InnerTube.ios, InnerTube.androidVR] {
            do {
                let json = try await call("player", client: client, body: [
                    "videoId": videoId, "contentCheckOk": true, "racyCheckOk": true,
                ])
                let stream = try Self.audioStream(from: json, videoId: videoId, userAgent: client.userAgent)
                lock.withLock { streamCache[videoId] = stream }
                return stream
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    static func audioStream(from json: JSON, videoId: String, userAgent: String) throws -> AudioStream {
        let status = json.at("playabilityStatus.status").string ?? ""
        guard status == "OK" else { throw Failure.refusal(json) }
        let formats = json.at("streamingData.adaptiveFormats").array.filter {
            ($0["mimeType"].string ?? "").hasPrefix("audio/") && $0["url"].string != nil
        }
        // M4A (AAC) d'abord : lu nativement par AVFoundation ; le meilleur débit ensuite
        let sorted = formats.sorted { a, b in
            let am = (a["mimeType"].string ?? "").contains("mp4") ? 1 : 0
            let bm = (b["mimeType"].string ?? "").contains("mp4") ? 1 : 0
            if am != bm { return am > bm }
            return (a["bitrate"].int ?? 0) > (b["bitrate"].int ?? 0)
        }
        guard let best = sorted.first, let urlString = best["url"].string, let url = URL(string: urlString) else {
            throw Failure.noAudio
        }
        let details = json["videoDetails"]
        let expires = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?
            .first { $0.name == "expire" }?.value.flatMap(Double.init).map(Date.init(timeIntervalSince1970:))
            ?? Date().addingTimeInterval(5 * 3600)
        let song = Song(id: videoId, title: details["title"].string ?? "",
                        artist: YTParse.cleanArtist(details["author"].string ?? ""),
                        durationSec: details["lengthSeconds"].int ?? 0,
                        thumbnailUrl: YTParse.bestThumbnail(details["thumbnail"]))
        let length = Int64(best["contentLength"].string ?? "") ?? 0
        return AudioStream(url: url, contentLength: length, mimeType: best["mimeType"].string ?? "audio/mp4",
                           bitrate: best["bitrate"].int ?? 0, itag: best["itag"].int ?? 0,
                           loudnessDb: json.at("playerConfig.audioConfig.loudnessDb").raw as? Double,
                           expiresAt: expires, song: song, userAgent: userAgent)
    }

    /// Flux par le client web de YouTube Music, avec jetons poToken (BotGuard) et adresses déchiffrées
    /// par le lecteur JavaScript : la voie qu'utilise NewPipe (MeloDyx Android).
    public func webPlayer(_ videoId: String, script: PlayerScript, playerPoToken: String, streamingPoToken: String) async throws -> AudioStream {
        let json = try await call("player", client: InnerTube.webRemix, body: [
            "videoId": videoId, "contentCheckOk": true, "racyCheckOk": true,
            "playbackContext": ["contentPlaybackContext": ["signatureTimestamp": script.signatureTimestamp, "html5Preference": "HTML5_PREF_WANTS"]],
            "serviceIntegrityDimensions": ["poToken": playerPoToken],
        ])
        let status = json.at("playabilityStatus.status").string ?? ""
        guard status == "OK" else { throw Failure.refusal(json) }
        let formats = json.at("streamingData.adaptiveFormats").array.filter { ($0["mimeType"].string ?? "").hasPrefix("audio/") }
        let sorted = formats.sorted { a, b in
            let am = (a["mimeType"].string ?? "").contains("mp4") ? 1 : 0, bm = (b["mimeType"].string ?? "").contains("mp4") ? 1 : 0
            if am != bm { return am > bm }
            return (a["bitrate"].int ?? 0) > (b["bitrate"].int ?? 0)
        }
        guard let best = sorted.first else { throw Failure.noAudio }
        let url = try script.streamURL(format: best, poToken: streamingPoToken)
        let details = json["videoDetails"]
        let song = Song(id: videoId, title: details["title"].string ?? "", artist: YTParse.cleanArtist(details["author"].string ?? ""),
                        durationSec: details["lengthSeconds"].int ?? 0, thumbnailUrl: YTParse.bestThumbnail(details["thumbnail"]))
        let expires = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "expire" }?.value
            .flatMap(Double.init).map(Date.init(timeIntervalSince1970:)) ?? Date().addingTimeInterval(5 * 3600)
        return AudioStream(url: url, contentLength: Int64(best["contentLength"].string ?? "") ?? 0, mimeType: best["mimeType"].string ?? "audio/mp4",
                           bitrate: best["bitrate"].int ?? 0, itag: best["itag"].int ?? 0,
                           loudnessDb: json.at("playerConfig.audioConfig.loudnessDb").raw as? Double, expiresAt: expires, song: song,
                           userAgent: InnerTube.webRemix.userAgent)
    }

    /// Flux du client téléviseur (comme yt-dlp) : adresses déchiffrées avec la variante « tv » du lecteur.
    public func tvPlayer(_ videoId: String, script: PlayerScript) async throws -> AudioStream {
        let json = try await call("player", client: InnerTube.tv, body: [
            "videoId": videoId, "contentCheckOk": true, "racyCheckOk": true,
            "playbackContext": ["contentPlaybackContext": ["signatureTimestamp": script.signatureTimestamp, "html5Preference": "HTML5_PREF_WANTS"]],
        ])
        let status = json.at("playabilityStatus.status").string ?? ""
        guard status == "OK" else { throw Failure.refusal(json) }
        let formats = json.at("streamingData.adaptiveFormats").array.filter { ($0["mimeType"].string ?? "").hasPrefix("audio/mp4") }
        guard let best = formats.max(by: { ($0["bitrate"].int ?? 0) < ($1["bitrate"].int ?? 0) }) else { throw Failure.noAudio }
        let url = try script.streamURL(format: best, poToken: nil)
        let d = json["videoDetails"]
        let song = Song(id: videoId, title: d["title"].string ?? "", artist: YTParse.cleanArtist(d["author"].string ?? ""),
                        durationSec: d["lengthSeconds"].int ?? 0, thumbnailUrl: YTParse.bestThumbnail(d["thumbnail"]))
        return AudioStream(url: url, contentLength: Int64(best["contentLength"].string ?? "") ?? 0, mimeType: best["mimeType"].string ?? "audio/mp4",
                           bitrate: best["bitrate"].int ?? 0, itag: best["itag"].int ?? 0,
                           loudnessDb: json.at("playerConfig.audioConfig.loudnessDb").raw as? Double,
                           expiresAt: Date().addingTimeInterval(5 * 3600), song: song, userAgent: InnerTube.tv.userAgent)
    }

    public func forget(_ videoId: String) { lock.withLock { _ = streamCache.removeValue(forKey: videoId) } }

    // MARK: - Liens

    /// Ce qu'un lien YouTube désigne.
    public enum Link: Equatable, Sendable {
        case video(String), playlist(String), album(String), artist(String)
    }

    public static func parseLink(_ text: String) -> Link? {
        guard let r = text.range(of: #"https?://\S+"#, options: .regularExpression),
              let comps = URLComponents(string: String(text[r])), let host = comps.host?.lowercased() else { return nil }
        guard host.hasSuffix("youtube.com") || host == "youtu.be" || host.hasSuffix("youtube-nocookie.com") else { return nil }
        let q = Dictionary(comps.queryItems?.map { ($0.name, $0.value ?? "") } ?? [], uniquingKeysWith: { a, _ in a })
        let path = comps.path
        if host == "youtu.be" { return path.count > 1 ? .video(String(path.dropFirst())) : nil }
        if path.hasPrefix("/browse/MPRE") { return .album(String(path.dropFirst("/browse/".count))) }
        if path.hasPrefix("/channel/") { return .artist(String(path.dropFirst("/channel/".count))) }
        if path == "/playlist", let list = q["list"] { return .playlist(list) }
        if let v = q["v"], !v.isEmpty { return .video(v) }
        if path.hasPrefix("/shorts/") || path.hasPrefix("/embed/") || path.hasPrefix("/live/") {
            return .video(String(path.split(separator: "/").last ?? ""))
        }
        if let list = q["list"] { return .playlist(list) }
        return nil
    }
}
