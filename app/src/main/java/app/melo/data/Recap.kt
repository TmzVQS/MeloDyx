package app.melo.data

import java.util.Calendar

/** Période d'un récap d'écoute. */
enum class RecapPeriod { WEEK, MONTH, YEAR, ALL }

/** Un élément classé du récap (titre, artiste ou album) avec son nombre d'écoutes. */
data class RecapItem(
    val title: String,
    val subtitle: String,
    val count: Int,
    /** Fichier du téléphone correspondant (pour la pochette), s'il existe. */
    val local: LocalTrack? = null,
    /** Pochette en ligne, à défaut. */
    val thumbnailUrl: String? = null,
    /** Temps d'écoute (minutes). */
    val minutes: Long = 0L,
)

/** Récap d'écoute d'une période. */
data class Recap(
    val period: RecapPeriod,
    val listens: Int,
    val minutes: Long,
    /** Jours avec au moins une écoute (dates connues). */
    val activeDays: Int,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val topArtists: List<RecapItem>,
    val topTracks: List<RecapItem>,
    val topAlbums: List<RecapItem>,
    /** Écoutes par heure de la journée (24 valeurs, dates connues). */
    val hours: List<Int>,
    /** Écoutes par jour de la semaine, lundi d'abord (7 valeurs, dates connues). */
    val weekdays: List<Int>,
    /** Écoutes par mois (12 valeurs, janvier d'abord) : année en cours, ou 12 derniers mois pour « depuis toujours ». */
    val months: List<Int>,
    /** Libellés des mois de [months] (« janv. »…). */
    val monthLabels: List<String>,
    /** Plus longue suite de jours d'écoute consécutifs. */
    val longestStreak: Int,
    /** Jour où tu as le plus écouté (millisecondes) et nombre d'écoutes ce jour-là. */
    val bestDay: Pair<Long, Int>?,
    /** Artistes écoutés pour la première fois pendant la période. */
    val newArtists: List<String>,
    /** Écoutes par décennie de sortie (fichiers dont l'année est connue), la plus écoutée d'abord. */
    val decades: List<Pair<Int, Int>>,
    /** Part des écoutes depuis les fichiers du téléphone (0 à 100). */
    val localPercent: Int,
    /** Une partie des écoutes de la période est estimée (avant la version 1.2.4, seules les premières et dernières dates étaient gardées). */
    val estimated: Boolean,
    /** Début du journal daté (null s'il est vide). */
    val datedSince: Long?,
    /** Minutes d'écoute par jour (7 jours, ou chaque jour du mois jusqu'à aujourd'hui ; vide sinon). */
    val dailyMinutes: List<Int> = emptyList(),
    /** Libellés de [dailyMinutes] (« lun. », « 12 »…). */
    val dailyLabels: List<String> = emptyList(),
    /** Minutes d'écoute de la période précédente de même longueur (null : pas de comparaison possible). */
    val previousMinutes: Long? = null,
)

/**
 * Calcul du récap. Le journal daté (depuis la 1.2.4) donne chaque écoute ; l'historique plus
 * ancien ne garde, par titre, que le nombre d'écoutes et les dates de la première et de la
 * dernière : les écoutes entre les deux sont réparties régulièrement (estimation).
 */
object RecapCalculator {

    /** Un morceau trop long (mix d'une heure) ne gonfle pas le temps d'écoute. */
    private const val MAX_SECONDS_PER_LISTEN = 20L * 60
    /** Durée retenue quand elle est inconnue. */
    private const val DEFAULT_SECONDS = 3L * 60
    /** Deux écoutes du même titre à moins de 10 s d'écart : une seule (double comptage d'avant la 1.2.5). */
    private const val DUPLICATE_GAP_MS = 10_000L

    private data class Event(val at: Long, val id: String, val title: String, val artist: String, val dur: Long, val thumb: String?, val exact: Boolean)

    fun startOf(period: RecapPeriod, now: Long = System.currentTimeMillis()): Long {
        if (period == RecapPeriod.ALL) return 0L
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            // 7 jours glissants (aujourd'hui compris) : jamais vide un lundi matin
            if (period == RecapPeriod.WEEK) add(Calendar.DAY_OF_MONTH, -6)
            else {
                set(Calendar.DAY_OF_MONTH, 1)
                if (period == RecapPeriod.YEAR) set(Calendar.MONTH, Calendar.JANUARY)
            }
        }
        return c.timeInMillis
    }

    /** Début de la période précédente de même nature (7 jours, mois, année d'avant). */
    private fun previousStartOf(period: RecapPeriod, from: Long): Long? {
        val c = Calendar.getInstance().apply { timeInMillis = from }
        when (period) {
            RecapPeriod.WEEK -> c.add(Calendar.DAY_OF_MONTH, -7)
            RecapPeriod.MONTH -> c.add(Calendar.MONTH, -1)
            RecapPeriod.YEAR -> c.add(Calendar.YEAR, -1)
            RecapPeriod.ALL -> return null
        }
        return c.timeInMillis
    }

    /** [log] : tout le journal daté (pas seulement la période). */
    fun compute(
        period: RecapPeriod,
        log: List<PlayHistory.Listen>,
        stats: Collection<PlayStat>,
        library: List<LocalTrack>,
        idOfLocal: (LocalTrack) -> String?,
        now: Long = System.currentTimeMillis(),
    ): Recap {
        val from = startOf(period, now)

        // Journal sans les doublons (même titre deux fois en quelques secondes)
        val clean = ArrayList<PlayHistory.Listen>(log.size)
        val lastAt = HashMap<String, Long>()
        log.sortedBy { it.at }.forEach { l ->
            val prev = lastAt[l.id]
            if (prev == null || l.at - prev > DUPLICATE_GAP_MS) clean += l
            lastAt[l.id] = l.at
        }
        // Entrées brutes du journal par titre (doublons compris : les totaux de l'historique les comptaient aussi)
        val rawById = log.groupBy { it.id }

        // Toutes les écoutes : journal + estimation de l'historique plus ancien
        val events = ArrayList<Event>(clean.size + stats.size)
        val thumbs = stats.associate { it.entry.id to it.entry.thumbnailUrl }
        clean.forEach { events += Event(it.at, it.id, it.title, it.artist, it.durationSec, thumbs[it.id], exact = true) }
        var estimatedAny = false
        stats.forEach { s ->
            val logged = rawById[s.entry.id].orEmpty()
            val old = s.count - logged.size
            if (old <= 0 || s.firstPlayed <= 0) return@forEach
            val end = (logged.minOfOrNull { it.at }?.minus(1) ?: s.lastPlayed).coerceAtLeast(s.firstPlayed)
            for (k in 0 until old) {
                val at = if (old == 1) s.firstPlayed else s.firstPlayed + (end - s.firstPlayed) * k / (old - 1)
                // La première écoute (et la dernière sans journal) ont une date exacte ; les autres sont réparties
                val exact = k == 0 || (k == old - 1 && logged.isEmpty())
                if (!exact && at >= from) estimatedAny = true
                events += Event(at, s.entry.id, s.entry.title, s.entry.artist, s.entry.durationSec, s.entry.thumbnailUrl, exact)
            }
        }
        val inPeriod = events.filter { it.at >= from && it.at <= now }

        // Fichiers du téléphone, retrouvés par identifiant (YouTube ou « local:… ») ou par titre + artiste
        val byId = HashMap<String, LocalTrack>()
        val byKey = HashMap<String, LocalTrack>()
        library.forEach { t ->
            byId["${PlaylistEntry.LOCAL_PREFIX}${t.id}"] = t
            idOfLocal(t)?.let { byId.putIfAbsent(it, t) }
            byKey.putIfAbsent(key(t.title, t.artist), t)
        }
        val localCache = HashMap<String, LocalTrack?>()
        fun localOf(e: Event) = localCache.getOrPut(e.id) { byId[e.id] ?: byKey[key(e.title, e.artist)] }
        fun seconds(e: Event, local: LocalTrack?): Long {
            val s = if (e.dur > 0) e.dur else local?.durationMs?.div(1000) ?: 0L
            return (if (s > 0) s else DEFAULT_SECONDS).coerceAtMost(MAX_SECONDS_PER_LISTEN)
        }

        var seconds = 0L
        var localListens = 0
        val trackCounts = LinkedHashMap<String, Pair<Event, Int>>()
        val trackSeconds = HashMap<String, Long>()
        val artists = HashMap<String, Pair<String, Int>>()
        val artistSeconds = HashMap<String, Long>()
        val albums = HashMap<String, Triple<String, LocalTrack, Int>>()
        val decades = HashMap<Int, Int>()
        inPeriod.forEach { e ->
            val local = localOf(e)
            val s = seconds(e, local)
            seconds += s
            if (local != null) localListens++
            trackCounts[e.id] = e to ((trackCounts[e.id]?.second ?: 0) + 1)
            trackSeconds[e.id] = (trackSeconds[e.id] ?: 0L) + s
            val artist = LyricsRepo.mainArtist(local?.artist ?: e.artist)
            if (artist.isNotBlank()) {
                val k = PlaylistImport.norm(artist)
                artists[k] = (artists[k]?.first ?: artist) to ((artists[k]?.second ?: 0) + 1)
                artistSeconds[k] = (artistSeconds[k] ?: 0L) + s
            }
            if (local != null && local.album.isNotBlank()) {
                val k = local.album.lowercase()
                val cur = albums[k]
                albums[k] = Triple(local.album, cur?.second ?: local, (cur?.third ?: 0) + 1)
            }
            if (local != null && local.year > 0) decades[local.year / 10 * 10] = (decades[local.year / 10 * 10] ?: 0) + 1
        }

        // Dates exactes seulement : jours, heures, semaine, série, meilleur jour
        val cal = Calendar.getInstance()
        val dayCounts = HashMap<Int, Int>()
        val dayStart = HashMap<Int, Long>()
        val hours = IntArray(24)
        val weekdays = IntArray(7)
        inPeriod.filter { it.exact }.forEach { e ->
            cal.timeInMillis = e.at
            val day = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
            dayCounts[day] = (dayCounts[day] ?: 0) + 1
            dayStart.putIfAbsent(day, e.at)
            hours[cal.get(Calendar.HOUR_OF_DAY)]++
            weekdays[(cal.get(Calendar.DAY_OF_WEEK) + 5) % 7]++ // lundi = 0
        }
        val longest = longestStreak(dayStart.values.sorted())
        val best = dayCounts.maxByOrNull { it.value }?.let { (d, n) -> dayStart.getValue(d) to n }

        // Mois : l'année en cours (ou les 12 derniers mois)
        val monthStarts = (11 downTo 0).map { back ->
            Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (period == RecapPeriod.YEAR) set(Calendar.MONTH, Calendar.JANUARY) else add(Calendar.MONTH, -back)
                if (period == RecapPeriod.YEAR) add(Calendar.MONTH, 11 - back)
            }
        }
        val months = IntArray(12)
        events.forEach { e ->
            if (e.at > now) return@forEach
            val i = monthStarts.indexOfLast { it.timeInMillis <= e.at }
            if (i >= 0) months[i]++
        }
        val monthFormat = java.text.SimpleDateFormat("MMM", java.util.Locale.getDefault())
        val monthLabels = monthStarts.map { monthFormat.format(it.time).trimEnd('.') }

        // Découvertes : artistes dont la toute première écoute tombe dans la période
        val firstByArtist = HashMap<String, Pair<String, Long>>()
        events.forEach { e ->
            val a = LyricsRepo.mainArtist(localOf(e)?.artist ?: e.artist)
            if (a.isBlank()) return@forEach
            val k = PlaylistImport.norm(a)
            val cur = firstByArtist[k]
            if (cur == null || e.at < cur.second) firstByArtist[k] = a to e.at
        }
        // Minutes par jour (7 jours, ou le mois en cours jour par jour), dates exactes seulement
        val dailyStarts: List<Long> = when (period) {
            RecapPeriod.WEEK -> (0 until 7).map { i -> Calendar.getInstance().apply { timeInMillis = from; add(Calendar.DAY_OF_MONTH, i) }.timeInMillis }
            RecapPeriod.MONTH -> {
                val today = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.DAY_OF_MONTH)
                (0 until today).map { i -> Calendar.getInstance().apply { timeInMillis = from; add(Calendar.DAY_OF_MONTH, i) }.timeInMillis }
            }
            else -> emptyList()
        }
        val dailySeconds = LongArray(dailyStarts.size)
        if (dailyStarts.isNotEmpty()) inPeriod.filter { it.exact }.forEach { e ->
            val i = dailyStarts.indexOfLast { it <= e.at }
            if (i >= 0) dailySeconds[i] += seconds(e, localOf(e))
        }
        val dayFormat = java.text.SimpleDateFormat(if (period == RecapPeriod.WEEK) "EEE" else "d", java.util.Locale.getDefault())
        val dailyLabels = dailyStarts.map { dayFormat.format(java.util.Date(it)).trimEnd('.') }

        // Même période juste avant (pour « +20 % par rapport au mois dernier »)
        val previousMinutes = previousStartOf(period, from)?.let { prevFrom ->
            // Avant le début de l'historique, la comparaison n'a pas de sens
            val oldest = events.minOfOrNull { it.at } ?: return@let null
            if (oldest >= from) return@let null
            // Même avancement : du début de la période précédente jusqu'au même jour/heure qu'aujourd'hui
            val prevTo = prevFrom + (now - from)
            events.filter { it.at >= prevFrom && it.at < minOf(prevTo, from) }.sumOf { seconds(it, localOf(it)) } / 60
        }

        val newArtists = if (period == RecapPeriod.ALL) emptyList()
        else firstByArtist.filter { (k, v) -> v.second >= from && k in artists }
            .entries.sortedByDescending { artists[it.key]?.second ?: 0 }.map { it.value.first }

        return Recap(
            period = period,
            listens = inPeriod.size,
            minutes = seconds / 60,
            activeDays = dayCounts.size,
            uniqueTracks = trackCounts.size,
            uniqueArtists = artists.size,
            topArtists = artists.entries.sortedByDescending { it.value.second }.take(10).map { (k, v) ->
                RecapItem(v.first, "", v.second, minutes = (artistSeconds[k] ?: 0L) / 60)
            },
            topTracks = trackCounts.values.sortedByDescending { it.second }.take(20).map { (e, n) ->
                val local = localOf(e)
                RecapItem(local?.title ?: e.title, local?.artist ?: e.artist, n, local, e.thumb, minutes = (trackSeconds[e.id] ?: 0L) / 60)
            },
            topAlbums = albums.values.sortedByDescending { it.third }.take(10).map { (name, t, n) -> RecapItem(name, t.artist, n, t) },
            hours = hours.toList(),
            weekdays = weekdays.toList(),
            months = months.toList(),
            monthLabels = monthLabels,
            longestStreak = longest,
            bestDay = best,
            newArtists = newArtists,
            decades = decades.entries.sortedByDescending { it.value }.map { it.key to it.value },
            localPercent = if (inPeriod.isEmpty()) 0 else localListens * 100 / inPeriod.size,
            estimated = estimatedAny,
            datedSince = clean.minOfOrNull { it.at },
            dailyMinutes = dailySeconds.map { (it / 60).toInt() },
            dailyLabels = dailyLabels,
            previousMinutes = previousMinutes,
        )
    }

    /** Plus longue suite de jours consécutifs (dates triées, un élément par jour). */
    private fun longestStreak(days: List<Long>): Int {
        if (days.isEmpty()) return 0
        val cal = Calendar.getInstance()
        val dayNumbers = days.map { t ->
            cal.timeInMillis = t
            cal.set(Calendar.HOUR_OF_DAY, 12); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            cal.timeInMillis / 86_400_000L
        }.distinct().sorted()
        var best = 1
        var run = 1
        for (i in 1 until dayNumbers.size) {
            run = if (dayNumbers[i] == dayNumbers[i - 1] + 1) run + 1 else 1
            if (run > best) best = run
        }
        return best
    }

    private fun key(title: String, artist: String) =
        PlaylistImport.norm(title) + "|" + PlaylistImport.norm(LyricsRepo.mainArtist(artist))
}
