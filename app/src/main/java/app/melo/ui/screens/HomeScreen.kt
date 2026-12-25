package app.melo.ui.screens

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import app.melo.ui.components.rowShape
import app.melo.ui.components.Chevron
import app.melo.ui.components.Tints
import app.melo.ui.components.IconBadge
import app.melo.ui.components.MenuRow
import app.melo.ui.components.MenuCard
import app.melo.ui.components.Card
import app.melo.ui.components.Page
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.SmartPlaylists
import app.melo.ui.AppViewModel
import app.melo.ui.ResolvedEntry
import app.melo.ui.Route
import app.melo.ui.components.AvatarButton
import app.melo.ui.components.EmptyState
import app.melo.ui.components.LocalArtwork
import app.melo.ui.components.PillButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SectionTitle
import app.melo.ui.theme.Melo

/**
 * Accueil : épinglés, écoutés récemment, mix d'après tes artistes préférés,
 * titres les plus écoutés et derniers ajouts.
 */
@Composable
fun HomeScreen(
    vm: AppViewModel,
    bottomPadding: Dp,
    onOpenSettings: () -> Unit,
    onGoSearch: () -> Unit,
    onOpenDownloads: () -> Unit = {},
    onOpenLibraryPlaylists: () -> Unit = {},
    onGoImport: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
) {
    val c = Melo.colors
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val all by vm.library.tracks.collectAsStateWithLifecycle()
    val auto by vm.autoPlaylists.collectAsStateWithLifecycle()
    val playlists by vm.localPlaylists.collectAsStateWithLifecycle()
    val pins by vm.pins.collectAsStateWithLifecycle()
    val topArtists by vm.topArtists.collectAsStateWithLifecycle()
    val libraryArtists by vm.libraryArtists.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    // Seulement le nombre (pas chaque % de progression) : l'accueil ne se redessine pas sans arrêt
    val active by vm.downloads.activeCount.collectAsStateWithLifecycle()
    val dlBlocked by vm.downloads.blocked.collectAsStateWithLifecycle()
    val importState by app.melo.download.ImportQueue.state.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val artwork by vm.artistArtwork.collectAsStateWithLifecycle()
    val releases by vm.newReleases.collectAsStateWithLifecycle()
    val forYou by vm.forYou.collectAsStateWithLifecycle()
    val concertState by vm.concerts.collectAsStateWithLifecycle()
    val tmKey by vm.prefs.ticketmasterKey.collectAsStateWithLifecycle()
    val concertPlace by vm.prefs.concertPlace.collectAsStateWithLifecycle()
    val concertRadius by vm.prefs.concertRadiusKm.collectAsStateWithLifecycle()
    // Dates de tes artistes près de chez toi (ou dans ton pays sans ville choisie)
    val myConcerts = remember(concertState, concertPlace, concertRadius) { concertState.mine.filter(vm::isConcertNearby) }
    val recent = auto.firstOrNull { it.playlist.id == SmartPlaylists.AUTO_RECENT }
    val top = auto.firstOrNull { it.playlist.id == SmartPlaylists.AUTO_TOP }
    val added = auto.firstOrNull { it.playlist.id == SmartPlaylists.AUTO_ADDED }
    // Playlists à montrer : celles qui ont des titres (Favoris seulement s'il n'est pas vide)
    val shownPlaylists = playlists.filter { it.items.isNotEmpty() }
    val noHistory = recent?.items.isNullOrEmpty()
    // Mix : d'après ce qu'on écoute, sinon d'après la bibliothèque (dès le premier import)
    val mixArtists = topArtists.ifEmpty { libraryArtists }
    val tiles = browseTiles()

    Page(stringResource(R.string.tab_home), bottomPadding, state = state, actions = { AvatarButton(onOpenSettings, stringResource(R.string.cd_settings)) }) {
        // Vraiment rien encore : un seul message, avec les deux façons de commencer
        if (all.isEmpty() && noHistory && shownPlaylists.isEmpty()) {
            item {
                EmptyState(Icons.Rounded.Home, stringResource(R.string.home_empty_title), stringResource(R.string.home_empty_body)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        PillButton(stringResource(R.string.library_empty_action), null, onGoSearch, filled = true)
                        Spacer(Modifier.height(10.dp))
                        PillButton(stringResource(R.string.apple_open), null, onGoImport)
                    }
                }
            }
            item { SectionTitle(stringResource(R.string.home_explore)) }
            browseGrid(tiles.take(8)) { t ->
                if (t.query == null) vm.open(Route.Trending) else vm.open(Route.Browse(t.label, t.query))
            }
            return@Page
        }

        // Ce qui se passe en ce moment (téléchargements, import en arrière-plan)
        val running = importState as? app.melo.download.ImportQueue.State.Running
        if (active > 0 || running != null) item {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
                    .background(c.surface).clickable(onClick = onOpenDownloads).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(22.dp), color = c.accent, strokeWidth = 2.5.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            running != null -> stringResource(R.string.home_activity_import, running.name)
                            dlBlocked == app.melo.download.Downloads.Blocked.PAUSED -> stringResource(R.string.dl_paused)
                            dlBlocked == app.melo.download.Downloads.Blocked.WAITING_WIFI -> stringResource(R.string.dl_waiting_wifi)
                            dlBlocked == app.melo.download.Downloads.Blocked.YOUTUBE -> stringResource(R.string.dl_youtube_paused_short)
                            else -> stringResource(R.string.home_activity_downloads)
                        },
                        color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (active > 0) Text(res.getQuantityString(R.plurals.home_activity_left, active, active), color = c.textSecondary, fontSize = 13.sp)
                }
                Chevron()
            }
        }

        if (pins.isNotEmpty()) item {
            PinnedRow(vm, pins, playlists + auto, albums,
                onPlaylist = { vm.open(Route.Playlist(it)) }, onAlbum = { vm.open(Route.LocalAlbum(it)) })
        }

        recent?.items?.takeIf { it.isNotEmpty() }?.let { items ->
            item {
                SectionTitle(stringResource(R.string.home_recent), action = stringResource(R.string.see_all)) {
                    vm.open(Route.Playlist(SmartPlaylists.AUTO_RECENT))
                }
                EntryCarousel(items.take(15)) { i -> vm.playResolved(items, i) }
            }
        }

        // Tes playlists (importées ou créées), toujours à portée de main
        if (shownPlaylists.isNotEmpty()) item {
            SectionTitle(stringResource(R.string.home_playlists), action = stringResource(R.string.see_all), onAction = onOpenLibraryPlaylists)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(shownPlaylists.take(15), key = { it.playlist.id }) { p ->
                    Column(Modifier.width(150.dp).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).clickable { vm.open(Route.Playlist(p.playlist.id)) }) {
                        PlaylistCover(p, 150.dp, corner = 16.dp)
                        Spacer(Modifier.height(6.dp))
                        Text(p.playlist.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(res.getQuantityString(R.plurals.n_titles, p.items.size, p.items.size), fontSize = 13.sp, color = c.textSecondary, maxLines = 1)
                    }
                }
            }
        }

        if (noHistory) item {
            // Explique pourquoi certaines rubriques n'apparaissent pas encore
            Card(Modifier.padding(vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(Icons.Rounded.AutoAwesome, Tints.violet)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(stringResource(R.string.home_tip_title), color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.home_tip_body), color = c.textSecondary, fontSize = 13.sp, lineHeight = 17.sp)
                    }
                }
            }
        }

        if (mixArtists.isNotEmpty()) item {
            SectionTitle(stringResource(if (topArtists.isNotEmpty()) R.string.home_mixes else R.string.home_mixes_library))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(mixArtists, key = { _, a -> a }) { i, artist ->
                    MixCard(artist, MIX_COLORS[i % MIX_COLORS.size],
                        artwork = vm.artworkOf(artist, artwork),
                        onPlay = { vm.playArtistRadio(artist) },
                        onOpen = { vm.open(Route.Artist(artist)) })
                }
            }
        }

        // Playlists faites pour toi par ListenBrainz (compte connecté)
        forYouSection(vm, forYou)

        // Prochains concerts de tes artistes (Ticketmaster)
        concertsSection(vm, myConcerts)

        // Sorties récentes des artistes écoutés (dates : Deezer et ListenBrainz ; écoute : YouTube Music)
        if (releases.isNotEmpty()) item {
            SectionTitle(stringResource(R.string.home_new_releases))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(releases, key = { it.artist + "|" + it.title + "|" + it.date }) { r ->
                    Column(Modifier.width(150.dp).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).clickable { vm.open(Route.Album(null, r.artist, r.title)) }) {
                        RemoteArtwork(r.coverUrl, 150.dp, corner = 16.dp)
                        Spacer(Modifier.height(6.dp))
                        Text(r.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(r.artist + " · " + releaseDate(r.date), fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        top?.items?.takeIf { it.isNotEmpty() }?.let { items ->
            item {
                SectionTitle(stringResource(R.string.home_top), action = stringResource(R.string.see_all)) {
                    vm.open(Route.Playlist(SmartPlaylists.AUTO_TOP))
                }
            }
            itemsIndexed(items.take(5), key = { _, e -> "top-" + e.entry.id }) { i, e ->
                TopRow(e, i + 1, last = i == minOf(items.size, 5) - 1, playing = now?.mediaId == e.local?.let { "local:${it.id}" } || now?.mediaId == "yt:${e.entry.id}") {
                    vm.playResolved(items, i)
                }
            }
        }

        added?.items?.takeIf { it.isNotEmpty() }?.let { items ->
            item {
                SectionTitle(stringResource(R.string.home_added), action = stringResource(R.string.see_all)) {
                    vm.open(Route.Playlist(SmartPlaylists.AUTO_ADDED))
                }
                EntryCarousel(items.take(15)) { i -> vm.playResolved(items, i) }
            }
        }

        // Concerts : accès à la page (configuration, « à proximité ») quand le carrousel n'est pas là
        if (myConcerts.isEmpty()) item { ConcertsEntryCard(vm, configured = tmKey.isNotBlank()) }

        // Statistiques (dès qu'il y a un historique) : onglet Stats
        if (!noHistory) item {
            MenuCard(Modifier.padding(top = 12.dp)) {
                MenuRow(Icons.Rounded.AutoAwesome, Tints.violet, stringResource(R.string.stats_title), stringResource(R.string.recap_card_sub), onClick = onOpenStats)
            }
        }

        // Découvrir de la musique : genres, décennies, classements
        item { SectionTitle(stringResource(R.string.home_explore)) }
        browseGrid(tiles.take(8)) { t ->
            if (t.query == null) vm.open(Route.Trending) else vm.open(Route.Browse(t.label, t.query))
        }
    }
}

@Composable
private fun EntryCarousel(items: List<ResolvedEntry>, onPlay: (Int) -> Unit) {
    val c = Melo.colors
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(items, key = { _, e -> e.entry.id }) { i, e ->
            Column(Modifier.width(150.dp).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).clickable { onPlay(i) }) {
                val file = e.local
                if (file != null) LocalArtwork(file.uri, 150.dp, corner = 16.dp, maxPx = 450)
                else RemoteArtwork(e.entry.thumbnailUrl, 150.dp, corner = 16.dp)
                Spacer(Modifier.height(6.dp))
                Text(file?.title ?: e.entry.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(file?.artist ?: e.entry.artist, fontSize = 13.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Carte d'un mix : lance la radio de l'artiste ; le nom ouvre sa page. */
@Composable
private fun MixCard(artist: String, color: Color, artwork: android.net.Uri?, onPlay: () -> Unit, onOpen: () -> Unit) {
    Column(Modifier.width(164.dp)) {
        Box(
            Modifier.size(164.dp).clip(RoundedCornerShape(22.dp))
                .background(Brush.verticalGradient(listOf(androidx.compose.ui.graphics.lerp(color, Color.White, .12f), androidx.compose.ui.graphics.lerp(color, Color.Black, .22f))))
                .clickable(onClick = onPlay),
        ) {
            if (artwork != null) {
                Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) { LocalArtwork(artwork, 64.dp, corner = 32.dp) }
            }
            Icon(Icons.Rounded.Radio, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.padding(14.dp).size(24.dp))
            Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                Text(stringResource(R.string.mix_of, artist), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.mix_sub), fontSize = 13.sp, color = Melo.colors.textSecondary,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpen).padding(vertical = 4.dp))
    }
}

@Composable
private fun TopRow(e: ResolvedEntry, rank: Int, last: Boolean, playing: Boolean, onClick: () -> Unit) {
    val c = Melo.colors
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(rowShape(rank == 1, last)).background(c.surface).clickable(onClick = onClick)
            .drawBehind { if (rank > 1) drawLine(c.separator, Offset(98.dp.toPx(), 0f), Offset(size.width, 0f), 1f) }
            .heightIn(min = 62.dp).padding(start = 16.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$rank", color = c.textSecondary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(26.dp))
        val file = e.local
        if (file != null) LocalArtwork(file.uri, 44.dp) else RemoteArtwork(e.entry.thumbnailUrl, 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(file?.title ?: e.entry.title, color = if (playing) c.accent else c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(file?.artist ?: e.entry.artist, color = c.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val MIX_COLORS = listOf(
    Color(0xFFE8455F), Color(0xFF5B5BD6), Color(0xFF1F9D74), Color(0xFFE17B1F),
    Color(0xFF9B4DCA), Color(0xFF2C7FD8), Color(0xFFB5179E), Color(0xFF4AA3A2),
)

/** « 12 nov. » (année ajoutée si ce n'est pas l'année en cours). */
private fun releaseDate(iso: String): String = runCatching {
    val d = java.time.LocalDate.parse(iso)
    val pattern = if (d.year == java.time.LocalDate.now().year) "d MMM" else "d MMM yyyy"
    d.format(java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.getDefault()))
}.getOrDefault(iso)
