package app.melo.data

import android.net.Uri
import android.util.Base64
import app.melo.MeloApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sauvegarde et restauration dans un fichier choisi par l'utilisateur :
 * playlists (et dossiers, règles, pochettes), favoris, historique, réglages,
 * infos corrigées et liens YouTube des morceaux.
 *
 * Les fichiers audio n'y sont pas (trop lourds) : ils restent dans Musique/MéloDyx,
 * à copier à part. À la restauration, chaque morceau est retrouvé par son nom de fichier.
 */
object Backup {

    private const val FORMAT = "melodyx-backup"
    private const val VERSION = 1
    private val app get() = MeloApp.instance

    data class Summary(val playlists: Int, val favorites: Int, val history: Int, val relinked: Int)

    class InvalidBackupException : Exception()

    suspend fun export(target: Uri) = withContext(Dispatchers.IO) {
        val library = app.library.tracks.value
        val idsByUri = app.downloads.idsByUri()
        val o = JSONObject().apply {
            put("format", FORMAT); put("version", VERSION); put("created", System.currentTimeMillis())
            put("prefs", app.prefs.exportJson())
            put("playlists", app.playlists.exportJson())
            put("history", app.history.exportJson())
            put("listens", app.history.exportListens())
            put("edits", app.edits.exportJson())
            put("downloads", JSONArray().apply {
                library.forEach { t ->
                    idsByUri[t.uri.toString()]?.let { id -> put(JSONObject().put("id", id).put("name", t.displayName)) }
                }
            })
            put("playlistCovers", JSONObject().apply {
                app.playlists.all.value.forEach { p -> app.covers.file(p.id)?.let { put(p.id, b64(it.readBytes())) } }
            })
            put("trackCovers", JSONObject().apply {
                library.forEach { t -> app.edits.coverFile(t.displayName)?.let { put(t.displayName, b64(it.readBytes())) } }
            })
        }
        app.contentResolver.openOutputStream(target, "wt")!!.use { it.write(o.toString().toByteArray()) }
    }

    suspend fun restore(source: Uri): Summary = withContext(Dispatchers.IO) {
        val text = app.contentResolver.openInputStream(source)!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val o = runCatching { JSONObject(text) }.getOrNull()
        if (o == null || o.optString("format") != FORMAT) throw InvalidBackupException()

        o.optJSONObject("prefs")?.let(app.prefs::importJson)
        val playlists = o.optJSONArray("playlists")
        playlists?.let(app.playlists::importJson)
        o.optJSONArray("history")?.let(app.history::importJson)
        o.optJSONArray("listens")?.let(app.history::importListens)
        o.optJSONObject("edits")?.let(app.edits::importJson)

        // Liens YouTube : chaque fichier est retrouvé par son nom sur ce téléphone
        val byName = app.library.tracks.value.associateBy { it.displayName }
        val pairs = HashMap<String, Uri>()
        o.optJSONArray("downloads")?.let { arr ->
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                val t = byName[d.optString("name")] ?: continue
                val id = d.optString("id").ifBlank { null } ?: continue
                pairs[id] = t.uri
            }
        }
        app.downloads.restoreIndex(pairs)

        o.optJSONObject("playlistCovers")?.let { covers ->
            covers.keys().forEach { id -> runCatching { app.covers.setBytes(id, unb64(covers.getString(id))) } }
        }
        o.optJSONObject("trackCovers")?.let { covers ->
            covers.keys().forEach { name -> runCatching { app.edits.importCover(name, unb64(covers.getString(name))) } }
        }

        val favs = app.playlists.all.value.firstOrNull { it.isFavorites }?.entries?.size ?: 0
        Summary(
            playlists = (0 until (playlists?.length() ?: 0)).count { playlists!!.optJSONObject(it)?.optString("id") != LocalPlaylists.FAVORITES_ID },
            favorites = favs,
            history = o.optJSONArray("history")?.length() ?: 0,
            relinked = pairs.size,
        )
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.DEFAULT)
}
