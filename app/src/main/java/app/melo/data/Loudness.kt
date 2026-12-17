package app.melo.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import app.melo.download.Engine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import kotlin.math.pow

/** Volume perçu d'un morceau (LUFS, norme EBU R128) et crête d'échantillon. */
data class LoudnessInfo(val lufs: Double, val peak: Double)

/**
 * Égaliseur de volume (comme « Sound Check ») : chaque morceau du téléphone est
 * analysé une fois, sur le téléphone, pour mesurer son volume perçu. À la lecture,
 * les morceaux plus forts que la cible sont baissés d'autant : ils sonnent tous
 * pareil, sans jamais saturer (on ne monte jamais le son, comme YouTube).
 */
class LoudnessStore(context: Context, private val scope: CoroutineScope) {

    private val file = File(context.filesDir, "loudness.json")
    private val resolver = context.contentResolver

    /** Clé = nom du fichier + taille (une nouvelle version du fichier est réanalysée). */
    private val _values = MutableStateFlow(load())
    val values: StateFlow<Map<String, LoudnessInfo>> = _values.asStateFlow()

    private val _pending = MutableStateFlow(0)
    /** Morceaux qui restent à analyser. */
    val pending: StateFlow<Int> = _pending.asStateFlow()

    private var job: Job? = null

    fun infoFor(t: LocalTrack): LoudnessInfo? = _values.value[key(t)]

    /** Volume à appliquer (0..1) pour amener le morceau à la cible. */
    fun volumeFor(t: LocalTrack): Float {
        val info = infoFor(t) ?: return 1f
        val gainDb = (TARGET_LUFS - info.lufs).coerceAtMost(0.0).coerceAtLeast(MAX_CUT_DB)
        return 10.0.pow(gainDb / 20.0).toFloat()
    }

    /** Morceaux à analyser (remplacée à chaque changement de bibliothèque) ; analyse en cours ou non. */
    private val queueLock = Any()
    private var queue = LinkedHashMap<String, LocalTrack>()
    private var running = false

    /**
     * Analyse en tâche de fond les morceaux qui ne l'ont pas encore été, un par un.
     * La bibliothèque change souvent pendant les téléchargements : la liste à faire est mise à jour
     * sans interrompre le morceau en cours d'analyse (sinon le travail repartirait de zéro sans fin).
     */
    fun scan(tracks: List<LocalTrack>) {
        val todo = tracks.filter { key(it) !in _values.value && key(it) !in failed }
        synchronized(queueLock) {
            queue = LinkedHashMap(todo.associateBy { key(it) })
            _pending.value = queue.size
            if (todo.isEmpty() || running) return
            running = true
        }
        job = scope.launch(Dispatchers.IO) {
            try {
                delay(3000) // on laisse l'appli démarrer tranquillement
                Engine.awaitReady() // FFmpeg prêt (sinon exception : on réessaiera plus tard)
                var dirty = 0
                while (true) {
                    ensureActive()
                    // Batterie trop basse et pas en charge : on s'arrête, on reprendra plus tard
                    if (batteryLow(_pending.value)) { synchronized(queueLock) { running = false }; break }
                    val t = synchronized(queueLock) {
                        queue.entries.firstOrNull()?.also { queue.remove(it.key) }?.value
                            ?: run { running = false; null }
                    } ?: break
                    if (key(t) !in _values.value && key(t) !in failed) {
                        val info = runCatching { analyze(t.uri) }.getOrNull()
                        if (info != null) {
                            _values.value = _values.value + (key(t) to info)
                            dirty++
                        } else {
                            failed += key(t)
                        }
                    }
                    _pending.value = synchronized(queueLock) { queue.size }
                    if (dirty >= 25) { persist(); dirty = 0 }
                }
                if (dirty > 0) persist()
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Seule cette boucle tournait : la prochaine demande pourra en relancer une
                synchronized(queueLock) { running = false }
                throw e
            } catch (t: Throwable) {
                synchronized(queueLock) { running = false }
            }
        }
    }

    private val appContext = context.applicationContext

    /** Sous 20 % (50 % s'il reste beaucoup de morceaux), l'analyse attend la recharge. */
    private fun batteryLow(remaining: Int): Boolean = runCatching {
        val i = appContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            ?: return false
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
        val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        !plugged && level >= 0 && level * 100 / scale.coerceAtLeast(1) < if (remaining > 100) 50 else 20
    }.getOrDefault(false)

    /** Fichiers illisibles par le décodeur du téléphone (pas réessayés pendant la session). */
    private val failed = HashSet<String>()

    // ---------------------------------------------------------------- Mesure (EBU R128)

    /**
     * Mesure par le FFmpeg embarqué : environ une seconde de calcul par morceau, contre une quarantaine
     * quand chaque échantillon était décodé et filtré dans l'appli (téléphone chaud pendant des heures).
     */
    private fun analyze(uri: Uri): LoudnessInfo? {
        val path = resolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }?.takeIf { File(it).canRead() } ?: return null
        val out = Engine.ffmpeg(appContext, listOf("-hide_banner", "-nostats", "-threads", "1", "-i", "file:$path", "-map", "0:a:0", "-vn", "-sn",
            "-af", "ebur128=framelog=quiet:peak=sample", "-f", "null", "-"), timeoutSec = 180) ?: return null
        return parse(out)
    }

    // ---------------------------------------------------------------- Stockage

    private fun load(): Map<String, LoudnessInfo> = runCatching {
        val o = JSONObject(file.readText())
        o.keys().asSequence().mapNotNull { k ->
            val v = o.optJSONObject(k) ?: return@mapNotNull null
            k to LoudnessInfo(v.optDouble("l"), v.optDouble("p"))
        }.filter { !it.second.lufs.isNaN() }.toMap()
    }.getOrDefault(emptyMap())

    @Synchronized
    private fun persist() {
        val o = JSONObject()
        _values.value.forEach { (k, v) -> o.put(k, JSONObject().put("l", v.lufs).put("p", v.peak)) }
        val tmp = File(file.parentFile, "loudness.json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        /** Cible : celle de YouTube et de Spotify. */
        const val TARGET_LUFS = -14.0
        /** Baisse maximale (un fichier très saturé reste audible). */
        const val MAX_CUT_DB = -15.0

        fun key(t: LocalTrack) = "${t.displayName}|${t.sizeBytes}"

        /** Résumé du filtre « ebur128 » de FFmpeg (« I: -9.5 LUFS », « Peak: 0.7 dBFS »). */
        fun parse(output: String): LoudnessInfo? {
            val summary = output.substringAfterLast("Summary:", "")
            val lufs = Regex("""\bI:\s+(-?[\d.]+) LUFS""").find(summary)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
            val peakDb = Regex("""\bPeak:\s+(-?[\d.]+) dBFS""").find(summary)?.groupValues?.get(1)?.toDoubleOrNull()
            return LoudnessInfo(lufs, if (peakDb == null) 0.0 else 10.0.pow(peakDb / 20.0))
        }
    }
}
