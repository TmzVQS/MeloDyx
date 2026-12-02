package app.melo.account

import android.content.Context
import android.webkit.CookieManager
import app.melo.data.Track
import app.melo.data.YouTubeRepo
import app.melo.download.Engine
import app.melo.net.Endpoints
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Une playlist du compte YouTube connecté. */
data class AccountPlaylist(
    val id: String,
    val title: String,
    val count: Int?,
    val thumbnailUrl: String?,
)

/**
 * Connexion YouTube FACULTATIVE.
 *
 * - Les cookies de session restent dans le stockage privé de l'appli
 *   (format Netscape, lu par yt-dlp) ; rien n'est envoyé ailleurs.
 * - Ils servent à lister les playlists du compte et à télécharger avec le compte
 *   (YouTube demande beaucoup moins de vérifications « robot »). La recherche et l'écoute restent anonymes.
 * - « Se déconnecter » efface tout.
 */
class Account(private val context: Context) {

    private val cookieFile = File(context.filesDir, "account/cookies.txt")

    private val _loggedIn = MutableStateFlow(cookieFile.exists())
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    /** Cookies pris après une vérification « robot » faite sans compte. */
    private val verifyFile = File(context.filesDir, "account/verify_cookies.txt")

    /** Cookies à donner à yt-dlp pour télécharger : ceux du compte, sinon ceux d'une vérification. */
    fun downloadCookies(): File? = cookieFile.takeIf { it.exists() } ?: verifyFile.takeIf { it.exists() }

    private fun webCookies(): List<Pair<String, String>> {
        val raw = CookieManager.getInstance().getCookie(Endpoints.YOUTUBE_ORIGIN) ?: return emptyList()
        return raw.split(";").mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
        }
    }

    private fun writeNetscape(file: File, cookies: List<Pair<String, String>>) {
        val expiry = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        val text = buildString {
            append("# Netscape HTTP Cookie File\n")
            cookies.forEach { (k, v) ->
                append("${Endpoints.COOKIE_DOMAIN}\tTRUE\t/\tTRUE\t$expiry\t$k\t$v\n")
            }
        }
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    /** Appelé par l'écran de connexion. Vrai si une session YouTube est présente. */
    fun captureSession(): Boolean {
        val cookies = webCookies()
        if (cookies.none { (k, _) -> k in SESSION_COOKIES }) return false
        writeNetscape(cookieFile, cookies)
        verifyFile.delete()
        _loggedIn.value = true
        return true
    }

    /**
     * Après la page de vérification : si l'utilisateur s'y est connecté, c'est une vraie session ;
     * sinon on garde les cookies de la page (preuve de vérification) pour les téléchargements.
     */
    fun captureVerification() {
        if (captureSession()) return
        val cookies = webCookies()
        if (cookies.isNotEmpty()) writeNetscape(verifyFile, cookies)
        // Sans compte, rien ne reste dans la WebView : seule la copie pour yt-dlp existe, le temps de finir la file
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }

    /** File terminée (ou vidée) : on efface les cookies de vérification. Le compte, lui, reste connecté. */
    fun clearVerification() {
        verifyFile.delete()
    }

    fun logout() {
        cookieFile.delete()
        verifyFile.delete()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        _loggedIn.value = false
    }

    /** Playlists du compte, plus « Titres aimés » en tête. */
    suspend fun playlists(likedTitle: String): List<AccountPlaylist> = withContext(Dispatchers.IO) {
        val json = runYtdlp(Endpoints.ACCOUNT_PLAYLISTS)
        val list = json.optJSONArray("entries").objects().mapNotNull { e ->
            val id = e.optString("id").ifBlank { return@mapNotNull null }
            AccountPlaylist(
                id = id,
                title = e.optString("title").ifBlank { id },
                count = e.optInt("playlist_count", -1).takeIf { it >= 0 },
                thumbnailUrl = e.optJSONArray("thumbnails").bestThumb(),
            )
        }.filter { it.id != Endpoints.LIKED_PLAYLIST_ID }
        listOf(AccountPlaylist(Endpoints.LIKED_PLAYLIST_ID, likedTitle, null, null)) + list
    }

    /** Contenu complet d'une playlist (y compris privée). */
    suspend fun playlistTracks(id: String): List<Track> = withContext(Dispatchers.IO) {
        val json = runYtdlp(Endpoints.playlist(id))
        json.optJSONArray("entries").objects().mapNotNull { e ->
            val vid = e.optString("id").ifBlank { return@mapNotNull null }
            val title = e.optString("title")
            // Vidéos supprimées ou privées : inutilisables
            if (title == "[Deleted video]" || title == "[Private video]") return@mapNotNull null
            Track(
                id = vid,
                url = Endpoints.watch(vid),
                title = title,
                artist = YouTubeRepo.cleanArtist(e.optString("channel").ifBlank { e.optString("uploader") }),
                durationSec = e.optDouble("duration", 0.0).toLong(),
                thumbnailUrl = e.optJSONArray("thumbnails").bestThumb(),
            )
        }.distinctBy { it.id }
    }

    private suspend fun runYtdlp(url: String): JSONObject {
        check(cookieFile.exists()) { "Non connecté" }
        Engine.awaitReady()
        val req = YoutubeDLRequest(url).apply {
            addOption("--flat-playlist")
            addOption("-J")
            addOption("--cookies", cookieFile.absolutePath)
        }
        val out = YoutubeDL.execute(req).out
        return JSONObject(out.substring(out.indexOf('{')))
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONArray?.bestThumb(): String? =
        objects().maxByOrNull { it.optInt("width", 0) }?.optString("url")?.ifBlank { null }

    private companion object {
        val SESSION_COOKIES = setOf("SAPISID", "__Secure-3PAPISID", "SID", "LOGIN_INFO")
    }
}
