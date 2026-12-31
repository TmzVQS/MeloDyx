import MeloKit
import SwiftUI

/// Charge une page en ligne et affiche attente / erreur / contenu.
struct Loading<T, Content: View>: View {
    let load: () async throws -> T
    @ViewBuilder let content: (T) -> Content
    @State private var value: T?
    @State private var error: String?

    var body: some View {
        Group {
            if let value { content(value) }
            else if let error {
                VStack(spacing: 12) {
                    Placeholder(icon: "wifi.exclamationmark", title: "Page indisponible", text: error)
                    Button("Réessayer") { self.error = nil; Task { await run() } }
                }
            } else { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
        }
        .task { if value == nil { await run() } }
    }

    private func run() async {
        error = nil
        do { value = try await load() } catch {
            // Page quittée pendant le chargement : ce n'est pas une erreur, elle se rechargera au retour
            if !Task.isCancelled { self.error = error.localizedDescription }
        }
    }
}

// MARK: - Album en ligne

/// Album complet : écoute (fichiers de l'iPhone en priorité) et « Télécharger les manquants ».
struct OnlineAlbumView: View {
    @Environment(AppModel.self) private var app
    let browseId: String

    var body: some View {
        Loading(load: { try await InnerTube.shared.album(browseId) }) { page in
            List {
                CollectionHeader(coverURL: page.thumbnailUrl, title: page.title, subtitle: page.artistName ?? "",
                                 detail: [page.subtitle, page.secondSubtitle].filter { !$0.isEmpty }.joined(separator: " · "),
                                 play: { app.player.play(page.songs) }, shuffle: { app.player.play(page.songs, shuffled: true) })
                    .listRowSeparator(.hidden)
                let missing = page.songs.filter { !app.isDownloaded($0) }
                if !page.songs.isEmpty {
                    if missing.isEmpty {
                        Label("Album complet sur l'\(DeviceWord.name)", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                    } else {
                        Button {
                            let n = app.downloads.enqueue(missing)
                            app.say("\(n) titre(s) à télécharger")
                        } label: {
                            Label(missing.count == page.songs.count ? "Télécharger l'album" : "Télécharger les \(missing.count) manquants",
                                  systemImage: "arrow.down.circle")
                        }
                    }
                }
                ForEach(Array(page.songs.enumerated()), id: \.offset) { i, s in
                    SongRow(song: s, index: i + 1) { app.player.play(page.songs, startAt: i) }
                }
                if let id = page.artistId {
                    NavigationLink(value: AppModel.Route.artist(id)) { Label("Plus de \(page.artistName ?? "cet artiste")", systemImage: "person") }
                }
                ForEach(page.shelves) { s in ShelfView(shelf: s).listRowInsets(EdgeInsets()).padding(.vertical, 8) }
            }
            .listStyle(.plain)
            .toolbar {
                Menu {
                    Button { app.playlists.saveImported(name: page.title, sourceKey: "yt:" + (page.playlistId ?? browseId), songs: page.songs); app.say("Enregistré dans tes playlists") } label: {
                        Label("Enregistrer comme playlist", systemImage: "plus.rectangle.on.rectangle")
                    }
                    Button { app.sheet = .addToPlaylist(page.songs) } label: { Label("Ajouter à une playlist", systemImage: "music.note.list") }
                    Button { app.player.addToQueue(page.songs) } label: { Label("Ajouter à la file", systemImage: "text.append") }
                } label: { Image(systemName: "ellipsis.circle") }
            }
        }
        .navigationTitle("Album")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Playlist en ligne

struct OnlinePlaylistView: View {
    @Environment(AppModel.self) private var app
    let playlistId: String
    @State private var page: OnlinePage?

    var body: some View {
        Loading(load: { try await InnerTube.shared.playlist(playlistId) }) { page in
            List {
                CollectionHeader(coverURL: page.thumbnailUrl, title: page.title, subtitle: page.artistName ?? page.subtitle,
                                 detail: "\(page.songs.count) titres",
                                 play: { app.player.play(page.songs) }, shuffle: { app.player.play(page.songs, shuffled: true) })
                    .listRowSeparator(.hidden)
                let saved = app.playlists.all.contains { $0.sourceKey == "yt:" + (page.playlistId ?? playlistId) }
                Section {
                    Button { app.saveYouTubePlaylist(page, id: playlistId, download: false) } label: {
                        Label(saved ? "Mettre à jour ma copie" : "Enregistrer (synchronisée avec YouTube)", systemImage: "plus.rectangle.on.rectangle")
                    }
                    Button { app.saveYouTubePlaylist(page, id: playlistId, download: true) } label: {
                        Label("Enregistrer et télécharger", systemImage: "arrow.down.circle")
                    }
                }
                ForEach(Array(page.songs.enumerated()), id: \.offset) { i, s in
                    SongRow(song: s) { app.player.play(page.songs, startAt: i) }
                }
            }
            .listStyle(.plain)
        }
        .navigationTitle("Playlist")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Artiste

/// Page d'artiste : titres populaires, ses titres sur l'iPhone, sa radio, ses albums, artistes similaires.
struct ArtistView: View {
    @Environment(AppModel.self) private var app
    let browseId: String

    var body: some View {
        Loading(load: { try await InnerTube.shared.artist(browseId) }) { page in
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    CollectionHeader(coverURL: page.thumbnailUrl, title: page.title, detail: page.subtitle, round: true,
                                     play: page.radioPlaylistId.map { pid in { radio(pid) } },
                                     shuffle: nil)
                        .padding(.horizontal)
                    let name = TextTools.norm(page.title)
                    let mine = app.localArtists.first { TextTools.norm($0.name) == name }?.tracks ?? []
                    if !mine.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            HStack {
                                Text("Sur ton \(DeviceWord.name)").font(.title3.bold())
                                Spacer()
                                Button("Tout lire") { app.play(mine) }
                            }
                            ForEach(mine.prefix(5)) { t in SongRow(song: t.song) { app.play(mine, startAt: mine.firstIndex(of: t) ?? 0) } }
                        }
                        .padding(.horizontal)
                    }
                    ForEach(page.shelves) { s in ShelfView(shelf: s) }
                    if !page.description.isEmpty {
                        Text(page.description).font(.callout).foregroundStyle(.secondary).padding(.horizontal)
                    }
                }
                .padding(.bottom, 20)
            }
        }
        .navigationTitle("Artiste")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func radio(_ playlistId: String) {
        Task {
            if let r = try? await InnerTube.shared.next(videoId: nil, playlistId: playlistId) { app.player.play(r.songs) }
        }
    }
}

// MARK: - Page « Plus », humeur, genre, classements

struct BrowsePageView: View {
    let key: String
    let title: String

    var body: some View {
        let parts = key.split(separator: "|", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        let id = parts[0], params = parts.count > 1 && !parts[1].isEmpty ? parts[1] : nil
        Loading(load: { () -> OnlinePage in
            let json = try await InnerTube.shared.browse(id, params: params)
            // Une liste « Plus » d'artiste est une page d'artiste ou une playlist ; sinon des rangées
            if id.hasPrefix("VL") { return YTParse.collection(json) }
            var p = YTParse.browse(json)
            if p.shelves.isEmpty { p = YTParse.collection(json) }
            return p
        }) { page in
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    if !page.songs.isEmpty { SongsBlock(songs: page.songs) }
                    ForEach(page.shelves) { s in
                        if s.items.count > 6 && s.items.allSatisfy({ $0.song == nil }) { GridShelf(shelf: s) } else { ShelfView(shelf: s) }
                    }
                }
                .padding(.vertical)
            }
        }
        .navigationTitle(title)
    }
}

struct SongsBlock: View {
    @Environment(AppModel.self) private var app
    let songs: [Song]
    var body: some View {
        LazyVStack {
            ForEach(Array(songs.enumerated()), id: \.offset) { i, s in
                SongRow(song: s) { app.player.play(songs, startAt: i) }.padding(.horizontal)
            }
        }
    }
}

/// Une rangée affichée en grille (beaucoup d'albums ou de playlists).
struct GridShelf: View {
    let shelf: Shelf
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if !shelf.title.isEmpty { Text(shelf.title).font(.title3.bold()).padding(.horizontal) }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 14)], spacing: 18) {
                ForEach(shelf.items) { ItemCard(item: $0, width: 160) }
            }
            .padding(.horizontal)
        }
    }
}
