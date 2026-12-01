package app.melo.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.download.Downloads.Status
import app.melo.download.Engine
import app.melo.data.label
import app.melo.ui.AppViewModel
import app.melo.ui.components.EmptyState
import app.melo.ui.components.LargeTitle
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.TrackRow
import app.melo.ui.theme.Melo

@Composable
fun DownloadsScreen(vm: AppViewModel, bottomPadding: Dp) {
    val c = Melo.colors
    val list by vm.downloads.items.collectAsStateWithLifecycle()
    val engine by vm.engine.collectAsStateWithLifecycle()
    val oldFiles by vm.downloads.oldFilesToDelete.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val deleteLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()
    ) { r -> if (r.resultCode == android.app.Activity.RESULT_OK) vm.downloads.clearOldFiles() }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            LargeTitle(stringResource(R.string.tab_downloads)) {
                if (list.any { !it.isActive }) {
                    TextButton(onClick = vm.downloads::clearFinished) { Text(stringResource(R.string.clear_finished), color = c.accent) }
                }
            }
            if (engine is Engine.State.Initializing) {
                Text(stringResource(R.string.engine_preparing), color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
            }
            if (engine is Engine.State.Failed) {
                Text(stringResource(R.string.engine_failed, (engine as Engine.State.Failed).message), color = c.accent, fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 20.dp))
            }
        }
        if (oldFiles.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            item {
                androidx.compose.foundation.layout.Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(
                        context.resources.getQuantityString(R.plurals.old_files, oldFiles.size, oldFiles.size),
                        color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        val sender = android.provider.MediaStore.createDeleteRequest(context.contentResolver, oldFiles).intentSender
                        deleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                    }) { Text(stringResource(R.string.delete), color = c.accent) }
                }
            }
        }
        if (list.isEmpty()) {
            item { EmptyState(Icons.Rounded.DownloadDone, stringResource(R.string.downloads_empty_title), stringResource(R.string.downloads_empty_body)) }
        }
        items(list.asReversed(), key = { it.track.id }) { item ->
            val status = when (item.status) {
                Status.QUEUED -> stringResource(R.string.status_queued)
                Status.DOWNLOADING -> stringResource(R.string.status_downloading, (item.progress * 100).toInt())
                Status.CONVERTING -> stringResource(R.string.status_converting)
                Status.DONE -> item.note ?: stringResource(R.string.status_done)
                Status.FAILED -> item.error ?: stringResource(R.string.err_unknown)
                Status.CANCELED -> stringResource(R.string.status_canceled)
            }
            Column {
                val kind = if (item.replaceUri != null) stringResource(R.string.status_replace, item.format.label) else item.format.label
                TrackRow(
                    title = item.track.title,
                    subtitle = "$status · $kind",
                    artwork = { RemoteArtwork(item.track.thumbnailUrl, 48.dp) },
                    playing = false,
                    onClick = {},
                    trailing = {
                        when {
                            item.isActive -> IconButton(onClick = { vm.downloads.cancel(item.track.id) }) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.cd_cancel), tint = c.iconMuted)
                            }
                            item.status == Status.FAILED || item.status == Status.CANCELED ->
                                IconButton(onClick = { vm.downloads.retry(item.track.id) }) {
                                    Icon(Icons.Rounded.Refresh, stringResource(R.string.cd_retry), tint = c.accent)
                                }
                        }
                    },
                )
                if (item.status == Status.DOWNLOADING || item.status == Status.CONVERTING) {
                    if (item.status == Status.CONVERTING) {
                        LinearProgressIndicator(Modifier.padding(start = 80.dp, end = 20.dp).height(3.dp), color = c.accent, trackColor = c.surface)
                    } else {
                        LinearProgressIndicator({ item.progress }, Modifier.padding(start = 80.dp, end = 20.dp).height(3.dp), color = c.accent, trackColor = c.surface)
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}
