package app.melo.ui.screens

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import app.melo.data.Track
import app.melo.data.formatDuration
import app.melo.download.Downloads
import app.melo.ui.DownloadedIndex
import app.melo.ui.components.DownloadButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.TrackRow
import app.melo.ui.components.rowStateOf

/** Lignes de morceaux en ligne, avec écoute au toucher et bouton de téléchargement. */
fun LazyListScope.onlineTracks(
    tracks: List<Track>,
    index: DownloadedIndex,
    items: Map<String, Downloads.Item>,
    playingId: String?,
    onPlay: (Int) -> Unit,
    onDownload: (Track) -> Unit,
    onCancel: (Track) -> Unit,
) {
    itemsIndexed(tracks, key = { _, t -> t.id }) { i, t ->
        OnlineTrackRow(t, index.contains(t), items[t.id], playingId == "yt:${t.id}", { onPlay(i) }, { onDownload(t) }, { onCancel(t) })
    }
}

@Composable
private fun OnlineTrackRow(
    t: Track,
    onPhone: Boolean,
    item: Downloads.Item?,
    playing: Boolean,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    val subtitle = listOf(t.artist, formatDuration(t.durationSec)).filter { it.isNotBlank() }.joinToString(" · ")
    TrackRow(
        title = t.title,
        subtitle = subtitle,
        artwork = { RemoteArtwork(t.thumbnailUrl, 48.dp) },
        playing = playing,
        onClick = onPlay,
        trailing = { DownloadButton(rowStateOf(item, onPhone), item?.progress ?: 0f, onDownload, onCancel) },
    )
}
