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
 * Rangée par année / mois / semaine. Les 7 dernières sont gardées ; les plus anciennes sont effacées.
 * Faite à l'ouverture de l'appli et par [AutoBackupWorker] même si elle reste fermée.
 */
object AutoBackup {

    private const val PREFIX = "MeloDyx-auto-"
    private const val INTERVAL_MS = 20L * 3600 * 1000 // « tous les jours » sans glisser d'heure en heure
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

    /** Sauvegarde si la dernière a plus d'un jour (à l'ouverture de l'appli et chaque jour en arrière-plan). */
    suspend fun runIfDue() {
        if (app.prefs.autoBackupDir.value == null) return
        if (System.currentTimeMillis() - app.prefs.lastAutoBackup.value < INTERVAL_MS) return
        runNow()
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
            folder.tidy(auto)
            val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
            val name = "$PREFIX$date.json"
            val target = folder.backups(auto).firstOrNull { it.name == name }
                ?.let { DocumentsContract.buildDocumentUriUsingTree(Uri.parse(dir), it.id) }
                ?: DocumentsContract.createDocument(app.contentResolver,
                    DocumentsContract.buildDocumentUriUsingTree(Uri.parse(dir), folder.dirFor(java.time.LocalDate.now())), "application/json", name)
                ?: return@withContext false
            Backup.export(target)
            app.prefs.setLastAutoBackup(System.currentTimeMillis())
            notifyEntrepot()
            // Seulement les 7 plus récentes (le nom contient la date)
            folder.prune(auto, KEEP)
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
