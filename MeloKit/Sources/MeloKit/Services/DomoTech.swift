import CryptoKit
import Foundation

/// Envoi des statistiques d'écoute (la sauvegarde `melodyx-backup`) à DomoTech sur l'ordinateur,
/// sans l'appli DomoTech sur le téléphone : MeloDyx parle directement à l'ordinateur jumelé,
/// avec le même protocole que DomoTech Android (QR code, HTTPS au certificat épinglé, jeton).
public struct DomoTechComputer: Codable, Hashable, Identifiable, Sendable {
    public var name: String
    public var host: String
    public var ip: String
    public var port: Int
    public var token: String
    /// Empreinte SHA-256 (hexadécimal) du certificat de l'ordinateur.
    public var fingerprint: String
    public var lastSent: Date?
    public var lastError: String?
    public var id: String { fingerprint }

    /// `entrepot://jumeler?n=&h=&ip=&p=&t=&fp=&mac=`, affiché par DomoTech sur l'ordinateur.
    public static func parse(_ link: String) -> DomoTechComputer? {
        guard let c = URLComponents(string: link.trimmingCharacters(in: .whitespacesAndNewlines)),
              c.scheme == "entrepot" || c.scheme == "domotech", c.host == "jumeler" else { return nil }
        let q = Dictionary((c.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { a, _ in a })
        guard let t = q["t"], !t.isEmpty, let fp = q["fp"]?.lowercased(), fp.count == 64, let p = q["p"].flatMap(Int.init) else { return nil }
        return DomoTechComputer(name: q["n"] ?? "Ordinateur", host: q["h"] ?? "", ip: q["ip"] ?? "", port: p, token: t, fingerprint: fp)
    }
}

public final class DomoTechClient: NSObject, URLSessionDelegate, @unchecked Sendable {

    public enum Failure: LocalizedError {
        case unreachable, status(Int, String), certificate
        public var errorDescription: String? {
            switch self {
            case .unreachable: return "Ordinateur injoignable : allumé, DomoTech ouvert, même Wi-Fi ?"
            case .certificate: return "Ce n'est pas l'ordinateur jumelé (certificat différent) : jumelle-le de nouveau."
            case .status(401, _): return "L'ordinateur a refusé le jeton : jumelle-le de nouveau."
            case .status(507, _): return "Le disque de l'ordinateur est plein."
            case .status(let c, let m): return m.isEmpty ? "L'ordinateur a répondu \(c)." : m
            }
        }
    }

    let computer: DomoTechComputer
    private var session: URLSession!
    private var certMismatch = false

    public init(_ computer: DomoTechComputer) {
        self.computer = computer
        super.init()
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 20
        session = URLSession(configuration: c, delegate: self, delegateQueue: nil)
    }

    /// Le certificat de l'ordinateur est auto-signé : on n'accepte que celui dont l'empreinte est dans le QR code.
    public func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                           completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let leaf = chain.first else {
            return completionHandler(.cancelAuthenticationChallenge, nil)
        }
        let der = SecCertificateCopyData(leaf) as Data
        let fp = SHA256.hash(data: der).map { String(format: "%02x", $0) }.joined()
        if fp == computer.fingerprint {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            certMismatch = true
            completionHandler(.cancelAuthenticationChallenge, nil)
        }
    }

    /// À appeler à la fin : une session garde son délégué en mémoire tant qu'elle n'est pas fermée.
    public func close() { session.finishTasksAndInvalidate() }

    func bases() -> [String] {
        var out: [String] = []
        if !computer.ip.isEmpty { out.append("https://\(computer.ip):\(computer.port)") }
        if !computer.host.isEmpty { out.append("https://\(computer.host):\(computer.port)") }
        return out
    }

    func call(_ method: String, _ path: String, body: Data? = nil, headers: [String: String] = [:]) async throws -> (Data, Int) {
        var lastError: Error = Failure.unreachable
        for base in bases() {
            // Nom d'ordinateur avec une espace, un accent… : adresse suivante, au lieu de fermer l'appli
            guard let url = URL(string: base + path) else { continue }
            var r = URLRequest(url: url)
            r.httpMethod = method
            r.setValue("Bearer \(computer.token)", forHTTPHeaderField: "Authorization")
            for (k, v) in headers { r.setValue(v, forHTTPHeaderField: k) }
            r.httpBody = body
            do {
                let (data, resp) = try await session.data(for: r)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                return (data, code)
            } catch {
                lastError = certMismatch ? Failure.certificate : error
            }
        }
        throw lastError is Failure ? lastError : Failure.unreachable
    }

    /// État de l'ordinateur (nom, espace libre…).
    public func status() async throws -> JSON {
        let (data, code) = try await call("GET", "/v1/etat")
        guard code == 200 else { throw Failure.status(code, "") }
        return try JSON(data: data)
    }

    /// Envoie la sauvegarde (nom conseillé : `MeloDyx-iPhone-AAAA-MM-JJ.json`). L'ordinateur garde une
    /// sauvegarde par jour et par appareil, et fusionne celles de l'iPhone et d'Android pour ses statistiques.
    public func send(_ data: Data, name: String) async throws {
        let sha = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        let path = "/v1/depot/melodyx/" + (name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? name)
        let (reply, code) = try await call("PUT", path, body: data, headers: ["X-SHA256": sha, "Content-Type": "application/json"])
        // 201 reçu, 200 déjà présent ou remplacé, 409 gardé sous un autre nom : tout va bien
        guard [200, 201, 409].contains(code) else {
            throw Failure.status(code, (try? JSON(data: reply))?["erreur"].string ?? "")
        }
    }

    /// Nom du fichier du jour pour cet appareil (sans chiffres dans le nom de l'appareil : DomoTech les lit comme une date).
    public static func fileName(device: String, date: Date = Date()) -> String {
        let f = DateFormatter(); f.dateFormat = "yyyy-MM-dd"; f.locale = Locale(identifier: "en_US_POSIX")
        let label = device.filter { $0.isLetter }
        return "MeloDyx-\(label.isEmpty ? "iPhone" : label)-\(f.string(from: date)).json"
    }
}
