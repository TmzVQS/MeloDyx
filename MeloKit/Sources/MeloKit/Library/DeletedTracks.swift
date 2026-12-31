import Foundation

/// Morceau supprimé par l'utilisateur, transmis aux autres appareils pour qu'ils le suppriment aussi
/// (« deletedTracks » des sauvegardes, même format sur ordinateur et Android). Oublié au bout d'un an.
public struct DeletedTrack: Codable, Hashable, Sendable {
    public var id: String
    public var title: String
    public var artist: String
    public var dur: Int
    public var at: Millis

    /// Un an : après 8 jours, un appareil resté éteint plus longtemps ramenait les morceaux supprimés sur tous les autres.
    public static let keepDays: Int64 = 365

    public init(id: String, title: String, artist: String, dur: Int, at: Millis = nowMillis()) {
        self.id = id; self.title = title; self.artist = artist; self.dur = dur; self.at = at
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        title = (try? c.decode(String.self, forKey: .title)) ?? ""
        artist = (try? c.decode(String.self, forKey: .artist)) ?? ""
        dur = (try? c.decode(Int.self, forKey: .dur)) ?? 0
        at = try c.decode(Millis.self, forKey: .at)
    }

    /// Ce morceau (identifiant, ou même titre, artiste et durée à 3 s près), s'il était là avant la suppression.
    public func covers(id other: String, title t: String, artist a: String, dur d: Int, added: Millis) -> Bool {
        guard added < at else { return false }
        if other == id { return true }
        return !title.isEmpty && TextTools.titleKey(t) == TextTools.titleKey(title) && TextTools.norm(a) == TextTools.norm(artist)
            && (d == 0 || dur == 0 || abs(d - dur) <= 3)
    }

    /// Deux listes réunies (la suppression la plus récente par morceau), sans celles de plus d'un an.
    public static func merge(_ a: [DeletedTrack], _ b: [DeletedTrack], now: Millis = nowMillis()) -> [DeletedTrack] {
        let limit = now - keepDays * 86_400_000
        var out: [DeletedTrack] = []
        var place: [String: Int] = [:]
        for d in a + b where d.at >= limit && !d.id.isEmpty {
            if let i = place[d.id] { if d.at > out[i].at { out[i] = d } } else { place[d.id] = out.count; out.append(d) }
        }
        return out
    }

    public static func decode(_ raw: Any?) -> [DeletedTrack] {
        guard let raw, JSONSerialization.isValidJSONObject(raw), let d = try? JSONSerialization.data(withJSONObject: raw) else { return [] }
        return (try? JSONDecoder().decode([Lossy].self, from: d))?.compactMap(\.value) ?? []
    }

    public var json: [String: Any] { ["id": id, "title": title, "artist": artist, "dur": dur, "at": at] }

    private struct Lossy: Decodable {
        let value: DeletedTrack?
        init(from decoder: Decoder) throws { value = try? DeletedTrack(from: decoder) }
    }
}

/// Les morceaux supprimés rangés pour une recherche immédiate : même réponse que `contains { $0.covers(…) }`
/// sur toute la liste, sans comparer chaque morceau à chaque suppression.
public struct DeletedIndex: Sendable {
    /// Date de suppression la plus récente par identifiant.
    private var byID: [String: Millis] = [:]
    /// Par titre et artiste normalisés : (date, durée) de chaque suppression qui a un titre.
    private var byKey: [String: [(at: Millis, dur: Int)]] = [:]
    /// Doublons retirés (sans titre) : la suppression ne vaut que si une autre copie est là.
    private var copies: [String: Millis] = [:]
    public let isEmpty: Bool

    public init(_ list: [DeletedTrack]) {
        isEmpty = list.isEmpty
        for d in list {
            byID[d.id] = max(byID[d.id] ?? .min, d.at)
            if d.title.isEmpty { copies[d.id] = max(copies[d.id] ?? .min, d.at) }
            if !d.title.isEmpty { byKey[Self.key(d.title, d.artist), default: []].append((d.at, d.dur)) }
        }
    }

    private static func key(_ t: String, _ a: String) -> String { TextTools.titleKey(t) + "|" + TextTools.norm(a) }

    public func deletedAt(_ id: String) -> Millis? { byID[id] }

    /// Supprimé seulement comme doublon : à n'effacer ici que si une autre copie du même son y est aussi.
    public func onlyAsCopy(id: String, title: String, artist: String, dur: Int, added: Millis) -> Bool {
        guard let c = copies[id], added < c, byID[id] == c else { return false }
        return !(byKey[Self.key(title, artist)] ?? []).contains { added < $0.at && (dur == 0 || $0.dur == 0 || abs(dur - $0.dur) <= 3) }
    }

    public func covers(id: String, title: String, artist: String, dur: Int, added: Millis) -> Bool {
        if isEmpty { return false }
        if let at = byID[id], added < at { return true }
        guard let list = byKey[Self.key(title, artist)] else { return false }
        return list.contains { added < $0.at && (dur == 0 || $0.dur == 0 || abs(dur - $0.dur) <= 3) }
    }
}
