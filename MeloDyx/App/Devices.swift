import Foundation
import MeloKit
import Observation
import UIKit

/// Synchronisation avec mes autres appareils (MeloDyx sur Android, Mac, Linux, Windows, un autre iPhone).
@MainActor
@Observable
final class SyncCoordinator {

    enum PeerState: Equatable { case unknown, syncing(String), ok(Date), failed(String) }

    private(set) var peers: [Peer] = []
    private(set) var states: [String: PeerState] = [:]
    /// Clé du QR code affiché (jumelage en attente).
    private(set) var pairingKey: Data?
    private(set) var log: [String] = []
    private(set) var serverRunning = false

    unowned let app: AppModel
    @ObservationIgnored private var service: SyncService!
    @ObservationIgnored private let host: Host
    @ObservationIgnored private let discovery = SyncDiscovery()
    @ObservationIgnored private var running: Task<Void, Never>?
    /// Demandée pendant une synchronisation : refaite juste après, sinon ce changement attendait la prochaine ouverture.
    @ObservationIgnored private var again = false
    /// Fichier des appareils présent mais pas encore lisible (appareil jamais déverrouillé) : pas écrasé, relu plus tard.
    @ObservationIgnored private var peersLocked = false
    private let file: URL
    /// Morceaux passés par les transferts d'arrière-plan depuis le lancement.
    var transferred = 0
    var receivedInBackground = 0

    init(app: AppModel) {
        self.app = app
        file = app.dataFolder.appendingPathComponent("peers.json")
        host = Host()
        host.coordinator = self
        // L'iPhone ne lit ni l'Opus ni le WebM : il demande des M4A (l'ordinateur convertit au besoin)
        service = SyncService(host: host, playable: ["m4a", "mp4", "aac", "mp3", "flac", "wav"])
        // Morceaux confiés à iOS : ils finissent de passer écran verrouillé ou appli fermée
        let bg = BackgroundTransfers.shared
        service.transfers = bg
        let h = host
        bg.receive = { info, file in await h.syncReceive(info, file: file) }
        bg.onFinish = { [weak self] received in
            Task { @MainActor in
                guard let self else { return }
                self.transferred += 1
                if received { self.receivedInBackground += 1 }
            }
        }
        bg.onReturn = { [weak self] n in self?.app.say("\(n) morceau\(n > 1 ? "x reçus" : " reçu") pendant ton absence") }
        discovery.onChange = { [weak self] found in Task { @MainActor in self?.found(found) } }
        loadPeers()
    }

    private func loadPeers() {
        let (data, locked) = Storage.loadData(file)
        peersLocked = locked
        guard let data else { return }
        // Illisible : gardé de côté plutôt qu'écrasé par une liste vide
        if let list = try? JSONDecoder().decode([Peer].self, from: data) { peers = list } else { Storage.keepAside(file) }
    }

    func reloadIfNeeded() { if peersLocked { loadPeers() } }

    /// Serveur (pour que les autres appareils me joignent) et recherche des appareils jumelés.
    func start() async {
        // iOS coupe le serveur quand l'appli passe en arrière-plan : il est relancé à chaque retour
        service.stopServer()
        do { try await service.startServer(port: SyncProtocol.iPhonePort); serverRunning = true } catch { note("Serveur de synchronisation : \(error.localizedDescription)") }
        discovery.start()
        await syncAllSoon(reason: "ouverture")
    }

    /// Arrière-plan (musique en cours) : plus de recherche Bonjour en continu, qui réveille le Wi-Fi pour rien ;
    /// le serveur reste joignable par les appareils qui connaissent déjà l'adresse. Relancé par [start].
    func enterBackground() {
        discovery.stop()
    }

    func stop() {
        service.stopServer()
        serverRunning = false
        discovery.stop()
    }

    var port: UInt16 { service.port }

    // MARK: - Jumelage

    /// Lien affiché en QR code pour qu'un autre appareil se jumelle avec celui-ci.
    func beginPairing() -> String? {
        guard let ip = LocalAddress.wifiIPv4(), service.port != 0 else { return nil }
        let key = SyncProtocol.newKey()
        pairingKey = key
        return Peer.pairingLink(me: app.settings.device, host: ProcessInfo.processInfo.hostName, ip: ip, port: Int(service.port), key: key)
    }

    func endPairing() { pairingKey = nil }

    /// QR code d'un autre appareil scanné (ou lien collé).
    func pair(link: String) async -> String? {
        guard let p = Peer.fromPairingLink(link) else { return "Ce n'est pas un QR code de jumelage MeloDyx." }
        do {
            let paired = try await service.pair(with: p)
            add(paired)
            Task { await syncNow(paired) }
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    func add(_ p: Peer) {
        var p = p
        if let old = peers.first(where: { $0.id == p.id }) {
            p.lastSync = old.lastSync; p.sendTracks = old.sendTracks; p.receiveTracks = old.receiveTracks
            if p.ip == nil { p.ip = old.ip }
            if p.port == nil { p.port = old.port }
        }
        // Déjà vu sur le Wi-Fi avant le jumelage : son adresse est connue
        if let f = seen[p.id] {
            if p.ip == nil { p.ip = f.host }
            if p.port == nil { p.port = f.port }
        }
        peers.removeAll { $0.id == p.id }
        peers.append(p)
        if pairingKey != nil { pairingKey = nil }
        persist()
    }

    /// Une synchronisation reçue d'un autre appareil compte comme réussie.
    func markSynced(_ i: Int) {
        peers[i].lastSync = Date()
        states[peers[i].id] = .ok(Date())
        persist()
    }

    /// Titres que YouTube refuse à l'iPhone : demandés aux autres appareils (ordinateur, Android),
    /// qui les téléchargent ; ils arrivent à la synchronisation suivante.
    func askPeers(_ songs: [Song]) async -> Bool {
        // Une seule demande par titre : pas de boucle si l'autre ne peut pas l'envoyer
        let fresh = songs.filter { !askedIDs.contains($0.id) }
        guard !fresh.isEmpty else { return false }
        askedIDs.formUnion(fresh.map(\.id))
        let songs = fresh
        var asked = false
        for p in peers where p.receive {
            if (try? await service.requestDownloads(songs, from: p)) != nil { asked = true }
        }
        // Personne n'a répondu : on pourra redemander plus tard
        if !asked { askedIDs.subtract(fresh.map(\.id)) }
        if asked { Task { try? await Task.sleep(nanoseconds: 90_000_000_000); await syncAllSoon(reason: "titres demandés") } }
        return asked
    }

    @ObservationIgnored private var askedIDs = Set<String>()

    /// Ordinateurs jumelés (ce sont eux qui téléchargent pour l'iPhone) ; s'il n'y en a pas, les autres appareils.
    var downloaders: [Peer] {
        let all = peers.filter(\.receive)
        let computers = all.filter { ["macos", "windows", "linux"].contains($0.platform.lowercased()) }
        return computers.isEmpty ? all : computers
    }

    @ObservationIgnored private var lastAsk: [String: Date] = [:]

    /// L'ordinateur qui s'occupe de la liste « À télécharger », et quand il l'a acceptée pour la dernière fois.
    @ObservationIgnored private var assigned: (id: String, at: Date)?
    /// Sans nouvelles de lui depuis ce délai, un autre ordinateur reprend la liste.
    private static let handOver: TimeInterval = 30 * 60

    /// La liste « À télécharger » est confiée à UN ordinateur joignable (le même tant qu'il répond) : il télécharge,
    /// puis envoie les fichiers à l'iPhone. Avant la 1.4.3 elle partait à chaque ordinateur tour à tour : le Mac et
    /// l'autre PC téléchargeaient les mêmes morceaux et la mention « demandé à … » alternait.
    func askComputers(force: Bool = false) async {
        let list = downloaders.sorted { a, _ in a.id == assigned?.id }
        for p in list where await ask(p, force: force) { return }
    }

    @discardableResult
    private func ask(_ p: Peer, force: Bool) async -> Bool {
        guard app.settings.sync.source != .internet else { return false }
        let songs = app.downloads.forComputers
        guard !songs.isEmpty else { return false }
        if let a = assigned, a.id != p.id, Date().timeIntervalSince(a.at) < Self.handOver,
           downloaders.contains(where: { $0.id == a.id }) { return false }
        if !force, let t = lastAsk[p.id], Date().timeIntervalSince(t) < 60 { return assigned?.id == p.id }
        lastAsk[p.id] = Date()
        do {
            try await service.requestDownloads(songs, from: p)
            assigned = (p.id, Date())
            app.downloads.markRequested(songs.map(\.id), by: p.name)
            note("\(songs.count) titre(s) demandé(s) à \(p.name)")
            return true
        } catch {
            if assigned?.id == p.id { assigned = nil }
            note("Demande à \(p.name) : \(error.localizedDescription)")
            return false
        }
    }

    /// Échange des morceaux avec un appareil : lui envoyer les miens, recevoir les siens.
    func setExchange(_ id: String, send: Bool, receive: Bool) {
        guard let i = peers.firstIndex(where: { $0.id == id }) else { return }
        peers[i].send = send
        peers[i].receive = receive
        persist()
    }

    func forget(_ p: Peer) { peers.removeAll { $0.id == p.id }; states[p.id] = nil; persist() }

    func touch(_ id: String, ip: String? = nil, port: Int? = nil) {
        guard let i = peers.firstIndex(where: { $0.id == id }) else { return }
        let old = peers[i]
        var p = old
        p.lastSeen = Date()
        // L'appareil vient de m'appeler : je retiens son adresse actuelle pour pouvoir l'appeler à mon tour
        if let ip, !ip.isEmpty { p.ip = ip }
        if let port { p.port = port }
        // Appelé à chaque morceau échangé : enregistré si l'adresse change, sinon une fois par minute au plus
        guard p.ip != old.ip || p.port != old.port || Date().timeIntervalSince(old.lastSeen ?? .distantPast) > 60 else { return }
        peers[i] = p
        persist()
    }

    /// Appareils vus sur le Wi-Fi, jumelés ou pas encore.
    private var seen: [String: SyncDiscovery.Found] = [:]

    private func found(_ list: [SyncDiscovery.Found]) {
        var changed = false
        for f in list {
            seen[f.id] = f
            guard let i = peers.firstIndex(where: { $0.id == f.id }) else { continue }
            if peers[i].ip != f.host || peers[i].port != f.port {
                peers[i].ip = f.host; peers[i].port = f.port; changed = true
            }
        }
        if changed { persist(); Task { await syncAllSoon(reason: "appareil trouvé") } }
        // Un ordinateur sur le même Wi-Fi : il reçoit la liste « À télécharger »
        else if list.contains(where: { f in downloaders.contains { $0.id == f.id } }) && !app.downloads.forComputers.isEmpty {
            Task { await askComputers() }
        }
    }

    // MARK: - Synchronisation

    /// Lance une synchronisation sans l'attendre.
    func syncAllSoon(reason: String) async {
        guard app.settings.sync.enabled, app.storesReady else { return }
        guard running == nil else { again = true; return }
        running = Task {
            repeat {
                again = false
                for p in peers where !Task.isCancelled { await syncNow(p) }
            } while again && !Task.isCancelled
            running = nil
        }
    }

    /// Synchronise et attend la fin (réveils en arrière-plan, nuit) : sans attendre, iOS rendormait l'appli aussitôt et rien
    /// n'était échangé. Arrêtée proprement si iOS reprend la main.
    func syncAll(reason: String) async {
        await syncAllSoon(reason: reason)
        guard let task = running else { return }
        await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
    }

    @ObservationIgnored private var runs: [String: Int] = [:]

    /// « adresse:port » de mes appareils jumelés, telles que connues maintenant.
    private var currentAddresses: Set<String> {
        Set(peers.flatMap { service.addresses($0) }.compactMap { URL(string: $0) }.compactMap { u in u.host.map { "\($0):\(u.port ?? 80)" } })
    }

    func syncNow(_ p: Peer) async {
        if case .syncing = states[p.id] {
            // « Tout télécharger » pendant une synchronisation : on attend son tour au lieu de ne rien faire
            guard forceAll else { return }
            for _ in 0..<600 {
                guard case .syncing = states[p.id] else { break }
                try? await Task.sleep(nanoseconds: 200_000_000)
            }
            if case .syncing = states[p.id] { return }
        }
        guard app.storesReady else { return }
        // Réglages et adresse d'aujourd'hui, pas ceux du moment où la synchronisation a été demandée
        guard let p = peers.first(where: { $0.id == p.id }) else { return }
        let run = (runs[p.id] ?? 0) + 1
        runs[p.id] = run
        states[p.id] = .syncing("Connexion…")
        await BackgroundTransfers.shared.cancelStale(current: currentAddresses)
        // D'abord la liste « À télécharger » : l'ordinateur s'y met pendant l'échange
        if downloaders.contains(where: { $0.id == p.id }) { await ask(p, force: false) }
        do {
            let r = try await service.sync(with: p) { line in
                // Arrivé après la fin : ignoré, sinon l'appareil restait « en cours » et ne se synchronisait plus
                Task { @MainActor in if self.runs[p.id] == run, case .syncing = self.states[p.id] { self.states[p.id] = .syncing(line) } }
            }
            states[p.id] = .ok(Date())
            if let i = peers.firstIndex(where: { $0.id == p.id }) { peers[i].lastSync = Date(); persist() }
            await checkAlert(p)
            if r.received > 0 { app.say("\(r.received) morceau(x) reçu(s) de \(p.name)") }
            if r.queued > 0 { app.say("\(r.queued) morceau(x) en transfert avec \(p.name) : ça continue même écran verrouillé") }
            // Ce qui manque encore (pas sur l'autre appareil) : par internet si c'est permis
            // (sauf ce qui arrive déjà par le Wi-Fi)
            if app.settings.sync.source == .both {
                let busy = await BackgroundTransfers.shared.pending()
                app.downloads.enqueue(missingFromPlaylists().filter { !busy.contains($0.id) }, automatic: true)
            }
        } catch {
            states[p.id] = Task.isCancelled || error is CancellationError ? .unknown : .failed(error.localizedDescription)
        }
    }

    /// Pendant « Tout télécharger » : on prend tous les morceaux des autres appareils, quel que soit le réglage.
    @ObservationIgnored var forceAll = false

    /// Tous les titres de mes playlists et favoris absents de l'iPhone (un son = un fichier : un titre déjà là
    /// sous un autre identifiant ne compte pas).
    func missingEverywhere() -> [Song] {
        let have = app.library.ids
        let songs = app.library.songIndex
        var out: [Song] = []
        var seen = Set<String>()
        for p in app.playlists.all where !p.isSmart {
            for e in p.entries where !have.contains(e.id) && !e.isLocalOnly && e.song.youtubeID != nil
                && !songs.has(title: e.song.title, artist: e.song.artist, dur: e.song.durationSec) && seen.insert(e.id).inserted {
                out.append(e.song)
            }
        }
        return out.filter { !app.wasDeleted(id: $0.id, title: $0.title, artist: $0.artist, dur: $0.durationSec) }
    }

    /// « Tout télécharger » : d'abord tous les morceaux de mes appareils par le Wi-Fi, puis internet pour le reste.
    func downloadAllMissing() async -> String {
        let source = app.settings.sync.source
        var parts: [String] = []
        if source != .internet && !peers.isEmpty {
            forceAll = true
            for p in peers where p.receive { await syncNow(p) }
            forceAll = false
            let n = await BackgroundTransfers.shared.pending().count
            if n > 0 { parts.append("\(n) arrivent de tes appareils par le Wi-Fi") }
        }
        await BackgroundTransfers.shared.cancelStale(current: currentAddresses)
        let busy = await BackgroundTransfers.shared.pending()
        // Ce qu'aucun appareil n'a : dans la liste « À télécharger » aussi en « Wi-Fi seulement » (l'ordinateur s'en
        // charge). Avant, ces titres n'y étaient jamais mis et rien ne se passait.
        let missing = missingEverywhere().filter { !busy.contains($0.id) }
        app.downloads.enqueue(missing)
        let ids = Set(missing.map(\.id))
        let n = app.downloads.jobs.count { ids.contains($0.id) }
        if n > 0 { parts.append("\(n) à télécharger" + (source == .wifi ? " par ton ordinateur" : "")) }
        return parts.isEmpty ? "Rien ne manque" : parts.joined(separator: ", ") + "."
    }

    /// Titres des playlists (non intelligentes) absents de l'appareil, pour les playlists à télécharger.
    func missingFromPlaylists() -> [Song] {
        let have = app.library.ids
        var out: [Song] = []
        var seen = Set<String>()
        for p in app.playlists.all where p.autoDownload && !p.isSmart {
            for e in p.entries where !have.contains(e.id) && !e.isLocalOnly && app.library.track(for: e.song) == nil && seen.insert(e.id).inserted { out.append(e.song) }
        }
        return out.filter { !app.refused(id: $0.id, title: $0.title, artist: $0.artist, dur: $0.durationSec) }
    }

    #if DEBUG
    func debugWanted(_ theirs: [TrackInfo]) async -> [TrackInfo] { await host.syncWanted(from: theirs) }
    #endif

    /// Problème signalé par l'appareil (ordinateur bloqué par YouTube…) : gardé pour l'écran Téléchargements, et
    /// notifié une fois ; la notification disparaît quand c'est réglé.
    var alerts: [String: SyncService.PeerAlert] = [:]

    func checkAlert(_ p: Peer) async {
        let (a, failures) = await service.alert(from: p)
        app.downloads.markFailed(failures, by: p.name)
        alerts[p.id] = a
        let id = "alerte-\(p.id)"
        guard let a else { Notifier.resolved(id: id); return }
        let title = a.code == "robot" ? "\(p.name) : YouTube bloque les téléchargements" : "\(p.name) ne peut pas télécharger"
        Notifier.problem(id: id, version: "\(a.code)-\(Int(a.since?.timeIntervalSince1970 ?? 0))", title: title, body: a.message)
        note("\(p.name) : \(a.message)")
    }

    func note(_ line: String) {
        let f = DateFormatter(); f.dateFormat = "dd/MM HH:mm"
        log.insert("\(f.string(from: Date()))  \(line)", at: 0)
        log = Array(log.prefix(50))
    }

    private func persist() {
        guard !peersLocked else { return }
        if let d = try? JSONEncoder().encode(peers) { try? d.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
    }

    // MARK: - Ce que le service demande (hors du fil principal)

    final class Host: SyncHost, @unchecked Sendable {
        weak var coordinator: SyncCoordinator?

        func syncMe() async -> DeviceInfo { await MainActor.run { coordinator?.app.settings.device ?? DeviceInfo(id: "", name: "", platform: "iOS") } }
        func syncPeers() async -> [Peer] { await MainActor.run { coordinator?.peers ?? [] } }
        func syncPairingKey() async -> Data? { await MainActor.run { coordinator?.pairingKey } }
        func syncDidPair(_ peer: Peer) async { await MainActor.run { coordinator?.add(peer) } }
        func syncTouch(_ peerID: String, ip: String?, port: Int?) async { await MainActor.run { coordinator?.touch(peerID, ip: ip, port: port) } }
        func syncExport() async -> BackupData { await MainActor.run { coordinator?.app.exportBackup(withCovers: false) ?? BackupData() } }
        func syncApply(_ merged: BackupData) async { await coordinator?.app.applyMerged(merged) }
        func syncLog(_ line: String) async { await MainActor.run { coordinator?.note(line) } }
        func syncReceived(from peerID: String) async {
            await MainActor.run {
                guard let c = coordinator, let i = c.peers.firstIndex(where: { $0.id == peerID }) else { return }
                c.markSynced(i)
            }
        }

        func syncManifest() async -> [TrackInfo] {
            await MainActor.run { coordinator?.app.library.tracks.map { TrackInfo($0) } ?? [] }
        }

        func syncFile(id: String, accept: [String]) async -> URL? {
            await MainActor.run {
                guard let app = coordinator?.app, let t = app.library.track(id) else { return nil }
                if !accept.isEmpty && !accept.contains(t.ext) { return nil }
                return app.library.url(of: t)
            }
        }

        func syncWanted(from theirs: [TrackInfo]) async -> [TrackInfo] {
            await MainActor.run {
                guard let app = coordinator?.app, app.storesReady else { return [] }
                let found = LostTracks.match(mine: app.library.tracks, theirs: theirs)
                if !found.isEmpty {
                    app.library.adopt(found)
                    for (old, t) in found { app.playlists.relink(old, to: t.id); app.player.relink(old, to: t.id) }
                    app.history.relink(found.mapValues(\.id))
                    app.downloads.prune()
                }
                guard app.settings.sync.source != .internet else { return [] }
                // Pas ce qu'on a supprimé (ici ou ailleurs) depuis que l'autre appareil l'a
                // Ni ceux déjà reçus une fois et reconnus comme une copie d'un morceau d'ici : ils repassaient en entier à chaque fois
                let theirs = theirs.filter { !app.refused(id: $0.id, title: $0.title, artist: $0.artist, dur: $0.dur, added: $0.added) && !app.isAlreadyHere($0.id) }
                var songs = app.library.songIndex
                var out = SyncWants.wanted(scope: coordinator?.forceAll == true ? .all : app.settings.sync.scope, mine: app.library.ids, songs: songs, theirs: theirs,
                                           playlists: app.playlists.all)
                // Toujours ceux de la liste « À télécharger » (même identifiant, ou même titre, artiste et durée)
                let queued = Set(app.downloads.jobs.map(\.id)), index = app.downloads.index
                let taken = Set(out.map(\.id))
                for t in out { songs.add(title: t.title, artist: t.artist, dur: t.dur, size: t.size, ext: t.ext) }
                for t in theirs where !taken.contains(t.id) && !app.library.ids.contains(t.id) && !songs.has(t)
                    && (queued.contains(t.id) || index.has(title: t.title, artist: t.artist, dur: t.dur)) {
                    out.append(t)
                    // Deux copies chez l'autre du titre attendu : une seule
                    songs.add(title: t.title, artist: t.artist, dur: t.dur, size: t.size, ext: t.ext)
                }
                return out
            }
        }

        func syncReceive(_ info: TrackInfo, file: URL) async -> Bool {
            await MainActor.run {
                guard let app = coordinator?.app, app.storesReady else { return false }
                guard !app.library.contains(info.id) else { return true }
                // Format illisible sur iPhone (Opus…) : refusé, l'iPhone le redemandera en M4A (l'autre appareil le convertit)
                guard Playable.canPlay(info.ext) || Playable.canPlay((info.name as NSString).pathExtension) else { return false }
                // Déjà là sous un autre identifiant (même titre, artiste et durée) : pas de copie
                if app.library.songIndex.has(info) {
                    if let t = app.library.tracks.first(where: { SongIndex(tracks: [$0]).has(info) }) { app.noteAlreadyHere([info.id: t.id]) }
                    app.downloads.prune()
                    return true
                }
                let size = (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? Int64) ?? 0
                guard size > 0 else { return false }
                // Le nom vient de l'autre appareil : jamais de dossier, ni de caractère interdit
                let ext = String(info.ext.filter { $0.isLetter || $0.isNumber }.prefix(5)).lowercased()
                var stem = String(((info.name.components(separatedBy: CharacterSet(charactersIn: "/\\")).last ?? "") as NSString).deletingPathExtension
                    .map { "\\/:*?\"<>|".contains($0) || $0.isNewline ? " " : $0 })
                stem = TextTools.fileStem(stem.trimmingCharacters(in: CharacterSet(charactersIn: ". ")))
                if stem.isEmpty { stem = String(info.id.filter { $0.isLetter || $0.isNumber || $0 == "-" }.prefix(40)) }
                if stem.isEmpty { stem = "morceau" }
                let given = ((info.name as NSString).pathExtension.isEmpty ? ext : String((info.name as NSString).pathExtension.filter { $0.isLetter || $0.isNumber }.prefix(5)).lowercased())
                // Déplacé (instantané) et ajouté dans la foulée : le fichier n'est jamais vu seul par le parcours du dossier, qui
                // l'aurait ajouté une deuxième fois
                let name = app.library.freeName(stem: stem, ext: given)
                do {
                    try FileManager.default.moveItem(at: file, to: app.library.musicFolder.appendingPathComponent(name))
                } catch { return false }
                app.library.add(info.localTrack(fileName: name, size: size), quiet: true)
                app.downloads.cancel(info.id)
                app.downloads.prune()
                return true
            }
        }
    }
}

/// Ordinateurs DomoTech jumelés : MeloDyx leur envoie ses statistiques d'écoute (sa sauvegarde du jour),
/// sans l'appli DomoTech sur l'iPhone.
@MainActor
@Observable
final class DomoTechCoordinator {
    private(set) var computers: [DomoTechComputer] = []
    private(set) var sending = false
    unowned let app: AppModel
    private let file: URL

    init(app: AppModel) {
        self.app = app
        file = app.dataFolder.appendingPathComponent("domotech.json")
        computers = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([DomoTechComputer].self, from: $0) } ?? []
    }

    /// QR code « Jumeler un téléphone » de DomoTech sur l'ordinateur.
    func pair(link: String) async -> String? {
        guard let c = DomoTechComputer.parse(link) else { return "Ce n'est pas un QR code DomoTech." }
        let client = DomoTechClient(c)
        defer { client.close() }
        do {
            _ = try await client.status()
        } catch {
            return error.localizedDescription
        }
        computers.removeAll { $0.fingerprint == c.fingerprint }
        computers.append(c)
        persist()
        app.runAutoBackupIfDue(force: true)
        return nil
    }

    func forget(_ c: DomoTechComputer) { computers.removeAll { $0.id == c.id }; persist() }

    func sendAll(data: Data, name: String) async {
        guard !computers.isEmpty, !sending else { return }
        sending = true
        defer { sending = false }
        for c in computers {
            let client = DomoTechClient(c)
            defer { client.close() }
            var failure: String?
            do { try await client.send(data, name: name) } catch { failure = error.localizedDescription }
            // Retrouvé après l'attente : la liste a pu changer (ordinateur oublié entre-temps)
            guard let i = computers.firstIndex(where: { $0.id == c.id }) else { continue }
            if failure == nil { computers[i].lastSent = Date() }
            computers[i].lastError = failure
        }
        persist()
    }

    /// Envoi tout de suite (bouton).
    func sendNow() {
        app.runAutoBackupIfDue(force: true)
    }

    private func persist() {
        if let d = try? JSONEncoder().encode(computers) { try? d.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
    }
}
