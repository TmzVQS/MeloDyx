import Foundation

/// Récupère le son d'un morceau : d'abord par le client iOS de YouTube (adresses directes) ; si YouTube
/// refuse la suite du flux (titres « musique » qui demandent un jeton), par le client web avec jetons
/// BotGuard et adresses déchiffrées par le lecteur JavaScript, comme NewPipe (MeloDyx Android).
public actor YouTubeStreams {

    public static let shared = YouTubeStreams()

    private var generator: PoTokenGenerator?
    private var making: Task<PoTokenGenerator, Error>?
    private var visitorPot: (visitor: String, token: String)?
    private let youtube = InnerTube.shared
    private var cacheFolder: URL?

    public func setCacheFolder(_ url: URL) { cacheFolder = url }

    /// Télécharge le flux audio dans `destination`. Renvoie les infos du flux utilisé.
    /// Vidéo soumise à une limite d'âge (souvent le clip officiel « 18+ ») : la version audio du même titre
    /// sur YouTube Music, enregistrée à la place (titre et artiste pris dans `hint`, sinon dans la fiche oEmbed).
    @discardableResult
    public func download(_ videoId: String, to destination: URL, hint: Song? = nil, progress: (@Sendable (Double) -> Void)? = nil) async throws -> InnerTube.AudioStream {
        do {
            return try await fetchStream(videoId, to: destination, progress: progress)
        } catch {
            guard Self.isAgeRestricted(error),
                  let alt = await Self.audioVersion(of: videoId, hint: hint, youtube: youtube) else { throw error }
            try? FileManager.default.removeItem(at: destination)
            return try await fetchStream(alt.id, to: destination, progress: progress)
        }
    }

    static func isAgeRestricted(_ error: Error) -> Bool {
        if case InnerTube.Failure.restricted = error { return true }
        let l = error.localizedDescription.lowercased()
        return l.contains("confirm your age") || l.contains("age-restricted") || l.contains("age restricted")
            || l.contains("inappropriate for some users")
    }

    /// Même titre, même artiste, durée proche (10 s), autre identifiant ; nil plutôt qu'un morceau qui ne correspond pas.
    static func audioVersion(of videoId: String, hint: Song?, youtube: InnerTube) async -> Song? {
        var ref = hint.flatMap { $0.title.isEmpty ? nil : $0 }
        if ref == nil, let o = await oembed(videoId) { ref = Song(id: videoId, title: o.title, artist: o.artist) }
        guard let ref else { return nil }
        let query = [ref.artist, ref.title].filter { !$0.isEmpty }.joined(separator: " ")
        // Une seconde tentative : un raté réseau passager ne doit pas faire échouer le titre
        var page = try? await youtube.search(query, filter: .songs)
        if page == nil { page = try? await youtube.search(query, filter: .songs) }
        guard let items = page?.items.compactMap(\.song).prefix(8) else { return nil }
        let nt = TextTools.norm(ref.title), na = TextTools.norm(ref.artist)
        return items.filter { $0.id != videoId && (ref.durationSec <= 0 || $0.durationSec <= 0 || abs($0.durationSec - ref.durationSec) <= 10) }
            .map { ($0, TextTools.score(nt, na, TextTools.norm($0.title), TextTools.norm($0.artist))) }
            .filter { $0.1.0 >= 2 && $0.1.1 >= 3 }
            .max { $0.1.0 < $1.1.0 }?.0
    }

    /// Titre et chaîne d'une vidéo, même bloquée (fiche publique oEmbed).
    static func oembed(_ videoId: String) async -> (title: String, artist: String)? {
        var c = URLComponents(string: "https://www.youtube.com/oembed")!
        c.queryItems = [URLQueryItem(name: "format", value: "json"), URLQueryItem(name: "url", value: "https://www.youtube.com/watch?v=\(videoId)")]
        guard let url = c.url, let (data, resp) = try? await URLSession.shared.data(from: url),
              (resp as? HTTPURLResponse)?.statusCode == 200,
              let j = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let title = j["title"] as? String, !title.isEmpty else { return nil }
        var artist = (j["author_name"] as? String) ?? ""
        if artist.hasSuffix(" - Topic") { artist = String(artist.dropLast(8)) }
        if artist.hasSuffix("VEVO") { artist = String(artist.dropLast(4)) }
        return (title, artist.trimmingCharacters(in: .whitespaces))
    }

    private func fetchStream(_ videoId: String, to destination: URL, progress: (@Sendable (Double) -> Void)?) async throws -> InnerTube.AudioStream {
        var firstError: Error?
        // Refus « connexion requise / limite d'âge » d'un des clients : c'est lui qu'on signale à la fin
        var refusal: Error?
        var robot = false
        func note(_ e: Error) {
            if case InnerTube.Failure.robot = e { robot = true; refusal = e }
            if Self.isAgeRestricted(e) { refusal = refusal ?? e }
        }
        // Adresses directes, avec un autre identifiant de visiteur à chaque refus (403) : c'est lui que YouTube refuse
        for attempt in 0..<5 {
            try Task.checkCancellation()
            var iosStream: InnerTube.AudioStream?
            do { iosStream = try await youtube.player(videoId) } catch { note(error) }
            let visitor = youtube.currentVisitor
            guard let ios = iosStream else { break }
            do {
                try await ChunkedDownload.fetch(ios, to: destination, progress: progress)
                return ios
            } catch {
                firstError = firstError ?? error
                youtube.forget(videoId)
                guard attempt < 4, case InnerTube.Failure.http(403) = error else { break }
                youtube.renewVisitor(visitor)
            }
        }
        try Task.checkCancellation()
        // Client web avec jetons BotGuard (comme yt-dlp) : jeton lié à la vidéo, ou au visiteur selon les sessions
        for bound in [true, false] {
            do {
                let web = try await webStream(videoId, boundToVideo: bound)
                try await ChunkedDownload.fetch(web, to: destination, progress: progress)
                return web
            } catch {
                try Task.checkCancellation()
                note(error)
                firstError = firstError ?? error
                // Bloqué pour les deux clients : insister ne ferait que prolonger le blocage
                if case InnerTube.Failure.robot = error { throw error }
                guard !robot, case InnerTube.Failure.http(403) = error else { break }
            }
        }
        if robot { throw InnerTube.Failure.robot }
        // En dernier, le client téléviseur
        do {
            let tv = try await youtube.tvPlayer(videoId, script: PlayerScript.load(cacheFolder: cacheFolder, tv: true))
            try await ChunkedDownload.fetch(tv, to: destination, progress: progress)
            return tv
        } catch {
            note(error)
            throw refusal ?? firstError ?? error
        }
    }

    /// Flux du client web (jetons et déchiffrement).
    public func webStream(_ videoId: String, boundToVideo: Bool = true) async throws -> InnerTube.AudioStream {
        let script = try await PlayerScript.load(cacheFolder: cacheFolder)
        do { return try await webStream(videoId, script: script, boundToVideo: boundToVideo) } catch is PoTokenGenerator.Failure {
            // iOS ferme parfois la page invisible en arrière-plan : le générateur gardé est mort, il faut en refaire un.
            // Avant, tous les titres passant par là échouaient jusqu'à son expiration, des heures plus tard.
            generator = nil
            visitorPot = nil
            return try await webStream(videoId, script: script, boundToVideo: boundToVideo)
        }
    }

    private func webStream(_ videoId: String, script: PlayerScript, boundToVideo: Bool) async throws -> InnerTube.AudioStream {
        let gen = try await currentGenerator()
        let player = try await gen.mint(videoId)
        var streaming = player
        if !boundToVideo {
            let visitor = try await youtube.visitorData()
            if let v = visitorPot, v.visitor == visitor { streaming = v.token } else {
                streaming = try await gen.mint(visitor)
                visitorPot = (visitor, streaming)
            }
        }
        return try await youtube.webPlayer(videoId, script: script, playerPoToken: player, streamingPoToken: streaming)
    }

    private func currentGenerator() async throws -> PoTokenGenerator {
        if let g = generator, await !g.isExpired { return g }
        // Plusieurs titres à la fois : une seule page BotGuard pour tous
        if let m = making { return try await m.value }
        let m = Task { try await PoTokenGenerator.make() }
        making = m
        defer { making = nil }
        let g = try await m.value
        generator = g
        visitorPot = nil
        return g
    }
}
