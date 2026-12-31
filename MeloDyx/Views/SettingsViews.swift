import MeloKit
import SwiftUI
import UserNotifications
import UniformTypeIdentifiers

struct SettingsView: View {
    @Environment(AppModel.self) private var app
    /// Pour recompter les titres retirés quand la liste est vidée.
    @AppStorage(RemovedList.purgeKey) private var removedPurgedAt = 0.0
    #if DEBUG
    /// Captures du simulateur : -meloEcran retires ouvre directement « Titres retirés ».
    @State private var debugRemoved = CommandLine.arguments.contains("retires")
    @State private var debugDuplicates = CommandLine.arguments.contains("doublons")
    #endif

    var body: some View {
        @Bindable var s = app.settings
        List {
            Section {
                NavigationLink { DevicesView() } label: {
                    Label { VStack(alignment: .leading) {
                        Text("Mes appareils")
                        Text(app.sync.peers.isEmpty ? "Synchroniser avec Android, Mac, PC…" : app.sync.peers.map(\.name).joined(separator: ", "))
                            .font(.caption).foregroundStyle(.secondary)
                    } } icon: { Image(systemName: "arrow.triangle.2.circlepath") }
                }
                NavigationLink { DomoTechView() } label: {
                    Label { VStack(alignment: .leading) {
                        Text("DomoTech (statistiques sur l'ordinateur)")
                        Text(app.domotech.computers.isEmpty ? "Pas encore jumelé" : app.domotech.computers.map(\.name).joined(separator: ", "))
                            .font(.caption).foregroundStyle(.secondary)
                    } } icon: { Image(systemName: "chart.bar.doc.horizontal") }
                }
            }
            Section("Lecture") {
                Picker("Fondu enchaîné", selection: $s.crossfadeSec) {
                    Text("Désactivé").tag(0)
                    ForEach([3, 5, 8, 10, 12], id: \.self) { Text("\($0) s").tag($0) }
                }
                Toggle("Égaliseur de volume (même niveau sonore)", isOn: $s.normalize)
                Toggle("Lecture automatique quand la file se termine (∞)", isOn: $s.autoplay)
                Toggle("Aléatoire + découvertes", isOn: $s.shuffleDiscoveries)
                Toggle("Paroles (LRCLIB)", isOn: $s.lyrics)
                NavigationLink { EqualizerView() } label: { LabeledContent("Égaliseur", value: s.eqEnabled ? s.eqPreset.label : "Désactivé") }
            }
            Section {
                DownloadAllMissingRow()
            } footer: {
                Text("Tous les titres de tes playlists et favoris absents de l'\(DeviceWord.name), et tous les morceaux de tes appareils jumelés : d'abord par le Wi-Fi depuis tes appareils, puis sur internet pour le reste (selon « Titres manquants » dans Mes appareils). Un titre déjà présent n'est jamais retéléchargé.")
            }
            Section("Téléchargements") {
                Toggle("Seulement en Wi-Fi", isOn: $s.wifiOnly).onChange(of: s.wifiOnly) { _, _ in app.downloads.pump() }
                Stepper("\(s.parallelDownloads) à la fois", value: $s.parallelDownloads, in: 1...6)
                NavigationLink { DownloadsView() } label: { LabeledContent("À télécharger", value: "\(TransferMonitor.shared.waiting(app.downloads.jobs).count + TransferMonitor.shared.remaining.count)") }
                Text("Format : M4A (son d'origine de YouTube, lu partout sur iPhone et Mac). Les fichiers sont dans l'app Fichiers › Sur mon \(DeviceWord.name) › MéloDyx.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section("Bibliothèque") {
                NavigationLink { StorageView() } label: { Text("Stockage, doublons, libérer de la place") }
                NavigationLink { RemovedTracksView() } label: {
                    LabeledContent("Titres retirés des playlists", value: "\(RemovedList(app).count)")
                }
                NavigationLink { RecapView() } label: { Text("Ton récap d'écoute") }
                NavigationLink { HistorySettings() } label: { Text("Historique d'écoute") }
            }
            Section("Siri") {
                NavigationLink { SiriHelpView() } label: { Text("Lancer la musique à la voix") }
            }
            Section("Comptes") {
                NavigationLink { ScrobbleView() } label: { Text("ListenBrainz et Last.fm") }
            }
            Section("Sauvegarde") {
                NavigationLink { BackupView() } label: { Text("Sauvegarder, restaurer, fusionner") }
            }
            Section("Apparence") {
                Picker("Thème", selection: $s.theme) { ForEach(ThemeMode.allCases, id: \.self) { Text($0.label).tag($0) } }
            }
            Section {
                LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")
                Link("Code source (GPL-3.0)", destination: URL(string: "https://github.com/TmzVQS/MeloDyx")!)
                Text("Aucune pub, aucun pistage. Les mises à jour arrivent par Mac Wi-Fi Signer, qui reconstruit l'appli sur ton Mac.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Réglages")
        #if DEBUG
        .navigationDestination(isPresented: $debugRemoved) { RemovedTracksView() }
        .navigationDestination(isPresented: $debugDuplicates) { DuplicatesView() }
        #endif
    }
}

// MARK: - Mes appareils (synchronisation)

struct DevicesView: View {
    @Environment(AppModel.self) private var app
    @State private var forgetting: Peer?

    var body: some View {
        @Bindable var s = app.settings
        List {
            Section {
                TextField("Nom de cet appareil", text: $s.deviceName)
                Toggle("Synchroniser automatiquement", isOn: $s.sync.enabled)
            } footer: { Text("Playlists, favoris, historique et corrections sont fusionnés entre tes appareils : rien n'est remplacé, ce qui manque d'un côté est repris de l'autre. Les réglages de chaque appareil ne concernent que l'échange des morceaux.") }

            // Un bloc par appareil, un réglage par ligne : les deux interrupteurs ne sont plus collés
            ForEach(app.sync.peers) { p in
                Section {
                    HStack(spacing: 12) {
                        Image(systemName: icon(p.platform)).font(.title2).foregroundStyle(Color.accentColor).frame(width: 32)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(p.name).font(.headline)
                            Text(state(p)).font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        if case .syncing = app.sync.states[p.id] { ProgressView() } else {
                            Button { Task { await app.sync.syncNow(p) } } label: { Image(systemName: "arrow.triangle.2.circlepath").frame(minWidth: 28, minHeight: 28) }
                                .buttonStyle(.bordered).accessibilityLabel("Synchroniser avec \(p.name)")
                        }
                    }
                    Toggle("Envoyer mes morceaux", isOn: Binding(get: { p.send }, set: { app.sync.setExchange(p.id, send: $0, receive: p.receive) }))
                    Toggle("Recevoir ses morceaux", isOn: Binding(get: { p.receive }, set: { app.sync.setExchange(p.id, send: p.send, receive: $0) }))
                    Button("Oublier cet appareil", role: .destructive) { forgetting = p }
                }
            }

            Section {
                Button { app.sheet = .pairingCode } label: { Label("Afficher mon QR code", systemImage: "qrcode") }
                Button { app.sheet = .scan(.device) } label: { Label("Scanner un QR code", systemImage: "qrcode.viewfinder") }
            } header: { Text("Jumeler un appareil") }

            Section {
                Picker("Titres manquants", selection: $s.sync.source) {
                    ForEach(TrackSource.allCases, id: \.self) { Text($0.label).tag($0) }
                }
                Picker("Recevoir", selection: $s.sync.scope) {
                    ForEach(TrackScope.allCases, id: \.self) { Text($0.label).tag($0) }
                }
            } header: { Text("Morceaux") } footer: {
                Text("« Par le Wi-Fi seulement » : rien n'est téléchargé sur internet par l'\(DeviceWord.name), les morceaux arrivent de ton ordinateur ou de ton téléphone Android quand vous êtes sur le même Wi-Fi.")
            }
            if !app.sync.log.isEmpty {
                Section("Journal") {
                    ForEach(Array(app.sync.log.enumerated()), id: \.offset) { Text($1).font(.caption.monospaced()) }
                }
            }
        }
        .navigationTitle("Mes appareils")
        .confirmationDialog("Oublier \(forgetting?.name ?? "cet appareil") ?", isPresented: Binding(get: { forgetting != nil }, set: { if !$0 { forgetting = nil } }),
                            titleVisibility: .visible) {
            Button("Oublier", role: .destructive) { if let p = forgetting { app.sync.forget(p) }; forgetting = nil }
        } message: { Text("Il ne se synchronisera plus avec cet \(DeviceWord.name). Les morceaux déjà reçus restent.") }
    }

    private func icon(_ platform: String) -> String {
        switch platform.lowercased() {
        case "android": "candybarphone"; case "ios": "iphone"; case "ipados": "ipad"; case "macos": "desktopcomputer"
        case "windows", "linux": "pc"; default: "display"
        }
    }

    private func state(_ p: Peer) -> String {
        switch app.sync.states[p.id] {
        case .syncing(let s): return s
        case .failed(let e): return "⚠️ " + e
        case .ok(let d): return "Synchronisé \(d.formatted(.relative(presentation: .named)))"
        default: return p.lastSync.map { "Dernière synchro \($0.formatted(.relative(presentation: .named)))" } ?? "Jamais synchronisé"
        }
    }
}

// MARK: - DomoTech

struct DomoTechView: View {
    @Environment(AppModel.self) private var app
    var body: some View {
        @Bindable var s = app.settings
        List {
            Section {
                Text("MeloDyx envoie lui-même tes statistiques d'écoute à DomoTech sur ton ordinateur (Mac, Linux, Windows), par le Wi-Fi de la maison : pas besoin de DomoTech sur l'\(DeviceWord.name). Si tu as aussi MeloDyx sur Android, l'ordinateur réunit les écoutes des deux.")
                    .font(.callout)
            }
            Section("Ordinateurs") {
                if app.domotech.computers.isEmpty { Text("Aucun").foregroundStyle(.secondary) }
                ForEach(app.domotech.computers) { c in
                    VStack(alignment: .leading, spacing: 3) {
                        Text(c.name).font(.headline)
                        if let e = c.lastError { Text("⚠️ " + e).font(.caption).foregroundStyle(.orange) }
                        else if let d = c.lastSent { Text("Envoyé \(d.formatted(.relative(presentation: .named)))").font(.caption).foregroundStyle(.secondary) }
                    }
                    .swipeActions { Button("Oublier", role: .destructive) { app.domotech.forget(c) } }
                }
                Button { app.sheet = .scan(.domotech) } label: { Label("Jumeler un ordinateur (QR code de DomoTech)", systemImage: "qrcode.viewfinder") }
            }
            Section {
                Toggle("Envoyer automatiquement (une fois par jour)", isOn: $s.sendToDomoTech)
                Button { app.domotech.sendNow() } label: {
                    if app.domotech.sending { ProgressView() } else { Label("Envoyer maintenant", systemImage: "paperplane") }
                }
                .disabled(app.domotech.computers.isEmpty)
            } footer: { Text("Envoyé chiffré (HTTPS, certificat de l'ordinateur vérifié), jamais par la 4G.") }
        }
        .navigationTitle("DomoTech")
    }
}

// MARK: - Égaliseur

struct EqualizerView: View {
    @Environment(AppModel.self) private var app
    var body: some View {
        @Bindable var s = app.settings
        Form {
            Toggle("Égaliseur", isOn: $s.eqEnabled)
            Picker("Préréglage", selection: $s.eqPreset) { ForEach(EQPreset.allCases, id: \.self) { Text($0.label).tag($0) } }
            if s.eqPreset == .CUSTOM {
                ForEach(0..<10, id: \.self) { i in
                    let f = EQPreset.frequencies[i]
                    HStack {
                        Text(f >= 1000 ? "\(Int(f / 1000)) kHz" : "\(Int(f)) Hz").frame(width: 60, alignment: .leading).font(.caption)
                        Slider(value: Binding(get: { s.eqCustom[i] }, set: { s.eqCustom[i] = $0; app.player.applyEffects() }), in: -12...12)
                        Text(String(format: "%+.0f", s.eqCustom[i])).font(.caption.monospacedDigit()).frame(width: 30)
                    }
                }
            }
            Section("Renfort des basses") {
                Slider(value: $s.bassBoost, in: 0...12)
            }
            Section("Vitesse") {
                Slider(value: $s.speed, in: 0.5...2, step: 0.05) { Text("Vitesse") }
                Text(String(format: "%.3g× (la hauteur de la voix ne change pas)", s.speed)).font(.caption).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Égaliseur")
        .onChange(of: s.eqEnabled) { _, _ in app.player.applyEffects() }
        .onChange(of: s.eqPreset) { _, _ in app.player.applyEffects() }
        .onChange(of: s.bassBoost) { _, _ in app.player.applyEffects() }
        .onChange(of: s.speed) { _, _ in app.player.applyEffects() }
    }
}

// MARK: - Téléchargements

/// Ce qui arrive des autres appareils par le Wi-Fi : avancement, morceaux en cours, et ce qui se passe en arrière-plan.
private struct TransfersSection: View {
    var body: some View {
        let t = TransferMonitor.shared
        Section {
            if !t.remaining.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text("\(t.received) reçus sur \(t.total)").font(.headline).monospacedDigit()
                    ProgressView(value: Double(t.received + t.failed), total: Double(max(1, t.total)))
                }
                .padding(.vertical, 4)
                ForEach(t.active) { a in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(a.title).lineLimit(1)
                            Text(a.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer()
                        ProgressView(value: min(1, a.progress)).frame(width: 60)
                    }
                }
                NavigationLink { IncomingTracksView() } label: { LabeledContent("Morceaux à venir", value: "\(t.remaining.count)") }
            }
            if t.notificationsOff {
                Button {
                    Task {
                        // Jamais demandé : la question d'iOS ; déjà refusé : la page de réglages
                        let ok = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
                        if !ok, let u = URL(string: UIApplication.openNotificationSettingsURLString) { await UIApplication.shared.open(u) }
                        await t.checkNotifications()
                    }
                } label: {
                    Label("Les notifications sont coupées : touche ici pour voir la réception quand MéloDyx est fermé.", systemImage: "bell.slash")
                        .font(.callout).foregroundStyle(.orange)
                }
            }
            if t.sending > 0 { LabeledContent("À envoyer à tes appareils", value: "\(t.sending)") }
            if t.failed > 0 {
                Text("\(t.failed) pas reçu(s) : redemandés à la prochaine synchronisation.").font(.caption).foregroundStyle(.orange)
            }
        } header: { Text("Depuis tes appareils").task { await t.checkNotifications() } } footer: {
            Text("Ça continue tout seul, même écran verrouillé ou dans une autre appli, tant que l'autre appareil est allumé sur le même Wi-Fi. Ne ferme pas MéloDyx en le balayant vers le haut : iOS arrêterait tout.")
        }
    }
}

private struct IncomingTracksView: View {
    var body: some View {
        List(TransferMonitor.shared.remaining, id: \.id) { i in
            VStack(alignment: .leading, spacing: 2) {
                Text(i.title).lineLimit(1)
                Text(i.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .navigationTitle("Morceaux à venir")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// La liste « À télécharger » (onglet) : ce que l'ordinateur télécharge pour l'iPhone, modifiable ;
/// en attendant, chaque titre s'écoute en ligne.
struct DownloadsView: View {
    @Environment(AppModel.self) private var app
    @State private var givingUp: DownloadJob?
    var body: some View {
        let d = app.downloads!
        let byComputer = app.settings.sync.source != .internet
        let t = TransferMonitor.shared
        let waiting = t.waiting(d.jobs)
        List {
            if !t.remaining.isEmpty || t.sending > 0 { TransfersSection() }
            if let b = d.blockedUntil, b > Date(), !d.jobs.isEmpty {
                Section {
                    Label("YouTube demande de confirmer que tu n'es pas un robot. Nouvel essai tout seul à \(b.formatted(date: .omitted, time: .shortened)).", systemImage: "exclamationmark.triangle.fill")
                        .font(.callout).foregroundStyle(.orange)
                    Button("Réessayer maintenant") { d.retryFailed() }
                }
            }
            Section {
                if byComputer {
                    if app.sync.downloaders.isEmpty {
                        Label("Jumelle MeloDyx sur ton ordinateur (Réglages › Mes appareils) : c'est lui qui télécharge, puis envoie les morceaux à l'\(DeviceWord.name) par le Wi-Fi.", systemImage: "desktopcomputer")
                            .font(.callout).foregroundStyle(.secondary)
                    }
                    ForEach(app.sync.downloaders) { p in
                        HStack {
                            Image(systemName: "desktopcomputer").foregroundStyle(.secondary)
                            VStack(alignment: .leading) {
                                Text(p.name)
                                Text(status(p)).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            }
                        }
                        if let a = app.sync.alerts[p.id] {
                            Label(a.message, systemImage: "exclamationmark.triangle.fill")
                                .font(.callout).foregroundStyle(.orange)
                        }
                    }
                    if !d.jobs.isEmpty && !app.sync.downloaders.isEmpty {
                        Button { Task { await app.sync.askComputers(force: true); await app.sync.syncAllSoon(reason: "à télécharger") } } label: {
                            Label("Envoyer la liste maintenant", systemImage: "paperplane")
                        }
                    }
                } else {
                    Toggle("En pause", isOn: Binding(get: { app.settings.downloadsPaused }, set: { d.setPaused($0) }))
                    if app.settings.wifiOnly && !d.onWiFi { Label("En attente du Wi-Fi", systemImage: "wifi.slash").foregroundStyle(.orange) }
                }
            } footer: {
                if byComputer { Text("Dès que l'\(DeviceWord.name) et l'ordinateur sont sur le même Wi-Fi, l'ordinateur télécharge la liste et envoie les morceaux. Ils s'écoutent en ligne en attendant.") }
                if app.settings.sync.source != .wifi && !d.jobs.isEmpty {
                    Text("Téléchargés par l'\(DeviceWord.name) lui-même : garde MéloDyx ouvert. Si tu le quittes, ça s'arrête au bout d'environ 30 secondes et ça reprend à ton retour.")
                }
            }
            Section {
                if d.jobs.isEmpty && t.remaining.isEmpty {
                    Placeholder(icon: "checkmark.circle", title: "Rien à télécharger", text: "Choisis « Télécharger » sur un titre, un album ou une playlist.")
                }
                ForEach(waiting) { j in
                    Button { play(j) } label: {
                        HStack {
                            CoverView(song: j.song, size: 44)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(j.song.title).lineLimit(1).foregroundStyle(.primary)
                                Text("\(j.song.artist) · \(label(j.state))").font(.caption).foregroundStyle(j.failed ? Color.orange : .secondary).lineLimit(3)
                            }
                            Spacer()
                            if case .downloading = j.state { ProgressView(value: d.progress[j.id] ?? 0).frame(width: 60) }
                        }
                    }
                    .buttonStyle(.plain)
                    .contextMenu { SongMenuItems(song: j.song, playlistID: nil) }
                    .swipeActions { Button("Retirer", role: .destructive) { d.cancel(j.id) } }
                    if j.failed {
                        HStack(spacing: 20) {
                            Button("Réessayer") { d.retry(j.id) }
                            Spacer()
                            Button("Ne plus demander", role: .destructive) { givingUp = j }
                        }
                        .font(.subheadline).buttonStyle(.borderless)
                    }
                }
            } header: {
                if !waiting.isEmpty { Text("À télécharger · \(waiting.count) titre(s)") }
            }
        }
        .confirmationDialog("Ne plus demander « \(givingUp?.song.title ?? "") » ?", isPresented: Binding(get: { givingUp != nil }, set: { if !$0 { givingUp = nil } }),
                            titleVisibility: .visible, presenting: givingUp) { j in
            Button("Retirer de mes playlists", role: .destructive) { d.giveUp(j.id) }
        } message: { _ in Text("Il est retiré de toutes tes playlists et de tes favoris, ici et sur tes autres appareils.") }
        .navigationTitle("À télécharger")
        .toolbar {
            if !d.jobs.isEmpty {
                Menu {
                    Button { play(nil) } label: { Label("Tout écouter", systemImage: "play.fill") }
                    if d.jobs.contains(where: \.failed) {
                        Button { d.retryFailed() } label: { Label("Réessayer les échecs", systemImage: "arrow.clockwise") }
                    }
                    Button(role: .destructive) { d.cancelAll() } label: { Label("Tout retirer", systemImage: "trash") }
                } label: { Image(systemName: "ellipsis.circle") }
            }
        }
    }

    /// Écoute en ligne en attendant le fichier.
    private func play(_ j: DownloadJob?) {
        let songs = app.downloads.jobs.map(\.song)
        let i = j.flatMap { j in songs.firstIndex { $0.id == j.id } } ?? 0
        app.player.play(songs, startAt: i)
    }

    private func status(_ p: Peer) -> String {
        switch app.sync.states[p.id] {
        case .syncing(let s): return s
        case .failed(let e): return "Pas joignable pour l'instant (\(e))"
        case .ok(let t): return "Vu \(t.formatted(.relative(presentation: .named)))"
        default: return p.lastSeen.map { "Vu \($0.formatted(.relative(presentation: .named)))" } ?? "Pas encore vu sur ce Wi-Fi"
        }
    }

    private func label(_ s: DownloadJob.State) -> String {
        switch s {
        case .waiting: "En attente"
        case .downloading: "En cours"
        case .tagging: "Pochette et infos…"
        case .failed(let e): "Échec : \(e)"
        case .waitingForDevice: "Attend ton ordinateur"
        case .waitingForWiFi: "Attend le Wi-Fi"
        case .requested(let n): "Demandé à \(n)"
        }
    }
}

// MARK: - Stockage

/// Espace utilisé, doublons, « libérer de la place ».
struct StorageView: View {
    @Environment(AppModel.self) private var app
    @State private var cache: Int64 = 0
    @State private var free: Int64 = 0
    @State private var dups = 0
    @State private var unused: [LocalTrack] = []
    @State private var askFree = false

    var body: some View {
        let tracks = app.library.tracks
        let byFormat = Dictionary(grouping: tracks, by: \.formatLabel).mapValues { $0.reduce(Int64(0)) { $0 + $1.sizeBytes } }
        List {
            Section("Espace") {
                LabeledContent("Morceaux (\(tracks.count))", value: app.library.totalBytes.fileSize)
                ForEach(byFormat.sorted { $0.value > $1.value }, id: \.key) { LabeledContent("  \($0.key)", value: $0.value.fileSize) }
                LabeledContent("Cache d'écoute et pochettes", value: cache.fileSize)
                LabeledContent("Libre sur l'\(DeviceWord.name)", value: free.fileSize)
                Button("Vider le cache") { Task { await app.player.source.clear(); app.covers.clearCache(); await measure() } }
            }
            Section {
                NavigationLink { DuplicatesView() } label: {
                    LabeledContent("Choisir les fichiers à garder", value: dups == 0 ? "aucun doublon" : "\(dups)")
                }
            } header: { Text("Doublons") }
            Section {
                Text("\(unused.count) morceaux plus écoutés depuis 6 mois et dans aucune playlist (\(unused.reduce(Int64(0)) { $0 + $1.sizeBytes }.fileSize)).")
                if !unused.isEmpty {
                    Button("Libérer de la place", role: .destructive) { askFree = true }
                }
            } header: { Text("Libérer de la place") }
        }
        .navigationTitle("Stockage")
        .confirmationDialog("Supprimer ces \(unused.count) morceaux ?", isPresented: $askFree, titleVisibility: .visible) {
            Button("Supprimer", role: .destructive) { app.deleteTracks(Set(unused.map(\.id))) }
            Button("Annuler", role: .cancel) {}
        } message: { Text("Ils seront aussi supprimés de tes appareils jumelés.") }
        .task { await measure() }
        .task(id: app.library.revision) {
            let all = app.library.displayTracks
            let n = await Task.detached(priority: .userInitiated) { DuplicateGroup.find(all).count }.value
            guard !Task.isCancelled else { return }
            dups = n
            unused = freeable()
        }
    }

    private func measure() async {
        cache = await app.player.source.size + app.covers.cacheSize
        free = Int64((try? URL(fileURLWithPath: NSHomeDirectory()).resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage) ?? 0)
    }

    private func freeable() -> [LocalTrack] {
        // Playlists de la corbeille comprises (on peut encore les restaurer), et le même son sous un autre identifiant
        let songs = (app.playlists.all + app.playlists.trash).flatMap { $0.entries.map(\.song) }
        let inPlaylists = Set(songs.map(\.id)).union(songs.compactMap { app.library.track(for: $0)?.id })
        let limit = nowMillis() - 182 * 86_400_000
        return app.library.tracks.filter { t in
            !inPlaylists.contains(t.id) && t.addedAt < limit && (app.history.stat(t.id)?.lastPlayed ?? 0) < limit
        }
    }
}

/// Doublons : pour chaque titre en plusieurs fichiers, on choisit lesquels garder (pochette, album, durée, qualité).
/// Les copies du même enregistrement sont cochées d'avance, jamais une autre version (live, remix…).
struct DuplicatesView: View {
    @Environment(AppModel.self) private var app
    @State private var groups: [DuplicateGroup]?
    @State private var toDelete: Set<String> = []
    @State private var ask = false

    var body: some View {
        let list = groups ?? []
        let selected = list.flatMap(\.tracks).filter { toDelete.contains($0.id) }
        let size = selected.reduce(Int64(0)) { $0 + $1.sizeBytes }.fileSize
        List {
            if groups != nil && list.isEmpty {
                ContentUnavailableView("Aucun doublon", systemImage: "checkmark.circle", description: Text("Chaque titre n'est présent qu'une fois."))
            }
            if !list.isEmpty {
                Section {} footer: { Text("Touche un fichier pour le garder ou l'effacer. Le bouton ▶ le fait écouter.") }
            }
            ForEach(list) { g in
                Section {
                    ForEach(g.tracks) { row($0, in: g) }
                } header: {
                    Text(g.best.title).lineLimit(1)
                } footer: {
                    if g.versions { Text("Durées différentes : sûrement d'autres versions (live, remix…).") }
                }
            }
        }
        .navigationTitle("Doublons")
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            if !selected.isEmpty {
                Button(role: .destructive) { ask = true } label: {
                    Text("Effacer \(selected.count) fichier(s) · \(size)").frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent).controlSize(.large).tint(.red).padding()
            }
        }
        .confirmationDialog("Effacer \(selected.count) fichier(s) ?", isPresented: $ask, titleVisibility: .visible) {
            Button("Effacer", role: .destructive) { erase() }
        } message: {
            Text("Ils seront aussi effacés de tes appareils jumelés. Tes playlists et ton historique passent sur le fichier gardé.")
        }
        .task(id: app.library.revision) { await refresh() }
    }

    private func row(_ t: LocalTrack, in g: DuplicateGroup) -> some View {
        let gone = toDelete.contains(t.id)
        return HStack(spacing: 12) {
            Button { toggle(t, in: g) } label: {
                HStack(spacing: 12) {
                    CoverView(song: t.song, local: t, size: 56)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(t.title).lineLimit(2).strikethrough(gone)
                        Text(t.album.isEmpty ? t.artist : "\(t.artist) · \(t.album)").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        Text("\(t.durationSec / 60):\(String(format: "%02d", t.durationSec % 60)) · \(t.formatLabel) · \(t.sizeBytes.fileSize)")
                            .font(.caption2).foregroundStyle(.secondary)
                        Text(gone ? "À effacer" : "À garder").font(.caption2.weight(.semibold)).foregroundStyle(gone ? Color.red : Color.green)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: gone ? "trash.circle.fill" : "checkmark.circle.fill").font(.title2).foregroundStyle(gone ? Color.red : Color.green)
                }
                .opacity(gone ? 0.6 : 1)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Button { app.player.play([t.song]) } label: { Image(systemName: "play.circle").font(.title2) }
                .buttonStyle(.borderless).accessibilityLabel("Écouter")
        }
    }

    /// Toujours au moins un fichier gardé. Avec deux fichiers, effacer celui qu'on gardait fait garder l'autre.
    private func toggle(_ t: LocalTrack, in g: DuplicateGroup) {
        if toDelete.contains(t.id) { toDelete.remove(t.id); return }
        let others = g.tracks.filter { $0.id != t.id }
        if others.allSatisfy({ toDelete.contains($0.id) }) {
            guard others.count == 1 else { app.say("Garde au moins un fichier"); return }
            toDelete.remove(others[0].id)
        }
        toDelete.insert(t.id)
    }

    /// Les choix déjà faits restent quand la bibliothèque change.
    private func refresh() async {
        let all = app.library.displayTracks
        let found = await Task.detached(priority: .userInitiated) { DuplicateGroup.find(all) }.value
        guard !Task.isCancelled else { return }
        let known = Set((groups ?? []).flatMap(\.tracks).map(\.id))
        var next = Set<String>()
        for g in found {
            let ids = Set(g.tracks.map(\.id))
            let seen = !ids.isDisjoint(with: known)
            let marked = seen ? toDelete.intersection(ids) : g.suggested
            if marked.count < ids.count { next.formUnion(marked) }
        }
        toDelete = next
        groups = found
    }

    private func erase() {
        var gone = Set<String>()
        var swaps: [String: PlaylistEntry] = [:]
        for g in groups ?? [] {
            for t in g.tracks where toDelete.contains(t.id) {
                guard let kept = g.replacement(for: t, deleting: toDelete) else { continue }
                gone.insert(t.id)
                swaps[t.id] = kept.entry
                app.history.relink(t.id, to: kept.id)
            }
        }
        guard !gone.isEmpty else { return }
        for p in app.playlists.all where !p.isSmart && p.entries.contains(where: { gone.contains($0.id) }) { app.playlists.swap(p.id, swaps) }
        app.deleteTracks(gone)
    }
}

// MARK: - Historique

struct HistorySettings: View {
    @Environment(AppModel.self) private var app
    @State private var confirm: (String, Millis)?
    var body: some View {
        List {
            LabeledContent("Écoutes enregistrées", value: "\(app.history.listens.count)")
            LabeledContent("Titres", value: "\(app.history.stats.count)")
            Section("Effacer") {
                Button("La dernière heure", role: .destructive) { confirm = ("la dernière heure", nowMillis() - 3_600_000) }
                Button("Aujourd'hui", role: .destructive) { confirm = ("aujourd'hui", Millis(Calendar.current.startOfDay(for: Date()).timeIntervalSince1970 * 1000)) }
                Button("Tout l'historique", role: .destructive) { confirm = ("tout l'historique", 0) }
            }
            Text("L'historique reste sur tes appareils (et passe à DomoTech pour les statistiques si tu l'as jumelé).").font(.caption).foregroundStyle(.secondary)
        }
        .navigationTitle("Historique")
        .confirmationDialog("Effacer \(confirm?.0 ?? "") ?", isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }), titleVisibility: .visible) {
            Button("Effacer", role: .destructive) { if let c = confirm { let n = app.history.clear(since: c.1); app.say("\(n) écoute(s) effacée(s)") } }
        }
    }
}

// MARK: - ListenBrainz et Last.fm

struct ScrobbleView: View {
    @Environment(AppModel.self) private var app
    @State private var accounts = Scrobbler.Accounts()
    @State private var lbToken = ""
    @State private var key = ""
    @State private var secret = ""
    @State private var user = ""
    @State private var password = ""
    @State private var message: String?

    var body: some View {
        Form {
            Section {
                if accounts.listenBrainzOn {
                    LabeledContent("Connecté", value: accounts.listenBrainzUser)
                    Button("Se déconnecter", role: .destructive) { Task { await app.scrobbler.logoutListenBrainz(); await reload() } }
                } else {
                    SecureField("Jeton (listenbrainz.org › Paramètres)", text: $lbToken)
                    Button("Connecter") { Task { do { _ = try await app.scrobbler.setListenBrainz(token: lbToken); await reload() } catch { message = error.localizedDescription } } }
                        .disabled(lbToken.isEmpty)
                }
            } header: { Text("ListenBrainz (gratuit)") }
            Section {
                if accounts.lastFmOn {
                    LabeledContent("Connecté", value: accounts.lastFmUser)
                    Button("Se déconnecter", role: .destructive) { Task { await app.scrobbler.logoutLastFm(); await reload() } }
                } else {
                    TextField("Clé d'API", text: $key).textInputAutocapitalization(.never)
                    SecureField("Secret partagé", text: $secret)
                    TextField("Utilisateur", text: $user).textInputAutocapitalization(.never)
                    SecureField("Mot de passe (sert une fois, jamais gardé)", text: $password)
                    Button("Connecter") {
                        Task { do { try await app.scrobbler.loginLastFm(apiKey: key, secret: secret, user: user, password: password); password = ""; await reload() } catch { message = error.localizedDescription } }
                    }
                    .disabled(key.isEmpty || secret.isEmpty || user.isEmpty || password.isEmpty)
                }
            } header: { Text("Last.fm") } footer: { Text("Last.fm demande un abonnement Pro pour créer une clé d'API.") }
            if let message { Text(message).foregroundStyle(.orange) }
        }
        .navigationTitle("Envoi des écoutes")
        .task { await reload() }
    }

    private func reload() async { accounts = await app.scrobbler.accounts }
}

// MARK: - Sauvegarde

struct BackupView: View {
    @Environment(AppModel.self) private var app
    @State private var importing = false
    @State private var merge = true
    @State private var exportURL: URL?

    var body: some View {
        @Bindable var s = app.settings
        Form {
            Section {
                Toggle("Sauvegarde automatique chaque jour", isOn: $s.autoBackup)
                if let d = s.lastAutoBackup { LabeledContent("Dernière", value: d.formatted(date: .abbreviated, time: .shortened)) }
                Text("Dans l'app Fichiers › Sur mon \(DeviceWord.name) › MéloDyx › Sauvegardes (les 7 dernières).").font(.caption).foregroundStyle(.secondary)
            }
            Section {
                Button { exportURL = makeExport() } label: { Label("Exporter une sauvegarde", systemImage: "square.and.arrow.up") }
                if let exportURL { ShareLink(item: exportURL) { Label("Partager \(exportURL.lastPathComponent)", systemImage: "doc") } }
            }
            Section {
                Picker("Mode", selection: $merge) {
                    Text("Fusionner (rien n'est perdu)").tag(true)
                    Text("Restaurer (comme sur Android)").tag(false)
                }
                .pickerStyle(.inline)
                Button { importing = true } label: { Label("Choisir une sauvegarde…", systemImage: "square.and.arrow.down") }
            } header: { Text("Restaurer") } footer: {
                Text("Fonctionne avec les sauvegardes de MeloDyx Android (MeloDyx-auto-…json) et d'un autre iPhone ou iPad. « Fusionner » réunit playlists, favoris et écoutes des deux.")
            }
        }
        .navigationTitle("Sauvegarde")
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { r in
            guard case .success(let url) = r else { return }
            let ok = url.startAccessingSecurityScopedResource()
            defer { if ok { url.stopAccessingSecurityScopedResource() } }
            do {
                let b = try BackupData.parse(try Data(contentsOf: url))
                app.importBackup(b, merge: merge)
                app.say("Sauvegarde \(merge ? "fusionnée" : "restaurée") : \(b.playlists.count) playlists, \(b.listens.count) écoutes")
            } catch { app.say(error.localizedDescription) }
        }
    }

    private func makeExport() -> URL? {
        let f = DateFormatter(); f.dateFormat = "yyyy-MM-dd"
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("MeloDyx-\(DeviceWord.name)-\(f.string(from: Date())).json")
        guard let d = try? app.exportBackup().data(), (try? d.write(to: url)) != nil else { return nil }
        return url
    }
}


/// Bouton « Télécharger tout ce qui manque » (Réglages).
struct DownloadAllMissingRow: View {
    @Environment(AppModel.self) private var app
    @State private var missing: Int?
    @State private var working = false
    @State private var result: String?

    var body: some View {
        Button {
            working = true
            Task {
                result = await app.sync.downloadAllMissing()
                missing = app.sync.missingEverywhere().count
                working = false
            }
        } label: {
            HStack {
                Label("Télécharger tout ce qui manque", systemImage: "arrow.down.circle.fill")
                Spacer()
                if working { ProgressView() } else if let missing { Text(missing == 0 ? "rien" : "\(missing)").foregroundStyle(.secondary) }
            }
        }
        .disabled(working)
        .task { missing = app.sync.missingEverywhere().count }
        if let result {
            NavigationLink { DownloadsView() } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(result).font(.subheadline)
                    Text("Voir l'avancement").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }
}

/// Titres retirés des playlists, tels que les montre l'iPhone : ceux retirés avant « Vider la liste » sont cachés
/// (ici seulement : le retrait lui-même reste, pour que la synchronisation ne les remette pas). Les doublons (une autre
/// version est encore dans la même playlist) ne sont pas proposés : ils ont leur page à part.
@MainActor
struct RemovedList {
    static let purgeKey = "retraitsVidesLe"
    typealias Item = (entry: PlaylistEntry, from: [LocalPlaylist])
    /// Retirés à la main, le morceau est encore là ou ailleurs.
    let kept: [Item]
    /// Morceaux supprimés de l'appareil (ici ou sur un autre).
    let deleted: [Item]
    let deletedAt: [String: Millis]
    var count: Int { kept.count + deleted.count }

    init(_ app: AppModel) {
        let purged = Millis(UserDefaults.standard.double(forKey: Self.purgeKey))
        let all = app.playlists.removedByTrack().compactMap { e, from -> Item? in
            let shown = from.filter { ($0.removedAt[e.id] ?? $0.updatedAt) > purged && !Self.hasOtherVersion(of: e, in: $0) }
            return shown.isEmpty ? nil : (e, shown)
        }
        let at = Dictionary(app.deletedTracks.map { ($0.id, $0.at) }, uniquingKeysWith: max)
        deletedAt = at
        kept = all.filter { at[$0.entry.id] == nil || app.library.contains($0.entry.id) }
        deleted = all.filter { at[$0.entry.id] != nil && !app.library.contains($0.entry.id) }
    }

    static let duplicatesPurgeKey = "doublonsVidesLe"
    /// Versions de durée différente (live, single…), vidées à part des simples copies.
    static let versionsPurgeKey = "versionsVideesLe"
    static let duplicatesDays = 30

    /// Doublons retirés, pour qui veut vraiment les deux versions : oubliés au bout de 30 jours, ou dès « Vider la liste »
    /// de leur page (comme pour les titres, le retrait lui-même reste).
    static func duplicates(_ app: AppModel) -> [Item] {
        let oldest = nowMillis() - Millis(duplicatesDays) * 86_400_000
        let copies = max(oldest, Millis(UserDefaults.standard.double(forKey: duplicatesPurgeKey)))
        let versions = max(oldest, Millis(UserDefaults.standard.double(forKey: versionsPurgeKey)))
        return app.playlists.removedByTrack().compactMap { e, from -> Item? in
            let shown = from.filter { p in
                let others = otherVersions(of: e, in: p)
                guard !others.isEmpty else { return false }
                let same = others.contains { abs($0.durationSec - e.durationSec) <= 4 }
                return (p.removedAt[e.id] ?? p.updatedAt) > (same ? copies : versions)
            }
            guard !shown.isEmpty else { return nil }
            // Retiré d'autres playlists par la même suppression (à une minute près) : remis là aussi
            func at(_ p: LocalPlaylist) -> Millis { p.removedAt[e.id] ?? p.updatedAt }
            return (e, from.filter { p in shown.contains { abs(at($0) - at(p)) < 60_000 } })
        }
    }

    private static func hasOtherVersion(of e: PlaylistEntry, in p: LocalPlaylist) -> Bool { !otherVersions(of: e, in: p).isEmpty }

    /// Les autres versions de ce titre encore dans la playlist.
    static func otherVersions(of e: PlaylistEntry, in p: LocalPlaylist) -> [PlaylistEntry] {
        let title = norm(e.title)
        return p.entries.filter { x in
            x.id != e.id && norm(x.title) == title
                && TextTools.otherVersion(title: title, artist: norm(e.artist), title: title, artist: norm(x.artist))
        }
    }

    /// Les mêmes titres sont comparés à chaque affichage : textes simplifiés gardés en mémoire.
    private static var norms: [String: String] = [:]
    private static func norm(_ s: String) -> String {
        if let n = norms[s] { return n }
        let n = TextTools.norm(s)
        norms[s] = n
        return n
    }
}

/// Les titres retirés des playlists (à la main, ici ou sur un autre appareil) : de quelles playlists, et les y remettre.
struct RemovedTracksView: View {
    @Environment(AppModel.self) private var app
    @State private var askPurge = false
    @AppStorage(RemovedList.purgeKey) private var purgedAt = 0.0
    @AppStorage(RemovedList.versionsPurgeKey) private var duplicatesPurgedAt = 0.0

    var body: some View {
        let _ = duplicatesPurgedAt
        let list = RemovedList(app)
        let duplicates = RemovedList.duplicates(app).count
        List {
            if list.count == 0 {
                ContentUnavailableView("Aucun titre retiré", systemImage: "checkmark.circle",
                                       description: Text("Aucune chanson ne manque à tes playlists."))
            }
            if !list.kept.isEmpty {
                Section {
                    Button {
                        var n = 0
                        for (e, from) in list.kept { for p in from { n += app.playlists.add(p.id, [e]) } }
                        app.say("\(n) titre(s) remis")
                    } label: { Label("Tout remettre là où c'était (\(list.kept.count))", systemImage: "arrow.uturn.backward") }
                    ForEach(list.kept, id: \.entry.id) { e, from in
                        row(e, from, detail: "Retiré de : " + from.map(\.name).joined(separator: ", "), download: false)
                    }
                } header: {
                    Text("Retirés à la main")
                }
            }
            if !list.deleted.isEmpty {
                Section {
                    Button {
                        for (e, from) in list.deleted { for p in from { app.playlists.add(p.id, [e]) } }
                        let n = app.downloads.enqueue(list.deleted.map(\.entry.song))
                        app.say("\(list.deleted.count) titre(s) remis, \(n) à télécharger")
                    } label: { Label("Tout remettre et retélécharger (\(list.deleted.count))", systemImage: "arrow.down.circle") }
                    ForEach(list.deleted, id: \.entry.id) { e, from in
                        let day = Date(timeIntervalSince1970: Double(list.deletedAt[e.id] ?? 0) / 1000).formatted(date: .abbreviated, time: .omitted)
                        row(e, from, detail: "Supprimé le \(day) · " + from.map(\.name).joined(separator: ", "), download: true)
                    }
                } header: {
                    Text("Supprimés de tes appareils")
                } footer: {
                    Text("Si tu remets un de ces morceaux, il est retéléchargé et reste dans tes playlists sur tous tes appareils. Un morceau dont tu as déjà une autre copie n'est pas retéléchargé en double.")
                }
            }
            if duplicates > 0 {
                Section {
                    NavigationLink { RemovedDuplicatesView() } label: {
                        LabeledContent("Doublons et versions retirés", value: "\(duplicates)")
                    }
                } footer: {
                    Text("Une autre version de ces titres est encore dans la même playlist.")
                }
            }
            if list.count > 0 {
                Section {
                    Button("Vider la liste", role: .destructive) { askPurge = true }
                } footer: {
                    Text("Cache ces titres de la liste sur cet \(DeviceWord.name), sans rien changer à tes playlists. Les titres retirés ensuite y apparaîtront.")
                }
            }
        }
        .navigationTitle("Titres retirés")
        .confirmationDialog("Vider la liste des titres retirés ?", isPresented: $askPurge, titleVisibility: .visible) {
            Button("Vider la liste (\(list.count))", role: .destructive) {
                purgedAt = Double(nowMillis())
                app.say("Liste vidée")
            }
        }
    }

    private func row(_ e: PlaylistEntry, _ from: [LocalPlaylist], detail: String, download: Bool) -> some View {
        NavigationLink { RemovedTrackDetail(entry: e) } label: {
            HStack(spacing: 12) {
                CoverView(song: e.song, size: 44)
                VStack(alignment: .leading, spacing: 2) {
                    Text(e.title).lineLimit(1)
                    Text(e.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    Text(detail).font(.caption2).foregroundStyle(.secondary).lineLimit(2)
                }
            }
        }
        .swipeActions {
            Button {
                let n = from.reduce(0) { $0 + app.playlists.add($1.id, [e]) }
                if download { app.downloads.enqueue([e.song]) }
                app.say("Remis dans \(n) playlist(s)" + (download ? ", en téléchargement" : ""))
            } label: { Label("Remettre", systemImage: "arrow.uturn.backward") }.tint(.accentColor)
        }
    }
}

/// Les doublons et autres versions retirés, avec la version encore là : un bouton remet et retélécharge celui qu'on veut.
private struct RemovedDuplicatesView: View {
    @Environment(AppModel.self) private var app
    @State private var askPurge = false
    @AppStorage(RemovedList.duplicatesPurgeKey) private var purgedAt = 0.0
    @AppStorage(RemovedList.versionsPurgeKey) private var versionsPurgedAt = 0.0

    var body: some View {
        let _ = versionsPurgedAt
        let items = RemovedList.duplicates(app)
        List {
            if items.isEmpty {
                ContentUnavailableView("Rien ici", systemImage: "checkmark.circle")
            } else {
                content(items)
            }
        }
        .navigationTitle("Doublons et versions")
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("Vider cette liste ?", isPresented: $askPurge, titleVisibility: .visible) {
            Button("Vider la liste (\(items.count))", role: .destructive) {
                purgedAt = Double(nowMillis())
                versionsPurgedAt = purgedAt
                app.say("Liste vidée")
            }
        }
    }

    private func time(_ s: Int) -> String { "\(s / 60):" + String(format: "%02d", s % 60) }

    @ViewBuilder private func content(_ items: [RemovedList.Item]) -> some View {
            Section {
                Button("Vider la liste", role: .destructive) { askPurge = true }
            } footer: {
                Text("Oublie ces titres sur cet \(DeviceWord.name), sans rien changer à tes playlists. Sinon, chacun disparaît tout seul \(RemovedList.duplicatesDays) jours après son retrait.")
            }
            Section {
                ForEach(items, id: \.entry.id) { e, from in
                    HStack(spacing: 12) {
                        CoverView(song: e.song, size: 56)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(e.title).lineLimit(2)
                            Text("\(e.artist) · \(time(e.durationSec))").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                            if let k = from.lazy.compactMap({ RemovedList.otherVersions(of: e, in: $0).first }).first {
                                Text("Tu as : \(k.title) · \(time(k.durationSec))").font(.caption).foregroundStyle(.green).lineLimit(2)
                            }
                            Text(from.map(\.name).joined(separator: ", ")).font(.caption2).foregroundStyle(.secondary).lineLimit(2)
                        }
                        Spacer(minLength: 0)
                        Button {
                            for p in from { app.playlists.add(p.id, [e]) }
                            app.say(app.downloads.enqueue([e.song]) > 0 ? "Remis, à télécharger" : "Remis")
                        } label: { Image(systemName: "arrow.uturn.backward.circle.fill").font(.title) }
                            .buttonStyle(.borderless).accessibilityLabel("Remettre \(e.title)")
                    }
                    .contextMenu {
                        Button { app.player.play([e.song]) } label: { Label("Écouter", systemImage: "play.fill") }
                    }
                }
            } footer: {
                Text("En vert, la version encore dans la playlist. La flèche remet l'autre à côté, dans les mêmes playlists, et la retélécharge. Appui long pour l'écouter avant.")
            }
    }
}

/// Un titre retiré : les playlists où il est (coché) ou pas, pour le remettre dans certaines ou toutes.
private struct RemovedTrackDetail: View {
    @Environment(AppModel.self) private var app
    let entry: PlaylistEntry

    var body: some View {
        let lists = app.playlists.all.filter { !$0.isFavorites && !$0.isSmart }
        let missing = lists.filter { p in !p.entries.contains { $0.id == entry.id } }
        let removedFrom = missing.filter { $0.removed.contains(entry.id) }
        List {
            Section {
                HStack(spacing: 12) {
                    CoverView(song: entry.song, size: 56)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(entry.title).font(.headline).lineLimit(2)
                        Text(entry.artist).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                Button { app.player.play([entry.song]) } label: { Label("Écouter", systemImage: "play.fill") }
            }
            if !missing.isEmpty {
                Section {
                    if !removedFrom.isEmpty {
                        Button { add(removedFrom); app.say("Remis dans \(removedFrom.count) playlist(s)") } label: {
                            Label("Remettre là où il a été retiré (\(removedFrom.count))", systemImage: "arrow.uturn.backward")
                        }
                    }
                    Button { add(missing); app.say("Ajouté à \(missing.count) playlist(s)") } label: {
                        Label("Mettre dans toutes les playlists (\(missing.count))", systemImage: "text.badge.plus")
                    }
                }
            }
            Section {
                ForEach(lists) { p in
                    let inside = p.entries.contains { $0.id == entry.id }
                    Button {
                        if inside { app.playlists.remove(p.id, ids: [entry.id]) } else { add([p]) }
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(p.name).foregroundStyle(.primary)
                                if !inside, p.removed.contains(entry.id) {
                                    Text("Retiré" + (p.removedAt[entry.id].map { " le " + Date(timeIntervalSince1970: Double($0) / 1000).formatted(date: .abbreviated, time: .shortened) } ?? ""))
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if inside { Image(systemName: "checkmark").foregroundStyle(Color.accentColor).fontWeight(.semibold) }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            } header: {
                Text("Playlists")
            } footer: {
                Text("Coche une playlist pour y mettre ce titre, décoche-la pour l'en retirer.")
            }
        }
        .navigationTitle(entry.title)
        .navigationBarTitleDisplayMode(.inline)
    }

    /// Remettre un morceau supprimé de l'appareil, c'est le vouloir de nouveau : il est retéléchargé.
    private func add(_ lists: [LocalPlaylist]) {
        for p in lists { app.playlists.add(p.id, [entry]) }
        if !app.library.contains(entry.id) { app.downloads.enqueue([entry.song]) }
    }
}
