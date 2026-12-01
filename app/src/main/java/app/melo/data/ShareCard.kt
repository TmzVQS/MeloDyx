package app.melo.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import app.melo.R
import app.melo.net.Http
import app.melo.net.UserAgents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/** Partage d'un titre (lien) ou d'une ligne de paroles (carte image). */
object ShareCard {

    /** Lien YouTube Music d'un titre, s'il est connu. */
    fun musicLink(youtubeId: String?): String? = youtubeId?.let { "https://music.youtube.com/watch?v=$it" }

    /** Partage « Titre — Artiste » et le lien YouTube Music s'il existe. */
    fun shareTrack(context: Context, title: String, artist: String, youtubeId: String?) {
        val text = listOfNotNull(listOf(title, artist).filter { it.isNotBlank() }.joinToString(" — "), musicLink(youtubeId)).joinToString("\n")
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Carte 1080 × 1350 : pochette, titre et artiste, la ligne de paroles en grand.
     * Image créée dans le cache privé et partagée sans autre autorisation.
     */
    suspend fun shareLyric(context: Context, line: String, title: String, artist: String, artworkData: ByteArray?, artworkUrl: String?) {
        val file = withContext(Dispatchers.IO) {
            val art = artworkData?.let { decode(it) } ?: artworkUrl?.takeIf { it.startsWith("http") }?.let { url ->
                runCatching {
                    Http.client.newCall(Request.Builder().url(url).header("User-Agent", UserAgents.DESKTOP_FIREFOX).build())
                        .execute().use { r -> if (r.isSuccessful) decode(r.body.bytes()) else null }
                }.getOrNull()
            }
            val bmp = draw(line, title, artist, art)
            // Anciennes cartes (plus de 10 min : l'appli qui les a reçues les a déjà lues)
            val dir = File(context.cacheDir, "share").apply {
                mkdirs()
                listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 10 * 60_000 }?.forEach { it.delete() }
            }
            File(dir, "paroles-${System.currentTimeMillis()}.png").also { f ->
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
                art?.recycle()
            }
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".share", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, listOf(title, artist).filter { it.isNotBlank() }.joinToString(" — "))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.share))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun decode(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ART) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    private fun draw(line: String, title: String, artist: String, art: Bitmap?): Bitmap {
        val w = 1080; val h = 1350; val margin = 90f
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // Fond sombre dégradé (l'ambiance du lecteur)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF2A1A22.toInt(), 0xFF0B0B0F.toInt(), Shader.TileMode.CLAMP)
        })
        // Pochette (carrée, coins arrondis) et titre
        val top = 110f
        if (art != null) {
            val side = minOf(art.width, art.height)
            val src = android.graphics.Rect((art.width - side) / 2, (art.height - side) / 2, (art.width + side) / 2, (art.height + side) / 2)
            val dst = RectF(margin, top, margin + ART, top + ART)
            c.save()
            c.clipPath(Path().apply { addRoundRect(dst, 28f, 28f, Path.Direction.CW) })
            c.drawBitmap(art, src, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            c.restore()
        }
        val textLeft = if (art != null) margin + ART + 40f else margin
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 46f; typeface = Typeface.DEFAULT_BOLD }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt(); textSize = 38f }
        val textWidth = w - margin - textLeft
        c.drawText(TextUtils.ellipsize(title, titlePaint, textWidth, TextUtils.TruncateAt.END).toString(), textLeft, top + ART / 2 - 10f, titlePaint)
        c.drawText(TextUtils.ellipsize(artist, artistPaint, textWidth, TextUtils.TruncateAt.END).toString(), textLeft, top + ART / 2 + 44f, artistPaint)

        // La ligne de paroles, en grand (taille réduite si elle est longue)
        val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); typeface = Typeface.DEFAULT_BOLD }
        val box = (w - 2 * margin).toInt()
        val maxHeight = h - (top + ART + 120f) - 200f
        var size = 84f
        var layout: StaticLayout
        do {
            lyricPaint.textSize = size
            layout = StaticLayout.Builder.obtain(line, 0, line.length, lyricPaint, box)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.15f).build()
            size -= 6f
        } while (layout.height > maxHeight && size > 36f)
        c.save()
        c.translate(margin, top + ART + 120f + (maxHeight - layout.height).coerceAtLeast(0f) / 2)
        layout.draw(c)
        c.restore()

        // Signature discrète
        val sign = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x80FFFFFF.toInt(); textSize = 32f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText("MéloDyx", margin, h - 90f, sign)
        return bmp
    }

    private const val ART = 220
}
