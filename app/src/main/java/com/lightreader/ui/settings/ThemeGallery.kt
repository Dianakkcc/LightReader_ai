package com.lightreader.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.lightreader.R
import com.lightreader.core.util.AppStrings
import com.lightreader.ui.theme.*

@Composable
internal fun ThemeGallery(selected: AppPalette, onSelect: (AppPalette) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(AppStrings.get(R.string.palette_intro), style = MaterialTheme.typography.titleLarge)
        Text(AppStrings.get(R.string.palette_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        galleryPalettes.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { palette ->
                    val chosen = selected == palette
                    val colors = paletteSwatches(palette)
                    val preview = appColorScheme(palette, false)
                    Surface(shape = RoundedCornerShape(10.dp), color = preview.surface,
                        border = BorderStroke(if(chosen) 2.dp else 1.dp, if(chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.weight(1f).selectable(chosen, role = Role.RadioButton, onClick = { onSelect(palette) })) {
                        Column {
                            Canvas(Modifier.fillMaxWidth().height(88.dp).padding(12.dp)) {
                                val w = size.width; val h = size.height
                                drawCircle(colors[1], h * .37f, Offset(w * .77f, h * .36f))
                                drawRect(colors[0], Offset(0f, h * .08f), Size(w * .34f, h * .84f))
                                drawRect(colors[2], Offset(w * .4f, h * .35f), Size(w * .27f, h * .57f))
                                drawLine(colors[3], Offset(w * .05f, h * .3f), Offset(w * .28f, h * .3f), 2.dp.toPx())
                                drawLine(colors[0], Offset(w * .73f, h * .78f), Offset(w, h * .78f), 2.dp.toPx())
                            }
                            Column(Modifier.padding(start = 12.dp, end = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(palette.label, color = preview.onSurface, style = MaterialTheme.typography.titleSmall)
                                val note = when(palette) {
                                    AppPalette.DOPAMINE -> R.string.palette_dopamine_note
                                    AppPalette.MORANDI -> R.string.palette_morandi_note
                                    AppPalette.ABYSS -> R.string.palette_abyss_note
                                    else -> R.string.palette_classic_note
                                }
                                Text(AppStrings.get(note), color = preview.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                Text(if(chosen) "✓ " + AppStrings.get(R.string.palette_selected) else "○", color = preview.primary, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
