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
    /// En lecture, ou sur le point de l'être ([isLoading] : le morceau se charge encore).
    private(set) var isPlaying = false
    private(set) var isLoading = false
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var error: String?
    var shuffle = false { didSet { if shuffle != oldValue && !silentShuffle { applyShuffle() } } }
    @ObservationIgnored private var silentShuffle = false
    var repeatMode: RepeatMode = .off { didSet { if repeatMode != oldValue { queueChanged() } } }
    /// Minuterie de sommeil : heure d'arrêt, ou « fin du morceau ».
    private(set) var sleepAt: Date?
    private(set) var sleepAtEndOfTrack = false
    /// Recommandations « Dans le même esprit » du morceau en cours.
    private(set) var related: [Song] = []

    var current: QueueItem? { queue.indices.contains(index) ? queue[index] : nil }
    var upNext: ArraySlice<QueueItem> { queue.indices.contains(index + 1) ? queue[(index + 1)...] : [] }

    // MARK: - Moteur

    // Refaits d'un bloc si iOS réinitialise ses services audio ([rebuild])
    @ObservationIgnored private var engine = AVAudioEngine()
    @ObservationIgnored private var nodes = [AVAudioPlayerNode(), AVAudioPlayerNode()]
    @ObservationIgnored private var gains = [AVAudioUnitEQ(numberOfBands: 0), AVAudioUnitEQ(numberOfBands: 0)]
    /// Un mélangeur par voie : il convertit la fréquence du fichier (44,1 ou 48 kHz, mono…) vers celle de la chaîne.
    @ObservationIgnored private var converters = [AVAudioMixerNode(), AVAudioMixerNode()]
    private let chainFormat = AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 2)!
    @ObservationIgnored private var mix = AVAudioMixerNode()
    @ObservationIgnored private var timePitch = AVAudioUnitTimePitch()
    @ObservationIgnored private var eq = AVAudioUnitEQ(numberOfBands: 11)
    @ObservationIgnored private var active = 0
    /// Le fichier en cours ; nil pendant un chargement, ou quand le son a été rendu à iOS (relu à la reprise).
    @ObservationIgnored private var file: AVAudioFile?
    @ObservationIgnored private var startFrame: AVAudioFramePosition = 0
    /// Change à chaque chargement : un chargement dépassé par un autre s'arrête.
    @ObservationIgnored private var token = 0
    /// Change à chaque son programmé : la fin d'un son remplacé (saut, morceau suivant) est ignorée.
    @ObservationIgnored private var segment = 0
    /// Change à chaque nouvelle liste lue : une réponse d'internet pour l'ancienne liste est ignorée.
    @ObservationIgnored private var playStamp = 0
    /// Morceau joué jusqu'au bout : « lecture » passe au suivant (ou le reprend du début).
    @ObservationIgnored private var ended = false
    @ObservationIgnored private var fadingOut: (node: Int, until: Date, length: Double)?
    @ObservationIgnored private var counted = false
    @ObservationIgnored private var listenedSeconds: Double = 0
    @ObservationIgnored private var originalOrder: [QueueItem]?
    @ObservationIgnored private var ticker: Timer?
    @ObservationIgnored private var tickerInterval: TimeInterval = 0.25
    /// En pause depuis un moment : le son est rendu à iOS et le lecteur quitte l'écran verrouillé.
    @ObservationIgnored private var idleTask: Task<Void, Never>?
    /// Pause due à un appel (ou une autre appli) : on attend la fin de l'interruption avant de tout libérer.
    @ObservationIgnored private var interrupted = false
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
    @ObservationIgnored private var releaseTask: UIBackgroundTaskIdentifier = .invalid
    @ObservationIgnored private var resumeAfterInterruption = false
    @ObservationIgnored private var saveTask: Task<Void, Never>?
    /// Le suivant déjà prêt sur l'appareil (l'élément de la file, pas sa place : elle peut changer).
    @ObservationIgnored private var preparedNext: UUID?
    @ObservationIgnored private var prepareTask: Task<Void, Never>?
    @ObservationIgnored private var autoplayTask: Task<Bool, Never>?
    @ObservationIgnored private var queueLocked = false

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
                    guard self.interrupted else { return }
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
        NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: nil, queue: .main) { [weak self] n in
            let who = (n.object as? AVAudioEngine).map(ObjectIdentifier.init)
            MainActor.assumeIsolated {
                guard let self, who == ObjectIdentifier(self.engine) else { return }
                self.outputChanged()
            }
        }
        NotificationCenter.default.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.rebuild() }
        }
    }

    /// Sortie audio changée (casque, AirPlay, voiture) : iOS a arrêté le moteur, le son repart de la même position.
    private func outputChanged() {
        guard file != nil else { return }
        position = currentPosition()
        if isPlaying { seek(to: position, autoplay: true) }
        else if !ended { stopNodes(); file = nil }   // relu à la reprise
    }

    /// Services audio d'iOS redémarrés : tous les objets audio sont morts, il faut les refaire.
    private func rebuild() {
        position = currentPosition()
        let was = isPlaying
        engine = AVAudioEngine()
        nodes = [AVAudioPlayerNode(), AVAudioPlayerNode()]
        gains = [AVAudioUnitEQ(numberOfBands: 0), AVAudioUnitEQ(numberOfBands: 0)]
        converters = [AVAudioMixerNode(), AVAudioMixerNode()]
        mix = AVAudioMixerNode(); timePitch = AVAudioUnitTimePitch(); eq = AVAudioUnitEQ(numberOfBands: 11)
        active = 0; fadingOut = nil; file = nil; segment += 1
        setupEngine()
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, policy: .longFormAudio)
        if was { load(index: index, autoplay: true, at: position, resuming: true) }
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
        // Lecteur retiré de l'écran verrouillé : un réglage changé ne l'y remet pas
        if MPNowPlayingInfoCenter.default().nowPlayingInfo != nil { updateNowPlaying() }
    }

    // MARK: - Commandes

    /// Lit une liste à partir d'un morceau (`startAt` absent : le premier, ou un au hasard en aléatoire).
    func play(_ songs: [Song], startAt: Int? = nil, shuffled: Bool = false) {
        guard !songs.isEmpty else { return }
        playStamp += 1
        originalOrder = nil
        var items = songs.map { QueueItem(song: $0) }
        var start = min(max(0, startAt ?? (shuffled ? Int.random(in: 0..<items.count) : 0)), items.count - 1)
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
        load(index: start, autoplay: true)
        if shuffled && app.settings.shuffleDiscoveries { insertDiscoveries() }
    }

    func playNext(_ songs: [Song]) {
        guard current != nil else { return play(songs) }
        queue.insert(contentsOf: songs.map { QueueItem(song: $0) }, at: index + 1)
        queueChanged()
    }

    /// Joue ce titre tout de suite, sans perdre la suite de la file.
    func playNow(_ song: Song) {
        guard current != nil else { return play([song]) }
        queue.insert(QueueItem(song: song), at: index + 1)
        load(index: index + 1, autoplay: true)
    }

    func addToQueue(_ songs: [Song]) {
        guard current != nil else { return play(songs) }
        queue.append(contentsOf: songs.map { QueueItem(song: $0) })
        queueChanged()
    }

    func jump(to item: QueueItem) {
        guard let i = queue.firstIndex(where: { $0.id == item.id }) else { return }
        load(index: i, autoplay: true)
    }

    func remove(_ item: QueueItem) {
        guard let i = queue.firstIndex(where: { $0.id == item.id }), i != index else { return }
        queue.remove(at: i)
        if i < index { index -= 1 }
        queueChanged()
    }

    func moveQueue(from: IndexSet, to: Int) {
        let currentID = current?.id
        queue.move(fromOffsets: from, toOffset: to)
        if let currentID, let i = queue.firstIndex(where: { $0.id == currentID }) { index = i }
        queueChanged()
    }

    /// Vide la suite. Elle n'est pas remplie tout de suite de suggestions : on vient de la vider.
    func clearUpNext() {
        guard current != nil else { return }
        queue = Array(queue[...index])
        prepareTask?.cancel()
        preparedNext = nil
        persistSoon()
    }

    /// La suite a changé : le nouveau suivant se prépare.
    private func queueChanged() {
        persistSoon()
        if file != nil { prepareNext() }
    }

    func toggle() { isPlaying ? pause() : play() }

    func play() {
        guard current != nil else { return }
        #if DEBUG
        print("MELOTEST lecture demandée par : " + Thread.callStackSymbols.dropFirst().prefix(4).map { String($0.split(separator: " ", omittingEmptySubsequences: true).dropFirst(3).prefix(1).joined()) }.joined(separator: " ← "))
        #endif
        if isLoading {
            // Partira dès que le morceau est prêt
            isPlaying = true
            cancelIdleRelease()
            updateNowPlaying()
        } else if ended {
            if repeatMode != .one, index + 1 < queue.count { load(index: index + 1, autoplay: true) }
            else if repeatMode == .all { load(index: 0, autoplay: true) }
            else { load(index: index, autoplay: true) }
        } else if file == nil {
            load(index: index, autoplay: true, at: position, resuming: true)
        } else {
            begin()
            updateNowPlaying()
        }
    }

    /// Fait sonner le morceau programmé.
    private func begin() {
        cancelIdleRelease()
        interrupted = false
        resumeAfterInterruption = false
        // Minuterie dépassée depuis longtemps (la musique était déjà en pause) : elle ne doit pas couper cette nouvelle écoute
        if let s = sleepAt, s.timeIntervalSinceNow < -60 { sleepAt = nil }
        // Sans moteur, lancer une voie ferme l'appli
        guard startEngine() else {
            isPlaying = false
            stopFade()
            stopTicker()
            scheduleIdleRelease()
            return
        }
        nodes[active].play()
        isPlaying = true
        startTicker()
    }

    private func cancelIdleRelease() { idleTask?.cancel(); idleTask = nil; endReleaseTask() }

    /// Titres d'affilée qui n'ont pas pu être lus.
    @ObservationIgnored private var failures = 0
    /// Passage au titre suivant dans un instant (le précédent est illisible) : « pause » l'annule.
    @ObservationIgnored private var skipping = false
    @ObservationIgnored private var lastLoad: Date?

    func pause() {
        skipping = false
        guard isPlaying else { return }
        position = currentPosition()
        stopFade()
        nodes.forEach { $0.pause() }
        // Moteur arrêté aussi : sans ça il continuait d'envoyer du silence au haut-parleur (batterie, et iOS
        // croyait la musique toujours en cours : Dynamic Island, écran verrouillé)
        engine.pause()
        isPlaying = false
        stopTicker()
        updateNowPlaying()
        persistSoon()
        scheduleIdleRelease()
    }

    /// Fondu terminé d'un coup : l'ancien morceau se tait, le nouveau est à son plein volume.
    private func stopFade() {
        if let f = fadingOut { nodes[f.node].stop(); fadingOut = nil }
        nodes.forEach { $0.volume = 1 }
    }

    /// Tout s'arrête, et la fin de ce qui jouait ne compte plus.
    private func stopNodes() {
        segment += 1
        fadingOut = nil
        nodes.forEach { $0.stop(); $0.volume = 1 }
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
        guard !isPlaying, file != nil || MPNowPlayingInfoCenter.default().nowPlayingInfo != nil else { return }
        #if DEBUG
        print("MELOTEST lecteur retiré de l'écran verrouillé")
        #endif
        stopNodes()
        engine.stop()
        file = nil   // relu à la reprise, à la même position
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = nil
        center.playbackState = .stopped
        artworkFor = nil
    }

    func next() {
        if index + 1 < queue.count { load(index: index + 1, autoplay: true) }
        else if repeatMode == .all, !queue.isEmpty { load(index: 0, autoplay: true) }
        else { continueWithSuggestions(atEnd: false) }
    }

    /// Fin de la file : des titres dans le même esprit, sinon arrêt.
    private func continueWithSuggestions(atEnd: Bool) {
        let item = current?.id, mySegment = segment
        Task {
            let more = await autoplayMore()
            // Entre-temps : autre morceau choisi, retour en arrière…
            guard current?.id == item, !atEnd || mySegment == segment else { return }
            if atEnd && !isPlaying { ended = true; return }   // mis en pause pendant l'attente
            if more, index + 1 < queue.count { load(index: index + 1, autoplay: true) }
            else if atEnd { stopAtEnd() }
            else { pause() }
        }
    }

    /// Arrêt après la dernière note : « lecture » repartira sur le suivant, ou du début.
    private func stopAtEnd() {
        pause()
        position = duration
        ended = true
        updateNowPlaying()
    }

    func previous() {
        if currentPosition() > 3 || index == 0 { seek(to: 0, autoplay: isPlaying) }
        else { load(index: index - 1, autoplay: true) }
    }

    func seek(to seconds: Double, autoplay: Bool? = nil) {
        let play = autoplay ?? isPlaying
        ended = false
        guard let file else {
            // En chargement, ou son rendu à iOS : la position sera prise au départ
            position = max(0, duration > 1 ? min(seconds, duration - 0.5) : seconds)
            if isLoading { isPlaying = play } else if play { load(index: index, autoplay: true, at: position, resuming: true); return }
            updateNowPlaying()
            persistSoon()
            return
        }
        stopFade()
        let rate = file.processingFormat.sampleRate
        let frame = AVAudioFramePosition(max(0, min(seconds, duration - 0.5)) * rate)
        schedule(file: file, from: frame, on: active)
        position = Double(frame) / rate
        if play { begin() }
        updateNowPlaying()
        persistSoon()
    }

    func setSleep(minutes: Int?) {
        sleepAtEndOfTrack = false
        sleepAt = minutes.map { Date().addingTimeInterval(Double($0) * 60) }
    }

    func setSleepEndOfTrack() { sleepAt = nil; sleepAtEndOfTrack = true }

    // MARK: - Chargement

    /// `resuming` : même écoute qui continue (après une longue pause), déjà comptée ou non.
    private func load(index i: Int, autoplay: Bool, at seconds: Double = 0, resuming: Bool = false, retried: Bool = false) {
        guard queue.indices.contains(i) else { return }
        token += 1
        let myToken = token
        skipping = false
        let hurried = lastLoad.map { Date().timeIntervalSince($0) < 1 } ?? false
        lastLoad = Date()
        let previousNode = active
        // Fondu seulement si le suivant est prêt : sinon l'ancien continuait de jouer sous le nom du nouveau
        let crossfading = isPlaying && file != nil && fadingOut == nil && app.settings.crossfadeSec > 0 && i == index + 1
            && position > 5 && preparedNext == queue[i].id
        if crossfading { segment += 1 } else { stopNodes() }
        index = i
        file = nil
        ended = false
        if !resuming { counted = false; listenedSeconds = 0 }
        position = seconds
        let song = queue[i].song
        duration = Double(song.durationSec)
        error = nil
        related = []
        isLoading = true
        isPlaying = autoplay
        if autoplay { cancelIdleRelease() }
        updateNowPlaying()
        Task {
            do {
                // « Suivant » appuyé plusieurs fois de suite : on attend d'être arrivé, au lieu de lancer dix téléchargements
                if hurried, app.library.track(for: song) == nil {
                    try? await Task.sleep(nanoseconds: 400_000_000)
                    guard myToken == token else { return }
                }
                let url = try await resolve(song)
                guard myToken == token else { return }
                guard let f = try? AVAudioFile(forReading: url), f.length > 0 else {
                    // Fichier du cache abîmé : effacé et redemandé, une fois
                    if !retried, let id = song.youtubeID, url.deletingLastPathComponent().lastPathComponent == source.cacheFolder.lastPathComponent {
                        await source.discard(id)
                        guard myToken == token else { return }
                        load(index: index, autoplay: isPlaying, at: position, resuming: true, retried: true)
                        return
                    }
                    throw AudioSource.Failure.damaged
                }
                let db = await gain(for: song)
                guard myToken == token else { return }
                file = f
                failures = 0
                let rate = f.processingFormat.sampleRate
                duration = Double(f.length) / rate
                isLoading = false
                if crossfading && isPlaying && nodes[previousNode].isPlaying {
                    // Nouvelle voie, l'ancienne s'éteint doucement
                    active = 1 - previousNode
                    let length = Double(max(1, app.settings.crossfadeSec))
                    fadingOut = (previousNode, Date().addingTimeInterval(length), length)
                    nodes[active].volume = 0
                } else {
                    stopNodes()
                }
                gains[active].globalGain = db
                // `position` : peut avoir été déplacée pendant le chargement
                if position >= duration - 0.5 { position = 0 }
                schedule(file: f, from: AVAudioFramePosition(position * rate), on: active)
                if isPlaying { begin() } else { scheduleIdleRelease() }
                updateNowPlaying()
                persistSoon()
                prepareNext()
                loadRelated(song)
            } catch {
                guard myToken == token else { return }
                isLoading = false
                self.error = error.localizedDescription
                let wanted = isPlaying
                stopNodes()
                isPlaying = false
                stopTicker()
                updateNowPlaying()
                // Trois de suite (hors ligne, YouTube bloqué) : on s'arrête là, au lieu de parcourir toute la file
                failures += 1
                guard wanted, index + 1 < queue.count, failures < 3 else { failures = 0; engine.pause(); scheduleIdleRelease(); return }
                skipping = true
                // Morceau illisible : on passe au suivant au lieu de s'arrêter
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                guard myToken == token else { return }
                let go = skipping
                skipping = false
                if go, index + 1 < queue.count { load(index: index + 1, autoplay: true) }
            }
        }
    }

    /// Fichier sur l'appareil d'abord (même hors ligne), sinon en cache, sinon sur YouTube.
    private func resolve(_ song: Song) async throws -> URL {
        let t = app.library.track(for: song)
        let id = song.youtubeID ?? t?.youtubeID
        if let t {
            let url = app.library.url(of: t)
            if FileManager.default.fileExists(atPath: url.path) {
                if Playable.canPlay(t.ext) { return url }
                // Format que l'iPhone ne lit pas : la version de YouTube à la place, s'il y en a une
                if id == nil { throw AudioSource.Failure.unreadable(t.ext) }
            }
        }
        guard let id else { throw AudioSource.Failure.offline }
        return try await source.fetch(id, hint: song)
    }

    /// Volume ramené à -14 LUFS environ (mesure faite au téléchargement, ou annoncée par YouTube).
    private func gain(for song: Song) async -> Float {
        guard app.settings.normalize else { return 0 }
        var db: Double = 0
        if let g = app.library.track(for: song)?.gainDb { db = g }
        else if let l = await source.loudnessDb(song.id) { db = -l }
        return db.isFinite ? Float(max(-12, min(9, db))) : 0
    }

    private func schedule(file f: AVAudioFile, from frame: AVAudioFramePosition, on n: Int) {
        segment += 1
        let mySegment = segment
        let node = nodes[n]
        node.stop()
        engine.disconnectNodeOutput(node)
        engine.connect(node, to: converters[n], format: f.processingFormat)
        startFrame = max(0, min(frame, f.length - 1))
        let count = AVAudioFrameCount(max(0, f.length - startFrame))
        guard count > 0 else { return }
        node.scheduleSegment(f, startingFrame: startFrame, frameCount: count, at: nil, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            Task { @MainActor in self?.trackEnded(mySegment) }
        }
    }

    private func trackEnded(_ s: Int) {
        guard s == segment, isPlaying, !isLoading else { return }
        position = duration
        if sleepAtEndOfTrack { sleepAtEndOfTrack = false; stopAtEnd(); return }
        if repeatMode == .one {
            // Une nouvelle écoute, comptée comme telle
            counted = false; listenedSeconds = 0
            seek(to: 0, autoplay: true)
        } else if index + 1 < queue.count { load(index: index + 1, autoplay: true) }
        else if repeatMode == .all { load(index: 0, autoplay: true) }
        else { continueWithSuggestions(atEnd: true) }
    }

    private func startEngine() -> Bool {
        if engine.isRunning { return true }
        try? AVAudioSession.sharedInstance().setActive(true)
        engine.prepare()
        do { try engine.start(); return true } catch {
            self.error = "Sortie audio indisponible (\(error.localizedDescription))"
            return false
        }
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
        // Un saut change `position` lui-même : un grand écart ici vient seulement d'un tic en retard, ou de la vitesse
        if delta > 0 && delta < 5 * Double(max(1, app.settings.speed)) { listenedSeconds += delta }
        position = p
        // Écoute comptée après 30 s, ou la moitié d'un morceau court
        if !counted, !isLoading, let cur = current, listenedSeconds >= min(30, max(5, duration / 2)) {
            counted = true
            app.recordListen(cur.song)
        }
        // Fondu enchaîné
        let cross = Double(app.settings.crossfadeSec)
        if let f = fadingOut {
            let left = f.until.timeIntervalSinceNow
            if left <= 0 { stopFade() }
            else {
                let k = Float(left / f.length)
                nodes[f.node].volume = k
                nodes[active].volume = 1 - k
            }
        } else if cross > 0, file != nil, !isLoading, duration > cross * 2, duration - p <= cross, repeatMode != .one, index + 1 < queue.count,
                  preparedNext == queue[index + 1].id, !sleepAtEndOfTrack {
            load(index: index + 1, autoplay: true)
        }
        if let s = sleepAt, s <= Date() { sleepAt = nil; pause() }
        // Position gardée toutes les 30 s (et à chaque pause) : moins d'écritures que toutes les 5 s
        if Date().timeIntervalSince(lastPersist) >= 30 { lastPersist = Date(); persistSoon() }
        if isPlaying { startTicker() }   // ajuste le rythme (arrière-plan, fondu)
    }
    @ObservationIgnored private var lastPersist = Date()

    /// Prépare le suivant (téléchargement en cache) pour un enchaînement sans attente. Regroupé : dix changements
    /// de suite dans la file ne préparent que le dernier.
    private func prepareNext() {
        prepareTask?.cancel()
        prepareTask = Task {
            try? await Task.sleep(nanoseconds: 300_000_000)
            guard !Task.isCancelled else { return }
            if index + 1 >= queue.count, repeatMode == .off { _ = await autoplayMore() }
            guard !Task.isCancelled else { return }
            let n = index + 1 < queue.count ? index + 1 : repeatMode == .all ? 0 : -1
            guard queue.indices.contains(n), preparedNext != queue[n].id else { return }
            let item = queue[n]
            if (try? await resolve(item.song)) != nil, !Task.isCancelled { preparedNext = item.id }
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

    /// File terminée et lecture automatique activée : des titres dans le même esprit (∞), ajoutés en fin de file.
    /// Vrai s'il y a une suite. Deux demandes en même temps partagent la même réponse.
    private func autoplayMore() async -> Bool {
        if let t = autoplayTask { return await t.value }
        guard app.settings.autoplay, let last = queue.last?.id, let seed = queue.last(where: { $0.song.youtubeID != nil })?.song,
              let id = seed.youtubeID else { return false }
        let t = Task { () -> Bool in
            let pool = !related.isEmpty && current?.song.id == seed.id ? related : ((try? await InnerTube.shared.next(videoId: id))?.songs ?? [])
            // La file a changé pendant la demande (autre liste, titres ajoutés) : ces suggestions n'y ont plus leur place
            guard queue.last?.id == last else { return index + 1 < queue.count }
            // Ni un titre déjà passé, ni le même sous un autre identifiant
            func key(_ s: Song) -> String { TextTools.titleKey(s.title) + "|" + TextTools.norm(TextTools.mainArtist(s.artist)) }
            var seen = Set(queue.suffix(50).flatMap { [$0.song.id, key($0.song)] })
            let fresh = pool.filter { !seen.contains($0.id) && seen.insert(key($0)).inserted }.prefix(10).map { QueueItem(song: $0, suggested: true) }
            guard !fresh.isEmpty else { return false }
            queue.append(contentsOf: fresh)
            persistSoon()
            return true
        }
        autoplayTask = t
        let ok = await t.value
        autoplayTask = nil
        return ok
    }

    /// Aléatoire + découvertes : de temps en temps un titre recommandé dans le même esprit.
    private func insertDiscoveries() {
        guard let seed = current?.song.youtubeID else { return }
        let stamp = playStamp
        Task {
            guard let r = try? await InnerTube.shared.next(videoId: seed), stamp == playStamp, shuffle else { return }
            let known = Set(queue.map(\.song.id))
            let picks = r.songs.filter { !known.contains($0.id) }.prefix(max(1, queue.count / 6))
            for (k, s) in picks.enumerated() {
                let at = min(queue.count, index + 2 + (k + 1) * 5)
                queue.insert(QueueItem(song: s, suggested: true), at: at)
            }
            queueChanged()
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
        queueChanged()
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

    @ObservationIgnored private var artworkFor: String?
    @ObservationIgnored private var artwork: MPMediaItemArtwork?

    func updateNowPlaying() {
        let center = MPNowPlayingInfoCenter.default()
        guard let song = current?.song else { center.nowPlayingInfo = nil; return }
        let local = app.library.track(for: song).map(app.library.display)
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: local?.title ?? song.title,
            MPMediaItemPropertyArtist: local?.artist ?? song.artist,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying && !isLoading ? Double(app.settings.speed) : 0,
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
                guard var i = MPNowPlayingInfoCenter.default().nowPlayingInfo else { return }
                i[MPMediaItemPropertyArtwork] = art
                MPNowPlayingInfoCenter.default().nowPlayingInfo = i
            }
        }
    }

    // MARK: - Reprise (file gardée)

    private struct Saved: Codable, Sendable {
        var queue: [QueueItem]; var index: Int; var position: Double; var shuffle: Bool; var repeatMode: RepeatMode
        /// Ordre d'avant l'aléatoire, et écoute déjà comptée (absents avant la 1.4.21).
        var original: [UUID]?
        var counted: Bool?
    }

    private func persistSoon() {
        saveTask?.cancel()
        saveTask = Task {
            try? await Task.sleep(nanoseconds: 800_000_000)
            guard !Task.isCancelled, !queueLocked else { return }
            // 500 titres autour de celui en cours (avant : les 500 derniers, avec une place qui ne correspondait plus)
            let from = max(0, min(index - 50, queue.count - 500))
            let part = Array(queue[from..<min(queue.count, from + 500)])
            let kept = Set(part.map(\.id))
            let s = Saved(queue: part, index: max(0, index - from), position: position, shuffle: shuffle, repeatMode: repeatMode,
                          original: originalOrder?.map(\.id).filter { kept.contains($0) }, counted: counted)
            Storage.writeLater(queueFile) { try? JSONEncoder().encode(s) }
        }
    }

    private func restore() {
        let (d, locked) = Storage.loadData(queueFile)
        queueLocked = locked
        guard let d, let s = try? JSONDecoder().decode(Saved.self, from: d), !s.queue.isEmpty else { return }
        queue = s.queue
        index = max(0, min(s.index, queue.count - 1))
        position = max(0, s.position)
        duration = Double(current?.song.durationSec ?? 0)
        counted = s.counted ?? false
        let byID = Dictionary(queue.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        originalOrder = s.shuffle ? s.original?.compactMap { byID[$0] } : nil
        repeatMode = s.repeatMode
        // Sans déclencher applyShuffle
        silentShuffle = true
        shuffle = s.shuffle
        silentShuffle = false
        updateNowPlaying()
    }

    /// Appareil enfin déverrouillé : la file gardée se lit, sauf si on a déjà lancé autre chose.
    func reloadIfNeeded() {
        guard queueLocked else { return }
        if queue.isEmpty { restore() } else { queueLocked = Storage.loadData(queueFile).locked }
    }

    /// Les identifiants ont changé (fichier relié à YouTube…).
    func relink(_ old: String, to new: String) {
        var changed = false
        for i in queue.indices where queue[i].song.id == old { queue[i].song.id = new; changed = true }
        if var o = originalOrder {
            for i in o.indices where o[i].song.id == old { o[i].song.id = new; changed = true }
            originalOrder = o
        }
        if changed { persistSoon() }
    }
}

#if DEBUG
extension Player {
    /// `-meloTest audit` : vérifie le lecteur de bout en bout, son coupé, avec les morceaux « Audit 1 » à « Audit 5 » (12 s chacun)
    /// et « Audit cassé » du dossier de musique.
    func debugAudit() async {
        var bad = 0, n = 0
        func check(_ what: String, _ ok: Bool) {
            n += 1
            if !ok { bad += 1 }
            print("MELOTEST audit \(ok ? "ok" : "ÉCHEC") : \(what)\(ok ? "" : " [index=\(index) lecture=\(isPlaying) charge=\(isLoading) pos=\(position) durée=\(duration) file=\(queue.count) erreur=\(error ?? "-") \(debugState)]")")
        }
        func wait(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1e9)) }
        func until(_ s: Double, _ ok: () -> Bool) async -> Bool {
            let end = Date().addingTimeInterval(s)
            while Date() < end { if ok() { return true }; await wait(0.05) }
            return ok()
        }
        debugMute()
        let s = app.settings
        s.autoplay = false; s.crossfadeSec = 0; s.shuffleDiscoveries = false; s.speed = 1; repeatMode = .off
        applyEffects()
        let t = app.library.tracks.filter { $0.title.hasPrefix("Audit ") && !$0.title.contains("cass") }.sorted { $0.title < $1.title }.map(\.song)
        let broken = app.library.tracks.first { $0.title.contains("cass") }?.song
        guard t.count == 5, let broken else { print("MELOTEST audit ÉCHEC : morceaux absents (\(app.library.tracks.map(\.title)))"); return }

        play(t); check("lecture affichée dès le chargement", isPlaying && isLoading)
        pause(); await wait(1)
        check("pause pendant le chargement respectée", !isPlaying && !isLoading && !nodes[active].isPlaying)
        play(); check("reprise", await until(2) { self.position > 0.3 && self.isPlaying })
        for _ in 0..<3 { next() }
        check("trois « suivant » de suite", await until(2) { self.index == 3 && !self.isLoading && self.position > 0.2 })
        seek(to: 11); check("fin du morceau : suivant tout seul", await until(4) { self.index == 4 && self.position > 0.2 && self.position < 3 })
        seek(to: 11); check("fin de la file : arrêt", await until(4) { !self.isPlaying })
        check("position à la fin", abs(position - duration) < 0.1)
        play(); check("« lecture » après la fin : du début", await until(2) { self.isPlaying && self.position > 0.2 && self.position < 3 })
        play(t, startAt: 0); seek(to: 6)
        check("saut pendant le chargement gardé", await until(2) { !self.isLoading && self.position > 6.2 && self.position < 9 })
        repeatMode = .one; seek(to: 11); await wait(2)
        check("répéter ce titre", index == 0 && isPlaying && position < 3)
        repeatMode = .all; play(t, startAt: 4); _ = await until(2) { !self.isLoading }; seek(to: 11)
        check("répéter la file", await until(4) { self.index == 0 && self.isPlaying && !self.isLoading && self.position > 0.1 })
        check("pas de suggestions ajoutées", queue.count == 5)
        repeatMode = .off
        setSleepEndOfTrack(); seek(to: 11)
        check("minuterie « fin du morceau »", await until(4) { !self.isPlaying && !self.sleepAtEndOfTrack && self.index == 0 })
        play(); check("puis « lecture » : le suivant", await until(2) { self.index == 1 && self.position > 0.1 })
        s.crossfadeSec = 3; play(t); _ = await until(2) { !self.isLoading && self.preparedNext != nil }; seek(to: 8.5)
        check("fondu : départ avant la fin", await until(3) { self.index == 1 && self.fadingOut != nil })
        pause(); check("pause pendant le fondu", !isPlaying && fadingOut == nil && nodes.allSatisfy { !$0.isPlaying })
        play(); check("reprise après le fondu, plein volume", await until(2) { self.position > 0.5 && self.nodes[self.active].volume == 1 })
        _ = await until(2) { self.preparedNext == self.queue[2].id }; seek(to: 8.8)
        check("fondu complet", await until(8) { self.index == 2 && self.fadingOut == nil && self.position > 3 && self.nodes[self.active].volume == 1 })
        s.crossfadeSec = 0
        moveQueue(from: IndexSet(integer: 0), to: 5); check("file déplacée : même morceau", current?.song.id == t[2].id && index == 1)
        remove(queue[0]); check("titre retiré : même morceau", current?.song.id == t[2].id && index == 0 && queue.count == 4)
        shuffle = true; check("aléatoire : même morceau", current?.song.id == t[2].id && index == 0)
        shuffle = false; check("ordre d'origine rendu", queue.map(\.song.id) == [t[2], t[3], t[4], t[0]].map(\.id))
        playNow(t[1]); check("jouer tout de suite", await until(2) { self.current?.song.id == t[1].id && self.position > 0.1 } && queue.count == 5)
        play([broken, t[0]]); check("morceau abîmé : le suivant", await until(5) { self.index == 1 && self.isPlaying && self.position > 0.1 })
        play([broken]); check("seul morceau abîmé : arrêt et message", await until(3) { !self.isPlaying && self.error != nil })
        play([t[0]]); _ = await until(2) { self.position > 1 }
        let at = position
        NotificationCenter.default.post(name: AVAudioSession.mediaServicesWereResetNotification, object: nil); await wait(1.5)
        check("services audio réinitialisés : ça repart", isPlaying && position > at && position < at + 4)
        NotificationCenter.default.post(name: .AVAudioEngineConfigurationChange, object: engine); await wait(1)
        check("sortie audio changée : ça continue", isPlaying && position > at + 0.5)
        pause(); NotificationCenter.default.post(name: .AVAudioEngineConfigurationChange, object: engine)
        let p0 = position; play(); check("changée en pause : reprise au même endroit", await until(2) { self.position > p0 && self.position < p0 + 2.5 })
        let before = app.history.stat(t[4].id)?.count ?? 0
        s.speed = 2; applyEffects(); play([t[4]]); await wait(4.5)
        check("écoute comptée une fois à vitesse 2", (app.history.stat(t[4].id)?.count ?? 0) == before + 1)
        s.speed = 1; applyEffects(); pause(); await wait(1.2); Storage.flush()
        check("file enregistrée", ((try? Data(contentsOf: queueFile)).flatMap { try? JSONDecoder().decode(Saved.self, from: $0) })?.queue.first?.song.id == t[4].id)
        print("MELOTEST audit terminé : \(n - bad)/\(n)")
    }
}
#endif
