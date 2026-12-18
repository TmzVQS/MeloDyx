package app.melo

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit

/**
 * Notifications de problème (canal « Problèmes ») : YouTube bloque les téléchargements de ce téléphone ou de
 * l'ordinateur jumelé… Une seule notification par problème, retirée quand c'est réglé.
 */
object Alerts {
    private const val PREFS = "alertes"

    /** [version] distingue deux fois le même problème (début du blocage…) : déjà notifié = rien. */
    fun problem(context: Context, id: String, version: String, title: String, body: String) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (sp.getString(id, null) == version) return
        sp.edit { putString(id, version) }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, id.hashCode(),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, MeloApp.CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, 1, n) }
    }

    fun resolved(context: Context, id: String) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!sp.contains(id)) return
        sp.edit { remove(id) }
        NotificationManagerCompat.from(context).cancel(id, 1)
    }
}
