package app.melo.data

import android.net.Uri

/** Un morceau trouvé en ligne (YouTube ou YouTube Music). */
data class Track(
    val id: String,
    val url: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
) {
    /** Nom de fichier lisible et sûr : « Artiste - Titre.ext ». */
    fun fileName(extension: String): String {
        val base = if (artist.isBlank() || title.contains(artist, ignoreCase = true)) {
            title
        } else {
            "$artist - $title"
        }
        val safe = base.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)
            .ifBlank { id }
        return "$safe.$extension"
    }
}

/** Un MP3 présent sur le téléphone. */
data class LocalTrack(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val dateAdded: Long,
    val sizeBytes: Long,
)

enum class SearchMode { MUSIC, VIDEOS }

fun formatDuration(totalSeconds: Long): String {
    if (totalSeconds <= 0) return ""
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
