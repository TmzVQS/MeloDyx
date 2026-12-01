package app.melo.account

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.melo.MeloApp
import app.melo.R
import app.melo.data.AppleLibrary
import app.melo.data.ApplePlaylist
import app.melo.data.PlaylistImport
import app.melo.data.SongRef
import app.melo.net.Endpoints
import app.melo.ui.DownloadedIndex
import app.melo.ui.components.PillButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SelectionMark
import app.melo.ui.theme.Melo
import app.melo.ui.theme.MeloTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Import depuis la bibliothèque Apple Music, pas à pas :
 *
 * 1. explication ; 2. connexion sur la page d'Apple (MéloDyx ne voit jamais le mot
 * de passe) ; 3. choix des playlists (plusieurs d'un coup) ; 4. lecture de leurs
 * titres, recherche sur YouTube Music, enregistrement et téléchargement ;
 * 5. déconnexion automatique et résumé.
 *
 * Les titres sont lus dans les réponses que la page d'Apple reçoit pour l'utilisateur
 * connecté, comme le ferait un navigateur ; aucune clé d'Apple n'est récupérée.
 */
class AppleImportActivity : ComponentActivity() {

    private sealed interface Step {
        data object Intro : Step
        data object Web : Step
        data object Choose : Step
        data class Importing(val playlist: String, val index: Int, val count: Int, val detail: String, val fraction: Float?) : Step
        data class Done(val playlists: Int, val tracks: Int, val notFound: List<String>, val downloading: Int) : Step
        data class Failed(val message: String) : Step
    }

    private var step by mutableStateOf<Step>(Step.Intro)
    private val playlists = mutableStateOf<List<ApplePlaylist>>(emptyList())
    private var selected by mutableStateOf<Set<String>>(emptySet())
    private var download by mutableStateOf(true)

    /** Titres reçus pour chaque playlist (identifiant du titre → titre), et total annoncé. */
    private val songs = HashMap<String, LinkedHashMap<String, SongRef>>()
    private val totals = HashMap<String, Int>()
    private var lastCaptureAt = 0L

    private var web: WebView? = null
    private var importJob: Job? = null
    private var albumsJob: Job? = null
    private var albumsLoading by mutableStateOf(false)

    private fun allSongsItem() = ApplePlaylist(AppleLibrary.ALL_SONGS_ID, getString(R.string.apple_all_songs_name), null,
        ApplePlaylist.Kind.ALL_SONGS)

    /**
     * Charge la liste des albums de la bibliothèque (page Apple cachée, parcourue
     * jusqu'en bas) pendant que l'utilisateur choisit ses playlists.
     */
    private fun loadAlbums() {
        if (albumsJob != null) return
        albumsJob = lifecycleScope.launch {
            albumsLoading = true
            web?.loadUrl(Endpoints.APPLE_MUSIC_LIBRARY_ALBUMS)
            loadAllByScrolling { playlists.value.count { it.kind == ApplePlaylist.Kind.ALBUM } }
            albumsLoading = false
        }
    }

    /** Fait défiler la page jusqu'à ce que plus rien de nouveau n'arrive. */
    private suspend fun loadAllByScrolling(count: () -> Int) {
        val start = System.currentTimeMillis()
        var last = -1
        var idle = 0
        while (System.currentTimeMillis() - start < LIST_TIMEOUT_MS) {
            delay(1500)
            val n = count()
            scrollToEnd()
            if (n == last && n > 0) idle++ else idle = 0
            last = n
            if (idle >= 3 && System.currentTimeMillis() - lastCaptureAt > 4000) break
            if (n == 0 && System.currentTimeMillis() - start > EMPTY_TIMEOUT_MS) break
        }
    }
    private var sessionCleared = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as MeloApp
        setContent {
            val theme by app.prefs.theme.collectAsStateWithLifecycle()
            MeloTheme(theme) { Screen() }
        }
    }

    // ---------------------------------------------------------------- Page Apple Music

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView = WebView(this).also { w ->
        web = w
        w.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // Navigateur mobile ordinaire (certaines pages refusent les « WebView »)
            userAgentString = WebSettings.getDefaultUserAgent(this@AppleImportActivity).replace("; wv", "")
        }
        w.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                // Repli si le script ne peut pas être posé avant le chargement de la page
                if (!documentStartSupported) view.evaluateJavascript(CAPTURE_SCRIPT, null)
            }
        }
        // Les réponses ne sont acceptées que si elles viennent de la page Apple Music
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(w, "MeloBridge", setOf(Endpoints.APPLE_MUSIC_WEB)) { _, message, _, _, _ ->
                message.data?.let(::onMessage)
            }
        }
        if (documentStartSupported) WebViewCompat.addDocumentStartJavaScript(w, CAPTURE_SCRIPT, setOf(Endpoints.APPLE_MUSIC_WEB))
        w.loadUrl(Endpoints.APPLE_MUSIC_LIBRARY_PLAYLISTS)
    }

    private val documentStartSupported get() = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    private fun onMessage(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val capture = AppleLibrary.parse(o.optString("u"), o.optString("t")) ?: return
        lastCaptureAt = System.currentTimeMillis()
        if (capture.playlists.isNotEmpty()) {
            val known = playlists.value.associateBy { it.id }.toMutableMap()
            capture.playlists.forEach { known[it.id] = it }
            playlists.value = known.values.sortedBy { it.name.lowercase() }
        }
        val pid = capture.playlistId
        if (pid != null && capture.songs.isNotEmpty()) {
            val map = songs.getOrPut(pid) { LinkedHashMap() }
            capture.songs.forEach { (id, ref) -> map[id] = ref }
            if (capture.total > 0) totals[pid] = capture.total
        }
    }

    /** Fait défiler la page jusqu'en bas pour que la page charge la suite des titres. */
    private fun scrollToEnd() {
        web?.evaluateJavascript(
            """(function(){window.scrollTo(0,document.body.scrollHeight);
            document.querySelectorAll('*').forEach(function(e){
              if(e.scrollHeight>e.clientHeight+40){var s=getComputedStyle(e).overflowY;
              if(s==='auto'||s==='scroll'){e.scrollTop=e.scrollHeight;}}});})();""".trimIndent(), null,
        )
    }

    // ---------------------------------------------------------------- Import

    private fun startImport() {
        val chosen = (playlists.value + allSongsItem()).filter { it.id in selected }
            // Playlists d'abord, puis albums, puis la bibliothèque entière
            .sortedBy { it.kind.ordinal }
        if (chosen.isEmpty()) return
        albumsJob?.cancel()
        val app = application as MeloApp
        importJob = lifecycleScope.launch {
            var tracksTotal = 0
            var toDownload = 0
            val notFound = mutableListOf<String>()
            chosen.forEachIndexed { i, p ->
                // 1) Lecture des titres : la page de la playlist est ouverte et parcourue jusqu'au bout
                step = Step.Importing(p.name, i + 1, chosen.size, getString(R.string.apple_reading), null)
                web?.loadUrl(when (p.kind) {
                    ApplePlaylist.Kind.PLAYLIST -> Endpoints.appleLibraryPlaylist(p.id)
                    ApplePlaylist.Kind.ALBUM -> Endpoints.appleLibraryAlbum(p.id)
                    ApplePlaylist.Kind.ALL_SONGS -> Endpoints.APPLE_MUSIC_LIBRARY_SONGS
                })
                val start = System.currentTimeMillis()
                var lastCount = -1
                var idleRounds = 0
                while (System.currentTimeMillis() - start < READ_TIMEOUT_MS) {
                    delay(1500)
                    val count = songs[p.id]?.size ?: 0
                    val total = totals[p.id] ?: 0
                    step = Step.Importing(p.name, i + 1, chosen.size,
                        resources.getQuantityString(R.plurals.apple_read_count, count, count),
                        if (total > 0) (count.toFloat() / total).coerceAtMost(1f) else null)
                    if (total > 0 && count >= total) break
                    scrollToEnd()
                    if (count == lastCount && count > 0) idleRounds++ else idleRounds = 0
                    lastCount = count
                    // Plus rien n'arrive depuis un moment : la playlist est entièrement chargée
                    if (idleRounds >= 4 && System.currentTimeMillis() - lastCaptureAt > 5000) break
                    // Playlist vide : rien ne viendra
                    if (count == 0 && System.currentTimeMillis() - start > EMPTY_TIMEOUT_MS) break
                }
                val refs = songs[p.id]?.values?.distinct().orEmpty()
                if (refs.isEmpty()) return@forEachIndexed

                // 2) Recherche de chaque titre sur YouTube Music
                val matches = PlaylistImport.match(refs) { done ->
                    step = Step.Importing(p.name, i + 1, chosen.size, getString(R.string.import_matching, done, refs.size),
                        done.toFloat() / refs.size)
                }
                val tracks = matches.mapNotNull { it.track }.distinctBy { it.id }
                notFound += matches.filter { it.track == null }.map { m -> listOf(m.ref.artist, m.ref.title).filter { it.isNotBlank() }.joinToString(" - ") }
                tracksTotal += tracks.size

                // 3) Playlist dans la bibliothèque (réimporter la complète), puis téléchargement
                val saved = app.playlists.saveImported(p.name, AppleLibrary.sourceKey(p.id), tracks, autoDownload = download)
                // Les albums sont rangés ensemble, pour ne pas encombrer la liste des playlists
                if (p.kind == ApplePlaylist.Kind.ALBUM && saved.folder == null) {
                    app.playlists.setFolder(saved.id, getString(R.string.apple_albums_folder))
                }
                if (download) {
                    val index = DownloadedIndex(app.downloads.downloadedIds.value, DownloadedIndex.keysOf(app.library.tracks.value))
                    val missing = tracks.filterNot(index::contains)
                    toDownload += missing.size
                    app.downloads.enqueueAll(missing)
                }
            }
            // 4) Déconnexion d'Apple, puis résumé
            clearAppleSession()
            step = Step.Done(chosen.size, tracksTotal, notFound.distinct(), toDownload)
        }
    }

    /**
     * Déconnexion complète : cookies et données de page effacés. La connexion YouTube
     * n'est pas touchée (sa session est gardée à part, dans un fichier de l'appli).
     */
    private fun clearAppleSession() {
        if (sessionCleared) return
        sessionCleared = true
        web?.let { it.stopLoading(); it.loadUrl("about:blank"); it.clearCache(true); it.clearHistory() }
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
    }

    override fun onDestroy() {
        importJob?.cancel()
        clearAppleSession()
        web?.destroy()
        web = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Écrans

    @Composable
    private fun Screen() {
        val c = Melo.colors
        val s = step
        BackHandler {
            when (s) {
                Step.Web -> if (web?.canGoBack() == true) web?.goBack() else finish()
                Step.Choose -> step = Step.Web
                is Step.Importing -> Unit // on ne coupe pas un import en cours par erreur
                else -> finish()
            }
        }
        Box(Modifier.fillMaxSize().background(c.background)) {
            // La page Apple reste en place pendant tout l'import (elle charge les titres)
            if (s != Step.Intro && s !is Step.Done && s !is Step.Failed) {
                val found = playlists.value.isNotEmpty()
                AndroidView(
                    factory = { web ?: createWebView() },
                    // La page d'Apple se place entre la consigne (en haut) et le bouton « Choisir » (en bas)
                    modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                        .padding(top = 56.dp + HINT_HEIGHT, bottom = if (found) FOUND_BAR_HEIGHT else 0.dp)
                        .alpha(if (s == Step.Web) 1f else 0f),
                )
            }
            when (s) {
                Step.Intro -> Intro()
                Step.Web -> WebOverlay()
                Step.Choose -> Choose()
                is Step.Importing -> Importing(s)
                is Step.Done -> Done(s)
                is Step.Failed -> Failed(s.message)
            }
        }
    }

    @Composable
    private fun TopBar(title: String, action: String? = null, onAction: () -> Unit = {}) {
        val c = Melo.colors
        Row(Modifier.fillMaxWidth().background(c.background).statusBarsPadding().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { finish() }) { Text(stringResource(R.string.cancel), color = c.accent) }
            Text(title, color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (action != null) TextButton(onClick = onAction) { Text(action, color = c.accent, fontWeight = FontWeight.Bold) }
            else Spacer(Modifier.width(88.dp))
        }
    }

    @Composable
    private fun Intro() {
        val c = Melo.colors
        Column(Modifier.fillMaxSize()) {
            TopBar(stringResource(R.string.apple_title))
            Column(Modifier.weight(1f).padding(horizontal = 28.dp), verticalArrangement = Arrangement.Center) {
                StepLine(Icons.AutoMirrored.Rounded.Login, stringResource(R.string.apple_step1))
                StepLine(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.apple_step2))
                StepLine(Icons.Rounded.Download, stringResource(R.string.apple_step3))
                StepLine(Icons.AutoMirrored.Rounded.Logout, stringResource(R.string.apple_step4))
                Spacer(Modifier.height(18.dp))
                Row(Modifier.clip(RoundedCornerShape(12.dp)).background(c.surface).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, null, tint = c.accent)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.apple_privacy), color = c.textSecondary, fontSize = 13.sp)
                }
            }
            PillButton(stringResource(R.string.apple_start), Icons.AutoMirrored.Rounded.Login, {
                // Sans ce mécanisme (WebView très ancienne), rien ne pourrait être lu : on le dit tout de suite
                step = if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) Step.Web
                else Step.Failed(getString(R.string.apple_webview_old))
            },
                Modifier.padding(20.dp).navigationBarsPadding().fillMaxWidth(), filled = true)
        }
    }

    @Composable
    private fun StepLine(icon: ImageVector, text: String) {
        val c = Melo.colors
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = c.accent, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(14.dp))
            Text(text, color = c.text, fontSize = 16.sp)
        }
    }

    /** Pendant la connexion : consigne en haut, et dès que les playlists arrivent, le bouton pour choisir. */
    @Composable
    private fun WebOverlay() {
        val c = Melo.colors
        val list by playlists
        // Connecté mais resté sur l'accueil d'Apple : on ouvre ses playlists à sa place
        androidx.compose.runtime.LaunchedEffect(Unit) {
            var opened = false
            while (true) {
                delay(1500)
                if (playlists.value.isNotEmpty()) {
                    // Toutes les playlists, pas seulement les premières affichées
                    loadAllByScrolling { playlists.value.count { it.kind == ApplePlaylist.Kind.PLAYLIST } }
                    break
                }
                if (!opened && signedIn()) {
                    opened = true
                    delay(1500)
                    if (playlists.value.isEmpty()) web?.loadUrl(Endpoints.APPLE_MUSIC_LIBRARY_PLAYLISTS)
                }
            }
        }
        Column(Modifier.fillMaxSize()) {
            TopBar(stringResource(R.string.apple_title))
            Row(Modifier.fillMaxWidth().height(HINT_HEIGHT).background(c.elevated).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (list.isEmpty()) R.string.apple_sign_in_hint else R.string.apple_more_hint),
                    color = c.text, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f), maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (list.isEmpty()) {
                    TextButton(onClick = { web?.loadUrl(Endpoints.APPLE_MUSIC_LIBRARY_PLAYLISTS) }) {
                        Text(stringResource(R.string.apple_show_playlists), color = c.accent, fontSize = 13.sp, textAlign = TextAlign.Center)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(visible = list.isNotEmpty()) {
                Row(Modifier.navigationBarsPadding().height(FOUND_BAR_HEIGHT).fillMaxWidth().background(c.background)
                    .padding(horizontal = 16.dp, vertical = 10.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.accent).clickable {
                        if (selected.isEmpty()) selected = list.filter { it.kind == ApplePlaylist.Kind.PLAYLIST }.mapTo(HashSet()) { it.id }
                        step = Step.Choose
                        loadAlbums()
                    }
                    .padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = c.onAccent)
                    Spacer(Modifier.width(12.dp))
                    val n = list.count { it.kind == ApplePlaylist.Kind.PLAYLIST }.coerceAtLeast(1)
                    Text(resources.getQuantityString(R.plurals.apple_found, n, n), color = c.onAccent,
                        fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.apple_choose), color = c.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    /** Une session Apple Music est ouverte dans la page (présence du cookie de session, sans le lire). */
    private fun signedIn(): Boolean =
        CookieManager.getInstance().getCookie(Endpoints.APPLE_MUSIC_WEB)?.split(";")
            ?.any { it.trim().startsWith("media-user-token=") } == true

    @Composable
    private fun Choose() {
        val c = Melo.colors
        val all by playlists
        val lists = all.filter { it.kind == ApplePlaylist.Kind.PLAYLIST }
        val albums = all.filter { it.kind == ApplePlaylist.Kind.ALBUM }.sortedWith(compareBy({ it.artist.lowercase() }, { it.name.lowercase() }))
        val everything = all + allSongsItem()
        Column(Modifier.fillMaxSize().background(c.background)) {
            TopBar(stringResource(R.string.apple_choose_title),
                if (selected.size == everything.size) stringResource(R.string.select_none) else stringResource(R.string.select_all)) {
                selected = if (selected.size == everything.size) emptySet() else everything.mapTo(HashSet()) { it.id }
            }
            Text(stringResource(R.string.apple_choose_hint), color = c.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
                item(key = "h-playlists") { SectionHeader(stringResource(R.string.apple_section_playlists, lists.size), lists) }
                items(lists, key = { it.id }) { p -> ChoiceRow(p) }
                item(key = "h-albums") {
                    SectionHeader(stringResource(R.string.apple_section_albums, albums.size), albums)
                    if (albums.isEmpty()) {
                        Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (albumsLoading) {
                                CircularProgressIndicator(Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(stringResource(if (albumsLoading) R.string.apple_albums_loading else R.string.apple_albums_none),
                                color = c.textSecondary, fontSize = 14.sp)
                        }
                    } else if (albumsLoading) {
                        Text(stringResource(R.string.apple_albums_loading), color = c.textSecondary, fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                    }
                }
                items(albums, key = { it.id }) { p -> ChoiceRow(p) }
                item(key = "h-all") {
                    SectionHeader(stringResource(R.string.apple_section_all), null)
                    ChoiceRow(allSongsItem())
                }
            }
            Column(Modifier.background(c.elevated).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.apple_download), color = c.text, fontSize = 16.sp)
                        Text(stringResource(R.string.apple_download_sub), color = c.textSecondary, fontSize = 12.sp)
                    }
                    Switch(download, { download = it }, colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
                Spacer(Modifier.height(10.dp))
                PillButton(
                    if (selected.isEmpty()) stringResource(R.string.apple_pick_some)
                    else resources.getQuantityString(R.plurals.apple_import_n, selected.size, selected.size),
                    Icons.Rounded.Download, ::startImport, Modifier.fillMaxWidth(), filled = true, enabled = selected.isNotEmpty(),
                )
            }
        }
    }

    /** Titre de section, avec « Tout / Aucun » pour cette section. */
    @Composable
    private fun SectionHeader(title: String, items: List<ApplePlaylist>?) {
        val c = Melo.colors
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (!items.isNullOrEmpty()) {
                val ids = items.mapTo(HashSet()) { it.id }
                val allOn = selected.containsAll(ids)
                TextButton(onClick = { selected = if (allOn) selected - ids else selected + ids }) {
                    Text(stringResource(if (allOn) R.string.select_none else R.string.select_all), color = c.accent)
                }
            }
        }
    }

    @Composable
    private fun ChoiceRow(p: ApplePlaylist) {
        val c = Melo.colors
        val on = p.id in selected
        Column(Modifier.fillMaxWidth().clickable { selected = if (on) selected - p.id else selected + p.id }.padding(start = 16.dp)) {
            Row(Modifier.height(68.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SelectionMark(on)
                Spacer(Modifier.width(12.dp))
                if (p.kind == ApplePlaylist.Kind.ALL_SONGS) {
                    Box(Modifier.size(50.dp).clip(RoundedCornerShape(8.dp)).background(c.accent), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = c.onAccent)
                    }
                } else RemoteArtwork(p.artworkUrl, 50.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, color = c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = when (p.kind) {
                        ApplePlaylist.Kind.ALBUM -> p.artist
                        ApplePlaylist.Kind.ALL_SONGS -> stringResource(R.string.apple_all_songs_sub)
                        else -> ""
                    }
                    if (sub.isNotBlank()) Text(sub, color = c.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = c.separator)
        }
    }

    @Composable
    private fun Importing(s: Step.Importing) {
        val c = Melo.colors
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding().padding(28.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = c.accent)
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.apple_importing, s.index, s.count), color = c.textSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
            Text(s.playlist, color = c.text, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            Text(s.detail, color = c.textSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(14.dp))
            val f = s.fraction
            if (f != null) LinearProgressIndicator({ f }, Modifier.fillMaxWidth(), color = c.accent, trackColor = c.surface)
            else LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent, trackColor = c.surface)
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.apple_keep_open), color = c.textSecondary, fontSize = 13.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            // Les playlists déjà terminées restent dans la bibliothèque ; la session Apple est effacée
            TextButton(onClick = { finish() }) { Text(stringResource(R.string.apple_stop), color = c.accent) }
        }
    }

    @Composable
    private fun Done(s: Step.Done) {
        val c = Melo.colors
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding()) {
            LazyColumn(Modifier.weight(1f).padding(horizontal = 24.dp)) {
                item {
                    Spacer(Modifier.height(40.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = c.accent, modifier = Modifier.size(64.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.apple_done_title), color = c.text, style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    Text(
                        resources.getQuantityString(R.plurals.apple_done_playlists, s.playlists, s.playlists) + " · " +
                            resources.getQuantityString(R.plurals.n_titles, s.tracks, s.tracks),
                        color = c.textSecondary, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                    if (s.downloading > 0) {
                        Text(resources.getQuantityString(R.plurals.apple_done_downloading, s.downloading, s.downloading),
                            color = c.textSecondary, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    Text(stringResource(R.string.apple_done_logged_out), color = c.textSecondary, fontSize = 13.sp,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
                    if (s.playlists > 0 && s.tracks == 0) {
                        Text(stringResource(R.string.apple_done_empty), color = c.accent, fontSize = 14.sp,
                            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
                    }
                    if (s.notFound.isNotEmpty()) {
                        Spacer(Modifier.height(20.dp))
                        Text(stringResource(R.string.import_not_found, s.notFound.size), color = c.text, fontSize = 15.sp)
                        Spacer(Modifier.height(6.dp))
                    }
                }
                items(s.notFound.take(100)) { Text("• $it", color = c.textSecondary, fontSize = 13.sp) }
            }
            PillButton(stringResource(R.string.apple_done_action), null, {
                setResult(RESULT_OK); finish()
            }, Modifier.padding(20.dp).fillMaxWidth(), filled = true)
        }
    }

    @Composable
    private fun Failed(message: String) {
        val c = Melo.colors
        Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center) {
            Text(message, color = c.text, fontSize = 16.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            PillButton(stringResource(R.string.ok), null, { finish() }, Modifier.fillMaxWidth(), filled = true)
        }
    }

    private companion object {
        val HINT_HEIGHT = 64.dp
        val FOUND_BAR_HEIGHT = 76.dp
        const val READ_TIMEOUT_MS = 180_000L
        const val LIST_TIMEOUT_MS = 90_000L
        const val EMPTY_TIMEOUT_MS = 30_000L

        /**
         * Relais des réponses « bibliothèque » que la page reçoit (fetch et XHR) vers
         * MéloDyx. Rien d'autre n'est lu, rien n'est envoyé ailleurs.
         */
        val CAPTURE_SCRIPT = """
            (function(){
              if (window.__meloCapture) return; window.__meloCapture = true;
              function relay(u, t){
                try {
                  if (!u || String(u).indexOf('/me/library/') < 0 || !t) return;
                  if (window.MeloBridge) MeloBridge.postMessage(JSON.stringify({u: String(u), t: t}));
                } catch (e) {}
              }
              var f = window.fetch;
              if (f) window.fetch = function(input, init){
                return f.apply(this, arguments).then(function(r){
                  try {
                    var u = (typeof input === 'string') ? input : (input && input.url) || '';
                    if (String(u).indexOf('/me/library/') >= 0) r.clone().text().then(function(t){ relay(u, t); });
                  } catch (e) {}
                  return r;
                });
              };
              var open = XMLHttpRequest.prototype.open, send = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function(m, u){ this.__meloUrl = u; return open.apply(this, arguments); };
              XMLHttpRequest.prototype.send = function(){
                var x = this;
                x.addEventListener('load', function(){
                  try {
                    if (x.responseType === '' || x.responseType === 'text') relay(x.__meloUrl, x.responseText);
                    else if (x.responseType === 'json') relay(x.__meloUrl, JSON.stringify(x.response));
                  } catch (e) {}
                });
                return send.apply(this, arguments);
              };
            })();
        """.trimIndent()
    }
}
