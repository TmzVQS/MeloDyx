package app.melo.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.melo.data.LocalTrack
import app.melo.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Adresse interne d'un morceau en ligne, résolue par le lecteur. */
object OnlineUri {
    const val SCHEME = "melo"
    fun of(id: String): Uri = "$SCHEME://yt/$id".toUri()
    fun idOf(uri: Uri): String? = uri.lastPathSegment?.takeIf { uri.host == "yt" }
}

data class NowPlaying(
    val mediaId: String,
    val title: String,
    val artist: String,
    val artworkUri: Uri?,
    val artworkData: ByteArray?,
    /** Non nul si le morceau est lu en ligne (pas encore téléchargé). */
    val onlineTrack: Track?,
)

/** Pont entre l'interface et le service de lecture. */
class PlayerConnection(private val context: Context) {

    private var controller: MediaController? = null

    private val _now = MutableStateFlow<NowPlaying?>(null)
    val now: StateFlow<NowPlaying?> = _now.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _shuffle = MutableStateFlow(false)
    val shuffle: StateFlow<Boolean> = _shuffle.asStateFlow()

    private val _repeat = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeat: StateFlow<Int> = _repeat.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sync(player)
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            _error.value = error.errorCodeName
        }
    }

    fun connect() {
        if (controller != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            runCatching { future.get() }.getOrNull()?.let { c ->
                controller = c
                c.addListener(listener)
                sync(c)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun sync(p: Player) {
        _isPlaying.value = p.isPlaying
        _isBuffering.value = p.playbackState == Player.STATE_BUFFERING
        _shuffle.value = p.shuffleModeEnabled
        _repeat.value = p.repeatMode
        val item = p.currentMediaItem
        _now.value = item?.let {
            val md = p.mediaMetadata
            NowPlaying(
                mediaId = it.mediaId,
                title = md.title?.toString() ?: it.mediaMetadata.title?.toString().orEmpty(),
                artist = md.artist?.toString() ?: it.mediaMetadata.artist?.toString().orEmpty(),
                artworkUri = md.artworkUri ?: it.mediaMetadata.artworkUri,
                artworkData = md.artworkData,
                onlineTrack = it.mediaMetadata.extras?.toTrack(),
            )
        }
    }

    fun clearError() { _error.value = null }

    // ---- Commandes ----

    fun playOnline(tracks: List<Track>, start: Int) = setQueue(tracks.map(::onlineItem), start, false)

    fun playLocal(tracks: List<LocalTrack>, start: Int, shuffle: Boolean = false) =
        setQueue(tracks.map(::localItem), start, shuffle)

    private fun setQueue(items: List<MediaItem>, start: Int, shuffle: Boolean) {
        val c = controller ?: return
        _error.value = null
        c.setMediaItems(items, start.coerceIn(0, (items.size - 1).coerceAtLeast(0)), 0L)
        c.shuffleModeEnabled = shuffle
        c.prepare()
        c.play()
    }

    fun togglePlay() { controller?.let { if (it.isPlaying) it.pause() else it.play() } }
    fun next() { controller?.seekToNextMediaItem() }
    fun previous() { controller?.seekToPrevious() }
    fun seekTo(ms: Long) { controller?.seekTo(ms) }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    fun position(): Long = controller?.currentPosition ?: 0L
    fun duration(): Long = controller?.duration?.takeIf { it > 0 } ?: 0L

    // ---- Construction des MediaItem ----

    private fun onlineItem(t: Track): MediaItem {
        val uri = OnlineUri.of(t.id)
        return MediaItem.Builder()
            .setMediaId("yt:${t.id}")
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setArtworkUri(t.thumbnailUrl?.toUri())
                    .setExtras(t.toBundle())
                    .build()
            )
            .build()
    }

    private fun localItem(t: LocalTrack): MediaItem = MediaItem.Builder()
        .setMediaId("local:${t.id}")
        .setUri(t.uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(t.uri).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).build())
        .build()

    private fun Track.toBundle() = Bundle().apply {
        putString("id", id); putString("url", url); putString("title", title)
        putString("artist", artist); putLong("dur", durationSec); putString("thumb", thumbnailUrl)
    }

    private fun Bundle.toTrack(): Track? {
        val id = getString("id") ?: return null
        return Track(id, getString("url").orEmpty(), getString("title").orEmpty(),
            getString("artist").orEmpty(), getLong("dur"), getString("thumb"))
    }
}
