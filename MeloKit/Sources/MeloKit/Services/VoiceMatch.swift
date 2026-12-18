import Foundation

/// Retrouve une playlist, un titre ou un artiste d'après ce que Siri a entendu : « ma playlist rock années 80 »
/// doit donner « Rock 80s », « les ost » doit donner « OST ».
public enum VoiceMatch {

    private static let filler: Set<String> = ["ma", "mon", "mes", "la", "le", "les", "l", "un", "une", "des", "de", "du", "d",
                                              "playlist", "playlists", "liste", "the", "my", "annees", "annee", "titre", "chanson", "morceau"]
    /// Décennies dites en toutes lettres.
    private static let decades = ["quatre vingt dix": "90", "quatre vingts": "80", "quatre vingt": "80", "soixante dix": "70",
                                  "soixante": "60", "cinquante": "50", "nineties": "90", "eighties": "80", "seventies": "70",
                                  "sixties": "60", "fifties": "50", "deux mille dix": "2010", "deux mille": "2000"]

    /// Mots utiles, dans l'ordre : sans accents, sans « ma playlist », décennies ramenées à « 80 ».
    public static func words(_ s: String) -> [String] {
        // Pas TextTools.norm seul : il efface les parenthèses, or « OST (jeux) » et « OST (films) » sont deux playlists
        var t = " " + TextTools.norm(s.replacingOccurrences(of: #"[()\[\]]"#, with: " ", options: .regularExpression)) + " "
        for (said, digits) in decades.sorted(by: { $0.key.count > $1.key.count }) {
            t = t.replacingOccurrences(of: " \(said) ", with: " \(digits) ")
        }
        // « 80s », « 80's », « 1980 » → « 80 »
        t = t.replacingOccurrences(of: #"\b(?:19)?([5-9]0)(?: ?s)?\b"#, with: "$1", options: .regularExpression)
        t = t.replacingOccurrences(of: #"\b(20[012]0) ?s\b"#, with: "$1", options: .regularExpression)
        // « o s t » épelé → « ost »
        t = t.replacingOccurrences(of: #"(?<=\b\p{L}) (?=\p{L}\b)"#, with: "", options: .regularExpression)
        let all = t.split(separator: " ").map(String.init)
        let kept = all.filter { !filler.contains($0) }
        return kept.isEmpty ? all : kept
    }

    /// Demande libre débarrassée de « mets-moi… » et de « … sur MéloDyx », avec ce qui est demandé si c'est dit.
    public enum Kind: Sendable { case any, playlist, song, artist }
    public static func request(_ said: String) -> (kind: Kind, text: String) {
        func cut(_ s: String, _ pattern: String) -> String {
            s.replacingOccurrences(of: pattern, with: "", options: [.regularExpression, .caseInsensitive]).trimmingCharacters(in: .whitespaces)
        }
        var t = cut(said, #"[\s.!?]+$"#)
        t = cut(t, #"\s+(sur|dans|avec)\s+m[ée]lo\s?d[iy]x$"#)
        t = cut(t, #"^(lance|mets|met|joue|écoute|écouter|passe|play)([- ]moi)?\s+(?=\S)"#)
        for (kind, pattern) in [(Kind.playlist, #"^((ma|la|mes|une)\s+)?playlists?\s+(?=\S)"#),
                                (.song, #"^((le|la|un|une)\s+)?(titre|chanson|morceau|musique|son)\s+(?=\S)"#),
                                (.artist, #"^((l['’]|un\s+)?artiste|du groupe|le groupe)\s+(?=\S)"#)] {
            let r = cut(t, pattern)
            if r != t { return (kind, r) }
        }
        return (.any, t)
    }

    /// 0 = rien à voir, 100 = identique.
    public static func score(_ heard: String, _ name: String) -> Int { score(words(heard), words(name)) }

    static func score(_ h: [String], _ n: [String]) -> Int {
        guard !h.isEmpty, !n.isEmpty else { return 0 }
        if h == n { return 100 }
        if h.joined() == n.joined() { return 95 }
        let (a, b) = (Set(h), Set(n))
        if a == b { return 90 }
        let common = a.intersection(b).count
        // Tout ce qui a été dit est dans le nom (« rock » → « Rock 80s ») : plus le nom est court, mieux c'est
        if common == a.count { return 50 + 30 * common / b.count }
        // Le nom entier a été dit, avec des mots en plus
        if common == b.count { return 40 + 30 * common / a.count }
        // Petite erreur d'écoute
        let (x, y) = (h.joined(), n.joined())
        let longest = max(x.count, y.count)
        if longest >= 5 {
            let d = distance(Array(x), Array(y))
            if d * 4 <= longest { return 70 - 60 * d / longest }
        }
        return 0
    }

    /// Les meilleurs d'abord. Un seul résultat si le nom est exactement celui demandé (Siri ne pose alors pas de question).
    public static func best<T>(_ heard: String, in items: [T], limit: Int = 5, name: (T) -> [String]) -> [T] {
        let h = words(heard)
        let scored = items.enumerated().compactMap { i, it -> (score: Int, index: Int, item: T)? in
            let s = name(it).map { score(h, words($0)) }.max() ?? 0
            return s > 0 ? (s, i, it) : nil
        }.sorted { ($0.score, $1.index) > ($1.score, $0.index) }
        guard let top = scored.first else { return [] }
        if top.score >= 90 { return [top.item] }
        return scored.prefix(limit).map(\.item)
    }

    /// Autres façons de dire un nom, données à Siri avec les phrases : « Rock 80s » → « Rock années 80 », « Rock 80 ».
    public static func synonyms(_ name: String) -> [String] {
        let r = #"\b(?:19)?([5-9]0)(?:['’]?s)?\b"#
        guard name.range(of: r, options: [.regularExpression, .caseInsensitive]) != nil else { return [] }
        return ["années $1", "$1", "$1s"].map { name.replacingOccurrences(of: r, with: $0, options: [.regularExpression, .caseInsensitive]) }
            .map { $0.replacingOccurrences(of: #"(années )+"#, with: "années ", options: [.regularExpression, .caseInsensitive]) }
            .filter { $0.lowercased() != name.lowercased() }
    }

    private static func distance(_ a: [Character], _ b: [Character]) -> Int {
        var row = Array(0...b.count)
        for i in 1...a.count {
            var diag = row[0]
            row[0] = i
            for j in 1...b.count {
                let up = row[j]
                row[j] = min(up + 1, row[j - 1] + 1, diag + (a[i - 1] == b[j - 1] ? 0 : 1))
                diag = up
            }
        }
        return row[b.count]
    }
}
