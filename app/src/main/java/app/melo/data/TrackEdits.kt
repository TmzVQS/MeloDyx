package app.melo.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Infos d'un morceau corrigées par l'utilisateur (null = valeur du fichier). */
data class TrackEdit(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val year: Int? = null,
) {
    val isEmpty get() = title == null && artist == null && album == null && year == null
}

/**
 * Corrections des infos des morceaux (titre, artiste, album, année, pochette).
 *
 * Elles sont gardées par MéloDyx et appliquées partout dans l'appli ; le fichier
 * audio n'est jamais réécrit (aucun risque de l'abîmer). La clé est le nom du
 * fichier, qui ne change pas d'une réinstallation ou d'un téléphone à l'autre.
 */
class TrackEdits(context: Context) {

    private val file = File(context.filesDir, "track_edits.json")
    private val coverDir = File(context.filesDir, "track_covers").apply { mkdirs() }
    private val covers = PlaylistCovers(context, coverDir)

    private val _edits = MutableStateFlow(load())
    val edits: StateFlow<Map<String, TrackEdit>> = _edits.asStateFlow()

    /** Version des pochettes personnalisées (clé = [coverKey]). */
    val coverVersions: StateFlow<Map<String, Long>> = covers.versions

    fun get(displayName: String): TrackEdit? = _edits.value[displayName]

    @Synchronized
    fun set(displayName: String, edit: TrackEdit) {
        val clean = edit.copy(
            title = edit.title?.trim()?.ifBlank { null },
            artist = edit.artist?.trim()?.ifBlank { null },
            album = edit.album?.trim()?.ifBlank { null },
            year = edit.year?.takeIf { it in 1..9999 },
        )
        _edits.value = if (clean.isEmpty) _edits.value - displayName else _edits.value + (displayName to clean)
        persist()
    }

    /** Remet les infos d'origine du fichier (et retire la pochette personnalisée). */
    @Synchronized
    fun reset(displayName: String) {
        _edits.value = _edits.value - displayName
        persist()
        covers.remove(coverKey(displayName))
    }

    /** Le fichier a changé de nom (changement de format) : les corrections le suivent. */
    @Synchronized
    fun rename(from: String, to: String) {
        if (from == to) return
        _edits.value[from]?.let { e ->
            _edits.value = _edits.value - from + (to to e)
            persist()
        }
        covers.file(coverKey(from))?.let { f -> f.renameTo(File(coverDir, coverKey(to) + ".jpg")); covers.rescan() }
    }

    suspend fun setCover(displayName: String, image: Uri): Boolean = covers.set(coverKey(displayName), image)
    fun removeCover(displayName: String) = covers.remove(coverKey(displayName))
    fun coverFile(displayName: String): File? = covers.file(coverKey(displayName))

    fun encodeMap(map: Map<String, TrackEdit>): JSONObject = encode(map)

    /** Toutes les corrections, pour la sauvegarde. */
    fun exportJson(): JSONObject = encode(_edits.value)

    @Synchronized
    fun importJson(o: JSONObject) {
        _edits.value = _edits.value + decode(o)
        persist()
    }

    /** Remplace toutes les corrections (résultat d'une fusion). */
    @Synchronized
    fun replaceAll(map: Map<String, TrackEdit>) {
        _edits.value = map
        persist()
    }

    suspend fun importCover(displayName: String, bytes: ByteArray) = covers.setBytes(coverKey(displayName), bytes)

    private fun load(): Map<String, TrackEdit> = runCatching { decode(JSONObject(file.readText())) }.getOrDefault(emptyMap())

    private fun persist() {
        val tmp = File(file.parentFile, "track_edits.json.tmp")
        tmp.writeText(encode(_edits.value).toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        fun coverKey(displayName: String): String =
            MessageDigest.getInstance("SHA-1").digest(displayName.toByteArray()).joinToString("") { "%02x".format(it) }

        fun encode(map: Map<String, TrackEdit>) = JSONObject().apply {
            map.forEach { (name, e) ->
                put(name, JSONObject().apply {
                    e.title?.let { put("title", it) }
                    e.artist?.let { put("artist", it) }
                    e.album?.let { put("album", it) }
                    e.year?.let { put("year", it) }
                })
            }
        }

        fun decode(o: JSONObject): Map<String, TrackEdit> = o.keys().asSequence().mapNotNull { name ->
            val e = o.optJSONObject(name) ?: return@mapNotNull null
            name to TrackEdit(
                title = e.optString("title").ifBlank { null },
                artist = e.optString("artist").ifBlank { null },
                album = e.optString("album").ifBlank { null },
                year = e.optInt("year", 0).takeIf { it > 0 },
            )
        }.toMap()
    }
}
