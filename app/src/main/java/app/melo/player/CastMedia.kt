package app.melo.player

import androidx.media3.common.MediaItem
import app.melo.MeloApp

/** Conversion des éléments de la file pour un Chromecast (adresses du serveur local) et retour. */
object CastMedia {

    /** Type MIME d'un fichier, d'après son extension (le Chromecast en a besoin). */
    fun mimeTypeOf(extension: String): String = when (extension.lowercase()) {
        "opus", "ogg", "oga" -> "audio/ogg"
        "m4a", "mp4", "aac" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "webm", "weba" -> "audio/webm"
        else -> "audio/mpeg"
    }

    /** Élément lisible par le Chromecast (null si son type est inconnu ou le serveur arrêté). */
    fun toCast(item: MediaItem, server: CastServer): MediaItem? {
        val id = item.mediaId
        val meta = item.mediaMetadata
        return when {
            id.startsWith("local:") -> {
                val localId = id.removePrefix("local:")
                val track = localId.toLongOrNull()?.let { i -> MeloApp.instance.library.tracks.value.firstOrNull { it.id == i } } ?: return null
                val url = server.url("l", localId) ?: return null
                MediaItem.Builder().setMediaId(id).setUri(url).setMimeType(mimeTypeOf(track.extension))
                    .setMediaMetadata(meta.buildUpon().setArtworkUri(server.url("a", localId)?.let(android.net.Uri::parse)).build())
                    .build()
            }
            id.startsWith("yt:") -> {
                val url = server.url("y", id.removePrefix("yt:")) ?: return null
                // Le lecteur choisit le flux M4A quand il existe (le cas courant)
                MediaItem.Builder().setMediaId(id).setUri(url).setMimeType("audio/mp4").setMediaMetadata(meta).build()
            }
            else -> null
        }
    }

    /** Élément d'origine (fichier du téléphone ou titre en ligne) à partir d'un élément diffusé. */
    fun fromCast(item: MediaItem): MediaItem? {
        val original = LibraryBrowser.itemFor(item.mediaId) ?: return null
        if (!item.mediaId.startsWith("yt:")) return original
        // Titre en ligne inconnu de l'historique : on garde le titre et l'artiste affichés pendant la diffusion
        val m = original.mediaMetadata
        return if (m.title.isNullOrBlank()) original.buildUpon()
            .setMediaMetadata(m.buildUpon().setTitle(item.mediaMetadata.title).setArtist(item.mediaMetadata.artist)
                .setArtworkUri(item.mediaMetadata.artworkUri).build()).build()
        else original
    }
}
