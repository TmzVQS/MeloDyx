import Foundation
import MeloKit
import Observation
import UIKit

enum ThemeMode: String, CaseIterable, Codable { case SYSTEM, LIGHT, DARK
    var label: String { switch self { case .SYSTEM: "Automatique"; case .LIGHT: "Clair"; case .DARK: "Sombre" } }
}

enum LibraryTab: String, CaseIterable, Codable { case SONGS, ALBUMS, ARTISTS, PLAYLISTS
    var label: String { switch self { case .SONGS: "Morceaux"; case .ALBUMS: "Albums"; case .ARTISTS: "Artistes"; case .PLAYLISTS: "Playlists" } }
}

enum LibrarySort: String, CaseIterable, Codable { case DATE_ADDED, TITLE, ARTIST, ALBUM, MOST_PLAYED, DURATION
    var label: String {
        switch self {
        case .DATE_ADDED: "Derniers ajoutés"; case .TITLE: "Titre"; case .ARTIST: "Artiste"; case .ALBUM: "Album"
        case .MOST_PLAYED: "Les plus écoutés"; case .DURATION: "Durée"
        }
    }
}

/// Préréglages de l'égaliseur (gains en dB pour 32, 64, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz).
enum EQPreset: String, CaseIterable, Codable {
    case FLAT, BASS, VOCAL, ROCK, ELECTRO, POP, JAZZ, CLASSICAL, CUSTOM
    var label: String {
        switch self {
        case .FLAT: "Neutre"; case .BASS: "Basses"; case .VOCAL: "Voix"; case .ROCK: "Rock"; case .ELECTRO: "Électro"
        case .POP: "Pop"; case .JAZZ: "Jazz"; case .CLASSICAL: "Classique"; case .CUSTOM: "Personnalisé"
        }
    }
    var gains: [Float] {
        switch self {
        case .FLAT, .CUSTOM: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]
        case .BASS: [6, 5, 4, 2, 0, 0, 0, 0, 0, 0]
        case .VOCAL: [-2, -2, -1, 1, 3, 4, 3, 1, 0, -1]
        case .ROCK: [4, 3, 2, 0, -1, -1, 1, 2, 3, 3]
        case .ELECTRO: [5, 4, 1, 0, -2, 0, 1, 2, 4, 5]
        case .POP: [-1, 0, 2, 3, 4, 3, 1, 0, -1, -1]
        case .JAZZ: [3, 2, 1, 2, -1, -1, 0, 1, 2, 3]
        case .CLASSICAL: [4, 3, 2, 1, 0, 0, 0, 1, 2, 3]
        }
    }
    static let frequencies: [Float] = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
}

/// Réglages, gardés dans UserDefaults (clés proches de celles de MeloDyx Android pour la sauvegarde).
@MainActor
@Observable
final class Settings {
    private let d = UserDefaults.standard

    var theme: ThemeMode { didSet { d.set(theme.rawValue, forKey: "theme") } }
    var searchMode: SearchMode { didSet { d.set(searchMode.rawValue, forKey: "searchMode") } }
    var librarySort: LibrarySort { didSet { d.set(librarySort.rawValue, forKey: "sort") } }
    var libraryStartTab: LibraryTab { didSet { d.set(libraryStartTab.rawValue, forKey: "libStart") } }
    /// Onglets de la bibliothèque affichés en carrés (pochettes) plutôt qu'en liste.
    var gridTabs: Set<String> { didSet { d.set(Array(gridTabs), forKey: "gridTabs") } }
    var crossfadeSec: Int { didSet { d.set(crossfadeSec, forKey: "crossfade") } }
    var normalize: Bool { didSet { d.set(normalize, forKey: "normalize") } }
    var autoplay: Bool { didSet { d.set(autoplay, forKey: "autoplay") } }
    var lyrics: Bool { didSet { d.set(lyrics, forKey: "lyrics") } }
    var speed: Float { didSet { d.set(speed, forKey: "speed") } }
    var eqEnabled: Bool { didSet { d.set(eqEnabled, forKey: "eqOn") } }
    var eqPreset: EQPreset { didSet { d.set(eqPreset.rawValue, forKey: "eqPreset") } }
    var eqCustom: [Float] { didSet { d.set(eqCustom, forKey: "eqCustom") } }
    var bassBoost: Float { didSet { d.set(bassBoost, forKey: "bass") } }
    var wifiOnly: Bool { didSet { d.set(wifiOnly, forKey: "wifiOnly") } }
    var parallelDownloads: Int { didSet { d.set(parallelDownloads, forKey: "parallel") } }
    var downloadsPaused: Bool { didSet { d.set(downloadsPaused, forKey: "dlPaused") } }
    var pins: [String] { didSet { d.set(pins, forKey: "pins") } }
    var shuffleDiscoveries: Bool { didSet { d.set(shuffleDiscoveries, forKey: "shuffleDiscoveries") } }
    var sync: SyncSettings { didSet { save(sync, "syncSettings") } }
    var deviceName: String { didSet { d.set(deviceName, forKey: "deviceName") } }
    private(set) var deviceID: String
    /// Appareil jamais déverrouillé depuis son démarrage : les réglages lus sont vides, il ne faut rien en garder.
    private(set) var locked = false
    /// Copie de l'identifiant hors des réglages : s'il changeait, mes autres appareils ne reconnaîtraient plus celui-ci.
    private static var idFile: URL {
        let u = URL.applicationSupportDirectory
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u.appendingPathComponent("identifiant-appareil.txt")
    }
    var autoBackup: Bool { didSet { d.set(autoBackup, forKey: "autoBackup") } }
    var lastAutoBackup: Date? { didSet { d.set(lastAutoBackup, forKey: "lastAutoBackup") } }
    var sendToDomoTech: Bool { didSet { d.set(sendToDomoTech, forKey: "domotech") } }
    var onboardingDone: Bool { didSet { d.set(onboardingDone, forKey: "onboardingDone") } }

    init() {
        theme = ThemeMode(rawValue: d.string(forKey: "theme") ?? "") ?? .SYSTEM
        searchMode = SearchMode(rawValue: d.string(forKey: "searchMode") ?? "") ?? .music
        librarySort = LibrarySort(rawValue: d.string(forKey: "sort") ?? "") ?? .DATE_ADDED
        libraryStartTab = LibraryTab(rawValue: d.string(forKey: "libStart") ?? "") ?? .SONGS
        gridTabs = Set(d.stringArray(forKey: "gridTabs") ?? ["ALBUMS"])
        crossfadeSec = d.integer(forKey: "crossfade")
        normalize = d.object(forKey: "normalize") as? Bool ?? true
        autoplay = d.object(forKey: "autoplay") as? Bool ?? true
        lyrics = d.object(forKey: "lyrics") as? Bool ?? true
        speed = d.object(forKey: "speed") as? Float ?? 1
        eqEnabled = d.bool(forKey: "eqOn")
        eqPreset = EQPreset(rawValue: d.string(forKey: "eqPreset") ?? "") ?? .FLAT
        // Dix bandes exactement, sinon l'égaliseur plantait
        eqCustom = (d.array(forKey: "eqCustom") as? [Float]).flatMap { $0.count == 10 ? $0 : nil } ?? EQPreset.FLAT.gains
        bassBoost = d.float(forKey: "bass")
        wifiOnly = d.bool(forKey: "wifiOnly")
        parallelDownloads = d.object(forKey: "parallel") as? Int ?? 3
        downloadsPaused = d.bool(forKey: "dlPaused")
        pins = d.stringArray(forKey: "pins") ?? []
        shuffleDiscoveries = d.object(forKey: "shuffleDiscoveries") as? Bool ?? true
        var syncS = (d.data(forKey: "syncSettings")).flatMap { try? JSONDecoder().decode(SyncSettings.self, from: $0) } ?? SyncSettings()
        // Depuis la 1.4.0 : ce sont les ordinateurs qui téléchargent pour l'iPhone (une fois, réglable ensuite)
        let (idData, idLocked) = Storage.loadData(Self.idFile)
        let savedID = idData.flatMap { String(data: $0, encoding: .utf8) }.flatMap { UUID(uuidString: $0) == nil ? nil : $0 }
        if !idLocked && !d.bool(forKey: "telechargementParOrdi") {
            d.set(true, forKey: "telechargementParOrdi")
            syncS.source = .wifi
            if let e = try? JSONEncoder().encode(syncS) { d.set(e, forKey: "syncSettings") }
        }
        sync = syncS
        deviceName = d.string(forKey: "deviceName") ?? UIDevice.current.name
        let id = d.string(forKey: "deviceID") ?? savedID ?? UUID().uuidString.lowercased()
        deviceID = id
        locked = idLocked
        if !idLocked {
            if d.string(forKey: "deviceID") == nil { d.set(id, forKey: "deviceID") }
            if savedID != id { try? Data(id.utf8).write(to: Self.idFile, options: .atomic) }
        }
        autoBackup = d.object(forKey: "autoBackup") as? Bool ?? true
        lastAutoBackup = d.object(forKey: "lastAutoBackup") as? Date
        sendToDomoTech = d.object(forKey: "domotech") as? Bool ?? true
        onboardingDone = d.bool(forKey: "onboardingDone")
    }

    /// Appareil enfin déverrouillé : les vrais réglages.
    func reload() {
        let s = Settings()
        guard !s.locked else { return }
        theme = s.theme; searchMode = s.searchMode; librarySort = s.librarySort; libraryStartTab = s.libraryStartTab
        gridTabs = s.gridTabs; crossfadeSec = s.crossfadeSec; normalize = s.normalize; autoplay = s.autoplay; lyrics = s.lyrics
        speed = s.speed; eqEnabled = s.eqEnabled; eqPreset = s.eqPreset; eqCustom = s.eqCustom; bassBoost = s.bassBoost
        wifiOnly = s.wifiOnly; parallelDownloads = s.parallelDownloads; downloadsPaused = s.downloadsPaused; pins = s.pins
        shuffleDiscoveries = s.shuffleDiscoveries; sync = s.sync; deviceName = s.deviceName; deviceID = s.deviceID
        autoBackup = s.autoBackup; lastAutoBackup = s.lastAutoBackup; sendToDomoTech = s.sendToDomoTech
        onboardingDone = s.onboardingDone
        locked = false
    }

    var eqGains: [Float] { eqPreset == .CUSTOM ? eqCustom : eqPreset.gains }

    var device: DeviceInfo { DeviceInfo(id: deviceID, name: deviceName, platform: UIDevice.current.userInterfaceIdiom == .pad ? "iPadOS" : "iOS") }

    func togglePin(_ id: String) {
        if pins.contains(id) { pins.removeAll { $0 == id } } else { pins.insert(id, at: 0) }
    }

    private func save<T: Encodable>(_ v: T, _ key: String) { d.set(try? JSONEncoder().encode(v), forKey: key) }

    // MARK: - Sauvegarde (mêmes clés que MeloDyx Android quand elles existent)

    func exportJSON() -> [String: Any] {
        ["format": "M4A", "theme": theme.rawValue, "searchMode": searchMode == .music ? "MUSIC" : "VIDEOS", "sort": librarySort.rawValue,
         "crossfade": crossfadeSec, "parallel": parallelDownloads, "wifiOnly": wifiOnly, "libStart": libraryStartTab.rawValue,
         "eqOn": eqEnabled, "eqPreset": eqPreset.rawValue, "eqCustom": eqCustom.map { Int($0 * 100) }, "bass": Int(bassBoost * 100),
         "autoplay": autoplay, "lyrics": lyrics, "normalize": normalize, "pins": pins]
    }

    func importJSON(_ o: [String: Any]) {
        let j = JSON(o)
        if let t = j["theme"].string.flatMap(ThemeMode.init) { theme = t }
        if let s = j["searchMode"].string { searchMode = s == "VIDEOS" ? .videos : .music }
        if let s = j["sort"].string.flatMap(LibrarySort.init) { librarySort = s }
        if let c = j["crossfade"].int { crossfadeSec = min(12, max(0, c)) }
        if let p = j["parallel"].int { parallelDownloads = min(6, max(1, p)) }
        if let w = j["wifiOnly"].bool { wifiOnly = w }
        if let l = j["libStart"].string.flatMap(LibraryTab.init) { libraryStartTab = l }
        if let e = j["eqOn"].bool { eqEnabled = e }
        if let p = j["eqPreset"].string.flatMap(EQPreset.init) { eqPreset = p }
        let c = j["eqCustom"].array.compactMap(\.int)
        if c.count == 10 { eqCustom = c.map { max(-12, min(12, Float($0) / 100)) } }
        if let b = j["bass"].int { bassBoost = max(0, min(12, Float(b) / 100)) }
        if let a = j["autoplay"].bool { autoplay = a }
        if let l = j["lyrics"].bool { lyrics = l }
        if let n = j["normalize"].bool { normalize = n }
        let p = j["pins"].array.compactMap(\.string)
        if !p.isEmpty { pins = p }
    }
}
