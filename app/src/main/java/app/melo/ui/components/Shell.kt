package app.melo.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.melo.R
import app.melo.Tab
import app.melo.ui.theme.Melo

/* La barre d'onglets flottante (téléphone), la colonne de gauche (grand écran), et le verre dépoli qui va avec. */

private val Tab.icon: ImageVector get() = when (this) {
    Tab.HOME -> Icons.Rounded.Home; Tab.LIBRARY -> Icons.Rounded.LibraryMusic; Tab.DOWNLOADS -> Icons.Rounded.Download; Tab.SEARCH -> Icons.Rounded.Search
}

private val Tab.label: Int get() = when (this) {
    Tab.HOME -> R.string.tab_home; Tab.LIBRARY -> R.string.tab_library; Tab.DOWNLOADS -> R.string.tab_downloads; Tab.SEARCH -> R.string.tab_search
}

private val canBlur = android.os.Build.VERSION.SDK_INT >= 31

/** Ce qui se voit à travers le verre, et où il est posé dans la fenêtre. */
class GlassSource(internal val layer: GraphicsLayer) { internal var at by mutableStateOf(Offset.Zero) }

@Composable
fun rememberGlassSource(): GlassSource { val l = rememberGraphicsLayer(); return remember(l) { GlassSource(l) } }

fun Modifier.glassSource(s: GlassSource): Modifier = if (!canBlur) this else onGloballyPositioned { s.at = it.positionInRoot() }.drawWithContent {
    s.layer.record { this@drawWithContent.drawContent() }
    drawLayer(s.layer)
}

/** Verre dépoli : le contenu derrière, flouté (Android 12 et plus), sous un voile de la couleur des cartes. */
@Composable
fun Modifier.glass(source: GlassSource, shape: Shape): Modifier {
    val dark = Melo.colors.isDark
    val veil = if (dark) Color(0xFF28282B) else Color.White
    val blur = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }
    return shadow(14.dp, shape, ambientColor = Color.Black.copy(.35f), spotColor = Color.Black.copy(.35f)).clip(shape)
        .onGloballyPositioned { at = it.positionInRoot() }
        .drawBehind {
            if (canBlur) {
                val r = 18.dp.toPx()
                val d = source.at - at
                blur.renderEffect = BlurEffect(r, r, TileMode.Clamp)
                blur.record { translate(d.x, d.y) { drawLayer(source.layer) } }
                drawRect(if (dark) Color.Black else Color.White); drawLayer(blur)
            }
            drawRect(veil.copy(alpha = if (canBlur) .82f else .97f))
        }
        .border(.5.dp, if (dark) Color.White.copy(alpha = .14f) else Color.Black.copy(alpha = .06f), shape)
}

@Composable
private fun Count(n: Int, modifier: Modifier) {
    if (n <= 0) return
    Box(modifier.heightIn(min = 18.dp).widthIn(min = 18.dp).clip(CircleShape).background(Color(0xFFD70015)).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
        Text(if (n > 99) "99+" else "$n", color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RowScope.TabItem(t: Tab, on: Boolean, count: Int, onClick: () -> Unit) {
    val c = Melo.colors
    val src = remember { MutableInteractionSource() }
    val alone = t == Tab.SEARCH
    val bg by animateColorAsState(when { !on -> Color.Transparent; alone -> c.accent; else -> Color(0xFF767680).copy(alpha = if (c.isDark) .30f else .13f) }, label = "onglet")
    val fg = when { !on -> c.text; alone -> c.onAccent; else -> c.accent }
    Box(Modifier.weight(1f).fillMaxHeight().press(src).clip(RoundedCornerShape(50)).background(bg).selectable(on, src, null, role = Role.Tab, onClick = onClick), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(t.icon, null, Modifier.size(24.dp), tint = fg)
            // Un libellé long (« Téléchargements ») rapetisse au lieu d'être coupé
            BasicText(stringResource(t.label), maxLines = 1, softWrap = false, style = TextStyle(color = fg, fontWeight = FontWeight.SemiBold),
                autoSize = TextAutoSize.StepBased(minFontSize = 5.sp, maxFontSize = 11.sp, stepSize = .5.sp), modifier = Modifier.height(15.dp))
        }
        Count(count, Modifier.align(Alignment.TopCenter).offset(x = 15.dp, y = 4.dp))
    }
}

/** Barre flottante : trois onglets dans une capsule, la recherche à part. */
@Composable
fun FloatingTabs(tab: Tab, activeDownloads: Int, source: GlassSource, modifier: Modifier = Modifier, onSelect: (Tab) -> Unit) {
    Row(modifier.widthIn(max = 520.dp).fillMaxWidth().height(62.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1f).fillMaxHeight().glass(source, RoundedCornerShape(50)).padding(4.dp)) {
            listOf(Tab.HOME, Tab.LIBRARY, Tab.DOWNLOADS).forEach { t -> TabItem(t, tab == t, if (t == Tab.DOWNLOADS) activeDownloads else 0) { onSelect(t) } }
        }
        Row(Modifier.width(76.dp).fillMaxHeight().glass(source, RoundedCornerShape(50)).padding(4.dp)) { TabItem(Tab.SEARCH, tab == Tab.SEARCH, 0) { onSelect(Tab.SEARCH) } }
    }
}

/** Grand écran (tablette, pliant ouvert) : les onglets dans une colonne à gauche. */
@Composable
fun SideTabs(tab: Tab, activeDownloads: Int, onSelect: (Tab) -> Unit) {
    val c = Melo.colors
    Column(Modifier.fillMaxHeight().width(232.dp).background(if (c.isDark) Color(0xFF161618) else Color(0xFFF7F7FA)).statusBarsPadding().padding(horizontal = 12.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.app_name), color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 12.dp, bottom = 12.dp))
        listOf(Tab.HOME, Tab.LIBRARY, Tab.SEARCH, Tab.DOWNLOADS).forEach { t ->
            val on = tab == t
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) c.fill else Color.Transparent)
                .selectable(on, role = Role.Tab) { onSelect(t) }.heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(t.icon, null, Modifier.size(23.dp), tint = c.accent); Spacer(Modifier.width(12.dp))
                Text(stringResource(t.label), color = c.text, fontSize = 16.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
                if (t == Tab.DOWNLOADS && activeDownloads > 0) Text("$activeDownloads", color = c.textSecondary)
            }
        }
    }
}

/** Message court : une capsule posée au-dessus de la barre. */
@Composable
fun Message(text: String, action: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    val c = Melo.colors
    Row(modifier.padding(horizontal = 16.dp).widthIn(max = 480.dp).shadow(12.dp, RoundedCornerShape(26.dp)).clip(RoundedCornerShape(26.dp)).background(if (c.isDark) Color(0xFF3F3F43) else Color.White)
        .heightIn(min = 52.dp).padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = c.text, fontSize = 15.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.clip(RoundedCornerShape(50)).background(c.accent.copy(alpha = .12f)).clickable(role = Role.Button, onClick = onAction).heightIn(min = 44.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
            Text(action, color = c.accent, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
    }
}
