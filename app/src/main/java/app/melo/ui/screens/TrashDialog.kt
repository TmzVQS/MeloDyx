package app.melo.ui.screens

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import app.melo.ui.components.IconButton
import app.melo.ui.components.Alert
import app.melo.ui.components.rowShape
import app.melo.ui.components.DialogBar
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import app.melo.ui.components.Checkbox
import app.melo.ui.components.HorizontalDivider
import androidx.compose.material3.Text
import app.melo.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.LocalPlaylists
import app.melo.ui.AppViewModel
import app.melo.ui.ResolvedPlaylist
import app.melo.ui.theme.Melo

/**
 * Corbeille des playlists : restaurer, supprimer définitivement, ou tout vider —
 * avec, si on veut, les morceaux qui n'appartiennent qu'à ces playlists (pour libérer de la place).
 */
@Composable
fun TrashDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val res = context.resources
    val trash by vm.trash.collectAsStateWithLifecycle()
    // Playlists à supprimer définitivement (une seule, ou toute la corbeille), en attente de confirmation
    var confirm by remember { mutableStateOf<Set<String>?>(null) }
    val deleter = rememberTrackDeleter(vm)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding()) {
            DialogBar(stringResource(R.string.trash_title), onDismiss) {
                TextButton(onClick = { confirm = trash.mapTo(HashSet()) { it.id } }, enabled = trash.isNotEmpty()) { Text(stringResource(R.string.trash_empty)) }
            }
            Text(stringResource(R.string.trash_hint, LocalPlaylists.TRASH_DAYS), color = c.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            if (trash.isEmpty()) {
                Text(stringResource(R.string.trash_none), color = c.textSecondary, fontSize = 15.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(40.dp))
            }
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(trash, key = { _, it -> it.id }) { i, p ->
                    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(rowShape(i == 0, i == trash.lastIndex)).background(c.surface)) {
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 84.dp))
                        Row(Modifier.heightIn(min = 76.dp).padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            PlaylistCover(ResolvedPlaylist(p, emptyList()), 56.dp, corner = 12.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, color = c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val day = 24L * 3600 * 1000
                                val ago = ((System.currentTimeMillis() - p.deletedAt) / day).toInt().coerceAtLeast(0)
                                val left = (LocalPlaylists.TRASH_DAYS - ago).coerceAtLeast(1)
                                Text(
                                    (if (p.isSmart) stringResource(R.string.smart_badge) else res.getQuantityString(R.plurals.n_titles, p.entries.size, p.entries.size)) +
                                        " · " + (if (ago == 0) stringResource(R.string.trash_today) else res.getQuantityString(R.plurals.trash_days_ago, ago, ago)) +
                                        " · " + res.getQuantityString(R.plurals.trash_days_left, left, left),
                                    color = c.textSecondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = { vm.restoreDeletedPlaylist(p.id) }) { Text(stringResource(R.string.trash_restore)) }
                            IconButton(onClick = { confirm = setOf(p.id) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete), tint = androidx.compose.material3.MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    // Après la fenêtre de la corbeille, pour s'afficher par-dessus
    confirm?.let { ids ->
        val files = remember(ids) { vm.filesOnlyIn(ids) }
        var alsoFiles by remember(ids) { mutableStateOf(files.isNotEmpty()) }
        Alert(
            danger = true,
            onDismissRequest = { confirm = null },
            title = {
                Text(if (ids.size == 1) stringResource(R.string.trash_delete_one_title)
                else res.getQuantityString(R.plurals.trash_delete_many_title, ids.size, ids.size))
            },
            text = {
                Column {
                    Text(stringResource(R.string.trash_delete_body))
                    if (files.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.clickable { alsoFiles = !alsoFiles }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(alsoFiles, { alsoFiles = it })
                            Text(
                                res.getQuantityString(R.plurals.trash_also_files, files.size, files.size,
                                    Formatter.formatShortFileSize(context, files.sumOf { it.sizeBytes })),
                                fontSize = 14.sp, modifier = Modifier.weight(1f),
                            )
                        }
                        Text(stringResource(R.string.trash_also_files_note), fontSize = 12.sp, color = c.textSecondary,
                            modifier = Modifier.padding(start = 48.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    vm.purgeFromTrash(ids)
                    // Confirmation déjà donnée ici : pas de seconde question (sauf celle d'Android pour ses fichiers protégés)
                    if (alsoFiles) deleter.deleteNow(files)
                }) { Text(stringResource(R.string.trash_delete_forever)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

}
