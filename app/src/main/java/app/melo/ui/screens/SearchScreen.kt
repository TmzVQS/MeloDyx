package app.melo.ui.screens

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import app.melo.ui.components.IconButton
import app.melo.ui.components.rowShape
import app.melo.ui.components.Tints
import app.melo.ui.components.IconBadge
import app.melo.ui.components.Card
import app.melo.ui.components.Page
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.SearchMode
import app.melo.ui.AppViewModel
import app.melo.ui.ListState
import app.melo.ui.components.EmptyState
import app.melo.ui.components.PillButton
import app.melo.ui.components.SearchField
import app.melo.ui.components.Segmented
import app.melo.ui.theme.Melo

@Composable
fun SearchScreen(vm: AppViewModel, bottomPadding: androidx.compose.ui.unit.Dp) {
    val c = Melo.colors
    val query by vm.query.collectAsStateWithLifecycle()
    val mode by vm.prefs.searchMode.collectAsStateWithLifecycle()
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    val state by vm.search.collectAsStateWithLifecycle()
    val index by vm.downloaded.collectAsStateWithLifecycle()
    val dl by vm.downloads.items.collectAsStateWithLifecycle()
    val now by vm.player.now.collectAsStateWithLifecycle()
    val saved by vm.savedSources.collectAsStateWithLifecycle()
    val items = remember(dl) { dl.associateBy { it.track.id } }
    val focus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val tiles = browseTiles()

    fun submit(q: String = query) { keyboard?.hide(); focus.clearFocus(); vm.submitSearch(q) }

    // Appli quittée : le champ perd la main, sinon Android rouvre le clavier au retour
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) { keyboard?.hide(); focus.clearFocus() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // On fait défiler les résultats : le clavier se range
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) { keyboard?.hide(); focus.clearFocus() }
    }

    // Chargement automatique de la page suivante en fin de liste
    val nearEnd by remember { derivedStateOf {
        val info = listState.layoutInfo
        info.totalItemsCount > 0 && (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 5
    } }
    LaunchedEffect(nearEnd, state) { if (nearEnd) vm.loadMoreSearch() }

    Page(stringResource(R.string.tab_search), bottomPadding, state = listState) {
        item {
            SearchField(
                value = query, onValueChange = vm::setQuery, onSubmit = { submit() }, onClear = vm::clearSearch,
                placeholder = stringResource(R.string.search_placeholder),
            )
            Spacer(Modifier.height(12.dp))
            Segmented(
                options = listOf(SearchMode.MUSIC to stringResource(R.string.mode_music), SearchMode.VIDEOS to stringResource(R.string.mode_videos)),
                selected = mode, onSelect = vm::setMode,
            )
            Spacer(Modifier.height(8.dp))
        }

        if (suggestions.isNotEmpty() && state !is ListState.Loading) {
            itemsIndexed(suggestions) { i, s ->
                Row(
                    Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(rowShape(i == 0, i == suggestions.lastIndex)).background(c.surface).clickable { submit(s) }
                        .drawBehind { if (i > 0) drawLine(c.separator, Offset(48.dp.toPx(), 0f), Offset(size.width, 0f), 1f) }
                        .padding(start = 16.dp, end = 4.dp).heightIn(min = 50.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, null, tint = c.iconMuted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(s, color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.setQuery("$s ") }) { Icon(Icons.Rounded.NorthWest, stringResource(R.string.cd_fill_query), tint = c.iconMuted, modifier = Modifier.size(18.dp)) }
                }
            }
            return@Page
        }

        when (val s = state) {
            ListState.Idle -> {
                item {
                    Card(Modifier.padding(vertical = 6.dp), padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconBadge(Icons.Rounded.Link, Tints.blue)
                            Spacer(Modifier.width(14.dp))
                            Text(stringResource(R.string.search_hint_links), color = c.textSecondary, fontSize = 13.sp, lineHeight = 17.sp)
                        }
                    }
                }
                // Parcourir : genres, humeurs, classements
                item { app.melo.ui.components.SectionTitle(stringResource(R.string.browse_title)) }
                browseGrid(tiles) { t ->
                    if (t.query == null) vm.open(app.melo.ui.Route.Trending)
                    else vm.open(app.melo.ui.Route.Browse(t.label, t.query))
                }
            }
            is ListState.Loading -> item {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    if (s.total > 0) {
                        Text(stringResource(R.string.import_matching, s.done, s.total), color = c.textSecondary)
                    } else {
                        CircularProgressIndicator(color = c.accent)
                    }
                }
            }
            is ListState.Error -> item {
                EmptyState(Icons.Rounded.CloudOff, stringResource(R.string.search_error_title), s.message) {
                    PillButton(stringResource(R.string.retry), null, { submit() })
                }
            }
            is ListState.Ready -> {
                if (s.tracks.isEmpty()) {
                    item { EmptyState(Icons.Rounded.SearchOff, stringResource(R.string.search_empty_title), stringResource(R.string.search_empty_body)) }
                } else {
                    if (s.isCollection) {
                        item {
                            CollectionActions(
                                total = s.tracks.size,
                                missing = s.tracks.count { !index.contains(it) },
                                saved = s.sourceKey in saved,
                                onPlay = { vm.play(s.tracks, 0) },
                                onDownloadMissing = { vm.saveAndDownloadMissing(s) },
                                onSave = { vm.saveCollection(s) },
                            )
                        }
                    }
                    onlineTracks(
                        s.tracks, index, items, now?.mediaId,
                        onPlay = { i ->
                            keyboard?.hide(); focus.clearFocus()
                            // Playlist ou album : on lit la suite. Simple résultat : ce titre seul,
                            // puis la lecture automatique enchaîne sur des titres du même style.
                            if (s.isCollection) vm.playPreferLocal(s.tracks, i) else vm.playPreferLocal(listOf(s.tracks[i]), 0)
                        },
                        onDownload = vm::download,
                        onCancel = { vm.downloads.cancel(it.id) },
                        vm = vm,
                    )
                    if (s.notFound.isNotEmpty()) item { MissingTracksCard(vm, s.sourceKey) }
                    if (s.loadingMore) item {
                        Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), color = c.accent, strokeWidth = 2.dp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * « 24 titres · 18 déjà sur le téléphone » + Écouter / bouton principal :
 * télécharger les manquants (et enregistrer la playlist), enregistrer la playlist,
 * ou indiquer qu'elle est déjà dans la bibliothèque.
 */
@Composable
fun CollectionActions(
    total: Int,
    missing: Int,
    saved: Boolean,
    onPlay: () -> Unit,
    onDownloadMissing: () -> Unit,
    onSave: (() -> Unit)? = null,
) {
    val c = Melo.colors
    androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            androidx.compose.ui.platform.LocalContext.current.resources.getQuantityString(R.plurals.n_titles, total, total) + " · " + stringResource(R.string.n_on_phone_already, total - missing),
            color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PillButton(stringResource(R.string.listen_no_ads), Icons.Rounded.PlayArrow, onPlay, Modifier.weight(1f))
            when {
                missing > 0 -> PillButton(androidx.compose.ui.platform.LocalContext.current.resources.getQuantityString(R.plurals.download_missing, missing, missing), Icons.Rounded.Download,
                    onDownloadMissing, Modifier.weight(1f), filled = true)
                !saved && onSave != null -> PillButton(stringResource(R.string.save_playlist), Icons.Rounded.LibraryAdd,
                    onSave, Modifier.weight(1f), filled = true)
                else -> PillButton(stringResource(R.string.in_library), Icons.Rounded.Check, {}, Modifier.weight(1f),
                    filled = true, enabled = false)
            }
        }
    }
}

@Composable
fun NotFoundNote(titles: List<String>) {
    val c = Melo.colors
    androidx.compose.foundation.layout.Column(
        Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface).padding(14.dp)
    ) {
        Text(androidx.compose.ui.platform.LocalContext.current.resources.getQuantityString(R.plurals.missing_card_title, titles.size, titles.size), color = c.text, fontSize = 15.sp)
        Spacer(Modifier.height(6.dp))
        titles.take(30).forEach { Text("• $it", color = c.textSecondary, fontSize = 13.sp) }
    }
}
