package app.melo.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.melo.R
import app.melo.ui.theme.Melo

/** Choix « Grille | Liste » au-dessus d'une liste d'albums ou de playlists (le choix est gardé). */
@Composable
fun CoversToggle(asList: Boolean, onChange: (Boolean) -> Unit) {
    val c = Melo.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
        Row(Modifier.clip(RoundedCornerShape(50)).background(c.fill).padding(3.dp)) {
            listOf(false to (Icons.Rounded.GridView to R.string.show_grid_short), true to (Icons.AutoMirrored.Rounded.ViewList to R.string.show_list_short))
                .forEach { (list, info) ->
                    val on = list == asList
                    Row(Modifier.clip(RoundedCornerShape(50)).background(if (!on) Color.Transparent else if (c.isDark) Color(0xFF636366) else Color.White)
                        .selectable(on, role = Role.RadioButton) { if (!on) onChange(list) }.heightIn(min = 38.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(info.first, null, tint = if (on) c.text else c.textSecondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(info.second), fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (on) c.text else c.textSecondary)
                    }
                }
        }
    }
}

/** Ligne à pochette d'une liste groupée (album, playlist, dossier, artiste) : pochette, nom, détail, chevron. */
@Composable
fun CoverRow(first: Boolean, last: Boolean, title: String, onClick: () -> Unit, inset: Dp = 86.dp, value: String? = null, color: Color = Melo.colors.text, chevron: Boolean = true,
    art: @Composable () -> Unit, subtitle: @Composable () -> Unit = {}) {
    val c = Melo.colors
    Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(rowShape(first, last)).background(c.surface).clickable(onClick = onClick)
        .drawBehind { if (!first) drawLine(c.separator, Offset(inset.toPx(), 0f), Offset(size.width, 0f), 1f) }
        .heightIn(min = 60.dp).padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        art()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, lineHeight = 22.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle()
        }
        if (value != null) Text(value, color = c.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 6.dp))
        if (chevron) Chevron()
    }
}

/**
 * Albums ou playlists : en grille de pochettes (2 par ligne) ou en liste (une par ligne).
 * [art] dessine la pochette à la taille donnée.
 */
fun <T> LazyListScope.covers(
    list: List<T>,
    asList: Boolean,
    key: (T) -> Any,
    art: @Composable (T, Dp, Modifier) -> Unit,
    title: (T) -> String,
    subtitle: @Composable (T) -> Unit,
    titleLines: Int = 1,
    onClick: (T) -> Unit,
) {
    if (asList) itemsIndexed(list, key = { _, t -> "l-" + key(t) }) { i, item ->
        CoverRow(i == 0, i == list.lastIndex, title(item), { onClick(item) }, art = { art(item, 56.dp, Modifier.size(56.dp)) }) { subtitle(item) }
    } else items(list.chunked(2), key = { row -> "g-" + key(row.first()) }) { row ->
        val c = Melo.colors
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            row.forEach { item ->
                Column(Modifier.weight(1f).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).clickable { onClick(item) }) {
                    art(item, 170.dp, Modifier.fillMaxWidth().aspectRatio(1f))
                    Spacer(Modifier.height(7.dp))
                    Text(title(item), fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                        maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                    subtitle(item)
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}
