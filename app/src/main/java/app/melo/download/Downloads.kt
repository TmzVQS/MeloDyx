package app.melo.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import app.melo.R
import app.melo.data.AudioFormat
import app.melo.data.LibraryRepo
import app.melo.data.Prefs
import app.melo.data.Track
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

/** File d'attente des téléchargements (Opus, M4A ou MP3). */
class Downloads(
    private val context: Context,
    private val prefs: Prefs,
    private val library: LibraryRepo,
) {
    enum class Status { QUEUED, DOWNLOADING, CONVERTING, DONE, FAILED, CANCELED }

    data class Item(
        val track: Track,
        val status: Status,
        val progress: Float = 0f,
        val error: String? = null,
    ) {
        val isActive get() = status == Status.QUEUED || status == Status.DOWNLOADING || status == Status.CONVERTING
    }

    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    /** Identifiants YouTube déjà téléchargés (pour l'icône ✓ dans la recherche). */
    private val indexPrefs = context.getSharedPreferences("melo_downloaded", Context.MODE_PRIVATE)
    private val _downloaded = MutableStateFlow(indexPrefs.all.keys.toSet())
    val downloadedIds: StateFlow<Set<String>> = _downloaded.asStateFlow()

    fun enqueue(track: Track) {
        var added = false
        _items.update { list ->
            val existing = list.firstOrNull { it.track.id == track.id }
            when {
                existing == null -> { added = true; list + Item(track, Status.QUEUED) }
                existing.isActive -> list
                else -> { added = true; list.map { if (it.track.id == track.id) Item(track, Status.QUEUED) else it } }
            }
        }
        if (added) {
            ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
        }
    }

    fun enqueueAll(tracks: List<Track>) = tracks.forEach(::enqueue)

    fun cancel(id: String) {
        val item = _items.value.firstOrNull { it.track.id == id } ?: return
        when (item.status) {
            Status.QUEUED -> setStatus(id, Status.CANCELED)
            Status.DOWNLOADING, Status.CONVERTING -> YoutubeDL.destroyProcessById(id)
            else -> Unit
        }
    }

    fun retry(id: String) {
        _items.value.firstOrNull { it.track.id == id }?.let { enqueue(it.track) }
    }

    fun clearFinished() = _items.update { list -> list.filter { it.isActive } }

    /** Oublie qu'un morceau a été téléchargé (après suppression du fichier). */
    fun forget(uri: Uri) {
        val key = indexPrefs.all.entries.firstOrNull { it.value == uri.toString() }?.key ?: return
        indexPrefs.edit { remove(key) }
        _downloaded.value = _downloaded.value - key
    }

    /** Supprime de l'index les morceaux dont le fichier n'existe plus. */
    fun pruneIndex(existing: Set<Uri>) {
        val stale = indexPrefs.all.filter { (_, v) -> (v as? String)?.toUri() !in existing }.keys
        if (stale.isEmpty()) return
        indexPrefs.edit { stale.forEach { remove(it) } }
        _downloaded.value = _downloaded.value - stale
    }

    internal fun nextQueued(): Item? = _items.value.firstOrNull { it.status == Status.QUEUED }

    internal fun activeCount(): Int = _items.value.count { it.isActive }

    /** Télécharge, extrait l'audio et range le fichier dans la bibliothèque. */
    internal suspend fun process(item: Item) {
        val track = item.track
        update(track.id) { it.copy(status = Status.DOWNLOADING, progress = 0f, error = null) }
        val work = File(context.cacheDir, "dl/${track.id}")
        try {
            Engine.awaitReady()
            work.deleteRecursively()
            work.mkdirs()

            val format = prefs.format.value
            val request = YoutubeDLRequest(track.url).apply {
                addOption("--no-playlist")
                addOption("-f", format.ytdlpSelector)
                addOption("-x")
                addOption("--audio-format", format.ytdlpAudioFormat)
                // Opus/M4A : simple copie du flux d'origine. MP3 : meilleure qualité VBR.
                if (format == AudioFormat.MP3) addOption("--audio-quality", "0")
                // Tags propres : titre et artiste plutôt que le nom de la chaîne
                addOption("--parse-metadata", "%(track,title)s:%(meta_title)s")
                addOption("--parse-metadata", "%(artist,creator,uploader)s:%(meta_artist)s")
                addCommands(listOf("--replace-in-metadata", "meta_artist", "( - Topic|VEVO)$", ""))
                // On ne garde pas la description de la vidéo dans les tags
                addOption("--parse-metadata", ":(?P<meta_comment>)")
                addOption("--parse-metadata", ":(?P<meta_description>)")
                addOption("--parse-metadata", ":(?P<meta_synopsis>)")
                addOption("--embed-metadata")
                // Pochette intégrée, recadrée au carré comme une pochette d'album
                addOption("--embed-thumbnail")
                addOption("--convert-thumbnails", "jpg")
                addOption(
                    "--ppa",
                    "ThumbnailsConvertor+FFmpeg_o:-c:v mjpeg -qmin 1 -qscale:v 1 " +
                        "-vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"",
                )
                addOption("--no-mtime")
                addOption("-o", File(work, "audio.%(ext)s").absolutePath)
            }

            withContext(Dispatchers.IO) {
                YoutubeDL.execute(request, track.id) { progress, _, line ->
                    val converting = CONVERT_MARKERS.any { line.contains(it) }
                    update(track.id) {
                        it.copy(
                            status = if (converting) Status.CONVERTING else Status.DOWNLOADING,
                            progress = if (converting) 1f else (progress / 100f).coerceIn(0f, 1f),
                        )
                    }
                }
            }

            val output = work.listFiles()?.firstOrNull { it.extension.equals(format.extension, true) }
                ?: error(context.getString(R.string.err_no_output))
            update(track.id) { it.copy(status = Status.CONVERTING, progress = 1f) }
            val uri = library.importAudio(output, track.fileName(format.extension), format.mimeType)
            indexPrefs.edit { putString(track.id, uri.toString()) }
            _downloaded.value = _downloaded.value + track.id
            update(track.id) { it.copy(status = Status.DONE, progress = 1f) }
        } catch (_: YoutubeDL.CanceledException) {
            setStatus(track.id, Status.CANCELED)
        } catch (t: Throwable) {
            update(track.id) { it.copy(status = Status.FAILED, error = friendlyError(t)) }
        } finally {
            work.deleteRecursively()
        }
    }

    private fun friendlyError(t: Throwable): String {
        val raw = t.message.orEmpty()
        return when {
            raw.contains("Sign in to confirm", true) || raw.contains("not a bot", true) ->
                context.getString(R.string.err_bot)
            raw.contains("Unable to resolve host", true) || raw.contains("Network is unreachable", true) ||
                raw.contains("Failed to resolve", true) -> context.getString(R.string.err_network)
            raw.contains("Video unavailable", true) || raw.contains("Private video", true) ->
                context.getString(R.string.err_unavailable)
            raw.contains("age", true) && raw.contains("confirm", true) -> context.getString(R.string.err_age)
            else -> raw.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("ERROR") }
                ?.removePrefix("ERROR:")?.trim()?.take(200)
                ?: raw.lineSequence().lastOrNull { it.isNotBlank() }?.take(200)
                ?: context.getString(R.string.err_unknown)
        }
    }

    private fun setStatus(id: String, status: Status) = update(id) { it.copy(status = status) }

    private fun update(id: String, f: (Item) -> Item) =
        _items.update { list -> list.map { if (it.track.id == id) f(it) else it } }

    private companion object {
        val CONVERT_MARKERS = listOf("[ExtractAudio]", "[Metadata]", "[EmbedThumbnail]", "[ThumbnailsConvertor]")
    }
}
