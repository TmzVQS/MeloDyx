package app.melo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.account.AccountPlaylist
import app.melo.net.Endpoints
import app.melo.ui.AppViewModel
import app.melo.ui.ListState
import app.melo.ui.components.EmptyState
import app.melo.ui.components.LargeTitle
import app.melo.ui.components.PillButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SearchField
import app.melo.ui.components.SectionTitle
import app.melo.ui.theme.Melo

@Composable
fun PlaylistsScreen(vm: AppViewModel, bottomPadding: Dp, onLogin: () -> Unit, onAppleImport: () -> Unit, onOpenLibraryPlaylists: () -> Unit,
                    onBack: (() -> Unit)? = null) {
    val detail by vm.detail.collectAsStateWithLifecycle()
    if (detail != ListState.Idle) {
        BackHandler { vm.closeDetail() }
        PlaylistDetail(vm, detail, bottomPadding)
        return
    }

    val c = Melo.colors
    val loggedIn by vm.account.loggedIn.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val error by vm.playlistsError.collectAsStateWithLifecycle()
    var appleLink by rememberSaveable { mutableStateOf("") }
    var showTextImport by remember { mutableStateOf(false) }

    LaunchedEffect(loggedIn) { if (loggedIn && playlists == null) vm.refreshPlaylists() }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            // Ouvert depuis les réglages : retour vers eux
            if (onBack != null) {
                androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.padding(start = 4.dp, top = 4.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent)
                }
            }
            LargeTitle(stringResource(R.string.tab_playlists))
        }
        item {
            // Où retrouver ce qui a été importé (pour ne pas chercher ses playlists ici)
            Row(
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(c.surface).clickable(onClick = onOpenLibraryPlaylists).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = c.accent)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.import_where_playlists), color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onOpenLibraryPlaylists) { Text(stringResource(R.string.import_open_library), color = c.accent) }
            }
        }
        item { ImportBanner(vm) }
        item { MissingTracksCard(vm) }

        // ---- Import depuis un autre service
        item {
            SectionTitle(stringResource(R.string.section_import))
            // Le plus simple : se connecter et cocher ses playlists (même privées)
            Row(
                Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.accent)
                    .clickable(onClick = onAppleImport).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = c.onAccent, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.apple_open), color = c.onAccent, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.apple_open_sub), color = c.onAccent.copy(alpha = 0.85f), fontSize = 13.sp)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.onAccent)
            }
            Spacer(Modifier.height(14.dp))
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text(stringResource(R.string.import_apple_body), color = c.textSecondary, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
            }
            SearchField(
                appleLink, { appleLink = it },
                onSubmit = { if (appleLink.isNotBlank()) vm.importFromAppleLink(appleLink) },
                onClear = { appleLink = "" },
                placeholder = stringResource(R.string.import_apple_placeholder),
            )
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(horizontal = 20.dp)) {
                PillButton(stringResource(R.string.import_action), null, { vm.importFromAppleLink(appleLink) }, Modifier.weight(1f),
                    filled = true, enabled = app.melo.data.PlaylistImport.isExternalLink(appleLink.trim()))
                Spacer(Modifier.width(12.dp))
                PillButton(stringResource(R.string.import_text_action), Icons.Rounded.Notes, { showTextImport = true }, Modifier.weight(1f))
            }
        }
        // ---- Compte YouTube (facultatif)
        item { SectionTitle(stringResource(R.string.section_youtube_account)) }
        if (!loggedIn) {
            item {
                Column(
                    Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface).padding(16.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AccountCircle, null, tint = c.accent, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.login_card_title), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.login_card_body), color = c.textSecondary, fontSize = 14.sp)
                    Spacer(Modifier.height(14.dp))
                    PillButton(stringResource(R.string.login_action), null, onLogin, Modifier.fillMaxWidth(), filled = true)
                }
            }
        } else {
            val list = playlists
            when {
                error != null && list == null -> item {
                    EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.playlists_error_title), error.orEmpty()) {
                        PillButton(stringResource(R.string.retry), null, vm::refreshPlaylists)
                    }
                }
                list == null -> item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.accent) }
                }
                else -> items(list, key = { it.id }) { p -> PlaylistRow(p) { vm.openAccountPlaylist(p) } }
            }
        }

    }

    if (showTextImport) TextImportDialog(onDismiss = { showTextImport = false }) { text, name ->
        showTextImport = false
        vm.importFromText(text, name)
    }
}

@Composable
private fun PlaylistRow(p: AccountPlaylist, onClick: () -> Unit) {
    val c = Melo.colors
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp)) {
        Row(Modifier.height(72.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (p.id == Endpoints.LIKED_PLAYLIST_ID) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(c.accent), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Favorite, null, tint = c.onAccent)
                }
            } else {
                RemoteArtwork(p.thumbnailUrl, 56.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(p.title, color = c.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                p.count?.let { Text(androidx.compose.ui.platform.LocalContext.current.resources.getQuantityString(R.plurals.n_titles, it, it), color = c.textSecondary, fontSize = 13.sp) }
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted)
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
    }
}

@Composable
private fun PlaylistDetail(vm: AppViewModel, state: ListState, bottomPadding: Dp) {
    val c = Melo.colors
    val index by vm.downloaded.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val saved by vm.savedSources.collectAsStateWithLifecycle()
    val items = remember(dl) { dl.associateBy { it.track.id } }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            Row(Modifier.statusBarsPadding().padding(start = 4.dp, top = 4.dp)) {
                IconButton(onClick = vm::closeDetail) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent)
                }
            }
        }
        when (state) {
            ListState.Idle -> Unit
            is ListState.Loading -> item {
                Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (state.total > 0) {
                        Text(stringResource(R.string.import_matching, state.done, state.total), color = c.textSecondary)
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator({ state.done.toFloat() / state.total }, Modifier.fillMaxWidth(), color = c.accent, trackColor = c.surface)
                    } else {
                        CircularProgressIndicator(color = c.accent)
                    }
                }
            }
            is ListState.Error -> item {
                EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.playlists_error_title), state.message)
            }
            is ListState.Ready -> {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        RemoteArtwork(state.tracks.firstOrNull()?.thumbnailUrl, 200.dp, corner = 14.dp)
                        Spacer(Modifier.height(16.dp))
                        Text(state.title, style = MaterialTheme.typography.headlineSmall, color = c.text, textAlign = TextAlign.Center)
                    }
                    CollectionActions(
                        total = state.tracks.size,
                        missing = state.tracks.count { !index.contains(it) },
                        saved = state.sourceKey in saved,
                        onPlay = { vm.play(state.tracks, 0) },
                        onDownloadMissing = { vm.saveAndDownloadMissing(state) },
                        onSave = { vm.saveCollection(state) },
                    )
                }
                if (state.tracks.isEmpty()) item {
                    EmptyState(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.playlist_empty), "")
                }
                onlineTracks(
                    state.tracks, index, items, now?.mediaId,
                    onPlay = { i -> vm.play(state.tracks, i) },
                    onDownload = vm::download,
                    onCancel = { vm.downloads.cancel(it.id) },
                    vm = vm,
                )
                if (state.notFound.isNotEmpty()) item { MissingTracksCard(vm, state.sourceKey) }
            }
        }
    }
}

@Composable
private fun TextImportDialog(onDismiss: () -> Unit, onImport: (String, String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.import_text_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.playlist_name)) }, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.import_text_body), fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    placeholder = { Text(stringResource(R.string.import_text_placeholder)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onImport(text, name) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.import_action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}


/** Avancement de l'import en arrière-plan, puis son résumé (titres introuvables). */
@Composable
fun ImportBanner(vm: AppViewModel) {
    val c = Melo.colors
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val state by app.melo.download.ImportQueue.state.collectAsStateWithLifecycle()
    var showMissing by remember { mutableStateOf(false) }
    when (val s = state) {
        is app.melo.download.ImportQueue.State.Running -> Column(
            Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface).padding(14.dp)
        ) {
            Text(stringResource(R.string.import_banner_running, s.name, s.index, s.count), color = c.text, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            if (s.total > 0) LinearProgressIndicator({ s.done.toFloat() / s.total }, Modifier.fillMaxWidth(), color = c.accent, trackColor = c.background)
            else LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent, trackColor = c.background)
        }
        is app.melo.download.ImportQueue.State.Finished -> Column(
            Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface).padding(14.dp)
        ) {
            val summary = res.getQuantityString(R.plurals.apple_done_playlists, s.playlists, s.playlists) + " · " +
                res.getQuantityString(R.plurals.n_titles, s.tracks, s.tracks)
            Text(stringResource(R.string.import_banner_done, summary), color = c.text, fontSize = 15.sp)
            Row {
                if (s.notFound.isNotEmpty()) TextButton(onClick = { showMissing = true }) {
                    Text(stringResource(R.string.import_banner_see_missing) + " (${s.notFound.size})", color = c.accent)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { app.melo.download.ImportQueue.dismiss() }) { Text(stringResource(R.string.ok), color = c.accent) }
            }
            if (showMissing) MissingTracksDialog(vm, null) { showMissing = false }
        }
        else -> Unit
    }
}
