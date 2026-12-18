package app.melo.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import app.melo.R
import app.melo.data.AudioFormat
import app.melo.data.LibraryRepo
import app.melo.data.PlaylistImport
import app.melo.data.Prefs
import app.melo.data.Track
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** File d'attente des téléchargements (Opus, M4A ou MP3). */
class Downloads(
    private val context: Context,
    private val prefs: Prefs,
    private val library: LibraryRepo,
    private val scope: kotlinx.coroutines.CoroutineScope,
) {
    enum class Status { QUEUED, DOWNLOADING, CONVERTING, DONE, FAILED, CANCELED }

    data class Item(
        val track: Track,
        val status: Status,
        /** Format choisi au moment de la demande (un changement de réglage n'affecte pas la file). */
        val format: AudioFormat,
        /** Fichier existant à remplacer une fois le nouveau enregistré (changement de format). */
        val replaceUri: Uri? = null,
        val progress: Float = 0f,
        val error: String? = null,
        /** Remarque non bloquante (ex. ancien fichier conservé). */
        val note: String? = null,
    ) {
        val isActive get() = status == Status.QUEUED || status == Status.DOWNLOADING || status == Status.CONVERTING
    }

    private val _oldFiles = MutableStateFlow<List<Uri>>(emptyList())
    /** Anciens fichiers qu'Android n'a pas laissé supprimer sans confirmation. */
    val oldFilesToDelete: StateFlow<List<Uri>> = _oldFiles.asStateFlow()
    fun clearOldFiles() { _oldFiles.value = emptyList(); library.refresh() }

    /**
     * File gardée sur le téléphone (en attente et échecs) : si Android ferme l'appli au
     * milieu d'une longue liste, rien n'est perdu, et la suite reprend à la réouverture.
     */
    private val pendingFile = File(context.filesDir, "downloads_pending.json")
    private val _items = MutableStateFlow(loadPending())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    private val _activeCount = MutableStateFlow(_items.value.count { it.isActive })
    /**
     * Nombre de téléchargements en attente ou en cours. Ne change pas à chaque % de
     * progression : les écrans qui n'ont besoin que de ce nombre ne sont pas redessinés sans arrêt.
     */
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    // ---------------------------------------------------------------- Pause et Wi-Fi

    /** Pourquoi la file n'avance pas (null = elle avance). */
    enum class Blocked { PAUSED, YOUTUBE, WAITING_WIFI }

    /** Réseau actuel non facturé (Wi-Fi, Ethernet). */
    private val _unmetered = MutableStateFlow(currentlyUnmetered())

    /**
     * YouTube demande une vérification (« confirme que tu n'es pas un robot ») : la file s'arrête
     * jusqu'à cette heure, puis reprend toute seule (0 = pas de blocage). Insister prolongerait le blocage.
     */
    private val _youtubeBlockedUntil = MutableStateFlow(prefs.botBlockUntil.takeIf { it > System.currentTimeMillis() } ?: 0L)
    val youtubeBlockedUntil: StateFlow<Long> = _youtubeBlockedUntil.asStateFlow()
    private var botTimer: kotlinx.coroutines.Job? = null

    /** Réponse exacte de YouTube lors du dernier blocage, et la vidéo concernée (pour la vérification). */
    private val stateSp = context.getSharedPreferences("melo_dl_state", Context.MODE_PRIVATE)
    private val _youtubeReason = MutableStateFlow(stateSp.getString(KEY_YT_REASON, null))
    val youtubeReason: StateFlow<String?> = _youtubeReason.asStateFlow()
    private val _youtubeBlockedUrl = MutableStateFlow(stateSp.getString(KEY_YT_URL, null))
    /** Page à ouvrir pour passer la vérification (la vidéo refusée). */
    val youtubeBlockedUrl: StateFlow<String?> = _youtubeBlockedUrl.asStateFlow()
    private val _blocked = MutableStateFlow(blockedNow())
    val blocked: StateFlow<Blocked?> = _blocked.asStateFlow()

    /** Titres en cours à remettre en attente (pause, Wi-Fi perdu) plutôt qu'à marquer « annulés ». */
    private val requeue = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun currentlyUnmetered(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }.getOrDefault(false)

    private fun blockedNow(): Blocked? = when {
        prefs.downloadsPaused.value -> Blocked.PAUSED
        _youtubeBlockedUntil.value > System.currentTimeMillis() -> Blocked.YOUTUBE
        prefs.wifiOnly.value && !_unmetered.value -> Blocked.WAITING_WIFI
        else -> null
    }

    /** Attentes successives après un blocage YouTube : 30 min, 1 h, puis 2 h. */
    private val botDelaysMs = listOf(30L, 60L, 120L).map { it * 60_000 }

    /** Premier titre refusé par YouTube : toute la file attend (les titres restent en attente, pas en échec). */
    @Synchronized
    private fun onYoutubeBlocked(t: Throwable, track: Track) {
        val reason = errorDetail(t)
        android.util.Log.w(TAG, "YouTube bloque « ${track.title} » : $reason")
        _youtubeReason.value = reason
        _youtubeBlockedUrl.value = track.url
        stateSp.edit { putString(KEY_YT_REASON, reason); putString(KEY_YT_URL, track.url) }
        val now = System.currentTimeMillis()
        if (_youtubeBlockedUntil.value > now) return // déjà en attente (autres titres refusés en même temps)
        val level = prefs.botBackoffLevel
        // Première fois de la série : prévenir (une seule notification, jusqu'à ce qu'un titre passe)
        app.melo.Alerts.problem(context, "youtube-ici", "bloque", "YouTube bloque les téléchargements",
            "Les titres attendent et repartent tout seuls. Pour reprendre tout de suite : Téléchargements › « Vérifier » (sans compte).")
        val until = now + botDelaysMs[level.coerceAtMost(botDelaysMs.lastIndex)]
        prefs.botBackoffLevel = level + 1
        prefs.botBlockUntil = until
        _youtubeBlockedUntil.value = until
        armBotTimer(until)
    }

    private fun armBotTimer(until: Long) {
        botTimer?.cancel()
        botTimer = scope.launch {
            kotlinx.coroutines.delay((until - System.currentTimeMillis()).coerceAtLeast(0))
            endYoutubeWait()
        }
    }

    @Synchronized
    private fun endYoutubeWait() {
        botTimer?.cancel()
        botTimer = null
        prefs.botBlockUntil = 0L
        _youtubeBlockedUntil.value = 0L
    }

    /** « Réessayer maintenant » : on n'attend pas la fin de la pause YouTube. */
    fun retryYoutubeNow() = endYoutubeWait()

    private fun isYoutubeBotCheck(t: Throwable): Boolean {
        val raw = t.message.orEmpty()
        // « Sign in to confirm your age » : limite d'âge du titre, pas une vérification « robot »
        // (sinon toute la file s'arrêtait et ce titre était réessayé sans fin)
        if (isAgeRestricted(t)) return false
        return raw.contains("Sign in to confirm", true) || raw.contains("not a bot", true)
    }

    private fun isAgeRestricted(t: Throwable): Boolean {
        val raw = t.message.orEmpty()
        return raw.contains("confirm your age", true) || raw.contains("age-restricted", true) ||
            raw.contains("age restricted", true) || raw.contains("inappropriate for some users", true)
    }

    /** Met en pause toute la file (les titres en cours repartent en attente) ou la reprend. */
    fun setPaused(paused: Boolean) = prefs.setDownloadsPaused(paused)

    /** Les titres en cours sont arrêtés et remis en attente (ils reprendront du début). */
    private fun stopRunning() {
        _items.value.filter { it.status == Status.DOWNLOADING }.forEach { item ->
            requeue += item.track.id
            YoutubeDL.destroyProcessById(item.track.id)
        }
    }

    private fun startService() {
        if (blockedNow() != null) return
        // Refusé si l'appli est en arrière-plan sans service actif : la file est gardée et reprendra à l'ouverture
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
    }

    init {
        runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                    _unmetered.value = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
                override fun onLost(network: android.net.Network) { _unmetered.value = currentlyUnmetered() }
            })
        }
        // Pause YouTube encore en cours au lancement (appli fermée entre-temps) : reprise programmée
        _youtubeBlockedUntil.value.takeIf { it > 0 }?.let(::armBotTimer)
        scope.launch {
            kotlinx.coroutines.flow.combine(prefs.downloadsPaused, prefs.wifiOnly, _unmetered, _youtubeBlockedUntil) { _, _, _, _ -> blockedNow() }
                .collect { b ->
                    val was = _blocked.value
                    _blocked.value = b
                    when {
                        b != null && was == null -> stopRunning()
                        b == null && was != null -> resumePending()
                    }
                }
        }
    }
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var lastSaved: List<Pair<String, Status>>? = null

    /** Identifiants YouTube déjà téléchargés (pour l'icône ✓ dans la recherche). */
    private val indexPrefs = context.getSharedPreferences("melo_downloaded", Context.MODE_PRIVATE)
    private val _downloaded = MutableStateFlow(indexPrefs.all.keys.toSet())

    /**
     * Index inverse fichier → identifiant YouTube, gardé en mémoire : retrouver l'identifiant
     * d'un fichier (favoris, écoutes, playlists) ne parcourt plus tout l'index à chaque ligne.
     * Même règle qu'avant : en cas de doublon, la première entrée de l'index l'emporte.
     */
    @Volatile private var idByUri: Map<String, String> = emptyMap()

    @Synchronized private fun reindex() {
        idByUri = HashMap<String, String>().apply {
            indexPrefs.all.entries.forEach { (k, v) -> (v as? String)?.let { putIfAbsent(it, k) } }
        }
    }
    val downloadedIds: StateFlow<Set<String>> = _downloaded.asStateFlow()

    fun enqueue(track: Track, replace: Uri? = null, format: AudioFormat = prefs.format.value) {
        var added = false
        val fresh = Item(track, Status.QUEUED, format, replace)
        _items.update { list ->
            val existing = list.firstOrNull { it.track.id == track.id }
            when {
                existing == null -> { added = true; list + fresh }
                existing.isActive -> list
                // Relancé (échec, annulé, supprimé) : il repart au bout de la file
                else -> { added = true; list.filter { it.track.id != track.id } + fresh }
            }
        }
        if (added) {
            savePendingIfChanged(_items.value)
            startService()
        }
    }

    fun enqueueAll(tracks: List<Track>) = tracks.forEach { enqueue(it) }

    fun cancel(id: String) {
        val item = _items.value.firstOrNull { it.track.id == id } ?: return
        when (item.status) {
            Status.QUEUED -> setStatus(id, Status.CANCELED)
            Status.DOWNLOADING, Status.CONVERTING -> YoutubeDL.destroyProcessById(id)
            else -> Unit
        }
    }

    fun retry(id: String) {
        _items.value.firstOrNull { it.track.id == id }?.let { enqueue(it.track, it.replaceUri, it.format) }
    }

    /** Retire de la liste les téléchargements réussis et annulés ; les échecs restent (pour réessayer). */
    fun clearFinished() {
        _items.update { list -> list.filter { it.isActive || it.status == Status.FAILED } }
        savePendingIfChanged(_items.value)
    }

    /** Retire tout ce qui n'est pas en cours, échecs compris. */
    fun clearAllInactive() {
        _items.update { list -> list.filter { it.isActive } }
        savePendingIfChanged(_items.value)
    }

    /** Relance tous les téléchargements qui ont échoué. */
    fun retryAllFailed() {
        _items.value.filter { it.status == Status.FAILED }.forEach { enqueue(it.track, it.replaceUri, it.format) }
    }

    /** Reprend la file restée en attente (appli fermée par Android) : appelé quand l'appli est ouverte. */
    fun resumePending() {
        if (_items.value.any { it.status == Status.QUEUED }) startService()
    }

    // ---------------------------------------------------------------- File gardée

    private fun loadPending(): List<Item> = runCatching {
        val arr = org.json.JSONArray(pendingFile.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val track = Track(
                o.getString("id"), o.getString("url"), o.optString("title"), o.optString("artist"),
                o.optLong("dur"), o.optString("thumb").ifBlank { null },
            )
            val format = runCatching { AudioFormat.valueOf(o.optString("format")) }.getOrDefault(prefs.format.value)
            val failed = o.optBoolean("failed")
            Item(track, if (failed) Status.FAILED else Status.QUEUED, format,
                o.optString("replace").ifBlank { null }?.toUri(), error = o.optString("error").ifBlank { null })
        }.distinctBy { it.track.id }
    }.getOrDefault(emptyList())

    /** Enregistre la file quand la liste des titres ou leur état change (pas à chaque % de progression). */
    private fun savePendingIfChanged(list: List<Item>) {
        _activeCount.value = list.count { it.isActive }
        val pending = list.filter { it.isActive || it.status == Status.FAILED }
        val signature = pending.map { it.track.id to (if (it.status == Status.FAILED) Status.FAILED else Status.QUEUED) }
        if (signature == lastSaved) return
        lastSaved = signature
        writer.execute {
            runCatching {
                val arr = org.json.JSONArray()
                pending.forEach { it2 ->
                    arr.put(org.json.JSONObject().apply {
                        put("id", it2.track.id); put("url", it2.track.url); put("title", it2.track.title)
                        put("artist", it2.track.artist); put("dur", it2.track.durationSec); put("thumb", it2.track.thumbnailUrl ?: "")
                        put("format", it2.format.name); put("replace", it2.replaceUri?.toString() ?: "")
                        put("failed", it2.status == Status.FAILED); put("error", it2.error ?: "")
                    })
                }
                val tmp = File(pendingFile.parentFile, "downloads_pending.json.tmp")
                tmp.writeText(arr.toString())
                if (!tmp.renameTo(pendingFile)) { pendingFile.delete(); tmp.renameTo(pendingFile) }
            }
        }
    }

    init {
        // Anciennes entrées enregistrées avec « external_primary » : remises dans la forme unique
        val fix = indexPrefs.all.mapNotNull { (k, v) ->
            (v as? String)?.let { val n = LibraryRepo.normalize(it); if (n != it) k to n else null }
        }
        if (fix.isNotEmpty()) indexPrefs.edit { fix.forEach { (k, v) -> putString(k, v) } }
        reindex()
    }

    /** Oublie qu'un morceau a été téléchargé (après suppression du fichier). */
    fun forget(uri: Uri) {
        val target = LibraryRepo.normalize(uri).toString()
        val key = idByUri[target] ?: return
        indexPrefs.edit { remove(key) }
        reindex()
        _downloaded.update { it - key }
    }

    /** Restauration d'une sauvegarde : liens YouTube des fichiers retrouvés sur ce téléphone. */
    fun restoreIndex(pairs: Map<String, Uri>) {
        val fresh = pairs.filterKeys { indexPrefs.getString(it, null) == null }
        if (fresh.isEmpty()) return
        indexPrefs.edit { fresh.forEach { (id, uri) -> putString(id, LibraryRepo.normalize(uri).toString()) } }
        reindex()
        _downloaded.update { it + fresh.keys }
    }

    /** Supprime de l'index les morceaux dont le fichier n'existe vraiment plus. */
    fun pruneIndex(existing: Set<Uri>) {
        val stale = indexPrefs.all.filter { (_, v) ->
            val uri = (v as? String)?.toUri() ?: return@filter true
            // Vérification directe : la liste de la bibliothèque peut être en retard d'un rafraîchissement
            uri !in existing && !exists(uri)
        }.keys
        if (stale.isEmpty()) return
        indexPrefs.edit { stale.forEach { remove(it) } }
        reindex()
        _downloaded.update { it - stale }
    }

    private fun exists(uri: Uri): Boolean = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.BaseColumns._ID), null, null, null)
            ?.use { it.count > 0 } ?: false
    }.getOrDefault(true) // en cas de doute, on garde l'entrée

    /** Fichier local d'un morceau téléchargé, d'après son identifiant YouTube. */
    fun uriOf(id: String): Uri? = (indexPrefs.getString(id, null))?.toUri()

    /** Identifiant YouTube d'un fichier téléchargé par Mélo (null si inconnu). */
    fun idOf(uri: Uri): String? {
        val target = LibraryRepo.normalize(uri).toString()
        return idByUri[target]
    }

    /** Index inversé fichier → identifiant YouTube, pour les traitements en lot. */
    fun idsByUri(): Map<String, String> =
        indexPrefs.all.entries.mapNotNull { (k, v) -> (v as? String)?.let { it to k } }.toMap()

    /**
     * Prend le prochain titre en attente et le marque « en cours » d'un seul coup,
     * pour que deux téléchargements parallèles ne prennent jamais le même titre.
     */
    internal fun claimNext(): Item? {
        // En pause, pause YouTube ou en attente du Wi-Fi : on ne prend rien (la file reprendra toute seule).
        // État recalculé ici (et non lu dans « blocked », mis à jour un instant plus tard)
        if (blockedNow() != null) return null
        var claimed: Item? = null
        _items.update { list ->
            val i = list.indexOfFirst { it.status == Status.QUEUED }
            if (i < 0) {
                claimed = null
                list
            } else {
                val item = list[i].copy(status = Status.DOWNLOADING, progress = 0f, error = null)
                claimed = item
                list.toMutableList().also { it[i] = item }
            }
        }
        if (claimed != null) savePendingIfChanged(_items.value)
        return claimed
    }

    internal fun hasQueuedItems(): Boolean = _items.value.any { it.status == Status.QUEUED }

    /** Reste-t-il un titre que la file peut prendre maintenant (rien en pause ni en attente du Wi-Fi) ? */
    internal fun hasClaimable(): Boolean = blockedNow() == null && _items.value.any { it.status == Status.QUEUED }

    /** Blocage actuel, recalculé à l'instant. */
    internal fun currentBlock(): Blocked? = blockedNow()

    internal fun activeCount(): Int = _items.value.count { it.isActive }

    /** Télécharge, extrait l'audio et range le fichier dans la bibliothèque. */
    internal suspend fun process(item: Item) {
        val track = item.track
        update(track.id) { it.copy(status = Status.DOWNLOADING, progress = 0f, error = null) }
        val work = File(context.cacheDir, "dl/${track.id}")
        try {
            Engine.awaitReady()
            // Pause ou Wi-Fi perdu pendant la préparation : on n'entame pas le téléchargement
            if (blockedNow() != null) requeue += track.id
            if (track.id in requeue) throw YoutubeDL.CanceledException()
            work.deleteRecursively()
            work.mkdirs()

            val format = item.format
            fun request(url: String) = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("-f", format.ytdlpSelector)
                addOption("-x")
                addOption("--audio-format", format.ytdlpAudioFormat)
                // Opus/M4A : simple copie du flux d'origine. MP3 : meilleure qualité VBR.
                if (format == AudioFormat.MP3) addOption("--audio-quality", "0")
                // Tags propres : titre et artiste plutôt que le nom de la chaîne
                addOption("--parse-metadata", "%(track,title)s:%(meta_title)s")
                addOption("--parse-metadata", "%(artist,creator,uploader)s:%(meta_artist)s")
                addCommands(listOf("--replace-in-metadata", "meta_artist", "( - Topic|VEVO)$", ""))
                // On ne garde pas la description de la vidéo dans les tags
                addOption("--parse-metadata", ":(?P<meta_comment>)")
                addOption("--parse-metadata", ":(?P<meta_description>)")
                addOption("--parse-metadata", ":(?P<meta_synopsis>)")
                // Année de sortie de l'album (et non date de mise en ligne de la vidéo) ; rien si inconnue
                addOption("--parse-metadata", ":(?P<meta_date>)")
                addOption("--parse-metadata", "%(release_year|)s:(?P<meta_date>\\d{4})")
                // Android lit l'année des fichiers Opus dans « YEAR » (pas « DATE »)
                addOption("--parse-metadata", "%(release_year|)s:(?P<meta_year>\\d{4})")
                addOption("--embed-metadata")
                // Pochette intégrée, recadrée au carré comme une pochette d'album
                addOption("--embed-thumbnail")
                addOption("--convert-thumbnails", "jpg")
                addOption(
                    "--ppa",
                    "ThumbnailsConvertor+FFmpeg_o:-c:v mjpeg -qmin 1 -qscale:v 1 " +
                        "-vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"",
                )
                addOption("--no-mtime")
                addOption("-o", File(work, "audio.%(ext)s").absolutePath)
                // Compte connecté (ou vérification faite) : YouTube demande bien moins souvent de prouver
                // qu'on n'est pas un robot. Copie par titre : yt-dlp réécrit le fichier, et plusieurs
                // téléchargements tournent en même temps.
                app.melo.MeloApp.instance.account.downloadCookies()?.let { src ->
                    val copy = File(work, "cookies.txt")
                    runCatching { src.copyTo(copy, overwrite = true) }.onSuccess { addOption("--cookies", copy.absolutePath) }
                }
            }

            withContext(Dispatchers.IO) {
                // yt-dlp écrit de nombreuses lignes par seconde : on ne publie que les vrais changements
                // (nouveau % entier, entrée ou sortie d'une étape de finalisation), sinon tous les écrans
                // se redessinent sans arrêt. Les étapes restent celles d'avant (la pochette est convertie
                // avant le téléchargement du son : l'état peut repasser de « finalisation » à « téléchargement »).
                var lastPercent = -1
                var lastConverting = false
                var lastAt = 0L
                // Limite d'âge (souvent le clip officiel « 18+ ») : on prend la version audio du même titre
                // sur YouTube Music. Elle est enregistrée sous l'identifiant demandé : les playlists la retrouvent.
                var source = track.url
                var refreshed = false
                while (true) try {
                    YoutubeDL.execute(request(source), track.id) { progress, _, line ->
                        val converting = CONVERT_MARKERS.any { line.contains(it) }
                        val percent = if (converting) 100 else progress.toInt().coerceIn(0, 100)
                        val statusChanged = converting != lastConverting
                        if (!statusChanged && percent == lastPercent) return@execute
                        // Au plus 2 mises à jour par seconde et par titre (6 en parallèle restent légers)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (!statusChanged && percent < 100 && now - lastAt < PROGRESS_INTERVAL_MS) return@execute
                        lastAt = now
                        lastConverting = converting
                        lastPercent = percent
                        update(track.id, persist = statusChanged) {
                            it.copy(
                                status = if (converting) Status.CONVERTING else Status.DOWNLOADING,
                                progress = percent / 100f,
                            )
                        }
                    }
                    break
                } catch (e: Exception) {
                    if (e is YoutubeDL.CanceledException) throw e
                    // yt-dlp dépassé (YouTube a changé) : mise à jour immédiate, puis un nouvel essai
                    if (!refreshed && Engine.looksOutdated(e) && !isAgeRestricted(e) && Engine.refreshAfterFailure(context)) {
                        refreshed = true
                        android.util.Log.i(TAG, "Moteur mis à jour après un échec sur ${track.id} : nouvel essai")
                        work.listFiles()?.forEach { it.deleteRecursively() }
                        continue
                    }
                    if (source != track.url || !isAgeRestricted(e)) throw e
                    val alt = runCatching { PlaylistImport.audioVersion(track) }.getOrNull() ?: throw e
                    android.util.Log.i(TAG, "Limite d'âge sur ${track.id} : version audio ${alt.id} à la place")
                    source = alt.url
                    work.listFiles()?.forEach { it.deleteRecursively() }
                }
            }

            val output = work.listFiles()?.firstOrNull { it.extension.equals(format.extension, true) }
                ?: error(context.getString(R.string.err_no_output))
            update(track.id) { it.copy(status = Status.CONVERTING, progress = 1f) }
            val uri = library.importAudio(output, track.fileName(format.storedExtension), format.mimeType)
            indexPrefs.edit { putString(track.id, uri.toString()) }
            reindex()
            // update {} : plusieurs téléchargements parallèles peuvent finir en même temps
            _downloaded.update { it + track.id }
            // Remplacement : on ne supprime l'ancien fichier qu'une fois le nouveau bien enregistré
            var note: String? = null
            item.replaceUri?.takeIf { it != uri }?.let { old ->
                // Les playlists qui pointaient vers l'ancien fichier suivent le nouveau
                val melo = app.melo.MeloApp.instance
                runCatching { android.content.ContentUris.parseId(old) }.getOrNull()?.let { oldId ->
                    melo.playlists.relink("${app.melo.data.PlaylistEntry.LOCAL_PREFIX}$oldId", track.id)
                    melo.history.relink("${app.melo.data.PlaylistEntry.LOCAL_PREFIX}$oldId", track.id)
                    // Infos corrigées dans l'appli : elles suivent le nouveau fichier
                    val oldName = library.tracks.value.firstOrNull { it.id == oldId }?.displayName
                    val newName = runCatching {
                        context.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    }.getOrNull()
                    if (oldName != null && newName != null) melo.edits.rename(oldName, newName)
                }
                val deleted = runCatching { context.contentResolver.delete(old, null, null) > 0 }.getOrDefault(false)
                if (!deleted) {
                    note = context.getString(R.string.replace_kept_old)
                    _oldFiles.update { (it + old).distinct() }
                }
                library.refresh()
            }
            update(track.id) { it.copy(status = Status.DONE, progress = 1f, note = note) }
            // Un téléchargement réussi : la prochaine pause YouTube éventuelle repartira de 30 min
            if (prefs.botBackoffLevel != 0) { prefs.botBackoffLevel = 0; app.melo.Alerts.resolved(context, "youtube-ici") }
            // Paroles récupérées dès maintenant pour qu'elles marchent hors ligne
            app.melo.MeloApp.instance.let { app ->
                if (app.prefs.lyricsEnabled.value) app.scope.launch {
                    app.lyrics.get(track.title, track.artist, track.durationSec, allowNetwork = true)
                }
            }
        } catch (_: YoutubeDL.CanceledException) {
            // Arrêté par la pause ou la perte du Wi-Fi : il reprendra ; sinon, annulé par l'utilisateur
            if (requeue.remove(track.id)) update(track.id) { it.copy(status = Status.QUEUED, progress = 0f) }
            else setStatus(track.id, Status.CANCELED)
        } catch (t: Throwable) {
            requeue.remove(track.id)
            android.util.Log.w(TAG, "Échec « ${track.title} » (${track.url}) : ${t.message}")
            if (isYoutubeBotCheck(t)) {
                // Vérification « robot » : pas un échec du titre ; toute la file attend avant de réessayer
                update(track.id) { it.copy(status = Status.QUEUED, progress = 0f, error = null) }
                onYoutubeBlocked(t, track)
                return
            }
            // Coupé par la perte du Wi-Fi (option « Seulement en Wi-Fi ») ou par la pause : pas un échec, il attendra
            val wifiLost = prefs.wifiOnly.value && !currentlyUnmetered()
            if (_blocked.value != null || wifiLost) {
                // Wi-Fi perdu avant que le système ne l'ait signalé : la file se bloque tout de suite
                // (sinon ce titre serait repris aussitôt et échouerait en boucle)
                if (wifiLost) _unmetered.value = false
                update(track.id) { it.copy(status = Status.QUEUED, progress = 0f, error = null) }
            } else {
                update(track.id) { it.copy(status = Status.FAILED, error = friendlyError(t)) }
            }
        } finally {
            requeue.remove(track.id)
            work.deleteRecursively()
        }
    }

    /** La ligne d'erreur exacte de yt-dlp (ou la dernière ligne utile), pour savoir vraiment ce qui s'est passé. */
    private fun errorDetail(t: Throwable): String {
        val raw = t.message.orEmpty()
        return raw.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("ERROR") }
            ?.removePrefix("ERROR:")?.trim()?.take(300)
            ?: raw.lineSequence().map { it.trim() }.lastOrNull { it.isNotBlank() }?.take(300)
            ?: t.javaClass.simpleName
    }

    /** Explication simple, suivie de la réponse exacte quand elle apporte quelque chose. */
    private fun friendlyError(t: Throwable): String {
        val simple = simpleError(t)
        val detail = errorDetail(t)
        return if (simple.contains(detail)) simple else "$simple\n($detail)"
    }

    private fun simpleError(t: Throwable): String {
        val raw = t.message.orEmpty()
        return when {
            isAgeRestricted(t) -> context.getString(
                if (app.melo.MeloApp.instance.account.loggedIn.value) R.string.err_age_account else R.string.err_age,
            )
            raw.contains("Sign in to confirm", true) || raw.contains("not a bot", true) ->
                context.getString(R.string.err_bot)
            raw.contains("Unable to resolve host", true) || raw.contains("Network is unreachable", true) ||
                raw.contains("Failed to resolve", true) || raw.contains("getaddrinfo", true) ||
                raw.contains("Unable to download API page", true) || raw.contains("Unable to download webpage", true) ||
                raw.contains("timed out", true) || raw.contains("Connection refused", true) ||
                raw.contains("Connection reset", true) || raw.contains("No address associated", true) ||
                !isOnline() -> context.getString(R.string.err_network)
            raw.contains("Video unavailable", true) || raw.contains("Private video", true) ->
                context.getString(R.string.err_unavailable)
            raw.contains("No space left", true) || raw.contains("ENOSPC", true) -> context.getString(R.string.err_no_space)
            raw.contains("HTTP Error 5", true) -> context.getString(R.string.err_server)
            raw.contains("HTTP Error 403", true) -> context.getString(R.string.err_forbidden)
            raw.contains("HTTP Error 429", true) -> context.getString(R.string.err_too_many)
            else -> errorDetail(t).takeIf { it.isNotBlank() } ?: context.getString(R.string.err_unknown)
        }
    }

    private fun isOnline(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    private fun setStatus(id: String, status: Status) = update(id) { it.copy(status = status) }

    private fun update(id: String, persist: Boolean = true, f: (Item) -> Item) {
        _items.update { list -> list.map { if (it.track.id == id) f(it) else it } }
        // Simple progression : rien à enregistrer ni à recompter
        if (persist) savePendingIfChanged(_items.value)
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 500L
        const val TAG = "MeloDyx"
        const val KEY_YT_REASON = "yt_reason"
        const val KEY_YT_URL = "yt_url"
        val CONVERT_MARKERS = listOf("[ExtractAudio]", "[Metadata]", "[EmbedThumbnail]", "[ThumbnailsConvertor]")
    }
}
