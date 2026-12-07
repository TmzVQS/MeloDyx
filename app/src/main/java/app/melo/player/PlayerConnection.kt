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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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

/** Un élément de la file d'attente. */
data class QueueItem(val index: Int, val mediaId: String, val title: String, val artist: String, val artworkUri: Uri?)

/** Minuterie de sommeil : arrêt à une heure donnée, ou à la fin du morceau en cours. */
sealed interface SleepTimer {
    data object Off : SleepTimer
    data class At(val endsAtMs: Long) : SleepTimer
    data object EndOfTrack : SleepTimer
}

/** Pont entre l'interface et le service de lecture. */
class PlayerConnection(private val context: Context) {

    private companion object {
        const val LISTEN_THRESHOLD_MS = 30_000L
    }

    private val scope = kotlinx.coroutines.MainScope()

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

    private val _queue = MutableStateFlow<List<QueueItem>>(emptyList())
    val queue: StateFlow<List<QueueItem>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _speed = MutableStateFlow(1f)
    /** Vitesse de lecture (1 = normale). */
    val speed: StateFlow<Float> = _speed.asStateFlow()

    /**
     * Écoute réelle du morceau en cours : une écoute est comptée dans l'historique
     * après 30 s (ou la moitié d'un morceau court), une seule fois par lecture.
     */
    private var listenedMs = 0L
    private var listenCounted = false
    /** Change à chaque nouveau titre (y compris un titre répété). */
    private val transitions = MutableStateFlow(0)
    private var listenedId: String? = null
    var onListened: ((NowPlaying) -> Unit)? = null

    private val _sleep = MutableStateFlow<SleepTimer>(SleepTimer.Off)
    val sleepTimer: StateFlow<SleepTimer> = _sleep.asStateFlow()
    private var sleepJob: kotlinx.coroutines.Job? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            sync(player)
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                syncQueue(player)
            }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Nouvelle lecture (y compris le même titre répété) : le compteur repart
            listenedMs = 0L
            listenCounted = false
            transitions.value++
            listenedId = mediaItem?.mediaId
            // « Fin du morceau » : on s'arrête dès que le suivant démarre tout seul
            // (y compris en répétition : le même titre qui recommence compte comme « morceau suivant »)
            if (_sleep.value == SleepTimer.EndOfTrack &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)) {
                controller?.pause()
                controller?.seekTo(0)
                cancelSleepTimer()
            }
        }
        override fun onPlaybackStateChanged(state: Int) {
            // Fin de la file atteinte : la minuterie « fin du morceau » a fait son travail
            if (state == Player.STATE_ENDED && _sleep.value == SleepTimer.EndOfTrack) cancelSleepTimer()
        }
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            _error.value = error.errorCodeName
        }
    }

    /** Connexion en cours (elle arrive un peu plus tard) ; compteur d'écoutes déjà lancé. */
    private var connecting = false
    private var trackerStarted = false

    fun connect() {
        // L'écran et le service de lecture appellent tous deux connect() : une seule connexion et
        // un seul compteur d'écoutes, sinon chaque écoute serait comptée deux fois (historique, récap, Last.fm)
        if (controller != null || connecting) return
        connecting = true
        if (!trackerStarted) { trackerStarted = true; startListenTracker() }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            connecting = false
            runCatching { future.get() }.getOrNull()?.let { c ->
                controller = c
                c.addListener(listener)
                restoreIfEmpty(c)
                sync(c)
                syncQueue(c)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** Au lancement, la dernière file revient dans le mini-lecteur (en pause). */
    private fun restoreIfEmpty(c: MediaController) {
        if (c.mediaItemCount > 0) return
        scope.launch {
            val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.melo.MeloApp.instance.queueStore.load()?.let { s ->
                    val ok = s.items.filter(Items::localExists)
                    if (ok.size == s.items.size) s else if (ok.isEmpty()) null else s.copy(items = ok, index = 0, positionMs = 0)
                }
            } ?: return@launch
            if (c.mediaItemCount > 0) return@launch // une lecture a commencé entre-temps
            c.setMediaItems(saved.items, saved.index, saved.positionMs)
            // Pas de prepare() : rien ne se charge (ni réseau ni notification) avant « Lecture »
        }
    }

    /**
     * Compte une écoute après 30 s réellement écoutées. Pour la batterie, rien ne tourne
     * quand la musique est en pause, ni une fois l'écoute comptée (jusqu'au titre suivant).
     */
    private fun startListenTracker() {
        scope.launch {
            while (true) {
                if (!_isPlaying.value) _isPlaying.first { it }
                val c = controller
                val id = c?.currentMediaItem?.mediaId
                if (c == null || id == null) { kotlinx.coroutines.delay(1000); continue }
                if (id != listenedId) { listenedId = id; listenedMs = 0L; listenCounted = false }
                if (listenCounted) {
                    // Déjà compté : on attend simplement le prochain titre (ou sa répétition)
                    val seen = transitions.value
                    transitions.first { it != seen }
                    continue
                }
                kotlinx.coroutines.delay(1000)
                if (!c.isPlaying || c.currentMediaItem?.mediaId != id) continue
                listenedMs += (1000 * c.playbackParameters.speed).toLong()
                val dur = c.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                if (listenedMs >= minOf(LISTEN_THRESHOLD_MS, dur / 2)) {
                    listenCounted = true
                    _now.value?.takeIf { it.mediaId == id }?.let { n -> onListened?.invoke(n) }
                }
            }
        }
    }

    private fun sync(p: Player) {
        _isPlaying.value = p.isPlaying
        _speed.value = p.playbackParameters.speed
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
                artworkUri = it.mediaMetadata.artworkUri ?: md.artworkUri,
                // Pochette choisie dans MéloDyx (fichier de l'appli) : prioritaire sur celle du morceau
                artworkData = if (it.mediaMetadata.artworkUri?.scheme == "file") null else md.artworkData,
                onlineTrack = with(Items) { it.mediaMetadata.extras?.toTrack() },
            )
        }
    }

    private fun syncQueue(p: Player) {
        _currentIndex.value = p.currentMediaItemIndex
        _queue.value = (0 until p.mediaItemCount).map { i ->
            val it = p.getMediaItemAt(i)
            QueueItem(i, it.mediaId, it.mediaMetadata.title?.toString().orEmpty(),
                it.mediaMetadata.artist?.toString().orEmpty(), it.mediaMetadata.artworkUri)
        }
    }

    fun clearError() { _error.value = null }

    // ---- Lecture mixte : fichier du téléphone si présent, sinon en ligne

    /** Un élément à lire : un fichier local ou un titre en ligne. */
    sealed interface Source {
        data class Local(val track: LocalTrack) : Source
        data class Online(val track: Track) : Source
    }

    private fun itemOf(s: Source): MediaItem = when (s) {
        is Source.Local -> localItem(s.track)
        is Source.Online -> onlineItem(s.track)
    }

    fun playSources(list: List<Source>, start: Int, shuffle: Boolean = false) = setQueue(list.map(::itemOf), start, shuffle)
    fun appendSources(list: List<Source>) = append(list.map(::itemOf))
    fun playNextSources(list: List<Source>) = insertNext(list.map(::itemOf))

    /** Joue un titre juste après le morceau en cours et y passe tout de suite. */
    fun playNowSources(list: List<Source>) {
        val c = controller ?: return
        if (list.isEmpty()) return
        if (c.mediaItemCount == 0) { setQueue(list.map(::itemOf), 0, false); return }
        val at = c.currentMediaItemIndex + 1
        c.addMediaItems(at, list.map(::itemOf))
        c.seekToDefaultPosition(at)
        c.play()
    }

    // ---- File d'attente

    /** Joue juste après le morceau en cours (ou tout de suite si rien ne joue). */
    fun playNextLocal(tracks: List<LocalTrack>) = insertNext(tracks.map(::localItem))
    fun playNextOnline(tracks: List<Track>) = insertNext(tracks.map(::onlineItem))
    fun addToQueueLocal(tracks: List<LocalTrack>) = append(tracks.map(::localItem))
    fun addToQueueOnline(tracks: List<Track>) = append(tracks.map(::onlineItem))

    /**
     * Aléatoire intelligent : glisse des titres aux positions données (index finaux),
     * seulement si la file est toujours celle qu'on a lancée ([firstId], [count]) ;
     * les positions déjà passées sont ignorées. Renvoie le nombre de titres ajoutés.
     */
    fun insertSourcesIfUnchanged(firstId: String, count: Int, inserts: List<Pair<Int, Source>>): Int {
        val c = controller ?: return 0
        if (c.mediaItemCount != count || c.getMediaItemAt(0).mediaId != firstId) return 0
        var added = 0
        inserts.sortedBy { it.first }.forEach { (at, s) ->
            // Les ajouts précédents ont déjà décalé la suite : « at » est l'index final voulu
            if (at > c.currentMediaItemIndex && at <= c.mediaItemCount) {
                c.addMediaItem(at, itemOf(s)); added++
            }
        }
        return added
    }

    private fun insertNext(items: List<MediaItem>) {
        val c = controller ?: return
        if (items.isEmpty()) return
        if (c.mediaItemCount == 0) { setQueue(items, 0, false); return }
        c.addMediaItems(c.currentMediaItemIndex + 1, items)
    }

    private fun append(items: List<MediaItem>) {
        val c = controller ?: return
        if (items.isEmpty()) return
        if (c.mediaItemCount == 0) { setQueue(items, 0, false); return }
        c.addMediaItems(items)
    }

    fun jumpTo(index: Int) {
        controller?.let {
            if (index in 0 until it.mediaItemCount) {
                if (it.playbackState == Player.STATE_IDLE) it.prepare()
                it.seekToDefaultPosition(index); it.play()
            }
        }
    }
    fun removeFromQueue(index: Int) { controller?.let { if (index in 0 until it.mediaItemCount) it.removeMediaItem(index) } }
    fun moveInQueue(from: Int, to: Int) {
        controller?.let { if (from in 0 until it.mediaItemCount && to in 0 until it.mediaItemCount) it.moveMediaItem(from, to) }
    }

    // ---- Minuterie de sommeil

    fun setSleepTimer(minutes: Int) {
        cancelSleepTimer()
        val end = System.currentTimeMillis() + minutes * 60_000L
        _sleep.value = SleepTimer.At(end)
        sleepJob = scope.launch {
            kotlinx.coroutines.delay(minutes * 60_000L)
            controller?.pause()
            _sleep.value = SleepTimer.Off
        }
    }

    fun setSleepAtEndOfTrack() {
        cancelSleepTimer()
        _sleep.value = SleepTimer.EndOfTrack
        PlaybackFlags.stopAtEndOfTrack = true
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        _sleep.value = SleepTimer.Off
        PlaybackFlags.stopAtEndOfTrack = false
    }

    // ---- Commandes ----

    fun playOnline(tracks: List<Track>, start: Int) = setQueue(tracks.map(::onlineItem), start, false)

    fun playLocal(tracks: List<LocalTrack>, start: Int, shuffle: Boolean = false) =
        setQueue(tracks.map(::localItem), start, shuffle)

    private fun setQueue(items: List<MediaItem>, start: Int, shuffle: Boolean) {
        val c = controller ?: return
        _error.value = null
        c.setMediaItems(items, start.coerceIn(0, (items.size - 1).coerceAtLeast(0)), 0L)
        // « Aléatoire » demandé : activé ; sinon le choix de l'utilisateur reste (comme la boucle)
        if (shuffle) c.shuffleModeEnabled = true
        c.prepare()
        c.play()
    }

    fun togglePlay() {
        controller?.let {
            if (it.isPlaying) it.pause()
            else {
                // File restaurée au lancement (pas encore préparée) ou lecture terminée
                if (it.playbackState == Player.STATE_IDLE) it.prepare()
                if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition()
                it.play()
            }
        }
    }

    fun setSpeed(speed: Float) { controller?.setPlaybackSpeed(speed.coerceIn(0.5f, 2f)) }
    fun next() { controller?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.seekToNextMediaItem() } }
    fun previous() { controller?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.seekToPrevious() } }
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

    private fun onlineItem(t: Track): MediaItem = Items.online(t)
    private fun localItem(t: LocalTrack): MediaItem = Items.local(t)
}
