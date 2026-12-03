package com.lightreader.ui.reader

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicPinchTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var position = Triple(0, 0, 1f)
    private var taps = 0

    private fun show(zoom: Float = 1f, page: Int = 0, scroll: Int = 0) {
        val bitmap = Bitmap.createBitmap(400, 700, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.LTGRAY) }
        rule.setContent {
            ComicFlowView(12, page, { null }, Color.White, { _, _, _ -> bitmap }, { 400f / 700f }, {},
                { taps++ }, { taps++ }, initialZoom = zoom, initialScroll = scroll,
                onPosition = { p, s, z -> position = Triple(p, s, z) })
        }
        rule.waitForIdle()
    }

    @Test fun pinchZoomThenScrollKeepsReportingProgress() {
        show()
        rule.onNodeWithTag("comicFlow").performTouchInput {
            pinch(start0 = Offset(width * .35f, height * .4f), end0 = Offset(width * .15f, height * .4f),
                start1 = Offset(width * .65f, height * .4f), end1 = Offset(width * .85f, height * .4f))
        }
        rule.waitForIdle()
        assertTrue("双指直接放大", position.third > 1.5f)
        assertEquals("缩放不能触发翻页或菜单", 0, taps)
        val before = position
        rule.onNodeWithTag("comicFlow").performTouchInput { swipeUp() }
        rule.waitForIdle()
        assertTrue("放大后仍更新阅读位置", position.first > before.first || position.second > before.second)
        assertTrue(position.third > 1.5f)
    }

    @Test fun tinyTwoFingerMovementDoesNotZoomOrTap() {
        show()
        rule.onNodeWithTag("comicFlow").performTouchInput {
            pinch(start0 = Offset(width * .35f, height * .4f), end0 = Offset(width * .348f, height * .4f),
                start1 = Offset(width * .65f, height * .4f), end1 = Offset(width * .652f, height * .4f))
        }
        rule.waitForIdle()
        assertEquals(1f, position.third)
        assertEquals(0, taps)
    }

    @Test fun reopenRestoresPageScrollAndZoom() {
        show(zoom = 2f, page = 4, scroll = 150)
        rule.waitForIdle()
        assertEquals(4, position.first)
        assertEquals(150, position.second)
        assertEquals(2f, position.third)
    }
}
