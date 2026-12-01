package app.melo.data

import android.content.Context
import app.melo.net.Endpoints
import app.melo.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class LyricLine(val timeMs: Long, val text: String)

/** Paroles d'un morceau : synchronisées si possible, sinon texte brut. */
data class Lyrics(val synced: List<LyricLine>?, val plain: String?) {
    val isEmpty get() = synced.isNullOrEmpty() && plain.isNullOrBlank()
}

/**
 * Paroles via LRCLIB (base libre, sans compte). Seuls le titre, l'artiste et la
 * durée sont envoyés. Les paroles sont gardées sur l'appareil pour l'écoute
 * hors ligne ; une absence de résultat est aussi mémorisée.
 */
class LyricsRepo(context: Context) {

    private val dir = File(context.filesDir, "lyrics").apply { mkdirs() }

    suspend fun get(title: String, artist: String, durationSec: Long, allowNetwork: Boolean): Lyrics? =
        withContext(Dispatchers.IO) {
            val cache = File(dir, key(title, artist) + ".json")
            if (cache.exists()) {
                val cached = runCatching { decode(JSONObject(cache.readText())) }.getOrNull()
                val stale = cached == null && System.currentTimeMillis() - cache.lastModified() > RETRY_MISSING_MS
                if (!stale || !allowNetwork) return@withContext cached
            }
            if (!allowNetwork) return@withContext null

            val found = runCatching { fetch(title, artist, durationSec) }.getOrElse { return@withContext null }
            // On mémorise aussi « pas de paroles » pour ne pas redemander à chaque écoute
            cache.writeText(encode(found ?: Lyrics(null, null)).toString())
            found
        }

    private fun fetch(title: String, artist: String, durationSec: Long): Lyrics? {
        val t = cleanTitle(title)
        val a = mainArtist(artist)
        // 1) Correspondance exacte (titre + artiste + durée)
        if (a.isNotBlank()) {
            val url = Endpoints.LYRICS_GET.toHttpUrl().newBuilder()
                .addQueryParameter("track_name", t)
                .addQueryParameter("artist_name", a)
                .apply { if (durationSec > 0) addQueryParameter("duration", durationSec.toString()) }
                .build()
            call(url.toString())?.let { body -> parse(JSONObject(body)).takeUnless { it.isEmpty }?.let { return it } }
        }
        // 2) Recherche plus large, en privilégiant une durée proche et des paroles synchronisées
        val search = Endpoints.LYRICS_SEARCH.toHttpUrl().newBuilder()
            .addQueryParameter("q", listOf(a, t).filter { it.isNotBlank() }.joinToString(" "))
            .build()
        val body = call(search.toString()) ?: return null
        val arr = JSONArray(body)
        val candidates = (0 until arr.length()).map { arr.getJSONObject(it) }
        val best = candidates.sortedWith(compareBy<JSONObject>(
            { if (it.optString("syncedLyrics").isNotBlank()) 0 else 1 },
            { if (durationSec > 0) kotlin.math.abs(it.optDouble("duration", 0.0) - durationSec) else 0.0 },
        )).firstOrNull { durationSec <= 0 || kotlin.math.abs(it.optDouble("duration", 0.0) - durationSec) < 8 }
        return best?.let(::parse)?.takeUnless { it.isEmpty }
    }

    private fun call(url: String): String? =
        Http.client.newCall(Request.Builder().url(url).header("User-Agent", "MeloDyx").build()).execute().use { r ->
            if (r.code == 404) null else if (!r.isSuccessful) error("HTTP ${r.code}") else r.body.string()
        }

    private fun parse(o: JSONObject): Lyrics {
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }?.let(::parseLrc)
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        return Lyrics(synced?.takeIf { it.isNotEmpty() }, plain)
    }

    private fun encode(l: Lyrics) = JSONObject().apply {
        put("synced", l.synced?.joinToString("\n") { "${it.timeMs}\t${it.text}" } ?: "")
        put("plain", l.plain ?: "")
    }

    private fun decode(o: JSONObject): Lyrics? {
        val synced = o.optString("synced").takeIf { it.isNotBlank() }?.lines()?.mapNotNull { line ->
            val i = line.indexOf('\t')
            if (i < 0) null else line.substring(0, i).toLongOrNull()?.let { LyricLine(it, line.substring(i + 1)) }
        }
        val l = Lyrics(synced, o.optString("plain").ifBlank { null })
        return l.takeUnless { it.isEmpty }
    }

    companion object {
        private const val RETRY_MISSING_MS = 7L * 24 * 3600 * 1000
        private val TIME = Regex("""\[(\d+):(\d+)(?:[.:](\d+))?]""")

        /** « [01:23.45] texte » → lignes horodatées, triées. */
        fun parseLrc(lrc: String): List<LyricLine> = lrc.lines().flatMap { line ->
            val times = TIME.findAll(line).toList()
            if (times.isEmpty()) return@flatMap emptyList()
            val text = line.substring(times.last().range.last + 1).trim()
            times.map { m ->
                val (min, sec, frac) = m.destructured
                val ms = frac.let { if (it.isEmpty()) 0 else it.padEnd(3, '0').take(3).toInt() }
                LyricLine(min.toLong() * 60_000 + sec.toLong() * 1000 + ms, text)
            }
        }.sortedBy { it.timeMs }

        /** Retire « (Radio Edit) », « [Clip officiel] », « feat. … » pour la recherche. */
        fun cleanTitle(t: String): String = t
            .replace(Regex("""\s*[(\[][^)\]]*(edit|remaster|version|video|clip|audio|lyrics?|live|feat|ft\.)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(feat\.|ft\.|featuring)\s+.*$""", RegexOption.IGNORE_CASE), "")
            .trim()

        fun mainArtist(a: String): String = a.split(",", " & ", " x ", " feat. ", " ft. ").first().trim()

        private fun key(title: String, artist: String): String {
            val raw = PlaylistImport.norm(cleanTitle(title)) + "|" + PlaylistImport.norm(mainArtist(artist))
            return MessageDigest.getInstance("SHA-1").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
