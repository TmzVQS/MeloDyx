package app.melo.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.LocalTrack
import app.melo.data.PlaylistEntry
import app.melo.data.PlaylistImport
import app.melo.data.formatDuration
import app.melo.ui.AppViewModel
import app.melo.ui.theme.Melo

/** Nom d'une nouvelle playlist (ou renommage). */
@Composable
fun PlaylistNameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember {
        mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length)))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.playlist_name)) })
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.text.trim()) }, enabled = name.text.isNotBlank()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Choix de la playlist où ajouter des titres, avec création possible. */
@Composable
fun AddToPlaylistDialog(vm: AppViewModel, entries: List<PlaylistEntry>, onDone: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val playlists by vm.localPlaylists.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    // Recherche : un bout de nom suffit (« 8 » trouve « 80s »), sans tenir compte des majuscules ni des accents
    var filter by remember { mutableStateOf("") }
    val shown = remember(playlists, filter) {
        val f = PlaylistImport.norm(filter.trim())
        if (f.isEmpty()) playlists else playlists.filter { PlaylistImport.norm(it.playlist.name).contains(f) }
    }

    fun added(name: String, n: Int) {
        val msg = if (n == 0) context.getString(R.string.already_in_playlist, name)
        else context.resources.getQuantityString(R.plurals.added_to_playlist, n, n, name)
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        onDone()
    }

    if (creating) {
        PlaylistNameDialog(stringResource(R.string.new_playlist), filter.trim(), onDismiss = { creating = false }) { name ->
            vm.createPlaylist(name, entries)
            added(name, entries.distinctBy { it.id }.size)
        }
        return
    }

    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.add_to_playlist)) },
        text = {
          Column {
            if (playlists.size > 1) {
                SearchField(filter, { filter = it }, {}, { filter = "" }, stringResource(R.string.search_playlists), sidePadding = 0.dp)
                Spacer(Modifier.height(8.dp))
            }
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { creating = true }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(c.surface), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Add, null, tint = c.accent)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(if (filter.isBlank()) stringResource(R.string.new_playlist) else stringResource(R.string.new_playlist_named, filter.trim()),
                            color = c.accent, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (shown.isEmpty() && filter.isNotBlank()) item {
                    Text(stringResource(R.string.no_playlist_match, filter.trim()), color = c.textSecondary, fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 12.dp))
                }
                items(shown, key = { it.playlist.id }) { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { added(p.playlist.name, vm.addToPlaylist(p.playlist.id, entries)) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (p.playlist.isFavorites) {
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(c.accent), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Favorite, null, tint = c.onAccent, modifier = Modifier.size(22.dp))
                            }
                        } else {
                            val first = p.localTracks.firstOrNull()
                            if (first != null) LocalArtwork(first.uri, 44.dp)
                            else RemoteArtwork(p.items.firstOrNull()?.entry?.thumbnailUrl, 44.dp)
                        }
                        Spacer(Modifier.width(12.dp))
                        // Déjà dans cette playlist (tous les titres choisis) : on le montre d'une coche
                        val already = remember(p, entries) { val ids = p.playlist.entries.mapTo(HashSet()) { it.id }; entries.all { it.id in ids } }
                        Column(Modifier.weight(1f)) {
                            Text(p.playlist.name, color = c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (already) stringResource(R.string.already_there) else context.resources.getQuantityString(R.plurals.n_titles, p.items.size, p.items.size),
                                color = if (already) c.accent else c.textSecondary, fontSize = 13.sp)
                        }
                        if (already) Icon(Icons.Rounded.CheckCircle, null, tint = c.accent, modifier = Modifier.size(22.dp))
                    }
                }
            }
          }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Confirmation avant suppression de fichiers du téléphone. */
@Composable
fun DeleteTracksDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val res = LocalContext.current.resources
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(res.getQuantityString(R.plurals.delete_tracks_title, count, count)) },
        text = { Text(stringResource(R.string.delete_tracks_body)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.delete), color = Melo.colors.accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Choisir des morceaux de la bibliothèque à ajouter (plein écran). */
@Composable
fun TrackPickerDialog(
    all: List<LocalTrack>,
    alreadyIn: (LocalTrack) -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: (List<LocalTrack>) -> Unit,
) {
    val c = Melo.colors
    var filter by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf(setOf<Long>()) }
    val shown = remember(all, filter) {
        if (filter.isBlank()) all else {
            val f = PlaylistImport.norm(filter)
            all.filter { PlaylistImport.norm(it.title).contains(f) || PlaylistImport.norm(it.artist).contains(f) }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = c.accent) }
                Text(stringResource(R.string.add_tracks), color = c.text, fontSize = 17.sp,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(onClick = { onConfirm(all.filter { it.id in picked }) }, enabled = picked.isNotEmpty()) {
                    Text(if (picked.isEmpty()) stringResource(R.string.add) else stringResource(R.string.add_n, picked.size), color = c.accent)
                }
            }
            SearchField(filter, { filter = it }, {}, { filter = "" }, stringResource(R.string.library_filter))
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.id }) { t ->
                    val inside = alreadyIn(t)
                    val on = t.id in picked
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = !inside) { picked = if (on) picked - t.id else picked + t.id }
                            .padding(start = 20.dp)
                    ) {
                        Row(Modifier.height(64.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            LocalArtwork(t.uri, 48.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.title, color = if (inside) c.textSecondary else c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (inside) stringResource(R.string.already_added)
                                    else listOf(t.artist, formatDuration(t.durationMs / 1000)).filter { it.isNotBlank() }.joinToString(" · "),
                                    color = c.textSecondary, fontSize = 13.sp, maxLines = 1,
                                )
                            }
                            SelectionMark(selected = on || inside, dimmed = inside)
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
                    }
                }
            }
        }
    }
}

/** Rond de sélection (vide ou coché). */
@Composable
fun SelectionMark(selected: Boolean, dimmed: Boolean = false) {
    val c = Melo.colors
    if (selected) {
        Icon(Icons.Rounded.CheckCircle, null, tint = if (dimmed) c.iconMuted else c.accent, modifier = Modifier.size(26.dp))
    } else {
        Icon(Icons.Rounded.RadioButtonUnchecked, null, tint = c.iconMuted, modifier = Modifier.size(26.dp))
    }
}

/**
 * Choix d'une pochette d'album de la bibliothèque pour une playlist.
 * Les albums présents dans la playlist sont proposés en premier.
 */
@Composable
fun AlbumCoverDialog(vm: AppViewModel, playlist: app.melo.ui.ResolvedPlaylist, onDone: () -> Unit) {
    val c = Melo.colors
    val albums by vm.albums.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf("") }
    val inPlaylist = remember(playlist) {
        playlist.localTracks.mapNotNullTo(HashSet()) { t -> t.album.takeIf { it.isNotBlank() }?.lowercase() }
    }
    val shown = remember(albums, inPlaylist, filter) {
        val sorted = albums.sortedWith(compareBy({ it.key !in inPlaylist }, { it.name.lowercase() }))
        if (filter.isBlank()) sorted else {
            val f = PlaylistImport.norm(filter)
            sorted.filter { PlaylistImport.norm(it.name).contains(f) || PlaylistImport.norm(it.artist).contains(f) }
        }
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.cover_from_album)) },
        text = {
            Column {
                OutlinedTextField(filter, { filter = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.library_filter)) })
                Spacer(Modifier.height(10.dp))
                if (albums.isEmpty()) {
                    Text(stringResource(R.string.cover_album_empty), color = c.textSecondary, fontSize = 14.sp)
                } else {
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(3),
                        modifier = Modifier.heightIn(max = 420.dp),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                    ) {
                        items(shown.size, key = { shown[it].key }) { i ->
                            val a = shown[i]
                            Column(Modifier.clickable { vm.setCoverFromAlbum(playlist.playlist.id, a); onDone() }) {
                                LocalArtwork(a.tracks.first().uri, 80.dp, corner = 8.dp, maxPx = 240,
                                    modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                                Spacer(Modifier.height(4.dp))
                                Text(a.name, color = c.text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(a.artist, color = c.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}
