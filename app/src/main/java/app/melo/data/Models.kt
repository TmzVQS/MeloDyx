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

/** Un morceau présent sur le téléphone (dossier Musique/Mélo). */
data class LocalTrack(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val dateAdded: Long,
    val sizeBytes: Long,
    val displayName: String = "",
    val album: String = "",
    /** Numéro de piste dans l'album (0 si inconnu). */
    val trackNumber: Int = 0,
) {
    /** Format déduit de l'extension du fichier (null si inconnu). */
    val format: AudioFormat?
        get() = displayName.substringAfterLast('.', "").lowercase().let { ext ->
            AudioFormat.entries.firstOrNull { it.matches(ext) }
        }
}

/** Libellé court du format : « Opus », « M4A », « MP3 ». */
val AudioFormat.label: String
    get() = when (this) {
        AudioFormat.OPUS -> "Opus"
        AudioFormat.M4A -> "M4A"
        AudioFormat.MP3 -> "MP3"
    }

/**
 * Répare un texte UTF-8 lu à tort en Windows-1252 par l'indexeur d'Android
 * (« Lâ€™enfer » → « L’enfer »). Ne touche à rien si le texte est déjà correct.
 */
fun fixMojibake(s: String): String {
    if (s.none { it in "ÃÂâ€" }) return s
    return runCatching {
        val bytes = s.toByteArray(charset("windows-1252"))
        val decoded = String(bytes, Charsets.UTF_8)
        if ('\uFFFD' in decoded) s else decoded
    }.getOrDefault(s)
}

enum class SearchMode { MUSIC, VIDEOS }

fun formatDuration(totalSeconds: Long): String {
    if (totalSeconds <= 0) return ""
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
