package app.melo.ui.screens

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import app.melo.ui.components.HorizontalDivider
import app.melo.ui.components.OutlinedTextField
import app.melo.ui.components.Switch
import androidx.compose.material3.Text
import app.melo.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.melo.MeloApp
import app.melo.sync.SyncManager
import app.melo.ui.theme.Melo
import kotlinx.coroutines.launch

/**
 * Mes appareils : jumelage par QR code avec MeloDyx sur iPhone, Mac, PC ou un autre Android,
 * réglages de la synchronisation (titres manquants, morceaux à recevoir) et état de chaque appareil.
 */
@Composable
internal fun DevicesGroup() {
    val c = Melo.colors
    val sync = MeloApp.instance.sync
    val peers by sync.peers.collectAsStateWithLifecycle()
    val states by sync.states.collectAsStateWithLifecycle()
    val alerts by sync.alerts.collectAsStateWithLifecycle()
    val source by sync.source.collectAsStateWithLifecycle()
    val scopeSetting by sync.scopeSetting.collectAsStateWithLifecycle()
    val enabled by sync.enabled.collectAsStateWithLifecycle()
    val pairing by sync.pairingLink.collectAsStateWithLifecycle()
    val log by sync.log.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var pasted by remember { mutableStateOf("") }
    val scanner = androidx.activity.compose.rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        r.contents?.let { link -> scope.launch { message = sync.pair(link) ?: "Jumelé" } }
    }

    Group("Synchronisation", "Playlists, favoris, historique et corrections sont fusionnés entre tes appareils : rien n'est remplacé, ce qui manque d'un côté est repris de l'autre.") {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Synchroniser automatiquement", color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Switch(enabled, sync::setEnabled)
        }
        val background by sync.background.collectAsStateWithLifecycle()
        val ctx = androidx.compose.ui.platform.LocalContext.current
        HorizontalDivider(Modifier.padding(start = 16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Même écran éteint", color = c.text, fontSize = 17.sp)
                Text("Reste joignable en arrière-plan (notification discrète)", color = c.textSecondary, fontSize = 13.sp)
            }
            Switch(background, { on ->
                sync.setBackground(on)
                // Sans exemption d'économie de batterie, Android coupe le réseau de l'appli en veille prolongée
                val pm = ctx.getSystemService(android.os.PowerManager::class.java)
                if (on && !pm.isIgnoringBatteryOptimizations(ctx.packageName)) runCatching {
                    @android.annotation.SuppressLint("BatteryLife")
                    val i = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + ctx.packageName))
                    ctx.startActivity(i)
                }
            })
        }
        val exempt = remember(background) { ctx.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
        if (background && !exempt) {
            TextButton(onClick = {
                runCatching {
                    @android.annotation.SuppressLint("BatteryLife")
                    val i = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + ctx.packageName))
                    ctx.startActivity(i)
                }
            }, modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                Text("⚠ Autoriser MéloDyx en arrière-plan (sinon Android coupe le Wi-Fi de l'appli en veille)", fontSize = 14.sp)
            }
        }
    }
    Group("Titres manquants", "« Par le Wi-Fi seulement » : rien n'est téléchargé par internet sur ce téléphone, les morceaux viennent de tes autres appareils.") {
        listOf("both" to "Mes appareils d'abord, sinon internet", "wifi" to "Par le Wi-Fi seulement (depuis mes appareils)", "internet" to "Par internet (YouTube)")
            .forEachIndexed { i, (v, l) -> Choice(l, null, source == v, i == 2) { sync.setSource(v) } }
    }
    Group("Morceaux à recevoir", null) {
        listOf("playlists" to "Ceux de mes playlists et favoris", "all" to "Tous les morceaux de mes appareils", "none" to "Aucun (seulement les listes)")
            .forEachIndexed { i, (v, l) -> Choice(l, null, scopeSetting == v, i == 2) { sync.setScope(v) } }
    }
    Group("Appareils jumelés", "Playlists, favoris et historique sont toujours réunis ; les deux réglages de chaque appareil ne concernent que l'échange des morceaux.") {
        if (peers.isEmpty()) Text("Aucun pour l'instant", color = c.textSecondary, modifier = Modifier.padding(16.dp))
        peers.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${p.name} (${p.platform})", color = c.text, fontSize = 17.sp)
                    val st = when (val s = states[p.id]) {
                        is SyncManager.State.Busy -> s.text
                        is SyncManager.State.Ok -> "Synchronisé : ${s.text}"
                        is SyncManager.State.Failed -> "⚠ ${s.text}"
                        else -> if (p.lastSync > 0) "Dernière synchro : ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(p.lastSync))}" else "Jamais synchronisé"
                    }
                    Text(st, color = c.textSecondary, fontSize = 13.sp)
                    alerts[p.id]?.let { Text("⚠ $it", color = androidx.compose.ui.graphics.Color(0xFFFF9500), fontSize = 13.sp) }
                }
            }
            FlowRow(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { scope.launch { sync.syncWith(p) } }) { Text("Synchroniser") }
                TextButton(onClick = { sync.forget(p.id) }) { Text("Oublier") }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Envoyer mes morceaux à ${p.name}", color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Switch(p.send, { sync.setExchange(p.id, it, p.receive) })
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recevoir ses morceaux", color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Switch(p.receive, { sync.setExchange(p.id, p.send, it) })
            }
            HorizontalDivider(Modifier.padding(start = 16.dp), color = c.separator)
        }
        Action("Afficher mon QR code", c.accent, last = false) { message = if (sync.beginPairing() == null) "Pas de Wi-Fi" else null }
        Action("Scanner un QR code", c.accent, last = true) {
            scanner.launch(com.journeyapps.barcodescanner.ScanOptions().setPrompt("QR code de MeloDyx sur ton autre appareil").setBeepEnabled(false).setOrientationLocked(false))
        }
    }
    pairing?.let { link ->
        val bmp = remember(link) { com.journeyapps.barcodescanner.BarcodeEncoder().encodeBitmap(link, com.google.zxing.BarcodeFormat.QR_CODE, 640, 640) }
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(bmp.asImageBitmap(), null, Modifier.size(270.dp).clip(RoundedCornerShape(22.dp)).background(Color.White).padding(14.dp))
            Text("Dans MeloDyx sur ton autre appareil : Mes appareils › Scanner un QR code.", color = c.textSecondary, fontSize = 13.sp)
            TextButton(onClick = { sync.endPairing() }) { Text("Fermer") }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
        OutlinedTextField(pasted, { pasted = it }, label = { Text("Ou colle un lien melodyx://jumeler…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(Modifier.padding(top = 10.dp)) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { val l = pasted; pasted = ""; scope.launch { message = sync.pair(l) ?: "Jumelé" } }, enabled = pasted.isNotBlank()) { Text("Jumeler") }
        }
        message?.let { Text(it, color = c.accent, fontSize = 14.sp) }
        Spacer(Modifier.width(1.dp))
        log.take(10).forEach { Text(it, color = c.textSecondary, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
    }
}
