import AppIntents
import MeloKit
import SwiftUI

// « Dis Siri, lance ma playlist 80s sur MéloDyx ». Passe par les raccourcis d'app (App Shortcuts) : ni extension, ni
// droit « Siri » (réservé aux comptes développeur payants), et la lecture démarre sans ouvrir l'appli.
// Siri exige le nom de l'appli dans la phrase ; un raccourci personnel (appli Raccourcis) permet de s'en passer.

// MARK: - Ce que Siri peut lire

struct PlaylistEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Playlist"
    static let defaultQuery = PlaylistEntityQuery()
    let id: String
    let name: String
    let count: Int

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "\(name)", subtitle: "\(count) titres",
                              synonyms: VoiceMatch.synonyms(name).map { "\($0)" })
    }
}

struct PlaylistEntityQuery: EntityStringQuery {
    @MainActor func entities(for identifiers: [String]) async throws -> [PlaylistEntity] {
        let all = AppModel.shared.voicePlaylists
        return identifiers.compactMap { id in all.first { $0.id == id } }
    }
    @MainActor func entities(matching string: String) async throws -> [PlaylistEntity] {
        VoiceMatch.best(string, in: AppModel.shared.voicePlaylists) { [$0.name] }
    }
    @MainActor func suggestedEntities() async throws -> [PlaylistEntity] { Array(AppModel.shared.voicePlaylists.prefix(60)) }
}

struct SongEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Titre"
    static let defaultQuery = SongEntityQuery()
    let song: Song

    /// Titre complet dans l'identifiant : un morceau trouvé en ligne n'est dans aucune liste où le retrouver.
    var id: String { [song.id, song.title, song.artist, String(song.durationSec), song.thumbnailUrl ?? ""].joined(separator: "\u{1F}") }

    init(_ song: Song) { self.song = song }
    init?(id: String) {
        let p = id.components(separatedBy: "\u{1F}")
        guard p.count == 5 else { return nil }
        song = Song(id: p[0], title: p[1], artist: p[2], durationSec: Int(p[3]) ?? 0, thumbnailUrl: p[4].isEmpty ? nil : p[4])
    }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "\(song.title)", subtitle: "\(song.artist)",
                              synonyms: song.artist.isEmpty ? [] : ["\(song.title) de \(song.artist)"])
    }
}

struct SongEntityQuery: EntityStringQuery {
    func entities(for identifiers: [String]) async throws -> [SongEntity] { identifiers.compactMap(SongEntity.init(id:)) }
    @MainActor func entities(matching string: String) async throws -> [SongEntity] {
        await AppModel.shared.voiceSongs(string).map(SongEntity.init)
    }
    @MainActor func suggestedEntities() async throws -> [SongEntity] { AppModel.shared.voiceTopSongs.map(SongEntity.init) }
}

struct ArtistEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Artiste"
    static let defaultQuery = ArtistEntityQuery()
    /// Le nom de l'artiste.
    let id: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(id)") }
}

struct ArtistEntityQuery: EntityStringQuery {
    func entities(for identifiers: [String]) async throws -> [ArtistEntity] { identifiers.map(ArtistEntity.init(id:)) }
    @MainActor func entities(matching string: String) async throws -> [ArtistEntity] {
        VoiceMatch.best(string, in: AppModel.shared.voiceArtists) { [$0] }.map(ArtistEntity.init(id:))
    }
    @MainActor func suggestedEntities() async throws -> [ArtistEntity] {
        AppModel.shared.voiceArtists.prefix(60).map(ArtistEntity.init(id:))
    }
}

// MARK: - Les actions

/// Une seule commande pour tout : playlist, titre ou artiste, dit librement.
struct PlayAnythingIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Lancer ce que je dis"
    static let description = IntentDescription("Siri demande quoi mettre : réponds par une playlist, un titre ou un artiste.")
    @Parameter(title: "Quoi", requestValueDialog: "Je mets quoi ?") var request: String
    static var parameterSummary: some ParameterSummary { Summary("Lancer \(\.$request)") }

    @MainActor func perform() async throws -> some IntentResult {
        try await AppModel.shared.voicePlay(request: request)
        return .result()
    }
}

struct PlayPlaylistIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Lire une playlist"
    static let description = IntentDescription("Lance une de tes playlists MéloDyx, dans l'ordre.")
    @Parameter(title: "Playlist", requestValueDialog: "Quelle playlist ?") var playlist: PlaylistEntity
    static var parameterSummary: some ParameterSummary { Summary("Lire \(\.$playlist)") }

    @MainActor func perform() async throws -> some IntentResult {
        try await AppModel.shared.voicePlay(playlist: playlist.id, shuffled: false)
        return .result()
    }
}

struct ShufflePlaylistIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Lire une playlist en aléatoire"
    static let description = IntentDescription("Lance une de tes playlists MéloDyx dans le désordre.")
    @Parameter(title: "Playlist", requestValueDialog: "Quelle playlist ?") var playlist: PlaylistEntity
    static var parameterSummary: some ParameterSummary { Summary("Lire \(\.$playlist) en aléatoire") }

    @MainActor func perform() async throws -> some IntentResult {
        try await AppModel.shared.voicePlay(playlist: playlist.id, shuffled: true)
        return .result()
    }
}

struct PlaySongIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Lire un titre"
    static let description = IntentDescription("Lance un titre précis : d'abord dans ta bibliothèque, sinon sur YouTube Music.")
    @Parameter(title: "Titre", requestValueDialog: "Quel titre ?") var song: SongEntity
    static var parameterSummary: some ParameterSummary { Summary("Lire \(\.$song)") }

    @MainActor func perform() async throws -> some IntentResult {
        try await AppModel.shared.voicePlay([song.song])
        return .result()
    }
}

struct PlayArtistIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Lire un artiste"
    static let description = IntentDescription("Lance en aléatoire les titres d'un artiste de ta bibliothèque.")
    @Parameter(title: "Artiste", requestValueDialog: "Quel artiste ?") var artist: ArtistEntity
    static var parameterSummary: some ParameterSummary { Summary("Lire \(\.$artist)") }

    @MainActor func perform() async throws -> some IntentResult {
        try await AppModel.shared.voicePlay(artist: artist.id)
        return .result()
    }
}

struct ResumeMusicIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Reprendre la musique"
    static let description = IntentDescription("Reprend là où tu en étais, ou lance toute ta bibliothèque en aléatoire.")

    @MainActor func perform() async throws -> some IntentResult {
        let app = AppModel.shared
        if app.player.current != nil { app.player.play(); try await app.waitForSound() }
        else { try await app.voicePlay(app.library.displayTracks.map(\.song), shuffled: true) }
        return .result()
    }
}

// MARK: - Les phrases

/// iOS garde au plus 1 000 phrases (chaque nom compte pour une phrase) : 60 playlists, 120 titres et 60 artistes proposés
/// en une phrase ; tout le reste se demande en deux temps (« joue un titre sur MéloDyx » → « Quel titre ? »).
struct MeloShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: PlayAnythingIntent(), phrases: [
            "Demande à \(.applicationName)",
            "Demande un son à \(.applicationName)",
            "Commande \(.applicationName)",
        ], shortTitle: "Lancer ce que je dis", systemImageName: "mic.fill")
        AppShortcut(intent: PlayPlaylistIntent(), phrases: [
            // Sans « lance » ni « joue » : Siri garde ces verbes pour les applis qui ont son droit Musique (payant)
            "Demande \(\.$playlist) à \(.applicationName)",
            "\(.applicationName) playlist \(\.$playlist)",
            "Lance ma playlist \(\.$playlist) sur \(.applicationName)",
            "Lance \(\.$playlist) sur \(.applicationName)",
            "Mets ma playlist \(\.$playlist) sur \(.applicationName)",
            "Joue ma playlist \(\.$playlist) sur \(.applicationName)",
            "Lance une playlist sur \(.applicationName)",
        ], shortTitle: "Lire une playlist", systemImageName: "music.note.list")
        AppShortcut(intent: ShufflePlaylistIntent(), phrases: [
            "Lance \(\.$playlist) en aléatoire sur \(.applicationName)",
            "Lance ma playlist \(\.$playlist) en aléatoire sur \(.applicationName)",
        ], shortTitle: "Playlist en aléatoire", systemImageName: "shuffle")
        AppShortcut(intent: PlaySongIntent(), phrases: [
            "Demande \(\.$song) à \(.applicationName)",
            "Joue un titre sur \(.applicationName)",
            "Lance une musique sur \(.applicationName)",
            "Joue le titre \(\.$song) sur \(.applicationName)",
            "Joue \(\.$song) sur \(.applicationName)",
        ], shortTitle: "Lire un titre", systemImageName: "music.note")
        AppShortcut(intent: PlayArtistIntent(), phrases: [
            "Joue un artiste sur \(.applicationName)",
            "Joue l'artiste \(\.$artist) sur \(.applicationName)",
            "Mets du \(\.$artist) sur \(.applicationName)",
        ], shortTitle: "Lire un artiste", systemImageName: "music.mic")
        AppShortcut(intent: ResumeMusicIntent(), phrases: [
            "Reprends la musique sur \(.applicationName)",
            "Mets de la musique sur \(.applicationName)",
            "Lance la musique sur \(.applicationName)",
        ], shortTitle: "Reprendre", systemImageName: "play.fill")
    }
}

// MARK: - Côté appli

enum VoiceError: Error, CustomLocalizedStringResourceConvertible {
    case empty, gone, failed(String)
    var localizedStringResource: LocalizedStringResource {
        switch self {
        case .empty: "Il n'y a aucun titre à lire."
        case .gone: "Cette playlist n'existe plus."
        case .failed(let why): "Lecture impossible : \(why)"
        }
    }
}

extension AppModel {

    /// Favoris en tête, puis les playlists modifiées récemment. Toutes : la limite de 60 ne vaut que pour les noms proposés à iOS,
    /// sinon une playlist plus ancienne était introuvable à la voix.
    var voicePlaylists: [PlaylistEntity] {
        playlists.all.map { PlaylistEntity(id: $0.id, name: $0.name, count: songs(of: $0).count) }
    }

    /// Les titres les plus écoutés, sans deux fois le même nom.
    var voiceTopSongs: [Song] {
        var seen = Set<String>()
        return history.top(400).map(\.entry.song).filter { seen.insert(TextTools.norm($0.title)).inserted }.prefix(120).map { $0 }
    }

    /// Artistes de la bibliothèque, les plus présents d'abord.
    var voiceArtists: [String] {
        Dictionary(grouping: library.displayTracks) { TextTools.mainArtist($0.artist) }
            .filter { !$0.key.isEmpty }
            .sorted { ($0.value.count, $1.key) > ($1.value.count, $0.key) }.map(\.key)
    }

    /// Titre demandé à la voix : la bibliothèque, puis YouTube Music si rien n'y ressemble vraiment.
    func voiceSongs(_ said: String) async -> [Song] {
        let local = VoiceMatch.best(said, in: library.displayTracks.map(\.song)) { [$0.title, $0.title + " " + $0.artist] }
        if let first = local.first,
           max(VoiceMatch.score(said, first.title), VoiceMatch.score(said, first.title + " " + first.artist)) >= 65 { return local }
        let online = (try? await InnerTube.shared.search(said, filter: .songs).items.compactMap(\.song)) ?? []
        return online.isEmpty ? local : Array(online.prefix(1))
    }

    /// Demande libre : ce qui ressemble le plus à ce qui est dit. À égalité, playlist, puis artiste, puis titre.
    func voicePlay(request said: String) async throws {
        let (kind, text) = VoiceMatch.request(said)
        let list = VoiceMatch.best(text, in: voicePlaylists) { [$0.name] }.first
        let artist = VoiceMatch.best(text, in: voiceArtists) { [$0] }.first
        let song = VoiceMatch.best(text, in: library.displayTracks.map(\.song)) { [$0.title, $0.title + " " + $0.artist] }.first
        let listScore = list.map { VoiceMatch.score(text, $0.name) } ?? 0
        let artistScore = artist.map { VoiceMatch.score(text, $0) } ?? 0
        let songScore = song.map { max(VoiceMatch.score(text, $0.title), VoiceMatch.score(text, $0.title + " " + $0.artist)) } ?? 0

        // Sans précision, il faut une vraie ressemblance ; si « playlist » ou « artiste » est dit, la plus proche suffit
        if let list, kind == .playlist || (kind == .any && listScore >= 65 && listScore >= max(artistScore, songScore)) {
            return try await voicePlay(playlist: list.id, shuffled: false)
        }
        if let artist, kind == .artist || (kind == .any && artistScore >= 65 && artistScore >= songScore) {
            return try await voicePlay(artist: artist)
        }
        if kind == .playlist { throw VoiceError.failed("aucune playlist ne s'appelle « \(text) »") }
        try await voicePlay(Array(await voiceSongs(text).prefix(1)))
    }

    func voicePlay(artist name: String) async throws {
        try await voicePlay(library.displayTracks.filter { TextTools.mainArtist($0.artist) == name }.map(\.song), shuffled: true)
    }

    func songs(of p: LocalPlaylist) -> [Song] { p.smart.map { smartTracks($0).map(\.song) } ?? p.entries.map(\.song) }

    func voicePlay(playlist id: String, shuffled: Bool) async throws {
        guard let p = playlists.all.first(where: { $0.id == id }) else { throw VoiceError.gone }
        try await voicePlay(songs(of: p), shuffled: shuffled)
    }

    func voicePlay(_ songs: [Song], shuffled: Bool = false) async throws {
        guard !songs.isEmpty else { throw VoiceError.empty }
        player.play(songs, startAt: shuffled ? Int.random(in: songs.indices) : 0, shuffled: shuffled)
        try await waitForSound()
    }

    /// iOS rendort l'appli dès que l'action est finie : on n'a fini que quand le son est parti.
    func waitForSound() async throws {
        for _ in 0..<100 {
            try await Task.sleep(nanoseconds: 200_000_000)
            if player.isPlaying && !player.isLoading && player.error == nil { return }
            // Dernier titre de la file illisible : rien d'autre à essayer
            if let e = player.error, !player.isLoading, player.upNext.isEmpty { throw VoiceError.failed(e) }
        }
        throw VoiceError.failed(player.error ?? "le titre met trop de temps à charger")
    }

    /// Redonne à Siri les noms des playlists quand ils ont changé.
    func refreshSiriNames() {
        let names = playlists.all.map { $0.id + $0.name }
        guard names != siriNames else { return }
        siriNames = names
        MeloShortcuts.updateAppShortcutParameters()
    }
}

// MARK: - Réglages › Siri

struct SiriHelpView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let example = app.playlists.all.first { !$0.isFavorites }?.name ?? app.playlists.favorites.name
        List {
            Section {
                Text("« Demande à MéloDyx »")
            } header: { Text("Pour tout lancer") } footer: {
                Text("Siri répond « Je mets quoi ? ». Dis une playlist (« \(example) »), un titre (« Africa de Toto ») ou un artiste.")
            }
            Section("Ou en une seule phrase") {
                Text("« Demande \(example) à MéloDyx »")
                Text("« Lance ma playlist \(example) sur MéloDyx »")
                Text("« Lance \(example) en aléatoire sur MéloDyx »")
                Text("« Joue un titre sur MéloDyx », puis le nom du titre")
                Text("« Joue l'artiste … sur MéloDyx »")
                Text("« Reprends la musique sur MéloDyx »")
            }
            Section {
                ShortcutsLink()
            } header: { Text("Sans dire « MéloDyx »") } footer: {
                Text("Un seul raccourci suffit, pour toute ta musique. Dans l'appli Raccourcis : +, ajoute l'action MéloDyx « Lancer ce que je dis », laisse « Quoi » vide, et nomme-le par exemple « DJ ». Ensuite : « Dis Siri, DJ », puis ce que tu veux écouter.")
            }
        }
        .navigationTitle("Siri")
        .navigationBarTitleDisplayMode(.inline)
    }
}
