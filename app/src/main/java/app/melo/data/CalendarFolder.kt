package app.melo.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.time.LocalDate
import java.time.temporal.IsoFields
import java.util.Locale

/**
 * Rangement des sauvegardes dans le dossier choisi, par année, mois et semaine :
 * « 2026 / 12 - Décembre / Semaine 49 (30 nov. - 6 déc.) / fichier du jour ». Les mêmes noms que l'Entrepôt
 * sur l'ordinateur ; le numéro devant le mois et la semaine garde les dossiers dans l'ordre.
 * Même si on déplace les dossiers, la date reste lisible dans le nom de chaque fichier.
 */
class CalendarFolder(private val resolver: ContentResolver, private val tree: Uri) {
    data class Backup(val name: String, val id: String, val parentId: String)

    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private data class Child(val name: String, val id: String, val dir: Boolean)

    /** Contenu d'un dossier ; null s'il n'est plus accessible. */
    private fun children(id: String): List<Child>? {
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use { c ->
            val out = ArrayList<Child>()
            while (c.moveToNext()) out += Child(c.getString(1) ?: continue, c.getString(0), c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
            out
        }
    }

    /** Le dossier est-il accessible ? */
    fun accessible(): Boolean = children(rootId) != null

    /** Toutes les sauvegardes acceptées par [accept], à la racine et dans les sous-dossiers. */
    fun backups(accept: (String) -> Boolean): List<Backup> {
        val out = ArrayList<Backup>()
        fun walk(id: String, depth: Int) {
            for (c in children(id) ?: return) {
                if (c.dir) { if (depth < 4) walk(c.id, depth + 1) } else if (accept(c.name)) out += Backup(c.name, c.id, id)
            }
        }
        walk(rootId, 0)
        return out
    }

    /** Identifiant du dossier où ranger une sauvegarde du jour [d] (créé au besoin). */
    fun dirFor(d: LocalDate): String {
        var id = rootId
        for (name in path(d)) {
            id = children(id)?.firstOrNull { it.dir && it.name == name }?.id
                ?: DocumentsContract.createDocument(resolver, uri(id), DocumentsContract.Document.MIME_TYPE_DIR, name)?.let { DocumentsContract.getDocumentId(it) }
                ?: error("impossible de créer le dossier « $name »")
        }
        return id
    }

    /**
     * Sauvegarde du jour : écrit [bytes] sous [name] dans le dossier de sa semaine (la date est lue dans le
     * nom), en remplaçant le fichier du même nom s'il existe. Range aussi les sauvegardes mal placées et ne
     * garde que les [keep] plus récentes. Renvoie l'adresse du fichier écrit.
     */
    fun saveDaily(name: String, mime: String, bytes: ByteArray, keep: Int, accept: (String) -> Boolean): Uri {
        val doc = dailyFile(name, mime, accept)
        (resolver.openOutputStream(doc, "wt") ?: error("impossible d'écrire dans ce dossier")).use { it.write(bytes) }
        afterDaily(name, keep, accept)
        return doc
    }

    /**
     * Après l'écriture de la sauvegarde du jour [name] : les autres sauvegardes du même jour sont retirées
     * (un seul fichier par jour, même quand l'heure est dans le nom), puis les [keep] plus récentes gardées.
     */
    fun afterDaily(name: String, keep: Int, accept: (String) -> Boolean) {
        val day = dateIn(name)
        if (day != null) backups(accept).filter { it.name != name && dateIn(it.name) == day }
            .forEach { runCatching { DocumentsContract.deleteDocument(resolver, uri(it.id)) } }
        prune(accept, keep)
    }

    /** Range ce qui traîne, puis renvoie le fichier [name] dans le dossier de sa semaine (créé au besoin). */
    fun dailyFile(name: String, mime: String, accept: (String) -> Boolean): Uri {
        tidy(accept)
        val dir = dirFor(dateIn(name) ?: LocalDate.now())
        return children(dir).orEmpty().firstOrNull { !it.dir && it.name == name }?.let { uri(it.id) }
            ?: DocumentsContract.createDocument(resolver, uri(dir), mime, name)
            ?: error("impossible de créer le fichier")
    }

    /** Y a-t-il déjà une sauvegarde datée de [day] ? */
    fun hasDay(day: LocalDate, accept: (String) -> Boolean): Boolean = backups(accept).any { dateIn(it.name) == day }

    /** Range les sauvegardes qui ne sont pas dans le dossier de leur semaine (à la racine, dans un autre dossier…). */
    fun tidy(accept: (String) -> Boolean) {
        for (b in backups(accept)) {
            val d = dateIn(b.name) ?: continue
            val target = dirFor(d)
            if (b.parentId != target) runCatching { DocumentsContract.moveDocument(resolver, uri(b.id), uri(b.parentId), uri(target)) }
        }
    }

    /** Ne garde que les [keep] sauvegardes les plus récentes (d'après le nom) et efface les dossiers du calendrier devenus vides. */
    fun prune(accept: (String) -> Boolean, keep: Int) {
        backups(accept).sortedByDescending { it.name }.drop(keep).forEach { runCatching { DocumentsContract.deleteDocument(resolver, uri(it.id)) } }
        fun clean(id: String): Boolean { // true si le dossier est vide après nettoyage
            val list = children(id) ?: return false
            var left = list.size
            for (c in list) if (c.dir && isCalendarName(c.name) && clean(c.id) && runCatching { DocumentsContract.deleteDocument(resolver, uri(c.id)) }.getOrDefault(false)) left--
            return left == 0
        }
        clean(rootId)
    }

    companion object {
        private val MONTHS = listOf("Janvier", "Février", "Mars", "Avril", "Mai", "Juin", "Juillet", "Août", "Septembre", "Octobre", "Novembre", "Décembre")
        private val SHORT = listOf("janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc.")

        /** « 2026 », « 12 - Décembre », « Semaine 49 (30 nov. - 6 déc.) » */
        fun path(d: LocalDate): List<String> {
            val monday = d.minusDays((d.dayOfWeek.value - 1).toLong())
            val sunday = monday.plusDays(6)
            val week = String.format(Locale.ROOT, "Semaine %02d (%d %s - %d %s)", d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), monday.dayOfMonth, SHORT[monday.monthValue - 1],
                sunday.dayOfMonth, SHORT[sunday.monthValue - 1])
            return listOf(String.format(Locale.ROOT, "%04d", d.year), String.format(Locale.ROOT, "%02d - %s", d.monthValue, MONTHS[d.monthValue - 1]), week)
        }

        /** Un des noms de dossier ci-dessus (les autres dossiers ne sont jamais effacés). */
        fun isCalendarName(n: String) = Regex("""\d{4}""").matches(n) || Regex("""\d{2} - \p{L}+""").matches(n) || n.startsWith("Semaine ")

        /** Date contenue dans le nom d'un fichier (« …2026-12-03… »). */
        fun dateIn(name: String): LocalDate? = Regex("""\d{4}-\d{2}-\d{2}""").find(name)?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    }
}
