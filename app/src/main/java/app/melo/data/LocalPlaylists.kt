package app.melo.data

import android.content.Context
import app.melo.net.Endpoints
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Un titre d'une playlist.
 *
 * [id] est l'identifiant YouTube quand il est connu ; sinon « local:<id MediaStore> »
 * pour un fichier présent sur le téléphone dont l'origine est inconnue.
 */
data class PlaylistEntry(
    val id: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    /** Date d'ajout à la playlist (0 = inconnue) : sert à fusionner avec les autres appareils. */
    val addedAt: Long = 0L,
) {
    val isLocalOnly: Boolean get() = id.startsWith(LOCAL_PREFIX)
    val localMediaId: Long? get() = if (isLocalOnly) id.removePrefix(LOCAL_PREFIX).toLongOrNull() else null

    /** Version téléchargeable (null si le titre n'a pas de lien YouTube). */
    fun toTrack(): Track? = if (isLocalOnly) null else Track(id, Endpoints.watch(id), title, artist, durationSec, thumbnailUrl)

    companion object {
        const val LOCAL_PREFIX = "local:"
        fun of(t: Track) = PlaylistEntry(t.id, t.title, t.artist, t.durationSec, t.thumbnailUrl)
        fun of(t: LocalTrack, youtubeId: String?) =
            PlaylistEntry(youtubeId ?: "$LOCAL_PREFIX${t.id}", t.title, t.artist, t.durationMs / 1000, null)
    }
}

/** Ordre des titres d'une playlist intelligente. */
enum class SmartSort { ADDED, MOST_PLAYED, RECENTLY_PLAYED, TITLE, ARTIST, YEAR }

/**
 * Règles d'une playlist intelligente : elle se remplit toute seule avec les morceaux
 * du téléphone qui les respectent toutes (champ vide = pas de condition).
 */
data class SmartRules(
    val artist: String = "",
    val album: String = "",
    val title: String = "",
    val favoritesOnly: Boolean = false,
    /** Écoutés au moins N fois (0 = indifférent). */
    val minPlays: Int = 0,
    /** Ajoutés dans les N derniers jours (0 = indifférent). */
    val addedWithinDays: Int = 0,
    /** Pas écoutés depuis N jours, ou jamais (0 = indifférent). */
    val notPlayedForDays: Int = 0,
    val yearFrom: Int = 0,
    val yearTo: Int = 0,
    /** Format du fichier (null = tous). */
    val format: AudioFormat? = null,
    val sort: SmartSort = SmartSort.ADDED,
    /** Nombre maximum de titres (0 = sans limite). */
    val limit: Int = 0,
)

data class LocalPlaylist(
    val id: String,
    val name: String,
    /** D'où vient la playlist (lien Apple Music, playlist YouTube…) : sert à la resynchroniser. */
    val sourceKey: String?,
    val entries: List<PlaylistEntry>,
    val updatedAt: Long,
    /** Titres retirés à la main : une resynchronisation ne les remet pas. */
    val removed: Set<String> = emptySet(),
    /** Titres retirés à la main, gardés pour pouvoir les remettre. */
    val removedEntries: List<PlaylistEntry> = emptyList(),
    /** Date de mise à la corbeille (0 = playlist active). */
    val deletedAt: Long = 0L,
    /** Dossier où la playlist est rangée (null = à la racine). */
    val folder: String? = null,
    /** Règles d'une playlist intelligente (null = playlist classique). */
    val smart: SmartRules? = null,
    /** Reprendre automatiquement les nouveaux titres de la source. */
    val autoSync: Boolean = false,
    /** Télécharger automatiquement les titres qui manquent. */
    val autoDownload: Boolean = false,
    /** Dernière synchronisation réussie (0 = jamais). */
    val lastSync: Long = 0L,
    /** Date de retrait de chaque titre retiré (fusion avec les autres appareils, cf. docs/SYNCHRO.md). */
    val removedAt: Map<String, Long> = emptyMap(),
    /** Version de la pochette choisie sur un autre appareil (gardée telle quelle). */
    val coverVersion: Long = 0L,
) {
    val isFavorites: Boolean get() = id == LocalPlaylists.FAVORITES_ID
    val isSmart: Boolean get() = smart != null

    /** La source peut être relue (playlist YouTube, lien de playlist, Apple Music). */
    val canSync: Boolean get() = sourceKey != null && !sourceKey.startsWith(TEXT_SOURCE_PREFIX) &&
        // Bibliothèque Apple Music : il faut se reconnecter (Playlists › Apple Music) pour la relire
        !sourceKey.startsWith(AppleLibrary.SOURCE_PREFIX) &&
        // Playlist ListenBrainz : un instantané (la suivante aura un autre identifiant)
        !sourceKey.startsWith(LB_SOURCE_PREFIX)

    companion object {
        const val TEXT_SOURCE_PREFIX = "text:"
        const val LB_SOURCE_PREFIX = "lb:"
    }
}

/**
 * Playlists de la bibliothèque, stockées dans les fichiers privés de l'appli.
 * Elles ne contiennent que des références : un morceau n'existe qu'une fois sur
 * le téléphone, même s'il apparaît dans plusieurs playlists. Retirer un titre
 * d'une playlist ne supprime jamais le fichier.
 */
class LocalPlaylists(context: Context, private val favoritesName: String) {

    private val file = File(context.filesDir, "playlists.json")
    private val tombFile = File(context.filesDir, "playlists-effacees.json")

    /** Playlists effacées pour de bon (identifiant → date) : une synchronisation ne les ramène pas. */
    @Volatile var tombstones: Map<String, Long> = runCatching {
        val o = JSONObject(tombFile.readText()); o.keys().asSequence().associateWith { o.getLong(it) }
    }.getOrDefault(emptyMap())
        private set

    private val loaded = load()
    private val _all = MutableStateFlow(withFavorites(loaded.filter { it.deletedAt == 0L }))

    /** Corbeille : playlists supprimées depuis moins de [TRASH_DAYS] jours. */
    private val _trash = MutableStateFlow(
        loaded.filter { it.deletedAt > 0L && System.currentTimeMillis() - it.deletedAt < TRASH_DAYS * 24L * 3600 * 1000 }
            .sortedByDescending { it.deletedAt }
    )
    val trash: StateFlow<List<LocalPlaylist>> = _trash.asStateFlow()
    /** Favoris toujours en tête, puis les autres par date de modification. */
    val all: StateFlow<List<LocalPlaylist>> = _all.asStateFlow()

    // ---------------------------------------------------------------- Création / import

    @Synchronized
    fun create(name: String, entries: List<PlaylistEntry> = emptyList()): LocalPlaylist {
        val p = LocalPlaylist(UUID.randomUUID().toString(), name.trim().ifBlank { "Playlist" }, null,
            entries.distinctBy { it.id }, System.currentTimeMillis())
        commit(listOf(p) + _all.value)
        return p
    }

    /**
     * Enregistre une collection importée. Si elle existe déjà (même source), on garde
     * l'ordre et les modifications de l'utilisateur : les nouveaux titres de la source
     * sont ajoutés à la fin, ceux qu'il a retirés ne reviennent pas.
     */
    @Synchronized
    fun saveImported(name: String, sourceKey: String?, tracks: List<Track>, autoDownload: Boolean? = null): LocalPlaylist =
        saveImportedCounting(name, sourceKey, tracks, autoDownload).first

    /** Comme [saveImported], et renvoie aussi le nombre de titres réellement ajoutés. */
    @Synchronized
    fun saveImportedCounting(name: String, sourceKey: String?, tracks: List<Track>, autoDownload: Boolean? = null): Pair<LocalPlaylist, Int> {
        val stamp = System.currentTimeMillis()
        val incoming = tracks.distinctBy { it.id }.map { PlaylistEntry.of(it).copy(addedAt = stamp) }
        val existing = sourceKey?.let { key -> _all.value.firstOrNull { it.sourceKey == key } }
        val now = System.currentTimeMillis()
        var addedCount: Int
        val playlist = if (existing == null) {
            addedCount = incoming.size
            val p = LocalPlaylist(UUID.randomUUID().toString(), name.ifBlank { "Playlist" }, sourceKey, incoming, now,
                autoDownload = autoDownload ?: false, lastSync = now)
            // Une source relisible reste synchronisée, comme une playlist ajoutée sur Apple Music
            p.copy(autoSync = p.canSync)
        } else {
            val known = existing.entries.mapTo(HashSet()) { it.id }
            val added = incoming.filter { it.id !in known && it.id !in existing.removed }
            addedCount = added.size
            existing.copy(
                entries = existing.entries + added,
                updatedAt = if (added.isEmpty()) existing.updatedAt else now,
                lastSync = now,
                autoDownload = autoDownload ?: existing.autoDownload,
            )
        }
        commit(listOf(playlist) + _all.value.filter { it.id != playlist.id })
        return playlist to addedCount
    }

    /** Playlist intelligente (règles), sans titres stockés. */
    @Synchronized
    fun createSmart(name: String, rules: SmartRules): LocalPlaylist {
        val p = LocalPlaylist(UUID.randomUUID().toString(), name.trim().ifBlank { "Playlist" }, null, emptyList(),
            System.currentTimeMillis(), smart = rules)
        commit(listOf(p) + _all.value)
        return p
    }

    @Synchronized
    fun updateSmart(id: String, rules: SmartRules) = update(id) { if (it.isSmart) it.copy(smart = rules) else it }

    /** Range une playlist dans un dossier (null = la sortir du dossier). */
    @Synchronized
    fun setFolder(id: String, folder: String?) {
        if (id == FAVORITES_ID) return
        val f = folder?.trim()?.ifBlank { null }
        val list = _all.value
        // Pas de changement de date : le classement ne doit pas sauter
        commit(list.map { if (it.id == id) it.copy(folder = f) else it })
    }

    /** Renomme un dossier (toutes ses playlists suivent). */
    @Synchronized
    fun renameFolder(from: String, to: String) {
        val t = to.trim().ifBlank { return }
        commit(_all.value.map { if (it.folder == from) it.copy(folder = t) else it })
    }

    /** Supprime un dossier : ses playlists reviennent à la racine (rien n'est supprimé). */
    @Synchronized
    fun removeFolder(name: String) = commit(_all.value.map { if (it.folder == name) it.copy(folder = null) else it })

    @Synchronized
    fun setSyncOptions(id: String, autoSync: Boolean, autoDownload: Boolean) {
        commit(_all.value.map { if (it.id == id) it.copy(autoSync = autoSync && it.canSync, autoDownload = autoDownload) else it })
    }

    // ---------------------------------------------------------------- Modification

    /** Ajoute des titres (les doublons sont ignorés). Renvoie le nombre réellement ajoutés. */
    @Synchronized
    fun add(playlistId: String, entries: List<PlaylistEntry>): Int {
        var count = 0
        update(playlistId) { p ->
            val known = p.entries.mapTo(HashSet()) { it.id }
            val now = System.currentTimeMillis()
            val fresh = entries.distinctBy { it.id }.filter { it.id !in known }.map { it.copy(addedAt = now) }
            count = fresh.size
            val ids = fresh.mapTo(HashSet()) { it.id }
            p.copy(entries = p.entries + fresh, removed = p.removed - ids, removedEntries = p.removedEntries.filter { it.id !in ids },
                removedAt = p.removedAt - ids)
        }
        return count
    }

    @Synchronized
    fun remove(playlistId: String, entryIds: Set<String>) = update(playlistId) { p ->
        val gone = p.entries.filter { it.id in entryIds }
        p.copy(
            entries = p.entries.filter { it.id !in entryIds },
            removed = p.removed + entryIds,
            removedEntries = (p.removedEntries + gone).distinctBy { it.id },
            removedAt = p.removedAt + entryIds.associateWith { System.currentTimeMillis() },
        )
    }

    /**
     * Remet les titres retirés à la main (à la fin de la playlist). Les retraits plus
     * anciens, dont seul l'identifiant est connu, reviendront à la prochaine synchronisation.
     * Renvoie le nombre de titres remis tout de suite.
     */
    @Synchronized
    fun restoreRemoved(playlistId: String): Int {
        var count = 0
        update(playlistId) { p ->
            val known = p.entries.mapTo(HashSet()) { it.id }
            val back = p.removedEntries.filter { it.id !in known }
            count = back.size
            val now = System.currentTimeMillis()
            p.copy(entries = p.entries + back.map { it.copy(addedAt = now) }, removed = emptySet(), removedEntries = emptyList(), removedAt = emptyMap())
        }
        return count
    }

    /** Nouvel ordre complet (après glisser-déposer). Les identifiants inconnus sont ignorés. */
    @Synchronized
    fun reorder(playlistId: String, orderedIds: List<String>) = update(playlistId) { p ->
        if (p.isSmart) return@update p
        val byId = p.entries.associateBy { it.id }
        val ordered = orderedIds.mapNotNull { byId[it] }
        val rest = p.entries.filter { it.id !in orderedIds.toSet() }
        p.copy(entries = ordered + rest)
    }

    @Synchronized
    fun rename(id: String, name: String) {
        if (id == FAVORITES_ID || name.isBlank()) return
        update(id) { it.copy(name = name.trim()) }
    }

    /** Met la playlist à la corbeille (récupérable pendant [TRASH_DAYS] jours). */
    @Synchronized
    fun delete(id: String) {
        if (id == FAVORITES_ID) return
        val p = _all.value.firstOrNull { it.id == id } ?: return
        _trash.value = listOf(p.copy(deletedAt = System.currentTimeMillis())) + _trash.value.filter { it.id != id }
        commit(_all.value.filter { it.id != id })
    }

    /** Sort une playlist de la corbeille. */
    @Synchronized
    fun restoreDeleted(id: String) {
        val p = _trash.value.firstOrNull { it.id == id } ?: return
        _trash.value = _trash.value.filter { it.id != id }
        // Même source déjà réimportée entre-temps : on fusionne plutôt que de faire un doublon
        val twin = p.sourceKey?.let { key -> _all.value.firstOrNull { it.sourceKey == key } }
        if (twin != null) {
            val known = twin.entries.mapTo(HashSet()) { it.id }
            commit(_all.value.map { if (it.id == twin.id) it.copy(entries = it.entries + p.entries.filter { e -> e.id !in known }) else it })
        } else {
            commit(listOf(p.copy(deletedAt = 0L, updatedAt = System.currentTimeMillis())) + _all.value)
        }
    }

    /** Vide la corbeille ; renvoie les playlists effacées (pour leurs pochettes et morceaux). */
    @Synchronized
    fun emptyTrash(): List<LocalPlaylist> {
        val gone = _trash.value
        _trash.value = emptyList()
        tombstones = tombstones + gone.associate { it.id to System.currentTimeMillis() }
        persist()
        return gone
    }

    /** Supprime définitivement (la pochette est effacée par l'appelant). */
    @Synchronized
    fun deleteForever(id: String) {
        tombstones = tombstones + (id to System.currentTimeMillis())
        _trash.value = _trash.value.filter { it.id != id }
        persist()
    }

    /**
     * Après le remplacement d'un fichier (changement de format, lien retrouvé),
     * l'entrée « local:… » devient l'identifiant YouTube, partout.
     */
    @Synchronized
    fun relink(oldId: String, newId: String) {
        if (oldId == newId) return
        val changed = _all.value.map { p ->
            if (p.entries.none { it.id == oldId }) p else {
                val hasNew = p.entries.any { it.id == newId }
                p.copy(entries = p.entries.mapNotNull { e ->
                    when {
                        e.id != oldId -> e
                        hasNew -> null
                        else -> e.copy(id = newId)
                    }
                })
            }
        }
        if (changed != _all.value) commit(changed)
    }

    // ---------------------------------------------------------------- Favoris

    fun isFavorite(entryId: String): Boolean = favorites().entries.any { it.id == entryId }

    @Synchronized
    fun toggleFavorite(entry: PlaylistEntry): Boolean {
        val fav = favorites()
        return if (fav.entries.any { it.id == entry.id }) {
            remove(FAVORITES_ID, setOf(entry.id))
            false
        } else {
            // Le dernier favori ajouté apparaît en premier, comme sur les autres applis
            update(FAVORITES_ID) { p -> p.copy(entries = listOf(entry.copy(addedAt = System.currentTimeMillis())) + p.entries,
                removed = p.removed - entry.id, removedAt = p.removedAt - entry.id, removedEntries = p.removedEntries.filter { it.id != entry.id }) }
            true
        }
    }

    private fun favorites() = _all.value.first { it.id == FAVORITES_ID }

    // ---------------------------------------------------------------- Interne

    private fun update(id: String, f: (LocalPlaylist) -> LocalPlaylist) {
        val list = _all.value
        if (list.none { it.id == id }) return
        commit(list.map { if (it.id == id) f(it).copy(updatedAt = System.currentTimeMillis()) else it })
    }

    private fun commit(list: List<LocalPlaylist>) {
        _all.value = withFavorites(list)
        persist()
    }

    private fun withFavorites(list: List<LocalPlaylist>): List<LocalPlaylist> {
        val fav = list.firstOrNull { it.id == FAVORITES_ID }
            ?: LocalPlaylist(FAVORITES_ID, favoritesName, null, emptyList(), 0L)
        return listOf(fav.copy(name = favoritesName)) + list.filter { it.id != FAVORITES_ID }.sortedByDescending { it.updatedAt }
    }

    private fun load(): List<LocalPlaylist> = runCatching { parse(file.readText()) }.getOrDefault(emptyList())

    /** Toutes les playlists au format de stockage (pour la sauvegarde). */
    fun exportJson(): JSONArray = encode(_all.value + _trash.value)

    /**
     * Restauration d'une sauvegarde : les playlists de la sauvegarde remplacent celles
     * qui ont le même identifiant, les autres sont gardées. Les favoris sont fusionnés.
     */
    @Synchronized
    fun importJson(arr: JSONArray) {
        val parsed = parseArray(arr)
        // Playlists qui étaient à la corbeille dans la sauvegarde : elles y retournent
        val trashed = parsed.filter { it.deletedAt > 0L && it.id !in _all.value.map { a -> a.id } }
        if (trashed.isNotEmpty()) _trash.value = (trashed + _trash.value).distinctBy { it.id }
        val incoming = parsed.filter { it.deletedAt == 0L }
        val byId = _all.value.associateBy { it.id }.toMutableMap()
        incoming.forEach { p ->
            if (p.id == FAVORITES_ID) {
                val cur = byId[FAVORITES_ID]
                val known = p.entries.mapTo(HashSet()) { it.id }
                byId[FAVORITES_ID] = p.copy(entries = p.entries + (cur?.entries?.filter { it.id !in known } ?: emptyList()))
            } else byId[p.id] = p
        }
        commit(byId.values.toList())
    }

    /** Remplace tout par le résultat d'une fusion (synchronisation ou import fusionné). */
    @Synchronized
    fun replaceAll(list: List<LocalPlaylist>, tombs: Map<String, Long>) {
        tombstones = tombs
        val limit = System.currentTimeMillis() - TRASH_DAYS * 24L * 3600 * 1000
        val alive = list.filter { it.id !in tombs }
        _trash.value = alive.filter { it.deletedAt > limit }.sortedByDescending { it.deletedAt }
        commit(alive.filter { it.deletedAt == 0L })
    }

    /** Encodage au format de stockage (sauvegardes, synchronisation). */
    fun encodeList(list: List<LocalPlaylist>): JSONArray = encode(list)

    /** Décodage du format de stockage (sauvegardes, synchronisation). */
    fun decode(arr: JSONArray): List<LocalPlaylist> = parseArray(arr)

    private fun parse(text: String): List<LocalPlaylist> = parseArray(JSONArray(text))

    private fun parseArray(arr: JSONArray): List<LocalPlaylist> = run {
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val e = o.getJSONArray("entries")
            val r = o.optJSONArray("removed")
            LocalPlaylist(
                id = o.getString("id"),
                name = o.getString("name"),
                sourceKey = o.optString("source").ifBlank { null },
                updatedAt = o.optLong("updated"),
                entries = (0 until e.length()).map { j ->
                    val t = e.getJSONObject(j)
                    PlaylistEntry(t.getString("id"), t.optString("title"), t.optString("artist"),
                        t.optLong("dur"), t.optString("thumb").ifBlank { null }, t.optLong("at", 0L))
                },
                removedAt = o.optJSONObject("removedAt")?.let { ra -> ra.keys().asSequence().associateWith { ra.optLong(it) } } ?: emptyMap(),
                coverVersion = o.optLong("coverVersion", 0L),
                removed = if (r == null) emptySet() else (0 until r.length()).mapTo(HashSet()) { r.getString(it) },
                folder = o.optString("folder").ifBlank { null },
                smart = o.optJSONObject("smart")?.let(::decodeRules),
                autoSync = o.optBoolean("autoSync", false),
                autoDownload = o.optBoolean("autoDownload", false),
                lastSync = o.optLong("lastSync", 0L),
                removedEntries = entriesOf(o.optJSONArray("removedEntries")),
                deletedAt = o.optLong("deletedAt", 0L),
            )
        }
    }

    private fun decodeRules(o: JSONObject) = SmartRules(
        artist = o.optString("artist"), album = o.optString("album"), title = o.optString("title"),
        favoritesOnly = o.optBoolean("fav"), minPlays = o.optInt("minPlays"), addedWithinDays = o.optInt("addedDays"),
        notPlayedForDays = o.optInt("notPlayedDays"), yearFrom = o.optInt("yearFrom"), yearTo = o.optInt("yearTo"),
        format = runCatching { AudioFormat.valueOf(o.optString("format")) }.getOrNull(),
        sort = runCatching { SmartSort.valueOf(o.optString("sort")) }.getOrDefault(SmartSort.ADDED),
        limit = o.optInt("limit"),
    )

    private fun encodeRules(r: SmartRules) = JSONObject().apply {
        put("artist", r.artist); put("album", r.album); put("title", r.title); put("fav", r.favoritesOnly)
        put("minPlays", r.minPlays); put("addedDays", r.addedWithinDays); put("notPlayedDays", r.notPlayedForDays)
        put("yearFrom", r.yearFrom); put("yearTo", r.yearTo); put("format", r.format?.name ?: ""); put("sort", r.sort.name)
        put("limit", r.limit)
    }

    private fun persist() {
        val arr = encode(_all.value + _trash.value)
        // Écriture atomique : jamais de fichier à moitié écrit en cas de coupure
        val tmp = File(file.parentFile, "playlists.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        runCatching { tombFile.writeText(JSONObject(tombstones as Map<*, *>).toString()) }
        onChange?.invoke()
    }

    private fun encode(list: List<LocalPlaylist>): JSONArray {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("source", p.sourceKey ?: ""); put("updated", p.updatedAt)
                put("removed", JSONArray(p.removed.toList()))
                put("folder", p.folder ?: "")
                p.smart?.let { put("smart", encodeRules(it)) }
                put("autoSync", p.autoSync); put("autoDownload", p.autoDownload); put("lastSync", p.lastSync)
                put("deletedAt", p.deletedAt)
                put("removedEntries", entriesJson(p.removedEntries))
                if (p.removedAt.isNotEmpty()) put("removedAt", JSONObject(p.removedAt as Map<*, *>))
                if (p.coverVersion > 0) put("coverVersion", p.coverVersion)
                put("entries", JSONArray().apply {
                    p.entries.forEach { t ->
                        put(JSONObject().apply {
                            put("id", t.id); put("title", t.title); put("artist", t.artist)
                            put("dur", t.durationSec); put("thumb", t.thumbnailUrl ?: "")
                            if (t.addedAt > 0) put("at", t.addedAt)
                        })
                    }
                })
            })
        }
        return arr
    }

    private fun entriesJson(list: List<PlaylistEntry>) = JSONArray().apply {
        list.forEach { t ->
            put(JSONObject().apply {
                put("id", t.id); put("title", t.title); put("artist", t.artist)
                put("dur", t.durationSec); put("thumb", t.thumbnailUrl ?: "")
            })
        }
    }

    private fun entriesOf(arr: JSONArray?): List<PlaylistEntry> = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { j ->
        val t = arr.optJSONObject(j) ?: return@mapNotNull null
        PlaylistEntry(t.optString("id").ifBlank { return@mapNotNull null }, t.optString("title"), t.optString("artist"),
            t.optLong("dur"), t.optString("thumb").ifBlank { null })
    }

    /** Appelé après chaque modification (synchronisation avec les autres appareils). */
    @Volatile var onChange: (() -> Unit)? = null

    companion object {
        const val FAVORITES_ID = "favorites"
        const val TRASH_DAYS = 30
    }
}
