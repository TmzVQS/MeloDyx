import Foundation

/// « iPhone » ou « iPad », pour les textes affichés et le nom des sauvegardes (DomoTech en garde une par appareil :
/// l'iPad ne doit pas remplacer celle de l'iPhone).
public enum DeviceWord {
    public static let name: String = {
        // Simulateur : le modèle imité est dans l'environnement
        if let m = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] { return m.hasPrefix("iPad") ? "iPad" : "iPhone" }
        var u = utsname()
        uname(&u)
        let machine = withUnsafeBytes(of: &u.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
        return machine.hasPrefix("iPad") ? "iPad" : "iPhone"
    }()
}
