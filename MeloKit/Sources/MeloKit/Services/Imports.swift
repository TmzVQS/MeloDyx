import Foundation

/// Un titre décrit seulement par son nom et son artiste (playlist importée).
public struct SongRef: Hashable, Sendable {
    public var title: String
    public var artist: String
    public init(title: String, artist: String) { self.title = title; self.artist = artist }
}

public struct ImportedPlaylist: Sendable {
    public var name: String
    public var songs: [SongRef]
    /// La source n'a donné qu'une partie des titres (Spotify sans compte : 100).
    public var truncated = false
    public init(name: String, songs: [SongRef], truncated: Bool = false) { self.name = name; self.songs = songs; self.truncated = truncated }
}

public struct ImportMatch: Sendable {
    public var ref: SongRef
    public var song: Song?
    /// La recherche n'a pas abouti (réseau, YouTube) : ça ne veut pas dire que le titre est introuvable.
    public var searchFailed = false
}

public enum ImportError: LocalizedError {
    case empty, library, http(Int)
    public var errorDescription: String? {
        switch self {
        case .empty: return "Aucun titre trouvé à ce lien."
        case .library: return "Ce lien vient de ta bibliothèque Apple Music (privée) : partage plutôt la playlist, ou utilise « Mes playlists Apple Music »."
        case .http(let c): return "Le site a répondu \(c)."
        }
    }
}

/// Import de playlists depuis Spotify, Deezer, Apple Music (liens partagés) ou une liste de texte.
/// Seuls les noms des titres sont lus ; l'audio vient ensuite de YouTube Music.
public enum PlaylistImport {

    public enum Source: Sendable { case apple, spotify, deezer }

    static let browserUA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"

    public static func source(of text: String) -> Source? {
        guard let host = URL(string: text.trimmingCharacters(in: .whitespacesAndNewlines))?.host?.lowercased() else { return nil }
        func m(_ d: String...) -> Bool { d.contains { host == $0 || host.hasSuffix("." + $0) } }
        if m("music.apple.com") { return .apple }
        if m("open.spotify.com", "spotify.link") { return .spotify }
        if m("deezer.com", "deezer.page.link", "link.deezer.com", "dzr.page.link") { return .deezer }
        return nil
    }

    /// Le lien sans ce qui change d'un partage à l'autre (« ?si=… », « /intl-fr/ », « / » final) ; le titre d'un album Apple
    /// Music (« ?i=… ») est gardé.
    public static func sourceKey(_ link: String) -> String {
        let t = link.trimmingCharacters(in: .whitespacesAndNewlines)
        guard source(of: t) != nil, var c = URLComponents(string: t) else { return t }
        let track = c.queryItems?.first { $0.name == "i" }
        c.queryItems = track.map { [$0] }
        c.fragment = nil
        c.path = c.path.replacingOccurrences(of: #"^/intl-[a-z-]+/"#, with: "/", options: [.regularExpression, .caseInsensitive])
        while c.path.count > 1, c.path.hasSuffix("/") { c.path.removeLast() }
        return c.string ?? t
    }

    public static func fromLink(_ url: String) async throws -> ImportedPlaylist {
        switch source(of: url) {
        case .apple: return try await fromAppleMusic(url)
        case .spotify: return try await fromSpotify(url)
        case .deezer: return try await fromDeezer(url)
        case nil: throw ImportError.empty
        }
    }

    /// Une ligne par titre : « Artiste - Titre » (ou juste « Titre »).
    public static func fromText(_ text: String) -> ImportedPlaylist {
        var seen = Set<SongRef>()
        let songs = text.components(separatedBy: .newlines).compactMap { raw -> SongRef? in
            let line = raw.trimmingCharacters(in: .whitespaces).trimmingCharacters(in: CharacterSet(charactersIn: "-•* ")).trimmingCharacters(in: .whitespaces)
            guard !line.isEmpty else { return nil }
            for sep in [" - ", " – ", " — "] {
                if let r = line.range(of: sep) {
                    return SongRef(title: String(line[r.upperBound...]).trimmingCharacters(in: .whitespaces),
                                   artist: String(line[..<r.lowerBound]).trimmingCharacters(in: .whitespaces))
                }
            }
            return SongRef(title: line, artist: "")
        }.filter { seen.insert($0).inserted }
        return ImportedPlaylist(name: "", songs: songs)
    }

    // MARK: - Correspondance avec YouTube Music

    /// Cherche chaque titre sur YouTube Music (4 à la fois). `progress` reçoit le nombre traité.
    public static func match(_ songs: [SongRef], youtube: InnerTube = .shared,
                             progress: (@Sendable (Int) -> Void)? = nil) async -> [ImportMatch] {
        let counter = Counter()
        return await withTaskGroup(of: (Int, ImportMatch).self) { group in
            var next = 0
            func add() {
                guard next < songs.count else { return }
                let i = next, ref = songs[i]
                next += 1
                group.addTask {
                    var found: Song?, failed = false
                    for attempt in 0..<4 {
                        if attempt > 0 { try? await Task.sleep(nanoseconds: UInt64(attempt) * 1_500_000_000) }
                        do { found = try await bestMatch(ref, youtube: youtube); failed = false; break } catch { failed = true; continue }
                    }
                    progress?(await counter.increment())
                    return (i, ImportMatch(ref: ref, song: found, searchFailed: failed))
                }
            }
            for _ in 0..<min(4, songs.count) { add() }
            var out = [ImportMatch?](repeating: nil, count: songs.count)
            while let (i, m) = await group.next() { out[i] = m; add() }
            return out.compactMap { $0 }
        }
    }

    /// Le meilleur résultat dont le titre ressemble vraiment à celui cherché (sinon : introuvable).
    public static func bestMatch(_ ref: SongRef, youtube: InnerTube = .shared) async throws -> Song? {
        let query = [ref.artist, ref.title].filter { !$0.isEmpty }.joined(separator: " ")
        let items = try await youtube.search(query, filter: .songs).items.compactMap(\.song).prefix(5)
        let nt = TextTools.norm(ref.title), na = TextTools.norm(ref.artist)
        return items.map { s in (s, TextTools.score(nt, na, TextTools.norm(s.title), TextTools.norm(s.artist))) }
            .filter { $0.1.0 >= 2 }
            .max { $0.1.0 + $0.1.1 < $1.1.0 + $1.1.1 }?.0
    }

    private actor Counter {
        var n = 0
        func increment() -> Int { n += 1; return n }
    }

    // MARK: - Services

    static func get(_ url: URL) async throws -> (Data, URL) {
        var r = URLRequest(url: url)
        r.setValue(browserUA, forHTTPHeaderField: "User-Agent")
        r.timeoutInterval = 25
        let (data, resp) = try await URLSession.shared.data(for: r)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard code == 200 else { throw ImportError.http(code) }
        return (data, resp.url ?? url)
    }

    /// Type (playlist, album, track) et identifiant, langue éventuelle ignorée (« /intl-fr/… »).
    static func kindAndID(_ url: URL) -> (String, String)? {
        let parts = url.path.split(separator: "/").map(String.init)
        guard let i = parts.firstIndex(where: { ["playlist", "album", "track"].contains($0) }), i + 1 < parts.count else { return nil }
        return (parts[i], parts[i + 1])
    }

    /// Page publique d'intégration de Spotify (sans compte : 100 premiers titres d'une playlist).
    public static func fromSpotify(_ link: String) async throws -> ImportedPlaylist {
        guard var url = URL(string: link.trimmingCharacters(in: .whitespacesAndNewlines)) else { throw ImportError.empty }
        if url.host?.contains("spotify.link") == true { url = try await get(url).1 }
        guard let (kind, id) = kindAndID(url), id.allSatisfy({ $0.isLetter || $0.isNumber }) else { throw ImportError.empty }
        let (data, _) = try await get(URL(string: "https://open.spotify.com/embed/\(kind)/\(id)")!)
        let html = String(decoding: data, as: UTF8.self)
        guard let json = scriptJSON(html, marker: #"id="__NEXT_DATA__""#) else { throw ImportError.empty }
        let entity = json.at("props.pageProps.state.data.entity")
        let name = entity["name"].string ?? entity["title"].string ?? ""
        var songs = entity["trackList"].array.compactMap { t -> SongRef? in
            guard let title = t["title"].string, !title.isEmpty else { return nil }
            return SongRef(title: title, artist: (t["subtitle"].string ?? "").replacingOccurrences(of: "\u{a0}", with: " ").trimmingCharacters(in: .whitespaces))
        }
        if songs.isEmpty, kind == "track", !name.isEmpty {
            let artists = entity["artists"].array.compactMap { $0["name"].string }.joined(separator: ", ")
            songs = [SongRef(title: name, artist: artists.isEmpty ? entity["subtitle"].string ?? "" : artists)]
        }
        guard !songs.isEmpty else { throw ImportError.empty }
        return ImportedPlaylist(name: kind == "track" ? "" : name, songs: unique(songs), truncated: kind == "playlist" && songs.count >= 100)
    }

    /// API publique de Deezer (sans compte).
    public static func fromDeezer(_ link: String) async throws -> ImportedPlaylist {
        guard var url = URL(string: link.trimmingCharacters(in: .whitespacesAndNewlines)) else { throw ImportError.empty }
        if let h = url.host, ["deezer.page.link", "link.deezer.com", "dzr.page.link"].contains(where: { h.hasSuffix($0) }) {
            url = try await get(url).1
        }
        guard let (kind, id) = kindAndID(url), id.allSatisfy(\.isNumber) else { throw ImportError.empty }
        func api(_ path: String) async throws -> JSON {
            let o = try JSON(data: try await get(URL(string: "https://api.deezer.com" + path)!).0)
            if o["error"].dict != nil { throw ImportError.empty }
            return o
        }
        func song(_ o: JSON) -> SongRef? {
            guard let t = o["title"].string, !t.isEmpty else { return nil }
            return SongRef(title: t, artist: o.at("artist.name").string ?? "")
        }
        switch kind {
        case "track":
            guard let s = song(try await api("/track/\(id)")) else { throw ImportError.empty }
            return ImportedPlaylist(name: "", songs: [s])
        case "playlist", "album":
            let head = try await api("/\(kind)/\(id)")
            var out: [SongRef] = []
            var next: String? = "/\(kind)/\(id)/tracks?limit=100&index=0"
            while let n = next, out.count < 5000 {
                let page = try await api(n)
                let data = page["data"].array
                if data.isEmpty { break }
                out += data.compactMap(song)
                next = page["next"].string.flatMap { $0.hasPrefix("https://api.deezer.com/") ? String($0.dropFirst("https://api.deezer.com".count)) : nil }
            }
            guard !out.isEmpty else { throw ImportError.empty }
            return ImportedPlaylist(name: head["title"].string ?? "", songs: unique(out))
        default:
            throw ImportError.empty
        }
    }

    /// Page publique d'une playlist ou d'un album Apple Music partagé.
    public static func fromAppleMusic(_ link: String) async throws -> ImportedPlaylist {
        guard let url = URL(string: link.trimmingCharacters(in: .whitespacesAndNewlines)) else { throw ImportError.empty }
        if url.path.contains("/library/") { throw ImportError.library }
        let html = String(decoding: try await get(url).0, as: UTF8.self)
        var name = firstMatch(html, #"<meta property="og:title" content="([^"]*)""#).map(unescape) ?? ""
        name = name.replacingOccurrences(of: #"\s+(sur|on|en|auf|su)\s+Apple Music$"#, with: "", options: [.regularExpression, .caseInsensitive])
        if let r = name.range(of: " - ") { name = String(name[..<r.lowerBound]) }

        var withIDs: [(String, SongRef)] = []
        if let data = scriptJSON(html, marker: #"id="serialized-server-data""#) { collectSongs(data, into: &withIDs) }
        var ld: [SongRef] = []
        let re = try! NSRegularExpression(pattern: #"<script[^>]*type="application/ld\+json"[^>]*>(.*?)</script>"#, options: .dotMatchesLineSeparators)
        let ns = html as NSString
        for m in re.matches(in: html, range: NSRange(location: 0, length: ns.length)) {
            if let j = try? JSON(data: Data(ns.substring(with: m.range(at: 1)).utf8)) { collectLD(j, into: &ld) }
        }
        var songs = unique(withIDs.isEmpty ? ld : withIDs.map(\.1))
        if let trackID = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "i" })?.value {
            songs = unique(withIDs.filter { $0.0.hasSuffix(" - \(trackID)") || $0.0 == trackID }.map(\.1))
        } else if url.path.contains("/song/") {
            songs = (ld.first ?? songs.first).map { [$0] } ?? []
        }
        guard !songs.isEmpty else { throw ImportError.empty }
        return ImportedPlaylist(name: name.trimmingCharacters(in: .whitespaces), songs: songs)
    }

    // MARK: - Outils

    static func unique(_ s: [SongRef]) -> [SongRef] { var seen = Set<SongRef>(); return s.filter { seen.insert($0).inserted } }

    static func scriptJSON(_ html: String, marker: String) -> JSON? {
        guard let start = html.range(of: marker), let open = html[start.upperBound...].firstIndex(of: ">"),
              let close = html.range(of: "</script>", range: html.index(after: open)..<html.endIndex) else { return nil }
        return try? JSON(data: Data(html[html.index(after: open)..<close.lowerBound].utf8))
    }

    static func collectSongs(_ j: JSON, into out: inout [(String, SongRef)]) {
        if let d = j.dict {
            if let t = d["title"] as? String, let a = d["artistName"] as? String, !t.isEmpty, !a.isEmpty, d["duration"] != nil {
                out.append(((d["id"] as? String) ?? "", SongRef(title: t, artist: a)))
            }
            // Par nom : l'ordre des titres ne change pas d'un import à l'autre
            for k in d.keys.sorted() { collectSongs(JSON(d[k]), into: &out) }
        } else {
            for v in j.array { collectSongs(v, into: &out) }
        }
    }

    static func collectLD(_ j: JSON, into out: inout [SongRef]) {
        if let d = j.dict {
            if d["@type"] as? String == "MusicRecording", let t = d["name"] as? String, !t.isEmpty {
                let by = JSON(d["byArtist"])
                let artist = by["name"].string ?? by.array.compactMap { $0["name"].string }.joined(separator: ", ")
                out.append(SongRef(title: unescape(t), artist: unescape(artist)))
            }
            for k in d.keys.sorted() { collectLD(JSON(d[k]), into: &out) }
        } else {
            for v in j.array { collectLD(v, into: &out) }
        }
    }

    static func firstMatch(_ s: String, _ pattern: String) -> String? {
        guard let re = try? NSRegularExpression(pattern: pattern),
              let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)), let r = Range(m.range(at: 1), in: s) else { return nil }
        return String(s[r])
    }

    static func unescape(_ s: String) -> String {
        s.replacingOccurrences(of: "&amp;", with: "&").replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&quot;", with: "\"").replacingOccurrences(of: "&lt;", with: "<").replacingOccurrences(of: "&gt;", with: ">")
    }
}

/// Sorties récentes des artistes écoutés (dates par l'API publique de Deezer, sans compte).
public struct NewRelease: Hashable, Codable, Sendable {
    public var title: String
    public var artist: String
    /// « AAAA-MM-JJ ».
    public var date: String
    /// album, ep, single.
    public var type: String
    public var coverUrl: String?
}

public enum NewReleases {
    public static func fetch(artists: [String], windowDays: Int = 120, maxArtists: Int = 15) async -> [NewRelease]? {
        let f = DateFormatter(); f.dateFormat = "yyyy-MM-dd"; f.locale = Locale(identifier: "en_US_POSIX")
        let since = f.string(from: Date().addingTimeInterval(-Double(windowDays) * 86400))
        let today = f.string(from: Date())
        var anySuccess = false
        var all: [NewRelease] = []
        await withTaskGroup(of: [NewRelease]?.self) { group in
            for name in artists.prefix(maxArtists) {
                group.addTask { try? await releases(of: name, since: since, today: today) }
            }
            for await r in group { if let r { anySuccess = true; all += r } }
        }
        guard anySuccess else { return nil }
        var seen = Set<String>()
        return Array(all.filter { seen.insert(TextTools.norm($0.artist) + "|" + TextTools.norm($0.title)).inserted }
            .sorted { $0.date > $1.date }.prefix(25))
    }

    static func releases(of name: String, since: String, today: String) async throws -> [NewRelease] {
        let main = TextTools.mainArtist(name)
        let target = TextTools.norm(main)
        guard !target.isEmpty else { return [] }
        var c = URLComponents(string: "https://api.deezer.com/search/artist")!
        c.queryItems = [.init(name: "q", value: main), .init(name: "limit", value: "5")]
        let search = try JSON(data: try await PlaylistImport.get(c.url!).0)
        guard let artist = search["data"].array.first(where: { TextTools.norm($0["name"].string ?? "") == target }),
              let id = artist["id"].int else { return [] }
        let albums = try JSON(data: try await PlaylistImport.get(URL(string: "https://api.deezer.com/artist/\(id)/albums?limit=100")!).0)
        return albums["data"].array.compactMap { a in
            guard let d = a["release_date"].string, d >= since, d <= today, let t = a["title"].string, !t.isEmpty else { return nil }
            return NewRelease(title: t, artist: artist["name"].string ?? main, date: d, type: a["record_type"].string ?? "album",
                              coverUrl: a["cover_medium"].string)
        }
    }
}
