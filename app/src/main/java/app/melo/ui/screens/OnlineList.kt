package app.melo.ui.screens

import androidx.compose.material.icons.rounded.Share
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import app.melo.ui.components.DropdownMenu
import app.melo.ui.components.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpOffset
import app.melo.R
import app.melo.ui.AppViewModel
import app.melo.ui.components.AddToPlaylistDialog
import androidx.compose.ui.unit.dp
import app.melo.data.Track
import app.melo.data.formatDuration
import app.melo.download.Downloads
import app.melo.ui.DownloadedIndex
import app.melo.ui.components.DownloadButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.TrackRow
import app.melo.ui.components.rowStateOf

/**
 * Lignes de morceaux en ligne : toucher pour écouter, flèche pour télécharger,
 * appui long pour le menu (lire ensuite, file d'attente, playlist).
 */
fun LazyListScope.onlineTracks(
    tracks: List<Track>,
    index: DownloadedIndex,
    items: Map<String, Downloads.Item>,
    playingId: String?,
    onPlay: (Int) -> Unit,
    onDownload: (Track) -> Unit,
    onCancel: (Track) -> Unit,
    vm: AppViewModel? = null,
) {
    itemsIndexed(tracks, key = { _, t -> t.id }) { i, t ->
        OnlineTrackRow(vm, t, i == 0, i == tracks.lastIndex, index.contains(t), items[t.id], playingId == "yt:${t.id}", { onPlay(i) }, { onDownload(t) }, { onCancel(t) })
    }
}

@Composable
private fun OnlineTrackRow(
    vm: AppViewModel?,
    t: Track,
    first: Boolean,
    last: Boolean,
    onPhone: Boolean,
    item: Downloads.Item?,
    playing: Boolean,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf(false) }
    if (addTo && vm != null) AddToPlaylistDialog(vm, listOf(vm.entryOf(t))) { addTo = false }
    val subtitle = listOf(t.artist, formatDuration(t.durationSec)).filter { it.isNotBlank() }.joinToString(" · ")
    Box {
        TrackRow(
            title = t.title,
            subtitle = subtitle,
            artwork = { RemoteArtwork(t.thumbnailUrl, 48.dp) },
            playing = playing,
            first = first, last = last,
            onClick = onPlay,
            onLongClick = if (vm != null) ({ menu = true }) else null,
            trailing = { DownloadButton(rowStateOf(item, onPhone), item?.progress ?: 0f, onDownload, onCancel) },
        )
        if (vm != null) DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, offset = DpOffset(88.dp, 0.dp)) {
            InPlaylistsHeader(vm.playlistsContaining(setOf(t.id)))
            DropdownMenuItem(text = { Text(stringResource(R.string.play_next)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null) },
                onClick = { menu = false; vm.playNextOnline(t) })
            DropdownMenuItem(text = { Text(stringResource(R.string.add_to_queue)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) },
                onClick = { menu = false; vm.addToQueueOnline(t) })
            DropdownMenuItem(text = { Text(stringResource(R.string.add_to_playlist)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
                onClick = { menu = false; addTo = true })
            val shareContext = androidx.compose.ui.platform.LocalContext.current
            DropdownMenuItem(text = { Text(stringResource(R.string.share)) },
                leadingIcon = { Icon(Icons.Rounded.Share, null) },
                onClick = { menu = false; app.melo.data.ShareCard.shareTrack(shareContext, t.title, t.artist, t.id) })
        }
    }
}
