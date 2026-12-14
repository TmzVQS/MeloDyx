package app.melo.sync

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.melo.MainActivity
import app.melo.MeloApp
import app.melo.R

/**
 * Garde MéloDyx joignable par tes autres appareils écran éteint et appli fermée : service au premier plan
 * (petite notification discrète). Le Wi-Fi reste en économie d'énergie ; processeur et Wi-Fi ne sont gardés éveillés
 * que pendant un échange (verrous pris par [SyncManager] le temps d'une synchronisation ou d'une requête).
 */
class SyncService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, NOTIF_ID, notification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        // Pas de Wi-Fi gardé à pleine puissance en permanence : il se met en veille normalement et reste joignable ;
        // [SyncManager] ne le garde éveillé que le temps d'un échange
        return START_STICKY
    }


    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, MeloApp.CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Prêt à échanger avec tes appareils")
            .setContentText("Playlists et morceaux se synchronisent par le Wi-Fi, même écran éteint")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    companion object {
        const val NOTIF_ID = 4711

        fun update(context: Context, on: Boolean) {
            val i = Intent(context, SyncService::class.java)
            if (on) runCatching { ContextCompat.startForegroundService(context, i) } else context.stopService(i)
        }
    }
}
