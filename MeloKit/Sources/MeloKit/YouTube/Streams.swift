import Foundation

/// Récupère le son d'un morceau : d'abord par le client iOS de YouTube (adresses directes) ; si YouTube
/// refuse la suite du flux (titres « musique » qui demandent un jeton), par le client web avec jetons
/// BotGuard et adresses déchiffrées par le lecteur JavaScript, comme NewPipe (MeloDyx Android).
public actor YouTubeStreams {

    public static let shared = YouTubeStreams()

    private var generator: PoTokenGenerator?
    private var visitorPot: (visitor: String, token: String)?
    private let youtube = InnerTube.shared
    private var cacheFolder: URL?

    public func setCacheFolder(_ url: URL) { cacheFolder = url }

    /// Télécharge le flux audio dans `destination`. Renvoie les infos du flux utilisé.
    @discardableResult
    public func download(_ videoId: String, to destination: URL, progress: (@Sendable (Double) -> Void)? = nil) async throws -> InnerTube.AudioStream {
        var firstError: Error?
        if let ios = try? await youtube.player(videoId) {
            do {
                try await ChunkedDownload.fetch(ios, to: destination, progress: progress)
                return ios
            } catch {
                firstError = error
                youtube.forget(videoId)
            }
        }
        // Client téléviseur (comme yt-dlp), puis client web avec jetons BotGuard (comme NewPipe)
        if let tv = try? await youtube.tvPlayer(videoId, script: PlayerScript.load(cacheFolder: cacheFolder, tv: true)) {
            do {
                try await ChunkedDownload.fetch(tv, to: destination, progress: progress)
                return tv
            } catch { firstError = firstError ?? error }
        }
        do {
            let web = try await webStream(videoId)
            try await ChunkedDownload.fetch(web, to: destination, progress: progress)
            return web
        } catch {
            throw firstError ?? error
        }
    }

    /// Flux du client web (jetons et déchiffrement).
    public func webStream(_ videoId: String) async throws -> InnerTube.AudioStream {
        let script = try await PlayerScript.load(cacheFolder: cacheFolder)
        let gen = try await currentGenerator()
        let visitor = try await youtube.visitorData()
        let streaming: String
        if let v = visitorPot, v.visitor == visitor { streaming = v.token } else {
            streaming = try await gen.mint(visitor)
            visitorPot = (visitor, streaming)
        }
        let player = try await gen.mint(videoId)
        return try await youtube.webPlayer(videoId, script: script, playerPoToken: player, streamingPoToken: streaming)
    }

    private func currentGenerator() async throws -> PoTokenGenerator {
        if let g = generator, await !g.isExpired { return g }
        let g = try await PoTokenGenerator.make()
        generator = g
        visitorPot = nil
        return g
    }
}
