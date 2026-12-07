import Foundation

/// Un morceau, en ligne ou sur l'appareil. Mêmes champs que `PlaylistEntry` de MeloDyx Android :
/// `id` est l'identifiant YouTube, ou « local:<clé> » pour un fichier dont l'origine est inconnue.
public struct Song: Codable, Hashable, Identifiable, Sendable {
    public var id: String
    public var title: String
    public var artist: String
    public var durationSec: Int
    public var thumbnailUrl: String?
    /// Pour les pages en ligne (pas enregistré dans les playlists).
    public var album: String?
    public var albumId: String?
    public var artistId: String?

    public init(id: String, title: String, artist: String, durationSec: Int = 0, thumbnailUrl: String? = nil,
                album: String? = nil, albumId: String? = nil, artistId: String? = nil) {
        self.id = id; self.title = title; self.artist = artist; self.durationSec = durationSec
        self.thumbnailUrl = thumbnailUrl; self.album = album; self.albumId = albumId; self.artistId = artistId
    }

    public static let localPrefix = "local:"
    public var isLocalOnly: Bool { id.hasPrefix(Song.localPrefix) }
    public var youtubeID: String? { isLocalOnly ? nil : id }
    public var watchURL: URL? { youtubeID.map { URL(string: "https://music.youtube.com/watch?v=\($0)")! } }

    /// Nom de fichier lisible et sûr : « Artiste - Titre.ext » (même règle que sur Android).
    public func fileName(extension ext: String) -> String {
        let base = artist.isEmpty || title.range(of: artist, options: .caseInsensitive) != nil ? title : "\(artist) - \(title)"
        var safe = base.replacingOccurrences(of: #"[\\/:*?"<>|\p{Cc}]"#, with: " ", options: .regularExpression)
        safe = safe.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
        safe = String(safe.prefix(120))
        if safe.isEmpty { safe = id }
        return "\(safe).\(ext)"
    }
}

/// Ce que montrent les pages en ligne : morceaux, albums, artistes, playlists, humeurs.
public struct OnlineItem: Hashable, Identifiable, Sendable {
    public enum Kind: String, Sendable { case song, video, album, artist, playlist, mood }

    public var kind: Kind
    /// videoId pour un morceau, browseId sinon.
    public var id: String
    public var title: String
    public var subtitle: String
    public var thumbnailUrl: String?
    public var song: Song?
    /// Pour une humeur ou un genre : paramètres de la page.
    public var params: String?
    /// Pour un album : identifiant de la playlist (OLAK5uy_…) qui permet de le lire.
    public var playlistId: String?
    public var year: Int?

    public init(kind: Kind, id: String, title: String, subtitle: String = "", thumbnailUrl: String? = nil,
                song: Song? = nil, params: String? = nil, playlistId: String? = nil, year: Int? = nil) {
        self.kind = kind; self.id = id; self.title = title; self.subtitle = subtitle; self.thumbnailUrl = thumbnailUrl
        self.song = song; self.params = params; self.playlistId = playlistId; self.year = year
    }
}

/// Une rangée d'une page (« Top des titres », « Albums »…).
public struct Shelf: Hashable, Identifiable, Sendable {
    public var title: String
    public var items: [OnlineItem]
    /// Page « Plus » (browseId + params).
    public var moreId: String?
    public var moreParams: String?
    public var id: String { title + (items.first?.id ?? "") }

    public init(title: String, items: [OnlineItem], moreId: String? = nil, moreParams: String? = nil) {
        self.title = title; self.items = items; self.moreId = moreId; self.moreParams = moreParams
    }
}

/// Une page en ligne : album, artiste, playlist, accueil, humeur…
public struct OnlinePage: Sendable {
    public var title: String = ""
    public var subtitle: String = ""
    public var secondSubtitle: String = ""
    public var description: String = ""
    public var thumbnailUrl: String?
    /// Morceaux de la page (album, playlist).
    public var songs: [Song] = []
    public var shelves: [Shelf] = []
    public var playlistId: String?
    public var artistId: String?
    public var artistName: String?
    public var year: Int?
    public var radioPlaylistId: String?
    public var continuation: String?

    public init() {}
}

/// Une page de résultats de recherche, avec de quoi charger la suivante.
public struct SearchPage: Sendable {
    public var items: [OnlineItem]
    public var continuation: String?
    public init(items: [OnlineItem], continuation: String?) { self.items = items; self.continuation = continuation }
}

public enum SearchMode: String, Codable, Sendable { case music, videos }

public func formatDuration(_ totalSeconds: Int) -> String {
    guard totalSeconds > 0 else { return "" }
    let h = totalSeconds / 3600, m = (totalSeconds % 3600) / 60, s = totalSeconds % 60
    return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
}

/// « 3:56 » ou « 1:02:03 » → secondes.
public func parseDuration(_ text: String) -> Int? {
    let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ":")
    guard (2...3).contains(parts.count), parts.allSatisfy({ Int($0) != nil }) else { return nil }
    return parts.reduce(0) { $0 * 60 + Int($1)! }
}
