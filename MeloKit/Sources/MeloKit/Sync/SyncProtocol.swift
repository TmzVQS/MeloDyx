import CryptoKit
import Foundation

/// Synchronisation entre les MeloDyx d'une même personne (iPhone, Android, Mac, Linux, Windows), par le Wi-Fi.
/// Description complète : docs/SYNCHRO.md. En bref :
/// - découverte Bonjour `_melodyx._tcp` ; jumelage une fois par QR code (`melodyx://jumeler?…`, clé de 32 octets) ;
/// - chaque requête est signée (HMAC-SHA256 avec la clé du jumelage) ; les données (playlists, écoutes…) voyagent
///   chiffrées (AES-256-GCM) ; les fichiers audio, eux, sont signés mais pas chiffrés ;
/// - `POST /v1/synchro` : chacun envoie ses données, l'autre fusionne (rien n'est perdu) et renvoie le résultat ;
/// - `POST /v1/souhaits` + `GET`/`PUT /v1/morceaux/{id}` : échange des morceaux téléchargés.
public enum SyncProtocol {
    public static let serviceType = "_melodyx._tcp"
    public static let version = 1
    /// Ports fixes : l'adresse d'un appareil ne change pas d'un lancement à l'autre.
    public static let iPhonePort: UInt16 = 47412
    public static let maxClockSkew: TimeInterval = 600
    /// Un morceau (GET/PUT /v1/morceaux/…) peut partir plus tard : transferts d'arrière-plan d'iOS.
    public static let maxTransferDelay: TimeInterval = 24 * 3600

    /// Clé de jumelage aléatoire.
    public static func newKey() -> Data { SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) } }

    public static func sha256Hex(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }

    /// Signature d'une requête : méthode, chemin (avec la requête), heure (ms), empreinte du corps.
    public static func signature(key: Data, method: String, path: String, time: String, bodySHA: String) -> String {
        let msg = "\(method.uppercased())\n\(path)\n\(time)\n\(bodySHA)"
        let mac = HMAC<SHA256>.authenticationCode(for: Data(msg.utf8), using: SymmetricKey(data: key))
        return Data(mac).base64URL
    }

    /// Comparaison en temps constant : la durée de la réponse n'apprend rien sur la bonne signature.
    public static func same(_ a: String, _ b: String) -> Bool {
        let x = Array(a.utf8), y = Array(b.utf8)
        guard x.count == y.count else { return false }
        return zip(x, y).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }

    public static func seal(_ plain: Data, key: Data) throws -> Data {
        try AES.GCM.seal(plain, using: SymmetricKey(data: key)).combined!
    }

    public static func open(_ sealed: Data, key: Data) throws -> Data {
        try AES.GCM.open(AES.GCM.SealedBox(combined: sealed), using: SymmetricKey(data: key))
    }

    public static let emptySHA = sha256Hex(Data())
}

/// Un appareil jumelé.
public struct Peer: Codable, Hashable, Identifiable, Sendable {
    public var id: String
    public var name: String
    public var platform: String
    public var key: Data
    public var host: String?
    public var ip: String?
    public var port: Int?
    public var lastSync: Date?
    public var lastSeen: Date?
    /// Envoyer mes morceaux à cet appareil (absent = oui).
    public var sendTracks: Bool?
    /// Recevoir les morceaux de cet appareil (absent = oui).
    public var receiveTracks: Bool?
    public var send: Bool { get { sendTracks ?? true } set { sendTracks = newValue } }
    public var receive: Bool { get { receiveTracks ?? true } set { receiveTracks = newValue } }

    public init(id: String, name: String, platform: String, key: Data, host: String? = nil, ip: String? = nil, port: Int? = nil) {
        self.id = id; self.name = name; self.platform = platform; self.key = key; self.host = host; self.ip = ip; self.port = port
    }

    /// Lien de jumelage affiché en QR code par l'appareil qui attend.
    public static func pairingLink(me: DeviceInfo, host: String, ip: String, port: Int, key: Data) -> String {
        var c = URLComponents()
        c.scheme = "melodyx"; c.host = "jumeler"
        c.queryItems = [.init(name: "n", value: me.name), .init(name: "id", value: me.id), .init(name: "pf", value: me.platform),
                        .init(name: "h", value: host), .init(name: "ip", value: ip), .init(name: "p", value: String(port)),
                        .init(name: "k", value: key.base64URL), .init(name: "v", value: String(SyncProtocol.version))]
        return c.url!.absoluteString
    }

    public static func fromPairingLink(_ s: String) -> Peer? {
        guard let c = URLComponents(string: s.trimmingCharacters(in: .whitespacesAndNewlines)), c.scheme == "melodyx", c.host == "jumeler"
        else { return nil }
        let q = Dictionary((c.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { a, _ in a })
        guard let id = q["id"], !id.isEmpty, let k = q["k"].flatMap(Data.init(base64URL:)), k.count == 32 else { return nil }
        return Peer(id: id, name: q["n"] ?? "Appareil", platform: q["pf"] ?? "", key: k, host: q["h"], ip: q["ip"],
                    port: q["p"].flatMap(Int.init))
    }
}

/// Un morceau tel que décrit à un autre appareil.
public struct TrackInfo: Codable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var size: Int64
    public var title: String
    public var artist: String
    public var album: String
    public var year: Int
    public var dur: Int
    public var ext: String
    public var added: Millis
    public var thumb: String?
    public var track: Int?
    public var disc: Int?

    public init(_ t: LocalTrack) {
        id = t.id; name = t.fileName; size = t.sizeBytes; title = t.title; artist = t.artist; album = t.album; year = t.year
        dur = t.durationSec; ext = t.ext; added = t.addedAt; thumb = t.thumbnailUrl; track = t.trackNumber; disc = t.discNumber
    }

    /// Un champ absent ou abîmé (autre version de MeloDyx) ne fait pas échouer toute la synchronisation.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        guard !id.isEmpty else { throw DecodingError.dataCorruptedError(forKey: .id, in: c, debugDescription: "vide") }
        func text(_ k: CodingKeys) -> String { (try? c.decode(String.self, forKey: k)) ?? "" }
        name = text(.name); title = text(.title); artist = text(.artist); album = text(.album)
        let e = text(.ext).lowercased()
        ext = e.isEmpty ? (name as NSString).pathExtension.lowercased() : e
        size = (try? c.decode(Int64.self, forKey: .size)) ?? 0
        year = (try? c.decode(Int.self, forKey: .year)) ?? 0
        dur = (try? c.decode(Int.self, forKey: .dur)) ?? 0
        added = (try? c.decode(Millis.self, forKey: .added)) ?? 0
        thumb = try? c.decode(String.self, forKey: .thumb)
        track = try? c.decode(Int.self, forKey: .track)
        disc = try? c.decode(Int.self, forKey: .disc)
    }

    private struct Lossy: Decodable {
        let value: TrackInfo?
        init(from decoder: Decoder) throws { value = try? TrackInfo(from: decoder) }
    }

    public static func decodeList(_ data: Data) throws -> [TrackInfo] {
        try JSONDecoder().decode([Lossy].self, from: data).compactMap(\.value)
    }

    public func localTrack(fileName: String, size: Int64) -> LocalTrack {
        LocalTrack(id: id, fileName: fileName, title: title, artist: artist, album: album, year: year, trackNumber: track ?? 0,
                   discNumber: disc ?? 0, durationSec: dur, sizeBytes: size, addedAt: added, thumbnailUrl: thumb)
    }
}

/// Où un appareil prend les morceaux qui lui manquent.
public enum TrackSource: String, Codable, CaseIterable, Sendable {
    /// Seulement depuis YouTube (par internet).
    case internet
    /// Seulement depuis mes autres appareils, par le Wi-Fi.
    case wifi
    /// Depuis mes appareils d'abord, sinon YouTube.
    case both

    public var label: String {
        switch self {
        case .internet: return "Par l'\(DeviceWord.name) lui-même (YouTube)"
        case .wifi: return "Par mon ordinateur (Wi-Fi)"
        case .both: return "Mon ordinateur, sinon l'\(DeviceWord.name)"
        }
    }
}

/// Quels morceaux des autres appareils recevoir.
public enum TrackScope: String, Codable, CaseIterable, Sendable {
    /// Ceux des playlists et des favoris.
    case playlists
    /// Tous les morceaux de mes appareils.
    case all
    /// Aucun (seulement les playlists, l'historique…).
    case none

    public var label: String {
        switch self {
        case .playlists: return "Ceux de mes playlists et favoris"
        case .all: return "Tous les morceaux de mes appareils"
        case .none: return "Aucun (seulement les listes)"
        }
    }
}

public struct SyncSettings: Codable, Hashable, Sendable {
    public var enabled = true
    public var source: TrackSource = .both
    public var scope: TrackScope = .all
    public init() {}
}

/// Les morceaux d'un appareil reconnus par leur contenu (titre, version, artiste, durée à 3 s près) ou par leur fichier
/// (même taille au caractère près, même durée) : un même son n'a pas toujours le même identifiant ni les mêmes infos
/// d'un appareil à l'autre (fichiers importés, autre vidéo YouTube, « A » et « A, B »).
public struct SongIndex: Sendable {
    private var map: [String: [(artist: String, dur: Int)]] = [:]
    private var files: [String: [Int]] = [:]
    public init() {}
    public init(_ items: [(title: String, artist: String, dur: Int)]) {
        for i in items { add(title: i.title, artist: i.artist, dur: i.dur) }
    }
    public init(tracks: [LocalTrack]) {
        for t in tracks { add(title: t.title, artist: t.artist, dur: t.durationSec, size: t.sizeBytes, ext: t.ext) }
    }

    /// Taille et format, pour reconnaître le même fichier. Pas le MP3 ni le WAV : à débit constant, deux morceaux
    /// différents de même durée peuvent avoir exactement la même taille.
    static func fileKey(size: Int64, ext: String) -> String? {
        guard size > 100_000, ["m4a", "mp4", "opus", "ogg", "webm", "flac"].contains(ext.lowercased()) else { return nil }
        return "\(size)|\(ext.lowercased())"
    }

    public mutating func add(title: String, artist: String, dur: Int, size: Int64 = 0, ext: String = "") {
        map[TextTools.titleKey(title), default: []].append((TextTools.norm(artist), dur))
        if let k = Self.fileKey(size: size, ext: ext) { files[k, default: []].append(dur) }
    }

    public func has(title: String, artist: String, dur: Int, size: Int64 = 0, ext: String = "") -> Bool {
        if let k = Self.fileKey(size: size, ext: ext), let ds = files[k], ds.contains(where: { abs($0 - dur) <= 1 }) { return true }
        guard !title.trimmingCharacters(in: .whitespaces).isEmpty, let same = map[TextTools.titleKey(title)] else { return false }
        let a = TextTools.norm(artist)
        return same.contains { (abs($0.dur - dur) <= 3 || $0.dur == 0 || dur == 0) && TextTools.relatedArtists($0.artist, a) }
    }

    public func has(_ t: TrackInfo) -> Bool { has(title: t.title, artist: t.artist, dur: t.dur, size: t.size, ext: t.ext) }
}

/// Fichiers dont l'origine est perdue (« local:… » : dossier recopié d'une autre installation, bibliothèque refaite) mais
/// que l'autre appareil connaît : même fichier, même nom, ou même titre et artiste, et même durée à 3 s près.
/// Sans ça, le titre restait « à télécharger » pour toujours alors que son fichier est là.
public enum LostTracks {
    /// « Artiste - Titre (2) » : un numéro ajouté parce que le nom était pris ne compte pas.
    static func stem(_ n: String) -> String {
        (n as NSString).deletingPathExtension.precomposedStringWithCanonicalMapping.lowercased()
            .replacingOccurrences(of: #" \(\d{1,3}\)$"#, with: "", options: .regularExpression)
    }

    /// Ancien identifiant → fiche de l'autre appareil. Chaque identifiant ne sert qu'une fois.
    public static func match(mine: [LocalTrack], theirs: [TrackInfo]) -> [String: TrackInfo] {
        let lost = mine.filter { $0.id.hasPrefix(Song.localPrefix) }
        guard !lost.isEmpty else { return [:] }
        func song(_ t: String, _ a: String) -> String { "\(t)|\(a)".precomposedStringWithCanonicalMapping.lowercased() }
        var used = Set(mine.map(\.id)), byFile: [String: [TrackInfo]] = [:], byStem: [String: [TrackInfo]] = [:], bySong: [String: [TrackInfo]] = [:]
        for t in theirs where !t.id.hasPrefix(Song.localPrefix) && !used.contains(t.id) {
            if let k = SongIndex.fileKey(size: t.size, ext: t.ext) { byFile[k, default: []].append(t) }
            byStem[stem(t.name), default: []].append(t)
            if !t.title.isEmpty { bySong[song(t.title, t.artist), default: []].append(t) }
        }
        var out: [String: TrackInfo] = [:]
        for m in lost {
            func fits(_ t: TrackInfo) -> Bool { !used.contains(t.id) && t.dur > 0 && abs(t.dur - m.durationSec) <= 3 }
            let file = SongIndex.fileKey(size: m.sizeBytes, ext: m.ext).flatMap { byFile[$0]?.first { fits($0) && abs($0.dur - m.durationSec) <= 1 } }
            guard let t = file ?? byStem[stem(m.fileName)]?.first(where: fits) ?? bySong[song(m.title, m.artist)]?.first(where: fits) else { continue }
            used.insert(t.id)
            out[m.id] = t
        }
        return out
    }

    /// Même chose avec les titres que l'appareil connaît lui-même (playlists, historique) : un fichier devenu « local:… »
    /// retrouve son lien YouTube au lieu d'être retéléchargé en double. `taken` : identifiants à ne pas redonner (supprimés).
    public static func match(mine: [LocalTrack], entries: [PlaylistEntry], taken: Set<String>) -> [String: PlaylistEntry] {
        let lost = mine.filter { $0.id.hasPrefix(Song.localPrefix) }
        guard !lost.isEmpty else { return [:] }
        func song(_ t: String, _ a: String) -> String { "\(t)|\(a)".precomposedStringWithCanonicalMapping.lowercased() }
        var used = taken.union(mine.map(\.id))
        var byStem: [String: [LocalTrack]] = [:], bySong: [String: [LocalTrack]] = [:]
        // Le fichier d'origine avant une copie numérotée, puis le plus ancien
        for m in lost.sorted(by: { ($0.fileName.count, $0.addedAt, $0.id) < ($1.fileName.count, $1.addedAt, $1.id) }) {
            byStem[stem(m.fileName), default: []].append(m)
            if !m.title.isEmpty { bySong[song(m.title, m.artist), default: []].append(m) }
        }
        var out: [String: PlaylistEntry] = [:]
        for e in entries where !e.isLocalOnly && e.durationSec > 0 && !e.title.trimmingCharacters(in: .whitespaces).isEmpty && !used.contains(e.id) {
            func fits(_ m: LocalTrack) -> Bool { out[m.id] == nil && m.durationSec > 0 && abs(m.durationSec - e.durationSec) <= 3 }
            guard let m = byStem[stem(e.song.fileName(extension: "m4a"))]?.first(where: fits) ?? bySong[song(e.title, e.artist)]?.first(where: fits) else { continue }
            used.insert(e.id)
            out[m.id] = e
        }
        return out
    }
}

/// Ce qu'un appareil veut recevoir parmi les morceaux d'un autre.
public enum SyncWants {
    public static func wanted(scope: TrackScope, mine: Set<String>, songs: SongIndex = SongIndex(), theirs: [TrackInfo], playlists: [LocalPlaylist],
                              canPlay: (String) -> Bool = { _ in true }) -> [TrackInfo] {
        if scope == .none { return [] }
        let listed = Set(playlists.filter { $0.deletedAt == 0 && !$0.isSmart }.flatMap { $0.entries.map(\.id) })
        var missing = theirs.filter { !mine.contains($0.id) && canPlay($0.ext) && (scope == .all || listed.contains($0.id)) && !songs.has($0) }
        // Deux copies du même son chez l'autre : une seule est prise (celle des playlists d'abord, puis celle qui a son lien
        // YouTube). Avant, les deux arrivaient : c'est ainsi que les doublons du Mac passaient sur l'iPad.
        func rank(_ t: TrackInfo) -> Int { listed.contains(t.id) ? 0 : t.id.hasPrefix(Song.localPrefix) ? 2 : 1 }
        var taken = SongIndex(), keep = Set<Int>()
        for (i, t) in missing.enumerated().sorted(by: { (rank($0.element), $0.offset) < (rank($1.element), $1.offset) }) {
            // Dans des playlists sous les deux identifiants : les deux restent
            if rank(t) > 0 && taken.has(t) { continue }
            keep.insert(i)
            taken.add(title: t.title, artist: t.artist, dur: t.dur, size: t.size, ext: t.ext)
        }
        missing = missing.enumerated().filter { keep.contains($0.offset) }.map(\.element)
        return missing
    }
}

extension Data {
    public var base64URL: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public init?(base64URL s: String) {
        var b = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b.count % 4 != 0 { b += "=" }
        self.init(base64Encoded: b)
    }
}
