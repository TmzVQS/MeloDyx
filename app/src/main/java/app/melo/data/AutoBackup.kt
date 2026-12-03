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
 * Les 7 dernières sont gardées ; les plus anciennes sont effacées.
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
            val tree = Uri.parse(dir)
            val resolver = app.contentResolver
            val dirDoc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
            val name = "$PREFIX$date.json"
            val children = listChildren(tree, dirDoc)
            val target = children[name] ?: DocumentsContract.createDocument(resolver, dirDoc, "application/json", name)
                ?: return@withContext false
            Backup.export(target)
            app.prefs.setLastAutoBackup(System.currentTimeMillis())
            notifyEntrepot()
            // Seulement les 7 plus récentes (le nom contient la date : l'ordre alphabétique suffit)
            listChildren(tree, dirDoc).filterKeys { it.startsWith(PREFIX) }.toSortedMap().entries.toList()
                .dropLast(KEEP).forEach { (_, uri) -> runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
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

    private fun listChildren(tree: Uri, dirDoc: Uri): Map<String, Uri> {
        val out = HashMap<String, Uri>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dirDoc))
        app.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null)?.use { c ->
            while (c.moveToNext()) out[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        return out
    }
}
