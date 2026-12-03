package com.lightreader

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import android.content.pm.PackageManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncomingFilesTest {
    private val a = Uri.parse("content://books/a")
    private val b = Uri.parse("content://books/b")
    @Test fun `single share accepts ClipData fallback and removes duplicate streams`() {
        val intent = Intent(Intent.ACTION_SEND).setType("application/octet-stream")
        intent.clipData = ClipData.newRawUri("file", a)
        assertEquals(listOf(a), IncomingFiles.from(intent))
        intent.putExtra(Intent.EXTRA_STREAM, a)
        assertEquals(listOf(a), IncomingFiles.from(intent))
    }
    @Test fun `multiple files combine streams and ClipData`() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(a, b))
        intent.clipData = ClipData.newRawUri("file", a)
        assertEquals(listOf(a, b), IncomingFiles.from(intent))
    }
    @Test fun `plain text and network links are never treated as book files`() {
        assertTrue(IncomingFiles.from(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "hello")).isEmpty())
        assertTrue(IncomingFiles.from(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/book"))).isEmpty())
        assertTrue(IncomingFiles.from(Intent(Intent.ACTION_MAIN).setData(a)).isEmpty())
    }
    @Test fun `manifest resolves generic and comic single and multiple shares`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (mime in listOf("*/*", "application/octet-stream", "application/x-cbz", "application/zip", "text/rtf")) {
                val intent = Intent(action).setType(mime).addCategory(Intent.CATEGORY_DEFAULT)
                val matches = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                assertTrue("$action $mime", matches.any { it.activityInfo.name == MainActivity::class.java.name })
            }
        }
    }
}
