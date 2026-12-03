package com.lightreader.ui.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import kotlin.math.abs

/** 双指距离累计变化超过 6% 才缩放；单指纵向手势交回原列表，横向手势仅在放大后消费。 */
internal suspend fun PointerInputScope.detectComicTransforms(
    enlarged: () -> Boolean,
    onTransform: (Float, Offset, Offset) -> Unit,
) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    var multiple = false
    var scaling = false
    var accumulatedZoom = 1f
    var distance = Offset.Zero
    var horizontal = false
    var vertical = false
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val count = event.changes.count { it.pressed }
        if (count >= 2) {
            multiple = true
            val factor = event.calculateZoom()
            accumulatedZoom *= factor
            if (!scaling && abs(accumulatedZoom - 1f) >= 0.06f) {
                scaling = true
                onTransform(accumulatedZoom, Offset.Zero, event.calculateCentroid())
            } else if (scaling) {
                onTransform(factor, event.calculatePan(), event.calculateCentroid())
            }
            event.changes.forEach { it.consume() }
        } else if (multiple) {
            // 双指抬起过程中不把剩余一指误判成点击翻页或甩动。
            event.changes.forEach { it.consume() }
        } else if (enlarged() && count == 1) {
            val pan = event.calculatePan()
            distance += pan
            if (!horizontal && !vertical && distance.getDistance() > viewConfiguration.touchSlop) {
                horizontal = abs(distance.x) > abs(distance.y)
                vertical = !horizontal
            }
            if (horizontal) {
                onTransform(1f, Offset(pan.x, 0f), event.calculateCentroid())
                event.changes.forEach { it.consume() }
            }
        }
    } while (event.changes.any { it.pressed })
}
