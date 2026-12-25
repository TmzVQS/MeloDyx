package app.melo.ui.components

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.DropdownMenu as M3Menu
import androidx.compose.material3.DropdownMenuItem as M3MenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.MenuDefaults
import app.melo.R
import app.melo.ui.theme.LocalMelo
import app.melo.ui.theme.Melo
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * L'allure commune des applis : barres avec boutons ronds, feuilles qui montent du bas,
 * petites alertes, listes groupées, interrupteurs, coches et champs. Ces briques portent les noms de celles de Material :
 * dans ce paquet, elles les remplacent partout. Ne jamais importer androidx.compose.material3.Button, AlertDialog, TopAppBar…
 */

val SoftCurve = CubicBezierEasing(.32f, .72f, 0f, 1f)

/** Là où l'on se trouve : dans une barre (boutons ronds blancs), une carte (champs gris) ou les actions d'une fenêtre. */
internal val LocalInBar = compositionLocalOf { false }
internal val LocalInCard = compositionLocalOf { false }
internal enum class Actions { NONE, SHEET, ALERT, ALERT_CANCEL, ALERT_DANGER }
internal val LocalActions = compositionLocalOf { Actions.NONE }

// ---------------------------------------------------------------------- barres

/** Barre du haut : retour à gauche, titre centré, actions à droite. */
@Composable
fun TopAppBar(title: @Composable () -> Unit, modifier: Modifier = Modifier, navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}) {
    CompositionLocalProvider(LocalInBar provides true, LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)) {
        Layout(modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), content = {
            Row { navigationIcon() }
            Box(Modifier.semantics { heading() }, contentAlignment = Alignment.Center) { title() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
        }) { m, cons ->
            val w = cons.maxWidth; val gap = 8.dp.roundToPx()
            val side = Constraints(maxWidth = w)
            val l = m[0].measure(side); val r = m[2].measure(side)
            val t = m[1].measure(Constraints(maxWidth = (w - l.width - r.width - 2 * gap).coerceAtLeast(0)))
            val h = maxOf(44.dp.roundToPx(), l.height, r.height, t.height)
            // Centré dans l'écran, décalé seulement s'il toucherait un bouton
            val x = ((w - t.width) / 2).coerceIn(l.width + gap, maxOf(l.width + gap, w - r.width - gap - t.width))
            layout(w, h) { l.place(0, (h - l.height) / 2); t.place(x, (h - t.height) / 2); r.place(w - r.width, (h - r.height) / 2) }
        }
    }
}

/** Petit titre qui apparaît en haut quand le grand titre est sorti de l'écran. */
@Composable
fun MiniBar(text: String, visible: Boolean) {
    val c = MaterialTheme.colorScheme
    val a by animateFloatAsState(if (visible) 1f else 0f, tween(180), label = "titre")
    if (a > 0f) Box(Modifier.fillMaxWidth().alpha(a).background(c.background.copy(alpha = .96f))
        .drawBehind { drawLine(c.outlineVariant, Offset(0f, size.height), Offset(size.width, size.height), 1f) }.height(44.dp), contentAlignment = Alignment.Center) {
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

/** Bouton icône : rond et blanc dans une barre, nu ailleurs. */
@Composable
fun IconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    val bar = LocalInBar.current
    val src = remember { MutableInteractionSource() }
    Box(modifier.size(if (bar) 44.dp else 48.dp).press(src).then(if (bar) Modifier.shadow(3.dp, CircleShape, ambientColor = Color.Black.copy(.25f), spotColor = Color.Black.copy(.25f)).background(c.surfaceContainerLowest, CircleShape).border(.5.dp, c.outlineVariant, CircleShape) else Modifier.clip(CircleShape))
        .clip(CircleShape).clickable(src, androidx.compose.foundation.LocalIndication.current, enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else .3f), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalInBar provides false) { if (bar) Box(Modifier.size(22.dp), propagateMinConstraints = true) { content() } else content() }
    }
}

/** Petite croix grise des listes : discrète, mais 44 dp à toucher. */
@Composable
fun SoftClose(label: String, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(26.dp).background(c.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Close, label, Modifier.size(15.dp), tint = c.onSurfaceVariant) }
    }
}

/** Un peu plus petit sous le doigt. */
@Composable
internal fun Modifier.press(src: MutableInteractionSource): Modifier {
    val on by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (on) .96f else 1f, spring(stiffness = Spring.StiffnessMediumLow), label = "appui")
    return this.scale(s)
}

// ---------------------------------------------------------------------- boutons

@Composable
private fun Pill(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, bg: Color, fg: Color, height: Dp, pad: PaddingValues, weight: FontWeight = FontWeight.SemiBold, size: Int = 17, elevation: Dp = 0.dp, content: @Composable RowScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    Row(modifier.press(src).alpha(if (enabled) 1f else .4f).then(if (elevation > 0.dp) Modifier.shadow(elevation, shape) else Modifier).clip(shape).background(bg)
        .clickable(src, androidx.compose.foundation.LocalIndication.current, enabled, role = Role.Button, onClick = onClick).heightIn(min = height).padding(pad),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides fg, LocalTextStyle provides LocalTextStyle.current.copy(fontSize = size.sp, fontWeight = weight, textAlign = TextAlign.Center, lineHeight = (size + 4).sp)) { content() }
    }
}

private val PillPad = PaddingValues(horizontal = 20.dp, vertical = 8.dp)

/** Bouton principal : capsule pleine. */
@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    val a = LocalActions.current
    if (a != Actions.NONE) ActionButton(onClick, enabled, a, content)
    else Pill(onClick, modifier, enabled, c.primary, c.onPrimary, 48.dp, PillPad, content = content)
}

/** Bouton secondaire : capsule teintée. */
@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val p = MaterialTheme.colorScheme.primary
    val a = LocalActions.current
    if (a == Actions.SHEET) Pill(onClick, Modifier.fillMaxWidth(), enabled, p.copy(alpha = .13f), p, 52.dp, PillPad, content = content)
    else if (a != Actions.NONE) ActionButton(onClick, enabled, a, content)
    else Pill(onClick, modifier, enabled, p.copy(alpha = .13f), p, 48.dp, PillPad, content = content)
}

/** Petit bouton teinté (on voit qu'on peut appuyer : jamais un simple texte coloré). */
@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val p = MaterialTheme.colorScheme.primary
    val a = LocalActions.current
    if (a != Actions.NONE) ActionButton(onClick, enabled, a, content)
    else if (LocalInBar.current) Pill(onClick, modifier, enabled, p, MaterialTheme.colorScheme.onPrimary, 44.dp, PaddingValues(horizontal = 16.dp, vertical = 6.dp), size = 16, content = content)
    else Pill(onClick, modifier, enabled, p.copy(alpha = .11f), p, 40.dp, PaddingValues(horizontal = 16.dp, vertical = 6.dp), size = 15, content = content)
}

/** Bouton d'une fenêtre : toute la largeur ; la couleur dit ce qu'il fait. */
@Composable
private fun ActionButton(onClick: () -> Unit, enabled: Boolean, where: Actions, content: @Composable RowScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    val (bg, fg) = when (where) {
        Actions.ALERT_CANCEL -> c.surfaceContainerHigh to c.onSurface
        Actions.ALERT_DANGER -> c.error.copy(alpha = .14f) to c.error
        else -> c.primary to c.onPrimary
    }
    Pill(onClick, Modifier.fillMaxWidth(), enabled, bg, fg, if (where == Actions.SHEET) 52.dp else 48.dp, PaddingValues(horizontal = 12.dp, vertical = 6.dp), content = content)
}

// ---------------------------------------------------------------------- fenêtres

/** Fond et cellules d'une fenêtre : en sombre, un cran plus clair que l'écran derrière. */
@Composable
private fun SheetColors(content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    val m = Melo.colors
    if (!m.isDark) { content(); return }
    MaterialTheme(colorScheme = c.copy(background = Color(0xFF1C1C1E), surface = Color(0xFF1C1C1E), surfaceContainerLowest = Color(0xFF2C2C2E), surfaceContainerLow = Color(0xFF323235),
        surfaceContainer = Color(0xFF38383B), surfaceContainerHigh = Color(0xFF3A3A3D)), typography = MaterialTheme.typography) {
        CompositionLocalProvider(LocalMelo provides m.copy(background = Color(0xFF1C1C1E), surface = Color(0xFF2C2C2E), fill = Color(0xFF3A3A3D)), content = content)
    }
}

/**
 * Fenêtre : une feuille qui monte du bas, titre et croix en haut, bouton principal en bas sur toute la largeur.
 * Pour confirmer une seule chose, voir [Alert].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit = {}, title: @Composable () -> Unit = {}, text: (@Composable () -> Unit)? = null, dismissButton: (@Composable () -> Unit)? = null) = SheetColors {
    val c = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Fermeture refusée (connexion en cours) : la feuille remonte au lieu de rester ouverte sans se voir
    val dismiss: () -> Unit = { onDismissRequest(); scope.launch { delay(150); if (!state.isVisible) state.show() } }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = state, containerColor = c.background, contentColor = c.onBackground, tonalElevation = 0.dp, shape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp),
        scrimColor = Color.Black.copy(alpha = .38f), dragHandle = { Box(Modifier.padding(top = 7.dp, bottom = 4.dp).size(38.dp, 5.dp).background(c.surfaceContainerHighest, CircleShape)) }) {
        CompositionLocalProvider(LocalInCard provides false, LocalInBar provides false, LocalActions provides Actions.NONE, LocalTextStyle provides MaterialTheme.typography.bodyLarge) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).semantics { heading() }) {
                    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)) { title() }
                }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.size(40.dp).clip(CircleShape).background(c.surfaceContainerHigh).clickable(role = Role.Button) { scope.launch { state.hide(); dismiss() } }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.cd_close), Modifier.size(20.dp), tint = c.onSurfaceVariant)
                }
            }
            if (text != null) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                // Hauteur bornée : un contenu qui défile déjà de lui-même reste permis ici
                Box(Modifier.fillMaxWidth().heightIn(max = 3000.dp)) { text() }
            }
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CompositionLocalProvider(LocalActions provides Actions.SHEET) { confirmButton() }
                dismissButton?.invoke()
            }
        }
    }
}

/** Petite question au milieu de l'écran. [danger] : l'action efface quelque chose. */
@Composable
fun Alert(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, title: @Composable () -> Unit, text: (@Composable () -> Unit)? = null, dismissButton: (@Composable () -> Unit)? = null, danger: Boolean = false) = SheetColors {
    val c = MaterialTheme.colorScheme
    Dialog(onDismissRequest) {
        Column(Modifier.widthIn(max = 320.dp).fillMaxWidth().clip(RoundedCornerShape(34.dp)).background(c.surfaceContainerLowest).padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp)) {
            CompositionLocalProvider(LocalContentColor provides c.onSurface, LocalInCard provides true, LocalInBar provides false) {
                Box(Modifier.padding(horizontal = 8.dp).semantics { heading() }) { CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold)) { title() } }
                if (text != null) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(top = 8.dp)) {
                    CompositionLocalProvider(LocalContentColor provides c.onSurfaceVariant, LocalTextStyle provides MaterialTheme.typography.bodyMedium) { Box(Modifier.fillMaxWidth().heightIn(max = 3000.dp)) { text() } }
                }
                Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (dismissButton != null) CompositionLocalProvider(LocalActions provides Actions.ALERT_CANCEL) { Box(Modifier.weight(1f)) { dismissButton() } }
                    CompositionLocalProvider(LocalActions provides if (danger) Actions.ALERT_DANGER else Actions.ALERT) { Box(Modifier.weight(1f)) { confirmButton() } }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- listes groupées

/** Lignes l'une sous l'autre, séparées par un trait fin en retrait. */
@Composable
fun Grouped(modifier: Modifier = Modifier, inset: Dp = 16.dp, content: @Composable () -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val ys = remember { ArrayList<Int>() }
    Layout(content, modifier.fillMaxWidth().drawWithContent {
        drawContent()
        for (y in ys) drawLine(line, Offset(inset.toPx(), y.toFloat()), Offset(size.width, y.toFloat()), 1f)
    }) { m, cons ->
        val p = m.map { it.measure(cons.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
        ys.clear(); var y = 0
        p.forEach { if (it.height > 0) { if (y > 0) ys += y; y += it.height } }
        layout(cons.maxWidth, y) { var t = 0; p.forEach { it.place(0, t); t += it.height } }
    }
}

/** Ligne d'une longue liste (LazyColumn) qui dessine sa part de la carte : coins arrondis en haut de la première, en bas de la dernière. */
@Composable
fun GroupRow(first: Boolean, last: Boolean, inset: Dp = 16.dp, side: Dp = 16.dp, onClick: (() -> Unit)? = null, padding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp), content: @Composable RowScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    val r = 22.dp
    val shape = RoundedCornerShape(if (first) r else 0.dp, if (first) r else 0.dp, if (last) r else 0.dp, if (last) r else 0.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = side).clip(shape).background(c.surfaceContainerLowest)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .drawBehind { if (!first) drawLine(c.outlineVariant, Offset(inset.toPx(), 0f), Offset(size.width, 0f), 1f) }
        .heightIn(min = 52.dp).padding(padding), verticalAlignment = Alignment.CenterVertically, content = content)
}

/** Choix unique : une carte de lignes, la coche à droite de celle qui est choisie. */
@Composable
fun <T> Choices(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, detail: (T) -> String? = { null }, onSelect: (T) -> Unit) {
    val c = MaterialTheme.colorScheme
    Grouped(modifier.clip(RoundedCornerShape(22.dp)).background(c.surfaceContainerLowest)) {
        options.forEach { (v, l) ->
            Row(Modifier.fillMaxWidth().selectable(v == selected, role = Role.RadioButton) { onSelect(v) }.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(l)
                    detail(v)?.let { Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.onSurfaceVariant) }
                }
                if (v == selected) Icon(Icons.Rounded.Check, null, Modifier.size(22.dp), tint = c.primary) else Spacer(Modifier.width(22.dp))
            }
        }
    }
}

@Composable
fun HorizontalDivider(modifier: Modifier = Modifier, color: Color = Melo.colors.separator) = Box(modifier.fillMaxWidth().height(.5.dp).background(color))

// ---------------------------------------------------------------------- choix et champs

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    val x by animateFloatAsState(if (checked) 1f else 0f, tween(260, easing = SoftCurve), label = "interrupteur")
    val bg by animateColorAsState(if (checked) c.primary else c.surfaceContainerHighest, tween(220), label = "fond")
    Box(modifier.then(if (onCheckedChange != null) Modifier.toggleable(checked, remember { MutableInteractionSource() }, null, enabled, Role.Switch, onCheckedChange) else Modifier).minimumInteractiveComponentSize().alpha(if (enabled) 1f else .4f)
        .size(64.dp, 28.dp).drawBehind {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(bg, cornerRadius = r)
            val p = 2.dp.toPx(); val w = 38.dp.toPx()
            drawRoundRect(Color.White, Offset(p + (size.width - w - 2 * p) * x, p), Size(w, size.height - 2 * p), CornerRadius(size.height / 2 - p))
        })
}

/** Case ronde des listes. */
@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    val s by animateFloatAsState(if (checked) 1f else 0f, spring(.6f, 700f), label = "coche")
    Box(modifier.then(if (onCheckedChange != null) Modifier.size(44.dp).clip(CircleShape).toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange) else Modifier), contentAlignment = Alignment.Center) {
        Box(Modifier.size(25.dp).then(if (checked) Modifier.background(c.primary, CircleShape) else Modifier.border(1.7.dp, c.outline, CircleShape)), contentAlignment = Alignment.Center) {
            if (s > 0f) Icon(Icons.Rounded.Check, null, Modifier.size(17.dp).scale(s), tint = c.onPrimary)
        }
    }
}

@Composable
private fun Chip(onClick: () -> Unit, bg: Color, fg: Color, modifier: Modifier, on: Boolean?, label: @Composable () -> Unit, leading: (@Composable () -> Unit)?, trailing: (@Composable () -> Unit)?) {
    val src = remember { MutableInteractionSource() }
    Row(modifier.padding(vertical = 4.dp).press(src).clip(RoundedCornerShape(50)).background(bg)
        .then(if (on != null) Modifier.selectable(on, src, androidx.compose.foundation.LocalIndication.current, role = Role.Checkbox, onClick = onClick) else Modifier.clickable(src, androidx.compose.foundation.LocalIndication.current, role = Role.Button, onClick = onClick))
        .heightIn(min = 38.dp).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CompositionLocalProvider(LocalContentColor provides fg, LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)) {
            leading?.let { Box(Modifier.sizeIn(maxWidth = 18.dp, maxHeight = 18.dp)) { it() } }; label(); trailing?.let { Box(Modifier.sizeIn(maxWidth = 18.dp, maxHeight = 18.dp)) { it() } }
        }
    }
}

@Composable
private fun chipBack() = MaterialTheme.colorScheme.let { if (LocalInCard.current) it.surfaceContainerHigh else it.surfaceContainerLowest }

@Composable
fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    Chip(onClick, if (selected) c.primary else chipBack(), if (selected) c.onPrimary else c.onSurface, modifier, selected, label, leadingIcon, trailingIcon)
}

@Composable
fun AssistChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) =
    Chip(onClick, chipBack(), MaterialTheme.colorScheme.onSurface, modifier, null, label, leadingIcon, trailingIcon)

/** Forme donnée aux champs de recherche : capsule grise. */
val SearchShape: Shape = RoundedCornerShape(28.dp)

/** Champ : nom au-dessus, fond blanc arrondi (gris dans une carte). Avec [SearchShape] : champ de recherche. */
@Composable
fun OutlinedTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, label: (@Composable () -> Unit)? = null, placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null, suffix: (@Composable () -> Unit)? = null, supportingText: (@Composable () -> Unit)? = null, isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None, keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false, minLines: Int = 1, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE, shape: Shape = RoundedCornerShape(14.dp)) {
    val c = MaterialTheme.colorScheme
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val gray = shape == SearchShape || LocalInCard.current
    val style = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface)
    BasicTextField(value, onValueChange, modifier, enabled, textStyle = style, cursorBrush = SolidColor(c.primary), visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, singleLine = singleLine, minLines = minLines, maxLines = maxLines, interactionSource = src) { inner ->
        Column {
            val small = LocalTextStyle.current.copy(fontSize = 13.sp, lineHeight = 17.sp)
            if (label != null) CompositionLocalProvider(LocalContentColor provides c.onSurfaceVariant, LocalTextStyle provides small) { Box(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp)) { label() } }
            Row(Modifier.fillMaxWidth().clip(shape).background(if (gray) c.surfaceContainerHigh else c.surfaceContainerLowest)
                .then(if (isError || focused) Modifier.border(2.dp, if (isError) c.error else c.primary, shape) else Modifier)
                .heightIn(min = 48.dp).padding(start = if (leadingIcon != null) 14.dp else 16.dp, end = if (trailingIcon != null) 2.dp else 16.dp),
                verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top) {
                CompositionLocalProvider(LocalContentColor provides c.onSurfaceVariant) {
                    if (leadingIcon != null) { Box(Modifier.size(20.dp), propagateMinConstraints = true) { leadingIcon() }; Spacer(Modifier.width(9.dp)) }
                    Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                        if (value.isEmpty() && placeholder != null) CompositionLocalProvider(LocalTextStyle provides style.copy(color = c.onSurfaceVariant)) { placeholder() }
                        inner()
                    }
                    suffix?.invoke(); trailingIcon?.invoke()
                }
            }
            if (supportingText != null) CompositionLocalProvider(LocalContentColor provides if (isError) c.error else c.onSurfaceVariant, LocalTextStyle provides small) { Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 5.dp)) { supportingText() } }
        }
    }
}

/** Champ d'un nom : le texte de départ est sélectionné, prêt à être remplacé. */
@Composable
fun NameField(value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, label: String) {
    val c = MaterialTheme.colorScheme
    BasicTextField(value, onValueChange, Modifier.fillMaxWidth(), singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary)) { inner ->
        Column {
            Text(label, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp), color = c.onSurfaceVariant, fontSize = 13.sp, lineHeight = 17.sp)
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (LocalInCard.current) c.surfaceContainerHigh else c.surfaceContainerLowest)
                .border(2.dp, c.primary, RoundedCornerShape(14.dp)).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp)) { inner() }
        }
    }
}

/** Coche d'une ligne à choix unique. */
@Composable
fun RadioButton(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier) =
    Checkbox(selected, if (onClick != null) ({ onClick() }) else null, modifier)


// ---------------------------------------------------------------------- menus

/** Menu « ••• » : carte arrondie, dessin à droite du texte. */
@Composable
fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, offset: DpOffset = DpOffset(0.dp, 4.dp), content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    M3Menu(expanded, onDismissRequest, modifier, offset, shape = RoundedCornerShape(22.dp), shadowElevation = 14.dp, tonalElevation = 0.dp,
        containerColor = if (Melo.colors.isDark) c.surfaceContainerHigh else c.surfaceContainerLowest) {
        CompositionLocalProvider(LocalInBar provides false, LocalInCard provides true) { content() }
    }
}

@Composable
fun DropdownMenuItem(text: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier, leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true, danger: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val fg = if (danger) c.error else c.onSurface
    M3MenuItem(text = { CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 16.sp, lineHeight = 22.sp)) { Box(Modifier.widthIn(min = 170.dp)) { text() } } },
        onClick = onClick, modifier = modifier, enabled = enabled, trailingIcon = (trailingIcon ?: leadingIcon)?.let { i -> { Box(Modifier.size(21.dp), propagateMinConstraints = true) { i() } } },
        colors = MenuDefaults.itemColors(textColor = fg, trailingIconColor = fg), contentPadding = PaddingValues(horizontal = 18.dp))
}

// ---------------------------------------------------------------------- pages

/** Barre d'une fenêtre en plein écran : croix ronde, titre centré, bouton principal à droite. */
@Composable
fun DialogBar(title: String, onClose: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    // Fenêtre plein écran : heure et icônes du téléphone lisibles sur son fond
    val view = LocalView.current; val dark = Melo.colors.isDark
    SideEffect {
        (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.cd_close)) } }, actions = actions)
}

/** Bouton « retour » rond d'une page. */
@Composable
fun BackButton(onBack: () -> Unit) = IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.cd_back)) }

/**
 * Page ou onglet : grand titre en tête de liste, qui devient un petit titre centré quand on descend. Avec [onBack], le
 * bouton retour et les [actions] restent toujours en haut. [bigTitle] à faux : la page dessine elle-même son en-tête
 * (pochette). [overlay] : barre qui remplace celle du haut (sélection de plusieurs morceaux).
 */
@Composable
fun Page(title: String, bottomPadding: Dp, onBack: (() -> Unit)? = null, state: LazyListState = rememberLazyListState(), bigTitle: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {}, overlay: (@Composable () -> Unit)? = null, content: LazyListScope.() -> Unit) {
    val c = Melo.colors
    val limit = with(LocalDensity.current) { (if (bigTitle) 46.dp else 270.dp).toPx() }
    val far by remember(state, limit) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > limit } }
    val moved by remember(state) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 8 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(top = if (onBack != null) 60.dp else 0.dp, bottom = bottomPadding)) {
            if (bigTitle) item(key = "page-title") { LargeTitle(title) { if (onBack == null) actions() } }
            content()
        }
        if (overlay != null) overlay()
        else if (onBack == null) MiniBar(title, far)
        else {
            val back by animateFloatAsState(if (moved) 1f else 0f, tween(180), label = "barre")
            val text by animateFloatAsState(if (far) 1f else 0f, tween(180), label = "titre")
            Box(Modifier.fillMaxWidth().drawBehind {
                if (back > 0f) {
                    drawRect(c.background.copy(alpha = .95f * back))
                    drawLine(c.separator.copy(alpha = c.separator.alpha * back), Offset(0f, size.height), Offset(size.width, size.height), 1f)
                }
            }) {
                TopAppBar(title = { if (text > 0f) Text(title, Modifier.alpha(text), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { BackButton(onBack) }, actions = actions)
            }
        }
    }
}

/** Glissement entre deux écrans : vers la gauche quand on avance, vers la droite quand on revient, fondu entre onglets. */
@Composable
fun <T> ScreenSlide(target: T, depth: (T) -> Int, key: (T) -> Any? = { it }, content: @Composable (T) -> Unit) {
    AnimatedContent(target, contentKey = key, label = "écran", transitionSpec = {
        val d = depth(targetState) - depth(initialState)
        when {
            d > 0 -> (slideInHorizontally(tween(340, easing = SoftCurve)) { it } togetherWith slideOutHorizontally(tween(340, easing = SoftCurve)) { -it / 4 }).apply { targetContentZIndex = 1f }
            d < 0 -> (slideInHorizontally(tween(320, easing = SoftCurve)) { -it / 4 } togetherWith slideOutHorizontally(tween(320, easing = SoftCurve)) { it }).apply { targetContentZIndex = -1f }
            else -> fadeIn(tween(160)) togetherWith fadeOut(tween(120))
        }
    }) { s -> Box(Modifier.fillMaxSize().background(Melo.colors.background)) { content(s) } }
}

// ---------------------------------------------------------------------- pièces des listes

/** Forme de la part de carte dessinée par une ligne d'une longue liste. */
fun rowShape(first: Boolean, last: Boolean): Shape = 22.dp.let { r -> RoundedCornerShape(if (first) r else 0.dp, if (first) r else 0.dp, if (last) r else 0.dp, if (last) r else 0.dp) }

/** Carte arrondie, sans contour ; cliquable si [onClick]. */
@Composable
fun Card(modifier: Modifier = Modifier, color: Color = Melo.colors.surface, onClick: (() -> Unit)? = null, padding: PaddingValues = PaddingValues(16.dp), content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(color).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(padding)) {
        CompositionLocalProvider(LocalInCard provides true) { content() }
    }
}

/** Carte dont chaque ligne est séparée par un trait fin (menus, réglages). */
@Composable
fun MenuCard(modifier: Modifier = Modifier, inset: Dp = 64.dp, content: @Composable () -> Unit) =
    Grouped(modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(22.dp)).background(Melo.colors.surface), inset) {
        CompositionLocalProvider(LocalInCard provides true) { content() }
    }

/** Pastille : icône blanche sur un carré arrondi de couleur. */
@Composable
fun IconBadge(icon: ImageVector, tint: Color, size: Dp = 34.dp) {
    val top = lerp(tint, Color.White, .16f)
    Box(Modifier.size(size).clip(RoundedCornerShape(26)).background(Brush.verticalGradient(listOf(top, tint))), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(size * 0.6f))
    }
}

/** Couleurs des pastilles d'icône. */
object Tints {
    val red = Color(0xFFD93A55); val orange = Color(0xFFC96A12); val green = Color(0xFF248A4A); val blue = Color(0xFF1F6FDB)
    val violet = Color(0xFF6B4FD8); val teal = Color(0xFF0E8482); val pink = Color(0xFFC0307F); val gray = Color(0xFF6E6E76)
}

/** Chevron gris des lignes qui ouvrent un écran. */
@Composable
fun Chevron() = Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Melo.colors.iconMuted)

/** Ligne de menu : pastille, titre, sous-titre, flèche. */
@Composable
fun MenuRow(icon: ImageVector, tint: Color, title: String, subtitle: String? = null, value: String? = null, highlight: Boolean = false, trailing: @Composable () -> Unit = { Chevron() }, onClick: () -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBadge(icon, tint)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 17.sp, lineHeight = 23.sp)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, lineHeight = 17.sp, color = if (highlight) c.accent else c.textSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (value != null) Text(value, color = c.textSecondary, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
        Spacer(Modifier.width(6.dp)); trailing()
    }
}
