import Foundation
import Network

/// Un petit serveur HTTP/1.1 (Network.framework), annoncé par Bonjour. Juste ce qu'il faut pour la
/// synchronisation : corps à longueur connue, réponses en mémoire ou fichiers envoyés par morceaux.
public final class MiniHTTPServer: @unchecked Sendable {

    public struct Request: Sendable {
        public var method: String
        public var path: String
        public var query: [String: String]
        public var headers: [String: String]
        /// Corps en mémoire (petit) …
        public var body: Data
        /// … ou dans un fichier temporaire (gros envoi), supprimé après la réponse.
        public var bodyFile: URL?
        /// Chemin et requête tels que reçus (pour la signature).
        public var target: String
        /// Adresse IP de l'appareil qui appelle.
        public var remoteIP: String? = nil
        public func header(_ name: String) -> String? { headers[name.lowercased()] }
    }

    public enum Body: Sendable {
        case data(Data)
        case file(URL)
    }

    public struct Response: Sendable {
        public var status: Int
        public var headers: [String: String]
        public var body: Body
        public init(status: Int, headers: [String: String] = [:], body: Body = .data(Data())) {
            self.status = status; self.headers = headers; self.body = body
        }
        public static func json(_ o: Any, status: Int = 200) -> Response {
            Response(status: status, headers: ["Content-Type": "application/json"],
                     body: .data((try? JSONSerialization.data(withJSONObject: o)) ?? Data()))
        }
        public static func text(_ s: String, status: Int) -> Response {
            Response(status: status, headers: ["Content-Type": "text/plain; charset=utf-8"], body: .data(Data(s.utf8)))
        }
    }

    public typealias Handler = @Sendable (Request) async -> Response

    private var listener: NWListener?
    private let queue = DispatchQueue(label: "melodyx.http")
    private let handler: Handler
    public private(set) var port: UInt16 = 0
    public var onState: (@Sendable (String) -> Void)?
    /// Au-delà, le corps est écrit dans un fichier temporaire.
    static let memoryLimit = 8 * 1024 * 1024
    /// Aucun morceau n'approche cette taille : au-delà, refusé.
    static let bodyLimit = 2 * 1024 * 1024 * 1024
    /// Connexion muette depuis ce délai (appareil parti, Wi-Fi coupé) : fermée.
    static let idleLimit: TimeInterval = 120
    /// Demandé avant de recevoir un gros corps.
    public var admit: (@Sendable (Request) async -> Bool)?
    private let lock = NSLock()
    /// Change à chaque arrêt ou démarrage : une nouvelle tentative programmée avant ne redémarre rien.
    private var generation = 0

    public init(handler: @escaping Handler) { self.handler = handler }

    /// Démarre sur `port` (0 = au choix du système) et s'annonce sous `name`.
    public func start(port wanted: UInt16 = 0, serviceName: String, txt: [String: String]) throws {
        try start(port: wanted, retry: true, serviceName: serviceName, txt: txt)
    }

    private func start(port wanted: UInt16, retry: Bool, serviceName: String, txt: [String: String]) throws {
        stop()
        let mine = lock.withLock { generation }
        let params = NWParameters.tcp
        params.includePeerToPeer = false
        // Port tout juste libéré (retour dans l'appli) : repris tout de suite, au lieu d'en prendre un autre que les
        // appareils jumelés ne connaissent pas
        params.allowLocalEndpointReuse = true
        let l = try NWListener(using: params, on: wanted == 0 ? .any : NWEndpoint.Port(rawValue: wanted)!)
        let record = NWTXTRecord(txt)
        l.service = NWListener.Service(name: serviceName, type: SyncProtocol.serviceType, domain: nil, txtRecord: record)
        l.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            if case .ready = state { self.port = l.port?.rawValue ?? 0 }
            // Port fixe déjà pris : n'importe quel port libre (Bonjour donne la bonne adresse aux autres)
            if case .failed = state, wanted != 0 {
                self.queue.asyncAfter(deadline: .now() + (retry ? 1 : 0)) {
                    guard self.lock.withLock({ self.generation }) == mine else { return }
                    try? self.start(port: retry ? wanted : 0, retry: false, serviceName: serviceName, txt: txt)
                }
                return
            }
            self.onState?("\(state)")
        }
        l.newConnectionHandler = { [weak self] c in self?.accept(c) }
        l.start(queue: queue)
        listener = l
    }

    public func stop() {
        lock.withLock { generation += 1 }
        listener?.cancel()
        listener = nil
        port = 0
    }

    private func accept(_ c: NWConnection) {
        c.start(queue: queue)
        let conn = Connection(connection: c, handler: handler, admit: admit, queue: queue)
        conn.watch()
        conn.readHead()
    }

    final class Connection: @unchecked Sendable {
        let c: NWConnection
        let handler: Handler
        let admit: (@Sendable (Request) async -> Bool)?
        let queue: DispatchQueue
        var buffer = Data()
        /// Fichier du corps en cours de réception : effacé si l'envoi est coupé.
        private var partial: URL?
        private var closed = false
        private var lastActivity = Date()
        /// La réponse est en préparation : le silence est normal.
        private var working = false

        init(connection: NWConnection, handler: @escaping Handler, admit: (@Sendable (Request) async -> Bool)?, queue: DispatchQueue) {
            c = connection; self.handler = handler; self.admit = admit; self.queue = queue
        }

        /// Ferme la connexion restée muette trop longtemps (vérifié toutes les 30 s).
        func watch() {
            queue.asyncAfter(deadline: .now() + 30) { [weak self] in
                guard let self, !closed else { return }
                if !working && Date().timeIntervalSince(lastActivity) > MiniHTTPServer.idleLimit { return close() }
                watch()
            }
        }

        func readHead() {
            c.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [self] data, _, done, error in
                lastActivity = Date()
                if let data { buffer.append(data) }
                if let r = buffer.range(of: Data("\r\n\r\n".utf8)) {
                    let head = String(decoding: buffer[..<r.lowerBound], as: UTF8.self)
                    let rest = Data(buffer[r.upperBound...])
                    buffer = Data()
                    guard var req = parse(head) else { return close() }
                    req.remoteIP = remoteIP()
                    // Longueur négative ou illisible : refusée (elle faisait planter l'appli)
                    guard let length = Int(req.header("content-length") ?? "0"), length >= 0 else { return send(.text("", status: 400)) }
                    guard length <= MiniHTTPServer.bodyLimit else { return send(.text("", status: 413)) }
                    if length > MiniHTTPServer.memoryLimit {
                        let asked = req
                        working = true
                        Task { [self] in
                            let ok = await self.admit?(asked) ?? true
                            self.queue.async { [self] in
                                working = false; lastActivity = Date()
                                guard ok else { return send(.text("Signature refusée", status: 401)) }
                                let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("melo-in-\(UUID().uuidString)")
                                partial = tmp
                                guard FileManager.default.createFile(atPath: tmp.path, contents: rest), let h = try? FileHandle(forWritingTo: tmp),
                                      (try? h.seekToEnd()) != nil else { return send(.text("", status: 507)) }
                                var r = asked; r.bodyFile = tmp
                                readToFile(r, handle: h, remaining: length - rest.count)
                            }
                        }
                    } else {
                        readBody(req, have: rest, length: length)
                    }
                } else if done || error != nil || buffer.count > 64 * 1024 {
                    close()
                } else {
                    readHead()
                }
            }
        }

        func readBody(_ req: Request, have: Data, length: Int) {
            if have.count >= length {
                var r = req; r.body = have.prefix(length)
                respond(r)
                return
            }
            c.receive(minimumIncompleteLength: 1, maximumLength: 1024 * 1024) { [self] data, _, done, error in
                lastActivity = Date()
                guard let data, error == nil else { return close() }
                if done && have.count + data.count < length { return close() }
                readBody(req, have: have + data, length: length)
            }
        }

        func readToFile(_ req: Request, handle: FileHandle, remaining: Int) {
            if remaining <= 0 {
                try? handle.close()
                respond(req)
                return
            }
            c.receive(minimumIncompleteLength: 1, maximumLength: min(1024 * 1024, remaining)) { [self] data, _, done, error in
                lastActivity = Date()
                guard let data, error == nil else { try? handle.close(); return close() }
                // Disque plein : refusé proprement (l'ancienne écriture arrêtait l'appli)
                do { try handle.write(contentsOf: data) } catch { try? handle.close(); return send(.text("", status: 507)) }
                if done && remaining - data.count > 0 { try? handle.close(); return close() }
                readToFile(req, handle: handle, remaining: remaining - data.count)
            }
        }

        func respond(_ req: Request) {
            working = true
            Task { [self] in
                let resp = await handler(req)
                if let f = req.bodyFile { try? FileManager.default.removeItem(at: f) }
                queue.async { [self] in working = false; lastActivity = Date(); send(resp) }
            }
        }

        func send(_ r: Response) {
            var headers = r.headers
            let length: Int64
            switch r.body {
            case .data(let d): length = Int64(d.count)
            case .file(let u): length = (try? FileManager.default.attributesOfItem(atPath: u.path)[.size] as? Int64) ?? 0
            }
            headers["Content-Length"] = String(length)
            headers["Connection"] = "close"
            var head = "HTTP/1.1 \(r.status) \(MiniHTTPServer.reason(r.status))\r\n"
            for (k, v) in headers { head += "\(k): \(v)\r\n" }
            head += "\r\n"
            switch r.body {
            case .data(let d):
                c.send(content: Data(head.utf8) + d, completion: .contentProcessed { [self] _ in close() })
            case .file(let u):
                c.send(content: Data(head.utf8), completion: .contentProcessed { [self] _ in
                    sendFile(try? FileHandle(forReadingFrom: u))
                })
            }
        }

        func sendFile(_ h: FileHandle?) {
            guard let h else { return close() }
            let chunk = (try? h.read(upToCount: 256 * 1024)) ?? nil
            guard let chunk, !chunk.isEmpty else { try? h.close(); return close() }
            c.send(content: chunk, completion: .contentProcessed { [self] error in
                lastActivity = Date()
                if error != nil { try? h.close(); return close() }
                sendFile(h)
            })
        }

        func close() {
            closed = true
            if let p = partial { try? FileManager.default.removeItem(at: p); partial = nil }
            c.cancel()
        }

        func remoteIP() -> String? {
            guard case let .hostPort(host, _) = c.currentPath?.remoteEndpoint ?? c.endpoint else { return nil }
            var s: String
            switch host {
            case .ipv4(let a): s = "\(a)"
            case .ipv6(let a): s = "\(a)"
            case .name(let n, _): s = n
            @unknown default: return nil
            }
            if let i = s.firstIndex(of: "%") { s = String(s[..<i]) }
            if s.hasPrefix("::ffff:") { s = String(s.dropFirst(7)) }
            return s.isEmpty ? nil : s
        }

        func parse(_ head: String) -> Request? {
            let lines = head.components(separatedBy: "\r\n")
            let first = lines[0].split(separator: " ")
            guard first.count >= 2 else { return nil }
            var headers: [String: String] = [:]
            for l in lines.dropFirst() {
                guard let i = l.firstIndex(of: ":") else { continue }
                headers[l[..<i].lowercased()] = l[l.index(after: i)...].trimmingCharacters(in: .whitespaces)
            }
            let target = String(first[1])
            let comps = URLComponents(string: "http://x" + target)
            let query = Dictionary((comps?.queryItems ?? []).map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { a, _ in a })
            return Request(method: String(first[0]), path: comps?.percentEncodedPath.removingPercentEncoding ?? target,
                           query: query, headers: headers, body: Data(), bodyFile: nil, target: target)
        }
    }

    static func reason(_ s: Int) -> String {
        switch s {
        case 200: return "OK"
        case 201: return "Created"
        case 204: return "No Content"
        case 400: return "Bad Request"
        case 401: return "Unauthorized"
        case 403: return "Forbidden"
        case 404: return "Not Found"
        case 409: return "Conflict"
        case 413: return "Content Too Large"
        case 415: return "Unsupported Media Type"
        case 507: return "Insufficient Storage"
        default: return "Error"
        }
    }
}
