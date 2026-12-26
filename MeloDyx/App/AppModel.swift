import AVFoundation
import CryptoKit
import Foundation
import MediaPlayer
import MeloKit
import Observation
import UIKit

/// Un titre qu'un import n'a pas retrouvé sur YouTube Music (à chercher soi-même).
struct MissingTrack: Codable, Hashable, Identifiable {
    var key: String
    var title: String
    var artist: String
    var sourceKey: String?
    var collection: String
    var addedAt: Date
    var id: String { key }
    var query: String { [artist, title].filter { !$0.isEmpty }.joined(separator: " ") }
    var label: String { [artist, title].filter { !$0.isEmpty }.joined(separator: " - ") }
}

/// Progression d'un import (affichée en bandeau).
struct ImportProgress: Equatable {
    var title: String
    var done: Int
    var total: Int
}

/// Tout l'état de l'appli : bibliothèque, playlists, historique, lecteur, téléchargements, synchronisation.
@MainActor
@Observable
final class AppModel {

    /// Un seul modèle, que l'appli soit ouverte à l'écran ou réveillée par Siri en arrière-plan.
    static let shared = AppModel()
    /// Noms de playlists déjà donnés à Siri.
    @ObservationIgnored var siriNames: [String] = []

    let settings = Settings()
    let dataFolder: URL
    let musicFolder: URL
    let backupFolder: URL
    let playlists: PlaylistStore
    let history: HistoryStore
    let library: LocalLibrary
    let lyrics: LyricsService
    let scrobbler: Scrobbler
    @ObservationIgnored private(set) var player: Player!
    @ObservationIgnored private(set) var downloads: DownloadManager!
    @ObservationIgnored private(set) var covers: Covers!
    @ObservationIgnored private(set) var sync: SyncCoordinator!
    @ObservationIgnored private(set) var domotech: DomoTechCoordinator!

    var coversVersion = 0
    /// Albums et artistes de la bibliothèque, recalculés seulement quand elle change (pas à chaque affichage).
    @ObservationIgnored var albumsCache: (revision: Int, albums: [LocalAlbum])?
    @ObservationIgnored var songsCache: (key: String, tracks: [LocalTrack])?
    @ObservationIgnored var artistsCache: (revision: Int, artists: [(name: String, tracks: [LocalTrack])])?
    var toast: String?
    var importProgress: ImportProgress?
    private(set) var missing: [MissingTrack] = []
    private(set) var newReleases: [NewRelease] = []
    /// Ouvre une page depuis n'importe où (lien partagé, page d'artiste du lecteur…).
    var route: Route?
    var showPlayer = false
    /// Réglages, ouverts par la pastille de profil en haut de l'Accueil et de la Bibliothèque.
    var showSettings = false
    var sheet: AppSheet?
    /// Recherche demandée depuis une autre page.
    var pendingSearch: String?

    enum Route: Hashable {
        case album(String), artist(String), playlist(String), online(String, title: String), search(String)
    }

    init() {
        let fm = FileManager.default
        let support = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("MeloDyx", isDirectory: true)
        let docs = fm.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let caches = fm.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        dataFolder = support
        musicFolder = docs.appendingPathComponent("MeloDyx", isDirectory: true)
        backupFolder = docs.appendingPathComponent("Sauvegardes", isDirectory: true)
        for f in [support, musicFolder, backupFolder] { try? fm.createDirectory(at: f, withIntermediateDirectories: true) }
        playlists = PlaylistStore(folder: support)
        history = HistoryStore(folder: support)
        library = LocalLibrary(dataFolder: support, musicFolder: musicFolder)
        lyrics = LyricsService(folder: caches.appendingPathComponent("paroles"))
        scrobbler = Scrobbler(folder: support)
        missing = (try? Data(contentsOf: support.appendingPathComponent("not_found.json")))
            .flatMap { try? JSONDecoder().decode([MissingTrack].self, from: $0) } ?? []

        covers = Covers(app: self, cacheFolder: caches.appendingPathComponent("vignettes"), dataFolder: support)
        player = Player(app: self, cacheFolder: caches.appendingPathComponent("ecoute"), dataFolder: support)
        downloads = DownloadManager(app: self)
        sync = SyncCoordinator(app: self)
        AppDelegate.onNightSync = { [weak self] in
            guard let self else { return }
            await self.sync.start()
            await self.sync.syncAllSoon(reason: "nuit")
        }
        domotech = DomoTechCoordinator(app: self)

        let playerCache = caches
        Task { await YouTubeStreams.shared.setCacheFolder(playerCache) }
        let changed: () -> Void = { [weak self] in self?.dataChanged() }
        playlists.onChange = changed
        history.onChange = changed
        library.onChange = changed
        #if DEBUG
        if CommandLine.arguments.contains("-meloGuet") { HangWatch.start() }
        #endif
    }

    /// Versions de test seulement : `-meloTest "joue:daft punk"` cherche et joue le premier résultat,
    /// `-meloTest "telecharge:daft punk"` le télécharge (vérifications dans le simulateur).
    func runDebugCommand() {
        #if DEBUG
        guard let i = CommandLine.arguments.firstIndex(of: "-meloTest"), i + 1 < CommandLine.arguments.count else { return }
        let cmd = CommandLine.arguments[i + 1]
        settings.onboardingDone = true
        Task {
            let (verb, q) = (cmd.prefix { $0 != ":" }, String(cmd.drop { $0 != ":" }.dropFirst()))
            if verb == "local" {
                await scanLibrary()
                print("MELOTEST bibliothèque : \(library.tracks.map { "\($0.title) — \($0.artist) (\($0.durationSec) s)" })")
                play(library.displayTracks)
                try? await Task.sleep(nanoseconds: 6_000_000_000)
                print("MELOTEST lecture : en cours=\(player.isPlaying) position=\(player.position) durée=\(player.duration) erreur=\(player.error ?? "-") \(player.debugState)")
                player.seek(to: 20)
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                print("MELOTEST après saut : position=\(player.position)")
                showPlayer = true
                return
            }
            // Siri : ce que donnent des demandes, jusqu'au son (-meloTest "siri:rock années 80|titre africa de toto|artiste toto")
            if verb == "siri" {
                player.debugMute()
                await scanLibrary()
                for said in q.components(separatedBy: "|") {
                    do {
                        if said.hasPrefix("titre ") {
                            let r = try await SongEntityQuery().entities(matching: String(said.dropFirst(6)))
                            print("MELOTEST siri « \(said) » → \(r.map { $0.song.title + " — " + $0.song.artist })")
                            guard let s = r.first.flatMap({ SongEntity(id: $0.id) }) else { continue }
                            let i = PlaySongIntent(); i.song = s; _ = try await i.perform()
                        } else if said.hasPrefix("artiste ") {
                            let r = try await ArtistEntityQuery().entities(matching: String(said.dropFirst(8)))
                            print("MELOTEST siri « \(said) » → \(r.map(\.id))")
                            guard let a = r.first else { continue }
                            let i = PlayArtistIntent(); i.artist = a; _ = try await i.perform()
                        } else if said.hasPrefix("libre ") {
                            print("MELOTEST siri « \(said) »")
                            let i = PlayAnythingIntent(); i.request = String(said.dropFirst(6)); _ = try await i.perform()
                        } else if said == "reprends" {
                            player.pause()
                            _ = try await ResumeMusicIntent().perform()
                        } else {
                            let r = try await PlaylistEntityQuery().entities(matching: said)
                            print("MELOTEST siri « \(said) » → \(r.map(\.name))")
                            guard let p = r.first else { continue }
                            let i = PlayPlaylistIntent(); i.playlist = p; _ = try await i.perform()
                        }
                        print("MELOTEST siri : lecture=\(player.isPlaying) « \(player.current?.song.title ?? "-") » file=\(player.queue.count) \(player.debugState)")
                    } catch { print("MELOTEST siri ÉCHEC « \(said) » : \(error)") }
                    fflush(stdout)
                }
                player.pause()
                print("MELOTEST siri fin"); fflush(stdout)
                return
            }
            // Défilement rapide simulé : 300 pochettes de la liste des morceaux demandées d'un coup
            if verb == "pochettes" {
                await scanLibrary()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                print("MELOTEST pochettes : début"); fflush(stdout)
                let t = Date()
                await withTaskGroup(of: Bool.self) { g in
                    for tr in library.tracks.prefix(300) { g.addTask { @MainActor in await self.covers.image(for: tr.song, local: tr, maxPixel: 192) != nil } }
                    var n = 0
                    for await ok in g where ok { n += 1 }
                    print("MELOTEST pochettes : \(n) chargées")
                }
                print(String(format: "MELOTEST pochettes : %.0f ms en tout", Date().timeIntervalSince(t) * 1000))
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                print("MELOTEST pochettes : fin"); fflush(stdout)
                return
            }
            // Ce que fait une synchronisation sur le fil principal, avec un appareil qui a la même bibliothèque
            if verb == "synchro" {
                await scanLibrary()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                print("MELOTEST synchro : début (\(library.tracks.count) morceaux)"); fflush(stdout)
                let theirs = library.tracks.map { TrackInfo($0) }
                var t = Date()
                let wanted = await sync.debugWanted(theirs)
                print(String(format: "MELOTEST synchro : choix des morceaux %.0f ms (%d voulus)", Date().timeIntervalSince(t) * 1000, wanted.count))
                t = Date()
                applyMerged(BackupData.merged(exportBackup(withCovers: false), exportBackup(withCovers: false)))
                print(String(format: "MELOTEST synchro : fusion %.0f ms", Date().timeIntervalSince(t) * 1000))
                t = Date()
                runAutoBackupIfDue(force: true)
                print(String(format: "MELOTEST synchro : sauvegarde du jour %.0f ms (fil principal)", Date().timeIntervalSince(t) * 1000))
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                print("MELOTEST synchro : fin"); fflush(stdout)
                return
            }
            // Diagnostic de l'écoute en ligne, client par client : -meloTest "flux:id1,id2"
            if verb == "flux" {
                let cache = dataFolder.appendingPathComponent("diag", isDirectory: true)
                try? FileManager.default.createDirectory(at: cache, withIntermediateDirectories: true)
                for id in q.split(separator: ",").map(String.init) {
                    let dest = cache.appendingPathComponent(id + ".m4a")
                    func size() -> Int { (try? FileManager.default.attributesOfItem(atPath: dest.path)[.size] as? Int) ?? 0 }
                    InnerTube.shared.forget(id)
                    do {
                        let s = try await InnerTube.shared.player(id)
                        let ip = URLComponents(url: s.url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "ip" }?.value ?? "?"
                        var probe = URLRequest(url: s.url); probe.setValue("bytes=0-1023", forHTTPHeaderField: "Range"); probe.setValue(s.userAgent, forHTTPHeaderField: "User-Agent")
                        let code = ((try? await URLSession.shared.data(for: probe))?.1 as? HTTPURLResponse)?.statusCode ?? -1
                        // Adresses de l'iPhone (le flux est lié à l'adresse qui l'a demandé)
                        var mine: [String] = []
                        var ifs: UnsafeMutablePointer<ifaddrs>?
                        if getifaddrs(&ifs) == 0 {
                            var p = ifs
                            while let i = p {
                                if let a = i.pointee.ifa_addr, a.pointee.sa_family == UInt8(AF_INET6) || a.pointee.sa_family == UInt8(AF_INET) {
                                    var buf = [CChar](repeating: 0, count: 64)
                                    getnameinfo(a, socklen_t(a.pointee.sa_len), &buf, 64, nil, 0, NI_NUMERICHOST)
                                    let txt = String(cString: buf)
                                    if !txt.hasPrefix("fe80") && !txt.hasPrefix("127.") && txt != "::1" { mine.append(String(cString: i.pointee.ifa_name) + "=" + txt) }
                                }
                                p = i.pointee.ifa_next
                            }
                            freeifaddrs(ifs)
                        }
                        print("MELOTEST \(id) ios sonde=\(code) même réseau=\(mine.contains { $0.hasPrefix("en0=") && ip.hasPrefix(String($0.dropFirst(4).prefix(19))) })")
                        // Tranches de 1 Mo une par une, puis Wi-Fi seul
                        for wifiOnly in [false, true] {
                            let c = URLSessionConfiguration.ephemeral
                            c.allowsCellularAccess = !wifiOnly
                            let sess = URLSession(configuration: c)
                            var codes: [Int] = []
                            for k in 0..<4 {
                                var r = URLRequest(url: s.url)
                                r.setValue("bytes=\(k * 1_000_000)-\(k * 1_000_000 + 999_999)", forHTTPHeaderField: "Range")
                                r.setValue(s.userAgent, forHTTPHeaderField: "User-Agent")
                                codes.append(((try? await sess.data(for: r))?.1 as? HTTPURLResponse)?.statusCode ?? -1)
                            }
                            print("MELOTEST \(id) tranches wifiSeul=\(wifiOnly) \(codes) ua=\(s.userAgent.prefix(25)) taille=\(s.contentLength)")
                        }
                        do { try await ChunkedDownload.fetch(s, to: dest); print("MELOTEST \(id) ios OK itag=\(s.itag) \(size()) o") }
                        catch { print("MELOTEST \(id) ios flux ÉCHEC \(error.localizedDescription) itag=\(s.itag)") }
                    } catch { print("MELOTEST \(id) ios fiche ÉCHEC \(error.localizedDescription)") }
                    do {
                        let s = try await InnerTube.shared.tvPlayer(id, script: PlayerScript.load(cacheFolder: FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0], tv: true))
                        do { try await ChunkedDownload.fetch(s, to: dest); print("MELOTEST \(id) tv OK \(size()) o") }
                        catch { print("MELOTEST \(id) tv flux ÉCHEC \(error.localizedDescription)") }
                    } catch { print("MELOTEST \(id) tv fiche ÉCHEC \(error.localizedDescription)") }
                    do {
                        let s = try await YouTubeStreams.shared.webStream(id)
                        do { try await ChunkedDownload.fetch(s, to: dest); print("MELOTEST \(id) web OK \(size()) o") }
                        catch { print("MELOTEST \(id) web flux ÉCHEC \(error.localizedDescription)") }
                    } catch { print("MELOTEST \(id) web fiche ÉCHEC \(error.localizedDescription)") }
                    try? FileManager.default.removeItem(at: dest)
                }
                print("MELOTEST fin")
                return
            }
            // Mesure : lecture, lecteur fermé (-meloEcran lecteur pour l'ouvrir)
            if verb == "lecture" {
                await scanLibrary()
                play(library.displayTracks)
                return
            }
            // Mesure : lecture 5 s puis pause, et on reste en pause (consommation en pause)
            if verb == "veille" {
                await scanLibrary()
                play(library.displayTracks)
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                player.pause()
                print("MELOTEST en pause")
                return
            }
            // Interruption simulée (appel, Siri…) : en pause elle ne doit pas relancer, en lecture elle doit reprendre
            if verb == "interruption" {
                func fake(_ t: AVAudioSession.InterruptionType, resume: Bool) {
                    var info: [AnyHashable: Any] = [AVAudioSessionInterruptionTypeKey: t.rawValue]
                    if resume { info[AVAudioSessionInterruptionOptionKey] = AVAudioSession.InterruptionOptions.shouldResume.rawValue }
                    NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: AVAudioSession.sharedInstance(), userInfo: info)
                }
                await scanLibrary()
                play(library.displayTracks)
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                player.pause()
                fake(.began, resume: false); try? await Task.sleep(nanoseconds: 1_000_000_000)
                fake(.ended, resume: true); try? await Task.sleep(nanoseconds: 1_000_000_000)
                print("MELOTEST en pause puis interruption : lecture=\(player.isPlaying) (attendu false)")
                player.play(); try? await Task.sleep(nanoseconds: 2_000_000_000)
                fake(.began, resume: false); try? await Task.sleep(nanoseconds: 1_000_000_000)
                print("MELOTEST en lecture, interruption commence : lecture=\(player.isPlaying) (attendu false)")
                fake(.ended, resume: true); try? await Task.sleep(nanoseconds: 1_000_000_000)
                print("MELOTEST interruption finie : lecture=\(player.isPlaying) (attendu true)")
                player.pause()
                return
            }
            // Lecture longue : 10 min de lecture (son coupé à la sortie), processeur et température toutes les 2 min
            // Mesure : 10 min d'écoute EN LIGNE (titres absents de l'iPhone), son coupé : -meloTest "enligne:recherche"
            if verb == "enligne" {
                func cpu() -> Double {
                    var u = rusage(); getrusage(RUSAGE_SELF, &u)
                    return Double(u.ru_utime.tv_sec + u.ru_stime.tv_sec) + Double(u.ru_utime.tv_usec + u.ru_stime.tv_usec) / 1e6
                }
                func th() -> String { ["normal", "correct", "chaud", "critique"][ProcessInfo.processInfo.thermalState.rawValue] }
                func out(_ s: String) { print("MELOTEST " + s); fflush(stdout) }
                UIApplication.shared.isIdleTimerDisabled = true
                await scanLibrary()
                let found = (try? await InnerTube.shared.search(q, filter: .songs).items.compactMap(\.song)) ?? []
                let online = found.filter { library.track(for: $0) == nil }
                out("en ligne : \(online.count) titres absents de l'\(DeviceWord.name)")
                player.debugMute()
                player.play(online, startAt: 0)
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                let c0 = cpu(); var prev = c0
                for k in 1...5 {
                    try? await Task.sleep(until: .now + .seconds(120), clock: .continuous)
                    if !player.isPlaying { player.play() }
                    let c = cpu()
                    let local = player.current.map { library.track(for: $0.song) != nil } ?? false
                    let mo = Double(await player.source.size) / 1_048_576
                    out(String(format: "en ligne %d min : %.1f %% sur les 2 dernières min, « %@ » (%@, %d s), cache %.0f Mo, thermique %@", k * 2, (c - prev) / 1.2, player.current?.song.title ?? "?", local ? "sur l'\(DeviceWord.name)" : "en ligne", player.current?.song.durationSec ?? 0, mo, th()))
                    prev = c
                }
                out(String(format: "en ligne 10 min : %.2f s de processeur en tout (%.1f %%), thermique %@", prev - c0, (prev - c0) / 6, th()))
                player.pause()
                UIApplication.shared.isIdleTimerDisabled = false
                return
            }
            if verb == "lecturelongue" {
                func cpu() -> Double {
                    var u = rusage(); getrusage(RUSAGE_SELF, &u)
                    return Double(u.ru_utime.tv_sec + u.ru_stime.tv_sec) + Double(u.ru_utime.tv_usec + u.ru_stime.tv_usec) / 1e6
                }
                func th() -> String { ["normal", "correct", "chaud", "critique"][ProcessInfo.processInfo.thermalState.rawValue] }
                func out(_ s: String) { print("MELOTEST " + s); fflush(stdout) }
                UIApplication.shared.isIdleTimerDisabled = true
                await scanLibrary()
                player.debugMute()
                play(library.displayTracks.shuffled())
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                let c0 = cpu(); var prev = c0
                for k in 1...5 {
                    try? await Task.sleep(until: .now + .seconds(120), clock: .continuous)
                    if !player.isPlaying { player.play() }
                    let c = cpu()
                    out(String(format: "lecture %d min : %.1f %% sur les 2 dernières min, morceau « %@ », thermique %@", k * 2, (c - prev) / 1.2, player.current?.song.title ?? "?", th()))
                    prev = c
                }
                out(String(format: "lecture 10 min : %.2f s de processeur en tout (%.1f %%), thermique %@", prev - c0, (prev - c0) / 6, th()))
                player.pause()
                UIApplication.shared.isIdleTimerDisabled = false
                return
            }
            // Test long, délais réels : 60 s de lecture puis 10 min 20 de pause appli ouverte (écran gardé allumé)
            if verb == "longue" {
                func cpu() -> Double {
                    var u = rusage(); getrusage(RUSAGE_SELF, &u)
                    return Double(u.ru_utime.tv_sec + u.ru_stime.tv_sec) + Double(u.ru_utime.tv_usec + u.ru_stime.tv_usec) / 1e6
                }
                func th() -> String { ["normal", "correct", "chaud", "critique"][ProcessInfo.processInfo.thermalState.rawValue] }
                func info() -> String { MPNowPlayingInfoCenter.default().nowPlayingInfo == nil ? "vidé" : "affiché" }
                func out(_ s: String) { print("MELOTEST " + s); fflush(stdout) }
                UIApplication.shared.isIdleTimerDisabled = true
                await scanLibrary()
                // Un morceau assez long pour toute la minute de lecture
                let long = library.displayTracks.filter { $0.durationSec > 200 }
                play(long.isEmpty ? library.displayTracks : long)
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                out("départ : lecture=\(player.isPlaying) appli=\(UIApplication.shared.applicationState == .active ? "ouverte" : "pas au premier plan")")
                var c = cpu()
                for k in 1...6 {
                    try? await Task.sleep(nanoseconds: 10_000_000_000)
                    if !player.isPlaying { out("lecture arrêtée à \(k * 10) s (appli \(UIApplication.shared.applicationState == .active ? "ouverte" : "pas au premier plan")), relance"); player.play() }
                }
                out(String(format: "lecture 60 s : %.2f s processeur (%.1f %%), thermique %@, lecture=%@", cpu() - c, (cpu() - c) / 0.6, th(), "\(player.isPlaying)"))
                player.pause(); c = cpu()
                let t0 = Date()
                out("pause, écran verrouillé \(info())")
                for mark in [120.0, 590, 610, 660] {
                    try? await Task.sleep(nanoseconds: UInt64((mark - Date().timeIntervalSince(t0)) * 1e9))
                    let d = cpu() - c
                    out(String(format: "pause +%.0f s : écran verrouillé %@, processeur %.2f s (%.2f %%), thermique %@, moteur %@",
                               mark, info(), d, d / mark * 100, th(), player.debugState))
                }
                UIApplication.shared.isIdleTimerDisabled = false
                return
            }
            // Consommation mesurée par l'appli elle-même : temps processeur et état thermique pendant 60 s de lecture
            if verb == "conso" {
                func cpu() -> Double {
                    var u = rusage(); getrusage(RUSAGE_SELF, &u)
                    return Double(u.ru_utime.tv_sec + u.ru_stime.tv_sec) + Double(u.ru_utime.tv_usec + u.ru_stime.tv_usec) / 1e6
                }
                let thermal = ["normal", "correct", "chaud", "critique"]
                await scanLibrary()
                play(library.displayTracks)
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                let c0 = cpu()
                print("MELOTEST lecture=\(player.isPlaying) thermique=\(thermal[ProcessInfo.processInfo.thermalState.rawValue])")
                try? await Task.sleep(nanoseconds: 60_000_000_000)
                let c1 = cpu()
                print(String(format: "MELOTEST 60 s de lecture : %.2f s de processeur (%.1f %%) lecture=%@ thermique=%@",
                             c1 - c0, (c1 - c0) / 60 * 100, "\(player.isPlaying)", thermal[ProcessInfo.processInfo.thermalState.rawValue]))
                player.pause()
                try? await Task.sleep(nanoseconds: 30_000_000_000)
                let c2 = cpu()
                print(String(format: "MELOTEST 30 s en pause : %.2f s de processeur (%.1f %%) téléchargements en cours=%d en file=%d", c2 - c1, (c2 - c1) / 30 * 100, downloads.activeCount, downloads.pending.count))
                return
            }
            // Arrière-plan : lecture 6 s, pause ; on revient plus tard dans l'appli et elle dit si le lecteur a été retiré
            if verb == "fond" {
                await scanLibrary()
                play(library.displayTracks)
                try? await Task.sleep(nanoseconds: 6_000_000_000)
                player.pause()
                let t0 = Date()
                print("MELOTEST pause \(player.debugState)")
                NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { _ in
                    print("MELOTEST arrière-plan à \(Int(Date().timeIntervalSince(t0))) s")
                }
                NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { _ in
                    let empty = MPNowPlayingInfoCenter.default().nowPlayingInfo == nil
                    print("MELOTEST retour à \(Int(Date().timeIntervalSince(t0))) s : écran verrouillé \(empty ? "vidé" : "encore affiché")")
                }
                return
            }
            // Dynamic Island / écran verrouillé : 8 s de lecture, pause, puis libération (-meloPauseCourte : 5 s)
            if verb == "ile" {
                await scanLibrary()
                play(library.displayTracks)
                print("MELOTEST t=0 lecture")
                try? await Task.sleep(nanoseconds: 8_000_000_000)
                player.pause()
                print("MELOTEST t=8 pause \(player.debugState)")
                try? await Task.sleep(nanoseconds: 9_000_000_000)
                print("MELOTEST t=17 infos=\(MPNowPlayingInfoCenter.default().nowPlayingInfo == nil ? "vides" : "présentes") \(player.debugState)")
                return
            }
            // Pause puis reprise : le moteur est arrêté en pause, la lecture doit repartir au même endroit
            if verb == "pause" {
                await scanLibrary()
                play(library.displayTracks)
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                player.pause()
                let paused = player.position
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                print("MELOTEST en pause : position=\(paused) après 3 s=\(player.position) \(player.debugState)")
                player.play()
                try? await Task.sleep(nanoseconds: 4_000_000_000)
                print("MELOTEST reprise : en cours=\(player.isPlaying) position=\(player.position) \(player.debugState)")
                // Longue pause (-meloPauseCourte : 5 s) : son libéré, écran verrouillé vidé, puis reprise au même endroit
                if CommandLine.arguments.contains("-meloPauseCourte") {
                    player.pause()
                    let at = player.position
                    try? await Task.sleep(nanoseconds: 8_000_000_000)
                    print("MELOTEST libéré : infos écran verrouillé=\(MPNowPlayingInfoCenter.default().nowPlayingInfo == nil ? "vides" : "présentes") \(player.debugState)")
                    player.play()
                    try? await Task.sleep(nanoseconds: 4_000_000_000)
                    print("MELOTEST après libération : en cours=\(player.isPlaying) position=\(player.position) (pause à \(at)) infos=\(MPNowPlayingInfoCenter.default().nowPlayingInfo == nil ? "vides" : "présentes")")
                }
                return
            }
            do {
                let first = try await InnerTube.shared.search(q, filter: .songs).items.compactMap(\.song).first!
                print("MELOTEST trouvé : \(first.title) — \(first.artist)")
                if verb == "joue" { player.play([first]); showPlayer = !CommandLine.arguments.contains("-meloEcran") }
                // Téléchargement par l'ordinateur : -meloTest "ordi:titre" -meloLien "melodyx://jumeler…"
                if verb == "ordi" {
                    if let j = CommandLine.arguments.firstIndex(of: "-meloLien"), j + 1 < CommandLine.arguments.count {
                        print("MELOTEST jumelage : \(await sync.pair(link: CommandLine.arguments[j + 1]) ?? "réussi")")
                    }
                    print("MELOTEST source=\(settings.sync.source) ordinateurs=\(sync.downloaders.map(\.name))")
                    downloads.enqueue([first])
                    for k in 0..<48 {
                        let here = library.track(for: first) != nil
                        print("MELOTEST \(k * 10) s : reçu=\(here) liste=\(downloads.jobs.map { "\($0.song.title) \($0.state)" })")
                        if here { break }
                        try await Task.sleep(nanoseconds: 10_000_000_000)
                    }
                    return
                }
                if verb == "telecharge" {
                    downloads.enqueue([first])
                    for _ in 0..<120 where !library.contains(first.id) { try await Task.sleep(nanoseconds: 500_000_000) }
                    print("MELOTEST téléchargé : \(library.contains(first.id)) \(downloads.jobs.map { "\($0.state)" })")
                    if let t = library.track(first.id) { print("MELOTEST fichier : \(t.fileName) \(t.sizeBytes) octets"); play([t]); showPlayer = true }
                }
                // Jusqu'au son (40 s au plus) : le temps d'attente avant le son est noté
                let t0 = Date()
                for _ in 0..<80 where !player.isPlaying && player.error == nil { try await Task.sleep(nanoseconds: 500_000_000) }
                print(String(format: "MELOTEST son après %.1f s", Date().timeIntervalSince(t0)))
                print("MELOTEST lecture : en cours=\(player.isPlaying) position=\(player.position) durée=\(player.duration) erreur=\(player.error ?? "-")")
            } catch { print("MELOTEST erreur : \(error)") }
        }
        #endif
    }

    /// Au lancement et à chaque retour au premier plan.
    func onActive() {
        runDebugCommandOnce()
        // Au premier lancement, demandé après l'écran de bienvenue et pas par-dessus
        if settings.onboardingDone { Notifier.askPermission() }
        refreshSiriNames()
        BackgroundTransfers.shared.refresh()
        downloads.pump()
        Task {
            await scanLibrary()
            // Fichiers que l'iPhone ne sait pas lire (Opus reçus tels quels d'un autre appareil avant la 1.3.5) :
            // retirés, la synchro les redemande convertis en M4A
            let unreadable = Set(library.tracks.filter { !Playable.canPlay($0.ext) }.map(\.id))
            if !unreadable.isEmpty { library.delete(unreadable) }
            removeUnusedDuplicates()
            dropDeletedFromPlaylists()
            runAutoBackupIfDue()
            await sync.start()
            await refreshSyncedPlaylists()
            await refreshNewReleases()
            await scrobbler.flush()
        }
    }

    @ObservationIgnored private var debugDone = false
    /// Copies en double (même titre, durée à 4 s près, artiste identique ou complété : « SEGA » / « SEGA 庄司 英徳 »)
    /// qu'aucune playlist n'utilise plus, par exemple après un doublon retiré sur un autre appareil : supprimées.
    private func removeUnusedDuplicates() {
        let used = Set(playlists.all.flatMap { $0.entries.map(\.id) })
        func art(_ a: String) -> String { a.lowercased().trimmingCharacters(in: .whitespaces) }
        func sameArtist(_ a: String, _ b: String) -> Bool {
            let (x, y) = (art(a), art(b)); let (s, l) = x.count <= y.count ? (x, y) : (y, x)
            return !s.isEmpty && (s == l || l.hasPrefix(s + " ") || l.hasPrefix(s + "/") || l.hasPrefix(s + ","))
        }
        var drop = Set<String>()
        let byTitle = Dictionary(grouping: library.tracks) { TextTools.norm($0.title) }
        for group in byTitle.values where group.count > 1 {
            for t in group where !used.contains(t.id) && !drop.contains(t.id) {
                if group.contains(where: { $0.id != t.id && !drop.contains($0.id) && abs($0.durationSec - t.durationSec) <= 4 && sameArtist($0.artist, t.artist) }) {
                    drop.insert(t.id)
                }
            }
        }
        if !drop.isEmpty { library.delete(drop) }
    }

    private func runDebugCommandOnce() { if !debugDone { debugDone = true; runDebugCommand() } }

    func say(_ text: String) {
        toast = text
        Task { try? await Task.sleep(nanoseconds: 3_000_000_000); if toast == text { toast = nil } }
    }

    private var changeTask: Task<Void, Never>?

    /// Une donnée a changé : sauvegarde du jour et synchronisation, un peu plus tard (regroupées).
    private func dataChanged() {
        refreshSiriNames()
        changeTask?.cancel()
        changeTask = Task {
            try? await Task.sleep(nanoseconds: 8_000_000_000)
            guard !Task.isCancelled else { return }
            await sync.syncAllSoon(reason: "modification")
        }
    }

    // MARK: - Écoutes

    func recordListen(_ song: Song) {
        let local = library.track(for: song).map(library.display)
        var e = PlaylistEntry(song)
        if let local { e.title = local.title; e.artist = local.artist; if e.durationSec == 0 { e.durationSec = local.durationSec } }
        history.record(e)
        Task { await scrobbler.onListen(title: e.title, artist: e.artist, album: local?.album ?? song.album ?? "", durationSec: e.durationSec) }
    }

    // MARK: - Bibliothèque

    func isDownloaded(_ id: String) -> Bool { library.contains(id) }

    func localTrack(for song: Song) -> LocalTrack? { library.track(for: song).map(library.display) }
    func isDownloaded(_ song: Song) -> Bool { library.track(for: song) != nil }

    /// Fichiers déposés à la main dans le dossier MeloDyx (app Fichiers, AirDrop, ordinateur…) : ajoutés.
    func scanLibrary() async {
        for url in library.unknownFiles() {
            let ext = url.pathExtension.lowercased()
            let info = await Tagger.read(url)
            let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int64) ?? 0
            let id = Song.localPrefix + Covers.key(url.lastPathComponent)
            let t = LocalTrack(id: id, fileName: url.lastPathComponent, title: info.title, artist: info.artist, album: info.album,
                               year: info.year, durationSec: info.duration, sizeBytes: size, bitrateKbps: ext == "flac" ? 1000 : info.bitrate)
            library.add(t)
        }
        for t in library.missingFiles() { library.forget(t.id) }
    }

    /// Un morceau téléchargé remplace une copie « locale » du même titre (même nom, même artiste).
    func relinkLocalCopies(of t: LocalTrack) {
        let key = TextTools.norm(t.title) + "|" + TextTools.norm(t.artist)
        for old in library.tracks where old.id.hasPrefix(Song.localPrefix) && TextTools.norm(old.title) + "|" + TextTools.norm(old.artist) == key {
            playlists.relink(old.id, to: t.id)
            history.relink(old.id, to: t.id)
            player.relink(old.id, to: t.id)
        }
    }

    /// Morceaux supprimés ces 8 derniers jours (ici ou sur un autre appareil) : transmis à la synchronisation.
    @ObservationIgnored private(set) lazy var deletedTracks: [DeletedTrack] = {
        let d = try? Data(contentsOf: dataFolder.appendingPathComponent("morceaux-supprimes.json"))
        return DeletedTrack.merge(d.flatMap { try? JSONDecoder().decode([DeletedTrack].self, from: $0) } ?? [], [])
    }()

    private func saveDeleted() {
        deletedIndexCache = nil
        if let d = try? JSONEncoder().encode(deletedTracks) { try? d.write(to: dataFolder.appendingPathComponent("morceaux-supprimes.json"), options: .atomic) }
    }

    /// Les morceaux supprimés rangés pour une recherche immédiate (refait à chaque changement de la liste).
    @ObservationIgnored private var deletedIndexCache: DeletedIndex?
    private var deletedIndex: DeletedIndex {
        if let c = deletedIndexCache { return c }
        let i = DeletedIndex(deletedTracks)
        deletedIndexCache = i
        return i
    }

    /// Supprimé ces derniers jours (ici ou ailleurs) : pas de retéléchargement ni de réception automatiques.
    /// (Avant, chaque appel comparait le titre à toute la liste : 4 s de blocage par synchronisation.)
    func wasDeleted(id: String, title: String, artist: String, dur: Int, added: Millis = 0) -> Bool {
        deletedIndex.covers(id: id, title: title, artist: artist, dur: dur, added: added)
    }

    /// Supprime des morceaux de l'appareil, et des autres appareils à la prochaine synchronisation.
    /// Playlists (pas intelligentes) qui contiennent ce titre, sous cet identifiant ou celui du même fichier.
    func playlistNames(containing song: Song) -> [String] {
        let id = song.id
        return playlists.all.filter { !$0.isSmart && !$0.isFavorites && $0.deletedAt == 0 && $0.entries.contains { $0.id == id } }.map(\.name)
    }

    /// Titres supprimés (ici ou sur un autre appareil) qui traînent encore dans des playlists : retirés, sinon ils
    /// restent « à télécharger » pour toujours, puis sont retéléchargés en double au bout de 8 jours (souvent un doublon
    /// effacé alors que l'autre version est dans la même playlist). Le retrait est synchronisé.
    func dropDeletedFromPlaylists() {
        var dead: [String: Millis] = [:]
        for d in deletedTracks { dead[d.id] = max(dead[d.id] ?? 0, d.at) }
        guard !dead.isEmpty else { return }
        let have = library.ids
        let kept = library.tracks.map(library.display)
        downloads.forget(deletedAt: dead)
        for p in playlists.all where !p.isSmart && p.deletedAt == 0 {
            // Remis à la main après la suppression (ajouté plus tard) : c'est un choix, il reste
            let gone = p.entries.filter { e in dead[e.id].map { e.addedAt <= $0 } == true && !have.contains(e.id) }
            guard !gone.isEmpty else { continue }
            // Doublon supprimé dont l'autre copie est gardée : la playlist pointe vers la copie au lieu de perdre le
            // titre (avant la 1.4.3, il était retiré de toutes les playlists où la copie gardée n'était pas déjà)
            var swaps: [String: PlaylistEntry] = [:]
            for e in gone {
                if let t = kept.first(where: { $0.id != e.id && Self.sameSong($0, e) }) {
                    swaps[e.id] = PlaylistEntry(id: t.id, title: t.title, artist: t.artist, durationSec: t.durationSec, thumbnailUrl: t.thumbnailUrl ?? e.thumbnailUrl)
                }
            }
            playlists.swap(p.id, swaps)
            let ids = Set(gone.map(\.id)).subtracting(swaps.keys)
            if !ids.isEmpty { playlists.remove(p.id, ids: ids) }
        }
    }

    /// Même morceau : titre identique, artiste identique ou qui commence pareil (« X feat. Y »), durée à 4 s près.
    static func sameSong(_ t: LocalTrack, _ e: PlaylistEntry) -> Bool {
        guard TextTools.norm(t.title) == TextTools.norm(e.title) else { return false }
        let (x, y) = (TextTools.norm(t.artist), TextTools.norm(e.artist))
        let (s, l) = x.count <= y.count ? (x, y) : (y, x)
        guard !s.isEmpty, s == l || l.hasPrefix(s + " ") else { return false }
        return e.durationSec == 0 || t.durationSec == 0 || abs(t.durationSec - e.durationSec) <= 4
    }

    func deleteTracks(_ ids: Set<String>) {
        let remaining = library.tracks.filter { !ids.contains($0.id) }.map(library.display)
        let gone = library.tracks.filter { ids.contains($0.id) && !$0.id.hasPrefix(Song.localPrefix) }.map { t in
            let d = library.display(t)
            var g = DeletedTrack(id: t.id, title: d.title, artist: d.artist, dur: t.durationSec)
            // Doublon retiré (le même son reste) : la suppression ne vaut que pour cet identifiant, sinon elle
            // effacerait aussi la copie gardée, ici et sur les autres appareils
            if remaining.contains(where: { g.covers(id: "", title: $0.title, artist: $0.artist, dur: $0.durationSec, added: 0) }) { g.title = ""; g.artist = "" }
            return g
        }
        deletedTracks = DeletedTrack.merge(deletedTracks, gone)
        saveDeleted()
        library.delete(ids)
        dropDeletedFromPlaylists()
        say(ids.count == 1 ? "Morceau supprimé" : "\(ids.count) morceaux supprimés")
    }

    func playlistMosaic(_ id: String, maxPixel: Int = Covers.large) async -> UIImage? {
        guard let p = playlists.playlist(id), let first = p.entries.first else { return nil }
        return await covers.image(for: first.song, local: library.track(first.id), maxPixel: maxPixel)
    }

    /// Morceaux d'une playlist intelligente ou automatique.
    func smartTracks(_ rules: SmartRules) -> [LocalTrack] {
        SmartPlaylists.evaluate(rules, tracks: library.displayTracks, stat: { self.history.stat($0.id) },
                                isFavorite: { self.playlists.isFavorite($0.id) })
    }

    func autoPlaylist(_ id: String) -> [Song] {
        switch id {
        case SmartPlaylists.autoRecent: return history.recent(SmartPlaylists.autoSize).map(\.entry.song)
        case SmartPlaylists.autoTop: return history.top(SmartPlaylists.autoSize).map(\.entry.song)
        default: return library.displayTracks.sorted { $0.addedAt > $1.addedAt }.prefix(SmartPlaylists.autoSize).map(\.song)
        }
    }

    // MARK: - Imports

    /// Lien collé ou partagé : YouTube (titre, playlist, album, artiste), Spotify, Deezer, Apple Music.
    func open(link: String) async {
        if let l = InnerTube.parseLink(link) {
            switch l {
            case .video(let id):
                if let s = try? await InnerTube.shared.song(id) { player.play([s]); showPlayer = true }
                else { say("Titre introuvable") }
            case .playlist(let id): route = .playlist(id)
            case .album(let id): route = .album(id)
            case .artist(let id): route = .artist(id)
            }
            return
        }
        if PlaylistImport.source(of: link) != nil {
            await importLink(link)
            return
        }
        route = .search(link)
    }

    func importLink(_ link: String, download: Bool = true) async {
        importProgress = ImportProgress(title: "Lecture du lien…", done: 0, total: 0)
        do {
            let imported = try await PlaylistImport.fromLink(link)
            await importSongs(imported, sourceKey: link, download: download)
        } catch {
            importProgress = nil
            say(error.localizedDescription)
        }
    }

    /// Retrouve chaque titre sur YouTube Music, enregistre la playlist, garde les introuvables.
    func importSongs(_ imported: ImportedPlaylist, sourceKey: String?, download: Bool, name: String? = nil) async {
        let title = name ?? (imported.name.isEmpty ? "Import" : imported.name)
        let total = imported.songs.count
        importProgress = ImportProgress(title: title, done: 0, total: total)
        let matches = await PlaylistImport.match(imported.songs) { n in
            Task { @MainActor in self.importProgress?.done = n }
        }
        let found = matches.compactMap(\.song)
        if found.count == 1 && total == 1 && imported.name.isEmpty {
            player.play(found)
        } else if !found.isEmpty {
            let (p, added) = playlists.saveImported(name: title, sourceKey: sourceKey, songs: found, autoDownload: download)
            if download { downloads.enqueue(found, playlistID: p.id) }
            say("« \(p.name) » : \(added) titre(s) ajouté(s)")
        }
        recordMissing(sourceKey: sourceKey, collection: title, missing: matches.filter { $0.song == nil }.map(\.ref),
                      found: matches.filter { $0.song != nil }.map(\.ref))
        if imported.truncated { say("Spotify ne montre que les 100 premiers titres sans compte.") }
        importProgress = nil
    }

    /// Playlist YouTube : enregistrée (et synchronisée avec sa source).
    func saveYouTubePlaylist(_ page: OnlinePage, id: String, download: Bool) {
        let key = "yt:" + (page.playlistId ?? id)
        let (p, _) = playlists.saveImported(name: page.title, sourceKey: key, songs: page.songs, autoDownload: download)
        if download { downloads.enqueue(page.songs, playlistID: p.id) }
        say("« \(p.name) » enregistrée")
    }

    /// Playlists synchronisées avec leur source : les nouveaux titres arrivent (toutes les 12 h).
    func refreshSyncedPlaylists(force: Bool = false) async {
        for p in playlists.all where p.autoSync && p.canSync && !p.isSmart {
            guard force || nowMillis() - p.lastSync > 12 * 3_600_000, let key = p.sourceKey else { continue }
            var songs: [Song] = []
            if key.hasPrefix("yt:") {
                songs = (try? await InnerTube.shared.playlist(String(key.dropFirst(3))))?.songs ?? []
            } else if PlaylistImport.source(of: key) != nil, let imported = try? await PlaylistImport.fromLink(key) {
                let known = Set(p.entries.map { TextTools.norm($0.title) })
                let fresh = imported.songs.filter { !known.contains(TextTools.norm($0.title)) }
                songs = await PlaylistImport.match(fresh).compactMap(\.song)
            }
            guard !songs.isEmpty else { continue }
            let (q, added) = playlists.saveImported(name: p.name, sourceKey: key, songs: songs)
            if added > 0 && q.autoDownload { downloads.enqueue(Array(q.entries.suffix(added).map(\.song)), playlistID: q.id) }
        }
    }

    func recordMissing(sourceKey: String?, collection: String, missing new: [SongRef], found: [SongRef]) {
        func key(_ t: String, _ a: String) -> String { (sourceKey ?? "") + "|" + TextTools.norm(t) + "|" + TextTools.norm(a) }
        let foundKeys = Set(found.map { key($0.title, $0.artist) })
        var list = missing.filter { !foundKeys.contains($0.key) }
        let known = Set(list.map(\.key))
        for r in new where !known.contains(key(r.title, r.artist)) {
            list.insert(MissingTrack(key: key(r.title, r.artist), title: r.title, artist: r.artist, sourceKey: sourceKey,
                                     collection: collection, addedAt: Date()), at: 0)
        }
        saveMissing(list)
    }

    func resolveMissing(_ m: MissingTrack, with song: Song) {
        if let key = m.sourceKey, let p = playlists.all.first(where: { $0.sourceKey == key }) {
            playlists.add(p.id, [PlaylistEntry(song)])
            downloads.enqueue([song], playlistID: p.id)
        } else {
            downloads.enqueue([song])
        }
        saveMissing(missing.filter { $0.key != m.key })
    }

    func dismissMissing(_ m: MissingTrack?) { saveMissing(m.map { x in missing.filter { $0.key != x.key } } ?? []) }

    private func saveMissing(_ list: [MissingTrack]) {
        missing = list
        if let d = try? JSONEncoder().encode(list) { try? d.write(to: dataFolder.appendingPathComponent("not_found.json"), options: .atomic) }
    }

    // MARK: - Nouveautés

    func refreshNewReleases() async {
        let file = dataFolder.appendingPathComponent("new_releases.json")
        if let d = try? Data(contentsOf: file), let cached = try? JSONDecoder().decode([NewRelease].self, from: d) { newReleases = cached }
        let age = (try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate).map { Date().timeIntervalSince($0) } ?? .infinity
        guard age > 12 * 3600 else { return }
        var artists: [String] = []
        for s in history.top(200) {
            let a = TextTools.mainArtist(s.entry.artist)
            if !a.isEmpty && !artists.contains(a) { artists.append(a) }
        }
        guard !artists.isEmpty, let fresh = await NewReleases.fetch(artists: artists) else { return }
        let owned = Set(library.tracks.map { TextTools.norm(TextTools.mainArtist($0.artist)) + "|" + TextTools.norm($0.album) })
        newReleases = fresh.filter { !owned.contains(TextTools.norm(TextTools.mainArtist($0.artist)) + "|" + TextTools.norm($0.title)) }
        if let d = try? JSONEncoder().encode(newReleases) { try? d.write(to: file, options: .atomic) }
    }

    // MARK: - Sauvegardes

    /// Tout ce qui se sauvegarde (même format que MeloDyx Android).
    func exportBackup(withCovers: Bool = true) -> BackupData {
        var b = BackupData()
        b.device = settings.device
        b.prefs = settings.exportJSON()
        b.playlists = playlists.all + playlists.trash
        b.tombstones = playlists.tombstones
        b.stats = Array(history.stats.values)
        b.listens = history.listens
        b.edits = library.edits
        b.downloads = library.tracks.compactMap { t in t.youtubeID.map { ($0, t.fileName) } }
        b.deletedTracks = deletedTracks
        if withCovers {
            // Seulement les pochettes qui existent (avant : une lecture ratée du disque par morceau, 2 500 à chaque sauvegarde)
            for p in b.playlists where covers.hasCustomPlaylist(p.id) { if let d = try? Data(contentsOf: covers.playlistCoverURL(p.id)) { b.playlistCovers[p.id] = d } }
            for t in library.tracks where covers.hasCustomTrack(t.fileName) { if let d = try? Data(contentsOf: covers.trackCoverURL(t.fileName)) { b.trackCovers[t.fileName] = d } }
        }
        return b
    }

    /// Restaure une sauvegarde (d'un iPhone ou d'Android). `merge` : rien n'est remplacé, tout est réuni.
    func importBackup(_ b: BackupData, merge: Bool) {
        if merge {
            applyMerged(BackupData.merged(exportBackup(withCovers: false), b))
        } else {
            settings.importJSON(b.prefs)
            playlists.importReplacing(PlaylistCodec.encode(b.playlists))
            history.merge(stats: b.stats, listens: b.listens)
            library.replaceEdits(library.edits.merging(b.edits) { _, new in new })
        }
        for (id, d) in b.playlistCovers where !FileManager.default.fileExists(atPath: covers.playlistCoverURL(id).path) {
            covers.setPlaylistCover(id, UIImage(data: d))
        }
        for (name, d) in b.trackCovers where !FileManager.default.fileExists(atPath: covers.trackCoverURL(name).path) {
            covers.setTrackCover(name, UIImage(data: d))
        }
        // Liens YouTube des fichiers : chaque fichier est retrouvé par son nom
        for (id, name) in b.downloads {
            if let t = library.tracks.first(where: { $0.fileName == name }), t.id != id, t.id.hasPrefix(Song.localPrefix) {
                library.forget(t.id)
                var n = t; n.id = id
                library.add(n)
                playlists.relink(t.id, to: id)
                history.relink(t.id, to: id)
            }
        }
    }

    /// Résultat d'une fusion (synchronisation ou import fusionné).
    func applyMerged(_ m: BackupData) {
        playlists.replaceAll(m.playlists, tombstones: m.tombstones)
        history.merge(stats: m.stats, listens: m.listens)
        library.replaceEdits(m.edits)
        // Morceaux supprimés sur un autre appareil : supprimés ici aussi (s'ils étaient là avant)
        deletedTracks = DeletedTrack.merge(deletedTracks, m.deletedTracks)
        saveDeleted()
        let gone = Set(library.tracks.filter { t in wasDeleted(id: t.id, title: t.title, artist: t.artist, dur: t.durationSec, added: t.addedAt) }.map(\.id))
        if !gone.isEmpty { library.delete(gone) }
        dropDeletedFromPlaylists()
    }

    /// Sauvegarde du jour dans « Sauvegardes » (visible dans l'app Fichiers), les 7 dernières gardées,
    /// puis envoi à DomoTech sur l'ordinateur pour les statistiques.
    /// L'encodage (1 Mo de JSON) et l'écriture se font hors du fil principal ; la tâche rendue permet d'attendre la fin
    /// (réveil en arrière-plan).
    @discardableResult
    func runAutoBackupIfDue(force: Bool = false) -> Task<Void, Never>? {
        guard settings.autoBackup || force, !backupRunning else { return nil }
        let name = DomoTechClient.fileName(device: DeviceWord.name)
        let folder = backupFolder
        let target = folder.appendingPathComponent(name)
        let doneToday = FileManager.default.fileExists(atPath: target.path)
        guard force || !doneToday || (settings.lastAutoBackup.map { Date().timeIntervalSince($0) > 3 * 3600 } ?? true) else { return nil }
        backupRunning = true
        let backup = UncheckedBox(exportBackup())
        return Task {
            defer { backupRunning = false }
            let data: Data? = await Task.detached(priority: .utility) {
                guard let data = try? backup.value.data(), (try? data.write(to: target, options: .atomic)) != nil else { return nil }
                let old = ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? [])
                    .filter { $0.lastPathComponent.hasPrefix("MeloDyx-") && $0.pathExtension == "json" }
                    .sorted { $0.lastPathComponent > $1.lastPathComponent }
                for f in old.dropFirst(7) { try? FileManager.default.removeItem(at: f) }
                return data
            }.value
            guard let data else { return }
            settings.lastAutoBackup = Date()
            if settings.sendToDomoTech { Task { await domotech.sendAll(data: data, name: name) } }
        }
    }
    @ObservationIgnored private var backupRunning = false
}

/// Pour passer à une tâche de fond une valeur qui n'y sera que lue (sauvegarde déjà construite).
struct UncheckedBox<T>: @unchecked Sendable { let value: T; init(_ v: T) { value = v } }

#if DEBUG
/// Guetteur de blocages (versions de test, -meloGuet) : le fil principal est sondé toutes les 50 ms et chaque
/// réponse de plus de 100 ms est notée « MELOTEST blocage … ms ».
enum HangWatch {
    static func start() {
        let q = DispatchQueue(label: "guet")
        func ping() {
            let sent = Date()
            DispatchQueue.main.async {
                let d = Date().timeIntervalSince(sent)
                if d > 0.1 { print(String(format: "MELOTEST blocage %.0f ms", d * 1000)); fflush(stdout) }
                q.asyncAfter(deadline: .now() + 0.05) { ping() }
            }
        }
        q.async { ping() }
    }
}
#endif
