package app.melo.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.melo.MeloApp
import app.melo.R
import app.melo.net.Endpoints

/**
 * Page de connexion Google intégrée (facultative).
 *
 * En mode vérification ([EXTRA_VERIFY_URL]) : ouvre la vidéo refusée par YouTube pour que
 * l'utilisateur passe la vérification « robot » (ou se connecte), puis reprend les téléchargements
 * avec les cookies obtenus.
 */
class LoginActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var verify = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val account = (application as MeloApp).account
        val verifyUrl = intent.getStringExtra(EXTRA_VERIFY_URL)
        verify = verifyUrl != null
        if (verify) title = getString(R.string.verify_title)

        web = WebView(this)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // Google refuse les WebView qui s'annoncent comme telles (« ; wv »)
            userAgentString = WebSettings.getDefaultUserAgent(this@LoginActivity).replace("; wv", "")
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (verify) return // l'utilisateur dit lui-même quand c'est fait
                val host = android.net.Uri.parse(url).host.orEmpty()
                if (host.endsWith(Endpoints.COOKIE_DOMAIN.trimStart('.'))) {
                    CookieManager.getInstance().flush()
                    if (account.captureSession()) {
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            }
        }

        val root = if (!verify) web else LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(Button(this@LoginActivity).apply {
                text = getString(R.string.verify_done)
                gravity = Gravity.CENTER
                setOnClickListener { finishVerification() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        if (savedInstanceState == null) web.loadUrl(verifyUrl ?: Endpoints.ACCOUNT_LOGIN) else web.restoreState(savedInstanceState)
    }

    /** Vérification terminée : cookies gardés pour yt-dlp, et la file repart tout de suite. */
    private fun finishVerification() {
        val app = application as MeloApp
        CookieManager.getInstance().flush()
        val wasLoggedIn = app.account.loggedIn.value
        app.account.captureVerification()
        app.downloads.retryYoutubeNow()
        setResult(if (!wasLoggedIn && app.account.loggedIn.value) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Navigation retour dans la page web")
    override fun onBackPressed() {
        when {
            web.canGoBack() -> web.goBack()
            verify -> finishVerification()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_VERIFY_URL = "verify_url"

        fun verifyIntent(context: Context, url: String) =
            Intent(context, LoginActivity::class.java).putExtra(EXTRA_VERIFY_URL, url)
    }
}
