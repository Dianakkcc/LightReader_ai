package com.lightreader.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h760dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FixedPageDragTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bothNeighboursAreVisibleBeforeTheFingerLifts() {
        var page by mutableIntStateOf(1)
        val colors = listOf(AndroidColor.RED, AndroidColor.GREEN, AndroidColor.BLUE)
        val loaded = mutableSetOf<Int>()
        rule.setContent {
            PagedReaderView(
                pageIndex = page,
                pageCount = colors.size,
                dualPage = false,
                background = Color.White,
                loadPage = { index, targetWidth, _ ->
                    loaded.add(index)
                    Bitmap.createBitmap(targetWidth, targetWidth, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(colors[index])
                    }
                },
                onGoToPage = { page = it },
                onTapCenter = {},
                modifier = Modifier.fillMaxSize().testTag("fixedReader"),
            )
        }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(setOf(0, 1, 2), loaded) }

        assertEquals("The current page is drawn before the gesture", AndroidColor.GREEN, colorAt(0.5f))

        val reader = rule.onNodeWithTag("fixedReader")
        reader.performTouchInput {
            down(Offset(width * 0.8f, center.y))
            for (step in 1..12) {
                moveTo(Offset(width * (0.8f - step * 0.048f), center.y), 16)
            }
        }
        assertEquals(AndroidColor.BLUE, colorAt(0.8f))
        rule.runOnIdle { assertEquals(1, page) }
        reader.performTouchInput { up() }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(2, page) }

        reader.performTouchInput {
            down(Offset(width * 0.2f, center.y))
            for (step in 1..12) {
                moveTo(Offset(width * (0.2f + step * 0.048f), center.y), 16)
            }
        }
        assertEquals(AndroidColor.GREEN, colorAt(0.2f))
        rule.runOnIdle { assertEquals(2, page) }
        reader.performTouchInput { up() }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(1, page) }
    }

    private fun colorAt(xFraction: Float): Int = rule.runOnIdle {
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            bitmap.getPixel((view.width * xFraction).toInt(), view.height / 2)
        } finally {
            bitmap.recycle()
        }
    }
}
