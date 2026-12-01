package app.melo.data

import app.melo.net.Endpoints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap

/** Un album trouvé sur YouTube Music. */
data class OnlineAlbum(val name: String, val artist: String, val url: String, val thumbnailUrl: String?)

/** Un artiste proche (d'après les radios YouTube Music). */
data class SimilarArtist(val name: String, val thumbnailUrl: String?)

/** Contenu d'un album en ligne. */
data class OnlineAlbumContent(val album: OnlineAlbum, val tracks: List<Track>)

/**
 * Découverte en ligne (YouTube Music) : recommandations, albums d'un artiste,
 * titres d'un album. Tout est anonyme, comme la recherche.
 */
object Discover {

    private val yt get() = ServiceList.YouTube
    private val songIdCache = ConcurrentHashMap<String, String>()
    private val radioCache = ConcurrentHashMap<String, List<Track>>()

    /**
     * « Radio » d'un titre : la sélection YouTube Music qui le prolonge (même style,
     * même époque). Le titre de départ est exclu.
     */
    suspend fun radio(seedId: String): List<Track> = withContext(Dispatchers.IO) {
        radioCache[seedId]?.let { return@withContext it }
        val info = PlaylistInfo.getInfo(yt, "${Endpoints.watch(seedId)}&list=$MUSIC_MIX_PREFIX$seedId")
        val tracks = info.relatedItems.mapNotNull { it.toTrack() }.filter { it.id != seedId }.distinctBy { it.id }
        radioCache[seedId] = tracks
        tracks
    }

    /** Identifiant YouTube Music d'un titre connu seulement par son nom (fichier sans lien). */
    suspend fun songIdFor(title: String, artist: String): String? = withContext(Dispatchers.IO) {
        val key = PlaylistImport.norm(title) + "|" + PlaylistImport.norm(artist)
        songIdCache[key]?.let { return@withContext it }
        val q = listOf(LyricsRepo.mainArtist(artist), LyricsRepo.cleanTitle(title)).filter { it.isNotBlank() }.joinToString(" ")
        val first = search(q, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS).filterIsInstance<StreamInfoItem>().firstOrNull()
        val id = first?.let { runCatching { yt.streamLHFactory.getId(it.url) }.getOrNull() }
        if (id != null) songIdCache[key] = id
        id
    }

    /**
     * Albums d'un artiste : recherche d'albums à son nom (2 pages), en ne gardant que
     * ceux dont il est l'artiste (pas les karaokés, reprises ou homonymes).
     */
    suspend fun artistAlbums(artist: String): List<OnlineAlbum> = withContext(Dispatchers.IO) {
        val name = LyricsRepo.mainArtist(artist)
        val target = PlaylistImport.norm(name)
        if (target.isBlank()) return@withContext emptyList()
        val handler = yt.searchQHFactory.fromQuery(name, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS), "")
        val first = SearchInfo.getInfo(yt, handler)
        val items = first.relatedItems.toMutableList()
        if (first.hasNextPage()) {
            runCatching { SearchInfo.getMoreItems(yt, handler, first.nextPage).items }.getOrNull()?.let(items::addAll)
        }
        items.filterIsInstance<PlaylistInfoItem>()
            .filter { PlaylistImport.norm(it.uploaderName.orEmpty()) == target }
            .map { OnlineAlbum(it.name, it.uploaderName.orEmpty().trim(), it.url, it.thumbnails.best()) }
            .distinctBy { it.url }
    }

    /** Retrouve l'album en ligne correspondant à un album de la bibliothèque. */
    suspend fun findAlbum(artist: String, album: String): OnlineAlbum? = withContext(Dispatchers.IO) {
        val a = PlaylistImport.norm(LyricsRepo.mainArtist(artist))
        val n = PlaylistImport.norm(album)
        val results = search("${LyricsRepo.mainArtist(artist)} $album", YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS)
            .filterIsInstance<PlaylistInfoItem>()
        val best = results.firstOrNull { PlaylistImport.norm(it.name) == n && PlaylistImport.norm(it.uploaderName.orEmpty()) == a }
            ?: results.firstOrNull { PlaylistImport.norm(it.name) == n }
            ?: return@withContext null
        OnlineAlbum(best.name, best.uploaderName.orEmpty().trim(), best.url, best.thumbnails.best())
    }

    /** Titres d'un album, dans l'ordre. */
    suspend fun albumContent(album: OnlineAlbum): OnlineAlbumContent = withContext(Dispatchers.IO) {
        val info = PlaylistInfo.getInfo(yt, album.url)
        val tracks = info.relatedItems.mapNotNull { it.toTrack() }.distinctBy { it.id }
            // Les titres d'un album n'ont souvent pas de pochette propre : celle de l'album
            .map { if (it.thumbnailUrl == null) it.copy(thumbnailUrl = album.thumbnailUrl) else it }
        val cover = album.thumbnailUrl ?: info.thumbnails.best() ?: tracks.firstOrNull()?.thumbnailUrl
        OnlineAlbumContent(album.copy(thumbnailUrl = cover), tracks)
    }

    /** Titres les plus connus d'un artiste (classement de YouTube Music). */
    suspend fun topSongs(artist: String, limit: Int = 10): List<Track> = withContext(Dispatchers.IO) {
        val name = LyricsRepo.mainArtist(artist)
        val target = PlaylistImport.norm(name)
        if (target.isBlank()) return@withContext emptyList()
        search(name, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS).filterIsInstance<StreamInfoItem>()
            .mapNotNull { it.toTrack() }
            .filter { t -> PlaylistImport.norm(LyricsRepo.mainArtist(t.artist)) == target ||
                t.artist.split(",", "&").any { PlaylistImport.norm(it) == target } }
            .distinctBy { PlaylistImport.norm(LyricsRepo.cleanTitle(it.title)) }
            .take(limit)
    }

    /**
     * Artistes proches : ceux qui reviennent le plus dans la radio de ses titres
     * les plus connus (même style, même époque).
     */
    suspend fun similarArtists(artist: String, seeds: List<Track>, limit: Int = 10): List<SimilarArtist> = withContext(Dispatchers.IO) {
        val target = PlaylistImport.norm(LyricsRepo.mainArtist(artist))
        val pool = seeds.take(2).flatMap { runCatching { radio(it.id) }.getOrDefault(emptyList()) }
        pool.map { LyricsRepo.mainArtist(it.artist) to it }
            .filter { (n, _) -> n.isNotBlank() && PlaylistImport.norm(n) != target }
            .groupBy { PlaylistImport.norm(it.first) }
            .values.sortedByDescending { it.size }
            .take(limit)
            .map { group -> SimilarArtist(group.first().first, group.first().second.thumbnailUrl) }
    }

    /** Playlists YouTube Music pour un genre, une humeur ou un classement. */
    suspend fun browsePlaylists(query: String): List<OnlineAlbum> = withContext(Dispatchers.IO) {
        search(query, YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS).filterIsInstance<PlaylistInfoItem>()
            .map { OnlineAlbum(it.name, it.uploaderName.orEmpty().trim(), it.url, it.thumbnails.best()) }
            .distinctBy { it.url }
    }

    /** Titres musicaux en tendance (YouTube). */
    suspend fun trendingMusic(): List<Track> = withContext(Dispatchers.IO) {
        val kiosk = yt.kioskList.getExtractorById(TRENDING_MUSIC, null)
        kiosk.fetchPage()
        kiosk.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull { it.toTrack() }.distinctBy { it.id }
    }

    private fun search(q: String, filter: String) =
        SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery(q, listOf(filter), "")).relatedItems

    private fun StreamInfoItem.toTrack(): Track? {
        val id = runCatching { yt.streamLHFactory.getId(url) }.getOrNull() ?: return null
        return Track(id, url, name, YouTubeRepo.cleanArtist(uploaderName), duration, thumbnails.best())
    }

    private fun List<Image>.best(): String? = maxByOrNull { it.height * maxOf(it.width, 1) }?.url

    /** Préfixe des « mix » YouTube Music (radio d'un titre). */
    private const val MUSIC_MIX_PREFIX = "RDAMVM"

    /** Identifiant du classement « Tendances : musique » dans NewPipe Extractor. */
    private const val TRENDING_MUSIC = "trending_music"
}
