package com.lightreader.ui.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.lightreader.core.util.Logs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun comicChapterStartFor(pageIndex: Int, chapterAtPage: Map<Int, String>): Int =
    chapterAtPage.keys.filter { it <= pageIndex }.maxOrNull() ?: 0

/** 连续条漫直接双指缩放；放大后的页面仍在原列表中，因此纵向滚动和进度使用同一条链路。 */
@Composable
fun ComicFlowView(
    pageCount: Int,
    startPage: Int,
    chapterTitleAt: (Int) -> String?,
    background: Color,
    loadPage: suspend (page: Int, width: Int, maxHeight: Int) -> Bitmap?,
    pageAspect: (page: Int) -> Float,
    onVisiblePage: (Int) -> Unit,
    onTapCenter: () -> Unit,
    onPageStep: (forward: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    initialZoom: Float = 1f,
    initialScroll: Int = 0,
    jumpToken: Int = 0,
    onPosition: (Int, Int, Float) -> Unit = { _, _, _ -> },
) {
    var zoom by remember { mutableFloatStateOf(initialZoom.coerceIn(1f, 4f)) }
    var panX by remember { mutableFloatStateOf(0f) }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = startPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
        initialFirstVisibleItemScrollOffset = initialScroll.coerceAtLeast(0),
    )
    val scope = rememberCoroutineScope()
    var reportedPage by remember { mutableIntStateOf(startPage) }
    var handledJump by remember { mutableIntStateOf(jumpToken) }
    val currentOnVisiblePage by rememberUpdatedState(onVisiblePage)
    val currentOnPosition by rememberUpdatedState(onPosition)
    val currentOnTapCenter by rememberUpdatedState(onTapCenter)
    val currentOnPageStep by rememberUpdatedState(onPageStep)
    LaunchedEffect(listState, pageCount) {
        snapshotFlow { Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, zoom) }
            .distinctUntilChanged().collect { (index, scroll, scale) ->
                val safe = index.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                reportedPage = safe
                currentOnVisiblePage(safe)
                currentOnPosition(safe, scroll, scale)
            }
    }
    LaunchedEffect(startPage, pageCount, jumpToken) {
        if (pageCount > 0 && (startPage != reportedPage || jumpToken > 0 && startPage != listState.firstVisibleItemIndex)) {
            listState.scrollToItem(startPage.coerceIn(0, pageCount - 1))
            reportedPage = startPage
        }
    }
    LaunchedEffect(jumpToken) {
        if (jumpToken != handledJump && pageCount > 0) {
            listState.scrollToItem(startPage.coerceIn(0, pageCount - 1))
            handledJump = jumpToken
        }
    }
    BoxWithConstraints(modifier = modifier.fillMaxSize().background(background).clipToBounds()) {
        val viewportWidth = maxWidth
        val baseWidth = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.toPx() }
        val currentTransform by rememberUpdatedState<(Float, androidx.compose.ui.geometry.Offset, androidx.compose.ui.geometry.Offset) -> Unit> { factor, pan, centroid ->
            val next = (zoom * factor).coerceIn(1f, 4f)
            val ratio = next / zoom
            val horizontal = centroid.x - baseWidth / 2f
            panX = ((panX - horizontal) * ratio + horizontal + pan.x)
                .coerceIn(-baseWidth * (next - 1f) / 2f, baseWidth * (next - 1f) / 2f)
            if (next != zoom) {
                val index = listState.firstVisibleItemIndex
                val target = ((listState.firstVisibleItemScrollOffset + centroid.y) * ratio - centroid.y).toInt().coerceAtLeast(0)
                zoom = next
                scope.launch { listState.scrollToItem(index, target) }
            }
        }
        Box(Modifier.fillMaxSize().testTag("comicFlow").semantics { stateDescription = "zoom:$zoom" }
            .pointerInput(Unit) { detectComicTransforms({ zoom > 1.001f }) { factor, pan, center -> currentTransform(factor, pan, center) } }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val third = size.width / 3f
                    when {
                        zoom > 1.001f -> currentOnTapCenter()
                        offset.x < third -> currentOnPageStep(false)
                        offset.x > third * 2 -> currentOnPageStep(true)
                        else -> currentOnTapCenter()
                    }
                }
            }, contentAlignment = Alignment.TopCenter) {
            LazyColumn(state = listState,
                modifier = Modifier.requiredWidth(viewportWidth * zoom).fillMaxHeight().graphicsLayer { translationX = panX }) {
                items(pageCount, key = { it }) { page ->
                    chapterTitleAt(page)?.let { ChapterSeparator(it) }
                    ComicPage(page, (baseWidth * zoom).toInt(), pageAspect, loadPage,
                        decodeWidth = (baseWidth * 2).toInt().coerceAtMost(2400))
                }
            }
        }
    }
}

@Composable
private fun ChapterSeparator(title: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ComicPage(
    page: Int,
    widthPx: Int,
    pageAspect: (Int) -> Float,
    loadPage: suspend (page: Int, width: Int, maxHeight: Int) -> Bitmap?,
    decodeWidth: Int = widthPx,
) {
    var aspect by remember(page) { androidx.compose.runtime.mutableFloatStateOf(0.707f) }
    val bitmap by produceState<Bitmap?>(initialValue = null, page, decodeWidth) {
        value = null
        try {
            // Header reads / PDF renderer locks must never run during UI composition.
            aspect = withContext(Dispatchers.IO) { pageAspect(page) }
            val boundedWidth = minOf(decodeWidth,
                kotlin.math.sqrt(4_000_000.0 * aspect.coerceAtLeast(0.01f)).toInt().coerceAtLeast(256))
            value = loadPage(page, boundedWidth, 0)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logs.w("漫画页解码失败：$page ${failure.message}")
        }
    }
    // Once the page is decoded its own shape wins: documents that cannot report a ratio up front
    // (a PDF without a page box, a set of images) are laid out correctly from that moment on.
    val decoded = bitmap
    val ratio = decoded?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }
        ?: aspect
    val safeAspect = ratio.coerceIn(0.2f, 4f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(with(androidx.compose.ui.platform.LocalDensity.current) {
                (widthPx / safeAspect).toInt().toDp()
            }),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)),
            )
        }
    }
}
