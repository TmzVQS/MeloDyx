package app.melo.data

import org.json.JSONArray
import org.json.JSONObject

/** Une collection de la bibliothèque Apple Music : playlist (perso ou ajoutée), album, ou tous les titres. */
data class ApplePlaylist(
    val id: String,
    val name: String,
    val artworkUrl: String?,
    val kind: Kind = Kind.PLAYLIST,
    val artist: String = "",
) {
    enum class Kind { PLAYLIST, ALBUM, ALL_SONGS }
}

/**
 * Lecture des réponses que la page Apple Music reçoit pour l'utilisateur connecté
 * (sa bibliothèque). Seuls les noms des playlists et des titres sont gardés.
 *
 * Format des réponses (API Apple Music) : `data[]` d'objets `{ id, type, attributes }`,
 * avec `type` = « library-playlists » ou « library-songs » ; les titres d'une playlist
 * peuvent aussi être dans `relationships.tracks.data`.
 */
object AppleLibrary {

    data class Capture(
        val playlists: List<ApplePlaylist>,
        /** Identifiant de playlist (d'après l'adresse de la requête) → titres trouvés. */
        val playlistId: String?,
        val songs: List<Pair<String, SongRef>>,
        /** Nombre total de titres annoncé par la réponse (0 si inconnu). */
        val total: Int,
    )

    private val PLAYLIST_IN_URL = Regex("""/me/library/(?:playlists|albums)/([^/?#]+)""")
    /** Liste de tous les titres de la bibliothèque (…/me/library/songs, sans identifiant derrière). */
    private val ALL_SONGS_URL = Regex("""/me/library/songs(?:[?#]|$)""")

    /** Identifiant réservé : tous les titres de la bibliothèque. */
    const val ALL_SONGS_ID = "all-songs"
    private val IDS_PARAM = Regex("""[?&]ids(?:%5B%5D|\[\])?=([^&#]+)""", RegexOption.IGNORE_CASE)

    /** Analyse une réponse ; null si elle ne concerne pas la bibliothèque. */
    fun parse(url: String, body: String): Capture? {
        if (!url.contains("/me/library/")) return null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val playlists = mutableListOf<ApplePlaylist>()
        val songs = mutableListOf<Pair<String, SongRef>>()
        walk(root, playlists, songs)
        // Playlist concernée : dans le chemin (…/playlists/p.X/tracks), dans « ids= », ou seule playlist de la réponse
        val pid = ((if (ALL_SONGS_URL.containsMatchIn(url)) ALL_SONGS_ID else null)
            ?: PLAYLIST_IN_URL.find(url)?.groupValues?.get(1)
            ?: IDS_PARAM.find(url)?.groupValues?.get(1)?.takeIf { !it.contains(',') && !it.contains("%2C", true) }
            ?: playlists.singleOrNull()?.id?.takeIf { songs.isNotEmpty() })
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
        val total = root.optJSONObject("meta")?.optInt("total", 0) ?: 0
        return Capture(playlists.distinctBy { it.id }, pid, songs, total)
    }

    private fun walk(node: Any?, playlists: MutableList<ApplePlaylist>, songs: MutableList<Pair<String, SongRef>>) {
        when (node) {
            is JSONObject -> {
                val type = node.optString("type")
                val id = node.optString("id")
                val attrs = node.optJSONObject("attributes")
                if (attrs != null && id.isNotBlank()) {
                    val name = attrs.optString("name")
                    when {
                        type == "library-playlists" && name.isNotBlank() -> playlists += ApplePlaylist(id, name, artwork(attrs))
                        type == "library-albums" && name.isNotBlank() ->
                            playlists += ApplePlaylist(id, name, artwork(attrs), ApplePlaylist.Kind.ALBUM, attrs.optString("artistName"))
                        (type == "library-songs" || type == "songs" || type == "library-music-videos") && name.isNotBlank() ->
                            songs += id to SongRef(name, attrs.optString("artistName"))
                    }
                }
                node.keys().forEach { walk(node.opt(it), playlists, songs) }
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), playlists, songs)
        }
    }

    private fun artwork(attrs: JSONObject): String? = attrs.optJSONObject("artwork")?.optString("url")
        ?.takeIf { it.isNotBlank() }
        ?.replace("{w}", "300")?.replace("{h}", "300")?.replace("{f}", "jpg")

    /** Clé de source d'une playlist importée depuis la bibliothèque (réimporter = mettre à jour). */
    fun sourceKey(id: String) = "$SOURCE_PREFIX$id"
    const val SOURCE_PREFIX = "apple-library:"
}
