package app.melo.data

import kotlinx.coroutines.launch

import org.json.JSONArray
import org.json.JSONObject

/**
 * Fusion des données de deux appareils (iPhone, ordinateur, autre Android) : rien n'est remplacé,
 * ce qui manque d'un côté est repris de l'autre. Mêmes règles que MeloDyx iPhone
 * (MeloKit/…/Merge.swift) et ordinateur (MeloDyx-Desktop, src/merge.rs), décrites dans docs/SYNCHRO.md.
 */
object Merge {

    fun playlists(
        local: List<LocalPlaylist>, localTombs: Map<String, Long>,
        remote: List<LocalPlaylist>, remoteTombs: Map<String, Long>,
    ): Pair<List<LocalPlaylist>, Map<String, Long>> {
        val tombs = HashMap(localTombs)
        remoteTombs.forEach { (id, at) -> tombs[id] = maxOf(tombs[id] ?: 0L, at) }
        val byId = LinkedHashMap<String, LocalPlaylist>()
        (local + remote).forEach { p -> byId[p.id] = byId[p.id]?.let { playlist(it, p) } ?: p }
        return byId.values.filter { p -> tombs[p.id]?.let { it < p.updatedAt } ?: true } to tombs
    }

    fun playlist(a: LocalPlaylist, b: LocalPlaylist): LocalPlaylist {
        val (newer, older) = if (a.updatedAt >= b.updatedAt) a to b else b to a
        val removedAt = HashMap<String, Long>()
        listOf(a, b).forEach { p -> p.removed.forEach { id -> removedAt[id] = maxOf(removedAt[id] ?: 0L, p.removedAt[id] ?: p.updatedAt) } }
        val entries = HashMap<String, PlaylistEntry>()
        val addedAt = HashMap<String, Long>()
        (older.entries + newer.entries).forEach { e ->
            entries[e.id] = entries[e.id]?.let { richer(it, e) } ?: e
            addedAt[e.id] = maxOf(addedAt[e.id] ?: 0L, e.addedAt)
        }
        fun keep(id: String): Boolean {
            val r = removedAt[id] ?: return true
            val added = addedAt[id] ?: 0L
            if (added > r) return true
            if (added == 0L) return newer.entries.any { it.id == id } && id !in newer.removed
            return false
        }
        val seen = HashSet<String>()
        val merged = (newer.entries + older.entries).filter { seen.add(it.id) && keep(it.id) }
            .map { e -> (entries[e.id] ?: e).copy(addedAt = addedAt[e.id] ?: e.addedAt) }
        val kept = merged.mapTo(HashSet()) { it.id }
        val removed = removedAt.keys - kept
        val seenRemoved = HashSet<String>()
        return newer.copy(
            entries = merged,
            removed = removed,
            removedAt = removedAt.filterKeys { it !in kept },
            removedEntries = (newer.removedEntries + older.removedEntries).filter { it.id in removed && seenRemoved.add(it.id) },
            lastSync = maxOf(a.lastSync, b.lastSync),
            coverVersion = maxOf(a.coverVersion, b.coverVersion),
            updatedAt = maxOf(a.updatedAt, b.updatedAt),
        )
    }

    private fun richer(a: PlaylistEntry, b: PlaylistEntry) = a.copy(
        title = a.title.ifBlank { b.title }, artist = a.artist.ifBlank { b.artist },
        durationSec = if (a.durationSec == 0L) b.durationSec else a.durationSec, thumbnailUrl = a.thumbnailUrl ?: b.thumbnailUrl,
    )

    fun listens(a: List<PlayHistory.Listen>, b: List<PlayHistory.Listen>): List<PlayHistory.Listen> {
        val seen = HashSet<Pair<Long, String>>()
        return (a + b).filter { it.at > 0 && it.id.isNotBlank() && seen.add(it.at to it.id) }.sortedBy { it.at }
    }

    fun history(
        local: List<PlayStat>, localLog: List<PlayHistory.Listen>, remote: List<PlayStat>, remoteLog: List<PlayHistory.Listen>,
    ): Pair<List<PlayStat>, List<PlayHistory.Listen>> {
        val all = listens(localLog, remoteLog)
        val localKeys = localLog.mapTo(HashSet()) { it.at to it.id }
        val remoteOnly = remoteLog.filter { (it.at to it.id) !in localKeys }.groupingBy { it.id }.eachCount()
        val byId = local.associateByTo(HashMap()) { it.entry.id }
        remote.forEach { s ->
            val cur = byId[s.entry.id]
            byId[s.entry.id] = if (cur == null) s else cur.copy(
                count = maxOf(cur.count + (remoteOnly[s.entry.id] ?: 0), s.count),
                firstPlayed = listOf(cur.firstPlayed, s.firstPlayed).filter { it > 0 }.minOrNull() ?: 0L,
                lastPlayed = maxOf(cur.lastPlayed, s.lastPlayed),
                entry = cur.entry.copy(thumbnailUrl = cur.entry.thumbnailUrl ?: s.entry.thumbnailUrl),
            )
        }
        all.groupBy { it.id }.forEach { (id, ls) ->
            val s = byId[id]
            val first = ls.minOf { it.at }
            val last = ls.maxOf { it.at }
            byId[id] = if (s != null) s.copy(count = maxOf(s.count, ls.size),
                firstPlayed = if (s.firstPlayed > 0) minOf(s.firstPlayed, first) else first, lastPlayed = maxOf(s.lastPlayed, last))
            else ls.last().let { l -> PlayStat(PlaylistEntry(id, l.title, l.artist, l.durationSec, null), ls.size, first, last) }
        }
        return byId.values.toList() to all
    }

    /** Corrections : celles de cet appareil d'abord, l'autre complète ce qui manque. */
    fun edits(a: Map<String, TrackEdit>, b: Map<String, TrackEdit>): Map<String, TrackEdit> = b + a

    // ---------------------------------------------------------------- Sauvegardes entières

    /** Réunit deux sauvegardes `melodyx-backup` (JSON) : celle de cet appareil d'abord. */
    fun backups(mine: JSONObject, theirs: JSONObject, app: app.melo.MeloApp): JSONObject {
        val pl = app.playlists
        val (playlists, tombs) = playlists(
            pl.decode(mine.optJSONArray("playlists") ?: JSONArray()), tombsOf(mine),
            pl.decode(theirs.optJSONArray("playlists") ?: JSONArray()), tombsOf(theirs),
        )
        val (stats, log) = history(
            PlayHistory.decode(mine.optJSONArray("history") ?: JSONArray()), listensOf(mine),
            PlayHistory.decode(theirs.optJSONArray("history") ?: JSONArray()), listensOf(theirs),
        )
        val edits = edits(TrackEdits.decode(mine.optJSONObject("edits") ?: JSONObject()), TrackEdits.decode(theirs.optJSONObject("edits") ?: JSONObject()))
        val out = JSONObject(mine.toString())
        out.put("playlists", pl.encodeList(playlists))
        out.put("tombstones", JSONObject(tombs as Map<*, *>))
        out.put("history", PlayHistory.encode(stats))
        out.put("listens", JSONArray().apply { log.forEach { l -> put(JSONArray().put(l.at).put(l.id).put(l.title).put(l.artist).put(l.durationSec)) } })
        out.put("edits", app.edits.encodeMap(edits))
        out.put("deletedTracks", DeletedTracks.encode(DeletedTracks.merge(DeletedTracks.decode(mine.optJSONArray("deletedTracks")), DeletedTracks.decode(theirs.optJSONArray("deletedTracks")))))
        return out
    }

    fun tombsOf(o: JSONObject): Map<String, Long> = o.optJSONObject("tombstones")?.let { t -> t.keys().asSequence().associateWith { t.optLong(it) } } ?: emptyMap()

    fun listensOf(o: JSONObject): List<PlayHistory.Listen> {
        val arr = o.optJSONArray("listens") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val a = arr.optJSONArray(i) ?: return@mapNotNull null
            PlayHistory.Listen(a.optLong(0), a.optString(1), a.optString(2), a.optString(3), a.optLong(4)).takeIf { it.at > 0 && it.id.isNotBlank() }
        }
    }

    /** Applique une sauvegarde fusionnée aux données de l'appareil. */
    fun apply(merged: JSONObject, app: app.melo.MeloApp) {
        app.playlists.replaceAll(app.playlists.decode(merged.optJSONArray("playlists") ?: JSONArray()), tombsOf(merged))
        app.history.replaceAll(PlayHistory.decode(merged.optJSONArray("history") ?: JSONArray()), listensOf(merged))
        app.edits.replaceAll(TrackEdits.decode(merged.optJSONObject("edits") ?: JSONObject()))
        // Morceaux supprimés sur un autre appareil : supprimés ici aussi (s'ils étaient là avant)
        val deleted = DeletedTracks.decode(merged.optJSONArray("deletedTracks"))
        app.scope.launch { runCatching { DeletedTracks.apply(deleted) } }
    }
}
