package app.melo.sync

import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Synchronisation entre les MeloDyx d'une même personne (iPhone, Android, Mac, Linux, Windows), par le
 * Wi-Fi. Même protocole que MeloDyx iPhone (MeloKit) et ordinateur (MeloDyx-Desktop, src/sync.rs) : docs/SYNCHRO.md.
 */
object SyncProtocol {
    const val SERVICE_TYPE = "_melodyx._tcp."
    const val VERSION = 1
    private const val MAX_SKEW_MS = 600_000L
    private val random = SecureRandom()

    fun newKey(): ByteArray = ByteArray(32).also(random::nextBytes)

    fun b64url(d: ByteArray): String = Base64.encodeToString(d, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    fun fromB64url(s: String): ByteArray? = runCatching { Base64.decode(s, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }.getOrNull()

    fun sha256Hex(d: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(d).joinToString("") { "%02x".format(it) }

    /** HMAC-SHA256 de « MÉTHODE\nchemin?requête\nheure\nsha256 du corps », en base64url. */
    fun signature(key: ByteArray, method: String, path: String, time: String, bodySha: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return b64url(mac.doFinal("${method.uppercase()}\n$path\n$time\n$bodySha".toByteArray()))
    }

    fun timeOk(time: String, path: String = ""): Boolean {
        // Un morceau (GET/PUT /v1/morceaux/…) peut partir plus tard : transferts d'arrière-plan de l'iPhone
        val max = if (path.startsWith("/v1/morceaux/")) 24 * 3600_000L else MAX_SKEW_MS
        return time.toLongOrNull()?.let { kotlin.math.abs(System.currentTimeMillis() - it) < max } ?: false
    }

    /** AES-256-GCM : nonce (12) | données chiffrées | tag (16), comme CryptoKit et aes-gcm (Rust). */
    fun seal(plain: ByteArray, key: ByteArray): ByteArray {
        val nonce = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return nonce + c.doFinal(plain)
    }

    fun open(sealed: ByteArray, key: ByteArray): ByteArray {
        require(sealed.size > 28) { "données trop courtes" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
        return c.doFinal(sealed, 12, sealed.size - 12)
    }
}

/** Un appareil jumelé. */
data class Peer(
    val id: String,
    val name: String,
    val platform: String,
    val key: String,
    val host: String? = null,
    val ip: String? = null,
    val port: Int? = null,
    val lastSync: Long = 0L,
    /** Envoyer mes morceaux à cet appareil. */
    val send: Boolean = true,
    /** Recevoir les morceaux de cet appareil. */
    val receive: Boolean = true,
) {
    val keyBytes: ByteArray get() = SyncProtocol.fromB64url(key) ?: ByteArray(0)

    fun bases(): List<String> {
        val p = port ?: return emptyList()
        return listOfNotNull(
            ip?.takeIf { it.isNotBlank() }?.let { if (':' in it) "http://[$it]:$p" else "http://$it:$p" },
            host?.takeIf { it.isNotBlank() }?.let { "http://$it:$p" },
        )
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("platform", platform).put("key", key)
        .put("host", host ?: "").put("ip", ip ?: "").put("port", port ?: 0).put("lastSync", lastSync)
        .put("send", send).put("receive", receive)

    companion object {
        fun fromJson(o: JSONObject) = Peer(o.optString("id"), o.optString("name"), o.optString("platform"), o.optString("key"),
            o.optString("host").ifBlank { null }, o.optString("ip").ifBlank { null }, o.optInt("port").takeIf { it > 0 }, o.optLong("lastSync"),
            o.optBoolean("send", true), o.optBoolean("receive", true))

        fun pairingLink(me: JSONObject, host: String, ip: String, port: Int, key: ByteArray): String {
            fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
            return "melodyx://jumeler?n=${enc(me.optString("name"))}&id=${enc(me.optString("id"))}&pf=${enc(me.optString("platform"))}" +
                "&h=${enc(host)}&ip=${enc(ip)}&p=$port&k=${SyncProtocol.b64url(key)}&v=${SyncProtocol.VERSION}"
        }

        fun fromLink(link: String): Peer? {
            val rest = link.trim().removePrefix("melodyx://jumeler?").takeIf { it != link.trim() } ?: return null
            val q = rest.split('&').mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to java.net.URLDecoder.decode(it[1], "UTF-8") } }.toMap()
            val p = Peer(q["id"].orEmpty(), q["n"] ?: "Appareil", q["pf"].orEmpty(), q["k"].orEmpty(), q["h"], q["ip"], q["p"]?.toIntOrNull())
            return p.takeIf { it.id.isNotBlank() && it.keyBytes.size == 32 }
        }
    }
}

/** Description d'un morceau pour un autre appareil. */
data class TrackInfo(
    val id: String, val name: String, val size: Long, val title: String, val artist: String, val album: String,
    val year: Int, val dur: Long, val ext: String, val added: Long,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("size", size).put("title", title).put("artist", artist)
        .put("album", album).put("year", year).put("dur", dur).put("ext", ext).put("added", added)

    companion object {
        fun fromJson(o: JSONObject) = TrackInfo(o.optString("id"), o.optString("name"), o.optLong("size"), o.optString("title"),
            o.optString("artist"), o.optString("album"), o.optInt("year"), o.optLong("dur"), o.optString("ext"), o.optLong("added"))
    }
}


/**
 * Les morceaux d'un appareil reconnus par leur contenu (titre, artiste, durée à 3 s près) : un même son
 * n'a pas toujours le même identifiant d'un appareil à l'autre (fichiers importés, autre vidéo YouTube).
 */
class SongIndex(items: List<Triple<String, String, Long>>) {
    private val map = HashMap<String, MutableList<Long>>().apply { items.forEach { (t, a, d) -> getOrPut(key(t, a)) { mutableListOf() }.add(d) } }

    fun has(title: String, artist: String, dur: Long): Boolean {
        if (title.isBlank()) return false
        return map[key(title, artist)]?.any { kotlin.math.abs(it - dur) <= 3 || it == 0L || dur == 0L } == true
    }

    companion object {
        fun norm(s: String): String = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("\\s*[(\\[].*?[)\\]]"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        private fun key(t: String, a: String) = norm(t) + "|" + norm(a)
    }
}
