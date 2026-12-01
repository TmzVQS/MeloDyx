package app.melo.player

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.core.net.toUri
import app.melo.MainActivity
import app.melo.data.YouTubeRepo
import app.melo.net.Endpoints
import app.melo.net.Http
import app.melo.net.UserAgents
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger

/** Lecture en arrière-plan, notification et écran verrouillé (Media3). */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var dataSources: DefaultDataSource.Factory
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
    private val scope = kotlinx.coroutines.MainScope()
    private var crossfade: Crossfade? = null

    /** Un lecteur configuré à l'identique (le fondu enchaîné en utilise deux à la fois). */
    private fun buildPlayer(handleAudioFocus: Boolean): ExoPlayer = ExoPlayer.Builder(this)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources))
        .setAudioAttributes(audioAttributes, handleAudioFocus)
        .setHandleAudioBecomingNoisy(true) // pause quand on débranche le casque
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    /** Signale la session audio aux égaliseurs du système. */
    private fun announceAudioSession(id: Int) {
        audioSessionId = id
        sendBroadcast(Intent(android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, id)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
        })
    }

    override fun onCreate() {
        super.onCreate()
        dataSources = DefaultDataSource.Factory(this, youtubeAwareHttp())
        val player = buildPlayer(handleAudioFocus = true)
        announceAudioSession(player.audioSessionId)

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                // Les MediaItem perdent leur URI en passant par la session :
                // on la restaure depuis requestMetadata.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                    mediaItems.map { item ->
                        if (item.localConfiguration != null) item
                        else item.buildUpon().setUri(item.requestMetadata.mediaUri).build()
                    }.toMutableList()
                )
            })
            .build()

        crossfade = Crossfade(
            scope = scope,
            durationMs = { app.melo.MeloApp.instance.prefs.crossfadeSec.value * 1000L },
            blocked = { PlaybackFlags.stopAtEndOfTrack },
            current = { session?.player as? ExoPlayer },
            newPlayer = { buildPlayer(handleAudioFocus = false) },
            swap = ::swapTo,
        ).also { it.start() }
    }

    /**
     * Fin du fondu : le lecteur entrant devient celui de la session (notification,
     * écran verrouillé, interface), l'ancien est libéré.
     */
    private fun swapTo(incoming: ExoPlayer) {
        val s = session ?: return
        val old = s.player as ExoPlayer
        old.setAudioAttributes(audioAttributes, false)
        s.player = incoming
        incoming.setAudioAttributes(audioAttributes, true)
        incoming.volume = 1f
        old.stop()
        old.release()
        announceAudioSession(incoming.audioSessionId)
    }

    /**
     * Requêtes des flux comme le fait NewPipe : POST, paramètre `rn`, en-têtes
     * Origin/Referer pour le client web, agent utilisateur générique.
     */
    private fun youtubeAwareHttp(): ResolvingDataSource.Factory {
        val http = OkHttpDataSource.Factory(Http.client).setUserAgent(UserAgents.DESKTOP_FIREFOX)
        val requestNumber = AtomicInteger(0)
        return ResolvingDataSource.Factory(http) { original ->
            // melo://yt/<id> : flux résolu au dernier moment (et renouvelé s'il a expiré)
            val spec = if (original.uri.scheme == OnlineUri.SCHEME) {
                val id = OnlineUri.idOf(original.uri) ?: return@Factory original
                val streamUrl = runBlocking { YouTubeRepo.audioStreamUrlForId(id) }
                original.withUri(streamUrl.toUri())
            } else {
                original
            }
            val uri = spec.uri
            val isStream = uri.host?.endsWith(Endpoints.STREAM_HOST_SUFFIX) == true &&
                uri.path?.startsWith(Endpoints.STREAM_PATH_PREFIX) == true
            if (!isStream) return@Factory spec

            val headers = spec.httpRequestHeaders.toMutableMap()
            val url = uri.toString()
            if (YoutubeParsingHelper.isWebStreamingUrl(url)) {
                headers["Origin"] = Endpoints.YOUTUBE_ORIGIN
                headers["Referer"] = Endpoints.YOUTUBE_ORIGIN + "/"
                headers["Sec-Fetch-Dest"] = "empty"
                headers["Sec-Fetch-Mode"] = "cors"
                headers["Sec-Fetch-Site"] = "cross-site"
            }
            if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
                headers["User-Agent"] = YoutubeParsingHelper.getVisionOsUserAgent(null)
            }
            spec.buildUpon()
                .setUri(uri.buildUpon().appendQueryParameter("rn", requestNumber.incrementAndGet().toString()).build())
                .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                .setHttpBody(byteArrayOf(0x78, 0))
                .setHttpRequestHeaders(headers)
                .build()
        }
    }

    companion object {
        /** Session audio du lecteur, pour ouvrir l'égaliseur du téléphone. */
        @Volatile var audioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
            private set
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        sendBroadcast(Intent(android.media.audiofx.AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, packageName)
        })
        crossfade?.cancel()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
