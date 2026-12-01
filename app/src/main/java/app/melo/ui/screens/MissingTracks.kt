package app.melo.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.MissingTrack
import app.melo.data.SearchMode
import app.melo.data.Track
import app.melo.data.formatDuration
import app.melo.ui.AppViewModel
import app.melo.ui.Remote
import app.melo.ui.components.EmptyState
import app.melo.ui.components.PillButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SearchField
import app.melo.ui.components.Segmented
import app.melo.ui.theme.Melo

/** Carte « Titres introuvables (N) » : ouvre la liste. Rien n'est affiché s'il n'y en a pas. */
@Composable
fun MissingTracksCard(vm: AppViewModel, sourceKey: String? = null, modifier: Modifier = Modifier) {
    val c = Melo.colors
    val all by vm.notFound.collectAsStateWithLifecycle()
    val list = if (sourceKey == null) all else all.filter { it.sourceKey == sourceKey }
    var open by remember { mutableStateOf(false) }
    if (list.isEmpty()) return
    if (open) MissingTracksDialog(vm, sourceKey) { open = false }
    val res = LocalContext.current.resources
    Row(
        modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(c.surface).clickable { open = true }.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.SearchOff, null, tint = c.accent)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(res.getQuantityString(R.plurals.missing_card_title, list.size, list.size), color = c.text, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.missing_card_sub), color = c.textSecondary, fontSize = 13.sp)
        }
        Text(stringResource(R.string.see_all), color = c.accent, fontSize = 15.sp)
    }
}

/** Liste des titres introuvables, par playlist, avec « Chercher » sur chacun. */
@Composable
fun MissingTracksDialog(vm: AppViewModel, sourceKey: String?, onDismiss: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val res = context.resources
    val all by vm.notFound.collectAsStateWithLifecycle()
    val list = if (sourceKey == null) all else all.filter { it.sourceKey == sourceKey }
    var searching by remember { mutableStateOf<MissingTrack?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.done), color = c.accent, fontWeight = FontWeight.Bold) }
                Text(stringResource(R.string.missing_title), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                TextButton(onClick = { confirmClear = true }, enabled = list.isNotEmpty()) {
                    Text(stringResource(R.string.missing_clear), color = if (list.isNotEmpty()) c.accent else c.iconMuted)
                }
            }
            Text(stringResource(R.string.missing_hint), color = c.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            if (list.isEmpty()) {
                EmptyState(Icons.Rounded.SearchOff, stringResource(R.string.missing_none_title), stringResource(R.string.missing_none_body))
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                list.groupBy { it.collection }.forEach { (collection, tracks) ->
                    item(key = "h-$collection") {
                        Text(res.getQuantityString(R.plurals.missing_group, tracks.size, collection, tracks.size),
                            color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp))
                    }
                    items(tracks, key = { it.key }) { m -> MissingRow(m, onSearch = { searching = m }, onCopy = {
                        val cb = context.getSystemService(ClipboardManager::class.java)
                        cb?.setPrimaryClip(ClipData.newPlainText(m.label, m.label))
                        Toast.makeText(context, context.getString(R.string.missing_copied), Toast.LENGTH_SHORT).show()
                    }, onDismissTrack = { vm.dismissMissing(m.key) }) }
                }
            }
        }
    }
    // Après la liste, pour s'afficher par-dessus
    searching?.let { m -> MissingSearchDialog(vm, m) { searching = null } }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.missing_clear_title)) },
            text = { Text(stringResource(R.string.missing_clear_body)) },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearMissing(sourceKey, all = sourceKey == null) }) {
                Text(stringResource(R.string.missing_clear), color = c.accent) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun MissingRow(m: MissingTrack, onSearch: () -> Unit, onCopy: () -> Unit, onDismissTrack: () -> Unit) {
    val c = Melo.colors
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp)) {
        Row(Modifier.height(64.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.title, color = c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (m.artist.isNotBlank()) Text(m.artist, color = c.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onSearch) {
                Icon(Icons.Rounded.Search, null, tint = c.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.missing_search), color = c.accent)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more), tint = c.iconMuted) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.missing_copy)) }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                        onClick = { menu = false; onCopy() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.missing_dismiss)) }, onClick = { menu = false; onDismissTrack() })
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
    }
}

/**
 * Chercher soi-même un titre introuvable : recherche modifiable (musique ou vidéos),
 * écoute d'un résultat, puis « Choisir celui-ci » (ajouté à la playlist et téléchargé).
 */
@Composable
private fun MissingSearchDialog(vm: AppViewModel, m: MissingTrack, onDismiss: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf(m.query) }
    var mode by remember { mutableStateOf(SearchMode.MUSIC) }
    var submitted by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<Remote<List<Track>>>(Remote.Loading) }
    LaunchedEffect(submitted, mode) {
        if (query.isBlank()) return@LaunchedEffect
        results = Remote.Loading
        results = vm.searchTracks(query.trim(), mode)
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = c.accent) }
                Text(m.label, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                Spacer(Modifier.width(72.dp))
            }
            Text(stringResource(R.string.missing_search_hint), color = c.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            SearchField(query, { query = it }, { keyboard?.hide(); submitted++ }, { query = "" }, stringResource(R.string.search_placeholder))
            Spacer(Modifier.height(10.dp))
            Segmented(
                options = listOf(SearchMode.MUSIC to stringResource(R.string.mode_music), SearchMode.VIDEOS to stringResource(R.string.mode_videos)),
                selected = mode, onSelect = { mode = it },
            )
            Spacer(Modifier.height(6.dp))
            when (val r = results) {
                Remote.Loading -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = c.accent)
                }
                is Remote.Failed -> EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.search_error_title), r.message) {
                    PillButton(stringResource(R.string.retry), null, { submitted++ })
                }
                is Remote.Ready -> if (r.value.isEmpty()) {
                    EmptyState(Icons.Rounded.SearchOff, stringResource(R.string.search_empty_title), stringResource(R.string.missing_search_empty))
                } else LazyColumn(Modifier.weight(1f)) {
                    items(r.value, key = { it.id }) { t ->
                        Column(Modifier.fillMaxWidth().padding(start = 16.dp)) {
                            Row(Modifier.height(72.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.clickable { vm.playNowPreferLocal(t) }, contentAlignment = Alignment.Center) {
                                    RemoteArtwork(t.thumbnailUrl, 52.dp)
                                    Icon(Icons.Rounded.PlayArrow, stringResource(R.string.missing_preview),
                                        tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(26.dp))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(t.title, color = c.text, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(listOf(t.artist, formatDuration(t.durationSec)).filter { it.isNotBlank() }.joinToString(" · "),
                                        color = c.textSecondary, fontSize = 13.sp, maxLines = 1)
                                }
                                TextButton(onClick = {
                                    val msg = vm.resolveMissing(m, t)
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    onDismiss()
                                }) { Text(stringResource(R.string.missing_choose), color = c.accent, fontWeight = FontWeight.SemiBold) }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = c.separator)
                        }
                    }
                }
            }
        }
    }
}
