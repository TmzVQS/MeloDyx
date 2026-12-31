// Les adresses des flux des clients web et téléviseur sont brouillées : une signature (« s ») à décoder et un paramètre « n »
// à transformer, avec les fonctions du lecteur JavaScript de YouTube (base.js). Elles sont trouvées par le décodeur de yt-dlp
// (https://github.com/yt-dlp/ejs, domaine public ; ejs-lib et ejs-core dans Resources), qui analyse vraiment le script :
// une recherche de texte ne suffit plus, YouTube masque les noms. Tout tourne dans JavaScriptCore, sans navigateur.
import Foundation
import JavaScriptCore

public final class PlayerScript: @unchecked Sendable {

    public enum Failure: LocalizedError {
        case download, parse(String), js(String)
        public var errorDescription: String? {
            switch self {
            case .download: return "Lecteur YouTube introuvable."
            case .parse(let m): return "Lecteur YouTube illisible (\(m))."
            case .js(let m): return "Lecteur YouTube : \(m)"
            }
        }
    }

    public let hash: String
    public let signatureTimestamp: Int
    private let context: JSContext
    private let lock = NSLock()
    private var nCache: [String: String] = [:]

    /// `solved` : script déjà analysé par [solve].
    init(hash: String, solved: String) throws {
        self.hash = hash
        guard let sts = Self.match(#"^// horodatage=(\d+)\n"#, solved).flatMap(Int.init) else { throw Failure.parse("horodatage") }
        signatureTimestamp = sts
        guard let ctx = JSContext() else { throw Failure.js("JavaScriptCore indisponible") }
        context = ctx
        var jsError: String?
        ctx.exceptionHandler = { _, e in jsError = e?.toString() }
        ctx.setObject(solved, forKeyedSubscript: "melodyx_code" as NSString)
        ctx.evaluateScript("""
        var melodyx = { n: null, sig: null };
        Function("_result", melodyx_code)(melodyx);
        melodyx_code = undefined;
        function melodyx_n(n) { return melodyx.n(n); }
        function melodyx_sig(s) { return melodyx.sig(s); }
        """)
        if let e = jsError { throw Failure.js(e) }
        // Essayé tout de suite : un script mal compris donne des adresses refusées (403), sans autre message
        _ = try transformN("abcdefghijklmnop")
    }

    /// Analyse le lecteur (environ 3 s, 5 Mo) : le résultat est gardé sur disque.
    static func solve(_ code: String) throws -> String {
        guard let sts = match(#"signatureTimestamp[=:](\d+)"#, code) else { throw Failure.parse("horodatage") }
        #if os(iOS) && !targetEnvironment(simulator)
        // L'analyse prend jusqu'à 280 Mo un court instant : pas en arrière-plan ni quand il en reste peu, iOS fermerait l'appli
        guard os_proc_available_memory() > 450 << 20 else { throw Failure.js("pas assez de mémoire") }
        #endif
        func resource(_ name: String) throws -> String {
            guard let u = Bundle.module.url(forResource: name, withExtension: "js"), let s = try? String(contentsOf: u, encoding: .utf8) else { throw Failure.js(name + " absent") }
            return s
        }
        guard let ctx = JSContext() else { throw Failure.js("JavaScriptCore indisponible") }
        var jsError: String?
        ctx.exceptionHandler = { _, e in jsError = jsError ?? e?.toString() }
        ctx.evaluateScript(try resource("ejs-lib.min"))
        ctx.evaluateScript("""
        globalThis.require = n => lib.lib[n];
        globalThis.structuredClone = globalThis.structuredClone || (v => Array.isArray(v) ? v.map(structuredClone)
          : v && typeof v == "object" && !(v instanceof RegExp) ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, structuredClone(x)])) : v);
        """)
        ctx.evaluateScript(try resource("ejs-core.min"))
        ctx.setObject(code, forKeyedSubscript: "melodyx_player" as NSString)
        let out = ctx.evaluateScript("""
        (jsc.default || jsc)({ type: "player", player: melodyx_player, output_preprocessed: true, requests: [] }).preprocessed_player
        """)
        if let e = jsError { throw Failure.js(e) }
        guard let out, out.isString, let solved = out.toString(), !solved.isEmpty else { throw Failure.parse("lecteur") }
        return "// horodatage=\(sts)\n" + solved
    }

    /// Signature décodée.
    public func decipher(_ s: String) throws -> String {
        try lock.withLock {
            guard let r = context.objectForKeyedSubscript("melodyx_sig")?.call(withArguments: [s]), r.isString, let out = r.toString() else {
                throw Failure.js("signature")
            }
            return out
        }
    }

    /// Paramètre « n » transformé (sinon YouTube ralentit le flux à l'extrême).
    public func transformN(_ n: String) throws -> String {
        try lock.withLock {
            if let c = nCache[n] { return c }
            guard let r = context.objectForKeyedSubscript("melodyx_n")?.call(withArguments: [n]), r.isString, let out = r.toString(),
                  out != n, !out.hasPrefix("enhanced_except") else { throw Failure.js("paramètre n") }
            nCache[n] = out
            return out
        }
    }

    /// Adresse finale d'un format du client web (signature, « n », jeton du flux).
    public func streamURL(format: JSON, poToken: String?) throws -> URL {
        var urlString: String
        if let u = format["url"].string { urlString = u }
        else if let cipher = format["signatureCipher"].string ?? format["cipher"].string {
            let q = Dictionary(URLComponents(string: "?" + cipher)?.queryItems?.map { ($0.name, $0.value ?? "") } ?? [], uniquingKeysWith: { a, _ in a })
            guard let base = q["url"], let s = q["s"] else { throw Failure.parse("format chiffré") }
            urlString = base + "&" + (q["sp"] ?? "signature") + "=" + (try decipher(s)).addingPercentEncoding(withAllowedCharacters: .alphanumerics)!
        } else { throw Failure.parse("format sans adresse") }
        guard var comps = URLComponents(string: urlString) else { throw Failure.parse("adresse") }
        var items = comps.queryItems ?? []
        if let i = items.firstIndex(where: { $0.name == "n" }), let n = items[i].value { items[i].value = try transformN(n) }
        if let poToken { items.append(URLQueryItem(name: "pot", value: poToken)) }
        comps.queryItems = items
        guard let url = comps.url else { throw Failure.parse("adresse") }
        return url
    }

    // MARK: - Chargement (gardé sur disque par version du lecteur)

    nonisolated(unsafe) private static var current: [String: PlayerScript] = [:]
    private static let loadLock = NSLock()

    /// `tv` : variante « téléviseur » du lecteur (client TVHTML5, comme yt-dlp).
    public static func load(cacheFolder: URL? = nil, session: URLSession = .shared, tv: Bool = false) async throws -> PlayerScript {
        try await Loader.shared.get(cacheFolder: cacheFolder, session: session, tv: tv)
    }

    /// Un seul chargement à la fois, partagé par tous les titres qui l'attendent : chacun analysait le lecteur de son côté
    /// (jusqu'à 280 Mo de mémoire chacun). Gardé une heure, échec compris (dix minutes).
    private actor Loader {
        static let shared = Loader()
        private var running: [String: Task<PlayerScript, Error>] = [:]
        private var done: [String: (at: Date, result: Result<PlayerScript, Error>)] = [:]
        private var last: Task<PlayerScript, Error>?

        func get(cacheFolder: URL?, session: URLSession, tv: Bool) async throws -> PlayerScript {
            let key = (tv ? "tv" : "web") + (session === URLSession.shared ? "" : "\(ObjectIdentifier(session))")
            if let d = done[key] {
                switch d.result {
                case .success(let p): if Date().timeIntervalSince(d.at) < 3600 { return p }
                case .failure(let e): if Date().timeIntervalSince(d.at) < 600 { throw e }
                }
            }
            if let t = running[key] { return try await t.value }
            let before = last
            let t = Task { _ = await before?.result; return try await PlayerScript.fetch(cacheFolder: cacheFolder, session: session, tv: tv) }
            running[key] = t
            last = t
            let r = await t.result
            running[key] = nil
            // Une coupure du réseau ne dit rien du lecteur : réessayé au prochain titre
            if case .failure(let e) = r, e is URLError || e is CancellationError {} else { done[key] = (Date(), r) }
            return try r.get()
        }
    }

    private static func fetch(cacheFolder: URL?, session: URLSession, tv: Bool) async throws -> PlayerScript {
        let (data, _) = try await session.data(from: URL(string: "https://www.youtube.com/iframe_api")!)
        guard let hash = match(#"player\\?/([a-z0-9]{8})\\?/"#, String(decoding: data, as: UTF8.self)) else { throw Failure.download }
        let variant = tv ? "tv" : "web"
        if let c = loadLock.withLock({ current[variant] }), c.hash == hash { return c }
        let folder = cacheFolder ?? FileManager.default.temporaryDirectory
        let file = folder.appendingPathComponent("youtube-player-\(hash)-\(variant)2.js")
        var code = (try? String(contentsOf: file, encoding: .utf8)) ?? ""
        if code.isEmpty {
            let path = tv ? "player_ias_tcl.vflset/en_US/base.js" : "player_ias.vflset/en_GB/base.js"
            let (js, resp) = try await session.data(from: URL(string: "https://www.youtube.com/s/player/\(hash)/\(path)")!)
            guard (resp as? HTTPURLResponse)?.statusCode == 200 else { throw Failure.download }
            code = try solve(String(decoding: js, as: UTF8.self))
            // Les anciennes versions du lecteur (2 Mo chacune) ne servent plus
            for old in (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
            where old.lastPathComponent.hasPrefix("youtube-player-") && !(old.lastPathComponent.contains(hash) && old.lastPathComponent.hasSuffix("2.js")) { try? FileManager.default.removeItem(at: old) }
            try? Data(code.utf8).write(to: file, options: .atomic)
        }
        let p: PlayerScript
        do { p = try PlayerScript(hash: hash, solved: code) } catch {
            // Copie gardée abîmée : retéléchargée la prochaine fois
            try? FileManager.default.removeItem(at: file)
            throw error
        }
        loadLock.withLock { current[variant] = p }
        return p
    }

    // MARK: - Motifs

    static func groups(_ pattern: String, _ s: String) -> [String]? {
        guard let re = try? NSRegularExpression(pattern: pattern),
              let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) else { return nil }
        return (0..<m.numberOfRanges).map { i in Range(m.range(at: i), in: s).map { String(s[$0]) } ?? "" }
    }

    static func match(_ pattern: String, _ s: String) -> String? { groups(pattern, s).flatMap { $0.count > 1 ? $0[1] : nil } }
}
