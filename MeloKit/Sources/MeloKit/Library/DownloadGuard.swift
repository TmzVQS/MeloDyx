import Foundation

/// Coupe-circuit : au plus 2 téléchargements réussis du même titre par 24 h sans que personne ne le demande. Si un titre
/// semble encore absent après ça, le retélécharger ne sert à rien (fin décembre 2026 : 40 copies de chaque morceau).
/// Gardé sur disque : relancer l'appli ne remet pas le compteur à zéro.
public struct DownloadGuard: Sendable {
    let file: URL
    static let day: Millis = 86_400_000

    let failFile: URL
    static let hour: Millis = 3_600_000

    public init(folder: URL) {
        file = folder.appendingPathComponent("telecharges-24h.json")
        failFile = folder.appendingPathComponent("telechargements-rates.json")
    }

    private struct Fail: Codable { var n: Int; var at: Millis }
    private func readFails() -> [String: Fail] { (try? Data(contentsOf: failFile)).flatMap { try? JSONDecoder().decode([String: Fail].self, from: $0) } ?? [:] }

    /// Titre refusé : réessayé tout seul après 1 h, puis 2 h, 4 h… une fois par jour au plus. Avant, chaque synchronisation
    /// (même après une simple écoute) relançait tous les titres impossibles chez YouTube.
    public func noteFailure(_ id: String, now: Millis) {
        var f = readFails()
        f[id] = Fail(n: (f[id]?.n ?? 0) + 1, at: now)
        try? JSONEncoder().encode(f.filter { now - $0.value.at < 30 * Self.day }).write(to: failFile, options: .atomic)
    }

    /// Titres à ne pas redemander automatiquement pour l'instant.
    public func resting(now: Millis) -> Set<String> {
        Set(readFails().filter { now - $0.value.at < min(Self.day, Self.hour << Millis(min($0.value.n - 1, 5))) }.keys)
    }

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
        var f = readFails()
        if f.removeValue(forKey: id) != nil { try? JSONEncoder().encode(f).write(to: failFile, options: .atomic) }
    }
}
