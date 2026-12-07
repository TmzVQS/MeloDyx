package app.melo.ui.screens

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Insights
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.BuildConfig
import app.melo.R
import app.melo.data.AudioFormat
import app.melo.data.label
import app.melo.data.ThemeMode
import app.melo.download.Engine
import app.melo.ui.AppViewModel
import app.melo.ui.theme.Melo
import app.melo.update.Updater

@Composable
fun SettingsScreen(vm: AppViewModel, bottomPadding: Dp, onBack: () -> Unit, onLogin: () -> Unit) {
    val c = Melo.colors
    // Sous-menu ouvert (null = liste des catégories). Gardé si on ouvre une page (récap, doublons…) puis revient.
    var page by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(lastSettingsPage) }
    fun go(p: SettingsPage?) { page = p; lastSettingsPage = p }
    val leave = { if (page != null) go(null) else { lastSettingsPage = null; onBack() } }
    BackHandler(onBack = leave)
    val format by vm.prefs.format.collectAsStateWithLifecycle()
    val theme by vm.prefs.theme.collectAsStateWithLifecycle()
    val autoUpdate by vm.prefs.autoUpdateEngine.collectAsStateWithLifecycle()
    val loggedIn by vm.account.loggedIn.collectAsStateWithLifecycle()
    val engine by vm.engine.collectAsStateWithLifecycle()
    val updating by vm.updating.collectAsStateWithLifecycle()
    val engineMsg by vm.engineMessage.collectAsStateWithLifecycle()
    val update by vm.updater.state.collectAsStateWithLifecycle()
    val autoApp by vm.prefs.autoCheckAppUpdates.collectAsStateWithLifecycle()
    val lyricsOn by vm.prefs.lyricsEnabled.collectAsStateWithLifecycle()
    val crossfade by vm.prefs.crossfadeSec.collectAsStateWithLifecycle()
    val parallel by vm.prefs.parallelDownloads.collectAsStateWithLifecycle()
    val wifiOnly by vm.prefs.wifiOnly.collectAsStateWithLifecycle()
    val autoplay by vm.prefs.autoplay.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val mismatch by vm.formatMismatch.collectAsStateWithLifecycle()
    val rematch by vm.rematch.collectAsStateWithLifecycle()
    val rematchMissed by vm.rematchMissed.collectAsStateWithLifecycle()
    var confirmRematch by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    var confirmReplace by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun size(b: Long) = android.text.format.Formatter.formatShortFileSize(context, b)
    val normalize by vm.prefs.normalizeVolume.collectAsStateWithLifecycle()
    val loudnessPending by vm.loudnessPending.collectAsStateWithLifecycle()
    val history by vm.historyStats.collectAsStateWithLifecycle()
    var confirmClearHistory by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var pendingRestore by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<android.net.Uri?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) vm.exportBackup(uri) }
    val autoBackupDir by vm.prefs.autoBackupDir.collectAsStateWithLifecycle()
    val lastAutoBackup by vm.prefs.lastAutoBackup.collectAsStateWithLifecycle()
    val autoBackupLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) vm.enableAutoBackup(uri) }
    val m3uAllLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) vm.exportAllM3u(uri) }
    val restoreLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) pendingRestore = uri }

    // Une liste par sous-menu : chacun repart du haut
    androidx.compose.runtime.key(page) {
    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            Row(Modifier.statusBarsPadding().padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
            }
            Text(page?.let { stringResource(it.title) } ?: stringResource(R.string.settings),
                style = androidx.compose.material3.MaterialTheme.typography.displaySmall,
                color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
        }

        // Statistiques et import : des pages, rangées ici plutôt que dans la barre du bas
        if (page == null) item {
            Column(Modifier.padding(top = 24.dp).padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface)) {
                CategoryRow(Icons.Rounded.Insights, stringResource(R.string.stats_title), stringResource(R.string.set_stats_sub),
                    highlight = false, last = false) { vm.open(app.melo.ui.Route.Recap) }
                CategoryRow(Icons.AutoMirrored.Rounded.PlaylistAdd, stringResource(R.string.tab_playlists), stringResource(R.string.set_import_sub),
                    highlight = false, last = true) { vm.open(app.melo.ui.Route.Import) }
            }
        }

        if (page == null) item {
            val available = update as? Updater.State.Available
            Column(Modifier.padding(top = 24.dp).padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface)) {
                SettingsPage.entries.forEachIndexed { i, p ->
                    val sub = if (p == SettingsPage.ABOUT && available != null)
                        stringResource(R.string.update_available_row, available.release.version) else stringResource(p.subtitle)
                    CategoryRow(p.icon, stringResource(p.title), sub, highlight = p == SettingsPage.ABOUT && available != null,
                        last = i == SettingsPage.entries.lastIndex) { go(p) }
                }
            }
        }

        if (vm.updater.enabled && page == SettingsPage.ABOUT) item {
            val footer = when (val u = update) {
                Updater.State.UpToDate -> stringResource(R.string.update_up_to_date)
                is Updater.State.Error -> stringResource(R.string.update_error, u.message)
                is Updater.State.Available -> u.note ?: u.release.notes.replace(Regex("(?m)^- "), "• ").ifBlank { null }
                else -> null
            } ?: stringResource(R.string.update_footer)
            Group(stringResource(R.string.set_app_update), footer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(54.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.update_current, BuildConfig.VERSION_NAME), color = c.text, fontSize = 17.sp)
                    }
                    when (val u = update) {
                        Updater.State.Checking, Updater.State.Installing ->
                            CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
                        is Updater.State.Downloading -> Text("${(u.progress * 100).toInt()} %", color = c.accent, fontSize = 15.sp)
                        is Updater.State.Available -> Text(stringResource(R.string.update_install, u.release.version), color = c.accent,
                            fontSize = 15.sp, modifier = Modifier.clickable { vm.installAppUpdate(u.release) }.padding(6.dp))
                        else -> Text(stringResource(R.string.update_check), color = c.accent, fontSize = 15.sp,
                            modifier = Modifier.clickable(onClick = vm::checkAppUpdate).padding(6.dp))
                    }
                }
                // Où en est l'installation : barre et pourcentage, puis confirmation d'Android
                when (val u = update) {
                    is Updater.State.Downloading -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
                        Text(stringResource(R.string.update_downloading_line, u.release.version, (u.progress * 100).toInt()), color = c.accent, fontSize = 14.sp)
                        androidx.compose.material3.LinearProgressIndicator({ u.progress }, Modifier.fillMaxWidth().padding(top = 6.dp), color = c.accent)
                    }
                    Updater.State.Installing -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = c.accent, strokeWidth = 2.dp)
                        Text("  " + stringResource(R.string.update_installing_line), color = c.accent, fontSize = 14.sp)
                    }
                    else -> {}
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.update_auto), color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Switch(autoApp, vm.prefs::setAutoCheckAppUpdates,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
            }
        }

        if (page == SettingsPage.DOWNLOADS) item {
            Group(stringResource(R.string.set_format), stringResource(R.string.set_format_footer)) {
                AudioFormat.entries.forEachIndexed { i, f ->
                    val (title, sub) = when (f) {
                        AudioFormat.OPUS -> R.string.format_opus to R.string.format_opus_sub
                        AudioFormat.M4A -> R.string.format_m4a to R.string.format_m4a_sub
                        AudioFormat.MP3 -> R.string.format_mp3 to R.string.format_mp3_sub
                    }
                    Choice(stringResource(title), stringResource(sub), f == format, last = i == AudioFormat.entries.lastIndex) { vm.prefs.setFormat(f) }
                }
            }
            Group(stringResource(R.string.set_parallel), stringResource(R.string.parallel_footer)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    listOf(1, 2, 3, 4, 6).forEach { n ->
                        val on = n == parallel
                        Box(
                            Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (on) c.accent else c.background)
                                .clickable { vm.prefs.setParallelDownloads(n) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("$n", color = if (on) c.onAccent else c.text, fontSize = 14.sp)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.wifi_only), color = c.text, fontSize = 17.sp)
                        Text(stringResource(R.string.wifi_only_sub), color = c.textSecondary, fontSize = 13.sp)
                    }
                    Switch(wifiOnly, vm.prefs::setWifiOnly,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
            }
            // Des morceaux existent dans un autre format : on propose de les remplacer
            val n = mismatch.replaceable.size
            if (n > 0 || mismatch.notReplaceable > 0) {
                Group(stringResource(R.string.set_other_formats), stringResource(R.string.other_formats_footer, format.label)) {
                    if (n > 0) {
                        Action(res.getQuantityString(R.plurals.replace_all, n, n, format.label), c.accent, last = mismatch.notReplaceable == 0) {
                            confirmReplace = true
                        }
                    }
                    val o = mismatch.notReplaceable
                    if (o > 0) {
                        val progress = rematch
                        if (progress != null) {
                            Column(Modifier.padding(16.dp)) {
                                Text(stringResource(R.string.import_matching, progress.done, progress.total), color = c.textSecondary, fontSize = 14.sp)
                            }
                        } else {
                            Action(res.getQuantityString(R.plurals.rematch_all, o, o, format.label), c.accent, last = true) { confirmRematch = true }
                        }
                    }
                    rematchMissed?.takeIf { it > 0 }?.let { missed ->
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(res.getQuantityString(R.plurals.rematch_missed, missed, missed), color = c.textSecondary, fontSize = 14.sp)
                        }
                    }
                }
            }
        }

        if (page == SettingsPage.LIBRARY) item {
            Group(stringResource(R.string.set_storage), stringResource(R.string.storage_footer)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.storage_used), color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Text(res.getQuantityString(R.plurals.storage_used_value_p, storage.tracks, size(storage.bytes), storage.tracks), color = c.textSecondary, fontSize = 15.sp)
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                storage.byFormat.forEach { st ->
                    Row(Modifier.fillMaxWidth().padding(start = 32.dp, end = 16.dp).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(st.format?.label ?: stringResource(R.string.format_other), color = c.textSecondary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text(res.getQuantityString(R.plurals.storage_used_value_p, st.count, size(st.bytes), st.count), color = c.textSecondary, fontSize = 14.sp)
                    }
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.storage_free), color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Text(size(storage.freeBytes), color = c.textSecondary, fontSize = 15.sp)
                }
            }
        }

        if (page == SettingsPage.PLAYBACK) item {
            Group(stringResource(R.string.set_playback), stringResource(R.string.playback_footer)) {
                Text(stringResource(R.string.crossfade), color = c.text, fontSize = 17.sp,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    listOf(0, 3, 6, 9, 12).forEach { sec ->
                        val on = sec == crossfade
                        Box(
                            Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (on) c.accent else c.background)
                                .clickable { vm.prefs.setCrossfadeSec(sec) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(if (sec == 0) stringResource(R.string.crossfade_off) else "$sec s",
                                color = if (on) c.onAccent else c.text, fontSize = 14.sp)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.autoplay), color = c.text, fontSize = 17.sp)
                        Text(stringResource(R.string.autoplay_sub), color = c.textSecondary, fontSize = 13.sp)
                    }
                    Switch(autoplay, vm.prefs::setAutoplay,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.normalize), color = c.text, fontSize = 17.sp)
                        Text(
                            if (normalize && loudnessPending > 0) res.getQuantityString(R.plurals.normalize_pending, loudnessPending, loudnessPending)
                            else stringResource(R.string.normalize_sub),
                            color = c.textSecondary, fontSize = 13.sp,
                        )
                    }
                    Switch(normalize, vm.prefs::setNormalizeVolume,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Action(stringResource(R.string.equalizer_system), c.accent, last = true) {
                    // Égaliseur du téléphone, attaché à la session audio de Mélo
                    val intent = android.content.Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
                        val session = app.melo.player.PlaybackService.audioSessionId
                        putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, if (session > 0) session else 0)
                        putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                        putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
                    }
                    try { context.startActivity(intent) } catch (_: android.content.ActivityNotFoundException) {
                        android.widget.Toast.makeText(context, context.getString(R.string.equalizer_none), android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        if (page == SettingsPage.LIBRARY) item {
            Group(stringResource(R.string.set_history), stringResource(R.string.history_footer)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(res.getQuantityString(R.plurals.history_summary, history.size, history.size), color = c.text, fontSize = 17.sp,
                        modifier = Modifier.weight(1f))
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Action(stringResource(R.string.recap_open), c.accent, last = false) { vm.open(app.melo.ui.Route.Recap) }
                Action(stringResource(R.string.history_clear), if (history.isEmpty()) c.iconMuted else c.accent, last = true) {
                    if (history.isNotEmpty()) confirmClearHistory = true
                }
            }
        }

        if (page == SettingsPage.LIBRARY) item {
            val startTab by vm.prefs.libraryStartTab.collectAsStateWithLifecycle()
            Group(stringResource(R.string.set_library_start), null) {
                val options = listOf("SONGS" to R.string.lib_songs_short, "ALBUMS" to R.string.lib_albums_short,
                    "ARTISTS" to R.string.lib_artists_short, "PLAYLISTS" to R.string.lib_playlists_short, "LAST" to R.string.library_start_last)
                options.forEachIndexed { i, (key, label) ->
                    Choice(stringResource(label), null, startTab == key, last = i == options.lastIndex) { vm.prefs.setLibraryStartTab(key) }
                }
            }
        }

        if (page == SettingsPage.LIBRARY) item {
            Group(stringResource(R.string.set_tidy), stringResource(R.string.tidy_footer)) {
                Action(stringResource(R.string.dupes_title), c.accent, last = false) { vm.open(app.melo.ui.Route.Duplicates) }
                Action(stringResource(R.string.cleanup_title), c.accent, last = true) { vm.open(app.melo.ui.Route.Cleanup) }
            }
        }

        if (page == SettingsPage.PLAYBACK) item { EqualizerGroup(vm) }

        if (page == SettingsPage.ACCOUNT) item { ScrobbleGroup(vm) }

        if (page == SettingsPage.ACCOUNT) item { ConcertsGroup(vm) }

        if (page == SettingsPage.DEVICES) item { DevicesGroup() }

        if (page == SettingsPage.BACKUP) item {
            Group(stringResource(R.string.set_backup), stringResource(R.string.backup_footer)) {
                Action(stringResource(R.string.backup_export), c.accent, last = false) {
                    val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
                    exportLauncher.launch("MeloDyx-sauvegarde-$date.json")
                }
                if (autoBackupDir == null) {
                    Action(stringResource(R.string.autobackup_enable), c.accent, last = false) { autoBackupLauncher.launch(null) }
                } else {
                    val last = if (lastAutoBackup > 0) java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(lastAutoBackup)) else "—"
                    Action(stringResource(R.string.autobackup_on, last), null, last = false) {}
                    Action(stringResource(R.string.autobackup_now), c.accent, last = false) { vm.autoBackupNow() }
                    Action(stringResource(R.string.autobackup_disable), c.accent, last = false) { vm.disableAutoBackup() }
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    var evening by remember { mutableStateOf(app.melo.data.Freshness.eveningEnabled(ctx)) }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.autobackup_evening), color = c.text, fontSize = 17.sp)
                            Text(stringResource(R.string.autobackup_evening_sub), color = c.textSecondary, fontSize = 13.sp)
                        }
                        Switch(evening, { evening = it; app.melo.data.Freshness.setEvening(ctx, it, app.melo.data.EveningReceiver::class.java) },
                            colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                    }
                    HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                }
                Action(stringResource(R.string.m3u_export_all), c.accent, last = false) { m3uAllLauncher.launch(null) }
                Action(stringResource(R.string.backup_restore), c.accent, last = true) {
                    restoreLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*"))
                }
            }
        }

        if (page == SettingsPage.PLAYBACK) item {
            Group(stringResource(R.string.set_car), stringResource(R.string.car_footer)) {}
        }

        if (page == SettingsPage.PLAYBACK) item {
            Group(stringResource(R.string.set_lyrics), stringResource(R.string.lyrics_footer)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lyrics_toggle), color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Switch(lyricsOn, vm.prefs::setLyricsEnabled,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
            }
        }

        if (page == SettingsPage.APPEARANCE) item {
            Group(stringResource(R.string.set_theme), null) {
                ThemeMode.entries.forEachIndexed { i, t ->
                    val label = when (t) {
                        ThemeMode.SYSTEM -> R.string.theme_system
                        ThemeMode.LIGHT -> R.string.theme_light
                        ThemeMode.DARK -> R.string.theme_dark
                    }
                    Choice(stringResource(label), null, t == theme,
                        last = i == ThemeMode.entries.lastIndex && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) { vm.prefs.setTheme(t) }
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    val dynamic by vm.prefs.dynamicColor.collectAsStateWithLifecycle()
                    SwitchRow(stringResource(R.string.dynamic_color), stringResource(R.string.dynamic_color_sub), dynamic, vm.prefs::setDynamicColor)
                }
            }
        }

        if (page == SettingsPage.ACCOUNT) item {
            Group(stringResource(R.string.set_account), stringResource(R.string.set_account_footer)) {
                if (loggedIn) {
                    Action(stringResource(R.string.account_connected), null, last = false) {}
                    Action(stringResource(R.string.logout), c.accent, last = true, onClick = vm::logout)
                } else {
                    Action(stringResource(R.string.login_action), c.accent, last = true, onClick = onLogin)
                }
            }
        }

        if (page == SettingsPage.DOWNLOADS) item {
            val version = (engine as? Engine.State.Ready)?.version ?: "—"
            Group(stringResource(R.string.set_engine), engineMsg ?: stringResource(R.string.set_engine_footer)) {
                Row(Modifier.fillMaxWidth().clickable(enabled = !updating, onClick = vm::updateEngine).padding(horizontal = 16.dp).height(50.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.engine_update), color = c.accent, fontSize = 17.sp)
                        Text(stringResource(R.string.engine_version, version.removePrefix("yt-dlp").trim()), color = c.textSecondary, fontSize = 12.sp)
                    }
                    if (updating) CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.engine_auto), color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Switch(autoUpdate, vm.prefs::setAutoUpdateEngine,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Action(stringResource(R.string.clear_cache), c.text, last = true, onClick = vm::clearCache)
            }
        }

        if (page == SettingsPage.ABOUT) item {
            Group(stringResource(R.string.set_about), null) {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), color = c.text, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.about_privacy), color = c.textSecondary, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.about_credits), color = c.textSecondary, fontSize = 13.sp)
                }
            }
        }
    }
    }

    if (confirmRematch) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmRematch = false },
            title = { Text(res.getQuantityString(R.plurals.rematch_all, mismatch.notReplaceable, mismatch.notReplaceable, format.label) + " ?") },
            text = { Text(stringResource(R.string.rematch_body, format.label)) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmRematch = false; vm.rematchAndReplaceOrphans() }) {
                Text(stringResource(R.string.replace_confirm_ok)) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmRematch = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (confirmClearHistory) ClearHistoryDialog(vm, c.accent) { confirmClearHistory = false }

    pendingRestore?.let { uri ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text(stringResource(R.string.restore_confirm_title)) },
            text = { Text(stringResource(R.string.restore_confirm_body)) },
            confirmButton = {
                Row {
                    androidx.compose.material3.TextButton(onClick = { pendingRestore = null; vm.restoreBackup(uri, merge = true) }) {
                        Text(stringResource(R.string.restore_merge)) }
                    androidx.compose.material3.TextButton(onClick = { pendingRestore = null; vm.restoreBackup(uri) }) {
                        Text(stringResource(R.string.restore_ok)) }
                }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { pendingRestore = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (confirmReplace) {
        ReplaceDialog(mismatch.replaceable.size, format,
            onConfirm = { confirmReplace = false; vm.replaceAllWithCurrentFormat() },
            onDismiss = { confirmReplace = false })
    }
}

@Composable
private fun ReplaceDialog(count: Int, format: AudioFormat, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(androidx.compose.ui.platform.LocalContext.current.resources
            .getQuantityString(R.plurals.replace_confirm_title, count, count, format.label)) },
        text = { Text(stringResource(R.string.replace_confirm_body, format.label)) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onConfirm) { Text(stringResource(R.string.replace_confirm_ok)) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun Group(title: String, footer: String?, content: @Composable () -> Unit) {
    val c = Melo.colors
    Column(Modifier.padding(top = 24.dp)) {
        Text(title.uppercase(), color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 36.dp, bottom = 6.dp))
        Column(Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface)) { content() }
        if (footer != null) {
            Text(footer, color = c.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 36.dp, end = 36.dp, top = 6.dp))
        }
    }
}

@Composable
internal fun Choice(title: String, subtitle: String?, selected: Boolean, last: Boolean, onClick: () -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 17.sp)
            if (subtitle != null) Text(subtitle, color = c.textSecondary, fontSize = 13.sp)
        }
        if (selected) Icon(Icons.Rounded.Check, null, tint = c.accent) else Spacer(Modifier.width(24.dp))
    }
    if (!last) HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
}

@Composable
internal fun Action(title: String, color: androidx.compose.ui.graphics.Color?, last: Boolean, onClick: () -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = color ?: c.textSecondary, fontSize = 17.sp)
    }
    if (!last) HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
}

/** Sous-menus des réglages. */
internal enum class SettingsPage(val title: Int, val subtitle: Int, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    DOWNLOADS(R.string.set_cat_downloads, R.string.set_cat_downloads_sub, Icons.Rounded.Download),
    PLAYBACK(R.string.set_cat_playback, R.string.set_cat_playback_sub, Icons.Rounded.PlayCircle),
    LIBRARY(R.string.set_cat_library, R.string.set_cat_library_sub, Icons.Rounded.LibraryMusic),
    ACCOUNT(R.string.set_cat_account, R.string.set_cat_account_sub, Icons.Rounded.AccountCircle),
    DEVICES(R.string.set_cat_devices, R.string.set_cat_devices_sub, Icons.Rounded.Sync),
    BACKUP(R.string.set_cat_backup, R.string.set_cat_backup_sub, Icons.Rounded.Backup),
    APPEARANCE(R.string.set_cat_appearance, R.string.set_cat_appearance_sub, Icons.Rounded.Palette),
    ABOUT(R.string.set_cat_about, R.string.set_cat_about_sub, Icons.Rounded.Info),
}

/** Dernier sous-menu ouvert (le temps que l'appli tourne). */
private var lastSettingsPage: SettingsPage? = null

@Composable
private fun CategoryRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String,
    highlight: Boolean, last: Boolean, onClick: () -> Unit,
) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = c.accent, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 17.sp)
            Text(subtitle, color = if (highlight) c.accent else c.textSecondary, fontSize = 13.sp, maxLines = 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted)
    }
    if (!last) HorizontalDivider(Modifier.padding(start = 56.dp), thickness = 0.5.dp, color = c.separator)
}

/**
 * Effacer l'historique (et les statistiques qui en viennent) : on choisit la période, la plus
 * courte est proposée d'abord pour qu'un appui par erreur n'efface jamais tout.
 */
@Composable
private fun ClearHistoryDialog(vm: AppViewModel, accent: androidx.compose.ui.graphics.Color, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val now = androidx.compose.runtime.remember { System.currentTimeMillis() }
    val startOfDay = androidx.compose.runtime.remember {
        java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
    }
    val choices = listOf(
        stringResource(R.string.history_clear_hour) to now - 3_600_000L,
        stringResource(R.string.history_clear_today) to startOfDay,
        stringResource(R.string.history_clear_week) to now - 7 * 86_400_000L,
        stringResource(R.string.history_clear_month) to now - 30 * 86_400_000L,
        stringResource(R.string.history_clear_all) to 0L,
    )
    var chosen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val count by androidx.compose.runtime.produceState<Int?>(null, chosen) { value = vm.listensSince(choices[chosen].second) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.history_clear_title)) },
        text = {
            Column {
                choices.forEachIndexed { i, (label, _) ->
                    Row(Modifier.fillMaxWidth().clickable { chosen = i }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(chosen == i, { chosen = i })
                        Text(label)
                    }
                }
                Text(
                    count?.let { context.resources.getQuantityString(R.plurals.history_clear_count, it, it) } ?: "…",
                    fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(enabled = (count ?: 0) > 0 || choices[chosen].second == 0L, onClick = {
                onClose()
                vm.clearHistorySince(choices[chosen].second) { n ->
                    android.widget.Toast.makeText(context, context.resources.getQuantityString(R.plurals.history_cleared, n, n), android.widget.Toast.LENGTH_SHORT).show()
                }
            }) { Text(stringResource(R.string.history_clear_ok), color = accent) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    )
}
