package app.melo.data

import android.content.Context
import android.media.AudioFormat as PcmFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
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
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan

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
        job = scope.launch(Dispatchers.Default) {
            try {
                delay(3000) // on laisse l'appli démarrer tranquillement
                var dirty = 0
                while (true) {
                    ensureActive()
                    // Batterie faible et pas en charge : on s'arrête, on reprendra plus tard
                    if (batteryLow()) { synchronized(queueLock) { running = false }; break }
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
                    if (dirty >= 10) { persist(); dirty = 0 }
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

    private fun batteryLow(): Boolean = runCatching {
        val i = appContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            ?: return false
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
        val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        !plugged && level >= 0 && level * 100 / scale.coerceAtLeast(1) < 20
    }.getOrDefault(false)

    /** Fichiers illisibles par le décodeur du téléphone (pas réessayés pendant la session). */
    private val failed = HashSet<String>()

    // ---------------------------------------------------------------- Mesure (ITU-R BS.1770-4)

    private suspend fun analyze(uri: Uri): LoudnessInfo? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            resolver.openFileDescriptor(uri, "r")?.use { extractor.setDataSource(it.fileDescriptor) } ?: return null
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(trackIndex)
            val inFormat = extractor.getTrackFormat(trackIndex)
            codec = MediaCodec.createDecoderByType(inFormat.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(inFormat, null, null, 0)
            codec.start()

            var meter: Meter? = null
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idle = 0 // décodeur bloqué : on abandonne plutôt que de tourner sans fin
            while (!outputDone && idle < 500) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) idle++ else idle = 0
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> meter = null
                    o >= 0 -> {
                        if (info.size > 0) {
                            val out = codec.getOutputBuffer(o)!!
                            out.position(info.offset); out.limit(info.offset + info.size)
                            val fmt = codec.outputFormat
                            val m = meter ?: Meter(
                                fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                                fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                            ).also { meter = it }
                            val float = fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == PcmFormat.ENCODING_PCM_FLOAT
                            val ordered = out.order(ByteOrder.nativeOrder())
                            if (float) {
                                val fb = ordered.asFloatBuffer()
                                while (fb.hasRemaining()) m.add(fb.get().toDouble())
                            } else {
                                val sb = ordered.asShortBuffer()
                                while (sb.hasRemaining()) m.add(sb.get() / 32768.0)
                            }
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            return if (outputDone) meter?.result() else null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /**
     * Mesure du volume perçu : filtre de pondération K, blocs de 400 ms qui se
     * chevauchent de 75 %, portes absolue (-70 LUFS) et relative (-10 LU).
     */
    private class Meter(rate: Int, private val channels: Int) {
        private val filters = Array(channels) { KFilter(rate.toDouble()) }
        private val segmentLen = rate / 10 // 100 ms
        private val segmentSum = DoubleArray(channels)
        private var segmentCount = 0
        private var channel = 0
        private val segments = ArrayList<Double>() // énergie de chaque tranche de 100 ms
        private var peak = 0.0

        fun add(sample: Double) {
            val a = abs(sample)
            if (a > peak) peak = a
            // Canaux arrière (5.1…) ignorés : la musique est presque toujours en stéréo
            if (channel < 2 || channels <= 2) {
                val y = filters[channel].process(sample)
                segmentSum[channel] += y * y
            }
            channel++
            if (channel == channels) {
                channel = 0
                segmentCount++
                if (segmentCount == segmentLen) {
                    segments += segmentSum.sum() / segmentLen
                    segmentSum.fill(0.0)
                    segmentCount = 0
                }
            }
        }

        fun result(): LoudnessInfo? {
            if (segments.size < 4) return null
            val blocks = (0..segments.size - 4).map { i -> (segments[i] + segments[i + 1] + segments[i + 2] + segments[i + 3]) / 4 }
            fun lufs(e: Double) = -0.691 + 10 * log10(e)
            val abs = blocks.filter { it > 0 && lufs(it) > -70.0 }
            if (abs.isEmpty()) return null
            val relGate = lufs(abs.average()) - 10.0
            val gated = abs.filter { lufs(it) > relGate }
            if (gated.isEmpty()) return null
            return LoudnessInfo(lufs(gated.average()), peak)
        }
    }

    /** Pondération K : plateau des aigus puis passe-haut (coefficients pour toute fréquence). */
    private class KFilter(fs: Double) {
        private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
        private val c1: Double; private val c2: Double
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
        private var z1 = 0.0; private var z2 = 0.0; private var w1 = 0.0; private var w2 = 0.0

        init {
            var f0 = 1681.974450955533
            val g = 3.999843853973347
            var q = 0.7071752369554196
            var k = tan(PI * f0 / fs)
            val vh = 10.0.pow(g / 20.0)
            val vb = vh.pow(0.4996667741545416)
            var a0 = 1.0 + k / q + k * k
            b0 = (vh + vb * k / q + k * k) / a0
            b1 = 2.0 * (k * k - vh) / a0
            b2 = (vh - vb * k / q + k * k) / a0
            a1 = 2.0 * (k * k - 1.0) / a0
            a2 = (1.0 - k / q + k * k) / a0
            f0 = 38.13547087602444
            q = 0.5003270373238773
            k = tan(PI * f0 / fs)
            a0 = 1.0 + k / q + k * k
            c1 = 2.0 * (k * k - 1.0) / a0
            c2 = (1.0 - k / q + k * k) / a0
        }

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            // Passe-haut : numérateur 1, -2, 1
            val z = y - 2 * z1 + z2 - c1 * w1 - c2 * w2
            z2 = z1; z1 = y; w2 = w1; w1 = z
            return z
        }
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
    }
}
