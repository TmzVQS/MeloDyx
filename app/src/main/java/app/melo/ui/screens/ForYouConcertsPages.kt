package app.melo.ui.screens

import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.material.icons.rounded.Tune
import app.melo.ui.components.rowShape
import app.melo.ui.components.Tints
import app.melo.ui.components.MenuRow
import app.melo.ui.components.MenuCard
import app.melo.ui.components.Page
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import app.melo.ui.components.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import app.melo.ui.components.IconButton
import androidx.compose.material3.MaterialTheme
import app.melo.ui.components.OutlinedTextField
import app.melo.ui.components.Switch
import androidx.compose.material3.Text
import app.melo.ui.components.TextButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import app.melo.data.Concert
import app.melo.data.Concerts
import app.melo.data.LbPlaylist
import app.melo.data.Place
import app.melo.data.Prefs
import app.melo.formatConcertDate
import app.melo.ui.AppViewModel
import app.melo.ui.ForYouContent
import app.melo.ui.Remote
import app.melo.ui.Route
import app.melo.ui.components.EmptyState
import app.melo.ui.components.PillButton
import app.melo.ui.components.RemoteArtwork
import app.melo.ui.components.SectionTitle
import app.melo.ui.theme.Melo
import kotlinx.coroutines.delay

// ==================================================================== Pour toi (ListenBrainz)

/** « Weekly Jams for x, week of … » → « Weekly Jams ». */
internal fun lbName(p: LbPlaylist): String = p.title.substringBefore(" for ").trim().ifBlank { p.title }

@Composable
internal fun lbSubtitle(p: LbPlaylist): String = stringResource(
    when (app.melo.data.ListenBrainz.family(p.kind)) {
        "weekly-jams" -> R.string.lb_kind_weekly_jams
        "weekly-exploration" -> R.string.lb_kind_weekly_exploration
        "daily-jams" -> R.string.lb_kind_daily_jams
        "top-discoveries" -> R.string.lb_kind_top_discoveries
        "top-missed-recordings" -> R.string.lb_kind_top_missed
        else -> R.string.lb_kind_other
    }
)

/** Carrousel « Pour toi » de l'accueil. */
fun LazyListScope.forYouSection(vm: AppViewModel, lists: List<LbPlaylist>) {
    if (lists.isEmpty()) return
    item {
        val c = Melo.colors
        SectionTitle(stringResource(R.string.home_for_you))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(lists, key = { it.id }) { p ->
                Column(Modifier.width(150.dp).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).clickable { vm.open(Route.ForYouPlaylist(p.id, lbName(p))) }) {
                    Box(Modifier.size(150.dp).clip(RoundedCornerShape(16.dp))) {
                        RemoteArtwork(p.coverUrl, 150.dp, corner = 16.dp)
                        // Nom lisible sur n'importe quelle pochette
                        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)))))
                        Text(lbName(p), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(lbSubtitle(p), fontSize = 13.sp, color = c.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Playlist ListenBrainz : ses titres retrouvés sur YouTube Music, à écouter, enregistrer ou télécharger. */
@Composable
fun ForYouPage(vm: AppViewModel, route: Route.ForYouPlaylist, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    val index by vm.downloaded.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val saved by vm.savedSources.collectAsStateWithLifecycle()
    val items = remember(dl) { dl.associateBy { it.track.id } }
    var content by remember(route) { mutableStateOf<Remote<ForYouContent>>(Remote.Loading) }
    var done by remember(route) { mutableIntStateOf(0) }
    var total by remember(route) { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(route, reload) {
        content = Remote.Loading
        content = vm.forYouContent(route) { d, t -> done = d; total = t }
    }

    Page((content as? Remote.Ready)?.value?.title.orEmpty(), bottomPadding, onBack, bigTitle = false) {
        when (val r = content) {
            Remote.Loading -> item {
                Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = c.accent)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        if (total > 0) stringResource(R.string.lb_matching, done, total) else stringResource(R.string.loading),
                        color = c.textSecondary, fontSize = 14.sp, textAlign = TextAlign.Center,
                    )
                }
            }
            is Remote.Failed -> item {
                EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.lb_error_title), r.message) {
                    PillButton(stringResource(R.string.retry), null, { reload++ })
                }
            }
            is Remote.Ready -> {
                val pl = r.value
                val tracks = pl.tracks
                val missing = tracks.filterNot { index.contains(it) }
                val inLibrary = app.melo.data.LocalPlaylist.LB_SOURCE_PREFIX + route.id in saved
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        RemoteArtwork(pl.coverUrl, 230.dp, corner = 22.dp, modifier = Modifier.shadow(20.dp, RoundedCornerShape(22.dp)))
                        Spacer(Modifier.height(16.dp))
                        Text(pl.title, style = MaterialTheme.typography.headlineSmall, color = c.text, textAlign = TextAlign.Center)
                        Text(stringResource(R.string.lb_by), color = c.textSecondary, fontSize = 15.sp)
                        Text(
                            res.getQuantityString(R.plurals.n_titles, tracks.size, tracks.size) +
                                (if (pl.notFound > 0) " · " + res.getQuantityString(R.plurals.lb_not_found, pl.notFound, pl.notFound) else ""),
                            color = c.textSecondary, fontSize = 13.sp, textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(stringResource(R.string.listen), Icons.Rounded.PlayArrow, { vm.playPreferLocal(tracks, 0) },
                            Modifier.weight(1f), enabled = tracks.isNotEmpty())
                        PillButton(stringResource(R.string.shuffle), Icons.Rounded.Shuffle,
                            { if (tracks.isNotEmpty()) vm.playPreferLocal(tracks, tracks.indices.random(), shuffle = true) },
                            Modifier.weight(1f), enabled = tracks.isNotEmpty())
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(stringResource(if (inLibrary) R.string.in_library else R.string.save_to_library),
                            if (inLibrary) Icons.Rounded.Check else Icons.Rounded.LibraryAdd,
                            { vm.saveForYou(route, pl, download = false) }, Modifier.weight(1f), enabled = !inLibrary && tracks.isNotEmpty())
                        PillButton(
                            if (missing.isEmpty()) stringResource(R.string.all_on_phone)
                            else res.getQuantityString(R.plurals.download_missing, missing.size, missing.size),
                            Icons.Rounded.Download, { vm.saveForYou(route, pl, download = true) },
                            Modifier.weight(1f), filled = true, enabled = missing.isNotEmpty(),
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

// ==================================================================== Concerts

/** Carrousel de l'accueil : prochaines dates de tes artistes près de chez toi (ou dans ton pays). */
fun LazyListScope.concertsSection(vm: AppViewModel, concerts: List<Concert>) {
    if (concerts.isEmpty()) return
    item {
        val c = Melo.colors
        val context = LocalContext.current
        SectionTitle(stringResource(R.string.home_concerts), action = stringResource(R.string.see_all)) { vm.open(Route.Concerts) }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(concerts.take(15), key = { it.id }) { k ->
                Column(Modifier.width(220.dp).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).clickable { openUrl(context, k.url) }) {
                    RemoteArtwork(k.imageUrl, 124.dp, corner = 16.dp, modifier = Modifier.width(220.dp).height(124.dp))
                    Spacer(Modifier.height(6.dp))
                    Text(k.myArtist ?: k.artists.firstOrNull() ?: k.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatConcertDate(k.date) + " · " + k.city, fontSize = 13.sp, color = c.textSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Accès à la page Concerts depuis l'accueil (avant toute configuration). */
@Composable
internal fun ConcertsEntryCard(vm: AppViewModel, configured: Boolean) {
    MenuCard(Modifier.padding(top = 20.dp)) {
        MenuRow(Icons.Rounded.Event, Tints.orange, stringResource(R.string.concerts_title), stringResource(if (configured) R.string.concerts_card_sub else R.string.concerts_card_setup)) { vm.open(Route.Concerts) }
    }
}

@Composable
fun ConcertsPage(vm: AppViewModel, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val res = context.resources
    val key by vm.prefs.ticketmasterKey.collectAsStateWithLifecycle()
    val place by vm.prefs.concertPlace.collectAsStateWithLifecycle()
    val radius by vm.prefs.concertRadiusKm.collectAsStateWithLifecycle()
    val state by vm.concerts.collectAsStateWithLifecycle()
    // 0 : tes artistes ; 1 : tout ce qui passe près de chez toi
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var everywhere by rememberSaveable { mutableStateOf(false) }
    var setup by remember { mutableStateOf(false) }
    if (setup) ConcertSetupDialog(vm) { setup = false }
    LaunchedEffect(key, place, radius) { if (key.isNotBlank()) vm.refreshConcerts() }

    Page(stringResource(R.string.concerts_title), bottomPadding, onBack, actions = {
        IconButton(onClick = { setup = true }) { Icon(Icons.Rounded.Tune, stringResource(R.string.concerts_settings)) }
    }) {
        if (key.isBlank()) {
            item {
                EmptyState(Icons.Rounded.Event, stringResource(R.string.concerts_setup_title), stringResource(R.string.concerts_setup_body)) {
                    PillButton(stringResource(R.string.concerts_setup_action), null, { setup = true }, filled = true)
                }
            }
            return@Page
        }
        item {
            Text(
                if (place.isSet) stringResource(R.string.concerts_around, place.name, radius) else stringResource(R.string.concerts_no_city),
                color = if (place.isSet) c.textSecondary else c.accent, fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).clickable { setup = true },
            )
            Segmented(
                listOf(stringResource(R.string.concerts_mine), stringResource(R.string.concerts_nearby)), mode,
                Modifier.padding(vertical = 10.dp),
            ) { mode = it }
            if (mode == 0) {
                Segmented(
                    listOf(stringResource(if (place.isSet) R.string.concerts_filter_near else R.string.concerts_filter_country),
                        stringResource(R.string.concerts_filter_all)),
                    if (everywhere) 1 else 0, Modifier.padding(bottom = 6.dp),
                ) { everywhere = it == 1 }
            }
        }
        state.error?.let { err ->
            item {
                val msg = when (err) {
                    "TM_KEY" -> stringResource(R.string.concerts_err_key)
                    "NETWORK" -> stringResource(R.string.err_network)
                    else -> err
                }
                Text(msg, color = c.accent, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }
        }
        val list = when {
            mode == 1 -> state.nearby
            everywhere -> state.mine
            else -> state.mine.filter(vm::isConcertNearby)
        }
        if (mode == 1 && !place.isSet) {
            item {
                EmptyState(Icons.Rounded.Event, stringResource(R.string.concerts_need_city_title), stringResource(R.string.concerts_need_city_body)) {
                    PillButton(stringResource(R.string.concerts_choose_city), null, { setup = true }, filled = true)
                }
            }
        } else if (list.isEmpty()) {
            item {
                if (state.loading) {
                    Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = c.accent)
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.concerts_loading), color = c.textSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
                    }
                } else if (state.error == null) {
                    Text(
                        stringResource(if (mode == 1) R.string.concerts_none_nearby else R.string.concerts_none_mine),
                        color = c.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp),
                    )
                }
            }
        } else {
            // Regroupés par mois
            val byMonth = list.groupBy { it.date.take(7) }
            byMonth.forEach { (month, concerts) ->
                item(key = "m-$mode-$month") { SectionTitle(monthTitle(month)) }
                itemsIndexed(concerts, key = { _, it -> "c-$mode-" + it.id }) { i, k ->
                    ConcertRow(k, i == 0, i == concerts.lastIndex, onOpen = { openUrl(context, k.url) },
                        onArtist = (k.myArtist ?: k.artists.firstOrNull())?.let { a -> { vm.open(Route.Artist(a)) } })
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.concerts_source) + if (state.updatedAt > 0) " · " + stringResource(R.string.concerts_updated,
                        android.text.format.DateUtils.getRelativeTimeSpanString(state.updatedAt, System.currentTimeMillis(),
                            android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()) else "",
                    color = c.textSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f),
                )
                if (state.loading) CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
                else IconButton(onClick = { vm.refreshConcerts(force = true) }) {
                    Icon(Icons.Rounded.Refresh, stringResource(R.string.concerts_refresh), tint = c.accent)
                }
            }
        }
    }
}

@Composable
private fun ConcertRow(k: Concert, first: Boolean, last: Boolean, onOpen: () -> Unit, onArtist: (() -> Unit)?) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(rowShape(first, last)).background(c.surface).clickable(onClick = onOpen)
        .drawBehind { if (!first) drawLine(c.separator, Offset(90.dp.toPx(), 0f), Offset(size.width, 0f), 1f) }.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RemoteArtwork(k.imageUrl, 64.dp, corner = 12.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val headline = k.myArtist ?: k.artists.firstOrNull() ?: k.name
            Text(headline, color = if (k.myArtist != null) c.accent else c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (k.name.isNotBlank() && !k.name.equals(headline, ignoreCase = true)) {
                Text(k.name, color = c.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(formatConcertDate(k.date) + (if (k.time.isNotBlank()) " · " + k.time else ""), color = c.textSecondary, fontSize = 13.sp, maxLines = 1)
            val where = listOf(k.venue, k.city).filter { it.isNotBlank() }.joinToString(", ") +
                (k.distanceKm?.let { " · " + res.getString(R.string.concerts_km, it) } ?: "")
            Text(where, color = c.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            statusLabel(k.status)?.let { Text(stringResource(it), color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
        }
        if (onArtist != null) IconButton(onClick = onArtist) { Icon(Icons.Rounded.Person, stringResource(R.string.concerts_open_artist), tint = c.iconMuted) }
    }
}

private fun statusLabel(status: String): Int? = when (status) {
    "postponed" -> R.string.concerts_status_postponed
    "rescheduled" -> R.string.concerts_status_rescheduled
    "offsale" -> R.string.concerts_status_offsale
    else -> null
}

/** « 2027-03 » → « Mars 2027 ». */
private fun monthTitle(ym: String): String = runCatching {
    val d = java.time.YearMonth.parse(ym)
    d.format(java.time.format.DateTimeFormatter.ofPattern("LLLL yyyy", java.util.Locale.getDefault()))
        .replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }
}.getOrDefault(ym)

private fun openUrl(context: android.content.Context, url: String) {
    if (url.isBlank()) return
    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
}

@Composable
private fun Segmented(labels: List<String>, selected: Int, modifier: Modifier = Modifier, side: Dp = 16.dp, onSelect: (Int) -> Unit) =
    app.melo.ui.components.Segmented(labels.mapIndexed { i, l -> i to l }, selected, onSelect, modifier, side)

/** Réglages des concerts : clé Ticketmaster, ville, rayon, notifications. */
@Composable
internal fun ConcertSetupDialog(vm: AppViewModel, onDone: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val savedKey by vm.prefs.ticketmasterKey.collectAsStateWithLifecycle()
    val savedPlace by vm.prefs.concertPlace.collectAsStateWithLifecycle()
    val savedRadius by vm.prefs.concertRadiusKm.collectAsStateWithLifecycle()
    val notify by vm.prefs.concertNotify.collectAsStateWithLifecycle()
    var key by remember { mutableStateOf(savedKey) }
    var place by remember { mutableStateOf(savedPlace) }
    var radius by remember { mutableIntStateOf(savedRadius) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        results = emptyList(); searchError = false
        if (query.trim().length < 2) return@LaunchedEffect
        delay(400) // on attend la fin de la frappe
        searching = true
        val r = runCatching { Concerts.searchPlaces(query) }
        searching = false
        results = r.getOrDefault(emptyList())
        searchError = r.isFailure
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.concerts_settings_title)) },
        text = {
            Column {
                Text(stringResource(R.string.concerts_key_help), fontSize = 13.sp, color = c.textSecondary)
                Text("developer.ticketmaster.com", fontSize = 13.sp, color = c.accent,
                    modifier = Modifier.clickable { openUrl(context, "https://developer-acct.ticketmaster.com/user/register") }.padding(vertical = 4.dp))
                OutlinedTextField(key, { key = it }, singleLine = true, label = { Text(stringResource(R.string.concerts_key)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp))

                Text(stringResource(R.string.concerts_city), fontSize = 15.sp, color = c.text, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 16.dp))
                Text(if (place.isSet) place.name else stringResource(R.string.concerts_city_none), fontSize = 14.sp,
                    color = if (place.isSet) c.accent else c.textSecondary)
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(stringResource(R.string.concerts_city_search)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                if (searching) Text(stringResource(R.string.loading), fontSize = 13.sp, color = c.textSecondary, modifier = Modifier.padding(top = 4.dp))
                if (searchError) Text(stringResource(R.string.err_network), fontSize = 13.sp, color = c.accent, modifier = Modifier.padding(top = 4.dp))
                results.forEach { p ->
                    Column(Modifier.fillMaxWidth().clickable {
                        place = Prefs.ConcertPlace(p.name, p.lat, p.lon, p.countryCode)
                        query = ""
                    }.padding(vertical = 8.dp)) {
                        Text(p.name, fontSize = 15.sp, color = c.text)
                        Text(listOf(p.region, p.country).filter { it.isNotBlank() }.joinToString(", "), fontSize = 12.sp, color = c.textSecondary)
                    }
                }
                if (place.isSet) {
                    Text(stringResource(R.string.concerts_city_clear), fontSize = 13.sp, color = c.accent,
                        modifier = Modifier.clickable { place = Prefs.ConcertPlace("", 0.0, 0.0, "") }.padding(vertical = 6.dp))
                }

                Text(stringResource(R.string.concerts_radius), fontSize = 15.sp, color = c.text, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                Segmented(RADII.map { "$it km" }, RADII.indexOf(radius).coerceAtLeast(0), side = 0.dp) { radius = RADII[it] }

                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.concerts_notify), fontSize = 15.sp, color = c.text)
                        Text(stringResource(R.string.concerts_notify_sub), fontSize = 12.sp, color = c.textSecondary)
                    }
                    Switch(notify, vm.prefs::setConcertNotify)
                }
                Text(stringResource(R.string.concerts_privacy), fontSize = 12.sp, color = c.textSecondary, modifier = Modifier.padding(top = 10.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.prefs.setTicketmasterKey(key)
                vm.prefs.setConcertPlace(place)
                vm.prefs.setConcertRadiusKm(radius)
                onDone()
            }) { Text(stringResource(R.string.save)) }
        },
    )
}

/** Rayons proposés (km). */
private val RADII = listOf(25, 50, 100, 200)
