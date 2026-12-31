import AVKit
import MediaPlayer
import MeloKit
import SwiftUI

/// Le lecteur en grand, comme dans Musique d'Apple : fond aux couleurs de la pochette, pochette qui se réduit
/// en pause, barre de progression fine, volume, puis paroles, minuterie, AirPlay, vitesse et file.
struct PlayerView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var page: Page = .cover
    @State private var colors: [Color] = [Color(white: 0.28), Color(white: 0.12)]
    /// Glissé vers le bas en cours (le lecteur suit le doigt, comme dans Musique)
    @State private var dragY: CGFloat = 0
    @GestureState private var dragging = false
    @State private var closing = false

    enum Page { case cover, lyrics, queue }

    var body: some View {
        let p = app.player!
        Group {
            if let cur = p.current {
                let local = app.localTrack(for: cur.song)
                GeometryReader { geo in
                    // iPad en paysage : paroles ou file à droite du lecteur, comme dans Musique
                    let wide = geo.size.width >= 800 && geo.size.width > geo.size.height
                    VStack(spacing: 0) {
                        // Poignée : la toucher ferme le lecteur ; glisser vers le bas le ferme depuis n'importe où
                        Capsule().fill(.white.opacity(0.45)).frame(width: 36, height: 5).padding(.top, 10).padding(.bottom, 6)
                            .frame(maxWidth: .infinity).contentShape(Rectangle())
                            .onTapGesture { dismiss() }
                            .accessibilityLabel("Fermer le lecteur").accessibilityAddTraits(.isButton)
                        HStack(spacing: 56) {
                            VStack(spacing: 0) {
                                if page == .cover || wide {
                                    cover(cur.song)
                                    titleRow(cur.song, local, compact: false).padding(.bottom, 14)
                                } else {
                                    titleRow(cur.song, local, compact: true).padding(.vertical, 10)
                                    sidePage(cur.song, local)
                                }
                                controls
                            }
                            .frame(maxWidth: wide && page != .cover ? 460 : 640)
                            if wide && page != .cover { sidePage(cur.song, local).transition(.opacity) }
                        }
                        .frame(maxWidth: 1240)
                    }
                    .padding(.horizontal, wide ? 48 : 28)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            } else {
                Placeholder(icon: "music.note", title: "Rien en lecture")
            }
        }
        .environment(\.colorScheme, .dark)
        .tint(.white)
        .background {
            LinearGradient(colors: colors, startPoint: .top, endPoint: .bottom)
                .overlay(Color.black.opacity(0.12))
                .animation(.easeInOut(duration: 0.6), value: colors)
                .ignoresSafeArea()
        }
        // Seuls les coins du haut s'arrondissent : le bas reste hors de l'écran, rien ne se voit derrière
        .mask {
            UnevenRoundedRectangle(topLeadingRadius: min(dragY, 40), topTrailingRadius: min(dragY, 40), style: .continuous)
                .padding(.bottom, -200).ignoresSafeArea()
        }
        .scaleEffect(1 - min(dragY, 400) / 4000, anchor: .top)
        .offset(y: dragY)
        // Notre propre glissé : celui d'iOS (lié au zoom) ne part pas des boutons ni de la pochette animée,
        // et se bloquait parfois après un glissé annulé.
        .simultaneousGesture(dismissDrag)
        // Geste fini ou annulé par iOS sans fermer : le lecteur reprend sa place
        .onChange(of: dragging) { _, d in
            if !d && !closing && dragY != 0 { withAnimation(.spring(response: 0.35, dampingFraction: 0.85)) { dragY = 0 } }
        }
        .interactiveDismissDisabled()
        .presentationDragIndicator(.hidden)
        .presentationBackground(.clear)
        #if DEBUG
        .onAppear {
            if CommandLine.arguments.contains("lecteur-paroles") { page = .lyrics }
            if CommandLine.arguments.contains("lecteur-file") { page = .queue }
        }
        #endif
        .task(id: p.current?.song.id) {
            guard let cur = p.current else { return }
            let c = await app.covers.palette(for: cur.song, local: app.localTrack(for: cur.song))
            if !Task.isCancelled { colors = c ?? [Color(white: 0.28), Color(white: 0.12)] }
        }
    }

    private func cover(_ song: Song) -> some View {
        let playing = app.player.isPlaying
        return GeometryReader { g in
            CoverView(song: song, size: min(g.size.width, g.size.height), corner: 12)
                .scaleEffect(playing ? 1 : 0.8)
                .shadow(color: .black.opacity(playing ? 0.4 : 0.2), radius: playing ? 28 : 14, y: playing ? 14 : 6)
                .animation(.spring(response: 0.45, dampingFraction: 0.68), value: playing)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .padding(.vertical, 12)
    }

    /// Paroles ou file : sous le titre, ou à droite du lecteur sur un iPad en paysage.
    private func sidePage(_ song: Song, _ local: LocalTrack?) -> some View {
        Group {
            if page == .lyrics { LyricsView(song: song, local: local) } else { QueueView() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    /// Progression, lecture, volume et boutons du bas.
    @ViewBuilder private var controls: some View {
        let p = app.player!
        // Vue à part : la position change 4 fois par seconde, seule la barre se redessine (pas tout le lecteur)
        LiveScrubBar().padding(.bottom, 14)

        HStack {
            Spacer()
            Button { p.previous() } label: { Image(systemName: "backward.fill").font(.system(size: 32)) }
            Spacer()
            Button { p.toggle() } label: {
                Image(systemName: p.isPlaying ? "pause.fill" : "play.fill").font(.system(size: 46)).frame(width: 70, height: 60)
                    .contentTransition(.symbolEffect(.replace))
            }
            Spacer()
            Button { p.next() } label: { Image(systemName: "forward.fill").font(.system(size: 32)) }
            Spacer()
        }
        .foregroundStyle(.white)
        .buttonStyle(.plain)
        .padding(.bottom, 18)

        HStack(spacing: 10) {
            Image(systemName: "speaker.fill")
            VolumeSlider().frame(height: 30)
            Image(systemName: "speaker.wave.3.fill")
        }
        .font(.caption).foregroundStyle(.white.opacity(0.55))
        .padding(.bottom, 18)

        HStack {
            toggleButton(.lyrics, "quote.bubble")
            Spacer()
            SleepMenu()
            Spacer()
            RoutePicker().frame(width: 30, height: 30)
            Spacer()
            SpeedMenu()
            Spacer()
            toggleButton(.queue, "list.bullet")
        }
        .font(.title3)
        .foregroundStyle(.white.opacity(0.7))
        .padding(.horizontal, 12)
        .padding(.bottom, 6)
    }

    /// Glisser vers le bas : le lecteur suit le doigt, se ferme au-delà de 120 pt ou d'un geste vif, sinon revient.
    /// Sur les paroles et la file (qui défilent), seul le haut du lecteur sert de poignée.
    private var dismissDrag: some Gesture {
        DragGesture(minimumDistance: 12, coordinateSpace: .global)
            .updating($dragging) { _, d, _ in d = true }
            .onChanged { v in
                let t = v.translation
                if dragY == 0 {
                    // Ne démarre que sur un glissé surtout vertical vers le bas
                    guard t.height > 0, t.height > abs(t.width) * 1.3 else { return }
                    if page != .cover && v.startLocation.y > 200 { return }
                }
                dragY = max(0, t.height)   // suit le doigt aussi quand il remonte
            }
            .onEnded { v in
                guard dragY > 0 else { return }
                if dragY > 120 || v.predictedEndTranslation.height > 300 {
                    closing = true
                    dismiss()
                } else {
                    withAnimation(.spring(response: 0.35, dampingFraction: 0.85)) { dragY = 0 }
                }
            }
    }

    /// Titre et artiste, favori et menu (dans des pastilles) ; en petit au-dessus des paroles et de la file.
    @ViewBuilder private func titleRow(_ song: Song, _ local: LocalTrack?, compact: Bool) -> some View {
        HStack(spacing: 12) {
            if compact {
                Button { withAnimation(.spring(response: 0.4)) { page = .cover } } label: { CoverView(song: song, size: 56, corner: 6) }
                    .buttonStyle(.plain)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(local?.title ?? song.title).font(compact ? .headline : .title3.bold()).foregroundStyle(.white).lineLimit(1)
                Button { openArtist(song, local) } label: {
                    Text(local?.artist ?? song.artist).font(compact ? .subheadline : .title3).foregroundStyle(.white.opacity(0.6)).lineLimit(1)
                }
                .buttonStyle(.plain)
            }
            Spacer()
            Button {
                let fav = app.playlists.toggleFavorite(PlaylistEntry(song))
                app.say(fav ? "Ajouté aux favoris" : "Retiré des favoris")
            } label: {
                Image(systemName: app.playlists.isFavorite(song.id) ? "heart.fill" : "heart").pill()
            }
            .buttonStyle(.plain)
            SongMenu(song: song) { Image(systemName: "ellipsis").pill() }
        }
    }

    private func toggleButton(_ target: Page, _ icon: String) -> some View {
        Button { withAnimation(.spring(response: 0.4)) { page = page == target ? .cover : target } } label: {
            Image(systemName: icon)
                .foregroundStyle(page == target ? Color.black : .white.opacity(0.7))
                .padding(6)
                .background(page == target ? Color.white.opacity(0.85) : .clear, in: RoundedRectangle(cornerRadius: 8))
        }
        .buttonStyle(.plain)
    }

    private func openArtist(_ song: Song, _ local: LocalTrack?) {
        if let id = song.artistId ?? local?.artistId { app.route = .artist(id) }
        else { app.route = .search(TextTools.mainArtist(local?.artist ?? song.artist)) }
    }
}

private extension Image {
    /// Bouton rond translucide du lecteur (favori, menu).
    func pill() -> some View {
        font(.body.weight(.semibold)).foregroundStyle(.white)
            .frame(width: 32, height: 32).background(.white.opacity(0.16), in: Circle())
    }
}

/// La barre du lecteur, branchée sur la position en cours.
struct LiveScrubBar: View {
    @Environment(AppModel.self) private var app
    var body: some View {
        let p = app.player!
        ScrubBar(position: p.position, duration: p.duration, loading: p.isLoading, error: p.error) { p.seek(to: $0) }
    }
}

/// Suit la position de lecture et ne prévient que quand la ligne de paroles change (la page des paroles
/// n'est plus recalculée 4 fois par seconde).
private struct LyricLineTracker: View {
    @Environment(AppModel.self) private var app
    let lyrics: Lyrics?
    @Binding var line: Int?
    var body: some View {
        let i = lyrics?.index(at: Int(app.player.position * 1000))
        Color.clear.frame(width: 0, height: 0)
            .onChange(of: i, initial: true) { _, n in if line != n { line = n } }
    }
}

/// Progression fine qui s'épaissit quand on la fait glisser ; temps écoulé et restant dessous.
struct ScrubBar: View {
    let position: Double
    let duration: Double
    var loading = false
    var error: String?
    let onSeek: (Double) -> Void
    @State private var drag: Double?

    var body: some View {
        let shown = drag ?? position
        let frac = duration > 0 ? min(1, max(0, shown / duration)) : 0
        VStack(spacing: 6) {
            GeometryReader { g in
                ZStack(alignment: .leading) {
                    Capsule().fill(.white.opacity(0.22))
                    Capsule().fill(.white.opacity(drag == nil ? 0.7 : 1)).frame(width: g.size.width * frac)
                }
                .frame(height: drag == nil ? 7 : 12)
                .frame(maxHeight: .infinity)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0)
                    .onChanged { v in drag = min(1, max(0, v.location.x / max(1, g.size.width))) * duration }
                    .onEnded { _ in if let d = drag { onSeek(d) }; drag = nil })
            }
            .frame(height: 22)
            .animation(.easeOut(duration: 0.18), value: drag == nil)
            HStack {
                Text(formatDuration(Int(shown)).ifEmpty("0:00"))
                Spacer()
                if loading { ProgressView().controlSize(.mini) }
                if let error { Text(error).foregroundStyle(.orange).lineLimit(1) }
                Spacer()
                Text("-" + formatDuration(max(0, Int(duration - shown))).ifEmpty("0:00"))
            }
            .font(.caption2.monospacedDigit().weight(.medium))
            .foregroundStyle(.white.opacity(drag == nil ? 0.5 : 0.85))
        }
    }
}

/// Volume du téléphone (curseur système, sans bouton AirPlay : il est en bas).
struct VolumeSlider: UIViewRepresentable {
    func makeUIView(context: Context) -> MPVolumeView {
        let v = MPVolumeView(frame: .zero)
        v.tintColor = .white
        for case let slider as UISlider in v.subviews {
            slider.minimumTrackTintColor = .white.withAlphaComponent(0.75)
            slider.maximumTrackTintColor = .white.withAlphaComponent(0.22)
            slider.setThumbImage(UIImage(), for: .normal)
        }
        return v
    }
    func updateUIView(_ v: MPVolumeView, context: Context) {}
}

extension String { func ifEmpty(_ s: String) -> String { isEmpty ? s : self } }

/// Sortie audio : AirPlay, enceinte Bluetooth, casque.
struct RoutePicker: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.tintColor = .secondaryLabel
        v.activeTintColor = UIColor(named: "AccentColor")
        return v
    }
    func updateUIView(_ v: AVRoutePickerView, context: Context) {}
}

struct SleepMenu: View {
    @Environment(AppModel.self) private var app
    var body: some View {
        let p = app.player!
        Menu {
            ForEach([15, 30, 45, 60], id: \.self) { m in Button("\(m) minutes") { p.setSleep(minutes: m); app.say("Arrêt dans \(m) min") } }
            Button("Fin du morceau") { p.setSleepEndOfTrack(); app.say("Arrêt à la fin du morceau") }
            if p.sleepAt != nil || p.sleepAtEndOfTrack { Button("Annuler la minuterie", role: .destructive) { p.setSleep(minutes: nil) } }
        } label: {
            Image(systemName: "moon.zzz").foregroundStyle(p.sleepAt != nil || p.sleepAtEndOfTrack ? Color.accentColor : .secondary)
        }
    }
}

struct SpeedMenu: View {
    @Environment(AppModel.self) private var app
    var body: some View {
        Menu {
            ForEach([0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0], id: \.self) { s in
                Button(String(format: "%.3g×", s)) { app.settings.speed = Float(s); app.player.applyEffects() }
            }
        } label: {
            Text(app.settings.speed == 1 ? "1×" : String(format: "%.3g×", app.settings.speed)).font(.headline)
                .foregroundStyle(app.settings.speed == 1 ? .secondary : Color.accentColor)
        }
    }
}

// MARK: - File d'attente

struct QueueView: View {
    @Environment(AppModel.self) private var app
    @State private var saveName = ""
    @State private var saving = false

    private func queueToggle(_ title: String, _ icon: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: icon).font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity).padding(.vertical, 8)
                .foregroundStyle(on ? Color.black : .white)
                .background(on ? Color.white.opacity(0.9) : Color.white.opacity(0.14), in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
    }

    var body: some View {
        let p = app.player!
        List {
            Section {
                ForEach(Array(p.upNext)) { item in
                    SongRow(song: item.song, subtitle: item.suggested ? "Suggestion · \(item.song.artist)" : nil) { p.jump(to: item) }
                        .swipeActions { Button("Retirer", role: .destructive) { p.remove(item) } }
                        .listRowBackground(Color.clear)
                }
                .onMove { from, to in
                    let offset = p.index + 1
                    p.moveQueue(from: IndexSet(from.map { $0 + offset }), to: to + offset)
                }
            } header: {
                HStack(spacing: 10) {
                    queueToggle("Aléatoire", "shuffle", on: p.shuffle) { p.shuffle.toggle() }
                    queueToggle(p.repeatMode == .one ? "Ce titre" : "Répéter", p.repeatMode == .one ? "repeat.1" : "repeat", on: p.repeatMode != .off) {
                        p.repeatMode = p.repeatMode == .off ? .all : p.repeatMode == .all ? .one : .off
                    }
                }
                .padding(.bottom, 8)
                .textCase(nil)
                HStack {
                    Text("À suivre")
                    Spacer()
                    Button("Enregistrer") { saving = true }
                    Button("Vider") { p.clearUpNext() }
                }
            }
            if !p.related.isEmpty {
                Section("Dans le même esprit") {
                    ForEach(p.related.prefix(15)) { s in
                        SongRow(song: s) { p.playNow(s) }
                            .listRowBackground(Color.clear)
                    }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .environment(\.editMode, .constant(.active))
        .alert("Enregistrer la file", isPresented: $saving) {
            TextField("Nom de la playlist", text: $saveName)
            Button("Créer") {
                let songs = p.queue.map(\.song)
                app.playlists.create(saveName.isEmpty ? "Ma file" : saveName, entries: songs.map { PlaylistEntry($0) })
                app.say("Playlist créée")
            }
            Button("Annuler", role: .cancel) {}
        }
    }
}

// MARK: - Paroles

/// Paroles synchronisées : la ligne en cours suit la musique, toucher une ligne pour y aller,
/// appui long pour la partager en image. Gardées pour l'écoute hors ligne.
struct LyricsView: View {
    @Environment(AppModel.self) private var app
    let song: Song
    let local: LocalTrack?
    @State private var lyrics: Lyrics?
    @State private var loaded = false
    @State private var fullScreen = false
    @State private var shareImage: UIImage?
    @State private var current: Int?

    var body: some View {
        Group {
            if let synced = lyrics?.synced {
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            ForEach(Array(synced.enumerated()), id: \.offset) { i, line in
                                Text(line.text.isEmpty ? "♪" : line.text)
                                    .font(fullScreen ? .largeTitle.bold() : .title2.bold())
                                    .foregroundStyle(i == current ? .primary : .secondary)
                                    .opacity(i == current ? 1 : 0.55)
                                    .id(i)
                                    .onTapGesture { app.player.seek(to: Double(line.timeMs) / 1000) }
                                    .onLongPressGesture { share(line.text) }
                            }
                        }
                        .padding(.vertical, 120)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .onChange(of: current) { _, c in if let c { withAnimation { proxy.scrollTo(c, anchor: .center) } } }
                }
                .background { LyricLineTracker(lyrics: lyrics, line: $current) }
            } else if let plain = lyrics?.plain {
                ScrollView { Text(plain).font(.title3).frame(maxWidth: .infinity, alignment: .leading).padding(.vertical) }
            } else if !app.settings.lyrics {
                Placeholder(icon: "quote.bubble", title: "Paroles désactivées", text: "Réglages › Lecture.")
            } else if loaded {
                Placeholder(icon: "quote.bubble", title: "Pas de paroles pour ce titre")
            } else {
                ProgressView()
            }
        }
        .task(id: song.id) {
            loaded = false
            lyrics = nil
            current = nil
            let found = await app.lyrics.get(title: local?.title ?? song.title, artist: local?.artist ?? song.artist,
                                          durationSec: local?.durationSec ?? song.durationSec, allowNetwork: app.settings.lyrics)
            // Morceau suivant déjà là : ces paroles ne sont pas les siennes
            guard !Task.isCancelled else { return }
            lyrics = found
            loaded = true
        }
        .overlay(alignment: .topTrailing) {
            if lyrics?.synced != nil {
                Button { fullScreen = true } label: { Image(systemName: "arrow.up.left.and.arrow.down.right") }.padding(6)
            }
        }
        .fullScreenCover(isPresented: $fullScreen) {
            ZStack(alignment: .topTrailing) {
                LyricsKaraoke(lyrics: lyrics)
                Button { fullScreen = false } label: { Image(systemName: "xmark.circle.fill").font(.largeTitle) }.padding()
            }
            .environment(app)
        }
        .sheet(item: Binding(get: { shareImage.map { ShareImage(image: $0) } }, set: { shareImage = $0?.image })) { s in
            ShareLink(item: Image(uiImage: s.image), preview: SharePreview("Paroles", image: Image(uiImage: s.image))) {
                Image(uiImage: s.image).resizable().scaledToFit().padding()
            }
            .presentationDetents([.medium])
        }
    }

    private func share(_ line: String) {
        Task { shareImage = await app.lyricImage(line: line, song: song) }
    }
}

struct ShareImage: Identifiable { let id = UUID(); let image: UIImage }

/// Paroles en plein écran (karaoké).
struct LyricsKaraoke: View {
    @Environment(AppModel.self) private var app
    let lyrics: Lyrics?
    var body: some View {
        let synced = lyrics?.synced ?? []
        let i = lyrics?.index(at: Int(app.player.position * 1000)) ?? -1
        VStack(spacing: 28) {
            Spacer()
            if i > 0 { Text(synced[i - 1].text).font(.title2).foregroundStyle(.secondary) }
            Text(i >= 0 ? synced[i].text : "♪").font(.system(size: 40, weight: .heavy)).multilineTextAlignment(.center)
            if i + 1 < synced.count { Text(synced[i + 1].text).font(.title2).foregroundStyle(.secondary) }
            Spacer()
        }
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(LinearGradient(colors: [Color.accentColor.opacity(0.5), .black], startPoint: .top, endPoint: .bottom))
        .foregroundStyle(.white)
        .multilineTextAlignment(.center)
    }
}
