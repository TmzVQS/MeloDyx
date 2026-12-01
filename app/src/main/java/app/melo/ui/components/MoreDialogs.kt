package app.melo.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.R
import app.melo.data.AudioFormat
import app.melo.data.LocalTrack
import app.melo.data.SmartRules
import app.melo.data.SmartSort
import app.melo.data.TrackEdit
import app.melo.data.label
import app.melo.ui.AppViewModel
import app.melo.ui.theme.Melo

/** Création ou modification d'une playlist intelligente (plein écran). */
@Composable
fun SmartPlaylistDialog(
    initialName: String,
    initial: SmartRules,
    onDismiss: () -> Unit,
    onConfirm: (name: String, rules: SmartRules) -> Unit,
) {
    val c = Melo.colors
    var name by remember { mutableStateOf(initialName) }
    var artist by remember { mutableStateOf(initial.artist) }
    var album by remember { mutableStateOf(initial.album) }
    var title by remember { mutableStateOf(initial.title) }
    var fav by remember { mutableStateOf(initial.favoritesOnly) }
    var minPlays by remember { mutableStateOf(numberText(initial.minPlays)) }
    var added by remember { mutableStateOf(numberText(initial.addedWithinDays)) }
    var notPlayed by remember { mutableStateOf(numberText(initial.notPlayedForDays)) }
    var yearFrom by remember { mutableStateOf(numberText(initial.yearFrom)) }
    var yearTo by remember { mutableStateOf(numberText(initial.yearTo)) }
    var format by remember { mutableStateOf(initial.format) }
    var sort by remember { mutableStateOf(initial.sort) }
    var limit by remember { mutableStateOf(numberText(initial.limit)) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = c.accent) }
                Text(stringResource(R.string.smart_title), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(enabled = name.isNotBlank(), onClick = {
                    onConfirm(name.trim(), SmartRules(
                        artist = artist.trim(), album = album.trim(), title = title.trim(), favoritesOnly = fav,
                        minPlays = num(minPlays), addedWithinDays = num(added), notPlayedForDays = num(notPlayed),
                        yearFrom = num(yearFrom), yearTo = num(yearTo), format = format, sort = sort, limit = num(limit),
                    ))
                }) { Text(stringResource(R.string.save), color = c.accent, fontWeight = FontWeight.Bold) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.playlist_name)) },
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.smart_hint), color = c.textSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Field(artist, { artist = it }, R.string.smart_artist)
                Field(album, { album = it }, R.string.smart_album)
                Field(title, { title = it }, R.string.smart_title_contains)
                Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.smart_favorites), color = c.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(fav, { fav = it }, colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
                Field(minPlays, { minPlays = digits(it) }, R.string.smart_min_plays, number = true)
                Field(added, { added = digits(it) }, R.string.smart_added_days, number = true)
                Field(notPlayed, { notPlayed = digits(it) }, R.string.smart_not_played, number = true)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { Field(yearFrom, { yearFrom = digits(it).take(4) }, R.string.smart_year_from, number = true) }
                    Box(Modifier.weight(1f)) { Field(yearTo, { yearTo = digits(it).take(4) }, R.string.smart_year_to, number = true) }
                }
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.smart_format), color = c.textSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Segmented(
                    options = listOf<Pair<AudioFormat?, String>>(null to stringResource(R.string.smart_format_any)) +
                        AudioFormat.entries.map { it to it.label },
                    selected = format, onSelect = { format = it },
                )
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.smart_sort), color = c.textSecondary, fontSize = 13.sp)
                SmartSort.entries.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { sort = s }.height(46.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(sortLabel(s)), color = c.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        if (s == sort) Icon(Icons.Rounded.Check, null, tint = c.accent)
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = c.separator)
                }
                Field(limit, { limit = digits(it).take(5) }, R.string.smart_limit, number = true)
                Spacer(Modifier.height(30.dp))
            }
        }
    }
}

fun sortLabel(s: SmartSort) = when (s) {
    SmartSort.ADDED -> R.string.sort_date
    SmartSort.MOST_PLAYED -> R.string.sort_most_played
    SmartSort.RECENTLY_PLAYED -> R.string.sort_recently_played
    SmartSort.TITLE -> R.string.sort_title
    SmartSort.ARTIST -> R.string.sort_artist
    SmartSort.YEAR -> R.string.sort_year
}

private fun numberText(n: Int) = if (n > 0) n.toString() else ""
private fun num(s: String) = s.toIntOrNull()?.coerceAtLeast(0) ?: 0
private fun digits(s: String) = s.filter { it.isDigit() }.take(6)

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: Int, number: Boolean = false) {
    OutlinedTextField(
        value, onChange, singleLine = true, label = { Text(stringResource(label)) },
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    )
}

/** Choix du dossier d'une playlist (ou création d'un dossier). */
@Composable
fun FolderPickerDialog(folders: List<String>, current: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val c = Melo.colors
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        NameDialog(stringResource(R.string.new_folder).removeSuffix("…"), "", R.string.folder_name, onDismiss = { creating = false }) { onPick(it) }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.move_to_folder).removeSuffix("…")) },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                item { FolderRow(Icons.Rounded.CreateNewFolder, stringResource(R.string.new_folder), c.accent, false) { creating = true } }
                item { FolderRow(Icons.Rounded.FolderOff, stringResource(R.string.no_folder), c.text, current == null) { onPick(null) } }
                items(folders) { f -> FolderRow(Icons.Rounded.Folder, f, c.text, f == current) { onPick(f) } }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FolderRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: androidx.compose.ui.graphics.Color, selected: Boolean, onClick: () -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = c.accent)
        Spacer(Modifier.width(12.dp))
        Text(label, color = color, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (selected) Icon(Icons.Rounded.Check, null, tint = c.accent)
    }
}

/** Saisie d'un nom (dossier…). */
@Composable
fun NameDialog(title: String, initial: String, label: Int, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember {
        mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length)))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(label)) }) },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.text.trim()) }, enabled = name.text.isNotBlank()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Modifier les infos d'un morceau : titre, artiste, album, année, pochette.
 * Les valeurs d'origine du fichier restent récupérables.
 */
@Composable
fun EditTrackDialog(vm: AppViewModel, track: LocalTrack, onDismiss: () -> Unit) {
    val c = Melo.colors
    val original = remember(track.id) { vm.originalOf(track) }
    var title by remember { mutableStateOf(track.title) }
    var artist by remember { mutableStateOf(track.artist) }
    var album by remember { mutableStateOf(track.album) }
    var year by remember { mutableStateOf(numberText(track.year)) }
    val versions by vm.trackCoverVersions.collectAsStateWithLifecycle()
    val hasCover = remember(versions) { vm.trackCover(track) != null }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.setTrackCover(track, uri)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_info)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LocalArtwork(track.uri, 64.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(stringResource(R.string.edit_cover), color = c.accent, fontSize = 15.sp,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable {
                                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }.padding(4.dp))
                        if (hasCover) Text(stringResource(R.string.edit_cover_remove), color = c.textSecondary, fontSize = 14.sp,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { vm.removeTrackCover(track) }.padding(4.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Field(title, { title = it }, R.string.edit_title_label)
                Field(artist, { artist = it }, R.string.edit_artist)
                Field(album, { album = it }, R.string.edit_album)
                Field(year, { year = digits(it).take(4) }, R.string.edit_year, number = true)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.edit_footer), color = c.textSecondary, fontSize = 12.sp)
                if (track.edited || hasCover) {
                    Text(stringResource(R.string.edit_reset), color = c.accent, fontSize = 15.sp,
                        modifier = Modifier.padding(top = 10.dp).clip(RoundedCornerShape(6.dp)).clickable {
                            vm.resetTrackEdit(track); onDismiss()
                        }.padding(4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = {
                // Seules les valeurs différentes du fichier sont gardées comme corrections
                fun diff(new: String, old: String) = new.trim().takeIf { it != old.trim() }
                vm.saveTrackEdit(track, TrackEdit(
                    title = diff(title, original.title),
                    artist = diff(artist, original.artist),
                    album = diff(album, original.album),
                    year = num(year).takeIf { it > 0 && it != original.year },
                ))
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Petit cadre coloré autour d'une icône (pochettes des playlists automatiques). */
@Composable
fun IconTile(icon: androidx.compose.ui.graphics.vector.ImageVector, size: androidx.compose.ui.unit.Dp, corner: androidx.compose.ui.unit.Dp = 8.dp,
             background: androidx.compose.ui.graphics.Color = Melo.colors.accent, tint: androidx.compose.ui.graphics.Color = Melo.colors.onAccent) {
    Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(background), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.42f))
    }
}
