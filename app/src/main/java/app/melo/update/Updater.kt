package app.melo.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import app.melo.BuildConfig
import app.melo.net.Endpoints
import app.melo.net.Http
import app.melo.net.UserAgents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Mises à jour de Mélo depuis les releases GitHub du dépôt public
 * (`meloUpdateRepo` dans gradle.properties). Aucun compte ni jeton :
 * une simple lecture de la dernière release, puis l'installation par Android.
 */
class Updater(private val context: Context) {

    data class Release(val version: String, val notes: String, val apkUrl: String, val sizeBytes: Long)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data object Installing : State
        data class Error(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    val enabled: Boolean get() = BuildConfig.UPDATE_REPO.isNotBlank()

    suspend fun check() = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext
        _state.value = State.Checking
        _state.value = try {
            val json = Http.client.newCall(
                Request.Builder().url(Endpoints.latestRelease(BuildConfig.UPDATE_REPO))
                    .header("User-Agent", UserAgents.DESKTOP_FIREFOX)
                    .header("Accept", "application/vnd.github+json")
                    .build()
            ).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                JSONObject(r.body.string())
            }
            val version = json.getString("tag_name").removePrefix("v")
            if (compare(version, BuildConfig.VERSION_NAME) <= 0) {
                State.UpToDate
            } else {
                val assets = json.getJSONArray("assets")
                val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .filter { it.getString("name").endsWith(".apk") }
                // Le premier ABI pris en charge par le téléphone, sinon le plus courant
                val abi = Build.SUPPORTED_ABIS.firstOrNull { a -> apks.any { it.getString("name").contains(a) } }
                val asset = apks.firstOrNull { abi != null && it.getString("name").contains(abi) }
                    ?: error("Aucun APK pour cet appareil")
                State.Available(
                    Release(version, json.optString("body"), asset.getString("browser_download_url"), asset.optLong("size"))
                )
            }
        } catch (t: Throwable) {
            State.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    /** Télécharge l'APK puis demande à Android de l'installer (confirmation de l'utilisateur). */
    suspend fun downloadAndInstall(release: Release) = withContext(Dispatchers.IO) {
        try {
            _state.value = State.Downloading(release, 0f)
            val file = File(context.cacheDir, "update/melo.apk").apply { parentFile?.mkdirs(); delete() }
            Http.client.newCall(Request.Builder().url(release.apkUrl).header("User-Agent", UserAgents.DESKTOP_FIREFOX).build())
                .execute().use { r ->
                    if (!r.isSuccessful) error("HTTP ${r.code}")
                    val total = r.body.contentLength().takeIf { it > 0 } ?: release.sizeBytes
                    r.body.byteStream().use { input ->
                        file.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastEmit = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (done - lastEmit > 512 * 1024 && total > 0) {
                                    lastEmit = done
                                    _state.value = State.Downloading(release, done.toFloat() / total)
                                }
                            }
                        }
                    }
                }
            _state.value = State.Installing
            install(file)
            // Si la fenêtre de confirmation d'Android n'apparaît jamais, on ne laisse pas tourner indéfiniment
            delay(INSTALL_TIMEOUT_MS)
            if (_state.value == State.Installing) {
                _state.value = State.Error(context.getString(app.melo.R.string.update_install_stuck))
            }
        } catch (t: Throwable) {
            _state.value = State.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("melo.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }

    internal fun onInstallFailed(message: String?) {
        _state.value = State.Error(message ?: "Installation annulée")
    }

    companion object {
        private const val INSTALL_TIMEOUT_MS = 45_000L

        /** Compare deux versions « x.y.z ». */
        fun compare(a: String, b: String): Int {
            val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
            val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val d = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
                if (d != 0) return d
            }
            return 0
        }
    }
}

/** Reçoit le résultat de l'installation ; affiche la confirmation système si besoin. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                val shown = confirm != null && runCatching {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                if (!shown) (context.applicationContext as? app.melo.MeloApp)?.updater
                    ?.onInstallFailed(context.getString(app.melo.R.string.update_install_stuck))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // l'appli est relancée par le système
            else -> (context.applicationContext as? app.melo.MeloApp)?.updater
                ?.onInstallFailed(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
