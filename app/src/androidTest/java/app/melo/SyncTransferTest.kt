package app.melo

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.melo.sync.Peer
import app.melo.sync.SyncProtocol
import app.melo.sync.TrackInfo
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Échange complet avec un faux appareil jumelé : un morceau reçu, un morceau envoyé (contenu et signature vérifiés),
 * puis analyse du volume. Écrit dans Musique/MéloDyx : seulement sur un émulateur.
 */
@RunWith(AndroidJUnit4::class)
class SyncTransferTest {
    private val app get() = MeloApp.instance

    private fun wav(freq: Double, sec: Int): ByteArray {
        val n = 44100 * sec
        val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(44100).putInt(88200).putShort(2).putShort(16).put("data".toByteArray()).putInt(n * 2)
        for (i in 0 until n) b.putShort((sin(2 * PI * freq * i / 44100) * 8000).toInt().toShort())
        return b.array()
    }

    @Test fun recevoirEtEnvoyer() = runBlocking {
        assumeTrue(android.os.Build.HARDWARE in listOf("ranchu", "goldfish"))
        val essai = System.currentTimeMillis()
        val sien = wav(440.0, 40); val mien = wav(660.0, 30)
        val f = File(app.cacheDir, "mien.wav").apply { writeBytes(mien) }
        app.library.importAudio(f, "envoi-$essai.wav", "audio/wav")
        f.delete()
        attendre("morceau local visible") { app.library.tracks.value.any { it.displayName == "envoi-$essai.wav" } }

        val key = SyncProtocol.newKey()
        var recu: ByteArray? = null
        var erreur: String? = null
        val s = ServerSocket(0)
        Thread {
            while (true) runCatching {
                s.accept().use { c ->
                    val input = c.getInputStream().buffered()
                    val head = StringBuilder(); while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                    val lines = head.split("\r\n"); val (method, target) = lines[0].split(' ')
                    val h = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                    val body = ByteArray(h["content-length"]?.toInt() ?: 0); java.io.DataInputStream(input).readFully(body)
                    val sha = SyncProtocol.sha256Hex(body)
                    if (h["x-body-sha256"] != sha) erreur = "empreinte fausse : $method $target"
                    if (SyncProtocol.signature(key, method, target, h["x-melo-time"].orEmpty(), sha) != h["x-melo-sig"]) erreur = "signature fausse : $method $target"
                    var name = ""
                    val rep = when {
                        target == "/v1/jumeler" -> SyncProtocol.seal(JSONObject().put("device", JSONObject().put("id", "faux").put("name", "Faux").put("platform", "Essai")).toString().toByteArray(), key)
                        target == "/v1/synchro" -> body
                        target == "/v1/morceaux" -> SyncProtocol.seal(JSONArray().put(TrackInfo("essai$essai", "recu-$essai.wav", sien.size.toLong(),
                            "Recu $essai", "Essai", "", 0, 40, "wav", 1).toJson()).toString().toByteArray(), key)
                        target == "/v1/souhaits" -> {
                            val a = JSONArray(String(SyncProtocol.open(body, key)))
                            val ids = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.getString("name") == "envoi-$essai.wav" }.map { it.getString("id") }
                            SyncProtocol.seal(JSONArray(ids).toString().toByteArray(), key)
                        }
                        method == "GET" -> { name = "recu-$essai.wav"; sien }
                        method == "PUT" -> { recu = body; ByteArray(0) }
                        else -> ByteArray(0)
                    }
                    val o = ByteArrayOutputStream()
                    o.write("HTTP/1.1 200 OK\r\nContent-Length: ${rep.size}\r\n${if (name.isNotEmpty()) "X-Melo-Name: $name\r\n" else ""}Connection: close\r\n\r\n".toByteArray())
                    o.write(rep); c.getOutputStream().write(o.toByteArray()); c.getOutputStream().flush()
                }
            }
        }.apply { isDaemon = true }.start()

        try {
            assertNull(app.sync.pair(Peer.pairingLink(JSONObject().put("id", "faux").put("name", "Faux").put("platform", "Essai"), "127.0.0.1", "127.0.0.1", s.localPort, key)))
            attendre("morceau envoyé") { recu != null }
            attendre("morceau reçu") { app.library.tracks.value.any { it.displayName == "recu-$essai.wav" } }
            assertNull(erreur)
            assertTrue("contenu envoyé intact", mien.contentEquals(recu))
            val t = app.library.tracks.value.first { it.displayName == "recu-$essai.wav" }
            assertTrue("contenu reçu intact", sien.contentEquals(app.contentResolver.openInputStream(t.uri)!!.use { it.readBytes() }))
            attendre("volume analysé", 90) { app.loudness.infoFor(t) != null }
            assertEquals(-15.5, app.loudness.infoFor(t)!!.lufs, 1.5)
            assertEquals(0.244, app.loudness.infoFor(t)!!.peak, 0.02)
            attendre("analyse finie") { app.loudness.pending.value == 0 }
            attendre("cache vidé : ${app.cacheDir.list()!!.toList()}", 10) { app.cacheDir.list()!!.none { it.startsWith("sync-") && it.endsWith(".part") || it.startsWith("ffmpeg") } }
        } finally { app.sync.forget("faux"); s.close() }
    }

    private fun attendre(quoi: String, sec: Int = 40, ok: () -> Boolean) {
        val fin = System.currentTimeMillis() + sec * 1000
        while (!ok()) { if (System.currentTimeMillis() > fin) throw AssertionError("délai dépassé : $quoi · ${app.sync.states.value} · ${app.sync.log.value}"); Thread.sleep(300) }
    }
}
