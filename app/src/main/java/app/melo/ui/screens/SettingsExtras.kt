package app.melo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.MeloApp
import app.melo.R
import app.melo.ui.AppViewModel
import app.melo.ui.theme.Melo
import kotlinx.coroutines.launch

/** Last.fm et ListenBrainz : connexion, état, déconnexion. */
@Composable
internal fun ScrobbleGroup(vm: AppViewModel) {
    val c = Melo.colors
    val scrobbler = MeloApp.instance.scrobbler
    val lastFm by vm.prefs.lastFm.collectAsStateWithLifecycle()
    val lbToken by vm.prefs.listenBrainzToken.collectAsStateWithLifecycle()
    val pending by scrobbler.pendingCount.collectAsStateWithLifecycle()
    val error by scrobbler.lastError.collectAsStateWithLifecycle()
    var lastFmDialog by remember { mutableStateOf(false) }
    var lbDialog by remember { mutableStateOf(false) }
    val res = LocalContext.current.resources

    if (lastFmDialog) LastFmDialog { lastFmDialog = false }
    if (lbDialog) ListenBrainzDialog { lbDialog = false }

    val footer = buildList {
        add(stringResource(R.string.scrobble_footer))
        if ((lastFm.connected || lbToken.isNotBlank()) && pending > 0) add(res.getQuantityString(R.plurals.scrobble_pending, pending, pending))
        if (error != null && (lastFm.connected || lbToken.isNotBlank())) add(stringResource(R.string.scrobble_error, error!!))
    }.joinToString("\n")
    Group(stringResource(R.string.set_scrobble), footer) {
        if (lastFm.connected) {
            Action(stringResource(R.string.scrobble_lastfm_connected, lastFm.user), null, last = false) {}
            Action(stringResource(R.string.scrobble_lastfm_logout), c.accent, last = false) { scrobbler.logoutLastFm() }
        } else {
            Action(stringResource(R.string.scrobble_lastfm_connect), c.accent, last = false) { lastFmDialog = true }
        }
        if (lbToken.isNotBlank()) {
            Action(stringResource(R.string.scrobble_lb_connected), null, last = false) {}
            Action(stringResource(R.string.scrobble_lb_logout), c.accent, last = true) { scrobbler.logoutListenBrainz() }
        } else {
            Action(stringResource(R.string.scrobble_lb_connect), c.accent, last = true) { lbDialog = true }
        }
    }
}

/** Concerts (Ticketmaster) : clé, ville, rayon, notifications. */
@Composable
internal fun ConcertsGroup(vm: AppViewModel) {
    val c = Melo.colors
    val key by vm.prefs.ticketmasterKey.collectAsStateWithLifecycle()
    val place by vm.prefs.concertPlace.collectAsStateWithLifecycle()
    val radius by vm.prefs.concertRadiusKm.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf(false) }
    if (dialog) ConcertSetupDialog(vm) { dialog = false }
    Group(stringResource(R.string.set_concerts), stringResource(R.string.set_concerts_footer)) {
        if (key.isNotBlank()) {
            Action(if (place.isSet) stringResource(R.string.concerts_around, place.name, radius) else stringResource(R.string.set_concerts_on),
                null, last = false) {}
            Action(stringResource(R.string.concerts_settings), c.accent, last = false) { dialog = true }
            Action(stringResource(R.string.concerts_title), c.accent, last = true) { vm.open(app.melo.ui.Route.Concerts) }
        } else {
            Action(stringResource(R.string.concerts_setup_action), c.accent, last = true) { dialog = true }
        }
    }
}

@Composable
private fun LastFmDialog(onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(R.string.scrobble_lastfm_connect)) },
        text = {
            Column {
                Text(stringResource(R.string.scrobble_lastfm_help), fontSize = 13.sp, color = Melo.colors.textSecondary)
                OutlinedTextField(key, { key = it }, singleLine = true, label = { Text(stringResource(R.string.scrobble_api_key)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                OutlinedTextField(secret, { secret = it }, singleLine = true, label = { Text(stringResource(R.string.scrobble_api_secret)) },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(user, { user = it }, singleLine = true, label = { Text(stringResource(R.string.scrobble_user)) },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(password, { password = it }, singleLine = true, label = { Text(stringResource(R.string.scrobble_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, color = Melo.colors.accent, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && key.isNotBlank() && secret.isNotBlank() && user.isNotBlank() && password.isNotBlank(), onClick = {
                busy = true; error = null
                scope.launch {
                    val r = MeloApp.instance.scrobbler.loginLastFm(key, secret, user, password)
                    busy = false
                    if (r.isSuccess) {
                        android.widget.Toast.makeText(context, context.getString(R.string.scrobble_connected_ok), android.widget.Toast.LENGTH_SHORT).show()
                        onDone()
                    } else error = r.exceptionOrNull()?.message ?: context.getString(R.string.err_unknown)
                }
            }) { Text(stringResource(R.string.scrobble_connect_action)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ListenBrainzDialog(onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(R.string.scrobble_lb_connect)) },
        text = {
            Column {
                Text(stringResource(R.string.scrobble_lb_help), fontSize = 13.sp, color = Melo.colors.textSecondary)
                OutlinedTextField(token, { token = it }, singleLine = true, label = { Text(stringResource(R.string.scrobble_lb_token)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                error?.let { Text(it, color = Melo.colors.accent, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && token.isNotBlank(), onClick = {
                busy = true; error = null
                scope.launch {
                    val r = MeloApp.instance.scrobbler.setListenBrainz(token)
                    busy = false
                    if (r.isSuccess) {
                        android.widget.Toast.makeText(context, context.getString(R.string.scrobble_connected_ok), android.widget.Toast.LENGTH_SHORT).show()
                        onDone()
                    } else error = r.exceptionOrNull()?.message ?: context.getString(R.string.err_unknown)
                }
            }) { Text(stringResource(R.string.scrobble_connect_action)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Petite ligne « titre + sous-titre + interrupteur » des réglages. */
@Composable
internal fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(if (subtitle != null) 60.dp else 50.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 17.sp)
            if (subtitle != null) Text(subtitle, color = c.textSecondary, fontSize = 13.sp)
        }
        androidx.compose.material3.Switch(checked, onChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
    }
}

/** Égaliseur intégré : préréglages, réglage personnalisé, renfort des basses. */
@Composable
internal fun EqualizerGroup(vm: AppViewModel) {
    val c = Melo.colors
    val fx = MeloApp.instance.audioFx
    val info by fx.info.collectAsStateWithLifecycle()
    val on by vm.prefs.eqEnabled.collectAsStateWithLifecycle()
    val preset by vm.prefs.eqPreset.collectAsStateWithLifecycle()
    val custom by vm.prefs.eqCustom.collectAsStateWithLifecycle()
    val bass by vm.prefs.bassBoost.collectAsStateWithLifecycle()
    val eq = info
    Group(stringResource(R.string.eq_title), stringResource(if (eq == null) R.string.eq_unavailable else R.string.eq_footer)) {
        if (eq == null) return@Group
        SwitchRow(stringResource(R.string.eq_toggle), null, on, vm.prefs::setEqEnabled)
        if (!on) return@Group
        androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = c.separator)
        // Préréglages en pastilles, sur plusieurs lignes
        val names = app.melo.player.EqPreset.entries.map { it.name } + app.melo.player.AudioFx.CUSTOM
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        ) {
            names.forEach { name ->
                val selected = name == preset
                val label = stringResource(when (name) {
                    "BASS" -> R.string.eq_preset_BASS
                    "TREBLE" -> R.string.eq_preset_TREBLE
                    "VOCAL" -> R.string.eq_preset_VOCAL
                    "ROCK" -> R.string.eq_preset_ROCK
                    "ELECTRO" -> R.string.eq_preset_ELECTRO
                    "ACOUSTIC" -> R.string.eq_preset_ACOUSTIC
                    "LOUDNESS" -> R.string.eq_preset_LOUDNESS
                    app.melo.player.AudioFx.CUSTOM -> R.string.eq_preset_CUSTOM
                    else -> R.string.eq_preset_FLAT
                })
                androidx.compose.foundation.layout.Box(
                    Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                        .background(if (selected) c.accent else c.background)
                        .clickable {
                            // Passer en personnalisé part du préréglage affiché, pour l'ajuster
                            if (name == app.melo.player.AudioFx.CUSTOM && preset != name) vm.prefs.setEqCustom(fx.levelsFor(preset, custom))
                            vm.prefs.setEqPreset(name)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) { Text(label, color = if (selected) c.onAccent else c.text, fontSize = 14.sp) }
            }
        }
        // Courbe du préréglage (personnalisé : modifiable bande par bande)
        val levels = fx.levelsFor(preset, custom)
        val editable = preset == app.melo.player.AudioFx.CUSTOM
        var draft by remember(levels, editable) { mutableStateOf(levels) }
        eq.centersHz.forEachIndexed { i, hz ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz", color = c.textSecondary, fontSize = 13.sp,
                    modifier = Modifier.width(64.dp))
                androidx.compose.material3.Slider(
                    value = draft.getOrElse(i) { 0 }.toFloat(),
                    onValueChange = { v ->
                        draft = draft.toMutableList().also { l -> while (l.size <= i) l.add(0); l[i] = v.toInt() }
                        fx.preview(draft)
                    },
                    onValueChangeFinished = { vm.prefs.setEqCustom(draft) },
                    valueRange = eq.minMb.toFloat()..eq.maxMb.toFloat(),
                    enabled = editable,
                    modifier = Modifier.weight(1f),
                    colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                )
                Text("%+d dB".format(draft.getOrElse(i) { 0 } / 100), color = c.textSecondary, fontSize = 12.sp,
                    modifier = Modifier.width(48.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 16.dp, top = 6.dp), thickness = 0.5.dp, color = c.separator)
        var bassDraft by remember(bass) { mutableStateOf(bass.toFloat()) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.eq_bass), color = c.text, fontSize = 15.sp, modifier = Modifier.width(110.dp))
            androidx.compose.material3.Slider(
                value = bassDraft, onValueChange = { bassDraft = it },
                onValueChangeFinished = { vm.prefs.setBassBoost(bassDraft.toInt()) },
                valueRange = 0f..1000f, modifier = Modifier.weight(1f),
                colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
            )
        }
    }
}
