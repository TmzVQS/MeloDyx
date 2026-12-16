package app.melo.data

import app.melo.MeloApp
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Synchronisation des playlists importées : les titres ajoutés à la source
 * (playlist YouTube, lien de playlist, playlist Apple Music partagée) arrivent
 * dans la playlist de la bibliothèque, et peuvent être téléchargés tout seuls.
 *
 * Rien n'est jamais retiré : un titre enlevé de la source reste dans la playlist
 * (et un titre retiré à la main dans MéloDyx ne revient pas).
 */
object PlaylistSync {

    /** Délai minimum entre deux synchronisations automatiques d'une même playlist. */
    private const val INTERVAL_MS = 6L * 3600 * 1000
    private const val MAX_TRACKS = 2000

    private val lock = Mutex()
    private val app get() = MeloApp.instance

    sealed interface Result {
        data class Done(val added: Int) : Result
        data object NeedsLogin : Result
        data object NotSyncable : Result
        data class Failed(val error: Throwable) : Result
    }

    /**
     * Synchronise les playlists dont c'est l'heure. [isOnPhone] dit si un titre est
     * déjà sur le téléphone (pour ne télécharger que ce qui manque).
     */
    suspend fun syncDue(isOnPhone: (Track) -> Boolean): Int = lock.withLock {
        val now = System.currentTimeMillis()
        var added = 0
        app.playlists.all.value.filter { it.autoSync && it.canSync && now - it.lastSync >= INTERVAL_MS }.forEach { p ->
            (syncLocked(p, isOnPhone) as? Result.Done)?.let { added += it.added }
        }
        added
    }

    fun anyDue(): Boolean {
        val now = System.currentTimeMillis()
        return app.playlists.all.value.any { it.autoSync && it.canSync && now - it.lastSync >= INTERVAL_MS }
    }

    suspend fun sync(p: LocalPlaylist, isOnPhone: (Track) -> Boolean): Result = lock.withLock { syncLocked(p, isOnPhone) }

    private suspend fun syncLocked(p: LocalPlaylist, isOnPhone: (Track) -> Boolean): Result {
        val key = p.sourceKey ?: return Result.NotSyncable
        if (!p.canSync) return Result.NotSyncable
        return try {
            val tracks = fetch(key, p) ?: return Result.NeedsLogin
            // Toujours la version actuelle de la playlist (elle a pu changer pendant le chargement)
            val current = app.playlists.all.value.firstOrNull { it.id == p.id } ?: return Result.NotSyncable
            val (saved, added) = app.playlists.saveImportedCounting(current.name, key, tracks)
            if (saved.autoDownload) {
                // Un titre supprimé n'est repris que s'il a été remis à la main dans la playlist depuis
                val missing = app.playlists.all.value.firstOrNull { it.id == saved.id }?.entries
                    ?.filterNot { DeletedTracks.wasDeleted(it.id, it.title, it.artist, it.durationSec, it.addedAt) }
                    ?.mapNotNull { it.toTrack() }?.filterNot(isOnPhone).orEmpty()
                app.downloads.enqueueAll(missing)
            }
            Result.Done(added)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Result.Failed(t)
        }
    }

    /** Titres actuels de la source (null = il faut se connecter à YouTube). */
    private suspend fun fetch(key: String, p: LocalPlaylist): List<Track>? = when {
        key.startsWith(YT_ACCOUNT_PREFIX) -> {
            if (!app.account.loggedIn.value) null
            else app.account.playlistTracks(key.removePrefix(YT_ACCOUNT_PREFIX))
        }
        PlaylistImport.isExternalLink(key) -> {
            val source = PlaylistImport.fromExternal(key)
            // On ne cherche sur YouTube Music que les titres qu'on n'a pas encore
            val known = p.entries.mapTo(HashSet()) { PlaylistImport.norm(it.title) + "|" + PlaylistImport.norm(it.artist) }
            val knownTitles = p.entries.mapTo(HashSet()) { PlaylistImport.norm(it.title) }
            val fresh = source.songs.filter { s ->
                PlaylistImport.norm(s.title) + "|" + PlaylistImport.norm(s.artist) !in known && PlaylistImport.norm(s.title) !in knownTitles
            }
            val matches = PlaylistImport.match(fresh) { }
            app.notFound.record(key, p.name, matches.filter { it.track == null }.map { it.ref },
                matches.filter { it.track != null }.map { it.ref })
            matches.mapNotNull { it.track }
        }
        else -> {
            var r = YouTubeRepo.search(key, SearchMode.MUSIC)
            val all = r.tracks.toMutableList()
            while (r.hasMore && all.size < MAX_TRACKS) {
                r = YouTubeRepo.more(r)
                all += r.tracks
            }
            all.distinctBy { it.id }
        }
    }

    const val YT_ACCOUNT_PREFIX = "yt-playlist:"
}
