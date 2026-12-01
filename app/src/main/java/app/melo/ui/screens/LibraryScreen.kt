package app.melo.ui.screens

import android.app.RecoverableSecurityException
import android.os.Build
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.melo.data.LocalTrack
import app.melo.data.PlaylistImport
import app.melo.data.formatDuration
import app.melo.data.label
import app.melo.ui.AppViewModel
import app.melo.ui.ResolvedPlaylist
import app.melo.ui.components.AvatarButton
import app.melo.ui.components.DownloadButton
import app.melo.ui.components.EmptyState
import app.melo.ui.components.LargeTitle
import app.melo.ui.components.LocalArtwork
import app.melo.ui.components.PillButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SearchField
import app.melo.ui.components.SectionTitle
import app.melo.ui.components.Segmented
import app.melo.ui.components.TrackRow
import app.melo.ui.components.rowStateOf
import app.melo.ui.theme.Melo
import app.melo.update.Updater
import kotlinx.coroutines.launch

private enum class LibView { SONGS, ARTISTS, PLAYLISTS }

@Composable
fun LibraryScreen(vm: AppViewModel, bottomPadding: Dp, onOpenSettings: () -> Unit, onGoSearch: () -> Unit) {
    val c = Melo.colors
    val all by vm.library.tracks.collectAsStateWithLifecycle()
    val loaded by vm.library.loaded.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val update by vm.updater.state.collectAsStateWithLifecycle()
    val playlists by vm.localPlaylists.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(LibView.SONGS) }
    var filter by rememberSaveable { mutableStateOf("") }
    var openPlaylist by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Suppression : Android peut exiger une confirmation (fichiers d'une installation précédente).
    var pendingDelete by remember { mutableStateOf<LocalTrack?>(null) }
    val confirmLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            pendingDelete?.let { vm.downloads.forget(it.uri) }
            vm.library.refresh()
        }
        pendingDelete = null
    }
    val delete: (LocalTrack) -> Unit = { t ->
        scope.launch {
            try {
                vm.library.delete(t)
                vm.downloads.forget(t.uri)
            } catch (e: SecurityException) {
                pendingDelete = t
                val sender = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                        MediaStore.createDeleteRequest(context.contentResolver, listOf(t.uri)).intentSender
                    Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && e is RecoverableSecurityException ->
                        e.userAction.actionIntent.intentSender
                    else -> null
                }
                sender?.let { confirmLauncher.launch(IntentSenderRequest.Builder(it).build()) }
            }
        }
    }

    // ---- Page d'une playlist
    val opened = playlists.firstOrNull { it.playlist.id == openPlaylist }
    if (opened != null) {
        BackHandler { openPlaylist = null }
        PlaylistPage(vm, opened, bottomPadding, onBack = { openPlaylist = null }, onDeleteTrack = delete,
            onDeletePlaylist = { vm.deletePlaylist(opened.playlist.id); openPlaylist = null })
        return
    }

    val shown = remember(all, filter) {
        if (filter.isBlank()) all else {
            val f = PlaylistImport.norm(filter)
            all.filter { PlaylistImport.norm(it.title).contains(f) || PlaylistImport.norm(it.artist).contains(f) }
        }
    }
    val artists = remember(all) {
        all.groupBy { it.artist.ifBlank { "—" } }.map { (name, list) -> name to list }.sortedBy { it.first.lowercase() }
    }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            LargeTitle(stringResource(R.string.tab_library)) {
                AvatarButton(onOpenSettings, stringResource(R.string.cd_settings))
            }
            if (all.isNotEmpty()) {
                Text(
                    stringResource(R.string.storage_summary, storage.tracks, Formatter.formatShortFileSize(context, storage.bytes),
                        Formatter.formatShortFileSize(context, storage.freeBytes)),
                    color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
        }

        (update as? Updater.State.Available)?.let { u ->
            item {
                Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp)).background(c.surface).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.SystemUpdate, null, tint = c.accent)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.update_banner, u.release.version), color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.installAppUpdate(u.release) }) {
                        Text(stringResource(R.string.update_install_short), color = c.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (loaded && all.isEmpty() && playlists.isEmpty()) {
            item {
                EmptyState(Icons.Rounded.LibraryMusic, stringResource(R.string.library_empty_title), stringResource(R.string.library_empty_body)) {
                    PillButton(stringResource(R.string.library_empty_action), null, onGoSearch, filled = true)
                }
            }
            return@LazyColumn
        }

        item {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.play), Icons.Rounded.PlayArrow, { vm.playLocal(shown, 0) }, Modifier.weight(1f))
                PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                    { if (shown.isNotEmpty()) vm.playLocal(shown, shown.indices.random(), shuffle = true) }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Segmented(
                options = listOf(
                    LibView.SONGS to stringResource(R.string.lib_songs, all.size),
                    LibView.ARTISTS to stringResource(R.string.lib_artists, artists.size),
                    LibView.PLAYLISTS to stringResource(R.string.lib_playlists, playlists.size),
                ),
                selected = view, onSelect = { view = it },
            )
            if (view != LibView.PLAYLISTS) {
                Spacer(Modifier.height(10.dp))
                SearchField(filter, { filter = it }, {}, { filter = "" }, stringResource(R.string.library_filter))
            }
        }

        if (view == LibView.SONGS && filter.isBlank() && all.size >= 6) {
            item {
                SectionTitle(stringResource(R.string.recently_added))
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(all.take(12), key = { _, t -> t.id }) { i, t ->
                        Column(Modifier.width(150.dp).clickable { vm.playLocal(all, i) }) {
                            LocalArtwork(t.uri, 150.dp, corner = 10.dp, maxPx = 450)
                            Spacer(Modifier.height(6.dp))
                            Text(t.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.artist, fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                SectionTitle(stringResource(R.string.all_songs))
            }
        }

        when (view) {
            LibView.SONGS -> localTracks(vm, shown, now?.mediaId, { i -> vm.playLocal(shown, i) }, delete)
            LibView.ARTISTS -> items(artists, key = { it.first }) { (name, list) ->
                Column(Modifier.fillMaxWidth().clickable { filter = name; view = LibView.SONGS }.padding(start = 20.dp)) {
                    Row(Modifier.height(56.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        LocalArtwork(list.first().uri, 40.dp, corner = 20.dp)
                        Spacer(Modifier.width(14.dp))
                        Text(name, color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${list.size}", color = c.textSecondary, fontSize = 15.sp)
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted, modifier = Modifier.size(22.dp))
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = c.separator)
                }
            }
            LibView.PLAYLISTS -> {
                if (playlists.isEmpty()) item {
                    EmptyState(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.lib_playlists_empty_title),
                        stringResource(R.string.lib_playlists_empty_body))
                }
                items(playlists, key = { it.playlist.id }) { p ->
                    Column(Modifier.fillMaxWidth().clickable { openPlaylist = p.playlist.id }.padding(start = 20.dp)) {
                        Row(Modifier.height(76.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            PlaylistCover(p, 60.dp)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.playlist.name, color = c.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(stringResource(R.string.playlist_counts, p.items.size, p.localTracks.size),
                                    color = c.textSecondary, fontSize = 13.sp)
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted)
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
                    }
                }
            }
        }
    }
}

/** Pochette d'une playlist : celle de son premier titre présent sur le téléphone. */
@Composable
private fun PlaylistCover(p: ResolvedPlaylist, size: Dp, corner: Dp = 8.dp) {
    val first = p.localTracks.firstOrNull()
    if (first != null) LocalArtwork(first.uri, size, corner = corner, maxPx = if (size > 100.dp) 600 else 240)
    else RemoteArtwork(p.items.firstOrNull()?.entry?.thumbnailUrl, size, corner)
}

private fun LazyListScope.localTracks(
    vm: AppViewModel,
    list: List<LocalTrack>,
    playingId: String?,
    onPlay: (Int) -> Unit,
    onDelete: (LocalTrack) -> Unit,
) = itemsIndexed(list, key = { _, t -> t.id }) { i, t -> LocalTrackRow(vm, t, playingId == "local:${t.id}", { onPlay(i) }, onDelete) }

@Composable
private fun LocalTrackRow(vm: AppViewModel, t: LocalTrack, playing: Boolean, onPlay: () -> Unit, onDelete: (LocalTrack) -> Unit) {
    val c = Melo.colors
    var menu by remember { mutableStateOf(false) }
    val target by vm.prefs.format.collectAsStateWithLifecycle()
    // Remplacement possible seulement pour un fichier téléchargé par Mélo dans un autre format
    val canReplace = t.format != target && vm.youtubeIdOf(t) != null
    TrackRow(
        title = t.title,
        subtitle = listOf(t.artist, formatDuration(t.durationMs / 1000), t.format?.label.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" · "),
        artwork = { LocalArtwork(t.uri, 48.dp) },
        playing = playing,
        onClick = onPlay,
        trailing = {
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more), tint = c.iconMuted)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (canReplace) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.replace_with_format, target.label)) },
                            onClick = { menu = false; vm.replaceWithCurrentFormat(t) },
                        )
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.delete_from_phone)) }, onClick = { menu = false; onDelete(t) })
                }
            }
        },
    )
}

@Composable
private fun PlaylistPage(
    vm: AppViewModel,
    p: ResolvedPlaylist,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onDeleteTrack: (LocalTrack) -> Unit,
    onDeletePlaylist: () -> Unit,
) {
    val c = Melo.colors
    val context = LocalContext.current
    val now by vm.player.now.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val items = remember(dl) { dl.associateBy { it.track.id } }
    val local = p.localTracks
    val missing = p.missing
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }

    if (renaming) {
        // Nom entièrement sélectionné : on peut le remplacer directement
        var name by remember {
            mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(
                p.playlist.name, androidx.compose.ui.text.TextRange(0, p.playlist.name.length)))
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.rename_playlist)) },
            text = {
                androidx.compose.material3.OutlinedTextField(name, { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.playlist_name)) })
            },
            confirmButton = { TextButton(onClick = { vm.renamePlaylist(p.playlist.id, name.text); renaming = false }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more), tint = c.accent) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.rename_playlist)) }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text(stringResource(R.string.delete_playlist)) }, onClick = { menu = false; onDeletePlaylist() })
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                PlaylistCover(p, 210.dp, corner = 14.dp)
                Spacer(Modifier.height(16.dp))
                Text(p.playlist.name, style = MaterialTheme.typography.headlineSmall, color = c.text, textAlign = TextAlign.Center)
                Text(
                    stringResource(R.string.playlist_page_counts, p.items.size, local.size, Formatter.formatShortFileSize(context, p.sizeBytes)),
                    color = c.textSecondary, fontSize = 13.sp, textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.play), Icons.Rounded.PlayArrow, { vm.playLocal(local, 0) }, Modifier.weight(1f), enabled = local.isNotEmpty())
                PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                    { if (local.isNotEmpty()) vm.playLocal(local, local.indices.random(), shuffle = true) }, Modifier.weight(1f), enabled = local.isNotEmpty())
            }
            if (missing.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                PillButton(stringResource(R.string.download_missing_long, missing.size), Icons.Rounded.Download,
                    { vm.downloads.enqueueAll(missing) }, Modifier.padding(horizontal = 20.dp).fillMaxWidth(), filled = true)
            }
            Spacer(Modifier.height(10.dp))
        }

        itemsIndexed(p.items, key = { _, e -> e.entry.id }) { _, e ->
            val file = e.local
            if (file != null) {
                LocalTrackRow(vm, file, now?.mediaId == "local:${file.id}", { vm.playLocal(local, local.indexOf(file)) }, onDeleteTrack)
            } else {
                val track = e.entry.toTrack()
                val item = items[track.id]
                TrackRow(
                    title = track.title,
                    subtitle = stringResource(R.string.not_on_phone, track.artist),
                    artwork = { RemoteArtwork(track.thumbnailUrl, 48.dp) },
                    playing = now?.mediaId == "yt:${track.id}",
                    onClick = { vm.play(missing, missing.indexOf(track)) },
                    trailing = {
                        DownloadButton(rowStateOf(item, false), item?.progress ?: 0f, { vm.download(track) }, { vm.downloads.cancel(track.id) })
                    },
                )
            }
        }
    }
}
