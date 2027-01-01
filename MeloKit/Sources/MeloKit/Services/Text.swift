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

    /// Texte complet simplifié (parenthèses gardées) : pour n'effacer que des titres vraiment identiques.
    public static func plain(_ s: String) -> String {
        if let v = plainCache.get(s) { return v }
        let v = computePlain(s)
        plainCache.set(s, v)
        return v
    }
    private static let plainCache = NormCache()

    private static func computePlain(_ s: String) -> String {
        s.lowercased().folding(options: [.diacriticInsensitive, .widthInsensitive], locale: nil)
            .replacingOccurrences(of: #"[^\p{L}\p{N}]+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
    }

    /// Mots qui désignent un autre enregistrement (« (Instrumental) », « (Live) », « (Japanese Version) »…).
    private static let versionWords: Set<String> = [
        "live", "concert", "unplugged", "instrumental", "instrumentale", "karaoke", "remix", "rmx", "acoustic", "acoustique",
        "acapella", "cappella", "demo", "sped", "slowed", "nightcore", "reverb", "orchestral", "orchestra", "piano", "8d",
        "english", "japanese", "korean", "spanish", "french", "german", "italian", "chinese",
        "anglais", "anglaise", "francais", "francaise", "japonais", "japonaise", "espagnol", "espagnole",
    ]
    private static let parts = try! NSRegularExpression(pattern: #"\b(?:part|pt|partie|vol|volume|chapter|chapitre|act|acte|op|opus|no|n)\s+([0-9]+|[ivx]+)\b"#)
    private static let inBrackets = try! NSRegularExpression(pattern: #"[(\[](.*?)[)\]]"#)

    /// La version dite entre parenthèses, que `norm` retire : « Titre (Live) » → « live », « Titre (2011 Remaster) » → «  ».
    /// Sans elle, un instrumental de la même durée passait pour le même morceau : jamais téléchargé, ou effacé comme doublon.
    public static func version(_ title: String) -> String {
        guard title.contains(where: { "([（［".contains($0) }) else { return "" }
        if let v = versionCache.get(title) { return v }
        let t = title.lowercased().folding(options: [.diacriticInsensitive, .widthInsensitive], locale: nil)
        let ns = t as NSString
        var found = Set<String>()
        for m in inBrackets.matches(in: t, range: NSRange(location: 0, length: ns.length)) {
            let inner = plain(ns.substring(with: m.range(at: 1)))
            for w in inner.split(separator: " ") where versionWords.contains(String(w)) { found.insert(String(w)) }
            let n = inner as NSString
            for p in parts.matches(in: inner, range: NSRange(location: 0, length: n.length)) { found.insert("partie " + n.substring(with: p.range(at: 1))) }
        }
        let v = found.sorted().joined(separator: " ")
        versionCache.set(title, v)
        return v
    }
    private static let versionCache = NormCache()

    /// Titre simplifié + version : ce qui désigne un enregistrement.
    public static func titleKey(_ title: String) -> String {
        var n = norm(title)
        if n.isEmpty { n = plain(title) }
        let v = version(title)
        return v.isEmpty ? n : n + "#" + v
    }

    /// Artistes compatibles (déjà passés par `norm`) : identiques, ou l'un contient l'autre en mots entiers
    /// (« André Rieu » et « André Rieu, Johann Strauss Orchestra »).
    public static func relatedArtists(_ x: String, _ y: String) -> Bool {
        if x == y { return true }
        guard !x.isEmpty, !y.isEmpty else { return false }
        let (p, q) = (" \(x) ", " \(y) ")
        return p.contains(q) || q.contains(p)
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

    /// Nom de fichier sans extension, coupé à `max` octets : iOS refuse un nom de plus de 255 octets, et un caractère japonais
    /// en prend 3 (un titre de 90 caractères suffisait à faire échouer le téléchargement ou la réception).
    public static func fileStem(_ s: String, max: Int = 200) -> String {
        var out = String(s.prefix(120))
        while out.utf8.count > max { out.removeLast() }
        return out.trimmingCharacters(in: .whitespaces)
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

/// Texte tapé dans un champ de recherche. Au contraire de `TextTools.norm`, tout compte, parenthèses comprises :
/// « oblivion » trouve « Harvest Dawn (Oblivion) ». Chaque mot tapé doit se trouver dans l'un des textes, dans
/// n'importe quel ordre, sans tenir compte des accents ni des majuscules (mêmes règles sur ordinateur et Android).
public struct SearchText {
    private let raw: String
    private let words: [String]

    public init(_ query: String) {
        raw = query.trimmingCharacters(in: .whitespacesAndNewlines)
        words = TextTools.plain(raw).split(separator: " ").map(String.init)
    }

    public var isEmpty: Bool { raw.isEmpty }

    public func matches(_ fields: String...) -> Bool {
        if raw.isEmpty { return true }
        // Rien que des signes (« 🎸 ») : cherchés tels quels
        if words.isEmpty { return fields.contains { $0.localizedCaseInsensitiveContains(raw) } }
        let hay = TextTools.plain(fields.joined(separator: " "))
        return words.allSatisfy { hay.contains($0) }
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
