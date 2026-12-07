import AVFoundation
import Foundation
import MeloKit

/// Trouve le fichier à lire pour un morceau : sur l'appareil, déjà en cache, ou récupéré sur YouTube
/// (par tranches, en une à deux secondes) et gardé en cache pour l'écoute suivante.
actor AudioSource {

    enum Failure: LocalizedError {
        case offline, unreadable(String)
        var errorDescription: String? {
            switch self {
            case .offline: return "Ce morceau n'est pas sur l'appareil et internet n'est pas disponible."
            case .unreadable(let ext): return "Le format \(ext.uppercased()) n'est pas lu sur iPhone. Re-télécharge ce morceau en M4A."
            }
        }
    }

    let cacheFolder: URL
    private var inFlight: [String: Task<URL, Error>] = [:]
    /// Volume annoncé par YouTube (dB) pour les morceaux écoutés en ligne.
    private(set) var loudness: [String: Double] = [:]
    static let maxCacheBytes: Int64 = 600 * 1024 * 1024

    init(cacheFolder: URL) {
        self.cacheFolder = cacheFolder
        try? FileManager.default.createDirectory(at: cacheFolder, withIntermediateDirectories: true)
    }

    func cached(_ id: String) -> URL? {
        let u = cacheFolder.appendingPathComponent(safe(id) + ".m4a")
        guard FileManager.default.fileExists(atPath: u.path) else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: u.path)
        return u
    }

    /// Fichier en cache (téléchargé si besoin).
    func fetch(_ id: String) async throws -> URL {
        if let c = cached(id) { return c }
        if let t = inFlight[id] { return try await t.value }
        let dest = cacheFolder.appendingPathComponent(safe(id) + ".m4a")
        let task = Task<URL, Error> {
            let stream = try await InnerTube.shared.player(id)
            try await ChunkedDownload.fetch(stream, to: dest)
            return dest
        }
        inFlight[id] = task
        defer { inFlight[id] = nil }
        let url = try await task.value
        if let s = try? await InnerTube.shared.player(id), let l = s.loudnessDb { loudness[id] = l }
        trim()
        return url
    }

    func loudnessDb(_ id: String) -> Double? { loudness[id] }

    /// Garde le cache sous 600 Mo (les plus anciens écoutés partent d'abord).
    func trim() {
        let fm = FileManager.default
        guard let items = try? fm.contentsOfDirectory(at: cacheFolder, includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey])
        else { return }
        var files = items.compactMap { u -> (URL, Int64, Date)? in
            let v = try? u.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            return (u, Int64(v?.fileSize ?? 0), v?.contentModificationDate ?? .distantPast)
        }
        var total = files.reduce(0) { $0 + $1.1 }
        files.sort { $0.2 < $1.2 }
        for f in files where total > Self.maxCacheBytes {
            try? fm.removeItem(at: f.0)
            total -= f.1
        }
    }

    func clear() { try? FileManager.default.removeItem(at: cacheFolder); try? FileManager.default.createDirectory(at: cacheFolder, withIntermediateDirectories: true) }

    var size: Int64 {
        let items = (try? FileManager.default.contentsOfDirectory(at: cacheFolder, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return items.reduce(0) { $0 + Int64((try? $1.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    }

    private func safe(_ id: String) -> String { id.replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: ":", with: "_") }
}

/// Formats lus par AVFoundation sur iPhone.
enum Playable {
    static let extensions: Set<String> = ["m4a", "mp4", "aac", "mp3", "wav", "aif", "aiff", "caf", "flac", "alac"]
    static func canPlay(_ ext: String) -> Bool { extensions.contains(ext.lowercased()) }
}
