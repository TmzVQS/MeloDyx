package app.melo.ui.components

import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import app.melo.R
import app.melo.data.Lyrics
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.runtime.saveable.rememberSaveable
import app.melo.data.formatDuration
import app.melo.player.NowPlaying
import app.melo.player.PlayerConnection
import app.melo.ui.theme.Melo
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

/** Pochette du morceau en cours : intégrée (fichier local) ou distante. */
@Composable
private fun NowArtwork(now: NowPlaying, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val data = now.artworkData
    val bitmap = remember(data) { data?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } }
    Box(modifier.background(Melo.colors.surface), contentAlignment = Alignment.Center) {
        when {
            bitmap != null -> Image(bitmap, null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
            now.artworkUri != null -> AsyncImage(now.artworkUri, null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
            else -> Icon(Icons.Rounded.MusicNote, null, tint = Melo.colors.iconMuted, modifier = Modifier.fillMaxSize(0.4f))
        }
    }
}

@Composable
fun MiniPlayer(player: PlayerConnection, now: NowPlaying, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val c = Melo.colors
    val playing by player.isPlaying.collectAsStateCompat()
    val buffering by player.isBuffering.collectAsStateCompat()
    Row(
        modifier.fillMaxWidth().padding(horizontal = 10.dp).height(62.dp)
            .shadow(18.dp, RoundedCornerShape(16.dp), clip = false)
            .clip(RoundedCornerShape(16.dp)).background(c.elevated)
            .clickable(onClick = onOpen).padding(start = 9.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NowArtwork(now, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(now.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (now.onlineTrack != null) stringResource(R.string.player_online, now.artist) else now.artist,
                fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = player::togglePlay) {
            if (buffering && !playing) CircularProgressIndicator(Modifier.size(20.dp), color = c.text, strokeWidth = 2.dp)
            else Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                stringResource(if (playing) R.string.cd_pause else R.string.cd_play), tint = c.text, modifier = Modifier.size(30.dp))
        }
        IconButton(onClick = player::next) {
            Icon(Icons.Rounded.SkipNext, stringResource(R.string.cd_next), tint = c.text, modifier = Modifier.size(30.dp))
        }
    }
}

@Composable
fun FullPlayer(
    player: PlayerConnection,
    now: NowPlaying,
    downloadState: RowState,
    downloadProgress: Float,
    onDownload: () -> Unit,
    onClose: () -> Unit,
    loadLyrics: suspend (title: String, artist: String, durationSec: Long) -> Lyrics?,
) {
    val playing by player.isPlaying.collectAsStateCompat()
    val shuffle by player.shuffle.collectAsStateCompat()
    val repeat by player.repeat.collectAsStateCompat()

    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var lyrics by remember(now.mediaId) { mutableStateOf<Lyrics?>(null) }
    var lyricsLoading by remember(now.mediaId) { mutableStateOf(false) }
    LaunchedEffect(now.mediaId, showLyrics) {
        while (true) {
            if (!dragging) position = player.position()
            duration = player.duration()
            delay(if (showLyrics) 150 else 500)
        }
    }
    LaunchedEffect(now.mediaId, showLyrics, duration > 0) {
        if (showLyrics && lyrics == null && duration > 0 && !lyricsLoading) {
            lyricsLoading = true
            lyrics = loadLyrics(now.title, now.artist, duration / 1000) ?: Lyrics(null, null)
            lyricsLoading = false
        }
    }

    // Le lecteur garde toujours une ambiance sombre, teintée par la pochette.
    val white = Color.White
    val dim = Color.White.copy(alpha = 0.7f)
    Box(
        Modifier.fillMaxSize().background(Color(0xFF15151B))
            .pointerInput(Unit) {
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total > 160f) onClose() },
                ) { _, drag -> total += drag }
            },
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            NowArtwork(now, Modifier.fillMaxSize().blur(90.dp))
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (showLyrics) 0.62f else 0.45f)))

        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.padding(top = 10.dp).size(width = 40.dp, height = 5.dp).clip(RoundedCornerShape(3.dp))
                    .background(white.copy(alpha = 0.4f)).clickable(onClick = onClose)
            )
            if (showLyrics) {
                LyricsPane(
                    lyrics = lyrics, loading = lyricsLoading, positionMs = position,
                    onSeek = { player.seekTo(it); position = it },
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp),
                )
            } else {
                Spacer(Modifier.weight(0.6f))
                NowArtwork(
                    now,
                    Modifier.fillMaxWidth().aspectRatio(1f).shadow(30.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)),
                )
                Spacer(Modifier.weight(0.5f))
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(now.title, color = white, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(now.artist, color = dim, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (now.onlineTrack != null) {
                    val label = when (downloadState) {
                        RowState.DONE -> stringResource(R.string.player_saved)
                        RowState.LOADING, RowState.QUEUED -> "${(downloadProgress * 100).toInt()} %"
                        else -> stringResource(R.string.player_save)
                    }
                    Row(
                        Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(white.copy(alpha = 0.16f))
                            .clickable(enabled = downloadState == RowState.NEW || downloadState == RowState.FAILED, onClick = onDownload)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (downloadState == RowState.DONE) Icons.Rounded.CheckCircle else Icons.Rounded.ArrowDownward, null,
                            tint = white, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(label, color = white, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            // Barre fine, qui s'épaissit pendant qu'on la fait glisser
            val shownFraction = if (dragging) dragValue else fraction
            var barWidth by remember { mutableFloatStateOf(1f) }
            val seekLabel = stringResource(R.string.cd_seek)
            Box(
                Modifier.fillMaxWidth().height(28.dp)
                    .onSizeChanged { barWidth = it.width.toFloat().coerceAtLeast(1f) }
                    .pointerInput(duration) {
                        detectTapGestures { o -> player.seekTo(((o.x / barWidth).coerceIn(0f, 1f) * duration).toLong()) }
                    }
                    .pointerInput(duration) {
                        detectHorizontalDragGestures(
                            onDragStart = { o -> dragging = true; dragValue = (o.x / barWidth).coerceIn(0f, 1f) },
                            onDragEnd = {
                                player.seekTo((dragValue * duration).toLong()); position = (dragValue * duration).toLong(); dragging = false
                            },
                            onDragCancel = { dragging = false },
                        ) { change, _ -> dragValue = (change.position.x / barWidth).coerceIn(0f, 1f) }
                    }
                    .semantics { contentDescription = seekLabel },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    Modifier.fillMaxWidth().height(if (dragging) 10.dp else 6.dp).clip(RoundedCornerShape(5.dp))
                        .background(white.copy(alpha = 0.22f))
                ) {
                    Box(Modifier.fillMaxWidth(shownFraction).fillMaxHeight().background(white.copy(alpha = if (dragging) 1f else 0.85f)))
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                val shown = if (dragging) (dragValue * duration).toLong() else position
                Text(formatDuration(shown / 1000).ifEmpty { "0:00" }, color = dim, fontSize = 12.sp)
                if (now.onlineTrack != null) {
                    Text(stringResource(R.string.player_no_ads), color = dim, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(white.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 1.dp))
                }
                Text("-" + formatDuration(((duration - shown).coerceAtLeast(0)) / 1000).ifEmpty { "0:00" }, color = dim, fontSize = 12.sp)
            }

            Spacer(if (showLyrics) Modifier.height(8.dp) else Modifier.weight(0.4f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = player::toggleShuffle) {
                    Icon(Icons.Rounded.Shuffle, stringResource(R.string.cd_shuffle), tint = if (shuffle) white else dim.copy(alpha = 0.5f))
                }
                IconButton(onClick = player::previous, modifier = Modifier.size(60.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.cd_previous), tint = white, modifier = Modifier.size(46.dp))
                }
                IconButton(onClick = player::togglePlay, modifier = Modifier.size(76.dp)) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        stringResource(if (playing) R.string.cd_pause else R.string.cd_play), tint = white, modifier = Modifier.size(64.dp))
                }
                IconButton(onClick = player::next, modifier = Modifier.size(60.dp)) {
                    Icon(Icons.Rounded.SkipNext, stringResource(R.string.cd_next), tint = white, modifier = Modifier.size(46.dp))
                }
                IconButton(onClick = player::cycleRepeat) {
                    Icon(if (repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        stringResource(R.string.cd_repeat), tint = if (repeat != Player.REPEAT_MODE_OFF) white else dim.copy(alpha = 0.5f))
                }
            }
            Spacer(if (showLyrics) Modifier.height(4.dp) else Modifier.weight(0.3f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                IconButton(onClick = { showLyrics = !showLyrics }) {
                    Icon(Icons.Rounded.FormatQuote, stringResource(R.string.cd_lyrics),
                        tint = if (showLyrics) white else dim.copy(alpha = 0.6f), modifier = Modifier.size(28.dp))
                }
            }
            Spacer(if (showLyrics) Modifier.height(12.dp) else Modifier.weight(0.3f))
        }
    }
}

/** Paroles synchronisées : la ligne en cours est mise en avant et reste au centre. */
@Composable
private fun LyricsPane(lyrics: Lyrics?, loading: Boolean, positionMs: Long, onSeek: (Long) -> Unit, modifier: Modifier) {
    val white = Color.White
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            loading || lyrics == null -> CircularProgressIndicator(color = white, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
            lyrics.isEmpty -> Text(stringResource(R.string.lyrics_none), color = white.copy(alpha = 0.7f), fontSize = 17.sp)
            lyrics.synced != null -> {
                val lines = lyrics.synced
                val current = lines.indexOfLast { it.timeMs <= positionMs + 250 }
                val state = rememberLazyListState()
                LaunchedEffect(current) {
                    if (current >= 0) state.animateScrollToItem(current, scrollOffset = -state.layoutInfo.viewportSize.height / 4)
                }
                LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 40.dp, bottom = 240.dp)) {
                    itemsIndexed(lines) { i, line ->
                        val active = i == current
                        Text(
                            line.text.ifBlank { "♪" },
                            color = white.copy(alpha = if (active) 1f else if (i < current) 0.4f else 0.6f),
                            fontSize = 27.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth().clickable { onSeek(line.timeMs) }.padding(vertical = 9.dp),
                        )
                    }
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Text(lyrics.plain.orEmpty(), color = white.copy(alpha = 0.9f), fontSize = 22.sp, lineHeight = 30.sp,
                        fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.lyrics_not_synced), color = white.copy(alpha = 0.5f), fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateCompat() = collectAsStateWithLifecycle()
