import CryptoKit
import Foundation

/// Envoi des écoutes à ListenBrainz et/ou Last.fm (facultatif), même après une période hors ligne :
/// les écoutes attendent dans une file gardée sur l'appareil.
public actor Scrobbler {

    public struct Accounts: Codable, Sendable {
        public var listenBrainzToken = ""
        public var listenBrainzUser = ""
        public var lastFmKey = ""
        public var lastFmSecret = ""
        public var lastFmSession = ""
        public var lastFmUser = ""
        public init() {}
        public var listenBrainzOn: Bool { !listenBrainzToken.isEmpty }
        public var lastFmOn: Bool { !lastFmSession.isEmpty }
    }

    struct Pending: Codable, Hashable {
        var artist: String, track: String, album: String
        var at: Int64, duration: Int
        var lfmDone: Bool, lbDone: Bool
    }

    private let file: URL
    private let accountsFile: URL
    private var queue: [Pending] = []
    public private(set) var accounts = Accounts()
    public private(set) var lastError: String?
    private var sending = false

    public init(folder: URL) {
        file = folder.appendingPathComponent("scrobbles.json")
        accountsFile = folder.appendingPathComponent("scrobble-accounts.json")
        queue = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([Pending].self, from: $0) } ?? []
        accounts = (try? Data(contentsOf: accountsFile)).flatMap { try? JSONDecoder().decode(Accounts.self, from: $0) } ?? Accounts()
    }

    public func onListen(title: String, artist: String, album: String, durationSec: Int, at: Date = Date()) async {
        guard accounts.lastFmOn || accounts.listenBrainzOn, !title.isEmpty, !artist.isEmpty else { return }
        // L'heure du début de l'écoute (comptée après 30 s)
        let started = Int64(at.timeIntervalSince1970) - Int64(min(30, durationSec / 2))
        let (t, a) = Self.clean(title: title, artist: artist)
        queue.append(Pending(artist: a, track: t, album: album, at: started, duration: durationSec,
                             lfmDone: !accounts.lastFmOn, lbDone: !accounts.listenBrainzOn))
        queue = Array(queue.suffix(2000))
        persist()
        await flush()
    }

    public func flush() async {
        guard !sending else { return }
        sending = true
        defer { sending = false }
        if accounts.lastFmOn { await sendLastFm() }
        if accounts.listenBrainzOn { await sendListenBrainz() }
        queue = queue.map { var p = $0; p.lfmDone = p.lfmDone || !accounts.lastFmOn; p.lbDone = p.lbDone || !accounts.listenBrainzOn; return p }
            .filter { !($0.lfmDone && $0.lbDone) }
        persist()
    }

    public var pendingCount: Int { queue.count }

    // MARK: - Comptes

    /// Vérifie un jeton ListenBrainz et le garde ; renvoie le nom d'utilisateur.
    public func setListenBrainz(token: String) async throws -> String {
        let t = token.trimmingCharacters(in: .whitespaces)
        var r = URLRequest(url: URL(string: "https://api.listenbrainz.org/1/validate-token")!)
        r.setValue("Token \(t)", forHTTPHeaderField: "Authorization")
        let o = try JSON(data: try await URLSession.shared.data(for: r).0)
        guard o["valid"].bool == true else { throw ScrobbleError.message("Jeton refusé par ListenBrainz") }
        accounts.listenBrainzToken = t
        accounts.listenBrainzUser = o["user_name"].string ?? ""
        saveAccounts()
        await flush()
        return accounts.listenBrainzUser
    }

    public func logoutListenBrainz() { accounts.listenBrainzToken = ""; accounts.listenBrainzUser = ""; saveAccounts() }

    /// Connexion Last.fm (le mot de passe sert une fois et n'est jamais gardé).
    public func loginLastFm(apiKey: String, secret: String, user: String, password: String) async throws {
        let k = apiKey.trimmingCharacters(in: .whitespaces), s = secret.trimmingCharacters(in: .whitespaces)
        let o = try await lastFmCall(["method": "auth.getMobileSession", "api_key": k, "username": user.trimmingCharacters(in: .whitespaces),
                                      "password": password], secret: s)
        guard let key = o.at("session.key").string, !key.isEmpty else { throw ScrobbleError.message("Last.fm : réponse inattendue") }
        accounts.lastFmKey = k; accounts.lastFmSecret = s; accounts.lastFmSession = key
        accounts.lastFmUser = o.at("session.name").string ?? user
        saveAccounts()
        await flush()
    }

    public func logoutLastFm() { accounts.lastFmKey = ""; accounts.lastFmSecret = ""; accounts.lastFmSession = ""; accounts.lastFmUser = ""; saveAccounts() }

    public enum ScrobbleError: LocalizedError {
        case message(String)
        public var errorDescription: String? { if case .message(let m) = self { return m }; return nil }
    }

    // MARK: - Envois

    private func sendLastFm() async {
        while true {
            let batch = queue.filter { !$0.lfmDone }.prefix(50)
            guard !batch.isEmpty else { return }
            var params = ["method": "track.scrobble", "api_key": accounts.lastFmKey, "sk": accounts.lastFmSession]
            for (i, p) in batch.enumerated() {
                params["artist[\(i)]"] = p.artist
                params["track[\(i)]"] = p.track
                params["timestamp[\(i)]"] = String(p.at)
                if !p.album.isEmpty { params["album[\(i)]"] = p.album }
                if p.duration > 0 { params["duration[\(i)]"] = String(p.duration) }
            }
            do { _ = try await lastFmCall(params, secret: accounts.lastFmSecret) } catch {
                lastError = error.localizedDescription
                return
            }
            lastError = nil
            let sent = Set(batch)
            queue = queue.map { var p = $0; if sent.contains(p) { p.lfmDone = true }; return p }
            persist()
        }
    }

    private func sendListenBrainz() async {
        var size = 100
        while true {
            let batch = queue.filter { !$0.lbDone }.prefix(size)
            guard !batch.isEmpty else { return }
            let payload: [[String: Any]] = batch.map { p in
                var meta: [String: Any] = ["artist_name": p.artist, "track_name": p.track]
                if !p.album.isEmpty { meta["release_name"] = p.album }
                var info: [String: Any] = ["submission_client": "MeloDyx"]
                if p.duration > 0 { info["duration"] = p.duration }
                meta["additional_info"] = info
                return ["listened_at": p.at, "track_metadata": meta]
            }
            var r = URLRequest(url: URL(string: "https://api.listenbrainz.org/1/submit-listens")!)
            r.httpMethod = "POST"
            r.setValue("Token \(accounts.listenBrainzToken)", forHTTPHeaderField: "Authorization")
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
            r.httpBody = try? JSONSerialization.data(withJSONObject: ["listen_type": batch.count == 1 ? "single" : "import", "payload": payload])
            let code = ((try? await URLSession.shared.data(for: r))?.1 as? HTTPURLResponse)?.statusCode ?? 0
            // Une écoute refusée (400) bloquait toutes les suivantes pour toujours : envoyées une par une, la fautive est laissée
            if code == 400, batch.count > 1 { size = 1; continue }
            guard code == 200 || code == 400 else {
                lastError = "ListenBrainz injoignable"
                return
            }
            lastError = nil
            let sent = Set(batch)
            queue = queue.map { var p = $0; if sent.contains(p) { p.lbDone = true }; return p }
            persist()
        }
    }

    private func lastFmCall(_ params: [String: String], secret: String) async throws -> JSON {
        let sig = Self.signature(params, secret: secret)
        var all = params; all["api_sig"] = sig; all["format"] = "json"
        var r = URLRequest(url: URL(string: "https://ws.audioscrobbler.com/2.0/")!)
        r.httpMethod = "POST"
        r.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        var allowed = CharacterSet.alphanumerics; allowed.insert(charactersIn: "-._~")
        r.httpBody = Data(all.map { "\($0.key.addingPercentEncoding(withAllowedCharacters: allowed)!)=\($0.value.addingPercentEncoding(withAllowedCharacters: allowed)!)" }
            .joined(separator: "&").utf8)
        let o = try JSON(data: try await URLSession.shared.data(for: r).0)
        if o["error"].int != nil { throw ScrobbleError.message("Last.fm : " + (o["message"].string ?? "erreur")) }
        return o
    }

    /// Paramètres triés par nom, concaténés (nom + valeur), puis le secret, en MD5.
    static func signature(_ params: [String: String], secret: String) -> String {
        let s = params.keys.sorted().map { $0 + params[$0]! }.joined() + secret
        return Insecure.MD5.hash(data: Data(s.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// « Artiste - Titre (Official Video) » → (« Titre », « Artiste »).
    public static func clean(title: String, artist: String) -> (String, String) {
        var a = YTParse.cleanArtist(artist)
        if a.isEmpty { a = artist.trimmingCharacters(in: .whitespaces) }
        var t = title.trimmingCharacters(in: .whitespaces)
        if let r = t.range(of: #"\s+[-–—]\s+"#, options: .regularExpression) {
            let left = String(t[..<r.lowerBound]).trimmingCharacters(in: .whitespaces)
            let right = String(t[r.upperBound...]).trimmingCharacters(in: .whitespaces)
            let nl = TextTools.norm(left), na = TextTools.norm(a)
            if !right.isEmpty, !nl.isEmpty, !na.isEmpty, nl == na || nl.contains(na) || na.contains(nl) { t = right; a = left }
        }
        t = t.replacingOccurrences(of: #"\s*[(\[][^)\]]*(official|officiel|video|vidéo|clip|audio|lyrics?|paroles|visualizer|hd|4k)[^)\]]*[)\]]"#,
                                   with: "", options: [.regularExpression, .caseInsensitive])
        t = t.replacingOccurrences(of: #"\s+(\||//)\s+.*$"#, with: "", options: .regularExpression).trimmingCharacters(in: .whitespaces)
        if t.isEmpty { t = title.trimmingCharacters(in: .whitespaces) }
        return (t, a)
    }

    private func persist() {
        if let d = try? JSONEncoder().encode(queue) { try? d.write(to: file, options: .atomic) }
    }

    private func saveAccounts() {
        if let d = try? JSONEncoder().encode(accounts) { try? d.write(to: accountsFile, options: .atomic) }
    }
}
