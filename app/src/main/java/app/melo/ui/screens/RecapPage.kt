package app.melo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import app.melo.data.Recap
import app.melo.data.RecapItem
import app.melo.data.RecapPeriod
import app.melo.ui.AppViewModel
import app.melo.ui.components.IconTile
import app.melo.ui.components.LocalArtwork
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SectionTitle
import app.melo.ui.theme.Melo

/** Récap d'écoute : ce mois-ci, cette année ou depuis toujours (calculé hors du fil d'affichage). */
@Composable
fun RecapPage(vm: AppViewModel, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    var period by rememberSaveable { mutableStateOf(RecapPeriod.MONTH) }
    val recap by vm.recap.collectAsStateWithLifecycle()
    val artwork by vm.artistArtwork.collectAsStateWithLifecycle()
    LaunchedEffect(period) { vm.loadRecap(period) }
    val r = recap?.takeIf { it.period == period }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
            }
            Text(stringResource(R.string.recap_title), style = androidx.compose.material3.MaterialTheme.typography.displaySmall,
                color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(RecapPeriod.MONTH to R.string.recap_month, RecapPeriod.YEAR to R.string.recap_year, RecapPeriod.ALL to R.string.recap_all)
                    .forEach { (p, label) ->
                        val on = p == period
                        Box(
                            Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (on) c.accent else c.surface).clickable { period = p },
                            contentAlignment = Alignment.Center,
                        ) { Text(stringResource(label), color = if (on) c.onAccent else c.text, fontSize = 14.sp) }
                    }
            }
        }
        if (r == null) {
            item {
                Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = c.accent)
                }
            }
            return@LazyColumn
        }
        if (r.listens == 0) {
            item {
                Text(stringResource(if (period == RecapPeriod.ALL) R.string.recap_empty_all else R.string.recap_empty),
                    color = c.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp))
            }
            return@LazyColumn
        }
        item { StatTiles(r) }
        val since = r.datedSince
        if (period == RecapPeriod.ALL && since != null) item {
            val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(since))
            Text(stringResource(R.string.recap_dated_since, date), color = c.textSecondary, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        }
        if (r.topArtists.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.recap_top_artists)) }
            itemsIndexed(r.topArtists, key = { _, a -> "ar-" + a.title }) { i, a ->
                RankRow(i + 1, a, onClick = { vm.open(app.melo.ui.Route.Artist(a.title)) }) {
                    val uri = vm.artworkOf(a.title, artwork)
                    if (uri != null) LocalArtwork(uri, 48.dp, corner = 24.dp)
                    else IconTile(Icons.Rounded.Person, 48.dp, corner = 24.dp, background = c.surface, tint = c.iconMuted)
                }
            }
        }
        if (r.topTracks.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.recap_top_tracks)) }
            itemsIndexed(r.topTracks, key = { i, t -> "tr-$i-" + t.title }) { i, t ->
                RankRow(i + 1, t) {
                    val local = t.local
                    if (local != null) LocalArtwork(local.uri, 48.dp) else RemoteArtwork(t.thumbnailUrl, 48.dp)
                }
            }
        }
        if (r.topAlbums.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.recap_top_albums)) }
            itemsIndexed(r.topAlbums, key = { _, a -> "al-" + a.title }) { i, a ->
                RankRow(i + 1, a, onClick = { vm.open(app.melo.ui.Route.LocalAlbum(a.title.lowercase())) }) {
                    a.local?.let { LocalArtwork(it.uri, 48.dp) }
                }
            }
        }
        if (r.hours.any { it > 0 }) {
            item {
                SectionTitle(stringResource(R.string.recap_hours))
                HoursChart(r.hours)
            }
        }
    }
}

@Composable
private fun StatTiles(r: Recap) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val tiles = buildList {
            add(res.getQuantityString(R.plurals.recap_listens, r.listens, r.listens).let { r.listens.toString() to it })
            val h = r.minutes / 60
            add(if (h >= 10) h.toString() to res.getQuantityString(R.plurals.recap_hours_unit, h.toInt(), h.toInt())
                else r.minutes.toString() to res.getQuantityString(R.plurals.recap_minutes_unit, r.minutes.toInt(), r.minutes.toInt()))
            if (r.activeDays > 0) add(r.activeDays.toString() to res.getQuantityString(R.plurals.recap_days, r.activeDays, r.activeDays))
        }
        tiles.forEach { (value, label) ->
            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(c.surface).padding(14.dp)) {
                Text(value, color = c.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(label, color = c.textSecondary, fontSize = 13.sp, maxLines = 2)
            }
        }
    }
}

@Composable
private fun RankRow(rank: Int, item: RecapItem, onClick: (() -> Unit)? = null, artwork: @Composable () -> Unit) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$rank", color = c.textSecondary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(26.dp))
        Box(Modifier.size(48.dp)) { artwork() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) {
                Text(item.subtitle, color = c.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(res.getQuantityString(R.plurals.recap_listens, item.count, item.count), color = c.textSecondary, fontSize = 13.sp)
    }
}

/**
 * Écoutes par heure : une seule série, barres fines arrondies posées sur la ligne de base.
 * Toucher une barre affiche sa valeur (pas de nombre sur chaque barre).
 */
@Composable
private fun HoursChart(hours: List<Int>) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    val max = hours.maxOrNull()?.coerceAtLeast(1) ?: 1
    var selected by remember { mutableIntStateOf(hours.indices.maxBy { hours[it] }) }
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text(
            stringResource(R.string.recap_hour_value, selected, res.getQuantityString(R.plurals.recap_listens, hours[selected], hours[selected])),
            color = c.text, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(Modifier.fillMaxWidth().height(120.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            hours.forEachIndexed { h, n ->
                // Zone touchable sur toute la hauteur, plus grande que la barre
                Box(Modifier.weight(1f).fillMaxHeight().clickable { selected = h }, contentAlignment = Alignment.BottomCenter) {
                    val frac = n.toFloat() / max
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight(frac.coerceAtLeast(if (n > 0) 0.03f else 0f))
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(if (h == selected) c.accent else c.accent.copy(alpha = 0.45f)),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.separator))
        // Repères sous les barres 0 h, 6 h, 12 h et 18 h, centrés exactement sur elles
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(18.dp).padding(top = 4.dp)) {
            // Même géométrie que les barres : 24 colonnes séparées de 2 dp
            val cell = (maxWidth - 2.dp * 23) / 24
            listOf(0, 6, 12, 18).forEach { h ->
                Text("$h h", color = c.textSecondary, fontSize = 11.sp, maxLines = 1,
                    modifier = Modifier.width(40.dp).offset(x = (cell + 2.dp) * h + cell / 2 - 20.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}
