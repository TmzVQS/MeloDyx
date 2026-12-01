package app.melo.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Un titre qu'un import n'a pas retrouvé sur YouTube Music. */
data class MissingTrack(
    val key: String,
    val title: String,
    val artist: String,
    /** Source de l'import (playlist Apple, lien…), pour le rattacher à sa playlist. */
    val sourceKey: String?,
    /** Nom de la playlist ou de l'import d'origine. */
    val collection: String,
    val addedAt: Long,
) {
    /** Texte de recherche proposé : « Artiste Titre ». */
    val query: String get() = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" ")
    val label: String get() = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ")
}

/**
 * Titres introuvables, gardés sur le téléphone pour qu'on puisse les chercher soi-même
 * (autre orthographe, version vidéo…). Un titre retrouvé plus tard disparaît de la liste.
 */
class NotFoundStore(context: Context) {

    private val file = File(context.filesDir, "not_found.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<MissingTrack>> = _items.asStateFlow()

    /** Ajoute les titres introuvables d'un import et retire ceux qui ont été trouvés cette fois-ci. */
    @Synchronized
    fun record(sourceKey: String?, collection: String, missing: List<SongRef>, found: List<SongRef>) {
        val foundKeys = found.mapTo(HashSet()) { keyOf(sourceKey, it.title, it.artist) }
        val now = System.currentTimeMillis()
        val existing = _items.value.filter { it.key !in foundKeys }
        val known = existing.mapTo(HashSet()) { it.key }
        val fresh = missing.map { MissingTrack(keyOf(sourceKey, it.title, it.artist), it.title, it.artist, sourceKey, collection, now) }
            .distinctBy { it.key }.filter { it.key !in known }
        commit(fresh + existing)
    }

    @Synchronized
    fun remove(key: String) = commit(_items.value.filter { it.key != key })

    @Synchronized
    fun clear(sourceKey: String? = null, all: Boolean = false) =
        commit(if (all) emptyList() else _items.value.filter { it.sourceKey != sourceKey })

    private fun commit(list: List<MissingTrack>) {
        _items.value = list
        runCatching {
            val arr = JSONArray()
            list.forEach { m ->
                arr.put(JSONObject().apply {
                    put("key", m.key); put("t", m.title); put("a", m.artist); put("src", m.sourceKey ?: "")
                    put("c", m.collection); put("at", m.addedAt)
                })
            }
            val tmp = File(file.parentFile, "not_found.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    private fun load(): List<MissingTrack> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            MissingTrack(o.getString("key"), o.optString("t"), o.optString("a"), o.optString("src").ifBlank { null },
                o.optString("c"), o.optLong("at"))
        }
    }.getOrDefault(emptyList())

    private fun keyOf(source: String?, title: String, artist: String) =
        (source ?: "") + "|" + PlaylistImport.norm(title) + "|" + PlaylistImport.norm(artist)
}
