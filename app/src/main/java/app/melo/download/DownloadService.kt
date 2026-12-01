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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Garde les téléchargements en vie quand l'appli passe en arrière-plan. */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Téléchargements menés en même temps (manipulé uniquement sur le thread principal). */
    private val workers = mutableListOf<Job>()
    private var notifier: Job? = null
    private var lastStartId = 0

    private val downloads get() = (application as MeloApp).downloads

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(getString(R.string.dl_notif_preparing), null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (notifier?.isActive != true) notifier = scope.launch { showProgress() }
        fillWorkers()
        return START_NOT_STICKY
    }

    /** Complète jusqu'à [PARALLEL] téléchargements simultanés. */
    private fun fillWorkers() {
        workers.removeAll { !it.isActive }
        repeat(PARALLEL - workers.size) {
            // Dispatchers.Main (et non immediate) : le travail démarre après cette boucle
            workers += scope.launch(Dispatchers.Main) { work() }
        }
    }

    private suspend fun work() {
        while (true) {
            val next = downloads.claimNext() ?: break
            downloads.process(next)
        }
        // Plus rien à prendre pour ce téléchargement parallèle
        workers.remove(currentCoroutineContext()[Job])
        if (workers.any { it.isActive }) return
        // Si une nouvelle demande est arrivée entre-temps, on continue.
        if (downloads.hasQueued() || !stopSelfResult(lastStartId)) {
            fillWorkers()
        } else {
            notifier?.cancel()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private suspend fun showProgress() {
        downloads.items.collectLatest { items ->
            val running = items.filter { it.status == Downloads.Status.DOWNLOADING || it.status == Downloads.Status.CONVERTING }
            val current = running.firstOrNull() ?: return@collectLatest
            val remaining = items.count { it.isActive }
            val title = if (running.size > 1) getString(R.string.dl_notif_and_more, current.track.title, running.size - 1)
                else current.track.title
            val text = if (current.status == Downloads.Status.CONVERTING) {
                getString(R.string.dl_notif_converting, title)
            } else {
                getString(R.string.dl_notif_downloading, title)
            }
            notify(buildNotification(text, current.progress, remaining))
        }
    }

    private fun notify(n: Notification) {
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
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val NOTIF_ID = 42
        /** 3 à la fois : bien plus rapide, sans trop solliciter YouTube (risque de blocage « robot »). */
        const val PARALLEL = 3
    }
}
