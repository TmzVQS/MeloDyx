package app.melo.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.LibrarySort
import app.melo.data.LocalTrack
import app.melo.data.PlaylistEntry
import app.melo.data.PlaylistImport
import app.melo.ui.AppViewModel
import app.melo.ui.ResolvedPlaylist
import app.melo.ui.components.AddToPlaylistDialog
import app.melo.ui.components.AvatarButton
import app.melo.ui.components.EmptyState
import app.melo.ui.components.LargeTitle
import app.melo.ui.components.LocalArtwork
import app.melo.ui.components.PillButton
import app.melo.ui.components.PlaylistNameDialog
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SearchField
import app.melo.ui.components.SectionTitle
import app.melo.ui.components.Segmented
import app.melo.ui.theme.Melo
import app.melo.update.Updater

enum class LibView { SONGS, ALBUMS, ARTISTS, PLAYLISTS }

/** Un album de la bibliothèque (regroupé par nom d'album). */
data class Album(val key: String, val name: String, val artist: String, val tracks: List<LocalTrack>)

fun albumsOf(all: List<LocalTrack>): List<Album> = all.filter { it.album.isNotBlank() }
    .groupBy { it.album.lowercase() }
    .map { (key, list) ->
        val artist = list.groupingBy { it.artist }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
        Album(key, list.first().album, artist, list.sortedWith(compareBy({ it.trackNumber }, { it.title.lowercase() })))
    }
    .sortedBy { it.name.lowercase() }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(vm: AppViewModel, bottomPadding: Dp, onOpenSettings: () -> Unit, onGoSearch: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val all by vm.library.tracks.collectAsStateWithLifecycle()
    val loaded by vm.library.loaded.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val update by vm.updater.state.collectAsStateWithLifecycle()
    val playlists by vm.localPlaylists.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val sort by vm.prefs.librarySort.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(LibView.SONGS) }
    var filter by rememberSaveable { mutableStateOf("") }
    var openPlaylist by rememberSaveable { mutableStateOf<String?>(null) }
    var openAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    var selection by remember { mutableStateOf<Set<Long>?>(null) }
    var creating by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf<List<PlaylistEntry>?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    val deleter = rememberTrackDeleter(vm) { selection = null }

    addTo?.let { AddToPlaylistDialog(vm, it) { addTo = null; selection = null } }
    if (creating) {
        PlaylistNameDialog(stringResource(R.string.new_playlist), "", onDismiss = { creating = false }) { name ->
            creating = false
            openPlaylist = vm.createPlaylist(name)
        }
    }

    // ---- Pages de détail
    playlists.firstOrNull { it.playlist.id == openPlaylist }?.let { p ->
        BackHandler { openPlaylist = null }
        PlaylistPage(vm, p, bottomPadding, onBack = { openPlaylist = null })
        return
    }
    val albums = remember(all) { albumsOf(all) }
    albums.firstOrNull { it.key == openAlbum }?.let { a ->
        BackHandler { openAlbum = null }
        AlbumPage(vm, a, bottomPadding, onBack = { openAlbum = null })
        return
    }

    val filtered = remember(all, filter) {
        if (filter.isBlank()) all else {
            val f = PlaylistImport.norm(filter)
            all.filter {
                PlaylistImport.norm(it.title).contains(f) || PlaylistImport.norm(it.artist).contains(f) ||
                    PlaylistImport.norm(it.album).contains(f)
            }
        }
    }
    val shown = remember(filtered, sort) {
        when (sort) {
            LibrarySort.DATE_ADDED -> filtered
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySort.ARTIST -> filtered.sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.trackNumber }))
        }
    }
    val artists = remember(all) {
        all.groupBy { it.artist.ifBlank { "—" } }.map { (name, list) -> name to list }.sortedBy { it.first.lowercase() }
    }
    val sel = selection
    if (sel != null) BackHandler { selection = null }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        if (sel != null) {
            stickyHeader {
                val picked = shown.filter { it.id in sel }
                SelectionBar(
                    count = sel.size,
                    allSelected = sel.size == shown.size && shown.isNotEmpty(),
                    onToggleAll = { selection = if (sel.size == shown.size) emptySet() else shown.mapTo(HashSet()) { it.id } },
                    onClose = { selection = null },
                    actions = listOf(
                        stringResource(R.string.add_to_playlist_short) to { addTo = picked.map(vm::entryOf) },
                        stringResource(R.string.play_next) to { vm.playNext(picked); selection = null },
                        stringResource(R.string.delete) to { deleter.request(picked) },
                    ),
                )
            }
        } else {
            item {
                LargeTitle(stringResource(R.string.tab_library)) { AvatarButton(onOpenSettings, stringResource(R.string.cd_settings)) }
                if (all.isNotEmpty()) {
                    Text(
                        stringResource(R.string.storage_summary, storage.tracks, Formatter.formatShortFileSize(context, storage.bytes),
                            Formatter.formatShortFileSize(context, storage.freeBytes)),
                        color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
        }

        (update as? Updater.State.Available)?.takeIf { sel == null }?.let { u ->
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

        if (loaded && all.isEmpty() && playlists.all { it.items.isEmpty() } && playlists.size <= 1) {
            item {
                EmptyState(Icons.Rounded.LibraryMusic, stringResource(R.string.library_empty_title), stringResource(R.string.library_empty_body)) {
                    PillButton(stringResource(R.string.library_empty_action), null, onGoSearch, filled = true)
                }
            }
            return@LazyColumn
        }

        if (sel == null) item {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.play), Icons.Rounded.PlayArrow, { vm.playLocal(shown, 0) }, Modifier.weight(1f), enabled = shown.isNotEmpty())
                PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                    { if (shown.isNotEmpty()) vm.playLocal(shown, shown.indices.random(), shuffle = true) }, Modifier.weight(1f), enabled = shown.isNotEmpty())
            }
            Spacer(Modifier.height(12.dp))
            Segmented(
                options = listOf(
                    LibView.SONGS to stringResource(R.string.lib_songs_short),
                    LibView.ALBUMS to stringResource(R.string.lib_albums_short),
                    LibView.ARTISTS to stringResource(R.string.lib_artists_short),
                    LibView.PLAYLISTS to stringResource(R.string.lib_playlists_short),
                ),
                selected = view, onSelect = { view = it },
            )
            if (view == LibView.SONGS || view == LibView.ALBUMS) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SearchField(filter, { filter = it }, {}, { filter = "" }, stringResource(R.string.library_filter)) }
                    if (view == LibView.SONGS) Box(Modifier.padding(end = 12.dp)) {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, stringResource(R.string.cd_sort), tint = c.accent) }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            listOf(LibrarySort.DATE_ADDED to R.string.sort_date, LibrarySort.TITLE to R.string.sort_title,
                                LibrarySort.ARTIST to R.string.sort_artist).forEach { (s, label) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(label)) },
                                    trailingIcon = { if (s == sort) Icon(Icons.Rounded.Check, null, tint = c.accent) },
                                    onClick = { sortMenu = false; vm.prefs.setLibrarySort(s) },
                                )
                            }
                        }
                    }
                }
            }
        }

        when (view) {
            LibView.SONGS -> {
                if (sel == null && filter.isBlank() && sort == LibrarySort.DATE_ADDED && all.size >= 6) {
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
                if (sel == null && shown.isNotEmpty()) item {
                    Text(stringResource(R.string.long_press_hint), color = c.textSecondary, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                }
                itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
                    LocalTrackRow(
                        vm, t, playing = now?.mediaId == "local:${t.id}",
                        onPlay = {
                            if (sel != null) selection = if (t.id in sel) sel - t.id else sel + t.id
                            else vm.playLocal(shown, i)
                        },
                        deleter = deleter,
                        selected = sel?.let { t.id in it },
                        onLongClick = { selection = (sel ?: emptySet()) + t.id },
                    )
                }
            }
            LibView.ALBUMS -> {
                val shownAlbums = if (filter.isBlank()) albums else {
                    val f = PlaylistImport.norm(filter)
                    albums.filter { PlaylistImport.norm(it.name).contains(f) || PlaylistImport.norm(it.artist).contains(f) }
                }
                if (shownAlbums.isEmpty()) item {
                    EmptyState(Icons.Rounded.LibraryMusic, stringResource(R.string.albums_empty_title), stringResource(R.string.albums_empty_body))
                }
                items(shownAlbums.chunked(2), key = { row -> row.first().key }) { row ->
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { a ->
                            Column(Modifier.weight(1f).clickable { openAlbum = a.key }) {
                                LocalArtwork(a.tracks.first().uri, 170.dp, corner = 10.dp, maxPx = 500,
                                    modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                                Spacer(Modifier.height(6.dp))
                                Text(a.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(a.artist, fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            LibView.ARTISTS -> items(artists, key = { it.first }) { (name, list) ->
                Column(Modifier.fillMaxWidth().clickable { vm.open(app.melo.ui.Route.Artist(name)) }.padding(start = 20.dp)) {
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
                item {
                    Column(Modifier.fillMaxWidth().clickable { creating = true }.padding(start = 20.dp)) {
                        Row(Modifier.height(76.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)).background(c.surface), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Add, null, tint = c.accent, modifier = Modifier.size(30.dp))
                            }
                            Spacer(Modifier.width(14.dp))
                            Text(stringResource(R.string.new_playlist), color = c.accent, fontSize = 17.sp)
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
                    }
                }
                items(playlists, key = { it.playlist.id }) { p -> PlaylistListRow(p) { openPlaylist = p.playlist.id } }
            }
        }
    }
}

@Composable
private fun PlaylistListRow(p: ResolvedPlaylist, onClick: () -> Unit) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp)) {
        Row(Modifier.height(76.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PlaylistCover(p, 60.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(p.playlist.name, color = c.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    res.getQuantityString(R.plurals.n_titles, p.items.size, p.items.size) + " · " +
                        stringResource(R.string.n_on_phone, p.localTracks.size),
                    color = c.textSecondary, fontSize = 13.sp,
                )
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted)
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
    }
}

/**
 * Pochette d'une playlist : l'image choisie par l'utilisateur, sinon un cœur pour
 * les favoris, sinon la pochette du premier titre présent.
 */
@Composable
fun PlaylistCover(p: ResolvedPlaylist, size: Dp, corner: Dp = 8.dp) {
    val c = Melo.colors
    val covers = app.melo.MeloApp.instance.covers
    val versions by covers.versions.collectAsStateWithLifecycle()
    val version = versions[p.playlist.id]
    val file = if (version != null) covers.file(p.playlist.id) else null
    if (file != null) {
        val context = LocalContext.current
        coil3.compose.AsyncImage(
            model = coil3.request.ImageRequest.Builder(context).data(file)
                .memoryCacheKey("cover-${p.playlist.id}-$version")
                .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                .build(),
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.size(size).clip(RoundedCornerShape(corner)).background(c.surface),
        )
        return
    }
    if (p.playlist.isFavorites) {
        Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(c.accent), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Favorite, null, tint = c.onAccent, modifier = Modifier.size(size * 0.42f))
        }
        return
    }
    val first = p.localTracks.firstOrNull()
    when {
        first != null -> LocalArtwork(first.uri, size, corner = corner, maxPx = if (size > 100.dp) 600 else 240)
        p.items.firstOrNull()?.entry?.thumbnailUrl != null -> RemoteArtwork(p.items.first().entry.thumbnailUrl, size, corner)
        else -> Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(c.surface), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = c.iconMuted, modifier = Modifier.size(size * 0.42f))
        }
    }
}
