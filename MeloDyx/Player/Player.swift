import AVFoundation
import Foundation
import MediaPlayer
import MeloKit
import Observation
import UIKit

struct QueueItem: Identifiable, Hashable, Codable {
    var id = UUID()
    var song: Song
    /// Ajouté par la lecture automatique ou « découvertes » (affiché autrement).
    var suggested = false
}

enum RepeatMode: String, Codable { case off, all, one }

/// Le lecteur : AVAudioEngine avec deux voies (fondu enchaîné), égaliseur, vitesse sans changer
/// la hauteur, volume ramené au même niveau pour chaque morceau, écran verrouillé et file gardée.
@MainActor
@Observable
final class Player {

    // MARK: - État visible

    private(set) var queue: [QueueItem] = []
    private(set) var index = 0
    private(set) var isPlaying = false
    private(set) var isLoading = false
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var error: String?
    var shuffle = false { didSet { if shuffle != oldValue && !silentShuffle { applyShuffle() } } }
    @ObservationIgnored private var silentShuffle = false
    var repeatMode: RepeatMode = .off { didSet { persistSoon() } }
    /// Minuterie de sommeil : heure d'arrêt, ou « fin du morceau ».
    private(set) var sleepAt: Date?
    private(set) var sleepAtEndOfTrack = false
    /// Recommandations « Dans le même esprit » du morceau en cours.
    private(set) var related: [Song] = []

    var current: QueueItem? { queue.indices.contains(index) ? queue[index] : nil }
    var upNext: ArraySlice<QueueItem> { queue.indices.contains(index + 1) ? queue[(index + 1)...] : [] }

    // MARK: - Moteur

    private let engine = AVAudioEngine()
    private let nodes = [AVAudioPlayerNode(), AVAudioPlayerNode()]
    private let gains = [AVAudioUnitEQ(numberOfBands: 0), AVAudioUnitEQ(numberOfBands: 0)]
    /// Un mélangeur par voie : il convertit la fréquence du fichier (44,1 ou 48 kHz, mono…) vers celle de la chaîne.
    private let converters = [AVAudioMixerNode(), AVAudioMixerNode()]
    private let chainFormat = AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 2)!
    private let mix = AVAudioMixerNode()
    private let timePitch = AVAudioUnitTimePitch()
    private let eq = AVAudioUnitEQ(numberOfBands: 11)
    private var active = 0
    private var file: AVAudioFile?
    private var startFrame: AVAudioFramePosition = 0
    private var token = 0
    private var fadingOut: (node: Int, until: Date)?
    private var counted = false
    private var listenedSeconds: Double = 0
    private var originalOrder: [QueueItem]?
    private var ticker: Timer?
    private var tickerInterval: TimeInterval = 0.25
    /// En pause depuis un moment : le son est rendu à iOS et le lecteur quitte l'écran verrouillé.
    private var idleTask: Task<Void, Never>?
    /// Pause due à un appel (ou une autre appli) : on attend la fin de l'interruption avant de tout libérer.
    private var interrupted = false
    /// Délai avant de libérer le son en pause (Dynamic Island, écran verrouillé).
    static var idleRelease: UInt64 {
        #if DEBUG
        if CommandLine.arguments.contains("-meloPauseCourte") { return 5 }
        #endif
        return 10 * 60
    }
    /// En arrière-plan, iOS endort l'appli en pause au bout de quelques secondes : le minuteur de 10 min ne partirait
    /// jamais et le lecteur resterait sur l'écran verrouillé. On libère donc plus tôt, dans le temps qu'iOS accorde.
    static let idleReleaseBackground: UInt64 = 25
    private var releaseTask: UIBackgroundTaskIdentifier = .invalid
    private var resumeAfterInterruption = false
    private var saveTask: Task<Void, Never>?
    private var preparedNext: (index: Int, url: URL)?
    private var autoplayLoading = false

    unowned let app: AppModel
    let source: AudioSource
    private let queueFile: URL

    init(app: AppModel, cacheFolder: URL, dataFolder: URL) {
        self.app = app
        source = AudioSource(cacheFolder: cacheFolder)
        queueFile = dataFolder.appendingPathComponent("queue.json")
        setupEngine()
        setupSession()
        setupRemote()
        restore()
    }

    private func setupEngine() {
        engine.attach(mix); engine.attach(timePitch); engine.attach(eq)
        for i in 0..<2 {
            engine.attach(nodes[i]); engine.attach(converters[i]); engine.attach(gains[i])
            engine.connect(converters[i], to: gains[i], format: chainFormat)
            engine.connect(gains[i], to: mix, format: chainFormat)
        }
        engine.connect(mix, to: timePitch, format: chainFormat)
        engine.connect(timePitch, to: eq, format: chainFormat)
        engine.connect(eq, to: engine.mainMixerNode, format: chainFormat)
        applyEffects()
    }

    private func setupSession() {
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, mode: .default, policy: .longFormAudio)
        NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] n in
            let type = (n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init)
            let resume = ((n.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt) ?? 0) & AVAudioSession.InterruptionOptions.shouldResume.rawValue != 0
            MainActor.assumeIsolated {
                guard let self else { return }
                #if DEBUG
                print("MELOTEST interruption \(type == .began ? "début" : "fin") (lecture=\(self.isPlaying))")
                #endif
                if type == .began {
                    // Déjà en pause : rien à reprendre, le délai de retrait de l'écran verrouillé continue.
                    // (iOS envoie aussi ces débuts d'interruption sans jamais de fin : le lecteur restait affiché)
                    guard self.isPlaying else { return }
                    // Ne reprendre après l'interruption (appel, Siri, alarme…) que si on jouait à ce moment-là,
                    // comme Musique : une pause choisie reste une pause
                    self.resumeAfterInterruption = true
                    self.interrupted = true; self.pause()
                } else if type == .ended {
                    self.interrupted = false
                    if resume && self.resumeAfterInterruption { self.play() } else { self.scheduleIdleRelease() }
                    self.resumeAfterInterruption = false
                }
            }
        }
        NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] n in
            let reason = (n.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
            MainActor.assumeIsolated {
                // Casque débranché : pause, comme partout
                if reason == .oldDeviceUnavailable { self?.pause() }
            }
        }
        // Passage en arrière-plan en pause : délai court ; retour à l'écran : délai normal
        NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { if let self, !self.isPlaying { self.scheduleIdleRelease() } }
        }
        NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { if let self, !self.isPlaying, self.idleTask != nil { self.scheduleIdleRelease() } }
        }
        NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                let was = self.isPlaying
                let pos = self.position
                self.isPlaying = false
                if was { self.seek(to: pos, autoplay: true) }
            }
        }
    }

    /// Égaliseur, renfort des basses et vitesse, d'après les réglages.
    func applyEffects() {
        let s = app.settings
        let gainsDb = s.eqGains
        for (i, f) in EQPreset.frequencies.enumerated() {
            let b = eq.bands[i]
            b.filterType = .parametric
            b.frequency = f
            b.bandwidth = 1
            b.gain = s.eqEnabled ? gainsDb[i] : 0
            b.bypass = !s.eqEnabled
        }
        let bass = eq.bands[10]
        bass.filterType = .lowShelf
        bass.frequency = 90
        bass.gain = s.bassBoost
        bass.bypass = s.bassBoost <= 0
        timePitch.rate = max(0.5, min(2, s.speed))
        updateNowPlaying()
    }

    // MARK: - Commandes

    /// Lit une liste à partir d'un morceau.
    func play(_ songs: [Song], startAt: Int = 0, shuffled: Bool = false) {
        guard !songs.isEmpty else { return }
        originalOrder = nil
        var items = songs.map { QueueItem(song: $0) }
        var start = min(max(0, startAt), items.count - 1)
        if shuffled {
            originalOrder = items
            let first = items.remove(at: start)
            items.shuffle()
            items.insert(first, at: 0)
            start = 0
        }
        queue = items
        silentShuffle = true
        shuffle = shuffled
        silentShuffle = false
        if shuffled && app.settings.shuffleDiscoveries { insertDiscoveries(into: &items) }
        load(index: start, autoplay: true)
    }

    func playNext(_ songs: [Song]) {
        guard current != nil else { return play(songs) }
        queue.insert(contentsOf: songs.map { QueueItem(song: $0) }, at: index + 1)
        preparedNext = nil
        persistSoon()
    }

    func addToQueue(_ songs: [Song]) {
        guard current != nil else { return play(songs) }
        queue.append(contentsOf: songs.map { QueueItem(song: $0) })
        persistSoon()
    }

    func jump(to item: QueueItem) {
        guard let i = queue.firstIndex(of: item) else { return }
        load(index: i, autoplay: true)
    }

    func remove(_ item: QueueItem) {
        guard let i = queue.firstIndex(of: item), i != index else { return }
        queue.remove(at: i)
        if i < index { index -= 1 }
        preparedNext = nil
        persistSoon()
    }

    func moveQueue(from: IndexSet, to: Int) {
        let currentID = current?.id
        queue.move(fromOffsets: from, toOffset: to)
        if let currentID, let i = queue.firstIndex(where: { $0.id == currentID }) { index = i }
        preparedNext = nil
        persistSoon()
    }

    func clearUpNext() {
        guard current != nil else { return }
        queue = Array(queue[...index])
        persistSoon()
    }

    func toggle() { isPlaying ? pause() : play() }

    func play() {
        guard let cur = current else { return }
        #if DEBUG
        print("MELOTEST lecture demandée par : " + Thread.callStackSymbols.dropFirst().prefix(4).map { String($0.split(separator: " ", omittingEmptySubsequences: true).dropFirst(3).prefix(1).joined()) }.joined(separator: " ← "))
        #endif
        if file == nil { load(index: index, autoplay: true, at: position); _ = cur; return }
        idleTask?.cancel(); idleTask = nil; endReleaseTask()
        startEngine()
        nodes[active].play()
        isPlaying = true
        startTicker()
        updateNowPlaying()
    }

    func pause() {
        guard isPlaying else { return }
        position = currentPosition()
        nodes.forEach { $0.pause() }
        // Moteur arrêté aussi : sans ça il continuait d'envoyer du silence au haut-parleur (batterie, et iOS
        // croyait la musique toujours en cours : Dynamic Island, écran verrouillé)
        engine.pause()
        isPlaying = false
        fadingOut = nil
        stopTicker()
        updateNowPlaying()
        persistSoon()
        scheduleIdleRelease()
    }

    /// Après [idleRelease] secondes de pause : son rendu à iOS (les autres applis reprennent la main) et lecteur
    /// retiré de l'écran verrouillé. « Lecture » repart de la même position.
    private func scheduleIdleRelease() {
        idleTask?.cancel()
        endReleaseTask()
        guard !interrupted, !isPlaying, file != nil || MPNowPlayingInfoCenter.default().nowPlayingInfo != nil else { return }
        let background = UIApplication.shared.applicationState == .background
        let delay = background ? Self.idleReleaseBackground : Self.idleRelease
        if background {
            releaseTask = UIApplication.shared.beginBackgroundTask(withName: "Libérer le son") { [weak self] in
                MainActor.assumeIsolated { self?.releaseAudio(); self?.endReleaseTask() }
            }
        }
        #if DEBUG
        print("MELOTEST délai programmé : \(min(delay, Self.idleRelease)) s (\(background ? "arrière-plan" : "appli ouverte"))")
        #endif
        idleTask = Task { [weak self] in
            // Horloge continue : elle avance aussi quand le processeur de l'iPhone s'assoupit, appli ouverte et écran allumé
            try? await Task.sleep(until: .now + .seconds(Int(min(delay, Self.idleRelease))), clock: .continuous)
            guard let self else { return }
            defer { self.endReleaseTask() }
            guard !Task.isCancelled, !self.isPlaying, !self.interrupted else { return }
            self.releaseAudio()
        }
    }

    private func endReleaseTask() {
        guard releaseTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(releaseTask)
        releaseTask = .invalid
    }

    #if DEBUG
    /// Tests de nuit : son coupé à la sortie, tout le reste (décodage, mixage, égaliseur) travaille normalement
    func debugMute() { engine.mainMixerNode.outputVolume = 0 }
    #endif

    private func releaseAudio() {
        guard file != nil || MPNowPlayingInfoCenter.default().nowPlayingInfo != nil else { return }
        #if DEBUG
        print("MELOTEST lecteur retiré de l'écran verrouillé")
        #endif
        nodes.forEach { $0.stop() }
        engine.stop()
        file = nil   // relu à la reprise, à la même position
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = nil
        center.playbackState = .stopped
        artworkFor = nil
    }

    func next() {
        if sleepAtEndOfTrack { sleepAtEndOfTrack = false; pause(); return }
        if index + 1 < queue.count { load(index: index + 1, autoplay: true) }
        else if repeatMode == .all, !queue.isEmpty { load(index: 0, autoplay: true) }
        else {
            Task {
                // Fin de la file sans suite : on s'arrête vraiment (avant, le moteur tournait à vide)
                if !(await autoplayMore(thenPlay: true)), isPlaying { pause() }
            }
        }
    }

    func previous() {
        if currentPosition() > 3 || index == 0 { seek(to: 0, autoplay: isPlaying) }
        else { load(index: index - 1, autoplay: true) }
    }

    func seek(to seconds: Double, autoplay: Bool? = nil) {
        guard let file else { position = seconds; return }
        let play = autoplay ?? isPlaying
        let rate = file.processingFormat.sampleRate
        let frame = AVAudioFramePosition(max(0, min(seconds, duration - 0.5)) * rate)
        schedule(file: file, from: frame, on: active)
        position = Double(frame) / rate
        if play { startEngine(); nodes[active].play(); isPlaying = true; startTicker() }
        updateNowPlaying()
    }

    func setSleep(minutes: Int?) {
        sleepAtEndOfTrack = false
        sleepAt = minutes.map { Date().addingTimeInterval(Double($0) * 60) }
    }

    func setSleepEndOfTrack() { sleepAt = nil; sleepAtEndOfTrack = true }

    // MARK: - Chargement

    private func load(index i: Int, autoplay: Bool, at seconds: Double = 0) {
        guard queue.indices.contains(i) else { return }
        token += 1
        let myToken = token
        let previousNode = active
        let crossfading = isPlaying && app.settings.crossfadeSec > 0 && i == index + 1 && position > 5
        if !crossfading { nodes.forEach { $0.stop() } }
        index = i
        counted = false
        listenedSeconds = 0
        position = seconds
        duration = Double(queue[i].song.durationSec)
        error = nil
        related = []
        updateNowPlaying()
        let song = queue[i].song
        isLoading = true
        Task {
            do {
                let url = try await resolve(song)
                guard myToken == token else { return }
                let f = try AVAudioFile(forReading: url)
                file = f
                duration = Double(f.length) / f.processingFormat.sampleRate
                isLoading = false
                if crossfading {
                    // Nouvelle voie, l'ancienne s'éteint doucement
                    active = 1 - previousNode
                    fadingOut = (previousNode, Date().addingTimeInterval(Double(app.settings.crossfadeSec)))
                    nodes[active].volume = 0
                } else {
                    nodes[active].volume = 1
                }
                await applyGain(for: song, url: url, node: active)
                let rate = f.processingFormat.sampleRate
                schedule(file: f, from: AVAudioFramePosition(seconds * rate), on: active)
                if autoplay {
                    idleTask?.cancel(); idleTask = nil
                    startEngine()
                    nodes[active].play()
                    isPlaying = true
                    startTicker()
                }
                updateNowPlaying()
                persistSoon()
                prepareNext()
                loadRelated(song)
            } catch {
                guard myToken == token else { return }
                isLoading = false
                self.error = error.localizedDescription
                isPlaying = false
                if !autoplay || index + 1 >= queue.count { engine.pause(); scheduleIdleRelease() }
                updateNowPlaying()
                // Morceau illisible : on passe au suivant au lieu de s'arrêter
                if autoplay, index + 1 < queue.count {
                    try? await Task.sleep(nanoseconds: 1_500_000_000)
                    if myToken == token { load(index: index + 1, autoplay: true) }
                }
            }
        }
    }

    /// Fichier sur l'appareil d'abord (même hors ligne), sinon en cache, sinon sur YouTube.
    private func resolve(_ song: Song) async throws -> URL {
        if let t = app.library.track(for: song) {
            let url = app.library.url(of: t)
            if FileManager.default.fileExists(atPath: url.path) {
                guard Playable.canPlay(t.ext) else { throw AudioSource.Failure.unreadable(t.ext) }
                return url
            }
        }
        if let local = app.library.tracks.first(where: { $0.title == song.title && $0.artist == song.artist && song.youtubeID == nil }) {
            return app.library.url(of: local)
        }
        guard let id = song.youtubeID else { throw AudioSource.Failure.offline }
        if let c = await source.cached(id) { return c }
        return try await source.fetch(id)
    }

    /// Volume ramené à -14 LUFS environ (mesure faite au téléchargement, ou annoncée par YouTube).
    private func applyGain(for song: Song, url: URL, node: Int) async {
        var db: Double = 0
        if app.settings.normalize {
            if let g = app.library.track(for: song)?.gainDb { db = g }
            else if let l = await source.loudnessDb(song.id) { db = -l }
        }
        gains[node].globalGain = Float(max(-12, min(9, db)))
    }

    private func schedule(file f: AVAudioFile, from frame: AVAudioFramePosition, on n: Int) {
        token += 1
        let myToken = token
        let node = nodes[n]
        node.stop()
        engine.disconnectNodeOutput(node)
        engine.connect(node, to: converters[n], format: f.processingFormat)
        startFrame = max(0, min(frame, f.length - 1))
        let count = AVAudioFrameCount(max(0, f.length - startFrame))
        guard count > 0 else { return }
        node.scheduleSegment(f, startingFrame: startFrame, frameCount: count, at: nil, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            Task { @MainActor in self?.trackEnded(token: myToken) }
        }
    }

    private func trackEnded(token t: Int) {
        guard t == token, isPlaying else { return }
        if repeatMode == .one { seek(to: 0, autoplay: true); return }
        next()
    }

    private func startEngine() {
        guard !engine.isRunning else { return }
        try? AVAudioSession.sharedInstance().setActive(true)
        engine.prepare()
        do { try engine.start() } catch { self.error = "Sortie audio indisponible (\(error.localizedDescription))" }
    }

    var debugState: String {
        "moteur=\(engine.isRunning) noeud=\(nodes[active].isPlaying) rendu=\(nodes[active].lastRenderTime.map { "\($0.sampleTime)" } ?? "nil")"
    }

    private func currentPosition() -> Double {
        guard let file, let nodeTime = nodes[active].lastRenderTime, nodes[active].isPlaying,
              let t = nodes[active].playerTime(forNodeTime: nodeTime) else { return position }
        return Double(startFrame + t.sampleTime) / file.processingFormat.sampleRate
    }

    // MARK: - Tic (position, fondu, écoute comptée, minuterie)

    /// Tic 4 fois par seconde à l'écran ; une fois par seconde en arrière-plan (moins de réveils), sauf pendant
    /// un fondu enchaîné qui demande de la précision.
    private func startTicker(interval: TimeInterval? = nil) {
        let want = interval ?? desiredTickInterval()
        if ticker != nil && want == tickerInterval { return }
        ticker?.invalidate()
        tickerInterval = want
        let t = Timer(timeInterval: want, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        t.tolerance = want * 0.2
        RunLoop.main.add(t, forMode: .common)
        ticker = t
    }

    private func stopTicker() {
        ticker?.invalidate()
        ticker = nil
    }

    private func desiredTickInterval() -> TimeInterval {
        let cross = Double(app.settings.crossfadeSec)
        let nearEnd = cross > 0 && duration - position <= cross + 2
        if fadingOut != nil || nearEnd { return 0.25 }
        return UIApplication.shared.applicationState == .background ? 1 : 0.25
    }

    private func tick() {
        guard isPlaying else { stopTicker(); return }
        let p = currentPosition()
        let delta = p - position
        if delta > 0 && delta < 2 { listenedSeconds += delta }
        position = p
        // Écoute comptée après 30 s, ou la moitié d'un morceau court
        if !counted, let cur = current, listenedSeconds >= min(30, max(5, duration / 2)) {
            counted = true
            app.recordListen(cur.song)
        }
        // Fondu enchaîné
        let cross = Double(app.settings.crossfadeSec)
        if let f = fadingOut {
            let left = f.until.timeIntervalSinceNow
            if left <= 0 { nodes[f.node].stop(); fadingOut = nil; nodes[active].volume = 1 }
            else {
                let k = Float(left / cross)
                nodes[f.node].volume = k
                nodes[active].volume = 1 - k
            }
        } else if cross > 0, duration > cross * 2, duration - p <= cross, repeatMode != .one, index + 1 < queue.count,
                  preparedNext?.index == index + 1, !sleepAtEndOfTrack {
            load(index: index + 1, autoplay: true)
        }
        if let s = sleepAt, s <= Date() { sleepAt = nil; pause() }
        // Position gardée toutes les 30 s (et à chaque pause) : moins d'écritures que toutes les 5 s
        if Date().timeIntervalSince(lastPersist) >= 30 { lastPersist = Date(); persistSoon() }
        if isPlaying { startTicker() }   // ajuste le rythme (arrière-plan, fondu)
    }
    private var lastPersist = Date()

    /// Prépare le suivant (téléchargement en cache) pour un enchaînement sans attente.
    private func prepareNext() {
        let n = index + 1
        guard queue.indices.contains(n) else { Task { await autoplayMore(thenPlay: false) }; return }
        let song = queue[n].song
        Task {
            if let url = try? await resolve(song), queue.indices.contains(n), queue[n].song.id == song.id { preparedNext = (n, url) }
        }
    }

    // MARK: - Lecture automatique et recommandations

    private func loadRelated(_ song: Song) {
        guard let id = song.youtubeID else { return }
        Task {
            guard let r = try? await InnerTube.shared.next(videoId: id) else { return }
            if current?.song.id == song.id { related = r.songs.filter { $0.id != id } }
        }
    }

    /// File terminée et lecture automatique activée : des titres dans le même esprit (∞).
    /// Ajoute des suggestions en fin de file ; false si rien n'a été ajouté.
    @discardableResult
    private func autoplayMore(thenPlay: Bool) async -> Bool {
        guard app.settings.autoplay, !autoplayLoading, let last = queue.last?.song, let id = last.youtubeID else { return false }
        autoplayLoading = true
        defer { autoplayLoading = false }
        let pool = related.isEmpty ? ((try? await InnerTube.shared.next(videoId: id))?.songs ?? []) : related
        let recent = Set(queue.suffix(50).map(\.song.id))
        let fresh = pool.filter { !recent.contains($0.id) }.prefix(10).map { QueueItem(song: $0, suggested: true) }
        guard !fresh.isEmpty else { return false }
        queue.append(contentsOf: fresh)
        if thenPlay { load(index: index + 1, autoplay: true) } else { prepareNext() }
        return true
    }

    /// Aléatoire + découvertes : de temps en temps un titre recommandé dans le même esprit.
    private func insertDiscoveries(into items: inout [QueueItem]) {
        guard let seed = items.first?.song.youtubeID else { return }
        Task {
            guard let r = try? await InnerTube.shared.next(videoId: seed) else { return }
            let known = Set(queue.map(\.song.id))
            let picks = r.songs.filter { !known.contains($0.id) }.prefix(max(1, queue.count / 6))
            for (k, s) in picks.enumerated() {
                let at = min(queue.count, index + 2 + (k + 1) * 5)
                queue.insert(QueueItem(song: s, suggested: true), at: at)
            }
        }
    }

    private func applyShuffle() {
        guard let cur = current else { return }
        if shuffle {
            originalOrder = queue
            var rest = queue
            rest.remove(at: index)
            rest.shuffle()
            queue = [cur] + rest
            index = 0
        } else if let o = originalOrder {
            // Par identifiants (avant : chaque titre comparé à toute la file, des secondes pour 2 500 titres)
            let now = Dictionary(queue.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a }), inOriginal = Set(o.map(\.id))
            queue = o.compactMap { now[$0.id] } + queue.filter { !inOriginal.contains($0.id) }
            index = queue.firstIndex { $0.id == cur.id } ?? 0
            originalOrder = nil
        }
        preparedNext = nil
        persistSoon()
    }

    // MARK: - Écran verrouillé

    private func setupRemote() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak self] _ in
            #if DEBUG
            print("MELOTEST commande à distance : lecture (écran verrouillé, écouteurs, Centre de contrôle…)")
            #endif
            MainActor.assumeIsolated { self?.play() }; return .success }
        c.pauseCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.pause() }; return .success }
        c.togglePlayPauseCommand.addTarget { [weak self] _ in
            #if DEBUG
            print("MELOTEST commande à distance : lecture/pause")
            #endif
            MainActor.assumeIsolated { self?.toggle() }; return .success }
        c.nextTrackCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.next() }; return .success }
        c.previousTrackCommand.addTarget { [weak self] _ in MainActor.assumeIsolated { self?.previous() }; return .success }
        c.changePlaybackPositionCommand.addTarget { [weak self] e in
            let t = (e as? MPChangePlaybackPositionCommandEvent)?.positionTime ?? 0
            MainActor.assumeIsolated { self?.seek(to: t) }
            return .success
        }
        c.likeCommand.isEnabled = false
        c.dislikeCommand.isEnabled = false
    }

    private var artworkFor: String?
    private var artwork: MPMediaItemArtwork?

    func updateNowPlaying() {
        let center = MPNowPlayingInfoCenter.default()
        guard let song = current?.song else { center.nowPlayingInfo = nil; return }
        let local = app.library.track(for: song).map(app.library.display)
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: local?.title ?? song.title,
            MPMediaItemPropertyArtist: local?.artist ?? song.artist,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? Double(app.settings.speed) : 0,
        ]
        if let album = local?.album ?? song.album, !album.isEmpty { info[MPMediaItemPropertyAlbumTitle] = album }
        if artworkFor == song.id, let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        center.nowPlayingInfo = info
        center.playbackState = isPlaying ? .playing : .paused
        if artworkFor != song.id {
            artworkFor = song.id
            artwork = nil
            Task {
                guard let img = await app.covers.image(for: song, local: local) else { return }
                let art = MPMediaItemArtwork(boundsSize: img.size) { _ in img }
                guard artworkFor == song.id else { return }
                artwork = art
                var i = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
                i[MPMediaItemPropertyArtwork] = art
                MPNowPlayingInfoCenter.default().nowPlayingInfo = i
            }
        }
    }

    // MARK: - Reprise (file gardée)

    private struct Saved: Codable {
        var queue: [QueueItem]; var index: Int; var position: Double; var shuffle: Bool; var repeatMode: RepeatMode
    }

    private func persistSoon() {
        saveTask?.cancel()
        saveTask = Task {
            try? await Task.sleep(nanoseconds: 800_000_000)
            guard !Task.isCancelled else { return }
            let s = Saved(queue: Array(queue.suffix(500)), index: min(index, max(0, queue.count - 1)), position: position,
                          shuffle: shuffle, repeatMode: repeatMode)
            if let d = try? JSONEncoder().encode(s) { try? d.write(to: queueFile, options: .atomic) }
        }
    }

    private func restore() {
        guard let d = try? Data(contentsOf: queueFile), let s = try? JSONDecoder().decode(Saved.self, from: d) else { return }
        queue = s.queue
        index = min(s.index, max(0, queue.count - 1))
        position = s.position
        duration = Double(current?.song.durationSec ?? 0)
        repeatMode = s.repeatMode
        // Sans déclencher applyShuffle
        silentShuffle = true
        shuffle = s.shuffle
        silentShuffle = false
        updateNowPlaying()
    }

    /// Les identifiants ont changé (fichier relié à YouTube…).
    func relink(_ old: String, to new: String) {
        for i in queue.indices where queue[i].song.id == old { queue[i].song.id = new }
    }
}
