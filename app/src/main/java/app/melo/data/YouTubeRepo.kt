package app.melo.data

import app.melo.net.Endpoints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.concurrent.ConcurrentHashMap

/**
 * Accès à YouTube / YouTube Music via NewPipe Extractor.
 *
 * Pourquoi il n'y a pas de pub : on n'ouvre jamais le lecteur ni les pages de
 * YouTube. L'extracteur interroge l'API interne (InnerTube) et ne garde que
 * les métadonnées et les adresses des flux ; les champs publicitaires de la
 * réponse sont tout simplement ignorés.
 */
object YouTubeRepo {

    private val yt: StreamingService get() = ServiceList.YouTube

    /** Une page de résultats, avec de quoi charger la suivante. */
    class Results internal constructor(
        val tracks: List<Track>,
        internal val next: Page?,
        internal val source: Source,
        /** Nom de la playlist quand le lien en est une. */
        val name: String = "",
    ) {
        val hasMore: Boolean get() = next != null
    }

    internal sealed interface Source {
        class Search(val handler: SearchQueryHandler) : Source
        class Playlist(val url: String) : Source
        data object Single : Source
    }

    /** Recherche texte, ou résolution directe si l'utilisateur a collé un lien. */
    suspend fun search(query: String, mode: SearchMode): Results = withContext(Dispatchers.IO) {
        val link = extractLink(query)
        if (link != null) return@withContext resolveLink(link)

        val filter = when (mode) {
            SearchMode.MUSIC -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            SearchMode.VIDEOS -> YoutubeSearchQueryHandlerFactory.VIDEOS
        }
        val handler = yt.searchQHFactory.fromQuery(query, listOf(filter), "")
        val info = SearchInfo.getInfo(yt, handler)
        Results(info.relatedItems.toTracks(), info.nextPage, Source.Search(handler))
    }

    suspend fun more(results: Results): Results = withContext(Dispatchers.IO) {
        val page = results.next ?: return@withContext Results(emptyList(), null, results.source)
        when (val src = results.source) {
            is Source.Search -> {
                val p = SearchInfo.getMoreItems(yt, src.handler, page)
                Results(p.items.toTracks(), p.nextPage, src)
            }
            is Source.Playlist -> {
                val p = PlaylistInfo.getMoreItems(yt, src.url, page)
                Results(p.items.toTracks(), p.nextPage, src)
            }
            Source.Single -> Results(emptyList(), null, src)
        }
    }

    suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        if (query.isBlank() || extractLink(query) != null) return@withContext emptyList()
        runCatching { yt.suggestionExtractor.suggestionList(query).take(8) }.getOrDefault(emptyList())
    }

    private fun resolveLink(url: String): Results = when (yt.getLinkTypeByUrl(url)) {
        StreamingService.LinkType.STREAM -> {
            val info = StreamInfo.getInfo(yt, url)
            remember(info)
            val track = Track(
                id = info.id,
                url = info.url,
                title = info.name,
                artist = cleanArtist(info.uploaderName),
                durationSec = info.duration,
                thumbnailUrl = info.thumbnails.best(),
            )
            Results(listOf(track), null, Source.Single)
        }
        StreamingService.LinkType.PLAYLIST -> {
            val info = PlaylistInfo.getInfo(yt, url)
            Results(info.relatedItems.toTracks(), info.nextPage, Source.Playlist(url), info.name.orEmpty())
        }
        else -> throw UnsupportedLinkException()
    }

    // ---- Résolution du flux audio pour l'écoute avant téléchargement ----

    private class CachedStream(val url: String, val at: Long)
    private val streamCache = ConcurrentHashMap<String, CachedStream>()
    private const val STREAM_TTL_MS = 60 * 60 * 1000L // les URL de flux expirent après quelques heures

    private fun remember(info: StreamInfo) {
        bestAudioUrl(info)?.let { streamCache[info.id] = CachedStream(it, System.currentTimeMillis()) }
    }

    /** Adresse du meilleur flux audio seul (M4A de préférence, lu partout). */
    suspend fun audioStreamUrl(track: Track): String = withContext(Dispatchers.IO) {
        streamCache[track.id]?.takeIf { System.currentTimeMillis() - it.at < STREAM_TTL_MS }
            ?.let { return@withContext it.url }
        val info = StreamInfo.getInfo(yt, track.url)
        remember(info)
        streamCache[track.id]?.url ?: throw NoAudioStreamException()
    }

    suspend fun audioStreamUrlForId(id: String): String =
        audioStreamUrl(Track(id, Endpoints.watch(id), "", "", 0, null))

    private fun bestAudioUrl(info: StreamInfo): String? {
        val candidates = info.audioStreams.filter {
            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl
        }
        val m4a = candidates.filter { it.format == MediaFormat.M4A }
        return (m4a.ifEmpty { candidates }).maxByOrNull { it.averageBitrate }?.content
    }

    // ---- Utilitaires ----

    private fun List<InfoItem>.toTracks(): List<Track> = mapNotNull { item ->
        val s = item as? StreamInfoItem ?: return@mapNotNull null
        if (s.streamType == StreamType.LIVE_STREAM || s.streamType == StreamType.AUDIO_LIVE_STREAM) {
            return@mapNotNull null
        }
        val id = runCatching { yt.streamLHFactory.getId(s.url) }.getOrNull() ?: return@mapNotNull null
        Track(
            id = id,
            url = s.url,
            title = s.name,
            artist = cleanArtist(s.uploaderName),
            durationSec = s.duration,
            thumbnailUrl = s.thumbnails.best(),
        )
    }.distinctBy { it.id }

    private fun List<Image>.best(): String? = maxByOrNull { it.height * maxOf(it.width, 1) }?.url

    /** « Artiste - Topic » / « ArtisteVEVO » → « Artiste ». */
    fun cleanArtist(raw: String?): String = (raw ?: "")
        .removeSuffix(" - Topic")
        .replace(Regex("VEVO$"), "")
        .trim()

    /** Renvoie l'URL si le texte saisi est (ou contient) un lien. */
    fun extractLink(text: String): String? =
        Regex("""https?://\S+""").find(text.trim())?.value
}

class UnsupportedLinkException : Exception()
class NoAudioStreamException : Exception()
