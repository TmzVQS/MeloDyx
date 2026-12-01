package app.melo.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import app.melo.data.OnlineAlbum
import app.melo.data.OnlineAlbumContent
import app.melo.data.PlaylistImport
import app.melo.ui.AppViewModel
import app.melo.ui.Remote
import app.melo.ui.Route
import app.melo.ui.components.EmptyState
import app.melo.ui.components.PillButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SectionTitle
import app.melo.ui.theme.Melo

@Composable
private fun BackBar(onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp)) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = Melo.colors.accent)
        }
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Melo.colors.accent)
    }
}

/**
 * Page d'un artiste : ce qu'on a de lui sur le téléphone, puis tous ses albums
 * en ligne (ceux qu'on n'a pas encore sont mis en évidence).
 */
@Composable
fun ArtistPage(vm: AppViewModel, name: String, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    val library by vm.library.tracks.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val local = remember(library, name) { vm.localTracksOf(name) }
    var albums by remember(name) { mutableStateOf<Remote<List<OnlineAlbum>>>(Remote.Loading) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(name, reload) { albums = Remote.Loading; albums = vm.artistAlbums(name) }
    val deleter = rememberTrackDeleter(vm)

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            BackBar(onBack)
            Text(name, style = MaterialTheme.typography.displaySmall, color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                if (local.isEmpty()) stringResource(R.string.artist_nothing_local)
                else res.getQuantityString(R.plurals.n_titles, local.size, local.size) + " · " + stringResource(R.string.n_on_phone, local.size),
                color = c.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (local.isNotEmpty()) {
                    PillButton(stringResource(R.string.play), Icons.Rounded.PlayArrow, { vm.playLocal(local, 0) }, Modifier.weight(1f))
                }
                PillButton(stringResource(R.string.artist_radio), Icons.Rounded.Radio, { vm.playArtistRadio(name) }, Modifier.weight(1f))
            }
        }

        if (local.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.on_phone_section)) }
            itemsIndexed(local, key = { _, t -> "l${t.id}" }) { i, t ->
                LocalTrackRow(vm, t, playing = now?.mediaId == "local:${t.id}", onPlay = { vm.playLocal(local, i) }, deleter = deleter)
            }
        }

        item { SectionTitle(stringResource(R.string.albums_section)) }
        when (val a = albums) {
            Remote.Loading -> item { Loading() }
            is Remote.Failed -> item {
                EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.albums_online_error_title), a.message) {
                    PillButton(stringResource(R.string.retry), null, { reload++ })
                }
            }
            is Remote.Ready -> {
                if (a.value.isEmpty()) item {
                    Text(stringResource(R.string.albums_online_none), color = c.textSecondary, fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 20.dp))
                }
                items(a.value.chunked(2), key = { row -> row.first().url }) { row ->
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { album ->
                            val owned = local.count { PlaylistImport.norm(it.album) == PlaylistImport.norm(album.name) }
                            Column(Modifier.weight(1f).clickable { vm.open(Route.Album(album, album.artist, album.name)) }) {
                                RemoteArtwork(album.thumbnailUrl, 170.dp, corner = 10.dp, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                                Spacer(Modifier.height(6.dp))
                                Text(album.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (owned > 0) stringResource(R.string.n_on_phone, owned) else stringResource(R.string.not_downloaded_yet),
                                    fontSize = 13.sp, color = if (owned > 0) c.accent else c.textSecondary, maxLines = 1,
                                )
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/**
 * Album en ligne : tous ses titres, avec ✓ pour ceux déjà sur le téléphone.
 * On peut l'écouter (fichiers locaux en priorité) et télécharger ce qui manque.
 */
@Composable
fun OnlineAlbumPage(vm: AppViewModel, route: Route.Album, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    val index by vm.downloaded.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val items = remember(dl) { dl.associateBy { it.track.id } }
    var content by remember(route) { mutableStateOf<Remote<OnlineAlbumContent>>(Remote.Loading) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(route, reload) { content = Remote.Loading; content = vm.albumContent(route) }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item { BackBar(onBack) }
        when (val r = content) {
            Remote.Loading -> item { Loading() }
            is Remote.Failed -> item {
                EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.album_error_title), r.message) {
                    PillButton(stringResource(R.string.retry), null, { reload++ })
                }
            }
            is Remote.Ready -> {
                val album = r.value.album
                val tracks = r.value.tracks
                val missing = tracks.filterNot { index.contains(it) }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        RemoteArtwork(album.thumbnailUrl, 220.dp, corner = 14.dp)
                        Spacer(Modifier.height(16.dp))
                        Text(album.name, style = MaterialTheme.typography.headlineSmall, color = c.text, textAlign = TextAlign.Center)
                        Text(album.artist.ifBlank { route.artist }, color = c.accent, fontSize = 17.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.clickable { vm.open(Route.Artist(album.artist.ifBlank { route.artist })) }.padding(4.dp))
                        Text(
                            res.getQuantityString(R.plurals.n_titles, tracks.size, tracks.size) + " · " +
                                stringResource(R.string.n_on_phone, tracks.size - missing.size),
                            color = c.textSecondary, fontSize = 13.sp,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(stringResource(R.string.listen), Icons.Rounded.PlayArrow, { vm.playPreferLocal(tracks, 0) },
                            Modifier.weight(1f), enabled = tracks.isNotEmpty())
                        PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                            { if (tracks.isNotEmpty()) vm.playPreferLocal(tracks, tracks.indices.random(), shuffle = true) },
                            Modifier.weight(1f), enabled = tracks.isNotEmpty())
                    }
                    Spacer(Modifier.height(12.dp))
                    PillButton(
                        if (missing.isEmpty()) stringResource(R.string.album_complete)
                        else res.getQuantityString(R.plurals.download_missing_long, missing.size, missing.size),
                        Icons.Rounded.Download, { vm.downloads.enqueueAll(missing) },
                        Modifier.padding(horizontal = 20.dp).fillMaxWidth(), filled = true, enabled = missing.isNotEmpty(),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                onlineTracks(
                    tracks, index, items, now?.mediaId,
                    onPlay = { i -> vm.playPreferLocal(tracks, i) },
                    onDownload = vm::download,
                    onCancel = { vm.downloads.cancel(it.id) },
                    vm = vm,
                )
            }
        }
    }
}
