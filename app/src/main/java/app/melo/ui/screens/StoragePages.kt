package app.melo.ui.screens

import android.text.format.Formatter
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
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
import app.melo.data.LocalTrack
import app.melo.data.formatDuration
import app.melo.ui.AppViewModel
import app.melo.ui.components.LocalArtwork
import app.melo.ui.theme.Melo

@Composable
private fun PageHeader(title: String, subtitle: String?, onBack: () -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
    }
    Text(title, style = androidx.compose.material3.MaterialTheme.typography.displaySmall, color = c.text,
        modifier = Modifier.padding(horizontal = 20.dp))
    if (subtitle != null) Text(subtitle, color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

/** Ligne cochable d'un fichier : pochette, titre, format, débit, taille. */
@Composable
private fun FileRow(t: LocalTrack, checked: Boolean, badge: String?, onToggle: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
            tint = if (checked) c.accent else c.iconMuted)
        Spacer(Modifier.width(12.dp))
        LocalArtwork(t.uri, 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, color = c.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(t.artist.ifBlank { null }, t.formatLabel, t.bitrateKbps.takeIf { it > 0 }?.let { "$it kbit/s" },
                    formatDuration(t.durationMs / 1000), Formatter.formatShortFileSize(context, t.sizeBytes)).joinToString(" · "),
                color = c.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (badge != null) Text(badge, color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Bouton principal en bas de liste. */
@Composable
private fun BigAction(text: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Melo.colors
    Box(
        Modifier.padding(horizontal = 20.dp, vertical = 14.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp))
            .background(if (enabled) c.accent else c.surface).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) c.onAccent else c.textSecondary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

/** Doublons : pour chaque titre en plusieurs exemplaires, on garde le meilleur fichier. */
@Composable
fun DuplicatesPage(vm: AppViewModel, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val library by vm.library.tracks.collectAsStateWithLifecycle()
    var groups by remember { mutableStateOf<List<AppViewModel.DuplicateGroup>?>(null) }
    // À effacer : identifiants cochés (par défaut, tout sauf le fichier gardé)
    var toDelete by remember { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(library) {
        val g = vm.findDuplicates()
        toDelete = if (groups == null) {
            // Première analyse : tout est coché sauf le fichier proposé à garder
            g.flatMap { gr -> gr.tracks.filter { it.id != gr.keep.id }.map { it.id } }.toSet()
        } else {
            // Bibliothèque changée : on garde les choix faits, pour les fichiers encore là
            val ids = library.mapTo(HashSet()) { it.id }
            toDelete.filterTo(HashSet()) { it in ids }
        }
        groups = g
    }
    val deleter = rememberTrackDeleter(vm)
    val list = groups
    val selected = list.orEmpty().flatMap { it.tracks }.filter { it.id in toDelete }
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            PageHeader(stringResource(R.string.dupes_title), list?.let {
                if (it.isEmpty()) stringResource(R.string.dupes_none)
                else context.resources.getQuantityString(R.plurals.dupes_summary, it.size, it.size)
            }, onBack)
        }
        if (list == null) {
            item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.accent) } }
            return@LazyColumn
        }
        list.forEach { g ->
            item(key = "g-" + g.keep.id) {
                Text(g.keep.title + " — " + g.keep.artist, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp))
            }
            items(g.tracks, key = { "t-" + it.id }) { t ->
                FileRow(t, t.id in toDelete, if (t.id == g.keep.id) stringResource(R.string.dupes_best) else null) {
                    // On ne peut pas tout effacer d'un groupe : il reste toujours au moins un fichier
                    val next = if (t.id in toDelete) toDelete - t.id else toDelete + t.id
                    if (g.tracks.any { it.id !in next }) toDelete = next
                }
            }
        }
        if (list.isNotEmpty()) item {
            val bytes = selected.sumOf { it.sizeBytes }
            BigAction(context.resources.getQuantityString(R.plurals.delete_n_files, selected.size, selected.size,
                Formatter.formatShortFileSize(context, bytes)), selected.isNotEmpty()) {
                // Playlists, favoris et historique suivent le fichier gardé de chaque groupe
                list.forEach { g -> vm.relinkTo(g.tracks.first { it.id !in toDelete }, g.tracks.filter { it.id in toDelete }) }
                deleter.request(selected)
            }
        }
    }
}

/** Libérer de la place : morceaux pas écoutés depuis longtemps et dans aucune playlist. */
@Composable
fun CleanupPage(vm: AppViewModel, bottomPadding: Dp, onBack: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    val library by vm.library.tracks.collectAsStateWithLifecycle()
    var months by rememberSaveable { mutableIntStateOf(6) }
    var candidates by remember { mutableStateOf<List<LocalTrack>?>(null) }
    var unchecked by remember { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(library, months) { candidates = vm.cleanupCandidates(months) }
    val deleter = rememberTrackDeleter(vm)
    val list = candidates
    val selected = list.orEmpty().filter { it.id !in unchecked }
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            PageHeader(stringResource(R.string.cleanup_title), stringResource(R.string.cleanup_sub), onBack)
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(3, 6, 12).forEach { m ->
                    val on = m == months
                    Box(Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp)).background(if (on) c.accent else c.surface)
                        .clickable { months = m; candidates = null }, contentAlignment = Alignment.Center) {
                        Text(context.resources.getQuantityString(R.plurals.cleanup_months, m, m), color = if (on) c.onAccent else c.text, fontSize = 14.sp)
                    }
                }
            }
        }
        if (list == null) {
            item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.accent) } }
            return@LazyColumn
        }
        if (list.isEmpty()) {
            item { Text(stringResource(R.string.cleanup_none), color = c.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp)) }
            return@LazyColumn
        }
        item {
            val bytes = selected.sumOf { it.sizeBytes }
            BigAction(context.resources.getQuantityString(R.plurals.delete_n_files, selected.size, selected.size,
                Formatter.formatShortFileSize(context, bytes)), selected.isNotEmpty()) { deleter.request(selected) }
        }
        items(list, key = { it.id }) { t ->
            FileRow(t, t.id !in unchecked, null) { unchecked = if (t.id in unchecked) unchecked - t.id else unchecked + t.id }
        }
    }
}
