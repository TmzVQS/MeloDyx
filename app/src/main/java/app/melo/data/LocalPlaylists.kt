package app.melo.data

import android.content.Context
import app.melo.net.Endpoints
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Un titre d'une playlist.
 *
 * [id] est l'identifiant YouTube quand il est connu ; sinon « local:<id MediaStore> »
 * pour un fichier présent sur le téléphone dont l'origine est inconnue.
 */
data class PlaylistEntry(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
) {
    val isLocalOnly: Boolean get() = id.startsWith(LOCAL_PREFIX)
    val localMediaId: Long? get() = if (isLocalOnly) id.removePrefix(LOCAL_PREFIX).toLongOrNull() else null

    /** Version téléchargeable (null si le titre n'a pas de lien YouTube). */
    fun toTrack(): Track? = if (isLocalOnly) null else Track(id, Endpoints.watch(id), title, artist, durationSec, thumbnailUrl)

    companion object {
        const val LOCAL_PREFIX = "local:"
        fun of(t: Track) = PlaylistEntry(t.id, t.title, t.artist, t.durationSec, t.thumbnailUrl)
        fun of(t: LocalTrack, youtubeId: String?) =
            PlaylistEntry(youtubeId ?: "$LOCAL_PREFIX${t.id}", t.title, t.artist, t.durationMs / 1000, null)
    }
}

data class LocalPlaylist(
    val id: String,
    val name: String,
    /** D'où vient la playlist (lien Apple Music, playlist YouTube…) : sert à la resynchroniser. */
    val sourceKey: String?,
    val entries: List<PlaylistEntry>,
    val updatedAt: Long,
    /** Titres retirés à la main : une resynchronisation ne les remet pas. */
    val removed: Set<String> = emptySet(),
) {
    val isFavorites: Boolean get() = id == LocalPlaylists.FAVORITES_ID
}

/**
 * Playlists de la bibliothèque, stockées dans les fichiers privés de l'appli.
 * Elles ne contiennent que des références : un morceau n'existe qu'une fois sur
 * le téléphone, même s'il apparaît dans plusieurs playlists. Retirer un titre
 * d'une playlist ne supprime jamais le fichier.
 */
class LocalPlaylists(context: Context, private val favoritesName: String) {

    private val file = File(context.filesDir, "playlists.json")

    private val _all = MutableStateFlow(withFavorites(load()))
    /** Favoris toujours en tête, puis les autres par date de modification. */
    val all: StateFlow<List<LocalPlaylist>> = _all.asStateFlow()

    // ---------------------------------------------------------------- Création / import

    @Synchronized
    fun create(name: String, entries: List<PlaylistEntry> = emptyList()): LocalPlaylist {
        val p = LocalPlaylist(UUID.randomUUID().toString(), name.trim().ifBlank { "Playlist" }, null,
            entries.distinctBy { it.id }, System.currentTimeMillis())
        commit(listOf(p) + _all.value)
        return p
    }

    /**
     * Enregistre une collection importée. Si elle existe déjà (même source), on garde
     * l'ordre et les modifications de l'utilisateur : les nouveaux titres de la source
     * sont ajoutés à la fin, ceux qu'il a retirés ne reviennent pas.
     */
    @Synchronized
    fun saveImported(name: String, sourceKey: String?, tracks: List<Track>): LocalPlaylist {
        val incoming = tracks.distinctBy { it.id }.map(PlaylistEntry::of)
        val existing = sourceKey?.let { key -> _all.value.firstOrNull { it.sourceKey == key } }
        val playlist = if (existing == null) {
            LocalPlaylist(UUID.randomUUID().toString(), name.ifBlank { "Playlist" }, sourceKey, incoming, System.currentTimeMillis())
        } else {
            val known = existing.entries.mapTo(HashSet()) { it.id }
            val added = incoming.filter { it.id !in known && it.id !in existing.removed }
            existing.copy(entries = existing.entries + added, updatedAt = System.currentTimeMillis())
        }
        commit(listOf(playlist) + _all.value.filter { it.id != playlist.id })
        return playlist
    }

    // ---------------------------------------------------------------- Modification

    /** Ajoute des titres (les doublons sont ignorés). Renvoie le nombre réellement ajoutés. */
    @Synchronized
    fun add(playlistId: String, entries: List<PlaylistEntry>): Int {
        var count = 0
        update(playlistId) { p ->
            val known = p.entries.mapTo(HashSet()) { it.id }
            val fresh = entries.distinctBy { it.id }.filter { it.id !in known }
            count = fresh.size
            p.copy(entries = p.entries + fresh, removed = p.removed - fresh.mapTo(HashSet()) { it.id })
        }
        return count
    }

    @Synchronized
    fun remove(playlistId: String, entryIds: Set<String>) = update(playlistId) { p ->
        p.copy(entries = p.entries.filter { it.id !in entryIds }, removed = p.removed + entryIds)
    }

    /** Nouvel ordre complet (après glisser-déposer). Les identifiants inconnus sont ignorés. */
    @Synchronized
    fun reorder(playlistId: String, orderedIds: List<String>) = update(playlistId) { p ->
        val byId = p.entries.associateBy { it.id }
        val ordered = orderedIds.mapNotNull { byId[it] }
        val rest = p.entries.filter { it.id !in orderedIds.toSet() }
        p.copy(entries = ordered + rest)
    }

    @Synchronized
    fun rename(id: String, name: String) {
        if (id == FAVORITES_ID || name.isBlank()) return
        update(id) { it.copy(name = name.trim()) }
    }

    @Synchronized
    fun delete(id: String) {
        if (id == FAVORITES_ID) return
        commit(_all.value.filter { it.id != id })
    }

    /**
     * Après le remplacement d'un fichier (changement de format, lien retrouvé),
     * l'entrée « local:… » devient l'identifiant YouTube, partout.
     */
    @Synchronized
    fun relink(oldId: String, newId: String) {
        if (oldId == newId) return
        val changed = _all.value.map { p ->
            if (p.entries.none { it.id == oldId }) p else {
                val hasNew = p.entries.any { it.id == newId }
                p.copy(entries = p.entries.mapNotNull { e ->
                    when {
                        e.id != oldId -> e
                        hasNew -> null
                        else -> e.copy(id = newId)
                    }
                })
            }
        }
        if (changed != _all.value) commit(changed)
    }

    // ---------------------------------------------------------------- Favoris

    fun isFavorite(entryId: String): Boolean = favorites().entries.any { it.id == entryId }

    @Synchronized
    fun toggleFavorite(entry: PlaylistEntry): Boolean {
        val fav = favorites()
        return if (fav.entries.any { it.id == entry.id }) {
            update(FAVORITES_ID) { p -> p.copy(entries = p.entries.filter { it.id != entry.id }) }
            false
        } else {
            // Le dernier favori ajouté apparaît en premier, comme sur les autres applis
            update(FAVORITES_ID) { p -> p.copy(entries = listOf(entry) + p.entries) }
            true
        }
    }

    private fun favorites() = _all.value.first { it.id == FAVORITES_ID }

    // ---------------------------------------------------------------- Interne

    private fun update(id: String, f: (LocalPlaylist) -> LocalPlaylist) {
        val list = _all.value
        if (list.none { it.id == id }) return
        commit(list.map { if (it.id == id) f(it).copy(updatedAt = System.currentTimeMillis()) else it })
    }

    private fun commit(list: List<LocalPlaylist>) {
        _all.value = withFavorites(list)
        persist()
    }

    private fun withFavorites(list: List<LocalPlaylist>): List<LocalPlaylist> {
        val fav = list.firstOrNull { it.id == FAVORITES_ID }
            ?: LocalPlaylist(FAVORITES_ID, favoritesName, null, emptyList(), 0L)
        return listOf(fav.copy(name = favoritesName)) + list.filter { it.id != FAVORITES_ID }.sortedByDescending { it.updatedAt }
    }

    private fun load(): List<LocalPlaylist> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val e = o.getJSONArray("entries")
            val r = o.optJSONArray("removed")
            LocalPlaylist(
                id = o.getString("id"),
                name = o.getString("name"),
                sourceKey = o.optString("source").ifBlank { null },
                updatedAt = o.optLong("updated"),
                entries = (0 until e.length()).map { j ->
                    val t = e.getJSONObject(j)
                    PlaylistEntry(t.getString("id"), t.optString("title"), t.optString("artist"),
                        t.optLong("dur"), t.optString("thumb").ifBlank { null })
                },
                removed = if (r == null) emptySet() else (0 until r.length()).mapTo(HashSet()) { r.getString(it) },
            )
        }
    }.getOrDefault(emptyList())

    private fun persist() {
        val arr = JSONArray()
        _all.value.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("source", p.sourceKey ?: ""); put("updated", p.updatedAt)
                put("removed", JSONArray(p.removed.toList()))
                put("entries", JSONArray().apply {
                    p.entries.forEach { t ->
                        put(JSONObject().apply {
                            put("id", t.id); put("title", t.title); put("artist", t.artist)
                            put("dur", t.durationSec); put("thumb", t.thumbnailUrl ?: "")
                        })
                    }
                })
            })
        }
        // Écriture atomique : jamais de fichier à moitié écrit en cas de coupure
        val tmp = File(file.parentFile, "playlists.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        const val FAVORITES_ID = "favorites"
    }
}
