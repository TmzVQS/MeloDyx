package app.melo.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.media3.common.Player
import androidx.media3.session.MediaButtonReceiver
import app.melo.MainActivity
import app.melo.MeloApp
import app.melo.R
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Widget d'écran d'accueil : pochette, titre et commandes. Les boutons passent par
 * les touches multimédia (comme un casque) : ils marchent aussi quand l'appli est
 * fermée, et reprennent la dernière file d'attente.
 */
class PlayerWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, last ?: State(context.getString(R.string.app_name), context.getString(R.string.widget_idle), false, null))
    }

    data class State(val title: String, val artist: String, val playing: Boolean, val art: Bitmap?)

    companion object {
        @Volatile private var last: State? = null
        @Volatile private var artKey: String? = null
        @Volatile private var artBitmap: Bitmap? = null

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, PlayerWidget::class.java))

        /** Appelé par le service de lecture à chaque changement. */
        fun update(context: Context, player: Player) {
            // L'état est gardé même sans widget : un widget ajouté plus tard l'affiche tout de suite
            val hasWidgets = ids(context).isNotEmpty()
            val item = player.currentMediaItem
            if (item == null) { if (hasWidgets) showStopped(context); return }
            val md = player.mediaMetadata
            val title = (md.title ?: item.mediaMetadata.title)?.toString().orEmpty()
            val artist = (md.artist ?: item.mediaMetadata.artist)?.toString().orEmpty()
            val playing = player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)
            val artUri = item.mediaMetadata.artworkUri ?: md.artworkUri
            if (!hasWidgets) {
                // Pas de widget : on garde juste le texte, la pochette sera chargée quand il y en aura un
                last = State(title, artist, playing, null)
                artKey = null
                return
            }
            val key = item.mediaId + "|" + (artUri?.toString() ?: "")
            if (key != artKey) {
                artKey = key
                artBitmap = null
                // Pochette choisie dans l'appli, sinon celle du fichier, sinon celle en ligne
                val data = md.artworkData
                if (artUri?.scheme == "file") artBitmap = decodeFile(artUri)
                else if (data != null) artBitmap = decodeBytes(data)
                if (artBitmap == null && artUri != null && artUri.scheme?.startsWith("http") == true) {
                    loadRemote(context, artUri, key, title, artist)
                }
            } else if (artBitmap == null && md.artworkData != null) {
                artBitmap = decodeBytes(md.artworkData!!)
            }
            render(context, State(title, artist, playing, artBitmap))
        }

        fun showStopped(context: Context) {
            if (ids(context).isEmpty()) return
            val l = last
            render(context, l?.copy(playing = false)
                ?: State(context.getString(R.string.app_name), context.getString(R.string.widget_idle), false, null))
        }

        private fun loadRemote(context: Context, uri: Uri, key: String, title: String, artist: String) {
            MeloApp.instance.scope.launch {
                val bmp = runCatching {
                    val req = ImageRequest.Builder(context).data(uri.toString()).size(300).allowHardware(false).build()
                    SingletonImageLoader.get(context).execute(req).image?.toBitmap()
                }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main) {
                    if (artKey != key) return@withContext
                    artBitmap = bmp
                    val l = last ?: return@withContext
                    render(context, l.copy(art = bmp))
                }
            }
        }

        private fun decodeBytes(data: ByteArray): Bitmap? = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 300) sample *= 2
            BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()

        private fun decodeFile(uri: Uri): Bitmap? = runCatching {
            val path = uri.path ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 300) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()

        private fun render(context: Context, s: State) {
            last = s
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.widget_title, s.title.ifBlank { context.getString(R.string.app_name) })
            views.setTextViewText(R.id.widget_artist, s.artist)
            if (s.art != null) views.setImageViewBitmap(R.id.widget_art, s.art)
            else views.setImageViewResource(R.id.widget_art, R.drawable.ic_widget_note)
            views.setImageViewResource(R.id.widget_play, if (s.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
            views.setContentDescription(R.id.widget_play, context.getString(if (s.playing) R.string.cd_pause else R.string.cd_play))

            val open = PendingIntent.getActivity(
                context, 10, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, open)
            views.setOnClickPendingIntent(R.id.widget_play, mediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 11))
            views.setOnClickPendingIntent(R.id.widget_next, mediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT, 12))
            views.setOnClickPendingIntent(R.id.widget_previous, mediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 13))
            runCatching { AppWidgetManager.getInstance(context).updateAppWidget(ComponentName(context, PlayerWidget::class.java), views) }
        }

        /** Touche multimédia envoyée au lecteur (il démarre si besoin et reprend la file). */
        private fun mediaKey(context: Context, keyCode: Int, requestCode: Int): PendingIntent {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .setComponent(ComponentName(context, MediaButtonReceiver::class.java))
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            return PendingIntent.getBroadcast(context, requestCode, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
