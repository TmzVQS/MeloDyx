import Foundation

/// Ce que la synchronisation demande à l'appli.
public protocol SyncHost: AnyObject, Sendable {
    func syncMe() async -> DeviceInfo
    func syncPeers() async -> [Peer]
    /// Clé du QR code affiché en ce moment (nil = pas de jumelage en cours).
    func syncPairingKey() async -> Data?
    func syncDidPair(_ peer: Peer) async
    func syncTouch(_ peerID: String, ip: String?, port: Int?) async
    /// Playlists, écoutes, corrections… de cet appareil.
    func syncExport() async -> BackupData
    /// Remplace par le résultat fusionné.
    func syncApply(_ merged: BackupData) async
    func syncManifest() async -> [TrackInfo]
    /// Fichier d'un morceau, dans un format que l'autre sait lire (nil = absent ou format impossible).
    func syncFile(id: String, accept: [String]) async -> URL?
    /// Morceaux que cet appareil veut parmi ceux de l'autre.
    func syncWanted(from theirs: [TrackInfo]) async -> [TrackInfo]
    /// Un morceau reçu (fichier temporaire, à déplacer).
    func syncReceive(_ info: TrackInfo, file: URL) async -> Bool
    func syncLog(_ line: String) async
    /// Un autre appareil vient de se synchroniser avec celui-ci.
    func syncReceived(from peerID: String) async
}

extension SyncHost {
    public func syncReceived(from peerID: String) async {}
}

/// Transferts de morceaux confiés à iOS (session d'arrière-plan) : ils continuent écran verrouillé et appli fermée.
public protocol SyncTransfers: AnyObject, Sendable {
    /// Identifiants des morceaux déjà en cours de transfert (pas mis deux fois en file).
    func pending() async -> Set<String>
    func enqueueDownload(_ request: URLRequest, info: TrackInfo) async
    func enqueueUpload(_ request: URLRequest, file: URL, info: TrackInfo) async
}

/// Serveur (ce que les autres appareils appellent) et client (ce que cet appareil fait chez les autres).
public final class SyncService: @unchecked Sendable {

    public enum Failure: LocalizedError {
        case unreachable, refused(Int), badReply
        public var errorDescription: String? {
            switch self {
            case .unreachable: return "Appareil injoignable (même Wi-Fi ? appli ouverte ?)."
            case .refused(401): return "L'autre appareil ne reconnaît plus celui-ci : jumelez-les de nouveau."
            case .refused(let c): return "L'autre appareil a répondu \(c)."
            case .badReply: return "Réponse illisible."
            }
        }
    }

    weak var host: SyncHost?
    /// Si présent, les morceaux passent par les transferts d'arrière-plan d'iOS.
    public var transfers: SyncTransfers?
    private var server: MiniHTTPServer?
    private let session: URLSession
    /// Formats que cet appareil sait lire (l'iPhone ne lit pas l'Opus/WebM).
    public let playable: [String]

    public init(host: SyncHost, playable: [String]) {
        self.host = host
        self.playable = playable
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 20
        c.timeoutIntervalForResource = 3600
        c.waitsForConnectivity = false
        session = URLSession(configuration: c)
    }

    // MARK: - Serveur

    public var port: UInt16 { server?.port ?? 0 }

    public func startServer(port: UInt16 = 0) async throws {
        guard let host else { return }
        let me = await host.syncMe()
        let s = MiniHTTPServer { [weak self] req in
            guard let self else { return .text("", status: 500) }
            return await self.handle(req)
        }
        // Gros envoi : signature vérifiée avant de recevoir le fichier, pas après l'avoir écrit
        s.admit = { [weak self] req in await self?.admits(req) ?? false }
        try s.start(port: port, serviceName: me.name, txt: ["id": me.id, "pf": me.platform, "v": String(SyncProtocol.version)])
        server = s
    }

    public func stopServer() { server?.stop(); server = nil }

    private func admits(_ req: MiniHTTPServer.Request) async -> Bool {
        guard let host, let key = await host.syncPeers().first(where: { $0.id == req.header("x-melo-device") ?? "" })?.key else { return false }
        return signed(req, key: key)
    }

    func handle(_ req: MiniHTTPServer.Request) async -> MiniHTTPServer.Response {
        guard let host else { return .text("", status: 500) }
        let deviceID = req.header("x-melo-device") ?? ""
        let peers = await host.syncPeers()
        let caller = peers.first { $0.id == deviceID }
        var key = caller?.key
        // Réglages de cet appareil pour l'appelant : lui envoyer mes morceaux ? recevoir les siens ?
        let sendTo = caller?.send ?? true
        let receiveFrom = caller?.receive ?? true
        let pairing = req.path == "/v1/jumeler"
        if pairing { key = await host.syncPairingKey() }
        guard let key, verify(req, key: key) else { return .text("Signature refusée", status: 401) }
        // Adresse actuelle de l'appelant, et le port où il écoute (annoncé par X-Melo-Port)
        let callerPort = Int(req.header("x-melo-port") ?? "")
        if !pairing { await host.syncTouch(deviceID, ip: req.remoteIP, port: callerPort) }

        do {
            switch (req.method, req.path) {
            case ("GET", "/v1/etat"):
                let me = await host.syncMe()
                return .json(["id": me.id, "name": me.name, "platform": me.platform, "version": SyncProtocol.version])

            case ("POST", "/v1/jumeler"):
                let o = try JSON(data: try SyncProtocol.open(req.body, key: key))
                let d = o["device"]
                guard let id = d["id"].string, !id.isEmpty else { return .text("", status: 400) }
                await host.syncDidPair(Peer(id: id, name: d["name"].string ?? "Appareil", platform: d["platform"].string ?? "", key: key,
                                            ip: req.remoteIP, port: callerPort ?? (["iOS", "iPad"].contains { (d["platform"].string ?? "").hasPrefix($0) } ? Int(SyncProtocol.iPhonePort) : nil)))
                let me = await host.syncMe()
                return try sealed(["device": me.json], key: key)

            case ("POST", "/v1/synchro"):
                let theirs = try BackupData.parse(try SyncProtocol.open(try whole(req), key: key))
                let mine = await host.syncExport()
                let merged = BackupData.merged(mine, theirs)
                await host.syncApply(merged)
                await host.syncLog("Synchronisé avec \(theirs.device?.name ?? "un appareil")")
                await host.syncReceived(from: deviceID)
                return try sealedData(try merged.data(), key: key)

            case ("GET", "/v1/morceaux"):
                let list = sendTo ? await host.syncManifest() : []
                return try sealedData(try JSONEncoder().encode(list), key: key)

            case ("POST", "/v1/souhaits"):
                let theirs = try TrackInfo.decodeList(try SyncProtocol.open(try whole(req), key: key))
                // L'autre appareil envoie ses fichiers tels quels (PUT) : on ne lui demande que ceux qu'on sait lire.
                // Le reste (Opus…) arrive converti quand c'est nous qui le demandons (GET ?formats=).
                let wanted = receiveFrom ? await host.syncWanted(from: theirs).filter { playable.contains($0.ext.lowercased()) }.map(\.id) : []
                return try sealedData(try JSONEncoder().encode(wanted), key: key)

            case ("GET", let p) where p.hasPrefix("/v1/morceaux/"):
                let id = String(p.dropFirst("/v1/morceaux/".count))
                guard sendTo else { return .text("Envoi coupé", status: 403) }
                let accept = (req.query["formats"] ?? "").split(separator: ",").map(String.init)
                guard let url = await host.syncFile(id: id, accept: accept) else { return .text("Absent ou format impossible", status: 404) }
                return MiniHTTPServer.Response(status: 200, headers: ["Content-Type": "application/octet-stream",
                                                                      "X-Melo-Name": url.lastPathComponent.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""],
                                               body: .file(url))

            case ("PUT", let p) where p.hasPrefix("/v1/morceaux/"):
                guard let infoText = req.header("x-melo-info"), let infoData = Data(base64URL: infoText),
                      let info = try? JSONDecoder().decode(TrackInfo.self, from: infoData) else { return .text("", status: 400) }
                let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("melo-recu-\(UUID().uuidString).\(info.ext.filter { $0.isLetter || $0.isNumber }.prefix(5))")
                if let f = req.bodyFile { try FileManager.default.moveItem(at: f, to: tmp) } else { try req.body.write(to: tmp) }
                let ok = receiveFrom ? await host.syncReceive(info, file: tmp) : false
                try? FileManager.default.removeItem(at: tmp)
                return .text(ok ? "reçu" : "refusé", status: ok ? 201 : 409)

            default:
                return .text("Inconnu", status: 404)
            }
        } catch {
            return .text("Requête illisible", status: 400)
        }
    }

    private func verify(_ req: MiniHTTPServer.Request, key: Data) -> Bool {
        guard signed(req, key: key), let bodySHA = req.header("x-body-sha256") else { return false }
        let actual: String
        if let f = req.bodyFile { actual = (try? Data(contentsOf: f, options: .mappedIfSafe)).map(SyncProtocol.sha256Hex) ?? "" }
        else { actual = SyncProtocol.sha256Hex(req.body) }
        return actual == bodySHA.lowercased()
    }

    /// Signature et heure (sans relire le corps, dont l'empreinte annoncée fait partie de la signature).
    private func signed(_ req: MiniHTTPServer.Request, key: Data) -> Bool {
        guard let time = req.header("x-melo-time"), let ms = Double(time), let sig = req.header("x-melo-sig"),
              let bodySHA = req.header("x-body-sha256") else { return false }
        let skew = req.path.hasPrefix("/v1/morceaux/") ? SyncProtocol.maxTransferDelay : SyncProtocol.maxClockSkew
        guard abs(Date().timeIntervalSince1970 - ms / 1000) < skew else { return false }
        return SyncProtocol.same(SyncProtocol.signature(key: key, method: req.method, path: req.target, time: time, bodySHA: bodySHA.lowercased()), sig)
    }

    /// Le corps entier : au-delà de 8 Mo il arrive dans un fichier (avant, la synchronisation d'un très gros historique échouait).
    private func whole(_ req: MiniHTTPServer.Request) throws -> Data {
        if let f = req.bodyFile { return try Data(contentsOf: f) }
        return req.body
    }

    private func sealed(_ o: Any, key: Data) throws -> MiniHTTPServer.Response {
        try sealedData(try JSONSerialization.data(withJSONObject: o), key: key)
    }

    private func sealedData(_ d: Data, key: Data) throws -> MiniHTTPServer.Response {
        MiniHTTPServer.Response(status: 200, headers: ["Content-Type": "application/x-melodyx"], body: .data(try SyncProtocol.seal(d, key: key)))
    }

    // MARK: - Client

    func request(_ peer: Peer, me: String, key: Data, method: String, target: String, body: Data = Data(),
                 extraHeaders: [String: String] = [:], timeout: TimeInterval = 20) async throws -> (Data, HTTPURLResponse) {
        var lastError: Error = Failure.unreachable
        for base in addresses(peer) {
            guard let url = URL(string: base + target) else { continue }
            var r = URLRequest(url: url, timeoutInterval: timeout)
            r.httpMethod = method
            let time = String(Int64(Date().timeIntervalSince1970 * 1000))
            let sha = SyncProtocol.sha256Hex(body)
            r.setValue(me, forHTTPHeaderField: "X-Melo-Device")
            r.setValue(String(port > 0 ? port : SyncProtocol.iPhonePort), forHTTPHeaderField: "X-Melo-Port")
            r.setValue(time, forHTTPHeaderField: "X-Melo-Time")
            r.setValue(sha, forHTTPHeaderField: "X-Body-SHA256")
            r.setValue(SyncProtocol.signature(key: key, method: method, path: target, time: time, bodySHA: sha), forHTTPHeaderField: "X-Melo-Sig")
            for (k, v) in extraHeaders { r.setValue(v, forHTTPHeaderField: k) }
            if !body.isEmpty { r.httpBody = body }
            do {
                let (data, resp) = try await session.data(for: r)
                guard let h = resp as? HTTPURLResponse else { throw Failure.badReply }
                guard (200..<300).contains(h.statusCode) else { throw Failure.refused(h.statusCode) }
                return (data, h)
            } catch let e as Failure {
                // Cette adresse est peut-être devenue celle d'un autre appareil : on essaie aussi la suivante
                guard case .refused(401) = e else { throw e }
                lastError = e
            } catch where Task.isCancelled || (error as? URLError)?.code == .cancelled {
                throw CancellationError()
            } catch {
                if lastError is Failure, case .refused = lastError as! Failure { continue }
                lastError = error
            }
        }
        throw lastError is Failure ? lastError : Failure.unreachable
    }

    /// Requête signée vers la première adresse connue de l'appareil (pour un transfert d'arrière-plan).
    func signedRequest(_ peer: Peer, me: String, method: String, target: String, bodySHA: String, extraHeaders: [String: String] = [:]) -> URLRequest? {
        guard let base = addresses(peer).first, let url = URL(string: base + target) else { return nil }
        var r = URLRequest(url: url, timeoutInterval: 300)
        r.httpMethod = method
        let time = String(Int64(Date().timeIntervalSince1970 * 1000))
        r.setValue(me, forHTTPHeaderField: "X-Melo-Device")
        r.setValue(String(port > 0 ? port : SyncProtocol.iPhonePort), forHTTPHeaderField: "X-Melo-Port")
        r.setValue(time, forHTTPHeaderField: "X-Melo-Time")
        r.setValue(bodySHA, forHTTPHeaderField: "X-Body-SHA256")
        r.setValue(SyncProtocol.signature(key: peer.key, method: method, path: target, time: time, bodySHA: bodySHA), forHTTPHeaderField: "X-Melo-Sig")
        for (k, v) in extraHeaders { r.setValue(v, forHTTPHeaderField: k) }
        return r
    }

    public func addresses(_ p: Peer) -> [String] {
        guard let port = p.port else { return [] }
        var out: [String] = []
        if let ip = p.ip, !ip.isEmpty { out.append(ip.contains(":") ? "http://[\(ip)]:\(port)" : "http://\(ip):\(port)") }
        if let h = p.host, !h.isEmpty { out.append("http://\(h):\(port)") }
        return out
    }

    /// Termine un jumelage commencé en scannant le QR code de l'autre appareil.
    public func pair(with peer: Peer) async throws -> Peer {
        guard let host else { throw Failure.badReply }
        let me = await host.syncMe()
        let body = try SyncProtocol.seal(try JSONSerialization.data(withJSONObject: ["device": me.json]), key: peer.key)
        let (data, _) = try await request(peer, me: me.id, key: peer.key, method: "POST", target: "/v1/jumeler", body: body)
        let o = try JSON(data: try SyncProtocol.open(data, key: peer.key))
        var p = peer
        p.name = o.at("device.name").string ?? peer.name
        p.platform = o.at("device.platform").string ?? peer.platform
        p.lastSeen = Date()
        await host.syncDidPair(p)
        return p
    }

    public struct Report: Sendable {
        public var received = 0
        public var sent = 0
        public var failed = 0
        /// Confiés aux transferts d'arrière-plan (finissent même écran verrouillé).
        public var queued = 0
        public var summary: String {
            var parts = ["listes à jour"]
            if queued > 0 { parts.append("\(queued) morceau(x) en transfert") }
            if received > 0 { parts.append("\(received) morceau(x) reçu(s)") }
            if sent > 0 { parts.append("\(sent) envoyé(s)") }
            if failed > 0 { parts.append("\(failed) en échec") }
            return parts.joined(separator: " · ")
        }
    }

    /// Demande à un autre appareil (ordinateur, Android) de télécharger ces titres : ils arriveront à la
    /// synchronisation suivante. Utile quand YouTube refuse un titre à l'iPhone.
    public func requestDownloads(_ songs: [Song], from peer: Peer) async throws {
        guard let host else { return }
        let me = await host.syncMe()
        let list: [[String: Any]] = songs.map { ["id": $0.id, "title": $0.title, "artist": $0.artist, "dur": $0.durationSec, "thumb": $0.thumbnailUrl ?? ""] }
        let body = try SyncProtocol.seal(try JSONSerialization.data(withJSONObject: list), key: peer.key)
        _ = try await request(peer, me: me.id, key: peer.key, method: "POST", target: "/v1/telecharger", body: body)
    }

    /// Problème signalé par l'autre appareil (ordinateur bloqué par YouTube, outils en panne…), nil si tout va bien
    /// ou si l'appareil est trop ancien pour le dire (pas de GET /v1/alertes).
    public struct PeerAlert: Sendable, Equatable {
        public var code: String
        public var message: String
        public var since: Date?
        public var waiting: Int
    }

    /// Le problème général de l'appareil (nil : aucun), et les titres qu'il n'arrive pas à télécharger (identifiant : raison).
    public func alert(from peer: Peer) async -> (alert: PeerAlert?, failures: [String: String]) {
        guard let host else { return (nil, [:]) }
        let me = await host.syncMe()
        guard let res = try? await request(peer, me: me.id, key: peer.key, method: "GET", target: "/v1/alertes"),
              let plain = try? SyncProtocol.open(res.0, key: peer.key),
              let o = try? JSONSerialization.jsonObject(with: plain) as? [String: Any],
              !o.isEmpty else { return (nil, [:]) }
        let failures = Dictionary((o["echecs"] as? [[String: Any]] ?? []).compactMap { e in
            (e["id"] as? String).map { ($0, e["raison"] as? String ?? "échec") }
        }, uniquingKeysWith: { a, _ in a })
        guard let code = o["code"] as? String, !code.isEmpty else { return (nil, failures) }
        let since = (o["depuis"] as? NSNumber).map(\.doubleValue).flatMap { $0 > 0 ? Date(timeIntervalSince1970: $0 / 1000) : nil }
        return (PeerAlert(code: code, message: o["message"] as? String ?? "", since: since, waiting: (o["enFile"] as? NSNumber)?.intValue ?? 0), failures)
    }

    /// Une synchronisation complète avec un appareil : listes, puis morceaux dans les deux sens.
    public func sync(with peer: Peer, progress: (@Sendable (String) -> Void)? = nil) async throws -> Report {
        guard let host else { throw Failure.badReply }
        let me = await host.syncMe()
        var report = Report()

        progress?("Listes…")
        var mine = await host.syncExport()
        mine.device = me
        let (data, _) = try await request(peer, me: me.id, key: peer.key, method: "POST", target: "/v1/synchro",
                                          body: try SyncProtocol.seal(try mine.data(), key: peer.key), timeout: 120)
        let merged = try BackupData.parse(try SyncProtocol.open(data, key: peer.key))
        await host.syncApply(merged)

        // Morceaux que je veux chez l'autre
        let (mdata, _) = try await request(peer, me: me.id, key: peer.key, method: "GET", target: "/v1/morceaux")
        let theirs = try TrackInfo.decodeList(try SyncProtocol.open(mdata, key: peer.key))
        var wanted = peer.receive ? await host.syncWanted(from: theirs) : []
        if let transfers {
            let busy = await transfers.pending()
            for t in wanted where !busy.contains(t.id) {
                let target = "/v1/morceaux/\(t.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? t.id)?formats=\(playable.joined(separator: ","))"
                guard let r = signedRequest(peer, me: me.id, method: "GET", target: target, bodySHA: SyncProtocol.sha256Hex(Data())) else { continue }
                await transfers.enqueueDownload(r, info: t)
                report.queued += 1
            }
            wanted = []
        }
        for (i, t) in wanted.enumerated() {
            try Task.checkCancellation()
            progress?("Réception \(i + 1)/\(wanted.count) : \(t.title)")
            let formats = playable.joined(separator: ",")
            let target = "/v1/morceaux/\(t.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? t.id)?formats=\(formats)"
            do {
                let (file, resp) = try await request(peer, me: me.id, key: peer.key, method: "GET", target: target, timeout: 600)
                var info = t
                if let n = resp.value(forHTTPHeaderField: "X-Melo-Name")?.removingPercentEncoding, !n.isEmpty {
                    info.name = n
                    info.ext = (n as NSString).pathExtension.lowercased()
                }
                let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("melo-\(UUID().uuidString).\(info.ext)")
                try file.write(to: tmp)
                info.size = Int64(file.count)
                if await host.syncReceive(info, file: tmp) { report.received += 1 } else { report.failed += 1 }
                try? FileManager.default.removeItem(at: tmp)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                report.failed += 1
            }
        }
        try Task.checkCancellation()

        // Morceaux que l'autre veut chez moi
        let manifest = peer.send ? await host.syncManifest() : []
        let (wdata, _) = try await request(peer, me: me.id, key: peer.key, method: "POST", target: "/v1/souhaits",
                                           body: try SyncProtocol.seal(try JSONEncoder().encode(manifest), key: peer.key))
        let theyWant = Set(try JSONDecoder().decode([String].self, from: try SyncProtocol.open(wdata, key: peer.key)))
        var toSend = manifest.filter { theyWant.contains($0.id) }
        if let transfers {
            let busy = await transfers.pending()
            for t in toSend where !busy.contains(t.id) {
                guard let url = await host.syncFile(id: t.id, accept: []),
                      let data = try? Data(contentsOf: url, options: .mappedIfSafe) else { continue }
                let info = (try? JSONEncoder().encode(t))?.base64URL ?? ""
                let target = "/v1/morceaux/\(t.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? t.id)"
                guard let r = signedRequest(peer, me: me.id, method: "PUT", target: target, bodySHA: SyncProtocol.sha256Hex(data),
                                            extraHeaders: ["X-Melo-Info": info, "Content-Type": "application/octet-stream"]) else { continue }
                await transfers.enqueueUpload(r, file: url, info: t)
                report.queued += 1
            }
            toSend = []
        }
        for (i, t) in toSend.enumerated() {
            try Task.checkCancellation()
            progress?("Envoi \(i + 1)/\(toSend.count) : \(t.title)")
            guard let url = await host.syncFile(id: t.id, accept: []), let body = try? Data(contentsOf: url) else { continue }
            let info = (try? JSONEncoder().encode(t))?.base64URL ?? ""
            let target = "/v1/morceaux/\(t.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? t.id)"
            do {
                _ = try await request(peer, me: me.id, key: peer.key, method: "PUT", target: target, body: body,
                                      extraHeaders: ["X-Melo-Info": info, "Content-Type": "application/octet-stream"], timeout: 600)
                report.sent += 1
            } catch {
                report.failed += 1
            }
        }
        await host.syncTouch(peer.id, ip: nil, port: nil)
        await host.syncLog("Synchronisé avec \(peer.name) : \(report.summary)")
        return report
    }
}
