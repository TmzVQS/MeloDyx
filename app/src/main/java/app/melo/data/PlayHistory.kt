package app.melo.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Écoutes d'un morceau. */
data class PlayStat(
    val entry: PlaylistEntry,
    val count: Int,
    val firstPlayed: Long,
    val lastPlayed: Long,
)

/**
 * Historique d'écoute, uniquement sur le téléphone (rien n'est envoyé nulle part).
 *
 * Une écoute compte quand le morceau a vraiment été écouté : au moins 30 secondes,
 * ou la moitié d'un morceau court. Un même titre a une seule fiche, qu'il soit lu en
 * ligne ou depuis le fichier (même identifiant que dans les playlists).
 */
class PlayHistory(context: Context, private val scope: CoroutineScope) {

    private val file = File(context.filesDir, "history.json")

    private val _stats = MutableStateFlow(load())
    /** Fiches par identifiant (YouTube ou « local:… »). */
    val stats: StateFlow<Map<String, PlayStat>> = _stats.asStateFlow()

    private var saveJob: Job? = null

    @Synchronized
    fun record(entry: PlaylistEntry, at: Long = System.currentTimeMillis()) {
        val old = _stats.value[entry.id]
        val stat = if (old == null) PlayStat(entry, 1, at, at)
        // On garde les infos les plus récentes (pochette, titre corrigé…)
        else old.copy(entry = entry.copy(thumbnailUrl = entry.thumbnailUrl ?: old.entry.thumbnailUrl), count = old.count + 1, lastPlayed = at)
        _stats.value = _stats.value + (entry.id to stat)
        scheduleSave()
    }

    /** Le même titre change d'identifiant (fichier retrouvé, format changé) : on fusionne. */
    @Synchronized
    fun relink(oldId: String, newId: String) {
        if (oldId == newId) return
        val old = _stats.value[oldId] ?: return
        val cur = _stats.value[newId]
        val merged = if (cur == null) old.copy(entry = old.entry.copy(id = newId))
        else cur.copy(count = cur.count + old.count, firstPlayed = minOf(cur.firstPlayed, old.firstPlayed),
            lastPlayed = maxOf(cur.lastPlayed, old.lastPlayed))
        _stats.value = _stats.value - oldId + (newId to merged)
        scheduleSave()
    }

    @Synchronized
    fun clear() {
        _stats.value = emptyMap()
        scheduleSave()
    }

    fun recent(limit: Int): List<PlayStat> = _stats.value.values.sortedByDescending { it.lastPlayed }.take(limit)

    fun top(limit: Int): List<PlayStat> =
        _stats.value.values.sortedWith(compareByDescending<PlayStat> { it.count }.thenByDescending { it.lastPlayed }).take(limit)

    // ---------------------------------------------------------------- Sauvegarde

    fun exportJson(): JSONArray = encode(_stats.value.values)

    /** Fusion avec une sauvegarde : pour un même titre, on garde le plus grand compteur. */
    @Synchronized
    fun importJson(arr: JSONArray) {
        val incoming = decode(arr)
        val merged = HashMap(_stats.value)
        incoming.forEach { s ->
            val cur = merged[s.entry.id]
            merged[s.entry.id] = if (cur == null) s else cur.copy(
                count = maxOf(cur.count, s.count),
                firstPlayed = minOf(cur.firstPlayed, s.firstPlayed),
                lastPlayed = maxOf(cur.lastPlayed, s.lastPlayed),
            )
        }
        _stats.value = merged
        scheduleSave()
    }

    // ---------------------------------------------------------------- Interne

    /** Écriture groupée (une écoute toutes les quelques minutes au plus, mais sans attendre trop). */
    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch(Dispatchers.IO) {
            delay(1500)
            persist()
        }
    }

    @Synchronized
    private fun persist() {
        val tmp = File(file.parentFile, "history.json.tmp")
        tmp.writeText(encode(_stats.value.values).toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun load(): Map<String, PlayStat> =
        runCatching { decode(JSONArray(file.readText())).associateBy { it.entry.id } }.getOrDefault(emptyMap())

    private companion object {
        fun encode(list: Collection<PlayStat>) = JSONArray().apply {
            list.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.entry.id); put("title", s.entry.title); put("artist", s.entry.artist)
                    put("dur", s.entry.durationSec); put("thumb", s.entry.thumbnailUrl ?: "")
                    put("n", s.count); put("first", s.firstPlayed); put("last", s.lastPlayed)
                })
            }
        }

        fun decode(arr: JSONArray): List<PlayStat> = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            PlayStat(
                PlaylistEntry(id, o.optString("title"), o.optString("artist"), o.optLong("dur"), o.optString("thumb").ifBlank { null }),
                o.optInt("n", 1).coerceAtLeast(1), o.optLong("first"), o.optLong("last"),
            )
        }
    }
}
