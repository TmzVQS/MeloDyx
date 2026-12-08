import MeloKit
import SwiftUI

enum MainTab: Hashable { case home, search, library, settings }

struct RootView: View {
    @Environment(AppModel.self) private var app
    @State private var tab: MainTab = .home
    @State private var paths: [MainTab: [AppModel.Route]] = [:]

    var body: some View {
        @Bindable var app = app
        TabView(selection: $tab) {
            stack(.home) { HomeView() }
                .tabItem { Label("Accueil", systemImage: "house.fill") }.tag(MainTab.home)
            stack(.search) { SearchView() }
                .tabItem { Label("Rechercher", systemImage: "magnifyingglass") }.tag(MainTab.search)
            stack(.library) { LibraryView() }
                .tabItem { Label("Bibliothèque", systemImage: "square.stack.fill") }.tag(MainTab.library)
            stack(.settings) { SettingsView() }
                .tabItem { Label("Réglages", systemImage: "gearshape.fill") }.tag(MainTab.settings)
        }
        .overlay(alignment: .top) { banners }
        .sheet(isPresented: $app.showPlayer) { PlayerView().environment(app) }
        .sheet(item: $app.sheet) { s in sheetView(s).environment(app) }
        .onChange(of: app.route) { _, r in
            guard let r else { return }
            app.showPlayer = false
            if case .search(let q) = r {
                tab = .search
                app.pendingSearch = q
            } else {
                paths[tab, default: []].append(r)
            }
            app.route = nil
        }
        #if DEBUG
        // Captures du simulateur : -meloEcran accueil|recherche|biblio|reglages|lecteur|playlist:<nom>
        .task {
            let a = CommandLine.arguments
            guard let i = a.firstIndex(of: "-meloEcran"), i + 1 < a.count else { return }
            let e = a[i + 1]
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            switch e {
            case "recherche": tab = .search
            case "biblio": tab = .library
            case "reglages": tab = .settings
            case "lecteur": app.showPlayer = true
            default:
                if e.hasPrefix("playlist:") { tab = .library }
            }
        }
        #endif
        .fullScreenCover(isPresented: Binding(get: { !app.settings.onboardingDone }, set: { _ in })) {
            OnboardingView().environment(app)
        }
    }

    private func stack<V: View>(_ t: MainTab, @ViewBuilder root: () -> V) -> some View {
        NavigationStack(path: Binding(get: { paths[t] ?? [] }, set: { paths[t] = $0 })) {
            root()
                .navigationDestination(for: AppModel.Route.self) { RouteView(route: $0) }
        }
        // Le lecteur au-dessus de la barre d'onglets, dans la zone sûre de chaque onglet : les listes (pages
        // ouvertes ensuite comprises) défilent jusqu'au bout sans que le dernier titre reste caché dessous
        .safeAreaInset(edge: .bottom, spacing: 0) { MiniPlayer().padding(.bottom, 4) }
    }

    @ViewBuilder private var banners: some View {
        VStack(spacing: 6) {
            if let p = app.importProgress {
                HStack(spacing: 10) {
                    ProgressView()
                    VStack(alignment: .leading) {
                        Text(p.title).font(.subheadline.bold()).lineLimit(1)
                        Text(p.total > 0 ? "Recherche des titres : \(p.done)/\(p.total)" : "Lecture…").font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                .padding(12).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            }
            if let t = app.toast {
                Text(t).font(.subheadline.weight(.medium)).padding(.horizontal, 16).padding(.vertical, 10)
                    .background(.regularMaterial, in: Capsule())
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .padding(.horizontal)
        .animation(.spring, value: app.toast)
    }

    @ViewBuilder private func sheetView(_ s: AppSheet) -> some View {
        switch s {
        case .addToPlaylist(let songs): AddToPlaylistSheet(songs: songs)
        case .editTrack(let t): EditTrackSheet(track: t)
        case .importLink: ImportSheet()
        case .newPlaylist(let songs): NewPlaylistSheet(songs: songs)
        case .smartEditor(let p): SmartPlaylistEditor(existing: p)
        case .scan(let purpose): ScannerSheet(purpose: purpose)
        case .pairingCode: PairingCodeSheet()
        }
    }
}

/// La page d'une destination (album, artiste, playlist en ligne, page « Plus »…).
struct RouteView: View {
    let route: AppModel.Route
    var body: some View {
        switch route {
        case .album(let id): OnlineAlbumView(browseId: id)
        case .artist(let id): ArtistView(browseId: id)
        case .playlist(let id): OnlinePlaylistView(playlistId: id)
        case .online(let key, let title): BrowsePageView(key: key, title: title)
        case .search(let q): SearchView(initial: q)
        }
    }
}
