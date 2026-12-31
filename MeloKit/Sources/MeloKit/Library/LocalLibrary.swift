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

    /// Un champ absent ou abîmé prend sa valeur vide : avant, une seule fiche illisible faisait perdre toute la liste, et chaque
    /// fichier revenait sans son lien YouTube.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        fileName = try c.decode(String.self, forKey: .fileName)
        guard !id.isEmpty, !fileName.isEmpty else { throw DecodingError.dataCorruptedError(forKey: .id, in: c, debugDescription: "vide") }
        func text(_ k: CodingKeys) -> String { (try? c.decode(String.self, forKey: k)) ?? "" }
        func int(_ k: CodingKeys) -> Int { (try? c.decode(Int.self, forKey: k)) ?? 0 }
        title = text(.title); artist = text(.artist); album = text(.album)
        year = int(.year); trackNumber = int(.trackNumber); discNumber = int(.discNumber)
        durationSec = int(.durationSec); bitrateKbps = int(.bitrateKbps)
        sizeBytes = (try? c.decode(Int64.self, forKey: .sizeBytes)) ?? 0
        addedAt = (try? c.decode(Millis.self, forKey: .addedAt)) ?? 0
        thumbnailUrl = try? c.decode(String.self, forKey: .thumbnailUrl)
        albumId = try? c.decode(String.self, forKey: .albumId)
        artistId = try? c.decode(String.self, forKey: .artistId)
        gainDb = try? c.decode(Double.self, forKey: .gainDb)
    }

    struct Lossy: Decodable {
        let value: LocalTrack?
        init(from decoder: Decoder) throws { value = try? LocalTrack(from: decoder) }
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
        let s = SongIndex(tracks: tracks)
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
        load()
    }

    /// La liste existe mais ne peut pas être lue pour l'instant (appareil pas encore déverrouillé) : ni écriture, ni
    /// parcours du dossier (tous les fichiers sembleraient nouveaux). [load] est rappelé plus tard.
    public private(set) var unreadable = false

    public func load() {
        let index = Storage.loadData(indexFile), journal = Storage.loadData(journalFile), fixes = Storage.load(editsFile)
        unreadable = index.locked || journal.locked || fixes.locked
        guard !unreadable else { return }
        var list: [LocalTrack] = []
        if let data = index.data {
            if let l = try? JSONDecoder().decode([LocalTrack.Lossy].self, from: data) { list = l.compactMap(\.value) }
            else { Storage.keepAside(indexFile) }
        }
        edits = EditsCodec.decode(fixes.json as? [String: Any] ?? [:])
        // Ajouts pas encore dans la liste complète (appli fermée entre-temps) ; une ligne coupée est ignorée
        let added = (journal.data ?? Data()).split(separator: 10).compactMap { try? JSONDecoder().decode(LocalTrack.self, from: Data($0)) }
        guard !added.isEmpty else { tracks = list; return }
        let ids = Set(added.map(\.id)), names = Set(added.map(\.fileName))
        list.removeAll { ids.contains($0.id) || names.contains($0.fileName) }
        var seen = Set<String>(), seenNames = Set<String>()
        // Le dernier ajout du même morceau (ou du même fichier) l'emporte
        list += added.reversed().filter { seen.insert($0.id).inserted && seenNames.insert($0.fileName).inserted }.reversed()
        tracks = list
        persist()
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
            for (i, t) in tracks.enumerated() { m[TextTools.titleKey(t.title), default: []].append(i) }
            byName = m
        }
        // Mêmes règles que [SongIndex] : une durée inconnue (0) ne compte pas. Avant, un titre sans durée semblait
        // absent ici et présent là : « à télécharger » pour toujours.
        let artist = TextTools.norm(song.artist)
        let same = (byName?[TextTools.titleKey(song.title)] ?? []).lazy.map { self.tracks[$0] }.filter {
            (abs($0.durationSec - song.durationSec) <= 3 || $0.durationSec == 0 || song.durationSec == 0)
                && TextTools.relatedArtists(TextTools.norm($0.artist), artist)
        }
        return same.min { abs($0.durationSec - song.durationSec) < abs($1.durationSec - song.durationSec) }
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

    /// `quiet` : reçu d'un autre appareil, qui l'a déjà ; pas besoin de relancer une synchronisation pour lui dire.
    public func add(_ t: LocalTrack, quiet: Bool = false) {
        var list = tracks
        if byID[t.id] != nil || !quiet || list.contains(where: { $0.fileName == t.fileName }) {
            list.removeAll { $0.id == t.id || $0.fileName == t.fileName }
        }
        list.append(t)
        tracks = list
        journaled += 1
        if journaled < Self.journalLimit, !unreadable, let line = try? JSONEncoder().encode(t) { Storage.appendLater(journalFile, line) }
        else { write() }
        if !quiet { onChange?() }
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

    /// Fiches « local:… » reconnues parmi des titres connus (voir [LostTracks.match(mine:entries:taken:)]) : elles reprennent
    /// leur identifiant YouTube, le fichier ne bouge pas.
    public func adopt(entries found: [String: PlaylistEntry]) {
        guard !found.isEmpty else { return }
        var used = ids
        tracks = tracks.map { t in
            guard let e = found[t.id], used.insert(e.id).inserted else { return t }
            var n = t
            n.id = e.id
            n.thumbnailUrl = t.thumbnailUrl ?? e.thumbnailUrl
            return n
        }
        persist()
    }

    /// Un nom libre dans le dossier : « nom », sinon « nom (2) »…
    public func freeName(stem: String, ext: String) -> String {
        let base = TextTools.fileStem(stem).nilIfEmpty ?? "morceau"
        let known = Set(tracks.map { $0.fileName.lowercased() })
        func name(_ s: String) -> String { ext.isEmpty ? s : "\(s).\(ext)" }
        func free(_ n: String) -> Bool { !known.contains(n.lowercased()) && !FileManager.default.fileExists(atPath: musicFolder.appendingPathComponent(n).path) }
        if free(name(base)) { return name(base) }
        var k = 2
        while !free(name("\(base) (\(k))")) { k += 1 }
        return name("\(base) (\(k))")
    }

    /// Supprime le fichier et sa fiche.
    public func delete(_ ids: Set<String>) {
        guard !ids.isEmpty else { return }
        for t in tracks where ids.contains(t.id) { try? FileManager.default.removeItem(at: url(of: t)) }
        tracks.removeAll { ids.contains($0.id) }
        persist()
    }

    public func forget(_ id: String) { forget([id]) }
    public func forget(_ ids: Set<String>) {
        guard !ids.isEmpty else { return }
        tracks.removeAll { ids.contains($0.id) }
        persist()
    }

    public func setEdit(_ fileName: String, _ e: TrackEdit) {
        var clean = e
        clean.title = e.title?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        clean.artist = e.artist?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        clean.album = e.album?.trimmingCharacters(in: .whitespaces).nilIfEmpty
        clean.year = e.year.flatMap { (1...9999).contains($0) ? $0 : nil }
        clean.at = nowMillis()
        // Vide : gardée avec sa date (« infos d'origine »), sinon l'ancienne correction revenait de l'autre appareil
        edits[fileName] = clean
        persistEdits()
        onChange?()
    }

    public func resetEdit(_ fileName: String) { setEdit(fileName, TrackEdit()) }
    public func isEdited(_ fileName: String) -> Bool { edits[fileName].map { !$0.isEmpty } ?? false }

    /// Résultat d'une fusion : [onChange] n'est pas prévenu.
    public func replaceEdits(_ e: [String: TrackEdit]) {
        guard e != edits else { return }
        edits = e
        persistEdits()
    }

    public var totalBytes: Int64 { tracks.reduce(0) { $0 + $1.sizeBytes } }

    /// Fichiers du dossier qui ne sont pas (encore) dans la bibliothèque : déposés à la main, reçus…
    public func unknownFiles() -> [URL] {
        listing()?.unknown ?? []
    }

    /// Le dossier lu une seule fois : fichiers inconnus et fiches sans fichier. `nil` si le dossier ne peut pas être lu (ou si la
    /// liste ne l'est pas) : rien n'est alors ajouté ni oublié.
    public func listing() -> (unknown: [URL], missing: [LocalTrack])? {
        guard !unreadable, let items = try? FileManager.default.contentsOfDirectory(at: musicFolder, includingPropertiesForKeys: nil) else { return nil }
        let names = Set(items.map(\.lastPathComponent)), known = Set(tracks.map(\.fileName))
        return (items.filter { !known.contains($0.lastPathComponent) && LocalLibrary.audioExtensions.contains($0.pathExtension.lowercased()) },
                tracks.filter { !names.contains($0.fileName) })
    }

    /// Fichiers renommés à la main (app Fichiers) : même taille et même format qu'une fiche sans fichier, seule dans ce cas.
    /// La fiche suit son fichier, avec son lien YouTube et ses corrections. Renvoie les fichiers reconnus.
    public func followRenamed(unknown: [URL], missing: [LocalTrack]) -> Set<URL> {
        guard !unknown.isEmpty, !missing.isEmpty else { return [] }
        func key(_ size: Int64, _ ext: String) -> String { "\(size)|\(ext.lowercased())" }
        let lost = Dictionary(grouping: missing.filter { $0.sizeBytes > 0 }) { key($0.sizeBytes, $0.ext) }
        let new = Dictionary(grouping: unknown) { u in
            key((try? FileManager.default.attributesOfItem(atPath: u.path)[.size] as? Int64) ?? -1, u.pathExtension)
        }
        var names: [String: String] = [:], done = Set<URL>()
        for (k, l) in lost where l.count == 1 {
            guard let u = new[k], u.count == 1 else { continue }
            names[l[0].id] = u[0].lastPathComponent
            done.insert(u[0])
        }
        guard !names.isEmpty else { return [] }
        var fixes = edits
        tracks = tracks.map { t in
            guard let n = names[t.id] else { return t }
            var x = t; x.fileName = n
            if var e = fixes[t.fileName], !e.isEmpty { e.at = nowMillis(); fixes[n] = e }
            return x
        }
        replaceEdits(fixes)
        persist()
        return done
    }

    /// Fiches dont le fichier a disparu.
    public func missingFiles() -> [LocalTrack] { listing()?.missing ?? [] }

    public static let audioExtensions: Set<String> = ["m4a", "mp4", "aac", "mp3", "opus", "ogg", "webm", "flac", "wav", "aif", "aiff", "caf", "alac"]

    private func persist() { write(); onChange?() }

    private func write() {
        guard !unreadable else { return }
        // Encodage et écriture (750 Ko pour 2 500 morceaux) hors du fil principal
        let snapshot = tracks
        journaled = 0
        Storage.writeLater(indexFile, clearing: journalFile) {
            let e = JSONEncoder(); e.outputFormatting = [.sortedKeys]
            return try? e.encode(snapshot)
        }
    }

    private func persistEdits() {
        guard !unreadable else { return }
        let e = edits
        Storage.writeLater(editsFile) { try? JSONSerialization.data(withJSONObject: EditsCodec.encode(e), options: [.sortedKeys]) }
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
