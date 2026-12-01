package app.melo.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Pochettes personnalisées des playlists : l'image choisie est recadrée au carré,
 * réduite (800 px) et gardée dans les fichiers privés de l'appli.
 */
class PlaylistCovers(context: Context, private val dir: File = File(context.filesDir, "covers")) {

    private val resolver = context.contentResolver

    init { dir.mkdirs() }

    /** Version de chaque pochette (date de modification), pour rafraîchir l'affichage. */
    private val _versions = MutableStateFlow(scan())
    val versions: StateFlow<Map<String, Long>> = _versions.asStateFlow()

    fun file(playlistId: String): File? = File(dir, "$playlistId.jpg").takeIf { it.exists() }

    /** Enregistre l'image choisie comme pochette. Renvoie false si elle est illisible. */
    suspend fun set(playlistId: String, image: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(image)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIZE) sample *= 2
            val decoded = resolver.openInputStream(image)!!.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return@runCatching false
            save(playlistId, rotateFromExif(image, decoded))
            true
        }.getOrDefault(false)
    }

    /**
     * Enregistre comme pochette une image donnée en octets (ex. pochette intégrée à un
     * morceau), recadrée et réduite comme une image choisie dans la galerie.
     */
    suspend fun setFromImageBytes(playlistId: String, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIZE) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return@runCatching false
            save(playlistId, decoded)
            true
        }.getOrDefault(false)
    }

    /** Recadre au carré, réduit à [SIZE] px et enregistre (remplacement sans fichier à moitié écrit). */
    private fun save(playlistId: String, bmp: Bitmap) {
        val side = minOf(bmp.width, bmp.height)
        val square = Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
        val scaled = if (side > SIZE) Bitmap.createScaledBitmap(square, SIZE, SIZE, true) else square
        val tmp = File(dir, "$playlistId.tmp")
        tmp.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val target = File(dir, "$playlistId.jpg")
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        _versions.value = scan()
    }

    /** Pochette restaurée depuis une sauvegarde (image déjà recadrée). */
    suspend fun setBytes(playlistId: String, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching false
            val tmp = File(dir, "$playlistId.tmp")
            tmp.writeBytes(bytes)
            val target = File(dir, "$playlistId.jpg")
            if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
            _versions.value = scan()
            true
        }.getOrDefault(false)
    }

    fun rescan() { _versions.value = scan() }

    fun remove(playlistId: String) {
        File(dir, "$playlistId.jpg").delete()
        _versions.value = scan()
    }

    private fun rotateFromExif(image: Uri, bmp: Bitmap): Bitmap {
        val degrees = runCatching {
            resolver.openInputStream(image)!!.use { ExifInterface(it) }
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL).let {
            when (it) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }
        if (degrees == 0f) return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
    }

    private fun scan(): Map<String, Long> =
        dir.listFiles { f -> f.extension == "jpg" }?.associate { it.nameWithoutExtension to it.lastModified() } ?: emptyMap()

    private companion object {
        const val SIZE = 800
    }
}
