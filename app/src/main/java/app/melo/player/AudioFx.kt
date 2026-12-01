package app.melo.player

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import app.melo.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.ln

/**
 * Préréglages de l'égaliseur intégré, définis par fréquence (gain en dB à 60 Hz,
 * 250 Hz, 1 kHz, 4 kHz et 14 kHz) : ils s'adaptent au nombre de bandes du téléphone.
 */
enum class EqPreset(val gainsDb: List<Float>) {
    FLAT(listOf(0f, 0f, 0f, 0f, 0f)),
    BASS(listOf(6f, 4f, 0f, 0f, 0f)),
    TREBLE(listOf(0f, 0f, 0f, 3f, 6f)),
    VOCAL(listOf(-2f, -1f, 3f, 3f, 0f)),
    ROCK(listOf(4f, 2f, -1f, 2f, 4f)),
    ELECTRO(listOf(5f, 2f, 0f, 2f, 4f)),
    ACOUSTIC(listOf(3f, 1f, 1f, 2f, 2f)),
    LOUDNESS(listOf(5f, 1f, -1f, 1f, 5f)),
}

/** Bandes de l'égaliseur du téléphone. */
data class EqInfo(val centersHz: List<Int>, val minMb: Int, val maxMb: Int)

/**
 * Égaliseur intégré et renfort des basses. Tous les lecteurs de MéloDyx (y compris le
 * second lecteur du fondu enchaîné) partagent une même session audio : les effets
 * s'appliquent sans interruption d'un morceau à l'autre.
 */
class AudioFx(context: Context, private val prefs: Prefs, scope: CoroutineScope) {

    /** Session audio commune aux lecteurs (0 si le téléphone n'en a pas donné). */
    val sessionId: Int = runCatching {
        (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
    }.getOrDefault(0).takeIf { it > 0 } ?: 0

    private var equalizer: Equalizer? = null
    private var bass: BassBoost? = null
    private val lock = Any()

    private val _info = MutableStateFlow<EqInfo?>(null)
    /** Bandes disponibles (null : égaliseur indisponible sur ce téléphone). */
    val info: StateFlow<EqInfo?> = _info.asStateFlow()

    init {
        if (sessionId > 0) {
            // Bandes du téléphone, lues une fois (l'égaliseur n'est pas activé pour autant)
            runCatching {
                val probe = Equalizer(0, sessionId)
                try {
                    val range = probe.bandLevelRange
                    _info.value = EqInfo((0 until probe.numberOfBands).map { probe.getCenterFreq(it.toShort()) / 1000 }, range[0].toInt(), range[1].toInt())
                } finally { probe.release() }
            }
            scope.launch(Dispatchers.Default) {
                combine(prefs.eqEnabled, prefs.eqPreset, prefs.eqCustom, prefs.bassBoost) { on, preset, custom, b ->
                    Settings(on, preset, custom, b)
                }.collect { apply(it) }
            }
        }
    }

    private data class Settings(val on: Boolean, val preset: String, val custom: List<Int>, val bass: Int)

    /** Gains (millibels) de chaque bande pour un préréglage. */
    fun levelsFor(preset: String, custom: List<Int>): List<Int> {
        val info = _info.value ?: return emptyList()
        if (preset == CUSTOM) return info.centersHz.indices.map { i -> custom.getOrElse(i) { 0 }.coerceIn(info.minMb, info.maxMb) }
        val p = runCatching { EqPreset.valueOf(preset) }.getOrDefault(EqPreset.FLAT)
        return info.centersHz.map { hz -> (gainAt(p, hz) * 100).toInt().coerceIn(info.minMb, info.maxMb) }
    }

    /** Aperçu en direct pendant qu'on déplace un curseur (sans rien enregistrer). */
    fun preview(levels: List<Int>) = synchronized(lock) {
        val eq = equalizer ?: return@synchronized
        runCatching { levels.forEachIndexed { i, mb -> if (i < eq.numberOfBands) eq.setBandLevel(i.toShort(), mb.toShort()) } }
    }

    private fun apply(s: Settings) = synchronized(lock) {
        if (!s.on) {
            equalizer?.let { runCatching { it.enabled = false; it.release() } }
            bass?.let { runCatching { it.enabled = false; it.release() } }
            equalizer = null; bass = null
            return@synchronized
        }
        runCatching {
            val eq = equalizer ?: Equalizer(0, sessionId).also { equalizer = it }
            levelsFor(s.preset, s.custom).forEachIndexed { i, mb -> if (i < eq.numberOfBands) eq.setBandLevel(i.toShort(), mb.toShort()) }
            eq.enabled = true
        }
        runCatching {
            if (s.bass > 0) {
                val b = bass ?: BassBoost(0, sessionId).also { bass = it }
                if (b.strengthSupported) b.setStrength(s.bass.toShort())
                b.enabled = true
            } else {
                bass?.let { runCatching { it.enabled = false; it.release() } }
                bass = null
            }
        }
    }

    companion object {
        const val CUSTOM = "CUSTOM"
        private val ANCHORS_HZ = listOf(60f, 250f, 1000f, 4000f, 14000f)

        /** Gain (dB) à une fréquence : interpolation sur une échelle logarithmique entre les repères. */
        fun gainAt(p: EqPreset, hz: Int): Float {
            val f = hz.coerceAtLeast(1).toFloat()
            if (f <= ANCHORS_HZ.first()) return p.gainsDb.first()
            if (f >= ANCHORS_HZ.last()) return p.gainsDb.last()
            val i = ANCHORS_HZ.indexOfFirst { it >= f } - 1
            val t = ((ln(f) - ln(ANCHORS_HZ[i])) / (ln(ANCHORS_HZ[i + 1]) - ln(ANCHORS_HZ[i])))
            return p.gainsDb[i] + (p.gainsDb[i + 1] - p.gainsDb[i]) * t
        }
    }
}
