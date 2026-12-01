package app.melo.player

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import app.melo.MeloApp
import app.melo.data.YouTubeRepo
import app.melo.net.Endpoints
import app.melo.net.Http
import app.melo.net.UserAgents
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Petit serveur HTTP sur le réseau local, actif seulement pendant une diffusion Cast :
 * le Chromecast y lit les fichiers du téléphone, les pochettes et les titres en ligne
 * (relayés comme le fait le lecteur). Chaque adresse contient une clé aléatoire : rien
 * n'est lisible sans elle, et le serveur s'arrête dès la fin de la diffusion.
 */
class CastServer(private val context: Context) {

    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    @Volatile private var socket: ServerSocket? = null
    private var pool: ExecutorService? = null
    @Volatile private var host: String? = null
    private val streamUrls = ConcurrentHashMap<String, Pair<String, Long>>()
    private val requestNumber = AtomicInteger(0)

    /** Démarre le serveur sur l'adresse Wi-Fi (ou Ethernet) du téléphone. Faux si aucun réseau local. */
    fun start(): Boolean {
        if (socket != null) return true
        val ip = localAddress() ?: return false
        val s = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(0)) } }.getOrNull() ?: return false
        host = "$ip:${s.localPort}"
        socket = s
        val p = Executors.newCachedThreadPool()
        pool = p
        p.execute {
            while (!s.isClosed) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                runCatching { p.execute { handle(client) } }.onFailure { runCatching { client.close() } }
            }
        }
        return true
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
        pool?.shutdownNow()
        pool = null
        streamUrls.clear()
    }

    /** Pour les tests : fixe l'adresse du flux d'un titre (sans passer par YouTube). */
    @androidx.annotation.VisibleForTesting
    internal fun primeStreamUrl(id: String, url: String) { streamUrls[id] = url to System.currentTimeMillis() }

    /** Adresse d'un morceau du téléphone (« l »), d'une pochette (« a ») ou d'un titre en ligne (« y »). */
    fun url(kind: String, id: String): String? = host?.let { "http://$it/$token/$kind/$id" }

    // ---------------------------------------------------------------- Requêtes

    private fun handle(client: Socket) = client.use { s ->
        runCatching {
            s.soTimeout = 30_000
            val input = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = input.readLine() ?: return@runCatching
            val headers = HashMap<String, String>()
            while (true) {
                val line = input.readLine() ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty().substringBefore('?').split('/').filter { it.isNotEmpty() }
            val out = s.getOutputStream()
            // /<clé>/<type>/<identifiant>
            if ((method != "GET" && method != "HEAD") || path.size != 3 || path[0] != token) {
                status(out, 404, "Not Found"); return@runCatching
            }
            val head = method == "HEAD"
            when (path[1]) {
                "l" -> serveLocal(out, path[2].toLongOrNull(), headers["range"], head)
                "a" -> serveArtwork(out, path[2].toLongOrNull(), head)
                "y" -> serveOnline(out, path[2], headers["range"], head)
                else -> status(out, 404, "Not Found")
            }
        }
    }

    private fun status(out: OutputStream, code: Int, text: String) {
        out.write("HTTP/1.1 $code $text\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        out.flush()
    }

    private fun writeHead(out: OutputStream, code: Int, text: String, headers: Map<String, String>) {
        val sb = StringBuilder("HTTP/1.1 $code $text\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    /** « bytes=début-fin » → (début, fin incluse), bornés à la taille. */
    private fun parseRange(range: String?, length: Long): Pair<Long, Long>? {
        val r = range?.removePrefix("bytes=")?.substringBefore(',') ?: return null
        val start = r.substringBefore('-').toLongOrNull()
        val end = r.substringAfter('-', "").toLongOrNull()
        return when {
            start != null -> start to (end ?: (length - 1)).coerceAtMost(length - 1)
            end != null -> (length - end).coerceAtLeast(0) to length - 1 // « bytes=-500 » : la fin
            else -> null
        }?.takeIf { (a, b) -> a in 0..b }
    }

    private fun serveLocal(out: OutputStream, id: Long?, range: String?, head: Boolean) {
        val track = id?.let { i -> MeloApp.instance.library.tracks.value.firstOrNull { it.id == i } }
            ?: return status(out, 404, "Not Found")
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, track.id)
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: return status(out, 404, "Not Found")
        afd.use { fd ->
            val length = fd.length.takeIf { it >= 0 } ?: track.sizeBytes
            val mime = CastMedia.mimeTypeOf(track.extension)
            val r = parseRange(range, length)
            if (range != null && r == null) {
                writeHead(out, 416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$length")); return
            }
            val (start, end) = r ?: (0L to length - 1)
            val count = end - start + 1
            val headers = linkedMapOf("Content-Type" to mime, "Accept-Ranges" to "bytes", "Content-Length" to count.toString())
            if (r != null) headers["Content-Range"] = "bytes $start-$end/$length"
            writeHead(out, if (r != null) 206 else 200, if (r != null) "Partial Content" else "OK", headers)
            if (head) { out.flush(); return }
            fd.createInputStream().use { input ->
                skipFully(input, start)
                copy(input, out, count)
            }
            out.flush()
        }
    }

    private fun serveArtwork(out: OutputStream, id: Long?, head: Boolean) {
        val track = id?.let { i -> MeloApp.instance.library.tracks.value.firstOrNull { it.id == i } }
            ?: return status(out, 404, "Not Found")
        // Pochette choisie dans MéloDyx, sinon celle du fichier
        val bytes = MeloApp.instance.edits.coverFile(track.displayName)?.let { f -> runCatching { f.readBytes() }.getOrNull() }
            ?: runCatching {
                MediaMetadataRetriever().let { r ->
                    try { r.setDataSource(context, track.uri); r.embeddedPicture } finally { r.release() }
                }
            }.getOrNull()
            ?: return status(out, 404, "Not Found")
        writeHead(out, 200, "OK", mapOf("Content-Type" to "image/jpeg", "Content-Length" to bytes.size.toString()))
        if (!head) out.write(bytes)
        out.flush()
    }

    /** Titre en ligne : relayé depuis YouTube avec les mêmes requêtes que le lecteur du téléphone. */
    private fun serveOnline(out: OutputStream, id: String, range: String?, head: Boolean) {
        if (!id.matches(Regex("[A-Za-z0-9_-]{6,20}"))) return status(out, 404, "Not Found")
        val cached = streamUrls[id]?.takeIf { System.currentTimeMillis() - it.second < STREAM_URL_TTL_MS }?.first
        val streamUrl = cached ?: runCatching { runBlocking { YouTubeRepo.audioStreamUrlForId(id) } }
            .onFailure { android.util.Log.w(TAG, "Flux introuvable pour $id", it) }.getOrNull()
            ?.also { streamUrls[id] = it to System.currentTimeMillis() }
            ?: return status(out, 502, "Bad Gateway")
        val base = streamUrl.toHttpUrlOrNull() ?: return status(out, 502, "Bad Gateway")
        val isStream = base.host.endsWith(Endpoints.STREAM_HOST_SUFFIX) && base.encodedPath.startsWith(Endpoints.STREAM_PATH_PREFIX)
        val builder = Request.Builder().header("User-Agent", UserAgents.DESKTOP_FIREFOX)
        if (range != null) builder.header("Range", range)
        if (isStream) {
            val url = base.newBuilder().addQueryParameter("rn", requestNumber.incrementAndGet().toString()).build()
            builder.url(url)
            if (YoutubeParsingHelper.isWebStreamingUrl(streamUrl)) {
                builder.header("Origin", Endpoints.YOUTUBE_ORIGIN).header("Referer", Endpoints.YOUTUBE_ORIGIN + "/")
                    .header("Sec-Fetch-Dest", "empty").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Site", "cross-site")
            }
            if (YoutubeParsingHelper.isVisionOsStreamingUrl(streamUrl)) builder.header("User-Agent", YoutubeParsingHelper.getVisionOsUserAgent(null))
            builder.post(byteArrayOf(0x78, 0).toRequestBody(null))
        } else {
            builder.url(base)
        }
        Http.client.newCall(builder.build()).execute().use { r ->
            if (!r.isSuccessful) {
                // Lien expiré : le prochain essai en redemandera un
                streamUrls.remove(id)
                return status(out, r.code.takeIf { it in 400..599 } ?: 502, "Upstream")
            }
            val headers = linkedMapOf("Content-Type" to (r.header("Content-Type") ?: "audio/mp4"), "Accept-Ranges" to "bytes")
            r.header("Content-Length")?.let { headers["Content-Length"] = it }
            r.header("Content-Range")?.let { headers["Content-Range"] = it }
            writeHead(out, if (r.code == 206) 206 else 200, if (r.code == 206) "Partial Content" else "OK", headers)
            if (!head) r.body.byteStream().use { input -> copy(input, out, Long.MAX_VALUE) }
            out.flush()
        }
    }

    private fun skipFully(input: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) { if (input.read() < 0) return; left-- } else left -= skipped
        }
    }

    private fun copy(input: InputStream, out: OutputStream, max: Long) {
        val buf = ByteArray(64 * 1024)
        var left = max
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
    }

    /** Adresse IPv4 du téléphone sur le Wi-Fi (ou l'Ethernet). */
    private fun localAddress(): String? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.asSequence()
            .filter { n ->
                val caps = cm.getNetworkCapabilities(n)
                caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }
            .flatMap { n -> cm.getLinkProperties(n)?.linkAddresses.orEmpty().asSequence() }
            .map { it.address }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    private companion object {
        const val TAG = "CastServer"
        /** Un lien de flux YouTube reste valable plusieurs heures ; on le redemande après 30 min. */
        const val STREAM_URL_TTL_MS = 30L * 60 * 1000
    }
}
