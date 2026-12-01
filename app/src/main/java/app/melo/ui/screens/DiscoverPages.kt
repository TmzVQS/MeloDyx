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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.LibraryAdd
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
    var top by remember(name) { mutableStateOf<Remote<List<app.melo.data.Track>>>(Remote.Loading) }
    var similar by remember(name) { mutableStateOf<Remote<List<app.melo.data.SimilarArtist>>>(Remote.Loading) }
    LaunchedEffect(name, reload) {
        top = Remote.Loading
        val t = vm.topSongs(name)
        top = t
        similar = vm.similarArtists(name, (t as? Remote.Ready)?.value.orEmpty())
    }
    val index by vm.downloaded.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val items = remember(dl) { dl.associateBy { it.track.id } }
    val pins by vm.pins.collectAsStateWithLifecycle()
    val pinned = "ar:$name" in pins
    val deleter = rememberTrackDeleter(vm)

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { BackBar(onBack) }
                androidx.compose.material3.TextButton(onClick = { vm.togglePin("ar:$name") }, modifier = Modifier.padding(end = 8.dp)) {
                    Text(stringResource(if (pinned) R.string.unpin else R.string.pin), color = c.accent, fontWeight = FontWeight.SemiBold)
                }
            }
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

        // Titres populaires (en ligne) : écouter, télécharger
        (top as? Remote.Ready)?.value?.takeIf { it.isNotEmpty() }?.let { songs ->
            item { SectionTitle(stringResource(R.string.top_songs)) }
            onlineTracks(
                songs.take(5), index, items, now?.mediaId,
                onPlay = { i -> vm.playPreferLocal(songs, i) },
                onDownload = vm::download,
                onCancel = { vm.downloads.cancel(it.id) },
                vm = vm,
            )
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

        (similar as? Remote.Ready)?.value?.takeIf { it.isNotEmpty() }?.let { list ->
            item {
                SectionTitle(stringResource(R.string.similar_artists))
                androidx.compose.foundation.lazy.LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(list, key = { it.name }) { a ->
                        Column(Modifier.width(104.dp).clickable { vm.open(Route.Artist(a.name)) },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            RemoteArtwork(a.thumbnailUrl, 104.dp, corner = 52.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(a.name, fontSize = 13.sp, color = c.text, maxLines = 2, textAlign = TextAlign.Center,
                                overflow = TextOverflow.Ellipsis)
                        }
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
                        val artistName = album.artist.ifBlank { route.artist }
                        if (artistName.isNotBlank()) {
                            Text(artistName, color = if (route.isPlaylist) c.textSecondary else c.accent, fontSize = 17.sp, textAlign = TextAlign.Center,
                                modifier = Modifier.clickable(enabled = !route.isPlaylist) { vm.open(Route.Artist(artistName)) }.padding(4.dp))
                        }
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
                    if (route.isPlaylist) {
                        // Playlist de Parcourir : l'enregistrer dans la bibliothèque (synchronisée)
                        val saved by vm.savedSources.collectAsStateWithLifecycle()
                        val inLibrary = album.url in saved
                        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            PillButton(stringResource(if (inLibrary) R.string.in_library else R.string.save_to_library),
                                if (inLibrary) Icons.Rounded.Check else Icons.Rounded.LibraryAdd,
                                { vm.saveOnlinePlaylist(album, tracks, download = false) }, Modifier.weight(1f), enabled = !inLibrary)
                            PillButton(
                                if (missing.isEmpty()) stringResource(R.string.all_on_phone)
                                else res.getQuantityString(R.plurals.download_missing, missing.size, missing.size),
                                Icons.Rounded.Download, { vm.saveOnlinePlaylist(album, tracks, download = true) },
                                Modifier.weight(1f), filled = true, enabled = missing.isNotEmpty(),
                            )
                        }
                    } else {
                        PillButton(
                            if (missing.isEmpty()) stringResource(R.string.album_complete)
                            else res.getQuantityString(R.plurals.download_missing_long, missing.size, missing.size),
                            Icons.Rounded.Download, { vm.downloads.enqueueAll(missing) },
                            Modifier.padding(horizontal = 20.dp).fillMaxWidth(), filled = true, enabled = missing.isNotEmpty(),
                        )
                    }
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


/** Genres, humeurs et classements de Parcourir : requête YouTube Music de chaque tuile. */
data class BrowseTile(val label: String, val query: String?, val color: Long)

@Composable
fun browseTiles(): List<BrowseTile> = listOf(
    BrowseTile(stringResource(R.string.browse_trending), null, 0xFFE8455F),
    BrowseTile(stringResource(R.string.browse_charts), "Top 100", 0xFF5B5BD6),
    BrowseTile(stringResource(R.string.browse_new), "Nouveautés", 0xFF1F9D74),
    BrowseTile("Pop", "Pop hits", 0xFFE0408A),
    BrowseTile("Rock", "Rock classics", 0xFF8A4B2F),
    BrowseTile("Rap / Hip-hop", "Rap hip-hop", 0xFF3B3B46),
    BrowseTile("Électro", "Électro dance", 0xFF2C7FD8),
    BrowseTile("Metal", "Metal", 0xFF444444),
    BrowseTile("R&B / Soul", "R&B soul", 0xFF9B4DCA),
    BrowseTile("Jazz", "Jazz", 0xFFB7791F),
    BrowseTile("Classique", "Musique classique", 0xFF7A6A53),
    BrowseTile("Années 80", "Hits années 80", 0xFFD6304F),
    BrowseTile("Années 90", "Hits années 90", 0xFF3A86A8),
    BrowseTile("Années 2000", "Hits années 2000", 0xFF6C5CE7),
    BrowseTile("Funk / Disco", "Funk disco", 0xFFE17B1F),
    BrowseTile("Reggae", "Reggae", 0xFF2E8B57),
    BrowseTile("Variété française", "Variété française", 0xFF2D6CDF),
    BrowseTile("Latino", "Latino hits", 0xFFDE5A1F),
    BrowseTile("Chill", "Chill", 0xFF4AA3A2),
    BrowseTile("Sport", "Workout", 0xFFCC3333),
    BrowseTile("Soirée", "Party", 0xFFB5179E),
    BrowseTile("Concentration", "Focus", 0xFF4F6D7A),
)

/** Tuiles colorées de Parcourir (sous la recherche). */
fun androidx.compose.foundation.lazy.LazyListScope.browseGrid(tiles: List<BrowseTile>, onTile: (BrowseTile) -> Unit) {
    items(tiles.chunked(2), key = { "browse-" + it.first().label }) { row ->
        Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { t ->
                Box(
                    Modifier.weight(1f).height(84.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .background(androidx.compose.ui.graphics.Color(t.color)).clickable { onTile(t) }.padding(12.dp),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Text(t.label, color = androidx.compose.ui.graphics.Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/** Playlists YouTube Music d'un genre ou d'un classement. */
@Composable
fun BrowsePage(vm: AppViewModel, route: Route.Browse, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    var lists by remember(route) { mutableStateOf<Remote<List<OnlineAlbum>>>(Remote.Loading) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(route, reload) { lists = Remote.Loading; lists = vm.browsePlaylists(route.query) }
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            BackBar(onBack)
            Text(route.title, style = MaterialTheme.typography.displaySmall, color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(8.dp))
        }
        when (val l = lists) {
            Remote.Loading -> item { Loading() }
            is Remote.Failed -> item {
                EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.browse_error_title), l.message) {
                    PillButton(stringResource(R.string.retry), null, { reload++ })
                }
            }
            is Remote.Ready -> {
                if (l.value.isEmpty()) item {
                    Text(stringResource(R.string.browse_none), color = c.textSecondary, modifier = Modifier.padding(20.dp))
                }
                items(l.value.chunked(2), key = { it.first().url }) { row ->
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { p ->
                            Column(Modifier.weight(1f).clickable { vm.open(Route.Album(p, p.artist, p.name, isPlaylist = true)) }) {
                                RemoteArtwork(p.thumbnailUrl, 170.dp, corner = 10.dp, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                                Spacer(Modifier.height(6.dp))
                                Text(p.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (p.artist.isNotBlank()) Text(p.artist, fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Tendances musicales : écouter, télécharger. */
@Composable
fun TrendingPage(vm: AppViewModel, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val index by vm.downloaded.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val items = remember(dl) { dl.associateBy { it.track.id } }
    var list by remember { mutableStateOf<Remote<List<app.melo.data.Track>>>(Remote.Loading) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload) { list = Remote.Loading; list = vm.trendingMusic() }
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            BackBar(onBack)
            Text(stringResource(R.string.browse_trending), style = MaterialTheme.typography.displaySmall, color = c.text,
                modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(8.dp))
        }
        when (val l = list) {
            Remote.Loading -> item { Loading() }
            is Remote.Failed -> item {
                EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.browse_error_title), l.message) {
                    PillButton(stringResource(R.string.retry), null, { reload++ })
                }
            }
            is Remote.Ready -> {
                val tracks = l.value
                item {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(stringResource(R.string.listen), Icons.Rounded.PlayArrow, { vm.playPreferLocal(tracks, 0) },
                            Modifier.weight(1f), enabled = tracks.isNotEmpty())
                        PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                            { if (tracks.isNotEmpty()) vm.playPreferLocal(tracks, tracks.indices.random(), shuffle = true) },
                            Modifier.weight(1f), enabled = tracks.isNotEmpty())
                    }
                }
                onlineTracks(tracks, index, items, now?.mediaId,
                    onPlay = { i -> vm.playPreferLocal(tracks, i) },
                    onDownload = vm::download,
                    onCancel = { vm.downloads.cancel(it.id) },
                    vm = vm)
            }
        }
    }
}
