import Foundation

/// Morceau supprimé par l'utilisateur, transmis aux autres appareils pour qu'ils le suppriment aussi
/// (« deletedTracks » des sauvegardes, même format sur ordinateur et Android). Oublié au bout de 8 jours.
public struct DeletedTrack: Codable, Hashable, Sendable {
    public var id: String
    public var title: String
    public var artist: String
    public var dur: Int
    public var at: Millis

    public static let keepDays: Int64 = 8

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
        return !title.isEmpty && TextTools.norm(t) == TextTools.norm(title) && TextTools.norm(a) == TextTools.norm(artist)
            && (d == 0 || dur == 0 || abs(d - dur) <= 3)
    }

    /// Deux listes réunies (la suppression la plus récente par morceau), sans celles de plus de 8 jours.
    public static func merge(_ a: [DeletedTrack], _ b: [DeletedTrack], now: Millis = nowMillis()) -> [DeletedTrack] {
        let limit = now - keepDays * 86_400_000
        var out: [DeletedTrack] = []
        for d in a + b where d.at >= limit && !d.id.isEmpty {
            if let i = out.firstIndex(where: { $0.id == d.id }) { if d.at > out[i].at { out[i] = d } } else { out.append(d) }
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
    public let isEmpty: Bool

    public init(_ list: [DeletedTrack]) {
        isEmpty = list.isEmpty
        for d in list {
            byID[d.id] = max(byID[d.id] ?? .min, d.at)
            if !d.title.isEmpty { byKey[Self.key(d.title, d.artist), default: []].append((d.at, d.dur)) }
        }
    }

    private static func key(_ t: String, _ a: String) -> String { TextTools.norm(t) + "|" + TextTools.norm(a) }

    public func covers(id: String, title: String, artist: String, dur: Int, added: Millis) -> Bool {
        if isEmpty { return false }
        if let at = byID[id], added < at { return true }
        guard let list = byKey[Self.key(title, artist)] else { return false }
        return list.contains { added < $0.at && (dur == 0 || $0.dur == 0 || abs(dur - $0.dur) <= 3) }
    }
}
