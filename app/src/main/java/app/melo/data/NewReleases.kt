package app.melo.data

import android.content.Context
import app.melo.net.Http
import app.melo.net.UserAgents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Une sortie récente d'un artiste de la bibliothèque. */
data class NewRelease(
    val title: String,
    val artist: String,
    /** Date de sortie « AAAA-MM-JJ ». */
    val date: String,
    /** Album, EP ou single. */
    val type: String,
    val coverUrl: String?,
)

/**
 * « Nouveautés de tes artistes » : sorties des derniers mois des artistes que tu écoutes
 * ou que tu as sur le téléphone. Les dates viennent de l'API publique de Deezer (aucun
 * compte) ; l'écoute et le téléchargement passent ensuite par YouTube Music.
 *
 * Résultat gardé 12 h (fichier) : pas de requêtes à chaque ouverture de l'accueil, et
 * un seul calcul à la fois.
 */
class NewReleases(context: Context) {

    private val file = File(context.filesDir, "new_releases.json")
    private val lock = Mutex()

    private val _items = MutableStateFlow(loadCached()?.second.orEmpty())
    val items: StateFlow<List<NewRelease>> = _items.asStateFlow()

    /**
     * Met à jour si le cache a plus de 12 h ou si les artistes ont changé. [artists] :
     * les plus écoutés d'abord. [owned] : albums déjà sur le téléphone (« artiste|album » normalisés).
     */
    suspend fun refreshIfNeeded(artists: List<String>, owned: Set<String>, lbUser: String = "", lbToken: String = "") = withContext(Dispatchers.IO) {
        if (artists.isEmpty() && lbUser.isBlank()) return@withContext
        // Déjà en cours : on n'en lance pas un second
        if (!lock.tryLock()) return@withContext
        try {
            // Ensemble d'artistes (l'ordre du classement peut bouger sans tout recharger)
            val signature = artists.take(MAX_ARTISTS).map { PlaylistImport.norm(it) }.sorted().joinToString("|") +
                // Compte ListenBrainz connecté ou changé : ses nouveautés s'ajoutent tout de suite
                if (lbUser.isBlank()) "" else "#lb:$lbUser"
            val cached = loadCached()
            val age = System.currentTimeMillis() - file.lastModified()
            // À jour : moins de 12 h, et mêmes artistes (ou artistes changés il y a moins d'1 h : pas de rafale de requêtes)
            // Compte ListenBrainz connecté ou changé : tout de suite (pas d'attente d'1 h)
            val sameLb = cached != null && cached.first.substringAfter("#lb:", "") == signature.substringAfter("#lb:", "")
            if (cached != null && age < MAX_AGE_MS && sameLb && (cached.first == signature || age < MIN_REFRESH_MS)) {
                _items.value = cached.second.filterNot { owns(owned, it) }
                return@withContext
            }
            val fresh = fetch(artists, lbUser, lbToken)
            // Réseau absent : on garde l'ancien résultat plutôt qu'une liste vide
            if (fresh == null) return@withContext
            save(signature, fresh)
            _items.value = fresh.filterNot { owns(owned, it) }
        } finally {
            lock.unlock()
        }
    }

    private fun owns(owned: Set<String>, r: NewRelease) =
        PlaylistImport.norm(LyricsRepo.mainArtist(r.artist)) + "|" + PlaylistImport.norm(r.title) in owned

    /** null si aucune requête n'a abouti (hors ligne). */
    private suspend fun fetch(artists: List<String>, lbUser: String, lbToken: String): List<NewRelease>? = coroutineScope {
        val gate = Semaphore(3)
        val since = java.time.LocalDate.now().minusDays(WINDOW_DAYS).toString()
        val today = java.time.LocalDate.now().toString()
        val anySuccess = java.util.concurrent.atomic.AtomicBoolean(false)
        val results = artists.take(MAX_ARTISTS).map { name ->
            async {
                gate.withPermit {
                    runCatching { releasesOf(name, since, today) }.onSuccess { anySuccess.set(true) }.getOrNull().orEmpty()
                }
            }
        }.awaitAll().flatten()
        // Nouveautés repérées par ListenBrainz (artistes écoutés sur tous tes appareils)
        val lb = if (lbUser.isBlank()) emptyList()
            else runCatching { ListenBrainz.freshReleases(lbUser, lbToken, MAX_LB) }.onSuccess { anySuccess.set(true) }.getOrNull().orEmpty()
        if (!anySuccess.get()) return@coroutineScope null
        (results + lb).distinctBy { PlaylistImport.norm(it.artist) + "|" + PlaylistImport.norm(it.title) }
            .sortedByDescending { it.date }
            .take(MAX_RESULTS)
    }

    private fun releasesOf(name: String, since: String, today: String): List<NewRelease> {
        val target = PlaylistImport.norm(LyricsRepo.mainArtist(name))
        if (target.isBlank()) return emptyList()
        val search = get("https://api.deezer.com/search/artist".toHttpUrl().newBuilder()
            .addQueryParameter("q", LyricsRepo.mainArtist(name)).addQueryParameter("limit", "5").build().toString())
        val artists = search.optJSONArray("data") ?: return emptyList()
        // Seulement le même nom d'artiste (pas un homonyme approchant)
        val artist = (0 until artists.length()).mapNotNull { artists.optJSONObject(it) }
            .firstOrNull { PlaylistImport.norm(it.optString("name")) == target } ?: return emptyList()
        val albums = get("https://api.deezer.com/artist/${artist.optLong("id")}/albums?limit=100").optJSONArray("data") ?: return emptyList()
        return (0 until albums.length()).mapNotNull { albums.optJSONObject(it) }
            .filter { a -> a.optString("release_date").let { it.isNotBlank() && it >= since && it <= today } }
            .map { a ->
                NewRelease(
                    title = a.optString("title"),
                    artist = artist.optString("name"),
                    date = a.optString("release_date"),
                    type = a.optString("record_type"),
                    coverUrl = a.optString("cover_medium").ifBlank { null },
                )
            }
            .filter { it.title.isNotBlank() }
    }

    private fun get(url: String): JSONObject = Http.client.newCall(
        Request.Builder().url(url).header("User-Agent", UserAgents.DESKTOP_FIREFOX).build()
    ).execute().use { r ->
        if (!r.isSuccessful) error("HTTP ${r.code}")
        JSONObject(r.body.string())
    }

    private fun save(signature: String, list: List<NewRelease>) = runCatching {
        val o = JSONObject().put("sig", signature).put("items", JSONArray().apply {
            list.forEach { r ->
                put(JSONObject().put("t", r.title).put("a", r.artist).put("d", r.date).put("k", r.type).put("c", r.coverUrl ?: ""))
            }
        })
        val tmp = File(file.parentFile, "new_releases.json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun loadCached(): Pair<String, List<NewRelease>>? = runCatching {
        val o = JSONObject(file.readText())
        val arr = o.getJSONArray("items")
        o.optString("sig") to (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i) ?: return@mapNotNull null
            NewRelease(r.optString("t"), r.optString("a"), r.optString("d"), r.optString("k"), r.optString("c").ifBlank { null })
        }
    }.getOrNull()

    private companion object {
        const val MAX_AGE_MS = 12L * 3600 * 1000
        const val MIN_REFRESH_MS = 3600L * 1000
        const val WINDOW_DAYS = 120L
        const val MAX_ARTISTS = 15
        const val MAX_RESULTS = 25
        const val MAX_LB = 15
    }
}
