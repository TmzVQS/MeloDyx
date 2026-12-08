package app.melo.net

import okhttp3.CompressionInterceptor
import okhttp3.Gzip
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.brotli.Brotli
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.util.concurrent.TimeUnit

/** Client HTTP unique : pas de cookies persistants, pas de cache disque. */
object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(CompressionInterceptor(Brotli, Gzip))
            .build()
    }
}

/**
 * Passerelle réseau exigée par NewPipe Extractor (même logique que le
 * `DownloaderImpl` de NewPipe, sans cookies de compte).
 */
object NetworkDownloader : Downloader() {

    override fun execute(request: Request): Response {
        val body = request.dataToSend()?.toRequestBody()
        val builder = okhttp3.Request.Builder()
            .method(request.httpMethod(), body)
            .url(request.url())
            .header("User-Agent", UserAgents.DESKTOP_FIREFOX)

        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }

        // YouTube répond parfois 5xx ou coupe la connexion un instant : deux nouvelles tentatives
        var attempt = 0
        while (true) {
            try {
                Http.client.newCall(builder.build()).execute().use { response ->
                    if (response.code == 429) {
                        throw ReCaptchaException("Trop de requêtes", request.url())
                    }
                    if (response.code >= 500 && attempt < 2) return@use null
                    val text = response.body.string()
                    Response(
                        response.code,
                        response.message,
                        response.headers.toMultimap(),
                        text,
                        response.request.url.toString(),
                    )
                }?.let { return it }
            } catch (e: java.io.IOException) {
                if (attempt >= 2) throw e
            }
            attempt++
            Thread.sleep(600L * attempt)
        }
    }
}
