package app.melo.player

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import app.melo.MainActivity
import app.melo.MeloApp
import app.melo.R
import app.melo.data.SearchMode
import app.melo.data.YouTubeRepo
import app.melo.net.Endpoints
import app.melo.net.Http
import app.melo.net.UserAgents
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lecture en arrière-plan, notification, écran verrouillé, widget, casque et
 * Android Auto (Media3). La file d'attente est gardée pour reprendre plus tard.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private lateinit var dataSources: DefaultDataSource.Factory
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
    private val scope = kotlinx.coroutines.MainScope()
    private var crossfade: Crossfade? = null
    private val app get() = MeloApp.instance
    private var positionSaver: Job? = null

    // ---------------------------------------------------------------- Diffusion (Google Cast)

    /** Lecteur du Chromecast (null si les services Google ne sont pas disponibles). */
    private var remote: androidx.media3.cast.RemoteCastPlayer? = null
    /** Lecteur du téléphone, mis de côté pendant la diffusion. */
    private var parkedLocal: ExoPlayer? = null
    private var castServer: CastServer? = null
    private val casting: Boolean get() = remote != null && session?.player === remote

    private fun setupCast() {
        remote = runCatching {
            androidx.media3.cast.RemoteCastPlayer.Builder(this).build().also { r ->
                r.setSessionAvailabilityListener(object : androidx.media3.cast.SessionAvailabilityListener {
                    override fun onCastSessionAvailable() = switchToCast()
                    override fun onCastSessionUnavailable() = switchToLocal()
                })
            }
        }.getOrNull()
        // Service redémarré pendant une diffusion déjà en cours : on la reprend tout de suite
        if (remote?.isCastSessionAvailable == true) switchToCast()
    }

    /** Connexion à un Chromecast : la file et la position passent sur lui. */
    private fun switchToCast() {
        val s = session ?: return
        val r = remote ?: return
        val local = s.player as? ExoPlayer ?: return
        crossfade?.cancel()
        val server = castServer ?: CastServer(this).also { castServer = it }
        if (!server.start()) {
            android.widget.Toast.makeText(this, getString(R.string.cast_no_network), android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val items = (0 until local.mediaItemCount).map { local.getMediaItemAt(it) }
        val converted = items.map { CastMedia.toCast(it, server) }
        val index = local.currentMediaItemIndex
        // Index recalculé si un élément n'a pas pu être converti
        val castIndex = converted.take(index.coerceAtLeast(0)).count { it != null }
        val castItems = converted.filterNotNull()
        val position = if (converted.getOrNull(index) != null) local.currentPosition else 0L
        val play = local.playWhenReady
        local.removeListener(sessionListener)
        local.pause()
        parkedLocal = local
        r.repeatMode = local.repeatMode
        r.shuffleModeEnabled = local.shuffleModeEnabled
        if (castItems.isNotEmpty()) {
            r.setMediaItems(castItems, castIndex.coerceAtMost(castItems.lastIndex), position)
            r.playWhenReady = play
            r.prepare()
        }
        r.addListener(sessionListener)
        s.player = r
        updateCrossfadeWatch()
        PlayerWidget.update(this, r)
    }

    /** Fin de la diffusion : la file revient sur le téléphone, en pause, à la même position. */
    private fun switchToLocal() {
        val s = session ?: return
        val r = remote ?: return
        val local = parkedLocal ?: return
        if (s.player !== r) return
        val items = (0 until r.mediaItemCount).map { r.getMediaItemAt(it) }
        val back = items.map { CastMedia.fromCast(it) }
        val index = r.currentMediaItemIndex
        val backIndex = back.take(index.coerceAtLeast(0)).count { it != null }
        val backItems = back.filterNotNull()
        val position = if (back.getOrNull(index) != null) r.currentPosition else 0L
        r.removeListener(sessionListener)
        runCatching { r.stop(); r.clearMediaItems() }
        if (backItems.isNotEmpty()) {
            local.setMediaItems(backItems, backIndex.coerceAtMost(backItems.lastIndex), position)
            local.prepare()
        }
        local.playWhenReady = false
        local.addListener(sessionListener)
        s.player = local
        parkedLocal = null
        castServer?.stop()
        applyVolume()
        updateWakeMode(local)
        saveQueue(local)
        updateCrossfadeWatch()
        PlayerWidget.update(this, local)
    }

    /** Pendant la diffusion, les titres ajoutés à la file sont convertis pour le Chromecast. */
    private fun forCurrentPlayer(items: List<MediaItem>): List<MediaItem> {
        val server = castServer
        if (!casting || server == null) return items
        return items.mapNotNull { CastMedia.toCast(it, server) }
    }

    /** Flux refusé (403, expiré…) : adresse oubliée avant chaque nouvel essai, sinon la même échouerait encore. */
    private val refusedStreams = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val uri = info.loadEventInfo.dataSpec.uri
            if (info.exception is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException && uri.scheme == OnlineUri.SCHEME) {
                OnlineUri.idOf(uri)?.let(YouTubeRepo::forgetStream)
            }
            return super.getRetryDelayMsFor(info)
        }
    }

    /** Un lecteur configuré à l'identique (le fondu enchaîné en utilise deux à la fois). */
    private fun buildPlayer(handleAudioFocus: Boolean): ExoPlayer = ExoPlayer.Builder(this)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources).setLoadErrorHandlingPolicy(refusedStreams))
        .setAudioAttributes(audioAttributes, handleAudioFocus)
        .setHandleAudioBecomingNoisy(true) // pause quand on débranche le casque
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        // Session audio commune : l'égaliseur intégré s'applique à tous les lecteurs, fondu compris
        .also { p -> app.audioFx.sessionId.takeIf { it > 0 }?.let(p::setAudioSessionId) }
        .also(::updateOffload)
        // Boucle et aléatoire comme à la dernière fermeture
        .also { p -> p.repeatMode = app.queueStore.repeatMode; p.shuffleModeEnabled = app.queueStore.shuffle }

    /**
     * Décodage confié à la puce audio du téléphone : le processeur dort presque tout le morceau (écran éteint).
     * Impossible avec ce que l'appli fait elle-même sur le son : fondu enchaîné, égaliseur, vitesse modifiée.
     * Titre en ligne non plus : la puce attend plusieurs secondes de musique avant de commencer.
     * Format ou casque non pris en charge : ExoPlayer décode comme avant.
     */
    private fun updateOffload(p: ExoPlayer) {
        val prefs = app.prefs
        val ok = !speedChanging && !isOnline(p) && prefs.crossfadeSec.value == 0 && !prefs.eqEnabled.value && p.playbackParameters.speed == 1f
        val mode = if (ok) AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED else AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        if (p.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode == mode) return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(AudioOffloadPreferences.Builder().setAudioOffloadMode(mode).setIsGaplessSupportRequired(true).build())
            .build()
    }

    /** Un changement de vitesse arrive : la puce audio le refuserait (retour à 1×), on lui retire donc le morceau avant. */
    private var speedChanging = false
    private var speedJob: Job? = null
    private fun beforeSpeedChange() {
        speedChanging = true
        (session?.player as? ExoPlayer)?.let(::updateOffload)
        speedJob?.cancel()
        speedJob = scope.launch {
            delay(1500)
            speedChanging = false
            (session?.player as? ExoPlayer)?.let(::updateOffload) // rendu à la puce si la vitesse est normale
        }
    }

    /** Signale la session audio aux égaliseurs du système. */
    private fun announceAudioSession(id: Int) {
        audioSessionId = id
        sendBroadcast(Intent(android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, id)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
        })
    }

    // ---------------------------------------------------------------- Égaliseur de volume

    /** Volume du morceau en cours d'un lecteur (1 = inchangé). */
    private fun baseVolume(p: Player): Float {
        if (!app.prefs.normalizeVolume.value) return 1f
        val id = p.currentMediaItem?.mediaId?.removePrefix("local:")?.toLongOrNull() ?: return 1f
        val t = app.library.tracks.value.firstOrNull { it.id == id } ?: return 1f
        return app.loudness.volumeFor(t)
    }

    private fun applyVolume() {
        val p = session?.player as? ExoPlayer ?: return
        if (crossfadeRunning()) return // le fondu règle lui-même les volumes
        p.volume = baseVolume(p)
    }

    private fun crossfadeRunning() = crossfade?.running == true

    /** Le fondu ne surveille la fin du morceau que pendant la lecture, s'il est activé (batterie). */
    private fun updateCrossfadeWatch() {
        val p = session?.player ?: return
        crossfade?.setWatching(p.isPlaying && !casting && app.prefs.crossfadeSec.value > 0)
    }

    private fun isOnline(p: Player) = p.currentMediaItem?.mediaId?.startsWith("yt:") == true

    /**
     * Fichier du téléphone : pas besoin de garder le Wi-Fi éveillé (seulement le processeur).
     * Titre en ligne : Wi-Fi gardé éveillé pour ne pas couper l'écoute écran éteint.
     */
    private fun updateWakeMode(p: Player) {
        val exo = p as? ExoPlayer ?: return
        exo.setWakeMode(if (isOnline(p)) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
    }

    /** Suit le lecteur de la session : volume, file sauvegardée, widget. */
    private val sessionListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) applyVolume()
            if (events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) (player as? ExoPlayer)?.let(::updateOffload)
            if (events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) app.queueStore.repeatMode = player.repeatMode
            if (events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) app.queueStore.shuffle = player.shuffleModeEnabled
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) saveQueue(player)
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                savePosition(player)
                if (player.isPlaying) startPositionSaver() else positionSaver?.cancel()
                updateCrossfadeWatch()
            }
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                updateWakeMode(player)
                (player as? ExoPlayer)?.let(::updateOffload)
            }
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                PlayerWidget.update(this@PlaybackService, player)
            }
        }
    }

    private fun saveQueue(p: Player) {
        // Pendant la diffusion, on garde les éléments d'origine (pas les adresses du serveur local)
        val items = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }.let { list ->
            if (casting) list.mapNotNull { CastMedia.fromCast(it) } else list
        }
        if (items.isEmpty()) return
        val index = p.currentMediaItemIndex
        val pos = p.currentPosition
        scope.launch(Dispatchers.IO) { app.queueStore.save(items, index, pos) }
    }

    private fun savePosition(p: Player) {
        if (p.mediaItemCount == 0) return
        val index = p.currentMediaItemIndex
        val pos = p.currentPosition
        scope.launch(Dispatchers.IO) { app.queueStore.savePosition(index, pos) }
    }

    private fun startPositionSaver() {
        positionSaver?.cancel()
        positionSaver = scope.launch {
            while (isActive) {
                delay(15_000)
                session?.player?.let(::savePosition)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        dataSources = DefaultDataSource.Factory(this, youtubeAwareHttp())
        val player = buildPlayer(handleAudioFocus = true)
        player.addListener(sessionListener)
        announceAudioSession(player.audioSessionId)

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(open)
            .build()

        crossfade = Crossfade(
            scope = scope,
            durationMs = { app.prefs.crossfadeSec.value * 1000L },
            blocked = { PlaybackFlags.stopAtEndOfTrack },
            current = { session?.player as? ExoPlayer },
            newPlayer = { buildPlayer(handleAudioFocus = false) },
            swap = ::swapTo,
            baseVolume = ::baseVolume,
        )
        // Réglage du fondu changé : on (ré)active ou coupe la surveillance
        scope.launch { app.prefs.crossfadeSec.collect { updateCrossfadeWatch() } }
        scope.launch {
            combine(app.prefs.crossfadeSec, app.prefs.eqEnabled) { _, _ -> }.collect { (session?.player as? ExoPlayer ?: parkedLocal)?.let(::updateOffload) }
        }

        // L'historique d'écoute suit la lecture même quand l'appli est fermée (widget, voiture)
        app.player.connect()

        // Réglage changé, ou mesure du morceau en cours terminée : volume à jour
        scope.launch {
            combine(app.prefs.normalizeVolume, app.loudness.values) { _, _ -> }.collect { applyVolume() }
        }
        PlayerWidget.update(this, player)
        setupCast()
    }

    /**
     * Fin du fondu : le lecteur entrant devient celui de la session (notification,
     * écran verrouillé, interface), l'ancien est libéré.
     */
    private fun swapTo(incoming: ExoPlayer) {
        val s = session ?: return
        val old = s.player as ExoPlayer
        old.removeListener(sessionListener)
        old.setAudioAttributes(audioAttributes, false)
        s.player = incoming
        incoming.setAudioAttributes(audioAttributes, true)
        incoming.addListener(sessionListener)
        incoming.volume = baseVolume(incoming)
        updateWakeMode(incoming)
        old.stop()
        old.release()
        announceAudioSession(incoming.audioSessionId)
        saveQueue(incoming)
        PlayerWidget.update(this, incoming)
        updateCrossfadeWatch()
    }

    // ---------------------------------------------------------------- Session, bibliothèque, Android Auto

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int {
            if (playerCommand == Player.COMMAND_SET_SPEED_AND_PITCH) beforeSpeedChange()
            return super.onPlayerCommandRequest(session, controller, playerCommand)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(LibraryBrowser.root(), params))

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val all = runCatching { LibraryBrowser.children(parentId) }.getOrDefault(emptyList())
            val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
            val to = (from.toLong() + pageSize).coerceAtMost(all.size.toLong()).toInt()
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = LibraryBrowser.itemFor(mediaId)
            return Futures.immediateFuture(
                if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            )
        }

        override fun onSearch(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val count = LibraryBrowser.search(query).size
            session.notifySearchResultChanged(browser, query, count, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val all = LibraryBrowser.searchResults(query)
            val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
            val to = (from.toLong() + pageSize).coerceAtMost(all.size.toLong()).toInt()
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params))
        }

        /**
         * Éléments venant de l'interface (adresse déjà connue), d'Android Auto ou d'une
         * autre appli (identifiant seulement) : on retrouve l'adresse à jouer.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            forCurrentPlayer(mediaItems.flatMap { item -> resolve(item) }).toMutableList()
        )

        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
            startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = setItems(mediaItems, startIndex, startPositionMs)
            if (!casting) return result
            // Diffusion en cours : les éléments sont convertis pour le Chromecast
            return Futures.transform(result, { r ->
                val converted = r.mediaItems.map { item -> castServer?.let { CastMedia.toCast(item, it) } }
                val items = converted.filterNotNull()
                val index = converted.take(r.startIndex.coerceAtLeast(0)).count { it != null }
                MediaSession.MediaItemsWithStartPosition(items, if (items.isEmpty()) 0 else index.coerceAtMost(items.lastIndex),
                    if (converted.getOrNull(r.startIndex) != null) r.startPositionMs else C.TIME_UNSET)
            }, com.google.common.util.concurrent.MoreExecutors.directExecutor())
        }

        private fun setItems(
            mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            // Un seul élément parcouru dans la voiture : on joue tout son dossier à partir de lui
            if (mediaItems.size == 1) {
                val only = mediaItems[0]
                LibraryBrowser.expand(only.mediaId)?.let { (list, index) ->
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                        list.map(LibraryBrowser::itemFor), index, C.TIME_UNSET))
                }
                LibraryBrowser.playFolder(only.mediaId)?.let { list ->
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                        list.map(LibraryBrowser::itemFor), 0, C.TIME_UNSET))
                }
                // Recherche vocale (« Mets Queen sur MéloDyx »)
                val query = only.requestMetadata.searchQuery
                if (only.localConfiguration == null && only.requestMetadata.mediaUri == null && !query.isNullOrBlank()) {
                    return voiceSearch(query)
                }
            }
            val resolved = mediaItems.flatMap { resolve(it) }
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                resolved, if (resolved.size == mediaItems.size) startIndex else 0,
                if (resolved.size == mediaItems.size) startPositionMs else C.TIME_UNSET))
        }

        /** Reprise après un redémarrage (casque, widget, voiture) : la dernière file. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch(Dispatchers.IO) {
                val saved = app.queueStore.load()
                val items = saved?.items?.filter(Items::localExists).orEmpty()
                if (saved == null || items.isEmpty()) {
                    future.setException(UnsupportedOperationException("Rien à reprendre"))
                } else {
                    val same = items.size == saved.items.size
                    future.set(MediaSession.MediaItemsWithStartPosition(items,
                        if (same) saved.index else 0, if (same) saved.positionMs else 0L))
                }
            }
            return future
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = onPlaybackResumption(mediaSession, controller)
    }

    private fun resolve(item: MediaItem): List<MediaItem> {
        if (item.localConfiguration != null) return listOf(item)
        // Les MediaItem perdent leur URI en passant par la session : on la restaure
        item.requestMetadata.mediaUri?.let { return listOf(item.buildUpon().setUri(it).build()) }
        LibraryBrowser.itemFor(item.mediaId)?.let { return listOf(it) }
        LibraryBrowser.expand(item.mediaId)?.let { (list, index) -> return listOf(LibraryBrowser.itemFor(list[index])) }
        LibraryBrowser.playFolder(item.mediaId)?.let { list -> return list.map(LibraryBrowser::itemFor) }
        return emptyList()
    }

    /** Recherche vocale : d'abord le téléphone, sinon YouTube Music (avec Internet). */
    private fun voiceSearch(query: String): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val local = LibraryBrowser.search(query)
        if (local.isNotEmpty()) {
            future.set(MediaSession.MediaItemsWithStartPosition(local.map(LibraryBrowser::itemFor), 0, C.TIME_UNSET))
            return future
        }
        scope.launch(Dispatchers.IO) {
            val online = runCatching { YouTubeRepo.search(query, SearchMode.MUSIC).tracks }.getOrDefault(emptyList())
            if (online.isEmpty()) future.setException(IllegalStateException("Aucun résultat"))
            else future.set(MediaSession.MediaItemsWithStartPosition(online.take(1).map(Items::online), 0, C.TIME_UNSET))
        }
        return future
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        // Écriture directe : la portée des tâches est arrêtée juste après
        session?.player?.let { p ->
            val items = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }
                .let { list -> if (casting) list.mapNotNull { CastMedia.fromCast(it) } else list }
            runCatching { app.queueStore.save(items, p.currentMediaItemIndex, p.currentPosition) }
        }
        // Diffusion : lecteur du téléphone mis de côté, lecteur distant et serveur local libérés
        parkedLocal?.let { runCatching { it.release() } }
        parkedLocal = null
        val r = remote
        remote = null
        if (r != null && session?.player !== r) runCatching { r.release() }
        castServer?.stop()
        sendBroadcast(Intent(android.media.audiofx.AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, packageName)
        })
        crossfade?.cancel()
        positionSaver?.cancel()
        scope.cancel()
        session?.run {
            player.removeListener(sessionListener)
            player.release()
            release()
        }
        session = null
        PlayerWidget.showStopped(this)
        super.onDestroy()
    }
}
