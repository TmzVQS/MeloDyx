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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
        Row(Modifier.clip(RoundedCornerShape(50)).background(c.separator.copy(alpha = 0.35f)).padding(3.dp)) {
            listOf(false to (Icons.Rounded.GridView to R.string.show_grid_short), true to (Icons.AutoMirrored.Rounded.ViewList to R.string.show_list_short))
                .forEach { (list, info) ->
                    val selected = list == asList
                    Row(Modifier.clip(RoundedCornerShape(50)).background(if (selected) c.accent else Color.Transparent)
                        .clickable { if (!selected) onChange(list) }.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(info.first, null, tint = if (selected) Color.White else c.textSecondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        androidx.compose.material3.Text(stringResource(info.second), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                            color = if (selected) Color.White else c.textSecondary)
                    }
                }
        }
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
    if (asList) items(list, key = { "l-" + key(it) }) { item ->
        val c = Melo.colors
        Column(Modifier.fillMaxWidth().clickable { onClick(item) }.padding(start = 20.dp)) {
            Row(Modifier.height(72.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                art(item, 56.dp, Modifier.size(56.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    androidx.compose.material3.Text(title(item), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    subtitle(item)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.iconMuted, modifier = Modifier.size(22.dp))
            }
            HorizontalDivider(thickness = 0.5.dp, color = c.separator)
        }
    } else items(list.chunked(2), key = { row -> "g-" + key(row.first()) }) { row ->
        val c = Melo.colors
        Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            row.forEach { item ->
                Column(Modifier.weight(1f).clickable { onClick(item) }) {
                    art(item, 170.dp, Modifier.fillMaxWidth().aspectRatio(1f))
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.material3.Text(title(item), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                        maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                    subtitle(item)
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}
