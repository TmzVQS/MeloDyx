// Adapté de NewPipe (https://github.com/TeamNewPipe/NewPipe), comme MeloDyx Android (potoken/).
// Copyright (C) NewPipe contributors — GPL-3.0-or-later.
//
// Jetons d'intégrité (« poToken ») demandés par YouTube pour servir les flux complets : BotGuard,
// le programme anti-robot de YouTube, est exécuté dans une page web invisible (WKWebView), comme
// dans un navigateur ; il fournit un jeton pour la session (visitorData) et un par vidéo.
import Foundation
import WebKit

@MainActor
public final class PoTokenGenerator: NSObject, WKNavigationDelegate {

    public enum Failure: LocalizedError {
        case load(String), botguard(String), http(Int)
        public var errorDescription: String? {
            switch self {
            case .load(let m): return "Page BotGuard : \(m)"
            case .botguard(let m): return "BotGuard : \(m)"
            case .http(let c): return "Service BotGuard : réponse \(c)"
            }
        }
    }

    static let apiKey = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw" // clé publique de la page web de BotGuard
    static let requestKey = "O43z0dpjhgX20SCx4KAo"
    // Le vrai moteur de la page (Safari) : annoncée comme Chrome sous Windows, elle est repérée et ses jetons sont refusés (403)
    static let userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"

    private let webView: WKWebView
    private var loaded: CheckedContinuation<Void, Error>?
    public private(set) var expiresAt = Date.distantPast
    /// Défi pris sur la page d'accueil (jetons acceptés), et non par l'ancien service.
    private(set) var fromHomepage = false

    private override init() {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 1, height: 1), configuration: config)
        webView.customUserAgent = Self.userAgent
        super.init()
        webView.navigationDelegate = self
    }

    public var isExpired: Bool { Date() >= expiresAt }

    /// Charge BotGuard, l'exécute et obtient le jeton d'intégrité (quelques secondes).
    public static func make() async throws -> PoTokenGenerator {
        let g = PoTokenGenerator()
        try await g.start()
        return g
    }

    private func start() async throws {
        guard let url = Bundle.module.url(forResource: "po_token", withExtension: "html"),
              let html = try? String(contentsOf: url, encoding: .utf8) else { throw Failure.load("page absente") }
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            loaded = c
            webView.loadHTMLString(html, baseURL: URL(string: "https://www.youtube.com"))
            Task { [weak self] in
                try? await Task.sleep(nanoseconds: 30_000_000_000)
                self?.loaded?.resume(throwing: Failure.load("trop long")); self?.loaded = nil
            }
        }
        // Le défi de la page d'accueil ; l'ancien service (« Create ») donne des jetons que YouTube refuse après 1 Mo (403)
        let data: [String: Any]
        if let home = try? await homepageChallenge() { data = home; fromHomepage = true } else {
            data = try Self.parseChallenge(await Self.service("Create", body: "[ \"\(Self.requestKey)\" ]"))
        }
        let response = try await run(
            "const r = await runBotGuard(data); globalThis.webPoSignalOutput = r.webPoSignalOutput; return r.botguardResponse;",
            arguments: ["data": data])
        guard let botguardResponse = response as? String else { throw Failure.botguard("pas de réponse") }
        let it = try await Self.service("GenerateIT", body: "[ \"\(Self.requestKey)\", \"\(botguardResponse)\" ]")
        let parsed = try JSON(data: Data(it.utf8))
        guard let tokenB64 = parsed[0].string, let token = Self.youtubeBase64(tokenB64) else { throw Failure.botguard("jeton d'intégrité illisible") }
        let ttl = parsed[1].int ?? 3600
        expiresAt = Date().addingTimeInterval(Double(ttl) - 600)
        _ = try await run("globalThis.integrityToken = new Uint8Array(bytes); return true;", arguments: ["bytes": token.map { Int($0) }])
    }

    /// Jeton pour un identifiant (visitorData pour les flux, identifiant de vidéo pour le lecteur).
    public func mint(_ identifier: String) async throws -> String {
        let r = try? await run(
            "const t = obtainPoToken(webPoSignalOutput, integrityToken, new TextEncoder().encode(id)); return Array.from(t);",
            arguments: ["id": identifier])
        guard let bytes = r as? [Any] else { throw Failure.botguard("jeton non généré") }
        let data = Data(bytes.compactMap { ($0 as? NSNumber)?.uint8Value })
        return data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
    }

    public func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loaded?.resume(); loaded = nil
    }

    public func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        loaded?.resume(throwing: Failure.load(error.localizedDescription)); loaded = nil
    }

    public func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        loaded?.resume(throwing: Failure.load(error.localizedDescription)); loaded = nil
    }

    /// Page fermée par iOS (mémoire, arrière-plan) : à refaire.
    public func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        expiresAt = .distantPast
        loaded?.resume(throwing: Failure.load("fermée par iOS")); loaded = nil
    }

    /// Défi BotGuard de la page d'accueil de YouTube, avec la configuration de cette page (BotGuard y lit EVENT_ID), comme
    /// bgutil-ytdlp-pot-provider.
    private func homepageChallenge() async throws -> [String: Any] {
        func get(_ url: URL) async throws -> String {
            var r = URLRequest(url: url)
            r.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
            r.setValue("en-US,en;q=0.7", forHTTPHeaderField: "Accept-Language")
            let (d, resp) = try await URLSession.shared.data(for: r)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            guard code == 200 else { throw Failure.http(code) }
            return String(decoding: d, as: UTF8.self)
        }
        let page = try await get(URL(string: "https://www.youtube.com/")!)
        guard let config = PlayerScript.match(#"(?s)ytcfg\.set\((\{.+?\})\);"#, page),
              let attestation = PlayerScript.match(#"window\.ytAtN\(\s*(\{[\s\S]*?\})\s*\)"#, page) else { throw Failure.botguard("défi absent de la page") }
        let found = try await run("""
            window.yt = { config_: JSON.parse(config) };
            let r = new Function("return (" + attestation + ")")().R;
            if (typeof r === "string") r = JSON.parse(r);
            const c = r.bgChallenge;
            return { program: c.program, globalName: c.globalName, url: c.interpreterUrl.privateDoNotAccessOrElseTrustedResourceUrlWrappedValue };
            """, arguments: ["config": config, "attestation": attestation])
        guard let c = found as? [String: Any], let program = c["program"] as? String, let name = c["globalName"] as? String,
              let path = c["url"] as? String, let url = URL(string: path.hasPrefix("//") ? "https:" + path : path),
              url.scheme == "https", let host = url.host, host == "www.google.com" || host.hasSuffix(".google.com") || host.hasSuffix(".youtube.com") else {
            throw Failure.botguard("défi illisible")
        }
        return ["program": program, "globalName": name,
                "interpreterJavascript": ["privateDoNotAccessOrElseSafeScriptWrappedValue": try await get(url)]]
    }

    // MARK: - Outils

    /// Un script de la page, 30 s au plus : une promesse jamais tenue bloquait le téléchargement (et sa place) pour toujours.
    private func run(_ js: String, arguments: [String: Any]) async throws -> Any? {
        final class Once { var c: CheckedContinuation<Any?, Error>?; init(_ c: CheckedContinuation<Any?, Error>) { self.c = c } }
        return try await withCheckedThrowingContinuation { (c: CheckedContinuation<Any?, Error>) in
            let once = Once(c)
            webView.callAsyncJavaScript(js, arguments: arguments, in: nil, in: .page) { r in
                once.c?.resume(with: r.map { $0 as Any? }); once.c = nil
            }
            Task {
                try? await Task.sleep(nanoseconds: 30_000_000_000)
                once.c?.resume(throwing: Failure.botguard("pas de réponse en 30 s")); once.c = nil
            }
        }
    }

    static func service(_ method: String, body: String) async throws -> String {
        var r = URLRequest(url: URL(string: "https://www.youtube.com/api/jnn/v1/\(method)")!)
        r.httpMethod = "POST"
        r.httpBody = Data(body.utf8)
        r.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        r.setValue("application/json", forHTTPHeaderField: "Accept")
        r.setValue("application/json+protobuf", forHTTPHeaderField: "Content-Type")
        r.setValue(apiKey, forHTTPHeaderField: "x-goog-api-key")
        r.setValue("grpc-web-javascript/0.1", forHTTPHeaderField: "x-user-agent")
        let (data, resp) = try await URLSession.shared.data(for: r)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard code == 200 else { throw Failure.http(code) }
        return String(decoding: data, as: UTF8.self)
    }

    /// Données du défi (éventuellement brouillées : base64 puis +97 sur chaque octet).
    static func parseChallenge(_ raw: String) throws -> [String: Any] {
        let scrambled = try JSON(data: Data(raw.utf8))
        var c = scrambled[0]
        if let s = scrambled[1].string, let bytes = youtubeBase64(s) {
            let text = String(decoding: Data(bytes.map { $0 &+ 97 }), as: UTF8.self)
            c = try JSON(data: Data(text.utf8))
        }
        let script = c[1].array.first { $0.string != nil }?.string
        let url = c[2].array.first { $0.string != nil }?.string
        guard let program = c[4].string, let globalName = c[5].string else { throw Failure.botguard("défi illisible") }
        var interpreter: [String: Any] = [:]
        if let script { interpreter["privateDoNotAccessOrElseSafeScriptWrappedValue"] = script }
        if let url { interpreter["privateDoNotAccessOrElseTrustedResourceUrlWrappedValue"] = url }
        return ["messageId": c[0].string ?? "", "interpreterJavascript": interpreter, "interpreterHash": c[3].string ?? "",
                "program": program, "globalName": globalName, "clientExperimentsStateBlob": c[7].string ?? ""]
    }

    /// Base64 de YouTube (« - _ . » au lieu de « + / = »).
    static func youtubeBase64(_ s: String) -> [UInt8]? {
        var b = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/").replacingOccurrences(of: ".", with: "=")
        while b.count % 4 != 0 { b += "=" }
        return Data(base64Encoded: b).map { [UInt8]($0) }
    }
}
