package app.melo.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Drapeaux partagés entre l'interface et le service (même processus). */
object PlaybackFlags {
    /** Minuterie « fin du morceau » active : pas de fondu, on veut un arrêt net. */
    @Volatile var stopAtEndOfTrack: Boolean = false
}

/**
 * Fondu enchaîné : quelques secondes avant la fin d'un morceau, un second lecteur
 * démarre le suivant en montant le volume pendant que le premier baisse
 * (courbes à puissance constante, pour ne pas creuser le volume au milieu).
 * À la fin, le second remplace le premier dans la session.
 *
 * Pas de fondu : en répétition d'un titre, sans morceau suivant, sur un titre trop
 * court, avec la minuterie « fin du morceau », ou si l'utilisateur agit pendant le
 * fondu (pause, saut, déplacement) : dans ce cas on annule proprement.
 */
class Crossfade(
    private val scope: CoroutineScope,
    private val durationMs: () -> Long,
    private val blocked: () -> Boolean,
    private val current: () -> ExoPlayer?,
    private val newPlayer: () -> ExoPlayer,
    private val swap: (ExoPlayer) -> Unit,
    /** Volume normal du morceau en cours d'un lecteur (égaliseur de volume). */
    private val baseVolume: (ExoPlayer) -> Float = { 1f },
) {
    /** Un fondu est en cours (les volumes sont gérés ici). */
    val running: Boolean get() = incoming != null

    private var watcher: Job? = null
    private var fade: Job? = null
    private var incoming: ExoPlayer? = null
    private var outgoing: ExoPlayer? = null

    /** Annule le fondu si l'utilisateur intervient sur le morceau sortant. */
    private val interruptListener = object : Player.Listener {
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SKIP) abort()
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) abort()
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Le sortant est arrivé au bout avant la fin du fondu : on bascule tout de suite
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) finish() else abort()
        }
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            // File modifiée pendant le fondu (ajout, retrait) : le second lecteur n'est plus à jour
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) abort()
        }
    }

    fun start() {
        watcher = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                runCatching { tick() }
            }
        }
    }

    fun cancel() {
        abort()
        watcher?.cancel()
    }

    private fun tick() {
        val p = current() ?: return
        if (incoming != null) return
        val ms = durationMs()
        if (ms <= 0 || blocked()) return
        if (!p.isPlaying || p.repeatMode == Player.REPEAT_MODE_ONE || !p.hasNextMediaItem()) return
        val duration = p.duration
        if (duration == C.TIME_UNSET || duration < ms * 2 + MIN_EXTRA_MS) return
        val remaining = duration - p.currentPosition
        // On prépare le suivant un peu avant (le temps de charger un flux en ligne)
        if (remaining <= ms + PRELOAD_MS) begin(p, ms)
    }

    private fun begin(p: ExoPlayer, ms: Long) {
        val next = newPlayer()
        val items = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }
        next.setMediaItems(items, p.nextMediaItemIndex, 0L)
        next.shuffleModeEnabled = p.shuffleModeEnabled
        next.repeatMode = p.repeatMode
        next.playbackParameters = p.playbackParameters
        next.volume = 0f
        next.playWhenReady = false
        next.prepare()
        incoming = next
        outgoing = p
        p.addListener(interruptListener)

        fade = scope.launch {
            // Attente du bon moment (le préchargement a commencé un peu avant)
            while (isActive && p.duration - p.currentPosition > ms) delay(TICK_MS / 2)
            next.play()
            val startedAt = System.currentTimeMillis()
            val outBase = baseVolume(p)
            val inBase = baseVolume(next)
            while (isActive) {
                val t = ((System.currentTimeMillis() - startedAt).toFloat() / ms).coerceIn(0f, 1f)
                p.volume = cos(t * PI / 2).toFloat() * outBase
                next.volume = sin(t * PI / 2).toFloat() * inBase
                if (t >= 1f) break
                delay(STEP_MS)
            }
            finish()
        }
    }

    /** Bascule vers le lecteur entrant (fin normale du fondu). */
    private fun finish() {
        val next = incoming ?: return
        val old = outgoing
        old?.removeListener(interruptListener)
        fade?.cancel()
        fade = null
        incoming = null
        outgoing = null
        next.volume = baseVolume(next)
        swap(next)
    }

    /** Annule le fondu : le morceau sortant reprend son volume normal. */
    private fun abort() {
        val next = incoming ?: return
        fade?.cancel()
        fade = null
        outgoing?.let { it.removeListener(interruptListener); it.volume = baseVolume(it) }
        incoming = null
        outgoing = null
        next.stop()
        next.release()
    }

    private companion object {
        const val TICK_MS = 250L
        const val STEP_MS = 40L
        const val PRELOAD_MS = 4_000L
        const val MIN_EXTRA_MS = 10_000L
    }
}
