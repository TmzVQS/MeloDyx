package app.melo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import app.melo.data.ThemeMode
import app.melo.download.Engine
import app.melo.ui.AppViewModel
import app.melo.ui.theme.Melo
import app.melo.update.Updater

@Composable
fun SettingsScreen(vm: AppViewModel, bottomPadding: Dp, onBack: () -> Unit, onLogin: () -> Unit) {
    BackHandler(onBack = onBack)
    val c = Melo.colors
    val format by vm.prefs.format.collectAsStateWithLifecycle()
    val theme by vm.prefs.theme.collectAsStateWithLifecycle()
    val autoUpdate by vm.prefs.autoUpdateEngine.collectAsStateWithLifecycle()
    val loggedIn by vm.account.loggedIn.collectAsStateWithLifecycle()
    val engine by vm.engine.collectAsStateWithLifecycle()
    val updating by vm.updating.collectAsStateWithLifecycle()
    val engineMsg by vm.engineMessage.collectAsStateWithLifecycle()
    val update by vm.updater.state.collectAsStateWithLifecycle()
    val autoApp by vm.prefs.autoCheckAppUpdates.collectAsStateWithLifecycle()

    LazyColumn(contentPadding = PaddingValues(bottom = bottomPadding)) {
        item {
            Row(Modifier.statusBarsPadding().padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, stringResource(R.string.cd_back), tint = c.accent) }
            }
            Text(stringResource(R.string.settings), style = androidx.compose.material3.MaterialTheme.typography.displaySmall,
                color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
        }

        if (vm.updater.enabled) item {
            val footer = when (val u = update) {
                Updater.State.UpToDate -> stringResource(R.string.update_up_to_date)
                is Updater.State.Error -> stringResource(R.string.update_error, u.message)
                is Updater.State.Available -> u.release.notes.take(400).ifBlank { null }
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
                HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.update_auto), color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Switch(autoApp, vm.prefs::setAutoCheckAppUpdates,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
                }
            }
        }

        item {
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
        }

        item {
            Group(stringResource(R.string.set_theme), null) {
                ThemeMode.entries.forEachIndexed { i, t ->
                    val label = when (t) {
                        ThemeMode.SYSTEM -> R.string.theme_system
                        ThemeMode.LIGHT -> R.string.theme_light
                        ThemeMode.DARK -> R.string.theme_dark
                    }
                    Choice(stringResource(label), null, t == theme, last = i == ThemeMode.entries.lastIndex) { vm.prefs.setTheme(t) }
                }
            }
        }

        item {
            Group(stringResource(R.string.set_account), stringResource(R.string.set_account_footer)) {
                if (loggedIn) {
                    Action(stringResource(R.string.account_connected), null, last = false) {}
                    Action(stringResource(R.string.logout), c.accent, last = true, onClick = vm::logout)
                } else {
                    Action(stringResource(R.string.login_action), c.accent, last = true, onClick = onLogin)
                }
            }
        }

        item {
            val version = (engine as? Engine.State.Ready)?.version ?: "—"
            Group(stringResource(R.string.set_engine), engineMsg ?: stringResource(R.string.set_engine_footer)) {
                Row(Modifier.fillMaxWidth().clickable(enabled = !updating, onClick = vm::updateEngine).padding(horizontal = 16.dp).height(50.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.engine_update), color = c.accent, fontSize = 17.sp)
                        Text(stringResource(R.string.engine_version, version), color = c.textSecondary, fontSize = 12.sp)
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

        item {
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

@Composable
private fun Group(title: String, footer: String?, content: @Composable () -> Unit) {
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
private fun Choice(title: String, subtitle: String?, selected: Boolean, last: Boolean, onClick: () -> Unit) {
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
private fun Action(title: String, color: androidx.compose.ui.graphics.Color?, last: Boolean, onClick: () -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp).height(50.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = color ?: c.textSecondary, fontSize = 17.sp)
    }
    if (!last) HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
}
