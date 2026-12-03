package app.melo

import android.content.pm.PackageInstaller
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Une demande d'installation restée en attente ne bloque pas la mise à jour suivante. */
@RunWith(AndroidJUnit4::class)
class UpdaterSessionTest {
    @Test fun staleSessionsAreAbandoned() {
        val ctx = MeloApp.instance
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(ctx.packageName) }
        installer.createSession(params)
        assertTrue(installer.mySessions.isNotEmpty())
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        // Android retire la session un instant plus tard : on attend (au plus 3 s)
        val until = System.currentTimeMillis() + 3000
        while (installer.mySessions.isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
        assertEquals(0, installer.mySessions.size)
    }

    @Test fun downloadsPausedForUpdateResumeButUserPauseStays() {
        val prefs = MeloApp.instance.prefs
        val old = prefs.downloadsPaused.value
        try {
            prefs.setDownloadsPaused(false)
            prefs.pauseDownloadsForUpdate()
            assertTrue(prefs.downloadsPaused.value)
            prefs.resumeDownloadsAfterUpdate()
            assertEquals(false, prefs.downloadsPaused.value)
            // Pause choisie par l'utilisateur : la mise à jour ne la lève pas
            prefs.setDownloadsPaused(true)
            prefs.pauseDownloadsForUpdate()
            prefs.resumeDownloadsAfterUpdate()
            assertTrue(prefs.downloadsPaused.value)
        } finally {
            prefs.setDownloadsPaused(old)
        }
    }
}
