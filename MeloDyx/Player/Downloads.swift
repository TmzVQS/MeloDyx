import AVFoundation
import Foundation
import MeloKit
import Network
import Observation
import UIKit

struct DownloadJob: Identifiable, Hashable, Codable {
    /// `requested` : demandé à un ordinateur (son nom), qui le télécharge et l'envoie à la synchro suivante.
    enum State: Hashable, Codable { case waiting, downloading(Double), tagging, failed(String), waitingForDevice, waitingForWiFi, requested(String) }
    var id: String { song.id }
    var song: Song
    var state: State = .waiting
    /// Playlist à compléter (pour l'afficher).
    var playlistID: String?
    /// Mise en file (nil : avant la 1.4.3).
    var queuedAt: Millis? = nowMillis()
    var failed: Bool { if case .failed = state { true } else { false } }
    var requestedBy: String? { if case .requested(let n) = state { n } else { nil } }
}

/// File des téléchargements : jusqu'à 6 à la fois, en Wi-Fi seulement si demandé, pause et reprise.
/// Chaque fichier est un M4A (lu partout sur iPhone et Mac) avec titre, artiste, album, année et pochette.
@MainActor
@Observable
final class DownloadManager {
    /// La liste « À télécharger », gardée d'un lancement à l'autre jusqu'à l'arrivée de chaque morceau.
    private(set) var jobs: [DownloadJob] = []

    /// Change la liste en une seule fois : un seul enregistrement et un seul affichage, même pour 2 000 titres
    /// (avant, elle était comparée et réécrite à chaque titre ajouté).
    private func change(_ f: (inout [DownloadJob]) -> Void) {
        var list = jobs
        f(&list)
        guard list != jobs else { return }
        let keep = list.count == jobs.count && zip(list, jobs).allSatisfy { $0.id == $1.id && $0.requestedBy == $1.requestedBy }
        jobs = list
        if !keep { save() }
    }
    /// Dernier passage en arrière-plan : un téléchargement coupé par iOS à ce moment reprend, il n'a pas échoué.
    var backgroundedAt: Date?
    private let file: URL
    /// Liste présente mais illisible (appareil pas encore déverrouillé) : rien n'est écrit par-dessus.
    @ObservationIgnored private var locked = false
    @ObservationIgnored private var tasks: [String: Task<Void, Never>] = [:]
    /// iOS a coupé l'appli en arrière-plan : on attend le retour à l'écran pour relancer.
    @ObservationIgnored private var cutOff = false
    private(set) var onWiFi = true
    private(set) var online = true
    private var running: Set<String> = []
    /// Avancement de chaque titre, à part de la liste : sinon tout ce qui affiche la liste était recalculé à chaque 2 %.
    private(set) var progress: [String: Double] = [:]
    /// YouTube bloque cette connexion (« confirme que tu n'es pas un robot ») : la file attend jusque-là.
    private(set) var blockedUntil: Date?
    @ObservationIgnored private var blocks = 0
    /// Acceptés par un autre appareil après un refus de YouTube : plus retentés ici en même temps.
    @ObservationIgnored private var handedOver = Set<String>()
    private let monitor = NWPathMonitor()
    unowned let app: AppModel
    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid

    init(app: AppModel) {
        self.app = app
        file = app.dataFolder.appendingPathComponent("a-telecharger.json")
        loadJobs()
        monitor.pathUpdateHandler = { [weak self] path in
            Task { @MainActor in
                self?.online = path.status == .satisfied
                self?.onWiFi = path.status == .satisfied && !path.isExpensive
                self?.pump()
            }
        }
        monitor.start(queue: DispatchQueue(label: "melodyx.net"))
        Self.removeLeftovers()
    }

    private func loadJobs() {
        let (d, isLocked) = Storage.loadData(file)
        locked = isLocked
        guard let d else { return }
        guard let list = try? JSONDecoder().decode([DownloadJob].self, from: d) else { Storage.keepAside(file); return }
        // Un téléchargement coupé (appli fermée) repart du début ; une demande à un ordinateur reste
        let known = Set(jobs.map(\.id))
        jobs = list.filter { !known.contains($0.id) }.map { j in
            var j = j
            switch j.state { case .failed, .requested: break; default: j.state = .waiting }
            return j
        } + jobs
    }

    /// Appareil enfin déverrouillé : la liste gardée se lit.
    func reloadIfNeeded() {
        guard locked else { return }
        loadJobs()
        if !locked { save(); pump() }
    }

    /// Dossiers temporaires de téléchargements coupés (appli fermée en plein téléchargement) : effacés au lancement.
    /// Il en restait des dizaines (« brut.m4a », 100 Mo et plus) qu'iOS ne vidait pas.
    static func removeLeftovers() {
        let fm = FileManager.default
        let tmp = fm.temporaryDirectory
        let hourAgo = Date().addingTimeInterval(-3600)
        for u in (try? fm.contentsOfDirectory(at: tmp, includingPropertiesForKeys: [.contentModificationDateKey])) ?? [] {
            let old = ((try? u.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast) < hourAgo
            // « melo-… » : morceaux reçus par la synchro, laissés s'ils sont récents (peut-être en train d'être rangés)
            if u.lastPathComponent.hasPrefix("dl-") || (old && u.lastPathComponent.hasPrefix("melo-")) { try? fm.removeItem(at: u) }
        }
    }

    private func save() {
        guard !locked else { return }
        let list = jobs
        Storage.writeLater(file) { try? JSONEncoder().encode(list) }
    }

    /// Morceaux à faire télécharger par un ordinateur (ceux que l'iPhone ne télécharge pas lui-même).
    var forComputers: [Song] {
        jobs.filter { j in
            switch j.state {
            case .waitingForDevice, .requested: return true
            case .failed: return app.settings.sync.source == .wifi
            default: return false
            }
        }.map(\.song)
    }

    /// Demandés à un ordinateur : la liste montre lequel.
    /// Un échec reste affiché tant qu'on ne relance pas soi-même (l'ordinateur réessaie de son côté, de moins en moins souvent).
    func markRequested(_ ids: [String], by name: String) {
        let set = Set(ids)
        change { l in
            for i in l.indices where set.contains(l[i].id) && !running.contains(l[i].id) {
                if case .failed = l[i].state { continue }
                l[i].state = .requested(name)
            }
        }
    }

    /// Titres que l'ordinateur n'arrive pas à télécharger, avec la raison : avant, ils restaient « Demandé à … » pour toujours.
    func markFailed(_ reasons: [String: String], by name: String) {
        guard !reasons.isEmpty else { return }
        // Noté une fois par échec : la prochaine synchronisation ne le relance pas aussitôt
        for j in jobs where !j.failed && reasons[j.id] != nil && !running.contains(j.id) { breaker.noteFailure(j.id, now: nowMillis()) }
        change { l in
            for i in l.indices where !running.contains(l[i].id) {
                if let r = reasons[l[i].id] { l[i].state = .failed("\(name) n'y arrive pas (\(r))") }
            }
        }
    }

    /// « Ne plus demander » : retiré de la liste et des playlists (sinon « Télécharger tout ce qui manque » le redemande).
    func giveUp(_ id: String) {
        for p in app.playlists.all where !p.isSmart && p.entries.contains(where: { $0.id == id }) { app.playlists.remove(p.id, ids: [id]) }
        cancel(id)
        app.say("Retiré de tes playlists")
    }

    /// Retire ce qui est arrivé sur l'iPhone (reçu d'un appareil, même sous un autre identifiant).
    func prune() {
        let have = app.library.ids
        let songs = app.library.songIndex
        guard !jobs.isEmpty else { return }
        change { $0.removeAll { j in
            !running.contains(j.id) && (have.contains(j.id) || songs.has(title: j.song.title, artist: j.song.artist, dur: j.song.durationSec))
        } }
    }

    /// Titres de la liste, reconnus par leur contenu (pour les recevoir même sous un autre identifiant).
    var index: SongIndex { SongIndex(jobs.map { ($0.song.title, $0.song.artist, $0.song.durationSec) }) }

    var pending: [DownloadJob] { jobs }
    var activeCount: Int { running.count }
    func isQueued(_ id: String) -> Bool { jobs.contains { $0.id == id } }
    func job(_ id: String) -> DownloadJob? { jobs.first { $0.id == id } }

    /// Pas plus de 2 téléchargements automatiques du même titre par 24 h.
    @ObservationIgnored let breaker = DownloadGuard(folder: URL.applicationSupportDirectory.appendingPathComponent("MeloDyx", isDirectory: true))

    /// Ajoute des morceaux (ceux déjà sur l'appareil ou déjà en file sont ignorés). Renvoie le nombre ajoutés.
    /// `automatic` : personne ne l'a demandé à l'instant (synchronisation, playlist synchronisée) ; un titre qui vient
    /// d'échouer, ou déjà téléchargé 2 fois aujourd'hui, attend.
    @discardableResult
    func enqueue(_ songs: [Song], playlistID: String? = nil, automatic: Bool = false) -> Int {
        let have = app.library.ids
        let stop = automatic ? breaker.runaways(now: nowMillis()).union(breaker.resting(now: nowMillis())) : []
        let songs = songs.filter { !stop.contains($0.id) }
        if !automatic, !songs.isEmpty { unblock() }
        var added = 0
        change { l in
            var at = Dictionary(l.enumerated().map { ($1.id, $0) }, uniquingKeysWith: { a, _ in a })
            for s in songs where s.youtubeID != nil && !have.contains(s.id) && app.library.track(for: s) == nil {
                if let i = at[s.id] {
                    // Déjà en file mais en échec : on le relance
                    if case .failed = l[i].state { l[i].state = .waiting; added += 1 }
                    continue
                }
                at[s.id] = l.count
                l.append(DownloadJob(song: s, playlistID: playlistID))
                added += 1
            }
        }
        pump()
        // Un ordinateur sur le Wi-Fi s'en occupe tout de suite
        if added > 0 && app.settings.sync.source != .internet { Task { await app.sync.askComputers(force: true) } }
        return added
    }

    /// Morceaux supprimés (ici ou ailleurs) après leur mise en file : plus à télécharger. Sans ça ils restaient
    /// « demandés à l'ordinateur » pour toujours (l'ordinateur ne retélécharge pas un titre supprimé tout seul).
    func forget(deletedAt dead: [String: Millis]) {
        let out = jobs.filter { j in dead[j.id].map { (j.queuedAt ?? 0) <= $0 } ?? false }.map(\.id)
        guard !out.isEmpty else { return }
        out.forEach { tasks[$0]?.cancel() }
        let set = Set(out)
        change { $0.removeAll { set.contains($0.id) } }
    }

    /// Retiré de la liste ; un téléchargement en cours est vraiment arrêté.
    func cancel(_ id: String) {
        tasks[id]?.cancel()
        handedOver.remove(id)
        change { $0.removeAll { $0.id == id } }
    }
    private func unblock() { blockedUntil = nil }
    /// Un seul titre en échec, relancé à la main.
    func retry(_ id: String) {
        guard let s = job(id)?.song else { return }
        handedOver.remove(id)
        enqueue([s])
    }
    func cancelAll() {
        handedOver = []
        tasks.values.forEach { $0.cancel() }
        change { $0.removeAll() }
    }
    func retryFailed() {
        unblock()
        handedOver = []
        change { l in for i in l.indices { if case .failed = l[i].state { l[i].state = .waiting } } }
        pump()
        if app.settings.sync.source != .internet { Task { await app.sync.askComputers(force: true) } }
    }

    func setPaused(_ p: Bool) { app.settings.downloadsPaused = p; pump() }

    /// Lance ce qui peut l'être.
    func pump() {
        let s = app.settings
        change { l in
            for i in l.indices where !running.contains(l[i].id) {
                if case .failed = l[i].state { continue }
                if handedOver.contains(l[i].id) { continue }
                if s.sync.source == .wifi {
                    if case .requested = l[i].state {} else { l[i].state = .waitingForDevice }
                    continue
                }
                l[i].state = s.wifiOnly && !onWiFi ? .waitingForWiFi : .waiting
            }
        }
        if UIApplication.shared.applicationState != .background { cutOff = false }
        defer { releaseIfIdle() }
        if let b = blockedUntil, b > Date() { return }
        guard !cutOff, app.storesReady, !s.downloadsPaused, online, !(s.wifiOnly && !onWiFi), s.sync.source != .wifi else { return }
        // Après un blocage : un seul titre pour voir, puis tous
        while running.count < (blocks > 0 ? 1 : max(1, min(6, s.parallelDownloads))),
              let next = jobs.first(where: { $0.state == .waiting && !running.contains($0.id) }) {
            start(next)
        }
    }

    private func start(_ job: DownloadJob) {
        // Déjà là (reçu d'un autre appareil depuis la mise en file) : rien à télécharger
        if app.library.track(for: job.song) != nil { change { $0.removeAll { $0.id == job.id } }; return }
        running.insert(job.id)
        set(job.id, .downloading(0))
        // iOS n'accorde qu'environ 30 s une fois l'appli quittée : tant que la file tourne, l'écran ne se verrouille
        // pas tout seul (l'appli ouverte, sur le chargeur, télécharge tout)
        UIApplication.shared.isIdleTimerDisabled = true
        if backgroundTask == .invalid {
            backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "Téléchargements") { [weak self] in
                // Rendu tout de suite : iOS ferme l'appli si la tâche n'est pas terminée au retour de cet appel
                MainActor.assumeIsolated { self?.cutOff = true; self?.endBackground() }
            }
        }
        let started = Date()
        tasks[job.id] = Task {
            do {
                try await download(job.song) { p in
                    Task { @MainActor in self.progressed(job.id, p) }
                }
                change { $0.removeAll { $0.id == job.id } }
                blocks = 0
                blockedUntil = nil
            } catch {
                if Task.isCancelled {
                    // Annulé : déjà retiré de la liste (ou remis en file depuis)
                } else if (started < (backgroundedAt ?? .distantPast) || cutOff || !online) {
                    // Coupé par iOS quand l'appli a été quittée, ou plus de réseau : il attend son tour et reprend
                    set(job.id, .waiting)
                } else {
                    var robot = false
                    if case InnerTube.Failure.robot = error { robot = true; pauseForRobot() }
                    if await app.sync.askPeers([job.song]) {
                        // YouTube refuse ce titre à l'iPhone : un autre appareil (ordinateur, Android) le télécharge pour lui
                        handedOver.insert(job.id)
                        set(job.id, .waitingForDevice)
                    } else if robot {
                        set(job.id, .waiting)
                    } else {
                        breaker.noteFailure(job.id, now: nowMillis())
                        set(job.id, .failed(error.localizedDescription))
                    }
                }
            }
            progress[job.id] = nil
            running.remove(job.id)
            tasks[job.id] = nil
            pump()
            if running.isEmpty { announceFailures() }
        }
    }

    /// YouTube bloque la connexion : la file s'arrête 30 min, puis 1 h, 2 h, 4 h… au lieu d'essayer chaque titre et de
    /// prolonger le blocage.
    private func pauseForRobot() {
        if let b = blockedUntil, b > Date() { return }
        blocks += 1
        let wait = min(6 * 3600, 1800 * pow(2, Double(blocks - 1)))
        blockedUntil = Date().addingTimeInterval(wait)
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(wait + 1) * 1_000_000_000)
            self?.pump()
        }
    }

    private func announceFailures() {
        let failed = jobs.filter(\.failed)
        guard !failed.isEmpty else { return Notifier.resolved(id: "echecs-iphone") }
        Notifier.problem(id: "echecs-iphone", version: failed.map(\.id).sorted().joined(separator: ","),
                         title: "Téléchargements en échec",
                         body: "\(failed.count) titre(s) n'ont pas pu être téléchargés sur l'\(DeviceWord.name) : \(failed.prefix(3).map(\.song.title).joined(separator: ", "))\(failed.count > 3 ? "…" : ""). Ouvre Téléchargements pour réessayer.")
    }

    /// Plus rien en cours (fini, en pause, hors ligne) : l'écran peut se verrouiller, le temps d'arrière-plan est rendu.
    private func releaseIfIdle() {
        guard running.isEmpty else { return }
        endBackground()
        if UIApplication.shared.isIdleTimerDisabled { UIApplication.shared.isIdleTimerDisabled = false }
    }

    /// Avancement, ignoré s'il arrive après la fin (sinon le titre repassait de « Rangement » à « 100 % »).
    private func progressed(_ id: String, _ p: Double) {
        // Affiché tous les 2 %, pas à chaque paquet reçu
        guard running.contains(id), p - (progress[id] ?? 0) >= 0.02, let j = job(id), case .downloading = j.state else { return }
        progress[id] = p
    }

    private func endBackground() {
        if backgroundTask != .invalid { UIApplication.shared.endBackgroundTask(backgroundTask); backgroundTask = .invalid }
    }

    private func set(_ id: String, _ state: DownloadJob.State) {
        guard let i = jobs.firstIndex(where: { $0.id == id }) else { return }
        let before = jobs[i].requestedBy
        jobs[i].state = state
        if jobs[i].requestedBy != before { save() }
    }

    // MARK: - Un téléchargement

    /// Télécharge et range un morceau. Rien n'entre dans le dossier de musique avant d'être complet : un fichier
    /// posé trop tôt pouvait être pris pour un morceau ajouté à la main, donc un doublon.
    func download(_ song: Song, progress: @escaping @Sendable (Double) -> Void) async throws {
        guard let id = song.youtubeID else { throw AudioSource.Failure.offline }
        let fm = FileManager.default
        let tmpDir = fm.temporaryDirectory.appendingPathComponent("dl-\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: tmpDir) }
        let raw = tmpDir.appendingPathComponent("brut.m4a")
        var info: InnerTube.AudioStream?
        var seconds: Double?
        var loudness: Double?
        // Déjà en cache après une écoute : pas besoin de retélécharger (sauf s'il est abîmé)
        if let cached = await app.player.source.cached(id), (try? fm.copyItem(at: cached, to: raw)) != nil {
            seconds = await Self.seconds(raw)
            if seconds == nil {
                try? fm.removeItem(at: raw)
                await app.player.source.discard(id)
            } else {
                progress(1)
                loudness = await app.player.source.loudnessDb(id)
                // Volume et infos manquants : un plus, dont l'absence n'empêche pas de garder le son
                if loudness == nil || song.title.isEmpty { info = try? await InnerTube.shared.player(id) }
            }
        }
        if seconds == nil {
            info = try await YouTubeStreams.shared.download(id, to: raw, hint: song, progress: progress)
            seconds = await Self.seconds(raw)
        }
        try Task.checkCancellation()
        guard let seconds else { throw AudioSource.Failure.damaged }

        // Infos les plus complètes : celles de la recherche, sinon celles du lecteur YouTube
        var meta = song
        if meta.title.isEmpty { meta.title = info?.song.title ?? "" }
        if meta.artist.isEmpty { meta.artist = info?.song.artist ?? "" }
        if meta.durationSec == 0 { meta.durationSec = info?.song.durationSec ?? 0 }
        if meta.durationSec == 0 { meta.durationSec = Int(seconds.rounded()) }
        // Un extrait à la place du morceau entier
        guard seconds > Double(meta.durationSec) / 2 else { throw AudioSource.Failure.damaged }
        let thumb = meta.thumbnailUrl ?? info?.song.thumbnailUrl
        var year = 0
        if let albumId = meta.albumId, let page = try? await InnerTube.shared.album(albumId) {
            year = page.year ?? 0
            if meta.album == nil { meta.album = page.title }
        }
        try Task.checkCancellation()
        set(id, .tagging)
        let art = await app.covers.squareArtwork(from: thumb)
        let ready = tmpDir.appendingPathComponent("pret.m4a")
        try await Tagger.write(source: raw, to: ready, title: meta.title, artist: meta.artist, album: meta.album ?? "",
                               year: year, artwork: art)
        try Task.checkCancellation()
        let size = (try? fm.attributesOfItem(atPath: ready.path)[.size] as? Int64) ?? 0
        guard size > 0 else { throw AudioSource.Failure.damaged }

        // À partir d'ici, aucune attente : la vérification et le rangement se font d'un bloc.
        // Arrivé entre-temps par le Wi-Fi (ou une autre file) : pas de deuxième copie
        guard !app.library.contains(id), app.library.track(for: song) == nil, app.library.track(for: meta) == nil,
              !app.library.songIndex.has(title: meta.title, artist: meta.artist, dur: meta.durationSec) else {
            // Compté quand même, et la playlist pointe vers la copie déjà là : sinon le titre semblait toujours manquer et était
            // retéléchargé puis jeté à chaque synchronisation
            breaker.noteDone(id, now: nowMillis())
            if !app.library.contains(id), let here = app.library.track(for: song) ?? app.library.track(for: meta)
                ?? app.library.tracks.first(where: { SongIndex(tracks: [$0]).has(title: meta.title, artist: meta.artist, dur: meta.durationSec) }) {
                app.playlists.relink(id, to: here.id)
                app.history.relink(id, to: here.id)
            }
            return
        }
        let name = app.library.freeName(stem: (meta.fileName(extension: "m4a") as NSString).deletingPathExtension, ext: "m4a")
        try fm.moveItem(at: ready, to: app.library.musicFolder.appendingPathComponent(name))
        let gain = (info?.loudnessDb ?? loudness).map { -$0 }
        let track = LocalTrack(id: id, fileName: name, title: meta.title, artist: meta.artist, album: meta.album ?? "", year: year,
                               durationSec: meta.durationSec, sizeBytes: size,
                               bitrateKbps: info.map { $0.bitrate / 1000 } ?? Int(Double(size) * 8 / 1000 / max(1, seconds)), thumbnailUrl: thumb,
                               albumId: meta.albumId, artistId: meta.artistId, gainDb: gain)
        app.library.add(track)
        breaker.noteDone(id, now: nowMillis())
        app.relinkLocalCopies(of: track)
    }

    /// Durée réelle du son ; nil si le fichier ne se lit pas.
    nonisolated private static func seconds(_ url: URL) async -> Double? {
        guard let f = try? AVAudioFile(forReading: url), f.length > 0 else { return nil }
        return Double(f.length) / f.processingFormat.sampleRate
    }
}

/// Écrit les infos et la pochette dans un M4A, sans réencoder le son.
enum Tagger {
    static func write(source: URL, to dest: URL, title: String, artist: String, album: String, year: Int, artwork: Data?) async throws {
        let asset = AVURLAsset(url: source)
        guard let export = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetPassthrough) else {
            try FileManager.default.copyItem(at: source, to: dest); return
        }
        func item(_ id: AVMetadataIdentifier, _ value: Any) -> AVMetadataItem {
            let m = AVMutableMetadataItem()
            m.identifier = id
            m.value = value as? NSCopying & NSObjectProtocol
            m.extendedLanguageTag = "und"
            return m
        }
        var items = [item(.commonIdentifierTitle, title as NSString), item(.commonIdentifierArtist, artist as NSString)]
        if !album.isEmpty { items.append(item(.commonIdentifierAlbumName, album as NSString)) }
        if year > 0 { items.append(item(.iTunesMetadataReleaseDate, String(year) as NSString)) }
        if let artwork {
            let m = AVMutableMetadataItem()
            m.identifier = .commonIdentifierArtwork
            m.value = artwork as NSData
            m.dataType = kCMMetadataBaseDataType_JPEG as String
            items.append(m)
        }
        export.metadata = items
        try? FileManager.default.removeItem(at: dest)
        do {
            try await export.export(to: dest, as: .m4a)
        } catch {
            // Les infos ne sont qu'un plus : le son, lui, est gardé
            try? FileManager.default.removeItem(at: dest)
            try FileManager.default.copyItem(at: source, to: dest)
        }
    }

    /// Infos lues dans un fichier ajouté à la main (glissé dans le dossier MeloDyx).
    static func read(_ url: URL) async -> (title: String, artist: String, album: String, year: Int, duration: Int, bitrate: Int) {
        let asset = AVURLAsset(url: url)
        var title = url.deletingPathExtension().lastPathComponent, artist = "", album = "", year = 0
        if let md = try? await asset.load(.commonMetadata) {
            for m in md {
                guard let key = m.commonKey else { continue }
                let v = (try? await m.load(.stringValue)) ?? nil
                switch key {
                case .commonKeyTitle: if let v, !v.isEmpty { title = v }
                case .commonKeyArtist: artist = v ?? artist
                case .commonKeyAlbumName: album = v ?? album
                case .commonKeyCreationDate: year = v.flatMap { Int($0.prefix(4)) } ?? year
                default: break
                }
            }
        }
        if artist.isEmpty, let r = title.range(of: " - ") {
            artist = String(title[..<r.lowerBound]); title = String(title[r.upperBound...])
        }
        let dur = (try? await asset.load(.duration)).map { Int(CMTimeGetSeconds($0)) } ?? 0
        let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int64) ?? 0
        let kbps = dur > 0 ? Int(size * 8 / 1000 / Int64(dur)) : 0
        return (title, artist, album, year, dur, kbps)
    }
}
