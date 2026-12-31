import Foundation

/// Coupe-circuit : au plus 2 téléchargements réussis du même titre par 24 h sans que personne ne le demande. Si un titre
/// semble encore absent après ça, le retélécharger ne sert à rien (fin décembre 2026 : 40 copies de chaque morceau).
/// Gardé sur disque : relancer l'appli ne remet pas le compteur à zéro.
public struct DownloadGuard: Sendable {
    let file: URL
    static let day: Millis = 86_400_000

    public init(folder: URL) { file = folder.appendingPathComponent("telecharges-24h.json") }

    private func read() -> [String: [Millis]] {
        (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([String: [Millis]].self, from: $0) } ?? [:]
    }

    /// Titres déjà téléchargés 2 fois en 24 h : plus demandés automatiquement.
    public func runaways(now: Millis) -> Set<String> {
        Set(read().filter { $0.value.count { now - $0 < Self.day } >= 2 }.keys)
    }

    public func noteDone(_ id: String, now: Millis) {
        var all = read()
        all[id, default: []].append(now)
        all = all.mapValues { $0.filter { now - $0 < Self.day } }.filter { !$0.value.isEmpty }
        try? JSONEncoder().encode(all).write(to: file, options: .atomic)
    }
}
