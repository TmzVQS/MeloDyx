import Foundation
import Observation

public typealias Millis = Int64

public func nowMillis() -> Millis { Millis(Date().timeIntervalSince1970 * 1000) }

/// Un titre d'une playlist (mêmes champs que sur Android, plus sa date d'ajout pour la fusion).
public struct PlaylistEntry: Hashable, Identifiable, Sendable, Codable {
    public var id: String
    public var title: String
    public var artist: String
    public var durationSec: Int
    public var thumbnailUrl: String?
    /// Date d'ajout (0 = inconnue, playlists venues d'une ancienne version).
    public var addedAt: Millis

    public init(id: String, title: String, artist: String, durationSec: Int = 0, thumbnailUrl: String? = nil, addedAt: Millis = 0) {
        self.id = id; self.title = title; self.artist = artist; self.durationSec = durationSec
        self.thumbnailUrl = thumbnailUrl; self.addedAt = addedAt
    }

    public init(_ s: Song, addedAt: Millis = nowMillis()) {
        self.init(id: s.id, title: s.title, artist: s.artist, durationSec: s.durationSec, thumbnailUrl: s.thumbnailUrl, addedAt: addedAt)
    }

    public var song: Song { Song(id: id, title: title, artist: artist, durationSec: durationSec, thumbnailUrl: thumbnailUrl) }
    public var isLocalOnly: Bool { id.hasPrefix(Song.localPrefix) }
}

public enum SmartSort: String, Codable, CaseIterable, Sendable { case ADDED, MOST_PLAYED, RECENTLY_PLAYED, TITLE, ARTIST, YEAR }

/// Règles d'une playlist intelligente (champ vide = pas de condition).
public struct SmartRules: Hashable, Codable, Sendable {
    public var artist = ""
    public var album = ""
    public var title = ""
    public var favoritesOnly = false
    public var minPlays = 0
    public var addedWithinDays = 0
    public var notPlayedForDays = 0
    public var yearFrom = 0
    public var yearTo = 0
    /// « OPUS », « M4A », « MP3 » ou nil.
    public var format: String?
    public var sort: SmartSort = .ADDED
    public var limit = 0
    public init() {}
}

public struct LocalPlaylist: Hashable, Identifiable, Sendable {
    public var id: String
    public var name: String
    /// D'où vient la playlist (lien, playlist YouTube…) : sert à la resynchroniser.
    public var sourceKey: String?
    public var entries: [PlaylistEntry]
    public var updatedAt: Millis
    /// Titres retirés à la main : une resynchronisation ne les remet pas.
    public var removed: Set<String> = []
    public var removedEntries: [PlaylistEntry] = []
    /// Date de retrait de chaque titre retiré (pour la fusion entre appareils).
    public var removedAt: [String: Millis] = [:]
    public var deletedAt: Millis = 0
    public var folder: String?
    public var smart: SmartRules?
    public var autoSync = false
    public var autoDownload = false
    public var lastSync: Millis = 0
    /// Pochette choisie (nom de fichier dans le dossier des pochettes), gérée par l'appli.
    public var coverVersion: Millis = 0

    public init(id: String = UUID().uuidString.lowercased(), name: String, sourceKey: String? = nil,
                entries: [PlaylistEntry] = [], updatedAt: Millis = nowMillis()) {
        self.id = id; self.name = name; self.sourceKey = sourceKey; self.entries = entries; self.updatedAt = updatedAt
    }

    public static let favoritesID = "favorites"
    public static let textSourcePrefix = "text:"
    public static let lbSourcePrefix = "lb:"
    public static let appleLibraryPrefix = "applelib:"

    public var isFavorites: Bool { id == LocalPlaylist.favoritesID }
    public var isSmart: Bool { smart != nil }
    public var canSync: Bool {
        guard let s = sourceKey else { return false }
        return !s.hasPrefix(LocalPlaylist.textSourcePrefix) && !s.hasPrefix(LocalPlaylist.lbSourcePrefix)
            && !s.hasPrefix(LocalPlaylist.appleLibraryPrefix)
    }
    public var totalSeconds: Int { entries.reduce(0) { $0 + $1.durationSec } }
}

/// Format de stockage : identique à `playlists.json` de MeloDyx Android (champs en plus ignorés là-bas).
public enum PlaylistCodec {

    public static func encode(_ list: [LocalPlaylist]) -> [[String: Any]] {
        list.map { p in
            var o: [String: Any] = [
                "id": p.id, "name": p.name, "source": p.sourceKey ?? "", "updated": p.updatedAt,
                "removed": Array(p.removed).sorted(), "folder": p.folder ?? "",
                "autoSync": p.autoSync, "autoDownload": p.autoDownload, "lastSync": p.lastSync,
                "deletedAt": p.deletedAt, "removedEntries": p.removedEntries.map(entry),
                "entries": p.entries.map(entry),
            ]
            if let s = p.smart { o["smart"] = rules(s) }
            if !p.removedAt.isEmpty { o["removedAt"] = p.removedAt }
            if p.coverVersion > 0 { o["coverVersion"] = p.coverVersion }
            return o
        }
    }

    public static func decode(_ arr: [Any]) -> [LocalPlaylist] {
        arr.compactMap { any -> LocalPlaylist? in
            let o = JSON(any)
            guard let id = o["id"].string, !id.isEmpty else { return nil }
            var p = LocalPlaylist(id: id, name: o["name"].string ?? "Playlist",
                                  sourceKey: o["source"].string.flatMap { $0.isEmpty ? nil : $0 },
                                  entries: o["entries"].array.compactMap(entry), updatedAt: millis(o["updated"]))
            p.removed = Set(o["removed"].array.compactMap(\.string))
            p.removedEntries = o["removedEntries"].array.compactMap(entry)
            p.removedAt = (o["removedAt"].dict ?? [:]).compactMapValues { ($0 as? NSNumber)?.int64Value }
            p.deletedAt = millis(o["deletedAt"])
            p.folder = o["folder"].string.flatMap { $0.isEmpty ? nil : $0 }
            p.smart = o["smart"].dict.map { rules(JSON($0)) }
            p.autoSync = o["autoSync"].bool ?? false
            p.autoDownload = o["autoDownload"].bool ?? false
            p.lastSync = millis(o["lastSync"])
            p.coverVersion = millis(o["coverVersion"])
            return p
        }
    }

    static func entry(_ e: PlaylistEntry) -> [String: Any] {
        var o: [String: Any] = ["id": e.id, "title": e.title, "artist": e.artist, "dur": e.durationSec, "thumb": e.thumbnailUrl ?? ""]
        if e.addedAt > 0 { o["at"] = e.addedAt }
        return o
    }

    static func entry(_ j: JSON) -> PlaylistEntry? {
        guard let id = j["id"].string, !id.isEmpty else { return nil }
        return PlaylistEntry(id: id, title: j["title"].string ?? "", artist: j["artist"].string ?? "",
                             durationSec: j["dur"].int ?? 0, thumbnailUrl: j["thumb"].string.flatMap { $0.isEmpty ? nil : $0 },
                             addedAt: millis(j["at"]))
    }

    static func rules(_ r: SmartRules) -> [String: Any] {
        ["artist": r.artist, "album": r.album, "title": r.title, "fav": r.favoritesOnly, "minPlays": r.minPlays,
         "addedDays": r.addedWithinDays, "notPlayedDays": r.notPlayedForDays, "yearFrom": r.yearFrom, "yearTo": r.yearTo,
         "format": r.format ?? "", "sort": r.sort.rawValue, "limit": r.limit]
    }

    static func rules(_ o: JSON) -> SmartRules {
        var r = SmartRules()
        r.artist = o["artist"].string ?? ""; r.album = o["album"].string ?? ""; r.title = o["title"].string ?? ""
        r.favoritesOnly = o["fav"].bool ?? false; r.minPlays = o["minPlays"].int ?? 0
        r.addedWithinDays = o["addedDays"].int ?? 0; r.notPlayedForDays = o["notPlayedDays"].int ?? 0
        r.yearFrom = o["yearFrom"].int ?? 0; r.yearTo = o["yearTo"].int ?? 0
        r.format = o["format"].string.flatMap { $0.isEmpty ? nil : $0 }
        r.sort = SmartSort(rawValue: o["sort"].string ?? "") ?? .ADDED
        r.limit = o["limit"].int ?? 0
        return r
    }

    static func millis(_ j: JSON) -> Millis { (j.raw as? NSNumber)?.int64Value ?? Int64(j.string ?? "") ?? 0 }
}

/// Les playlists de la bibliothèque. Elles ne contiennent que des références : retirer un titre
/// d'une playlist ne supprime jamais le fichier.
@MainActor
@Observable
public final class PlaylistStore {

    public static let trashDays = 30

    /// Favoris en tête, puis les autres par date de modification.
    public private(set) var all: [LocalPlaylist] = [] {
        didSet {
            let ids = Set(all.first { $0.isFavorites }?.entries.map(\.id) ?? [])
            if ids != favoriteIDs { favoriteIDs = ids }
        }
    }
    /// Les favoris, pour savoir tout de suite si un titre en est (demandé à chaque ligne affichée).
    public private(set) var favoriteIDs: Set<String> = []
    /// Corbeille : playlists supprimées depuis moins de 30 jours.
    public private(set) var trash: [LocalPlaylist] = []
    /// Playlists effacées pour de bon (identifiant → date), pour qu'une synchronisation ne les ramène pas.
    public private(set) var tombstones: [String: Millis] = [:]

    private let file: URL
    private let tombFile: URL
    public var favoritesName: String
    /// Appelé après chaque modification (sauvegarde, synchronisation…).
    public var onChange: (() -> Void)?

    public init(folder: URL, favoritesName: String = "Favoris") {
        file = folder.appendingPathComponent("playlists.json")
        tombFile = folder.appendingPathComponent("playlists-effacees.json")
        self.favoritesName = favoritesName
        load()
    }

    /// Le fichier existe mais ne peut pas être lu pour l'instant (appareil pas encore déverrouillé) : rien n'est écrit
    /// par-dessus, [load] est rappelé plus tard.
    public private(set) var unreadable = false

    public func load() {
        let main = Storage.load(file), tombs = Storage.load(tombFile)
        unreadable = main.locked || tombs.locked
        let loaded = (main.json as? [Any]).map(PlaylistCodec.decode) ?? []
        tombstones = (tombs.json as? [String: Any] ?? [:]).compactMapValues { ($0 as? NSNumber)?.int64Value }
        let (alive, bin) = sorted(loaded)
        all = withFavorites(alive)
        trash = bin
    }

    /// Playlists actives, et corbeille de moins de 30 jours. Une playlist jetée depuis plus longtemps est effacée pour de bon :
    /// sans cette marque, un appareil resté éteint tout ce temps la ramenait.
    private func sorted(_ list: [LocalPlaylist]) -> (alive: [LocalPlaylist], trash: [LocalPlaylist]) {
        let limit = nowMillis() - Millis(PlaylistStore.trashDays) * 86_400_000
        for p in list where p.deletedAt > 0 && p.deletedAt <= limit { tombstones[p.id] = max(tombstones[p.id] ?? 0, p.deletedAt, p.updatedAt) }
        return (list.filter { $0.deletedAt == 0 }, list.filter { $0.deletedAt > limit }.sorted { $0.deletedAt > $1.deletedAt })
    }

    public var favorites: LocalPlaylist { all.first { $0.isFavorites }! }
    public func playlist(_ id: String) -> LocalPlaylist? { all.first { $0.id == id } ?? trash.first { $0.id == id } }
    public var folders: [String] { Array(Set(all.compactMap(\.folder))).sorted { $0.localizedStandardCompare($1) == .orderedAscending } }

    // MARK: - Création / import

    @discardableResult
    public func create(_ name: String, entries: [PlaylistEntry] = []) -> LocalPlaylist {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        let p = LocalPlaylist(name: trimmed.isEmpty ? "Playlist" : trimmed, entries: unique(entries))
        commit([p] + all)
        return p
    }

    /// Enregistre une collection importée. Si elle existe déjà (même source), les nouveaux titres sont
    /// ajoutés à la fin et ceux que l'utilisateur a retirés ne reviennent pas. Renvoie la playlist et le nombre ajoutés.
    /// `refresh` : mise à jour automatique d'une playlist synchronisée, pas une action de l'utilisateur.
    @discardableResult
    public func saveImported(name: String, sourceKey: String?, songs: [Song], autoDownload: Bool? = nil, refresh: Bool = false) -> (LocalPlaylist, Int) {
        let now = nowMillis()
        let incoming = unique(songs.map { PlaylistEntry($0, addedAt: now) })
        if let key = sourceKey, var existing = all.first(where: { $0.sourceKey == key }) {
            let known = Set(existing.entries.map(\.id))
            let added = incoming.filter { !known.contains($0.id) && !existing.removed.contains($0.id) }
            existing.entries += added
            // Juste après la version connue, pas « maintenant » : sinon une playlist supprimée ailleurs entre-temps revenait
            if !added.isEmpty { existing.updatedAt = refresh ? existing.updatedAt + 1 : now }
            existing.lastSync = now
            if let autoDownload { existing.autoDownload = autoDownload }
            commit([existing] + all.filter { $0.id != existing.id })
            return (existing, added.count)
        }
        var p = LocalPlaylist(name: name.isEmpty ? "Playlist" : name, sourceKey: sourceKey, entries: incoming, updatedAt: now)
        p.autoDownload = autoDownload ?? false
        p.lastSync = now
        p.autoSync = p.canSync
        commit([p] + all)
        return (p, incoming.count)
    }

    @discardableResult
    public func createSmart(_ name: String, rules: SmartRules) -> LocalPlaylist {
        var p = LocalPlaylist(name: name.isEmpty ? "Playlist" : name)
        p.smart = rules
        commit([p] + all)
        return p
    }

    public func updateSmart(_ id: String, rules: SmartRules) { update(id) { if $0.isSmart { $0.smart = rules } } }

    // MARK: - Dossiers

    public func setFolder(_ id: String, folder: String?) {
        guard id != LocalPlaylist.favoritesID else { return }
        let f = folder?.trimmingCharacters(in: .whitespaces)
        commit(all.map { var p = $0; if p.id == id { p.folder = (f?.isEmpty ?? true) ? nil : f; p.updatedAt = nowMillis() }; return p },
               keepOrder: true)
    }

    public func renameFolder(_ from: String, to: String) {
        let t = to.trimmingCharacters(in: .whitespaces)
        guard !t.isEmpty else { return }
        commit(all.map { var p = $0; if p.folder == from { p.folder = t; p.updatedAt = nowMillis() }; return p }, keepOrder: true)
    }

    public func removeFolder(_ name: String) {
        commit(all.map { var p = $0; if p.folder == name { p.folder = nil; p.updatedAt = nowMillis() }; return p }, keepOrder: true)
    }

    public func setSyncOptions(_ id: String, autoSync: Bool, autoDownload: Bool) {
        update(id) { $0.autoSync = autoSync && $0.canSync; $0.autoDownload = autoDownload }
    }

    // MARK: - Modification

    /// Ajoute des titres (doublons ignorés). Renvoie le nombre réellement ajoutés.
    @discardableResult
    public func add(_ playlistID: String, _ entries: [PlaylistEntry]) -> Int {
        var count = 0
        update(playlistID) { p in
            let known = Set(p.entries.map(\.id))
            let now = nowMillis()
            let fresh = unique(entries).filter { !known.contains($0.id) }.map { e -> PlaylistEntry in var e = e; e.addedAt = now; return e }
            count = fresh.count
            let ids = Set(fresh.map(\.id))
            p.entries += fresh
            p.removed.subtract(ids)
            p.removedEntries.removeAll { ids.contains($0.id) }
            for id in ids { p.removedAt[id] = nil }
        }
        return count
    }

    public func remove(_ playlistID: String, ids: Set<String>) {
        update(playlistID) { p in
            let gone = p.entries.filter { ids.contains($0.id) }
            p.entries.removeAll { ids.contains($0.id) }
            p.removed.formUnion(ids)
            p.removedEntries = unique(p.removedEntries + gone)
            let now = nowMillis()
            for id in ids { p.removedAt[id] = now }
        }
    }

    public func reorder(_ playlistID: String, orderedIDs: [String]) {
        update(playlistID) { p in
            guard !p.isSmart else { return }
            let byID = Dictionary(p.entries.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
            let ordered = orderedIDs.compactMap { byID[$0] }
            let set = Set(orderedIDs)
            p.entries = ordered + p.entries.filter { !set.contains($0.id) }
        }
    }

    public func move(_ playlistID: String, from: IndexSet, to: Int) {
        update(playlistID) { p in
            var e = p.entries
            let moving = from.map { e[$0] }
            for i in from.sorted(by: >) { e.remove(at: i) }
            let before = from.filter { $0 < to }.count
            e.insert(contentsOf: moving, at: max(0, min(e.count, to - before)))
            p.entries = e
        }
    }

    public func rename(_ id: String, _ name: String) {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard id != LocalPlaylist.favoritesID, !n.isEmpty else { return }
        update(id) { $0.name = n }
    }

    public func touchCover(_ id: String) { update(id) { $0.coverVersion = nowMillis() } }

    /// Met la playlist à la corbeille (récupérable pendant 30 jours).
    public func delete(_ id: String) {
        guard id != LocalPlaylist.favoritesID, var p = all.first(where: { $0.id == id }) else { return }
        p.deletedAt = max(nowMillis(), p.updatedAt + 1)
        p.updatedAt = p.deletedAt
        trash = [p] + trash.filter { $0.id != id }
        commit(all.filter { $0.id != id })
    }

    public func restoreDeleted(_ id: String) {
        guard var p = trash.first(where: { $0.id == id }) else { return }
        trash.removeAll { $0.id == id }
        if let key = p.sourceKey, var twin = all.first(where: { $0.sourceKey == key }) {
            let known = Set(twin.entries.map(\.id))
            let now = nowMillis()
            // Remis : les anciens retraits ne comptent plus, sinon ces titres disparaissaient à la synchronisation suivante
            let back = p.entries.filter { !known.contains($0.id) }.map { e in var e = e; e.addedAt = now; return e }
            let ids = Set(back.map(\.id))
            twin.removed.subtract(ids)
            for id in ids { twin.removedAt[id] = nil }
            twin.removedEntries.removeAll { ids.contains($0.id) }
            twin.entries += back
            twin.updatedAt = max(now, twin.updatedAt + 1)
            tombstones[p.id] = max(now, p.updatedAt)
            commit(all.map { $0.id == twin.id ? twin : $0 })
        } else {
            p.deletedAt = 0
            p.updatedAt = max(nowMillis(), p.updatedAt + 1)
            commit([p] + all)
        }
    }

    /// Vide la corbeille ; renvoie les playlists effacées.
    @discardableResult
    public func emptyTrash() -> [LocalPlaylist] {
        let gone = trash
        let now = nowMillis()
        for p in gone { tombstones[p.id] = max(now, p.updatedAt) }
        trash = []
        persist()
        onChange?()
        return gone
    }

    public func deleteForever(_ id: String) {
        tombstones[id] = max(nowMillis(), playlist(id)?.updatedAt ?? 0)
        trash.removeAll { $0.id == id }
        persist()
        onChange?()
    }

    /// Le même titre change d'identifiant (fichier retrouvé sur YouTube…) : partout dans les playlists.
    public func relink(_ oldID: String, to newID: String) {
        guard oldID != newID else { return }
        var changed = false
        let list = all.map { p -> LocalPlaylist in
            guard p.entries.contains(where: { $0.id == oldID }) else { return p }
            changed = true
            var q = p
            let hasNew = p.entries.contains { $0.id == newID }
            q.entries = p.entries.compactMap { e in
                guard e.id == oldID else { return e }
                if hasNew { return nil }
                var n = e; n.id = newID
                if p.removed.contains(newID) { n.addedAt = nowMillis() }
                return n
            }
            Self.replaced([oldID], by: [newID], in: &q)
            return q
        }
        if changed { commit(list, keepOrder: true) }
    }

    /// Remplace des titres par une autre version (même place) dans une playlist, sans compter de retrait :
    /// un doublon supprimé dont l'autre copie est gardée. Si la copie y est déjà, l'ancienne ligne disparaît.
    public func swap(_ playlistID: String, _ replacements: [String: PlaylistEntry]) {
        guard !replacements.isEmpty else { return }
        update(playlistID) { p in
            var present = Set(p.entries.map(\.id))
            var old = Set<String>()
            p.entries = p.entries.compactMap { e in
                guard let n = replacements[e.id], n.id != e.id else { return e }
                old.insert(e.id)
                if present.contains(n.id) { return nil }
                present.insert(n.id)
                var x = n; x.addedAt = nowMillis(); return x
            }
            Self.replaced(old, by: Set(p.entries.map(\.id)), in: &p)
        }
    }

    /// Un identifiant remplacé par un autre : l'ancien est marqué retiré (sans apparaître dans « Titres retirés »). Sans
    /// cette marque, l'autre appareil le ramenait à la synchronisation suivante, à côté du nouveau : un doublon.
    private static func replaced(_ old: Set<String>, by new: Set<String>, in p: inout LocalPlaylist) {
        let now = nowMillis()
        for id in old { p.removed.insert(id); p.removedAt[id] = now }
        p.removed.subtract(new)
        p.removedEntries.removeAll { new.contains($0.id) || old.contains($0.id) }
        for id in new { p.removedAt[id] = nil }
        // Juste plus récente que la copie de l'autre appareil (l'ordre des titres est gardé), sans remonter dans la liste
        p.updatedAt += 1
    }

    /// Titres retirés de chaque playlist (hors favoris, playlists intelligentes et corbeille), par titre.
    public func removedByTrack() -> [(entry: PlaylistEntry, from: [LocalPlaylist])] {
        var order: [String] = []
        var info: [String: (PlaylistEntry, [LocalPlaylist], Millis)] = [:]
        for p in all where !p.isFavorites && !p.isSmart && p.deletedAt == 0 {
            let present = Set(p.entries.map(\.id))
            for e in p.removedEntries where p.removed.contains(e.id) && !present.contains(e.id) {
                let at = p.removedAt[e.id] ?? p.updatedAt
                if var cur = info[e.id] { cur.1.append(p); cur.2 = max(cur.2, at); info[e.id] = cur }
                else { order.append(e.id); info[e.id] = (e, [p], at) }
            }
        }
        return order.compactMap { info[$0] }.sorted { $0.2 > $1.2 }.map { ($0.0, $0.1) }
    }

    // MARK: - Favoris

    public func isFavorite(_ id: String) -> Bool { favoriteIDs.contains(id) }

    @discardableResult
    public func toggleFavorite(_ entry: PlaylistEntry) -> Bool {
        if isFavorite(entry.id) {
            remove(LocalPlaylist.favoritesID, ids: [entry.id])
            return false
        }
        update(LocalPlaylist.favoritesID) { p in
            var e = entry; e.addedAt = nowMillis()
            // Le dernier favori ajouté apparaît en premier
            p.entries.insert(e, at: 0)
            p.removed.remove(e.id); p.removedAt[e.id] = nil
            p.removedEntries.removeAll { $0.id == e.id }
        }
        return true
    }

    // MARK: - Remplacement complet (restauration, synchronisation)

    /// Toutes les playlists (actives et corbeille), au format de stockage.
    public func exportJSON() -> [[String: Any]] { PlaylistCodec.encode(all + trash) }

    /// Remplace tout par le résultat d'une fusion.
    /// Renvoie vrai si quelque chose a changé (sinon rien n'est réécrit). Ne prévient pas [onChange] : ce n'est pas une
    /// modification faite ici, la renvoyer aux autres appareils les faisait se synchroniser sans fin.
    @discardableResult
    public func replaceAll(_ playlists: [LocalPlaylist], tombstones newTombs: [String: Millis]) -> Bool {
        let before = (all, trash, tombstones)
        tombstones = newTombs
        // Restaurée après avoir été effacée : elle reste (même règle que Merge.playlists)
        let (alive, bin) = sorted(playlists.filter { p in newTombs[p.id].map { $0 < p.updatedAt } ?? true })
        trash = bin
        all = withFavorites(alive)
        guard before.0 != all || before.1 != trash || before.2 != tombstones else { return false }
        persist()
        return true
    }

    /// Restauration à la manière d'Android : les playlists de la sauvegarde remplacent celles qui ont le même
    /// identifiant, les autres sont gardées ; les favoris sont fusionnés.
    public func importReplacing(_ arr: [Any]) {
        let parsed = PlaylistCodec.decode(arr)
        let activeIDs = Set(all.map(\.id)), now = nowMillis()
        // La version de la sauvegarde l'emporte partout, aussi sur les autres appareils : sans date à jour, la synchronisation
        // suivante remettait l'ancienne (ou effaçait de nouveau une playlist restaurée)
        func fresh(_ p: LocalPlaylist, over cur: LocalPlaylist?) -> LocalPlaylist {
            var q = p
            q.updatedAt = max(now, (tombstones[p.id] ?? 0) + 1, (cur?.updatedAt ?? 0) + 1)
            let ids = Set(q.entries.map(\.id))
            q.entries = q.entries.map { e in
                // Playlist absente d'ici : un autre appareil a pu en retirer des titres, la restauration est plus récente
                guard cur == nil || cur?.removed.contains(e.id) == true || q.removed.contains(e.id) else { return e }
                var x = e; x.addedAt = q.updatedAt; return x
            }
            q.removed.subtract(ids)
            q.removedAt = q.removedAt.filter { !ids.contains($0.key) }
            for e in cur?.entries ?? [] where !ids.contains(e.id) { q.removed.insert(e.id); q.removedAt[e.id] = now }
            return q
        }
        let trashed = parsed.filter { $0.deletedAt > 0 && !activeIDs.contains($0.id) && tombstones[$0.id] == nil }
        if !trashed.isEmpty {
            var seen = Set<String>()
            trash = (trashed + trash).filter { seen.insert($0.id).inserted }
        }
        var byID = Dictionary(all.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        for p in parsed where p.deletedAt == 0 {
            if p.isFavorites {
                var merged = p
                let known = Set(p.entries.map(\.id))
                merged.entries += (byID[p.id]?.entries ?? []).filter { !known.contains($0.id) }
                byID[p.id] = fresh(merged, over: byID[p.id])
            } else {
                byID[p.id] = fresh(p, over: playlist(p.id))
            }
            trash.removeAll { $0.id == p.id }
            tombstones[p.id] = nil
        }
        commit(Array(byID.values))
    }

    // MARK: - Interne

    private func update(_ id: String, _ f: (inout LocalPlaylist) -> Void) {
        guard let i = all.firstIndex(where: { $0.id == id }) else { return }
        var list = all
        let before = list[i].updatedAt
        f(&list[i])
        // Toujours plus récente que la version d'avant, même modifiée deux fois dans la même milliseconde
        list[i].updatedAt = max(nowMillis(), before + 1)
        commit(list)
    }

    private func commit(_ list: [LocalPlaylist], keepOrder: Bool = false) {
        all = withFavorites(list)
        persist()
        onChange?()
    }

    private func withFavorites(_ list: [LocalPlaylist]) -> [LocalPlaylist] {
        var fav = list.first { $0.isFavorites } ?? LocalPlaylist(id: LocalPlaylist.favoritesID, name: favoritesName, updatedAt: 0)
        fav.name = favoritesName
        return [fav] + list.filter { !$0.isFavorites }.sorted { $0.updatedAt > $1.updatedAt }
    }

    private func unique(_ list: [PlaylistEntry]) -> [PlaylistEntry] {
        var seen = Set<String>()
        return list.filter { seen.insert($0.id).inserted }
    }

    private func persist() {
        guard !unreadable else { return }
        // Encodage et écriture hors du fil principal (plus de 700 Ko avec 76 playlists)
        let lists = all + trash, tomb = tombstones
        Storage.writeLater(file) { try? JSONSerialization.data(withJSONObject: PlaylistCodec.encode(lists), options: [.sortedKeys]) }
        Storage.writeLater(tombFile) { try? JSONSerialization.data(withJSONObject: tomb, options: [.sortedKeys]) }
    }
}

/// Écritures atomiques : jamais de fichier à moitié écrit en cas de coupure.
public enum Storage {
    /// Lit un fichier JSON de l'appli. `locked` : il existe mais ne se laisse pas lire (appareil pas encore déverrouillé) ;
    /// l'appli ne doit alors rien écrire par-dessus. Contenu abîmé : gardé de côté (« .illisible »), jamais écrasé.
    public static func load(_ url: URL) -> (json: Any?, locked: Bool) {
        let (data, locked) = loadData(url)
        guard let data else { return (nil, locked) }
        if let o = try? JSONSerialization.jsonObject(with: data) { return (o, false) }
        keepAside(url)
        return (nil, false)
    }

    public static func loadData(_ url: URL) -> (data: Data?, locked: Bool) {
        flush()
        do { return (try Data(contentsOf: url), false) } catch {
            return (nil, FileManager.default.fileExists(atPath: url.path))
        }
    }

    public static func keepAside(_ url: URL) {
        let copy = url.appendingPathExtension("illisible")
        try? FileManager.default.removeItem(at: copy)
        try? FileManager.default.copyItem(at: url, to: copy)
    }

    public static func writeJSON(_ object: Any, to url: URL) {
        guard let data = try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
    }

    private static let queue = DispatchQueue(label: "melokit.storage", qos: .utility)
    private static let generations = Generations()

    /// Écrit hors du fil principal, dans l'ordre des demandes ; si le même fichier est redemandé entre-temps,
    /// seule la dernière version est écrite. `flush()` attend la fin des écritures.
    /// `clearing` : journal (voir [appendLater]) effacé une fois le fichier complet bien écrit.
    public static func writeLater(_ url: URL, clearing journal: URL? = nil, _ make: @escaping @Sendable () -> Data?) {
        let gen = generations.bump(url)
        queue.async {
            guard generations.isLatest(url, gen), let data = make() else { return }
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            guard (try? data.write(to: url, options: .atomic)) != nil else { return }
            if let journal { try? FileManager.default.removeItem(at: journal) }
        }
    }

    /// Réécrit tout un journal, à sa place dans l'ordre des ajouts : contrairement à [writeLater], jamais sautée, sinon une
    /// ligne ajoutée entre deux réécritures pourrait manquer.
    public static func replaceLater(_ url: URL, _ make: @escaping @Sendable () -> Data?) {
        queue.async {
            guard let data = make() else { return }
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
        }
    }

    /// Ajoute des lignes déjà terminées à un journal.
    public static func appendRaw(_ url: URL, _ data: Data) { appendLater(url, data, newline: false) }

    /// Ajoute une ligne à un journal, dans l'ordre des autres écritures.
    public static func appendLater(_ url: URL, _ line: Data, newline: Bool = true) {
        let line = newline ? line + Data([10]) : line
        queue.async {
            if let h = try? FileHandle(forWritingTo: url) {
                defer { try? h.close() }
                _ = try? h.seekToEnd()
                try? h.write(contentsOf: line)
            } else {
                try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                try? line.write(to: url)
            }
        }
    }

    /// Attend que toutes les écritures demandées soient faites (passage en arrière-plan, tests).
    public static func flush() { queue.sync {} }

    private final class Generations: @unchecked Sendable {
        private let lock = NSLock()
        private var map: [URL: Int] = [:]
        func bump(_ u: URL) -> Int { lock.lock(); defer { lock.unlock() }; map[u, default: 0] += 1; return map[u]! }
        func isLatest(_ u: URL, _ g: Int) -> Bool { lock.lock(); defer { lock.unlock() }; return map[u] == g }
    }

    public static func readJSON(_ url: URL) -> Any? {
        flush()
        return (try? Data(contentsOf: url)).flatMap { try? JSONSerialization.jsonObject(with: $0) }
    }
}
