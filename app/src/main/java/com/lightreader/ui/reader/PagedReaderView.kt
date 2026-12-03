package com.lightreader.ui.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop

/** Fixed-layout reader. The pager lays out neighbouring spreads before they enter the viewport. */
@Composable
fun PagedReaderView(
    pageIndex: Int,
    pageCount: Int,
    dualPage: Boolean,
    background: Color,
    loadPage: suspend (pageIndex: Int, targetWidth: Int, maxHeight: Int) -> Bitmap?,
    onGoToPage: (Int) -> Unit,
    onTapCenter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.background(background)) {
        if (pageCount <= 0) return@BoxWithConstraints
        val density = LocalDensity.current
        val containerWidthPx = with(density) { maxWidth.toPx() }
        val containerHeightPx = with(density) { maxHeight.roundToPx() }
        val spread = if (dualPage && containerWidthPx >= 700f) 2 else 1
        val spreadCount = (pageCount + spread - 1) / spread
        val requestedSpread = (pageIndex / spread).coerceIn(0, spreadCount - 1)
        val pager = rememberPagerState(initialPage = requestedSpread) { spreadCount }

        var zoom by remember(pageIndex, spread) { mutableFloatStateOf(1f) }
        var pan by remember(pageIndex, spread) { mutableStateOf(Offset.Zero) }
        val currentRequestedSpread by rememberUpdatedState(requestedSpread)
        val currentOnGoToPage by rememberUpdatedState(onGoToPage)
        val currentOnTapCenter by rememberUpdatedState(onTapCenter)
        val currentLoadPage by rememberUpdatedState(loadPage)

        LaunchedEffect(pager, requestedSpread, spread) {
            if (pager.settledPage != requestedSpread) {
                pager.animateScrollToPage(requestedSpread)
            }
        }
        LaunchedEffect(pager, spread) {
            snapshotFlow { pager.settledPage }.drop(1).collect { settled ->
                if (settled != currentRequestedSpread) currentOnGoToPage(settled * spread)
            }
        }

        val transformState = rememberTransformableState { zoomChange, panChange, _ ->
            zoom = (zoom * zoomChange).coerceIn(1f, 6f)
            pan = if (zoom <= 1.01f) Offset.Zero else pan + panChange
        }

        HorizontalPager(
            state = pager,
            beyondViewportPageCount = 1,
            userScrollEnabled = zoom <= 1.01f,
            modifier = Modifier
                .fillMaxSize()
                .transformable(transformState, canPan = { zoom > 1.01f })
                .pointerInput(pager, spread, spreadCount, pageIndex) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (zoom > 1.01f) {
                                zoom = 1f
                                pan = Offset.Zero
                            } else {
                                zoom = 2.2f
                            }
                        },
                        onTap = { position ->
                            val fraction = position.x / size.width.coerceAtLeast(1)
                            val current = pager.settledPage
                            val target = when {
                                zoom > 1.01f -> current
                                fraction < 0.3f -> (current - 1).coerceAtLeast(0)
                                fraction > 0.7f -> (current + 1).coerceAtMost(spreadCount - 1)
                                else -> current
                            }
                            if (target != current) {
                                currentOnGoToPage(target * spread)
                            } else if (zoom > 1.01f || fraction in 0.3f..0.7f) {
                                currentOnTapCenter()
                            }
                        },
                    )
                },
        ) { spreadIndex ->
            val active = spreadIndex == requestedSpread
            val renderScale = if (active) zoom.coerceIn(1f, 3f) else 1f
            val renderWidth = (containerWidthPx / spread * renderScale).toInt().coerceAtLeast(1)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (spread == 2) 4.dp else 0.dp)
                    .graphicsLayer {
                        if (active) {
                            scaleX = zoom
                            scaleY = zoom
                            translationX = pan.x
                            translationY = pan.y
                        }
                    },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (slot in 0 until spread) {
                    val index = spreadIndex * spread + slot
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (index < pageCount) {
                            val bitmap by produceState<Bitmap?>(null, index, renderWidth, containerHeightPx) {
                                value = currentLoadPage(index, renderWidth, containerHeightPx)
                            }
                            val image = bitmap
                            if (image == null) {
                                CircularProgressIndicator(
                                    modifier = Modifier.padding(16.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Image(
                                    bitmap = image.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxWidth(),
                                    contentScale = ContentScale.Fit,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
