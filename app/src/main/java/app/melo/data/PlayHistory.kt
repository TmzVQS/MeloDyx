package app.melo.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Écoutes d'un morceau. */
data class PlayStat(
    val entry: PlaylistEntry,
    val count: Int,
    val firstPlayed: Long,
    val lastPlayed: Long,
)

/**
 * Historique d'écoute, uniquement sur le téléphone (rien n'est envoyé nulle part).
 *
 * Une écoute compte quand le morceau a vraiment été écouté : au moins 30 secondes,
 * ou la moitié d'un morceau court. Un même titre a une seule fiche, qu'il soit lu en
 * ligne ou depuis le fichier (même identifiant que dans les playlists).
 */
class PlayHistory(context: Context, private val scope: CoroutineScope) {

    private val file = File(context.filesDir, "history.json")

    /**
     * Journal des écoutes (une ligne par écoute, avec sa date) : sert au récap par
     * mois ou par année. Les fiches ci-dessous, elles, ne gardent que des totaux.
     */
    private val logFile = File(context.filesDir, "listens.tsv")
    private val logLock = Any()

    /** Une écoute datée. */
    data class Listen(val at: Long, val id: String, val title: String, val artist: String, val durationSec: Long)

    private val _stats = MutableStateFlow(load())
    /** Fiches par identifiant (YouTube ou « local:… »). */
    val stats: StateFlow<Map<String, PlayStat>> = _stats.asStateFlow()

    private var saveJob: Job? = null

    @Synchronized
    fun record(entry: PlaylistEntry, at: Long = System.currentTimeMillis()) {
        val old = _stats.value[entry.id]
        val stat = if (old == null) PlayStat(entry, 1, at, at)
        // On garde les infos les plus récentes (pochette, titre corrigé…)
        else old.copy(entry = entry.copy(thumbnailUrl = entry.thumbnailUrl ?: old.entry.thumbnailUrl), count = old.count + 1, lastPlayed = at)
        _stats.value = _stats.value + (entry.id to stat)
        scheduleSave()
        scope.launch(Dispatchers.IO) { appendLog(listOf(Listen(at, entry.id, entry.title, entry.artist, entry.durationSec))) }
        onChange?.invoke()
    }

    /** Appelé après une nouvelle écoute (synchronisation avec les autres appareils). */
    @Volatile var onChange: (() -> Unit)? = null

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    private fun appendLog(list: List<Listen>) = synchronized(logLock) {
        runCatching {
            logFile.appendText(list.joinToString("") { l ->
                "${l.at}\t${clean(l.id)}\t${l.durationSec}\t${clean(l.artist)}\t${clean(l.title)}\n"
            })
        }
    }

    /** Écoutes datées entre [from] et [to] (millisecondes), lues sur le disque : à appeler hors du fil d'affichage. */
    fun listens(from: Long = 0L, to: Long = Long.MAX_VALUE): List<Listen> = synchronized(logLock) {
        if (!logFile.exists()) return emptyList()
        val out = ArrayList<Listen>()
        runCatching {
            logFile.forEachLine { line ->
                val p = line.split('\t', limit = 5)
                if (p.size < 5) return@forEachLine
                val at = p[0].toLongOrNull() ?: return@forEachLine
                if (at in from..to) out += Listen(at, p[1], p[4], p[3], p[2].toLongOrNull() ?: 0L)
            }
        }
        out
    }

    /** Journal pour la sauvegarde. */
    fun exportListens(): JSONArray = JSONArray().apply {
        listens().forEach { l -> put(JSONArray().put(l.at).put(l.id).put(l.title).put(l.artist).put(l.durationSec)) }
    }

    /** Fusion avec une sauvegarde : les écoutes déjà présentes (même date, même titre) ne sont pas doublées. */
    fun importListens(arr: JSONArray) {
        val known = listens().mapTo(HashSet()) { it.at to it.id }
        val fresh = (0 until arr.length()).mapNotNull { i ->
            val a = arr.optJSONArray(i) ?: return@mapNotNull null
            val l = Listen(a.optLong(0), a.optString(1), a.optString(2), a.optString(3), a.optLong(4))
            if (l.at <= 0 || l.id.isBlank() || (l.at to l.id) in known) null else l
        }.sortedBy { it.at }
        if (fresh.isNotEmpty()) appendLog(fresh)
    }

    /** Remplace totaux et journal par le résultat d'une fusion (synchronisation, import fusionné). */
    fun replaceAll(stats: List<PlayStat>, log: List<Listen>) {
        synchronized(logLock) {
            val tmp = File(logFile.parentFile, "listens.tsv.tmp")
            tmp.writeText(log.sortedBy { it.at }.joinToString("") { l -> "${l.at}\t${clean(l.id)}\t${l.durationSec}\t${clean(l.artist)}\t${clean(l.title)}\n" })
            if (!tmp.renameTo(logFile)) { logFile.delete(); tmp.renameTo(logFile) }
        }
        synchronized(this) { _stats.value = stats.associateBy { it.entry.id } }
        scheduleSave()
    }

    /** Le même titre change d'identifiant (fichier retrouvé, format changé) : on fusionne. */
    @Synchronized
    fun relink(oldId: String, newId: String) {
        if (oldId == newId) return
        val old = _stats.value[oldId] ?: return
        val cur = _stats.value[newId]
        val merged = if (cur == null) old.copy(entry = old.entry.copy(id = newId))
        else cur.copy(count = cur.count + old.count, firstPlayed = minOf(cur.firstPlayed, old.firstPlayed),
            lastPlayed = maxOf(cur.lastPlayed, old.lastPlayed))
        _stats.value = _stats.value - oldId + (newId to merged)
        scheduleSave()
    }

    @Synchronized
    fun clear() {
        _stats.value = emptyMap()
        scheduleSave()
        scope.launch(Dispatchers.IO) { synchronized(logLock) { logFile.delete() } }
    }

    /**
     * Efface les écoutes depuis [from] (millisecondes) : lignes du journal, et les mêmes écoutes
     * retirées des totaux de chaque morceau (un morceau qui n'a plus d'écoute disparaît).
     * Renvoie le nombre d'écoutes effacées. À appeler hors du fil d'affichage.
     */
    fun clearSince(from: Long): Int {
        if (from <= 0L) { val n = listens().size; clear(); return n }
        val removed: Map<String, Int>
        val remainingLast = HashMap<String, Long>()
        synchronized(logLock) {
            val all = listens()
            val (gone, kept) = all.partition { it.at >= from }
            if (gone.isEmpty()) return 0
            removed = gone.groupingBy { it.id }.eachCount()
            kept.forEach { l -> if (l.id in removed) remainingLast[l.id] = maxOf(remainingLast[l.id] ?: 0L, l.at) }
            // Réécriture complète du journal, d'abord dans un fichier à part (rien de perdu si l'appli est coupée)
            val tmp = File(logFile.parentFile, "listens.tsv.tmp")
            tmp.writeText(kept.joinToString("") { l -> "${l.at}\t${clean(l.id)}\t${l.durationSec}\t${clean(l.artist)}\t${clean(l.title)}\n" })
            if (!tmp.renameTo(logFile)) { logFile.delete(); tmp.renameTo(logFile) }
        }
        synchronized(this) {
            val next = HashMap(_stats.value)
            for ((id, n) in removed) {
                val st = next[id] ?: continue
                val left = st.count - n
                if (left <= 0) next.remove(id)
                else next[id] = st.copy(count = left, lastPlayed = remainingLast[id] ?: minOf(st.lastPlayed, from - 1).coerceAtLeast(st.firstPlayed))
            }
            _stats.value = next
        }
        scheduleSave()
        return removed.values.sum()
    }

    /** Nombre d'écoutes depuis [from], pour l'annoncer avant d'effacer. */
    fun countSince(from: Long): Int = listens(from = from).size

    fun recent(limit: Int): List<PlayStat> = _stats.value.values.sortedByDescending { it.lastPlayed }.take(limit)

    fun top(limit: Int): List<PlayStat> =
        _stats.value.values.sortedWith(compareByDescending<PlayStat> { it.count }.thenByDescending { it.lastPlayed }).take(limit)

    // ---------------------------------------------------------------- Sauvegarde

    fun exportJson(): JSONArray = encode(_stats.value.values)

    /** Fusion avec une sauvegarde : pour un même titre, on garde le plus grand compteur. */
    @Synchronized
    fun importJson(arr: JSONArray) {
        val incoming = decode(arr)
        val merged = HashMap(_stats.value)
        incoming.forEach { s ->
            val cur = merged[s.entry.id]
            merged[s.entry.id] = if (cur == null) s else cur.copy(
                count = maxOf(cur.count, s.count),
                firstPlayed = minOf(cur.firstPlayed, s.firstPlayed),
                lastPlayed = maxOf(cur.lastPlayed, s.lastPlayed),
            )
        }
        _stats.value = merged
        scheduleSave()
    }

    // ---------------------------------------------------------------- Interne

    /** Écriture groupée (une écoute toutes les quelques minutes au plus, mais sans attendre trop). */
    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch(Dispatchers.IO) {
            delay(1500)
            persist()
        }
    }

    @Synchronized
    private fun persist() {
        val tmp = File(file.parentFile, "history.json.tmp")
        tmp.writeText(encode(_stats.value.values).toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun load(): Map<String, PlayStat> =
        runCatching { decode(JSONArray(file.readText())).associateBy { it.entry.id } }.getOrDefault(emptyMap())

    companion object {
        fun encode(list: Collection<PlayStat>) = JSONArray().apply {
            list.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.entry.id); put("title", s.entry.title); put("artist", s.entry.artist)
                    put("dur", s.entry.durationSec); put("thumb", s.entry.thumbnailUrl ?: "")
                    put("n", s.count); put("first", s.firstPlayed); put("last", s.lastPlayed)
                })
            }
        }

        fun decode(arr: JSONArray): List<PlayStat> = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            PlayStat(
                PlaylistEntry(id, o.optString("title"), o.optString("artist"), o.optLong("dur"), o.optString("thumb").ifBlank { null }),
                o.optInt("n", 1).coerceAtLeast(1), o.optLong("first"), o.optLong("last"),
            )
        }
    }
}
