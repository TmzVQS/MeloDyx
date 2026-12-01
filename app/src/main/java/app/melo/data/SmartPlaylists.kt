package app.melo.data

/**
 * Calcul des playlists intelligentes et automatiques à partir des morceaux du
 * téléphone, de l'historique et des favoris. Rien n'est stocké : la liste suit
 * la bibliothèque en direct.
 */
object SmartPlaylists {

    /** Identifiants réservés des playlists automatiques (non modifiables). */
    const val AUTO_RECENT = "auto:recent"
    const val AUTO_TOP = "auto:top"
    const val AUTO_ADDED = "auto:added"
    val AUTO_IDS = setOf(AUTO_RECENT, AUTO_TOP, AUTO_ADDED)

    const val AUTO_SIZE = 25
    private const val DAY_MS = 24L * 3600 * 1000

    /**
     * Morceaux du téléphone qui respectent les règles.
     * [statOf] donne les écoutes d'un morceau, [isFavorite] s'il est en favori.
     */
    fun evaluate(
        rules: SmartRules,
        tracks: List<LocalTrack>,
        statOf: (LocalTrack) -> PlayStat?,
        isFavorite: (LocalTrack) -> Boolean,
        now: Long = System.currentTimeMillis(),
    ): List<LocalTrack> {
        val artist = PlaylistImport.norm(rules.artist)
        val album = PlaylistImport.norm(rules.album)
        val title = PlaylistImport.norm(rules.title)
        val matching = tracks.filter { t ->
            (artist.isEmpty() || PlaylistImport.norm(t.artist).contains(artist)) &&
                (album.isEmpty() || PlaylistImport.norm(t.album).contains(album)) &&
                (title.isEmpty() || PlaylistImport.norm(t.title).contains(title)) &&
                (!rules.favoritesOnly || isFavorite(t)) &&
                (rules.format == null || t.format == rules.format) &&
                (rules.yearFrom <= 0 || (t.year > 0 && t.year >= rules.yearFrom)) &&
                (rules.yearTo <= 0 || (t.year > 0 && t.year <= rules.yearTo)) &&
                (rules.addedWithinDays <= 0 || now - t.dateAdded * 1000 <= rules.addedWithinDays * DAY_MS) &&
                (rules.minPlays <= 0 || (statOf(t)?.count ?: 0) >= rules.minPlays) &&
                (rules.notPlayedForDays <= 0 || statOf(t).let { s -> s == null || now - s.lastPlayed >= rules.notPlayedForDays * DAY_MS })
        }
        val sorted = when (rules.sort) {
            SmartSort.ADDED -> matching.sortedByDescending { it.dateAdded }
            SmartSort.MOST_PLAYED -> matching.sortedWith(
                compareByDescending<LocalTrack> { statOf(it)?.count ?: 0 }.thenByDescending { statOf(it)?.lastPlayed ?: 0L })
            SmartSort.RECENTLY_PLAYED -> matching.sortedByDescending { statOf(it)?.lastPlayed ?: 0L }
            SmartSort.TITLE -> matching.sortedBy { it.title.lowercase() }
            SmartSort.ARTIST -> matching.sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.discNumber }, { it.trackNumber }))
            SmartSort.YEAR -> matching.sortedWith(compareBy({ if (it.year > 0) it.year else Int.MAX_VALUE }, { it.artist.lowercase() }, { it.album.lowercase() }, { it.trackNumber }))
        }
        return if (rules.limit > 0) sorted.take(rules.limit) else sorted
    }
}
