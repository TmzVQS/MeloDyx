import BackgroundTasks
import MeloKit
import SwiftUI

@main
struct MeloDyxApp: App {
    @State private var app = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(app)
                .preferredColorScheme(app.settings.theme == .LIGHT ? .light : app.settings.theme == .DARK ? .dark : nil)
                .onOpenURL { url in
                    let s = url.absoluteString
                    Task {
                        if s.hasPrefix("melodyx://jumeler") { if let e = await app.sync.pair(link: s) { app.say(e) } }
                        else { await app.open(link: s) }
                    }
                }
        }
        .onChange(of: phase) { _, p in
            if p == .active { app.onActive() }
            if p == .background { Background.schedule() }
        }
        .backgroundTask(.appRefresh(Background.refreshID)) {
            await MainActor.run { app.runAutoBackupIfDue() }
            await app.sync.syncAllSoon(reason: "arrière-plan")
            await app.refreshSyncedPlaylists()
            Background.schedule()
        }
    }
}

/// Réveils en arrière-plan (iOS décide du moment) : sauvegarde du jour, envoi à DomoTech, synchronisation.
enum Background {
    static let refreshID = "io.github.tmzvqs.melodyx.refresh"
    static func schedule() {
        let r = BGAppRefreshTaskRequest(identifier: refreshID)
        r.earliestBeginDate = Date().addingTimeInterval(3 * 3600)
        try? BGTaskScheduler.shared.submit(r)
    }
}
