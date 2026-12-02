package app.melo.data

import android.content.Context
import app.melo.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Un concert (source : Ticketmaster). */
data class Concert(
    val id: String,
    /** Nom de l'événement (« Artiste - Tournée 2027 »). */
    val name: String,
    /** Artistes à l'affiche. */
    val artists: List<String>,
    /** « AAAA-MM-JJ » (heure locale de la salle). */
    val date: String,
    /** « HH:mm », vide si inconnue. */
    val time: String,
    val venue: String,
    val city: String,
    val country: String,
    /** Page de l'événement (billets). */
    val url: String,
    val imageUrl: String?,
    val lat: Double?,
    val lon: Double?,
    /** onsale, offsale, postponed, rescheduled… (les annulés sont écartés). */
    val status: String,
    /** Artiste que tu écoutes, s'il est à l'affiche. */
    val myArtist: String? = null,
    /** Distance depuis ta ville (km), si elle est choisie. */
    val distanceKm: Int? = null,
)

/** Ville trouvée pour « près de chez toi ». */
data class Place(val name: String, val region: String, val country: String, val countryCode: String, val lat: Double, val lon: Double)

/** Tout ce que la page Concerts affiche. */
data class ConcertsState(
    /** Dates des artistes que tu écoutes (partout). */
    val mine: List<Concert> = emptyList(),
    /** Concerts autour de ta ville (tous artistes). */
    val nearby: List<Concert> = emptyList(),
    val updatedAt: Long = 0L,
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * Concerts des artistes écoutés et concerts à proximité, via l'API Discovery de
 * Ticketmaster (clé gratuite de l'utilisateur). La position est une ville choisie à la
 * main : aucune permission de localisation. Résultats gardés 12 h.
 */
class Concerts(context: Context, private val prefs: Prefs) {

    private val file = File(context.filesDir, "concerts.json")
    private val attractionsFile = File(context.filesDir, "concert_artists.json")
    private val seenFile = File(context.filesDir, "concerts_seen.json")
    private val lock = Mutex()

    private val _state = MutableStateFlow(loadCached()?.second ?: ConcertsState())
    val state: StateFlow<ConcertsState> = _state.asStateFlow()

    /** Identifiant Ticketmaster de chaque artiste (nom normalisé → id, vide = inconnu), avec sa date. */
    private val attractions = HashMap<String, Pair<String, Long>>().apply { putAll(loadAttractions()) }

    /**
     * Met à jour si c'est l'heure (12 h), si la clé, la ville ou le rayon ont changé, ou
     * si [force]. Renvoie les nouveaux concerts de tes artistes près de chez toi (pour
     * une notification) ; vide la première fois.
     */
    suspend fun refreshIfNeeded(artists: List<String>, force: Boolean = false): List<Concert> = withContext(Dispatchers.IO) {
        val key = prefs.ticketmasterKey.value
        if (key.isBlank()) { _state.value = ConcertsState(); return@withContext emptyList() }
        // Déjà en cours : il sera relancé à la fin (une ville changée entre-temps n'est pas perdue)
        if (!lock.tryLock()) { rerun = true; return@withContext emptyList() }
        rerun = false
        var again = false
        val found = try {
            val place = prefs.concertPlace.value
            val radius = prefs.concertRadiusKm.value
            val settings = listOf(key.hashCode(), place.name, place.lat, place.lon, radius).joinToString("|")
            val artistSig = artists.take(MAX_ARTISTS).map { PlaylistImport.norm(it) }.sorted().joinToString("|")
            val cached = loadCached()
            val age = System.currentTimeMillis() - (cached?.second?.updatedAt ?: 0L)
            val sameSettings = cached != null && cached.first.substringBefore('#') == settings
            val sameArtists = cached != null && cached.first.substringAfter('#') == artistSig
            if (!force && sameSettings && age < MAX_AGE_MS && (sameArtists || age < MIN_REFRESH_MS)) {
                _state.value = cached!!.second
                emptyList()
            } else {
                _state.value = _state.value.copy(loading = true, error = null)
                val result = runCatching { fetchAll(key, artists.take(MAX_ARTISTS), place, radius) }
                val error = result.exceptionOrNull()
                if (error is kotlinx.coroutines.CancellationException) {
                    _state.value = _state.value.copy(loading = false)
                    throw error
                }
                val fresh = result.getOrNull()
                if (prefs.ticketmasterKey.value != key || prefs.concertPlace.value != place || prefs.concertRadiusKm.value != radius) {
                    // Clé ou ville changées pendant le chargement : ce résultat n'est plus le bon, on recommence
                    _state.value = _state.value.copy(loading = false)
                    again = true
                    emptyList()
                } else if (fresh == null) {
                    _state.value = _state.value.copy(loading = false, error = describe(error!!))
                    emptyList()
                } else {
                    save("$settings#$artistSig", fresh)
                    saveAttractions()
                    _state.value = fresh
                    // Autre ville ou autre clé : ses concerts ne sont pas des « nouvelles dates »
                    newForNotification(fresh, quiet = !sameSettings)
                }
            }
        } finally {
            lock.unlock()
        }
        if (again || rerun) refreshIfNeeded(artists, force = false) + found else found
    }

    @Volatile private var rerun = false

    /** Oublie les résultats (clé retirée). */
    fun clear() {
        _state.value = ConcertsState()
        file.delete()
        seenFile.delete()
    }

    /** Un concert vaut une notification / la section de l'accueil : près de ta ville, sinon dans ton pays. */
    fun isRelevant(c: Concert): Boolean {
        val place = prefs.concertPlace.value
        return if (place.isSet) c.distanceKm != null && c.distanceKm <= prefs.concertRadiusKm.value
        else c.country.equals(defaultCountry(), ignoreCase = true)
    }

    private fun defaultCountry() = java.util.Locale.getDefault().country.ifBlank { "FR" }

    // ---------------------------------------------------------------- Ticketmaster

    private suspend fun fetchAll(key: String, artists: List<String>, place: Prefs.ConcertPlace, radius: Int): ConcertsState {
        val now = System.currentTimeMillis()
        val today = java.time.LocalDate.now().toString()
        val myNames = HashMap<String, String>() // nom normalisé → nom affiché
        artists.forEach { a -> LyricsRepo.mainArtist(a).takeIf { it.isNotBlank() }?.let { myNames.putIfAbsent(PlaylistImport.norm(it), it) } }

        // 1. Dates de tes artistes (identifiant Ticketmaster retrouvé une fois par mois)
        val mine = ArrayList<Concert>()
        val myIds = HashMap<String, String>() // id Ticketmaster → nom affiché
        // Un artiste en erreur (réseau instable) n'empêche pas les autres ; une clé refusée, si
        var failures = 0
        var lastError: Throwable? = null
        for ((norm, display) in myNames) {
            try {
                val id = attractionId(key, norm, display, now) ?: continue
                myIds[id] = display
                val url = base("events.json", key)
                    .addQueryParameter("attractionId", id)
                    .addQueryParameter("size", "100").addQueryParameter("sort", "date,asc")
                    .build().toString()
                mine += parseEvents(call(url)).map { it.first.copy(myArtist = display) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException || e is TicketmasterKeyException) throw e
                failures++
                lastError = e
            }
        }
        // Rien n'a abouti (hors ligne) : erreur, l'ancien résultat reste affiché
        if (myNames.isNotEmpty() && failures == myNames.size) throw lastError!!

        // 2. Concerts autour de ta ville (tous artistes ; les tiens sont repérés)
        val nearby = ArrayList<Concert>()
        if (place.isSet) {
            val gh = Geohash.encode(place.lat, place.lon, 7)
            for (page in 0 until NEARBY_PAGES) {
                val url = base("events.json", key)
                    .addQueryParameter("geoPoint", gh).addQueryParameter("radius", radius.toString()).addQueryParameter("unit", "km")
                    .addQueryParameter("classificationName", "music")
                    .addQueryParameter("size", "100").addQueryParameter("page", page.toString())
                    .addQueryParameter("sort", "date,asc")
                    .build().toString()
                val o = call(url)
                nearby += parseEvents(o).map { (c, ids) ->
                    val mineBy = ids.firstNotNullOfOrNull { myIds[it] }
                        ?: c.artists.firstNotNullOfOrNull { myNames[PlaylistImport.norm(it)] }
                    c.copy(myArtist = mineBy)
                }
                val pageInfo = o.optJSONObject("page")
                if (pageInfo == null || page + 1 >= pageInfo.optInt("totalPages", 0)) break
            }
        }

        fun finish(list: List<Concert>) = list
            .filter { it.date >= today && it.status != "canceled" && it.status != "cancelled" }
            .map { c -> c.copy(distanceKm = if (place.isSet && c.lat != null && c.lon != null) distanceKm(place.lat, place.lon, c.lat, c.lon) else null) }
            .distinctBy { it.id }
            .sortedWith(compareBy<Concert>({ it.date }, { it.time }))

        return ConcertsState(mine = finish(mine), nearby = finish(nearby), updatedAt = now)
    }

    /** Identifiant Ticketmaster de l'artiste (même nom exactement), mis en cache. */
    private suspend fun attractionId(key: String, norm: String, display: String, now: Long): String? {
        attractions[norm]?.let { (id, at) ->
            val ttl = if (id.isBlank()) UNKNOWN_TTL_MS else KNOWN_TTL_MS
            if (now - at < ttl) return id.ifBlank { null }
        }
        val url = base("attractions.json", key)
            .addQueryParameter("keyword", display)
            .addQueryParameter("classificationName", "music")
            .addQueryParameter("size", "10")
            .build().toString()
        val arr = call(url).optJSONObject("_embedded")?.optJSONArray("attractions")
        val id = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }
            .firstOrNull { PlaylistImport.norm(it.optString("name")) == norm }?.optString("id").orEmpty()
        attractions[norm] = id to now
        return id.ifBlank { null }
    }

    /** Événements d'une réponse, avec les identifiants des artistes à l'affiche. */
    private fun parseEvents(o: JSONObject): List<Pair<Concert, List<String>>> {
        val arr = o.optJSONObject("_embedded")?.optJSONArray("events") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseEvent) }
    }

    internal fun parseEvent(e: JSONObject): Pair<Concert, List<String>>? {
        val id = e.optString("id").ifBlank { return null }
        val start = e.optJSONObject("dates")?.optJSONObject("start")
        val date = start?.optString("localDate").orEmpty()
        if (date.length != 10) return null
        val time = start?.optString("localTime").orEmpty().take(5).takeIf { start?.optBoolean("timeTBA") != true && it.length == 5 }.orEmpty()
        val status = e.optJSONObject("dates")?.optJSONObject("status")?.optString("code").orEmpty()
        val emb = e.optJSONObject("_embedded")
        val venue = emb?.optJSONArray("venues")?.optJSONObject(0)
        val attrs = emb?.optJSONArray("attractions")
        val attrList = (0 until (attrs?.length() ?: 0)).mapNotNull { attrs?.optJSONObject(it) }
        val loc = venue?.optJSONObject("location")
        val concert = Concert(
            id = id,
            name = e.optString("name"),
            artists = attrList.map { it.optString("name").trim() }.filter { it.isNotBlank() },
            date = date,
            time = time,
            venue = venue?.optString("name").orEmpty(),
            city = venue?.optJSONObject("city")?.optString("name").orEmpty(),
            country = venue?.optJSONObject("country")?.optString("countryCode").orEmpty(),
            url = e.optString("url"),
            imageUrl = bestImage(e.optJSONArray("images")),
            // Nombres envoyés comme texte (« 45.75 »)
            lat = loc?.optString("latitude")?.toDoubleOrNull(),
            lon = loc?.optString("longitude")?.toDoubleOrNull(),
            status = status,
        )
        return concert to attrList.map { it.optString("id") }.filter { it.isNotBlank() }
    }

    /** Image paysage de taille moyenne (les vignettes de la page font environ 300 px). */
    private fun bestImage(arr: JSONArray?): String? {
        val list = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }.filter { it.optString("url").isNotBlank() }
        if (list.isEmpty()) return null
        val wide = list.filter { it.optString("ratio") == "16_9" || it.optString("ratio") == "3_2" }.ifEmpty { list }
        return (wide.filter { it.optInt("width") in 300..1100 }.minByOrNull { it.optInt("width") }
            ?: wide.maxByOrNull { it.optInt("width") })?.optString("url")
    }

    private fun base(path: String, key: String) = "$API$path".toHttpUrl().newBuilder()
        .addQueryParameter("apikey", key)
        // Sans cela, l'API ne renvoie que les événements en anglais (pas ceux des sites européens)
        .addQueryParameter("locale", "*")

    private val pace = Mutex()
    private var lastCall = 0L

    /** Appel espacé (5 requêtes par seconde au plus, quota de la clé gratuite) ; un nouvel essai si trop rapide. */
    private suspend fun call(url: String): JSONObject {
        repeat(3) { attempt ->
            pace.withLock {
                val wait = lastCall + MIN_GAP_MS - System.currentTimeMillis()
                if (wait > 0) delay(wait)
                lastCall = System.currentTimeMillis()
            }
            val (code, body) = Http.client.newCall(Request.Builder().url(url).build()).execute().use { r -> r.code to r.body.string() }
            when {
                code == 200 -> return JSONObject(body)
                code == 401 || code == 403 -> throw TicketmasterKeyException()
                code == 429 && attempt < 2 -> delay(1500L * (attempt + 1))
                else -> error("Ticketmaster : HTTP $code")
            }
        }
        error("Ticketmaster : trop de requêtes")
    }

    // ---------------------------------------------------------------- Nouveautés (notification)

    private fun newForNotification(s: ConcertsState, quiet: Boolean): List<Concert> {
        val relevant = s.mine.filter(::isRelevant)
        val firstTime = !seenFile.exists()
        val seen = loadSeen()
        val fresh = if (firstTime || quiet) emptyList() else relevant.filter { it.id !in seen }
        // Gardé : ce qu'on vient de voir + l'ancien (borné), pour ne jamais notifier deux fois
        saveSeen((relevant.map { it.id } + seen).distinct().take(MAX_SEEN))
        return fresh
    }

    private fun loadSeen(): List<String> = runCatching {
        val a = JSONArray(seenFile.readText()); (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    private fun saveSeen(ids: List<String>) = runCatching { writeAtomic(seenFile, JSONArray(ids).toString()) }

    // ---------------------------------------------------------------- Fichiers

    private fun save(signature: String, s: ConcertsState) = runCatching {
        fun list(l: List<Concert>) = JSONArray().apply {
            l.forEach { c ->
                put(JSONObject().put("id", c.id).put("n", c.name).put("a", JSONArray(c.artists)).put("d", c.date).put("t", c.time)
                    .put("v", c.venue).put("c", c.city).put("co", c.country).put("u", c.url).put("i", c.imageUrl ?: "")
                    .put("la", c.lat ?: JSONObject.NULL).put("lo", c.lon ?: JSONObject.NULL).put("s", c.status)
                    .put("m", c.myArtist ?: "").put("km", c.distanceKm ?: JSONObject.NULL))
            }
        }
        writeAtomic(file, JSONObject().put("sig", signature).put("at", s.updatedAt).put("mine", list(s.mine)).put("near", list(s.nearby)).toString())
    }

    private fun loadCached(): Pair<String, ConcertsState>? = runCatching {
        val o = JSONObject(file.readText())
        fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { i ->
            val c = a?.optJSONObject(i) ?: return@mapNotNull null
            val artists = c.optJSONArray("a")
            Concert(
                id = c.optString("id"), name = c.optString("n"),
                artists = (0 until (artists?.length() ?: 0)).map { artists!!.optString(it) },
                date = c.optString("d"), time = c.optString("t"), venue = c.optString("v"), city = c.optString("c"),
                country = c.optString("co"), url = c.optString("u"), imageUrl = c.optString("i").ifBlank { null },
                lat = if (c.isNull("la")) null else c.optDouble("la"), lon = if (c.isNull("lo")) null else c.optDouble("lo"),
                status = c.optString("s"), myArtist = c.optString("m").ifBlank { null },
                distanceKm = if (c.isNull("km")) null else c.optInt("km"),
            )
        }
        // Dates passées depuis le dernier chargement : retirées tout de suite
        val today = java.time.LocalDate.now().toString()
        o.optString("sig") to ConcertsState(
            mine = list(o.optJSONArray("mine")).filter { it.date >= today },
            nearby = list(o.optJSONArray("near")).filter { it.date >= today },
            updatedAt = o.optLong("at"),
        )
    }.getOrNull()

    private fun loadAttractions(): Map<String, Pair<String, Long>> = runCatching {
        val o = JSONObject(attractionsFile.readText())
        o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { it.optString("id") to it.optLong("at") } }
    }.getOrDefault(emptyMap())

    private fun saveAttractions() = runCatching {
        val o = JSONObject()
        attractions.forEach { (k, v) -> o.put(k, JSONObject().put("id", v.first).put("at", v.second)) }
        writeAtomic(attractionsFile, o.toString())
    }

    private fun writeAtomic(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun describe(e: Throwable): String = when (e) {
        is TicketmasterKeyException -> "TM_KEY"
        is java.io.IOException -> "NETWORK"
        else -> e.message ?: e.javaClass.simpleName
    }

    companion object {
        private const val API = "https://app.ticketmaster.com/discovery/v2/"
        private const val MAX_AGE_MS = 12L * 3600 * 1000
        private const val MIN_REFRESH_MS = 3600L * 1000
        private const val KNOWN_TTL_MS = 30L * 24 * 3600 * 1000
        private const val UNKNOWN_TTL_MS = 7L * 24 * 3600 * 1000
        private const val MIN_GAP_MS = 250L
        private const val NEARBY_PAGES = 2
        private const val MAX_SEEN = 3000
        /** Artistes suivis (les plus écoutés). */
        const val MAX_ARTISTS = 40

        /** Distance à vol d'oiseau, en km. */
        fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
            val r = 6371.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = Math.sin(dLat / 2).let { it * it } +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2).let { it * it }
            return Math.round(2 * r * Math.asin(Math.sqrt(a.coerceIn(0.0, 1.0)))).toInt()
        }

        /** Villes correspondant à un nom (Open-Meteo, sans clé ni compte). */
        suspend fun searchPlaces(query: String): List<Place> = withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.length < 2) return@withContext emptyList()
            val lang = java.util.Locale.getDefault().language.ifBlank { "fr" }
            val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
                .addQueryParameter("name", q).addQueryParameter("count", "8")
                .addQueryParameter("language", lang).addQueryParameter("format", "json").build().toString()
            val o = Http.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                JSONObject(r.body.string())
            }
            val arr = o.optJSONArray("results") ?: return@withContext emptyList()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { p ->
                val lat = p.optDouble("latitude"); val lon = p.optDouble("longitude")
                if (lat.isNaN() || lon.isNaN()) return@mapNotNull null
                Place(p.optString("name"), p.optString("admin1"), p.optString("country"), p.optString("country_code"), lat, lon)
            }
        }
    }
}

class TicketmasterKeyException : Exception("Ticketmaster : clé refusée")

/** Geohash (position compacte demandée par Ticketmaster). */
object Geohash {
    private const val BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"

    fun encode(lat: Double, lon: Double, precision: Int): String {
        var latMin = -90.0; var latMax = 90.0
        var lonMin = -180.0; var lonMax = 180.0
        val sb = StringBuilder()
        var bit = 0; var ch = 0; var even = true
        while (sb.length < precision) {
            if (even) {
                val mid = (lonMin + lonMax) / 2
                if (lon >= mid) { ch = ch or (1 shl (4 - bit)); lonMin = mid } else lonMax = mid
            } else {
                val mid = (latMin + latMax) / 2
                if (lat >= mid) { ch = ch or (1 shl (4 - bit)); latMin = mid } else latMax = mid
            }
            even = !even
            if (bit < 4) bit++ else { sb.append(BASE32[ch]); bit = 0; ch = 0 }
        }
        return sb.toString()
    }
}
