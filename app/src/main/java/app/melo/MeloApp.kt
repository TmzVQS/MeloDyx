package app.melo

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.content.getSystemService
import app.melo.account.Account
import app.melo.data.LibraryRepo
import app.melo.data.LocalPlaylists
import app.melo.data.LyricsRepo
import app.melo.data.PlaylistCovers
import app.melo.data.Prefs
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
        library = LibraryRepo(this, scope)
        downloads = Downloads(this, prefs, library)
        account = Account(this)
        player = PlayerConnection(this)
        updater = Updater(this)
        playlists = LocalPlaylists(this, getString(R.string.favorites))
        lyrics = LyricsRepo(this)
        covers = PlaylistCovers(this)

        createChannels()

        // Restes d'un téléchargement interrompu (la file repart vide à chaque lancement)
        scope.launch(Dispatchers.IO) {
            java.io.File(cacheDir, "dl").deleteRecursively()
            java.io.File(cacheDir, "update").deleteRecursively()
        }

        // Nouvelle version de Mélo ? (une requête à l'ouverture, si l'option est active)
        scope.launch {
            if (prefs.autoCheckAppUpdates.value) updater.check()
        }

        scope.launch {
            Engine.init(this@MeloApp)
            // Mise à jour hebdomadaire du moteur, si l'utilisateur l'a laissée active.
            val week = 7L * 24 * 3600 * 1000
            if (prefs.autoUpdateEngine.value && System.currentTimeMillis() - prefs.lastEngineUpdateCheck > week) {
                if (Engine.update(this@MeloApp) !is Engine.UpdateResult.Error) {
                    prefs.lastEngineUpdateCheck = System.currentTimeMillis()
                }
            }
        }
    }

    private fun createChannels() {
        val nm = getSystemService<NotificationManager>() ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOADS, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { Http.client })) }
        .crossfade(true)
        .build()

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
        lateinit var instance: MeloApp
            private set
    }
}
