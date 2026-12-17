package app.melo

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.melo.sync.SongIndex
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Grosse synchronisation : comparer 2 400 titres pour chaque morceau reçu ne doit pas gonfler la mémoire native
 * (les expressions régulières recompilées à chaque titre avaient fait monter MéloDyx à près de 3 Go).
 */
@RunWith(AndroidJUnit4::class)
class SyncMemoryTest {
    private fun rssAnonMo(): Long = File("/proc/self/status").readLines().first { it.startsWith("RssAnon") }.filter { it.isDigit() }.toLong() / 1024

    @Test fun indexDesTitresLeger() {
        val titres = List(2400) { Triple("Été n° $it (Remastered) [Official Video]", "Artiste ${it % 300}, Invité", 200L + it % 60) }
        val avant = rssAnonMo()
        var pic = avant
        val t0 = System.nanoTime()
        repeat(25) {
            assertTrue(SongIndex(titres).has("Été n° 7", "Artiste 7, Invité", 207L))
            pic = maxOf(pic, rssAnonMo())
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        android.util.Log.i("SyncMemoryTest", "avant=$avant Mo pic=$pic Mo, 25 index en $ms ms")
        assertTrue("mémoire : +${pic - avant} Mo", pic - avant < 150)
    }
}
