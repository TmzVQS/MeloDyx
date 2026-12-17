package app.melo.data

import app.melo.MeloApp
import app.melo.sync.SongIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Morceaux supprimés par l'utilisateur ces 8 derniers jours (« deletedTracks » des sauvegardes, même format
 * sur ordinateur et iPhone) : transmis à la synchronisation pour que les autres appareils les suppriment aussi,
 * et jamais retéléchargés ni reçus automatiquement entre-temps.
 */
object DeletedTracks {
    data class Deleted(val id: String, val title: String, val artist: String, val dur: Long, val at: Long) {
        /** Ce morceau (identifiant, ou même titre, artiste et durée à 3 s près), s'il était là avant la suppression. */
        fun covers(id: String, title: String, artist: String, dur: Long, added: Long): Boolean {
            if (added >= at) return false
            if (id == this.id) return true
            // Durée d'abord : elle écarte presque tout sans comparer les titres
            return this.title.isNotBlank() && (dur == 0L || this.dur == 0L || kotlin.math.abs(dur - this.dur) <= 3)
                && SongIndex.norm(title) == SongIndex.norm(this.title) && SongIndex.norm(artist) == SongIndex.norm(this.artist)
        }
        fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("artist", artist).put("dur", dur).put("at", at)
    }

    private const val KEEP_DAYS = 8L
    private val file get() = File(MeloApp.instance.filesDir, "morceaux-supprimes.json")
    @Volatile private var cache: List<Deleted>? = null

    fun all(): List<Deleted> = cache ?: merge(decode(runCatching { JSONArray(file.readText()) }.getOrNull()), emptyList()).also { cache = it }

    private fun save(list: List<Deleted>) {
        cache = list
        runCatching { file.writeText(encode(list).toString()) }
    }

    fun decode(a: JSONArray?): List<Deleted> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("id"); if (id.isBlank() || !o.has("at")) return@mapNotNull null
        Deleted(id, o.optString("title"), o.optString("artist"), o.optLong("dur"), o.optLong("at"))
    }

    fun encode(list: List<Deleted>) = JSONArray().apply { list.forEach { put(it.json()) } }

    /** Deux listes réunies (la suppression la plus récente par morceau), sans celles de plus de 8 jours. */
    fun merge(a: List<Deleted>, b: List<Deleted>, now: Long = System.currentTimeMillis()): List<Deleted> {
        val limit = now - KEEP_DAYS * 86_400_000
        val out = LinkedHashMap<String, Deleted>()
        for (d in a + b) if (d.at >= limit) { val cur = out[d.id]; if (cur == null || d.at > cur.at) out[d.id] = d }
        return out.values.toList()
    }

    /** L'utilisateur supprime ces fichiers : on le note pour les autres appareils (seulement ceux venus de YouTube). */
    /**
     * [remaining] : les morceaux qui restent. Si l'un d'eux est le même son (doublon qu'on vient de retirer), la
     * suppression ne vaut que pour cet identifiant : sinon elle effacerait aussi la copie gardée, partout.
     */
    fun record(tracks: List<LocalTrack>, remaining: List<LocalTrack> = emptyList()) {
        val ids = MeloApp.instance.downloads.idsByUri()
        val now = System.currentTimeMillis()
        val gone = tracks.mapNotNull { t -> ids[t.uri.toString()]?.let { id ->
            val d = Deleted(id, t.title, t.artist, t.durationMs / 1000, now)
            if (remaining.any { r -> r.id != t.id && d.covers("", r.title, r.artist, r.durationMs / 1000, 0) }) d.copy(title = "", artist = "") else d
        } }
        if (gone.isNotEmpty()) save(merge(all(), gone, now))
    }

    fun wasDeleted(id: String, title: String, artist: String, dur: Long, added: Long = 0): Boolean =
        all().any { it.covers(id, title, artist, dur, added) }

    /** Résultat d'une synchronisation : on garde la liste réunie et on supprime ce qui doit l'être ici. */
    suspend fun apply(merged: List<Deleted>) {
        val app = MeloApp.instance
        val list = merge(all(), merged)
        save(list)
        val ids = app.downloads.idsByUri()
        val gone = app.library.tracks.value.filter { t ->
            val id = ids[t.uri.toString()] ?: "local:${t.id}"
            list.any { it.covers(id, t.title, t.artist, t.durationMs / 1000, t.dateAdded * 1000) }
        }
        if (gone.isEmpty()) return
        // Ceux qu'Android ne laisse pas supprimer sans confirmation (fichiers d'une ancienne installation) restent
        val refused = app.library.deleteMany(gone).mapTo(HashSet()) { it.id }
        gone.filter { it.id !in refused }.forEach { app.downloads.forget(it.uri) }
    }
}
