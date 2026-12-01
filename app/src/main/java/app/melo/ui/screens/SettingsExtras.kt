package app.melo.ui.screens

import androidx.compose.foundation.layout.Column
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
