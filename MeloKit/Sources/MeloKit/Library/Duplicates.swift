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

    /// Même titre (sans les parenthèses) et même artiste principal.
    public static func find(_ tracks: [LocalTrack]) -> [DuplicateGroup] {
        Dictionary(grouping: tracks) { TextTools.norm($0.title) + "|" + TextTools.norm(TextTools.mainArtist($0.artist)) }
            .filter { !$0.key.hasPrefix("|") && $0.value.count > 1 }
            .values.map { same in
                let sorted = same.sorted { ($0.durationSec, $0.id) < ($1.durationSec, $1.id) }
                var clusters: [[LocalTrack]] = [[sorted[0]]]
                for t in sorted.dropFirst() {
                    // Mesuré depuis le premier du paquet : jamais plus de 4 s entre deux copies
                    if t.durationSec - clusters[clusters.count - 1][0].durationSec <= 4 { clusters[clusters.count - 1].append(t) }
                    else { clusters.append([t]) }
                }
                let ranked = clusters.map { $0.sorted(by: better) }
                let suggested = Set(ranked.flatMap { $0.dropFirst().map(\.id) })
                return DuplicateGroup(tracks: ranked.flatMap { $0 }, suggested: suggested, versions: clusters.count > 1)
            }
            .sorted { $0.best.title.localizedCaseInsensitiveCompare($1.best.title) == .orderedAscending }
    }

    static func better(_ a: LocalTrack, _ b: LocalTrack) -> Bool {
        if a.isLossless != b.isLossless { return a.isLossless }
        if a.bitrateKbps != b.bitrateKbps { return a.bitrateKbps > b.bitrateKbps }
        if a.sizeBytes != b.sizeBytes { return a.sizeBytes > b.sizeBytes }
        return (a.addedAt, a.id) < (b.addedAt, b.id)
    }

    /// Le fichier gardé qui remplace `t` dans les playlists : la durée la plus proche parmi ceux qu'on garde.
    public func replacement(for t: LocalTrack, deleting: Set<String>) -> LocalTrack? {
        tracks.filter { !deleting.contains($0.id) }.min { abs($0.durationSec - t.durationSec) < abs($1.durationSec - t.durationSec) }
    }
}
