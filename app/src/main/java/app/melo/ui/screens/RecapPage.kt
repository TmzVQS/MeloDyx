package app.melo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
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
import androidx.compose.ui.text.style.TextAlign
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

/**
 * Statistiques d'écoute : 7 jours, ce mois-ci, cette année ou depuis toujours (calculé hors
 * du fil d'affichage). Onglet « Stats » ([onBack] null), ou page ouverte depuis les réglages.
 */
@Composable
fun RecapPage(vm: AppViewModel, bottomPadding: Dp, onBack: (() -> Unit)?, onOpenSettings: (() -> Unit)? = null) {
    val c = Melo.colors
    val context = LocalContext.current
    val res = context.resources
    var period by rememberSaveable { mutableStateOf(RecapPeriod.MONTH) }
    // L'onglet reste en mémoire : une écoute terminée entre-temps est prise en compte au retour
    val historyStats by vm.historyStats.collectAsStateWithLifecycle()
    val lbUser by vm.prefs.listenBrainzUser.collectAsStateWithLifecycle()
    val lbToken by vm.prefs.listenBrainzToken.collectAsStateWithLifecycle()
    val recap by vm.recap.collectAsStateWithLifecycle()
    val artwork by vm.artistArtwork.collectAsStateWithLifecycle()
    LaunchedEffect(period, historyStats) { vm.loadRecap(period) }
    val r = recap?.takeIf { it.period == period }
    // Noms des jours (dimanche = 1 dans DateFormatSymbols) ; lundi d'abord dans le récap
    val dayNames = remember { java.text.DateFormatSymbols.getInstance().weekdays }
    val shortDays = remember { java.text.DateFormatSymbols.getInstance().shortWeekdays }

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            if (onBack != null) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
                }
                Text(stringResource(R.string.stats_title), style = androidx.compose.material3.MaterialTheme.typography.displaySmall,
                    color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
            } else {
                app.melo.ui.components.LargeTitle(stringResource(R.string.stats_title)) {
                    if (onOpenSettings != null) app.melo.ui.components.AvatarButton(onOpenSettings, stringResource(R.string.cd_settings))
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(RecapPeriod.WEEK to R.string.stats_week, RecapPeriod.MONTH to R.string.stats_month,
                    RecapPeriod.YEAR to R.string.stats_year, RecapPeriod.ALL to R.string.stats_all)
                    .forEach { (p, label) ->
                        val on = p == period
                        Box(
                            Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (on) c.accent else c.surface).clickable { period = p },
                            contentAlignment = Alignment.Center,
                        ) { Text(stringResource(label), color = if (on) c.onAccent else c.text, fontSize = 13.sp, maxLines = 1) }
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
        r.previousMinutes?.takeIf { it > 0 }?.let { prev ->
            item {
                val pct = ((r.minutes - prev) * 100 / prev).toInt()
                val label = stringResource(when (period) {
                    RecapPeriod.WEEK -> R.string.stats_vs_week
                    RecapPeriod.YEAR -> R.string.stats_vs_year
                    else -> R.string.stats_vs_month
                })
                Text(
                    if (pct >= 0) stringResource(R.string.stats_more, pct, label) else stringResource(R.string.stats_less, -pct, label),
                    color = if (pct >= 0) c.accent else c.textSecondary, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
        if (r.dailyMinutes.any { it > 0 }) {
            item {
                SectionTitle(stringResource(R.string.stats_daily))
                BarChart(r.dailyMinutes, r.dailyLabels, labelEvery = if (r.dailyMinutes.size > 7) 5 else 1) { i, m ->
                    val day = if (period == RecapPeriod.MONTH) res.getString(R.string.stats_day_of_month, r.dailyLabels[i]) else r.dailyLabels[i]
                    day + " : " + formatMinutes(res, m.toLong())
                }
            }
        }
        if (r.estimated) item {
            Text(stringResource(R.string.recap_estimated), color = c.textSecondary, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        }

        // Faits marquants
        item {
            SectionTitle(stringResource(R.string.recap_highlights))
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                r.topArtists.firstOrNull()?.let {
                    Fact(stringResource(R.string.recap_fact_artist, it.title, res.getQuantityString(R.plurals.recap_listens, it.count, it.count)))
                }
                r.topTracks.firstOrNull()?.let {
                    Fact(stringResource(R.string.recap_fact_track, it.title, res.getQuantityString(R.plurals.recap_listens, it.count, it.count)))
                }
                r.bestDay?.let { (day, n) ->
                    val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(day))
                    Fact(stringResource(R.string.recap_fact_best_day, date, res.getQuantityString(R.plurals.recap_listens, n, n)))
                }
                if (r.weekdays.any { it > 0 }) {
                    val best = r.weekdays.indices.maxBy { r.weekdays[it] }
                    Fact(stringResource(R.string.recap_fact_weekday, dayNames[(best + 1) % 7 + 1]))
                }
                if (r.hours.any { it > 0 }) {
                    val h = r.hours.indices.maxBy { r.hours[it] }
                    Fact(stringResource(when (h) {
                        in 5..11 -> R.string.recap_moment_morning
                        in 12..17 -> R.string.recap_moment_afternoon
                        in 18..22 -> R.string.recap_moment_evening
                        else -> R.string.recap_moment_night
                    }))
                }
                if (r.longestStreak > 1) Fact(res.getQuantityString(R.plurals.recap_fact_streak, r.longestStreak, r.longestStreak))
                Fact(stringResource(R.string.recap_fact_local, r.localPercent))
                r.decades.firstOrNull()?.let { (d, _) -> Fact(stringResource(R.string.recap_fact_decade, d)) }
            }
        }

        if (r.newArtists.isNotEmpty()) {
            item {
                SectionTitle(stringResource(R.string.recap_new_artists))
                FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    r.newArtists.take(20).forEach { a ->
                        Box(Modifier.clip(RoundedCornerShape(16.dp)).background(c.surface).clickable { vm.open(app.melo.ui.Route.Artist(a)) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)) { Text(a, color = c.text, fontSize = 14.sp) }
                    }
                }
            }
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
        if (r.decades.isNotEmpty()) {
            item {
                SectionTitle(stringResource(R.string.recap_decades))
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val max = r.decades.maxOf { it.second }.coerceAtLeast(1)
                    r.decades.take(6).forEach { (d, n) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.recap_decade_label, d), color = c.text, fontSize = 14.sp, modifier = Modifier.width(64.dp))
                            Box(Modifier.weight(1f).height(14.dp)) {
                                Box(Modifier.fillMaxWidth(n.toFloat() / max).fillMaxHeight()
                                    .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)).background(c.accent))
                            }
                            Text(res.getQuantityString(R.plurals.recap_listens, n, n), color = c.textSecondary, fontSize = 12.sp,
                                modifier = Modifier.width(92.dp), textAlign = TextAlign.End)
                        }
                    }
                }
            }
        }
        if ((period == RecapPeriod.YEAR || period == RecapPeriod.ALL) && r.months.any { it > 0 }) {
            item {
                SectionTitle(stringResource(if (period == RecapPeriod.YEAR) R.string.recap_by_month else R.string.recap_last_12_months))
                BarChart(r.months, r.monthLabels, labelEvery = 2) { i, n -> r.monthLabels[i] + " : " + res.getQuantityString(R.plurals.recap_listens, n, n) }
            }
        }
        if (r.weekdays.any { it > 0 }) {
            item {
                SectionTitle(stringResource(R.string.recap_weekdays))
                val labels = (0 until 7).map { shortDays[(it + 1) % 7 + 1].trimEnd('.') }
                BarChart(r.weekdays, labels, labelEvery = 1) { i, n -> labels[i] + " : " + res.getQuantityString(R.plurals.recap_listens, n, n) }
            }
        }
        if (r.hours.any { it > 0 }) {
            item {
                SectionTitle(stringResource(R.string.recap_hours))
                BarChart(r.hours, (0 until 24).map { "$it h" }, labelEvery = 6) { i, n ->
                    res.getString(R.string.recap_hour_value, i, res.getQuantityString(R.plurals.recap_listens, n, n))
                }
            }
        }
        // Statistiques détaillées sur ListenBrainz (toutes tes écoutes, tous appareils)
        if (lbToken.isNotBlank() && lbUser.isNotBlank()) item {
            Row(
                Modifier.padding(horizontal = 20.dp, vertical = 14.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(c.surface).clickable {
                        val url = "https://listenbrainz.org/user/" + android.net.Uri.encode(lbUser) + "/stats/"
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                    }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.stats_lb_title), color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.stats_lb_sub), color = c.textSecondary, fontSize = 13.sp)
                }
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = c.iconMuted)
            }
        }
        val since = r.datedSince
        if (since != null) item {
            val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(since))
            Text(stringResource(R.string.recap_dated_since, date), color = c.textSecondary, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp))
        }
    }
}

@Composable
private fun Fact(text: String) {
    val c = Melo.colors
    Text(text, color = c.text, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(c.surface).padding(horizontal = 14.dp, vertical = 10.dp))
}

@Composable
private fun StatTiles(r: Recap) {
    val c = Melo.colors
    val res = LocalContext.current.resources
    val h = r.minutes / 60
    val tiles = buildList {
        add(r.listens.toString() to res.getQuantityString(R.plurals.recap_listens_unit, r.listens))
        add(if (h >= 10) h.toString() to res.getQuantityString(R.plurals.recap_hours_unit, h.toInt())
            else r.minutes.toString() to res.getQuantityString(R.plurals.recap_minutes_unit, r.minutes.toInt()))
        if (r.activeDays > 0) add(r.activeDays.toString() to res.getQuantityString(R.plurals.recap_days, r.activeDays))
        // Moyenne par jour d'écoute (dates exactes seulement)
        if (r.activeDays > 0 && r.minutes > 0) add(formatMinutes(res, r.minutes / r.activeDays) to res.getString(R.string.stats_avg_day))
        add(r.uniqueTracks.toString() to res.getQuantityString(R.plurals.recap_unique_tracks, r.uniqueTracks))
        add(r.uniqueArtists.toString() to res.getQuantityString(R.plurals.recap_unique_artists, r.uniqueArtists))
        if (r.longestStreak > 1) add(r.longestStreak.toString() to res.getString(R.string.recap_streak_unit))
    }
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (value, label) ->
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(c.surface).padding(12.dp)) {
                        Text(value, color = c.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(label, color = c.textSecondary, fontSize = 12.sp, maxLines = 2)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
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
        Text("$rank", color = c.textSecondary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(28.dp))
        Box(Modifier.size(48.dp)) { artwork() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = c.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) {
                Text(item.subtitle, color = c.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(res.getQuantityString(R.plurals.recap_listens, item.count, item.count), color = c.textSecondary, fontSize = 13.sp)
            if (item.minutes > 0) Text(formatMinutes(res, item.minutes), color = c.textSecondary, fontSize = 12.sp)
        }
    }
}

/** « 45 min », « 3 h 05 ». */
internal fun formatMinutes(res: android.content.res.Resources, minutes: Long): String =
    if (minutes < 60) res.getString(R.string.stats_minutes_short, minutes)
    else res.getString(R.string.stats_hours_short, minutes / 60, "%02d".format(minutes % 60))

/**
 * Une seule série : barres fines arrondies posées sur la ligne de base, colonnes séparées de 2 dp.
 * Toucher une barre affiche sa valeur au-dessus (pas de nombre sur chaque barre).
 */
@Composable
private fun BarChart(values: List<Int>, labels: List<String>, labelEvery: Int, valueText: (Int, Int) -> String) {
    val c = Melo.colors
    val max = values.maxOrNull()?.coerceAtLeast(1) ?: 1
    var selected by remember(values) { mutableIntStateOf(values.indices.maxBy { values[it] }) }
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text(valueText(selected, values[selected]), color = c.text, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
        Row(Modifier.fillMaxWidth().height(110.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            values.forEachIndexed { i, n ->
                // Zone touchable sur toute la hauteur, plus grande que la barre
                Box(Modifier.weight(1f).fillMaxHeight().clickable { selected = i }, contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight((n.toFloat() / max).coerceAtLeast(if (n > 0) 0.03f else 0f))
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(if (i == selected) c.accent else c.accent.copy(alpha = 0.45f)),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.separator))
        // Repères centrés exactement sous leur barre (même géométrie que les colonnes)
        BoxWithConstraints(Modifier.fillMaxWidth().height(18.dp).padding(top = 4.dp)) {
            val n = values.size
            val cell = (maxWidth - 2.dp * (n - 1)) / n
            values.indices.filter { it % labelEvery == 0 }.forEach { i ->
                Text(labels[i], color = c.textSecondary, fontSize = 10.sp, maxLines = 1,
                    modifier = Modifier.width(40.dp).offset(x = (cell + 2.dp) * i + cell / 2 - 20.dp), textAlign = TextAlign.Center)
            }
        }
    }
}
