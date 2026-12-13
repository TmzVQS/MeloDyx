package app.melo.ui

import app.melo.data.DeletedTracks
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.melo.MeloApp
import app.melo.R
import app.melo.account.AccountPlaylist
import app.melo.data.PlayStat
import app.melo.data.Backup
import app.melo.data.PlaylistSync
import app.melo.download.ImportQueue
import app.melo.data.SimilarArtist
import app.melo.data.SmartPlaylists
import app.melo.data.TrackEdit
import app.melo.data.SmartRules
import app.melo.download.Downloads
import app.melo.data.ImportException
import app.melo.data.LocalTrack
import app.melo.data.Match
import app.melo.data.PlaylistImport
import app.melo.data.SearchMode
import app.melo.data.SongRef
import app.melo.data.Track
import app.melo.data.UnsupportedLinkException
import app.melo.data.YouTubeRepo
import app.melo.data.PlaylistEntry
import app.melo.data.LocalPlaylist
import app.melo.data.Lyrics
import app.melo.data.AudioFormat
import app.melo.player.NowPlaying
import app.melo.update.Updater
import app.melo.data.Discover
import app.melo.data.OnlineAlbum
import app.melo.data.OnlineAlbumContent
import app.melo.data.LyricsRepo
import app.melo.player.PlayerConnection
import app.melo.download.Engine
import app.melo.net.Endpoints
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import app.melo.ui.screens.Album
import app.melo.data.LinkSource
import app.melo.data.M3uExport
import app.melo.data.AutoBackup
import app.melo.data.Recap
import app.melo.data.ListenBrainz
import app.melo.data.Concert
import app.melo.data.RecapCalculator
import app.melo.data.RecapPeriod
import app.melo.ui.screens.albumsOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException

/** Liste de morceaux en ligne (recherche, playlist, import) avec pagination. */
sealed interface ListState {
    data object Idle : ListState
    data class Loading(val done: Int = 0, val total: Int = 0) : ListState
    data class Error(val message: String) : ListState
    data class Ready(
        val title: String,
        val tracks: List<Track>,
        val hasMore: Boolean = false,
        val loadingMore: Boolean = false,
        /** Titres importés introuvables sur YouTube Music. */
        val notFound: List<String> = emptyList(),
        val isCollection: Boolean = false,
        /** Source de la collection, pour l'enregistrer comme playlist (et la resynchroniser). */
        val sourceKey: String? = null,
    ) : ListState
}

data class ResolvedEntry(val entry: PlaylistEntry, val local: LocalTrack?)

data class ResolvedPlaylist(val playlist: LocalPlaylist, val items: List<ResolvedEntry>) {
    val localTracks: List<LocalTrack> get() = items.mapNotNull { it.local }
    val sizeBytes: Long get() = items.sumOf { it.local?.sizeBytes ?: 0L }
    /** Titres absents du téléphone mais téléchargeables (lien YouTube connu). */
    val missing: List<Track> get() = items.filter { it.local == null }.mapNotNull { it.entry.toTrack() }
}

/** Pages de découverte, empilées (Artiste → Album → retour à l'artiste). */
sealed interface Route {
    data class Artist(val name: String) : Route
    /**
     * Album connu en ligne, ou à retrouver d'après un album de la bibliothèque.
     * [isPlaylist] : playlist YouTube Music (Parcourir), qu'on peut enregistrer.
     */
    data class Album(val album: OnlineAlbum?, val artist: String, val name: String, val isPlaylist: Boolean = false) : Route
    /** Playlists YouTube Music d'un genre, d'une humeur ou d'un classement. */
    data class Browse(val title: String, val query: String) : Route
    /** Tendances musicales du moment. */
    data object Trending : Route
    /** Playlist de la bibliothèque (y compris automatique), ouverte depuis l'accueil. */
    data class Playlist(val id: String) : Route
    /** Album de la bibliothèque. */
    data class LocalAlbum(val key: String) : Route
    /** Récap d'écoute. */
    data object Recap : Route
    /** Doublons de la bibliothèque. */
    data object Duplicates : Route
    /** Libérer de la place. */
    data object Cleanup : Route
    /** Playlist faite pour toi par ListenBrainz. */
    data class ForYouPlaylist(val id: String, val title: String) : Route
    /** Concerts de tes artistes et près de chez toi. */
    data object Concerts : Route
    /** Importer des playlists (YouTube, Apple Music, Spotify, Deezer, texte), ouvert depuis les réglages. */
    data object Import : Route
}

/** Une playlist ListenBrainz retrouvée sur YouTube Music. */
data class ForYouContent(val title: String, val tracks: List<Track>, val notFound: Int, val coverUrl: String?)

/** État d'un chargement en ligne. */
sealed interface Remote<out T> {
    data object Loading : Remote<Nothing>
    data class Ready<T>(val value: T) : Remote<T>
    data class Failed(val message: String) : Remote<Nothing>
}

/** Savoir si un morceau est déjà sur le téléphone (par identifiant, ou par titre + artiste). */
class DownloadedIndex(private val ids: Set<String>, private val keys: Set<String>) {
    fun contains(t: Track): Boolean =
        t.id in ids || key(t.title, t.artist) in keys || key(t.title, "") in keys

    companion object {
        fun key(title: String, artist: String) = PlaylistImport.norm(title) + "|" + PlaylistImport.norm(artist)
        fun keysOf(tracks: List<LocalTrack>): Set<String> =
            tracks.flatMapTo(HashSet()) { listOf(key(it.title, it.artist), key(it.title, "")) }
    }
}

@OptIn(FlowPreview::class)
class AppViewModel(application: Application) : AndroidViewModel(application) {
    /**
     * Bibliothèque : onglet, recherche et position dans chaque liste, gardés quand on ouvre une autre
     * page (un artiste, un album…) puis qu'on revient en arrière.
     */
    var libraryView: app.melo.ui.screens.LibView? = null
    var libraryFilter: String = ""
    val libraryScroll = HashMap<app.melo.ui.screens.LibView, Pair<Int, Int>>()


    private val app = application as MeloApp
    val prefs = app.prefs
    val library = app.library
    val downloads = app.downloads
    val account = app.account
    val player = app.player
    val engine = Engine.state
    val updater = app.updater

    private fun str(id: Int, vararg args: Any) = app.getString(id, *args)

    val downloaded: StateFlow<DownloadedIndex> =
        combine(downloads.downloadedIds, library.tracks) { ids, local ->
            DownloadedIndex(ids, DownloadedIndex.keysOf(local))
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, DownloadedIndex(emptySet(), emptySet()))

    init {
        // L'index des téléchargements suit les suppressions faites hors de l'appli.
        library.tracks.onEach { list ->
            if (library.loaded.value) downloads.pruneIndex(list.mapTo(HashSet()) { it.uri })
        }.flowOn(Dispatchers.IO).launchIn(viewModelScope)
    }

    // ---------------------------------------------------------------- Recherche

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    private val _search = MutableStateFlow<ListState>(ListState.Idle)
    val search: StateFlow<ListState> = _search.asStateFlow()

    private var searchResults: YouTubeRepo.Results? = null
    private var searchJob: Job? = null
    @Volatile private var lastSubmitted: String? = null

    init {
        _query.debounce(250).distinctUntilChanged().onEach { q ->
            // Pas de suggestions pour une recherche qui vient d'être lancée
            val list = if (q.length < 2 || q == lastSubmitted) emptyList() else YouTubeRepo.suggestions(q)
            _suggestions.value = if (_query.value == lastSubmitted) emptyList() else list
        }.launchIn(viewModelScope)
    }

    fun setQuery(q: String) { _query.value = q }
    fun setMode(m: SearchMode) {
        prefs.setSearchMode(m)
        if (_query.value.isNotBlank() && YouTubeRepo.extractLink(_query.value) == null) submitSearch()
    }

    fun clearSearch() {
        searchJob?.cancel()
        lastSubmitted = null
        _query.value = ""
        _suggestions.value = emptyList()
        _search.value = ListState.Idle
    }

    fun submitSearch(text: String = _query.value) {
        val q = text.trim()
        if (q.isEmpty()) return
        lastSubmitted = q
        _query.value = q
        _suggestions.value = emptyList()
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _search.value = ListState.Loading()
            val link = YouTubeRepo.extractLink(q)
            if (link != null && PlaylistImport.isExternalLink(link)) {
                importApple(link, _search)
                return@launch
            }
            try {
                val r = YouTubeRepo.search(q, prefs.searchMode.value)
                searchResults = r
                val collection = link != null && r.tracks.size > 1
                _search.value = ListState.Ready(
                    title = r.name, tracks = r.tracks, hasMore = r.hasMore,
                    isCollection = collection, sourceKey = if (collection) link else null,
                )
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _search.value = ListState.Error(describe(t))
            }
        }
    }

    fun loadMoreSearch() {
        val state = _search.value as? ListState.Ready ?: return
        val r = searchResults ?: return
        if (!state.hasMore || state.loadingMore) return
        _search.value = state.copy(loadingMore = true)
        viewModelScope.launch {
            try {
                val more = YouTubeRepo.more(r)
                searchResults = more
                val cur = _search.value as? ListState.Ready ?: return@launch
                _search.value = cur.copy(
                    tracks = (cur.tracks + more.tracks).distinctBy { it.id },
                    hasMore = more.hasMore, loadingMore = false,
                )
            } catch (t: Throwable) {
                (_search.value as? ListState.Ready)?.let { _search.value = it.copy(loadingMore = false, hasMore = false) }
            }
        }
    }

    // ---------------------------------------------------------- Playlists / import

    private val _playlists = MutableStateFlow<List<AccountPlaylist>?>(null)
    val playlists: StateFlow<List<AccountPlaylist>?> = _playlists.asStateFlow()

    private val _playlistsError = MutableStateFlow<String?>(null)
    val playlistsError: StateFlow<String?> = _playlistsError.asStateFlow()

    private val _detail = MutableStateFlow<ListState>(ListState.Idle)
    /** Contenu de la playlist ouverte (compte YouTube ou import). */
    val detail: StateFlow<ListState> = _detail.asStateFlow()

    fun refreshPlaylists() {
        if (!account.loggedIn.value) { _playlists.value = null; return }
        _playlistsError.value = null
        viewModelScope.launch {
            try {
                _playlists.value = account.playlists(str(R.string.playlist_liked))
            } catch (t: Throwable) {
                _playlistsError.value = describe(t)
            }
        }
    }

    fun openAccountPlaylist(p: AccountPlaylist) {
        _detail.value = ListState.Loading()
        viewModelScope.launch {
            _detail.value = try {
                ListState.Ready(p.title, account.playlistTracks(p.id), isCollection = true, sourceKey = "yt-playlist:${p.id}")
            } catch (t: Throwable) {
                ListState.Error(describe(t))
            }
        }
    }

    fun importFromAppleLink(link: String) {
        viewModelScope.launch { importApple(link.trim(), _detail) }
    }

    fun importFromText(text: String, name: String) {
        val playlist = PlaylistImport.fromText(text)
        if (playlist.songs.isEmpty()) return
        viewModelScope.launch {
            val key = if (name.isBlank()) "text:${System.currentTimeMillis()}" else "text:" + PlaylistImport.norm(name)
            matchInto(name.ifBlank { str(R.string.import_text_title) }, playlist.songs, _detail, key)
        }
    }

    /** Import d'un lien partagé Apple Music, Spotify ou Deezer. */
    private suspend fun importApple(link: String, into: MutableStateFlow<ListState>) {
        into.value = ListState.Loading()
        val source = PlaylistImport.sourceOf(link)
        try {
            val p = PlaylistImport.fromExternal(link)
            if (p.truncated) {
                android.widget.Toast.makeText(app, str(R.string.import_spotify_truncated), android.widget.Toast.LENGTH_LONG).show()
            }
            matchInto(p.name.ifBlank { str(R.string.import_apple_title) }, p.songs, into, link)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            into.value = ListState.Error(
                when {
                    t !is ImportException -> describe(t)
                    source != LinkSource.APPLE -> str(R.string.err_import_link)
                    t.message == ImportException.LIBRARY -> str(R.string.err_import_apple_library)
                    else -> str(R.string.err_import_apple)
                }
            )
        }
    }

    private suspend fun matchInto(
        title: String, songs: List<SongRef>, into: MutableStateFlow<ListState>, sourceKey: String?,
    ) {
        into.value = ListState.Loading(0, songs.size)
        // Gardé actif en arrière-plan : on peut quitter l'appli pendant la recherche
        val matches: List<Match> = ImportQueue.keepAlive(app, str(R.string.import_notif_matching)) {
            PlaylistImport.match(songs) { done -> into.value = ListState.Loading(done, songs.size) }
        }
        app.notFound.record(sourceKey, title, matches.filter { it.track == null }.map { it.ref },
            matches.filter { it.track != null }.map { it.ref })
        into.value = ListState.Ready(
            title = title,
            tracks = matches.mapNotNull { it.track }.distinctBy { it.id },
            notFound = matches.filter { it.track == null }.map { m ->
                listOf(m.ref.artist, m.ref.title).filter { it.isNotBlank() }.joinToString(" - ")
            },
            isCollection = true,
            sourceKey = sourceKey,
        )
    }

    fun closeDetail() { _detail.value = ListState.Idle }

    fun onLoggedIn() = refreshPlaylists()

    fun logout() {
        account.logout()
        _playlists.value = null
    }

    // ------------------------------------------------------------ Playlists de la bibliothèque

    val playlistsStore = app.playlists

    val savedSources: StateFlow<Set<String>> = app.playlists.all
        .map { list -> list.mapNotNullTo(HashSet()) { it.sourceKey } }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Correspondance titre de playlist → fichier du téléphone. */
    private class Resolver(local: List<LocalTrack>, private val downloads: Downloads) {
        private val byUri = local.associateBy { it.uri }
        private val byMediaId = local.associateBy { it.id }
        private val byKey = HashMap<String, LocalTrack>().apply {
            local.forEach { t ->
                putIfAbsent(DownloadedIndex.key(t.title, t.artist), t)
                putIfAbsent(DownloadedIndex.key(t.title, ""), t)
            }
        }
        fun resolve(e: PlaylistEntry): LocalTrack? = e.localMediaId?.let(byMediaId::get)
            ?: (if (e.isLocalOnly) null else downloads.uriOf(e.id)?.let(byUri::get))
            ?: byKey[DownloadedIndex.key(e.title, e.artist)] ?: byKey[DownloadedIndex.key(e.title, "")]
    }

    /** Identifiant d'historique et de favori d'un fichier (lien YouTube connu, sinon « local:… »). */
    private fun entryIdOf(t: LocalTrack) = downloads.idOf(t.uri) ?: "${PlaylistEntry.LOCAL_PREFIX}${t.id}"

    /** Écoutes d'un fichier (par son lien YouTube ou son identifiant local). */
    private fun statOf(t: LocalTrack, stats: Map<String, PlayStat>): PlayStat? =
        stats[entryIdOf(t)] ?: stats["${PlaylistEntry.LOCAL_PREFIX}${t.id}"]

    /** Playlists avec, pour chaque titre, le fichier local s'il est déjà téléchargé. */
    val localPlaylists: StateFlow<List<ResolvedPlaylist>> =
        combine(app.playlists.all, library.tracks, downloads.downloadedIds, app.history.stats) { lists, local, _, stats ->
            val r = Resolver(local, downloads)
            val favs = lists.firstOrNull { it.isFavorites }?.entries?.mapTo(HashSet()) { it.id } ?: emptySet()
            lists.map { p ->
                val smart = p.smart
                if (smart != null) {
                    val tracks = SmartPlaylists.evaluate(smart, local, statOf = { statOf(it, stats) },
                        isFavorite = { entryIdOf(it) in favs || "${PlaylistEntry.LOCAL_PREFIX}${it.id}" in favs })
                    // Deux fichiers du même titre (ex. Opus + MP3) : une seule ligne
                    ResolvedPlaylist(p, tracks.map { ResolvedEntry(entryOf(it), it) }.distinctBy { it.entry.id })
                } else {
                    ResolvedPlaylist(p, p.entries.map { e -> ResolvedEntry(e, r.resolve(e)) })
                }
            }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Playlists automatiques : écoutés récemment, les plus écoutés, ajoutés récemment. */
    val autoPlaylists: StateFlow<List<ResolvedPlaylist>> =
        combine(library.tracks, downloads.downloadedIds, app.history.stats) { local, _, stats ->
            val r = Resolver(local, downloads)
            val size = SmartPlaylists.AUTO_SIZE
            fun fromStats(list: List<PlayStat>) = list.map { ResolvedEntry(it.entry, r.resolve(it.entry)) }
                // Titres sans fichier ni lien (fichier supprimé, origine inconnue) : inutiles ici
                .filter { it.local != null || it.entry.toTrack() != null }
            val values = stats.values
            listOf(
                ResolvedPlaylist(LocalPlaylist(SmartPlaylists.AUTO_RECENT, str(R.string.auto_recent), null, emptyList(), 0),
                    fromStats(values.sortedByDescending { it.lastPlayed }.take(size * 2))),
                ResolvedPlaylist(LocalPlaylist(SmartPlaylists.AUTO_TOP, str(R.string.auto_top), null, emptyList(), 0),
                    fromStats(values.sortedWith(compareByDescending<PlayStat> { it.count }.thenByDescending { it.lastPlayed }).take(size))),
                ResolvedPlaylist(LocalPlaylist(SmartPlaylists.AUTO_ADDED, str(R.string.auto_added), null, emptyList(), 0),
                    local.sortedByDescending { it.dateAdded }.map { ResolvedEntry(entryOf(it), it) }.distinctBy { it.entry.id }.take(size)),
            )
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Nombre d'écoutes de chaque fichier du téléphone (pour l'affichage). */
    fun playCount(t: LocalTrack): Int = statOf(t, app.history.stats.value)?.count ?: 0

    val historyStats = app.history.stats

    private val _recap = MutableStateFlow<Recap?>(null)
    /** Dernier récap calculé (pour la période demandée). */
    val recap: StateFlow<Recap?> = _recap.asStateFlow()
    private var recapJob: Job? = null

    /** Calcule le récap d'une période, hors du fil d'affichage (lecture du journal sur le disque). */
    fun loadRecap(period: RecapPeriod) {
        recapJob?.cancel()
        recapJob = viewModelScope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.Default) {
                // Tout le journal : il sert aussi à estimer les écoutes plus anciennes
                val log = app.history.listens()
                RecapCalculator.compute(period, log, app.history.stats.value.values, library.tracks.value, idOfLocal = { downloads.idOf(it.uri) })
            }
            _recap.value = r
        }
    }
    fun clearHistory() = app.history.clear()

    /** Efface les écoutes depuis [from] (0 = tout) ; [done] reçoit le nombre d'écoutes effacées. */
    fun clearHistorySince(from: Long, done: (Int) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val n = app.history.clearSince(from)
            withContext(Dispatchers.Main) { done(n) }
        }
    }

    /** Nombre d'écoutes depuis [from], lu sur le disque. */
    suspend fun listensSince(from: Long): Int = withContext(Dispatchers.IO) { app.history.listens(from = from).size }

    /** Albums de la bibliothèque, calculés une fois par changement (hors du fil d'affichage). */
    val albums: StateFlow<List<Album>> = library.tracks
        .map { albumsOf(it) }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * Pochette d'un artiste (premier de ses morceaux sur le téléphone), indexée d'avance :
     * les mix de l'accueil et les listes d'artistes n'ont plus à parcourir toute la bibliothèque.
     */
    val artistArtwork: StateFlow<Map<String, android.net.Uri>> = library.tracks.map { list ->
        HashMap<String, android.net.Uri>().apply {
            list.forEach { t ->
                putIfAbsent(PlaylistImport.norm(LyricsRepo.mainArtist(t.artist)), t.uri)
                t.artist.split(",", "&", " x ", " feat. ", " ft. ").forEach { putIfAbsent(PlaylistImport.norm(it), t.uri) }
            }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    fun artworkOf(artist: String, index: Map<String, android.net.Uri>): android.net.Uri? =
        index[PlaylistImport.norm(LyricsRepo.mainArtist(artist))]

    /** Sorties récentes des artistes écoutés ou présents sur le téléphone. */
    val newReleases = app.newReleases.items

    /** Artistes les plus écoutés (pour les mix de l'accueil). */
    val topArtists: StateFlow<List<String>> = app.history.stats.map { stats ->
        stats.values.filter { it.entry.artist.isNotBlank() }
            .groupBy { PlaylistImport.norm(LyricsRepo.mainArtist(it.entry.artist)) }
            .values.map { g -> LyricsRepo.mainArtist(g.first().entry.artist) to g.sumOf { it.count } }
            .sortedByDescending { it.second }.take(8).map { it.first }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _libraryPlaylistsRequest = MutableStateFlow(0)
    /** Demande d'afficher Bibliothèque › Playlists (après un import). */
    val libraryPlaylistsRequest: StateFlow<Int> = _libraryPlaylistsRequest.asStateFlow()
    fun showLibraryPlaylists() { _libraryPlaylistsRequest.value++ }

    private val _libraryHomeRequest = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** « Bibliothèque » touchée de nouveau : on ferme la playlist, l'album ou le dossier ouvert. */
    val libraryHomeRequest: kotlinx.coroutines.flow.StateFlow<Int> = _libraryHomeRequest
    fun libraryHome() { _libraryHomeRequest.value++ }

    /**
     * Artistes les plus présents dans la bibliothèque (morceaux et playlists importées) :
     * de quoi proposer des mix avant même d'avoir écouté quoi que ce soit.
     */
    val libraryArtists: StateFlow<List<String>> =
        combine(library.tracks, app.playlists.all) { tracks, lists ->
            val names = tracks.map { it.artist } + lists.flatMap { p -> p.entries.map { it.artist } }
            names.filter { it.isNotBlank() }
                .groupBy { PlaylistImport.norm(LyricsRepo.mainArtist(it)) }
                .filterKeys { it.isNotBlank() }
                .values.sortedByDescending { it.size }
                .take(8).map { LyricsRepo.mainArtist(it.first()) }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        // Recalcul seulement quand les artistes ou les albums changent (regroupé), et au plus
        // une requête complète toutes les 12 h : rien ne tourne en boucle pendant les téléchargements
        @OptIn(FlowPreview::class)
        combine(topArtists, libraryArtists, albums, prefs.listenBrainzUser) { top, lib, al, lbUser -> listOf(top, lib, al, lbUser) }
            .debounce(3_000)
            .onEach {
                val artists = (topArtists.value + libraryArtists.value).distinctBy { PlaylistImport.norm(it) }
                val owned = albums.value.mapTo(HashSet()) { a -> PlaylistImport.norm(LyricsRepo.mainArtist(a.artist)) + "|" + PlaylistImport.norm(a.name) }
                // Nouveautés ListenBrainz seulement si le compte est connecté
                val token = prefs.listenBrainzToken.value
                val lbUser = if (token.isBlank()) "" else prefs.listenBrainzUser.value
                app.newReleases.refreshIfNeeded(artists, owned, lbUser, token)
            }
            .flowOn(Dispatchers.Default)
            .launchIn(viewModelScope)
    }

    // ---- Pour toi (ListenBrainz)

    /** Playlists faites pour toi par ListenBrainz (vide sans compte). */
    val forYou = app.forYou.items
    fun refreshForYou(force: Boolean = false) { viewModelScope.launch { app.forYou.refreshIfNeeded(force) } }

    /** Playlists déjà retrouvées sur YouTube Music (identifiant → contenu), le temps que l'appli tourne. */
    private val forYouCache = java.util.concurrent.ConcurrentHashMap<String, ForYouContent>()

    /** Titres d'une playlist ListenBrainz, cherchés sur YouTube Music ([onProgress] : titres traités, total). */
    suspend fun forYouContent(route: Route.ForYouPlaylist, onProgress: (Int, Int) -> Unit): Remote<ForYouContent> {
        forYouCache[route.id]?.let { return Remote.Ready(it) }
        return try {
            val token = prefs.listenBrainzToken.value
            val songs = kotlinx.coroutines.withContext(Dispatchers.IO) { ListenBrainz.playlistTracks(route.id, token) }
            onProgress(0, songs.size)
            val matches = PlaylistImport.match(songs.map { SongRef(it.title, it.artist) }) { done -> onProgress(done, songs.size) }
            val content = ForYouContent(
                title = route.title,
                tracks = matches.mapNotNull { it.track }.distinctBy { it.id },
                notFound = matches.count { it.track == null },
                coverUrl = songs.firstNotNullOfOrNull { it.coverUrl },
            )
            forYouCache[route.id] = content
            Remote.Ready(content)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Remote.Failed(describe(t))
        }
    }

    /** Enregistre une playlist ListenBrainz dans la bibliothèque (instantané : elle change chaque semaine). */
    fun saveForYou(route: Route.ForYouPlaylist, content: ForYouContent, download: Boolean) {
        // Daté : celle de la semaine suivante aura le même nom
        val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date())
        playlistsStore.saveImported("${content.title} · $date", LocalPlaylist.LB_SOURCE_PREFIX + route.id, content.tracks, autoDownload = download)
        if (download) downloadMissing(content.tracks)
    }

    // ---- Concerts (Ticketmaster)

    val concerts = app.concerts.state
    fun refreshConcerts(force: Boolean = false) { viewModelScope.launch { app.refreshConcerts(force) } }
    fun isConcertNearby(c: Concert) = app.concerts.isRelevant(c)

    // ---- Épinglés et dossiers

    val pins = prefs.pins
    fun togglePin(key: String) = prefs.togglePin(key)

    fun setFolder(playlistId: String, folder: String?) = playlistsStore.setFolder(playlistId, folder)
    fun renameFolder(from: String, to: String) = playlistsStore.renameFolder(from, to)
    fun removeFolder(name: String) = playlistsStore.removeFolder(name)

    // ---- Playlists intelligentes

    fun createSmartPlaylist(name: String, rules: SmartRules): String = playlistsStore.createSmart(name, rules).id
    fun updateSmartPlaylist(id: String, rules: SmartRules) = playlistsStore.updateSmart(id, rules)

    // ---- Synchronisation

    private val _syncing = MutableStateFlow<Set<String>>(emptySet())
    /** Playlists en cours de synchronisation. */
    val syncing: StateFlow<Set<String>> = _syncing.asStateFlow()

    fun setSyncOptions(id: String, autoSync: Boolean, autoDownload: Boolean) {
        playlistsStore.setSyncOptions(id, autoSync, autoDownload)
        // Téléchargement automatique activé : on complète tout de suite
        if (autoDownload) playlistsStore.all.value.firstOrNull { it.id == id }?.let { p ->
            if (!p.isSmart) downloadMissing(p.entries.mapNotNull { it.toTrack() })
        }
    }

    fun syncPlaylist(id: String) {
        val p = playlistsStore.all.value.firstOrNull { it.id == id } ?: return
        if (id in _syncing.value) return
        _syncing.value = _syncing.value + id
        viewModelScope.launch {
            val result = ImportQueue.keepAlive(app, str(R.string.sync_running)) {
                PlaylistSync.sync(p) { downloaded.value.contains(it) }
            }
            val msg = when (val r = result) {
                is PlaylistSync.Result.Done ->
                    if (r.added == 0) str(R.string.sync_up_to_date)
                    else app.resources.getQuantityString(R.plurals.sync_added, r.added, r.added)
                PlaylistSync.Result.NeedsLogin -> str(R.string.sync_needs_login)
                PlaylistSync.Result.NotSyncable -> str(R.string.sync_not_possible)
                is PlaylistSync.Result.Failed -> describe(r.error)
            }
            _syncing.value = _syncing.value - id
            android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    /** Appelé quand l'appli revient au premier plan : synchro des playlists dont c'est l'heure. */
    fun syncDuePlaylists() {
        viewModelScope.launch {
            // Rien à faire : on ne démarre pas de service pour rien
            if (PlaylistSync.anyDue()) runCatching {
                ImportQueue.keepAlive(app, str(R.string.sync_running)) {
                    PlaylistSync.syncDue { downloaded.value.contains(it) }
                }
            }
        }
    }

    // ---- Sauvegarde

    fun exportBackup(target: android.net.Uri) {
        viewModelScope.launch {
            val ok = runCatching { Backup.export(target) }.isSuccess
            android.widget.Toast.makeText(app, str(if (ok) R.string.backup_done else R.string.backup_failed), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun restoreBackup(source: android.net.Uri, merge: Boolean = false) {
        viewModelScope.launch {
            val msg = try {
                val r = Backup.restore(source, merge)
                str(R.string.restore_done, r.playlists, r.favorites, r.history, r.relinked)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                str(if (t is Backup.InvalidBackupException) R.string.restore_invalid else R.string.restore_failed)
            }
            android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // ---- Infos des morceaux

    /** Valeurs d'origine du fichier (avant les corrections). */
    fun originalOf(t: LocalTrack): LocalTrack = library.original(t.id) ?: t

    fun saveTrackEdit(t: LocalTrack, edit: TrackEdit) = app.edits.set(t.displayName, edit)
    fun resetTrackEdit(t: LocalTrack) = app.edits.reset(t.displayName)
    val trackCoverVersions = app.edits.coverVersions
    fun trackCover(t: LocalTrack) = app.edits.coverFile(t.displayName)
    fun setTrackCover(t: LocalTrack, image: android.net.Uri) {
        viewModelScope.launch {
            if (!app.edits.setCover(t.displayName, image)) {
                android.widget.Toast.makeText(app, str(R.string.cover_error), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun removeTrackCover(t: LocalTrack) = app.edits.removeCover(t.displayName)

    // ---- Égaliseur de volume

    val loudnessPending = app.loudness.pending

    /** Enregistre la collection affichée comme playlist de la bibliothèque. */
    fun saveCollection(s: ListState.Ready) {
        playlistsStore.saveImported(s.title.ifBlank { str(R.string.import_apple_title) }, s.sourceKey, s.tracks)
    }

    fun saveAndDownloadMissing(s: ListState.Ready) {
        // Télécharger toute la playlist : les titres ajoutés plus tard le seront aussi
        playlistsStore.saveImported(s.title.ifBlank { str(R.string.import_apple_title) }, s.sourceKey, s.tracks, autoDownload = true)
        downloadMissing(s.tracks)
    }

    /** Enregistre une playlist YouTube Music ouverte depuis Parcourir. */
    fun saveOnlinePlaylist(album: OnlineAlbum, tracks: List<Track>, download: Boolean) {
        playlistsStore.saveImported(album.name, album.url, tracks, autoDownload = download)
        if (download) downloadMissing(tracks)
    }

    /** Met la playlist à la corbeille (la pochette est gardée pour une éventuelle restauration). */
    fun deletePlaylist(id: String) {
        playlistsStore.delete(id)
        if ("pl:$id" in prefs.pins.value) prefs.togglePin("pl:$id")
    }

    // ---- Titres introuvables

    val notFound = app.notFound.items

    /** Recherche simple (pour retrouver soi-même un titre introuvable). */
    suspend fun searchTracks(query: String, mode: SearchMode): Remote<List<Track>> =
        remote { YouTubeRepo.search(query, mode).tracks }

    /**
     * Titre introuvable retrouvé à la main : ajouté à sa playlist (si elle existe),
     * téléchargé, et retiré de la liste. Renvoie le message à afficher.
     */
    fun resolveMissing(m: app.melo.data.MissingTrack, t: Track): String {
        val playlist = m.sourceKey?.let { key -> playlistsStore.all.value.firstOrNull { it.sourceKey == key } }
        if (playlist != null) addToPlaylist(playlist.id, listOf(entryOf(t)))
        // Import affiché mais pas encore enregistré : le titre choisi y est ajouté (et le sera à l'enregistrement)
        listOf(_detail, _search).forEach { flow ->
            (flow.value as? ListState.Ready)?.takeIf { m.sourceKey != null && it.sourceKey == m.sourceKey }?.let { st ->
                flow.value = st.copy(tracks = (st.tracks + t).distinctBy { it.id }, notFound = st.notFound.filter { it != m.label })
            }
        }
        if (!downloaded.value.contains(t)) download(t)
        app.notFound.remove(m.key)
        return if (playlist != null) str(R.string.missing_added_to, playlist.name) else str(R.string.missing_downloading)
    }

    fun dismissMissing(key: String) = app.notFound.remove(key)
    fun clearMissing(sourceKey: String?, all: Boolean) = app.notFound.clear(sourceKey, all)

    // ---- Corbeille

    val trash = playlistsStore.trash

    fun restoreDeletedPlaylist(id: String) = playlistsStore.restoreDeleted(id)

    /**
     * Morceaux du téléphone qui n'appartiennent qu'à ces playlists de la corbeille :
     * ni dans une autre playlist, ni en favori. Ce sont eux qu'on peut effacer pour libérer de la place.
     */
    fun filesOnlyIn(trashIds: Set<String>): List<LocalTrack> {
        val local = library.tracks.value
        val r = Resolver(local, downloads)
        val inTrash = trash.value.filter { it.id in trashIds }.flatMap { p -> p.entries.mapNotNull { r.resolve(it) } }
        val kept = localPlaylists.value.filter { !it.playlist.isSmart }.flatMapTo(HashSet()) { p -> p.localTracks.map { it.id } }
        return inTrash.filter { it.id !in kept }.distinctBy { it.id }
    }

    /** Supprime définitivement des playlists de la corbeille (et leurs pochettes). */
    fun purgeFromTrash(ids: Set<String>) {
        if (ids.size == trash.value.size && trash.value.all { it.id in ids }) playlistsStore.emptyTrash()
        else ids.forEach(playlistsStore::deleteForever)
        ids.forEach(app.covers::remove)
    }

    /**
     * Remet les titres retirés à la main. Ceux dont on ne connaît que l'identifiant
     * (retirés avant la 1.1.6) reviennent par une synchronisation avec la source.
     */
    fun restoreRemovedTracks(id: String) {
        val p = playlistsStore.all.value.firstOrNull { it.id == id } ?: return
        val back = playlistsStore.restoreRemoved(id)
        if (back > 0) {
            android.widget.Toast.makeText(app, app.resources.getQuantityString(R.plurals.restored_tracks, back, back),
                android.widget.Toast.LENGTH_SHORT).show()
        }
        if (p.canSync) syncPlaylist(id)
        else if (back == 0) android.widget.Toast.makeText(app, str(R.string.restored_none), android.widget.Toast.LENGTH_SHORT).show()
    }
    fun renamePlaylist(id: String, name: String) = playlistsStore.rename(id, name)

    /** Crée une playlist (vide ou avec des titres) et renvoie son identifiant. */
    fun createPlaylist(name: String, entries: List<PlaylistEntry> = emptyList()): String =
        playlistsStore.create(name, entries).id

    fun addToPlaylist(playlistId: String, entries: List<PlaylistEntry>): Int = playlistsStore.add(playlistId, entries)

    /** La file d'attente actuelle devient une playlist (fichiers du téléphone et titres en ligne). */
    fun saveQueueAsPlaylist(name: String) {
        val byId = library.tracks.value.associateBy { it.id }
        val entries = player.queue.value.mapNotNull { q ->
            when {
                q.mediaId.startsWith("local:") -> q.mediaId.removePrefix("local:").toLongOrNull()?.let(byId::get)?.let(::entryOf)
                q.mediaId.startsWith("yt:") -> PlaylistEntry(q.mediaId.removePrefix("yt:"), q.title, q.artist, 0, q.artworkUri?.toString())
                else -> null
            }
        }.distinctBy { it.id }
        if (entries.isEmpty()) return
        val clean = name.ifBlank { str(R.string.queue_title) }
        createPlaylist(clean, entries)
        android.widget.Toast.makeText(app, app.resources.getQuantityString(R.plurals.added_to_playlist, entries.size, entries.size, clean),
            android.widget.Toast.LENGTH_SHORT).show()
    }
    fun removeFromPlaylist(playlistId: String, entryIds: Set<String>) = playlistsStore.remove(playlistId, entryIds)
    fun reorderPlaylist(playlistId: String, orderedIds: List<String>) = playlistsStore.reorder(playlistId, orderedIds)

    fun entryOf(t: LocalTrack) = PlaylistEntry.of(t, downloads.idOf(t.uri))
    fun entryOf(t: Track) = PlaylistEntry.of(t)

    // ---- Favoris

    /** Identifiants des titres favoris (YouTube ou « local:… »). */
    val favoriteIds: StateFlow<Set<String>> = app.playlists.all
        .map { list -> list.first { it.isFavorites }.entries.mapTo(HashSet()) { it.id } }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    fun isFavorite(t: LocalTrack, favs: Set<String>): Boolean {
        val e = entryOf(t)
        return e.id in favs || "${PlaylistEntry.LOCAL_PREFIX}${t.id}" in favs
    }

    fun toggleFavorite(entry: PlaylistEntry) { playlistsStore.toggleFavorite(entry) }

    /** Identifiants possibles d'un morceau du téléphone dans les playlists (YouTube ou « local:… »). */
    fun idsOf(t: LocalTrack): Set<String> = setOf(entryOf(t).id, "${PlaylistEntry.LOCAL_PREFIX}${t.id}")

    /** Playlists (classiques, hors favoris et corbeille) qui contiennent déjà ce morceau. */
    fun playlistsContaining(ids: Set<String>): List<String> = app.playlists.all.value
        .filter { !it.isFavorites && !it.isSmart && it.deletedAt == 0L && it.entries.any { e -> e.id in ids } }
        .map { it.name }

    /** Favori du morceau en cours de lecture (local ou en ligne). */
    fun entryOfNowPlaying(now: NowPlaying): PlaylistEntry? {
        now.onlineTrack?.let { return entryOf(it) }
        val mediaId = now.mediaId.removePrefix("local:").toLongOrNull() ?: return null
        return library.tracks.value.firstOrNull { it.id == mediaId }?.let(::entryOf)
    }

    // ---- Sauvegarde automatique

    fun enableAutoBackup(tree: android.net.Uri) {
        viewModelScope.launch {
            val ok = AutoBackup.enable(tree)
            android.widget.Toast.makeText(app, str(if (ok) R.string.autobackup_done else R.string.autobackup_error), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun disableAutoBackup() = AutoBackup.disable()

    /** Sauvegarde automatique faite tout de suite (sans attendre le prochain passage quotidien). */
    fun autoBackupNow() {
        viewModelScope.launch {
            val ok = AutoBackup.runNow()
            android.widget.Toast.makeText(app, str(if (ok) R.string.autobackup_now_done else R.string.autobackup_error), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Export M3U

    fun exportPlaylistM3u(target: android.net.Uri, p: ResolvedPlaylist) {
        viewModelScope.launch {
            val n = runCatching { M3uExport.write(app, target, p.playlist.name, p.localTracks.distinctBy { it.id }) }.getOrNull()
            android.widget.Toast.makeText(app,
                if (n == null) str(R.string.m3u_error) else app.resources.getQuantityString(R.plurals.m3u_done, n, n),
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun exportAllM3u(tree: android.net.Uri) {
        viewModelScope.launch {
            val lists = localPlaylists.value.map { it.playlist.name to it.localTracks.distinctBy { t -> t.id } }
            val n = runCatching { M3uExport.writeAll(app, tree, lists) }.getOrNull()
            android.widget.Toast.makeText(app,
                if (n == null) str(R.string.m3u_error) else app.resources.getQuantityString(R.plurals.m3u_all_done, n, n),
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Doublons et nettoyage

    /** Plusieurs fichiers du même titre ; [keep] est celui qu'on propose de garder. */
    data class DuplicateGroup(val tracks: List<LocalTrack>, val keep: LocalTrack)

    /**
     * Même titre et même artiste (sans « (Remastered) » ni « feat. »), et durées à moins
     * de 4 s d'écart. On propose de garder le meilleur fichier : sans perte, puis au format
     * choisi, puis le meilleur débit.
     */
    suspend fun findDuplicates(): List<DuplicateGroup> = kotlinx.coroutines.withContext(Dispatchers.Default) {
        val target = prefs.format.value
        fun score(t: LocalTrack): Double = (if (t.isLossless) 1000.0 else 0.0) + (if (t.format == target) 500.0 else 0.0) +
            t.bitrateKbps + (if (downloads.idOf(t.uri) != null) 0.5 else 0.0)
        library.tracks.value
            .groupBy { PlaylistImport.norm(LyricsRepo.cleanTitle(it.title)) + "|" + PlaylistImport.norm(LyricsRepo.mainArtist(it.artist)) }
            .filterKeys { !it.startsWith("|") }
            .values.filter { it.size > 1 }
            .flatMap { same ->
                // Durées proches regroupées (une version live de 7 min n'est pas un doublon de l'originale)
                val sorted = same.sortedBy { it.durationMs }
                val clusters = mutableListOf(mutableListOf(sorted.first()))
                sorted.drop(1).forEach { t ->
                    if (t.durationMs - clusters.last().last().durationMs <= 4_000) clusters.last() += t else clusters += mutableListOf(t)
                }
                clusters.filter { it.size > 1 }
            }
            .map { g ->
                // À égalité (fichiers identiques) : le nom le plus court (sans « (copie) », « (1) »…), puis le plus ancien
                val order = compareByDescending<LocalTrack>(::score).thenBy { it.displayName.length }.thenBy { it.dateAdded }
                val sorted = g.sortedWith(order)
                DuplicateGroup(sorted, sorted.first())
            }
            .sortedBy { it.keep.title.lowercase() }
    }

    /** Avant d'effacer des doublons : playlists, favoris et historique passent sur le fichier gardé. */
    fun relinkTo(keep: LocalTrack, removed: List<LocalTrack>) {
        val keepId = entryOf(keep).id
        removed.forEach { r ->
            val oldIds = listOf("${PlaylistEntry.LOCAL_PREFIX}${r.id}", entryOf(r).id).distinct()
            oldIds.forEach { old ->
                if (old != keepId) { playlistsStore.relink(old, keepId); app.history.relink(old, keepId) }
            }
        }
    }

    /**
     * Morceaux qu'on peut effacer pour faire de la place : pas écoutés depuis [months] mois
     * (ou jamais, et ajoutés avant), dans aucune playlist (favoris compris). Les plus lourds d'abord.
     */
    suspend fun cleanupCandidates(months: Int): List<LocalTrack> = kotlinx.coroutines.withContext(Dispatchers.Default) {
        val cutoffMs = System.currentTimeMillis() - months * 30L * 24 * 3600 * 1000
        val stats = app.history.stats.value
        val kept = localPlaylists.value.filter { !it.playlist.isSmart }.flatMapTo(HashSet()) { p -> p.localTracks.map { it.id } }
        library.tracks.value.filter { t ->
            t.id !in kept && t.dateAdded * 1000 < cutoffMs && (statOf(t, stats)?.lastPlayed ?: 0L) < cutoffMs
        }.sortedByDescending { it.sizeBytes }
    }

    // ---- Suppression groupée

    /** Supprime des fichiers ; renvoie ceux qui demandent une confirmation d'Android. */
    suspend fun deleteTracks(list: List<LocalTrack>): List<LocalTrack> {
        val refused = library.deleteMany(list)
        val refusedIds = refused.mapTo(HashSet()) { it.id }
        val gone = list.filter { it.id !in refusedIds }
        val goneIds = gone.mapTo(HashSet()) { it.id }
        DeletedTracks.record(gone, library.tracks.value.filter { it.id !in goneIds })
        list.filter { it.id !in refusedIds }.forEach { downloads.forget(it.uri) }
        return refused
    }

    fun forgetDeleted(list: List<LocalTrack>) { val ids = list.mapTo(HashSet()) { it.id }; DeletedTracks.record(list, library.tracks.value.filter { it.id !in ids }); list.forEach { downloads.forget(it.uri) }; library.refresh() }

    // ---- File d'attente

    fun playNext(list: List<LocalTrack>) = player.playNextLocal(list)
    fun addToQueue(list: List<LocalTrack>) = player.addToQueueLocal(list)
    fun playNextOnline(t: Track) = player.playNextOnline(listOf(t))
    fun addToQueueOnline(t: Track) = player.addToQueueOnline(listOf(t))

    // ------------------------------------------------------------ Paroles

    suspend fun lyricsFor(title: String, artist: String, durationSec: Long): Lyrics? =
        app.lyrics.get(title, artist, durationSec, allowNetwork = prefs.lyricsEnabled.value)

    // ------------------------------------------------------------ Stockage

    data class FormatStat(val format: AudioFormat?, val count: Int, val bytes: Long)
    data class Storage(val tracks: Int, val bytes: Long, val freeBytes: Long, val byFormat: List<FormatStat> = emptyList())

    val storage: StateFlow<Storage> = library.tracks.map { list ->
        val free = runCatching {
            android.os.StatFs(android.os.Environment.getExternalStorageDirectory().path).availableBytes
        }.getOrDefault(0L)
        val byFormat = list.groupBy { it.format }
            .map { (f, l) -> FormatStat(f, l.size, l.sumOf { it.sizeBytes }) }
            .sortedByDescending { it.count }
        Storage(list.size, list.sumOf { it.sizeBytes }, free, byFormat)
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, Storage(0, 0, 0))

    // ------------------------------------------------------------ Changement de format

    /**
     * Morceaux qui ne sont pas au format choisi.
     * - [replaceable] : téléchargés par Mélo (lien YouTube connu) → re-téléchargeables au bon format ;
     * - [notReplaceable] : origine inconnue (ex. installation précédente) → laissés tels quels.
     */
    data class FormatMismatch(val replaceable: List<Pair<LocalTrack, String>>, val orphans: List<LocalTrack>) {
        val notReplaceable get() = orphans.size
    }

    val formatMismatch: StateFlow<FormatMismatch> =
        combine(library.tracks, prefs.format, downloads.downloadedIds) { list, target, _ ->
            // Les fichiers ajoutés à la main (FLAC, WAV, ALAC…) ne sont jamais proposés au remplacement
            val others = list.filter { it.format != null && it.format != target && !it.isLossless }
            val ids = downloads.idsByUri()
            val withId = others.mapNotNull { t -> ids[t.uri.toString()]?.let { t to it } }
            val known = withId.mapTo(HashSet()) { it.first.id }
            FormatMismatch(withId, others.filter { it.id !in known })
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, FormatMismatch(emptyList(), emptyList()))

    private val _rematch = MutableStateFlow<ListState.Loading?>(null)
    /** Progression de la recherche des morceaux sans lien YouTube connu. */
    val rematch: StateFlow<ListState.Loading?> = _rematch.asStateFlow()

    /**
     * Morceaux d'origine inconnue : on les retrouve sur YouTube Music par titre et
     * artiste (comme un import), puis on les remplace au format choisi.
     * Renvoie le nombre de morceaux introuvables.
     */
    fun rematchAndReplaceOrphans() {
        val orphans = formatMismatch.value.orphans
        if (orphans.isEmpty() || _rematch.value != null) return
        viewModelScope.launch {
            _rematch.value = ListState.Loading(0, orphans.size)
            val refs = orphans.map { SongRef(it.title, it.artist) }
            val matches = ImportQueue.keepAlive(app, str(R.string.import_notif_matching)) {
                PlaylistImport.match(refs) { done -> _rematch.value = ListState.Loading(done, orphans.size) }
            }
            matches.forEachIndexed { i, m ->
                val local = orphans[i]
                m.track?.let { downloads.enqueue(it, replace = local.uri) }
            }
            _rematch.value = null
            _rematchMissed.value = matches.count { it.track == null }
        }
    }

    private val _rematchMissed = MutableStateFlow<Int?>(null)
    val rematchMissed: StateFlow<Int?> = _rematchMissed.asStateFlow()

    /** Identifiant YouTube d'un morceau local, s'il a été téléchargé par Mélo. */
    fun youtubeIdOf(t: LocalTrack): String? = downloads.idOf(t.uri)

    /** Re-télécharge un morceau au format choisi ; l'ancien fichier est supprimé ensuite. */
    fun replaceWithCurrentFormat(t: LocalTrack) {
        val id = downloads.idOf(t.uri) ?: return
        downloads.enqueue(localToTrack(t, id), replace = t.uri)
    }

    fun replaceAllWithCurrentFormat() {
        formatMismatch.value.replaceable.forEach { (t, id) -> downloads.enqueue(localToTrack(t, id), replace = t.uri) }
    }

    private fun localToTrack(t: LocalTrack, id: String) =
        Track(id, Endpoints.watch(id), t.title, t.artist, t.durationMs / 1000, null)

    // ------------------------------------------------------------ Navigation de découverte

    private val _routes = MutableStateFlow<List<Route>>(emptyList())
    val routes: StateFlow<List<Route>> = _routes.asStateFlow()

    fun open(route: Route) { _routes.value = _routes.value + route }
    fun back() { _routes.value = _routes.value.dropLast(1) }
    fun closeRoutes() { _routes.value = emptyList() }

    // ------------------------------------------------------------ Pochettes de playlist

    val coverVersions = app.covers.versions
    fun coverFile(playlistId: String) = app.covers.file(playlistId)
    fun setCover(playlistId: String, image: android.net.Uri) {
        viewModelScope.launch {
            if (!app.covers.set(playlistId, image)) {
                android.widget.Toast.makeText(app, str(R.string.cover_error), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun removeCover(playlistId: String) = app.covers.remove(playlistId)

    /**
     * Pochette d'un album de la bibliothèque comme pochette de playlist : celle choisie dans
     * MéloDyx pour un de ses titres si elle existe, sinon la première pochette intégrée aux fichiers.
     */
    fun setCoverFromAlbum(playlistId: String, album: Album) {
        viewModelScope.launch {
            val bytes = kotlinx.coroutines.withContext(Dispatchers.IO) {
                album.tracks.firstNotNullOfOrNull { t -> app.edits.coverFile(t.displayName)?.let { f -> runCatching { f.readBytes() }.getOrNull() } }
                    ?: album.tracks.firstNotNullOfOrNull { t -> embeddedPicture(t.uri) }
            }
            if (bytes == null || !app.covers.setFromImageBytes(playlistId, bytes)) {
                android.widget.Toast.makeText(app, str(R.string.cover_album_none), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun embeddedPicture(uri: android.net.Uri): ByteArray? = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try { r.setDataSource(app, uri); r.embeddedPicture } finally { r.release() }
    }.getOrNull()

    // ------------------------------------------------------------ Lecture mixte

    /** Fichier du téléphone correspondant à un titre en ligne (par lien, sinon titre + artiste). */
    fun localFor(t: Track): LocalTrack? {
        val local = library.tracks.value
        downloads.uriOf(t.id)?.let { uri -> local.firstOrNull { it.uri == uri }?.let { return it } }
        val k1 = DownloadedIndex.key(t.title, t.artist)
        return local.firstOrNull { DownloadedIndex.key(it.title, it.artist) == k1 }
    }

    private fun sourcesOf(tracks: List<Track>) = tracks.map { t ->
        localFor(t)?.let { PlayerConnection.Source.Local(it) } ?: PlayerConnection.Source.Online(t)
    }

    /** Lit des titres en privilégiant les fichiers déjà téléchargés (hors ligne, sans data). */
    fun playPreferLocal(tracks: List<Track>, start: Int, shuffle: Boolean = false) =
        player.playSources(sourcesOf(tracks), start, shuffle)

    fun playNowPreferLocal(t: Track) = player.playNowSources(sourcesOf(listOf(t)))
    fun queuePreferLocal(t: Track) = player.appendSources(sourcesOf(listOf(t)))

    // ------------------------------------------------------------ Recommandations

    private val _recos = MutableStateFlow<Remote<List<Track>>?>(null)
    /** Titres dans le même esprit que celui en cours (radio YouTube Music). */
    val recommendations: StateFlow<Remote<List<Track>>?> = _recos.asStateFlow()
    private var recoJob: Job? = null
    private var recoSeedFor: String? = null
    private var autoplayedSeed: String? = null

    private suspend fun seedIdFor(n: NowPlaying): String? {
        n.onlineTrack?.let { return it.id }
        val mediaId = n.mediaId.removePrefix("local:").toLongOrNull() ?: return null
        val local = library.tracks.value.firstOrNull { it.id == mediaId } ?: return null
        return downloads.idOf(local.uri) ?: Discover.songIdFor(local.title, local.artist)
    }

    private fun loadRecommendations(n: NowPlaying) {
        if (recoSeedFor == n.mediaId && _recos.value is Remote.Ready) return
        recoSeedFor = n.mediaId
        recoJob?.cancel()
        recoJob = viewModelScope.launch {
            delay(600) // on attend que le morceau soit vraiment choisi (sauts rapides)
            _recos.value = Remote.Loading
            _recos.value = try {
                val seed = seedIdFor(n) ?: throw java.io.IOException()
                Remote.Ready(Discover.radio(seed))
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Remote.Failed(describe(t))
            }
        }
    }

    init {
        // Recommandations du morceau en cours + lecture automatique en fin de file
        player.now.onEach { n -> if (n != null) loadRecommendations(n) }.launchIn(viewModelScope)
        combine(player.queue, player.currentIndex, _recos, prefs.autoplay) { q, i, r, auto -> listOf(q, i, r, auto) }
            .onEach {
                val q = player.queue.value
                val i = player.currentIndex.value
                val r = _recos.value as? Remote.Ready ?: return@onEach
                if (!prefs.autoplay.value || q.isEmpty() || i != q.lastIndex) return@onEach
                val seed = recoSeedFor ?: return@onEach
                if (autoplayedSeed == seed) return@onEach
                autoplayedSeed = seed
                val inQueue = q.mapTo(HashSet()) { it.mediaId.removePrefix("yt:") }
                val next = r.value.filter { it.id !in inQueue }.take(AUTOPLAY_BATCH)
                if (next.isNotEmpty()) player.appendSources(sourcesOf(next))
            }.launchIn(viewModelScope)
    }

    // ------------------------------------------------------------ Artiste et album en ligne

    /** Morceaux du téléphone d'un artiste (artiste principal ou invité). */
    fun localTracksOf(artist: String): List<LocalTrack> {
        val a = PlaylistImport.norm(LyricsRepo.mainArtist(artist))
        return library.tracks.value.filter { t ->
            PlaylistImport.norm(LyricsRepo.mainArtist(t.artist)) == a ||
                t.artist.split(",", "&", " x ", " feat. ", " ft. ").any { PlaylistImport.norm(it) == a }
        }
    }

    suspend fun artistAlbums(artist: String): Remote<List<OnlineAlbum>> = try {
        Remote.Ready(Discover.artistAlbums(artist))
    } catch (t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        Remote.Failed(describe(t))
    }

    suspend fun albumContent(route: Route.Album): Remote<OnlineAlbumContent> = try {
        val album = route.album ?: Discover.findAlbum(route.artist, route.name)
            ?: throw AlbumNotFoundException()
        Remote.Ready(Discover.albumContent(album))
    } catch (t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        Remote.Failed(if (t is AlbumNotFoundException) str(R.string.album_not_found) else describe(t))
    }

    suspend fun topSongs(artist: String): Remote<List<Track>> = remote { Discover.topSongs(artist) }

    suspend fun similarArtists(artist: String, seeds: List<Track>): Remote<List<SimilarArtist>> =
        remote { Discover.similarArtists(artist, seeds) }

    suspend fun browsePlaylists(query: String): Remote<List<OnlineAlbum>> = remote { Discover.browsePlaylists(query) }

    suspend fun trendingMusic(): Remote<List<Track>> = remote { Discover.trendingMusic() }

    private suspend fun <T> remote(block: suspend () -> T): Remote<T> = try {
        Remote.Ready(block())
    } catch (t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        Remote.Failed(describe(t))
    }

    /** Radio d'un artiste : son titre le plus connu puis la sélection qui le prolonge. */
    fun playArtistRadio(artist: String) {
        viewModelScope.launch {
            try {
                val seed = Discover.songIdFor("", artist) ?: return@launch
                val radio = Discover.radio(seed)
                if (radio.isNotEmpty()) playPreferLocal(radio, 0)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                android.widget.Toast.makeText(app, describe(t), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Morceau de la bibliothèque en cours de lecture (pour « Voir l'album »). */
    fun localNowPlaying(n: NowPlaying): LocalTrack? {
        val id = n.mediaId.removePrefix("local:").toLongOrNull() ?: return null
        return library.tracks.value.firstOrNull { it.id == id }
    }

    // ------------------------------------------------------------ Actions

    fun play(tracks: List<Track>, index: Int) = player.playOnline(tracks, index)

    fun download(t: Track) = downloads.enqueue(t)

    /** Télécharge seulement ce qui n'est pas déjà sur le téléphone. */
    fun downloadMissing(tracks: List<Track>) {
        val idx = downloaded.value
        downloads.enqueueAll(tracks.filterNot { idx.contains(it) })
    }

    fun playLocal(list: List<LocalTrack>, index: Int, shuffle: Boolean = false) = player.playLocal(list, index, shuffle)

    /**
     * Lit des titres de playlist ou d'historique : fichier du téléphone si présent,
     * sinon en ligne. Les titres sans fichier ni lien sont sautés.
     */
    fun playResolved(items: List<ResolvedEntry>, index: Int, shuffle: Boolean = false) {
        val sources = ArrayList<PlayerConnection.Source>()
        var start = 0
        items.forEachIndexed { i, e ->
            val s = e.local?.let { PlayerConnection.Source.Local(it) } ?: e.entry.toTrack()?.let { PlayerConnection.Source.Online(it) }
            if (s != null) {
                if (i == index) start = sources.size
                sources += s
            } else if (i == index) start = sources.size
        }
        if (sources.isEmpty()) return
        player.playSources(sources, start.coerceAtMost(sources.lastIndex), shuffle)
    }

    /**
     * Aléatoire intelligent : la playlist en ordre aléatoire, avec de temps en temps
     * (un titre sur quatre) un titre recommandé dans le même esprit, écouté en ligne.
     * La lecture démarre tout de suite ; les recommandations arrivent dès qu'elles sont prêtes.
     */
    fun smartShuffle(items: List<ResolvedEntry>) {
        val base = items.mapNotNull { e ->
            e.local?.let { PlayerConnection.Source.Local(it) } ?: e.entry.toTrack()?.let { PlayerConnection.Source.Online(it) }
        }.shuffled()
        if (base.isEmpty()) return
        player.playSources(base, 0, shuffle = false)
        val firstId = when (val f = base.first()) {
            is PlayerConnection.Source.Local -> "local:${f.track.id}"
            is PlayerConnection.Source.Online -> "yt:${f.track.id}"
        }
        val count = base.size
        val wanted = count / 3
        if (wanted == 0) return
        viewModelScope.launch {
            val recos = kotlinx.coroutines.withContext(Dispatchers.IO) {
                val knownIds = items.mapTo(HashSet()) { it.entry.id }
                val knownKeys = items.mapTo(HashSet()) { DownloadedIndex.key(it.entry.title, LyricsRepo.mainArtist(it.entry.artist)) }
                // Quelques titres de la playlist servent de point de départ (lien YouTube connu, sinon recherché)
                // (8 essais au plus : jamais une recherche par titre d'une grosse playlist)
                val seeds = ArrayList<String>()
                for (e in items.shuffled().take(8)) {
                    if (seeds.size >= 3) break
                    val id = if (!e.entry.isLocalOnly) e.entry.id
                        else runCatching { Discover.songIdFor(e.entry.title, e.entry.artist) }.getOrNull()
                    if (id != null) seeds += id
                }
                seeds.flatMap { s -> runCatching { Discover.radio(s) }.getOrDefault(emptyList()) }
                    .filter { t -> t.id !in knownIds && DownloadedIndex.key(t.title, LyricsRepo.mainArtist(t.artist)) !in knownKeys }
                    .distinctBy { it.id }
                    .shuffled()
                    .take(wanted)
            }
            if (recos.isEmpty()) return@launch
            // Après chaque groupe de 3 titres de la playlist : index final 3, 7, 11…
            val inserts = recos.mapIndexed { k, t -> (3 * (k + 1) + k) to (PlayerConnection.Source.Online(t) as PlayerConnection.Source) }
            player.insertSourcesIfUnchanged(firstId, count, inserts)
        }
    }

    // ------------------------------------------------------------ Mises à jour de Mélo

    fun checkAppUpdate() { viewModelScope.launch { app.updater.check() } }

    fun installAppUpdate(release: Updater.Release) {
        // Rassure : rien n'est perdu, tout reprend après l'installation
        val pending = downloads.items.value.count { it.isActive }
        if (pending > 0 || ImportQueue.hasPending()) {
            android.widget.Toast.makeText(app, str(R.string.update_resume_note), android.widget.Toast.LENGTH_LONG).show()
        }
        // La mise à jour passe en premier : les téléchargements en cours la bloquaient (Android
        // refusait l'installation). Ils reprennent tout seuls ensuite.
        if (pending > 0) app.prefs.pauseDownloadsForUpdate()
        app.scope.launch { app.updater.downloadAndInstall(release) }
    }

    // ------------------------------------------------------------ Moteur

    private val _engineMessage = MutableStateFlow<String?>(null)
    val engineMessage: StateFlow<String?> = _engineMessage.asStateFlow()
    private val _updating = MutableStateFlow(false)
    val updating: StateFlow<Boolean> = _updating.asStateFlow()

    fun updateEngine() {
        if (_updating.value) return
        _updating.value = true
        viewModelScope.launch {
            _engineMessage.value = when (val r = Engine.update(app)) {
                Engine.UpdateResult.UpToDate -> str(R.string.engine_up_to_date)
                is Engine.UpdateResult.Updated -> str(R.string.engine_updated, r.version ?: "")
                is Engine.UpdateResult.Error -> str(R.string.engine_update_failed)
            }
            prefs.lastEngineUpdateCheck = System.currentTimeMillis()
            _updating.value = false
            delay(4000)
            _engineMessage.value = null
        }
    }

    fun clearCache() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            app.cacheDir.listFiles()?.filter { it.name != "dl" }?.forEach { it.deleteRecursively() }
        }
    }

    private class AlbumNotFoundException : Exception()

    private companion object {
        const val AUTOPLAY_BATCH = 10
    }

    private fun describe(t: Throwable): String = when (t) {
        is UnsupportedLinkException -> str(R.string.err_unsupported_link)
        is ReCaptchaException -> str(R.string.err_bot)
        is ContentNotAvailableException -> str(R.string.err_unavailable)
        is IOException -> str(R.string.err_network)
        else -> t.message?.take(160) ?: str(R.string.err_unknown)
    }
}
