package app.melo

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.melo.data.PlayHistory
import app.melo.data.PlaylistEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Effacer l'historique par période : seules les écoutes récentes partent, les totaux suivent. */
@RunWith(AndroidJUnit4::class)
class HistoryClearTest {

    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "history-test").apply { deleteRecursively(); mkdirs() }
    // Dossier à part : les vraies données de l'appli ne sont pas touchées
    private val ctx = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getFilesDir(): File = dir
    }

    private fun entry(id: String) = PlaylistEntry(id, "Titre $id", "Artiste", 200, null)

    private fun waitLog(h: PlayHistory, n: Int) {
        val end = System.currentTimeMillis() + 3000
        while (h.listens().size < n && System.currentTimeMillis() < end) Thread.sleep(20)
    }

    @Test fun clearsOnlyRecentListens() {
        val h = PlayHistory(ctx, CoroutineScope(SupervisorJob() + Dispatchers.IO))
        val now = System.currentTimeMillis()
        h.record(entry("A"), now - 2 * 86_400_000L)
        h.record(entry("A"), now - 10 * 60_000L)
        h.record(entry("B"), now - 5 * 60_000L)
        waitLog(h, 3)
        assertEquals(2, h.countSince(now - 3_600_000L))

        assertEquals(2, h.clearSince(now - 3_600_000L))

        assertEquals(1, h.listens().size)
        val a = h.stats.value["A"]!!
        assertEquals(1, a.count)
        assertEquals(now - 2 * 86_400_000L, a.lastPlayed)
        assertNull("B n'a plus d'écoute : il disparaît", h.stats.value["B"])
        // Rien de plus récent : effacer encore ne fait rien
        assertEquals(0, h.clearSince(now - 3_600_000L))
        // Tout effacer
        assertEquals(1, h.clearSince(0L))
        assertEquals(0, h.stats.value.size)
    }
}
