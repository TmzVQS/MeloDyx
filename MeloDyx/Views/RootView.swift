import MeloKit
import SwiftUI

enum MainTab: Hashable { case home, library, downloads, search }

struct RootView: View {
    @Environment(AppModel.self) private var app
    @State private var tab: MainTab = .home
    @State private var paths: [MainTab: [AppModel.Route]] = [:]
    @Namespace private var playerNS

    var body: some View {
        @Bindable var app = app
        tabs
        .modifier(SidebarOnPad())
        .modifier(DockedMiniPlayer(show: app.player.current != nil))
        .environment(\.playerNamespace, playerNS)
        .overlay(alignment: .top) { banners }
        .modifier(ToastOverlay(host: .root))
        .sheet(isPresented: $app.showSettings) {
            NavigationStack {
                SettingsView().toolbar { ToolbarItem(placement: .confirmationAction) { Button("OK") { app.showSettings = false } } }
            }
            .appSheets(.settings)
            .modifier(ToastOverlay(host: .settings))
            .environment(app)
            .bigSheetOnPad()
        }
        // Plein écran comme Musique : s'ouvre en zoomant depuis le mini-lecteur, se ferme en glissant vers le bas
        .fullScreenCover(isPresented: $app.showPlayer) { PlayerView().appSheets(.player).modifier(ToastOverlay(host: .player)).environment(app).playerZoomDestination(playerNS) }
        .appSheets(.root)
        .onChange(of: app.route) { _, r in
            guard let r else { return }
            app.showPlayer = false
            app.showSettings = false   // sinon la page s'ouvrait derrière les Réglages
            if case .search(let q) = r {
                tab = .search
                paths[.search] = []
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
            // iPad : -meloPaysage tourne l'écran
            if a.contains("-meloPaysage"), let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene {
                scene.requestGeometryUpdate(.iOS(interfaceOrientations: .landscapeRight)) { print("MELOTEST paysage refusé : \($0.localizedDescription)") }
            }
            guard let i = a.firstIndex(of: "-meloEcran"), i + 1 < a.count else { return }
            let e = a[i + 1]
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            switch e {
            case "recherche": tab = .search
            case "biblio": tab = .library
            case "telecharger": tab = .downloads
            case "reglages", "retires", "doublons": app.showSettings = true
            case "lecteur", "lecteur-paroles", "lecteur-file": app.showPlayer = true
            case "jumeler":
                app.showSettings = true
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                app.sheet = .scan(.domotech)
            case "jumeler-scan", "jumeler-code":
                app.showSettings = true
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                app.sheet = e == "jumeler-code" ? .pairingCode : .scan(.device)
            case "lecteur-ajouter":
                app.showPlayer = true
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if let s = app.player.current?.song { app.sheet = .addToPlaylist([s]) }
            case "ajouter": if let t = app.library.tracks.first { app.sheet = .addToPlaylist([t.song]) }
            default:
                if e.hasPrefix("playlist:") { tab = .library }
            }
        }
        #endif
        .fullScreenCover(isPresented: Binding(get: { !app.settings.onboardingDone }, set: { _ in })) {
            OnboardingView().environment(app)
        }
    }

    /// Onglets comme dans Musique d'Apple : Accueil, Bibliothèque, et Rechercher à part (à droite, iOS 18+).
    @ViewBuilder private var tabs: some View {
        if #available(iOS 18, *) {
            TabView(selection: $tab) {
                Tab("Accueil", systemImage: "house.fill", value: MainTab.home) { stack(.home, profile: true) { HomeView() } }
                Tab("Bibliothèque", systemImage: "square.stack.fill", value: MainTab.library) { stack(.library, profile: true) { LibraryView() } }
                Tab("À télécharger", systemImage: "arrow.down.circle.fill", value: MainTab.downloads) { stack(.downloads) { DownloadsView() } }
                    .badge(TransferMonitor.shared.waiting(app.downloads.jobs).count + TransferMonitor.shared.remaining.count)
                Tab("Rechercher", systemImage: "magnifyingglass", value: MainTab.search, role: .search) { stack(.search) { SearchView() } }
            }
        } else {
            TabView(selection: $tab) {
                stack(.home, profile: true) { HomeView() }
                    .tabItem { Label("Accueil", systemImage: "house.fill") }.tag(MainTab.home)
                stack(.library, profile: true) { LibraryView() }
                    .tabItem { Label("Bibliothèque", systemImage: "square.stack.fill") }.tag(MainTab.library)
                stack(.downloads) { DownloadsView() }
                    .tabItem { Label("À télécharger", systemImage: "arrow.down.circle.fill") }.tag(MainTab.downloads)
                    .badge(TransferMonitor.shared.waiting(app.downloads.jobs).count + TransferMonitor.shared.remaining.count)
                stack(.search) { SearchView() }
                    .tabItem { Label("Rechercher", systemImage: "magnifyingglass") }.tag(MainTab.search)
            }
        }
    }

    private func stack<V: View>(_ t: MainTab, profile: Bool = false, @ViewBuilder root: () -> V) -> some View {
        NavigationStack(path: Binding(get: { paths[t] ?? [] }, set: { paths[t] = $0 })) {
            root()
                .navigationDestination(for: AppModel.Route.self) { RouteView(route: $0) }
                // Comme Musique sous iOS 26 : grand titre sur la même ligne que la pastille de profil
                .toolbarTitleDisplayMode(profile ? .inlineLarge : .automatic)
                .toolbar {
                    if profile {
                        ToolbarItem(placement: .topBarTrailing) {
                            Button { app.showSettings = true } label: {
                                Image(systemName: "person.crop.circle").font(.title2).foregroundStyle(Color.accentColor)
                            }
                            .accessibilityLabel("Réglages")
                        }
                    }
                }
        }
        .modifier(InsetMiniPlayer())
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
        }
        .padding(.horizontal)
    }

}

/// Message bref (« Ajouté aux favoris »…) : affiché par la fenêtre du dessus, sinon les Réglages ou le grand
/// lecteur le cachaient.
private struct ToastOverlay: ViewModifier {
    @Environment(AppModel.self) private var app
    let host: SheetHost
    func body(content: Content) -> some View {
        let top: SheetHost = app.showPlayer ? .player : app.showSettings ? .settings : .root
        content.overlay(alignment: .top) {
            VStack {
                if top == host, let t = app.toast {
                    Text(t).font(.subheadline.weight(.medium)).padding(.horizontal, 16).padding(.vertical, 10)
                        .background(.regularMaterial, in: Capsule())
                        .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .padding(.horizontal)
            .animation(.spring, value: app.toast)
        }
    }
}

/// Qui affiche les fenêtres de l'appli (`app.sheet`) : toujours celui du dessus. Une fenêtre demandée depuis les
/// Réglages ou le grand lecteur doit s'ouvrir par-dessus eux, sinon iOS attend qu'on les referme.
enum SheetHost { case root, settings, player }

private struct AppSheetHost: ViewModifier {
    @Environment(AppModel.self) private var app
    let host: SheetHost
    private var owns: Bool {
        let top: SheetHost = app.showPlayer ? .player : app.showSettings ? .settings : .root
        return top == host
    }
    func body(content: Content) -> some View {
        content.sheet(item: Binding(get: { owns ? app.sheet : nil }, set: { if owns { app.sheet = $0 } })) { s in
            AppSheetView(sheet: s).environment(app)
        }
    }
}

extension View {
    /// iPad : grande fenêtre (la petite obligeait à faire défiler sans arrêt). Rien ne change sur iPhone.
    @ViewBuilder func bigSheetOnPad() -> some View {
        if #available(iOS 18, *) { presentationSizing(.page) } else { self }
    }
    func appSheets(_ host: SheetHost) -> some View { modifier(AppSheetHost(host: host)) }
}

struct AppSheetView: View {
    let sheet: AppSheet
    var body: some View {
        switch sheet {
        case .addToPlaylist(let songs): AddToPlaylistSheet(songs: songs)
        case .editTrack(let t): EditTrackSheet(track: t)
        case .importLink: ImportSheet().bigSheetOnPad()
        case .newPlaylist(let songs): NewPlaylistSheet(songs: songs)
        case .smartEditor(let p): SmartPlaylistEditor(existing: p).bigSheetOnPad()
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

/// iPad : les onglets en haut peuvent s'ouvrir en barre latérale, comme dans Musique d'Apple.
private struct SidebarOnPad: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 18, *), UIDevice.current.userInterfaceIdiom == .pad { content.tabViewStyle(.sidebarAdaptable) } else { content }
    }
}

/// iOS 26.1 et plus : le mini-lecteur posé sur la barre d'onglets (il se replie quand on fait défiler),
/// comme dans Musique d'Apple.
private struct DockedMiniPlayer: ViewModifier {
    let show: Bool
    func body(content: Content) -> some View {
        if #available(iOS 26.1, *) {
            content
                .tabViewBottomAccessory(isEnabled: show) { MiniPlayer(docked: true) }
                .tabBarMinimizeBehavior(.onScrollDown)
        } else {
            content
        }
    }
}

/// Avant iOS 26.1 : le mini-lecteur au-dessus de la barre d'onglets, dans la zone sûre de chaque onglet, pour que
/// les listes défilent jusqu'au bout sans que le dernier titre reste caché dessous.
private struct InsetMiniPlayer: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 26.1, *) {
            content
        } else {
            content.safeAreaInset(edge: .bottom, spacing: 0) { MiniPlayer().padding(.bottom, 4) }
        }
    }
}
