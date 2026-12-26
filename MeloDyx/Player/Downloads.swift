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
    private(set) var onWiFi = true
    private(set) var online = true
    private var running: Set<String> = []
    private let monitor = NWPathMonitor()
    unowned let app: AppModel
    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid

    init(app: AppModel) {
        self.app = app
        file = app.dataFolder.appendingPathComponent("a-telecharger.json")
        if let d = try? Data(contentsOf: file), let list = try? JSONDecoder().decode([DownloadJob].self, from: d) {
            // Un téléchargement coupé (appli fermée) repart du début ; une demande à un ordinateur reste
            jobs = list.map { j in
                var j = j
                switch j.state { case .failed, .requested: break; default: j.state = .waiting }
                return j
            }
        }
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

    /// Dossiers temporaires de téléchargements coupés (appli fermée en plein téléchargement) : effacés au lancement.
    /// Il en restait des dizaines (« brut.m4a », 100 Mo et plus) qu'iOS ne vidait pas.
    static func removeLeftovers() {
        let fm = FileManager.default
        let tmp = fm.temporaryDirectory
        for u in (try? fm.contentsOfDirectory(at: tmp, includingPropertiesForKeys: nil)) ?? [] where u.lastPathComponent.hasPrefix("dl-") {
            try? fm.removeItem(at: u)
        }
    }

    private func save() {
        if let d = try? JSONEncoder().encode(jobs) { try? d.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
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

    /// Ajoute des morceaux (ceux déjà sur l'appareil ou déjà en file sont ignorés). Renvoie le nombre ajoutés.
    @discardableResult
    func enqueue(_ songs: [Song], playlistID: String? = nil) -> Int {
        let have = app.library.ids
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
        change { $0.removeAll { j in
            guard let gone = dead[j.id], !running.contains(j.id) else { return false }
            return (j.queuedAt ?? 0) <= gone
        } }
    }

    func cancel(_ id: String) { change { $0.removeAll { $0.id == id && !running.contains(id) } } }
    func cancelAll() { change { $0.removeAll { !running.contains($0.id) } } }
    func retryFailed() {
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
                if s.sync.source == .wifi {
                    if case .requested = l[i].state {} else { l[i].state = .waitingForDevice }
                    continue
                }
                l[i].state = s.wifiOnly && !onWiFi ? .waitingForWiFi : .waiting
            }
        }
        guard !s.downloadsPaused, online, !(s.wifiOnly && !onWiFi), s.sync.source != .wifi else { return }
        while running.count < max(1, min(6, s.parallelDownloads)),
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
                Task { @MainActor in self?.endBackground() }
            }
        }
        let started = Date()
        Task {
            do {
                let track = try await download(job.song) { [weak self] p in
                    Task { @MainActor in self?.set(job.id, .downloading(p)) }
                }
                // Arrivé entre-temps par le Wi-Fi (ou une autre file) : pas de deuxième copie
                if app.library.contains(track.id) || app.library.track(for: job.song) != nil
                    || app.library.songIndex.has(title: track.title, artist: track.artist, dur: track.durationSec) {
                    try? FileManager.default.removeItem(at: app.library.musicFolder.appendingPathComponent(track.fileName))
                } else {
                    app.library.add(track)
                    app.relinkLocalCopies(of: track)
                }
                change { $0.removeAll { $0.id == job.id } }
            } catch where error is URLError && started < (backgroundedAt ?? .distantPast) {
                // Coupé par iOS quand l'appli a été quittée : il attend son tour et reprend au retour
                set(job.id, .waiting)
            } catch {
                // YouTube refuse ce titre à l'iPhone : un autre appareil (ordinateur, Android) le télécharge pour lui
                if await app.sync.askPeers([job.song]) {
                    set(job.id, .waitingForDevice)
                } else {
                    set(job.id, .failed(error.localizedDescription))
                }
            }
            running.remove(job.id)
            if running.isEmpty && !jobs.contains(where: { $0.state == .waiting }) {
                let failed = jobs.filter { if case .failed = $0.state { true } else { false } }
                if failed.isEmpty { Notifier.resolved(id: "echecs-iphone") }
                else {
                    Notifier.problem(id: "echecs-iphone", version: failed.map(\.id).sorted().joined(separator: ","),
                                     title: "Téléchargements en échec",
                                     body: "\(failed.count) titre(s) n'ont pas pu être téléchargés sur l'\(DeviceWord.name) : \(failed.prefix(3).map(\.song.title).joined(separator: ", "))\(failed.count > 3 ? "…" : ""). Ouvre Téléchargements pour réessayer.")
                }
                endBackground()
                UIApplication.shared.isIdleTimerDisabled = false
            }
            pump()
        }
    }

    private func endBackground() {
        if backgroundTask != .invalid { UIApplication.shared.endBackgroundTask(backgroundTask); backgroundTask = .invalid }
    }

    private func set(_ id: String, _ state: DownloadJob.State) {
        guard let i = jobs.firstIndex(where: { $0.id == id }) else { return }
        // Avancement : affiché tous les 2 %, pas à chaque paquet reçu
        if case .downloading(let new) = state, case .downloading(let old) = jobs[i].state, new > old, new - old < 0.02 { return }
        let before = jobs[i].requestedBy
        jobs[i].state = state
        if jobs[i].requestedBy != before { save() }
    }

    // MARK: - Un téléchargement

    func download(_ song: Song, progress: @escaping @Sendable (Double) -> Void) async throws -> LocalTrack {
        guard let id = song.youtubeID else { throw AudioSource.Failure.offline }
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("dl-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let raw = tmpDir.appendingPathComponent("brut.m4a")
        // Déjà en cache après une écoute : pas besoin de retélécharger
        let stream: InnerTube.AudioStream
        if let cached = await app.player.source.cached(id) {
            try FileManager.default.copyItem(at: cached, to: raw); progress(1)
            stream = try await InnerTube.shared.player(id)
        } else {
            stream = try await YouTubeStreams.shared.download(id, to: raw, hint: song, progress: progress)
        }

        // Infos les plus complètes : celles de la recherche, sinon celles du lecteur YouTube
        var meta = song
        if meta.title.isEmpty { meta.title = stream.song.title }
        if meta.artist.isEmpty { meta.artist = stream.song.artist }
        if meta.durationSec == 0 { meta.durationSec = stream.song.durationSec }
        let thumb = meta.thumbnailUrl ?? stream.song.thumbnailUrl
        var year = 0
        if let albumId = meta.albumId, let page = try? await InnerTube.shared.album(albumId) {
            year = page.year ?? 0
            if meta.album == nil { meta.album = page.title }
        }
        set(id, .tagging)
        let art = await app.covers.squareArtwork(from: thumb)
        let name = uniqueName(meta.fileName(extension: "m4a"))
        let dest = app.library.musicFolder.appendingPathComponent(name)
        try await Tagger.write(source: raw, to: dest, title: meta.title, artist: meta.artist, album: meta.album ?? "",
                               year: year, artwork: art)
        let size = (try? FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int64) ?? 0
        return LocalTrack(id: id, fileName: name, title: meta.title, artist: meta.artist, album: meta.album ?? "", year: year,
                          durationSec: meta.durationSec, sizeBytes: size, bitrateKbps: stream.bitrate / 1000, thumbnailUrl: thumb,
                          albumId: meta.albumId, artistId: meta.artistId, gainDb: stream.loudnessDb.map { -$0 })
    }

    private func uniqueName(_ name: String) -> String {
        let folder = app.library.musicFolder
        guard FileManager.default.fileExists(atPath: folder.appendingPathComponent(name).path) else { return name }
        let base = (name as NSString).deletingPathExtension, ext = (name as NSString).pathExtension
        for k in 2... {
            let n = "\(base) (\(k)).\(ext)"
            if !FileManager.default.fileExists(atPath: folder.appendingPathComponent(n).path) { return n }
        }
        return name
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
