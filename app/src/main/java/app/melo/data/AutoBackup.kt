package app.melo.data

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import app.melo.MeloApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Sauvegarde automatique, une fois par jour, dans un dossier choisi par
 * l'utilisateur (sur le téléphone, une carte SD ou un service de stockage).
 * Rangée par année / mois / semaine, une par jour ; les 7 dernières sont gardées.
 * Faite à l'ouverture de l'appli et par [AutoBackupWorker] même si elle reste fermée.
 */
object AutoBackup {

    private const val PREFIX = "MeloDyx-auto-"
    private const val KEEP = 7
    private val lock = Mutex()
    private val app get() = MeloApp.instance

    /** Active la sauvegarde dans ce dossier (autorisation gardée) et en fait une tout de suite. */
    suspend fun enable(tree: Uri): Boolean {
        runCatching {
            app.contentResolver.takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        app.prefs.setAutoBackupDir(tree.toString())
        AutoBackupWorker.schedule(app, true)
        return runNow()
    }

    fun disable() {
        AutoBackupWorker.schedule(app, false)
        app.prefs.autoBackupDir.value?.let { dir ->
            runCatching {
                app.contentResolver.releasePersistableUriPermission(Uri.parse(dir),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
        app.prefs.setAutoBackupDir(null)
    }

    /**
     * Sauvegarde du jour si elle manque (à l'ouverture de l'appli et toutes les 6 h en arrière-plan) :
     * une par jour, datée, même si rien n'a changé. Avant, la règle « plus de 20 h depuis la dernière »
     * pouvait sauter un jour (sauvegarde la veille au soir, appli ouverte le lendemain midi).
     */
    suspend fun runIfDue() = withContext(Dispatchers.IO) {
        val dir = app.prefs.autoBackupDir.value ?: return@withContext
        val today = java.time.LocalDate.now()
        val done = runCatching { CalendarFolder(app.contentResolver, Uri.parse(dir)).hasDay(today) { it.startsWith(PREFIX) && it.endsWith(".json") } }.getOrDefault(false)
        // Pas encore faite aujourd'hui, ou données changées depuis la dernière : maintenant
        if (!done || Freshness.changed(app)) runNow()
    }

    /** Écrit une sauvegarde datée dans le dossier choisi. */
    suspend fun runNow(): Boolean = withContext(Dispatchers.IO) {
        val dir = app.prefs.autoBackupDir.value ?: return@withContext false
        // Déjà en cours : pas de seconde sauvegarde en parallèle
        if (!lock.tryLock()) return@withContext false
        try {
            // Rangée par année / mois / semaine (comme l'Entrepôt sur l'ordinateur)
            val folder = CalendarFolder(app.contentResolver, Uri.parse(dir))
            val auto = { n: String -> n.startsWith(PREFIX) && n.endsWith(".json") }
            val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
            val name = "$PREFIX$date.json"
            val target = folder.dailyFile(name, "application/json", auto)
            Backup.export(target)
            folder.afterDaily(name, KEEP, auto)
            app.prefs.setLastAutoBackup(System.currentTimeMillis())
            Freshness.saved(app)
            notifyEntrepot()
            true
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            false
        } finally {
            lock.unlock()
        }
    }

    /**
     * Prévient l'appli Entrepôt MacDroid (si elle est installée) qu'une nouvelle sauvegarde
     * est prête, pour qu'elle l'envoie tout de suite à l'ordinateur. Sans elle : rien ne se passe.
     */
    private fun notifyEntrepot() {
        runCatching { app.sendBroadcast(Intent("app.entrepot.SAUVEGARDE_PRETE").setPackage("app.entrepot")) }
    }
}
