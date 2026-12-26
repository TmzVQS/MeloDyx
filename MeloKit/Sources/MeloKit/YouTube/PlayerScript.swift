// Adapté de NewPipe Extractor (YoutubeSignatureUtils, YoutubeThrottlingParameterUtils), GPL-3.0-or-later.
//
// Les adresses des flux du client web sont brouillées : une signature (« s ») à décoder et un
// paramètre « n » à transformer, avec les fonctions du lecteur JavaScript de YouTube (base.js).
// Le lecteur est exécuté tel quel dans JavaScriptCore, sans navigateur.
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

    init(hash: String, code: String) throws {
        self.hash = hash
        guard let sts = Self.match(#"signatureTimestamp[=:](\d+)"#, code).flatMap(Int.init) else { throw Failure.parse("horodatage") }
        signatureTimestamp = sts
        guard let ctx = JSContext() else { throw Failure.js("JavaScriptCore indisponible") }
        context = ctx
        var jsError: String?
        ctx.exceptionHandler = { _, e in jsError = e?.toString() }

        // La fonction qui prépare l'adresse d'un flux (elle pose « alr=yes ») décode aussi la signature
        // et transforme le paramètre « n » : fn(adresse, nom du paramètre de signature, signature)
        guard let nName = Self.match(#"(\w*)=function\(.*\)\{.*set\("alr","yes"\);\w&&"#, code) else { throw Failure.parse("fonction n") }

        // Tout le lecteur, sorti de son enveloppe, avec ce qu'il attend d'un navigateur
        let stripped = code.replacingOccurrences(of: "var _yt_player={};(function(g){var window=this;", with: "")
            .replacingOccurrences(of: "})(_yt_player);", with: "")
        let shims = """
        var g = {};
        globalThis.XMLHttpRequest = globalThis.XMLHttpRequest || { prototype: {} };
        globalThis.location = { hash: "", host: "www.youtube.com", hostname: "www.youtube.com", href: "https://www.youtube.com/",
          origin: "https://www.youtube.com", password: "", pathname: "/", port: "", protocol: "https:", search: "", username: "" };
        globalThis.document = globalThis.document || Object.create(null);
        globalThis.navigator = globalThis.navigator || Object.create(null);
        globalThis.self = globalThis; globalThis.window = globalThis;
        """
        let helpers = """
        function melodyx_n(n){
          const url = \(nName)("https://www.youtube.com/", "s", undefined);
          url.set("n", n);
          const proto = Object.getPrototypeOf(url);
          const keys = Object.keys(proto).concat(Object.getOwnPropertyNames(proto));
          for (let i = 0; i < keys.length; i++) {
            const key = keys[i];
            if (!["constructor", "set", "get", "clone"].includes(key)) { url[key](); break; }
          }
          return url.get("n");
        }
        function melodyx_sig(s){
          const url = \(nName)("https://www.youtube.com/", "sig", s);
          return url.get("sig");
        }
        """
        ctx.evaluateScript(shims + stripped + "\n" + helpers)
        if let e = jsError { throw Failure.js(e) }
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
        let (data, _) = try await session.data(from: URL(string: "https://www.youtube.com/iframe_api")!)
        guard let hash = match(#"player\\?/([a-z0-9]{8})\\?/"#, String(decoding: data, as: UTF8.self)) else { throw Failure.download }
        let variant = tv ? "tv" : "web"
        if let c = loadLock.withLock({ current[variant] }), c.hash == hash { return c }
        let folder = cacheFolder ?? FileManager.default.temporaryDirectory
        let file = folder.appendingPathComponent("youtube-player-\(hash)-\(variant).js")
        var code = (try? String(contentsOf: file, encoding: .utf8)) ?? ""
        if code.isEmpty {
            let path = tv ? "tv-player-ias.vflset/tv-player-ias.js" : "player_ias.vflset/en_GB/base.js"
            let (js, resp) = try await session.data(from: URL(string: "https://www.youtube.com/s/player/\(hash)/\(path)")!)
            guard (resp as? HTTPURLResponse)?.statusCode == 200 else { throw Failure.download }
            code = String(decoding: js, as: UTF8.self)
            try? js.write(to: file)
        }
        let p = try PlayerScript(hash: hash, code: code)
        loadLock.withLock { current[variant] = p }
        return p
    }

    // MARK: - Motifs

    static let sigPatterns = [
        #"\b(?:[a-zA-Z0-9_$]+)&&\((?:[a-zA-Z0-9_$]+)=([a-zA-Z0-9_$]{2,})\((\d+,)decodeURIComponent\((?:[a-zA-Z0-9_$]+)\)\)"#,
        #"\b(?:[a-zA-Z0-9_$]+)&&\((?:[a-zA-Z0-9_$]+)=([a-zA-Z0-9_$]{2,})\(decodeURIComponent\((?:[a-zA-Z0-9_$]+)\)\)"#,
        #"\bm=([a-zA-Z0-9$]{2,})\(decodeURIComponent\(h\.s\)\)"#,
        #"\bc&&\(c=([a-zA-Z0-9$]{2,})\(decodeURIComponent\(c\)\)"#,
        #"(?:\b|[^a-zA-Z0-9$])([a-zA-Z0-9$]{2,})\s*=\s*function\(\s*a\s*\)\s*\{\s*a\s*=\s*a\.split\(\s*""\s*\)"#,
        #"([\w$]+)\s*=\s*function\((\w+)\)\{\s*\2=\s*\2\.split\(""\)\s*;"#,
    ]

    static func groups(_ pattern: String, _ s: String) -> [String]? {
        guard let re = try? NSRegularExpression(pattern: pattern),
              let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) else { return nil }
        return (0..<m.numberOfRanges).map { i in Range(m.range(at: i), in: s).map { String(s[$0]) } ?? "" }
    }

    static func match(_ pattern: String, _ s: String) -> String? { groups(pattern, s).flatMap { $0.count > 1 ? $0[1] : nil } }
}
