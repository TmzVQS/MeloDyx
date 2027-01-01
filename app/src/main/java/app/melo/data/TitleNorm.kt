package app.melo.data

import java.text.Normalizer

/**
 * Titre ou artiste ramené à l'essentiel pour comparer (minuscules, sans accents, parenthèses ni ponctuation,
 * lettres de toutes les écritures). Les expressions sont compilées une seule fois et les résultats gardés :
 * une bibliothèque entière est comparée des milliers de fois pendant une synchronisation ou un import.
 */
object TitleNorm {
    private val MARKS = Regex("\\p{M}+")
    private val BRACKETS = Regex("""\s*[(\[].*?[)\]]""") // « (Remastered) », « [Official Video] »
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    private const val MAX = 12_000
    private val cache = object : LinkedHashMap<String, String>(1024, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > MAX
    }

    fun of(s: String): String {
        synchronized(cache) { cache[s] }?.let { return it }
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(MARKS, "").replace(BRACKETS, "").replace(NON_WORD, " ").trim()
        synchronized(cache) { cache[s] = n }
        return n
    }

    private val plainCache = object : LinkedHashMap<String, String>(1024, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > MAX
    }

    /** Pour chercher : comme [of], mais ce qui est entre parenthèses compte (« Harvest Dawn (Oblivion) »). */
    fun plain(s: String): String {
        synchronized(plainCache) { plainCache[s] }?.let { return it }
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD)
            .replace(MARKS, "").replace(NON_WORD, " ").trim()
        synchronized(plainCache) { plainCache[s] = n }
        return n
    }

    /** Chaque mot tapé se retrouve dans l'un des textes, dans n'importe quel ordre. */
    fun matches(query: String, vararg fields: String): Boolean {
        val words = plain(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = plain(fields.joinToString(" "))
        return words.all { hay.contains(it) }
    }
}
