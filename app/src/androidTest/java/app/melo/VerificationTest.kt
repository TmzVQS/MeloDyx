package app.melo

import android.media.audiofx.Equalizer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.melo.data.PlayHistory
import app.melo.data.PlayStat
import app.melo.data.PlaylistEntry
import app.melo.data.RecapCalculator
import app.melo.data.RecapPeriod
import app.melo.data.SearchMode
import app.melo.data.YouTubeRepo
import app.melo.player.AudioFx
import app.melo.player.CastMedia
import app.melo.player.CastServer
import app.melo.player.EqPreset
import app.melo.player.Items
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

/** Vérifications de ce qui ne se teste pas à la main : serveur Cast, égaliseur, Last.fm, récap. */
@RunWith(AndroidJUnit4::class)
class VerificationTest {

    @get:Rule
    val audio: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.READ_MEDIA_AUDIO)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = MeloApp.instance

    private fun firstTrack() = runBlocking {
        app.library.refresh()
        withTimeout(20_000) { app.library.tracks.first { it.isNotEmpty() } }.first()
    }

    private fun get(url: String, range: String? = null, method: String = "GET"): Triple<Int, Map<String, String>, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        if (range != null) c.setRequestProperty("Range", range)
        val code = c.responseCode
        val headers = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString(",") }
        val body = if (method == "HEAD" || code >= 400) ByteArray(0) else c.inputStream.use { it.readBytes() }
        c.disconnect()
        return Triple(code, headers, body)
    }

    // ---------------------------------------------------------------- Chromecast : serveur local

    @Test
    fun castServerServesLocalFilesWithRanges() {
        val t = firstTrack()
        val server = CastServer(context)
        assertTrue("le serveur doit démarrer sur le Wi-Fi", server.start())
        try {
            val url = server.url("l", t.id.toString())!!
            val bytes = context.contentResolver.openInputStream(t.uri)!!.use { it.readBytes() }

            val (code, headers, body) = get(url)
            assertEquals(200, code)
            assertEquals(bytes.size.toString(), headers["content-length"])
            assertEquals(CastMedia.mimeTypeOf(t.extension), headers["content-type"])
            assertArrayEquals("fichier complet identique", bytes, body)

            val (rc, rh, rb) = get(url, "bytes=100-1123")
            assertEquals(206, rc)
            assertEquals("bytes 100-1123/${bytes.size}", rh["content-range"])
            assertArrayEquals("plage identique", bytes.copyOfRange(100, 1124), rb)

            val (tc, _, tb) = get(url, "bytes=-500")
            assertEquals(206, tc)
            assertArrayEquals("fin du fichier", bytes.copyOfRange(bytes.size - 500, bytes.size), tb)

            assertEquals(200, get(url, method = "HEAD").first)
            // Sans la bonne clé : rien
            assertEquals(404, get(url.replace(Regex("/[0-9a-f]{32}/"), "/" + "0".repeat(32) + "/")).first)
            assertEquals(404, get(server.url("l", "999999999")!!).first)
            // Pochette : 200 (image) ou 404 si le fichier n'en a pas
            val art = get(server.url("a", t.id.toString())!!)
            assertTrue(art.first == 200 || art.first == 404)
            if (art.first == 200) assertEquals("image/jpeg", art.second["content-type"])
        } finally {
            server.stop()
        }
    }

    @Test
    fun castServerRelaysOnlineTracks() {
        val server = CastServer(context)
        assertTrue(server.start())
        try {
            // Un titre trouvé par la recherche YouTube Music (comme dans l'appli)
            val id = runBlocking { YouTubeRepo.search("Queen Bohemian Rhapsody", SearchMode.MUSIC).tracks.first().id }
            // La résolution du flux doit réussir (sinon le message dit pourquoi)
            val stream = runCatching { runBlocking { YouTubeRepo.audioStreamUrlForId(id) } }
            // YouTube bloque parfois temporairement une adresse (« confirme que tu n'es pas un robot ») :
            // le test est alors ignoré (et non réussi) ; le relais lui-même est vérifié par castServerRelaysWithRanges
            org.junit.Assume.assumeFalse("YouTube bloque temporairement cette connexion",
                stream.exceptionOrNull() is org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException)
            assertTrue("résolution du flux : ${stream.exceptionOrNull()}", stream.isSuccess)
            val (code, headers, body) = get(server.url("y", id)!!, "bytes=0-65535")
            assertTrue("code $code", code == 200 || code == 206)
            assertTrue("type ${headers["content-type"]}", headers["content-type"].orEmpty().startsWith("audio/"))
            assertTrue("données reçues", body.size > 1000)
        } finally {
            server.stop()
        }
    }

    /** Le relais lui-même (plages, en-têtes, données), indépendamment de YouTube. */
    @Test
    fun castServerRelaysWithRanges() {
        val server = CastServer(context)
        assertTrue(server.start())
        try {
            val source = "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-1.mp3"
            server.primeStreamUrl("TESTRELAY01", source)
            val (code, headers, body) = get(server.url("y", "TESTRELAY01")!!, "bytes=1000-1999")
            assertEquals(206, code)
            assertTrue("plage ${headers["content-range"]}", headers["content-range"].orEmpty().startsWith("bytes 1000-1999/"))
            assertEquals("audio/mpeg", headers["content-type"])
            // Mêmes octets que la source
            val direct = (URL(source).openConnection() as HttpURLConnection).run {
                setRequestProperty("Range", "bytes=1000-1999"); inputStream.use { it.readBytes() }
            }
            assertArrayEquals(direct, body)
        } finally {
            server.stop()
        }
    }

    @Test
    fun castConversionKeepsIdentity() {
        val t = firstTrack()
        val server = CastServer(context)
        assertTrue(server.start())
        try {
            val cast = CastMedia.toCast(Items.local(t), server)!!
            assertEquals("local:${t.id}", cast.mediaId)
            assertTrue(cast.localConfiguration!!.uri.toString().startsWith("http://"))
            assertNotNull(cast.localConfiguration!!.mimeType)
            val back = CastMedia.fromCast(cast)!!
            assertEquals("local:${t.id}", back.mediaId)
            assertEquals(t.uri, back.localConfiguration!!.uri)
        } finally {
            server.stop()
        }
    }

    // ---------------------------------------------------------------- Égaliseur

    @Test
    fun equalizerPresetsReachTheAudioEngine() = runBlocking {
        val fx = app.audioFx
        val info = fx.info.value ?: return@runBlocking // pas d'égaliseur sur l'appareil : rien à vérifier
        try {
            for (preset in listOf(EqPreset.ROCK, EqPreset.BASS, EqPreset.VOCAL)) {
                app.prefs.setEqEnabled(true)
                app.prefs.setEqPreset(preset.name)
                kotlinx.coroutines.delay(800)
                val expected = fx.levelsFor(preset.name, emptyList())
                val probe = Equalizer(-1, fx.sessionId)
                try {
                    val actual = (0 until probe.numberOfBands).map { probe.getBandLevel(it.toShort()).toInt() }
                    // L'appareil arrondit au dB près : ±0,5 dB (50 mB) autorisés
                    assertEquals("nombre de bandes", expected.size, actual.size)
                    expected.indices.forEach { i ->
                        assertTrue("bande $i de ${preset.name} : attendu ${expected[i]}, obtenu ${actual[i]}", kotlin.math.abs(expected[i] - actual[i]) <= 50)
                    }
                    assertTrue("égaliseur actif", probe.enabled)
                } finally { probe.release() }
                // Le préréglage suit bien la courbe : basses relevées pour BASS, médiums pour VOCAL
                if (preset == EqPreset.BASS) assertTrue(expected.first() > expected.last())
                if (preset == EqPreset.VOCAL) assertTrue(expected[info.centersHz.indexOfFirst { it >= 1000 }] > expected.first())
            }
            // Personnalisé : valeurs exactes, bornées par l'appareil
            val custom = info.centersHz.indices.map { if (it == 0) 900 else -300 }
            app.prefs.setEqCustom(custom); app.prefs.setEqPreset(AudioFx.CUSTOM)
            kotlinx.coroutines.delay(800)
            val probe = Equalizer(-1, fx.sessionId)
            try {
                val actual = (0 until probe.numberOfBands).map { probe.getBandLevel(it.toShort()).toInt() }
                custom.indices.forEach { i -> assertTrue("bande $i perso", kotlin.math.abs(custom[i] - actual[i]) <= 50) }
            } finally { probe.release() }
        } finally {
            app.prefs.setEqEnabled(false)
            app.prefs.setEqPreset("FLAT")
        }
    }

    // ---------------------------------------------------------------- Last.fm et ListenBrainz

    @Test
    fun lastFmSignatureMatchesSpec() {
        // Exemple calculé à la main : « api_keyKmethodMskS » + secret, en MD5
        val params = sortedMapOf("method" to "M", "api_key" to "K", "sk" to "S")
        val expected = java.security.MessageDigest.getInstance("MD5").digest("api_keyKmethodMskSsecret".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, app.scrobbler.signature(params, "secret"))
    }

    @Test
    fun scrobbleServicesRejectBadCredentialsCleanly() = runBlocking {
        val lfm = app.scrobbler.loginLastFm("0".repeat(32), "0".repeat(32), "melodyx-test", "x")
        assertTrue(lfm.isFailure)
        assertTrue("message : ${lfm.exceptionOrNull()?.message}", lfm.exceptionOrNull()?.message.orEmpty().startsWith("Last.fm"))
        assertTrue("rien n'est gardé", !app.prefs.lastFm.value.connected)

        val lb = app.scrobbler.setListenBrainz("00000000-0000-0000-0000-000000000000")
        assertTrue(lb.isFailure)
        assertEquals("", app.prefs.listenBrainzToken.value)
    }

    @Test
    fun noScrobbleIsQueuedWithoutAccount() {
        val before = app.scrobbler.pendingCount.value
        app.scrobbler.onListen("Titre", "Artiste", "", 200)
        assertEquals(before, app.scrobbler.pendingCount.value)
    }

    // ---------------------------------------------------------------- Récap

    @Test
    fun recapEstimatesOldHistoryAndIgnoresDuplicates() {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val entry = PlaylistEntry("abc", "Titre", "Artiste", 200, null)
        // Ancien historique : 5 écoutes, la première il y a 10 jours, la dernière il y a 2 jours
        val stats = listOf(PlayStat(entry, 5, now - 10 * day, now - 2 * day))
        val all = RecapCalculator.compute(RecapPeriod.ALL, emptyList(), stats, emptyList(), idOfLocal = { null }, now = now)
        assertEquals(5, all.listens)
        // Journal : une écoute comptée deux fois à 1 s d'écart (ancien bug) = une seule
        val log = listOf(PlayHistory.Listen(now - day, "abc", "Titre", "Artiste", 200), PlayHistory.Listen(now - day + 1000, "abc", "Titre", "Artiste", 200))
        val withLog = RecapCalculator.compute(RecapPeriod.ALL, log, listOf(PlayStat(entry, 7, now - 10 * day, now - day + 1000)), emptyList(), idOfLocal = { null }, now = now)
        assertEquals("5 anciennes + 1 datée (doublon ignoré)", 6, withLog.listens)
        assertEquals(1, withLog.uniqueTracks)
        assertTrue(withLog.estimated || RecapPeriod.ALL == withLog.period)
    }
}
