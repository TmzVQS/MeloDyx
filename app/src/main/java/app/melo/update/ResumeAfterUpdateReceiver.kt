package app.melo.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.melo.MeloApp
import app.melo.download.ImportQueue

/**
 * Juste après une mise à jour de MéloDyx : les téléchargements et imports qui
 * étaient en cours reprennent tout seuls, sans avoir à rouvrir l'appli.
 */
class ResumeAfterUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as MeloApp
        app.downloads.resumePending()
        ImportQueue.resume(app)
    }
}
