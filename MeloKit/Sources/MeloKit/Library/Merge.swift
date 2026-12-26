import Foundation

/// Fusion des données de deux appareils (iPhone, Android, ordinateur) : rien n'est remplacé,
/// ce qui manque d'un côté est repris de l'autre. Les mêmes règles sont appliquées par
/// MeloDyx Android (`data/Merge.kt`), DomoTech (statistiques) et la synchronisation.
///
/// Règles :
/// - playlists : réunies par identifiant ; nom, dossier, règles… de la version modifiée en dernier ;
///   un titre est gardé s'il a été ajouté après son dernier retrait (d'un côté ou de l'autre) ;
///   ordre de la version la plus récente, puis les titres qui n'existaient que de l'autre côté ;
///   une playlist effacée pour de bon d'un côté ne revient pas.
/// - écoutes : réunion, une écoute = (date, titre) ; les totaux sont recalculés.
/// - corrections d'infos : la plus récente l'emporte.
public enum Merge {

    // MARK: - Playlists

    public static func playlists(local: [LocalPlaylist], localTombs: [String: Millis],
                                 remote: [LocalPlaylist], remoteTombs: [String: Millis]) -> (playlists: [LocalPlaylist], tombstones: [String: Millis]) {
        var tombs = localTombs
        for (id, at) in remoteTombs { tombs[id] = max(tombs[id] ?? 0, at) }
        var byID: [String: LocalPlaylist] = [:]
        var order: [String] = []
        for p in local + remote {
            if byID[p.id] == nil { order.append(p.id) }
            byID[p.id] = byID[p.id].map { playlist($0, p) } ?? p
        }
        // Les playlists importées deux fois (même source, identifiants différents) ne sont pas fusionnées :
        // l'utilisateur peut les vouloir séparées.
        let out = order.compactMap { id -> LocalPlaylist? in
            guard let p = byID[id] else { return nil }
            if let t = tombs[id], t >= p.updatedAt { return nil }
            return p
        }
        return (out, tombs)
    }

    /// Fusion de deux versions de la même playlist.
    public static func playlist(_ a: LocalPlaylist, _ b: LocalPlaylist) -> LocalPlaylist {
        let (newer, older) = a.updatedAt >= b.updatedAt ? (a, b) : (b, a)
        var out = newer

        // Retraits connus de chaque côté (les anciennes versions n'ont pas de date : celle de la playlist)
        var removedAt: [String: Millis] = [:]
        for p in [a, b] {
            for id in p.removed { removedAt[id] = max(removedAt[id] ?? 0, p.removedAt[id] ?? p.updatedAt) }
        }
        // Ajouts connus de chaque côté
        var entries: [String: PlaylistEntry] = [:]
        var addedAt: [String: Millis] = [:]
        for e in older.entries + newer.entries {
            entries[e.id] = entries[e.id].map { richer($0, e) } ?? e
            // Ajout sans date : présent dans une version qui l'a gardé → au plus tard à cette date
            addedAt[e.id] = max(addedAt[e.id] ?? 0, e.addedAt)
        }
        func keep(_ id: String) -> Bool {
            guard let r = removedAt[id] else { return true }
            let added = addedAt[id] ?? 0
            if added > r { return true }
            // Date d'ajout inconnue : gardé seulement s'il est encore dans la version la plus récente
            // et que ce n'est pas elle qui l'a retiré
            if added == 0 { return newer.entries.contains { $0.id == id } && !newer.removed.contains(id) }
            return false
        }
        var seen = Set<String>()
        var merged: [PlaylistEntry] = []
        for e in newer.entries + older.entries where seen.insert(e.id).inserted && keep(e.id) {
            var x = entries[e.id] ?? e
            x.addedAt = addedAt[e.id] ?? x.addedAt
            merged.append(x)
        }
        out.entries = merged
        let kept = Set(merged.map(\.id))
        out.removed = Set(removedAt.keys).subtracting(kept)
        out.removedAt = removedAt.filter { !kept.contains($0.key) }
        var seenRemoved = Set<String>()
        out.removedEntries = (newer.removedEntries + older.removedEntries)
            .filter { out.removed.contains($0.id) && seenRemoved.insert($0.id).inserted }
        out.lastSync = max(a.lastSync, b.lastSync)
        out.coverVersion = max(a.coverVersion, b.coverVersion)
        out.updatedAt = max(a.updatedAt, b.updatedAt)
        // Corbeille : la décision la plus récente l'emporte (supprimée puis restaurée = active)
        out.deletedAt = newer.deletedAt
        return out
    }

    /// Garde les infos les plus complètes d'un même titre.
    static func richer(_ a: PlaylistEntry, _ b: PlaylistEntry) -> PlaylistEntry {
        var x = a
        if x.title.isEmpty { x.title = b.title }
        if x.artist.isEmpty { x.artist = b.artist }
        if x.durationSec == 0 { x.durationSec = b.durationSec }
        if x.thumbnailUrl == nil { x.thumbnailUrl = b.thumbnailUrl }
        return x
    }

    // MARK: - Historique

    public static func listens(_ a: [Listen], _ b: [Listen]) -> [Listen] {
        var seen = Set<String>()
        return (a + b).filter { $0.at > 0 && !$0.id.isEmpty && seen.insert($0.key).inserted }.sorted { $0.at < $1.at }
    }

    /// Totaux par titre : au moins ce que dit chaque appareil, et au moins le nombre d'écoutes datées réunies.
    public static func history(local: [PlayStat], localListens: [Listen], remote: [PlayStat], remoteListens: [Listen])
        -> (stats: [PlayStat], listens: [Listen]) {
        let all = listens(localListens, remoteListens)
        var counted: [String: (n: Int, first: Millis, last: Millis, l: Listen)] = [:]
        for l in all {
            if let c = counted[l.id] { counted[l.id] = (c.n + 1, min(c.first, l.at), max(c.last, l.at), l) }
            else { counted[l.id] = (1, l.at, l.at, l) }
        }
        // Écoutes datées propres à chaque appareil : la somme des deux totaux en tient compte
        let localKeys = Set(localListens.map(\.key))
        let remoteOnly = Dictionary(grouping: remoteListens.filter { !localKeys.contains($0.key) }, by: \.id).mapValues(\.count)
        var byID: [String: PlayStat] = [:]
        for s in local { byID[s.entry.id] = s }
        for s in remote {
            if var cur = byID[s.entry.id] {
                // Le total local + les écoutes que seul l'autre a (sans compter deux fois les communes)
                cur.count = max(cur.count + (remoteOnly[s.entry.id] ?? 0), s.count)
                cur.firstPlayed = min(cur.firstPlayed, s.firstPlayed)
                cur.lastPlayed = max(cur.lastPlayed, s.lastPlayed)
                if cur.entry.thumbnailUrl == nil { cur.entry.thumbnailUrl = s.entry.thumbnailUrl }
                byID[s.entry.id] = cur
            } else {
                byID[s.entry.id] = s
            }
        }
        for (id, c) in counted {
            if var s = byID[id] {
                s.count = max(s.count, c.n)
                s.firstPlayed = s.firstPlayed > 0 ? min(s.firstPlayed, c.first) : c.first
                s.lastPlayed = max(s.lastPlayed, c.last)
                byID[id] = s
            } else {
                byID[id] = PlayStat(entry: PlaylistEntry(id: id, title: c.l.title, artist: c.l.artist, durationSec: c.l.durationSec),
                                    count: c.n, firstPlayed: c.first, lastPlayed: c.last)
            }
        }
        return (Array(byID.values), all)
    }

    // MARK: - Corrections

    public static func edits(_ a: [String: TrackEdit], _ b: [String: TrackEdit]) -> [String: TrackEdit] {
        var out = a
        for (k, e) in b {
            if let cur = out[k], cur.at >= e.at { continue }
            out[k] = e
        }
        return out
    }
}
