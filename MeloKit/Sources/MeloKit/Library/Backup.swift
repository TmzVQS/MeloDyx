import Foundation

/// Contenu d'une sauvegarde `melodyx-backup` (format de MeloDyx Android, version 1) :
/// playlists, favoris, historique, écoutes, réglages, corrections, liens YouTube des fichiers, pochettes.
public struct BackupData {
    public var created: Millis = nowMillis()
    public var device: DeviceInfo?
    public var prefs: [String: Any] = [:]
    public var playlists: [LocalPlaylist] = []
    public var tombstones: [String: Millis] = [:]
    public var stats: [PlayStat] = []
    public var listens: [Listen] = []
    public var edits: [String: TrackEdit] = [:]
    /// Fichiers de l'appareil : identifiant YouTube et nom du fichier.
    public var downloads: [(id: String, name: String)] = []
    public var playlistCovers: [String: Data] = [:]
    public var trackCovers: [String: Data] = [:]
    /// Morceaux supprimés ces 8 derniers jours, à supprimer aussi sur les autres appareils.
    public var deletedTracks: [DeletedTrack] = []
    /// Effacements de l'historique, à refaire sur les autres appareils.
    public var historyCleared: [Merge.Cleared] = []

    public init() {}

    public static let format = "melodyx-backup"
    public static let version = 1

    public enum Failure: LocalizedError {
        case notABackup
        public var errorDescription: String? { "Ce fichier n'est pas une sauvegarde MeloDyx." }
    }

    public func json() -> [String: Any] {
        var o: [String: Any] = [
            "format": BackupData.format, "version": BackupData.version, "created": created,
            "prefs": prefs,
            "playlists": PlaylistCodec.encode(playlists),
            "history": HistoryCodec.encodeStats(stats),
            "listens": listens.map { [$0.at, $0.id, $0.title, $0.artist, $0.durationSec] as [Any] },
            "edits": EditsCodec.encode(edits),
            "downloads": downloads.map { ["id": $0.id, "name": $0.name] },
            "playlistCovers": playlistCovers.mapValues { $0.base64EncodedString() },
            "trackCovers": trackCovers.mapValues { $0.base64EncodedString() },
        ]
        if let device { o["device"] = device.json }
        if !tombstones.isEmpty { o["tombstones"] = tombstones }
        if !deletedTracks.isEmpty { o["deletedTracks"] = deletedTracks.map(\.json) }
        if !historyCleared.isEmpty { o["historyCleared"] = Merge.Cleared.encode(historyCleared) }
        return o
    }

    public func data() throws -> Data { try JSONSerialization.data(withJSONObject: json(), options: [.sortedKeys]) }

    public static func parse(_ data: Data) throws -> BackupData {
        guard let o = try? JSON(data: data), o["format"].string == format else { throw Failure.notABackup }
        var b = BackupData()
        b.created = PlaylistCodec.millis(o["created"])
        b.device = o["device"].dict.map { DeviceInfo(json: JSON($0)) }
        b.prefs = o["prefs"].dict ?? [:]
        b.playlists = PlaylistCodec.decode(o["playlists"].raw as? [Any] ?? [])
        b.tombstones = (o["tombstones"].dict ?? [:]).compactMapValues { ($0 as? NSNumber)?.int64Value }
        b.stats = HistoryCodec.decodeStats(o["history"].raw as? [Any] ?? [])
        b.listens = HistoryCodec.decodeListens(o["listens"].raw as? [Any] ?? [])
        b.edits = EditsCodec.decode(o["edits"].dict ?? [:])
        b.downloads = o["downloads"].array.compactMap { d in
            guard let id = d["id"].string, !id.isEmpty, let name = d["name"].string else { return nil }
            return (id, name)
        }
        b.playlistCovers = (o["playlistCovers"].dict ?? [:]).compactMapValues { ($0 as? String).flatMap { Data(base64Encoded: $0) } }
        b.trackCovers = (o["trackCovers"].dict ?? [:]).compactMapValues { ($0 as? String).flatMap { Data(base64Encoded: $0) } }
        b.deletedTracks = DeletedTrack.decode(o["deletedTracks"].raw)
        b.historyCleared = Merge.Cleared.decode(o["historyCleared"].raw)
        return b
    }

    /// Fusion de deux sauvegardes (iPhone + Android) : rien n'est perdu de part et d'autre.
    public static func merged(_ a: BackupData, _ b: BackupData) -> BackupData {
        var out = a
        let pl = Merge.playlists(local: a.playlists, localTombs: a.tombstones, remote: b.playlists, remoteTombs: b.tombstones)
        out.playlists = pl.playlists
        out.tombstones = pl.tombstones
        let h = Merge.history(local: a.stats, localListens: a.listens, remote: b.stats, remoteListens: b.listens,
                              known: Set((a.downloads + b.downloads).map(\.id)), cleared: Merge.Cleared.merge(a.historyCleared, b.historyCleared))
        out.historyCleared = Merge.Cleared.merge(a.historyCleared, b.historyCleared)
        out.stats = h.stats
        out.listens = h.listens
        out.edits = Merge.edits(a.edits, b.edits)
        var names = Set(a.downloads.map(\.name))
        out.downloads = a.downloads + b.downloads.filter { names.insert($0.name).inserted }
        out.playlistCovers = a.playlistCovers.merging(b.playlistCovers) { x, _ in x }
        out.trackCovers = a.trackCovers.merging(b.trackCovers) { x, _ in x }
        out.created = max(a.created, b.created)
        out.deletedTracks = DeletedTrack.merge(a.deletedTracks, b.deletedTracks)
        return out
    }
}

/// L'appareil qui a fait une sauvegarde ou qui se synchronise.
public struct DeviceInfo: Hashable, Sendable {
    public var id: String
    public var name: String
    /// « iOS », « Android », « macOS », « Linux », « Windows ».
    public var platform: String

    public init(id: String, name: String, platform: String) { self.id = id; self.name = name; self.platform = platform }
    init(json o: JSON) { id = o["id"].string ?? ""; name = o["name"].string ?? ""; platform = o["platform"].string ?? "" }
    public var json: [String: Any] { ["id": id, "name": name, "platform": platform] }
}
