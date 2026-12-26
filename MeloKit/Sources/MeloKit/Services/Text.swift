import Foundation

/// Outils de texte partagés (mêmes règles que sur Android).
public enum TextTools {

    /// Pour comparer des titres : minuscules, sans accents, sans « (Remastered) » ni ponctuation.
    public static func norm(_ s: String) -> String {
        if let v = normCache.get(s) { return v }
        let v = computeNorm(s)
        normCache.set(s, v)
        return v
    }

    /// Les mêmes titres reviennent sans cesse (synchronisation, doublons, morceaux supprimés) : chaque texte n'est
    /// normalisé qu'une fois. Sans ça, vérifier 2 500 morceaux contre 80 supprimés prenait 4 s sur le fil principal.
    private static let normCache = NormCache()

    private static func computeNorm(_ s: String) -> String {
        var t = s.lowercased().folding(options: [.diacriticInsensitive, .widthInsensitive], locale: nil)
        t = t.replacingOccurrences(of: #"\s*[(\[].*?[)\]]"#, with: "", options: .regularExpression)
        t = t.replacingOccurrences(of: #"[^\p{L}\p{N}]+"#, with: " ", options: .regularExpression)
        return t.trimmingCharacters(in: .whitespaces)
    }

    /// Premier artiste d'une liste « A, B & C feat. D ».
    public static func mainArtist(_ a: String) -> String {
        var s = a
        for sep in [",", " & ", " x ", " feat. ", " ft. "] {
            if let r = s.range(of: sep) { s = String(s[..<r.lowerBound]) }
        }
        return s.trimmingCharacters(in: .whitespaces)
    }

    /// Même chanson, peut-être dans une autre version (live, remasterisée, remix…) : même titre sans les parenthèses,
    /// et l'un des artistes contient l'autre (« The Pogues » et « The Pogues, Joe Strummer »). Textes déjà passés par `norm`.
    public static func otherVersion(title a: String, artist x: String, title b: String, artist y: String) -> Bool {
        guard !a.isEmpty, a == b, !x.isEmpty, !y.isEmpty else { return false }
        let (p, q) = (" \(x) ", " \(y) ")
        return p.contains(q) || q.contains(p)
    }

    /// Retire « (Radio Edit) », « [Clip officiel] », « feat. … » pour une recherche.
    public static func cleanTitle(_ t: String) -> String {
        t.replacingOccurrences(of: #"\s*[(\[][^)\]]*(edit|remaster|version|video|clip|audio|lyrics?|live|feat|ft\.)[^)\]]*[)\]]"#,
                               with: "", options: [.regularExpression, .caseInsensitive])
            .replacingOccurrences(of: #"\s+(feat\.|ft\.|featuring)\s+.*$"#, with: "", options: [.regularExpression, .caseInsensitive])
            .trimmingCharacters(in: .whitespaces)
    }

    /// (score du titre, score de l'artiste). Titre : 4 identique, 2 très proche, 0 différent.
    public static func score(_ nt: String, _ na: String, _ st: String, _ sa: String) -> (Int, Int) {
        let title: Int
        if nt.isEmpty { title = 2 }
        else if st == nt { title = 4 }
        else if min(st.count, nt.count) >= 3 && (st.contains(nt) || nt.contains(st)) { title = 2 }
        else {
            let a = Set(nt.split(separator: " ").filter { $0.count > 1 })
            let b = Set(st.split(separator: " ").filter { $0.count > 1 })
            title = !a.isEmpty && a.filter(b.contains).count * 10 >= a.count * 6 ? 2 : 0
        }
        let artist = !na.isEmpty && !sa.isEmpty && (sa.contains(na) || na.contains(sa)) ? 3 : 0
        return (title, artist)
    }
}

/// Cache de `TextTools.norm`, utilisable depuis n'importe quel fil.
final class NormCache: @unchecked Sendable {
    private let lock = NSLock()
    private var map: [String: String] = [:]
    private let limit = 60_000

    func get(_ k: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        return map[k]
    }

    func set(_ k: String, _ v: String) {
        lock.lock(); defer { lock.unlock() }
        if map.count >= limit { map.removeAll(keepingCapacity: true) }
        map[k] = v
    }
}
