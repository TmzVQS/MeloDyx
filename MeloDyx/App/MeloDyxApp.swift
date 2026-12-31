import BackgroundTasks
import MeloKit
import SwiftUI

@main
struct MeloDyxApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var app = AppModel.shared
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(app)
                .preferredColorScheme(app.settings.theme == .LIGHT ? .light : app.settings.theme == .DARK ? .dark : nil)
                .onOpenURL { url in
                    let s = url.absoluteString
                    Task {
                        if s.hasPrefix("melodyx://jumeler") { app.say(await app.sync.pair(link: s) ?? "Jumelé avec \(app.sync.peers.last?.name ?? "l'autre appareil")") }
                        else { await app.open(link: s) }
                    }
                }
        }
        // « initial » : l'appli peut démarrer déjà active, sans changement d'état ; rien n'était alors lu ni synchronisé
        .onChange(of: phase, initial: true) { old, p in
            #if DEBUG
            print("PHASE \(old) -> \(p)")
            #endif
            if p == .active { app.onActive() }
            if p == .active { BackgroundTransfers.shared.enterForeground() }
            if p == .background, old != p { app.cameFromBackground = true; BackgroundTransfers.shared.enterBackground(); app.downloads.backgroundedAt = Date(); Background.schedule(); BGNight.schedule(); app.sync.enterBackground(); Storage.flush() }
        }
        .backgroundTask(.appRefresh(Background.refreshID)) {
            Background.schedule()
            guard await MainActor.run(body: { app.reloadStores() }) else { return }
            await MainActor.run { app.runAutoBackupIfDue() }?.value
            await app.sync.syncAll(reason: "arrière-plan")
            if !Task.isCancelled { await app.refreshSyncedPlaylists() }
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

/// Synchronisation de nuit : iOS réveille MéloDyx quand l'iPhone est en charge et sur le Wi-Fi (souvent la nuit).
enum BGNight {
    static let id = "io.github.tmzvqs.melodyx.sync"

    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: id, using: nil) { task in
            schedule()
            let work = Task {
                await AppDelegate.onNightSync?()
                task.setTaskCompleted(success: !Task.isCancelled)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    static func schedule() {
        let r = BGProcessingTaskRequest(identifier: id)
        r.requiresExternalPower = true
        r.requiresNetworkConnectivity = true
        r.earliestBeginDate = Date().addingTimeInterval(2 * 3600)
        try? BGTaskScheduler.shared.submit(r)
    }
}
