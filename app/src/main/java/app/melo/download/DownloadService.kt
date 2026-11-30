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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Garde les téléchargements en vie quand l'appli passe en arrière-plan. */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var lastStartId = 0

    private val downloads get() = (application as MeloApp).downloads

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(getString(R.string.dl_notif_preparing), null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (worker?.isActive != true) worker = scope.launch { runQueue() }
        return START_NOT_STICKY
    }

    private suspend fun runQueue() {
        val notifier = scope.launch {
            downloads.items.collectLatest { items ->
                val current = items.firstOrNull { it.status == Downloads.Status.DOWNLOADING || it.status == Downloads.Status.CONVERTING }
                    ?: return@collectLatest
                val remaining = items.count { it.isActive }
                val text = if (current.status == Downloads.Status.CONVERTING) {
                    getString(R.string.dl_notif_converting, current.track.title)
                } else {
                    getString(R.string.dl_notif_downloading, current.track.title)
                }
                notify(buildNotification(text, current.progress, remaining))
            }
        }
        while (true) {
            val next = downloads.nextQueued()
            if (next == null) {
                // Si une nouvelle demande est arrivée entre-temps, on continue.
                if (stopSelfResult(lastStartId)) break else continue
            }
            downloads.process(next)
        }
        notifier.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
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
    }
}
