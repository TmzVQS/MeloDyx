import Foundation
import MeloKit
import Observation
import UIKit
import UserNotifications

/// Avancement des morceaux qui arrivent de mes appareils, pour la page « À télécharger ». Mis à jour une fois par
/// seconde au plus, et seulement appli à l'écran (rien à redessiner sinon).
@MainActor
@Observable
final class TransferMonitor {
    static let shared = TransferMonitor()
    struct Active: Identifiable, Equatable { let id: String; let title: String; let artist: String; let progress: Double }
    /// Morceaux encore à recevoir, dans l'ordre de la demande (ceux en cours compris).
    fileprivate(set) var remaining: [TrackInfo] = []
    fileprivate(set) var active: [Active] = []
    fileprivate(set) var received = 0
    fileprivate(set) var failed = 0
    fileprivate(set) var sending = 0
    var total: Int { received + failed + remaining.count }
}

/// Morceaux échangés avec les autres appareils par la session d'arrière-plan d'iOS : le système les termine
/// lui-même, écran verrouillé ou appli fermée, et relance MéloDyx en arrière-plan pour les ranger.
final class BackgroundTransfers: NSObject, SyncTransfers, URLSessionDownloadDelegate, @unchecked Sendable {
    static let identifier = "io.github.tmzvqs.melodyx.transferts"
    static let shared = BackgroundTransfers()

    /// Appelé quand iOS a fini les transferts pendant que l'appli dormait.
    var systemCompletion: (() -> Void)?
    /// Range un morceau reçu (fichier temporaire à déplacer) ; renvoie vrai si gardé.
    var receive: (@Sendable (TrackInfo, URL) async -> Bool)?
    /// Un transfert s'est terminé (pour rafraîchir l'affichage et compter).
    var onFinish: (@Sendable (_ received: Bool) -> Void)?

    private let lock = NSLock()
    private var running = Set<String>()
    /// Tâches de réception en attente ou en cours, par numéro de tâche.
    private var incoming: [Int: TrackInfo] = [:]
    private var outgoing = Set<Int>()
    private var progress: [Int: Double] = [:]
    /// Le lot en cours : reçus et ratés depuis la dernière fois où il n'y avait plus rien à recevoir.
    private var received = UserDefaults.standard.integer(forKey: "lotRecus")
    private var failed = UserDefaults.standard.integer(forKey: "lotRates")
    /// Dernier signe de vie de chaque ordinateur (adresse) : tant qu'il envoie, sa file d'attente n'est pas bloquée.
    private var alive: [String: TimeInterval] = (UserDefaults.standard.dictionary(forKey: "lotVivant") as? [String: TimeInterval]) ?? [:]
    private var refreshPlanned = false

    private lazy var session: URLSession = {
        let c = URLSessionConfiguration.background(withIdentifier: Self.identifier)
        c.isDiscretionary = false
        c.sessionSendsLaunchEvents = true
        c.allowsCellularAccess = false
        c.timeoutIntervalForRequest = 300
        c.timeoutIntervalForResource = 24 * 3600
        c.httpMaximumConnectionsPerHost = 2
        return URLSession(configuration: c, delegate: self, delegateQueue: nil)
    }()

    /// Reprend la session (au lancement) et la liste de ce qui est en cours.
    func start() {
        session.getAllTasks { tasks in
            let open = tasks.filter { $0.state == .running || $0.state == .suspended }
                .compactMap { t in Self.decode(t.taskDescription).map { (t.taskIdentifier, $0) } }
            self.lock.withLock {
                self.running = Set(open.map(\.1.info.id))
                self.incoming = Dictionary(open.filter { $0.1.kind == "get" }.map { ($0.0, $0.1.info) }, uniquingKeysWith: { a, _ in a })
                self.outgoing = Set(open.filter { $0.1.kind == "put" }.map(\.0))
            }
            self.refresh()
        }
    }

    // MARK: Avancement affiché

    /// Regroupé : une mise à jour par seconde au plus, rien quand l'appli n'est pas à l'écran.
    func refresh() {
        let plan = lock.withLock { () -> Bool in
            if refreshPlanned { return false }
            refreshPlanned = true
            return true
        }
        guard plan else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1) { self.publish() }
    }

    @MainActor private func publish() {
        guard UIApplication.shared.applicationState != .background else {
            lock.withLock { refreshPlanned = false }
            return
        }
        let (list, bytes, got, bad, out) = lock.withLock {
            refreshPlanned = false
            return (incoming, progress, received, failed, outgoing.count)
        }
        let m = TransferMonitor.shared
        let order = list.keys.sorted()
        let remaining = order.compactMap { list[$0] }
        if m.remaining != remaining { m.remaining = remaining }
        let active = order.compactMap { k -> TransferMonitor.Active? in
            guard let p = bytes[k], let t = list[k] else { return nil }
            return .init(id: t.id, title: t.title, artist: t.artist, progress: p)
        }
        if m.active != active { m.active = active }
        if m.received != got { m.received = got }
        if m.failed != bad { m.failed = bad }
        if m.sending != out { m.sending = out }
    }

    /// « adresse:port » de l'appareil visé.
    private static func server(_ task: URLSessionTask) -> String? {
        task.originalRequest?.url.flatMap { u in u.host.map { "\($0):\(u.port ?? 80)" } }
    }

    /// Un transfert vit : son ordinateur répond.
    private func markAlive(_ task: URLSessionTask) {
        guard let h = Self.server(task) else { return }
        alive[h] = Date().timeIntervalSince1970
    }

    private func saveBatch() {
        let d = UserDefaults.standard
        d.set(received, forKey: "lotRecus"); d.set(failed, forKey: "lotRates"); d.set(alive, forKey: "lotVivant")
    }

    // MARK: SyncTransfers

    func pending() async -> Set<String> { lock.withLock { running } }

    /// Transferts bloqués (rien reçu depuis [minutes], souvent l'adresse de l'ordinateur qui a changé) : annulés,
    /// pour que la prochaine synchronisation les redemande. Sans ça, le morceau restait « en cours » jusqu'à 24 h
    /// et n'était demandé ni par le Wi-Fi ni par internet.
    /// [current] : adresses actuelles de mes appareils. Une demande vers une ancienne adresse est annulée tout de suite :
    /// deux suffisaient à bloquer toute la file.
    func cancelStale(minutes: Double = 15, current: Set<String>? = nil) async {
        let tasks = await session.allTasks
        let limit = Date().timeIntervalSince1970 - minutes * 60
        for t in tasks where t.state == .running || t.state == .suspended {
            guard let d = Self.decode(t.taskDescription) else { continue }
            // Il attend son tour derrière d'autres morceaux du même ordinateur, qui arrivent : pas bloqué. Avant, toute la
            // file était annulée et redemandée à chaque synchronisation (des centaines de demandes pour rien).
            let to = Self.server(t)
            let last = to.flatMap { h in lock.withLock { alive[h] } } ?? 0
            let started = max(d.at ?? 0, last)
            let moved = to.map { h in current.map { !$0.contains(h) } ?? false } ?? false
            if (moved || started < limit) && t.countOfBytesReceived == 0 && t.countOfBytesSent == 0 {
                t.cancel()
                lock.withLock { _ = running.remove(d.info.id); incoming[t.taskIdentifier] = nil; outgoing.remove(t.taskIdentifier) }
            }
        }
        refresh()
    }

    func enqueueDownload(_ request: URLRequest, info: TrackInfo) async {
        let t = session.downloadTask(with: request)
        t.taskDescription = Self.encode(kind: "get", info: info)
        lock.withLock {
            if incoming.isEmpty { received = 0; failed = 0; saveBatch() }
            incoming[t.taskIdentifier] = info
            running.insert(info.id)
        }
        t.resume()
        refresh()
    }

    func enqueueUpload(_ request: URLRequest, file: URL, info: TrackInfo) async {
        let t = session.uploadTask(with: request, fromFile: file)
        t.taskDescription = Self.encode(kind: "put", info: info)
        lock.withLock { running.insert(info.id); outgoing.insert(t.taskIdentifier) }
        t.resume()
        refresh()
    }

    // MARK: URLSession

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                    totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        lock.withLock {
            progress[downloadTask.taskIdentifier] = totalBytesExpectedToWrite > 0 ? Double(totalBytesWritten) / Double(totalBytesExpectedToWrite) : 0
            markAlive(downloadTask)
        }
        refresh()
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        guard let d = Self.decode(downloadTask.taskDescription), let http = downloadTask.response as? HTTPURLResponse,
              (200..<300).contains(http.statusCode) else { return }
        var info = d.info
        if let n = http.value(forHTTPHeaderField: "X-Melo-Name")?.removingPercentEncoding, !n.isEmpty {
            info.name = n
            info.ext = (n as NSString).pathExtension.lowercased()
        }
        // Le fichier disparaît au retour de cette fonction : déplacé tout de suite
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("melo-bg-\(UUID().uuidString).\(info.ext)")
        guard (try? FileManager.default.moveItem(at: location, to: tmp)) != nil else { return }
        info.size = ((try? FileManager.default.attributesOfItem(atPath: tmp.path)[.size]) as? Int64) ?? info.size
        let receive = self.receive
        let onFinish = self.onFinish
        let done = DispatchSemaphore(value: 0)
        Task {
            let ok = await receive?(info, tmp) ?? false
            try? FileManager.default.removeItem(at: tmp)
            onFinish?(ok)
            done.signal()
        }
        // iOS attend que tout soit rangé avant de rendormir l'appli
        _ = done.wait(timeout: .now() + 60)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let d = Self.decode(task.taskDescription) else { return }
        let code = (task.response as? HTTPURLResponse)?.statusCode ?? 0
        let ok = error == nil && (200..<300).contains(code)
        lock.withLock {
            running.remove(d.info.id)
            outgoing.remove(task.taskIdentifier)
            progress[task.taskIdentifier] = nil
            // Annulé par [cancelStale] : déjà retiré, ni reçu ni raté
            if incoming.removeValue(forKey: task.taskIdentifier) != nil {
                if ok { received += 1 } else { failed += 1 }
                if code > 0 { markAlive(task) }
                saveBatch()
            }
        }
        refresh()
        if d.kind == "put", error == nil, let h = task.response as? HTTPURLResponse, (200..<300).contains(h.statusCode) { onFinish?(false) }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        DispatchQueue.main.async {
            self.systemCompletion?()
            self.systemCompletion = nil
        }
    }

    // MARK: Description d'une tâche (survit au redémarrage de l'appli)

    private struct Desc: Codable { var kind: String; var info: TrackInfo; var at: Double? }

    private static func encode(kind: String, info: TrackInfo) -> String {
        (try? JSONEncoder().encode(Desc(kind: kind, info: info, at: Date().timeIntervalSince1970))).flatMap { String(data: $0, encoding: .utf8) } ?? ""
    }

    private static func decode(_ s: String?) -> Desc? {
        s.flatMap { $0.data(using: .utf8) }.flatMap { try? JSONDecoder().decode(Desc.self, from: $0) }
    }
}

/// Lancement de l'appli par iOS pour finir des transferts, et synchronisation de nuit (en charge, sur le Wi-Fi).
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    static var onNightSync: (@Sendable () async -> Void)?

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        BGNight.register()
        BackgroundTransfers.shared.start()
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    /// Les alertes de problème s'affichent aussi quand MéloDyx est ouvert.
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        guard identifier == BackgroundTransfers.identifier else { return completionHandler() }
        BackgroundTransfers.shared.systemCompletion = completionHandler
        BackgroundTransfers.shared.start()
    }
}
