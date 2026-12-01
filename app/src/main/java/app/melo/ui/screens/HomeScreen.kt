package app.melo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.rounded.Home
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
import app.melo.ui.components.LargeTitle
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
fun HomeScreen(vm: AppViewModel, bottomPadding: Dp, onOpenSettings: () -> Unit, onGoSearch: () -> Unit) {
    val c = Melo.colors
    val all by vm.library.tracks.collectAsStateWithLifecycle()
    val auto by vm.autoPlaylists.collectAsStateWithLifecycle()
    val playlists by vm.localPlaylists.collectAsStateWithLifecycle()
    val pins by vm.pins.collectAsStateWithLifecycle()
    val topArtists by vm.topArtists.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val albums = remember(all) { albumsOf(all) }
    val recent = auto.firstOrNull { it.playlist.id == SmartPlaylists.AUTO_RECENT }
    val top = auto.firstOrNull { it.playlist.id == SmartPlaylists.AUTO_TOP }
    val added = auto.firstOrNull { it.playlist.id == SmartPlaylists.AUTO_ADDED }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item { LargeTitle(stringResource(R.string.tab_home)) { AvatarButton(onOpenSettings, stringResource(R.string.cd_settings)) } }

        if (all.isEmpty() && recent?.items.isNullOrEmpty()) {
            item {
                EmptyState(Icons.Rounded.Home, stringResource(R.string.home_empty_title), stringResource(R.string.home_empty_body)) {
                    PillButton(stringResource(R.string.library_empty_action), null, onGoSearch, filled = true)
                }
            }
            return@LazyColumn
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

        if (topArtists.isNotEmpty()) item {
            SectionTitle(stringResource(R.string.home_mixes))
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(topArtists, key = { _, a -> a }) { i, artist ->
                    MixCard(artist, MIX_COLORS[i % MIX_COLORS.size],
                        artwork = vm.localTracksOf(artist).firstOrNull()?.uri,
                        onPlay = { vm.playArtistRadio(artist) },
                        onOpen = { vm.open(Route.Artist(artist)) })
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
                TopRow(e, i + 1, playing = now?.mediaId == e.local?.let { "local:${it.id}" } || now?.mediaId == "yt:${e.entry.id}") {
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
    }
}

@Composable
private fun EntryCarousel(items: List<ResolvedEntry>, onPlay: (Int) -> Unit) {
    val c = Melo.colors
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(items, key = { _, e -> e.entry.id }) { i, e ->
            Column(Modifier.width(150.dp).clickable { onPlay(i) }) {
                val file = e.local
                if (file != null) LocalArtwork(file.uri, 150.dp, corner = 10.dp, maxPx = 450)
                else RemoteArtwork(e.entry.thumbnailUrl, 150.dp, corner = 10.dp)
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
    Column(Modifier.width(160.dp)) {
        Box(
            Modifier.size(160.dp).clip(RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.55f))))
                .clickable(onClick = onPlay),
        ) {
            if (artwork != null) {
                Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) { LocalArtwork(artwork, 64.dp, corner = 32.dp) }
            }
            Icon(Icons.Rounded.Radio, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.padding(12.dp).size(22.dp))
            Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                Text(stringResource(R.string.mix_of, artist), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.mix_sub), fontSize = 13.sp, color = Melo.colors.textSecondary,
            modifier = Modifier.clickable(onClick = onOpen))
    }
}

@Composable
private fun TopRow(e: ResolvedEntry, rank: Int, playing: Boolean, onClick: () -> Unit) {
    val c = Melo.colors
    androidx.compose.foundation.layout.Row(
        Modifier.padding(start = 20.dp, end = 16.dp).clickable(onClick = onClick).height(60.dp),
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
