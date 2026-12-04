package app.melo.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.melo.MeloApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Sauvegarde du jour vérifiée toutes les 6 heures et vers 23 h 50, même quand MeloDyx n'est pas ouverte :
 * écrite si elle manque, réécrite si les données ont changé (sinon rien n'est écrit).
 */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as MeloApp
        if (app.prefs.autoBackupDir.value == null) return Result.success()
        // La sauvegarde a besoin de la bibliothèque (téléchargements, pochettes) : on attend qu'elle soit lue
        if (withTimeoutOrNull(120_000) { app.library.loaded.first { it } } == null) return Result.retry()
        Freshness.armEvening(applicationContext, EveningReceiver::class.java)
        // Toutes les heures et vers 23 h 50 : écrite si elle manque, réécrite si les données ont changé
        AutoBackup.runIfDue()
        return Result.success()
    }

    companion object {
        private const val UNIQUE = "auto-backup"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) { wm.cancelUniqueWork(UNIQUE); return }
            val req = PeriodicWorkRequestBuilder<AutoBackupWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(UNIQUE, ExistingPeriodicWorkPolicy.UPDATE, req)
            Freshness.armEvening(context, EveningReceiver::class.java)
        }

        /** Vérification tout de suite (réveil du soir). */
        fun now(context: Context) {
            val req = androidx.work.OneTimeWorkRequestBuilder<AutoBackupWorker>()
            if (android.os.Build.VERSION.SDK_INT >= 31) req.setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            WorkManager.getInstance(context).enqueueUniqueWork("$UNIQUE-soir", androidx.work.ExistingWorkPolicy.REPLACE, req.build())
        }
    }
}

/** Réveil vers 23 h 50 : dernière vérification de la journée. */
class EveningReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) = AutoBackupWorker.now(context)
}
