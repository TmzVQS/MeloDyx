import AVFoundation
import CoreImage.CIFilterBuiltins
import MediaPlayer
import MeloKit
import PhotosUI
import SwiftUI

// MARK: - Ajouter à une playlist

struct AddToPlaylistSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let songs: [Song]
    /// Recherche parmi les playlists (sans tenir compte des accents ni des majuscules)
    @State private var query = ""

    var body: some View {
        let all = app.playlists.all.filter { !$0.isSmart }
        let q = query.trimmingCharacters(in: .whitespaces)
        let shown = q.isEmpty ? all : all.filter { $0.name.range(of: q, options: [.caseInsensitive, .diacriticInsensitive]) != nil }
        NavigationStack {
            List {
                Button { app.sheet = nil; DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { app.sheet = .newPlaylist(songs) } } label: {
                    Label("Nouvelle playlist", systemImage: "plus")
                }
                let already = songs.count == 1 ? Set(app.playlistNames(containing: songs[0])) : []
                if shown.isEmpty && !q.isEmpty {
                    Text("Aucune playlist ne contient « \(q) ».").foregroundStyle(.secondary)
                }
                ForEach(shown) { p in
                    Button {
                        let n = app.playlists.add(p.id, songs.map { PlaylistEntry($0) })
                        app.say(n == 0 ? "Déjà dans « \(p.name) »" : "Ajouté à « \(p.name) »")
                        dismiss()
                    } label: {
                        HStack {
                            CoverView(playlistID: p.id, size: 40, symbol: p.isFavorites ? "heart.fill" : "music.note.list")
                            Text(p.name).foregroundStyle(.primary)
                            Spacer()
                            if already.contains(p.name) { Image(systemName: "checkmark").foregroundStyle(.secondary) }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .navigationTitle("Ajouter à…")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Rechercher une playlist")
            .autocorrectionDisabled()
            .toolbar { Button("Fermer") { dismiss() } }
        }
        .presentationDetents([.medium, .large])
    }
}

struct NewPlaylistSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let songs: [Song]
    @State private var name = ""
    var body: some View {
        NavigationStack {
            Form { TextField("Nom de la playlist", text: $name) }
                .navigationTitle("Nouvelle playlist")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Créer") {
                            app.playlists.create(name, entries: songs.map { PlaylistEntry($0) })
                            app.say("« \(name) » créée"); dismiss()
                        }
                        .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
        }
        .presentationDetents([.medium])
    }
}

// MARK: - Modifier les infos d'un morceau

struct EditTrackSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let track: LocalTrack
    @State private var title = ""
    @State private var artist = ""
    @State private var album = ""
    @State private var year = ""
    @State private var photo: PhotosPickerItem?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack { Spacer(); CoverView(local: track, size: 140, corner: 12); Spacer() }
                    PhotosPicker(selection: $photo, matching: .images) { Label("Choisir une pochette", systemImage: "photo") }
                    if app.covers.hasCustomTrack(track.fileName) {
                        Button("Remettre la pochette d'origine") { app.covers.setTrackCover(track.fileName, nil) }
                    }
                }
                Section("Infos (le fichier n'est pas modifié)") {
                    TextField("Titre", text: $title)
                    TextField("Artiste", text: $artist)
                    TextField("Album", text: $album)
                    TextField("Année", text: $year).keyboardType(.numberPad)
                }
                Section {
                    LabeledContent("Fichier", value: track.fileName)
                    LabeledContent("Format", value: "\(track.formatLabel)\(track.bitrateKbps > 0 ? " · \(track.bitrateKbps) kbit/s" : "")")
                    LabeledContent("Taille", value: track.sizeBytes.fileSize)
                    Button("Remettre les infos d'origine") { app.library.resetEdit(track.fileName); dismiss() }
                }
            }
            .navigationTitle("Modifier")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("OK") {
                        let d = app.library.display(track)
                        let title = title.trimmingCharacters(in: .whitespacesAndNewlines).ifEmpty(track.title)
                        // Rien changé : pas de correction enregistrée (elle serait envoyée aux autres appareils)
                        if title == d.title && artist == d.artist && album == d.album && (Int(year) ?? 0) == d.year { dismiss(); return }
                        app.library.setEdit(track.fileName, TrackEdit(title: title == track.title ? nil : title,
                                                                       artist: artist == track.artist ? nil : artist,
                                                                       album: album == track.album ? nil : album,
                                                                       year: Int(year).flatMap { $0 == track.year ? nil : $0 }))
                        dismiss()
                    }
                }
            }
            .onAppear {
                let d = app.library.display(track)
                title = d.title; artist = d.artist; album = d.album; year = d.year > 0 ? String(d.year) : ""
            }
            .onChange(of: photo) { _, item in
                Task {
                    if let data = try? await item?.loadTransferable(type: Data.self), let img = UIImage(data: data) {
                        app.covers.setTrackCover(track.fileName, img)
                    }
                }
            }
        }
    }
}

// MARK: - Pochette de playlist

struct CoverPicker: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let playlistID: String
    @State private var photo: PhotosPickerItem?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    PhotosPicker(selection: $photo, matching: .images) { Label("Choisir une image de la galerie", systemImage: "photo.on.rectangle") }
                        .buttonStyle(.borderedProminent)
                    Button("Pochette automatique (premier titre)") { app.covers.setPlaylistCover(playlistID, nil); dismiss() }
                    Text("Ou la pochette d'un album de ta bibliothèque :").font(.headline)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 90))], spacing: 10) {
                        ForEach(app.localAlbums.prefix(60)) { a in
                            Button {
                                Task {
                                    if let img = await app.covers.image(for: a.tracks[0].song, local: a.tracks[0]) {
                                        app.covers.setPlaylistCover(playlistID, img); dismiss()
                                    }
                                }
                            } label: { CoverView(local: a.tracks[0], size: 90) }
                        }
                    }
                }
                .padding()
            }
            .navigationTitle("Pochette")
            .toolbar { Button("Fermer") { dismiss() } }
            .onChange(of: photo) { _, item in
                Task {
                    if let data = try? await item?.loadTransferable(type: Data.self), let img = UIImage(data: data) {
                        app.covers.setPlaylistCover(playlistID, img); dismiss()
                    }
                }
            }
        }
    }
}

// MARK: - Import

/// Lien YouTube, Spotify, Deezer, Apple Music, ou liste « Artiste - Titre » à coller.
struct ImportSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var text = ""
    @State private var name = ""
    @State private var download = true
    @State private var canPaste = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Lien d'une playlist, d'un album ou d'un titre", text: $link, axis: .vertical)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    // Lu seulement quand on touche le bouton : iOS demande l'autorisation à chaque lecture
                    if canPaste, link.isEmpty {
                        Button("Coller le lien copié") {
                            if let s = UIPasteboard.general.string, s.contains("://") { link = s.trimmingCharacters(in: .whitespacesAndNewlines) }
                            else { canPaste = false }
                        }
                    }
                } header: { Text("Lien") } footer: {
                    Text("YouTube, YouTube Music, Spotify (100 premiers titres sans compte), Deezer, Apple Music (playlist partagée). Chaque titre est retrouvé sur YouTube Music.")
                }
                Section {
                    TextField("Nom de la playlist", text: $name)
                    TextField("Une ligne par titre : Artiste - Titre", text: $text, axis: .vertical).lineLimit(5...12)
                } header: { Text("Ou une liste de titres") }
                Toggle("Télécharger les titres", isOn: $download)
            }
            .onAppear { canPaste = UIPasteboard.general.hasStrings || UIPasteboard.general.hasURLs }
            .navigationTitle("Importer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Importer") {
                        let l = link, t = text, n = name, d = download
                        dismiss()
                        Task {
                            if !l.isEmpty {
                                if let parsed = InnerTube.parseLink(l), case .playlist(let id) = parsed {
                                    if let page = try? await InnerTube.shared.playlist(id) { app.saveYouTubePlaylist(page, id: id, download: d) }
                                    else { app.say("Playlist YouTube illisible") }
                                } else if InnerTube.parseLink(l) != nil { await app.open(link: l) }
                                else { await app.importLink(l, download: d) }
                            } else if !t.isEmpty {
                                await app.importSongs(PlaylistImport.fromText(t), sourceKey: LocalPlaylist.textSourcePrefix + UUID().uuidString,
                                                      download: d, name: n.isEmpty ? "Ma liste" : n)
                            }
                        }
                    }
                    .disabled(link.isEmpty && text.isEmpty)
                }
            }
        }
    }
}

/// Playlists de la bibliothèque Apple Music de l'iPhone (seuls les noms des titres sont lus).
struct AppleMusicImportView: View {
    @Environment(AppModel.self) private var app
    @State private var status = MPMediaLibrary.authorizationStatus()
    @State private var lists: [MPMediaPlaylist] = []
    @State private var chosen = Set<UInt64>()
    @State private var download = true

    var body: some View {
        List {
            switch status {
            case .authorized:
                if lists.isEmpty { Text("Aucune playlist Apple Music sur cet \(DeviceWord.name) (la bibliothèque Apple Music doit être synchronisée).").foregroundStyle(.secondary) }
                Toggle("Télécharger les titres", isOn: $download)
                ForEach(lists, id: \.persistentID) { p in
                    Button {
                        if chosen.contains(p.persistentID) { chosen.remove(p.persistentID) } else { chosen.insert(p.persistentID) }
                    } label: {
                        HStack {
                            Image(systemName: chosen.contains(p.persistentID) ? "checkmark.circle.fill" : "circle").foregroundStyle(Color.accentColor)
                            VStack(alignment: .leading) {
                                Text(p.name ?? "Playlist").foregroundStyle(.primary)
                                Text("\(p.count) titres").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            case .notDetermined:
                Button("Autoriser l'accès à Apple Music") {
                    MPMediaLibrary.requestAuthorization { s in Task { @MainActor in status = s; load() } }
                }
            default:
                Text("L'accès à Apple Music est refusé : Réglages › MéloDyx › Contenus multimédias et Apple Music.")
            }
            Section {
                Text("Pour une playlist partagée par quelqu'un d'autre, colle plutôt son lien dans « Importer ».").font(.caption).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Apple Music")
        .toolbar {
            Button("Importer (\(chosen.count))") {
                let picked = lists.filter { chosen.contains($0.persistentID) }
                let d = download
                chosen = []
                Task {
                    for p in picked {
                        let songs = p.items.compactMap { i -> SongRef? in
                            guard let t = i.title, !t.isEmpty else { return nil }
                            return SongRef(title: t, artist: i.artist ?? "")
                        }
                        await app.importSongs(ImportedPlaylist(name: p.name ?? "Apple Music", songs: songs),
                                              sourceKey: LocalPlaylist.appleLibraryPrefix + String(p.persistentID), download: d, name: p.name)
                    }
                }
            }
            .disabled(chosen.isEmpty)
        }
        .onAppear(perform: load)
    }

    private func load() {
        guard status == .authorized else { return }
        lists = (MPMediaQuery.playlists().collections as? [MPMediaPlaylist]) ?? []
    }
}

// MARK: - Playlist intelligente

struct SmartPlaylistEditor: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let existing: LocalPlaylist?
    @State private var name = ""
    @State private var r = SmartRules()

    var body: some View {
        NavigationStack {
            Form {
                TextField("Nom", text: $name)
                Section("Conditions (vide = indifférent)") {
                    TextField("Artiste contient", text: $r.artist)
                    TextField("Album contient", text: $r.album)
                    TextField("Titre contient", text: $r.title)
                    Toggle("Favoris seulement", isOn: $r.favoritesOnly)
                    Stepper("Écoutés au moins \(r.minPlays) fois", value: $r.minPlays, in: 0...500)
                    Stepper(r.addedWithinDays == 0 ? "Ajoutés : peu importe quand" : "Ajoutés depuis \(r.addedWithinDays) jours", value: $r.addedWithinDays, in: 0...3650, step: 7)
                    Stepper(r.notPlayedForDays == 0 ? "Pas écoutés depuis : indifférent" : "Pas écoutés depuis \(r.notPlayedForDays) jours", value: $r.notPlayedForDays, in: 0...3650, step: 7)
                    Stepper(r.yearFrom == 0 ? "Année de début : indifférente" : "À partir de \(r.yearFrom)", value: $r.yearFrom, in: 0...2100, step: 1)
                    Stepper(r.yearTo == 0 ? "Année de fin : indifférente" : "Jusqu'à \(r.yearTo)", value: $r.yearTo, in: 0...2100, step: 1)
                    Picker("Format", selection: $r.format) {
                        Text("Tous").tag(String?.none)
                        ForEach(AudioFormat.allCases, id: \.self) { Text($0.label).tag(Optional($0.rawValue)) }
                    }
                }
                Section("Ordre et taille") {
                    Picker("Ordre", selection: $r.sort) {
                        Text("Ajout").tag(SmartSort.ADDED); Text("Plus écoutés").tag(SmartSort.MOST_PLAYED)
                        Text("Écoutés récemment").tag(SmartSort.RECENTLY_PLAYED); Text("Titre").tag(SmartSort.TITLE)
                        Text("Artiste").tag(SmartSort.ARTIST); Text("Année").tag(SmartSort.YEAR)
                    }
                    Stepper(r.limit == 0 ? "Sans limite" : "\(r.limit) titres au plus", value: $r.limit, in: 0...1000, step: 10)
                }
                Section { Text("\(app.smartTracks(r).count) titres correspondent").foregroundStyle(.secondary) }
            }
            .navigationTitle(existing == nil ? "Playlist intelligente" : "Modifier les règles")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("OK") {
                        if let existing { app.playlists.updateSmart(existing.id, rules: r); app.playlists.rename(existing.id, name) }
                        else { app.playlists.createSmart(name, rules: r) }
                        dismiss()
                    }
                    .disabled(name.isEmpty)
                }
            }
            .onAppear { if let e = existing { name = e.name; r = e.smart ?? SmartRules() } }
        }
    }
}

// MARK: - QR codes (jumelage)

/// Affiche le QR code que l'autre appareil (MeloDyx Android, Mac, PC…) scanne pour se jumeler avec cet iPhone.
struct PairingCodeSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var link: String?
    @State private var paired: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                if let paired {
                    PairedView(name: paired) { dismiss() }
                } else if let link, let img = qr(link) {
                    Image(uiImage: img).interpolation(.none).resizable().scaledToFit().frame(width: 260, height: 260)
                        .padding().background(.white, in: RoundedRectangle(cornerRadius: 16))
                    Text("Dans MeloDyx sur ton autre appareil : Réglages › Mes appareils › Scanner un QR code.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary)
                    ShareLink(item: link) { Label("Partager le lien (sans caméra)", systemImage: "link") }
                } else {
                    ProgressView()
                    Text("Connexion au Wi-Fi…").foregroundStyle(.secondary)
                }
            }
            .padding()
            .navigationTitle("Jumeler un appareil")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { if paired == nil { Button("Fermer") { dismiss() } } }
            .task {
                for _ in 0..<30 where link == nil {
                    link = app.sync.beginPairing()
                    if link == nil { try? await Task.sleep(nanoseconds: 500_000_000) }
                }
                #if DEBUG
                print("MELOTEST lien \(link ?? "-")")
                #endif
            }
            .onDisappear { app.sync.endPairing() }
            .onChange(of: app.sync.pairingKey == nil) { _, done in if done && link != nil { withAnimation { paired = app.sync.peers.last?.name ?? "l'autre appareil" } } }
        }
    }

    private func qr(_ s: String) -> UIImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(s.utf8)
        f.correctionLevel = "M"
        guard let out = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cg = CIContext().createCGImage(out, from: out.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

/// Confirmation du jumelage, dans la fenêtre même : un message bref restait caché derrière les Réglages.
struct PairedView: View {
    let name: String
    var domotech = false
    let done: () -> Void
    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "checkmark.circle.fill").font(.system(size: 84)).foregroundStyle(.green)
            Text("Jumelé avec \(name)").font(.title2.bold()).multilineTextAlignment(.center)
            Text(domotech ? "Tes statistiques d'écoute lui sont envoyées par le Wi-Fi."
                          : "La synchronisation démarre toute seule, tant que les deux appareils sont sur le même Wi-Fi.")
                .foregroundStyle(.secondary).multilineTextAlignment(.center)
            Button(action: done) { Text("Terminé").frame(maxWidth: .infinity) }
                .buttonStyle(.borderedProminent).controlSize(.large).frame(maxWidth: 320).padding(.top, 8)
        }
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onAppear { UINotificationFeedbackGenerator().notificationOccurred(.success) }
    }
}

/// Scanne le QR code d'un autre MeloDyx ou de DomoTech sur l'ordinateur.
struct ScannerSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let purpose: ScanPurpose
    @State private var error: String?
    @State private var busy = false
    @State private var pasted = ""
    @State private var paired: String?

    var body: some View {
        NavigationStack {
            if let paired {
                PairedView(name: paired, domotech: purpose == .domotech) { dismiss() }
            } else {
                scanner
            }
        }
        #if DEBUG
        .task {
            let a = CommandLine.arguments
            if let i = a.firstIndex(of: "-meloLien"), i + 1 < a.count { handle(a[i + 1]) }
        }
        #endif
    }

    private var scanner: some View {
            VStack(spacing: 16) {
                QRScanner { code in handle(code) }
                    .frame(height: 320).clipShape(RoundedRectangle(cornerRadius: 16))
                Text(purpose == .domotech
                     ? "Sur l'ordinateur, ouvre DomoTech › « Jumeler un téléphone » et scanne le QR code."
                     : "Sur l'autre appareil, ouvre MeloDyx › Réglages › Mes appareils › « Afficher mon QR code ».")
                    .multilineTextAlignment(.center).foregroundStyle(.secondary)
                if busy { ProgressView("Jumelage…") }
                if let error { Text(error).foregroundStyle(.orange).multilineTextAlignment(.center) }
                HStack {
                    TextField("Ou colle le lien", text: $pasted).textFieldStyle(.roundedBorder).textInputAutocapitalization(.never)
                    Button("OK") { handle(pasted) }.disabled(pasted.isEmpty)
                }
                Spacer()
            }
            .padding()
            .navigationTitle(purpose == .domotech ? "DomoTech" : "Jumeler")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Fermer") { dismiss() } }
    }

    private func handle(_ code: String) {
        guard !busy, paired == nil else { return }
        busy = true
        error = nil
        Task {
            let e: String?
            let computer = code.hasPrefix("entrepot://") || code.hasPrefix("domotech://")
            if computer { e = await app.domotech.pair(link: code) }
            else { e = await app.sync.pair(link: code) }
            busy = false
            if let e { error = e } else {
                withAnimation { paired = (computer ? app.domotech.computers.last?.name : app.sync.peers.last?.name) ?? "l'autre appareil" }
            }
        }
    }
}

struct QRScanner: UIViewControllerRepresentable {
    let found: (String) -> Void

    func makeUIViewController(context: Context) -> ScannerController {
        let c = ScannerController(); c.found = found; return c
    }
    func updateUIViewController(_ c: ScannerController, context: Context) {}

    final class ScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
        var found: ((String) -> Void)?
        private let session = AVCaptureSession()
        private var last: String?
        private var lastAt = Date.distantPast
        /// Sens de l'image : elle suit la rotation de l'écran (sur iPad, elle restait couchée en portrait)
        private var rotation: AVCaptureDevice.RotationCoordinator?
        private var rotationWatch: NSKeyValueObservation?

        override func viewDidLoad() {
            super.viewDidLoad()
            view.backgroundColor = .black
            guard let device = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: device),
                  session.canAddInput(input) else {
                let l = UILabel(); l.text = "Caméra indisponible"; l.textColor = .white; l.textAlignment = .center
                l.frame = view.bounds; l.autoresizingMask = [.flexibleWidth, .flexibleHeight]; view.addSubview(l)
                return
            }
            session.addInput(input)
            let out = AVCaptureMetadataOutput()
            guard session.canAddOutput(out) else { return }
            session.addOutput(out)
            out.setMetadataObjectsDelegate(self, queue: .main)
            out.metadataObjectTypes = [.qr]
            let layer = AVCaptureVideoPreviewLayer(session: session)
            layer.videoGravity = .resizeAspectFill
            layer.frame = view.bounds
            view.layer.addSublayer(layer)
            // iPad : la caméra marche aussi quand MéloDyx est dans une fenêtre
            if session.isMultitaskingCameraAccessSupported { session.isMultitaskingCameraAccessEnabled = true }
            let r = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: layer)
            rotation = r
            rotationWatch = r.observe(\.videoRotationAngleForHorizonLevelPreview, options: [.initial, .new]) { [weak layer] r, _ in
                let angle = r.videoRotationAngleForHorizonLevelPreview
                DispatchQueue.main.async {
                    if let c = layer?.connection, c.isVideoRotationAngleSupported(angle) { c.videoRotationAngle = angle }
                }
            }
            DispatchQueue.global(qos: .userInitiated).async { [session] in session.startRunning() }
        }

        override func viewDidLayoutSubviews() {
            super.viewDidLayoutSubviews()
            view.layer.sublayers?.forEach { $0.frame = view.bounds }
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            DispatchQueue.global().async { [session] in session.stopRunning() }
        }

        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
            guard let s = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue,
                  // Le même code se relit après quelques secondes (jumelage raté la première fois)
                  s != last || Date().timeIntervalSince(lastAt) > 4 else { return }
            last = s; lastAt = Date()
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            found?(s)
        }
    }
}

// MARK: - Premiers pas

struct OnboardingView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(spacing: 22) {
            Spacer()
            Image(systemName: "music.note").font(.system(size: 64)).foregroundStyle(.white)
                .frame(width: 120, height: 120).background(Color.accentColor, in: RoundedRectangle(cornerRadius: 28))
            Text("Bienvenue dans MéloDyx").font(.largeTitle.bold()).multilineTextAlignment(.center).lineLimit(1).minimumScaleFactor(0.6).padding(.horizontal, 24)
            VStack(alignment: .leading, spacing: 14) {
                row("magnifyingglass", "Cherche et écoute YouTube Music, sans pub.")
                row("arrow.down.circle", "Télécharge tes titres pour les écouter hors ligne.")
                row("arrow.triangle.2.circlepath", "Synchronise playlists et morceaux avec MeloDyx sur ton téléphone Android ou ton ordinateur, par le Wi-Fi.")
                row("chart.bar", "Envoie tes statistiques d'écoute à DomoTech sur l'ordinateur.")
            }
            .padding(.horizontal).frame(maxWidth: 560)
            Spacer()
            Button { app.settings.onboardingDone = true; Notifier.askPermission() } label: { Text("C'est parti").frame(maxWidth: .infinity) }
                .buttonStyle(.borderedProminent).controlSize(.large).padding(.horizontal).frame(maxWidth: 460)
            Text("Tu as déjà MeloDyx ailleurs ? Réglages › Mes appareils, pour tout récupérer.")
                .font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.center).padding(.horizontal)
        }
        .padding(.bottom)
    }

    private func row(_ icon: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: icon).font(.title2).foregroundStyle(Color.accentColor).frame(width: 32)
            Text(text)
        }
    }
}
