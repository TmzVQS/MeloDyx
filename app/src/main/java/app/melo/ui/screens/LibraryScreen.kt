package app.melo.ui.screens

import app.melo.ui.components.covers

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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.lazy.LazyListState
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
import app.melo.data.AlbumSort
import app.melo.data.SmartPlaylists
import app.melo.data.SmartRules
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
data class Album(val key: String, val name: String, val artist: String, val tracks: List<LocalTrack>, val year: Int = 0) {
    val addedAt: Long get() = tracks.maxOf { it.dateAdded }
    val discs: Int get() = tracks.map { it.discNumber }.filter { it > 0 }.distinct().size
}

fun albumsOf(all: List<LocalTrack>): List<Album> = all.filter { it.album.isNotBlank() }
    .groupBy { it.album.lowercase() }
    .map { (key, list) ->
        val artist = list.groupingBy { it.artist }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
        val year = list.map { it.year }.filter { it > 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0
        Album(key, list.first().album, artist,
            list.sortedWith(compareBy({ it.discNumber }, { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }, { it.title.lowercase() })),
            year)
    }
    .sortedBy { it.name.lowercase() }

fun sortAlbums(list: List<Album>, sort: AlbumSort): List<Album> = when (sort) {
    AlbumSort.TITLE -> list.sortedBy { it.name.lowercase() }
    AlbumSort.ARTIST -> list.sortedWith(compareBy({ it.artist.lowercase() }, { if (it.year > 0) it.year else Int.MAX_VALUE }, { it.name.lowercase() }))
    AlbumSort.YEAR -> list.sortedWith(compareBy({ if (it.year > 0) it.year else Int.MAX_VALUE }, { it.name.lowercase() }))
    AlbumSort.DATE_ADDED -> list.sortedByDescending { it.addedAt }
}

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
    val coversAsList by vm.prefs.coversAsList.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val sort by vm.prefs.librarySort.collectAsStateWithLifecycle()
    val albumSort by vm.prefs.albumSort.collectAsStateWithLifecycle()
    val autoLists by vm.autoPlaylists.collectAsStateWithLifecycle()
    val pins by vm.pins.collectAsStateWithLifecycle()
    // Onglet d'ouverture choisi dans les réglages (ou le dernier ouvert)
    // Onglet : celui où l'on était (retour en arrière depuis un artiste…), sinon celui choisi dans les réglages
    var view by remember {
        val start = vm.prefs.libraryStartTab.value.let { if (it == "LAST") vm.prefs.libraryLastTab else it }
        mutableStateOf(vm.libraryView ?: LibView.entries.firstOrNull { it.name == start } ?: LibView.SONGS)
    }
    LaunchedEffect(view) { vm.prefs.libraryLastTab = view.name; vm.libraryView = view }
    var openFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var creatingSmart by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    val trash by vm.trash.collectAsStateWithLifecycle()
    if (showTrash) TrashDialog(vm) { showTrash = false }
    var filter by remember { mutableStateOf(vm.libraryFilter) }
    LaunchedEffect(filter) { vm.libraryFilter = filter }
    var openPlaylist by rememberSaveable { mutableStateOf<String?>(null) }
    var openAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    val playlistsRequest by vm.libraryPlaylistsRequest.collectAsStateWithLifecycle()
    var handledRequest by rememberSaveable { mutableStateOf(playlistsRequest) }
    LaunchedEffect(playlistsRequest) {
        if (playlistsRequest != handledRequest) {
            handledRequest = playlistsRequest
            view = LibView.PLAYLISTS; openPlaylist = null; openAlbum = null; openFolder = null
        }
    }
    val homeRequest by vm.libraryHomeRequest.collectAsStateWithLifecycle()
    var handledHome by rememberSaveable { mutableStateOf(homeRequest) }
    LaunchedEffect(homeRequest) {
        if (homeRequest != handledHome) { handledHome = homeRequest; openPlaylist = null; openAlbum = null; openFolder = null }
    }
    var selection by remember { mutableStateOf<Set<Long>?>(null) }
    var creating by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf<List<PlaylistEntry>?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    val deleter = rememberTrackDeleter(vm) { selection = null }

    addTo?.let { AddToPlaylistDialog(vm, it) { addTo = null; selection = null } }
    if (creating) {
        PlaylistNameDialog(stringResource(R.string.new_playlist), "", onDismiss = { creating = false }) { name ->
            creating = false
            openPlaylist = vm.createPlaylist(name).also { id -> openFolder?.let { vm.setFolder(id, it) } }
        }
    }
    if (creatingSmart) {
        app.melo.ui.components.SmartPlaylistDialog(stringResource(R.string.smart_title), SmartRules(), onDismiss = { creatingSmart = false }) { name, rules ->
            creatingSmart = false
            openPlaylist = vm.createSmartPlaylist(name, rules).also { id -> openFolder?.let { vm.setFolder(id, it) } }
        }
    }

    // ---- Pages de détail
    (playlists + autoLists).firstOrNull { it.playlist.id == openPlaylist }?.let { p ->
        BackHandler { openPlaylist = null }
        PlaylistPage(vm, p, bottomPadding, onBack = { openPlaylist = null })
        return
    }
    val albumsAll by vm.albums.collectAsStateWithLifecycle()
    val albums = remember(albumsAll, albumSort) { sortAlbums(albumsAll, albumSort) }
    albums.firstOrNull { it.key == openAlbum }?.let { a ->
        BackHandler { openAlbum = null }
        AlbumPage(vm, a, bottomPadding, onBack = { openAlbum = null })
        return
    }

    val filtered = remember(all, filter) {
        if (filter.isBlank()) all else {
            val f = filter
            all.filter { matchesQuery(f, it.title, it.artist, it.album) }
        }
    }
    val shown = remember(filtered, sort) {
        when (sort) {
            LibrarySort.DATE_ADDED -> filtered
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySort.ARTIST -> filtered.sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.trackNumber }))
        }
    }
    val artists = remember(all, filter) {
        all.groupBy { it.artist.ifBlank { "—" } }.map { (name, list) -> name to list }.sortedBy { it.first.lowercase() }
            .filter { matchesQuery(filter, it.first) }
    }
    val sel = selection
    if (sel != null) BackHandler { selection = null }

    // Position dans la liste de chaque onglet, retrouvée au retour
    val listState = remember(view) { vm.libraryScroll[view].let { LazyListState(it?.first ?: 0, it?.second ?: 0) } }
    DisposableEffect(view, listState) { onDispose { vm.libraryScroll[view] = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset } }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = bottomPadding)) {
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
                        context.resources.getQuantityString(R.plurals.storage_summary_p, storage.tracks, storage.tracks, Formatter.formatShortFileSize(context, storage.bytes),
                            Formatter.formatShortFileSize(context, storage.freeBytes)),
                        color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
        }

        if (sel == null && pins.isNotEmpty()) item {
            PinnedRow(vm, pins, playlists + autoLists, albums,
                onPlaylist = { openPlaylist = it }, onAlbum = { openAlbum = it })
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
            // Recherche dans les quatre onglets (titre, artiste, album, nom de playlist et ses morceaux)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SearchField(filter, { filter = it }, {}, { filter = "" }, stringResource(R.string.library_filter)) }
                if (view == LibView.SONGS || view == LibView.ALBUMS) {
                    Box(Modifier.padding(end = 12.dp)) {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, stringResource(R.string.cd_sort), tint = c.accent) }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            if (view == LibView.SONGS) {
                                listOf(LibrarySort.DATE_ADDED to R.string.sort_date, LibrarySort.TITLE to R.string.sort_title,
                                    LibrarySort.ARTIST to R.string.sort_artist).forEach { (s, label) ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(label)) },
                                        trailingIcon = { if (s == sort) Icon(Icons.Rounded.Check, null, tint = c.accent) },
                                        onClick = { sortMenu = false; vm.prefs.setLibrarySort(s) },
                                    )
                                }
                            } else {
                                listOf(AlbumSort.TITLE to R.string.sort_album_title, AlbumSort.ARTIST to R.string.sort_album_artist,
                                    AlbumSort.YEAR to R.string.sort_album_year, AlbumSort.DATE_ADDED to R.string.sort_album_added).forEach { (s, label) ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(label)) },
                                        trailingIcon = { if (s == albumSort) Icon(Icons.Rounded.Check, null, tint = c.accent) },
                                        onClick = { sortMenu = false; vm.prefs.setAlbumSort(s) },
                                    )
                                }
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
                val shownAlbums = if (filter.isBlank()) albums else albums.filter { matchesQuery(filter, it.name, it.artist) }
                if (shownAlbums.isEmpty()) item {
                    EmptyState(Icons.Rounded.LibraryMusic, stringResource(R.string.albums_empty_title), stringResource(R.string.albums_empty_body))
                }
                if (shownAlbums.isNotEmpty()) item { app.melo.ui.components.CoversToggle(coversAsList, vm.prefs::setCoversAsList) }
                run {
                    covers(shownAlbums, coversAsList, key = { it.key },
                        art = { a, size, m -> LocalArtwork(a.tracks.first().uri, size, corner = if (size < 100.dp) 6.dp else 10.dp, maxPx = 500, modifier = m) },
                        title = { it.name },
                        subtitle = { a ->
                            Text(listOf(a.artist, if (a.year > 0) "${a.year}" else "").filter { it.isNotBlank() }.joinToString(" · "),
                                fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        onClick = { openAlbum = it.key })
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
                val folder = openFolder
                // Recherche : nom de la playlist, ou un de ses morceaux (titre, artiste)
                fun ok(p: ResolvedPlaylist) = filter.isBlank() || matchesQuery(filter, p.playlist.name) ||
                    p.items.any { matchesQuery(filter, it.entry.title, it.entry.artist) }
                val folders = playlists.mapNotNull { it.playlist.folder }.distinct().sortedBy { it.lowercase() }
                item {
                    // Dossier vidé ou supprimé : on revient à la liste
                    LaunchedEffect(folder, folders) { if (folder != null && folder !in folders) openFolder = null }
                    if (folder != null) {
                        FolderHeader(vm, folder, onBack = { openFolder = null })
                    }
                    ActionRow(Icons.Rounded.Add, stringResource(R.string.new_playlist)) { creating = true }
                    ActionRow(Icons.Rounded.AutoAwesome, stringResource(R.string.new_smart_playlist)) { creatingSmart = true }
                    app.melo.ui.components.CoversToggle(coversAsList, vm.prefs::setCoversAsList)
                }
                if (folder == null) {
                    playlistItems(playlists.filter { it.playlist.isFavorites && ok(it) }, coversAsList) { openPlaylist = it }
                    item { SectionTitle(stringResource(R.string.auto_section)) }
                    playlistItems(autoLists.filter { ok(it) }, coversAsList) { openPlaylist = it }
                    if (folders.isNotEmpty() || playlists.any { !it.playlist.isFavorites }) item { SectionTitle(stringResource(R.string.lib_playlists_short)) }
                    items(folders, key = { "folder:$it" }) { f ->
                        FolderListRow(f, playlists.count { it.playlist.folder == f }) { openFolder = f }
                    }
                    playlistItems(playlists.filter { !it.playlist.isFavorites && it.playlist.folder == null && ok(it) }, coversAsList) { openPlaylist = it }
                    if (trash.isNotEmpty()) item(key = "trash") {
                        Row(Modifier.fillMaxWidth().clickable { showTrash = true }.padding(horizontal = 20.dp).height(56.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Delete, null, tint = c.iconMuted)
                            Spacer(Modifier.width(14.dp))
                            Text(stringResource(R.string.trash_row, trash.size), color = c.textSecondary, fontSize = 16.sp, modifier = Modifier.weight(1f))
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted)
                        }
                    }
                } else {
                    playlistItems(playlists.filter { it.playlist.folder == folder && ok(it) }, coversAsList) { openPlaylist = it }
                }
            }
        }
    }
}

/** Playlists : en liste (une par ligne) ou en grille de pochettes, selon le choix « Grille | Liste ». */
private fun androidx.compose.foundation.lazy.LazyListScope.playlistItems(list: List<ResolvedPlaylist>, asList: Boolean, onOpen: (String) -> Unit) {
    if (asList) items(list, key = { it.playlist.id }) { p -> PlaylistListRow(p) { onOpen(p.playlist.id) } }
    else covers(list, asList = false, key = { it.playlist.id },
        art = { p, _, m -> androidx.compose.foundation.layout.BoxWithConstraints(m) { PlaylistCover(p, maxWidth, corner = 10.dp) } },
        title = { it.playlist.name },
        subtitle = { p ->
            Text(LocalContext.current.resources.getQuantityString(R.plurals.n_titles, p.items.size, p.items.size),
                color = Melo.colors.textSecondary, fontSize = 13.sp, maxLines = 1)
        },
        onClick = { onOpen(it.playlist.id) })
}

@Composable
private fun ActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val c = Melo.colors
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp)) {
        Row(Modifier.height(76.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)).background(c.surface), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = c.accent, modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.width(14.dp))
            Text(label, color = c.accent, fontSize = 17.sp)
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
    }
}

@Composable
private fun FolderListRow(name: String, count: Int, onClick: () -> Unit) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp)) {
        Row(Modifier.height(76.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            app.melo.ui.components.IconTile(Icons.Rounded.Folder, 60.dp, background = c.surface, tint = c.accent)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(name, color = c.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(res.getQuantityString(R.plurals.n_playlists, count, count), color = c.textSecondary, fontSize = 13.sp)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted)
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.separator)
    }
}

/** En-tête d'un dossier ouvert : retour, nom, renommer ou supprimer le dossier. */
@Composable
private fun FolderHeader(vm: AppViewModel, name: String, onBack: () -> Unit) {
    val c = Melo.colors
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    if (renaming) {
        app.melo.ui.components.NameDialog(stringResource(R.string.rename_folder), name, R.string.folder_name, onDismiss = { renaming = false }) {
            renaming = false; vm.renameFolder(name, it)
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
        Text(name, color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.cd_more), tint = c.accent) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.rename_folder)) }, onClick = { menu = false; renaming = true })
                DropdownMenuItem(text = { Text(stringResource(R.string.remove_folder)) }, onClick = { menu = false; vm.removeFolder(name); onBack() })
            }
        }
    }
}

/** Éléments épinglés (playlists, albums, artistes) en haut de la bibliothèque et de l'accueil. */
@Composable
fun PinnedRow(
    vm: AppViewModel,
    pins: List<String>,
    playlists: List<ResolvedPlaylist>,
    albums: List<Album>,
    onPlaylist: (String) -> Unit,
    onAlbum: (String) -> Unit,
) {
    val c = Melo.colors
    val artwork by vm.artistArtwork.collectAsStateWithLifecycle()
    val shown = pins.mapNotNull { key ->
        when {
            key.startsWith("pl:") -> playlists.firstOrNull { it.playlist.id == key.removePrefix("pl:") }?.let { key to it }
            key.startsWith("al:") -> albums.firstOrNull { it.key == key.removePrefix("al:") }?.let { key to it }
            key.startsWith("ar:") -> key to key.removePrefix("ar:")
            else -> null
        }
    }
    if (shown.isEmpty()) return
    SectionTitle(stringResource(R.string.home_pinned))
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(shown, key = { it.first }) { (key, value) ->
            Column(Modifier.width(130.dp).clickable {
                when (value) {
                    is ResolvedPlaylist -> onPlaylist(value.playlist.id)
                    is Album -> onAlbum(value.key)
                    is String -> vm.open(app.melo.ui.Route.Artist(value))
                }
            }) {
                when (value) {
                    is ResolvedPlaylist -> PlaylistCover(value, 130.dp, corner = 10.dp)
                    is Album -> LocalArtwork(value.tracks.first().uri, 130.dp, corner = 10.dp, maxPx = 400)
                    is String -> {
                        val first = vm.artworkOf(value, artwork)
                        if (first != null) LocalArtwork(first, 130.dp, corner = 65.dp, maxPx = 400)
                        else app.melo.ui.components.IconTile(Icons.Rounded.Person, 130.dp, corner = 65.dp, background = c.surface, tint = c.iconMuted)
                    }
                }
                Spacer(Modifier.height(6.dp))
                val (title, sub) = when (value) {
                    is ResolvedPlaylist -> value.playlist.name to ""
                    is Album -> value.name to value.artist
                    is String -> value to ""
                    else -> "" to ""
                }
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = if (value is String) androidx.compose.ui.text.style.TextAlign.Center else null,
                    modifier = if (value is String) Modifier.fillMaxWidth() else Modifier)
                if (sub.isNotBlank()) Text(sub, fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                val kind = when {
                    p.playlist.id in SmartPlaylists.AUTO_IDS -> stringResource(R.string.auto_badge) + " · "
                    p.playlist.isSmart -> stringResource(R.string.smart_badge) + " · "
                    else -> ""
                }
                Text(
                    kind + res.getQuantityString(R.plurals.n_titles, p.items.size, p.items.size) +
                        (if (p.playlist.isSmart) "" else " · " + stringResource(R.string.n_on_phone, p.localTracks.size)),
                    color = c.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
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
    when (p.playlist.id) {
        SmartPlaylists.AUTO_RECENT -> { app.melo.ui.components.IconTile(Icons.Rounded.History, size, corner); return }
        SmartPlaylists.AUTO_TOP -> { app.melo.ui.components.IconTile(Icons.AutoMirrored.Rounded.TrendingUp, size, corner); return }
        SmartPlaylists.AUTO_ADDED -> { app.melo.ui.components.IconTile(Icons.Rounded.LibraryAdd, size, corner); return }
    }
    if (p.playlist.isSmart && p.localTracks.isEmpty()) {
        app.melo.ui.components.IconTile(Icons.Rounded.AutoAwesome, size, corner, background = c.surface, tint = c.accent); return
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

/**
 * Recherche souple : chaque mot tapé doit se retrouver dans l'un des textes (titre, artiste, album…),
 * dans n'importe quel ordre, sans tenir compte des accents ni des majuscules.
 * « the pogue » trouve donc aussi « Pogues, The », et « pogues fairytale » le bon morceau.
 */
fun matchesQuery(query: String, vararg fields: String): Boolean {
    val words = PlaylistImport.norm(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return true
    val hay = fields.joinToString(" ") { PlaylistImport.norm(it) }
    return words.all { hay.contains(it) }
}
