package app.melo.download

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Moteur de conversion : yt-dlp (+ Python, FFmpeg et QuickJS) embarqué via
 * youtubedl-android. Il tourne entièrement sur le téléphone.
 */
object Engine {

    sealed interface State {
        data object Initializing : State
        data class Ready(val version: String?) : State
        data class Failed(val message: String) : State
    }

    sealed interface UpdateResult {
        data object UpToDate : UpdateResult
        data class Updated(val version: String?) : UpdateResult
        data class Error(val message: String) : UpdateResult
    }

    private val _state = MutableStateFlow<State>(State.Initializing)
    val state: StateFlow<State> = _state.asStateFlow()

    private val ready = CompletableDeferred<Unit>()
    private val updateLock = Mutex()

    /** Décompresse les binaires au premier lancement (quelques secondes). */
    suspend fun init(context: Context) = withContext(Dispatchers.IO) {
        try {
            YoutubeDL.init(context)
            FFmpeg.init(context)
            _state.value = State.Ready(YoutubeDL.versionName(context))
            ready.complete(Unit)
        } catch (t: Throwable) {
            _state.value = State.Failed(t.message ?: t.javaClass.simpleName)
            ready.completeExceptionally(t)
        }
    }

    suspend fun awaitReady() = ready.await()

    /**
     * Lance le FFmpeg embarqué, en priorité basse (arrière-plan). Renvoie sa sortie, ou null s'il échoue ou
     * dépasse [timeoutSec] (il est alors arrêté). Appel bloquant.
     */
    fun ffmpeg(context: Context, args: List<String>, timeoutSec: Long): String? {
        val log = File.createTempFile("ffmpeg", ".log", context.cacheDir)
        var proc: Process? = null
        // Le programme lancé hérite de la priorité du fil qui le lance
        val before = runCatching { android.os.Process.getThreadPriority(android.os.Process.myTid()) }.getOrDefault(0)
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        return try {
            val pb = ProcessBuilder(listOf(File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so").absolutePath, "-nostdin") + args)
                .redirectErrorStream(true).redirectOutput(log)
            listOf(context.noBackupFilesDir, context.filesDir).map { File(it, "youtubedl-android/packages") }.firstOrNull { it.isDirectory }?.let { base ->
                pb.environment()["LD_LIBRARY_PATH"] = listOf("python", "ffmpeg", "aria2c").joinToString(":") { File(base, "$it/usr/lib").absolutePath }
            }
            proc = pb.start()
            if (proc.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS) && proc.exitValue() == 0) log.readText() else null
        } catch (t: java.io.IOException) {
            null
        } finally {
            runCatching { proc?.destroyForcibly() }
            log.delete()
            runCatching { android.os.Process.setThreadPriority(before) }
        }
    }

    @Volatile private var lastRefresh = 0L

    /**
     * Après un échec typique d'un yt-dlp dépassé : mise à jour immédiate. Vrai s'il vaut la peine de réessayer
     * (nouvelle version installée, maintenant ou il y a moins d'un quart d'heure par un autre téléchargement).
     */
    suspend fun refreshAfterFailure(context: Context): Boolean {
        if (System.currentTimeMillis() - lastRefresh < 15 * 60_000L) return true
        val r = update(context)
        if (r is UpdateResult.Updated) { lastRefresh = System.currentTimeMillis(); return true }
        return false
    }

    /** Échec qui disparaît d'habitude avec la dernière version de yt-dlp. */
    fun looksOutdated(e: Throwable): Boolean {
        val m = (e.message ?: "").lowercase()
        return listOf("requested format is not available", "signature", "sig function", "n challenge", "nsig",
            "unable to extract", "older than 90 days", "http error 403", "please report this issue").any { it in m }
    }

    /** Met yt-dlp à jour (seule requête vers GitHub, uniquement à ce moment-là). */
    suspend fun update(context: Context): UpdateResult = withContext(Dispatchers.IO) {
        updateLock.withLock {
            try {
                awaitReady()
                val status = YoutubeDL.updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
                val version = YoutubeDL.versionName(context)
                _state.value = State.Ready(version)
                if (status == YoutubeDL.UpdateStatus.DONE) UpdateResult.Updated(version) else UpdateResult.UpToDate
            } catch (t: Throwable) {
                UpdateResult.Error(t.message ?: t.javaClass.simpleName)
            }
        }
    }
}
