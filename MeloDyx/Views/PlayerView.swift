import AVKit
import MeloKit
import SwiftUI

/// Le lecteur en grand : pochette, progression, commandes, paroles, file, « Dans le même esprit ».
struct PlayerView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var page: Page = .cover
    @State private var scrub: Double?

    enum Page { case cover, lyrics, queue }

    var body: some View {
        let p = app.player!
        if let cur = p.current {
            let local = app.localTrack(for: cur.song)
            VStack(spacing: 18) {
                Capsule().fill(.secondary.opacity(0.4)).frame(width: 40, height: 5).padding(.top, 8)
                Group {
                    switch page {
                    case .cover:
                        CoverView(song: cur.song, size: 320, corner: 18).shadow(radius: 20, y: 8)
                            .frame(maxHeight: .infinity)
                    case .lyrics: LyricsView(song: cur.song, local: local)
                    case .queue: QueueView()
                    }
                }
                .frame(maxHeight: .infinity)

                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(local?.title ?? cur.song.title).font(.title3.bold()).lineLimit(1)
                        Button { openArtist(cur.song, local) } label: {
                            Text(local?.artist ?? cur.song.artist).foregroundStyle(Color.accentColor).lineLimit(1)
                        }
                    }
                    Spacer()
                    Button {
                        let fav = app.playlists.toggleFavorite(PlaylistEntry(cur.song))
                        app.say(fav ? "Ajouté aux favoris" : "Retiré des favoris")
                    } label: {
                        Image(systemName: app.playlists.isFavorite(cur.song.id) ? "heart.fill" : "heart").font(.title2)
                    }
                    SongMenu(song: cur.song) { Image(systemName: "ellipsis.circle").font(.title2) }
                }

                VStack(spacing: 4) {
                    Slider(value: Binding(get: { scrub ?? p.position }, set: { scrub = $0 }), in: 0...max(1, p.duration)) { editing in
                        if !editing, let s = scrub { p.seek(to: s); scrub = nil }
                    }
                    HStack {
                        Text(formatDuration(Int(scrub ?? p.position)).ifEmpty("0:00"))
                        Spacer()
                        if p.isLoading { ProgressView().controlSize(.mini) }
                        if let e = p.error { Text(e).foregroundStyle(.orange).lineLimit(1) }
                        Spacer()
                        Text("-" + formatDuration(max(0, Int(p.duration - (scrub ?? p.position)))).ifEmpty("0:00"))
                    }
                    .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }

                HStack {
                    Button { p.shuffle.toggle() } label: { Image(systemName: "shuffle").foregroundStyle(p.shuffle ? Color.accentColor : .secondary) }
                    Spacer()
                    Button { p.previous() } label: { Image(systemName: "backward.fill").font(.title) }
                    Spacer()
                    Button { p.toggle() } label: { Image(systemName: p.isPlaying ? "pause.circle.fill" : "play.circle.fill").font(.system(size: 66)) }
                    Spacer()
                    Button { p.next() } label: { Image(systemName: "forward.fill").font(.title) }
                    Spacer()
                    Button {
                        p.repeatMode = p.repeatMode == .off ? .all : p.repeatMode == .all ? .one : .off
                    } label: {
                        Image(systemName: p.repeatMode == .one ? "repeat.1" : "repeat").foregroundStyle(p.repeatMode == .off ? .secondary : Color.accentColor)
                    }
                }
                .buttonStyle(.plain)

                HStack(spacing: 28) {
                    toggleButton(.lyrics, "quote.bubble")
                    SleepMenu()
                    SpeedMenu()
                    RoutePicker().frame(width: 30, height: 30)
                    toggleButton(.queue, "list.bullet")
                }
                .font(.title3)
                .foregroundStyle(.secondary)
                .padding(.bottom, 8)
            }
            .padding(.horizontal, 24)
            .presentationDragIndicator(.hidden)
        } else {
            Placeholder(icon: "music.note", title: "Rien en lecture")
        }
    }

    private func toggleButton(_ target: Page, _ icon: String) -> some View {
        Button { withAnimation { page = page == target ? .cover : target } } label: {
            Image(systemName: icon).foregroundStyle(page == target ? Color.accentColor : .secondary)
        }
    }

    private func openArtist(_ song: Song, _ local: LocalTrack?) {
        if let id = song.artistId ?? local?.artistId { app.route = .artist(id) }
        else { app.route = .search(TextTools.mainArtist(local?.artist ?? song.artist)) }
    }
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
                Button(String(format: "%.2g×", s)) { app.settings.speed = Float(s); app.player.applyEffects() }
            }
        } label: {
            Text(app.settings.speed == 1 ? "1×" : String(format: "%.2g×", app.settings.speed)).font(.headline)
                .foregroundStyle(app.settings.speed == 1 ? .secondary : Color.accentColor)
        }
    }
}

// MARK: - File d'attente

struct QueueView: View {
    @Environment(AppModel.self) private var app
    @State private var saveName = ""
    @State private var saving = false

    var body: some View {
        let p = app.player!
        List {
            Section {
                ForEach(Array(p.upNext)) { item in
                    SongRow(song: item.song, subtitle: item.suggested ? "Suggestion · \(item.song.artist)" : nil) { p.jump(to: item) }
                        .swipeActions { Button("Retirer", role: .destructive) { p.remove(item) } }
                }
                .onMove { from, to in
                    let offset = p.index + 1
                    p.moveQueue(from: IndexSet(from.map { $0 + offset }), to: to + offset)
                }
            } header: {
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
                        SongRow(song: s) { p.playNext([s]); p.next() }
                    }
                }
            }
        }
        .listStyle(.plain)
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

    var body: some View {
        Group {
            if let synced = lyrics?.synced {
                let current = lyrics?.index(at: Int(app.player.position * 1000))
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
            lyrics = await app.lyrics.get(title: local?.title ?? song.title, artist: local?.artist ?? song.artist,
                                          durationSec: local?.durationSec ?? song.durationSec, allowNetwork: app.settings.lyrics)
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
