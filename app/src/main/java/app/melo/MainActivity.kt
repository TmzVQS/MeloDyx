package app.melo

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.account.LoginActivity
import app.melo.data.YouTubeRepo
import app.melo.download.Downloads
import app.melo.ui.AppViewModel
import app.melo.ui.components.FullPlayer
import app.melo.ui.components.MiniPlayer
import app.melo.ui.components.rowStateOf
import app.melo.ui.screens.DownloadsScreen
import app.melo.ui.screens.LibraryScreen
import app.melo.ui.screens.PlaylistsScreen
import app.melo.ui.screens.SearchScreen
import app.melo.ui.screens.SettingsScreen
import app.melo.ui.theme.Melo
import app.melo.ui.theme.MeloTheme
import kotlinx.coroutines.flow.MutableStateFlow

enum class Tab { HOME, LIBRARY, SEARCH, DOWNLOADS }

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()
    private val openPlayer = MutableStateFlow(false)
    private val jumpToSearch = MutableStateFlow(false)
    private val jumpToLibraryPlaylists = MutableStateFlow(false)
    private val jumpToConcerts = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        vm.player.connect()
        handleIntent(intent)
        setContent {
            val theme by vm.prefs.theme.collectAsStateWithLifecycle()
            val dynamic by vm.prefs.dynamicColor.collectAsStateWithLifecycle()
            MeloTheme(theme, dynamic) { Root() }
        }
    }

    override fun onResume() {
        super.onResume()
        // Playlists synchronisées : nouveaux titres de la source (au plus toutes les 6 h)
        vm.syncDuePlaylists()
        // Téléchargements restés en attente (appli fermée par Android) : ils reprennent
        vm.downloads.resumePending()
        app.melo.download.ImportQueue.resume(this)
        // Confirmation d'installation refusée : « Installer » revient au lieu de tourner
        vm.updater.onAppVisible()
        // Concerts et playlists ListenBrainz : seulement si c'est l'heure (gardés 12 h / 6 h)
        vm.refreshConcerts()
        vm.refreshForYou()
    }

    override fun onPause() {
        super.onPause()
        vm.updater.onAppHidden()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Lien partagé depuis YouTube, Apple Music, un navigateur… → recherche. */
    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) == true) openPlayer.value = true
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYLISTS, false) == true) { jumpToLibraryPlaylists.value = true; vm.showLibraryPlaylists() }
        if (intent?.getBooleanExtra(EXTRA_OPEN_CONCERTS, false) == true) {
            // Une seule fois : pas de retour à la page Concerts à chaque rotation de l'écran
            intent.removeExtra(EXTRA_OPEN_CONCERTS)
            jumpToConcerts.value = true
        }
        if (intent?.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val link = YouTubeRepo.extractLink(text) ?: text.takeIf { it.isNotBlank() } ?: return
            vm.submitSearch(link)
            jumpToSearch.value = true
        }
    }

    @Composable
    private fun Root() {
        val c = Melo.colors
        var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
        var settings by rememberSaveable { mutableStateOf(false) }
        val playerOpen by openPlayer.collectAsStateWithLifecycle()
        val jump by jumpToSearch.collectAsStateWithLifecycle()
        val now by vm.player.now.collectAsStateWithLifecycle()
        // Un morceau touché ou la vue d'un morceau ouverte : on quitte le champ de recherche (le clavier ne revient pas)
        androidx.compose.runtime.LaunchedEffect(playerOpen, now) { if (playerOpen || now != null) app.melo.ui.components.SearchFocus.request() }
        val playError by vm.player.error.collectAsStateWithLifecycle()
        // Seulement le nombre ici : la liste complète (avec la progression) n'est lue que par le lecteur ouvert
        val activeDownloads by vm.downloads.activeCount.collectAsStateWithLifecycle()
        val albums by vm.albums.collectAsStateWithLifecycle()
        val index by vm.downloaded.collectAsStateWithLifecycle()
        val favs by vm.favoriteIds.collectAsStateWithLifecycle()
        val routes by vm.routes.collectAsStateWithLifecycle()
        val recos by vm.recommendations.collectAsStateWithLifecycle()
        val autoplay by vm.prefs.autoplay.collectAsStateWithLifecycle()
        val libraryTracks by vm.library.tracks.collectAsStateWithLifecycle() // pour retrouver le morceau local en cours
        val localLists by vm.localPlaylists.collectAsStateWithLifecycle()
        val autoLists by vm.autoPlaylists.collectAsStateWithLifecycle()

        LaunchedEffect(jump) { if (jump) { tab = Tab.SEARCH; settings = false; jumpToSearch.value = false } }
        val jumpConcerts by jumpToConcerts.collectAsStateWithLifecycle()
        LaunchedEffect(jumpConcerts) {
            if (jumpConcerts) {
                tab = Tab.HOME; settings = false; openPlayer.value = false
                vm.closeRoutes(); vm.open(app.melo.ui.Route.Concerts)
                jumpToConcerts.value = false
            }
        }
        val jumpPlaylists by jumpToLibraryPlaylists.collectAsStateWithLifecycle()
        LaunchedEffect(jumpPlaylists) {
            if (jumpPlaylists) { tab = Tab.LIBRARY; settings = false; vm.closeRoutes(); openPlayer.value = false; jumpToLibraryPlaylists.value = false }
        }

        // Permissions, une seule fois : notifications + lecture des morceaux existants
        val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            vm.library.refresh()
        }
        LaunchedEffect(Unit) {
            if (!vm.prefs.askedPermissions) {
                vm.prefs.askedPermissions = true
                val perms = buildList {
                    if (Build.VERSION.SDK_INT >= 33) {
                        add(Manifest.permission.POST_NOTIFICATIONS); add(Manifest.permission.READ_MEDIA_AUDIO)
                    } else {
                        add(Manifest.permission.READ_EXTERNAL_STORAGE)
                        if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    }
                }.filter { ContextCompat.checkSelfPermission(this@MainActivity, it) != PermissionChecker.PERMISSION_GRANTED }
                if (perms.isNotEmpty()) permLauncher.launch(perms.toTypedArray())
            }
        }

        val loginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) vm.onLoggedIn()
        }
        val login = { loginLauncher.launch(Intent(this, LoginActivity::class.java)) }
        // Import Apple Music terminé : on montre les playlists de la bibliothèque
        val appleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) { tab = Tab.LIBRARY; settings = false; vm.closeRoutes(); vm.showLibraryPlaylists() }
        }
        val appleImport = { appleLauncher.launch(Intent(this, app.melo.account.AppleImportActivity::class.java)) }

        val miniHeight = if (now != null) 72.dp else 0.dp
        val contentBottom = 64.dp + miniHeight + 40.dp

        Box(Modifier.fillMaxSize().background(c.background)) {
            Box(Modifier.fillMaxSize().statusBarsPadding()) {
                val top = routes.lastOrNull()
                if (top != null) {
                    BackHandler { vm.back() }
                    when (top) {
                        is app.melo.ui.Route.Artist -> app.melo.ui.screens.ArtistPage(vm, top.name, contentBottom, onBack = vm::back)
                        is app.melo.ui.Route.Album -> app.melo.ui.screens.OnlineAlbumPage(vm, top, contentBottom, onBack = vm::back)
                        is app.melo.ui.Route.Browse -> app.melo.ui.screens.BrowsePage(vm, top, contentBottom, onBack = vm::back)
                        app.melo.ui.Route.Trending -> app.melo.ui.screens.TrendingPage(vm, contentBottom, onBack = vm::back)
                        is app.melo.ui.Route.Playlist -> {
                            val p = (localLists + autoLists).firstOrNull { it.playlist.id == top.id }
                            // Playlist supprimée pendant qu'elle était ouverte : on revient en arrière
                            if (p == null) LaunchedEffect(top) { kotlinx.coroutines.delay(BACK_GRACE_MS); vm.back() }
                            else app.melo.ui.screens.PlaylistPage(vm, p, contentBottom, onBack = vm::back)
                        }
                        app.melo.ui.Route.Recap -> app.melo.ui.screens.RecapPage(vm, contentBottom, onBack = vm::back)
                        is app.melo.ui.Route.ForYouPlaylist -> app.melo.ui.screens.ForYouPage(vm, top, contentBottom, onBack = vm::back)
                        app.melo.ui.Route.Concerts -> app.melo.ui.screens.ConcertsPage(vm, contentBottom, onBack = vm::back)
                        app.melo.ui.Route.Import -> PlaylistsScreen(vm, contentBottom, onLogin = login, onAppleImport = appleImport,
                            onOpenLibraryPlaylists = { tab = Tab.LIBRARY; settings = false; vm.closeRoutes(); vm.showLibraryPlaylists() },
                            onBack = vm::back)
                        app.melo.ui.Route.Duplicates -> app.melo.ui.screens.DuplicatesPage(vm, contentBottom, onBack = vm::back)
                        app.melo.ui.Route.Cleanup -> app.melo.ui.screens.CleanupPage(vm, contentBottom, onBack = vm::back)
                        is app.melo.ui.Route.LocalAlbum -> {
                            val a = albums.firstOrNull { it.key == top.key }
                            if (a == null) LaunchedEffect(top) { kotlinx.coroutines.delay(BACK_GRACE_MS); vm.back() }
                            else app.melo.ui.screens.AlbumPage(vm, a, contentBottom, onBack = vm::back)
                        }
                    }
                } else if (settings) {
                    SettingsScreen(vm, contentBottom, onBack = { settings = false }, onLogin = login)
                } else {
                    when (tab) {
                        Tab.HOME -> app.melo.ui.screens.HomeScreen(vm, contentBottom, onOpenSettings = { settings = true }, onGoSearch = { tab = Tab.SEARCH },
                            onOpenDownloads = { tab = Tab.DOWNLOADS },
                            onOpenLibraryPlaylists = { tab = Tab.LIBRARY; vm.showLibraryPlaylists() },
                            onGoImport = { vm.open(app.melo.ui.Route.Import) },
                            onOpenStats = { vm.open(app.melo.ui.Route.Recap) })
                        Tab.LIBRARY -> LibraryScreen(vm, contentBottom, onOpenSettings = { settings = true }, onGoSearch = { tab = Tab.SEARCH })
                        Tab.SEARCH -> SearchScreen(vm, contentBottom)
                        Tab.DOWNLOADS -> DownloadsScreen(vm, contentBottom)
                    }
                }
            }

            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                playError?.let { err ->
                    Snackbar(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), containerColor = c.elevated, contentColor = c.text,
                        action = { Text(stringResource(R.string.ok), color = c.accent, modifier = Modifier.clickable { vm.player.clearError() }.padding(8.dp)) }) {
                        Text(when {
                            "HTTP_STATUS" in err -> stringResource(R.string.err_playback_refused)
                            "NETWORK" in err -> stringResource(R.string.err_playback_network)
                            "FILE_NOT_FOUND" in err || "NO_PERMISSION" in err -> stringResource(R.string.err_playback_file)
                            else -> stringResource(R.string.err_playback, err)
                        })
                    }
                }
                now?.let {
                    // Fond plein sous le mini-lecteur, collé à la barre d'onglets : plus de toucher qui
                    // traverse jusqu'à la liste derrière
                    Box(Modifier.fillMaxWidth().background(c.background)
                        .clickable(interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}
                        .padding(top = 6.dp, bottom = 6.dp)) {
                        MiniPlayer(vm.player, it, onOpen = { openPlayer.value = true })
                    }
                }
                BottomBar(tab, activeDownloads = activeDownloads) { t ->
                    // « Bibliothèque » touchée alors qu'on y est déjà (dans une playlist, un album…) : retour à son accueil
                    if (t == Tab.LIBRARY && tab == Tab.LIBRARY && !settings && routes.isEmpty()) vm.libraryHome()
                    tab = t; settings = false; vm.closeRoutes()
                }
            }

            AnimatedVisibility(
                visible = playerOpen && now != null,
                enter = slideInVertically { it }, exit = slideOutVertically { it },
            ) {
                val n = now ?: return@AnimatedVisibility
                BackHandler { openPlayer.value = false }
                val online = n.onlineTrack
                val dl by vm.downloads.items.collectAsStateWithLifecycle()
                val item: Downloads.Item? = online?.let { o -> dl.firstOrNull { it.track.id == o.id } }
                FullPlayer(
                    player = vm.player,
                    now = n,
                    downloadState = rowStateOf(item, online != null && index.contains(online)),
                    downloadProgress = item?.progress ?: 0f,
                    onDownload = { online?.let(vm::download) },
                    onClose = { openPlayer.value = false },
                    loadLyrics = vm::lyricsFor,
                    favorite = vm.entryOfNowPlaying(n)?.let { e ->
                        e.id in favs || (n.mediaId.startsWith("local:") && "${app.melo.data.PlaylistEntry.LOCAL_PREFIX}${n.mediaId.removePrefix("local:")}" in favs)
                    } == true,
                    onToggleFavorite = vm.entryOfNowPlaying(n)?.let { e -> { vm.toggleFavorite(e) } },
                    onOpenArtist = { name -> openPlayer.value = false; vm.open(app.melo.ui.Route.Artist(name)) },
                    albumName = vm.localNowPlaying(n)?.album?.takeIf { it.isNotBlank() },
                    // Album de la bibliothèque (de là, « Album complet » mène à l'album en ligne)
                    onOpenAlbum = vm.localNowPlaying(n)?.takeIf { it.album.isNotBlank() }?.let { lt ->
                        { openPlayer.value = false; vm.open(app.melo.ui.Route.LocalAlbum(lt.album.lowercase())) }
                    },
                    recos = app.melo.ui.components.RecoUi(
                        state = recos,
                        autoplay = autoplay,
                        onToggleAutoplay = { vm.prefs.setAutoplay(!autoplay) },
                        onPlay = vm::playNowPreferLocal,
                        onQueue = vm::queuePreferLocal,
                    ),
                    onSaveQueue = vm::saveQueueAsPlaylist,
                )
            }
        }
    }

    @Composable
    private fun BottomBar(tab: Tab, activeDownloads: Int, onSelect: (Tab) -> Unit) {
        val c = Melo.colors
        Column(Modifier.fillMaxWidth().background(c.background)) {
            HorizontalDivider(thickness = 0.5.dp, color = c.separator)
            Row(Modifier.fillMaxWidth().height(58.dp)) {
                TabItem(Tab.HOME, tab, Icons.Rounded.Home, stringResource(R.string.tab_home), 0, onSelect)
                TabItem(Tab.LIBRARY, tab, Icons.Rounded.LibraryMusic, stringResource(R.string.tab_library), 0, onSelect)
                TabItem(Tab.SEARCH, tab, Icons.Rounded.Search, stringResource(R.string.tab_search), 0, onSelect)
                TabItem(Tab.DOWNLOADS, tab, Icons.Rounded.Download, stringResource(R.string.tab_downloads), activeDownloads, onSelect)
            }
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.RowScope.TabItem(
        t: Tab, current: Tab, icon: ImageVector, label: String, badge: Int, onSelect: (Tab) -> Unit,
    ) {
        val c = Melo.colors
        val color = if (t == current) c.accent else c.iconMuted
        Column(
            Modifier.weight(1f).fillMaxSize().clickable { onSelect(t) }.padding(top = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BadgedBox(badge = { if (badge > 0) Badge(containerColor = c.accent, contentColor = c.onAccent) { Text("$badge") } }) {
                Icon(icon, null, tint = color, modifier = Modifier.size(26.dp))
            }
            // Six onglets : un libellé long (« Téléchargements ») rapetisse au lieu d'être coupé
            androidx.compose.foundation.text.BasicText(
                label, maxLines = 1, softWrap = false,
                style = androidx.compose.ui.text.TextStyle(color = color, fontSize = 10.sp, fontWeight = FontWeight.Medium),
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 10.sp, stepSize = 0.5.sp),
                modifier = Modifier.padding(top = 2.dp, start = 2.dp, end = 2.dp),
            )
        }
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
        const val EXTRA_OPEN_PLAYLISTS = "open_playlists"
        const val EXTRA_OPEN_CONCERTS = "open_concerts"
    }
}

/**
 * Les playlists et albums sont calculés hors du fil d'affichage : une page tout juste créée
 * peut manquer quelques millisecondes. On n'abandonne la page que si elle manque vraiment.
 */
private const val BACK_GRACE_MS = 1_500L
