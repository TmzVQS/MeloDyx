import MeloKit
import SwiftUI

/// Bibliothèque, comme dans Musique d'Apple : les rubriques (Playlists, Artistes, Albums, Morceaux,
/// Téléchargés), puis les derniers albums ajoutés.
struct LibraryView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.horizontalSizeClass) private var hSize
    @State private var debugPlaylist: String?
    @State private var debugSongs = false

    private static let rows: [(LibraryTab, String)] = [(.PLAYLISTS, "music.note.list"), (.ARTISTS, "music.mic"),
                                                       (.ALBUMS, "square.stack"), (.SONGS, "music.note")]

    var body: some View {
        let recent = Array(app.localAlbums.map { ($0, $0.tracks.map(\.addedAt).max() ?? 0) }.sorted { $0.1 > $1.1 }.prefix(12).map(\.0))
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Self.rows, id: \.0) { tab, icon in
                    NavigationLink { LibraryCategoryView(tab: tab) } label: { LibraryRow(icon: icon, title: tab.label) }
                        .buttonStyle(.plain)
                }
                NavigationLink { DownloadsView() } label: { LibraryRow(icon: "arrow.down.circle", title: "Téléchargements") }
                    .buttonStyle(.plain)
                if !recent.isEmpty {
                    Text("Ajouts récents").font(.title2.bold()).padding(.horizontal).padding(.top, 26).padding(.bottom, 12)
                    LazyVGrid(columns: hSize == .regular ? [GridItem(.adaptive(minimum: 170), spacing: 20)]
                              : [GridItem(.flexible(), spacing: 16), GridItem(.flexible(), spacing: 16)], spacing: 20) {
                        ForEach(recent) { a in
                            NavigationLink { LocalAlbumView(album: a) } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    if hSize == .regular {
                                        GeometryReader { g in CoverView(local: a.tracks[0], size: g.size.width, corner: 8) }.aspectRatio(1, contentMode: .fit)
                                    } else {
                                        CoverView(local: a.tracks[0], size: 170, corner: 8)
                                            .frame(maxWidth: .infinity).aspectRatio(1, contentMode: .fit)
                                    }
                                    Text(a.name).font(.subheadline).lineLimit(1)
                                    Text(a.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal)
                }
            }
            .padding(.bottom, 20)
        }
        .navigationTitle("Bibliothèque")
        #if DEBUG
        .navigationDestination(item: $debugPlaylist) { PlaylistDetailView(playlistID: $0) }
        .navigationDestination(isPresented: $debugSongs) { LibraryCategoryView(tab: .SONGS) }
        .task {
            let a = CommandLine.arguments
            if a.contains("-meloCarres") { app.settings.gridTabs.insert(LibraryTab.SONGS.rawValue) }
            if a.contains("-meloChoisir") { try? await Task.sleep(nanoseconds: 1_000_000_000); debugSongs = true }
            if let i = a.firstIndex(of: "-meloEcran"), i + 1 < a.count, a[i + 1].hasPrefix("playlist:") {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                debugPlaylist = app.playlists.all.first { $0.name == String(a[i + 1].dropFirst(9)) }?.id
            }
        }
        #endif
    }
}

/// Une ligne de la Bibliothèque : icône rouge, titre, chevron, séparateur décalé.
struct LibraryRow: View {
    let icon: String
    let title: String
    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 14) {
                Image(systemName: icon).font(.title3).foregroundStyle(Color.accentColor).frame(width: 30)
                Text(title).font(.title3).foregroundStyle(.primary)
                Spacer()
                Image(systemName: "chevron.right").font(.subheadline.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .padding(.horizontal).padding(.vertical, 12)
            Divider().padding(.leading, 60)
        }
        .contentShape(Rectangle())
    }
}

/// Une rubrique de la Bibliothèque : filtre, tri, carrés ou liste.
struct LibraryCategoryView: View {
    @Environment(AppModel.self) private var app
    let tab: LibraryTab
    @State private var filter = ""

    var body: some View {
        @Bindable var settings = app.settings
        let current = tab
        VStack(spacing: 0) {
            let grid = app.settings.gridTabs.contains(current.rawValue)
            switch current {
            case .SONGS: if grid { SongsGrid(filter: filter) } else { SongsList(filter: filter) }
            case .ALBUMS: if grid { AlbumsGrid(filter: filter) } else { AlbumsList(filter: filter) }
            case .ARTISTS: if grid { ArtistsGrid(filter: filter) } else { ArtistsList(filter: filter) }
            case .PLAYLISTS: if grid { PlaylistsGrid(filter: filter) } else { PlaylistsList(filter: filter) }
            }
        }
        .navigationTitle(tab.label)
        .searchable(text: $filter, prompt: "Filtrer")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Picker("Affichage", selection: Binding(get: { app.settings.gridTabs.contains(current.rawValue) },
                                                           set: { on in if on { app.settings.gridTabs.insert(current.rawValue) } else { app.settings.gridTabs.remove(current.rawValue) } })) {
                        Label("Carrés", systemImage: "square.grid.2x2").tag(true)
                        Label("Liste", systemImage: "list.bullet").tag(false)
                    }
                    if current == .SONGS {
                        Picker("Trier", selection: $settings.librarySort) {
                            ForEach(LibrarySort.allCases, id: \.self) { Text($0.label).tag($0) }
                        }
                    }
                    NavigationLink { DownloadsView() } label: { Label("Téléchargements", systemImage: "arrow.down.circle") }
                    NavigationLink { StorageView() } label: { Label("Stockage", systemImage: "internaldrive") }
                } label: { Image(systemName: "line.3.horizontal.decrease.circle") }
            }
        }
    }
}

// MARK: - Morceaux

struct SongsList: View {
    @Environment(AppModel.self) private var app
    let filter: String
    @State private var selection = Set<String>()
    @State private var editing = false
    @State private var confirmDelete = false

    var body: some View {
        let tracks = app.librarySongs(filter: filter)
        List(selection: editing ? $selection : nil) {
            if tracks.isEmpty {
                Placeholder(icon: "music.note", title: "Aucun morceau sur l'\(DeviceWord.name)",
                            text: "Télécharge des titres, reçois-les de tes autres appareils, ou glisse des fichiers dans « MeloDyx » avec l'app Fichiers.")
            } else {
                HStack {
                    Button { app.play(tracks) } label: { PlayLabel().frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
                    Button { app.play(tracks, shuffled: true) } label: { Label("Aléatoire", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(.bordered)
                }
                .frame(maxWidth: 440)
                .listRowSeparator(.hidden)
                Text("\(tracks.count) morceaux · \(app.library.totalBytes.fileSize)").font(.caption).foregroundStyle(.secondary)
                ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                    SongRow(song: t.song, subtitle: "\(t.artist)\(t.album.isEmpty ? "" : " · " + t.album) · \(t.formatLabel)") {
                        app.play(tracks, startAt: i)
                    }
                    .tag(t.id)
                }
            }
        }
        .listStyle(.plain)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button(editing ? "OK" : "Choisir") { editing.toggle(); selection = [] }
            }
            if editing {
                ToolbarItem(placement: .topBarTrailing) {
                    let all = selection.count == tracks.count && !tracks.isEmpty
                    Button(all ? "Aucun" : "Tout") { selection = all ? [] : Set(tracks.map(\.id)) }
                }
            }
        }
        // Barre d'actions au-dessus des onglets : une barre d'outils « du bas » serait cachée par la barre d'onglets
        .safeAreaInset(edge: .bottom) {
            if editing {
                let songs = tracks.filter { selection.contains($0.id) }.map(\.song)
                SelectionBar(count: songs.count) {
                    app.sheet = .addToPlaylist(songs); editing = false; selection = []
                } playNext: {
                    app.player.playNext(songs); app.say("\(songs.count) à la suite"); editing = false; selection = []
                } queue: {
                    app.player.addToQueue(songs); app.say("\(songs.count) ajoutés à la file"); editing = false; selection = []
                } delete: {
                    confirmDelete = true
                }
                .confirmationDialog(songs.count == 1 ? "Supprimer ce morceau de l'\(DeviceWord.name) ?" : "Supprimer ces \(songs.count) morceaux de l'\(DeviceWord.name) ?",
                                    isPresented: $confirmDelete, titleVisibility: .visible) {
                    Button("Supprimer", role: .destructive) { app.deleteTracks(Set(songs.map(\.id))); selection = []; editing = false }
                    Button("Annuler", role: .cancel) {}
                }
            }
        }
        .environment(\.editMode, .constant(editing ? .active : .inactive))
        #if DEBUG
        .task {
            // Captures : -meloChoisir sélectionne les 3 premiers morceaux
            if CommandLine.arguments.contains("-meloChoisir") { editing = true; selection = Set(tracks.prefix(3).map(\.id)) }
        }
        #endif
    }

    static func sorted(_ list: [LocalTrack], app: AppModel) -> [LocalTrack] {
        switch app.settings.librarySort {
        case .DATE_ADDED: list.sorted { $0.addedAt > $1.addedAt }
        case .TITLE: list.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
        case .ARTIST: list.sorted { ($0.artist.lowercased(), $0.album.lowercased(), $0.trackNumber) < ($1.artist.lowercased(), $1.album.lowercased(), $1.trackNumber) }
        case .ALBUM: list.sorted { ($0.album.lowercased(), $0.discNumber, $0.trackNumber) < ($1.album.lowercased(), $1.discNumber, $1.trackNumber) }
        case .MOST_PLAYED: list.sorted { (app.history.stat($0.id)?.count ?? 0) > (app.history.stat($1.id)?.count ?? 0) }
        case .DURATION: list.sorted { $0.durationSec > $1.durationSec }
        }
    }
}

/// Barre affichée pendant une sélection : nombre choisi et actions groupées, avec leur nom
struct SelectionBar: View {
    let count: Int
    let addToPlaylist: () -> Void
    let playNext: () -> Void
    let queue: () -> Void
    let delete: () -> Void

    var body: some View {
        VStack(spacing: 6) {
            Text(count == 0 ? "Touche les morceaux à choisir" : count == 1 ? "1 morceau choisi" : "\(count) morceaux choisis")
                .font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
            HStack(spacing: 0) {
                action("Playlist", "music.note.list", addToPlaylist)
                action("À la suite", "text.line.first.and.arrowtriangle.forward", playNext)
                action("File", "text.append", queue)
                action("Supprimer", "trash", delete, role: .destructive)
            }
            .disabled(count == 0).opacity(count == 0 ? 0.4 : 1)
        }
        .padding(.top, 8).padding(.bottom, 6)
        .frame(maxWidth: .infinity)
        .background(.bar)
        .overlay(alignment: .top) { Divider() }
    }

    private func action(_ title: String, _ icon: String, _ run: @escaping () -> Void, role: ButtonRole? = nil) -> some View {
        Button(role: role, action: run) {
            VStack(spacing: 3) {
                Image(systemName: icon).font(.title3)
                Text(title).font(.caption2)
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(role == .destructive ? AnyShapeStyle(.red) : AnyShapeStyle(Color.accentColor))
    }
}

// MARK: - Affichage en carrés

/// Une case de grille : pochette carrée (ronde pour un artiste), titre, sous-titre.
struct Tile<Cover: View>: View {
    let title: String
    let subtitle: String
    @ViewBuilder let cover: (CGFloat) -> Cover

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            GeometryReader { g in cover(g.size.width) }.aspectRatio(1, contentMode: .fit)
            Text(title).font(.subheadline).lineLimit(1)
            Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
        .contentShape(Rectangle())
    }
}

/// Grille de cases : trois par ligne sur iPhone, plus grandes sur iPad.
struct TileGrid<Content: View>: View {
    @Environment(\.horizontalSizeClass) private var hSize
    @ViewBuilder let content: () -> Content
    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: hSize == .regular ? 150 : 104), spacing: hSize == .regular ? 18 : 12, alignment: .top)],
                  spacing: hSize == .regular ? 22 : 16, content: content)
    }
}

struct SongsGrid: View {
    @Environment(AppModel.self) private var app
    let filter: String
    @State private var selection = Set<String>()
    @State private var editing = false
    @State private var confirmDelete = false

    var body: some View {
        let tracks = app.librarySongs(filter: filter)
        ScrollView {
            if tracks.isEmpty { Placeholder(icon: "music.note", title: "Aucun morceau sur l'\(DeviceWord.name)") }
            TileGrid {
                ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                    let picked = selection.contains(t.id)
                    Button {
                        if editing { if picked { selection.remove(t.id) } else { selection.insert(t.id) } }
                        else { app.play(tracks, startAt: i) }
                    } label: {
                        Tile(title: t.title, subtitle: t.artist) { w in
                            CoverView(local: t, size: w, corner: 8)
                                .opacity(editing && !picked ? 0.55 : 1)
                                .overlay(alignment: .bottomTrailing) {
                                    if editing {
                                        Image(systemName: picked ? "checkmark.circle.fill" : "circle")
                                            .font(.title2)
                                            .foregroundStyle(picked ? Color.white : Color.white.opacity(0.9), picked ? Color.accentColor : Color.black.opacity(0.25))
                                            .shadow(radius: 2)
                                            .padding(6)
                                    }
                                }
                        }
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        if !editing {
                            InPlaylistsNote(song: t.song)
                            Button { app.player.playNext([t.song]) } label: { Label("Lire ensuite", systemImage: "text.line.first.and.arrowtriangle.forward") }
                            Button { app.player.addToQueue([t.song]) } label: { Label("Ajouter à la file", systemImage: "text.append") }
                            Button { app.sheet = .addToPlaylist([t.song]) } label: { Label("Ajouter à une playlist", systemImage: "music.note.list") }
                            Divider()
                            DeleteSongMenu(id: t.id)
                        }
                    }
                }
            }
            .padding()
        }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button(editing ? "OK" : "Choisir") { editing.toggle(); selection = [] }
            }
            if editing {
                ToolbarItem(placement: .topBarTrailing) {
                    let all = selection.count == tracks.count && !tracks.isEmpty
                    Button(all ? "Aucun" : "Tout") { selection = all ? [] : Set(tracks.map(\.id)) }
                }
            }
        }
        .safeAreaInset(edge: .bottom) {
            if editing {
                let songs = tracks.filter { selection.contains($0.id) }.map(\.song)
                SelectionBar(count: songs.count) {
                    app.sheet = .addToPlaylist(songs); editing = false; selection = []
                } playNext: {
                    app.player.playNext(songs); app.say("\(songs.count) à la suite"); editing = false; selection = []
                } queue: {
                    app.player.addToQueue(songs); app.say("\(songs.count) ajoutés à la file"); editing = false; selection = []
                } delete: {
                    confirmDelete = true
                }
                .confirmationDialog(songs.count == 1 ? "Supprimer ce morceau de l'\(DeviceWord.name) ?" : "Supprimer ces \(songs.count) morceaux de l'\(DeviceWord.name) ?",
                                    isPresented: $confirmDelete, titleVisibility: .visible) {
                    Button("Supprimer", role: .destructive) { app.deleteTracks(Set(songs.map(\.id))); selection = []; editing = false }
                    Button("Annuler", role: .cancel) {}
                }
            }
        }
        #if DEBUG
        .task {
            if CommandLine.arguments.contains("-meloChoisir") { editing = true; selection = Set(tracks.prefix(3).map(\.id)) }
        }
        #endif
    }
}

struct AlbumsList: View {
    @Environment(AppModel.self) private var app
    let filter: String
    var body: some View {
        let albums = app.localAlbums.filter { filter.isEmpty || $0.name.localizedCaseInsensitiveContains(filter) || $0.artist.localizedCaseInsensitiveContains(filter) }
        List(albums) { a in
            NavigationLink { LocalAlbumView(album: a) } label: {
                HStack(spacing: 12) {
                    CoverView(local: a.tracks[0], size: 52, corner: 6)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(a.name).lineLimit(1)
                        Text(a.artist + (a.year > 0 ? " · \(a.year)" : "") + " · \(a.tracks.count) titres").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
            }
        }
        .listStyle(.plain)
        .overlay { if albums.isEmpty { Placeholder(icon: "square.stack", title: "Aucun album") } }
    }
}

struct ArtistsGrid: View {
    @Environment(AppModel.self) private var app
    let filter: String
    var body: some View {
        let list = app.localArtists.filter { filter.isEmpty || $0.name.localizedCaseInsensitiveContains(filter) }
        ScrollView {
            if list.isEmpty { Placeholder(icon: "person.2", title: "Aucun artiste") }
            TileGrid {
                ForEach(list, id: \.name) { a in
                    NavigationLink { LocalArtistView(name: a.name, tracks: a.tracks) } label: {
                        Tile(title: a.name, subtitle: "\(a.tracks.count) morceau(x)") { w in CoverView(local: a.tracks[0], size: w, corner: w / 2, symbol: "person.fill") }
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding()
        }
    }
}

struct PlaylistsGrid: View {
    @Environment(AppModel.self) private var app
    let filter: String
    var body: some View {
        let lists = app.playlists.all.filter { filter.isEmpty || $0.name.localizedCaseInsensitiveContains(filter) }
        ScrollView {
            HStack {
                Button { app.sheet = .newPlaylist([]) } label: { Label("Nouvelle", systemImage: "plus").frame(maxWidth: .infinity) }.buttonStyle(.bordered)
                Button { app.sheet = .importLink } label: { Label("Importer", systemImage: "square.and.arrow.down").frame(maxWidth: .infinity) }.buttonStyle(.bordered)
            }
            .frame(maxWidth: 440).padding(.horizontal)
            TileGrid {
                ForEach([(SmartPlaylists.autoRecent, "Écoutés récemment", "clock"), (SmartPlaylists.autoTop, "Les plus écoutés", "flame"),
                         (SmartPlaylists.autoAdded, "Ajoutés récemment", "sparkles")], id: \.0) { id, name, icon in
                    NavigationLink { AutoPlaylistView(id: id, name: name) } label: {
                        Tile(title: name, subtitle: "Automatique") { w in
                            RoundedRectangle(cornerRadius: 8).fill(Color.accentColor.opacity(0.18))
                                .overlay(Image(systemName: icon).font(.system(size: w / 3)).foregroundStyle(Color.accentColor))
                        }
                    }
                    .buttonStyle(.plain)
                }
                ForEach(lists) { p in
                    NavigationLink { PlaylistDetailView(playlistID: p.id) } label: {
                        Tile(title: p.name, subtitle: p.isSmart ? "Intelligente" : "\(p.entries.count) titres\(p.folder.map { " · " + $0 } ?? "")") { w in
                            CoverView(playlistID: p.id, size: w, corner: 8, symbol: p.isFavorites ? "heart.fill" : p.isSmart ? "wand.and.stars" : "music.note.list")
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding()
        }
    }
}

// MARK: - Albums et artistes

struct LocalAlbum: Hashable, Identifiable {
    var name: String
    var artist: String
    var tracks: [LocalTrack]
    var id: String { artist.lowercased() + "|" + name.lowercased() }
    var year: Int { tracks.map(\.year).max() ?? 0 }
    var seconds: Int { tracks.reduce(0) { $0 + $1.durationSec } }
    var discs: Int { Set(tracks.map(\.discNumber)).count }
}

extension AppModel {
    var localAlbums: [LocalAlbum] {
        let rev = library.revision
        if let c = albumsCache, c.revision == rev { return c.albums }
        let albums = computeAlbums()
        albumsCache = (rev, albums)
        return albums
    }

    var localArtists: [(name: String, tracks: [LocalTrack])] {
        let rev = library.revision
        if let c = artistsCache, c.revision == rev { return c.artists }
        let artists = computeArtists()
        artistsCache = (rev, artists)
        return artists
    }

    /// Morceaux de la bibliothèque filtrés et triés, gardés tant que rien ne change : choisir des morceaux ou
    /// revenir sur la page ne refait plus le tri de 2 500 titres.
    func librarySongs(filter: String) -> [LocalTrack] {
        let sort = settings.librarySort
        // « Les plus écoutés » dépend aussi des écoutes
        let plays = sort == .MOST_PLAYED ? history.stats.values.reduce(0) { $0 + $1.count } : 0
        let key = "\(library.revision)|\(sort.rawValue)|\(plays)|\(filter)"
        if let c = songsCache, c.key == key { return c.tracks }
        let list = SongsList.sorted(library.displayTracks.filter { t in
            filter.isEmpty || [t.title, t.artist, t.album].contains { $0.localizedCaseInsensitiveContains(filter) }
        }, app: self)
        songsCache = (key, list)
        return list
    }

    private func computeAlbums() -> [LocalAlbum] {
        let groups = Dictionary(grouping: library.displayTracks.filter { !$0.album.isEmpty }) { TextTools.norm($0.album) + "|" + TextTools.norm(TextTools.mainArtist($0.artist)) }
        return groups.values.map { ts in
            let sorted = ts.sorted { ($0.discNumber, $0.trackNumber, $0.title) < ($1.discNumber, $1.trackNumber, $1.title) }
            return LocalAlbum(name: sorted[0].album, artist: TextTools.mainArtist(sorted[0].artist), tracks: sorted)
        }
        // Artiste en second : deux albums du même nom ne changent plus de place d'une fois à l'autre
        .sorted { a, b in
            let c = a.name.localizedStandardCompare(b.name)
            return c == .orderedSame ? a.artist.localizedStandardCompare(b.artist) == .orderedAscending : c == .orderedAscending
        }
    }

    private func computeArtists() -> [(name: String, tracks: [LocalTrack])] {
        // « BEYONCÉ » et « Beyoncé » : un seul artiste, sous l'écriture la plus fréquente
        Dictionary(grouping: library.displayTracks) { t -> String in
            let a = TextTools.mainArtist(t.artist), n = TextTools.norm(a)
            return n.isEmpty ? a : n
        }
            .map { _, ts in
                let names = Dictionary(grouping: ts) { TextTools.mainArtist($0.artist) }
                let name = names.max { ($0.value.count, $1.key) < ($1.value.count, $0.key) }?.key ?? ""
                return (name.isEmpty ? "Artiste inconnu" : name, ts)
            }
            .sorted { $0.0.localizedStandardCompare($1.0) == .orderedAscending }
    }
}

struct AlbumsGrid: View {
    @Environment(AppModel.self) private var app
    let filter: String
    var body: some View {
        let albums = app.localAlbums.filter { filter.isEmpty || $0.name.localizedCaseInsensitiveContains(filter) || $0.artist.localizedCaseInsensitiveContains(filter) }
        ScrollView {
            if albums.isEmpty { Placeholder(icon: "square.stack", title: "Aucun album") }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 14)], spacing: 18) {
                ForEach(albums) { a in
                    NavigationLink { LocalAlbumView(album: a) } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            CoverView(local: a.tracks[0], size: 160, corner: 10)
                            Text(a.name).font(.subheadline).lineLimit(1)
                            Text(a.artist + (a.year > 0 ? " · \(a.year)" : "")).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                        .frame(width: 160, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding()
        }
    }
}

struct LocalAlbumView: View {
    @Environment(AppModel.self) private var app
    let album: LocalAlbum
    var body: some View {
        // Les morceaux supprimés pendant que la page est ouverte en partent
        let tracks = album.tracks.compactMap { app.library.track($0.id).map(app.library.display) }
        if tracks.isEmpty { Placeholder(icon: "square.stack", title: "Album vide") }
        else { content(LocalAlbum(name: album.name, artist: album.artist, tracks: tracks)) }
    }

    private func content(_ album: LocalAlbum) -> some View {
        List {
            CollectionHeader(song: album.tracks[0].song, title: album.name, subtitle: album.artist,
                             detail: [album.year > 0 ? "\(album.year)" : "", "\(album.tracks.count) titres", (album.seconds / 60).listenTime,
                                      album.discs > 1 ? "\(album.discs) disques" : ""].filter { !$0.isEmpty }.joined(separator: " · "),
                             play: { app.play(album.tracks) }, shuffle: { app.play(album.tracks, shuffled: true) })
                .listRowSeparator(.hidden)
            if let albumId = album.tracks.compactMap(\.albumId).first {
                NavigationLink(value: AppModel.Route.album(albumId)) { Label("Album complet en ligne", systemImage: "globe") }
            }
            ForEach(Array(album.tracks.enumerated()), id: \.element.id) { i, t in
                SongRow(song: t.song, index: t.trackNumber > 0 ? t.trackNumber : i + 1) { app.play(album.tracks, startAt: i) }
            }
        }
        .listStyle(.plain)
    }
}

struct ArtistsList: View {
    @Environment(AppModel.self) private var app
    let filter: String
    var body: some View {
        let list = app.localArtists.filter { filter.isEmpty || $0.name.localizedCaseInsensitiveContains(filter) }
        List(list, id: \.name) { a in
            NavigationLink { LocalArtistView(name: a.name, tracks: a.tracks) } label: {
                HStack {
                    CoverView(local: a.tracks[0], size: 44, corner: 22, symbol: "person.fill")
                    VStack(alignment: .leading) {
                        Text(a.name)
                        Text("\(a.tracks.count) morceau(x)").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .listStyle(.plain)
        .overlay { if list.isEmpty { Placeholder(icon: "person.2", title: "Aucun artiste") } }
    }
}

struct LocalArtistView: View {
    @Environment(AppModel.self) private var app
    let name: String
    let tracks: [LocalTrack]
    @State private var onlineID: String?

    var body: some View {
        let left = tracks.compactMap { app.library.track($0.id).map(app.library.display) }
        if left.isEmpty { Placeholder(icon: "person.2", title: "Plus aucun morceau") } else { content(left) }
    }

    private func content(_ tracks: [LocalTrack]) -> some View {
        List {
            CollectionHeader(song: tracks[0].song, title: name, detail: "\(tracks.count) morceau(x) sur l'\(DeviceWord.name)", round: true,
                             play: { app.play(tracks) }, shuffle: { app.play(tracks, shuffled: true) })
                .listRowSeparator(.hidden)
            if let onlineID {
                NavigationLink(value: AppModel.Route.artist(onlineID)) { Label("Page de l'artiste (albums, radio, similaires)", systemImage: "globe") }
            }
            ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in SongRow(song: t.song) { app.play(tracks, startAt: i) } }
        }
        .listStyle(.plain)
        .task {
            if let id = tracks.compactMap(\.artistId).first { onlineID = id; return }
            let page = try? await InnerTube.shared.search(name, filter: .artists)
            onlineID = page?.items.first { $0.kind == .artist && TextTools.norm($0.title) == TextTools.norm(name) }?.id
        }
    }
}

// MARK: - Playlists

struct PlaylistsList: View {
    @Environment(AppModel.self) private var app
    let filter: String
    @State private var newFolder = ""
    @State private var renamed: String?
    @State private var askFolder = false

    var body: some View {
        let lists = app.playlists.all.filter { filter.isEmpty || $0.name.localizedCaseInsensitiveContains(filter) }
        List {
            Section {
                Button { app.sheet = .newPlaylist([]) } label: { Label("Nouvelle playlist", systemImage: "plus") }
                Button { app.sheet = .smartEditor(nil) } label: { Label("Nouvelle playlist intelligente", systemImage: "wand.and.stars") }
                Button { app.sheet = .importLink } label: { Label("Importer (YouTube, Spotify, Deezer, Apple Music, liste)", systemImage: "square.and.arrow.down") }
                NavigationLink { AppleMusicImportView() } label: { Label("Mes playlists Apple Music", systemImage: "applelogo") }
            }
            Section("Automatiques") {
                autoRow(SmartPlaylists.autoRecent, "Écoutés récemment", "clock")
                autoRow(SmartPlaylists.autoTop, "Les plus écoutés", "flame")
                autoRow(SmartPlaylists.autoAdded, "Ajoutés récemment", "sparkles")
            }
            let root = lists.filter { $0.folder == nil }
            Section("Mes playlists") {
                ForEach(root) { PlaylistRow(playlist: $0) }
            }
            ForEach(app.playlists.folders, id: \.self) { f in
                Section {
                    ForEach(lists.filter { $0.folder == f }) { PlaylistRow(playlist: $0) }
                } header: {
                    HStack {
                        Label(f, systemImage: "folder")
                        Spacer()
                        Menu {
                            Button("Renommer") { newFolder = f; renamed = f; askFolder = true }
                            Button("Supprimer le dossier (les playlists restent)", role: .destructive) { app.playlists.removeFolder(f) }
                        } label: { Image(systemName: "ellipsis") }
                    }
                }
            }
            Section {
                if !app.missing.isEmpty {
                    NavigationLink { MissingTracksView() } label: { Label("Titres introuvables (\(app.missing.count))", systemImage: "questionmark.circle") }
                }
                NavigationLink { TrashView() } label: { Label("Supprimées récemment (\(app.playlists.trash.count))", systemImage: "trash") }
            }
        }
        .alert("Renommer le dossier", isPresented: $askFolder) {
            TextField("Nom", text: $newFolder)
            Button("OK") {
                let name = newFolder.trimmingCharacters(in: .whitespacesAndNewlines)
                if let old = renamed, !name.isEmpty, name != old { app.playlists.renameFolder(old, to: name) }
            }
            Button("Annuler", role: .cancel) {}
        }
    }

    private func autoRow(_ id: String, _ name: String, _ icon: String) -> some View {
        NavigationLink { AutoPlaylistView(id: id, name: name) } label: { Label(name, systemImage: icon) }
    }
}

struct PlaylistRow: View {
    @Environment(AppModel.self) private var app
    let playlist: LocalPlaylist
    var body: some View {
        NavigationLink { PlaylistDetailView(playlistID: playlist.id) } label: {
            HStack(spacing: 12) {
                CoverView(playlistID: playlist.id, size: 52, symbol: playlist.isFavorites ? "heart.fill" : playlist.isSmart ? "wand.and.stars" : "music.note.list")
                VStack(alignment: .leading, spacing: 2) {
                    Text(playlist.name).lineLimit(1)
                    Text(playlist.isSmart ? "Intelligente" : "\(playlist.entries.count) titres\(playlist.autoSync ? " · synchronisée" : "")")
                        .font(.caption).foregroundStyle(.secondary)
                }
                if app.settings.pins.contains(playlist.id) { Spacer(); Image(systemName: "pin.fill").font(.caption).foregroundStyle(.secondary) }
            }
        }
    }
}

struct AutoPlaylistView: View {
    @Environment(AppModel.self) private var app
    let id: String
    let name: String
    var body: some View {
        let songs = app.autoPlaylist(id)
        List {
            CollectionHeader(title: name, detail: "\(songs.count) titres", play: { app.player.play(songs) }, shuffle: { app.player.play(songs, shuffled: true) })
                .listRowSeparator(.hidden)
            ForEach(Array(songs.enumerated()), id: \.element.id) { i, s in SongRow(song: s) { app.player.play(songs, startAt: i) } }
        }
        .listStyle(.plain)
        .navigationTitle(name)
    }
}

/// Une playlist : lecture, téléchargement des manquants, glisser-déposer, options.
struct PlaylistDetailView: View {
    @Environment(AppModel.self) private var app
    let playlistID: String
    @State private var renaming = false
    @State private var newName = ""
    @State private var folder = ""
    @State private var askFolder = false
    @State private var pickCover = false
    @State private var filter = ""

    var body: some View {
        if let p = app.playlists.playlist(playlistID) {
            let songs: [Song] = p.smart.map { app.smartTracks($0).map(\.song) } ?? p.entries.map(\.song)
            let missing = songs.filter { !app.isDownloaded($0) && !$0.isLocalOnly }
            let q = TextTools.norm(filter)
            // Pendant une recherche : seuls les titres trouvés, mais la lecture enchaîne sur toute la playlist
            let shown: [(Int, Song)] = Array(songs.enumerated()).filter { q.isEmpty || TextTools.norm($0.element.title + " " + $0.element.artist + " " + ($0.element.album ?? "")).contains(q) }
            List {
                CollectionHeader(playlistID: p.id, title: p.name,
                                 detail: "\(songs.count) titres · \((songs.reduce(0) { $0 + $1.durationSec } / 60).listenTime)",
                                 play: { app.player.play(songs) }, shuffle: { app.player.play(songs, shuffled: true) })
                    .listRowSeparator(.hidden)
                if !missing.isEmpty {
                    Button { let n = app.downloads.enqueue(missing, playlistID: p.id); app.say("\(n) titre(s) à télécharger") } label: {
                        Label("Télécharger les \(missing.count) manquants", systemImage: "arrow.down.circle")
                    }
                }
                ForEach(shown, id: \.1.id) { i, s in
                    SongRow(song: s, playlistID: p.isSmart ? nil : p.id) { app.player.play(songs, startAt: i) }
                }
                .onMove(perform: p.isSmart || !q.isEmpty ? nil : { from, to in app.playlists.move(p.id, from: from, to: to) })
                .onDelete(perform: p.isSmart ? nil : { idx in app.playlists.remove(p.id, ids: Set(idx.map { shown[$0].1.id })) })
                if !q.isEmpty && shown.isEmpty {
                    Text("Aucun titre ne correspond").foregroundStyle(.secondary).frame(maxWidth: .infinity).listRowSeparator(.hidden)
                }
            }
            .listStyle(.plain)
            .searchable(text: $filter, placement: .navigationBarDrawer(displayMode: .always), prompt: "Rechercher dans la playlist")
            .navigationTitle(p.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if !p.isSmart { EditButton() }
                Menu {
                    Button { app.settings.togglePin(p.id) } label: {
                        Label(app.settings.pins.contains(p.id) ? "Désépingler" : "Épingler à l'accueil", systemImage: "pin")
                    }
                    if p.isSmart { Button { app.sheet = .smartEditor(p) } label: { Label("Modifier les règles", systemImage: "wand.and.stars") } }
                    if !p.isFavorites {
                        Button { newName = p.name; renaming = true } label: { Label("Renommer", systemImage: "pencil") }
                        Button { folder = p.folder ?? ""; askFolder = true } label: { Label("Ranger dans un dossier", systemImage: "folder") }
                        Button { pickCover = true } label: { Label("Pochette…", systemImage: "photo") }
                    }
                    if p.canSync {
                        Toggle("Synchronisée avec la source", isOn: Binding(get: { p.autoSync }, set: { app.playlists.setSyncOptions(p.id, autoSync: $0, autoDownload: p.autoDownload) }))
                        Button { Task { await app.refreshSyncedPlaylists(force: true) } } label: { Label("Relire la source maintenant", systemImage: "arrow.clockwise") }
                    }
                    Toggle("Télécharger les nouveaux titres", isOn: Binding(get: { p.autoDownload }, set: { app.playlists.setSyncOptions(p.id, autoSync: p.autoSync, autoDownload: $0) }))
                    Button { app.player.addToQueue(songs) } label: { Label("Ajouter à la file", systemImage: "text.append") }
                    ShareLink(item: M3UExport { app.m3u(p) }, preview: SharePreview("\(p.name).m3u")) { Label("Exporter en M3U", systemImage: "doc.text") }
                    if !p.isFavorites {
                        Button(role: .destructive) { app.playlists.delete(p.id); app.say("Playlist mise à la corbeille (30 jours)") } label: {
                            Label("Supprimer", systemImage: "trash")
                        }
                    }
                } label: { Image(systemName: "ellipsis.circle") }
            }
            .alert("Renommer", isPresented: $renaming) {
                TextField("Nom", text: $newName)
                Button("OK") { app.playlists.rename(p.id, newName) }
                Button("Annuler", role: .cancel) {}
            }
            .alert("Dossier", isPresented: $askFolder) {
                TextField("Nom du dossier (vide = aucun)", text: $folder)
                Button("OK") { app.playlists.setFolder(p.id, folder: folder) }
                Button("Annuler", role: .cancel) {}
            }
            .sheet(isPresented: $pickCover) { CoverPicker(playlistID: p.id) }
        } else {
            Placeholder(icon: "music.note.list", title: "Playlist introuvable")
        }
    }
}

struct TrashView: View {
    @Environment(AppModel.self) private var app
    @State private var confirm = false
    @State private var alsoTracks = false

    var body: some View {
        List {
            if app.playlists.trash.isEmpty { Placeholder(icon: "trash", title: "La corbeille est vide") }
            ForEach(app.playlists.trash) { p in
                HStack {
                    VStack(alignment: .leading) {
                        Text(p.name)
                        Text("\(p.entries.count) titres · supprimée le \(Date(timeIntervalSince1970: Double(p.deletedAt) / 1000).formatted(date: .abbreviated, time: .omitted))")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Restaurer") { app.playlists.restoreDeleted(p.id) }.buttonStyle(.bordered)
                }
                .swipeActions { Button("Effacer", role: .destructive) { app.playlists.deleteForever(p.id) } }
            }
        }
        .navigationTitle("Supprimées récemment")
        .toolbar { if !app.playlists.trash.isEmpty { Button("Vider") { confirm = true } } }
        .confirmationDialog("Vider la corbeille ?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Vider", role: .destructive) { _ = app.playlists.emptyTrash() }
            Button("Vider et supprimer les morceaux qui n'étaient que dans ces playlists", role: .destructive) {
                let gone = app.playlists.emptyTrash()
                // Le même son peut être dans une autre playlist sous un autre identifiant
                let songs = app.playlists.all.flatMap { $0.entries.map(\.song) }
                let kept = Set(songs.map(\.id)).union(songs.compactMap { app.library.track(for: $0)?.id })
                let only = Set(gone.flatMap { $0.entries.map(\.id) }).subtracting(kept).filter { app.library.contains($0) }
                if !only.isEmpty { app.deleteTracks(only) }
            }
        } message: { Text("Les playlists seront effacées pour de bon, sur tous tes appareils synchronisés.") }
    }
}

/// Titres qu'un import n'a pas retrouvés : chercher autrement, écouter, choisir le bon.
struct MissingTracksView: View {
    @Environment(AppModel.self) private var app
    var body: some View {
        List {
            ForEach(app.missing) { m in
                NavigationLink { MissingSearch(item: m) } label: {
                    VStack(alignment: .leading) {
                        Text(m.label)
                        Text(m.collection).font(.caption).foregroundStyle(.secondary)
                    }
                }
                .swipeActions { Button("Oublier", role: .destructive) { app.dismissMissing(m) } }
            }
        }
        .navigationTitle("Titres introuvables")
        .toolbar { Button("Tout oublier") { app.dismissMissing(nil) } }
    }
}

struct MissingSearch: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let item: MissingTrack
    @State private var query = ""
    @State private var results: [Song] = []

    var body: some View {
        List {
            Section {
                TextField("Recherche", text: $query).onSubmit { search() }
                Toggle("Vidéos YouTube aussi", isOn: $videos).onChange(of: videos) { _, _ in search() }
            }
            ForEach(results) { s in
                HStack {
                    SongRow(song: s) { app.player.play([s]) }
                    Button("Choisir") { app.resolveMissing(item, with: s); dismiss() }.buttonStyle(.borderedProminent).controlSize(.small)
                }
            }
        }
        .navigationTitle(item.label)
        .onAppear { query = item.query; search() }
    }

    @State private var videos = false

    private func search() {
        let (q, v) = (query, videos)
        Task {
            let found = (try? await InnerTube.shared.search(q, filter: v ? .videos : .songs))?.items.compactMap(\.song) ?? []
            // Une recherche plus récente est en route
            if q == query && v == videos { results = found }
        }
    }
}
