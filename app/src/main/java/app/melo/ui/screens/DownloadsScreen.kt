package app.melo.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.runtime.setValue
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
    val blocked by vm.downloads.blocked.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val deleteLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()
    ) { r -> if (r.resultCode == android.app.Activity.RESULT_OK) vm.downloads.clearOldFiles() }

    val failed = list.count { it.status == Status.FAILED }
    // En haut ce qui se passe maintenant : le titre en cours, puis la file dans l'ordre où elle sera traitée,
    // puis les échecs (à réessayer), puis les terminés (les plus récents d'abord)
    // Sections, comme dans la bibliothèque : en cours, à venir, terminés (les plus récents d'abord), échecs
    val sections = androidx.compose.runtime.remember(list) {
        mapOf(
            DlSection.RUNNING to list.filter { it.status == Status.DOWNLOADING || it.status == Status.CONVERTING },
            DlSection.QUEUED to list.filter { it.status == Status.QUEUED },
            DlSection.DONE to list.filter { it.status == Status.DONE || it.status == Status.CANCELED }.asReversed(),
            DlSection.FAILED to list.filter { it.status == Status.FAILED },
        )
    }
    var section by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(DlSection.RUNNING) }
    val ytUntil by vm.downloads.youtubeBlockedUntil.collectAsStateWithLifecycle()
    val ytReason by vm.downloads.youtubeReason.collectAsStateWithLifecycle()
    val ytUrl by vm.downloads.youtubeBlockedUrl.collectAsStateWithLifecycle()
    val loggedIn by app.melo.MeloApp.instance.account.loggedIn.collectAsStateWithLifecycle()
    // Erreur affichée en entier (la ligne du titre est trop courte pour la lire)
    var errorDetail by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Pair<String, String>?>(null) }
    errorDetail?.let { (title, text) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { errorDetail = null },
            title = { Text(title) },
            text = { androidx.compose.foundation.text.selection.SelectionContainer { Text(text) } },
            confirmButton = { TextButton(onClick = { errorDetail = null }) { Text(stringResource(R.string.ok), color = c.accent) } },
        )
    }
    // Terminés ou annulés : ce que « Effacer » retire sans risque
    val finished = list.count { it.status == Status.DONE || it.status == Status.CANCELED }
    var askClear by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (askClear) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text(stringResource(R.string.clear_title)) },
            text = { Text(context.resources.getQuantityString(R.plurals.clear_failed_question, failed, failed)) },
            confirmButton = {
                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                    // Rien d'autre à effacer que les échecs : seul le choix utile est proposé
                    if (finished > 0) TextButton(onClick = { askClear = false; vm.downloads.clearFinished() }) {
                        Text(stringResource(R.string.clear_keep_failed), color = c.accent)
                    }
                    TextButton(onClick = { askClear = false; vm.downloads.clearAllInactive() }) {
                        Text(stringResource(R.string.clear_all_with_failed), color = c.accent)
                    }
                    TextButton(onClick = { askClear = false }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            LargeTitle(stringResource(R.string.tab_downloads)) {
                if (finished > 0 || failed > 0) {
                    // S'il y a des échecs, on demande : les garder (pour réessayer) ou tout effacer
                    TextButton(onClick = { if (failed > 0) askClear = true else vm.downloads.clearFinished() }) {
                        Text(stringResource(R.string.clear_finished), color = c.accent)
                    }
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
        // Pause de toute la file, ou attente du Wi-Fi
        val pending = list.count { it.isActive }
        if (pending > 0 || blocked == app.melo.download.Downloads.Blocked.PAUSED) {
            item {
                androidx.compose.foundation.layout.Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth()
                        .then(Modifier.background(c.surface, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
                        .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(
                        when (blocked) {
                            app.melo.download.Downloads.Blocked.PAUSED -> stringResource(R.string.dl_paused)
                            app.melo.download.Downloads.Blocked.WAITING_WIFI -> stringResource(R.string.dl_waiting_wifi)
                            app.melo.download.Downloads.Blocked.YOUTUBE -> stringResource(R.string.dl_youtube_paused_short)
                            null -> context.resources.getQuantityString(R.plurals.home_activity_left, pending, pending)
                        },
                        color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f),
                    )
                    val paused = blocked == app.melo.download.Downloads.Blocked.PAUSED
                    TextButton(onClick = { vm.downloads.setPaused(!paused) }) {
                        Text(stringResource(if (paused) R.string.dl_resume_all else R.string.dl_pause_all), color = c.accent,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    }
                }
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
        if (failed > 0) {
            item {
                androidx.compose.foundation.layout.Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth()
                        .then(Modifier.background(c.surface, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
                        .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(context.resources.getQuantityString(R.plurals.failed_count, failed, failed), color = c.text, fontSize = 15.sp,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = vm.downloads::retryAllFailed) {
                        Text(stringResource(R.string.retry_all), color = c.accent, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    }
                }
            }
        }
        // YouTube demande une vérification : la file attend toute seule avant de réessayer
        if (blocked == app.melo.download.Downloads.Blocked.YOUTUBE && ytUntil > 0) {
            item {
                androidx.compose.foundation.layout.Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth()
                        .then(Modifier.background(c.accent.copy(alpha = 0.10f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
                        .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ytUntil))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.dl_youtube_wait, time), color = c.text, fontSize = 14.sp)
                        // Ce que YouTube a vraiment répondu, pour ne pas rester sans explication
                        ytReason?.let {
                            Text(stringResource(R.string.dl_youtube_reason, it), color = c.textSecondary, fontSize = 12.sp,
                                modifier = Modifier.padding(top = 4.dp))
                        }
                        Text(stringResource(if (loggedIn) R.string.dl_youtube_hint_account else R.string.dl_youtube_hint_login),
                            color = c.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                        TextButton(onClick = {
                            context.startActivity(app.melo.account.LoginActivity.verifyIntent(context,
                                ytUrl ?: app.melo.net.Endpoints.YOUTUBE_ORIGIN))
                        }) {
                            Text(stringResource(R.string.dl_youtube_verify), color = c.accent, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        }
                        TextButton(onClick = vm.downloads::retryYoutubeNow) {
                            Text(stringResource(R.string.dl_youtube_retry_now), color = c.accent)
                        }
                    }
                }
            }
        }
        if (list.isEmpty()) {
            item { EmptyState(Icons.Rounded.DownloadDone, stringResource(R.string.downloads_empty_title), stringResource(R.string.downloads_empty_body)) }
        } else {
            item {
                Spacer(Modifier.height(6.dp))
                app.melo.ui.components.Segmented(
                    options = listOf(
                        DlSection.RUNNING to stringResource(R.string.dl_tab_running, sections.getValue(DlSection.RUNNING).size),
                        DlSection.QUEUED to stringResource(R.string.dl_tab_queued, sections.getValue(DlSection.QUEUED).size),
                        DlSection.DONE to stringResource(R.string.dl_tab_done, sections.getValue(DlSection.DONE).size),
                        DlSection.FAILED to stringResource(R.string.dl_tab_failed, sections.getValue(DlSection.FAILED).size),
                    ),
                    selected = section, onSelect = { section = it },
                )
                Spacer(Modifier.height(6.dp))
            }
            if (sections.getValue(section).isEmpty()) {
                item {
                    Text(stringResource(when (section) {
                        DlSection.RUNNING -> R.string.dl_none_running
                        DlSection.QUEUED -> R.string.dl_none_queued
                        DlSection.DONE -> R.string.dl_none_done
                        DlSection.FAILED -> R.string.dl_none_failed
                    }), color = c.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
                }
            }
        }
        items(sections.getValue(section), key = { it.track.id }) { item ->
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
                    onClick = { if (item.status == Status.FAILED) errorDetail = item.track.title to (item.error ?: context.getString(R.string.err_unknown)) },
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

/** Sections de l'écran Téléchargements. */
private enum class DlSection { RUNNING, QUEUED, DONE, FAILED }
