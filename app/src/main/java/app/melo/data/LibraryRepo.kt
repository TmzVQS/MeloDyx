package app.melo.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * Les morceaux vivent dans le dossier public « Musique/Mélo » : ils restent sur le
 * téléphone même si l'appli est désinstallée, et tout autre lecteur les voit.
 */
class LibraryRepo(
    private val context: Context,
    private val scope: CoroutineScope,
    private val edits: TrackEdits,
) {

    /** Morceaux tels que lus dans les fichiers, avant les corrections de l'utilisateur. */
    @Volatile private var raw: List<LocalTrack> = emptyList()
    private val _tracks = MutableStateFlow<List<LocalTrack>>(emptyList())
    val tracks: StateFlow<List<LocalTrack>> = _tracks.asStateFlow()

    /** Accès direct par adresse (pochettes personnalisées, etc.). */
    @Volatile var byUri: Map<Uri, LocalTrack> = emptyMap()
        private set

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /**
     * Demandes de relecture regroupées : pendant des téléchargements en parallèle, Android
     * signale plusieurs changements par fichier ; une seule relecture suffit pour tous.
     */
    private val refreshRequests = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    init {
        scope.launch(Dispatchers.IO) {
            for (unit in refreshRequests) {
                // Une erreur ponctuelle ne doit pas arrêter les relectures suivantes
                runCatching {
                    runCatching { query() }.getOrNull()?.let { raw = it }
                    publish(applyEdits(raw, edits.edits.value))
                }
                _loaded.value = true
                kotlinx.coroutines.delay(REFRESH_GAP_MS)
            }
        }
        scope.launch(Dispatchers.IO) { migrateLegacyFolder() }
        // Infos modifiées dans l'appli : appliquées tout de suite, sans relire les fichiers
        scope.launch { edits.edits.collect { e -> publish(applyEdits(raw, e)) } }
        context.contentResolver.registerContentObserver(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = refresh()
            },
        )
        refresh()
    }

    fun refresh() {
        refreshRequests.trySend(Unit)
    }

    /**
     * Déplace les morceaux de « Musique/Mélo » vers « Musique/MéloDyx » (même fichier,
     * même identifiant : playlists et index restent valides). Ceux qu'Android refuse
     * de déplacer (installation précédente) restent lus depuis l'ancien dossier.
     */
    private fun migrateLegacyFolder() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val resolver = context.contentResolver
        val ids = mutableListOf<Long>()
        runCatching {
            resolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?", arrayOf("$LEGACY_RELATIVE_DIR/%"), null,
            )?.use { c -> while (c.moveToNext()) ids += c.getLong(0) }
        }
        if (ids.isEmpty()) return
        ids.forEach { id ->
            runCatching {
                resolver.update(
                    ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                    ContentValues().apply { put(MediaStore.Audio.Media.RELATIVE_PATH, "$RELATIVE_DIR/") },
                    null, null,
                )
            }
        }
        refresh()
    }

    private fun publish(list: List<LocalTrack>) {
        byUri = list.associateBy { it.uri }
        _tracks.value = list
    }

    private fun applyEdits(list: List<LocalTrack>, e: Map<String, TrackEdit>): List<LocalTrack> {
        if (e.isEmpty()) return list
        return list.map { t ->
            val x = e[t.displayName] ?: return@map t
            t.copy(
                title = x.title ?: t.title,
                artist = x.artist ?: t.artist,
                album = x.album ?: t.album,
                year = x.year ?: t.year,
                edited = true,
            )
        }
    }

    /** Morceau tel qu'il est dans le fichier (pour proposer les valeurs d'origine). */
    fun original(id: Long): LocalTrack? = raw.firstOrNull { it.id == id }

    private fun query(): List<LocalTrack> {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
        ) + (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) arrayOf(MediaStore.Audio.Media.BITRATE) else emptyArray())
        // Nouveau dossier + ancien (« Musique/Mélo ») : rien ne disparaît après le changement de nom
        val (selection, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?" to
                arrayOf("$RELATIVE_DIR/%", "$LEGACY_RELATIVE_DIR/%")
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Audio.Media.DATA} LIKE ? OR ${MediaStore.Audio.Media.DATA} LIKE ?" to
                arrayOf("%/$RELATIVE_DIR/%", "%/$LEGACY_RELATIVE_DIR/%")
        }
        val out = mutableListOf<LocalTrack>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection, selection, args,
            "${MediaStore.Audio.Media.DATE_ADDED} DESC",
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iDate = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val iSize = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iTrack = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val iYear = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val iBitrate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) c.getColumnIndex(MediaStore.Audio.Media.BITRATE) else -1
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val artist = c.getString(iArtist)
                out += LocalTrack(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                    title = fixMojibake(c.getString(iTitle) ?: ""),
                    artist = if (artist == null || artist == MediaStore.UNKNOWN_STRING) "" else fixMojibake(artist),
                    durationMs = c.getLong(iDur),
                    dateAdded = c.getLong(iDate),
                    sizeBytes = c.getLong(iSize),
                    displayName = c.getString(iName) ?: "",
                    album = c.getString(iAlbum)?.takeIf { it != MediaStore.UNKNOWN_STRING && it != APP_DIR && it != LEGACY_DIR }?.let(::fixMojibake) ?: "",
                    // TRACK peut valoir 1003 = disque 1, piste 3
                    trackNumber = c.getInt(iTrack) % 1000,
                    discNumber = c.getInt(iTrack) / 1000,
                    year = c.getInt(iYear).takeIf { it in 1000..9999 } ?: 0,
                    bitrateKbps = if (iBitrate >= 0) c.getInt(iBitrate) / 1000 else 0,
                )
            }
        }
        return out
    }

    /** Copie un fichier audio terminé dans « Musique/Mélo » et renvoie son URI. */
    suspend fun importAudio(source: File, displayName: String, mimeType: String): Uri = withContext(Dispatchers.IO) {
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            importScoped(source, displayName, mimeType)
        } else {
            importLegacy(source, displayName, mimeType)
        }
        refresh()
        normalize(uri)
    }

    private fun importScoped(source: File, displayName: String, mimeType: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "$RELATIVE_DIR/")
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: error("Insertion MediaStore impossible")
        try {
            resolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private suspend fun importLegacy(source: File, displayName: String, mimeType: String): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), APP_DIR)
        dir.mkdirs()
        var target = File(dir, displayName)
        var n = 1
        while (target.exists()) {
            target = File(dir, "${displayName.substringBeforeLast('.')} ($n).${displayName.substringAfterLast('.')}")
            n++
        }
        source.copyTo(target)
        return suspendCancellableCoroutine { cont ->
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType)) { _, uri ->
                cont.resume(uri ?: Uri.fromFile(target))
            }
        }
    }

    /** Supprime un fichier ; lève une SecurityException si Android exige une confirmation. */
    suspend fun delete(track: LocalTrack) = withContext(Dispatchers.IO) {
        context.contentResolver.delete(track.uri, null, null)
        refresh()
    }

    /**
     * Supprime plusieurs fichiers. Renvoie ceux qu'Android n'a pas laissé supprimer
     * sans confirmation (fichiers d'une installation précédente) : l'appelant demande
     * alors la confirmation système en une seule fois.
     */
    suspend fun deleteMany(tracks: List<LocalTrack>): List<LocalTrack> = withContext(Dispatchers.IO) {
        val refused = tracks.filter { t ->
            runCatching { context.contentResolver.delete(t.uri, null, null); false }.getOrElse { it is SecurityException }
        }
        refresh()
        refused
    }

    companion object {
        /** Délai minimal entre deux relectures complètes de la bibliothèque. */
        private const val REFRESH_GAP_MS = 400L
        const val APP_DIR = "MéloDyx"
        /** Dossier de la version précédente (avant le changement de nom) : toujours lu. */
        const val LEGACY_DIR = "Mélo"
        val LEGACY_RELATIVE_DIR = "${Environment.DIRECTORY_MUSIC}/$LEGACY_DIR"

        /**
         * Forme unique d'une adresse MediaStore : Android renvoie « external_primary »
         * à l'insertion mais « external » à la lecture, pour le même fichier.
         */
        fun normalize(uri: Uri): Uri {
            if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return uri
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0 } ?: return uri
            return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        }

        fun normalize(uri: String): String = normalize(Uri.parse(uri)).toString()
        val RELATIVE_DIR = "${Environment.DIRECTORY_MUSIC}/$APP_DIR"
    }
}
