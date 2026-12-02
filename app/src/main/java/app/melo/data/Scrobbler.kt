package app.melo.data

import android.content.Context
import app.melo.net.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Envoi des écoutes (« scrobbling ») vers Last.fm et/ou ListenBrainz, seulement si
 * l'utilisateur a connecté un compte. Les écoutes attendent sur le téléphone tant
 * que le réseau manque, puis partent par lots. Rien n'est envoyé sinon.
 */
class Scrobbler(context: Context, private val prefs: Prefs, private val scope: CoroutineScope) {

    private data class Pending(
        val artist: String, val track: String, val album: String, val at: Long, val durationSec: Long,
        val lfmDone: Boolean, val lbDone: Boolean,
        /** Identifiant MusicBrainz du titre, s'il a été reconnu par ListenBrainz. */
        val mbid: String = "",
    )

    private val file = File(context.filesDir, "scrobbles.json")
    private val queueLock = Any()
    private var queue: List<Pending> = load()
    private val sending = Mutex()

    private val _pendingCount = MutableStateFlow(queue.size)
    /** Écoutes pas encore envoyées. */
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val lastFmOn get() = prefs.lastFm.value.connected
    private val listenBrainzOn get() = prefs.listenBrainzToken.value.isNotBlank()

    /**
     * Une écoute réelle (comptée dans l'historique) : noms nettoyés (« (Official Video) »,
     * « Artiste - Titre »…), reconnus par ListenBrainz si un compte y est connecté, puis
     * mis en attente et envoyés.
     */
    fun onListen(title: String, artist: String, album: String, durationSec: Long, at: Long = System.currentTimeMillis()) {
        if (!lastFmOn && !listenBrainzOn) return
        if (title.isBlank() || artist.isBlank()) return
        // Last.fm demande l'heure du début de l'écoute (comptée après 30 s)
        val started = (at - minOf(30_000L, durationSec * 500)) / 1000
        val lfm = !lastFmOn
        val lb = !listenBrainzOn
        val (cleanTitle, cleanArtist) = ScrobbleMeta.clean(title, artist)
        scope.launch(Dispatchers.IO) {
            val token = prefs.listenBrainzToken.value
            // Hors ligne ou titre inconnu : on garde les noms nettoyés
            val match = if (token.isBlank()) null
                else runCatching { ListenBrainz.lookup(cleanArtist, cleanTitle, token) }.getOrNull()
            val p = Pending(
                artist = match?.artist ?: cleanArtist,
                track = match?.title ?: cleanTitle,
                album = album.ifBlank { match?.album.orEmpty() },
                at = started, durationSec = durationSec, lfmDone = lfm, lbDone = lb,
                mbid = match?.recordingMbid.orEmpty(),
            )
            synchronized(queueLock) {
                queue = (queue + p).takeLast(MAX_PENDING)
                persist()
            }
            flush()
        }
    }

    /** Envoie ce qui attend (au démarrage, après une écoute, après une connexion). */
    fun flush() {
        scope.launch(Dispatchers.IO) {
            // Un seul envoi à la fois ; un envoi en cours prendra aussi les nouvelles écoutes au prochain appel
            if (!sending.tryLock()) return@launch
            try {
                if (lastFmOn) sendLastFm()
                if (listenBrainzOn) sendListenBrainz()
                synchronized(queueLock) {
                    // Service déconnecté entre-temps : ses écoutes ne sont plus à envoyer
                    queue = queue.map { it.copy(lfmDone = it.lfmDone || !lastFmOn, lbDone = it.lbDone || !listenBrainzOn) }
                        .filterNot { it.lfmDone && it.lbDone }
                    persist()
                }
            } finally {
                sending.unlock()
            }
        }
    }

    // ---------------------------------------------------------------- Last.fm

    private fun sendLastFm() {
        val lfm = prefs.lastFm.value
        while (true) {
            val batch = synchronized(queueLock) { queue.filter { !it.lfmDone }.take(50) }
            if (batch.isEmpty()) return
            val params = sortedMapOf("method" to "track.scrobble", "api_key" to lfm.apiKey, "sk" to lfm.session)
            batch.forEachIndexed { i, p ->
                params["artist[$i]"] = p.artist
                params["track[$i]"] = p.track
                params["timestamp[$i]"] = p.at.toString()
                if (p.album.isNotBlank()) params["album[$i]"] = p.album
                if (p.durationSec > 0) params["duration[$i]"] = p.durationSec.toString()
            }
            val result = runCatching { lastFmCall(params, lfm.secret) }
            val error = result.exceptionOrNull()
            if (error != null) { _lastError.value = error.message; return } // réseau ou compte : on réessaiera plus tard
            _lastError.value = null
            val sent = batch.toSet()
            synchronized(queueLock) { queue = queue.map { if (it in sent) it.copy(lfmDone = true) else it }; persist() }
        }
    }

    // ---------------------------------------------------------------- ListenBrainz

    private fun sendListenBrainz() {
        val token = prefs.listenBrainzToken.value
        while (true) {
            val batch = synchronized(queueLock) { queue.filter { !it.lbDone }.take(100) }
            if (batch.isEmpty()) return
            val body = JSONObject().put("listen_type", if (batch.size == 1) "single" else "import").put("payload", JSONArray().apply {
                batch.forEach { p ->
                    put(JSONObject().put("listened_at", p.at).put("track_metadata", JSONObject().apply {
                        put("artist_name", p.artist); put("track_name", p.track)
                        if (p.album.isNotBlank()) put("release_name", p.album)
                        put("additional_info", JSONObject().put("submission_client", "MeloDyx").apply {
                            if (p.durationSec > 0) put("duration", p.durationSec)
                            if (p.mbid.isNotBlank()) put("recording_mbid", p.mbid)
                        })
                    }))
                }
            })
            val ok = runCatching {
                Http.client.newCall(
                    Request.Builder().url("https://api.listenbrainz.org/1/submit-listens")
                        .header("Authorization", "Token $token")
                        .post(body.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { r -> if (!r.isSuccessful) error("ListenBrainz : HTTP ${r.code}") }
            }
            val error = ok.exceptionOrNull()
            if (error != null) { _lastError.value = error.message; return }
            _lastError.value = null
            val sent = batch.toSet()
            synchronized(queueLock) { queue = queue.map { if (it in sent) it.copy(lbDone = true) else it }; persist() }
        }
    }

    // ---------------------------------------------------------------- Connexion

    /** Connexion Last.fm (le mot de passe sert une fois et n'est jamais gardé). */
    suspend fun loginLastFm(apiKey: String, secret: String, user: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val params = sortedMapOf("method" to "auth.getMobileSession", "api_key" to apiKey.trim(),
                "username" to user.trim(), "password" to password)
            val o = lastFmCall(params, secret.trim())
            val session = o.optJSONObject("session")?.optString("key").orEmpty()
            if (session.isBlank()) error("Last.fm : réponse inattendue")
            prefs.setLastFm(Prefs.LastFm(apiKey.trim(), secret.trim(), session, o.optJSONObject("session")?.optString("name").orEmpty().ifBlank { user.trim() }))
            flush()
        }
    }

    fun logoutLastFm() = prefs.setLastFm(Prefs.LastFm("", "", "", ""))

    /** Vérifie un jeton ListenBrainz et le garde s'il est valable. */
    suspend fun setListenBrainz(token: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val t = token.trim()
            val o = Http.client.newCall(
                Request.Builder().url("https://api.listenbrainz.org/1/validate-token").header("Authorization", "Token $t").build()
            ).execute().use { r -> JSONObject(r.body.string()) }
            if (!o.optBoolean("valid")) error("Jeton refusé par ListenBrainz")
            prefs.setListenBrainzToken(t)
            o.optString("user_name").takeIf { it.isNotBlank() }?.let(prefs::setListenBrainzUser)
            flush()
            o.optString("user_name")
        }
    }

    fun logoutListenBrainz() = prefs.setListenBrainzToken("")

    /** Appel signé à l'API Last.fm (POST, réponse JSON). */
    private fun lastFmCall(params: java.util.SortedMap<String, String>, secret: String): JSONObject {
        val sig = signature(params, secret)
        val form = FormBody.Builder().apply {
            params.forEach { (k, v) -> add(k, v) }
            add("api_sig", sig)
            add("format", "json")
        }.build()
        val o = Http.client.newCall(Request.Builder().url("https://ws.audioscrobbler.com/2.0/").post(form).build())
            .execute().use { r -> JSONObject(r.body.string()) }
        if (o.has("error")) error("Last.fm : " + o.optString("message", "erreur ${o.optInt("error")}"))
        return o
    }

    /** Signature Last.fm : paramètres triés par nom, concaténés (nom + valeur), puis le secret, en MD5. */
    internal fun signature(params: java.util.SortedMap<String, String>, secret: String): String =
        md5(params.entries.joinToString("") { it.key + it.value } + secret)

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    // ---------------------------------------------------------------- Fichier

    private fun persist() {
        _pendingCount.value = queue.size
        val arr = JSONArray()
        queue.forEach { p ->
            arr.put(JSONObject().put("a", p.artist).put("t", p.track).put("al", p.album).put("at", p.at).put("d", p.durationSec)
                .put("lf", p.lfmDone).put("lb", p.lbDone).put("m", p.mbid))
        }
        runCatching {
            val tmp = File(file.parentFile, "scrobbles.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    private fun load(): List<Pending> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Pending(o.optString("a"), o.optString("t"), o.optString("al"), o.optLong("at"), o.optLong("d"), o.optBoolean("lf"), o.optBoolean("lb"), o.optString("m"))
        }
    }.getOrDefault(emptyList())

    private companion object {
        const val MAX_PENDING = 2000
    }
}
