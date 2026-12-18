package app.melo

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.content.edit
import androidx.core.content.getSystemService
import app.melo.account.Account
import app.melo.data.LibraryRepo
import app.melo.data.LocalPlaylists
import app.melo.data.LyricsRepo
import app.melo.data.PlaylistCovers
import app.melo.data.Prefs
import app.melo.data.LoudnessStore
import app.melo.data.PlayHistory
import app.melo.data.PlaylistEntry
import app.melo.data.PlaylistImport
import app.melo.data.TrackEdits
import app.melo.download.Downloads
import app.melo.download.Engine
import app.melo.net.Http
import app.melo.net.NetworkDownloader
import app.melo.player.PlayerConnection
import app.melo.potoken.PoTokenProviderImpl
import app.melo.update.Updater
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import java.util.Locale

class MeloApp : Application(), SingletonImageLoader.Factory {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var prefs: Prefs; private set
    lateinit var library: LibraryRepo; private set
    lateinit var downloads: Downloads; private set
    lateinit var account: Account; private set
    lateinit var player: PlayerConnection; private set
    lateinit var updater: Updater; private set
    lateinit var playlists: LocalPlaylists; private set
    lateinit var lyrics: LyricsRepo; private set
    lateinit var covers: PlaylistCovers; private set
    lateinit var edits: TrackEdits; private set
    lateinit var history: PlayHistory; private set
    lateinit var loudness: LoudnessStore; private set
    lateinit var queueStore: app.melo.player.QueueStore; private set
    lateinit var notFound: app.melo.data.NotFoundStore; private set
    lateinit var newReleases: app.melo.data.NewReleases; private set
    lateinit var scrobbler: app.melo.data.Scrobbler; private set
    lateinit var audioFx: app.melo.player.AudioFx; private set
    lateinit var forYou: app.melo.data.ForYou; private set
    lateinit var concerts: app.melo.data.Concerts; private set
    lateinit var sync: app.melo.sync.SyncManager; private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        // Langue et pays de l'appareil pour des résultats pertinents.
        val locale = Locale.getDefault()
        NewPipe.init(
            NetworkDownloader,
            Localization(locale.language.ifBlank { "fr" }, locale.country.ifBlank { null }),
            ContentCountry(locale.country.ifBlank { "FR" }),
        )
        YoutubeStreamExtractor.setPoTokenProvider(PoTokenProviderImpl)

        prefs = Prefs(this)
        audioFx = app.melo.player.AudioFx(this, prefs, scope)
        edits = TrackEdits(this)
        history = PlayHistory(this, scope)
        loudness = LoudnessStore(this, scope)
        queueStore = app.melo.player.QueueStore(this)
        notFound = app.melo.data.NotFoundStore(this)
        library = LibraryRepo(this, scope, edits)
        downloads = Downloads(this, prefs, library, scope)
        account = Account(this)
        // Vie privée : les cookies d'une vérification faite sans compte ne servent qu'à finir la file en cours
        scope.launch { downloads.activeCount.collect { if (it == 0) account.clearVerification() } }
        player = PlayerConnection(this)
        updater = Updater(this)
        playlists = LocalPlaylists(this, getString(R.string.favorites))
        // Synchronisation avec mes autres appareils (iPhone, ordinateur) par le Wi-Fi
        sync = app.melo.sync.SyncManager(this, scope)
        playlists.onChange = { sync.dataChanged() }
        history.onChange = { sync.dataChanged() }
        sync.start()
        lyrics = LyricsRepo(this)
        covers = PlaylistCovers(this)
        newReleases = app.melo.data.NewReleases(this)
        scrobbler = app.melo.data.Scrobbler(this, prefs, scope)
        // Écoutes restées en attente (pas de réseau la dernière fois) : envoyées maintenant
        scrobbler.flush()
        forYou = app.melo.data.ForYou(this, prefs)
        concerts = app.melo.data.Concerts(this, prefs)
        // Compte ListenBrainz retiré : ses playlists disparaissent ; connecté : elles arrivent
        scope.launch {
            prefs.listenBrainzToken.collect { t -> if (t.isBlank()) forYou.clear() else forYou.refreshIfNeeded() }
        }
        // Clé Ticketmaster : vérification en arrière-plan planifiée, ou tout retiré
        scope.launch {
            prefs.ticketmasterKey.collect { k ->
                runCatching { ConcertsWork.schedule(this@MeloApp, k.isNotBlank()) }
                if (k.isBlank()) concerts.clear()
            }
        }

        // Pochettes de playlists qui n'existent plus (corbeille expirée) : effacées
        scope.launch(Dispatchers.IO) {
            val ids = (playlists.all.value + playlists.trash.value).mapTo(HashSet()) { it.id }
            covers.versions.value.keys.filter { it !in ids }.forEach(covers::remove)
        }

        // Historique : une écoute réelle (30 s) est comptée, en ligne comme hors ligne
        player.onListened = { n ->
            val local = n.mediaId.removePrefix("local:").toLongOrNull()?.let { id -> library.tracks.value.firstOrNull { it.id == id } }
            val entry = n.onlineTrack?.let { PlaylistEntry.of(it) }
                ?: local?.let { t -> PlaylistEntry.of(t, downloads.idOf(t.uri)) }
            entry?.let {
                history.record(it)
                // Last.fm / ListenBrainz, seulement si un compte est connecté
                scrobbler.onListen(it.title, it.artist, local?.album.orEmpty(), it.durationSec)
            }
        }

        // Égaliseur de volume : chaque nouveau morceau du téléphone est mesuré une fois
        scope.launch {
            kotlinx.coroutines.flow.combine(library.tracks, library.loaded, prefs.normalizeVolume) { t, loaded, on ->
                Triple(t, loaded, on)
            }.collect { (t, loaded, on) -> if (loaded) loudness.scan(if (on) t else emptyList()) }
        }

        // Sauvegarde automatique quotidienne (si un dossier a été choisi), une fois la bibliothèque lue
        runCatching { app.melo.data.AutoBackupWorker.schedule(this, prefs.autoBackupDir.value != null) }
        scope.launch {
            library.loaded.first { it }
            kotlinx.coroutines.delay(20_000)
            app.melo.data.AutoBackup.runIfDue()
        }

        // Google Cast (Chromecast) : sans les services Google, la diffusion reste simplement indisponible
        runCatching { androidx.media3.cast.Cast.getSingletonInstance(this).initialize() }

        createChannels()
        // Imports pas terminés (mise à jour de l'appli, fermeture par Android) : ils reprendront
        app.melo.download.ImportQueue.restore(this)

        // Restes d'un téléchargement interrompu (la file, elle, est gardée et reprend à l'ouverture)
        val started = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            java.io.File(cacheDir, "dl").deleteRecursively()
            java.io.File(cacheDir, "update").deleteRecursively()
            // Échange ou analyse coupés quand Android a fermé l'appli (« sync-m4a » est un cache : gardé)
            cacheDir.listFiles { f -> f.isFile && f.lastModified() < started && (f.name.startsWith("sync-") || f.name.startsWith("ffmpeg")) }
                ?.forEach { it.delete() }
        }

        // Téléchargements mis en pause pour une mise à jour : installée (redémarrage) ou abandonnée, ils reprennent
        prefs.resumeDownloadsAfterUpdate()
        scope.launch {
            updater.state.collect { s ->
                if (s is app.melo.update.Updater.State.Available || s is app.melo.update.Updater.State.Error) prefs.resumeDownloadsAfterUpdate()
            }
        }

        // Nouvelle version de Mélo ? (une requête à l'ouverture, si l'option est active)
        scope.launch {
            if (prefs.autoCheckAppUpdates.value) updater.check()
        }

        scope.launch {
            Engine.init(this@MeloApp)
            // Mise à jour quotidienne du moteur, si l'utilisateur l'a laissée active.
            val day = 24L * 3600 * 1000
            // Après une mise à jour de l'appli, yt-dlp revient à la version livrée avec elle (parfois vieille de
            // plusieurs mois, que YouTube refuse) alors que la version affichée reste la dernière : on le remet
            // à jour tout de suite, même si la vérification hebdomadaire a déjà eu lieu.
            val appVersion = BuildConfig.VERSION_CODE.toLong()
            val appChanged = prefs.engineAppVersion != appVersion
            // La version mémorisée par youtubedl-android ne suit pas ce retour en arrière : on l'oublie, sinon
            // la mise à jour croirait le moteur déjà à jour et ne le réinstallerait pas
            if (appChanged) getSharedPreferences("youtubedl-android", MODE_PRIVATE).edit { remove("dlpVersion"); remove("dlpVersionName") }
            if (appChanged || (prefs.autoUpdateEngine.value && System.currentTimeMillis() - prefs.lastEngineUpdateCheck > day)) {
                if (Engine.update(this@MeloApp) !is Engine.UpdateResult.Error) {
                    prefs.lastEngineUpdateCheck = System.currentTimeMillis()
                    prefs.engineAppVersion = appVersion
                }
            }
        }
    }

    private fun createChannels() {
        val nm = getSystemService<NotificationManager>() ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOADS, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SYNC, "Synchronisation entre appareils", NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CONCERTS, getString(R.string.channel_concerts), NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Problèmes (téléchargements bloqués…)", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    /**
     * Artistes suivis pour les concerts : les plus écoutés, complétés par ceux de la
     * bibliothèque et des playlists (pour qu'un nouveau venu ait déjà des résultats).
     */
    fun followedArtists(): List<String> {
        fun rank(names: List<Pair<String, Int>>) = names.filter { it.first.isNotBlank() }
            .groupBy { PlaylistImport.norm(LyricsRepo.mainArtist(it.first)) }
            .filterKeys { it.isNotBlank() }
            .values.map { g -> LyricsRepo.mainArtist(g.first().first) to g.sumOf { it.second } }
            .sortedByDescending { it.second }.map { it.first }
        val listened = rank(history.stats.value.values.map { it.entry.artist to it.count })
        val owned = rank(library.tracks.value.map { it.artist to 1 } + playlists.all.value.flatMap { p -> p.entries.map { it.artist to 1 } })
        return (listened.take(25) + owned).distinctBy { PlaylistImport.norm(it) }.take(app.melo.data.Concerts.MAX_ARTISTS)
    }

    /** Met à jour les concerts (si c'est l'heure, ou [force]) et prévient des nouvelles dates. */
    suspend fun refreshConcerts(force: Boolean) {
        if (prefs.ticketmasterKey.value.isBlank()) return
        // Lancé en arrière-plan : la bibliothèque est peut-être encore en lecture
        kotlinx.coroutines.withTimeoutOrNull(30_000) { library.loaded.first { it } }
        val fresh = concerts.refreshIfNeeded(followedArtists(), force)
        if (prefs.concertNotify.value) ConcertsWork.notify(this, fresh)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { Http.client })) }
        .crossfade(true)
        .build()

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
        const val CHANNEL_CONCERTS = "concerts"
        const val CHANNEL_ALERTS = "problemes"
        const val CHANNEL_SYNC = "synchro"
        lateinit var instance: MeloApp
            private set
    }
}
