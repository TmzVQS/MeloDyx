import Foundation
import Observation

/// Écoutes d'un morceau (totaux).
public struct PlayStat: Hashable, Sendable {
    public var entry: PlaylistEntry
    public var count: Int
    public var firstPlayed: Millis
    public var lastPlayed: Millis
}

/// Une écoute datée : la base du récap et des statistiques (DomoTech).
public struct Listen: Hashable, Sendable {
    public var at: Millis
    public var id: String
    public var title: String
    public var artist: String
    public var durationSec: Int
    public init(at: Millis, id: String, title: String, artist: String, durationSec: Int) {
        self.at = at; self.id = id; self.title = title; self.artist = artist; self.durationSec = durationSec
    }
    public var key: String { "\(at)|\(id)" }
}

/// Historique d'écoute, uniquement sur l'appareil (et les appareils de l'utilisateur, par la synchronisation).
/// Une écoute compte après 30 secondes, ou la moitié d'un morceau court. Même format que sur Android :
/// `history.json` (totaux) et `listens.tsv` (une ligne par écoute).
@MainActor
@Observable
public final class HistoryStore {

    public private(set) var stats: [String: PlayStat] = [:]
    /// Toutes les écoutes, triées par date.
    public private(set) var listens: [Listen] = []

    private let file: URL
    private let logFile: URL
    public var onChange: (() -> Void)?

    public init(folder: URL) {
        file = folder.appendingPathComponent("history.json")
        logFile = folder.appendingPathComponent("listens.tsv")
        if let arr = Storage.readJSON(file) as? [Any] {
            stats = Dictionary(HistoryCodec.decodeStats(arr).map { ($0.entry.id, $0) }, uniquingKeysWith: { a, _ in a })
        }
        if let text = try? String(contentsOf: logFile, encoding: .utf8) {
            listens = HistoryCodec.parseTSV(text).sorted { $0.at < $1.at }
        }
    }

    public func record(_ entry: PlaylistEntry, at: Millis = nowMillis()) {
        if var s = stats[entry.id] {
            var e = entry
            if e.thumbnailUrl == nil { e.thumbnailUrl = s.entry.thumbnailUrl }
            s.entry = e; s.count += 1; s.lastPlayed = at
            stats[entry.id] = s
        } else {
            stats[entry.id] = PlayStat(entry: entry, count: 1, firstPlayed: at, lastPlayed: at)
        }
        let l = Listen(at: at, id: entry.id, title: entry.title, artist: entry.artist, durationSec: entry.durationSec)
        listens.append(l)
        append([l])
        persistStats()
        onChange?()
    }

    public func stat(_ id: String) -> PlayStat? { stats[id] }

    public func recent(_ limit: Int) -> [PlayStat] { Array(stats.values.sorted { $0.lastPlayed > $1.lastPlayed }.prefix(limit)) }

    public func top(_ limit: Int) -> [PlayStat] {
        Array(stats.values.sorted { $0.count != $1.count ? $0.count > $1.count : $0.lastPlayed > $1.lastPlayed }.prefix(limit))
    }

    public func listens(from: Millis, to: Millis = .max) -> [Listen] { listens.filter { $0.at >= from && $0.at <= to } }

    public func relink(_ oldID: String, to newID: String) {
        guard oldID != newID, let old = stats[oldID] else { return }
        if var cur = stats[newID] {
            cur.count += old.count
            cur.firstPlayed = min(cur.firstPlayed, old.firstPlayed)
            cur.lastPlayed = max(cur.lastPlayed, old.lastPlayed)
            stats[newID] = cur
        } else {
            var s = old; s.entry.id = newID; stats[newID] = s
        }
        stats[oldID] = nil
        listens = listens.map { var l = $0; if l.id == oldID { l.id = newID }; return l }
        rewriteLog()
        persistStats()
    }

    /// Efface les écoutes depuis `from` ; renvoie le nombre effacé.
    @discardableResult
    public func clear(since from: Millis = 0) -> Int {
        let gone = listens.filter { $0.at >= from }
        if from <= 0 { stats = [:] } else {
            let removed = Dictionary(grouping: gone, by: \.id).mapValues(\.count)
            listens.removeAll { $0.at >= from }
            for (id, n) in removed {
                guard var s = stats[id] else { continue }
                s.count -= n
                if s.count <= 0 { stats[id] = nil } else {
                    s.lastPlayed = listens.last(where: { $0.id == id })?.at ?? min(s.lastPlayed, from - 1)
                    stats[id] = s
                }
            }
        }
        if from <= 0 { listens = [] }
        rewriteLog()
        persistStats()
        onChange?()
        return gone.count
    }

    // MARK: - Sauvegarde et fusion

    public func exportStats() -> [[String: Any]] { HistoryCodec.encodeStats(Array(stats.values)) }
    public func exportListens() -> [[Any]] { listens.map { [$0.at, $0.id, $0.title, $0.artist, $0.durationSec] } }

    /// Fusion d'écoutes venues d'ailleurs : celles déjà présentes (même date, même titre) ne sont pas doublées.
    public func merge(stats incoming: [PlayStat], listens incomingListens: [Listen]) {
        let merged = Merge.history(local: Array(stats.values), localListens: listens,
                                   remote: incoming, remoteListens: incomingListens)
        stats = Dictionary(merged.stats.map { ($0.entry.id, $0) }, uniquingKeysWith: { a, _ in a })
        if merged.listens.count != listens.count {
            listens = merged.listens
            rewriteLog()
        }
        persistStats()
        onChange?()
    }

    private func append(_ list: [Listen]) {
        let text = list.map(HistoryCodec.tsvLine).joined()
        if let h = try? FileHandle(forWritingTo: logFile) {
            h.seekToEndOfFile(); h.write(Data(text.utf8)); try? h.close()
        } else {
            try? FileManager.default.createDirectory(at: logFile.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? Data(text.utf8).write(to: logFile, options: .atomic)
        }
    }

    private func rewriteLog() {
        try? Data(listens.map(HistoryCodec.tsvLine).joined().utf8).write(to: logFile, options: .atomic)
    }

    private func persistStats() { Storage.writeJSON(HistoryCodec.encodeStats(Array(stats.values)), to: file) }
}

public enum HistoryCodec {
    public static func encodeStats(_ list: [PlayStat]) -> [[String: Any]] {
        list.sorted { $0.lastPlayed > $1.lastPlayed }.map { s in
            ["id": s.entry.id, "title": s.entry.title, "artist": s.entry.artist, "dur": s.entry.durationSec,
             "thumb": s.entry.thumbnailUrl ?? "", "n": s.count, "first": s.firstPlayed, "last": s.lastPlayed]
        }
    }

    public static func decodeStats(_ arr: [Any]) -> [PlayStat] {
        arr.compactMap { any in
            let o = JSON(any)
            guard let id = o["id"].string, !id.isEmpty else { return nil }
            let e = PlaylistEntry(id: id, title: o["title"].string ?? "", artist: o["artist"].string ?? "",
                                  durationSec: o["dur"].int ?? 0, thumbnailUrl: o["thumb"].string.flatMap { $0.isEmpty ? nil : $0 })
            return PlayStat(entry: e, count: max(1, o["n"].int ?? 1), firstPlayed: PlaylistCodec.millis(o["first"]),
                            lastPlayed: PlaylistCodec.millis(o["last"]))
        }
    }

    /// `[[date, id, titre, artiste, durée], …]` (format des sauvegardes).
    public static func decodeListens(_ arr: [Any]) -> [Listen] {
        arr.compactMap { any in
            let a = JSON(any)
            let at = PlaylistCodec.millis(a[0])
            guard at > 0, let id = a[1].string, !id.isEmpty else { return nil }
            return Listen(at: at, id: id, title: a[2].string ?? "", artist: a[3].string ?? "", durationSec: a[4].int ?? 0)
        }
    }

    static func clean(_ s: String) -> String {
        s.replacingOccurrences(of: "\t", with: " ").replacingOccurrences(of: "\n", with: " ").replacingOccurrences(of: "\r", with: " ")
    }

    static func tsvLine(_ l: Listen) -> String { "\(l.at)\t\(clean(l.id))\t\(l.durationSec)\t\(clean(l.artist))\t\(clean(l.title))\n" }

    static func parseTSV(_ text: String) -> [Listen] {
        text.split(separator: "\n").compactMap { line in
            let p = line.split(separator: "\t", maxSplits: 4, omittingEmptySubsequences: false)
            guard p.count == 5, let at = Millis(p[0]) else { return nil }
            return Listen(at: at, id: String(p[1]), title: String(p[4]), artist: String(p[3]), durationSec: Int(p[2]) ?? 0)
        }
    }
}
