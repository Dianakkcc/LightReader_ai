package com.lightreader.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.lightreader.core.model.Book
import com.lightreader.core.util.ImageLoader

/**
 * Cover art.
 *
 * No drop shadow on purpose: shadows on every tile of a scrolling grid are one of the most
 * reliable ways to lose frames on a mid range phone. A hairline border plus a Morandi gradient
 * placeholder gives the same "printed object" feel for free.
 */
@Composable
fun BookCover(
    book: Book,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 3,
) {
    val coverUri = book.coverPath?.let { "file://$it" }
    var coverSize by remember { mutableStateOf(IntSize.Zero) }
    // Bucket sizes to reuse thumbnails without decoding a separate bitmap for each pixel.
    val width = ((coverSize.width + 63) / 64) * 64
    val height = ((coverSize.height + 63) / 64) * 64
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, coverUri, width, height) {
        value = null
        if (width > 0 && height > 0) {
            value = coverUri?.let { uri -> imageLoader.load(uri, width, height, lowMemory = true) }
        }
    }
    val selectedPalette = com.lightreader.ui.theme.LocalAppPalette.current
    val colors = remember(book.title, selectedPalette) { bindingColors(book, selectedPalette) }
    val brush = Brush.linearGradient(listOf(colors.first, colors.first))
    Box(
        modifier = modifier
            .clearAndSetSemantics { }
            .onSizeChanged { coverSize = it }
            .clip(RoundedCornerShape(cornerRadius.dp))
            .background(brush)
            .border(
                width = 0.6.dp,
                color = Color.Black.copy(alpha = 0.08f),
                shape = RoundedCornerShape(cornerRadius.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = book.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val ink = colors.second
                val coverWidth = maxWidth
                Canvas(Modifier.fillMaxSize()) {
                    val mode = Math.floorMod(book.title.hashCode(), 3)
                    val w = size.width; val h = size.height
                    drawLine(ink.copy(alpha = .28f), Offset(w * .055f, 0f), Offset(w * .055f, h), w * .006f)
                    if (mode == 0) {
                        drawCircle(ink.copy(alpha = .12f), w * .48f, Offset(w * .83f, h * .57f))
                        repeat(5) { n -> drawCircle(ink.copy(alpha = .38f), w * (.15f + n * .055f), Offset(w * .64f, h * .62f), style = Stroke(w * .004f)) }
                    } else if (mode == 1) {
                        repeat(6) { n -> drawLine(ink.copy(alpha = .4f), Offset(w * (.2f + n * .11f), h * .35f), Offset(w * (.08f + n * .11f), h * .76f), w * .025f) }
                        drawCircle(ink.copy(alpha = .8f), w * .12f, Offset(w * .74f, h * .35f))
                    } else {
                        drawRect(ink.copy(alpha = .15f), Offset(w * .2f, h * .42f), androidx.compose.ui.geometry.Size(w * .62f, h * .28f))
                        drawArc(ink.copy(alpha = .8f), 180f, 180f, true, Offset(w * .2f, h * .27f), androidx.compose.ui.geometry.Size(w * .62f, h * .42f))
                        repeat(6) { n -> drawLine(ink.copy(alpha = .45f), Offset(w * .2f, h * (.48f + n * .035f)), Offset(w * .82f, h * (.48f + n * .035f)), w * .003f) }
                    }
                    drawLine(ink.copy(alpha = .5f), Offset(w * .14f, h * .86f), Offset(w * .86f, h * .86f), w * .003f)
                }
                Column(Modifier.fillMaxSize().padding(horizontal = maxWidth * .14f, vertical = maxHeight * .08f)) {
                    Text(book.title, color = ink, style = MaterialTheme.typography.titleLarge,
                        fontSize = (coverWidth.value * .13f).coerceIn(11f, 25f).sp,
                        lineHeight = (coverWidth.value * .18f).coerceIn(15f, 34f).sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    Text(book.format.displayName.uppercase(), color = ink, fontSize = 8.sp, letterSpacing = 2.sp)
                }
            }
        }
    }
}

private fun bindingColors(book: Book, theme: com.lightreader.ui.theme.AppPalette): Pair<Color, Color> {
    if (theme in listOf(com.lightreader.ui.theme.AppPalette.DOPAMINE, com.lightreader.ui.theme.AppPalette.MORANDI, com.lightreader.ui.theme.AppPalette.ABYSS)) {
        val swatches = com.lightreader.ui.theme.paletteSwatches(theme)
        val index = Math.floorMod(book.title.hashCode(), swatches.size)
        return swatches[index] to if (index == 0 && theme != com.lightreader.ui.theme.AppPalette.DOPAMINE) Color(0xFFFFF7E8) else Color(0xFF252A30)
    }
    val palette = listOf(
        Color(0xFFE8DAB8) to Color(0xFF293D3B),
        Color(0xFF9E4D3F) to Color(0xFFF9EEDB),
        Color(0xFF293F4C) to Color(0xFFECE1C6),
        Color(0xFFC9CFAD) to Color(0xFF3C4B3C),
        Color(0xFFDFC0AB) to Color(0xFF5A3D37),
        Color(0xFFE4E0D5) to Color(0xFF3A4146),
    )
    return palette[Math.floorMod(book.title.hashCode(), palette.size)]
}
