package app.melo.ui.screens

import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.LocalTrack
import app.melo.data.PlaylistEntry
import app.melo.data.formatDuration
import app.melo.data.label
import app.melo.ui.AppViewModel
import app.melo.ui.components.AddToPlaylistDialog
import app.melo.ui.components.DeleteTracksDialog
import app.melo.ui.components.LocalArtwork
import app.melo.ui.components.TrackRow
import app.melo.ui.theme.Melo
import kotlinx.coroutines.launch

/**
 * Suppression de fichiers avec confirmation. Les fichiers qu'Android protège
 * (installation précédente) passent par sa propre confirmation, en une fois.
 */
class TrackDeleter internal constructor(
    /** Demande confirmation, puis supprime. */
    val request: (List<LocalTrack>) -> Unit,
    /** Supprime tout de suite (la confirmation a déjà été donnée ailleurs). */
    val deleteNow: (List<LocalTrack>) -> Unit = request,
)

@Composable
fun rememberTrackDeleter(vm: AppViewModel, onDeleted: () -> Unit = {}): TrackDeleter {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<List<LocalTrack>>(emptyList()) }
    var protected by remember { mutableStateOf<List<LocalTrack>>(emptyList()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) vm.forgetDeleted(protected)
        protected = emptyList()
        onDeleted()
    }
    fun delete(list: List<LocalTrack>) {
            scope.launch {
                val refused = vm.deleteTracks(list)
                if (refused.isEmpty()) { onDeleted(); return@launch }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    protected = refused
                    val sender = MediaStore.createDeleteRequest(context.contentResolver, refused.map { it.uri }).intentSender
                    launcher.launch(IntentSenderRequest.Builder(sender).build())
                } else {
                    Toast.makeText(context, context.resources.getQuantityString(R.plurals.delete_refused, refused.size, refused.size),
                        Toast.LENGTH_LONG).show()
                    onDeleted()
                }
            }
    }
    if (pending.isNotEmpty()) {
        DeleteTracksDialog(pending.size, onDismiss = { pending = emptyList() }) {
            val list = pending
            pending = emptyList()
            delete(list)
        }
    }
    return remember { TrackDeleter(request = { if (it.isNotEmpty()) pending = it }, deleteNow = { if (it.isNotEmpty()) delete(it) }) }
}

/** Ligne d'un morceau du téléphone, avec son menu (file, playlist, favori, format, suppression). */
@Composable
fun LocalTrackRow(
    vm: AppViewModel,
    t: LocalTrack,
    playing: Boolean,
    onPlay: () -> Unit,
    deleter: TrackDeleter,
    selected: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    /** Action supplémentaire en tête du menu (ex. « Retirer de la playlist »). */
    extraAction: Pair<String, () -> Unit>? = null,
) {
    val c = Melo.colors
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf<List<PlaylistEntry>?>(null) }
    var editing by remember { mutableStateOf(false) }
    val target by vm.prefs.format.collectAsStateWithLifecycle()
    val favs by vm.favoriteIds.collectAsStateWithLifecycle()
    val fav = vm.isFavorite(t, favs)
    val canReplace = t.format != target && vm.youtubeIdOf(t) != null

    addTo?.let { AddToPlaylistDialog(vm, it) { addTo = null } }
    if (editing) app.melo.ui.components.EditTrackDialog(vm, t) { editing = false }

    TrackRow(
        title = t.title,
        subtitle = listOf(t.artist, formatDuration(t.durationMs / 1000), t.formatLabel)
            .filter { it.isNotBlank() }.joinToString(" · "),
        artwork = { LocalArtwork(t.uri, 48.dp) },
        playing = playing,
        onClick = onPlay,
        onLongClick = onLongClick,
        selected = selected,
        trailing = {
            if (fav) Icon(Icons.Rounded.Favorite, stringResource(R.string.cd_favorite), tint = c.accent,
                modifier = Modifier.padding(end = 2.dp).height(16.dp))
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more), tint = c.iconMuted) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    InPlaylistsHeader(vm.playlistsContaining(vm.idsOf(t)))
                    extraAction?.let { (label, action) ->
                        MenuItem(label, Icons.Rounded.RemoveCircleOutline) { menu = false; action() }
                    }
                    MenuItem(stringResource(R.string.play_next), Icons.AutoMirrored.Rounded.PlaylistPlay) { menu = false; vm.playNext(listOf(t)) }
                    MenuItem(stringResource(R.string.add_to_queue), Icons.AutoMirrored.Rounded.QueueMusic) { menu = false; vm.addToQueue(listOf(t)) }
                    MenuItem(stringResource(R.string.add_to_playlist), Icons.AutoMirrored.Rounded.PlaylistAdd) { menu = false; addTo = listOf(vm.entryOf(t)) }
                    MenuItem(stringResource(if (fav) R.string.unfavorite else R.string.favorite), Icons.Rounded.Favorite) {
                        menu = false; vm.toggleFavorite(vm.entryOf(t))
                    }
                    MenuItem(stringResource(R.string.edit_info), Icons.Rounded.Edit) { menu = false; editing = true }
                    MenuItem(stringResource(R.string.share), Icons.Rounded.Share) {
                        menu = false; app.melo.data.ShareCard.shareTrack(context, t.title, t.artist, vm.youtubeIdOf(t))
                    }
                    if (canReplace) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.replace_with_format, target.label)) },
                            onClick = { menu = false; vm.replaceWithCurrentFormat(t) })
                    }
                    HorizontalDivider()
                    MenuItem(stringResource(R.string.delete_from_phone), Icons.Rounded.Delete) { menu = false; deleter.request(listOf(t)) }
                }
            }
        },
    )
}

@Composable
private fun MenuItem(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = onClick)
}

/** Barre affichée en mode sélection : nombre, tout sélectionner, actions. */
@Composable
fun SelectionBar(
    count: Int,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    onClose: () -> Unit,
    actions: List<Pair<String, () -> Unit>>,
) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    Column(Modifier.fillMaxWidth().background(c.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.cancel), tint = c.accent) }
            Text(res.getQuantityString(R.plurals.n_selected, count, count), color = c.text, fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = onToggleAll) {
                Text(stringResource(if (allSelected) R.string.select_none else R.string.select_all), color = c.accent)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
            actions.forEach { (label, action) ->
                TextButton(onClick = action, enabled = count > 0) { Text(label, color = if (count > 0) c.accent else c.iconMuted) }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
    }
}


/** En tête du menu d'un morceau : les playlists qui le contiennent déjà. */
@Composable
fun InPlaylistsHeader(names: List<String>) {
    val c = Melo.colors
    Text(
        if (names.isEmpty()) stringResource(R.string.in_no_playlist) else stringResource(R.string.in_playlists, names.joinToString(", ")),
        color = c.textSecondary, fontSize = 13.sp, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 260.dp),
    )
    HorizontalDivider()
}
