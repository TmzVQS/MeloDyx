package app.melo.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Un titre d'une playlist enregistrée (référencé par son identifiant YouTube). */
data class PlaylistEntry(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
) {
    fun toTrack() = Track(id, app.melo.net.Endpoints.watch(id), title, artist, durationSec, thumbnailUrl)
}

data class LocalPlaylist(
    val id: String,
    val name: String,
    /** D'où vient la playlist (lien Apple Music, playlist YouTube…) : sert à la resynchroniser. */
    val sourceKey: String?,
    val entries: List<PlaylistEntry>,
    val updatedAt: Long,
)

/**
 * Playlists de la bibliothèque, stockées dans les fichiers privés de l'appli.
 * Elles ne contiennent que des références : chaque morceau n'existe qu'une
 * fois sur le téléphone, même s'il apparaît dans plusieurs playlists.
 */
class LocalPlaylists(context: Context) {

    private val file = File(context.filesDir, "playlists.json")

    private val _all = MutableStateFlow(load())
    val all: StateFlow<List<LocalPlaylist>> = _all.asStateFlow()

    /** Crée la playlist, ou la met à jour si elle vient de la même source. */
    @Synchronized
    fun save(name: String, sourceKey: String?, tracks: List<Track>): LocalPlaylist {
        val entries = tracks.distinctBy { it.id }.map {
            PlaylistEntry(it.id, it.title, it.artist, it.durationSec, it.thumbnailUrl)
        }
        val existing = sourceKey?.let { key -> _all.value.firstOrNull { it.sourceKey == key } }
        val playlist = LocalPlaylist(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = name.ifBlank { existing?.name ?: "Playlist" },
            sourceKey = sourceKey,
            entries = entries,
            updatedAt = System.currentTimeMillis(),
        )
        _all.value = listOf(playlist) + _all.value.filter { it.id != playlist.id }
        persist()
        return playlist
    }

    fun isSaved(sourceKey: String?): Boolean = sourceKey != null && _all.value.any { it.sourceKey == sourceKey }

    @Synchronized
    fun delete(id: String) {
        _all.value = _all.value.filter { it.id != id }
        persist()
    }

    @Synchronized
    fun rename(id: String, name: String) {
        _all.value = _all.value.map { if (it.id == id) it.copy(name = name) else it }
        persist()
    }

    private fun load(): List<LocalPlaylist> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val e = o.getJSONArray("entries")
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
            )
        }
    }.getOrDefault(emptyList())

    private fun persist() {
        val arr = JSONArray()
        _all.value.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("source", p.sourceKey ?: ""); put("updated", p.updatedAt)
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
        val tmp = File(file.parentFile, "playlists.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }
}
