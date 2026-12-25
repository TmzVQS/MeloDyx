package app.melo.ui.components

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import kotlinx.coroutines.launch
import androidx.compose.material.icons.rounded.Share
import androidx.compose.foundation.combinedClickable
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
import app.melo.player.QueueItem
import app.melo.player.SleepTimer
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.runtime.mutableIntStateOf
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.runtime.saveable.rememberSaveable
import app.melo.data.formatDuration
import app.melo.player.NowPlaying
import app.melo.player.PlayerConnection
import app.melo.ui.theme.Melo
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import androidx.lifecycle.repeatOnLifecycle

/** Dernière pochette décodée : le mini-lecteur, le lecteur et son fond flou partagent la même image. */
private var lastArt: Pair<ByteArray, androidx.compose.ui.graphics.ImageBitmap?>? = null

private fun decodeNow(data: ByteArray): androidx.compose.ui.graphics.ImageBitmap? {
    lastArt?.let { (d, b) -> if (d === data) return b }
    val b = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        // Pas plus grand que nécessaire à l'écran (certaines pochettes font 3000 px)
        var sample = 1
        while (minOf(o.outWidth, o.outHeight) / (sample * 2) >= 1000) sample *= 2
        BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }.getOrNull()
    lastArt = data to b
    return b
}

/** Pochette du morceau en cours : intégrée (fichier local) ou distante. */
@Composable
private fun NowArtwork(now: NowPlaying, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val data = now.artworkData
    val bitmap = remember(data) { data?.let(::decodeNow) }
    Box(modifier.background(Melo.colors.fill), contentAlignment = Alignment.Center) {
        when {
            bitmap != null -> Image(bitmap, null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
            // Pendant une diffusion Cast, la pochette d'un fichier pointe vers le serveur local (http) : le téléphone la lit
            // directement dans le fichier (branche suivante) plutôt que par le réseau
            now.artworkUri != null && !(now.artworkUri.scheme == "http" && now.mediaId.startsWith("local:")) ->
                AsyncImage(now.artworkUri, null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
            // File restaurée, pas encore chargée : pochette lue directement dans le fichier
            now.mediaId.startsWith("local:") -> now.mediaId.removePrefix("local:").toLongOrNull()?.let { id ->
                LocalArtwork(android.content.ContentUris.withAppendedId(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                    300.dp, corner = 0.dp, modifier = Modifier.fillMaxSize(), maxPx = 700)
            }
            else -> Icon(Icons.Rounded.MusicNote, null, tint = Melo.colors.iconMuted, modifier = Modifier.fillMaxSize(0.4f))
        }
    }
}

@Composable
fun MiniPlayer(player: PlayerConnection, now: NowPlaying, source: GlassSource, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val c = Melo.colors
    val playing by player.isPlaying.collectAsStateCompat()
    val buffering by player.isBuffering.collectAsStateCompat()
    Row(
        modifier.fillMaxWidth().height(58.dp).glass(source, RoundedCornerShape(50))
            .clickable(onClick = onOpen).padding(start = 9.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NowArtwork(now, Modifier.size(40.dp).clip(RoundedCornerShape(50)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(now.title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (now.onlineTrack != null) stringResource(R.string.player_online, now.artist) else now.artist,
                fontSize = 13.sp, lineHeight = 16.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = player::previous) {
            Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.cd_previous), tint = c.text, modifier = Modifier.size(28.dp))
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
    favorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onOpenArtist: ((String) -> Unit)? = null,
    albumName: String? = null,
    onOpenAlbum: (() -> Unit)? = null,
    recos: RecoUi? = null,
    /** Enregistre la file d'attente actuelle comme nouvelle playlist (nom choisi). */
    onSaveQueue: ((String) -> Unit)? = null,
) {
    val playing by player.isPlaying.collectAsStateCompat()
    val shuffle by player.shuffle.collectAsStateCompat()
    val repeat by player.repeat.collectAsStateCompat()

    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    // Zone principale : pochette (0), paroles (1) ou file d'attente (2)
    var panel by rememberSaveable { mutableIntStateOf(0) }
    val showLyrics = panel == 1
    val expanded = panel != 0
    var lyricsFullscreen by rememberSaveable { mutableStateOf(false) }
    var lyrics by remember(now.mediaId) { mutableStateOf<Lyrics?>(null) }
    var lyricsLoading by remember(now.mediaId) { mutableStateOf(false) }
    // Position affichée : mise à jour seulement quand l'écran est visible, et plus
    // lentement en pause (batterie)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val isPlayingNow by player.isPlaying.collectAsStateCompat()
    LaunchedEffect(now.mediaId, showLyrics, lyricsFullscreen, isPlayingNow) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                if (!dragging) position = player.position()
                duration = player.duration()
                delay(if (!isPlayingNow) 1000 else if (showLyrics || lyricsFullscreen) 150 else 500)
            }
        }
    }

    // Partage d'une ligne de paroles en image (pochette, titre, ligne)
    val shareContext = androidx.compose.ui.platform.LocalContext.current
    val shareScope = androidx.compose.runtime.rememberCoroutineScope()
    val shareLine: (String) -> Unit = { line ->
        shareScope.launch {
            runCatching { app.melo.data.ShareCard.shareLyric(shareContext, line, now.title, now.artist, now.artworkData, now.artworkUri?.toString()) }
        }
    }

    if (lyricsFullscreen) {
        androidx.activity.compose.BackHandler { lyricsFullscreen = false }
        FullscreenLyrics(now, player, lyrics, lyricsLoading, position, onSeek = { player.seekTo(it); position = it },
            onClose = { lyricsFullscreen = false }, onShareLine = shareLine)
        return
    }
    LaunchedEffect(now.mediaId, showLyrics || lyricsFullscreen, duration > 0) {
        if ((showLyrics || lyricsFullscreen) && lyrics == null && duration > 0 && !lyricsLoading) {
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
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (expanded) 0.62f else 0.45f)))

        Column(
            Modifier.align(Alignment.TopCenter).fillMaxHeight().statusBarsPadding().navigationBarsPadding().padding(horizontal = 28.dp).widthIn(max = 560.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth()) {
                val close = stringResource(R.string.cd_close)
                Box(
                    Modifier.align(Alignment.TopCenter).size(width = 96.dp, height = 48.dp)
                        .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, onClickLabel = close, onClick = onClose)
                        .semantics { contentDescription = close },
                    contentAlignment = Alignment.TopCenter,
                ) { Box(Modifier.padding(top = 10.dp).size(width = 40.dp, height = 5.dp).clip(RoundedCornerShape(3.dp)).background(white.copy(alpha = 0.45f))) }
                // Diffusion vers un Chromecast ou une enceinte Google Cast
                CastButton(Modifier.align(Alignment.TopEnd))
            }
            if (showLyrics) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LyricsPane(
                        lyrics = lyrics, loading = lyricsLoading, positionMs = position,
                        onSeek = { player.seekTo(it); position = it },
                        modifier = Modifier.fillMaxSize().padding(vertical = 12.dp),
                        onShareLine = shareLine,
                    )
                    RoundGlass({ lyricsFullscreen = true }, Modifier.align(Alignment.TopEnd)) {
                        Icon(Icons.Rounded.OpenInFull, stringResource(R.string.cd_lyrics_fullscreen), tint = white.copy(alpha = 0.8f))
                    }
                }
            } else if (panel == 2) {
                QueuePane(player, recos, Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp), onSaveQueue)
            } else {
                // La pochette prend la place libre, sans jamais pousser les boutons hors de l'écran ; elle se resserre en pause
                val grow by androidx.compose.animation.core.animateFloatAsState(if (playing) 1f else .88f, androidx.compose.animation.core.tween(420, easing = SoftCurve), label = "pochette")
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                    NowArtwork(
                        now,
                        Modifier.size(minOf(maxWidth, maxHeight)).graphicsLayer { scaleX = grow; scaleY = grow }
                            .shadow(30.dp, RoundedCornerShape(22.dp)).clip(RoundedCornerShape(22.dp)),
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(now.title, color = white, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Toucher l'artiste : aller à sa page, ou à l'album du morceau
                    var linkMenu by remember { mutableStateOf(false) }
                    Box {
                        Text(now.artist, color = dim, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(enabled = onOpenArtist != null && now.artist.isNotBlank()) { linkMenu = true })
                        DropdownMenu(expanded = linkMenu, onDismissRequest = { linkMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.see_artist, app.melo.data.LyricsRepo.mainArtist(now.artist))) },
                                onClick = { linkMenu = false; onOpenArtist?.invoke(app.melo.data.LyricsRepo.mainArtist(now.artist)) },
                            )
                            if (albumName != null && onOpenAlbum != null) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.see_album, albumName)) },
                                    onClick = { linkMenu = false; onOpenAlbum() })
                            }
                        }
                    }
                }
                if (onToggleFavorite != null) {
                    RoundGlass(onToggleFavorite) {
                        Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            stringResource(if (favorite) R.string.unfavorite else R.string.favorite), tint = white)
                    }
                }
                if (now.onlineTrack != null) {
                    val label = when (downloadState) {
                        RowState.DONE -> stringResource(R.string.player_saved)
                        RowState.LOADING, RowState.QUEUED -> "${(downloadProgress * 100).toInt()} %"
                        else -> stringResource(R.string.player_save)
                    }
                    Row(
                        Modifier.padding(start = 8.dp).height(44.dp).clip(RoundedCornerShape(50)).background(white.copy(alpha = 0.16f))
                            .clickable(enabled = downloadState == RowState.NEW || downloadState == RowState.FAILED, onClick = onDownload)
                            .padding(horizontal = 16.dp),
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

            Spacer(Modifier.height(if (expanded) 8.dp else 20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = player::toggleShuffle) {
                    Icon(Icons.Rounded.Shuffle, stringResource(R.string.cd_shuffle), tint = if (shuffle) white else white.copy(alpha = 0.45f))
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
                        stringResource(R.string.cd_repeat), tint = if (repeat != Player.REPEAT_MODE_OFF) white else white.copy(alpha = 0.45f))
                }
            }
            Spacer(Modifier.height(if (expanded) 8.dp else 20.dp))
            Row(Modifier.fillMaxWidth().height(60.dp).clip(RoundedCornerShape(50)).background(white.copy(alpha = 0.12f)).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val slot = Modifier.weight(1f).fillMaxHeight()
                PanelButton(Icons.Rounded.FormatQuote, stringResource(R.string.cd_lyrics), panel == 1, slot) { panel = if (panel == 1) 0 else 1 }
                SleepTimerButton(player, slot)
                SpeedButton(player, slot)
                PanelButton(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.cd_queue), panel == 2, slot) { panel = if (panel == 2) 0 else 2 }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Bouton rond translucide, sur le fond sombre du lecteur. */
@Composable
private fun RoundGlass(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(modifier.size(48.dp).press(src).clickable(src, null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(42.dp).background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(50)), contentAlignment = Alignment.Center) { content() }
    }
}

/** Un bouton de la capsule du bas : clair et plein quand il est actif. */
@Composable
private fun PanelSlot(on: Boolean, modifier: Modifier, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.(Color) -> Unit) {
    val back by androidx.compose.animation.animateColorAsState(if (on) Color.White.copy(alpha = .92f) else Color.Transparent, label = "bouton")
    Row(modifier.clip(RoundedCornerShape(50)).background(back).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) { content(if (on) Color(0xFF1C1C1E) else Color.White.copy(alpha = .85f)) }
}

@Composable
private fun PanelButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) =
    PanelSlot(on, modifier.semantics { selected = on }, onClick) { Icon(icon, label, tint = it, modifier = Modifier.size(27.dp)) }

/** Minuterie de sommeil : menu des durées, temps restant affiché quand elle est active. */
@Composable
private fun SleepTimerButton(player: PlayerConnection, modifier: Modifier) {
    val timer by player.sleepTimer.collectAsStateCompat()
    var menu by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(timer) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (timer is SleepTimer.At) { nowMs = System.currentTimeMillis(); delay(1000) }
        }
    }
    Box(modifier) {
        PanelSlot(timer != SleepTimer.Off, Modifier.fillMaxSize(), { menu = true }) { tint ->
            Icon(Icons.Rounded.Bedtime, stringResource(R.string.cd_sleep_timer), tint = tint, modifier = Modifier.size(if (timer == SleepTimer.Off) 25.dp else 18.dp))
            when (val t = timer) {
                is SleepTimer.At -> {
                    val left = ((t.endsAtMs - nowMs) / 1000).coerceAtLeast(0)
                    Spacer(Modifier.width(4.dp))
                    Text(formatDuration(left).ifEmpty { "0:00" }, color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                SleepTimer.EndOfTrack -> {
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.sleep_end_short), color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                SleepTimer.Off -> Unit
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            listOf(15, 30, 45, 60).forEach { m ->
                DropdownMenuItem(text = { Text(stringResource(R.string.sleep_minutes, m)) }, onClick = { menu = false; player.setSleepTimer(m) })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.sleep_end_of_track)) }, onClick = { menu = false; player.setSleepAtEndOfTrack() })
            if (timer != SleepTimer.Off) {
                DropdownMenuItem(text = { Text(stringResource(R.string.sleep_off)) }, onClick = { menu = false; player.cancelSleepTimer() })
            }
        }
    }
}

/** Vitesse de lecture (podcasts, conférences) : 0,5× à 2×, hauteur du son conservée. */
@Composable
private fun SpeedButton(player: PlayerConnection, modifier: Modifier) {
    val speed by player.speed.collectAsStateCompat()
    var menu by remember { mutableStateOf(false) }
    val label = stringResource(R.string.cd_speed)
    Box(modifier) {
        PanelSlot(speed != 1f, Modifier.fillMaxSize().semantics { contentDescription = label }, { menu = true }) { tint ->
            Text(formatSpeed(speed), color = tint, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { s ->
                DropdownMenuItem(
                    text = { Text(if (s == 1f) stringResource(R.string.speed_normal) + " (1×)" else formatSpeed(s)) },
                    onClick = { menu = false; player.setSpeed(s) },
                )
            }
        }
    }
}

private fun formatSpeed(s: Float): String =
    (if (s == s.toInt().toFloat()) "${s.toInt()}" else "%.2f".format(java.util.Locale.FRANCE, s).trimEnd('0').trimEnd(',')) + "×"

/** Paroles en plein écran (karaoké) : grandes lignes, toucher une ligne pour y aller. */
@Composable
private fun FullscreenLyrics(
    now: NowPlaying, player: PlayerConnection, lyrics: Lyrics?, loading: Boolean, position: Long,
    onSeek: (Long) -> Unit, onClose: () -> Unit, onShareLine: ((String) -> Unit)? = null,
) {
    val white = Color.White
    val playing by player.isPlaying.collectAsStateCompat()
    // L'écran reste allumé pendant qu'on lit les paroles
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF15151B))) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            NowArtwork(now, Modifier.fillMaxSize().blur(110.dp))
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                NowArtwork(now, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(now.title, color = white, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(now.artist, color = white.copy(alpha = 0.7f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RoundGlass(player::togglePlay) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        stringResource(if (playing) R.string.cd_pause else R.string.cd_play), tint = white, modifier = Modifier.size(26.dp))
                }
                // Partage de la ligne en cours (appui long sur une autre ligne pour la choisir)
                val currentLine = lyrics?.synced?.let { lines -> lines.getOrNull(lines.indexOfLast { it.timeMs <= position + 250 })?.text }
                    ?.takeIf { it.isNotBlank() }
                if (onShareLine != null && currentLine != null) {
                    RoundGlass({ onShareLine(currentLine) }) {
                        Icon(Icons.Rounded.Share, stringResource(R.string.share), tint = white)
                    }
                }
                RoundGlass(onClose) {
                    Icon(Icons.Rounded.CloseFullscreen, stringResource(R.string.cd_close), tint = white)
                }
            }
            LyricsPane(lyrics, loading, position, onSeek, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), big = true,
                onShareLine = onShareLine)
        }
    }
}

/** Recommandations affichées sous la file d'attente. */
class RecoUi(
    val state: app.melo.ui.Remote<List<app.melo.data.Track>>?,
    val autoplay: Boolean,
    val onToggleAutoplay: () -> Unit,
    val onPlay: (app.melo.data.Track) -> Unit,
    val onQueue: (app.melo.data.Track) -> Unit,
)

/**
 * File d'attente : toucher pour y aller, glisser pour réordonner, ✕ pour retirer.
 * En dessous : des titres dans le même esprit, et la lecture automatique (∞).
 */
@Composable
private fun QueuePane(player: PlayerConnection, recos: RecoUi?, modifier: Modifier, onSaveQueue: ((String) -> Unit)? = null) {
    val white = Color.White
    val queue by player.queue.collectAsStateCompat()
    val current by player.currentIndex.collectAsStateCompat()
    val listState = rememberLazyListState()
    // Ordre affiché pendant le glisser ; la vraie file suit à chaque déplacement
    var order by remember { mutableStateOf(queue) }
    LaunchedEffect(queue) { order = queue }
    LaunchedEffect(Unit) { if (current > 0) listState.scrollToItem((current - 1).coerceAtLeast(0)) }
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val currentKeys = stableKeys(order)
        val f = currentKeys.indexOf(from.key)
        val t = currentKeys.indexOf(to.key)
        if (f >= 0 && t >= 0) {
            order = order.toMutableList().apply { add(t, removeAt(f)) }
            player.moveInQueue(f, t)
        }
    }
    var naming by remember { mutableStateOf(false) }
    if (naming && onSaveQueue != null) {
        PlaylistNameDialog(stringResource(R.string.queue_save_title), "", onDismiss = { naming = false }) { name ->
            naming = false; onSaveQueue(name)
        }
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.queue_title), color = white, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            if (onSaveQueue != null && order.isNotEmpty()) {
                Box(Modifier.clip(RoundedCornerShape(50)).background(white.copy(alpha = 0.16f)).clickable { naming = true }.heightIn(min = 44.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.queue_save), color = white, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (order.isEmpty()) {
            Text(stringResource(R.string.queue_empty), color = white.copy(alpha = 0.6f), fontSize = 15.sp)
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            // Clés calculées ici, avec la liste du même instant : la liste peut changer
            // (lecture automatique) sans que tout l'écran soit recomposé.
            val snapshot = order
            val keys = stableKeys(snapshot)
            itemsIndexed(snapshot, key = { i, _ -> keys[i] }) { i, q ->
                ReorderableItem(reorder, key = keys[i]) { dragging ->
                    val isCurrent = i == current
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(if (dragging) white.copy(alpha = 0.18f) else if (isCurrent) white.copy(alpha = 0.10f) else Color.Transparent)
                            .clickable { player.jumpTo(i) }.heightIn(min = 58.dp).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(q.title, color = white.copy(alpha = if (i < current) 0.5f else 1f), fontSize = 16.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(q.artist, color = white.copy(alpha = 0.6f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (isCurrent) {
                            Icon(Icons.Rounded.GraphicEq, stringResource(R.string.cd_now_playing), tint = white, modifier = Modifier.padding(8.dp))
                        } else {
                            IconButton(onClick = { player.removeFromQueue(i) }) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.queue_remove), tint = white.copy(alpha = 0.7f))
                            }
                        }
                        Icon(Icons.Rounded.DragHandle, stringResource(R.string.cd_reorder), tint = white.copy(alpha = 0.6f),
                            modifier = Modifier.draggableHandle().padding(13.dp).size(22.dp))
                    }
                }
            }
            if (recos != null) recommendations(recos, inQueue = snapshot.mapTo(HashSet()) { it.mediaId.removePrefix("yt:") })
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.recommendations(r: RecoUi, inQueue: Set<String>) {
    val white = Color.White
    item(key = "reco-header") {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.reco_title), color = white, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(if (r.autoplay) R.string.reco_autoplay_on else R.string.reco_autoplay_off),
                    color = white.copy(alpha = 0.6f), fontSize = 13.sp)
            }
            // ∞ : enchaîner ces titres quand la file se termine
            Row(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (r.autoplay) white.copy(alpha = 0.9f) else white.copy(alpha = 0.15f))
                    .clickable(onClick = r.onToggleAutoplay).heightIn(min = 44.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.AllInclusive, stringResource(R.string.cd_autoplay),
                    tint = if (r.autoplay) Color.Black else white, modifier = Modifier.size(18.dp))
            }
        }
    }
    when (val s = r.state) {
        null, app.melo.ui.Remote.Loading -> item(key = "reco-loading") {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = white, strokeWidth = 2.dp)
            }
        }
        is app.melo.ui.Remote.Failed -> item(key = "reco-failed") {
            Text(stringResource(R.string.reco_unavailable), color = white.copy(alpha = 0.6f), fontSize = 14.sp,
                modifier = Modifier.padding(vertical = 8.dp))
        }
        is app.melo.ui.Remote.Ready -> {
            val list = s.value.filter { it.id !in inQueue }
            if (list.isEmpty()) item(key = "reco-empty") {
                Text(stringResource(R.string.reco_none), color = white.copy(alpha = 0.6f), fontSize = 14.sp)
            }
            items(list.size, key = { "reco-" + list[it].id }) { i ->
                val t = list[i]
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { r.onPlay(t) }
                        .heightIn(min = 60.dp).padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(t.thumbnailUrl, null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(white.copy(alpha = 0.1f)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = white, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist, color = white.copy(alpha = 0.6f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { r.onQueue(t) }) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, stringResource(R.string.add_to_queue), tint = white.copy(alpha = 0.8f))
                    }
                }
            }
        }
    }
}

/**
 * Clés stables des éléments de la file (indépendantes de leur position, pour que
 * le glisser ne perde pas l'élément) : identifiant + numéro d'occurrence.
 */
private fun stableKeys(list: List<QueueItem>): List<String> {
    val seen = HashMap<String, Int>()
    return list.map { q -> val n = seen.merge(q.mediaId, 1, Int::plus)!!; "${q.mediaId}#$n" }
}

/** Paroles synchronisées : la ligne en cours est mise en avant et reste au centre. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun LyricsPane(
    lyrics: Lyrics?, loading: Boolean, positionMs: Long, onSeek: (Long) -> Unit, modifier: Modifier, big: Boolean = false,
    /** Appui long sur une ligne : la partager en image. */
    onShareLine: ((String) -> Unit)? = null,
) {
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
                            fontSize = if (big) 34.sp else 27.sp, lineHeight = if (big) 42.sp else 34.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onSeek(line.timeMs) },
                                    onLongClick = if (onShareLine != null && line.text.isNotBlank()) ({ onShareLine(line.text) }) else null,
                                )
                                .padding(vertical = 9.dp),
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

/** Bouton de diffusion (Google Cast), seulement si les services Google sont disponibles. */
@Composable
private fun CastButton(modifier: Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val available = remember {
        runCatching { androidx.media3.cast.Cast.getSingletonInstance(context).castContextLoadFailure == null }.getOrDefault(false)
    }
    if (!available) return
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
        androidx.media3.cast.MediaRouteButton(modifier.size(48.dp), androidx.media3.cast.rememberMediaRouteButtonState())
    }
}
