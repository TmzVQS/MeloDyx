import CryptoKit
import Foundation

public struct LyricLine: Hashable, Sendable {
    public var timeMs: Int
    public var text: String
}

/// Paroles d'un morceau : synchronisées si possible, sinon texte brut.
public struct Lyrics: Sendable {
    public init(synced: [LyricLine]? = nil, plain: String? = nil) { self.synced = synced; self.plain = plain }
    public var synced: [LyricLine]?
    public var plain: String?
    public var isEmpty: Bool { (synced?.isEmpty ?? true) && (plain?.isEmpty ?? true) }

    /// Ligne en cours à la position donnée.
    public func index(at ms: Int) -> Int? {
        guard let s = synced, !s.isEmpty else { return nil }
        return s.lastIndex { $0.timeMs <= ms }
    }
}

/// Paroles via LRCLIB (base libre, sans compte) : seuls titre, artiste et durée sont envoyés.
/// Gardées sur l'appareil pour l'écoute hors ligne ; une absence est mémorisée une semaine.
public actor LyricsService {
    private let folder: URL
    private let session: URLSession

    public init(folder: URL, session: URLSession = .shared) {
        self.folder = folder
        self.session = session
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    public func get(title: String, artist: String, durationSec: Int, allowNetwork: Bool) async -> Lyrics? {
        let cache = folder.appendingPathComponent(Self.key(title, artist) + ".json")
        if let data = try? Data(contentsOf: cache) {
            let cached = Self.decode(data)
            let age = (try? cache.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate)
                .map { Date().timeIntervalSince($0) } ?? 0
            let stale = cached == nil && age > 7 * 86400
            if !stale || !allowNetwork { return cached }
        }
        guard allowNetwork else { return nil }
        do {
            let found = try await fetch(title: title, artist: artist, durationSec: durationSec)
            // On mémorise aussi « pas de paroles » pour ne pas redemander à chaque écoute
            try? Self.encode(found ?? Lyrics()).write(to: cache, options: .atomic)
            return found
        } catch {
            return nil
        }
    }

    func fetch(title: String, artist: String, durationSec: Int) async throws -> Lyrics? {
        let t = TextTools.cleanTitle(title)
        let a = TextTools.mainArtist(artist)
        if !a.isEmpty {
            var c = URLComponents(string: "https://lrclib.net/api/get")!
            c.queryItems = [.init(name: "track_name", value: t), .init(name: "artist_name", value: a)]
            if durationSec > 0 { c.queryItems!.append(.init(name: "duration", value: String(durationSec))) }
            if let data = try await call(c.url!), let l = Self.parse(try JSON(data: data)), !l.isEmpty {
                return l
            }
        }
        var c = URLComponents(string: "https://lrclib.net/api/search")!
        c.queryItems = [.init(name: "q", value: [a, t].filter { !$0.isEmpty }.joined(separator: " "))]
        guard let data = try await call(c.url!) else { return nil }
        let candidates = try JSON(data: data).array
        let best = candidates.sorted { x, y in
            let xs = (x["syncedLyrics"].string ?? "").isEmpty ? 1 : 0
            let ys = (y["syncedLyrics"].string ?? "").isEmpty ? 1 : 0
            if xs != ys { return xs < ys }
            let dx = abs((x["duration"].raw as? Double ?? 0) - Double(durationSec))
            let dy = abs((y["duration"].raw as? Double ?? 0) - Double(durationSec))
            return dx < dy
        }.first { durationSec <= 0 || abs(($0["duration"].raw as? Double ?? 0) - Double(durationSec)) < 8 }
        return best.flatMap(Self.parse).flatMap { $0.isEmpty ? nil : $0 }
    }

    private func call(_ url: URL) async throws -> Data? {
        var r = URLRequest(url: url)
        r.setValue("MeloDyx", forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await session.data(for: r)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 404 { return nil }
        guard code == 200 else { throw URLError(.badServerResponse) }
        return data
    }

    static func parse(_ o: JSON) -> Lyrics? {
        let synced = o["syncedLyrics"].string.flatMap { $0.isEmpty ? nil : parseLRC($0) }
        let plain = o["plainLyrics"].string.flatMap { $0.isEmpty ? nil : $0 }
        return Lyrics(synced: (synced?.isEmpty ?? true) ? nil : synced, plain: plain)
    }

    /// « [01:23.45] texte » → lignes horodatées, triées.
    public static func parseLRC(_ lrc: String) -> [LyricLine] {
        let re = try! NSRegularExpression(pattern: #"\[(\d+):(\d+)(?:[.:](\d+))?\]"#)
        var out: [LyricLine] = []
        for line in lrc.components(separatedBy: .newlines) {
            let ns = line as NSString
            let ms = re.matches(in: line, range: NSRange(location: 0, length: ns.length))
            guard let last = ms.last else { continue }
            let text = ns.substring(from: last.range.location + last.range.length).trimmingCharacters(in: .whitespaces)
            for m in ms {
                let min = Int(ns.substring(with: m.range(at: 1))) ?? 0
                let sec = Int(ns.substring(with: m.range(at: 2))) ?? 0
                var frac = 0
                if m.range(at: 3).location != NSNotFound {
                    let f = ns.substring(with: m.range(at: 3))
                    frac = Int(String((f + "000").prefix(3))) ?? 0
                }
                out.append(LyricLine(timeMs: min * 60_000 + sec * 1000 + frac, text: text))
            }
        }
        return out.sorted { $0.timeMs < $1.timeMs }
    }

    static func encode(_ l: Lyrics) -> Data {
        let o: [String: Any] = ["synced": l.synced?.map { "\($0.timeMs)\t\($0.text)" }.joined(separator: "\n") ?? "",
                                "plain": l.plain ?? ""]
        return (try? JSONSerialization.data(withJSONObject: o)) ?? Data()
    }

    static func decode(_ data: Data) -> Lyrics? {
        guard let o = try? JSON(data: data) else { return nil }
        let synced = o["synced"].string.flatMap { s -> [LyricLine]? in
            guard !s.isEmpty else { return nil }
            return s.split(separator: "\n").compactMap { line in
                guard let tab = line.firstIndex(of: "\t"), let t = Int(line[..<tab]) else { return nil }
                return LyricLine(timeMs: t, text: String(line[line.index(after: tab)...]))
            }
        }
        let l = Lyrics(synced: synced, plain: o["plain"].string.flatMap { $0.isEmpty ? nil : $0 })
        return l.isEmpty ? nil : l
    }

    static func key(_ title: String, _ artist: String) -> String {
        let raw = TextTools.norm(TextTools.cleanTitle(title)) + "|" + TextTools.norm(TextTools.mainArtist(artist))
        return Insecure.SHA1.hash(data: Data(raw.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}
