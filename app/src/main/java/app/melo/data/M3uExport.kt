package app.melo.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Export des playlists au format M3U (UTF-8), lisible par la plupart des lecteurs et
 * des ordinateurs. Les chemins sont absolus : le fichier marche où qu'il soit rangé.
 * Seuls les morceaux présents sur le téléphone y figurent.
 */
object M3uExport {

    /** Nom de fichier sûr pour une playlist. */
    fun fileName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").replace(Regex("\\s+"), " ").trim().take(100).ifBlank { "Playlist" } + ".m3u8"

    /** Écrit une playlist dans un fichier choisi. Renvoie le nombre de morceaux écrits. */
    suspend fun write(context: Context, target: Uri, name: String, tracks: List<LocalTrack>): Int = withContext(Dispatchers.IO) {
        val paths = pathsOf(context, tracks)
        val written = tracks.filter { paths[it.id] != null }
        context.contentResolver.openOutputStream(target, "wt")!!.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("#EXTM3U\n")
            w.write("#PLAYLIST:${name.replace('\n', ' ')}\n")
            written.forEach { t ->
                val label = listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" - ").replace('\n', ' ')
                w.write("#EXTINF:${t.durationMs / 1000},$label\n")
                w.write(paths.getValue(t.id) + "\n")
            }
        }
        written.size
    }

    /**
     * Écrit chaque playlist dans un dossier choisi (fichier remplacé s'il existe déjà).
     * Renvoie le nombre de playlists écrites.
     */
    suspend fun writeAll(context: Context, tree: Uri, playlists: List<Pair<String, List<LocalTrack>>>): Int = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val dirDoc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // Fichiers déjà présents dans le dossier (pour les remplacer plutôt que d'en créer « (1) »)
        val existing = HashMap<String, Uri>()
        runCatching {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dirDoc))
            resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null)?.use { c ->
                while (c.moveToNext()) existing[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        var count = 0
        playlists.distinctBy { fileName(it.first) }.forEach { (name, tracks) ->
            if (tracks.isEmpty()) return@forEach
            val file = fileName(name)
            val uri = existing[file] ?: runCatching { DocumentsContract.createDocument(resolver, dirDoc, "audio/x-mpegurl", file) }.getOrNull()
            if (uri != null && runCatching { write(context, uri, name, tracks) }.isSuccess) count++
        }
        count
    }

    /** Chemins absolus des fichiers (colonne DATA de MediaStore, toujours lisible). */
    @Suppress("DEPRECATION")
    private fun pathsOf(context: Context, tracks: List<LocalTrack>): Map<Long, String> {
        val out = HashMap<Long, String>()
        tracks.map { it.id }.distinct().chunked(500).forEach { ids ->
            runCatching {
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA),
                    "${MediaStore.Audio.Media._ID} IN (${ids.joinToString(",")})", null, null,
                )?.use { c ->
                    while (c.moveToNext()) c.getString(1)?.takeIf { it.isNotBlank() }?.let { out[c.getLong(0)] = it }
                }
            }
        }
        // Repli (rare) : identifiant introuvable dans la requête groupée
        tracks.filter { it.id !in out }.forEach { t ->
            runCatching {
                context.contentResolver.query(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, t.id),
                    arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { out[t.id] = it }
                }
            }
        }
        return out
    }
}
