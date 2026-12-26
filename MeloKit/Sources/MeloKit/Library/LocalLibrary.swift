import Foundation
import Observation

/// Infos d'un morceau corrigées par l'utilisateur (nil = valeur du fichier). Clé : nom du fichier.
public struct TrackEdit: Hashable, Sendable {
    public var title: String?
    public var artist: String?
    public var album: String?
    public var year: Int?
    /// Date de la correction (fusion entre appareils).
    public var at: Millis = 0
    public init(title: String? = nil, artist: String? = nil, album: String? = nil, year: Int? = nil, at: Millis = nowMillis()) {
        self.title = title; self.artist = artist; self.album = album; self.year = year; self.at = at
    }
    public var isEmpty: Bool { title == nil && artist == nil && album == nil && year == nil }
}

public enum AudioFormat: String, CaseIterable, Codable, Sendable {
    case OPUS, M4A, MP3
    public var label: String { self == .OPUS ? "Opus" : rawValue }
    public var ext: String { rawValue.lowercased() }
    public static func of(extension e: String) -> AudioFormat? {
        switch e.lowercased() {
        case "opus", "ogg", "webm": return .OPUS
        case "m4a", "mp4", "aac": return .M4A
        case "mp3": return .MP3
        default: return nil
        }
    }
}

/// Un morceau enregistré sur l'appareil.
public struct LocalTrack: Codable, Hashable, Identifiable, Sendable {
    /// Identifiant YouTube, ou « local:<clé> » pour un fichier ajouté à la main.
    public var id: String
    public var fileName: String
    public var title: String
    public var artist: String
    public var album: String
    public var year: Int
    public var trackNumber: Int
    public var discNumber: Int
    public var durationSec: Int
    public var sizeBytes: Int64
    public var addedAt: Millis
    public var bitrateKbps: Int
    public var thumbnailUrl: String?
    public var albumId: String?
    public var artistId: String?
    /// Volume mesuré (dB à ajouter pour ramener à -14 LUFS), nil = pas encore mesuré.
    public var gainDb: Double?

    public init(id: String, fileName: String, title: String, artist: String, album: String = "", year: Int = 0,
                trackNumber: Int = 0, discNumber: Int = 0, durationSec: Int = 0, sizeBytes: Int64 = 0,
                addedAt: Millis = nowMillis(), bitrateKbps: Int = 0, thumbnailUrl: String? = nil,
                albumId: String? = nil, artistId: String? = nil, gainDb: Double? = nil) {
        self.id = id; self.fileName = fileName; self.title = title; self.artist = artist; self.album = album; self.year = year
        self.trackNumber = trackNumber; self.discNumber = discNumber; self.durationSec = durationSec; self.sizeBytes = sizeBytes
        self.addedAt = addedAt; self.bitrateKbps = bitrateKbps; self.thumbnailUrl = thumbnailUrl
        self.albumId = albumId; self.artistId = artistId; self.gainDb = gainDb
    }

    public var ext: String { (fileName as NSString).pathExtension.lowercased() }
    public var format: AudioFormat? { AudioFormat.of(extension: ext) }
    public var formatLabel: String { format?.label ?? ext.uppercased() }
    public var isLossless: Bool { ["flac", "wav", "aif", "aiff", "alac", "ape", "wv"].contains(ext) || bitrateKbps > 400 }
    public var youtubeID: String? { id.hasPrefix(Song.localPrefix) ? nil : id }

    public var entry: PlaylistEntry {
        PlaylistEntry(id: id, title: title, artist: artist, durationSec: durationSec, thumbnailUrl: thumbnailUrl)
    }
    public var song: Song {
        Song(id: id, title: title, artist: artist, durationSec: durationSec, thumbnailUrl: thumbnailUrl,
             album: album.isEmpty ? nil : album, albumId: albumId, artistId: artistId)
    }
}

/// Les morceaux enregistrés dans le dossier « MeloDyx » de l'appareil, avec leurs corrections.
@MainActor
@Observable
public final class LocalLibrary {

    public private(set) var tracks: [LocalTrack] = [] { didSet { reindex() } }
    /// Position de chaque morceau par identifiant, et les identifiants : retrouvés sans parcourir 2 000 morceaux.
    private var byID: [String: Int] = [:]
    public private(set) var ids: Set<String> = []
    private func reindex() {
        var m = [String: Int](minimumCapacity: tracks.count)
        for (i, t) in tracks.enumerated() where m[t.id] == nil { m[t.id] = i }
        byID = m
        ids = Set(m.keys)
        byName = nil
        cachedSongIndex = nil
        revision &+= 1
    }
    /// Change à chaque modification des morceaux ou des corrections (pour garder des calculs en cache).
    public private(set) var revision = 0
    @ObservationIgnored private var cachedSongIndex: SongIndex?
    /// Les morceaux par titre, artiste et durée (pour reconnaître un son reçu sous un autre identifiant), gardé
    /// jusqu'au prochain changement : avant, il était refait pour chaque morceau reçu pendant une synchronisation.
    public var songIndex: SongIndex {
        if let c = cachedSongIndex { return c }
        let s = SongIndex(tracks.map { ($0.title, $0.artist, $0.durationSec) })
        cachedSongIndex = s
        return s
    }
    /// Morceaux par titre et artiste normalisés, construit à la première recherche (et après chaque changement).
    @ObservationIgnored private var byName: [String: [Int]]?
    public private(set) var edits: [String: TrackEdit] = [:] { didSet { revision &+= 1 } }
    /// Dossier des fichiers audio.
    public let musicFolder: URL
    private let indexFile: URL
    private let editsFile: URL
    /// Morceaux ajoutés depuis la dernière écriture complète, un par ligne. Avant, toute la liste (750 Ko) était réécrite
    /// à chaque morceau reçu : plus de 1 Go écrit pour 2 300 morceaux, signalé par iOS.
    private let journalFile: URL
    @ObservationIgnored private var journaled = 0
    static let journalLimit = 200
    public var onChange: (() -> Void)?

    public init(dataFolder: URL, musicFolder: URL) {
        self.musicFolder = musicFolder
        indexFile = dataFolder.appendingPathComponent("library.json")
        editsFile = dataFolder.appendingPathComponent("track_edits.json")
        journalFile = dataFolder.appendingPathComponent("library-ajouts.jsonl")
        try? FileManager.default.createDirectory(at: musicFolder, withIntermediateDirectories: true)
        Storage.flush()
        if let data = try? Data(contentsOf: indexFile), let list = try? JSONDecoder().decode([LocalTrack].self, from: data) {
            tracks = list
        }
        // Ajouts pas encore dans la liste complète (appli fermée entre-temps) ; une ligne coupée est ignorée
        if let data = try? Data(contentsOf: journalFile) {
            let added = data.split(separator: 10).compactMap { try? JSONDecoder().decode(LocalTrack.self, from: Data($0)) }
            var list = tracks
            for t in added { list.removeAll { $0.id == t.id || $0.fileName == t.fileName }; list.append(t) }
            tracks = list
            persist()
        }
        if let o = Storage.readJSON(editsFile) as? [String: Any] { edits = EditsCodec.decode(o) }
    }

    public func url(of t: LocalTrack) -> URL { musicFolder.appendingPathComponent(t.fileName) }
    public func track(_ id: String) -> LocalTrack? { byID[id].map { tracks[$0] } }
    public func contains(_ id: String) -> Bool { byID[id] != nil }

    /// Le fichier de ce son : par identifiant, sinon le même son sous un autre identifiant (même titre, artiste et
    /// durée à 3 s près, autre vidéo YouTube d'une autre playlist) : un son = un seul fichier.
    public func track(for song: Song) -> LocalTrack? {
        if let t = track(song.id) { return t }
        guard !song.title.isEmpty else { return nil }
        if byName == nil {
            var m: [String: [Int]] = [:]
            for (i, t) in tracks.enumerated() { m[TextTools.norm(t.title) + "|" + TextTools.norm(t.artist), default: []].append(i) }
            byName = m
        }
        let key = TextTools.norm(song.title) + "|" + TextTools.norm(song.artist)
        return byName?[key]?.lazy.map { self.tracks[$0] }.first { abs($0.durationSec - song.durationSec) <= 3 }
    }

    /// Le morceau tel qu'affiché, corrections appliquées.
    public func display(_ t: LocalTrack) -> LocalTrack {
        guard let e = edits[t.fileName] else { return t }
        var x = t
        if let v = e.title { x.title = v }
        if let v = e.artist { x.artist = v }
        if let v = e.album { x.album = v }
        if let v = e.year { x.year = v }
        return x
    }

    public var displayTracks: [LocalTrack] { tracks.map(display) }

    public func add(_ t: LocalTrack) {
        tracks.removeAll { $0.id == t.id || $0.fileName == t.fileName }
        tracks.append(t)
        journaled += 1
        guard journaled < Self.journalLimit, let line = try? JSONEncoder().encode(t) else { persist(); return }
        Storage.appendLater(journalFile, line)
        onChange?()
    }

    public func update(_ id: String, _ f: (inout LocalTrack) -> Void) {
        guard let i = tracks.firstIndex(where: { $0.id == id }) else { return }
        f(&tracks[i])
        persist()
    }

    /// Redonne leur identité à des fichiers retrouvés chez un autre appareil (voir [LostTracks]), en un seul enregistrement.
    public func adopt(_ found: [String: TrackInfo]) {
        guard !found.isEmpty else { return }
        tracks = tracks.map { t in
            guard let i = found[t.id] else { return t }
            var n = t
            n.id = i.id
            n.addedAt = i.added > 0 ? i.added : t.addedAt
            n.thumbnailUrl = t.thumbnailUrl ?? i.thumb
            return n
        }
        persist()
    }

    /// Supprime le fichier et sa fiche.
    public func delete(_ ids: Set<String>) {
        for t in tracks where ids.contains(t.id) { try? FileManager.default.removeItem(at: url(of: t)) }
        tracks.removeAll { ids.contains($0.id) }
        persist()
    }

    public func forget(_ id: String) { tracks.removeAll { $0.id == id }; persist() }

    public func setEdit(_ fileName: String, _ e: TrackEdit) {
        var clean = e
        clean.title = e.title?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        clean.artist = e.artist?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        clean.album = e.album?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        clean.year = e.year.flatMap { (1...9999).contains($0) ? $0 : nil }
        clean.at = nowMillis()
        edits[fileName] = clean.isEmpty ? nil : clean
        persistEdits()
    }

    public func resetEdit(_ fileName: String) { edits[fileName] = nil; persistEdits() }

    public func replaceEdits(_ e: [String: TrackEdit]) { edits = e; persistEdits() }

    public var totalBytes: Int64 { tracks.reduce(0) { $0 + $1.sizeBytes } }

    /// Fichiers du dossier qui ne sont pas (encore) dans la bibliothèque : déposés à la main, reçus…
    public func unknownFiles() -> [URL] {
        let known = Set(tracks.map(\.fileName))
        let items = (try? FileManager.default.contentsOfDirectory(at: musicFolder, includingPropertiesForKeys: nil)) ?? []
        return items.filter { !known.contains($0.lastPathComponent) && LocalLibrary.audioExtensions.contains($0.pathExtension.lowercased()) }
    }

    /// Fiches dont le fichier a disparu.
    public func missingFiles() -> [LocalTrack] {
        tracks.filter { !FileManager.default.fileExists(atPath: url(of: $0).path) }
    }

    public static let audioExtensions: Set<String> = ["m4a", "mp4", "aac", "mp3", "opus", "ogg", "webm", "flac", "wav", "aif", "aiff", "caf", "alac"]

    private func persist() {
        // Encodage et écriture (750 Ko pour 2 500 morceaux) hors du fil principal
        let snapshot = tracks
        journaled = 0
        Storage.writeLater(indexFile, clearing: journalFile) {
            let e = JSONEncoder(); e.outputFormatting = [.sortedKeys]
            return try? e.encode(snapshot)
        }
        onChange?()
    }

    private func persistEdits() {
        Storage.writeJSON(EditsCodec.encode(edits), to: editsFile)
        onChange?()
    }
}

/// `track_edits.json` : même format que sur Android (« at » en plus).
public enum EditsCodec {
    public static func encode(_ map: [String: TrackEdit]) -> [String: Any] {
        map.mapValues { e in
            var o: [String: Any] = [:]
            if let v = e.title { o["title"] = v }
            if let v = e.artist { o["artist"] = v }
            if let v = e.album { o["album"] = v }
            if let v = e.year { o["year"] = v }
            if e.at > 0 { o["at"] = e.at }
            return o
        }
    }

    public static func decode(_ o: [String: Any]) -> [String: TrackEdit] {
        o.compactMapValues { any in
            let e = JSON(any)
            guard e.dict != nil else { return nil }
            return TrackEdit(title: e["title"].string?.nilIfEmpty, artist: e["artist"].string?.nilIfEmpty,
                             album: e["album"].string?.nilIfEmpty, year: e["year"].int.flatMap { $0 > 0 ? $0 : nil },
                             at: PlaylistCodec.millis(e["at"]))
        }
    }
}

extension String {
    public var nilIfEmpty: String? { isEmpty ? nil : self }
}
