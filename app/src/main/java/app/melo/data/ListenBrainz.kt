package app.melo.data

import android.content.Context
import app.melo.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Une playlist générée pour toi par ListenBrainz (Weekly Jams, Weekly Exploration…). */
data class LbPlaylist(
    /** Identifiant MusicBrainz de la playlist. */
    val id: String,
    /** Titre d'origine (« Weekly Jams for x, week of … »). */
    val title: String,
    /** Famille de la playlist (« weekly-jams », « daily-jams »…), vide si inconnue. */
    val kind: String,
    /** Date de création (ISO 8601). */
    val date: String,
    /** Pochette d'un des premiers titres (si connue). */
    val coverUrl: String? = null,
)

/** Un titre d'une playlist ListenBrainz (connu par son nom : la lecture passe par YouTube Music). */
data class LbTrack(val title: String, val artist: String, val album: String, val durationSec: Long, val coverUrl: String?)

/** Titre reconnu par ListenBrainz (noms officiels MusicBrainz). */
data class LbMatch(val title: String, val artist: String, val album: String, val recordingMbid: String)

/**
 * ListenBrainz au-delà des écoutes envoyées : playlists faites pour toi, nouveautés des
 * artistes écoutés, et noms officiels des titres (pour des scrobbles propres).
 * Rien ne part si aucun jeton n'est enregistré.
 */
object ListenBrainz {

    private const val API = "https://api.listenbrainz.org/1"

    /** Nom du compte du jeton enregistré (gardé dans les réglages). null : pas connecté ou hors ligne. */
    suspend fun userName(prefs: Prefs): String? = withContext(Dispatchers.IO) {
        val token = prefs.listenBrainzToken.value
        if (token.isBlank()) return@withContext null
        prefs.listenBrainzUser.value.takeIf { it.isNotBlank() }?.let { return@withContext it }
        val o = runCatching { get("$API/validate-token", token) }.getOrNull() ?: return@withContext null
        val name = o.optString("user_name").takeIf { o.optBoolean("valid") && it.isNotBlank() } ?: return@withContext null
        // Jeton changé pendant la requête : on n'associe pas le nom à un autre jeton
        if (prefs.listenBrainzToken.value == token) prefs.setListenBrainzUser(name)
        name
    }

    /** Playlists faites pour [user], la plus récente de chaque famille d'abord. */
    fun createdFor(user: String, token: String): List<LbPlaylist> {
        val url = "$API/user/".toHttpUrl().newBuilder().addPathSegment(user).addPathSegments("playlists/createdfor")
            .addQueryParameter("count", "25").build().toString()
        val arr = get(url, token).optJSONArray("playlists") ?: return emptyList()
        // Heure UTC « AAAA-MM-JJTHH:MM:SS » : comparable telle quelle aux dates d'expiration
        val now = java.time.Instant.now().toString().take(19)
        val all = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.optJSONObject("playlist")?.let { parsePlaylistInfo(it, now) } }
        // Une seule par famille, la plus récente (« Top Discoveries » : la dernière année)
        return all.sortedWith(compareByDescending<LbPlaylist> { it.date.take(10) }.thenByDescending { it.kind })
            .distinctBy { family(it.kind).ifBlank { it.id } }
    }

    /** « top-discoveries-of-2025 » → « top-discoveries » (une famille par type de playlist). */
    internal fun family(kind: String): String = kind.replace(Regex("""-of-\d{4}$"""), "")

    /** null si la playlist a expiré (une Weekly Jams de l'été dernier ne sert plus). */
    private fun parsePlaylistInfo(pl: JSONObject, now: String): LbPlaylist? {
        val id = mbidOf(pl.optString("identifier")) ?: return null
        val meta = pl.optJSONObject("extension")?.optJSONObject(JSPF_PLAYLIST)?.optJSONObject("additional_metadata")
        val kind = meta?.optJSONObject("algorithm_metadata")?.optString("source_patch").orEmpty()
        val expires = meta?.optString("expires_at").orEmpty()
        if (expires.length >= 19 && expires.take(19) < now) return null
        return LbPlaylist(id, pl.optString("title"), kind, pl.optString("date"))
    }

    /** Titres d'une playlist (format JSPF). */
    fun playlistTracks(id: String, token: String): List<LbTrack> {
        val url = "$API/playlist/".toHttpUrl().newBuilder().addPathSegment(id).build().toString()
        val arr = get(url, token).optJSONObject("playlist")?.optJSONArray("track") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val t = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = t.optString("title").trim()
            val artist = t.optString("creator").trim()
            if (title.isBlank() || artist.isBlank()) return@mapNotNull null
            val meta = t.optJSONObject("extension")?.optJSONObject(JSPF_TRACK)?.optJSONObject("additional_metadata")
            LbTrack(title, artist, t.optString("album").trim(), t.optLong("duration", 0L) / 1000,
                coverOf(meta?.optString("caa_release_mbid"), meta?.optLong("caa_id", 0L) ?: 0L))
        }
    }

    /**
     * Sorties des 3 derniers mois des artistes que [user] écoute (d'après ListenBrainz),
     * les plus écoutés d'abord ([limit] au plus).
     */
    fun freshReleases(user: String, token: String, limit: Int): List<NewRelease> {
        val url = "$API/user/".toHttpUrl().newBuilder().addPathSegment(user).addPathSegment("fresh_releases")
            .addQueryParameter("days", "90").addQueryParameter("past", "true").addQueryParameter("future", "false")
            .build().toString()
        val arr = get(url, token).optJSONObject("payload")?.optJSONArray("releases") ?: return emptyList()
        val today = java.time.LocalDate.now().toString()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .filter { r -> r.optString("release_date").let { it.length >= 10 && it.take(10) <= today } }
            .sortedByDescending { it.optInt("confidence", 0) }
            .take(limit)
            .mapNotNull { r ->
                val title = r.optString("release_name").trim()
                val artist = r.optString("artist_credit_name").trim()
                if (title.isBlank() || artist.isBlank()) return@mapNotNull null
                NewRelease(
                    title = title,
                    artist = artist,
                    date = r.optString("release_date").take(10),
                    type = r.optString("release_group_primary_type").lowercase(),
                    coverUrl = coverOf(r.optString("caa_release_mbid"), r.optLong("caa_id", 0L)),
                )
            }
    }

    /**
     * Noms officiels d'un titre. null si ListenBrainz ne le connaît pas, ou si sa réponse
     * ne ressemble pas assez au titre écouté (pas de mauvais remplacement).
     */
    fun lookup(artist: String, title: String, token: String): LbMatch? {
        if (artist.isBlank() || title.isBlank()) return null
        val url = "$API/metadata/lookup/".toHttpUrl().newBuilder()
            .addQueryParameter("artist_name", artist).addQueryParameter("recording_name", title)
            .addQueryParameter("metadata", "false").build().toString()
        val o = get(url, token)
        val mbid = o.optString("recording_mbid")
        val name = o.optString("recording_name").trim()
        val credit = o.optString("artist_credit_name").trim()
        if (mbid.isBlank() || name.isBlank() || credit.isBlank()) return null
        if (!ScrobbleMeta.sameTrack(artist, title, credit, name)) return null
        return LbMatch(name, credit, o.optString("release_name").trim(), mbid)
    }

    /** « https://listenbrainz.org/playlist/<mbid> » → mbid. */
    internal fun mbidOf(identifier: String): String? =
        Regex("""[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""").find(identifier.lowercase())?.value

    private fun coverOf(releaseMbid: String?, caaId: Long): String? =
        if (releaseMbid.isNullOrBlank() || caaId <= 0) null
        else "https://coverartarchive.org/release/$releaseMbid/$caaId-250.jpg"

    private fun get(url: String, token: String): JSONObject {
        val req = Request.Builder().url(url).apply { if (token.isNotBlank()) header("Authorization", "Token $token") }.build()
        val (code, body) = Http.client.newCall(req).execute().use { r -> r.code to r.body.string() }
        // Jeton refusé (révoqué) : les données publiques restent lisibles sans lui
        if (code == 401 && token.isNotBlank()) return get(url, "")
        if (code !in 200..299) error("ListenBrainz : HTTP $code")
        return JSONObject(body)
    }

    private const val JSPF_PLAYLIST = "https://musicbrainz.org/doc/jspf#playlist"
    private const val JSPF_TRACK = "https://musicbrainz.org/doc/jspf#track"
}

/**
 * « Pour toi » : les playlists ListenBrainz du compte connecté, gardées 6 h (fichier)
 * pour ne pas interroger le serveur à chaque ouverture de l'accueil.
 */
class ForYou(context: Context, private val prefs: Prefs) {

    private val file = File(context.filesDir, "lb_playlists.json")
    private val lock = Mutex()
    /** Playlists dont la pochette a déjà été recherchée depuis le lancement. */
    private val coverTried = java.util.Collections.synchronizedSet(HashSet<String>())

    private val _items = MutableStateFlow(loadCached()?.second.orEmpty())
    val items: StateFlow<List<LbPlaylist>> = _items.asStateFlow()

    suspend fun refreshIfNeeded(force: Boolean = false) = withContext(Dispatchers.IO) {
        val token = prefs.listenBrainzToken.value
        if (token.isBlank()) { _items.value = emptyList(); return@withContext }
        if (!lock.tryLock()) return@withContext
        try {
            val user = ListenBrainz.userName(prefs) ?: return@withContext
            val cached = loadCached()
            val fresh = System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS
            if (!force && cached != null && cached.first == user && fresh) {
                _items.value = cached.second
                // Pochettes manquées (réseau coupé) : un nouvel essai par lancement de l'appli
                val missing = cached.second.filter { it.coverUrl == null && coverTried.add(it.id) }
                if (missing.isEmpty()) return@withContext
                val filled = cached.second.map { p ->
                    if (p !in missing) p
                    else p.copy(coverUrl = runCatching { ListenBrainz.playlistTracks(p.id, token).firstNotNullOfOrNull { it.coverUrl } }.getOrNull())
                }
                if (prefs.listenBrainzToken.value != token || filled == cached.second) return@withContext
                // Garde l'âge du cache : la liste sera relue à l'heure prévue
                val age = file.lastModified()
                save(user, filled)
                file.setLastModified(age)
                _items.value = filled
                return@withContext
            }
            val lists = runCatching { ListenBrainz.createdFor(user, token) }.getOrNull() ?: return@withContext
            // Pochette : celle du premier titre qui en a une (une requête par playlist, 6 au plus) ;
            // déjà connue (même playlist) : pas de nouvelle requête
            val knownCovers = cached?.second.orEmpty().associate { it.id to it.coverUrl }
            val withCovers = lists.take(MAX_PLAYLISTS).map { p ->
                val cover = knownCovers[p.id]
                    ?: runCatching { ListenBrainz.playlistTracks(p.id, token).firstNotNullOfOrNull { it.coverUrl } }.getOrNull()
                p.copy(coverUrl = cover)
            }
            // Déconnecté pendant le chargement : rien n'est gardé
            if (prefs.listenBrainzToken.value != token) return@withContext
            save(user, withCovers)
            _items.value = withCovers
        } finally {
            lock.unlock()
        }
    }

    fun clear() {
        _items.value = emptyList()
        file.delete()
    }

    private fun save(user: String, list: List<LbPlaylist>) = runCatching {
        val o = JSONObject().put("user", user).put("items", JSONArray().apply {
            list.forEach { p -> put(JSONObject().put("id", p.id).put("t", p.title).put("k", p.kind).put("d", p.date).put("c", p.coverUrl ?: "")) }
        })
        val tmp = File(file.parentFile, "lb_playlists.json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun loadCached(): Pair<String, List<LbPlaylist>>? = runCatching {
        val o = JSONObject(file.readText())
        val arr = o.getJSONArray("items")
        o.optString("user") to (0 until arr.length()).mapNotNull { i ->
            val p = arr.optJSONObject(i) ?: return@mapNotNull null
            LbPlaylist(p.optString("id"), p.optString("t"), p.optString("k"), p.optString("d"), p.optString("c").ifBlank { null })
        }.filter { it.id.isNotBlank() }
    }.getOrNull()

    private companion object {
        const val MAX_AGE_MS = 6L * 3600 * 1000
        const val MAX_PLAYLISTS = 6
    }
}
