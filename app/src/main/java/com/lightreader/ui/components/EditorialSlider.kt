package com.lightreader.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

/** Keep Material's keyboard, accessibility and stepped-value handling with a fine printed track. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorialSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
) {
    val ink = MaterialTheme.colorScheme.primary
    val paper = MaterialTheme.colorScheme.surface
    Slider(value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange, steps = steps, modifier = modifier.heightIn(min = 48.dp),
        thumb = { Box(Modifier.size(16.dp).background(paper, CircleShape).border(2.dp, ink, CircleShape)) },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(2.dp)) {
                val fraction = ((state.value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
                drawLine(ink.copy(alpha = .18f), Offset.Zero, Offset(size.width, 0f), 2.dp.toPx())
                drawLine(ink, Offset.Zero, Offset(size.width * fraction, 0f), 2.dp.toPx())
            }
        })
}
