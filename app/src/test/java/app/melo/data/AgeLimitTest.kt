package app.melo.data

import app.melo.net.NetworkDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo

/** Clip soumis à une limite d'âge : refusé par YouTube, sa version audio est trouvée et lisible. */
class AgeLimitTest {
    @Test
    fun versionAudioDUnClipLimite() {
        assumeTrue(System.getenv("MELO_LIVE") == "1")
        NewPipe.init(NetworkDownloader, Localization("fr", "FR"), ContentCountry("FR"))
        val clip = Track("6kLq3WMV1nU", "https://www.youtube.com/watch?v=6kLq3WMV1nU", "Dedication To My Ex (Miss That)", "Lloyd", 0, null)
        val refus = runCatching { StreamInfo.getInfo(ServiceList.YouTube, clip.url) }.exceptionOrNull()
        println("Clip : ${refus?.javaClass?.simpleName} / ${refus?.message} / cause ${refus?.cause?.message}")
        assertTrue(refus is ContentNotAvailableException)
        // Le chemin réel de la lecture : le flux du clip, résolu par sa version audio
        val url = kotlinx.coroutines.runBlocking { YouTubeRepo.audioStreamUrl(clip) }
        println("Flux : ${url.take(60)}…")
        assertTrue(url.startsWith("https://"))
        val alt = PlaylistImport.audioVersion(clip)
        assertNotNull(alt)
        println("Version audio : ${alt!!.id} « ${alt.title} » — ${alt.artist} (${alt.durationSec} s)")
        assertNotEquals(clip.id, alt.id)
        assertTrue(alt.artist.lowercase().contains("lloyd"))
        val info = StreamInfo.getInfo(ServiceList.YouTube, alt.url)
        assertTrue(info.audioStreams.isNotEmpty())
        assertEquals(alt.id, info.id)
        // Lecture par identifiant seul : titre et artiste tels que les donne la fiche oEmbed
        val oembed = clip.copy(title = "Lloyd - Dedication To My Ex (Miss That) (Lyric Video) ft. André 3000, Lil Wayne",
            artist = YouTubeRepo.cleanArtist("LloydVEVO"))
        val alt2 = PlaylistImport.audioVersion(oembed)
        println("Par oEmbed : ${alt2?.id} « ${alt2?.title} »")
        assertNotNull(alt2)
    }
}
