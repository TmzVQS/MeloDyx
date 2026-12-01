package app.melo.download

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.melo.MainActivity
import app.melo.MeloApp
import app.melo.R
import app.melo.data.PlaylistImport
import app.melo.data.SongRef
import app.melo.ui.DownloadedIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Imports qui continuent en arrière-plan : chaque titre lu (Apple Music…) est
 * retrouvé sur YouTube Music, la playlist est enregistrée, puis les titres
 * manquants partent en téléchargement. Une notification suit l'avancement.
 */
object ImportQueue {

    data class Request(
        val name: String,
        val sourceKey: String,
        val songs: List<SongRef>,
        /** Dossier où ranger la playlist (null = racine). */
        val folder: String?,
        val download: Boolean,
    )

    sealed interface State {
        data object Idle : State
        data class Running(val name: String, val index: Int, val count: Int, val done: Int, val total: Int) : State
        data class Finished(val playlists: Int, val tracks: Int, val notFound: List<String>, val downloading: Int) : State
    }

    private val queue = ArrayDeque<Request>()

    /** Travaux en cours ailleurs (recherche d'un lien, synchro…) qui ont besoin de rester actifs en arrière-plan. */
    private val holders = java.util.concurrent.atomic.AtomicInteger(0)
    internal val held: Boolean get() = holders.get() > 0
    private val _holdLabel = MutableStateFlow<String?>(null)
    internal val holdLabel: StateFlow<String?> = _holdLabel.asStateFlow()

    /**
     * Exécute [block] en gardant l'appli active même en arrière-plan (sinon Android la
     * met en pause au bout de quelques secondes et les recherches échouent).
     */
    suspend fun <T> keepAlive(context: Context, label: String, block: suspend () -> T): T {
        holders.incrementAndGet()
        _holdLabel.value = label
        runCatching { ContextCompat.startForegroundService(context, Intent(context, ImportService::class.java)) }
        try {
            return block()
        } finally {
            if (holders.decrementAndGet() == 0) _holdLabel.value = null
        }
    }
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    // Bilan de la série en cours (plusieurs demandes peuvent s'enchaîner)
    private var batchCount = 0
    private var batchIndex = 0
    private var batchPlaylists = 0
    private var batchTracks = 0
    private var batchDownloading = 0
    private val batchNotFound = mutableListOf<String>()

    @Synchronized
    fun enqueue(context: Context, requests: List<Request>) {
        if (requests.isEmpty()) return
        if (_state.value !is State.Running) resetBatch()
        queue.addAll(requests)
        batchCount += requests.size
        save(context)
        runCatching { ContextCompat.startForegroundService(context, Intent(context, ImportService::class.java)) }
    }

    // ---------------------------------------------------------------- File gardée (mise à jour, appli fermée)

    private fun file(context: Context) = java.io.File(context.filesDir, "import_queue.json")

    /** Recharge les imports pas encore terminés (après une mise à jour ou une fermeture par Android). */
    @Synchronized
    fun restore(context: Context) {
        if (queue.isNotEmpty()) return
        val restored = runCatching {
            val arr = org.json.JSONArray(file(context).readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val songs = o.optJSONArray("songs") ?: return@mapNotNull null
                Request(
                    name = o.optString("name"),
                    sourceKey = o.optString("source"),
                    songs = (0 until songs.length()).mapNotNull { j ->
                        songs.optJSONObject(j)?.let { SongRef(it.optString("t"), it.optString("a")) }
                    },
                    folder = o.optString("folder").ifBlank { null },
                    download = o.optBoolean("download"),
                )
            }
        }.getOrDefault(emptyList())
        queue.addAll(restored)
        batchCount = restored.size
    }

    /** Il reste des imports à faire : on relance le service. */
    fun resume(context: Context) {
        if (hasPending()) runCatching { ContextCompat.startForegroundService(context, Intent(context, ImportService::class.java)) }
    }

    @Synchronized
    fun hasPending(): Boolean = queue.isNotEmpty()

    @Synchronized
    private fun save(context: Context) {
        val arr = org.json.JSONArray()
        queue.forEach { r ->
            arr.put(org.json.JSONObject().apply {
                put("name", r.name); put("source", r.sourceKey); put("folder", r.folder ?: ""); put("download", r.download)
                put("songs", org.json.JSONArray().apply { r.songs.forEach { put(org.json.JSONObject().put("t", it.title).put("a", it.artist)) } })
            })
        }
        runCatching {
            val f = file(context)
            val tmp = java.io.File(f.parentFile, "import_queue.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /** Ferme le résumé affiché dans l'appli. */
    fun dismiss() { if (_state.value is State.Finished) _state.value = State.Idle }

    /** Prochain import (il reste dans la file tant qu'il n'est pas terminé, pour survivre à une coupure). */
    @Synchronized
    internal fun next(): Request? = queue.firstOrNull()

    @Synchronized
    internal fun done(context: Context, r: Request) {
        queue.remove(r)
        save(context)
    }

    private fun resetBatch() {
        batchCount = 0; batchIndex = 0; batchPlaylists = 0; batchTracks = 0; batchDownloading = 0
        batchNotFound.clear()
    }

    /** Traite une demande (appelé par le service). */
    internal suspend fun process(app: MeloApp, r: Request) {
        batchIndex++
        _state.value = State.Running(r.name, batchIndex, batchCount, 0, r.songs.size)
        val matches = PlaylistImport.match(r.songs) { done ->
            _state.update { s -> if (s is State.Running) s.copy(done = done) else s }
        }
        val tracks = matches.mapNotNull { it.track }.distinctBy { it.id }
        batchNotFound += matches.filter { it.track == null }
            .map { m -> listOf(m.ref.artist, m.ref.title).filter { it.isNotBlank() }.joinToString(" - ") }
        // Gardés dans « Titres introuvables », pour les chercher soi-même plus tard
        app.notFound.record(r.sourceKey, r.name, matches.filter { it.track == null }.map { it.ref },
            matches.filter { it.track != null }.map { it.ref })
        if (tracks.isEmpty()) return
        val saved = app.playlists.saveImported(r.name, r.sourceKey, tracks, autoDownload = r.download)
        if (r.folder != null && saved.folder == null) app.playlists.setFolder(saved.id, r.folder)
        batchPlaylists++
        batchTracks += tracks.size
        if (r.download) {
            val index = DownloadedIndex(app.downloads.downloadedIds.value, DownloadedIndex.keysOf(app.library.tracks.value))
            val missing = tracks.filterNot(index::contains)
            batchDownloading += missing.size
            app.downloads.enqueueAll(missing)
        }
    }

    internal fun finish() {
        _state.value = State.Finished(batchPlaylists, batchTracks, batchNotFound.distinct(), batchDownloading)
    }
}

/** Garde l'import en vie quand l'appli passe en arrière-plan. */
class ImportService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ServiceCompat.startForeground(
            this, NOTIF_ID, progressNotification(getString(R.string.import_notif_preparing), null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (worker?.isActive != true) worker = scope.launch { run() }
        return START_NOT_STICKY
    }

    private suspend fun run() {
        val app = application as MeloApp
        val notifier = scope.launch {
            ImportQueue.state.collect { s ->
                if (s is ImportQueue.State.Running) {
                    notify(NOTIF_ID, progressNotification(
                        getString(R.string.import_notif_progress, s.name, s.done, s.total),
                        if (s.total > 0) s.done.toFloat() / s.total else null,
                        getString(R.string.import_notif_title, s.index, s.count),
                    ))
                }
            }
        }
        val holdNotifier = scope.launch {
            ImportQueue.holdLabel.collect { label ->
                if (label != null && ImportQueue.state.value !is ImportQueue.State.Running) notify(NOTIF_ID, progressNotification(label, null))
            }
        }
        var processed = 0
        while (true) {
            val next = ImportQueue.next()
            if (next == null) {
                // Une recherche (lien, synchro…) est encore en cours : on reste actif
                if (ImportQueue.held) { kotlinx.coroutines.delay(500); continue }
                if (stopSelfResult(lastStartId)) break else continue
            }
            runCatching { ImportQueue.process(app, next) }
            ImportQueue.done(this, next)
            processed++
        }
        notifier.cancel()
        holdNotifier.cancel()
        if (processed == 0) { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); return }
        ImportQueue.finish()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (ImportQueue.state.value as? ImportQueue.State.Finished)?.let { f ->
            val text = buildString {
                append(resources.getQuantityString(R.plurals.apple_done_playlists, f.playlists, f.playlists))
                append(" · ").append(resources.getQuantityString(R.plurals.n_titles, f.tracks, f.tracks))
                if (f.notFound.isNotEmpty()) append(" · ").append(resources.getQuantityString(R.plurals.missing_card_title, f.notFound.size, f.notFound.size))
                if (f.downloading > 0) append(" · ").append(resources.getQuantityString(R.plurals.apple_done_downloading, f.downloading, f.downloading))
            }
            notify(DONE_ID, NotificationCompat.Builder(this, MeloApp.CHANNEL_DOWNLOADS)
                .setSmallIcon(R.drawable.ic_stat_download)
                .setContentTitle(getString(R.string.import_notif_done))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build())
        }
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 3,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_OPEN_PLAYLISTS, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notify(id: Int, n: Notification) {
        runCatching { NotificationManagerCompat.from(this).notify(id, n) }
    }

    private fun progressNotification(text: String, progress: Float?, title: String = getString(R.string.import_notif_title_simple)): Notification =
        NotificationCompat.Builder(this, MeloApp.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .apply {
                if (progress == null) setProgress(0, 0, true) else setProgress(100, (progress * 100).toInt(), false)
            }
            .build()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val NOTIF_ID = 43
        const val DONE_ID = 44
    }
}
