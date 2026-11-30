package app.melo.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.melo.MeloApp
import app.melo.R
import app.melo.account.AccountPlaylist
import app.melo.data.ImportException
import app.melo.data.LocalTrack
import app.melo.data.Match
import app.melo.data.PlaylistImport
import app.melo.data.SearchMode
import app.melo.data.Track
import app.melo.data.UnsupportedLinkException
import app.melo.data.YouTubeRepo
import app.melo.download.Engine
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
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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
    ) : ListState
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
        }.stateIn(viewModelScope, SharingStarted.Eagerly, DownloadedIndex(emptySet(), emptySet()))

    init {
        // L'index des téléchargements suit les suppressions faites hors de l'appli.
        library.tracks.onEach { list ->
            if (library.loaded.value) downloads.pruneIndex(list.mapTo(HashSet()) { it.uri })
        }.launchIn(viewModelScope)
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

    init {
        _query.debounce(250).distinctUntilChanged().onEach { q ->
            _suggestions.value = if (q.length < 2) emptyList() else YouTubeRepo.suggestions(q)
        }.launchIn(viewModelScope)
    }

    fun setQuery(q: String) { _query.value = q }
    fun setMode(m: SearchMode) {
        prefs.setSearchMode(m)
        if (_query.value.isNotBlank() && YouTubeRepo.extractLink(_query.value) == null) submitSearch()
    }

    fun clearSearch() {
        searchJob?.cancel()
        _query.value = ""
        _suggestions.value = emptyList()
        _search.value = ListState.Idle
    }

    fun submitSearch(text: String = _query.value) {
        val q = text.trim()
        if (q.isEmpty()) return
        _query.value = q
        _suggestions.value = emptyList()
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _search.value = ListState.Loading()
            val link = YouTubeRepo.extractLink(q)
            if (link != null && PlaylistImport.isAppleMusicLink(link)) {
                importApple(link, _search)
                return@launch
            }
            try {
                val r = YouTubeRepo.search(q, prefs.searchMode.value)
                searchResults = r
                _search.value = ListState.Ready(
                    title = "", tracks = r.tracks, hasMore = r.hasMore,
                    isCollection = link != null && r.tracks.size > 1,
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
                ListState.Ready(p.title, account.playlistTracks(p.id), isCollection = true)
            } catch (t: Throwable) {
                ListState.Error(describe(t))
            }
        }
    }

    fun importFromAppleLink(link: String) {
        viewModelScope.launch { importApple(link.trim(), _detail) }
    }

    fun importFromText(text: String) {
        val playlist = PlaylistImport.fromText(text)
        if (playlist.songs.isEmpty()) return
        viewModelScope.launch { matchInto(playlist.name.ifBlank { str(R.string.import_text_title) }, playlist.songs, _detail) }
    }

    private suspend fun importApple(link: String, into: MutableStateFlow<ListState>) {
        into.value = ListState.Loading()
        try {
            val p = PlaylistImport.fromAppleMusic(link)
            matchInto(p.name.ifBlank { str(R.string.import_apple_title) }, p.songs, into)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            into.value = ListState.Error(
                if (t is ImportException) str(R.string.err_import_apple) else describe(t)
            )
        }
    }

    private suspend fun matchInto(title: String, songs: List<app.melo.data.SongRef>, into: MutableStateFlow<ListState>) {
        into.value = ListState.Loading(0, songs.size)
        val matches: List<Match> = PlaylistImport.match(songs) { done -> into.value = ListState.Loading(done, songs.size) }
        into.value = ListState.Ready(
            title = title,
            tracks = matches.mapNotNull { it.track }.distinctBy { it.id },
            notFound = matches.filter { it.track == null }.map { m ->
                listOf(m.ref.artist, m.ref.title).filter { it.isNotBlank() }.joinToString(" - ")
            },
            isCollection = true,
        )
    }

    fun closeDetail() { _detail.value = ListState.Idle }

    fun onLoggedIn() = refreshPlaylists()

    fun logout() {
        account.logout()
        _playlists.value = null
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

    // ------------------------------------------------------------ Mises à jour de Mélo

    fun checkAppUpdate() { viewModelScope.launch { app.updater.check() } }

    fun installAppUpdate(release: app.melo.update.Updater.Release) {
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

    private fun describe(t: Throwable): String = when (t) {
        is UnsupportedLinkException -> str(R.string.err_unsupported_link)
        is ReCaptchaException -> str(R.string.err_bot)
        is ContentNotAvailableException -> str(R.string.err_unavailable)
        is IOException -> str(R.string.err_network)
        else -> t.message?.take(160) ?: str(R.string.err_unknown)
    }
}
