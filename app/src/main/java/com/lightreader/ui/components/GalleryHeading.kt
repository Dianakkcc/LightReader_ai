package com.lightreader.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** Small vector engraving: no bitmap allocation, animation or touch interception. */
@Composable
fun GalleryHeading(title: String, caption: String, modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.primary
    Column(modifier.fillMaxWidth().padding(top = 24.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            Canvas(Modifier.padding(start = 12.dp).size(68.dp, 84.dp)) {
                val center = Offset(size.width * .5f, size.height * .48f)
                repeat(7) { i -> drawCircle(ink.copy(alpha = .65f), size.width * (.13f + i * .049f), center, style = Stroke(1.dp.toPx())) }
                drawLine(ink, Offset(0f, size.height * .88f), Offset(size.width, size.height * .88f), 1.dp.toPx())
                drawLine(ink, Offset(size.width * .5f, 0f), Offset(size.width * .5f, size.height), .6.dp.toPx())
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
