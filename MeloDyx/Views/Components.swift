import MeloKit
import SwiftUI

// MARK: - Ligne de morceau

/// Un morceau dans une liste : pochette, titre, artiste, ✓ s'il est sur l'iPhone, menu d'actions.
struct SongRow: View {
    @Environment(AppModel.self) private var app
    let song: Song
    var subtitle: String? = nil
    var index: Int? = nil
    var showCover = true
    var playlistID: String? = nil
    var onTap: (() -> Void)? = nil

    var body: some View {
        let local = app.localTrack(for: song)
        let title = local?.title ?? song.title
        let artist = local?.artist ?? song.artist
        let isCurrent = app.player.current?.song.id == song.id
        Button {
            onTap?()
        } label: {
            HStack(spacing: 12) {
                if let index {
                    Text("\(index)").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).frame(width: 24)
                } else if showCover {
                    CoverView(song: song, size: 48)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).lineLimit(1).foregroundStyle(isCurrent ? Color.accentColor : .primary)
                    HStack(spacing: 4) {
                        if local != nil { Image(systemName: "checkmark.circle.fill").font(.caption2).foregroundStyle(.green) }
                        else if let j = app.downloads.job(song.id) { DownloadBadge(job: j) }
                        Text(subtitle ?? [artist, formatDuration(local?.durationSec ?? song.durationSec)].filter { !$0.isEmpty }.joined(separator: " · "))
                            .lineLimit(1)
                    }
                    .font(.caption).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                if app.playlists.isFavorite(song.id) { Image(systemName: "heart.fill").font(.caption).foregroundStyle(Color.accentColor) }
                SongMenu(song: song, playlistID: playlistID) {
                    Image(systemName: "ellipsis").frame(width: 32, height: 32).contentShape(Rectangle())
                }
                .foregroundStyle(.secondary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu { SongMenuItems(song: song, playlistID: playlistID) }
    }
}

struct DownloadBadge: View {
    @Environment(AppModel.self) private var app
    let job: DownloadJob
    var body: some View {
        switch job.state {
        case .downloading: ProgressView(value: app.downloads.progress[job.id] ?? 0).frame(width: 30)
        case .tagging: Image(systemName: "tag").font(.caption2)
        case .failed: Image(systemName: "exclamationmark.triangle.fill").font(.caption2).foregroundStyle(.orange)
        default: Image(systemName: "arrow.down.circle").font(.caption2)
        }
    }
}

/// Le menu « ⋯ » d'un morceau.
struct SongMenu<Label: View>: View {
    let song: Song
    var playlistID: String? = nil
    @ViewBuilder var label: () -> Label
    var body: some View {
        Menu { SongMenuItems(song: song, playlistID: playlistID) } label: { label() }
    }
}

/// « Dans : 80s, Rock 80s » : les playlists où le titre est déjà (en tête du menu d'un morceau).
struct InPlaylistsNote: View {
    @Environment(AppModel.self) private var app
    let song: Song
    var body: some View {
        let names = app.playlistNames(containing: song)
        // Une ligne grisée en tête du menu (une section sans contenu n'est pas affichée par iOS)
        Button {} label: {
            Label(names.isEmpty ? "Dans aucune playlist" : "Dans : " + names.joined(separator: ", "), systemImage: "music.note.list")
        }
        .disabled(true)
        Divider()
    }
}

struct SongMenuItems: View {
    @Environment(AppModel.self) private var app
    let song: Song
    var playlistID: String? = nil
    @State private var addTo = false

    var body: some View {
        let local = app.library.track(for: song)
        InPlaylistsNote(song: song)
        Button { app.player.playNext([song]) } label: { Label("Lire ensuite", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { app.player.addToQueue([song]) } label: { Label("Ajouter à la file", systemImage: "text.append") }
        Button { app.sheet = .addToPlaylist([song]) } label: { Label("Ajouter à une playlist", systemImage: "music.note.list") }
        Button {
            let fav = app.playlists.toggleFavorite(PlaylistEntry(song))
            app.say(fav ? "Ajouté aux favoris" : "Retiré des favoris")
        } label: {
            app.playlists.isFavorite(song.id) ? Label("Retirer des favoris", systemImage: "heart.slash") : Label("Favori", systemImage: "heart")
        }
        if local == nil, song.youtubeID != nil {
            Button { app.downloads.enqueue([song]); app.say("Téléchargement ajouté") } label: { Label("Télécharger", systemImage: "arrow.down.circle") }
        }
        if let id = song.artistId ?? local?.artistId { Button { app.route = .artist(id) } label: { Label("Voir l'artiste", systemImage: "person") } }
        else if !song.artist.isEmpty { Button { app.route = .search(song.artist) } label: { Label("Chercher l'artiste", systemImage: "person") } }
        if let id = song.albumId ?? local?.albumId { Button { app.route = .album(id) } label: { Label("Voir l'album", systemImage: "square.stack") } }
        Button { app.startRadio(song) } label: { Label("Radio de ce titre", systemImage: "dot.radiowaves.left.and.right") }
        if let url = song.watchURL { ShareLink(item: url) { Label("Partager", systemImage: "square.and.arrow.up") } }
        if let local { Button { app.sheet = .editTrack(local) } label: { Label("Modifier les infos", systemImage: "pencil") } }
        if let playlistID, let p = app.playlists.playlist(playlistID), !p.isSmart {
            Button(role: .destructive) { app.playlists.remove(playlistID, ids: [song.id]) } label: { Label("Retirer de la playlist", systemImage: "minus.circle") }
        }
        if let local {
            DeleteSongMenu(id: local.id)
        }
    }
}

/// « Supprimer de l'iPhone », dans le menu d'un morceau : un deuxième appui confirme (la suppression passe aussi aux
/// appareils jumelés).
struct DeleteSongMenu: View {
    @Environment(AppModel.self) private var app
    let id: String
    var body: some View {
        Menu {
            Button(role: .destructive) { app.deleteTracks([id]) } label: { Label("Confirmer la suppression", systemImage: "trash") }
        } label: { Label("Supprimer de l'\(DeviceWord.name)", systemImage: "trash") }
    }
}

// MARK: - Cartes (pages en ligne)

struct ItemCard: View {
    @Environment(AppModel.self) private var app
    let item: OnlineItem
    var width: CGFloat = 150

    var body: some View {
        Button { app.openItem(item) } label: {
            VStack(alignment: .leading, spacing: 6) {
                CoverView(url: item.thumbnailUrl, size: width, corner: item.kind == .artist ? width / 2 : 10,
                          symbol: item.kind == .artist ? "person.fill" : "music.note")
                Text(item.title).font(.subheadline).lineLimit(2).foregroundStyle(.primary)
                if !item.subtitle.isEmpty { Text(item.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(.plain)
    }
}

/// Une rangée qui défile (carrousel de l'accueil, d'une page d'artiste…).
struct ShelfView: View {
    @Environment(AppModel.self) private var app
    let shelf: Shelf

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(shelf.title).font(.title3.bold())
                Spacer()
                if let more = shelf.moreId {
                    NavigationLink(value: AppModel.Route.online(more + "|" + (shelf.moreParams ?? ""), title: shelf.title)) {
                        Text("Plus").font(.subheadline)
                    }
                }
            }
            .padding(.horizontal)
            if shelf.items.allSatisfy({ $0.song != nil }) && shelf.items.count > 4 {
                // Titres : en colonnes de 4
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHGrid(rows: Array(repeating: GridItem(.fixed(58), spacing: 4), count: 4), spacing: 16) {
                        ForEach(shelf.items) { it in
                            SongRow(song: it.song!) { app.player.play(shelf.items.compactMap(\.song), startAt: shelf.items.firstIndex(of: it) ?? 0) }
                                .frame(width: 300)
                        }
                    }
                    .padding(.horizontal)
                }
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 14) {
                        ForEach(shelf.items) { ItemCard(item: $0) }
                    }
                    .padding(.horizontal)
                }
            }
        }
    }
}

// MARK: - Mini-lecteur

/// Lien entre le mini-lecteur et le grand lecteur, pour l'animation « zoom » de Musique.
struct PlayerNamespaceKey: EnvironmentKey { static let defaultValue: Namespace.ID? = nil }
extension EnvironmentValues {
    var playerNamespace: Namespace.ID? {
        get { self[PlayerNamespaceKey.self] }
        set { self[PlayerNamespaceKey.self] = newValue }
    }
}

extension View {
    /// Point de départ du zoom vers le grand lecteur (iOS 18+).
    @ViewBuilder func playerZoomSource(_ ns: Namespace.ID?) -> some View {
        if #available(iOS 18.0, *), let ns { matchedTransitionSource(id: "lecteur", in: ns) } else { self }
    }
    @ViewBuilder func playerZoomDestination(_ ns: Namespace.ID?) -> some View {
        if #available(iOS 18.0, *), let ns { navigationTransition(.zoom(sourceID: "lecteur", in: ns)) } else { self }
    }
}

struct MiniPlayer: View {
    @Environment(AppModel.self) private var app
    @Environment(\.playerNamespace) private var playerNS
    /// Posé sur la barre d'onglets (iOS 26.1+) : le fond « verre » est celui du système.
    var docked = false

    var body: some View {
        let p = app.player!
        if let cur = p.current {
            let local = app.localTrack(for: cur.song)
            HStack(spacing: 12) {
                CoverView(song: cur.song, size: docked ? 32 : 44, corner: docked ? 6 : 8)
                VStack(alignment: .leading, spacing: 1) {
                    Text(local?.title ?? cur.song.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(p.isLoading ? "Chargement…" : (p.error ?? (local?.artist ?? cur.song.artist)))
                        .font(.caption).foregroundStyle(p.error == nil ? Color.secondary : .orange).lineLimit(1)
                }
                Spacer(minLength: 4)
                Button { p.toggle() } label: {
                    Image(systemName: p.isPlaying ? "pause.fill" : "play.fill").frame(width: 32, height: 32)
                        .contentTransition(.symbolEffect(.replace))
                }
                .font(.title3)
                Button { p.next() } label: { Image(systemName: "forward.fill").frame(width: 32, height: 32) }.font(.title3)
            }
            .buttonStyle(.plain)
            .padding(.horizontal, docked ? 12 : 14).padding(.vertical, docked ? 0 : 8)
            .background {
                if !docked { RoundedRectangle(cornerRadius: 14).fill(.regularMaterial) }
            }
            .padding(.horizontal, docked ? 0 : 8)
            .contentShape(Rectangle())
            .playerZoomSource(playerNS)
            .onTapGesture { app.showPlayer = true }
            .gesture(DragGesture(minimumDistance: 20).onEnded { v in
                if v.translation.height < -30 { app.showPlayer = true }
                else if v.translation.width < -60 { p.next() }
                else if v.translation.width > 60 { p.previous() }
            })
        }
    }
}

// MARK: - Divers

/// En-tête de page (pochette, titre, boutons Lire / Aléatoire).
struct CollectionHeader: View {
    var coverURL: String? = nil
    var playlistID: String? = nil
    var song: Song? = nil
    let title: String
    var subtitle: String = ""
    var detail: String = ""
    var round = false
    var play: (() -> Void)?
    var shuffle: (() -> Void)?
    @Environment(AppModel.self) private var app
    /// Couleurs de la pochette en fond d'en-tête, comme les pages d'album de Musique (iOS 26.4)
    @State private var tint: Color?

    var body: some View {
        content
            .background(alignment: .top) {
                if let tint {
                    LinearGradient(colors: [tint.opacity(0.85), tint.opacity(0.35), .clear], startPoint: .top, endPoint: .bottom)
                        .padding(.horizontal, -60).padding(.top, -500)
                        .transition(.opacity)
                }
            }
            .animation(.easeInOut(duration: 0.4), value: tint)
            .task(id: (song?.id ?? "") + (coverURL ?? "") + (playlistID ?? "")) {
                let colors: [Color]? = if let song { await app.covers.palette(for: song, local: app.localTrack(for: song)) }
                    else { await app.covers.palette(url: coverURL, playlistID: playlistID) }
                if !Task.isCancelled { tint = colors?.first }
            }
    }

    private var content: some View {
        VStack(spacing: 12) {
            CoverView(song: song, url: coverURL, playlistID: playlistID, size: 220, corner: round ? 110 : 14,
                      symbol: round ? "person.fill" : "music.note.list")
                .shadow(radius: 10, y: 4)
            Text(title).font(.title2.bold()).multilineTextAlignment(.center)
            if !subtitle.isEmpty { Text(subtitle).foregroundStyle(Color.accentColor) }
            if !detail.isEmpty { Text(detail).font(.caption).foregroundStyle(.secondary) }
            if play != nil || shuffle != nil {
                HStack(spacing: 12) {
                    if let play { Button(action: play) { PlayLabel().frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent) }
                    if let shuffle { Button(action: shuffle) { Label("Aléatoire", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(.bordered) }
                }
                .controlSize(.large)
                .frame(maxWidth: 440)   // iPad : pas de boutons larges comme l'écran
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
    }
}

extension Int64 {
    var fileSize: String { ByteCountFormatter.string(fromByteCount: self, countStyle: .file) }
}

extension Int {
    var listenTime: String {
        let h = self / 60, m = self % 60
        return h > 0 ? "\(h) h \(String(format: "%02d", m))" : "\(m) min"
    }
}

/// Texte d'erreur ou d'attente centré.
struct Placeholder: View {
    let icon: String
    let title: String
    var text: String = ""
    var body: some View {
        ContentUnavailableView(title, systemImage: icon, description: Text(text))
    }
}

/// « ▶ Lire » des boutons pleins : icône et texte en blanc, centrés ensemble (l'icône prenait la couleur du
/// fond et devenait invisible, ce qui décalait « Lire » vers la droite).
struct PlayLabel: View {
    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: "play.fill")
            Text("Lire")
        }
        .foregroundStyle(.white)
    }
}
