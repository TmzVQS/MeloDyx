import UserNotifications

/// Notifications de problème : l'ordinateur bloqué par YouTube, des titres que l'iPhone n'a pas pu télécharger…
/// Une seule notification par problème (pas de répétition à chaque synchro) ; elle disparaît quand c'est réglé.
enum Notifier {
    private static let center = UNUserNotificationCenter.current()
    private static let shownKey = "notifications.shown"

    /// Demandée une fois, au premier lancement qui suit la mise à jour.
    static func askPermission() {
        #if DEBUG
        // Captures du simulateur : pas de demande d'autorisation par-dessus l'écran.
        if CommandLine.arguments.contains("-meloEcran") || CommandLine.arguments.contains("-meloTest") { return }
        #endif
        center.getNotificationSettings { s in
            guard s.authorizationStatus == .notDetermined else { return }
            center.requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
        }
    }

    /// `id` : le problème (ex. « robot-<ordinateur> ») ; `version` : ce qui le distingue d'une fois à l'autre
    /// (début du blocage…) : même id et même version = déjà notifié.
    @MainActor static func problem(id: String, version: String, title: String, body: String) {
        var shown = UserDefaults.standard.dictionary(forKey: shownKey) as? [String: String] ?? [:]
        guard shown[id] != version else { return }
        shown[id] = version
        UserDefaults.standard.set(shown, forKey: shownKey)
        let c = UNMutableNotificationContent()
        c.title = title
        c.body = body
        c.sound = .default
        c.threadIdentifier = "problemes"
        center.add(UNNotificationRequest(identifier: id, content: c, trigger: nil))
    }

    /// Le problème est réglé : sa notification est retirée, et il sera de nouveau signalé s'il revient.
    @MainActor static func resolved(id: String) {
        var shown = UserDefaults.standard.dictionary(forKey: shownKey) as? [String: String] ?? [:]
        guard shown.removeValue(forKey: id) != nil else { return }
        UserDefaults.standard.set(shown, forKey: shownKey)
        center.removeDeliveredNotifications(withIdentifiers: [id])
    }
}
