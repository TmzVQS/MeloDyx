import Foundation
import MeloKit
import UIKit
import UserNotifications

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
            let ids = tasks.filter { $0.state == .running || $0.state == .suspended }.compactMap { Self.decode($0.taskDescription)?.info.id }
            self.lock.withLock { self.running = Set(ids) }
        }
    }

    // MARK: SyncTransfers

    func pending() async -> Set<String> { lock.withLock { running } }

    /// Transferts bloqués (rien reçu depuis [minutes], souvent l'adresse de l'ordinateur qui a changé) : annulés,
    /// pour que la prochaine synchronisation les redemande. Sans ça, le morceau restait « en cours » jusqu'à 24 h
    /// et n'était demandé ni par le Wi-Fi ni par internet.
    func cancelStale(minutes: Double = 15) async {
        let tasks = await session.allTasks
        let limit = Date().timeIntervalSince1970 - minutes * 60
        for t in tasks where t.state == .running || t.state == .suspended {
            guard let d = Self.decode(t.taskDescription) else { continue }
            let started = d.at ?? 0
            if started < limit && t.countOfBytesReceived == 0 && t.countOfBytesSent == 0 {
                t.cancel()
                lock.withLock { _ = running.remove(d.info.id) }
            }
        }
    }

    func enqueueDownload(_ request: URLRequest, info: TrackInfo) async {
        let t = session.downloadTask(with: request)
        t.taskDescription = Self.encode(kind: "get", info: info)
        lock.withLock { _ = running.insert(info.id) }
        t.resume()
    }

    func enqueueUpload(_ request: URLRequest, file: URL, info: TrackInfo) async {
        let t = session.uploadTask(with: request, fromFile: file)
        t.taskDescription = Self.encode(kind: "put", info: info)
        lock.withLock { _ = running.insert(info.id) }
        t.resume()
    }

    // MARK: URLSession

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
        lock.withLock { _ = running.remove(d.info.id) }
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
