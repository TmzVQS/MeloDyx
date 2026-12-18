package app.melo.sync

import app.melo.data.DeletedTracks
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import app.melo.MeloApp
import app.melo.data.Backup
import app.melo.data.Merge
import app.melo.data.Track
import app.melo.download.Engine
import app.melo.net.Endpoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import app.melo.Alerts
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import okio.source
import java.io.BufferedInputStream
import java.io.File
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Synchronisation avec mes autres appareils MeloDyx (iPhone, ordinateur, autre Android) par le Wi-Fi :
 * playlists, favoris, historique et corrections sont fusionnés ; les morceaux sont échangés selon les
 * réglages (« Titres manquants », « Recevoir »). Serveur pendant que l'appli tourne, découverte Bonjour (NSD).
 */
class SyncManager(private val app: MeloApp, private val scope: CoroutineScope) {

    sealed interface State {
        data object Idle : State
        data class Busy(val text: String) : State
        data class Ok(val at: Long, val text: String) : State
        data class Failed(val text: String) : State
    }

    private val sp = app.getSharedPreferences("melo_sync", Context.MODE_PRIVATE)
    private val peersFile = File(app.filesDir, "peers.json")

    private val _peers = MutableStateFlow(loadPeers())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()
    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()
    private val _pairingLink = MutableStateFlow<String?>(null)
    val pairingLink: StateFlow<String?> = _pairingLink.asStateFlow()
    @Volatile private var pairingKey: ByteArray? = null

    /** « internet », « wifi » ou « both ». */
    val source = MutableStateFlow(sp.getString("source", "both") ?: "both")
    /** « playlists », « all » ou « none ». */
    val scopeSetting = MutableStateFlow(sp.getString("scope", "all") ?: "all")
    val enabled = MutableStateFlow(sp.getBoolean("enabled", true))

    fun setSource(v: String) { sp.edit().putString("source", v).apply(); source.value = v }
    fun setScope(v: String) { sp.edit().putString("scope", v).apply(); scopeSetting.value = v }
    fun setEnabled(v: Boolean) { sp.edit().putBoolean("enabled", v).apply(); enabled.value = v; keepAlive() }

    /** Rester joignable écran éteint (service au premier plan) : réglage, activé par défaut. */
    val background = MutableStateFlow(sp.getBoolean("background", true))
    fun setBackground(v: Boolean) { sp.edit().putBoolean("background", v).apply(); background.value = v; keepAlive() }
    private fun keepAlive() = SyncService.update(app, enabled.value && background.value && _peers.value.isNotEmpty())

    /** Processeur gardé éveillé le temps d'un échange (écran éteint). */
    private val wake by lazy {
        app.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MeloDyx:echange").apply { setReferenceCounted(true) }
    }
    /** Wi-Fi gardé à pleine vitesse seulement pendant un échange (sinon il reste en économie d'énergie). */
    private val wifi by lazy {
        @Suppress("DEPRECATION")
        app.getSystemService(android.net.wifi.WifiManager::class.java)
            ?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MeloDyx:echange")?.apply { setReferenceCounted(true) }
    }
    private inline fun <T> awake(block: () -> T): T {
        wake.acquire(15 * 60_000L)
        runCatching { wifi?.acquire() }
        try { return block() } finally {
            runCatching { if (wifi?.isHeld == true) wifi?.release() }
            runCatching { if (wake.isHeld) wake.release() }
        }
    }

    /** Empreinte de ce que ce téléphone a à échanger (listes, historique, morceaux) au dernier échange réussi, par appareil. */
    private val empreintes = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private fun empreinte(): Int = runCatching {
        31 * Backup.snapshot().toString().hashCode() + app.library.tracks.value.joinToString("|") { it.uri.toString() }.hashCode()
    }.getOrDefault(0)

    private val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES).build()
    private var server: ServerSocket? = null
    @Volatile var port = 0; private set
    private val running = Mutex()
    private var changeJob: Job? = null

    // ---------------------------------------------------------------- Démarrage

    fun start() {
        keepAlive()
        scope.launch(Dispatchers.IO) { runCatching { startServer() }.onFailure { note("Serveur : ${it.message}") } }
        scope.launch(Dispatchers.IO) { runCatching { startNsd() } }
        scope.launch {
            delay(20_000)
            val ecran = app.getSystemService(android.os.PowerManager::class.java)
            var dernier = 0L
            while (true) {
                // Toutes les 5 minutes écran allumé, toutes les 30 minutes écran éteint
                val pause = if (ecran.isInteractive) 5 * 60_000L else 30 * 60_000L
                if (System.currentTimeMillis() - dernier >= pause) { syncAll(); dernier = System.currentTimeMillis() }
                delay(60_000)
            }
        }
    }

    /** Une donnée a changé : synchronisation un peu plus tard (modifications regroupées). */
    fun dataChanged() {
        changeJob?.cancel()
        changeJob = scope.launch { delay(10_000); syncAll() }
    }

    private fun startServer() {
        val s = runCatching { ServerSocket(47411) }.getOrElse { ServerSocket(0) }
        server = s
        port = s.localPort
        val requetes = java.util.concurrent.Executors.newFixedThreadPool(6) { r -> Thread(r).apply { isDaemon = true } }
        Thread {
            while (!s.isClosed) {
                // Erreur passagère (trop de fichiers ouverts…) : petite attente, jamais de boucle à plein régime
                val socket = runCatching { s.accept() }.getOrNull() ?: run { Thread.sleep(500); null } ?: continue
                requetes.execute { runCatching { awake { handle(socket) } }; runCatching { socket.close() } }
            }
        }.apply { isDaemon = true }.start()
    }

    private var nsd: NsdManager? = null
    /** Appareils vus sur le Wi-Fi (identifiant → adresse, port), jumelés ou pas encore. */
    private val discovered = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Int>>()

    private fun startNsd() {
        val m = app.getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = m
        while (port == 0) Thread.sleep(200)
        val me = me(app)
        val info = NsdServiceInfo().apply {
            serviceName = me.optString("name")
            serviceType = SyncProtocol.SERVICE_TYPE
            port = this@SyncManager.port
            setAttribute("id", me.optString("id")); setAttribute("pf", "Android"); setAttribute("v", "1")
        }
        m.registerService(info, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        })
        chercher()
    }

    /**
     * Recherche des appareils sur le Wi-Fi : arrêtée dès que tous les appareils jumelés sont trouvés (elle consomme),
     * relancée quand l'un d'eux devient injoignable (adresse changée) ou qu'un nouvel appareil est jumelé.
     */
    private var recherche: NsdManager.DiscoveryListener? = null
    @Synchronized private fun chercher() {
        val m = nsd ?: return
        if (recherche != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(i: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                runCatching { m.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, e: Int) {}
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        val id = s.attributes["id"]?.toString(Charsets.UTF_8) ?: return
                        val ip = (if (Build.VERSION.SDK_INT >= 34) s.hostAddresses.firstOrNull { it is java.net.Inet4Address }
                            ?: s.hostAddresses.firstOrNull() else s.host)?.hostAddress?.substringBefore('%') ?: return
                        discovered[id] = ip to s.port
                        val cur = _peers.value.firstOrNull { it.id == id }
                        if (cur != null && (cur.ip != ip || cur.port != s.port)) { savePeer(cur.copy(ip = ip, port = s.port)); dataChanged() }
                        if (_peers.value.isNotEmpty() && _peers.value.all { discovered.containsKey(it.id) }) arreterRecherche()
                    }
                }) }
            }
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { synchronized(this@SyncManager) { recherche = null } }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        recherche = l
        runCatching { m.discoverServices(SyncProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { recherche = null }
    }
    @Synchronized private fun arreterRecherche() {
        val l = recherche ?: return
        recherche = null
        runCatching { nsd?.stopServiceDiscovery(l) }
    }

    // ---------------------------------------------------------------- Jumelage

    /** Lien affiché en QR code (l'autre appareil le scanne). */
    fun beginPairing(): String? {
        val ip = wifiIp() ?: return null
        if (port == 0) return null
        val key = SyncProtocol.newKey()
        pairingKey = key
        return Peer.pairingLink(me(app), "${Build.MODEL}.local", ip, port, key).also { _pairingLink.value = it }
    }

    fun endPairing() { pairingKey = null; _pairingLink.value = null }

    /** QR code d'un autre appareil scanné, ou lien collé. Renvoie un message d'erreur, ou null. */
    suspend fun pair(link: String): String? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val p = Peer.fromLink(link) ?: return@withContext "Ce n'est pas un QR code de jumelage MeloDyx."
        try {
            val body = SyncProtocol.seal(JSONObject().put("device", me(app)).toString().toByteArray(), p.keyBytes)
            val (data, _) = request(p, "POST", "/v1/jumeler", body)
            val d = JSONObject(String(SyncProtocol.open(data, p.keyBytes))).optJSONObject("device")
            val paired = p.copy(name = d?.optString("name")?.ifBlank { null } ?: p.name, platform = d?.optString("platform") ?: p.platform)
            savePeer(paired)
            scope.launch { syncWith(paired) }
            null
        } catch (t: Throwable) {
            t.message ?: "Jumelage impossible"
        }
    }

    /** Échange des morceaux avec un appareil : lui envoyer les miens, recevoir les siens. */
    fun setExchange(id: String, send: Boolean, receive: Boolean) {
        _peers.value = _peers.value.map { if (it.id == id) it.copy(send = send, receive = receive) else it }
        persistPeers()
    }

    fun forget(id: String) { _peers.value = _peers.value.filter { it.id != id }; persistPeers(); keepAlive() }

    private fun savePeer(p: Peer) {
        val old = _peers.value.firstOrNull { it.id == p.id }
        val seen = discovered[p.id]
        val merged = if (old != null) p.copy(lastSync = maxOf(p.lastSync, old.lastSync), ip = p.ip ?: old.ip ?: seen?.first,
            port = p.port ?: old.port ?: seen?.second, send = old.send, receive = old.receive)
            else p.copy(ip = p.ip ?: seen?.first, port = p.port ?: seen?.second)
        _peers.value = _peers.value.filter { it.id != p.id } + merged
        persistPeers()
        if (old == null) { keepAlive(); if (!discovered.containsKey(p.id)) chercher() }
    }

    // ---------------------------------------------------------------- Synchronisation (client)

    /**
     * Synchronisation avec chaque appareil. Rien n'est échangé avec un appareil quand rien n'a changé ici depuis le
     * dernier échange réussi (ses propres changements, il les envoie lui-même), sauf une fois par heure par sécurité.
     */
    suspend fun syncAll(force: Boolean = false) {
        if (!enabled.value) return
        if (!running.tryLock()) return
        try {
            val e = kotlinx.coroutines.withContext(Dispatchers.Default) { empreinte() }
            val maintenant = System.currentTimeMillis()
            _peers.value.forEach { p ->
                val inchange = empreintes[p.id] == e && maintenant - p.lastSync < 60 * 60_000L
                if (force || !inchange) syncWith(p)
            }
        } finally { running.unlock() }
    }

    suspend fun syncWith(p: Peer) = kotlinx.coroutines.withContext(Dispatchers.IO) { awake { syncWithAwake(p) } }

    private suspend fun syncWithAwake(p: Peer) = run {
        setState(p.id, State.Busy("Connexion…"))
        try {
            val key = p.keyBytes
            setState(p.id, State.Busy("Listes…"))
            val (data, _) = request(p, "POST", "/v1/synchro", SyncProtocol.seal(Backup.snapshot().toString().toByteArray(), key))
            Merge.apply(JSONObject(String(SyncProtocol.open(data, key))), app)

            var received = 0; var sent = 0; var failed = 0
            val (m, _) = request(p, "GET", "/v1/morceaux")
            val theirs = JSONArray(String(SyncProtocol.open(m, key))).let { a -> (0 until a.length()).map { TrackInfo.fromJson(a.getJSONObject(it)) } }
            val wanted = if (p.receive) wanted(theirs) else emptyList()
            // Interrupteurs relus à chaque morceau : les couper arrête aussi un échange déjà en cours
            fun courant() = _peers.value.firstOrNull { it.id == p.id }
            for ((i, t) in wanted.withIndex()) {
                if (courant()?.receive != true) { setState(p.id, State.Busy("Réception coupée")); break }
                setState(p.id, State.Busy("Réception ${i + 1}/${wanted.size} : ${t.title}"))
                runCatching {
                    // Écrit directement sur le disque : un morceau peut peser des dizaines de Mo
                    val tmp = File(app.cacheDir, "sync-${System.nanoTime()}.part")
                    try {
                        val (_, name) = request(p, "GET", "/v1/morceaux/${enc(t.id)}?formats=opus,ogg,webm,m4a,mp4,aac,mp3,flac,wav", into = tmp)
                        val info = if (!name.isNullOrBlank()) t.copy(name = name, ext = name.substringAfterLast('.', t.ext).lowercase()) else t
                        if (receive(info, tmp)) received++ else failed++
                    } finally { tmp.delete() }
                }.onFailure { failed++ }
            }
            val manifest = if (courant()?.send == true) manifest() else emptyList()
            val (w, _) = request(p, "POST", "/v1/souhaits", SyncProtocol.seal(JSONArray().apply { manifest.forEach { put(it.toJson()) } }.toString().toByteArray(), key))
            val theyWant = JSONArray(String(SyncProtocol.open(w, key))).let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } }
            val toSend = manifest.filter { it.id in theyWant }
            for ((i, t) in toSend.withIndex()) {
                if (courant()?.send != true) { setState(p.id, State.Busy("Envoi coupé")); break }
                setState(p.id, State.Busy("Envoi ${i + 1}/${toSend.size} : ${t.title}"))
                runCatching {
                    val uri = uriOf(t.id) ?: error("absent")
                    request(p, "PUT", "/v1/morceaux/${enc(t.id)}", extra = mapOf("X-Melo-Info" to SyncProtocol.b64url(t.toJson().toString().toByteArray())), from = uri)
                    sent++
                }.onFailure { failed++ }
            }
            savePeer(p.copy(lastSync = System.currentTimeMillis()))
            empreintes[p.id] = empreinte()
            val text = listOfNotNull("listes à jour", "$received reçu(s)".takeIf { received > 0 }, "$sent envoyé(s)".takeIf { sent > 0 },
                "$failed en échec".takeIf { failed > 0 }).joinToString(" · ")
            note("${p.name} : $text")
            setState(p.id, State.Ok(System.currentTimeMillis(), text))
            checkAlert(p)
            // Encore manquants dans les playlists à télécharger : par internet si c'est permis
            if (source.value != "wifi") downloadMissing()
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val unreachable = t !is IllegalStateException
            // Injoignable : son adresse a peut-être changé, on le recherche de nouveau sur le Wi-Fi
            if (unreachable) { discovered.remove(p.id); chercher() }
            setState(p.id, State.Failed(when {
                // Un iPhone met MéloDyx en pause en arrière-plan : c'est lui qui se synchronise en s'ouvrant
                unreachable && p.platform.startsWith("iOS", ignoreCase = true) || unreachable && p.platform.startsWith("iPad", ignoreCase = true) ->
                    "iPhone en veille : ouvre MéloDyx sur l'iPhone, il se synchronise tout seul avec ce téléphone"
                unreachable -> "Injoignable : appareil allumé, MéloDyx ouvert, même Wi-Fi ?"
                else -> t.message ?: "échec"
            }))
        }
    }

    /** Problème signalé par l'appareil (ordinateur bloqué par YouTube…), affiché dans Mes appareils. */
    private val _alerts = MutableStateFlow<Map<String, String>>(emptyMap())
    val alerts: StateFlow<Map<String, String>> = _alerts

    /** GET /v1/alertes : notifié une fois, notification retirée quand c'est réglé (appareil trop ancien : 404, rien). */
    private fun checkAlert(p: Peer) {
        val o = runCatching { JSONObject(String(SyncProtocol.open(request(p, "GET", "/v1/alertes").first, p.keyBytes))) }.getOrNull()
        val id = "alerte-${p.id}"
        val code = o?.optString("code").orEmpty()
        if (code.isEmpty()) { _alerts.value = _alerts.value - p.id; Alerts.resolved(app, id); return }
        val message = o!!.optString("message")
        _alerts.value = _alerts.value + (p.id to message)
        val title = if (code == "robot") "${p.name} : YouTube bloque les téléchargements" else "${p.name} ne peut pas télécharger"
        Alerts.problem(app, id, "$code-${o.optLong("depuis")}", title, message)
        note("${p.name} : $message")
    }

    /** Titres des playlists suivies absents d'ici ; un titre supprimé n'est repris que s'il a été remis à la main depuis. */
    private fun downloadMissing() {
        val have = app.downloads.downloadedIds.value
        app.playlists.all.value.filter { it.autoDownload && !it.isSmart }.flatMap { it.entries }
            .filter { it.id !in have && !it.isLocalOnly && !DeletedTracks.wasDeleted(it.id, it.title, it.artist, it.durationSec, it.addedAt) }.distinctBy { it.id }
            .mapNotNull { it.toTrack() }.forEach { app.downloads.enqueue(it) }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%3A", ":")

    private fun request(p: Peer, method: String, target: String, body: ByteArray = ByteArray(0), extra: Map<String, String> = emptyMap(),
        /** Corps de la réponse écrit dans ce fichier (un morceau) plutôt que gardé en mémoire. */
        into: File? = null,
        /** Morceau envoyé comme corps, lu au fur et à mesure. */
        from: android.net.Uri? = null,
    ): Pair<ByteArray, String?> {
        val octets = "application/octet-stream".toMediaType()
        val (corps, sha) = if (from == null) body.toRequestBody(octets) to SyncProtocol.sha256Hex(body) else {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            var total = 0L
            app.contentResolver.openInputStream(from)!!.use { i ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n); total += n }
            }
            object : okhttp3.RequestBody() {
                override fun contentType() = octets
                override fun contentLength() = total
                override fun writeTo(sink: okio.BufferedSink) { app.contentResolver.openInputStream(from)!!.source().use { sink.writeAll(it) } }
            } to md.digest().joinToString("") { "%02x".format(it) }
        }
        val me = me(app).optString("id")
        var last: Throwable = IllegalStateException("Appareil injoignable (même Wi-Fi ? MeloDyx ouvert ?)")
        for (base in p.bases()) {
            val time = System.currentTimeMillis().toString()
            val b = Request.Builder().url(base + target)
                .header("X-Melo-Device", me).header("X-Melo-Port", port.toString()).header("X-Melo-Time", time).header("X-Body-SHA256", sha)
                .header("X-Melo-Sig", SyncProtocol.signature(p.keyBytes, method, target, time, sha))
            extra.forEach { (k, v) -> b.header(k, v) }
            b.method(method, if (method == "GET") null else corps)
            try {
                client.newCall(b.build()).execute().use { r ->
                    if (r.code == 401) error("L'autre appareil ne reconnaît plus celui-ci : jumelez-les de nouveau")
                    if (!r.isSuccessful) error("L'autre appareil a répondu ${r.code}")
                    val data = if (into == null) r.body.bytes() else { into.outputStream().use { o -> r.body.byteStream().copyTo(o) }; ByteArray(0) }
                    return data to r.header("X-Melo-Name")?.let { java.net.URLDecoder.decode(it, "UTF-8") }
                }
            } catch (t: IllegalStateException) { throw t } catch (t: Throwable) {
                // Un nom « .local » qu'Android ne sait pas résoudre ne doit pas masquer l'erreur de l'adresse IP
                if (t !is java.net.UnknownHostException || p.bases().size == 1) last = t
            }
        }
        val where = listOfNotNull(p.ip, p.port).joinToString(":")
        throw IllegalStateException(when (last) {
            is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.NoRouteToHostException, is java.net.UnknownHostException ->
                "${p.name} injoignable${if (where.isNotEmpty()) " ($where)" else ""} : MéloDyx doit être ouvert dessus, sur le même Wi-Fi"
            else -> last.message ?: "${p.name} injoignable"
        }, last)
    }

    // ---------------------------------------------------------------- Données de l'appareil

    private fun manifest(): List<TrackInfo> {
        val ids = app.downloads.idsByUri()
        return app.library.tracks.value.map { t ->
            TrackInfo(ids[t.uri.toString()] ?: "local:${t.id}", t.displayName, t.sizeBytes, t.title, t.artist, t.album, t.year,
                t.durationMs / 1000, t.extension, t.dateAdded * 1000)
        }
    }

    private val convertLock = Any()

    /** Copie M4A (AAC 192 kbit/s) d'un morceau, faite avec le FFmpeg de yt-dlp et gardée en cache. */
    private fun toM4a(id: String, uri: android.net.Uri): File? = synchronized(convertLock) {
        val dir = File(app.cacheDir, "sync-m4a").apply { mkdirs() }
        val key = java.security.MessageDigest.getInstance("SHA-1").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
        // « v2 » : les conversions d'avant perdaient titre, artiste et pochette (on ne les réutilise pas)
        val out = File(dir, "$key.v2.m4a")
        if (out.length() > 0) return out
        val src = File(dir, "$key.src")
        try {
            app.contentResolver.openInputStream(uri)!!.use { i -> src.outputStream().use { i.copyTo(it) } }
            val tmp = File(dir, "$key.part.m4a")
            // Les tags d'un Opus sont rangés sur le flux audio (0:s:a:0) ; la pochette suit en image attachée
            val ok = Engine.ffmpeg(app, listOf("-y", "-v", "error", "-i", src.absolutePath, "-map", "0:a:0", "-map", "0:v?",
                "-map_metadata", "0", "-map_metadata", "0:s:a:0", "-c:a", "aac", "-b:a", "192k", "-c:v", "copy",
                "-disposition:v", "attached_pic", "-movflags", "+faststart", tmp.absolutePath), timeoutSec = 600) != null
            if (!ok || tmp.length() == 0L) { tmp.delete(); return null }
            tmp.renameTo(out)
            // Cache limité à ~1 Go : les plus anciennes conversions s'en vont
            dir.listFiles { f -> f.name.endsWith(".m4a") && !f.name.contains(".part") }?.sortedByDescending { it.lastModified() }
                ?.let { files -> var total = 0L; files.forEach { f -> total += f.length(); if (total > 1L shl 30) f.delete() } }
            out
        } catch (t: Throwable) {
            null
        } finally {
            src.delete()
        }
    }

    private fun uriOf(id: String): android.net.Uri? {
        if (id.startsWith("local:")) return app.library.tracks.value.firstOrNull { it.id == id.removePrefix("local:").toLongOrNull() }?.uri
        val ids = app.downloads.idsByUri()
        return app.library.tracks.value.firstOrNull { ids[it.uri.toString()] == id }?.uri
    }

    private fun wanted(theirs: List<TrackInfo>): List<TrackInfo> {
        if (source.value == "internet") return emptyList()
        val mine = app.downloads.downloadedIds.value + manifest().map { it.id }
        val songs = songIndex()
        // Pas ce qu'on a supprimé (ici ou ailleurs) depuis que l'autre appareil l'a
        // Les fichiers ajoutés à la main sur un autre appareil (identifiant « local: ») sont acceptés aussi :
        // un même son déjà présent est reconnu par son titre, son artiste et sa durée
        val missing = theirs.filter { it.id !in mine && !songs.has(it.title, it.artist, it.dur)
            && !DeletedTracks.wasDeleted(it.id, it.title, it.artist, it.dur, it.added) }
        return when (scopeSetting.value) {
            "none" -> emptyList()
            "all" -> missing
            else -> {
                val inPlaylists = app.playlists.all.value.filter { !it.isSmart }.flatMap { it.entries.map { e -> e.id } }.toSet()
                missing.filter { it.id in inPlaylists }
            }
        }
    }

    /** Un morceau reçu : rangé dans Musique/MéloDyx et relié à son identifiant YouTube. */
    private fun songIndex(): SongIndex {
        // Gardé tant que la bibliothèque n'a pas changé (il est demandé pour chaque morceau reçu)
        val tracks = app.library.tracks.value
        index?.let { (pour, idx) -> if (pour === tracks) return idx }
        return SongIndex(tracks.map { Triple(it.title, it.artist, it.durationMs / 1000) }).also { index = tracks to it }
    }
    @Volatile private var index: Pair<List<app.melo.data.LocalTrack>, SongIndex>? = null

    private suspend fun receive(info: TrackInfo, file: File): Boolean {
        if (info.id in app.downloads.downloadedIds.value) return true
        // Déjà là sous un autre identifiant (même titre, artiste et durée) : pas de copie
        if (songIndex().has(info.title, info.artist, info.dur)) return true
        val mime = when (info.ext) { "m4a", "mp4", "aac" -> "audio/mp4"; "mp3" -> "audio/mpeg"; "flac" -> "audio/flac"; "wav" -> "audio/wav"; else -> "audio/ogg" }
        // Le nom vient de l'autre appareil : jamais de dossier, ni de caractère interdit
        val safe = info.name.substringAfterLast('/').substringAfterLast('\\')
            .map { if (it in "\\/:*?\"<>|" || it.isISOControl()) ' ' else it }.joinToString("")
            .trim().trimStart('.').trimEnd('.', ' ').take(124)
            .ifBlank { info.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "morceau" } + "." + info.ext.filter { it.isLetterOrDigit() } }
        val uri = runCatching { app.library.importAudio(file, safe, mime) }.getOrNull() ?: return false
        if (!info.id.startsWith("local:")) app.downloads.restoreIndex(mapOf(info.id to uri))
        return true
    }

    // ---------------------------------------------------------------- Serveur

    private fun handle(socket: Socket) {
        socket.soTimeout = 60_000
        val input = BufferedInputStream(socket.getInputStream())
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) return; head.append(c.toChar()); if (head.length > 65536) return }
        val lines = head.split("\r\n")
        val (method, target) = lines[0].split(' ').let { if (it.size < 2) return else it[0].uppercase() to it[1] }
        val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).lowercase() to l.substring(it + 1).trim() } }.toMap()
        val len = headers["content-length"]?.toLongOrNull() ?: 0L
        val tmp = if (len > 8L shl 20) File(app.cacheDir, "sync-in-${System.nanoTime()}") else null
        val body: ByteArray
        val sha: String
        if (tmp != null) {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 16); var left = len
                while (left > 0) { val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n); left -= n }
            }
            body = ByteArray(0); sha = md.digest().joinToString("") { "%02x".format(it) }
        } else {
            body = ByteArray(len.toInt()); var off = 0
            while (off < body.size) { val n = input.read(body, off, body.size - off); if (n < 0) break; off += n }
            sha = SyncProtocol.sha256Hex(body)
        }
        val out = socket.getOutputStream()
        try {
            val path = java.net.URLDecoder.decode(target.substringBefore('?'), "UTF-8")
            val pairing = path == "/v1/jumeler"
            val caller = _peers.value.firstOrNull { it.id == headers["x-melo-device"] }
            val key = if (pairing) pairingKey else caller?.keyBytes
            // Réglages de ce téléphone pour l'appelant : lui envoyer mes morceaux ? recevoir les siens ?
            val sendTo = caller?.send ?: true
            val receiveFrom = caller?.receive ?: true
            val time = headers["x-melo-time"].orEmpty()
            val ok = key != null && SyncProtocol.timeOk(time, path) && headers["x-body-sha256"]?.lowercase() == sha &&
                SyncProtocol.signature(key, method, target, time, sha) == headers["x-melo-sig"]
            if (!ok || key == null) return respond(out, 401, "Signature refusée".toByteArray())
            // L'appareil qui appelle : on retient son adresse actuelle et le port où il écoute (annoncé par X-Melo-Port ;
            // un iPhone a le port fixe 47412)
            val callerIp = socket.inetAddress?.hostAddress?.substringBefore('%')
            val callerPort = headers["x-melo-port"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
            fun portFor(platform: String, known: Int?) = callerPort
                ?: if (platform.startsWith("iOS", true) || platform.startsWith("iPad", true)) 47412 else known
            if (!pairing) _peers.value.firstOrNull { it.id == headers["x-melo-device"] }?.let { p ->
                val ip = callerIp
                val port = portFor(p.platform, p.port)
                if (ip != null && (ip != p.ip || port != p.port)) savePeer(p.copy(ip = ip, port = port))
            }
            fun sealed(o: String) = respond(out, 200, SyncProtocol.seal(o.toByteArray(), key), "application/x-melodyx")
            when {
                method == "GET" && path == "/v1/etat" -> respond(out, 200, JSONObject(me(app).toString()).put("version", SyncProtocol.VERSION).toString().toByteArray(), "application/json")
                method == "POST" && path == "/v1/jumeler" -> {
                    val d = JSONObject(String(SyncProtocol.open(body, key))).getJSONObject("device")
                    val pf = d.optString("platform")
                    savePeer(Peer(d.getString("id"), d.optString("name", "Appareil"), pf, SyncProtocol.b64url(key), ip = callerIp, port = portFor(pf, null)))
                    endPairing()
                    sealed(JSONObject().put("device", me(app)).toString())
                }
                method == "POST" && path == "/v1/synchro" -> {
                    val theirs = JSONObject(String(SyncProtocol.open(body, key)))
                    val merged = Merge.backups(Backup.snapshot(), theirs, app)
                    Merge.apply(merged, app)
                    note("Synchronisé avec ${theirs.optJSONObject("device")?.optString("name") ?: "un appareil"}")
                    // Synchronisation reçue de l'autre appareil : elle compte comme réussie
                    _peers.value.firstOrNull { it.id == headers["x-melo-device"] }?.let { p ->
                        savePeer(p.copy(lastSync = System.currentTimeMillis()))
            empreintes[p.id] = empreinte()
                        setState(p.id, State.Ok(System.currentTimeMillis(), "synchronisé par ${p.name}"))
                    }
                    sealed(merged.toString())
                }
                method == "POST" && path == "/v1/telecharger" -> {
                    // Un autre appareil (iPhone) demande ces titres : téléchargés ici, envoyés à la synchronisation suivante
                    val a = JSONArray(String(SyncProtocol.open(body, key)))
                    var n = 0
                    // Déjà ici (ou déjà en file) : rien à retélécharger, l'autre le recevra à la synchronisation
                    if (!sendTo) return respond(out, 200, SyncProtocol.seal(JSONObject().put("enFile", 0).toString().toByteArray(), key))
                    val have = app.downloads.downloadedIds.value
                    val queued = app.downloads.items.value.filter { it.isActive }.map { it.track.id }.toSet()
                    val songs = songIndex()
                    for (i in 0 until a.length()) {
                        val o = a.getJSONObject(i)
                        val id = o.optString("id").takeIf { it.isNotBlank() && !it.startsWith("local:") && it !in have && it !in queued } ?: continue
                        if (songs.has(o.optString("title"), o.optString("artist"), o.optLong("dur"))) continue
                        app.downloads.enqueue(Track(id, Endpoints.watch(id), o.optString("title"), o.optString("artist"),
                            o.optLong("dur"), o.optString("thumb").ifBlank { null }))
                        n++
                    }
                    note("$n titre(s) demandé(s) par un autre appareil")
                    sealed(JSONObject().put("enFile", n).toString())
                }
                method == "GET" && path == "/v1/morceaux" -> sealed(JSONArray().apply { if (sendTo) manifest().forEach { put(it.toJson()) } }.toString())
                method == "POST" && path == "/v1/souhaits" -> {
                    val a = JSONArray(String(SyncProtocol.open(body, key)))
                    val ids = if (receiveFrom) wanted((0 until a.length()).map { TrackInfo.fromJson(a.getJSONObject(it)) }).map { it.id } else emptyList()
                    sealed(JSONArray(ids).toString())
                }
                method == "GET" && path.startsWith("/v1/morceaux/") -> {
                    val id = path.removePrefix("/v1/morceaux/")
                    if (!sendTo) return respond(out, 403, "Envoi coupé".toByteArray())
                    val accept = target.substringAfter("formats=", "").substringBefore('&').split(',').filter { it.isNotBlank() }
                    val t = manifest().firstOrNull { it.id == id }
                    val uri = uriOf(id)
                    if (t == null || uri == null) return respond(out, 404, "Absent".toByteArray())
                    if (accept.isNotEmpty() && t.ext !in accept) {
                        // L'autre ne lit pas ce format (iPhone et Opus) : converti en M4A avec FFmpeg, gardé en cache
                        if ("m4a" !in accept) return respond(out, 404, "Format impossible".toByteArray())
                        val m4a = toM4a(id, uri) ?: return respond(out, 404, "Conversion impossible".toByteArray())
                        val name = java.net.URLEncoder.encode(t.name.substringBeforeLast('.') + ".m4a", "UTF-8").replace("+", "%20")
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nX-Melo-Name: $name\r\nContent-Length: ${m4a.length()}\r\nConnection: close\r\n\r\n".toByteArray())
                        m4a.inputStream().use { it.copyTo(out) }
                        out.flush()
                        return
                    }
                    val name = java.net.URLEncoder.encode(t.name, "UTF-8").replace("+", "%20")
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nX-Melo-Name: $name\r\nContent-Length: ${t.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    app.contentResolver.openInputStream(uri)!!.use { it.copyTo(out) }
                    out.flush()
                }
                method == "PUT" && path.startsWith("/v1/morceaux/") -> {
                    val info = headers["x-melo-info"]?.let { SyncProtocol.fromB64url(it) }?.let { TrackInfo.fromJson(JSONObject(String(it))) }
                        ?: return respond(out, 400, ByteArray(0))
                    val f = tmp ?: File(app.cacheDir, "sync-in-${System.nanoTime()}").also { it.writeBytes(body) }
                    val ok2 = receiveFrom && kotlinx.coroutines.runBlocking { receive(info, f) }
                    f.delete()
                    respond(out, if (ok2) 201 else 409, ByteArray(0))
                }
                else -> respond(out, 404, ByteArray(0))
            }
        } finally {
            tmp?.delete()
        }
    }

    private fun respond(out: OutputStream, code: Int, body: ByteArray, type: String = "text/plain; charset=utf-8") {
        val reason = when (code) { 200 -> "OK"; 201 -> "Created"; 401 -> "Unauthorized"; 404 -> "Not Found"; 409 -> "Conflict"; else -> "Error" }
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body)
        out.flush()
    }

    // ---------------------------------------------------------------- Divers

    private fun setState(id: String, s: State) { _states.value = _states.value + (id to s) }

    private fun note(line: String) {
        val t = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.FRANCE).format(java.util.Date())
        _log.value = (listOf("$t  $line") + _log.value).take(50)
    }

    private fun loadPeers(): List<Peer> = runCatching {
        val a = JSONArray(peersFile.readText()); (0 until a.length()).map { Peer.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun persistPeers() { runCatching { peersFile.writeText(JSONArray().apply { _peers.value.forEach { put(it.toJson()) } }.toString()) } }

    private fun wifiIp(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is java.net.Inet4Address }?.hostAddress
    }.getOrNull()

    companion object {
        /** Cet appareil (identifiant stable, nom, « Android »). */
        fun me(app: MeloApp): JSONObject {
            val sp = app.getSharedPreferences("melo_sync", Context.MODE_PRIVATE)
            val id = sp.getString("deviceId", null) ?: java.util.UUID.randomUUID().toString().also { sp.edit().putString("deviceId", it).apply() }
            val name = sp.getString("deviceName", null) ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
            return JSONObject().put("id", id).put("name", name).put("platform", "Android")
        }
    }
}
