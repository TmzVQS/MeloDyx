package app.melo.net

/**
 * Seul endroit de l'application où figurent des adresses réseau.
 *
 * Il ne s'agit pas de liens vers des contenus : ce sont les points d'accès
 * techniques du service (comme ceux utilisés par NewPipe) sans lesquels
 * l'extraction ne fonctionne pas. Aucune donnée personnelle n'y est envoyée.
 */
object Endpoints {
    /** Origine déclarée pour les flux du client « web ». */
    const val YOUTUBE_ORIGIN = "https://www.youtube.com"

    /** Hôte des flux audio/vidéo. */
    const val STREAM_HOST_SUFFIX = ".googlevideo.com"
    const val STREAM_PATH_PREFIX = "/videoplayback"

    /** Service BotGuard (jetons d'intégrité « poToken »), cf. NewPipe. */
    const val BOTGUARD_CREATE = "$YOUTUBE_ORIGIN/api/jnn/v1/Create"
    const val BOTGUARD_GENERATE_IT = "$YOUTUBE_ORIGIN/api/jnn/v1/GenerateIT"

    // ---- Connexion facultative (uniquement si l'utilisateur la demande) ----

    /** Page de connexion Google, qui renvoie ensuite vers YouTube. */
    const val ACCOUNT_LOGIN =
        "https://accounts.google.com/ServiceLogin?service=youtube&continue=$YOUTUBE_ORIGIN/"

    /** Domaine des cookies de session YouTube. */
    const val COOKIE_DOMAIN = ".youtube.com"

    /** Liste des playlists du compte connecté. */
    const val ACCOUNT_PLAYLISTS = "$YOUTUBE_ORIGIN/feed/playlists"

    /** Identifiant réservé de la playlist « J'aime » du compte. */
    const val LIKED_PLAYLIST_ID = "LL"

    /** Hôte des liens de playlists Apple Music partagés (import des titres uniquement). */
    const val APPLE_MUSIC_HOST = "music.apple.com"

    /** Site Apple Music, ouvert dans l'appli pour choisir ses playlists (connexion sur la page d'Apple). */
    const val APPLE_MUSIC_WEB = "https://$APPLE_MUSIC_HOST"
    const val APPLE_MUSIC_LIBRARY_PLAYLISTS = "$APPLE_MUSIC_WEB/library/all-playlists/"
    const val APPLE_MUSIC_LIBRARY_ALBUMS = "$APPLE_MUSIC_WEB/library/albums"
    const val APPLE_MUSIC_LIBRARY_SONGS = "$APPLE_MUSIC_WEB/library/songs"
    fun appleLibraryPlaylist(id: String) = "$APPLE_MUSIC_WEB/library/playlist/$id"
    fun appleLibraryAlbum(id: String) = "$APPLE_MUSIC_WEB/library/albums/$id"

    /** Domaine des cookies Apple, effacés à la fin de l'import (déconnexion). */
    const val APPLE_DOMAIN = "apple.com"

    /** Paroles (LRCLIB, base libre) : seuls titre, artiste et durée sont envoyés. */
    const val LYRICS_GET = "https://lrclib.net/api/get"
    const val LYRICS_SEARCH = "https://lrclib.net/api/search"

    /** Dernière release publiée d'un dépôt public (mises à jour de l'appli). */
    fun latestRelease(repo: String) = "https://api.github.com/repos/$repo/releases/latest"

    fun playlist(id: String) = "$YOUTUBE_ORIGIN/playlist?list=$id"
    fun watch(id: String) = "$YOUTUBE_ORIGIN/watch?v=$id"
}

/**
 * Agents utilisateur génériques (navigateur de bureau courant) : l'appli ne
 * s'identifie jamais elle-même et n'envoie aucun identifiant d'appareil.
 */
object UserAgents {
    const val DESKTOP_FIREFOX =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
    const val DESKTOP_CHROME =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"
}
