package app.melo.download

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.melo.MainActivity
import app.melo.MeloApp
import app.melo.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Garde les téléchargements en vie quand l'appli passe en arrière-plan. */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Téléchargements menés en même temps (manipulé uniquement sur le thread principal). */
    private val workers = mutableListOf<Job>()
    private var notifier: Job? = null
    private var lastStartId = 0
    /** Écran éteint, Android endort le processeur et économise le Wi-Fi même pour un service au premier plan :
     *  sans ces verrous, téléchargement et conversion (M4A, MP3) n'avancent presque plus tant que l'appli est fermée. */
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    private fun holdAwake() {
        if (wakeLock?.isHeld != true) wakeLock = (getSystemService(POWER_SERVICE) as android.os.PowerManager)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MeloDyx:telechargement").apply { setReferenceCounted(false); acquire(6 * 60 * 60_000L) }
        if (wifiLock?.isHeld != true) wifiLock = runCatching {
            @Suppress("DEPRECATION")
            (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
                .createWifiLock(if (Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MeloDyx:telechargement")
                .apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
    }

    private fun releaseAwake() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }; wakeLock = null
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }; wifiLock = null
    }

    private val downloads get() = (application as MeloApp).downloads
    private val prefs get() = (application as MeloApp).prefs

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(getString(R.string.dl_notif_preparing), null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        holdAwake()
        if (notifier?.isActive != true) notifier = scope.launch {
            launch(Dispatchers.Default) { showProgress() }
            // Réglage augmenté en cours de route : on ajoute aussitôt des téléchargements
            prefs.parallelDownloads.collect { if (workers.isNotEmpty()) fillWorkers() }
        }
        fillWorkers()
        return START_NOT_STICKY
    }

    /** Complète jusqu'au nombre de téléchargements simultanés choisi dans les réglages. */
    private fun fillWorkers() {
        workers.removeAll { !it.isActive }
        repeat(prefs.parallelDownloads.value - workers.size) {
            // Dispatchers.Main (et non immediate) : le travail démarre après cette boucle
            workers += scope.launch(Dispatchers.Main) { work() }
        }
    }

    private suspend fun work() {
        while (true) {
            // Réglage baissé : les téléchargements en trop s'arrêtent après leur titre en cours
            if (workers.count { it.isActive } > prefs.parallelDownloads.value) break
            val next = downloads.claimNext() ?: break
            downloads.process(next)
        }
        // Plus rien à prendre pour ce téléchargement parallèle
        workers.remove(currentCoroutineContext()[Job])
        if (workers.any { it.isActive }) return
        // YouTube demande une pause : le service reste là (notification « reprise vers… ») et repart tout seul,
        // même appli fermée. On attend un changement d'état, sans rien faire tourner en boucle.
        if (downloads.currentBlock() == Downloads.Blocked.YOUTUBE && downloads.hasQueuedItems()) {
            val until = downloads.youtubeBlockedUntil.value
            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(until))
            notify(buildNotification(getString(R.string.dl_notif_youtube_wait, time), null, downloads.activeCount.value))
            // Fin de la pause YouTube (minuterie ou « Réessayer maintenant »), ou pause demandée par l'utilisateur
            kotlinx.coroutines.flow.combine(downloads.youtubeBlockedUntil, prefs.downloadsPaused) { u, p -> u == 0L || p }.first { it }
        }
        // Si une nouvelle demande est arrivée entre-temps, on continue.
        // (pas en pause ni en attente du Wi-Fi : sinon on relancerait sans fin des téléchargements qui ne peuvent rien prendre)
        if (downloads.hasClaimable() || !stopSelfResult(lastStartId)) {
            fillWorkers()
        } else {
            notifier?.cancel()
            releaseAwake()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private suspend fun showProgress() {
        // Au plus une mise à jour de la notification par seconde (StateFlow ne garde que le dernier état pendant l'attente)
        downloads.items.collect { items ->
            val running = items.filter { it.status == Downloads.Status.DOWNLOADING || it.status == Downloads.Status.CONVERTING }
            val current = running.firstOrNull() ?: return@collect
            val remaining = items.count { it.isActive }
            val title = if (running.size > 1) getString(R.string.dl_notif_and_more, current.track.title, running.size - 1)
                else current.track.title
            val text = if (current.status == Downloads.Status.CONVERTING) {
                getString(R.string.dl_notif_converting, title)
            } else {
                getString(R.string.dl_notif_downloading, title)
            }
            notify(buildNotification(text, current.progress, remaining))
            delay(1_000)
        }
    }

    private fun notify(n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        runCatching { NotificationManagerCompat.from(this).notify(NOTIF_ID, n) }
    }

    private fun buildNotification(text: String, progress: Float?, remaining: Int = 1): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, MeloApp.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(
                if (remaining > 1) getString(R.string.dl_notif_title_many, remaining)
                else getString(R.string.dl_notif_title)
            )
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .apply {
                if (progress == null) setProgress(0, 0, true)
                else setProgress(100, (progress * 100).toInt(), progress >= 1f)
            }
            .build()
    }

    override fun onDestroy() {
        releaseAwake()
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val NOTIF_ID = 42
    }
}
