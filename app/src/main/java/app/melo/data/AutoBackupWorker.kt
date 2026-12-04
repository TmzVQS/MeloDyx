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

/** Sauvegarde du jour écrite ou rafraîchie toutes les 6 h, même quand MeloDyx n'est pas ouverte. */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as MeloApp
        if (app.prefs.autoBackupDir.value == null) return Result.success()
        // La sauvegarde a besoin de la bibliothèque (téléchargements, pochettes) : on attend qu'elle soit lue
        if (withTimeoutOrNull(120_000) { app.library.loaded.first { it } } == null) return Result.retry()
        // Toutes les 6 h : sauvegarde du jour écrite ou rafraîchie (elle suit l'état de la journée)
        AutoBackup.runNow()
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
        }
    }
}
