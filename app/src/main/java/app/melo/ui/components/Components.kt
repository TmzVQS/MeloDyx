package app.melo.ui.components

import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.melo.R
import app.melo.download.Downloads
import app.melo.ui.theme.Melo
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------- Titres

@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(text, style = MaterialTheme.typography.displaySmall, color = Melo.colors.text, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
        Text(text, style = MaterialTheme.typography.headlineSmall, color = Melo.colors.text, modifier = Modifier.weight(1f))
        if (action != null) {
            Text(action, color = Melo.colors.accent, fontSize = 15.sp, modifier = Modifier.clickable(onClick = onAction).padding(4.dp))
        }
    }
}

// ---------------------------------------------------------------- Pochettes

@Composable
fun RemoteArtwork(url: String?, size: Dp, corner: Dp = 8.dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(Melo.colors.surface),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.MusicNote, null, tint = Melo.colors.iconMuted, modifier = Modifier.size(size * 0.4f))
        if (url != null) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/**
 * Pochettes gardées en mémoire, limitées par leur poids réel (et non par un nombre fixe) :
 * les petites vignettes des listes ne chassent plus les grandes pochettes de l'accueil.
 */
private val artCache = object : LruCache<String, ImageBitmap>(
    (Runtime.getRuntime().maxMemory() / 6).coerceIn(24L shl 20, 96L shl 20).toInt()
) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
}

/** Lectures de pochettes simultanées limitées : le défilement rapide ne sature pas le téléphone. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val artDispatcher = Dispatchers.IO.limitedParallelism(4)
private val noArt = HashSet<String>()

/** Pochette intégrée au fichier (lue une fois, puis gardée en mémoire). */
@Composable
fun LocalArtwork(uri: Uri, size: Dp, corner: Dp = 8.dp, modifier: Modifier = Modifier, maxPx: Int = 320) {
    val context = LocalContext.current
    // Pochette choisie dans MéloDyx : prioritaire sur celle du fichier
    val melo = app.melo.MeloApp.instance
    val versions by melo.edits.coverVersions.collectAsStateWithLifecycle()
    val name = melo.library.byUri[uri]?.displayName
    val coverKey = name?.let { app.melo.data.TrackEdits.coverKey(it) }
    val version = coverKey?.let { versions[it] }
    val custom = if (version != null && name != null) melo.edits.coverFile(name) else null
    if (custom != null) {
        AsyncImage(
            model = coil3.request.ImageRequest.Builder(context).data(custom)
                .memoryCacheKey("trackcover-$coverKey-$version").diskCachePolicy(coil3.request.CachePolicy.DISABLED).build(),
            contentDescription = null, contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(RoundedCornerShape(corner)).background(Melo.colors.surface),
        )
        return
    }
    // Inutile de décoder plus grand que ce qui est affiché (vignettes de liste)
    val shownPx = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val targetPx = minOf(maxPx, shownPx.coerceAtLeast(64))
    val key = "$uri@$targetPx"
    val bitmap by produceState(artCache.get(key), key) {
        if (value != null || key in noArt) return@produceState
        value = withContext(artDispatcher) {
            runCatching {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(context, uri)
                    r.embeddedPicture?.let { bytes ->
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        var sample = 1
                        while (bounds.outWidth / (sample * 2) >= targetPx) sample *= 2
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                            ?.asImageBitmap()
                    }
                } finally { r.release() }
            }.getOrNull()
        }?.also { artCache.put(key, it) } ?: run { noArt += key; null }
    }
    Box(modifier.size(size).clip(RoundedCornerShape(corner)).background(Melo.colors.surface), contentAlignment = Alignment.Center) {
        val b = bitmap
        if (b != null) {
            androidx.compose.foundation.Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Rounded.MusicNote, null, tint = Melo.colors.iconMuted, modifier = Modifier.size(size * 0.4f))
        }
    }
}

// ---------------------------------------------------------------- Lignes

enum class RowState { NEW, QUEUED, LOADING, DONE, FAILED }

fun rowStateOf(item: Downloads.Item?, alreadyOnPhone: Boolean): RowState = when {
    alreadyOnPhone -> RowState.DONE
    item == null -> RowState.NEW
    item.status == Downloads.Status.QUEUED -> RowState.QUEUED
    item.status == Downloads.Status.DOWNLOADING || item.status == Downloads.Status.CONVERTING -> RowState.LOADING
    // Téléchargé puis supprimé du téléphone : on repropose le téléchargement
    item.status == Downloads.Status.DONE -> RowState.NEW
    item.status == Downloads.Status.FAILED -> RowState.FAILED
    else -> RowState.NEW
}

/**
 * Ligne d'un morceau. [selected] non nul = mode sélection (rond à gauche,
 * pas d'actions à droite) ; [onLongClick] lance d'habitude ce mode.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    title: String,
    subtitle: String,
    artwork: @Composable () -> Unit,
    playing: Boolean,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    dimmed: Boolean = false,
) {
    val c = Melo.colors
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(
                when {
                    selected == true -> c.accent.copy(alpha = 0.10f)
                    playing -> c.surface.copy(alpha = 0.6f)
                    else -> androidx.compose.ui.graphics.Color.Transparent
                }
            )
            .padding(start = if (selected != null) 12.dp else 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) {
            SelectionMark(selected)
            Spacer(Modifier.width(10.dp))
        }
        Box(contentAlignment = Alignment.Center) {
            artwork()
            if (playing) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.GraphicEq, stringResource(R.string.cd_now_playing), tint = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                        color = when { playing -> c.accent; dimmed -> c.textSecondary; else -> c.text })
                    if (subtitle.isNotBlank()) {
                        Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                    }
                }
                if (selected == null) trailing() else Spacer(Modifier.width(8.dp))
            }
            HorizontalDivider(thickness = 0.5.dp, color = c.separator)
        }
    }
}

/** Bouton de téléchargement à états : ↓, anneau de progression, ✓, erreur. */
@Composable
fun DownloadButton(state: RowState, progress: Float, onDownload: () -> Unit, onCancel: () -> Unit) {
    val c = Melo.colors
    when (state) {
        RowState.NEW -> IconButton(onClick = onDownload) {
            Icon(Icons.Outlined.ArrowCircleDown, stringResource(R.string.cd_download), tint = c.accent, modifier = Modifier.size(26.dp))
        }
        RowState.QUEUED, RowState.LOADING -> IconButton(onClick = onCancel) {
            Box(contentAlignment = Alignment.Center) {
                if (state == RowState.QUEUED || progress <= 0f) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = c.accent, strokeWidth = 2.5.dp, trackColor = c.surface)
                } else {
                    CircularProgressIndicator({ progress }, Modifier.size(24.dp), color = c.accent, strokeWidth = 2.5.dp, trackColor = c.surface)
                }
                Icon(Icons.Rounded.Stop, stringResource(R.string.cd_cancel), tint = c.accent, modifier = Modifier.size(12.dp))
            }
        }
        RowState.DONE -> Box(Modifier.size(48.dp).semantics { }, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.CheckCircleOutline, stringResource(R.string.cd_on_phone), tint = c.iconMuted, modifier = Modifier.size(24.dp))
        }
        RowState.FAILED -> IconButton(onClick = onDownload) {
            Icon(Icons.Rounded.ErrorOutline, stringResource(R.string.cd_retry), tint = c.accent, modifier = Modifier.size(24.dp))
        }
    }
}

// ---------------------------------------------------------------- Contrôles

/**
 * Sortie des champs de recherche demandée d'ailleurs : à l'ouverture de la vue d'un morceau, quand on
 * touche un résultat… Sinon le champ garde la main et Android rouvre le clavier au retour dans l'appli.
 */
object SearchFocus {
    val leave = kotlinx.coroutines.flow.MutableStateFlow(0)
    fun request() { leave.value++ }
}

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    sidePadding: androidx.compose.ui.unit.Dp = 20.dp,
) {
    val c = Melo.colors
    // Le champ ne prend la main qu'après un vrai toucher : au retour dans l'appli, Android redonne la main
    // à la fenêtre et Compose la passerait sinon au premier champ venu, ce qui rouvrirait le clavier tout seul
    var allowFocus by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun leave() { keyboard?.hide(); focusManager.clearFocus(force = true); allowFocus = false }
    // Appli mise de côté : on sort du champ, pour que le clavier ne revienne pas tout seul au retour
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP && focused) leave() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    // Ailleurs dans l'appli (vue d'un morceau ouverte, toucher sur un résultat…) : demande de sortie du champ
    val leaveRequests by SearchFocus.leave.collectAsState()
    LaunchedEffect(leaveRequests) { if (leaveRequests > 0 && focused) leave() }
    LaunchedEffect(allowFocus, focused) {
        // Toucher sans entrer dans le champ (défilement) : on referme la porte peu après
        if (allowFocus && !focused) { kotlinx.coroutines.delay(1_500); if (!focused) allowFocus = false }
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = sidePadding).height(42.dp).clip(RoundedCornerShape(12.dp))
            .background(c.surface).padding(horizontal = 12.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    allowFocus = true
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, color = c.textSecondary, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = c.text, fontSize = 17.sp),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // « Entrée » : on lance la recherche et on sort du champ (le clavier ne revient plus)
                keyboardActions = KeyboardActions(onSearch = { onSubmit(); leave() }, onDone = { onSubmit(); leave() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder }
                    .focusProperties { canFocus = allowFocus }
                    .onFocusChanged { f ->
                        focused = f.isFocused
                        if (!f.isFocused) allowFocus = false
                    },
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Cancel, stringResource(R.string.cd_clear), tint = c.iconMuted, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val c = Melo.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 36.dp).height(androidx.compose.foundation.layout.IntrinsicSize.Min).clip(RoundedCornerShape(10.dp))
            .background(c.surface).padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(8.dp))
                    .background(if (on) (if (c.isDark) androidx.compose.ui.graphics.Color(0xFF3A3A44) else androidx.compose.ui.graphics.Color.White) else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { onSelect(value) },
                contentAlignment = Alignment.Center,
            ) {
                // Une seule ligne, qui rapetisse avec un gros texte au lieu d'être coupée
                androidx.compose.foundation.text.BasicText(label, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 4.dp, vertical = 7.dp),
                    style = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (on) c.text else c.textSecondary),
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 14.sp, stepSize = 0.5.sp))
            }
        }
    }
}

@Composable
fun PillButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
) {
    val c = Melo.colors
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(12.dp))
            .background(if (filled) c.accent.copy(alpha = if (enabled) 1f else 0.4f) else c.surface)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (filled) c.onAccent else c.accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        // Bouton étroit (deux par ligne) : un libellé long rapetisse au lieu d'être coupé
        androidx.compose.foundation.text.BasicText(
            text, maxLines = 1, softWrap = false,
            style = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, fontWeight = if (filled) FontWeight.Bold else FontWeight.SemiBold,
                color = if (filled) c.onAccent else c.accent),
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 15.sp, stepSize = 0.5.sp),
        )
    }
}

@Composable
fun AvatarButton(onClick: () -> Unit, description: String) {
    IconButton(onClick = onClick) {
        Box(Modifier.size(34.dp).clip(CircleShape).background(Melo.colors.surface), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Settings, description, tint = Melo.colors.text, modifier = Modifier.size(20.dp))
        }
    }
}

/** Message d'état vide ou d'erreur, centré. */
@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = Melo.colors.iconMuted, modifier = Modifier.size(52.dp))
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Melo.colors.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Melo.colors.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        action()
    }
}
