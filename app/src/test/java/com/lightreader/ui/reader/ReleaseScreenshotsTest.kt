package com.lightreader.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.lightreader.AppContainer
import com.lightreader.core.data.db.BookEntity
import com.lightreader.core.model.ReaderSettings
import com.lightreader.ui.AppNavHost
import com.lightreader.ui.theme.LightReaderTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.rules.ExternalResource
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import com.lightreader.core.data.TestPreferenceStore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Optional captures of actual production Compose screens, using synthetic local fixtures. */
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReleaseScreenshotsTest {
    private var preferences: TestPreferenceStore? = null
    private var captureContainer: AppContainer? = null
    @get:Rule(order = 0) val cleanup = object : ExternalResource() {
        override fun after() {
            captureContainer?.let { container ->
                runBlocking { container.appScope.coroutineContext[Job]?.cancelAndJoin() }
                container.database.close()
            }
            preferences?.close()
        }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private fun capture(name: String) {
        rule.waitForIdle()
        val output = File(System.getenv("LR_SCREENSHOT_DIR")!!, "$name.png")
        output.parentFile!!.mkdirs()
        rule.runOnIdle {
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            output.outputStream().buffered().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            bitmap.recycle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-w360dp-h740dp-xhdpi")
    fun captureCompactShelf() = captureAdaptiveShelf(false, "11-compact-shelf")

    @Test
    @Config(sdk = [34], qualifiers = "zh-w800dp-h1100dp-xhdpi")
    fun captureDarkTablet() = captureAdaptiveShelf(true, "12-dark-tablet")

    private fun captureAdaptiveShelf(dark: Boolean, filename: String) {
        assumeTrue(System.getenv("LR_SCREENSHOT_DIR") != null)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = TestPreferenceStore(context).also { preferences = it }
        val container = AppContainer(context, installBuiltinFonts = false, settingsStoreOverride = prefs.settings).also { captureContainer = it }
        runBlocking {
            container.database.bookDao().deleteAll()
            listOf("山海之间", "月亮与六便士", "林间来信", "时间的形状", "浮生六记", "海边的房间").forEachIndexed { n, title ->
                container.database.bookDao().insert(BookEntity(
                    uri = "file:///gallery/sample$n.txt", fileName = "sample$n.txt", title = title, author = "藏书示例",
                    format = "txt", shelfKind = "book", mimeType = null, fileSize = 2048L, coverPath = null,
                    addedAt = n.toLong(), lastOpenedAt = if (n == 5) 1000L else null, progressPercent = if (n == 5) 0.36f else 0f, lastLocationJson = null,
                ))
            }
        }
        rule.setContent { LightReaderTheme(darkTheme = dark) { AppNavHost(container, emptyList(), {}) } }
        rule.waitUntil(15_000) { rule.onAllNodesWithText("海边的房间").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("调节每行显示数量").assertIsDisplayed()
        rule.onNodeWithText("整理").assertIsDisplayed()
        capture(filename)
    }

    @Test fun captureLibraryAndSettings() {
        assumeTrue(System.getenv("LR_SCREENSHOT_DIR") != null)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = TestPreferenceStore(context).also { preferences = it }
        val container = AppContainer(context, installBuiltinFonts = false, settingsStoreOverride = prefs.settings).also { captureContainer = it }
        runBlocking {
            container.database.bookDao().deleteAll()
            (1..12).forEach { n ->
                container.database.bookDao().insert(BookEntity(
                    uri = "file:///release-fixtures/sample$n.txt",
                    fileName = "sample$n.txt", title = "阅读示例 $n", author = "演示内容",
                    format = if (n <= 4) "txt" else "comic",
                    shelfKind = if (n <= 4) "book" else "comic", mimeType = null,
                    fileSize = 2048L, coverPath = null, addedAt = n.toLong(),
                    lastOpenedAt = if (n == 5) 1000L else null, progressPercent = if (n == 5) 0.36f else 0f, lastLocationJson = null,
                ))
            }
        }
        rule.setContent { LightReaderTheme(darkTheme = false) { AppNavHost(container, emptyList(), {}) } }
        rule.waitUntil(15_000) { rule.onAllNodesWithText("阅读示例 1").fetchSemanticsNodes().isNotEmpty() }
        capture("01-library-books")
        // 手动推进文本输入弹层动画，避免 Robolectric 自动时钟持续追逐光标帧。
        rule.onNodeWithText("整理").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("新建文件夹").fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("新建文件夹").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.waitUntil(10_000) {
            rule.mainClock.advanceTimeByFrame()
            rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNode(hasSetTextAction()).performTextInput("小说收藏")
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("保存").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.mainClock.autoAdvance = true
        rule.waitUntil(10_000) { rule.onAllNodesWithText("小说收藏 (0)").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("批量整理").performClick()
        rule.onNodeWithText("阅读示例 1").performClick()
        rule.onNodeWithText("阅读示例 2").performClick()
        rule.onNodeWithText("移到文件夹").performClick()
        rule.onNodeWithText("小说收藏").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("小说收藏 (2)").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("整理").performClick()
        rule.onNodeWithText("阅读示例 1").assertIsDisplayed()
        rule.onNodeWithText("阅读示例 2").assertIsDisplayed()
        rule.onNodeWithText("阅读示例 3").assertDoesNotExist()
        capture("10-folder-books")
        rule.onAllNodesWithText("全部").onFirst().performClick()
        rule.onNodeWithContentDescription("切换到漫画书架").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("阅读示例 12").fetchSemanticsNodes().isNotEmpty() }
        capture("02-library-comics")
        rule.onNodeWithContentDescription("调节每行显示数量").performClick()
        rule.onNodeWithText("每行 4 个").performClick()
        rule.onNodeWithText("每行 4 个").assertIsDisplayed()
        capture("03-column-count")
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("设置").performClick()
        rule.onNodeWithText("应用主题").assertIsDisplayed()
        capture("04-settings")
        rule.onNodeWithText("书架").performClick()
        rule.onNodeWithTag("settingsList").performScrollToNode(hasText("漫画每行数量"))
        capture("05-library-settings")
        rule.onNodeWithText("关于").performClick()
        rule.onNodeWithTag("settingsList").performScrollToNode(hasText("许可与声明"))
        capture("06-about")
        rule.onNodeWithText("许可与声明").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("本项目免费分发许可").fetchSemanticsNodes().isNotEmpty() }
        capture("07-licenses")
    }

    @Test fun captureLightReadingBar() {
        assumeTrue(System.getenv("LR_SCREENSHOT_DIR") != null)
        rule.setContent {
            LightReaderTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize()) {
                    ReaderBottomBar(modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                        palette = com.lightreader.ui.theme.readerPalette(com.lightreader.ui.theme.ReaderTheme.PAPER),
                        chapterLabel = "第一章 · 林间来信", percentage = .36f, seekValue = null,
                        onSeek = {}, onSeekFinished = {}, bookmarked = false,
                        onToc = {}, onBookmark = {}, onFontSize = {}, onTheme = {}, onMore = {})
                }
            }
        }
        capture("14-light-reading-bar")
    }

    @Test fun captureThemeGallery() {
        assumeTrue(System.getenv("LR_SCREENSHOT_DIR") != null)
        val selected = androidx.compose.runtime.mutableStateOf(com.lightreader.ui.theme.AppPalette.BLUE)
        rule.setContent {
            LightReaderTheme(palette = selected.value, darkTheme = false) {
                androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Column {
                        com.lightreader.ui.settings.ThemeGallery(selected.value) { selected.value = it }
                    }
                }
            }
        }
        com.lightreader.ui.theme.galleryPalettes.forEach { palette ->
            rule.onNodeWithText(palette.label).performClick()
            rule.onNodeWithText(palette.label).assertIsSelected()
            capture("13-theme-${palette.id}")
        }
    }

    @Test fun captureReadingSettings() {
        assumeTrue(System.getenv("LR_SCREENSHOT_DIR") != null)
        rule.setContent {
            LightReaderTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize()) {
                    ReaderSettingsPanel(ReaderSettings(), emptyList(), {}, {}, {}, {})
                }
            }
        }
        rule.onNodeWithText("阅读设置").assertIsDisplayed()
        capture("08-reader-settings")
        rule.onNodeWithTag("readerSettingsList").performScrollToNode(hasText("导入字体（.ttf / .otf / .ttc）"))
        capture("09-reader-font-settings")
    }
}
