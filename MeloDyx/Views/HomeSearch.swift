import MeloKit
import SwiftUI

// MARK: - Accueil

/// Écoutés récemment, éléments épinglés, mix d'après tes artistes, tes plus écoutés, derniers ajouts, nouveautés.
struct HomeView: View {
    @Environment(AppModel.self) private var app
    @State private var online: OnlinePage?
    @State private var offline = false
    @State private var debugRecap = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                if !app.missing.isEmpty {
                    NavigationLink { MissingTracksView() } label: {
                        Label("\(app.missing.count) titre(s) introuvable(s) à chercher", systemImage: "magnifyingglass.circle.fill")
                            .frame(maxWidth: .infinity, alignment: .leading).padding()
                            .background(Color.orange.opacity(0.15), in: RoundedRectangle(cornerRadius: 12))
                    }
                    .buttonStyle(.plain).padding(.horizontal)
                }
                pinned
                let recent = app.history.recent(20).map(\.entry.song)
                if !recent.isEmpty { recentCards(recent) }
                if !app.newReleases.isEmpty { newReleases }
                let top = app.history.top(20).map(\.entry.song)
                if top.count >= 5 { songShelf("Tes plus écoutés", top) }
                let added = app.recentlyAdded(20)
                if !added.isEmpty { songShelf("Derniers ajouts", added) }
                NavigationLink { RecapView() } label: {
                    Label("Ton récap d'écoute", systemImage: "chart.bar.xaxis").frame(maxWidth: .infinity, alignment: .leading).padding()
                        .background(Color.accentColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain).padding(.horizontal)
                if let online { ForEach(online.shelves) { ShelfView(shelf: $0) } }
                else if offline {
                    // Sans internet, la roue tournait pour toujours
                    Text("Pas de connexion : tire vers le bas pour réessayer.").font(.callout).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                } else { ProgressView().frame(maxWidth: .infinity) }
                if app.library.tracks.isEmpty && app.history.stats.isEmpty {
                    Placeholder(icon: "music.note", title: "Bienvenue dans MéloDyx",
                                text: "Cherche un titre, un album ou colle un lien YouTube, Spotify, Deezer ou Apple Music.")
                }
            }
            .padding(.vertical)
        }
        .navigationTitle("Accueil")
        #if DEBUG
        .navigationDestination(isPresented: $debugRecap) { RecapView() }
        .task { if CommandLine.arguments.contains("recap") { try? await Task.sleep(nanoseconds: 1_000_000_000); debugRecap = true } }
        #endif
        .task { if online == nil { await loadHome() } }
        .onChange(of: app.downloads.online) { _, on in if on && online == nil { Task { await loadHome() } } }
        .refreshable {
            await loadHome()
            await app.refreshNewReleases()
        }
    }

    /// Un échec garde ce qui est déjà affiché.
    private func loadHome() async {
        if let p = try? await InnerTube.shared.home() { online = p; offline = false }
        else if !Task.isCancelled { offline = true }
    }

    /// Comme Musique : grandes pochettes qui défilent, titre de rubrique avec « › » vers la liste complète
    private func recentCards(_ songs: [Song]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            NavigationLink { AutoPlaylistView(id: SmartPlaylists.autoRecent, name: "Écoutés récemment") } label: {
                HStack(spacing: 4) {
                    Text("Écoutés récemment").font(.title2.bold())
                    Image(systemName: "chevron.right").font(.title3.bold()).foregroundStyle(.secondary)
                }
            }
            .buttonStyle(.plain).padding(.horizontal)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(Array(songs.enumerated()), id: \.offset) { i, song in
                        Button { app.player.play(songs, startAt: i) } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                CoverView(song: song, size: 200, corner: 12)
                                    .shadow(color: .black.opacity(0.15), radius: 6, y: 3)
                                Text(song.title).font(.subheadline.weight(.medium)).lineLimit(1)
                                Text(song.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                            }
                            .frame(width: 200, alignment: .leading)
                        }
                        .buttonStyle(.plain)
                        .contextMenu { SongMenuItems(song: song, playlistID: nil) }
                    }
                }
                .padding(.horizontal)
            }
            .scrollTargetBehavior(.viewAligned)
        }
    }

    private func songShelf(_ title: String, _ songs: [Song]) -> some View {
        ShelfView(shelf: Shelf(title: title, items: songs.map { OnlineItem(kind: .song, id: $0.id, title: $0.title, subtitle: $0.artist, thumbnailUrl: $0.thumbnailUrl, song: $0) }))
    }

    @ViewBuilder private var pinned: some View {
        let items = app.settings.pins.compactMap { id -> LocalPlaylist? in app.playlists.playlist(id) }
        if !items.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Épinglés").font(.title3.bold()).padding(.horizontal)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 14) {
                        ForEach(items) { p in
                            NavigationLink { PlaylistDetailView(playlistID: p.id) } label: {
                                VStack(alignment: .leading) {
                                    CoverView(playlistID: p.id, size: 130, corner: 10, symbol: "music.note.list")
                                    Text(p.name).font(.subheadline).lineLimit(1).frame(width: 130, alignment: .leading)
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal)
                }
            }
        }
    }

    private var newReleases: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Nouveautés de tes artistes").font(.title3.bold()).padding(.horizontal)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: 14) {
                    ForEach(app.newReleases, id: \.self) { r in
                        Button { app.route = .search(r.artist + " " + r.title) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                CoverView(url: r.coverUrl, size: 140, corner: 10)
                                Text(r.title).font(.subheadline).lineLimit(1)
                                Text("\(r.artist) · \(r.date)").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                            }
                            .frame(width: 140, alignment: .leading)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal)
            }
        }
    }
}

// MARK: - Recherche

/// Musique (YouTube Music) ou vidéos, suggestions, liens collés ; « Parcourir » quand rien n'est tapé.
struct SearchView: View {
    @Environment(AppModel.self) private var app
    var initial: String? = nil
    @State private var query = ""
    @State private var results: [OnlineItem] = []
    @State private var continuation: String?
    @State private var suggestions: [String] = []
    @State private var loading = false
    @State private var error: String?
    @State private var submitted = ""
    @State private var filter: Filter = .songs
    /// Change à chaque recherche : la réponse d'une recherche dépassée est ignorée.
    @State private var generation = 0
    @State private var started = false

    enum Filter: String, CaseIterable {
        case songs = "Titres", videos = "Vidéos", albums = "Albums", artists = "Artistes", playlists = "Playlists"
        var yt: InnerTube.Filter {
            switch self { case .songs: .songs; case .videos: .videos; case .albums: .albums; case .artists: .artists; case .playlists: .playlists }
        }
    }

    var body: some View {
        List {
            if submitted.isEmpty {
                if !suggestions.isEmpty && !query.isEmpty {
                    ForEach(suggestions, id: \.self) { s in
                        Button { query = s; submit() } label: { Label(s, systemImage: "magnifyingglass") }.foregroundStyle(.primary)
                    }
                } else {
                    Section {
                        NavigationLink(value: AppModel.Route.online("FEmusic_moods_and_genres|", title: "Humeurs et genres")) {
                            Label("Humeurs et genres", systemImage: "theatermasks")
                        }
                        NavigationLink(value: AppModel.Route.online("FEmusic_charts|", title: "Classements")) {
                            Label("Classements et tendances", systemImage: "chart.line.uptrend.xyaxis")
                        }
                        NavigationLink(value: AppModel.Route.online("FEmusic_new_releases|", title: "Nouveautés")) {
                            Label("Nouveautés", systemImage: "sparkles")
                        }
                        Button { app.sheet = .importLink } label: { Label("Importer une playlist (lien, liste…)", systemImage: "square.and.arrow.down") }
                    }
                    .labelStyle(AlignedIconLabelStyle())
                    BrowseMoods()
                }
            } else {
                Picker("Type", selection: $filter) { ForEach(Filter.allCases, id: \.self) { Text($0.rawValue).tag($0) } }
                    .pickerStyle(.segmented)
                    .listRowSeparator(.hidden)
                    .onChange(of: filter) { _, _ in submit() }
                if let error { Text(error).foregroundStyle(.orange) }
                let songs = results.compactMap(\.song)
                ForEach(results) { it in
                    if let s = it.song {
                        SongRow(song: s) {
                            app.player.play(songs, startAt: songs.firstIndex(of: s) ?? 0)
                        }
                    } else {
                        Button { app.openItem(it) } label: {
                            HStack(spacing: 12) {
                                CoverView(url: it.thumbnailUrl, size: 54, corner: it.kind == .artist ? 27 : 6,
                                          symbol: it.kind == .artist ? "person.fill" : "square.stack")
                                VStack(alignment: .leading) {
                                    Text(it.title).lineLimit(1)
                                    Text(it.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
                if continuation != nil {
                    ProgressView().frame(maxWidth: .infinity).id(continuation).onAppear { more() }
                } else if loading {
                    ProgressView().frame(maxWidth: .infinity)
                } else if results.isEmpty {
                    Text("Aucun résultat").foregroundStyle(.secondary)
                }
            }
        }
        .listStyle(.plain)
        .navigationTitle("Rechercher")
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Titre, artiste, album ou lien")
        .onSubmit(of: .search) { submit() }
        .onChange(of: query) { _, q in
            // Texte modifié après une recherche : les suggestions reviennent
            if q.trimmingCharacters(in: .whitespacesAndNewlines) != submitted { submitted = ""; results = []; continuation = nil; generation += 1; loading = false }
            if q.isEmpty { suggestions = [] }
            Task {
                try? await Task.sleep(nanoseconds: 250_000_000)
                guard q == query, !q.hasPrefix("http") else { return }
                let found = (try? await InnerTube.shared.suggestions(q)) ?? []
                if q == query { suggestions = found }
            }
        }
        .onAppear {
            // Une seule fois : au retour d'un album, la recherche n'est pas refaite
            if let q = app.pendingSearch ?? (started ? nil : initial) { query = q; app.pendingSearch = nil; submit() }
            started = true
        }
        .onChange(of: app.pendingSearch) { _, q in if let q { query = q; app.pendingSearch = nil; submit() } }
    }

    private func submit() {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }
        if q.contains("://") { Task { await app.open(link: q) }; return }
        submitted = q
        generation += 1
        let mine = generation
        results = []
        continuation = nil
        error = nil
        loading = true
        Task {
            do {
                let page = try await InnerTube.shared.search(q, filter: filter.yt)
                guard mine == generation else { return }
                results = page.items
                continuation = page.continuation
            } catch {
                guard mine == generation else { return }
                self.error = error.localizedDescription
            }
            loading = false
        }
    }

    private func more() {
        guard let c = continuation else { return }
        let mine = generation
        continuation = nil
        loading = true
        // Tâche à part : celle de la roue était annulée dès qu'elle disparaissait, et la suite n'arrivait jamais
        Task {
            let page = try? await InnerTube.shared.searchMore(c)
            guard mine == generation else { return }
            loading = false
            guard let page else { return }
            let known = Set(results.map(\.id))
            results += page.items.filter { !known.contains($0.id) }
            continuation = page.continuation
        }
    }
}

/// Humeurs et genres (boutons) pour « Parcourir ».
struct BrowseMoods: View {
    @State private var page: OnlinePage?
    var body: some View {
        ForEach(page?.shelves ?? []) { s in
            Section(s.title) {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 10)], spacing: 10) {
                    ForEach(s.items) { it in
                        NavigationLink(value: AppModel.Route.online(it.id + "|" + (it.params ?? ""), title: it.title)) {
                            Text(it.title).font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 44)
                                .background(Color.accentColor.opacity(0.14), in: RoundedRectangle(cornerRadius: 10))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .task { if page == nil { page = try? await InnerTube.shared.moods() } }
    }
}

/// Icônes de liste dans une colonne de largeur fixe : les icônes larges (masques…) ne dépassent plus à gauche.
struct AlignedIconLabelStyle: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 14) {
            configuration.icon.foregroundStyle(.tint).frame(width: 28, alignment: .center)
            configuration.title
        }
    }
}
