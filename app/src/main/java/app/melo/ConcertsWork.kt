package app.melo

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.melo.data.Concert
import java.util.concurrent.TimeUnit

/**
 * Vérification des concerts en arrière-plan (deux fois par jour, avec réseau), pour
 * prévenir quand un artiste écouté annonce une date près de chez toi.
 */
class ConcertsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as MeloApp
        if (app.prefs.ticketmasterKey.value.isBlank()) return Result.success()
        app.refreshConcerts(force = false)
        return Result.success()
    }
}

object ConcertsWork {
    private const val UNIQUE = "concerts-check"
    private const val NOTIF_ID = 4201

    /** Planifie (ou retire) la vérification selon qu'une clé Ticketmaster est enregistrée. */
    fun schedule(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) { wm.cancelUniqueWork(UNIQUE); return }
        val req = PeriodicWorkRequestBuilder<ConcertsWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(1, TimeUnit.HOURS)
            .build()
        wm.enqueueUniquePeriodicWork(UNIQUE, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Une notification pour les nouvelles dates (une seule, résumée s'il y en a plusieurs). */
    fun notify(context: Context, fresh: List<Concert>) {
        if (fresh.isEmpty()) return
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(
            context, NOTIF_ID,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_CONCERTS, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        fun line(c: Concert) = context.getString(R.string.concert_notif_line, c.myArtist ?: c.name, c.city, formatConcertDate(c.date))
        val first = fresh.first()
        val builder = NotificationCompat.Builder(context, MeloApp.CHANNEL_CONCERTS)
            .setSmallIcon(R.drawable.ic_stat_concert)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (fresh.size == 1) {
            builder.setContentTitle(context.getString(R.string.concert_notif_one_title, first.myArtist ?: first.name))
                .setContentText(listOf(first.venue, first.city, formatConcertDate(first.date)).filter { it.isNotBlank() }.joinToString(" · "))
        } else {
            val style = NotificationCompat.InboxStyle()
            fresh.take(6).forEach { style.addLine(line(it)) }
            builder.setContentTitle(context.resources.getQuantityString(R.plurals.concert_notif_many_title, fresh.size, fresh.size))
                .setContentText(line(first))
                .setStyle(style)
        }
        runCatching { NotificationManagerCompat.from(context).notify(NOTIF_ID, builder.build()) }
    }
}

/** « sam. 14 mars » (année ajoutée si ce n'est pas l'année en cours). */
fun formatConcertDate(iso: String): String = runCatching {
    val d = java.time.LocalDate.parse(iso)
    val pattern = if (d.year == java.time.LocalDate.now().year) "EEE d MMM" else "EEE d MMM yyyy"
    d.format(java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.getDefault()))
}.getOrDefault(iso)
