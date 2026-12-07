package app.melo.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveCircle
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.PlaylistEntry
import app.melo.data.formatDuration
import app.melo.ui.AppViewModel
import app.melo.ui.ResolvedEntry
import app.melo.ui.ResolvedPlaylist
import app.melo.ui.components.AddToPlaylistDialog
import app.melo.ui.components.DownloadButton
import app.melo.ui.components.LocalArtwork
import app.melo.ui.components.PillButton
import app.melo.ui.components.PlaylistNameDialog
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.TrackPickerDialog
import app.melo.ui.components.TrackRow
import app.melo.ui.components.rowStateOf
import app.melo.ui.theme.Melo
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Page d'une playlist : lecture, sélection, et mode « Modifier » (ordre, retrait, ajout). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaylistPage(vm: AppViewModel, p: ResolvedPlaylist, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val res = context.resources
    val now by vm.player.now.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val library by vm.library.tracks.collectAsStateWithLifecycle()
    val downloadItems = remember(dl) { dl.associateBy { it.track.id } }
    val local = p.localTracks
    val missing = p.missing
    val pid = p.playlist.id
    val isAuto = pid in app.melo.data.SmartPlaylists.AUTO_IDS
    val isSmart = p.playlist.isSmart
    val editable = !isAuto && !isSmart
    val pins by vm.pins.collectAsStateWithLifecycle()
    val pinned = "pl:$pid" in pins
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    var editingRules by remember { mutableStateOf(false) }
    var pickingFolder by remember { mutableStateOf(false) }
    val allPlaylists by vm.localPlaylists.collectAsStateWithLifecycle()

    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var pickingAlbumCover by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<Set<String>?>(null) }
    var addTo by remember { mutableStateOf<List<PlaylistEntry>?>(null) }
    val deleter = rememberTrackDeleter(vm) { selection = null }
    // Recherche dans une grande playlist (titre, artiste, album)
    var filter by androidx.compose.runtime.saveable.rememberSaveable(pid) { mutableStateOf("") }
    val shown = remember(p.items, filter) {
        if (filter.isBlank()) p.items
        else p.items.filter { matchesQuery(filter, it.entry.title, it.entry.artist, it.local?.title.orEmpty(), it.local?.artist.orEmpty(), it.local?.album.orEmpty()) }
    }
    val coverVersions by vm.coverVersions.collectAsStateWithLifecycle()
    val hasCover = coverVersions.containsKey(pid)
    val exportM3u = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri -> if (uri != null) vm.exportPlaylistM3u(uri, p) }
    val pickCover = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) vm.setCover(pid, uri) }

    if (renaming) {
        PlaylistNameDialog(stringResource(R.string.rename_playlist), p.playlist.name, onDismiss = { renaming = false }) {
            vm.renamePlaylist(pid, it); renaming = false
        }
    }
    addTo?.let { AddToPlaylistDialog(vm, it) { addTo = null; selection = null } }
    if (pickingAlbumCover) app.melo.ui.components.AlbumCoverDialog(vm, p) { pickingAlbumCover = false }
    if (picking) {
        val inside = p.items.mapNotNullTo(HashSet()) { it.local?.id }
        TrackPickerDialog(library, alreadyIn = { it.id in inside }, onDismiss = { picking = false }) { picked ->
            picking = false
            vm.addToPlaylist(pid, picked.map(vm::entryOf))
        }
    }

    if (editingRules) {
        p.playlist.smart?.let { rules ->
            app.melo.ui.components.SmartPlaylistDialog(p.playlist.name, rules, onDismiss = { editingRules = false }) { name, r ->
                editingRules = false
                vm.updateSmartPlaylist(pid, r)
                if (name != p.playlist.name) vm.renamePlaylist(pid, name)
            }
        }
    }
    if (pickingFolder) {
        app.melo.ui.components.FolderPickerDialog(
            folders = allPlaylists.mapNotNull { it.playlist.folder }.distinct().sortedBy { it.lowercase() },
            current = p.playlist.folder, onDismiss = { pickingFolder = false },
        ) { pickingFolder = false; vm.setFolder(pid, it) }
    }

    if (editing && editable) {
        BackHandler { editing = false }
        PlaylistEditor(vm, p, bottomPadding, onDone = { editing = false }, onAdd = { picking = true }, onRename = { renaming = true })
        return
    }
    val sel = selection
    if (sel != null) BackHandler { selection = null }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        if (sel != null) {
            stickyHeader {
                val pickedEntries = p.items.filter { it.entry.id in sel }
                val pickedLocal = pickedEntries.mapNotNull { it.local }
                SelectionBar(
                    count = sel.size,
                    allSelected = sel.size == p.items.size,
                    onToggleAll = { selection = if (sel.size == p.items.size) emptySet() else p.items.mapTo(HashSet()) { it.entry.id } },
                    onClose = { selection = null },
                    actions = listOfNotNull(
                        if (editable) stringResource(R.string.remove_short) to { vm.removeFromPlaylist(pid, sel); selection = null } else null,
                        stringResource(R.string.add_to_playlist_short) to { addTo = pickedEntries.map { it.entry } },
                        stringResource(R.string.delete) to { deleter.request(pickedLocal) },
                    ),
                )
            }
        } else item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
                Spacer(Modifier.weight(1f))
                if (editable) TextButton(onClick = { editing = true }) { Text(stringResource(R.string.edit), color = c.accent, fontWeight = FontWeight.SemiBold) }
                if (isSmart) TextButton(onClick = { editingRules = true }) { Text(stringResource(R.string.smart_edit), color = c.accent, fontWeight = FontWeight.SemiBold) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more), tint = c.accent) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(if (pinned) R.string.unpin else R.string.pin)) },
                            onClick = { menu = false; vm.togglePin("pl:$pid") })
                        if (!isAuto) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.change_cover)) }, onClick = {
                                menu = false
                                pickCover.launch(androidx.activity.result.PickVisualMediaRequest(
                                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                            })
                            DropdownMenuItem(text = { Text(stringResource(R.string.cover_from_album)) }, onClick = {
                                menu = false; pickingAlbumCover = true
                            })
                        }
                        if (hasCover) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.remove_cover)) }, onClick = { menu = false; vm.removeCover(pid) })
                        }
                        if (p.localTracks.isNotEmpty()) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.m3u_export)) }, onClick = {
                                menu = false; exportM3u.launch(app.melo.data.M3uExport.fileName(p.playlist.name))
                            })
                        }
                        // Titres retirés à la main : on peut les remettre (ou les reprendre de la source)
                        if (editable && (p.playlist.removedEntries.isNotEmpty() || p.playlist.removed.isNotEmpty())) {
                            val n = maxOf(p.playlist.removedEntries.size, p.playlist.removed.size)
                            DropdownMenuItem(text = { Text(res.getQuantityString(R.plurals.restore_removed, n, n)) },
                                onClick = { menu = false; vm.restoreRemovedTracks(pid) })
                        }
                        if (p.playlist.canSync) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.sync_now)) }, enabled = pid !in syncing,
                                onClick = { menu = false; vm.syncPlaylist(pid) })
                        }
                        if (!p.playlist.isFavorites && !isAuto) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.move_to_folder)) }, onClick = { menu = false; pickingFolder = true })
                            DropdownMenuItem(text = { Text(stringResource(R.string.rename_playlist)) }, onClick = { menu = false; renaming = true })
                            DropdownMenuItem(text = { Text(stringResource(R.string.delete_playlist)) }, onClick = {
                                menu = false
                                vm.deletePlaylist(pid); onBack()
                                android.widget.Toast.makeText(context, context.getString(R.string.trash_moved), android.widget.Toast.LENGTH_LONG).show()
                            })
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                PlaylistCover(p, 210.dp, corner = 14.dp)
                Spacer(Modifier.height(16.dp))
                Text(p.playlist.name, style = MaterialTheme.typography.headlineSmall, color = c.text, textAlign = TextAlign.Center)
                Text(
                    listOfNotNull(
                        if (isAuto) stringResource(R.string.auto_badge) else if (isSmart) stringResource(R.string.smart_badge) else null,
                        res.getQuantityString(R.plurals.n_titles, p.items.size, p.items.size),
                        if (isSmart) null else stringResource(R.string.n_on_phone, local.size),
                        Formatter.formatShortFileSize(context, p.sizeBytes),
                    ).joinToString(" · "),
                    color = c.textSecondary, fontSize = 13.sp, textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(14.dp))
            // Playlists automatiques : on lit aussi les titres écoutés en ligne
            val playable = if (isAuto) p.items.isNotEmpty() else local.isNotEmpty()
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.play), Icons.Rounded.PlayArrow,
                    { if (isAuto) vm.playResolved(p.items, 0) else vm.playLocal(local, 0) }, Modifier.weight(1f), enabled = playable)
                PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle, {
                    if (isAuto) { if (p.items.isNotEmpty()) vm.playResolved(p.items, p.items.indices.random(), shuffle = true) }
                    else if (local.isNotEmpty()) vm.playLocal(local, local.indices.random(), shuffle = true)
                }, Modifier.weight(1f), enabled = playable)
            }
            // Aléatoire intelligent : la playlist mélangée, avec des découvertes dans le même esprit
            if (p.items.size >= 3) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.padding(horizontal = 20.dp)) {
                    PillButton(stringResource(R.string.smart_shuffle), Icons.Rounded.AutoAwesome, { vm.smartShuffle(p.items) }, Modifier.weight(1f))
                }
            }
            if (p.playlist.canSync) {
                Spacer(Modifier.height(12.dp))
                SyncCard(vm, p.playlist, pid in syncing)
            }
            // Titres de cette playlist qui n'ont pas été retrouvés : à chercher soi-même
            p.playlist.sourceKey?.let { key -> MissingTracksCard(vm, key, Modifier.padding(top = 6.dp)) }
            if (missing.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                PillButton(androidx.compose.ui.platform.LocalContext.current.resources.getQuantityString(R.plurals.download_missing_long, missing.size, missing.size), Icons.Rounded.Download,
                    { vm.downloads.enqueueAll(missing) }, Modifier.padding(horizontal = 20.dp).fillMaxWidth(), filled = true)
            }
            if (p.items.isEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text(stringResource(when { isAuto -> R.string.auto_empty; isSmart -> R.string.smart_empty; else -> R.string.playlist_empty_hint }),
                    color = c.textSecondary, fontSize = 14.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp))
                if (editable) {
                    Spacer(Modifier.height(12.dp))
                    PillButton(stringResource(R.string.add_tracks), Icons.Rounded.Add, { picking = true },
                        Modifier.padding(horizontal = 20.dp).fillMaxWidth())
                }
            }
            Spacer(Modifier.height(10.dp))
            if (p.items.size >= 8) {
                app.melo.ui.components.SearchField(filter, { filter = it }, {}, { filter = "" }, stringResource(R.string.playlist_filter))
                if (filter.isNotBlank() && shown.isEmpty()) Text(stringResource(R.string.playlist_filter_none), color = c.textSecondary, fontSize = 14.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
                Spacer(Modifier.height(8.dp))
            }
        }

        itemsIndexed(shown, key = { _, e -> e.entry.id }) { _, e ->
            val toggle = { selection = sel?.let { if (e.entry.id in it) it - e.entry.id else it + e.entry.id } }
            val startSelection = { selection = (sel ?: emptySet()) + e.entry.id }
            val file = e.local
            if (file != null) {
                LocalTrackRow(
                    vm, file, playing = now?.mediaId == "local:${file.id}",
                    onPlay = {
                        if (sel != null) toggle()
                        else if (isAuto) vm.playResolved(p.items, p.items.indexOf(e))
                        else vm.playLocal(local, local.indexOf(file))
                    },
                    deleter = deleter,
                    selected = sel?.let { e.entry.id in it },
                    onLongClick = startSelection,
                    extraAction = if (editable) stringResource(R.string.remove_from_playlist) to { vm.removeFromPlaylist(pid, setOf(e.entry.id)) } else null,
                )
            } else {
                MissingEntryRow(vm, e, downloadItems, now?.mediaId, sel?.let { e.entry.id in it },
                    onClick = {
                        if (sel != null) toggle()
                        else if (isAuto) vm.playResolved(p.items, p.items.indexOf(e))
                        else e.entry.toTrack()?.let { t -> vm.play(missing, missing.indexOf(t)) }
                    },
                    onLongClick = startSelection)
            }
        }
    }
}

/** Réglages de synchronisation d'une playlist importée. */
@Composable
private fun SyncCard(vm: AppViewModel, p: app.melo.data.LocalPlaylist, running: Boolean) {
    val c = Melo.colors
    Column(Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(c.surface)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.sync_auto), color = c.text, fontSize = 16.sp)
                val last = if (p.lastSync > 0) android.text.format.DateUtils.getRelativeTimeSpanString(p.lastSync).toString() else "—"
                Text(if (running) stringResource(R.string.sync_running) else stringResource(R.string.sync_last, last),
                    color = c.textSecondary, fontSize = 12.sp)
            }
            androidx.compose.material3.Switch(p.autoSync, { vm.setSyncOptions(p.id, it, p.autoDownload) },
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
        }
        HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sync_auto_download), color = c.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
            androidx.compose.material3.Switch(p.autoDownload, { vm.setSyncOptions(p.id, p.autoSync, it) },
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
        }
        HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
        Row(Modifier.fillMaxWidth().clickable(enabled = !running) { vm.syncPlaylist(p.id) }.padding(horizontal = 16.dp).height(48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sync_now), color = if (running) c.iconMuted else c.accent, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (running) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
        }
    }
    Text(stringResource(R.string.sync_footer), color = c.textSecondary, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 36.dp, vertical = 6.dp))
}

/** Titre absent du téléphone : téléchargeable s'il a un lien YouTube, sinon signalé comme supprimé. */
@Composable
private fun MissingEntryRow(
    vm: AppViewModel,
    e: ResolvedEntry,
    downloadItems: Map<String, app.melo.download.Downloads.Item>,
    playingId: String?,
    selected: Boolean?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val track = e.entry.toTrack()
    val item = track?.let { downloadItems[it.id] }
    TrackRow(
        title = e.entry.title,
        subtitle = if (track != null) stringResource(R.string.not_on_phone, e.entry.artist) else stringResource(R.string.file_deleted, e.entry.artist),
        artwork = { RemoteArtwork(e.entry.thumbnailUrl, 48.dp) },
        playing = track != null && playingId == "yt:${track.id}",
        onClick = onClick,
        onLongClick = onLongClick,
        selected = selected,
        dimmed = true,
        trailing = {
            if (track != null) {
                DownloadButton(rowStateOf(item, false), item?.progress ?: 0f, { vm.download(track) }, { vm.downloads.cancel(track.id) })
            }
        },
    )
}

/** Mode « Modifier » : glisser pour réordonner, ⊖ pour retirer, ajouter des morceaux. */
@Composable
private fun PlaylistEditor(vm: AppViewModel, p: ResolvedPlaylist, bottomPadding: Dp, onDone: () -> Unit, onAdd: () -> Unit, onRename: () -> Unit) {
    val c = Melo.colors
    val pid = p.playlist.id
    // Copie locale de l'ordre pendant le glisser ; enregistrée à chaque déplacement
    var order by remember(pid) { mutableStateOf(p.items) }
    LaunchedEffect(p.items) {
        // Titres ajoutés ou retirés ailleurs : on resynchronise en gardant l'ordre affiché
        val ids = p.items.mapTo(HashSet()) { it.entry.id }
        val kept = order.filter { it.entry.id in ids }.map { o -> p.items.first { it.entry.id == o.entry.id } }
        val added = p.items.filter { n -> kept.none { it.entry.id == n.entry.id } }
        order = kept + added
    }
    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val fromIdx = order.indexOfFirst { it.entry.id == from.key }
        val toIdx = order.indexOfFirst { it.entry.id == to.key }
        if (fromIdx >= 0 && toIdx >= 0) {
            order = order.toMutableList().apply { add(toIdx, removeAt(fromIdx)) }
            vm.reorderPlaylist(pid, order.map { it.entry.id })
        }
    }

    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = bottomPadding)) {
        item(key = "header") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.playlist.name, color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp))
                if (!p.playlist.isFavorites) TextButton(onClick = onRename) { Text(stringResource(R.string.rename_playlist), color = c.accent) }
                TextButton(onClick = onDone) { Text(stringResource(R.string.done), color = c.accent, fontWeight = FontWeight.Bold) }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 6.dp).background(c.background),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PillButton(stringResource(R.string.add_tracks), Icons.Rounded.Add, onAdd, Modifier.fillMaxWidth())
            }
            Text(stringResource(R.string.edit_hint), color = c.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            HorizontalDivider(thickness = 0.5.dp, color = c.separator)
        }
        itemsIndexed(order, key = { _, e -> e.entry.id }) { _, e ->
            ReorderableItem(reorderState, key = e.entry.id) { dragging ->
                Row(
                    Modifier.fillMaxWidth().background(if (dragging) c.elevated else c.background).padding(start = 8.dp, end = 4.dp).height(64.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { vm.removeFromPlaylist(pid, setOf(e.entry.id)) }) {
                        Icon(Icons.Rounded.RemoveCircle, stringResource(R.string.remove_from_playlist), tint = c.accent)
                    }
                    val file = e.local
                    if (file != null) LocalArtwork(file.uri, 44.dp) else RemoteArtwork(e.entry.thumbnailUrl, 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.entry.title, color = c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOf(e.entry.artist, formatDuration(e.entry.durationSec)).filter { it.isNotBlank() }.joinToString(" · "),
                            color = c.textSecondary, fontSize = 13.sp, maxLines = 1)
                    }
                    Icon(Icons.Rounded.DragHandle, stringResource(R.string.cd_reorder), tint = c.iconMuted,
                        modifier = Modifier.draggableHandle().padding(12.dp).size(24.dp))
                }
            }
        }
    }
}

/** Page d'un album. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumPage(vm: AppViewModel, a: Album, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val now by vm.player.now.collectAsStateWithLifecycle()
    val pins by vm.pins.collectAsStateWithLifecycle()
    val pinned = "al:${a.key}" in pins
    val deleter = rememberTrackDeleter(vm)
    val minutes = (a.tracks.sumOf { it.durationMs } / 60_000).toInt()
    val multiDisc = a.discs > 1
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { vm.togglePin("al:${a.key}") }) {
                    Text(stringResource(if (pinned) R.string.unpin else R.string.pin), color = c.accent, fontWeight = FontWeight.SemiBold)
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                LocalArtwork(a.tracks.first().uri, 220.dp, corner = 14.dp, maxPx = 700)
                Spacer(Modifier.height(16.dp))
                Text(a.name, style = MaterialTheme.typography.headlineSmall, color = c.text, textAlign = TextAlign.Center)
                Text(a.artist, color = c.accent, fontSize = 17.sp, textAlign = TextAlign.Center,
                    modifier = androidx.compose.ui.Modifier.clickable { vm.open(app.melo.ui.Route.Artist(app.melo.data.LyricsRepo.mainArtist(a.artist))) }.padding(4.dp))
                Text(
                    listOfNotNull(
                        if (a.year > 0) "${a.year}" else null,
                        context.resources.getQuantityString(R.plurals.n_titles, a.tracks.size, a.tracks.size),
                        if (minutes > 0) stringResource(R.string.album_duration, minutes) else null,
                        Formatter.formatShortFileSize(context, a.tracks.sumOf { it.sizeBytes }),
                    ).joinToString(" · "),
                    color = c.textSecondary, fontSize = 13.sp,
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.play), Icons.Rounded.PlayArrow, { vm.playLocal(a.tracks, 0) }, Modifier.weight(1f))
                PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                    { vm.playLocal(a.tracks, a.tracks.indices.random(), shuffle = true) }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            // L'album en entier sur YouTube Music : écouter ou télécharger les titres manquants
            PillButton(stringResource(R.string.full_album), Icons.Rounded.Album,
                { vm.open(app.melo.ui.Route.Album(null, a.artist, a.name)) }, Modifier.padding(horizontal = 20.dp).fillMaxWidth())
            Spacer(Modifier.height(10.dp))
        }
        a.tracks.forEachIndexed { i, t ->
            // Albums sur plusieurs disques : un intertitre à chaque nouveau disque
            if (multiDisc && (i == 0 || a.tracks[i - 1].discNumber != t.discNumber) && t.discNumber > 0) {
                item(key = "disc-${t.discNumber}") {
                    Text(stringResource(R.string.disc_n, t.discNumber), color = c.textSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp))
                }
            }
            item(key = t.id) {
                LocalTrackRow(vm, t, playing = now?.mediaId == "local:${t.id}", onPlay = { vm.playLocal(a.tracks, i) }, deleter = deleter)
            }
        }
    }
}
