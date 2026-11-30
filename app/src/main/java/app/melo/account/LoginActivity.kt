package app.melo.account

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.melo.MeloApp
import app.melo.net.Endpoints

/** Page de connexion Google intégrée (facultative). */
class LoginActivity : ComponentActivity() {

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val account = (application as MeloApp).account

        web = WebView(this)
        ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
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
        setContentView(web)
        if (savedInstanceState == null) web.loadUrl(Endpoints.ACCOUNT_LOGIN) else web.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Navigation retour dans la page web")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
