package app.melo.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Quand refaire la sauvegarde automatique : vérifié toutes les 6 heures (et vers 23 h 50), sans rien
 * écrire si les données n'ont pas bougé. La « signature » est la date de la dernière modification des
 * fichiers de données de l'appli (liste [DATA]) : la lire ne coûte presque rien.
 */
object Freshness {
    private fun mark(context: Context) = File(context.noBackupFilesDir, "derniere-sauvegarde.txt")

    /**
     * Fichiers qui contiennent les données sauvegardées (pas les caches ni l'état de lecture, que l'appli
     * réécrit d'elle-même et qui feraient refaire une sauvegarde pour rien).
     */
    private val DATA = listOf("files/history.json", "files/listens.tsv", "files/playlists.json", "files/track_edits.json")

    /** Dernière modification des données de l'appli. */
    fun signature(context: Context): Long {
        val data = File(context.applicationInfo.dataDir)
        return DATA.maxOfOrNull { File(data, it).lastModified() } ?: 0L
    }

    /** Les données ont-elles changé depuis la dernière sauvegarde ? */
    fun changed(context: Context): Boolean = mark(context).let { !it.exists() || it.readText().trim().toLongOrNull() != signature(context) }

    /** À appeler juste après une sauvegarde réussie (et après avoir noté sa date dans les réglages). */
    fun saved(context: Context) = runCatching { mark(context).writeText(signature(context).toString()) }

    private fun prefs(context: Context) = context.getSharedPreferences("sauvegarde-soir", Context.MODE_PRIVATE)

    /** Dernière vérification vers 23 h 50 : option des réglages, désactivée par défaut (les 6 h suffisent). */
    fun eveningEnabled(context: Context): Boolean = prefs(context).getBoolean("actif", false)

    fun setEvening(context: Context, on: Boolean, receiver: Class<out BroadcastReceiver>) {
        prefs(context).edit().putBoolean("actif", on).apply()
        armEvening(context, receiver)
    }

    /** Réveil du soir (vers 23 h 50) : ce qui a changé dans la soirée part dans la sauvegarde du bon jour. */
    fun armEvening(context: Context, receiver: Class<out BroadcastReceiver>) {
        val pi = PendingIntent.getBroadcast(context, 2350, Intent(context, receiver), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (!eveningEnabled(context)) { runCatching { alarms.cancel(pi) }; return }
        val now = LocalDateTime.now()
        var at = LocalDate.now().atTime(23, 50)
        if (!at.isAfter(now)) at = at.plusDays(1)
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // Sans permission spéciale : Android peut le décaler de quelques minutes en veille profonde
        runCatching { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi) }
    }
}
