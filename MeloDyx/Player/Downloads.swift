import AVFoundation
import Foundation
import MeloKit
import Network
import Observation
import UIKit

struct DownloadJob: Identifiable, Hashable {
    enum State: Hashable { case waiting, downloading(Double), tagging, failed(String), waitingForDevice, waitingForWiFi }
    var id: String { song.id }
    var song: Song
    var state: State = .waiting
    /// Playlist à compléter (pour l'afficher).
    var playlistID: String?
}

/// File des téléchargements : jusqu'à 6 à la fois, en Wi-Fi seulement si demandé, pause et reprise.
/// Chaque fichier est un M4A (lu partout sur iPhone et Mac) avec titre, artiste, album, année et pochette.
@MainActor
@Observable
final class DownloadManager {
    private(set) var jobs: [DownloadJob] = []
    private(set) var onWiFi = true
    private(set) var online = true
    private var running: Set<String> = []
    private let monitor = NWPathMonitor()
    unowned let app: AppModel
    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid

    init(app: AppModel) {
        self.app = app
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

    var pending: [DownloadJob] { jobs }
    var activeCount: Int { running.count }
    func isQueued(_ id: String) -> Bool { jobs.contains { $0.id == id } }
    func job(_ id: String) -> DownloadJob? { jobs.first { $0.id == id } }

    /// Ajoute des morceaux (ceux déjà sur l'appareil ou déjà en file sont ignorés). Renvoie le nombre ajoutés.
    @discardableResult
    func enqueue(_ songs: [Song], playlistID: String? = nil) -> Int {
        let have = app.library.ids
        var added = 0
        for s in songs where s.youtubeID != nil && !have.contains(s.id) && app.library.track(for: s) == nil {
            if let i = jobs.firstIndex(where: { $0.id == s.id }) {
                // Déjà en file mais en échec (souvent coupé par iOS quand l'appli est passée en arrière-plan) : on le relance
                if case .failed = jobs[i].state { jobs[i].state = .waiting; added += 1 }
                continue
            }
            jobs.append(DownloadJob(song: s, playlistID: playlistID))
            added += 1
        }
        pump()
        return added
    }

    func cancel(_ id: String) { jobs.removeAll { $0.id == id && !running.contains(id) } }
    func cancelAll() { jobs.removeAll { !running.contains($0.id) } }
    func retryFailed() {
        for i in jobs.indices { if case .failed = jobs[i].state { jobs[i].state = .waiting } }
        pump()
    }

    func setPaused(_ p: Bool) { app.settings.downloadsPaused = p; pump() }

    /// Lance ce qui peut l'être.
    func pump() {
        let s = app.settings
        for i in jobs.indices where !running.contains(jobs[i].id) {
            if case .failed = jobs[i].state { continue }
            if s.sync.source == .wifi { jobs[i].state = .waitingForDevice; continue }
            if s.wifiOnly && !onWiFi { jobs[i].state = .waitingForWiFi; continue }
            if jobs[i].state != .waiting { jobs[i].state = .waiting }
        }
        guard !s.downloadsPaused, online, !(s.wifiOnly && !onWiFi), s.sync.source != .wifi else { return }
        while running.count < max(1, min(6, s.parallelDownloads)),
              let next = jobs.first(where: { $0.state == .waiting && !running.contains($0.id) }) {
            start(next)
        }
    }

    private func start(_ job: DownloadJob) {
        // Déjà là (reçu d'un autre appareil depuis la mise en file) : rien à télécharger
        if app.library.track(for: job.song) != nil { jobs.removeAll { $0.id == job.id }; return }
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
        Task {
            do {
                let track = try await download(job.song) { [weak self] p in
                    Task { @MainActor in self?.set(job.id, .downloading(p)) }
                }
                // Arrivé entre-temps par le Wi-Fi (ou une autre file) : pas de deuxième copie
                if app.library.contains(track.id) || app.library.track(for: job.song) != nil
                    || SongIndex(app.library.tracks.map { ($0.title, $0.artist, $0.durationSec) }).has(title: track.title, artist: track.artist, dur: track.durationSec) {
                    try? FileManager.default.removeItem(at: app.library.musicFolder.appendingPathComponent(track.fileName))
                } else {
                    app.library.add(track)
                    app.relinkLocalCopies(of: track)
                }
                jobs.removeAll { $0.id == job.id }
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
        if let i = jobs.firstIndex(where: { $0.id == id }) { jobs[i].state = state }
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
