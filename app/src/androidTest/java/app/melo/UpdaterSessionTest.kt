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
        assertEquals(0, installer.mySessions.size)
    }
}
