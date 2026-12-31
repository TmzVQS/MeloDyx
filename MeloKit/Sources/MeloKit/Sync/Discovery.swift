import Foundation
import Network

/// Recherche des autres MeloDyx sur le Wi-Fi (Bonjour), pour retrouver l'adresse d'un appareil jumelé.
public final class SyncDiscovery: @unchecked Sendable {

    public struct Found: Hashable, Sendable {
        public var id: String
        public var name: String
        public var platform: String
        public var host: String
        public var port: Int
    }

    private var browser: NWBrowser?
    private let queue = DispatchQueue(label: "melodyx.discovery")
    private var found: [String: Found] = [:]
    private let lock = NSLock()
    public var onChange: (@Sendable ([Found]) -> Void)?

    public init() {}

    public var current: [Found] { lock.withLock { Array(found.values) } }

    public func start() {
        stop()
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: SyncProtocol.serviceType, domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            guard let self else { return }
            for r in results {
                guard case let .service(name, _, _, _) = r.endpoint, case let .bonjour(txt) = r.metadata else { continue }
                let id = txt["id"] ?? name
                self.resolve(r.endpoint) { host, port in
                    let f = Found(id: id, name: name, platform: txt["pf"] ?? "", host: host, port: port)
                    let all: [Found] = self.lock.withLock { self.found[id] = f; return Array(self.found.values) }
                    self.onChange?(all)
                }
            }
        }
        b.start(queue: queue)
        browser = b
    }

    public func stop() { browser?.cancel(); browser = nil }

    /// Adresse IP et port d'un service annoncé (connexion d'essai, aussitôt fermée).
    private func resolve(_ endpoint: NWEndpoint, done: @escaping @Sendable (String, Int) -> Void) {
        let params = NWParameters.tcp
        if let ip = params.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options { ip.version = .v4 }
        let c = NWConnection(to: endpoint, using: params)
        c.stateUpdateHandler = { state in
            switch state {
            case .ready:
                if case let .hostPort(host, port) = c.currentPath?.remoteEndpoint {
                    var h = "\(host)"
                    if let pct = h.firstIndex(of: "%") { h = String(h[..<pct]) }
                    done(h, Int(port.rawValue))
                }
                c.cancel()
            case .failed, .cancelled:
                c.cancel()
            default:
                break
            }
        }
        c.start(queue: queue)
        queue.asyncAfter(deadline: .now() + 8) { c.cancel() }
    }
}

/// Adresse IPv4 de l'appareil sur le Wi-Fi (pour le QR code).
public enum LocalAddress {
    public static func wifiIPv4() -> String? {
        var addr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&addr) == 0, let first = addr else { return nil }
        defer { freeifaddrs(addr) }
        var best: String?
        for p in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let ifa = p.pointee
            // Certaines interfaces (VPN, partage) n'ont pas d'adresse du tout
            guard let a = ifa.ifa_addr, a.pointee.sa_family == UInt8(AF_INET) else { continue }
            let name = String(cString: ifa.ifa_name)
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            getnameinfo(ifa.ifa_addr, socklen_t(ifa.ifa_addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST)
            let ip = String(cString: host)
            if ip.hasPrefix("127.") || ip.hasPrefix("169.254.") { continue }
            if name == "en0" { return ip }
            if name.hasPrefix("en") || name.hasPrefix("eth") || name.hasPrefix("wl") { best = best ?? ip }
        }
        return best
    }
}
