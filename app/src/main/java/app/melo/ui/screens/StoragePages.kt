package app.melo.ui.screens

import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import app.melo.ui.components.rowShape
import app.melo.ui.components.SelectionMark
import app.melo.ui.components.Segmented
import app.melo.ui.components.PillButton
import app.melo.ui.components.Page
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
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
private fun PageHint(text: String) = Text(text, color = Melo.colors.textSecondary, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp))

/** Ligne cochable d'un fichier : pochette, titre, format, débit, taille. */
@Composable
private fun FileRow(t: LocalTrack, checked: Boolean, badge: String?, first: Boolean, last: Boolean, onToggle: () -> Unit) {
    val c = Melo.colors
    val context = LocalContext.current
    Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(rowShape(first, last)).background(c.surface).toggleable(checked, role = Role.Checkbox) { onToggle() }
        .drawBehind { if (!first) drawLine(c.separator, Offset(108.dp.toPx(), 0f), Offset(size.width, 0f), 1f) }.padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SelectionMark(checked)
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
private fun BigAction(text: String, enabled: Boolean, onClick: () -> Unit) =
    PillButton(text, null, onClick, Modifier.padding(horizontal = 16.dp, vertical = 14.dp).fillMaxWidth(), filled = true, enabled = enabled)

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
    Page(stringResource(R.string.dupes_title), bottomPadding, onBack) {
        list?.let {
            item { PageHint(if (it.isEmpty()) stringResource(R.string.dupes_none) else context.resources.getQuantityString(R.plurals.dupes_summary, it.size, it.size)) }
        }
        if (list == null) {
            item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.accent) } }
            return@Page
        }
        list.forEach { g ->
            item(key = "g-" + g.keep.id) {
                Text(g.keep.title + " — " + g.keep.artist, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp))
            }
            itemsIndexed(g.tracks, key = { _, it -> "t-" + it.id }) { i, t ->
                FileRow(t, t.id in toDelete, if (t.id == g.keep.id) stringResource(R.string.dupes_best) else null, i == 0, i == g.tracks.lastIndex) {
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
    Page(stringResource(R.string.cleanup_title), bottomPadding, onBack) {
        item {
            PageHint(stringResource(R.string.cleanup_sub))
            Segmented(listOf(3, 6, 12).map { it to context.resources.getQuantityString(R.plurals.cleanup_months, it, it) }, months, { if (it != months) { months = it; candidates = null } }, Modifier.padding(top = 6.dp))
        }
        if (list == null) {
            item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.accent) } }
            return@Page
        }
        if (list.isEmpty()) {
            item { Text(stringResource(R.string.cleanup_none), color = c.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(20.dp)) }
            return@Page
        }
        item {
            val bytes = selected.sumOf { it.sizeBytes }
            BigAction(context.resources.getQuantityString(R.plurals.delete_n_files, selected.size, selected.size,
                Formatter.formatShortFileSize(context, bytes)), selected.isNotEmpty()) { deleter.request(selected) }
        }
        itemsIndexed(list, key = { _, it -> it.id }) { i, t ->
            FileRow(t, t.id !in unchecked, null, i == 0, i == list.lastIndex) { unchecked = if (t.id in unchecked) unchecked - t.id else unchecked + t.id }
        }
    }
}
