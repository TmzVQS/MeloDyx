package app.melo.data

import app.melo.net.Endpoints
import app.melo.net.Http
import app.melo.net.UserAgents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** Un titre décrit seulement par son nom et son artiste (playlist importée). */
data class SongRef(val title: String, val artist: String)

/** Résultat de la correspondance d'un titre importé avec YouTube Music. */
data class Match(val ref: SongRef, val track: Track?)

/** [truncated] : la source n'a donné qu'une partie des titres (limite de Spotify). */
class ImportedPlaylist(val name: String, val songs: List<SongRef>, val truncated: Boolean = false)

/** Service d'où vient un lien de playlist. */
enum class LinkSource { APPLE, SPOTIFY, DEEZER }

/**
 * Import de playlists depuis un autre service (Apple Music) ou depuis une
 * liste de texte. Seuls les noms des titres sont lus ; l'audio vient ensuite
 * de YouTube Music. Aucun contenu protégé n'est jamais touché.
 */
object PlaylistImport {

    /** Vrai pour un lien de playlist ou d'album Apple Music partagé. */
    fun isAppleMusicLink(text: String): Boolean {
        val host = runCatching { java.net.URI(text.trim()).host }.getOrNull() ?: return false
        return host == Endpoints.APPLE_MUSIC_HOST || host.endsWith("." + Endpoints.APPLE_MUSIC_HOST)
    }

    private fun hostOf(text: String): String? = runCatching { java.net.URI(text.trim()).host?.lowercase() }.getOrNull()

    private fun hostMatches(host: String?, vararg domains: String) =
        host != null && domains.any { host == it || host.endsWith(".$it") }

    /** Service d'un lien de playlist, d'album ou de titre (null si ce n'est pas un lien pris en charge). */
    fun sourceOf(text: String): LinkSource? {
        val host = hostOf(text)
        return when {
            hostMatches(host, Endpoints.APPLE_MUSIC_HOST) -> LinkSource.APPLE
            hostMatches(host, "open.spotify.com", "spotify.link") -> LinkSource.SPOTIFY
            hostMatches(host, "deezer.com", "deezer.page.link", "link.deezer.com", "dzr.page.link") -> LinkSource.DEEZER
            else -> null
        }
    }

    /** Vrai pour un lien Apple Music, Spotify ou Deezer à importer. */
    fun isExternalLink(text: String): Boolean = sourceOf(text) != null

    /** Lit un lien partagé, quel que soit le service. */
    suspend fun fromExternal(url: String): ImportedPlaylist = when (sourceOf(url)) {
        LinkSource.APPLE -> fromAppleMusic(url)
        LinkSource.SPOTIFY -> fromSpotify(url)
        LinkSource.DEEZER -> fromDeezer(url)
        null -> throw ImportException("empty")
    }

    /** Adresse finale d'un lien court (spotify.link, deezer.page.link…), redirections suivies. */
    private fun resolve(url: String): String = Http.client.newCall(
        Request.Builder().url(url.trim()).header("User-Agent", UserAgents.DESKTOP_FIREFOX).build()
    ).execute().use { r -> r.request.url.toString() }

    /** Type (playlist, album, track) et identifiant d'un lien, langue éventuelle ignorée (« /intl-fr/… », « /fr/… »). */
    private fun kindAndId(url: String): Pair<String, String>? {
        val parts = runCatching { java.net.URI(url).path }.getOrNull()?.split('/')?.filter { it.isNotBlank() } ?: return null
        val i = parts.indexOfFirst { it == "playlist" || it == "album" || it == "track" }
        if (i < 0 || i + 1 >= parts.size) return null
        return parts[i] to parts[i + 1]
    }

    private fun getText(url: String): String = Http.client.newCall(
        Request.Builder().url(url).header("User-Agent", UserAgents.DESKTOP_FIREFOX).build()
    ).execute().use { r ->
        if (!r.isSuccessful) throw ImportException("HTTP ${r.code}")
        r.body.string()
    }

    /**
     * Playlist, album ou titre Spotify partagé, lu sur la page publique d'intégration
     * (aucun compte). Spotify n'y montre que les 100 premiers titres d'une playlist.
     */
    suspend fun fromSpotify(url: String): ImportedPlaylist = withContext(Dispatchers.IO) {
        val final = if (hostMatches(hostOf(url), "spotify.link")) resolve(url) else url.trim()
        val (kind, id) = kindAndId(final) ?: throw ImportException("empty")
        if (!id.matches(Regex("[A-Za-z0-9]+"))) throw ImportException("empty")
        val html = getText("https://open.spotify.com/embed/$kind/$id")
        val data = scriptJson(html, """id="__NEXT_DATA__"""") as? JSONObject ?: throw ImportException("empty")
        val entity = data.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
            ?.optJSONObject("data")?.optJSONObject("entity") ?: throw ImportException("empty")
        val name = entity.optString("name").ifBlank { entity.optString("title") }
        val list = entity.optJSONArray("trackList")
        val songs = if (list != null && list.length() > 0) {
            (0 until list.length()).mapNotNull { i ->
                val t = list.optJSONObject(i) ?: return@mapNotNull null
                val title = t.optString("title")
                if (title.isBlank()) null else SongRef(title, t.optString("subtitle").replace('\u00a0', ' ').trim())
            }
        } else if (kind == "track") {
            val artists = entity.optJSONArray("artists")
            val artist = if (artists != null) (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }.joinToString(", ")
            else entity.optString("subtitle")
            if (name.isBlank()) emptyList() else listOf(SongRef(name, artist))
        } else emptyList()
        if (songs.isEmpty()) throw ImportException("empty")
        ImportedPlaylist(if (kind == "track") "" else name, songs.distinct(), truncated = kind == "playlist" && songs.size >= SPOTIFY_EMBED_LIMIT)
    }

    /** Playlist, album ou titre Deezer partagé, lu avec l'API publique de Deezer (aucun compte). */
    suspend fun fromDeezer(url: String): ImportedPlaylist = withContext(Dispatchers.IO) {
        val host = hostOf(url)
        val final = if (hostMatches(host, "deezer.page.link", "link.deezer.com", "dzr.page.link")) resolve(url) else url.trim()
        val (kind, id) = kindAndId(final) ?: throw ImportException("empty")
        if (!id.matches(Regex("\\d+"))) throw ImportException("empty")
        fun api(path: String): JSONObject {
            val o = JSONObject(getText("https://api.deezer.com$path"))
            if (o.has("error")) throw ImportException("empty")
            return o
        }
        fun songOf(o: JSONObject?): SongRef? {
            val title = o?.optString("title").orEmpty()
            if (title.isBlank()) return null
            return SongRef(title, o?.optJSONObject("artist")?.optString("name").orEmpty())
        }
        val (name, songs) = when (kind) {
            "track" -> "" to listOfNotNull(songOf(api("/track/$id")))
            "playlist", "album" -> {
                val head = api("/$kind/$id")
                val out = mutableListOf<SongRef>()
                var next: String? = "/$kind/$id/tracks?limit=100&index=0"
                while (next != null && out.size < MAX_IMPORT) {
                    val page = api(next)
                    val data = page.optJSONArray("data")
                    if (data == null || data.length() == 0) break
                    for (i in 0 until data.length()) songOf(data.optJSONObject(i))?.let(out::add)
                    // « next » est une adresse complète de l'API : on n'en garde que le chemin
                    next = page.optString("next").takeIf { it.startsWith("https://api.deezer.com/") }?.removePrefix("https://api.deezer.com")
                }
                head.optString("title") to out
            }
            else -> throw ImportException("empty")
        }
        if (songs.isEmpty()) throw ImportException("empty")
        ImportedPlaylist(name, songs.distinct())
    }

    /** Lit la page publique d'une playlist partagée (aucun compte Apple requis). */
    suspend fun fromAppleMusic(url: String): ImportedPlaylist = withContext(Dispatchers.IO) {
        // Lien de bibliothèque (« /library/… ») : privé, lisible seulement une fois connecté
        if (runCatching { java.net.URI(url.trim()).path }.getOrNull()?.contains("/library/") == true) {
            throw ImportException(ImportException.LIBRARY)
        }
        val html = Http.client.newCall(
            Request.Builder().url(url.trim()).header("User-Agent", UserAgents.DESKTOP_FIREFOX).build()
        ).execute().use { r ->
            if (!r.isSuccessful) throw ImportException("HTTP ${r.code}")
            r.body.string()
        }

        val name = Regex("""<meta property="og:title" content="([^"]*)"""").find(html)
            ?.groupValues?.get(1)?.let(::unescape)
            ?.replace(Regex("""\s+(sur|on|en|auf|su)\s+Apple Music$""", RegexOption.IGNORE_CASE), "")
            ?.substringBefore(" - ")?.trim().orEmpty()

        // 1) Données complètes de la page (liste des titres avec artiste)
        val withIds = scriptJson(html, """id="serialized-server-data"""")
            ?.let { collectSongs(it) }.orEmpty()
        val fromServerData = withIds.map { it.second }
        // 2) Repli : balisage schema.org
        val fromLd = Regex("""<script[^>]*type="application/ld\+json"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(html).flatMap { m -> parseJson(m.groupValues[1])?.let { collectLdTracks(it) }.orEmpty() }
            .toList()

        var songs = (fromServerData.ifEmpty { fromLd }).distinct()
        // Lien vers un seul titre : la page contient tout l'album, on ne garde que ce titre.
        val trackId = Regex("""[?&]i=(\d+)""").find(url)?.groupValues?.get(1)
        if (trackId != null) {
            // Les titres de la page portent l'identifiant « track-lockup - <album> - <titre> »
            songs = withIds.filter { (id, _) -> id.endsWith(" - $trackId") || id == trackId }.map { it.second }.distinct()
        } else if (url.contains("/song/")) {
            songs = (fromLd.firstOrNull() ?: songs.firstOrNull())?.let { listOf(it) } ?: emptyList()
        }
        if (songs.isEmpty()) throw ImportException("empty")
        ImportedPlaylist(name, songs)
    }

    /** Une ligne par titre : « Artiste - Titre » (ou juste « Titre »). */
    fun fromText(text: String): ImportedPlaylist = ImportedPlaylist(
        "",
        text.lines().map { it.trim().trimStart('-', '•', '*').trim() }.filter { it.isNotEmpty() }.map { line ->
            val parts = line.split(" - ", " – ", " — ", limit = 2)
            if (parts.size == 2) SongRef(title = parts[1].trim(), artist = parts[0].trim()) else SongRef(line, "")
        }.distinct(),
    )

    /** Cherche chaque titre sur YouTube Music (4 recherches en parallèle). */
    suspend fun match(songs: List<SongRef>, onProgress: (Int) -> Unit = {}): List<Match> = coroutineScope {
        val gate = Semaphore(4)
        var done = 0
        songs.map { ref ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    // Une erreur réseau n'est pas un « introuvable » : on réessaie (jusqu'à 4 fois, de plus en plus tard)
                    var track: Track? = null
                    for (attempt in 0 until 4) {
                        val r = runCatching { bestMatch(ref) }
                        if (r.isSuccess) { track = r.getOrNull(); break }
                        val e = r.exceptionOrNull()
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        kotlinx.coroutines.delay(1500L * (attempt + 1))
                    }
                    synchronized(this@PlaylistImport) { done++; onProgress(done) }
                    Match(ref, track)
                }
            }
        }.awaitAll()
    }

    private fun bestMatch(ref: SongRef): Track? {
        val yt = ServiceList.YouTube
        val query = listOf(ref.artist, ref.title).filter { it.isNotBlank() }.joinToString(" ")
        val handler = yt.searchQHFactory.fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        val items = SearchInfo.getInfo(yt, handler).relatedItems.filterIsInstance<StreamInfoItem>().take(5)
        if (items.isEmpty()) return null
        // On préfère un résultat dont le titre ET l'artiste correspondent. Un résultat dont le
        // titre ne ressemble pas à celui cherché est refusé : mieux vaut « introuvable »
        // qu'un morceau qui n'a rien à voir.
        val nt = norm(ref.title)
        val na = norm(ref.artist)
        val best = items.map { s -> s to score(nt, na, norm(s.name), norm(s.uploaderName ?: "")) }
            .filter { (_, sc) -> sc.first >= 2 }
            .maxByOrNull { (_, sc) -> sc.first + sc.second }?.first
            ?: return null
        val id = runCatching { yt.streamLHFactory.getId(best.url) }.getOrNull() ?: return null
        return Track(
            id = id, url = best.url, title = best.name,
            artist = YouTubeRepo.cleanArtist(best.uploaderName),
            durationSec = best.duration,
            thumbnailUrl = best.thumbnails.maxByOrNull { it.height }?.url,
        )
    }

    /**
     * Version audio (YouTube Music) d'un titre dont la vidéo est bloquée (limite d'âge) : même titre,
     * même artiste, durée proche, autre identifiant. Rien plutôt qu'un morceau qui ne correspond pas.
     */
    fun audioVersion(track: Track): Track? {
        val yt = ServiceList.YouTube
        val query = listOf(track.artist, track.title).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return null
        val handler = yt.searchQHFactory.fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        // Une seconde tentative : un raté réseau passager ne doit pas faire échouer le titre
        val info = runCatching { SearchInfo.getInfo(yt, handler) }.getOrElse { SearchInfo.getInfo(yt, handler) }
        val items = info.relatedItems.filterIsInstance<StreamInfoItem>().take(8)
        val nt = norm(track.title)
        val na = norm(track.artist)
        val best = items.mapNotNull { s ->
            val id = runCatching { yt.streamLHFactory.getId(s.url) }.getOrNull() ?: return@mapNotNull null
            if (id == track.id) return@mapNotNull null
            val sc = score(nt, na, norm(s.name), norm(s.uploaderName ?: ""))
            val closeDuration = track.durationSec <= 0 || s.duration <= 0 || kotlin.math.abs(s.duration - track.durationSec) <= 10
            if (sc.first < 2 || sc.second < 3 || !closeDuration) null else Triple(s, id, sc.first)
        }.maxByOrNull { it.third } ?: return null
        val (s, id) = best
        return Track(
            id = id, url = s.url, title = s.name,
            artist = YouTubeRepo.cleanArtist(s.uploaderName),
            durationSec = s.duration,
            thumbnailUrl = s.thumbnails.maxByOrNull { it.height }?.url,
        )
    }

    /** (score du titre, score de l'artiste). Titre : 4 identique, 2 très proche, 0 différent. */
    internal fun score(nt: String, na: String, st: String, sa: String): Pair<Int, Int> {
        val title = when {
            nt.isEmpty() -> 2 // titre inconnu : on se fie à l'artiste
            st == nt -> 4
            minOf(st.length, nt.length) >= 3 && (st.contains(nt) || nt.contains(st)) -> 2
            else -> {
                // Mots en commun (ordre ou petits mots différents)
                val a = nt.split(' ').filter { it.length > 1 }.toSet()
                val b = st.split(' ').filter { it.length > 1 }.toSet()
                if (a.isNotEmpty() && a.count { it in b } * 10 >= a.size * 6) 2 else 0
            }
        }
        val artist = if (na.isNotEmpty() && sa.isNotEmpty() && (sa.contains(na) || na.contains(sa))) 3 else 0
        return title to artist
    }

    // ---- Analyse de la page ----

    private fun scriptJson(html: String, marker: String): Any? {
        val start = html.indexOf(marker).takeIf { it >= 0 } ?: return null
        val open = html.indexOf('>', start) + 1
        val close = html.indexOf("</script>", open)
        if (open <= 0 || close < 0) return null
        return parseJson(html.substring(open, close))
    }

    private fun parseJson(s: String): Any? = runCatching {
        val t = s.trim()
        if (t.startsWith("[")) JSONArray(t) else JSONObject(t)
    }.getOrNull()

    /** Parcourt tout le JSON et garde les objets « titre + nom d'artiste » (avec leur identifiant). */
    private fun collectSongs(
        node: Any?,
        out: MutableList<Pair<String, SongRef>> = mutableListOf(),
    ): List<Pair<String, SongRef>> {
        when (node) {
            is JSONObject -> {
                val title = node.optString("title")
                val artist = node.optString("artistName")
                if (title.isNotBlank() && artist.isNotBlank() && node.has("duration")) {
                    out += node.optString("id") to SongRef(title, artist)
                }
                node.keys().forEach { collectSongs(node.opt(it), out) }
            }
            is JSONArray -> for (i in 0 until node.length()) collectSongs(node.opt(i), out)
        }
        return out
    }

    private fun collectLdTracks(node: Any?, out: MutableList<SongRef> = mutableListOf()): List<SongRef> {
        when (node) {
            is JSONObject -> {
                if (node.optString("@type") == "MusicRecording") {
                    val artist = when (val a = node.opt("byArtist")) {
                        is JSONObject -> a.optString("name")
                        is JSONArray -> (0 until a.length()).joinToString(", ") { a.optJSONObject(it)?.optString("name").orEmpty() }
                        else -> ""
                    }
                    val title = node.optString("name")
                    if (title.isNotBlank()) out += SongRef(title, artist)
                }
                node.keys().forEach { collectLdTracks(node.opt(it), out) }
            }
            is JSONArray -> for (i in 0 until node.length()) collectLdTracks(node.opt(i), out)
        }
        return out
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")
        .replace("&lt;", "<").replace("&gt;", ">")

    /** Normalisation pour comparer des titres : minuscules, sans accents ni ponctuation. */
    fun norm(s: String): String = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(MARKS, "")
        .replace(BRACKETS, "") // « (Remastered) », « [Official Video] »
        // Lettres de toutes les écritures (japonais, cyrillique, arabe…), pas seulement latines
        .replace(NON_WORD, " ")
        .trim()

    /** Nombre de titres que Spotify montre sans compte pour une playlist. */
    private const val SPOTIFY_EMBED_LIMIT = 100
    private const val MAX_IMPORT = 5000

    // Compilées une seule fois : norm() est appelée des milliers de fois sur une grosse bibliothèque
    private val MARKS = Regex("\\p{M}+")
    private val BRACKETS = Regex("""\s*[(\[].*?[)\]]""")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
}

class ImportException(message: String) : Exception(message) {
    companion object {
        /** Lien de bibliothèque personnelle (privé). */
        const val LIBRARY = "library"
    }
}
