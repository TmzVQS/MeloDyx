package app.melo.ui.screens

import android.app.RecoverableSecurityException
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.LocalTrack
import app.melo.data.PlaylistImport
import app.melo.data.formatDuration
import app.melo.ui.AppViewModel
import app.melo.ui.components.AvatarButton
import app.melo.ui.components.EmptyState
import app.melo.ui.components.LargeTitle
import app.melo.ui.components.LocalArtwork
import app.melo.ui.components.PillButton
import app.melo.ui.components.SearchField
import app.melo.ui.components.SectionTitle
import app.melo.ui.components.Segmented
import app.melo.ui.components.TrackRow
import app.melo.ui.theme.Melo
import app.melo.update.Updater
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch

private enum class LibView { SONGS, ARTISTS }

@Composable
fun LibraryScreen(vm: AppViewModel, bottomPadding: Dp, onOpenSettings: () -> Unit, onGoSearch: () -> Unit) {
    val c = Melo.colors
    val all by vm.library.tracks.collectAsStateWithLifecycle()
    val loaded by vm.library.loaded.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val update by vm.updater.state.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(LibView.SONGS) }
    var filter by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val shown = remember(all, filter) {
        if (filter.isBlank()) all else {
            val f = PlaylistImport.norm(filter)
            all.filter { PlaylistImport.norm(it.title).contains(f) || PlaylistImport.norm(it.artist).contains(f) }
        }
    }
    val artists = remember(all) {
        all.groupBy { it.artist.ifBlank { "—" } }.map { (name, list) -> name to list }.sortedBy { it.first.lowercase() }
    }

    // Suppression : Android peut exiger une confirmation (fichiers d'une installation précédente).
    var pendingDelete by remember { mutableStateOf<LocalTrack?>(null) }
    val confirmLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            pendingDelete?.let { vm.downloads.forget(it.uri) }
            vm.library.refresh()
        }
        pendingDelete = null
    }
    fun delete(t: LocalTrack) {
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

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            LargeTitle(stringResource(R.string.tab_library)) {
                AvatarButton(onOpenSettings, stringResource(R.string.cd_settings))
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
                    androidx.compose.material3.TextButton(onClick = { vm.installAppUpdate(u.release) }) {
                        Text(stringResource(R.string.update_install_short), color = c.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (loaded && all.isEmpty()) {
            item {
                EmptyState(Icons.Rounded.LibraryMusic, stringResource(R.string.library_empty_title), stringResource(R.string.library_empty_body)) {
                    PillButton(stringResource(R.string.library_empty_action), null, onGoSearch, filled = true)
                }
            }
            return@LazyColumn
        }

        item {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.play), Icons.Rounded.PlayArrow, { vm.playLocal(shown, 0) }, Modifier.weight(1f))
                PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                    { if (shown.isNotEmpty()) vm.playLocal(shown, shown.indices.random(), shuffle = true) }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Segmented(
                options = listOf(LibView.SONGS to stringResource(R.string.lib_songs, all.size), LibView.ARTISTS to stringResource(R.string.lib_artists, artists.size)),
                selected = view, onSelect = { view = it },
            )
            Spacer(Modifier.height(10.dp))
            SearchField(filter, { filter = it }, {}, { filter = "" }, stringResource(R.string.library_filter))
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
            LibView.SONGS -> itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
                var menu by remember { mutableStateOf(false) }
                TrackRow(
                    title = t.title,
                    subtitle = listOf(t.artist, formatDuration(t.durationMs / 1000)).filter { it.isNotBlank() }.joinToString(" · "),
                    artwork = { LocalArtwork(t.uri, 48.dp) },
                    playing = now?.mediaId == "local:${t.id}",
                    onClick = { vm.playLocal(shown, i) },
                    trailing = {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more), tint = c.iconMuted)
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.delete_from_phone)) }, onClick = { menu = false; delete(t) })
                            }
                        }
                    },
                )
            }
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
        }
    }
}
