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
            if (link != null && PlaylistImport.isAppleMusicLink(link)) {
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

    private suspend fun importApple(link: String, into: MutableStateFlow<ListState>) {
        into.value = ListState.Loading()
        try {
            val p = PlaylistImport.fromAppleMusic(link)
            matchInto(p.name.ifBlank { str(R.string.import_apple_title) }, p.songs, into, link)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            into.value = ListState.Error(
                if (t is ImportException) str(R.string.err_import_apple) else describe(t)
            )
        }
    }

    private suspend fun matchInto(
        title: String, songs: List<SongRef>, into: MutableStateFlow<ListState>, sourceKey: String?,
    ) {
        into.value = ListState.Loading(0, songs.size)
        val matches: List<Match> = PlaylistImport.match(songs) { done -> into.value = ListState.Loading(done, songs.size) }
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
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Playlists avec, pour chaque titre, le fichier local s'il est déjà téléchargé. */
    val localPlaylists: StateFlow<List<ResolvedPlaylist>> =
        combine(app.playlists.all, library.tracks, downloads.downloadedIds) { lists, local, _ ->
            val byUri = local.associateBy { it.uri }
            val byMediaId = local.associateBy { it.id }
            val byKey = HashMap<String, LocalTrack>().apply {
                local.forEach { t ->
                    putIfAbsent(DownloadedIndex.key(t.title, t.artist), t)
                    putIfAbsent(DownloadedIndex.key(t.title, ""), t)
                }
            }
            lists.map { p ->
                ResolvedPlaylist(p, p.entries.map { e ->
                    val file = e.localMediaId?.let(byMediaId::get)
                        ?: (if (e.isLocalOnly) null else downloads.uriOf(e.id)?.let(byUri::get))
                        ?: byKey[DownloadedIndex.key(e.title, e.artist)] ?: byKey[DownloadedIndex.key(e.title, "")]
                    ResolvedEntry(e, file)
                })
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Enregistre la collection affichée comme playlist de la bibliothèque. */
    fun saveCollection(s: ListState.Ready) {
        playlistsStore.saveImported(s.title.ifBlank { str(R.string.import_apple_title) }, s.sourceKey, s.tracks)
    }

    fun saveAndDownloadMissing(s: ListState.Ready) {
        saveCollection(s)
        downloadMissing(s.tracks)
    }

    fun deletePlaylist(id: String) = playlistsStore.delete(id)
    fun renamePlaylist(id: String, name: String) = playlistsStore.rename(id, name)

    /** Crée une playlist (vide ou avec des titres) et renvoie son identifiant. */
    fun createPlaylist(name: String, entries: List<PlaylistEntry> = emptyList()): String =
        playlistsStore.create(name, entries).id

    fun addToPlaylist(playlistId: String, entries: List<PlaylistEntry>): Int = playlistsStore.add(playlistId, entries)
    fun removeFromPlaylist(playlistId: String, entryIds: Set<String>) = playlistsStore.remove(playlistId, entryIds)
    fun reorderPlaylist(playlistId: String, orderedIds: List<String>) = playlistsStore.reorder(playlistId, orderedIds)

    fun entryOf(t: LocalTrack) = PlaylistEntry.of(t, downloads.idOf(t.uri))
    fun entryOf(t: Track) = PlaylistEntry.of(t)

    // ---- Favoris

    /** Identifiants des titres favoris (YouTube ou « local:… »). */
    val favoriteIds: StateFlow<Set<String>> = app.playlists.all
        .map { list -> list.first { it.isFavorites }.entries.mapTo(HashSet()) { it.id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    fun isFavorite(t: LocalTrack, favs: Set<String>): Boolean {
        val e = entryOf(t)
        return e.id in favs || "${PlaylistEntry.LOCAL_PREFIX}${t.id}" in favs
    }

    fun toggleFavorite(entry: PlaylistEntry) { playlistsStore.toggleFavorite(entry) }

    /** Favori du morceau en cours de lecture (local ou en ligne). */
    fun entryOfNowPlaying(now: NowPlaying): PlaylistEntry? {
        now.onlineTrack?.let { return entryOf(it) }
        val mediaId = now.mediaId.removePrefix("local:").toLongOrNull() ?: return null
        return library.tracks.value.firstOrNull { it.id == mediaId }?.let(::entryOf)
    }

    // ---- Suppression groupée

    /** Supprime des fichiers ; renvoie ceux qui demandent une confirmation d'Android. */
    suspend fun deleteTracks(list: List<LocalTrack>): List<LocalTrack> {
        val refused = library.deleteMany(list)
        val refusedIds = refused.mapTo(HashSet()) { it.id }
        list.filter { it.id !in refusedIds }.forEach { downloads.forget(it.uri) }
        return refused
    }

    fun forgetDeleted(list: List<LocalTrack>) { list.forEach { downloads.forget(it.uri) }; library.refresh() }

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
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Storage(0, 0, 0))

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
            val others = list.filter { it.format != target }
            val ids = downloads.idsByUri()
            val withId = others.mapNotNull { t -> ids[t.uri.toString()]?.let { t to it } }
            val known = withId.mapTo(HashSet()) { it.first.id }
            FormatMismatch(withId, others.filter { it.id !in known })
        }.stateIn(viewModelScope, SharingStarted.Eagerly, FormatMismatch(emptyList(), emptyList()))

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
            val matches = PlaylistImport.match(refs) { done -> _rematch.value = ListState.Loading(done, orphans.size) }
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

    fun installAppUpdate(release: Updater.Release) {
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
