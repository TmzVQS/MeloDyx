package app.melo.data

import java.util.Calendar

/** Période d'un récap d'écoute. */
enum class RecapPeriod { MONTH, YEAR, ALL }

/** Un élément classé du récap (titre, artiste ou album) avec son nombre d'écoutes. */
data class RecapItem(
    val title: String,
    val subtitle: String,
    val count: Int,
    /** Fichier du téléphone correspondant (pour la pochette), s'il existe. */
    val local: LocalTrack? = null,
    /** Pochette en ligne, à défaut. */
    val thumbnailUrl: String? = null,
)

/** Récap d'écoute d'une période. */
data class Recap(
    val period: RecapPeriod,
    val listens: Int,
    val minutes: Long,
    /** Jours avec au moins une écoute (connus seulement depuis le journal daté). */
    val activeDays: Int,
    val topArtists: List<RecapItem>,
    val topTracks: List<RecapItem>,
    val topAlbums: List<RecapItem>,
    /** Écoutes par heure de la journée (24 valeurs). */
    val hours: List<Int>,
    /** Début du journal daté (null s'il est vide). */
    val datedSince: Long?,
)

/**
 * Calcul du récap. Mois et année viennent du journal daté ; « depuis toujours » vient
 * des totaux de l'historique (plus anciens que le journal), complétés par le journal
 * pour les jours et les heures.
 */
object RecapCalculator {

    /** Un morceau trop long (mix d'une heure) ne gonfle pas le temps d'écoute. */
    private const val MAX_SECONDS_PER_LISTEN = 20L * 60
    /** Durée retenue quand elle est inconnue. */
    private const val DEFAULT_SECONDS = 3L * 60

    fun startOf(period: RecapPeriod, now: Long = System.currentTimeMillis()): Long {
        if (period == RecapPeriod.ALL) return 0L
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            set(Calendar.DAY_OF_MONTH, 1)
            if (period == RecapPeriod.YEAR) set(Calendar.MONTH, Calendar.JANUARY)
        }
        return c.timeInMillis
    }

    fun compute(
        period: RecapPeriod,
        log: List<PlayHistory.Listen>,
        stats: Collection<PlayStat>,
        library: List<LocalTrack>,
        idOfLocal: (LocalTrack) -> String?,
    ): Recap {
        // Fichiers du téléphone, retrouvés par identifiant (YouTube ou « local:… ») ou par titre + artiste
        val byId = HashMap<String, LocalTrack>()
        val byKey = HashMap<String, LocalTrack>()
        library.forEach { t ->
            byId["${PlaylistEntry.LOCAL_PREFIX}${t.id}"] = t
            idOfLocal(t)?.let { byId.putIfAbsent(it, t) }
            byKey.putIfAbsent(key(t.title, t.artist), t)
        }
        fun localOf(id: String, title: String, artist: String) = byId[id] ?: byKey[key(title, artist)]
        fun seconds(d: Long, local: LocalTrack?): Long {
            val s = if (d > 0) d else local?.durationMs?.div(1000) ?: 0L
            return (if (s > 0) s else DEFAULT_SECONDS).coerceAtMost(MAX_SECONDS_PER_LISTEN)
        }

        // (id, titre, artiste, durée, pochette, nombre d'écoutes) sur la période
        data class Row(val id: String, val title: String, val artist: String, val dur: Long, val thumb: String?, val n: Int)
        val rows: List<Row> = if (period == RecapPeriod.ALL) {
            stats.map { Row(it.entry.id, it.entry.title, it.entry.artist, it.entry.durationSec, it.entry.thumbnailUrl, it.count) }
        } else {
            val thumbs = stats.associate { it.entry.id to it.entry.thumbnailUrl }
            log.groupBy { it.id }.map { (id, l) ->
                val last = l.maxBy { it.at }
                Row(id, last.title, last.artist, last.durationSec, thumbs[id], l.size)
            }
        }

        var minutes = 0L
        val tracks = ArrayList<RecapItem>(rows.size)
        val artists = HashMap<String, Pair<String, Int>>()
        val albums = HashMap<String, Triple<String, String, Pair<Int, LocalTrack>>>()
        rows.forEach { r ->
            val local = localOf(r.id, r.title, r.artist)
            minutes += seconds(r.dur, local) * r.n
            tracks += RecapItem(local?.title ?: r.title, local?.artist ?: r.artist, r.n, local, r.thumb)
            val artist = LyricsRepo.mainArtist(local?.artist ?: r.artist)
            if (artist.isNotBlank()) {
                val k = PlaylistImport.norm(artist)
                val cur = artists[k]
                artists[k] = (cur?.first ?: artist) to ((cur?.second ?: 0) + r.n)
            }
            if (local != null && local.album.isNotBlank()) {
                val k = local.album.lowercase()
                val cur = albums[k]
                albums[k] = Triple(local.album, cur?.second ?: local.artist, ((cur?.third?.first ?: 0) + r.n) to (cur?.third?.second ?: local))
            }
        }
        minutes /= 60

        // Jours et heures : seulement le journal daté
        val cal = Calendar.getInstance()
        val days = HashSet<Int>()
        val hours = IntArray(24)
        log.forEach { l ->
            cal.timeInMillis = l.at
            days += cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
            hours[cal.get(Calendar.HOUR_OF_DAY)]++
        }

        return Recap(
            period = period,
            listens = rows.sumOf { it.n },
            minutes = minutes,
            activeDays = days.size,
            topArtists = artists.values.sortedByDescending { it.second }.take(5).map { (name, n) -> RecapItem(name, "", n) },
            topTracks = tracks.sortedByDescending { it.count }.take(10),
            topAlbums = albums.values.sortedByDescending { it.third.first }.take(5)
                .map { (name, artist, v) -> RecapItem(name, artist, v.first, v.second) },
            hours = hours.toList(),
            datedSince = log.minOfOrNull { it.at },
        )
    }

    private fun key(title: String, artist: String) =
        PlaylistImport.norm(title) + "|" + PlaylistImport.norm(LyricsRepo.mainArtist(artist))
}
