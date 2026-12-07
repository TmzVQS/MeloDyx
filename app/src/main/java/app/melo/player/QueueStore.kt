package app.melo.player

import android.content.Context
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * File d'attente gardée sur le téléphone : à la réouverture de l'appli (ou depuis le
 * widget, le casque, la voiture), la lecture reprend là où elle s'était arrêtée.
 */
class QueueStore(context: Context) {

    private val file = File(context.filesDir, "queue.json")
    /** Position seule (quelques octets) : réécrite toutes les 15 s pendant la lecture, au lieu de toute la file. */
    private val posFile = File(context.filesDir, "queue-pos.txt")
    private val modes = context.getSharedPreferences("lecture", Context.MODE_PRIVATE)

    /** Boucle (Player.REPEAT_MODE_…) et lecture aléatoire, gardées d'une ouverture à l'autre. */
    var repeatMode: Int
        get() = modes.getInt("boucle", 0)
        set(v) = modes.edit().putInt("boucle", v).apply()
    var shuffle: Boolean
        get() = modes.getBoolean("aleatoire", false)
        set(v) = modes.edit().putBoolean("aleatoire", v).apply()

    data class Saved(val items: List<MediaItem>, val index: Int, val positionMs: Long)

    @Synchronized
    fun save(items: List<MediaItem>, index: Int, positionMs: Long) {
        if (items.isEmpty()) return
        val arr = JSONArray()
        items.forEach { item ->
            val md = item.mediaMetadata
            val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
            arr.put(JSONObject().apply {
                put("id", item.mediaId)
                put("uri", uri?.toString() ?: "")
                put("title", md.title?.toString() ?: "")
                put("artist", md.artist?.toString() ?: "")
                put("art", md.artworkUri?.toString() ?: "")
                md.extras?.let { ex -> put("extras", JSONObject().apply { ex.keySet().forEach { k -> ex.get(k)?.let { v -> put(k, v) } } }) }
            })
        }
        val o = JSONObject().put("items", arr).put("index", index).put("pos", positionMs)
        val tmp = File(file.parentFile, "queue.json.tmp")
        runCatching {
            tmp.writeText(o.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            posFile.delete()
        }
    }

    /** Met seulement à jour la position (sans réécrire toute la file si elle n'a pas changé). */
    @Synchronized
    fun savePosition(index: Int, positionMs: Long) {
        if (!file.exists()) return
        runCatching { posFile.writeText("$index\t$positionMs") }
    }

    @Synchronized
    fun load(): Saved? = runCatching {
        val o = JSONObject(file.readText())
        val arr = o.getJSONArray("items")
        val items = (0 until arr.length()).mapNotNull { i ->
            val e = arr.getJSONObject(i)
            val uri = e.optString("uri").ifBlank { return@mapNotNull null }.toUri()
            val extras = e.optJSONObject("extras")?.let { x ->
                Bundle().apply {
                    x.keys().forEach { k ->
                        when (val v = x.get(k)) {
                            is Int -> putLong(k, v.toLong())
                            is Long -> putLong(k, v)
                            is Number -> putLong(k, v.toLong())
                            else -> putString(k, v.toString())
                        }
                    }
                }
            }
            MediaItem.Builder()
                .setMediaId(e.getString("id"))
                .setUri(uri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(e.optString("title"))
                        .setArtist(e.optString("artist"))
                        .setArtworkUri(e.optString("art").ifBlank { null }?.toUri())
                        .setExtras(extras)
                        .build()
                )
                .build()
        }
        // La position la plus récente est dans le petit fichier (s'il existe)
        val pos = runCatching { posFile.readText().split('\t').let { it[0].toInt() to it[1].toLong() } }.getOrNull()
        val index = pos?.first ?: o.optInt("index")
        val ms = pos?.second ?: o.optLong("pos")
        if (items.isEmpty()) null
        else Saved(items, index.coerceIn(0, items.lastIndex), ms.coerceAtLeast(0))
    }.getOrNull()

    fun clear() { file.delete(); posFile.delete() }
}
