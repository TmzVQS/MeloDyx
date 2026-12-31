import Foundation

/// Un titre présent en plusieurs fichiers.
public struct DuplicateGroup: Identifiable, Sendable {
    /// Le fichier conseillé en premier, puis les autres.
    public let tracks: [LocalTrack]
    /// Copies du même enregistrement (durées à 4 s près) que l'on peut effacer ; jamais une autre version (live, remix…).
    public let suggested: Set<String>
    /// Au moins deux enregistrements différents dans le groupe.
    public let versions: Bool
    public var id: String { tracks.map(\.id).sorted().joined(separator: "|") }
    public var best: LocalTrack { tracks[0] }

    /// Copies en trop qu'aucune playlist n'utilise : même titre complet, même artiste, même album (ou inconnu), même durée à
    /// 2 s près. Copie à effacer → copie gardée. Jamais un fichier ajouté à la main, ni le morceau en cours.
    public static func unusedCopies(_ tracks: [LocalTrack], used: Set<String>, playing: String?) -> [String: String] {
        var drop: [String: String] = [:]
        for g in Dictionary(grouping: tracks, by: { TextTools.plain($0.title) }) where g.value.count > 1 && !g.key.isEmpty {
            for t in g.value where !used.contains(t.id) && t.youtubeID != nil && playing != t.id {
                let artist = TextTools.norm(t.artist)
                guard !artist.isEmpty else { continue }
                let twin = g.value.first { o in
                    // Même titre sur deux albums différents (« Intro »…) : deux morceaux
                    o.id != t.id && drop[o.id] == nil && (o.album.isEmpty || t.album.isEmpty || TextTools.norm(o.album) == TextTools.norm(t.album))
                        && o.durationSec > 0 && abs(o.durationSec - t.durationSec) <= 2 && TextTools.relatedArtists(TextTools.norm(o.artist), artist)
                }
                if let twin { drop[t.id] = twin.id }
            }
        }
        // Gardée puis effacée à son tour : jusqu'à la copie qui reste vraiment
        return drop.mapValues { k in var k = k; while let n = drop[k] { k = n }; return k }
    }

    /// Même titre (sans les parenthèses) et même artiste principal, ou le même fichier sous deux noms (« しずく - Shizuku »
    /// et « Shizuku » : taille et durée identiques), que les infos du fichier écrivent autrement.
    public static func find(_ tracks: [LocalTrack]) -> [DuplicateGroup] {
        var parent = Array(tracks.indices)
        func root(_ i: Int) -> Int { var i = i; while parent[i] != i { parent[i] = parent[parent[i]]; i = parent[i] }; return i }
        var bySong: [String: Int] = [:], byFile: [String: [Int]] = [:]
        for (i, t) in tracks.enumerated() {
            let title = TextTools.norm(t.title)
            if !title.isEmpty {
                let k = title + "|" + TextTools.norm(TextTools.mainArtist(t.artist))
                if let j = bySong[k] { parent[root(i)] = root(j) } else { bySong[k] = i }
            }
            if let k = SongIndex.fileKey(size: t.sizeBytes, ext: t.ext) {
                for j in byFile[k] ?? [] where abs(tracks[j].durationSec - t.durationSec) <= 1 { parent[root(i)] = root(j) }
                byFile[k, default: []].append(i)
            }
        }
        return Dictionary(grouping: tracks.indices, by: root).values.filter { $0.count > 1 }.map { $0.map { tracks[$0] } }
            .map { same in
                // Une autre version (live, instrumental…) n'est jamais une copie, même à durée égale
                let sorted = same.sorted { ($0.durationSec, $0.id) < ($1.durationSec, $1.id) }
                var clusters: [[LocalTrack]] = []
                for t in sorted {
                    // Mesuré depuis le premier du paquet : jamais plus de 4 s entre deux copies
                    if let c = clusters.firstIndex(where: { t.durationSec - $0[0].durationSec <= 4 && copy($0[0], t) }) { clusters[c].append(t) }
                    else { clusters.append([t]) }
                }
                let ranked = clusters.map { $0.sorted(by: better) }
                let suggested = Set(ranked.flatMap { $0.dropFirst().map(\.id) })
                return DuplicateGroup(tracks: ranked.flatMap { $0 }, suggested: suggested, versions: clusters.count > 1)
            }
            .sorted { $0.best.title.localizedCaseInsensitiveCompare($1.best.title) == .orderedAscending }
    }

    /// Même version, ou exactement le même fichier.
    private static func copy(_ a: LocalTrack, _ b: LocalTrack) -> Bool {
        if TextTools.version(a.title) == TextTools.version(b.title) { return true }
        guard let k = SongIndex.fileKey(size: a.sizeBytes, ext: a.ext) else { return false }
        return k == SongIndex.fileKey(size: b.sizeBytes, ext: b.ext) && abs(a.durationSec - b.durationSec) <= 1
    }

    static func better(_ a: LocalTrack, _ b: LocalTrack) -> Bool {
        if a.isLossless != b.isLossless { return a.isLossless }
        if a.bitrateKbps != b.bitrateKbps { return a.bitrateKbps > b.bitrateKbps }
        if a.sizeBytes != b.sizeBytes { return a.sizeBytes > b.sizeBytes }
        // À qualité égale : celle qui a encore son lien YouTube (l'autre ne sert plus aux playlists)
        if (a.youtubeID == nil) != (b.youtubeID == nil) { return a.youtubeID != nil }
        return (a.addedAt, a.id) < (b.addedAt, b.id)
    }

    /// Le fichier gardé qui remplace `t` dans les playlists : la durée la plus proche parmi ceux qu'on garde.
    public func replacement(for t: LocalTrack, deleting: Set<String>) -> LocalTrack? {
        tracks.filter { !deleting.contains($0.id) }.min { abs($0.durationSec - t.durationSec) < abs($1.durationSec - t.durationSec) }
    }
}
